package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessOnDemandTest {
    @Test
    fun completeCacheIsAnalyzedLinkedAndDeduped() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val track = track(fileId = 7, fileKey = "cache-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.requestTrackLoudness(track.id)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            app.requestTrackLoudness(track.id)
            release.countDown()

            val store = app.library.loudnessStore()
            awaitReady(store, "fk:cache-key")

            assertEquals(1, calls.get())
            val record = store.track("fk:cache-key")
            assertNotNull(record)
            assertEquals(LoudnessStatus.READY, record!!.status)
            assertEquals(-20.0, record.lufs!!, 0.001)
            assertEquals("fk:cache-key", store.contentKeyForTrack(track.id))
        }
    }

    @Test
    fun partialCacheFileIsNotAnalyzedOrStored() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val growing = File(root, "growing.mp3").apply { writeBytes(byteArrayOf(1)) }
            val track = track(fileId = 7, fileKey = "partial-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, growing, complete = false)

            app.ensureTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:partial-key"))
        }
    }

    @Test
    fun existingReadyRecordIsLinkedWithoutAnalyzing() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "ready.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "ready-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:ready-key",
                    fileKey = "ready-key",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    lufs = -14.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            assertFalse(app.ensureTrackLoudness(track.id))

            assertEquals(0, calls.get())
            assertEquals(
                "fk:ready-key",
                app.library.loudnessStore().contentKeyForTrack(track.id),
            )
            assertEquals(-14.0, app.library.loudnessStore().track("fk:ready-key")!!.lufs!!, 0.001)
        }
    }

    @Test
    fun payloadKeyedReuseSkipsMtimeAndStillLinks() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "reuse.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "reuse-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:reuse-key",
                    fileKey = "reuse-key",
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified() - 10_000,
                    lufs = -14.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            app.ensureTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertEquals(
                "fk:reuse-key",
                app.library.loudnessStore().contentKeyForTrack(track.id),
            )
            assertEquals(-14.0, app.library.loudnessStore().track("fk:reuse-key")!!.lufs!!, 0.001)
        }
    }

    @Test
    fun replayGainModeNeverAnalyzesOnDemand() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            val cached = File(root, "replay.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "replay-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.ensureTrackLoudness(track.id)
            app.requestTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:replay-key"))
        }
    }

    @Test
    fun runningBulkJobDoesNotStarveOnDemandStream() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "stream.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "stream-bulk-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)
            app.loudnessJob.value = LoudnessJobState.Running(done = 0, total = 1, currentTitle = "bulk")

            app.requestTrackLoudness(track.id)

            awaitReady(app.library.loudnessStore(), "fk:stream-bulk-key")
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun unsupportedPlatformDoesNotCreateRecords() {
        val calls = AtomicInteger()
        withApp(
            supported = false,
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "unsupported-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            app.ensureTrackLoudness(track.id)
            app.requestTrackLoudness(track.id)

            assertEquals(0, calls.get())
            assertNull(app.library.loudnessStore().track("fk:unsupported-key"))
            assertTrue(app.library.loudnessCounts().values.all { it == 0 })
        }
    }

    @Test
    fun currentTerminalRecordIsLinkedWithoutAnalyzing() {
        val calls = AtomicInteger()
        withApp(
            analyzer = {
                calls.incrementAndGet()
                analysis()
            }
        ) { app, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val cached = File(root, "terminal.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(fileId = 7, fileKey = "terminal-key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.telegram.files[7] = state(7, cached, complete = true)

            for (status in listOf(LoudnessStatus.UNSUPPORTED, LoudnessStatus.ERROR)) {
                app.library.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:terminal-key",
                        fileKey = "terminal-key",
                        sourceSize = cached.length(),
                        sourceMtime = cached.lastModified(),
                        status = status,
                        analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                    ),
                )

                assertFalse(app.ensureTrackLoudness(track.id))

                assertEquals(0, calls.get())
                assertEquals(
                    "fk:terminal-key",
                    app.library.loudnessStore().contentKeyForTrack(track.id),
                )
                assertEquals(
                    status,
                    app.library.loudnessStore().track("fk:terminal-key")!!.status,
                )
            }
        }
    }

    @Test
    fun albumRefreshWritesOnlyWhenAggregateChanges() {
        withApp(
            analyzer = {
                analysis()
            }
        ) { app, _ ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track(fileId = 7, fileKey = "album-track")
            app.library.state.value =
                LibraryState(
                    tracks = listOf(track),
                    albums = listOf(album("album-1", track.id)),
                )
            fun saveRecord(lufs: Double, sourceSize: Long = track.size) {
                app.library.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:album-track",
                        fileKey = "album-track",
                        sourceSize = sourceSize,
                        lufs = lufs,
                        truePeakDbtp = -2.0,
                        status = LoudnessStatus.READY,
                        analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                    ),
                )
                app.library.loudnessStore().linkTrack(track.id, "fk:album-track")
            }

            saveRecord(-20.0)
            assertTrue(app.refreshAlbumLoudness("album-1"))
            val first = app.library.loudnessAlbum("album-1")!!
            assertEquals(-20.0, first.lufs!!, 0.001)

            assertFalse(app.refreshAlbumLoudness("album-1"))
            assertEquals(first.analyzedAt, app.library.loudnessAlbum("album-1")!!.analyzedAt)

            saveRecord(-10.0)
            assertTrue(app.refreshAlbumLoudness("album-1"))
            assertEquals(-10.0, app.library.loudnessAlbum("album-1")!!.lufs!!, 0.001)

            saveRecord(-10.0, sourceSize = track.size + 1)
            assertTrue(app.refreshAlbumLoudness("album-1"))
        }
    }

    private suspend fun awaitReady(store: LoudnessStore, key: String) {
        withTimeout(5_000) {
            while (store.track(key)?.status != LoudnessStatus.READY) delay(10)
        }
    }

    private fun analysis() =
        LoudnessAnalysis(
            lufs = -20.0,
            truePeakDbtp = -2.0,
            samplePeakDbfs = -2.5,
            blockCount = 10,
            sampleRate = 44_100,
            channels = 2,
        )

    private fun state(id: Int, file: File, complete: Boolean) =
        FileState(
            id = id,
            path = file.path,
            size = if (complete) file.length() else file.length() + 100,
            downloaded = file.length(),
            offset = 0,
            prefix = 0,
            complete = complete,
            active = !complete,
        )

    private fun track(fileId: Int, fileKey: String) =
        Track(
            id = "track-$fileKey",
            chatId = 0,
            messageId = 0,
            fileId = fileId,
            title = "Track $fileKey",
            artist = "Artist",
            duration = 180,
            size = 1,
            source = "Local",
            date = 0,
            path = "",
            fileKey = fileKey,
        )

    private fun album(id: String, vararg trackIds: String) =
        Album(
            id = id,
            title = "Album $id",
            artist = "Artist",
            isAutoDetected = false,
            createdAt = 0,
            updatedAt = 0,
            tracks = trackIds.toList(),
        )

    private fun withApp(
        supported: Boolean = true,
        analyzer: (File) -> LoudnessAnalysis?,
        block: suspend (SpotygramApp, File) -> Unit,
    ) = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-ondemand").toFile()
        val platform = OnDemandLoudnessPlatform(root, supported, analyzer)
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        app.telegram = Telegram(platform, app.scope) {}
        try {
            block(app, root)
        } finally {
            app.library.close()
            root.deleteRecursively()
        }
    }
}

private class OnDemandLoudnessPlatform(
    override val filesDir: File,
    override val supportsLoudnessAnalysis: Boolean,
    private val analyzer: (File) -> LoudnessAnalysis?,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "loudness-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = object : TdClient {
        override fun createClientId() = 1
        override fun send(client: Int, request: String) = Unit
        override fun receive(timeout: Double): String? = null
        override fun execute(request: String): String? = null
    }
    private val preferences = mutableMapOf<String, OnDemandLoudnessPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { OnDemandLoudnessPreferences() }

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
            val old = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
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
    override fun analyzeLoudness(file: File): LoudnessAnalysis? = analyzer(file)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class OnDemandLoudnessPreferences : Preferences {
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
