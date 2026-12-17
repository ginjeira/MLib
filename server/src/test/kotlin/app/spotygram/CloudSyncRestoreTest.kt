package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncRestoreTest {
    private val property = "mlib.server.data"
    private val previous = System.getProperty(property)

    @After
    fun restore() {
        if (previous == null) System.clearProperty(property)
        else System.setProperty(property, previous)
    }

    private class FakeTdClient : TdClient {
        val requests = CopyOnWriteArrayList<String>()
        private val queue = ConcurrentLinkedQueue<String>()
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
            requests += type
            val response =
                when (type) {
                    "getMe" ->
                        JSONObject().put("@type", "user").put("id", userId).put("username", "tester")
                    "getAuthorizationState" ->
                        JSONObject().put("@type", "authorizationStateReady")
                    "loadChats" ->
                        JSONObject().put("@type", "error").put("code", 404).put("message", "Not Found")
                    "searchChatsOnServer" ->
                        JSONObject().put("chat_ids", org.json.JSONArray().put(room))
                    "getChat" ->
                        JSONObject()
                            .put("id", room)
                            .put("title", "mlib-restore01")
                            .put(
                                "type",
                                JSONObject()
                                    .put("@type", "chatTypeSupergroup")
                                    .put("is_channel", true)
                                    .put("supergroup_id", groupId),
                            )
                    "getSupergroup" ->
                        JSONObject()
                            .put("@type", "supergroup")
                            .put("status", JSONObject().put("@type", "chatMemberStatusCreator"))
                    "getSupergroupFullInfo" ->
                        JSONObject()
                            .put("@type", "supergroupFullInfo")
                            .put("description", description)
                    "getChatHistory" ->
                        JSONObject().put("messages", org.json.JSONArray())
                    "getChatMember" ->
                        JSONObject()
                            .put("status", JSONObject().put("@type", "chatMemberStatusCreator"))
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
                Thread.sleep(5)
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
        private val text = ServerText()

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
                val old = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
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
        private val syncKeyFile = File(filesDir, "sync.key")
        override fun syncEncryptionKey(): ByteArray? =
            if (!syncKeyFile.isFile) null
            else Base64.getDecoder().decode(syncKeyFile.readText().trim())
        override fun storeSyncEncryptionKey(key: ByteArray) {
            syncKeyFile.writeText(Base64.getEncoder().encodeToString(key))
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

    @Test
    fun restoreOnlyDiscoversExistingChannelAndNeverCreatesOrSendsOutbound() = runBlocking {
        val directory = Files.createTempDirectory("mlib-cloud-restore").toFile()
        System.setProperty(property, directory.absolutePath)
        val tdlib = FakeTdClient()
        val platform = FakePlatform(directory, tdlib)
        platform.preferences("settings").edit().putBoolean("telegram_connected", true).commit()
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        try {
            app.start()
            app.awaitLibrary()
            val ready =
                withTimeoutOrNull(10_000) {
                    app.telegram.auth.first { it.type == "authorizationStateReady" }
                }
            assertTrue("Telegram did not reach ready", ready != null)
            val key = ByteArray(32) { (it + 3).toByte() }
            val code = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
            app.cloudSync.restoreOnly(code)
            assertEquals("ready", app.cloudSync.state.value.phase)
            assertFalse(tdlib.requests.any { it == "createNewSupergroupChat" })
            assertFalse(tdlib.requests.any { it == "sendMessage" })
            assertFalse(tdlib.requests.any { it == "deleteMessages" })
            assertFalse(tdlib.requests.any { it == "sendBotStartMessage" })
            assertTrue(tdlib.requests.contains("getChatHistory"))
            assertTrue(tdlib.requests.contains("getSupergroupFullInfo"))
            // The imported key is stored in the profile's sync.key, not returned anywhere.
            assertTrue(platform.syncEncryptionKey()!!.contentEquals(key))
        } finally {
            runCatching { app.close() }
            directory.deleteRecursively()
        }
    }
}
