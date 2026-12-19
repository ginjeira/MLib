package app.spotygram

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncLifecycleTest {
    private val property = "mlib.server.data"
    private val previous = System.getProperty(property)

    @After
    fun restore() {
        if (previous == null) System.clearProperty(property)
        else System.setProperty(property, previous)
    }

    private data class CapturedPacket(val kind: String, val through: Long, val bytes: ByteArray)

    private class FakeTdClient : TdClient {
        val requestTypes = CopyOnWriteArrayList<String>()
        val captured = CopyOnWriteArrayList<CapturedPacket>()
        @Volatile var onSendMessage: ((Int) -> Unit)? = null
        private val sendCount = AtomicInteger()
        private val queue = ConcurrentLinkedQueue<String>()
        private val messageIds = AtomicInteger(1000)
        private val room = 5000L
        private val userId = 77L
        private val groupId = 42L
        private val description =
            "mlib-storage/1\n" +
                JSONObject()
                    .put("account", userId)
                    .put("id", "11111111-1111-1111-1111-111111111111")
                    .toString()

        override fun createClientId(): Int {
            queue +=
                JSONObject()
                    .put("@type", "updateAuthorizationState")
                    .put("@client_id", 1)
                    .put(
                        "authorization_state",
                        JSONObject().put("@type", "authorizationStateReady"),
                    )
                    .toString()
            queue +=
                JSONObject()
                    .put("@type", "updateConnectionState")
                    .put("@client_id", 1)
                    .put("state", JSONObject().put("@type", "connectionStateReady"))
                    .toString()
            return 1
        }

        override fun send(client: Int, request: String) {
            val obj = JSONObject(request)
            val type = obj.optString("@type")
            requestTypes += type
            val response =
                when (type) {
                    "getMe" ->
                        JSONObject()
                            .put("@type", "user")
                            .put("id", userId)
                            .put("username", "tester")
                    "getAuthorizationState" ->
                        JSONObject().put("@type", "authorizationStateReady")
                    "loadChats" ->
                        JSONObject()
                            .put("@type", "error")
                            .put("code", 404)
                            .put("message", "Not Found")
                    "searchChatsOnServer" ->
                        JSONObject().put("chat_ids", JSONArray().put(room))
                    "getChat" ->
                        JSONObject()
                            .put("@type", "chat")
                            .put("id", room)
                            .put("title", "mlib-lifecycle01")
                            .put(
                                "type",
                                JSONObject()
                                    .put("@type", "chatTypeSupergroup")
                                    .put("is_channel", true)
                                    .put("supergroup_id", groupId),
                            )
                            .put(
                                "notification_settings",
                                JSONObject()
                                    .put("use_default_mute_for", false)
                                    .put("mute_for", 2_000_000_000),
                            )
                            .put(
                                "positions",
                                JSONArray().put(
                                    JSONObject()
                                        .put(
                                            "list",
                                            JSONObject().put("@type", "chatListArchive"),
                                        )
                                ),
                            )
                            .put("message_auto_delete_time", 0)
                    "getSupergroup" ->
                        JSONObject()
                            .put("@type", "supergroup")
                            .put("status", JSONObject().put("@type", "chatMemberStatusCreator"))
                    "getSupergroupFullInfo" ->
                        JSONObject()
                            .put("@type", "supergroupFullInfo")
                            .put("description", description)
                    "getChatHistory" ->
                        JSONObject().put("messages", JSONArray())
                    "sendMessage" -> {
                        val content = obj.optJSONObject("input_message_content")
                        val path =
                            content
                                ?.optJSONObject("document")
                                ?.optJSONObject("document")
                                ?.optString("path")
                                .orEmpty()
                        val caption =
                            content
                                ?.optJSONObject("caption")
                                ?.optString("text")
                                .orEmpty()
                        val parts = caption.split(' ')
                        if (path.isNotEmpty() && File(path).isFile && parts.size == 6) {
                            captured +=
                                CapturedPacket(
                                    parts[2],
                                    parts[5].toLongOrNull() ?: 0L,
                                    File(path).readBytes(),
                                )
                        }
                        onSendMessage?.invoke(sendCount.incrementAndGet())
                        JSONObject()
                            .put("@type", "message")
                            .put("id", messageIds.incrementAndGet())
                            .put("chat_id", room)
                            .put("date", 0)
                    }
                    "createNewSupergroupChat" -> {
                        requestTypes += "createNewSupergroupChat"
                        JSONObject().put("@type", "chat").put("id", room)
                    }
                    "deleteMessages", "uploadFile", "getMessage" -> JSONObject().put("@type", "ok")
                    else -> JSONObject().put("@type", "ok")
                }
            val extra = obj.optString("@extra")
            if (extra.isNotEmpty()) response.put("@extra", extra)
            response.put("@client_id", 1)
            queue += response.toString()
        }

        override fun receive(timeout: Double): String? {
            val item = queue.poll()
            if (item == null) {
                Thread.sleep(2)
                return null
            }
            return item
        }

        override fun execute(request: String): String? = null
    }

    private class MemoryPrefs : Preferences {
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

    private class FakePlatform(override val filesDir: File, override val tdlib: TdClient) : Platform {
        override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
        override val fullOptics = false
        override val deviceModel = "test"
        override val systemVersion = "test"
        override val locale = Locale.ENGLISH
        override val releaseAbi = "test"
        override val wifi = true
        private val prefs = mutableMapOf<String, MemoryPrefs>()
        private val syncKeyFile = File(filesDir, "sync.key")

        override fun preferences(name: String): Preferences = prefs.getOrPut(name) { MemoryPrefs() }
        override fun string(id: Int, vararg arguments: Any?) = "s$id"
        override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = "s$id"
        override fun openDatabase(
            name: String,
            version: Int,
            create: (SqlDatabase) -> Unit,
            upgrade: (SqlDatabase, Int, Int) -> Unit,
            opened: (SqlDatabase) -> Unit,
        ): SqlDatabase {
            val db = ServerDatabase(File(filesDir, name))
            try {
                val old =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                if (old < version) {
                    db.transaction {
                        if (old == 0) create(this) else upgrade(this, old, version)
                        execSQL("PRAGMA user_version=$version")
                    }
                }
                opened(db)
                return db
            } catch (error: Throwable) {
                db.close()
                throw error
            }
        }
        override fun databaseKey() = "test-db-key"
        override fun syncEncryptionKey(): ByteArray? {
            if (!syncKeyFile.isFile) return null
            val text = syncKeyFile.readText().trim()
            val key =
                try {
                    Base64.getDecoder().decode(text)
                } catch (_: IllegalArgumentException) {
                    throw IllegalStateException("malformed sync key")
                }
            check(key.size == 32) { "invalid sync key" }
            FileSecurity.setPrivateFile(syncKeyFile)
            return key
        }
        override fun storeSyncEncryptionKey(key: ByteArray) {
            require(key.size == 32)
            FileSecurity.writeAtomically(
                syncKeyFile,
                Base64.getEncoder().encodeToString(key).toByteArray(Charsets.UTF_8),
            )
            FileSecurity.syncDirectory(filesDir)
        }
        override fun clearSyncEncryptionKey() {
            syncKeyFile.delete()
        }
        override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
        override fun metadata(path: String, name: String) = AudioMetadata(0)
        override fun openUrl(url: String) = Unit
        override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
        override fun languageSettings(app: SpotygramApp) = Unit
        override fun startDownloads(app: SpotygramApp) = Unit
        override fun stopDownloads(app: SpotygramApp) = Unit
        override fun installer(app: SpotygramApp): UpdateInstallation = error("unused")
        override fun assetName(version: String, abi: String) = ""
        override fun logPlaybackError(code: String) = Unit
    }

    private fun codeFor(key: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(key)

    private fun startReady(platform: FakePlatform): Pair<SpotygramApp, Boolean> = runBlocking {
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.start()
        app.awaitLibrary()
        val ready =
            withTimeoutOrNull(10_000) {
                app.telegram.auth.first { it.type == "authorizationStateReady" }
            }
        app to (ready != null)
    }

    private fun waitUntil(timeoutMillis: Long = 10_000, condition: suspend () -> Boolean): Boolean =
        runBlocking {
            withTimeoutOrNull(timeoutMillis) {
                while (!condition()) delay(50)
                true
            } ?: false
        }

    private fun decodePacket(packet: CapturedPacket, key: ByteArray): JSONObject {
        val plain =
            SyncCrypto.decrypt(
                packet.bytes,
                key,
                SyncProtocol.associatedData(77L, packet.kind, packet.through),
            )
        return GZIPInputStream(plain.inputStream()).use {
            JSONObject(it.readBytes().toString(Charsets.UTF_8))
        }
    }

    private fun recordValue(packet: JSONObject, key: String): Any? {
        val records = packet.getJSONArray("records")
        for (index in 0 until records.length()) {
            val row = records.getJSONArray(index)
            if (row.getString(0) == key) return row.get(3)
        }
        return null
    }

    private fun newEnvironment(name: String): Triple<File, FakeTdClient, FakePlatform> {
        val directory = Files.createTempDirectory(name).toFile()
        System.setProperty(property, directory.absolutePath)
        val tdlib = FakeTdClient()
        val platform = FakePlatform(directory, tdlib)
        platform.preferences("settings").edit().putBoolean("telegram_connected", true).commit()
        platform.preferences("settings").edit().putBoolean(CloudSync.ENABLED_PREF_KEY, false).commit()
        return Triple(directory, tdlib, platform)
    }

    @Test
    fun enabledFlagPersistsAcrossReopenAndDefaultsTrue() = runBlocking {
        val (directory, _, platform) = newEnvironment("mlib-cloud-enabled")
        try {
            AppText.initialize(platform)
            val prefs = platform.preferences("settings")
            prefs.edit().remove(CloudSync.ENABLED_PREF_KEY).commit()
            val first = SpotygramApp(platform)
            try {
                assertTrue(first.cloudSync.enabled)
                assertFalse(first.cloudSync.restoreOnly)
                first.cloudSync.setEnabled(false)
                assertFalse(first.cloudSync.enabled)
                assertFalse(prefs.getBoolean(CloudSync.ENABLED_PREF_KEY, true))
            } finally {
                runCatching { first.close() }
            }
            val second = SpotygramApp(platform)
            try {
                assertFalse(second.cloudSync.enabled)
                second.cloudSync.setEnabled(true)
                assertTrue(second.cloudSync.enabled)
                assertTrue(prefs.getBoolean(CloudSync.ENABLED_PREF_KEY, false))
                second.cloudSync.setRestoreOnly(true)
                assertTrue(second.cloudSync.restoreOnly)
                second.cloudSync.setEnabled(true)
                assertFalse(second.cloudSync.restoreOnly)
            } finally {
                runCatching { second.close() }
            }
            val third = SpotygramApp(platform)
            try {
                assertTrue(third.cloudSync.enabled)
                assertFalse(third.cloudSync.restoreOnly)
            } finally {
                runCatching { third.close() }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun importAndCreateConflictsDoNotOverwriteKeyAndKeyFileIsPrivate() = runBlocking {
        val (directory, _, platform) = newEnvironment("mlib-cloud-key")
        val appAndReady = startReady(platform)
        val app = appAndReady.first
        try {
            assertTrue(appAndReady.second)
            val key1 = ByteArray(32) { (it + 1).toByte() }
            val code1 = codeFor(key1)
            app.cloudSync.importRecoveryCode("  $code1  ")
            assertTrue(platform.syncEncryptionKey()!!.contentEquals(key1))
            assertEquals(code1, app.cloudSync.recoveryCode())
            val keyFile = File(directory, "sync.key")
            assertTrue(keyFile.isFile)
            if (FileSecurity.isPosix) {
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(keyFile.toPath()),
                )
            }
            val key2 = ByteArray(32) { (it + 60).toByte() }
            val conflict =
                runCatching { app.cloudSync.importRecoveryCode(codeFor(key2)) }.exceptionOrNull()
            assertTrue(conflict is SyncKeyConflictException)
            assertTrue(platform.syncEncryptionKey()!!.contentEquals(key1))
            val invalid =
                runCatching { app.cloudSync.importRecoveryCode("not a recovery code") }
                    .exceptionOrNull()
            assertTrue(invalid is SyncInvalidRecoveryCodeException)
            val blank =
                runCatching { app.cloudSync.importRecoveryCode("   ") }.exceptionOrNull()
            assertTrue(blank is SyncInvalidRecoveryCodeException)
            assertTrue(platform.syncEncryptionKey()!!.contentEquals(key1))
            val strict =
                runCatching { app.cloudSync.createRecoveryCodeStrict() }.exceptionOrNull()
            assertTrue(strict is SyncKeyConflictException)
            assertTrue(platform.syncEncryptionKey()!!.contentEquals(key1))
            assertEquals(code1, app.cloudSync.createRecoveryCode())
            assertTrue(platform.syncEncryptionKey()!!.contentEquals(key1))
            // Same key import stays idempotent.
            app.cloudSync.importRecoveryCode(code1)
            assertTrue(platform.syncEncryptionKey()!!.contentEquals(key1))

            val freshDirectory = Files.createTempDirectory("mlib-cloud-create").toFile()
            try {
                val freshPlatform =
                    FakePlatform(freshDirectory, FakeTdClient()).apply {
                        preferences("settings").edit().putBoolean(CloudSync.ENABLED_PREF_KEY, false).commit()
                    }
                AppText.initialize(freshPlatform)
                val fresh = SpotygramApp(freshPlatform)
                try {
                    val created = fresh.cloudSync.createRecoveryCodeStrict()
                    val decoded = Base64.getUrlDecoder().decode(created)
                    assertEquals(32, decoded.size)
                    assertTrue(freshPlatform.syncEncryptionKey()!!.contentEquals(decoded))
                    if (FileSecurity.isPosix) {
                        assertEquals(
                            PosixFilePermissions.fromString("rw-------"),
                            Files.getPosixFilePermissions(
                                File(freshDirectory, "sync.key").toPath()
                            ),
                        )
                    }
                    val again =
                        runCatching { fresh.cloudSync.createRecoveryCodeStrict() }
                            .exceptionOrNull()
                    assertTrue(again is SyncKeyConflictException)
                } finally {
                    runCatching { fresh.close() }
                }
            } finally {
                freshDirectory.deleteRecursively()
            }
        } finally {
            runCatching { app.close() }
            directory.deleteRecursively()
        }
    }

    @Test
    fun restoreOnlyDisablesOutboundOnReopenUntilEnableSendsSnapshot() {
        val (directory, tdlib, platform) = newEnvironment("mlib-cloud-reopen")
        val first = startReady(platform).first
        val key = ByteArray(32) { (it + 3).toByte() }
        try {
            runBlocking {
                first.cloudSync.restoreOnly(codeFor(key))
                assertEquals("ready", first.cloudSync.state.value.phase)
                assertFalse(first.cloudSync.enabled)
                assertTrue(first.cloudSync.restoreOnly)
                assertFalse(platform.preferences("settings").getBoolean(CloudSync.ENABLED_PREF_KEY, true))
                assertTrue(platform.syncEncryptionKey()!!.contentEquals(key))
                assertFalse(tdlib.requestTypes.contains("sendMessage"))
                assertFalse(tdlib.requestTypes.contains("createNewSupergroupChat"))
                assertTrue(tdlib.captured.isEmpty())
                first.library.sync.settingsChanged(mapOf("theme" to "dark"))
                assertTrue(first.library.sync.pendingCount() >= 1)
            }
        } finally {
            runBlocking { runCatching { first.close() }.getOrNull() }
        }
        tdlib.requestTypes.clear()
        tdlib.captured.clear()
        val second = startReady(platform).first
        try {
            assertTrue(runBlocking { withTimeoutOrNull(10_000) { second.telegram.auth.first { it.type == "authorizationStateReady" } } != null })
            assertFalse(second.cloudSync.enabled)
            assertTrue(second.cloudSync.restoreOnly)
            second.cloudSync.signal()
            runBlocking { delay(1_200) }
            assertFalse(tdlib.requestTypes.contains("sendMessage"))
            assertFalse(tdlib.requestTypes.contains("createNewSupergroupChat"))
            assertTrue(tdlib.captured.isEmpty())
            assertFalse(platform.preferences("settings").getBoolean(CloudSync.ENABLED_PREF_KEY, true))

            second.cloudSync.setEnabled(true)
            second.cloudSync.connection(true)
            second.cloudSync.signal()
            val sent =
                waitUntil {
                    val state = second.cloudSync.state.value
                    state.phase == "ready" &&
                        state.lastSync > 0 &&
                        second.cloudSync.pendingCount() == 0 &&
                        tdlib.captured.isNotEmpty()
                }
            assertTrue(
                "CloudSync did not send snapshot after enable: state=${second.cloudSync.state.value} " +
                    "requests=${tdlib.requestTypes} captured=${tdlib.captured.size} " +
                    "pending=${runBlocking { second.library.sync.pendingCount() }}",
                sent,
            )
            assertTrue(second.cloudSync.enabled)
            assertFalse(second.cloudSync.restoreOnly)
            assertTrue(platform.preferences("settings").getBoolean(CloudSync.ENABLED_PREF_KEY, false))
            assertTrue(tdlib.requestTypes.contains("sendMessage"))
            assertFalse(tdlib.requestTypes.contains("createNewSupergroupChat"))
            val packet = tdlib.captured.last()
            assertEquals("snapshot", packet.kind)
            val decoded = decodePacket(packet, key)
            assertEquals(77L, decoded.getLong("account"))
            assertEquals("snapshot", decoded.getString("kind"))
            assertEquals("dark", recordValue(decoded, "setting/theme"))
            assertTrue(runBlocking { second.library.sync.pendingCount() == 0 })
        } finally {
            runBlocking { runCatching { second.close() }.getOrNull() }
            directory.deleteRecursively()
        }
    }

    @Test
    fun overFifteenHundredPendingRecordsAreSentBeforeReady() {
        val (directory, tdlib, platform) = newEnvironment("mlib-cloud-many-pending")
        val key = ByteArray(32) { (it + 21).toByte() }
        val writer = "00000000-0000-0000-0000-000000000001"
        try {
            val initial = startReady(platform).first
            runBlocking { runCatching { initial.close() }.getOrNull() }
            platform.storeSyncEncryptionKey(key)
            ServerDatabase(File(directory, "library.db")).use { db ->
                db.execSQL(
                    "UPDATE sync_meta SET value=? WHERE key='device'",
                    arrayOf<Any>(writer),
                )
                db.execSQL("UPDATE sync_meta SET value='77' WHERE key='account'")
                db.execSQL("UPDATE sync_meta SET value='2000' WHERE key='clock'")
                db.compileStatement(
                        "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(77,?,?,?,?,1)"
                    )
                    .use { statement ->
                        for (index in 0 until 1_605) {
                            statement.bindString(1, "favorite/1:${1000 + index}")
                            statement.bindLong(2, (index + 1).toLong())
                            statement.bindString(3, writer)
                            statement.bindString(4, """{"v":true}""")
                            statement.executeInsert()
                        }
                    }
            }
            platform.preferences("settings").edit()
                .putBoolean(CloudSync.ENABLED_PREF_KEY, true)
                .commit()
            val app = startReady(platform).first
            try {
                val drained =
                    waitUntil(15_000) {
                        val state = app.cloudSync.state.value
                        state.phase == "ready" &&
                            state.lastSync > 0 &&
                            app.library.sync.pendingCount() == 0 &&
                            tdlib.captured.isNotEmpty()
                    }
                assertTrue(
                    ">1500 pending were not drained before ready: state=${app.cloudSync.state.value} " +
                        "pending=${runBlocking { app.library.sync.pendingCount() }} " +
                        "captured=${tdlib.captured.size}",
                    drained,
                )
                assertEquals(0, runBlocking { app.library.sync.pendingCount() })
                val packet = tdlib.captured.last()
                val decoded = decodePacket(packet, key)
                assertEquals("snapshot", packet.kind)
                assertTrue(decoded.getJSONArray("records").length() >= 1_605)
            } finally {
                runBlocking { runCatching { app.close() }.getOrNull() }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun establishedRoomDrainsLargePendingQueueAsBoundedDeltaBatchesWithCoverCap() {
        val (directory, tdlib, platform) = newEnvironment("mlib-cloud-delta-batches")
        val key = ByteArray(32) { (it + 25).toByte() }
        val writer = "00000000-0000-0000-0000-000000000001"
        val bigCover = "data:image/jpeg;base64," + "A".repeat(120_000)
        val albumKeys = mutableSetOf<String>()
        try {
            val initial = startReady(platform).first
            runBlocking { runCatching { initial.close() }.getOrNull() }
            platform.storeSyncEncryptionKey(key)
            ServerDatabase(File(directory, "library.db")).use { db ->
                db.execSQL(
                    "UPDATE sync_meta SET value=? WHERE key='device'",
                    arrayOf<Any>(writer),
                )
                db.execSQL("UPDATE sync_meta SET value='77' WHERE key='account'")
                db.execSQL("UPDATE sync_meta SET value='5000' WHERE key='clock'")
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_meta(key,value) VALUES('snapshot2/5000','900')"
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_meta(key,value) VALUES('through2/5000','900')"
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_meta(key,value) VALUES('cursor/5000','900')"
                )
                db.compileStatement(
                        "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(77,?,?,?,?,1)"
                    )
                    .use { statement ->
                        for (index in 0 until 20) {
                            val id =
                                UUID.nameUUIDFromBytes("album-$index".toByteArray()).toString()
                            val key = "album/$id/metadata"
                            albumKeys += key
                            val metadata =
                                JSONObject()
                                    .put("title", "Album $index")
                                    .put("artist", "Artist")
                                    .put("year", "")
                                    .put("cover", bigCover)
                                    .put("genre", "")
                                    .put("auto", false)
                                    .put("created", 1L)
                                    .put("updated", 2L)
                            statement.bindString(1, key)
                            statement.bindLong(2, (index + 1).toLong())
                            statement.bindString(3, writer)
                            statement.bindString(
                                4,
                                JSONObject().put("v", metadata).toString(),
                            )
                            statement.executeInsert()
                        }
                        for (index in 0 until 1_605) {
                            statement.bindString(1, "favorite/1:${1000 + index}")
                            statement.bindLong(2, (index + 100).toLong())
                            statement.bindString(3, writer)
                            statement.bindString(4, """{"v":true}""")
                            statement.executeInsert()
                        }
                    }
            }
            platform.preferences("settings").edit()
                .putBoolean(CloudSync.ENABLED_PREF_KEY, true)
                .commit()
            val app = startReady(platform).first
            try {
                val drained =
                    waitUntil(20_000) {
                        val state = app.cloudSync.state.value
                        state.phase == "ready" &&
                            state.lastSync > 0 &&
                            app.library.sync.pendingCount() == 0 &&
                            tdlib.captured.isNotEmpty()
                    }
                assertTrue(
                    "large established-room pending queue did not drain: state=${app.cloudSync.state.value} " +
                        "pending=${runBlocking { app.library.sync.pendingCount() }} captured=${tdlib.captured.size}",
                    drained,
                )
                assertEquals(0, runBlocking { app.library.sync.pendingCount() })
                assertTrue(tdlib.captured.all { it.kind == "delta" })
                val decoded = tdlib.captured.map { decodePacket(it, key) }
                val counts = decoded.map { it.getJSONArray("records").length() }
                assertTrue(counts.all { it in 1..1500 })
                assertEquals(1_625, counts.sum())
                val keys = mutableSetOf<String>()
                for (packet in decoded) {
                    val rows = packet.getJSONArray("records")
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONArray(i)
                        keys += row.getString(0)
                        if (row.getString(0) in albumKeys) {
                            val value = row.getJSONObject(3)
                            assertEquals("", value.getString("cover"))
                        }
                    }
                }
                assertEquals(1_625, keys.size)
                assertTrue(albumKeys.all { it in keys })
                assertEquals(
                    emptySet<String>(),
                    tdlib.requestTypes.filter {
                        it == "createNewSupergroupChat"
                    }.toSet(),
                )
            } finally {
                runBlocking { runCatching { app.close() }.getOrNull() }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun pendingEditDuringSendKeepsSyncingUntilNextPassDrainsAndUpdatesLastSync() {
        val (directory, tdlib, platform) = newEnvironment("mlib-cloud-pending-pass")
        val key = ByteArray(32) { (it + 31).toByte() }
        val writer = "00000000-0000-0000-0000-000000000001"
        try {
            val initial = startReady(platform).first
            runBlocking { runCatching { initial.close() }.getOrNull() }
            platform.storeSyncEncryptionKey(key)
            ServerDatabase(File(directory, "library.db")).use { db ->
                db.execSQL(
                    "UPDATE sync_meta SET value=? WHERE key='device'",
                    arrayOf<Any>(writer),
                )
                db.execSQL("UPDATE sync_meta SET value='77' WHERE key='account'")
                db.execSQL("UPDATE sync_meta SET value='100' WHERE key='clock'")
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(77,?,?,?,?,1)",
                    arrayOf<Any>("favorite/1:2000", 1L, writer, """{"v":true}"""),
                )
            }
            platform.preferences("settings").edit()
                .putBoolean(CloudSync.ENABLED_PREF_KEY, true)
                .commit()
            tdlib.onSendMessage = { index ->
                if (index == 1) {
                    ServerDatabase(File(directory, "library.db")).use { db ->
                        db.execSQL(
                            "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(77,?,?,?,?,1)",
                            arrayOf<Any>("favorite/1:2001", 500L, writer, """{"v":true}"""),
                        )
                    }
                }
            }
            val app = startReady(platform).first
            try {
                assertTrue(
                    "first sync pass did not send",
                    waitUntil(10_000) { tdlib.captured.isNotEmpty() },
                )
                runBlocking { delay(150) }
                assertEquals(1, runBlocking { app.library.sync.pendingCount() })
                assertEquals("syncing", app.cloudSync.state.value.phase)
                assertEquals(0L, app.cloudSync.state.value.lastSync)

                val drained =
                    waitUntil(15_000) {
                        val state = app.cloudSync.state.value
                        state.phase == "ready" &&
                            state.lastSync > 0 &&
                            app.library.sync.pendingCount() == 0 &&
                            tdlib.captured.size >= 2
                    }
                assertTrue(
                    "pending edit was not drained on the next pass: state=${app.cloudSync.state.value} " +
                        "pending=${runBlocking { app.library.sync.pendingCount() }} " +
                        "captured=${tdlib.captured.size}",
                    drained,
                )
                assertEquals("snapshot", tdlib.captured[0].kind)
                assertEquals("delta", tdlib.captured[1].kind)
                val delta = decodePacket(tdlib.captured[1], key)
                assertEquals("favorite/1:2001", delta.getJSONArray("records").getJSONArray(0).getString(0))
                assertTrue(app.cloudSync.state.value.lastSync > 0)
            } finally {
                tdlib.onSendMessage = null
                runBlocking { runCatching { app.close() }.getOrNull() }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun retryFromReadySignalsWorkerAndDrainsPendingEdits() {
        val (directory, tdlib, platform) = newEnvironment("mlib-cloud-retry-ready")
        val first = startReady(platform).first
        val key = ByteArray(32) { (it + 41).toByte() }
        try {
            runBlocking {
                first.cloudSync.restoreOnly(codeFor(key))
                first.cloudSync.setEnabled(true)
                first.cloudSync.connection(true)
                first.cloudSync.signal()
                assertTrue(
                    waitUntil(15_000) {
                        val state = first.cloudSync.state.value
                        state.phase == "ready" && state.lastSync > 0
                    },
                )
                val before = first.cloudSync.state.value.lastSync
                val sentBefore = tdlib.captured.size
                first.library.sync.settingsChanged(mapOf("theme" to "light"))
                assertEquals(1, first.library.sync.pendingCount())
                assertEquals("ready", first.cloudSync.state.value.phase)
                assertTrue(first.cloudSync.retry())
                assertTrue(
                    "retry from ready did not drain pending edits: state=${first.cloudSync.state.value} " +
                        "pending=${first.library.sync.pendingCount()} captured=${tdlib.captured.size}",
                    waitUntil(15_000) {
                        val state = first.cloudSync.state.value
                        state.phase == "ready" &&
                            state.lastSync > before &&
                            first.library.sync.pendingCount() == 0 &&
                            tdlib.captured.size > sentBefore
                    },
                )
                val packet = tdlib.captured.last()
                assertEquals("snapshot", packet.kind)
                val decoded = decodePacket(packet, key)
                assertEquals("light", recordValue(decoded, "setting/theme"))
            }
        } finally {
            runBlocking { runCatching { first.close() }.getOrNull() }
            directory.deleteRecursively()
        }
    }

    @Test
    fun accountZeroPendingEditsMigrateOnBindAndPushAfterEnable() {
        val (directory, tdlib, platform) = newEnvironment("mlib-cloud-account0")
        val first = startReady(platform).first
        val key = ByteArray(32) { (it + 9).toByte() }
        try {
            runBlocking {
                first.library.sync.settingsChanged(
                    mapOf("theme" to "light", "language" to "en")
                )
                assertEquals(0L, first.library.sync.account)
                assertEquals(2, first.library.sync.pendingCount())
                val beforeBind = first.library.sync.records(pending = true).map { it.key }.toSet()
                assertTrue("setting/theme" in beforeBind)
                assertTrue("setting/language" in beforeBind)

                first.cloudSync.restoreOnly(codeFor(key))
                assertEquals(77L, first.library.sync.account)
                assertEquals(2, first.library.sync.pendingCount())
                val afterBind = first.library.sync.records(pending = true).map { it.key }.toSet()
                assertTrue("setting/theme" in afterBind)
                assertTrue("setting/language" in afterBind)

                first.cloudSync.setEnabled(true)
                first.cloudSync.connection(true)
                first.cloudSync.signal()
                val synced =
                    waitUntil {
                        val state = first.cloudSync.state.value
                        state.phase == "ready" &&
                            state.lastSync > 0 &&
                            first.library.sync.pendingCount() == 0 &&
                            tdlib.captured.isNotEmpty()
                    }
                assertTrue(
                    "account0 pending edits were not pushed: state=${first.cloudSync.state.value} " +
                        "requests=${tdlib.requestTypes} captured=${tdlib.captured.size} " +
                        "pending=${first.library.sync.pendingCount()}",
                    synced,
                )
                val packet = tdlib.captured.last()
                assertEquals("snapshot", packet.kind)
                val decoded = decodePacket(packet, key)
                assertEquals("light", recordValue(decoded, "setting/theme"))
                assertEquals("en", recordValue(decoded, "setting/language"))
                assertFalse(tdlib.requestTypes.contains("createNewSupergroupChat"))
            }
        } finally {
            runBlocking { runCatching { first.close() }.getOrNull() }
            directory.deleteRecursively()
        }
    }
}
