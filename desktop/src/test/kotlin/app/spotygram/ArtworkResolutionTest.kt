package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkResolutionTest {
    private fun pngBytes(size: Int = 16): ByteArray =
        ByteArray(size).also {
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(it)
        }

    private fun trackMessage(
        chatId: Long = 1L,
        messageId: Long = 1L,
        fileId: Int = 100,
        thumbId: Int? = 7,
    ): JSONObject {
        val audioFile =
            json(
                "audio",
                "id" to fileId,
                "title" to "Song $messageId",
                "performer" to "Artist",
                "duration" to 120,
                "size" to 1_000,
                "local" to
                    json(
                        "local",
                        "path" to "",
                        "is_downloading_completed" to false,
                    ),
            )
        val audio =
            JSONObject()
                .put("audio", audioFile)
                .apply {
                    if (thumbId != null) {
                        put(
                            "album_cover_thumbnail",
                            json(
                                "album_cover_thumbnail",
                                "file" to
                                    json(
                                        "file",
                                        "id" to thumbId,
                                        "local" to
                                            json(
                                                "local",
                                                "path" to "",
                                                "is_downloading_completed" to false,
                                            ),
                                    ),
                            ),
                        )
                    }
                }
        return json(
            "message",
            "id" to messageId,
            "chat_id" to chatId,
            "date" to 0L,
            "content" to json("messageAudio", "audio" to audio),
        )
    }

    private fun parsedTrack(
        app: SpotygramApp,
        chatId: Long = 1L,
        messageId: Long = 1L,
        fileId: Int = 100,
        thumbId: Int? = 7,
    ): Track =
        runBlocking {
            val parsed = app.parseTrack(trackMessage(chatId, messageId, fileId, thumbId), "Source")!!
            app.library.upsert(listOf(parsed))
            app.library.reload()
            app.library.state.value.byId.getValue(parsed.id)
        }

    private fun track(
        id: String,
        messageId: Long = 2L,
        fileId: Int = 101,
    ): Track =
        Track(
            id = id,
            chatId = 1L,
            messageId = messageId,
            fileId = fileId,
            title = "Remote $id",
            artist = "Artist",
            duration = 120,
            size = 1_000,
            source = "Source",
            date = 0L,
        )

    private fun withArtworkApp(
        tdlib: ArtworkTdClient = ArtworkTdClient(),
        block: suspend (SpotygramApp, File, ArtworkTdClient) -> Unit,
    ) = runBlocking {
        val root = Files.createTempDirectory("mlib-artwork-test").toFile()
        val platform = ArtworkTestPlatform(root, tdlib)
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        app.library.source(ChatChoice(1L, "Source"), true)
        app.telegram = Telegram(platform, app.scope) {}
        try {
            block(app, root, tdlib)
        } finally {
            app.scope.cancel()
            runCatching { app.library.close() }
            root.deleteRecursively()
        }
    }

    @Test
    fun readyThumbnailReturnsPathAndPersistsArtwork() {
        val tdlib = ArtworkTdClient()
        withArtworkApp(tdlib) { app, root, _ ->
            app.telegram.auth.value = AuthState("authorizationStateReady")
            val track = parsedTrack(app)
            val image = File(root, "thumb.jpg").apply { writeBytes(pngBytes()) }
            app.telegram.files[7] =
                FileState(
                    id = 7,
                    path = image.path,
                    size = image.length(),
                    downloaded = image.length(),
                    offset = 0,
                    prefix = 0,
                    complete = true,
                    active = false,
                )

            val result = app.ensureArtwork(track, timeoutMs = 1_000)

            assertEquals(ArtworkResult.Ready(image.path), result)
            app.library.reload()
            assertEquals(image.path, app.library.state.value.byId.getValue(track.id).art)
            assertEquals(0, tdlib.requests.count { it.kind() == "downloadFile" })
        }
    }

    @Test
    fun noThumbnailIsNegativelyCached() {
        val tdlib = ArtworkTdClient()
        tdlib.handler = { query, client ->
            if (query.kind() == "getMessage") {
                client.respond(query, trackMessage(messageId = 2L, thumbId = null))
            } else {
                client.respondOk(query)
            }
        }
        withArtworkApp(tdlib) { app, _, _ ->
            app.telegram.start()
            withTimeout(5_000) {
                app.telegram.auth.first { it.type == "authorizationStateReady" }
            }
            val track = track("1:2")
            val first = app.ensureArtwork(track, timeoutMs = 1_000)
            val second = app.ensureArtwork(track, timeoutMs = 1_000)
            assertEquals(ArtworkResult.NoThumbnail, first)
            assertEquals(ArtworkResult.NoThumbnail, second)
            assertEquals(1, tdlib.requests.count { it.kind() == "getMessage" })
            assertEquals(0, tdlib.requests.count { it.kind() == "downloadFile" })
        }
    }

    @Test
    fun notReadyTelegramReturnsUnavailableWithoutFetching() {
        val tdlib = ArtworkTdClient()
        withArtworkApp(tdlib) { app, _, _ ->
            app.telegram.auth.value = AuthState("authorizationStateWaitPhoneNumber")
            val track = track("1:2")
            val result = app.ensureArtwork(track, timeoutMs = 500)
            assertEquals(ArtworkResult.Unavailable, result)
            assertTrue(tdlib.requests.isEmpty())
        }
    }

    @Test
    fun completionRaceIsReconciledAfterAwaitAndPersisted() {
        val tdlib = ArtworkTdClient()
        val downloadSeen = CompletableDeferred<Unit>()
        val pendingDownload = AtomicReference<JSONObject?>(null)
        tdlib.handler = { query, client ->
            if (query.kind() == "downloadFile") {
                pendingDownload.set(query)
                downloadSeen.complete(Unit)
            } else {
                client.respondOk(query)
            }
        }
        withArtworkApp(tdlib) { app, root, _ ->
          coroutineScope {
            app.telegram.auth.value = AuthState("authorizationStateReady")
            app.telegram.start()
            withTimeout(5_000) {
                app.telegram.auth.first { it.type == "authorizationStateReady" }
            }
            val track = parsedTrack(app)
            val image = File(root, "race.jpg").apply { writeBytes(pngBytes()) }
            val pending = async { app.ensureArtwork(track, timeoutMs = 2_000) }
            withTimeout(2_000) { downloadSeen.await() }
            // Completion lands while downloadFile is still suspended.
            app.telegram.files[7] =
                FileState(
                    id = 7,
                    path = image.path,
                    size = image.length(),
                    downloaded = image.length(),
                    offset = 0,
                    prefix = 0,
                    complete = true,
                    active = false,
                )
            app.telegram.fileRevision.value = app.telegram.fileRevision.value + 1
            tdlib.respondOk(pendingDownload.get()!!)
            val result = withTimeout(2_000) { pending.await() }
            assertEquals(ArtworkResult.Ready(image.path), result)
            app.library.reload()
            assertEquals(image.path, app.library.state.value.byId.getValue(track.id).art)
          }
        }
    }

    @Test
    fun concurrentRequestsForSameTrackAndThumbnailCoalesce() {
        val tdlib = ArtworkTdClient()
        val downloads = AtomicInteger()
        val downloadSeen = CompletableDeferred<Unit>()
        val pendingDownload = AtomicReference<JSONObject?>(null)
        tdlib.handler = { query, client ->
            if (query.kind() == "downloadFile") {
                downloads.incrementAndGet()
                pendingDownload.set(query)
                downloadSeen.complete(Unit)
            } else {
                client.respondOk(query)
            }
        }
        withArtworkApp(tdlib) { app, root, _ ->
          coroutineScope {
            app.telegram.auth.value = AuthState("authorizationStateReady")
            app.telegram.start()
            withTimeout(5_000) {
                app.telegram.auth.first { it.type == "authorizationStateReady" }
            }
            val firstTrack = parsedTrack(app, messageId = 1L, fileId = 100)
            val secondTrack = parsedTrack(app, messageId = 2L, fileId = 101)
            val image = File(root, "shared.jpg").apply { writeBytes(pngBytes()) }
            val first = async { app.ensureArtwork(firstTrack, timeoutMs = 2_000) }
            withTimeout(2_000) { downloadSeen.await() }
            val duplicateTrack = async { app.ensureArtwork(firstTrack, timeoutMs = 2_000) }
            val sharedThumb = async { app.ensureArtwork(secondTrack, timeoutMs = 2_000) }
            delay(100)
            app.telegram.files[7] =
                FileState(
                    id = 7,
                    path = image.path,
                    size = image.length(),
                    downloaded = image.length(),
                    offset = 0,
                    prefix = 0,
                    complete = true,
                    active = false,
                )
            app.telegram.fileRevision.value = app.telegram.fileRevision.value + 1
            tdlib.respondOk(pendingDownload.get()!!)
            val results =
                withTimeout(2_000) {
                    listOf(first.await(), duplicateTrack.await(), sharedThumb.await())
                }
            assertTrue(results.all { it == ArtworkResult.Ready(image.path) })
            assertEquals(1, downloads.get())
            app.library.reload()
            assertEquals(image.path, app.library.state.value.byId.getValue(firstTrack.id).art)
            assertEquals(image.path, app.library.state.value.byId.getValue(secondTrack.id).art)
          }
        }
    }

    @Test
    fun timeoutReturnsUnavailableAndClearsPendingArtworkBindings() {
        val tdlib = ArtworkTdClient()
        tdlib.handler = { query, client -> client.respondOk(query) }
        withArtworkApp(tdlib) { app, root, _ ->
            app.telegram.auth.value = AuthState("authorizationStateReady")
            app.telegram.start()
            withTimeout(5_000) {
                app.telegram.auth.first { it.type == "authorizationStateReady" }
            }
            val track = parsedTrack(app)
            val startedAt = System.nanoTime()
            val result = app.ensureArtwork(track, timeoutMs = 150)
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            assertEquals(ArtworkResult.Unavailable, result)
            assertTrue("elapsed=$elapsedMs", elapsedMs < 2_000)
            val image = File(root, "late.jpg").apply { writeBytes(pngBytes()) }
            app.telegram.files[7] =
                FileState(
                    id = 7,
                    path = image.path,
                    size = image.length(),
                    downloaded = image.length(),
                    offset = 0,
                    prefix = 0,
                    complete = true,
                    active = false,
                )
            app.handleFileComplete(7, image.path)
            app.library.reload()
            assertFalse(app.library.state.value.byId.getValue(track.id).art.isNotEmpty())
        }
    }
}

private class ArtworkTdClient : TdClient {
    private val queue = LinkedBlockingQueue<String>()
    val requests = CopyOnWriteArrayList<JSONObject>()
    @Volatile var handler: (JSONObject, ArtworkTdClient) -> Unit = { query, client ->
        client.respondOk(query)
    }

    override fun createClientId(): Int {
        emit(
            json(
                "updateAuthorizationState",
                "authorization_state" to json("authorizationStateReady"),
            )
        )
        emit(
            json(
                "updateConnectionState",
                "state" to json("connectionStateReady"),
            )
        )
        return 1
    }

    override fun send(client: Int, request: String) {
        val obj = JSONObject(request)
        requests += obj
        handler(obj, this)
    }

    override fun receive(timeout: Double): String? =
        try {
            queue.poll((timeout * 1_000).toLong().coerceAtLeast(1), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            null
        }

    override fun execute(request: String): String? = null

    fun respond(query: JSONObject, payload: JSONObject) {
        val response = JSONObject(payload.toString())
        response.put("@client_id", 1)
        val extra = query.optString("@extra")
        if (extra.isNotEmpty()) response.put("@extra", extra)
        queue.offer(response.toString())
    }

    fun respondOk(query: JSONObject) {
        respond(query, json("ok"))
    }

    fun emit(update: JSONObject) {
        val response = JSONObject(update.toString())
        response.put("@client_id", 1)
        queue.offer(response.toString())
    }
}

private class ArtworkTestPlatform(
    override val filesDir: File,
    override val tdlib: TdClient,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = false
    override val deviceModel = "artwork-test"
    override val systemVersion = "test"
    override val locale = Locale.ENGLISH
    override val releaseAbi = "x86_64"
    override val wifi = true
    private val preferences = mutableMapOf<String, ArtworkPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { ArtworkPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old =
                db.rawQuery("PRAGMA user_version", null).use {
                    it.moveToFirst()
                    it.getInt(0)
                }
            db.transaction {
                if (old == 0) create(this) else if (old < version) upgrade(this, old, version)
                execSQL("PRAGMA user_version=$version")
            }
            opened(db)
            return db
        } catch (error: Throwable) {
            db.close()
            throw error
        }
    }

    override fun databaseKey() = "unused"
    override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
    override fun metadata(path: String, name: String) = AudioMetadata(0)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class ArtworkPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}
