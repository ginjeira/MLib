package app.spotygram

import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CloudSyncApiTest {
    private lateinit var directory: File
    private lateinit var config: ServerConfig
    private lateinit var provider: FakeCloudProvider
    private lateinit var api: HttpApi
    private lateinit var client: HttpClient

    private val properties =
        listOf(
            "mlib.server.data",
            "mlib.server.host",
            "mlib.server.port",
            "mlib.stream.token",
            "mlib.admin.bootstrap.token",
            "mlib.cookie.secure",
        )

    private val bootstrapToken = "cloud-sync-bootstrap-token"
    private val streamToken = "cloud-sync-stream-token"

    private class FakeHttpState : HttpState {
        override fun tracks(): List<Track> = emptyList()
        override fun telegramReady(): Boolean = false
        override suspend fun acquire(trackId: String): MediaCache.AcquireResult =
            MediaCache.AcquireResult.Unavailable
        override fun release(entry: MediaCache.Entry) {}
    }

    class FakeCloudRuntime(override val profileId: Long) : OnboardingRuntime {
        @Volatile var auth: AuthState = AuthState("authorizationStateReady")
        @Volatile var account = TelegramAccount(1000 + profileId, "user$profileId")
        @Volatile var status = CloudSyncStatus(
            enabled = false,
            keyConfigured = false,
            phase = "key_required",
            lastSync = null,
            pending = 0,
            error = null,
            restoreOnly = false,
        )
        @Volatile var createResult: CloudSyncResult? = null
        @Volatile var importResult: CloudSyncResult? = null
        @Volatile var enableResult: CloudSyncResult? = null
        @Volatile var retryResult: CloudSyncResult? = null
        @Volatile var restoreResult: CloudSyncRestoreResult = CloudSyncRestoreResult.Restored
        val restoreCodes = mutableListOf<String>()
        val importedCodes = mutableListOf<String>()
        var acceptedCode: String? = null
        val createCalls = AtomicInteger()
        val importCalls = AtomicInteger()
        val enableCalls = AtomicInteger()
        val retryCalls = AtomicInteger()
        val disableCalls = AtomicInteger()

        override suspend fun open() {}
        override suspend fun close() {}
        override fun telegramAuthState(): AuthState? = auth
        override suspend fun startTelegram(): TelegramActionResult =
            TelegramActionResult(auth = auth, account = account)
        override suspend fun ensureTelegramReady(): TelegramActionResult =
            TelegramActionResult(
                auth = auth,
                account = if (auth.type == "authorizationStateReady") account else null,
            )
        override suspend fun submitTelegram(
            value: String,
            expected: AuthState,
            input: TelegramInput,
        ): TelegramActionResult = TelegramActionResult(auth = auth)
        override suspend fun resendTelegramCode(): TelegramActionResult =
            TelegramActionResult(auth = auth)
        override suspend fun requestQrTelegram(): TelegramActionResult =
            TelegramActionResult(auth = auth)
        override suspend fun cancelQrToPhone(): TelegramActionResult =
            TelegramActionResult(auth = auth)
        override suspend fun logoutTelegram(): TelegramActionResult =
            TelegramActionResult(auth = AuthState("authorizationStateClosed"))
        override suspend fun telegramAccount(): TelegramAccount? =
            if (auth.type == "authorizationStateReady") account else null
        override suspend fun checkBot(username: String) = BotCheckResult("present", username)
        override suspend fun startBot(username: String) = BotStartResult("present")
        override suspend fun listChats(query: String): List<ChatInfo> = emptyList()
        override suspend fun inspectChat(chatId: Long): ChatInfo? = null
        override suspend fun applySources(selected: List<ChatInfo>, deselected: List<Long>) {}
        override suspend fun indexSources(
            progress: (processed: Int, total: Int, currentTitle: String?) -> Unit,
        ) {
            progress(0, 0, null)
        }

        override fun cloudSyncAvailable(): Boolean = true

        override suspend fun cloudSyncStatus(): CloudSyncStatus = status

        override suspend fun createCloudSyncRecoveryCode(): CloudSyncResult {
            createCalls.incrementAndGet()
            createResult?.let { return it }
            if (status.keyConfigured) return CloudSyncResult.KeyExists
            val code =
                Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(ByteArray(32) { (it + profileId + 1).toByte() })
            acceptedCode = code
            status =
                status.copy(
                    enabled = true,
                    keyConfigured = true,
                    phase = "offline",
                    restoreOnly = false,
                )
            return CloudSyncResult.Ok(recoveryCode = code)
        }

        override suspend fun importCloudSyncRecoveryCode(recoveryCode: String): CloudSyncResult {
            importCalls.incrementAndGet()
            importedCodes += recoveryCode
            importResult?.let { return it }
            val normalized = recoveryCode.filterNot { it.isWhitespace() }
            val decoded =
                runCatching { Base64.getUrlDecoder().decode(normalized) }.getOrNull()
                    ?: return CloudSyncResult.InvalidCode
            if (decoded.size != 32) return CloudSyncResult.InvalidCode
            if (acceptedCode != null && acceptedCode != normalized) {
                return CloudSyncResult.KeyConflict
            }
            if (acceptedCode == null && status.keyConfigured) return CloudSyncResult.KeyConflict
            acceptedCode = normalized
            status =
                status.copy(
                    enabled = true,
                    keyConfigured = true,
                    phase = "offline",
                    restoreOnly = false,
                )
            return CloudSyncResult.Ok()
        }

        override suspend fun enableCloudSync(): CloudSyncResult {
            enableCalls.incrementAndGet()
            enableResult?.let { return it }
            if (!status.keyConfigured) return CloudSyncResult.KeyRequired
            if (auth.type != "authorizationStateReady") return CloudSyncResult.TelegramRequired
            status =
                status.copy(
                    enabled = true,
                    phase = "offline",
                    restoreOnly = false,
                )
            return CloudSyncResult.Ok()
        }

        override suspend fun retryCloudSync(): CloudSyncResult {
            retryCalls.incrementAndGet()
            retryResult?.let { return it }
            if (!status.keyConfigured) return CloudSyncResult.KeyRequired
            if (!status.enabled || status.restoreOnly) return CloudSyncResult.Disabled
            return CloudSyncResult.Ok()
        }

        override suspend fun disableCloudSync(): CloudSyncResult {
            disableCalls.incrementAndGet()
            status = status.copy(enabled = false, phase = "disabled", restoreOnly = false)
            return CloudSyncResult.Ok()
        }

        override suspend fun restoreCloudSync(recoveryCode: String): CloudSyncRestoreResult {
            restoreCodes += recoveryCode
            val result = restoreResult
            if (result is CloudSyncRestoreResult.Restored) {
                status =
                    status.copy(
                        enabled = false,
                        keyConfigured = true,
                        phase = "disabled",
                        restoreOnly = true,
                    )
            }
            return result
        }
    }

    class FakeCloudProvider(
        override val cloudSyncRestoreSupported: Boolean = true,
    ) : OnboardingRuntimeProvider {
        val runtimes = ConcurrentHashMap<Long, FakeCloudRuntime>()
        val withRuntimeCalls = AtomicInteger()
        val creationCount = AtomicInteger()
        @Volatile var activeProfile: Long? = null

        fun runtime(profileId: Long): FakeCloudRuntime =
            runtimes.computeIfAbsent(profileId) { FakeCloudRuntime(it) }

        override fun peekRuntime(profileId: Long): OnboardingRuntime? =
            if (activeProfile == profileId) runtimes[profileId] else null

        override suspend fun <T> withRuntime(
            profileId: Long,
            block: suspend (OnboardingRuntime) -> T,
        ): T {
            withRuntimeCalls.incrementAndGet()
            val runtime = runtime(profileId)
            if (activeProfile != profileId) creationCount.incrementAndGet()
            activeProfile = profileId
            return block(runtime)
        }
    }

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("mlib-cloud-api").toFile()
        System.setProperty("mlib.server.data", directory.absolutePath)
        System.setProperty("mlib.server.host", "127.0.0.1")
        System.setProperty("mlib.server.port", "0")
        System.setProperty("mlib.stream.token", streamToken)
        System.setProperty("mlib.admin.bootstrap.token", bootstrapToken)
        System.setProperty("mlib.cookie.secure", "false")
        config = ServerConfig()
        provider = FakeCloudProvider()
        api = HttpApi(config, FakeHttpState(), runtimeProvider = provider)
        api.start()
        client =
            HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build()
    }

    @After
    fun tearDown() {
        if (::api.isInitialized) api.stop()
        properties.forEach(System::clearProperty)
        if (::directory.isInitialized) directory.deleteRecursively()
    }

    private val base: String get() = "http://127.0.0.1:${api.boundPort()}"

    private fun request(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
        csrf: String? = null,
        authorization: String? = null,
        contentType: String? = "application/json",
    ): HttpResponse<ByteArray> {
        val builder =
            HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
        authorization?.let { builder.header("Authorization", it) }
        cookie?.let { builder.header("Cookie", it) }
        csrf?.let { builder.header("X-CSRF-Token", it) }
        if (contentType != null && body != null) builder.header("Content-Type", contentType)
        val publisher =
            if (body != null) HttpRequest.BodyPublishers.ofString(body)
            else HttpRequest.BodyPublishers.noBody()
        builder.method(method, publisher)
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun post(
        path: String,
        payload: JSONObject = JSONObject(),
        cookie: String?,
        csrf: String?,
    ): HttpResponse<ByteArray> =
        request(
            path,
            method = "POST",
            body = payload.toString(),
            cookie = cookie,
            csrf = csrf,
        )

    private fun errorCode(response: HttpResponse<ByteArray>): String =
        JSONObject(String(response.body())).getJSONObject("error").getString("code")

    private fun json(response: HttpResponse<ByteArray>): JSONObject {
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""))
        return JSONObject(String(response.body()))
    }

    private data class Session(val cookie: String, val csrf: String, val profileId: Long)

    private fun sessionCookie(response: HttpResponse<ByteArray>): String =
        response
            .headers()
            .allValues("Set-Cookie")
            .first { it.startsWith("mlib_session=") }
            .substringBefore(';')

    private fun bootstrap(): Session {
        val response =
            post(
                "/api/auth/bootstrap",
                JSONObject()
                    .put("token", bootstrapToken)
                    .put("username", "admin")
                    .put("displayName", "Administrator")
                    .put("password", "correct horse battery"),
                cookie = null,
                csrf = null,
            )
        assertEquals(200, response.statusCode())
        val body = JSONObject(String(response.body()))
        return Session(
            sessionCookie(response),
            body.getString("csrfToken"),
            body.getJSONObject("profile").getLong("id"),
        )
    }

    private fun createListener(admin: Session, username: String): Session {
        val created =
            post(
                "/api/admin/accounts",
                JSONObject().put("username", username).put("displayName", username),
                cookie = admin.cookie,
                csrf = admin.csrf,
            )
        assertEquals(201, created.statusCode())
        val invite =
            JSONObject(String(created.body())).getJSONObject("invite").getString("token")
        val accepted =
            post(
                "/api/auth/invite/accept",
                JSONObject()
                    .put("token", invite)
                    .put("password", "listener-password"),
                cookie = null,
                csrf = null,
            )
        assertEquals(200, accepted.statusCode())
        val body = JSONObject(String(accepted.body()))
        return Session(
            sessionCookie(accepted),
            body.getString("csrfToken"),
            body.getJSONObject("profile").getLong("id"),
        )
    }

    private fun markProfile(
        profileId: Long,
        state: String = ServerAuthSchema.STATE_READY,
        linked: Boolean = true,
    ) {
        val now = System.currentTimeMillis()
        ServerDatabase(config.serverDbFile).use { db ->
            db.execSQL(
                "UPDATE server_profiles SET setup_state=?, telegram_linked_at=?, ready_at=? WHERE id=?",
                arrayOf<Any?>(state, if (linked) now else null, if (state == "ready") now else null, profileId),
            )
        }
    }

    private fun setCloudRow(
        profileId: Long,
        mode: String,
        state: String,
        message: String? = null,
    ) {
        ServerDatabase(config.serverDbFile).use { db ->
            db.execSQL(
                "UPDATE server_profiles SET cloud_sync_mode=?, cloud_sync_state=?, cloud_sync_message=? WHERE id=?",
                arrayOf<Any?>(mode, state, message, profileId),
            )
        }
    }

    private fun cloudRow(profileId: Long): Triple<String, String, String?> =
        ServerDatabase(config.serverDbFile).use { db ->
            db.rawQuery(
                "SELECT cloud_sync_mode,cloud_sync_state,cloud_sync_message FROM server_profiles WHERE id=?",
                arrayOf(profileId.toString()),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                Triple(
                    cursor.getString(0),
                    cursor.getString(1),
                    cursor.getString(2).takeIf { it.isNotEmpty() },
                )
            }
        }

    private fun validCode(seed: Int): String =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(ByteArray(32) { (it + seed).toByte() })

    private fun writeKeyFile(profileId: Long, key: ByteArray) {
        val root = config.profileRoot(profileId)
        root.mkdirs()
        File(root, "sync.key").writeText(Base64.getEncoder().encodeToString(key))
    }

    @Test
    fun authCsrfSetupGateAndBearerReadOnlyArePreserved() {
        val admin = bootstrap()
        val incomplete = createListener(admin, "incomplete")
        markProfile(admin.profileId)
        assertEquals(403, request("/api/library/cloud-sync/status", cookie = incomplete.cookie).statusCode())
        assertEquals(
            "setup_required",
            errorCode(request("/api/library/cloud-sync/status", cookie = incomplete.cookie)),
        )

        val anonymous = request("/api/library/cloud-sync/status")
        assertEquals(401, anonymous.statusCode())
        assertEquals("unauthorized", errorCode(anonymous))
        assertEquals(401, request("/api/library/cloud-sync/status", authorization = "Bearer wrong").statusCode())
        val bearer = request("/api/library/cloud-sync/status", authorization = "Bearer $streamToken")
        assertEquals(200, bearer.statusCode())
        val bearerJson = json(bearer)
        assertEquals("false", bearerJson.getBoolean("active").toString())
        assertTrue(bearerJson.getBoolean("available"))
        assertFalse(bearerJson.has("recoveryCode"))

        val writes =
            listOf(
                "/api/library/cloud-sync/recovery-code",
                "/api/library/cloud-sync/import",
                "/api/library/cloud-sync/enable",
                "/api/library/cloud-sync/retry",
                "/api/onboarding/cloud-sync/enable",
            )
        for (path in writes) {
            val anonymousWrite = post(path, JSONObject(), cookie = null, csrf = null)
            assertEquals("anonymous $path", 401, anonymousWrite.statusCode())
            assertEquals("unauthenticated", errorCode(anonymousWrite))
            val missingCsrf = post(path, JSONObject(), admin.cookie, null)
            assertEquals("missing csrf $path", 403, missingCsrf.statusCode())
            assertEquals("csrf_invalid", errorCode(missingCsrf))
            val wrongCsrf = post(path, JSONObject(), admin.cookie, "wrong")
            assertEquals("wrong csrf $path", 403, wrongCsrf.statusCode())
            assertEquals("csrf_invalid", errorCode(wrongCsrf))
            val bearerWrite =
                request(
                    path,
                    method = "POST",
                    body = "{}",
                    authorization = "Bearer $streamToken",
                )
            assertEquals("bearer write $path", 401, bearerWrite.statusCode())
            assertEquals("unauthenticated", errorCode(bearerWrite))
        }
        val incompleteWrite =
            post("/api/library/cloud-sync/recovery-code", JSONObject(), incomplete.cookie, incomplete.csrf)
        assertEquals(403, incompleteWrite.statusCode())
        assertEquals("setup_required", errorCode(incompleteWrite))
        assertEquals(0, provider.withRuntimeCalls.get())
        assertEquals(0, provider.creationCount.get())
    }

    @Test
    fun statusUsesPersistedFallbackWithoutCreatingOrSwitchingRuntime() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val initial = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertTrue(initial.getBoolean("available"))
        assertFalse(initial.getBoolean("enabled"))
        assertFalse(initial.getBoolean("keyConfigured"))
        assertEquals("key_required", initial.getString("phase"))
        assertTrue(initial.isNull("lastSync"))
        assertEquals(0, initial.getInt("pending"))
        assertTrue(initial.isNull("error"))
        assertFalse(initial.getBoolean("restoreOnly"))
        assertFalse(initial.getBoolean("active"))
        assertEquals(0, provider.withRuntimeCalls.get())
        assertEquals(0, provider.creationCount.get())

        writeKeyFile(admin.profileId, ByteArray(32) { (it + 1).toByte() })
        setCloudRow(admin.profileId, "enabled", "enabled")
        val enabled = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertTrue(enabled.getBoolean("keyConfigured"))
        assertTrue(enabled.getBoolean("enabled"))
        assertEquals("offline", enabled.getString("phase"))
        assertFalse(enabled.getBoolean("restoreOnly"))
        assertFalse(enabled.getBoolean("active"))

        setCloudRow(admin.profileId, "restore", "restored")
        val restored = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertFalse(restored.getBoolean("enabled"))
        assertEquals("disabled", restored.getString("phase"))
        assertTrue(restored.getBoolean("restoreOnly"))

        setCloudRow(admin.profileId, "skip", "none")
        val skipped = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertTrue(skipped.getBoolean("keyConfigured"))
        assertFalse(skipped.getBoolean("enabled"))
        assertEquals("disabled", skipped.getString("phase"))
        assertFalse(skipped.getBoolean("restoreOnly"))

        setCloudRow(admin.profileId, "restore", "error", "boom /tmp/secret/sync.key")
        val failed = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertEquals("error", failed.getString("phase"))
        assertEquals("Cloud sync failed.", failed.getString("error"))
        assertFalse(failed.toString().contains("/tmp/secret"))
        assertFalse(failed.toString().contains("sync.key"))

        val listener = createListener(admin, "listener")
        markProfile(listener.profileId)
        provider.activeProfile = listener.profileId
        val listenerRuntime = provider.runtime(listener.profileId)
        listenerRuntime.status =
            CloudSyncStatus(
                enabled = true,
                keyConfigured = true,
                phase = "ready",
                lastSync = 1234L,
                pending = 3,
                restoreOnly = false,
            )
        val before = provider.withRuntimeCalls.get()
        val activeListener = json(request("/api/library/cloud-sync/status", cookie = listener.cookie))
        assertTrue(activeListener.getBoolean("active"))
        assertTrue(activeListener.getBoolean("enabled"))
        assertTrue(activeListener.getBoolean("keyConfigured"))
        assertEquals("ready", activeListener.getString("phase"))
        assertEquals(1234L, activeListener.getLong("lastSync"))
        assertEquals(3, activeListener.getInt("pending"))
        val adminStillInactive = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertFalse(adminStillInactive.getBoolean("active"))
        assertEquals(listener.profileId, provider.activeProfile)
        assertEquals(before, provider.withRuntimeCalls.get())
    }

    @Test
    fun inactiveStatusReadsSafePendingCountFromReadOnlyLibraryDatabase() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val root = config.profileRoot(admin.profileId).apply { mkdirs() }
        ServerDatabase(File(root, "library.db")).use { db ->
            db.execSQL("CREATE TABLE sync_meta(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
            db.execSQL(
                "CREATE TABLE sync_values(account INTEGER NOT NULL,key TEXT NOT NULL,clock INTEGER NOT NULL,writer TEXT NOT NULL,value TEXT NOT NULL,pending INTEGER NOT NULL DEFAULT 1,PRIMARY KEY(account,key))"
            )
            db.execSQL("INSERT INTO sync_meta(key,value) VALUES('account','77')")
            db.execSQL("INSERT INTO sync_values(account,key,clock,writer,value,pending) VALUES(77,'a',1,'w','{}',1)")
            db.execSQL("INSERT INTO sync_values(account,key,clock,writer,value,pending) VALUES(0,'b',1,'w','{}',1)")
            db.execSQL("INSERT INTO sync_values(account,key,clock,writer,value,pending) VALUES(77,'c',1,'w','{}',0)")
        }
        val status = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertEquals(2, status.getInt("pending"))
        assertEquals(0, provider.withRuntimeCalls.get())
    }

    @Test
    fun createRecoveryCodeReturnsOnceThenConflictsWithoutPersistingOrEchoing() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val runtime = provider.runtime(admin.profileId)
        val created =
            post("/api/library/cloud-sync/recovery-code", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(String(created.body()), 201, created.statusCode())
        val body = json(created)
        val code = body.getString("recoveryCode")
        assertTrue(code.isNotBlank())
        val status = body.getJSONObject("status")
        assertTrue(status.getBoolean("enabled"))
        assertTrue(status.getBoolean("keyConfigured"))
        assertEquals("offline", status.getString("phase"))
        assertFalse(status.getBoolean("restoreOnly"))
        assertFalse(status.has("recoveryCode"))
        assertFalse(status.toString().contains(code))
        assertEquals(1, runtime.createCalls.get())
        assertEquals(Triple("enabled", "enabled", null), cloudRow(admin.profileId))
        val rawDb = config.serverDbFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawDb.contains(code))
        val statusAfter = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertFalse(statusAfter.toString().contains(code))
        assertTrue(statusAfter.getBoolean("active"))

        val second =
            post("/api/library/cloud-sync/recovery-code", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, second.statusCode())
        assertEquals("recovery_key_exists", errorCode(second))
        assertFalse(String(second.body()).contains(code))
        assertFalse(JSONObject(String(second.body())).has("recoveryCode"))
        assertEquals(2, runtime.createCalls.get())
    }

    @Test
    fun importNormalizesValidatesConflictsAndNeverEchoesCode() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val runtime = provider.runtime(admin.profileId)
        val code = validCode(5)
        val first =
            post(
                "/api/library/cloud-sync/import",
                JSONObject().put("recoveryCode", code),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(200, first.statusCode())
        val firstJson = json(first)
        assertFalse(firstJson.has("recoveryCode"))
        assertFalse(firstJson.toString().contains(code))
        assertTrue(firstJson.getJSONObject("status").getBoolean("enabled"))
        assertTrue(firstJson.getJSONObject("status").getBoolean("keyConfigured"))
        assertEquals(Triple("enabled", "enabled", null), cloudRow(admin.profileId))
        assertEquals(code, runtime.importedCodes.last())
        assertEquals(code, runtime.acceptedCode)

        val spaced = code.chunked(8).joinToString(" ")
        val same =
            post(
                "/api/library/cloud-sync/import",
                JSONObject().put("recoveryCode", spaced),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(200, same.statusCode())
        assertFalse(String(same.body()).contains(code))
        assertEquals(2, runtime.importCalls.get())

        val other = validCode(9)
        val conflict =
            post(
                "/api/library/cloud-sync/import",
                JSONObject().put("recoveryCode", other),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(409, conflict.statusCode())
        assertEquals("recovery_key_conflict", errorCode(conflict))
        assertFalse(String(conflict.body()).contains(other))
        assertEquals(code, runtime.acceptedCode)

        val malformed =
            post(
                "/api/library/cloud-sync/import",
                JSONObject().put("recoveryCode", "NOT-A-VALID-CODE"),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(400, malformed.statusCode())
        assertEquals("invalid_recovery_code", errorCode(malformed))
        assertFalse(String(malformed.body()).contains("NOT-A-VALID-CODE"))
        val blank =
            post(
                "/api/library/cloud-sync/import",
                JSONObject().put("recoveryCode", "   "),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(400, blank.statusCode())
        assertEquals("invalid_recovery_code", errorCode(blank))
        val missing =
            post("/api/library/cloud-sync/import", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(400, missing.statusCode())
        assertEquals("invalid_recovery_code", errorCode(missing))
        val rawDb = config.serverDbFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawDb.contains(code))
        assertFalse(rawDb.contains(other))
    }

    @Test
    fun enableRequiresKeyAndTelegramAndClearsRestoreOnly() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val runtime = provider.runtime(admin.profileId)
        setCloudRow(admin.profileId, "restore", "restored")
        runtime.status =
            CloudSyncStatus(
                enabled = false,
                keyConfigured = false,
                phase = "key_required",
                restoreOnly = true,
            )
        val noKey =
            post("/api/library/cloud-sync/enable", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, noKey.statusCode())
        assertEquals("sync_key_required", errorCode(noKey))

        runtime.status =
            CloudSyncStatus(
                enabled = false,
                keyConfigured = true,
                phase = "disabled",
                restoreOnly = true,
            )
        val enabled =
            post("/api/library/cloud-sync/enable", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(200, enabled.statusCode())
        val status = json(enabled).getJSONObject("status")
        assertTrue(status.getBoolean("enabled"))
        assertTrue(status.getBoolean("keyConfigured"))
        assertFalse(status.getBoolean("restoreOnly"))
        assertEquals("offline", status.getString("phase"))
        assertEquals(Triple("enabled", "enabled", null), cloudRow(admin.profileId))
        assertEquals(2, runtime.enableCalls.get())

        setCloudRow(admin.profileId, "restore", "restored")
        runtime.status = runtime.status.copy(enabled = false, restoreOnly = true)
        runtime.auth = AuthState("authorizationStateWaitPhoneNumber")
        val notReady =
            post("/api/library/cloud-sync/enable", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, notReady.statusCode())
        assertEquals("telegram_required", errorCode(notReady))
        assertEquals(Triple("restore", "restored", null), cloudRow(admin.profileId))

        markProfile(admin.profileId, linked = false)
        runtime.auth = AuthState("authorizationStateReady")
        val unlinked =
            post("/api/library/cloud-sync/enable", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, unlinked.statusCode())
        assertEquals("telegram_required", errorCode(unlinked))
    }

    @Test
    fun retryRequiresKeyEnabledAndMapsFloodAndSafeErrors() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val runtime = provider.runtime(admin.profileId)
        runtime.status = CloudSyncStatus(enabled = true, keyConfigured = false, phase = "key_required")
        setCloudRow(admin.profileId, "enabled", "enabled")
        val noKey =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, noKey.statusCode())
        assertEquals("sync_key_required", errorCode(noKey))

        runtime.status =
            CloudSyncStatus(
                enabled = false,
                keyConfigured = true,
                phase = "disabled",
                restoreOnly = true,
            )
        setCloudRow(admin.profileId, "restore", "restored")
        val disabled =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, disabled.statusCode())
        assertEquals("sync_disabled", errorCode(disabled))

        runtime.retryResult = CloudSyncResult.Ok()
        val disabledByMode =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, disabledByMode.statusCode())
        assertEquals("sync_disabled", errorCode(disabledByMode))
        runtime.retryResult = null

        runtime.status =
            CloudSyncStatus(enabled = true, keyConfigured = true, phase = "error", error = "x")
        setCloudRow(admin.profileId, "enabled", "enabled")
        val retried =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(200, retried.statusCode())
        assertEquals("error", json(retried).getJSONObject("status").getString("phase"))

        runtime.retryResult = CloudSyncResult.FloodWait(9)
        val flood =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(429, flood.statusCode())
        assertEquals("flood_wait", errorCode(flood))
        assertEquals("9", flood.headers().firstValue("Retry-After").orElse(""))
        assertEquals("no-store", flood.headers().firstValue("Cache-Control").orElse(""))

        runtime.retryResult = CloudSyncResult.RateLimited(4)
        val limited =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(429, limited.statusCode())
        assertEquals("rate_limited", errorCode(limited))
        assertEquals("4", limited.headers().firstValue("Retry-After").orElse(""))

        runtime.retryResult = CloudSyncResult.Failed("raw /tmp/secret sync.key")
        val failed =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(422, failed.statusCode())
        assertEquals("cloud_sync_failed", errorCode(failed))
        assertFalse(String(failed.body()).contains("/tmp/secret"))
        assertFalse(String(failed.body()).contains("sync.key"))
    }

    @Test
    fun retrySignalsReadyProfileWithPendingAndPreservesStatusCounts() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val runtime = provider.runtime(admin.profileId)
        setCloudRow(admin.profileId, "enabled", "enabled")
        runtime.status =
            CloudSyncStatus(
                enabled = true,
                keyConfigured = true,
                phase = "ready",
                lastSync = 1234L,
                pending = 5,
                restoreOnly = false,
            )

        val retried =
            post("/api/library/cloud-sync/retry", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(200, retried.statusCode())
        assertEquals(1, runtime.retryCalls.get())
        val status = json(retried).getJSONObject("status")
        assertTrue(status.getBoolean("enabled"))
        assertTrue(status.getBoolean("keyConfigured"))
        assertEquals("ready", status.getString("phase"))
        assertEquals(1234L, status.getLong("lastSync"))
        assertEquals(5, status.getInt("pending"))

        val current = json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertTrue(current.getBoolean("active"))
        assertEquals("ready", current.getString("phase"))
        assertEquals(5, current.getInt("pending"))
        assertEquals(1234L, current.getLong("lastSync"))
    }

    @Test
    fun onboardingRestorePersistsRestoreOnlyAndEnableWorksWhilePendingSources() {
        val admin = bootstrap()
        markProfile(admin.profileId, state = ServerAuthSchema.STATE_PENDING_SOURCES, linked = true)
        val runtime = provider.runtime(admin.profileId)
        val code = validCode(11)
        val restored =
            post(
                "/api/onboarding/cloud-sync",
                JSONObject().put("mode", "restore").put("recoveryCode", code),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(200, restored.statusCode())
        assertEquals(listOf(code), runtime.restoreCodes)
        val restoredJson = json(restored)
        assertFalse(restoredJson.toString().contains(code))
        val cloud = restoredJson.getJSONObject("cloudsync")
        assertEquals("restored", cloud.getString("state"))
        assertFalse(cloud.getBoolean("enabled"))
        assertTrue(cloud.getBoolean("keyConfigured"))
        assertEquals("disabled", cloud.getString("phase"))
        assertTrue(cloud.getBoolean("restoreOnly"))
        assertTrue(cloud.isNull("lastSync"))
        assertTrue(cloud.isNull("error"))
        assertEquals(0, cloud.getInt("pending"))
        assertEquals(Triple("restore", "restored", null), cloudRow(admin.profileId))

        val missingCsrf =
            post("/api/onboarding/cloud-sync/enable", JSONObject(), admin.cookie, null)
        assertEquals(403, missingCsrf.statusCode())
        assertEquals("csrf_invalid", errorCode(missingCsrf))
        val enabled =
            post("/api/onboarding/cloud-sync/enable", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(200, enabled.statusCode())
        val enabledJson = json(enabled)
        assertEquals("pending_sources", enabledJson.getString("state"))
        val cloudEnabled = enabledJson.getJSONObject("cloudsync")
        assertEquals("enabled", cloudEnabled.getString("state"))
        assertTrue(cloudEnabled.getBoolean("enabled"))
        assertTrue(cloudEnabled.getBoolean("keyConfigured"))
        assertEquals("offline", cloudEnabled.getString("phase"))
        assertFalse(cloudEnabled.getBoolean("restoreOnly"))
        assertEquals(Triple("enabled", "enabled", null), cloudRow(admin.profileId))

        val skipped =
            post(
                "/api/onboarding/cloud-sync",
                JSONObject().put("mode", "skip"),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(200, skipped.statusCode())
        val skippedCloud = json(skipped).getJSONObject("cloudsync")
        assertEquals("none", skippedCloud.getString("state"))
        assertEquals(Triple("skip", "none", null), cloudRow(admin.profileId))
        assertEquals(1, runtime.disableCalls.get())
    }

    @Test
    fun activeStatusAndErrorsNeverLeakRawMessagesPathsOrSecrets() {
        val admin = bootstrap()
        markProfile(admin.profileId)
        val runtime = provider.runtime(admin.profileId)
        provider.activeProfile = admin.profileId
        setCloudRow(admin.profileId, "enabled", "enabled")
        runtime.status =
            CloudSyncStatus(
                enabled = true,
                keyConfigured = true,
                phase = "error",
                lastSync = 0L,
                pending = 2,
                error = "failure at /home/user/profiles/1/sync.key MLib sync key secret",
                restoreOnly = false,
            )
        val status =
            json(request("/api/library/cloud-sync/status", cookie = admin.cookie))
        assertEquals("error", status.getString("phase"))
        val error = status.getString("error")
        assertTrue(error.isNotBlank())
        assertFalse(status.toString().contains("/home/user"))
        assertFalse(status.toString().contains("sync.key"))
        assertFalse(status.toString().contains("secret"))
        assertTrue(status.isNull("lastSync"))
        assertEquals(2, status.getInt("pending"))

        runtime.createResult = CloudSyncResult.Unavailable("raw /tmp/secret")
        val unavailable =
            post("/api/library/cloud-sync/recovery-code", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(409, unavailable.statusCode())
        assertEquals("cloud_sync_unavailable", errorCode(unavailable))
        assertFalse(String(unavailable.body()).contains("/tmp/secret"))

        runtime.createResult = CloudSyncResult.Failed("raw /tmp/secret")
        val failed =
            post("/api/library/cloud-sync/recovery-code", JSONObject(), admin.cookie, admin.csrf)
        assertEquals(422, failed.statusCode())
        assertEquals("cloud_sync_failed", errorCode(failed))
        assertFalse(String(failed.body()).contains("/tmp/secret"))
    }

    @Test
    fun crossProfileCloudSyncWritesStayIsolatedToSessionProfile() {
        val admin = bootstrap()
        val listener = createListener(admin, "other")
        markProfile(admin.profileId)
        markProfile(listener.profileId)
        val adminRuntime = provider.runtime(admin.profileId)
        val listenerRuntime = provider.runtime(listener.profileId)
        val adminCode = validCode(21)
        val imported =
            post(
                "/api/library/cloud-sync/import",
                JSONObject()
                    .put("recoveryCode", adminCode)
                    .put("profile_id", listener.profileId),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(200, imported.statusCode())
        assertEquals(adminCode, adminRuntime.acceptedCode)
        assertNull(listenerRuntime.acceptedCode)
        assertEquals(Triple("enabled", "enabled", null), cloudRow(admin.profileId))
        assertEquals(Triple("skip", "none", null), cloudRow(listener.profileId))
        assertTrue(File(config.profileRoot(admin.profileId), "sync.key").exists() == false)

        val listenerStatus =
            json(request("/api/library/cloud-sync/status?profile_id=${admin.profileId}", cookie = listener.cookie))
        assertFalse(listenerStatus.getBoolean("keyConfigured"))
        assertEquals("key_required", listenerStatus.getString("phase"))
        assertFalse(listenerStatus.getBoolean("active"))
        assertEquals(admin.profileId, provider.activeProfile)
    }
}
