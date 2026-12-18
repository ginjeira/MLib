package app.spotygram

import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OnboardingApiTest {
    private lateinit var directory: File
    private lateinit var config: ServerConfig
    private lateinit var state: FakeGateState
    private lateinit var provider: FakeProvider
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

    private val bootstrapToken = "onboarding-bootstrap-token"

    class FakeGateState : HttpState {
        val tracksByProfile = ConcurrentHashMap<Long, List<Track>>()
        val readyByProfile = ConcurrentHashMap<Long, Boolean>()
        val acquireByProfile = ConcurrentHashMap<Long, suspend (String) -> MediaCache.AcquireResult>()
        val tracksCalls = AtomicInteger()
        val readyCalls = AtomicInteger()
        val acquireCalls = AtomicInteger()
        val releaseCalls = AtomicInteger()
        val releasedProfiles = mutableListOf<Long>()

        override fun tracks(): List<Track> = tracksByProfile[1].orEmpty()
        override fun telegramReady(): Boolean = readyByProfile[1] ?: false
        override suspend fun acquire(trackId: String): MediaCache.AcquireResult =
            acquireByProfile[1]?.invoke(trackId) ?: MediaCache.AcquireResult.Unavailable
        override fun release(entry: MediaCache.Entry) {}

        override suspend fun profileTracks(profileId: Long): List<Track> {
            tracksCalls.incrementAndGet()
            return tracksByProfile[profileId].orEmpty()
        }

        override suspend fun profileTelegramReady(profileId: Long): Boolean {
            readyCalls.incrementAndGet()
            return readyByProfile[profileId] ?: false
        }

        override suspend fun profileAcquire(
            trackId: String,
            profileId: Long,
        ): MediaCache.AcquireResult {
            acquireCalls.incrementAndGet()
            return acquireByProfile[profileId]?.invoke(trackId)
                ?: MediaCache.AcquireResult.Unavailable
        }

        override fun profileRelease(entry: MediaCache.Entry, profileId: Long) {
            releaseCalls.incrementAndGet()
            synchronized(releasedProfiles) { releasedProfiles += profileId }
        }
    }

    class FakeRuntime(override val profileId: Long) : OnboardingRuntime {
        @Volatile var auth: AuthState = AuthState()
        @Volatile var account: TelegramAccount = TelegramAccount(1000 + profileId, "user$profileId")
        @Volatile var started = false
        @Volatile var openCalls = 0
        @Volatile var closeCalls = 0
        @Volatile var logoutCalls = 0
        @Volatile var busyAction = false
        @Volatile var floodAction: Long? = null
        @Volatile var actionError: String? = null
        @Volatile var qrLink = "tg://login?token=QR_SECRET_$profileId"
        @Volatile var botPresent = false
        @Volatile var botError = false
        @Volatile var botStarts = 0
        val inspected = ConcurrentHashMap<Long, ChatInfo>()
        val chats = mutableListOf<ChatInfo>()
        @Volatile var lastChatsQuery: String? = null
        @Volatile var appliedSelected: List<ChatInfo> = emptyList()
        @Volatile var appliedDeselected: List<Long> = emptyList()
        @Volatile var applyCalls = 0
        @Volatile var indexCalls = 0
        @Volatile var indexFail = false
        @Volatile var indexStarted: CompletableFuture<Unit>? = null
        @Volatile var indexGate: CompletableFuture<Unit>? = null
        @Volatile var indexTitle: String? = null
        @Volatile var restoreCodes = mutableListOf<String>()
        @Volatile var restoreResult: CloudSyncRestoreResult = CloudSyncRestoreResult.Restored
        @Volatile var submittedInputs = mutableListOf<Pair<TelegramInput, String>>()

        override suspend fun open() {
            openCalls++
        }

        override suspend fun close() {
            closeCalls++
        }

        override fun telegramAuthState(): AuthState? = if (started) auth else null

        override suspend fun startTelegram(): TelegramActionResult {
            if (actionError != null) return TelegramActionResult(error = actionError)
            started = true
            if (auth.type == "welcome" || auth.type == "authorizationStateClosed") {
                auth = AuthState("authorizationStateWaitPhoneNumber")
            }
            return TelegramActionResult(auth = auth, account = if (auth.type == "authorizationStateReady") account else null)
        }

        override suspend fun ensureTelegramReady(): TelegramActionResult {
            started = true
            return TelegramActionResult(
                auth = auth,
                account = if (auth.type == "authorizationStateReady") account else null,
            )
        }

        override suspend fun submitTelegram(
            value: String,
            expected: AuthState,
            input: TelegramInput,
        ): TelegramActionResult {
            if (busyAction) return TelegramActionResult(auth = auth, busy = true)
            floodAction?.let { return TelegramActionResult(auth = auth, floodWaitSeconds = it) }
            actionError?.let { return TelegramActionResult(auth = auth, error = it) }
            submittedInputs += input to value
            auth =
                when (input) {
                    TelegramInput.PHONE ->
                        AuthState(
                            "authorizationStateWaitCode",
                            phoneNumber = value,
                            codeLength = 5,
                            resendAt = System.nanoTime() + 30_000_000_000L,
                        )
                    TelegramInput.CODE -> AuthState("authorizationStateWaitPassword")
                    TelegramInput.PASSWORD -> AuthState("authorizationStateReady")
                    TelegramInput.EMAIL -> auth
                }
            return TelegramActionResult(
                auth = auth,
                account = if (auth.type == "authorizationStateReady") account else null,
            )
        }

        override suspend fun resendTelegramCode(): TelegramActionResult {
            if (busyAction) return TelegramActionResult(auth = auth, busy = true)
            return TelegramActionResult(auth = auth)
        }

        override suspend fun requestQrTelegram(): TelegramActionResult {
            if (busyAction) return TelegramActionResult(auth = auth, busy = true)
            floodAction?.let { return TelegramActionResult(auth = auth, floodWaitSeconds = it) }
            actionError?.let { return TelegramActionResult(auth = auth, error = it) }
            auth = AuthState("authorizationStateWaitOtherDeviceConfirmation", detail = qrLink)
            return TelegramActionResult(auth = auth)
        }

        override suspend fun cancelQrToPhone(): TelegramActionResult {
            if (busyAction) return TelegramActionResult(auth = auth, busy = true)
            auth = AuthState("authorizationStateWaitPhoneNumber")
            return TelegramActionResult(auth = auth)
        }

        override suspend fun logoutTelegram(): TelegramActionResult {
            logoutCalls++
            auth = AuthState("authorizationStateClosed")
            return TelegramActionResult(auth = auth)
        }

        override suspend fun telegramAccount(): TelegramAccount? =
            if (auth.type == "authorizationStateReady") account else null

        override suspend fun checkBot(username: String): BotCheckResult {
            if (botError) return BotCheckResult("error", username, message = "Bot unavailable")
            return BotCheckResult(
                if (botPresent) "present" else "not_started",
                username,
                chatId = 9001L,
            )
        }

        override suspend fun startBot(username: String): BotStartResult {
            botStarts++
            if (botError) return BotStartResult("error", "Bot start failed")
            return BotStartResult(if (botPresent) "present" else "start_requested")
        }

        override suspend fun listChats(query: String): List<ChatInfo> {
            lastChatsQuery = query
            return chats.filter { query.isBlank() || it.title.contains(query, true) }
        }

        override suspend fun inspectChat(chatId: Long): ChatInfo? = inspected[chatId]

        override suspend fun applySources(selected: List<ChatInfo>, deselected: List<Long>) {
            applyCalls++
            appliedSelected = selected
            appliedDeselected = deselected
        }

        override suspend fun indexSources(
            progress: (processed: Int, total: Int, currentTitle: String?) -> Unit,
        ) {
            indexCalls++
            val total = appliedSelected.size.coerceAtLeast(1)
            val title = appliedSelected.firstOrNull()?.title ?: indexTitle ?: "Source"
            progress(0, total, title)
            indexStarted?.complete(Unit)
            if (indexFail) throw IllegalStateException("boom")
            indexGate?.let { gate ->
                progress(minOf(1, total), total, title)
                while (!gate.isDone) {
                    kotlinx.coroutines.delay(10)
                }
            }
            progress(total, total, null)
        }

        override fun cloudSyncAvailable(): Boolean = true

        override suspend fun restoreCloudSync(recoveryCode: String): CloudSyncRestoreResult {
            restoreCodes += recoveryCode
            return restoreResult
        }
    }

    class FakeProvider(
        override val cloudSyncRestoreSupported: Boolean = true,
    ) : OnboardingRuntimeProvider {
        val runtimes = ConcurrentHashMap<Long, FakeRuntime>()
        val withRuntimeCalls = AtomicInteger()
        val creationCount = AtomicInteger()
        @Volatile var activeProfile: Long? = null
        @Volatile private var listener: ((Long) -> Unit)? = null

        fun runtime(profileId: Long): FakeRuntime =
            runtimes.computeIfAbsent(profileId) { FakeRuntime(it) }

        override fun peekRuntime(profileId: Long): OnboardingRuntime? =
            if (activeProfile == profileId) runtimes[profileId] else null

        override suspend fun <T> withRuntime(
            profileId: Long,
            block: suspend (OnboardingRuntime) -> T,
        ): T {
            withRuntimeCalls.incrementAndGet()
            val existing = runtimes[profileId]
            val runtime = existing ?: runtime(profileId).also { creationCount.incrementAndGet() }
            activeProfile = profileId
            return block(runtime)
        }

        override fun setRuntimeOpenedListener(listener: (Long) -> Unit) {
            this.listener = listener
        }
    }

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("mlib-onboarding-test").toFile()
        System.setProperty("mlib.server.data", directory.absolutePath)
        System.setProperty("mlib.server.host", "127.0.0.1")
        System.setProperty("mlib.server.port", "0")
        System.setProperty("mlib.stream.token", "stream-token-test")
        System.setProperty("mlib.admin.bootstrap.token", bootstrapToken)
        System.setProperty("mlib.cookie.secure", "false")
        config = ServerConfig()
        state = FakeGateState()
        provider = FakeProvider()
        api = HttpApi(config, state, runtimeProvider = provider)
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

    private fun restart(
        newProvider: FakeProvider = FakeProvider(),
        newState: FakeGateState = FakeGateState(),
    ) {
        api.stop()
        provider = newProvider
        state = newState
        config = ServerConfig()
        api = HttpApi(config, state, runtimeProvider = provider)
        api.start()
    }

    private fun request(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
        csrf: String? = null,
        authorization: String? = null,
        contentType: String? = "application/json",
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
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

    private fun sessionCookie(response: HttpResponse<ByteArray>): String =
        response
            .headers()
            .allValues("Set-Cookie")
            .first { it.startsWith("mlib_session=") }
            .substringBefore(';')

    private data class Session(
        val cookie: String,
        val csrf: String,
        val profileId: Long,
        val accountId: Long = 0,
    )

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
            body.getJSONObject("account").getLong("id"),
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
        val invite = JSONObject(String(created.body())).getJSONObject("invite").getString("token")
        val accepted =
            post(
                "/api/auth/invite/accept",
                JSONObject().put("token", invite).put("password", "listener-password"),
                cookie = null,
                csrf = null,
            )
        assertEquals(200, accepted.statusCode())
        val body = JSONObject(String(accepted.body()))
        return Session(
            sessionCookie(accepted),
            body.getString("csrfToken"),
            body.getJSONObject("profile").getLong("id"),
            body.getJSONObject("account").getLong("id"),
        )
    }

    private fun status(session: Session): JSONObject {
        val response = request("/api/onboarding/status", cookie = session.cookie)
        assertEquals(200, response.statusCode())
        return json(response)
    }

    private fun postOk(path: String, session: Session, payload: JSONObject = JSONObject()): JSONObject {
        val response = post(path, payload, session.cookie, session.csrf)
        assertEquals(String(response.body()), 200, response.statusCode())
        return json(response)
    }

    private fun loginTelegramToReady(session: Session, runtime: FakeRuntime) {
        runtime.auth = AuthState("authorizationStateWaitPhoneNumber")
        postOk("/api/onboarding/telegram/start", session)
        val waitingCode =
            postOk(
                "/api/onboarding/telegram/phone",
                session,
                JSONObject().put("phone", "+1 (555) 555-0199"),
            )
        assertEquals("waiting_code", waitingCode.getJSONObject("telegram").getString("status"))
        postOk("/api/onboarding/telegram/code", session, JSONObject().put("code", "12345"))
        val ready =
            postOk(
                "/api/onboarding/telegram/password",
                session,
                JSONObject().put("password", "two-factor-secret"),
            )
        assertEquals("ready", ready.getJSONObject("telegram").getString("status"))
        assertTrue(ready.getBoolean("telegramLinked"))
    }

    private fun prepareChats(runtime: FakeRuntime) {
        val dest =
            ChatInfo(
                500L,
                "Music Group",
                "supergroup",
                canPost = true,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val readOnly =
            ChatInfo(
                501L,
                "Read Only",
                "channel",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val bot =
            ChatInfo(
                502L,
                "MusicsHuntersbot",
                "private",
                canPost = true,
                isMember = true,
                isBot = true,
                isOwnerOrAdmin = false,
            )
        val sync =
            ChatInfo(
                503L,
                "mlib-syncabc",
                "channel",
                canPost = true,
                isMember = true,
                isSyncStorage = true,
                isOwnerOrAdmin = true,
            )
        val contact =
            ChatInfo(
                504L,
                "Saved Contact",
                "private",
                canPost = true,
                isMember = true,
                isOwnerOrAdmin = false,
            )
        val memberOnly =
            ChatInfo(
                505L,
                "Member Group",
                "supergroup",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = false,
            )
        val sourceA =
            ChatInfo(
                600L,
                "Source A",
                "supergroup",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val sourceB =
            ChatInfo(
                601L,
                "Source B",
                "channel",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val notMember =
            ChatInfo(
                602L,
                "No Access",
                "channel",
                canPost = false,
                isMember = false,
                isOwnerOrAdmin = false,
            )
        val archive =
            ChatInfo(
                700L,
                "MLib Archive",
                "channel",
                canPost = true,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val ownedGroup =
            ChatInfo(
                701L,
                "Owned Group",
                "group",
                canPost = true,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val chats =
            listOf(
                dest,
                readOnly,
                bot,
                sync,
                contact,
                memberOnly,
                sourceA,
                sourceB,
                notMember,
                archive,
                ownedGroup,
            )
        runtime.chats += chats
        chats.forEach { runtime.inspected[it.id] = it }
    }

    private fun readyProfile(
        session: Session,
        runtime: FakeRuntime,
        destinationId: Long = 500L,
        sourceIds: List<Long> = listOf(600L),
    ) {
        prepareChats(runtime)
        runtime.botPresent = true
        loginTelegramToReady(session, runtime)
        postOk("/api/onboarding/bot/check", session)
        postOk("/api/onboarding/bot/start", session)
        postOk(
            "/api/onboarding/destination",
            session,
            JSONObject().put("chatId", destinationId.toString()),
        )
        postOk(
            "/api/onboarding/sources",
            session,
            JSONObject().put("sourceIds", JSONArray(sourceIds.map { it.toString() })),
        )
        val complete = postOk("/api/onboarding/complete", session)
        assertEquals("ready", complete.getString("state"))
    }

    // ---- tests --------------------------------------------------------------

    @Test
    fun onboardingStatusIsReadOnlyAndDoesNotCreateRuntime() {
        val boot = bootstrap()
        val status = status(boot)
        assertEquals(boot.profileId, status.getJSONObject("profile").getLong("id"))
        assertEquals("Owner", status.getJSONObject("profile").getString("name"))
        assertEquals("pending_telegram", status.getString("state"))
        assertFalse(status.getBoolean("telegramLinked"))
        assertFalse(status.getBoolean("destinationConfigured"))
        assertEquals(0, status.getJSONArray("sources").length())
        assertFalse(status.getJSONObject("indexing").getBoolean("active"))
        assertEquals("idle", status.getJSONObject("indexing").getString("state"))
        assertEquals("unknown", status.getJSONObject("bot").getString("status"))
        assertEquals("MusicsHuntersbot", status.getJSONObject("bot").getString("username"))
        assertEquals("none", status.getJSONObject("cloudsync").getString("state"))
        assertTrue(status.getJSONObject("cloudsync").getBoolean("available"))
        assertFalse(status.getBoolean("canComplete"))
        assertEquals(0, provider.withRuntimeCalls.get())
        assertEquals(0, provider.creationCount.get())
        assertTrue(provider.runtimes.isEmpty())
    }

    @Test
    fun onboardingWritesRequireSessionAndCsrf() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        loginTelegramToReady(boot, runtime)
        val writes =
            listOf(
                "/api/onboarding/telegram/start",
                "/api/onboarding/telegram/phone",
                "/api/onboarding/telegram/code",
                "/api/onboarding/telegram/code/resend",
                "/api/onboarding/telegram/password",
                "/api/onboarding/telegram/qr",
                "/api/onboarding/telegram/qr/cancel",
                "/api/onboarding/telegram/logout",
                "/api/onboarding/bot/check",
                "/api/onboarding/bot/start",
                "/api/onboarding/destination",
                "/api/onboarding/cloud-sync",
                "/api/onboarding/sources",
                "/api/onboarding/reconfigure",
                "/api/onboarding/complete",
            )
        for (path in writes) {
            val anonymous = post(path, JSONObject(), cookie = null, csrf = null)
            assertEquals("anonymous $path", 401, anonymous.statusCode())
            assertEquals("unauthenticated", errorCode(anonymous))
            assertEquals(
                "no-store",
                anonymous.headers().firstValue("Cache-Control").orElse(""),
            )
            val missingCsrf = post(path, JSONObject(), cookie = boot.cookie, csrf = null)
            assertEquals("missing csrf $path", 403, missingCsrf.statusCode())
            assertEquals("csrf_invalid", errorCode(missingCsrf))
            val wrongCsrf = post(path, JSONObject(), cookie = boot.cookie, csrf = "wrong")
            assertEquals("wrong csrf $path", 403, wrongCsrf.statusCode())
            assertEquals("csrf_invalid", errorCode(wrongCsrf))
        }
        assertEquals(401, request("/api/onboarding/status").statusCode())
        assertEquals(401, request("/api/onboarding/chats?role=source").statusCode())
        // Empty-body POST actions are accepted with CSRF.
        val emptyBody = request(
            "/api/onboarding/telegram/start",
            method = "POST",
            cookie = boot.cookie,
            csrf = boot.csrf,
        )
        assertEquals(200, emptyBody.statusCode())
    }

    @Test
    fun telegramPhoneCodePasswordAndQrStatusMapping() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        runtime.auth = AuthState("authorizationStateWaitPhoneNumber")
        val started = postOk("/api/onboarding/telegram/start", boot)
        assertEquals("waiting_phone", started.getJSONObject("telegram").getString("status"))

        val invalidPhone =
            post(
                "/api/onboarding/telegram/phone",
                JSONObject().put("phone", "not-a-phone"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, invalidPhone.statusCode())
        assertEquals("invalid_phone", errorCode(invalidPhone))

        val invalidState =
            post("/api/onboarding/telegram/code", JSONObject().put("code", "12345"), boot.cookie, boot.csrf)
        assertEquals(409, invalidState.statusCode())
        assertEquals("invalid_state", errorCode(invalidState))

        val code = postOk(
            "/api/onboarding/telegram/phone",
            boot,
            JSONObject().put("phone", "+1 (555) 555-0199"),
        )
        val codeTelegram = code.getJSONObject("telegram")
        assertEquals("waiting_code", codeTelegram.getString("status"))
        assertEquals("+15***99", codeTelegram.getString("phoneMasked"))
        assertEquals(5, codeTelegram.getInt("codeLength"))
        assertTrue(codeTelegram.getInt("resendSeconds") in 0..30)
        val codeResponseText = String(post(
            "/api/onboarding/telegram/phone",
            JSONObject().put("phone", "+15555550199"),
            boot.cookie,
            boot.csrf,
        ).body())
        // The phone was re-submitted only for state refresh; the status never echoes it.
        assertFalse(codeResponseText.contains("+15555550199"))

        val resendTooSoon = post("/api/onboarding/telegram/code/resend", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(429, resendTooSoon.statusCode())
        assertEquals("flood_wait", errorCode(resendTooSoon))
        runtime.auth = runtime.auth.copy(resendAt = 0)
        val resend = postOk("/api/onboarding/telegram/code/resend", boot)
        assertEquals("waiting_code", resend.getJSONObject("telegram").getString("status"))

        val passwordState =
            postOk("/api/onboarding/telegram/code", boot, JSONObject().put("code", "12345"))
        assertEquals("waiting_password", passwordState.getJSONObject("telegram").getString("status"))

        val ready =
            postOk(
                "/api/onboarding/telegram/password",
                boot,
                JSONObject().put("password", "two-factor-secret"),
            )
        assertEquals("ready", ready.getJSONObject("telegram").getString("status"))
        assertTrue(ready.getBoolean("telegramLinked"))
        assertEquals("pending_destination", ready.getString("state"))
        assertFalse(ready.toString().contains("two-factor-secret"))

        // QR flow on a second listener profile to keep both paths independent.
        val admin = boot
        val listener = createListener(admin, "qruser")
        val qrRuntime = provider.runtime(listener.profileId)
        qrRuntime.auth = AuthState("authorizationStateWaitPhoneNumber")
        postOk("/api/onboarding/telegram/start", listener)
        val qr = postOk("/api/onboarding/telegram/qr", listener)
        val qrTelegram = qr.getJSONObject("telegram")
        assertEquals("waiting_qr", qrTelegram.getString("status"))
        assertEquals(qrRuntime.qrLink, qrTelegram.getJSONObject("qr").getString("link"))
        val cancelled = postOk("/api/onboarding/telegram/qr/cancel", listener)
        assertEquals("waiting_phone", cancelled.getJSONObject("telegram").getString("status"))
        assertTrue(cancelled.getJSONObject("telegram").isNull("qr"))

        // Busy, flood-wait and logout semantics.
        qrRuntime.auth = AuthState("authorizationStateWaitPhoneNumber", busy = true)
        val busy =
            post(
                "/api/onboarding/telegram/phone",
                JSONObject().put("phone", "+15555550199"),
                listener.cookie,
                listener.csrf,
            )
        assertEquals(409, busy.statusCode())
        assertEquals("telegram_busy", errorCode(busy))
        qrRuntime.auth = AuthState("authorizationStateWaitPhoneNumber")
        qrRuntime.floodAction = 42
        val flood =
            post(
                "/api/onboarding/telegram/phone",
                JSONObject().put("phone", "+15555550199"),
                listener.cookie,
                listener.csrf,
            )
        assertEquals(429, flood.statusCode())
        assertEquals("flood_wait", errorCode(flood))
        assertEquals("42", flood.headers().firstValue("Retry-After").orElse(""))
        qrRuntime.floodAction = null
        qrRuntime.busyAction = true
        qrRuntime.auth = AuthState("authorizationStateWaitPhoneNumber")
        val busyResult =
            post(
                "/api/onboarding/telegram/phone",
                JSONObject().put("phone", "+15555550199"),
                listener.cookie,
                listener.csrf,
            )
        assertEquals(409, busyResult.statusCode())
        assertEquals("telegram_busy", errorCode(busyResult))
        qrRuntime.busyAction = false
    }

    @Test
    fun logoutClearsTelegramFieldsIdempotentlyAndDoesNotClearLibrary() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        loginTelegramToReady(boot, runtime)
        assertEquals("pending_destination", status(boot).getString("state"))
        val loggedOut = postOk("/api/onboarding/telegram/logout", boot)
        assertEquals(1, runtime.logoutCalls)
        assertEquals("pending_telegram", loggedOut.getString("state"))
        assertFalse(loggedOut.getBoolean("telegramLinked"))
        assertEquals("closed", loggedOut.getJSONObject("telegram").getString("status"))
        val second = postOk("/api/onboarding/telegram/logout", boot)
        assertEquals("pending_telegram", second.getString("state"))
        assertFalse(second.getBoolean("telegramLinked"))
        val raw = ServerDatabase(config.serverDbFile)
        try {
            raw.rawQuery(
                "SELECT telegram_user_id, telegram_username, telegram_linked_at FROM server_profiles WHERE id=?",
                arrayOf(boot.profileId.toString()),
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals(0L, it.getLong(0))
                assertEquals("", it.getString(1))
                assertEquals(0L, it.getLong(2))
            }
            // The applied source/library state is managed by the runtime and never wiped here.
            assertEquals(0, runtime.applyCalls)
        } finally {
            raw.close()
        }
    }

    @Test
    fun accountMismatchGuardResetsTelegramWithoutTouchingLibrary() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        runtime.auth = AuthState("authorizationStateReady")
        runtime.account = TelegramAccount(222, "other")
        val raw = ServerDatabase(config.serverDbFile)
        try {
            raw.execSQL(
                "UPDATE server_profiles SET telegram_user_id=111, telegram_username='old', telegram_linked_at=?, setup_state='pending_destination' WHERE id=?",
                arrayOf<Any?>(System.currentTimeMillis(), boot.profileId),
            )
        } finally {
            raw.close()
        }
        runtime.started = true
        val response = post("/api/onboarding/telegram/start", JSONObject(), boot.cookie, boot.csrf)
        // startTelegram re-sends start auth; reconcile sees ready auth with mismatched account.
        assertEquals(409, response.statusCode())
        assertEquals("telegram_account_mismatch", errorCode(response))
        val after = status(boot)
        assertEquals("pending_telegram", after.getString("state"))
        assertFalse(after.getBoolean("telegramLinked"))
        assertEquals(0, runtime.closeCalls)
    }

    @Test
    fun botCheckStartSemanticsAndDestinationRequiresCheckedBot() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        runtime.auth = AuthState("authorizationStateWaitPhoneNumber")
        loginTelegramToReady(boot, runtime)

        val beforeCheck =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "500"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(409, beforeCheck.statusCode())
        assertEquals("bot_not_checked", errorCode(beforeCheck))

        val checked = postOk("/api/onboarding/bot/check", boot)
        assertEquals("not_started", checked.getJSONObject("bot").getString("status"))
        val notStartedDest =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "500"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(409, notStartedDest.statusCode())
        assertEquals("bot_not_checked", errorCode(notStartedDest))

        val startRequested = postOk("/api/onboarding/bot/start", boot)
        assertEquals("start_requested", startRequested.getJSONObject("bot").getString("status"))
        assertEquals(1, runtime.botStarts)
        // /start is explicit and unconfirmed until a check sees the bot conversation.
        runtime.botPresent = true
        val checkPresent = postOk("/api/onboarding/bot/check", boot)
        assertEquals("present", checkPresent.getJSONObject("bot").getString("status"))
        val startPresent = postOk("/api/onboarding/bot/start", boot)
        assertEquals("present", startPresent.getJSONObject("bot").getString("status"))

        runtime.botError = true
        val checkError = postOk("/api/onboarding/bot/check", boot)
        assertEquals("error", checkError.getJSONObject("bot").getString("status"))
        val startError = post("/api/onboarding/bot/start", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, startError.statusCode())
        assertEquals("bot_start_failed", errorCode(startError))
    }

    @Test
    fun destinationChatsAndFreshPermissionValidation() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        runtime.botPresent = true
        loginTelegramToReady(boot, runtime)
        postOk("/api/onboarding/bot/check", boot)
        postOk("/api/onboarding/bot/start", boot)

        val chats =
            json(request("/api/onboarding/chats?role=destination&query=Music", cookie = boot.cookie))
        val items = chats.getJSONArray("items")
        assertEquals(1, items.length())
        val item = items.getJSONObject(0)
        assertEquals("500", item.getString("id"))
        assertEquals("Music Group", item.getString("title"))
        assertTrue(item.getBoolean("canPost"))
        assertEquals("Music", runtime.lastChatsQuery)

        val allDest =
            json(request("/api/onboarding/chats?role=destination", cookie = boot.cookie))
        val destItems =
            (0 until allDest.getJSONArray("items").length())
                .map { allDest.getJSONArray("items").getJSONObject(it) }
        val destIds = destItems.map { it.getString("id") }
        assertTrue("500" in destIds)
        assertTrue("700" in destIds)
        assertTrue("701" in destIds)
        assertFalse("501" in destIds)
        assertFalse("502" in destIds)
        assertFalse("503" in destIds)
        assertFalse("504" in destIds)
        assertFalse("505" in destIds)
        assertFalse("600" in destIds)
        assertFalse("601" in destIds)
        assertFalse("602" in destIds)
        val archiveItem = destItems.first { it.getString("id") == "700" }
        assertEquals("channel", archiveItem.getString("type"))
        assertTrue(archiveItem.getBoolean("canPost"))
        assertTrue(archiveItem.getBoolean("isMember"))
        assertTrue(archiveItem.getBoolean("isOwnerOrAdmin"))
        val badRole = request("/api/onboarding/chats?role=other", cookie = boot.cookie)
        assertEquals(400, badRole.statusCode())
        assertEquals("validation_error", errorCode(badRole))

        val cannotPost =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "501"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(422, cannotPost.statusCode())
        assertEquals("cannot_post", errorCode(cannotPost))
        val botChat =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "502"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, botChat.statusCode())
        assertEquals("invalid_destination", errorCode(botChat))
        val syncChat =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "503"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, syncChat.statusCode())
        assertEquals("invalid_destination", errorCode(syncChat))
        val privateChat =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "504"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, privateChat.statusCode())
        assertEquals("invalid_destination", errorCode(privateChat))
        val memberOnlyChat =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "505"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(422, memberOnlyChat.statusCode())
        assertEquals("cannot_post", errorCode(memberOnlyChat))
        val notMemberChat =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "602"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(422, notMemberChat.statusCode())
        assertEquals("cannot_post", errorCode(notMemberChat))
        val missing =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "9999"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(404, missing.statusCode())
        assertEquals("chat_not_found", errorCode(missing))

        val destination =
            postOk(
                "/api/onboarding/destination",
                boot,
                JSONObject().put("chatId", "500"),
            )
        assertEquals("pending_sources", destination.getString("state"))
        assertTrue(destination.getBoolean("destinationConfigured"))
        assertEquals("500", destination.getJSONObject("destination").getString("id"))
        assertEquals("Music Group", destination.getJSONObject("destination").getString("title"))
        assertTrue(destination.getJSONObject("destination").getBoolean("canPost"))

        // Sources + bot started allow completion; fresh revalidation can still block it.
        postOk(
            "/api/onboarding/sources",
            boot,
            JSONObject().put("sourceIds", JSONArray().put("600")),
        )
        runtime.inspected[600L] =
            ChatInfo(
                600L,
                "Source A",
                "supergroup",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = false,
            )
        val blockedSource = post("/api/onboarding/complete", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(422, blockedSource.statusCode())
        assertEquals("source_not_accessible", errorCode(blockedSource))
        assertEquals("pending_sources", status(boot).getString("state"))
        runtime.inspected[600L] =
            ChatInfo(
                600L,
                "Source A",
                "private",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val invalidSource = post("/api/onboarding/complete", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, invalidSource.statusCode())
        assertEquals("invalid_source", errorCode(invalidSource))
        runtime.inspected[600L] =
            ChatInfo(
                600L,
                "Source A",
                "supergroup",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        runtime.inspected[500L] =
            ChatInfo(
                500L,
                "Music Group",
                "supergroup",
                canPost = false,
                isMember = true,
                isOwnerOrAdmin = true,
            )
        val blocked = post("/api/onboarding/complete", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(422, blocked.statusCode())
        assertEquals("cannot_post", errorCode(blocked))
        assertEquals("pending_sources", status(boot).getString("state"))
        assertFalse(status(boot).getJSONObject("destination").getBoolean("canPost"))
    }

    @Test
    fun mlibArchiveChannelIsListedAndAcceptedForDestinationAndSources() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        runtime.botPresent = true
        loginTelegramToReady(boot, runtime)
        postOk("/api/onboarding/bot/check", boot)
        postOk("/api/onboarding/bot/start", boot)

        val destinations =
            json(
                request(
                    "/api/onboarding/chats?role=destination&query=MLib",
                    cookie = boot.cookie,
                )
            ).getJSONArray("items")
        assertEquals(1, destinations.length())
        val archiveDestination = destinations.getJSONObject(0)
        assertEquals("700", archiveDestination.getString("id"))
        assertEquals("MLib Archive", archiveDestination.getString("title"))
        assertEquals("channel", archiveDestination.getString("type"))
        assertTrue(archiveDestination.getBoolean("canPost"))
        assertTrue(archiveDestination.getBoolean("isMember"))
        assertTrue(archiveDestination.getBoolean("isOwnerOrAdmin"))

        val sourceItems =
            json(
                request(
                    "/api/onboarding/chats?role=source&query=MLib",
                    cookie = boot.cookie,
                )
            ).getJSONArray("items")
        assertEquals(1, sourceItems.length())
        assertEquals("MLib Archive", sourceItems.getJSONObject(0).getString("title"))
        assertTrue(sourceItems.getJSONObject(0).getBoolean("isOwnerOrAdmin"))

        val destination =
            postOk("/api/onboarding/destination", boot, JSONObject().put("chatId", "700"))
        assertEquals("pending_sources", destination.getString("state"))
        assertEquals("700", destination.getJSONObject("destination").getString("id"))
        assertTrue(destination.getJSONObject("destination").getBoolean("canPost"))

        val sources =
            postOk(
                "/api/onboarding/sources",
                boot,
                JSONObject().put("sourceIds", JSONArray().put("700")),
            )
        assertEquals(1, sources.getJSONArray("sources").length())
        assertEquals("MLib Archive", sources.getJSONArray("sources").getJSONObject(0).getString("title"))
        val ready = postOk("/api/onboarding/complete", boot)
        assertEquals("ready", ready.getString("state"))
        assertEquals("MLib Archive", ready.getJSONObject("destination").getString("title"))
    }

    @Test
    fun sourceChatsOnlyListOwnerOrAdminGroupsAndChannels() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        loginTelegramToReady(boot, runtime)

        val items =
            json(request("/api/onboarding/chats?role=source", cookie = boot.cookie))
                .getJSONArray("items")
        val ids =
            (0 until items.length()).map { items.getJSONObject(it).getString("id") }.toSet()
        assertTrue("500" in ids)
        assertTrue("501" in ids)
        assertTrue("600" in ids)
        assertTrue("601" in ids)
        assertTrue("700" in ids)
        assertTrue("701" in ids)
        assertFalse("502" in ids)
        assertFalse("503" in ids)
        assertFalse("504" in ids)
        assertFalse("505" in ids)
        assertFalse("602" in ids)
        val archive = (0 until items.length())
            .map { items.getJSONObject(it) }
            .first { it.getString("id") == "700" }
        assertEquals("channel", archive.getString("type"))
        assertTrue(archive.getBoolean("isMember"))
        assertTrue(archive.getBoolean("isOwnerOrAdmin"))
        assertFalse(archive.optBoolean("selected", false))
    }

    @Test
    fun sourcesPersistenceProgressCompletionAndIdempotency() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        runtime.botPresent = true
        loginTelegramToReady(boot, runtime)
        postOk("/api/onboarding/bot/check", boot)
        postOk("/api/onboarding/bot/start", boot)
        postOk("/api/onboarding/destination", boot, JSONObject().put("chatId", "500"))

        val sourceChats =
            json(request("/api/onboarding/chats?role=source&query=Source", cookie = boot.cookie))
        assertEquals(2, sourceChats.getJSONArray("items").length())

        val missing =
            post(
                "/api/onboarding/sources",
                JSONObject().put("sourceIds", JSONArray().put("9999")),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(404, missing.statusCode())
        assertEquals("chat_not_found", errorCode(missing))
        val noAccess =
            post(
                "/api/onboarding/sources",
                JSONObject().put("sourceIds", JSONArray().put("602")),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(422, noAccess.statusCode())
        assertEquals("source_not_accessible", errorCode(noAccess))
        val syncSource =
            post(
                "/api/onboarding/sources",
                JSONObject().put("sourceIds", JSONArray().put("503")),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, syncSource.statusCode())
        assertEquals("invalid_source", errorCode(syncSource))
        val privateSource =
            post(
                "/api/onboarding/sources",
                JSONObject().put("sourceIds", JSONArray().put("504")),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, privateSource.statusCode())
        assertEquals("invalid_source", errorCode(privateSource))
        val botSource =
            post(
                "/api/onboarding/sources",
                JSONObject().put("sourceIds", JSONArray().put("502")),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, botSource.statusCode())
        assertEquals("invalid_source", errorCode(botSource))
        val memberOnlySource =
            post(
                "/api/onboarding/sources",
                JSONObject().put("sourceIds", JSONArray().put("505")),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(422, memberOnlySource.statusCode())
        assertEquals("source_not_accessible", errorCode(memberOnlySource))

        val gate = CompletableFuture<Unit>()
        val entered = CompletableFuture<Unit>()
        runtime.indexGate = gate
        runtime.indexStarted = entered
        val selected =
            postOk(
                "/api/onboarding/sources",
                boot,
                JSONObject().put("sourceIds", JSONArray().put("600").put("601")),
            )
        assertEquals(2, selected.getJSONArray("sources").length())
        assertEquals(2, runtime.appliedSelected.size)
        assertEquals(setOf("Source A", "Source B"), runtime.appliedSelected.map { it.title }.toSet())
        entered.get()
        val running = waitFor(boot) { it.getJSONObject("indexing").getString("state") == "running" }
        assertTrue(running.getJSONObject("indexing").getBoolean("active"))
        assertEquals(1, running.getJSONObject("indexing").getInt("processed"))
        assertEquals(2, running.getJSONObject("indexing").getInt("total"))
        assertEquals("Source A", running.getJSONObject("indexing").getString("currentTitle"))
        gate.complete(Unit)
        val done = waitFor(boot) { it.getJSONObject("indexing").getString("state") == "done" }
        assertFalse(done.getJSONObject("indexing").getBoolean("active"))
        assertEquals(2, done.getJSONObject("indexing").getInt("processed"))
        assertEquals(2, done.getJSONObject("indexing").getInt("total"))
        val selectedSources = done.getJSONArray("sources")
        assertTrue(
            (0 until selectedSources.length())
                .all { selectedSources.getJSONObject(it).getBoolean("selected") }
        )

        // Deselecting one source persists the selection without touching songs.
        val deselected =
            postOk(
                "/api/onboarding/sources",
                boot,
                JSONObject().put("sourceIds", JSONArray().put("600")),
            )
        assertEquals(listOf(601L), runtime.appliedDeselected)
        val updatedSources = deselected.getJSONArray("sources")
        assertEquals(2, updatedSources.length())
        val byId =
            (0 until updatedSources.length())
                .associate { updatedSources.getJSONObject(it).getString("id") to updatedSources.getJSONObject(it).getBoolean("selected") }
        assertEquals(true, byId["600"])
        assertEquals(false, byId["601"])

        // Complete validates and becomes idempotent.
        runtime.indexGate = null
        runtime.indexStarted = null
        val ready = postOk("/api/onboarding/complete", boot)
        assertEquals("ready", ready.getString("state"))
        assertFalse(ready.getBoolean("canComplete"))
        // ready_at persisted and unchanged by a second complete.
        val readyAt =
            ServerDatabase(config.serverDbFile).use { db ->
                db.rawQuery(
                    "SELECT ready_at FROM server_profiles WHERE id=?",
                    arrayOf(boot.profileId.toString()),
                ).use {
                    assertTrue(it.moveToFirst())
                    it.getLong(0)
                }
            }
        assertTrue(readyAt > 0)
        val again = postOk("/api/onboarding/complete", boot)
        assertEquals("ready", again.getString("state"))
        val readyAtAgain =
            ServerDatabase(config.serverDbFile).use { db ->
                db.rawQuery(
                    "SELECT ready_at FROM server_profiles WHERE id=?",
                    arrayOf(boot.profileId.toString()),
                ).use {
                    assertTrue(it.moveToFirst())
                    it.getLong(0)
                }
            }
        assertEquals(readyAt, readyAtAgain)
        val session = json(request("/api/auth/session", cookie = boot.cookie))
        assertFalse(session.getBoolean("setupRequired"))
    }

    @Test
    fun reconfigureReopensDestinationAndSourcesFromReadyPreservingProfileData() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        runtime.botPresent = true
        loginTelegramToReady(boot, runtime)
        postOk("/api/onboarding/bot/check", boot)
        postOk("/api/onboarding/bot/start", boot)
        postOk("/api/onboarding/destination", boot, JSONObject().put("chatId", "500"))
        postOk("/api/onboarding/sources", boot, JSONObject().put("sourceIds", JSONArray().put("600")))
        postOk(
            "/api/onboarding/cloud-sync",
            boot,
            JSONObject().put("mode", "restore").put("recoveryCode", "SECRET-RECOVERY-CODE-XYZ"),
        )
        waitFor(boot) {
            it.getJSONObject("indexing").getString("state") == "done" &&
                !it.getJSONObject("indexing").getBoolean("active")
        }
        postOk("/api/onboarding/complete", boot)
        waitFor(boot) {
            it.getJSONObject("indexing").getString("state") == "done" &&
                !it.getJSONObject("indexing").getBoolean("active")
        }
        val readySession = json(request("/api/auth/session", cookie = boot.cookie))
        assertFalse(readySession.getBoolean("setupRequired"))
        assertEquals("ready", readySession.getJSONObject("profile").getString("setupState"))
        val readyAt = profileReadyAt(boot.profileId)
        assertTrue(readyAt > 0)

        val raw = ServerDatabase(config.serverDbFile)
        try {
            raw.execSQL(
                "UPDATE server_profiles SET updated_at=1234 WHERE id=?",
                arrayOf<Any?>(boot.profileId),
            )
        } finally {
            raw.close()
        }
        val preservedColumns =
            listOf(
                "telegram_user_id",
                "telegram_username",
                "telegram_linked_at",
                "bot_username",
                "bot_status",
                "destination_id",
                "destination_title",
                "destination_can_post",
                "cloud_sync_mode",
                "cloud_sync_state",
                "cloud_sync_message",
                "indexing_state",
                "indexing_processed",
                "indexing_total",
                "ready_at",
            )
        val before = profileColumns(boot.profileId, preservedColumns)
        val beforeSources =
            ServerDatabase(config.serverDbFile).use { db ->
                db.rawQuery(
                    "SELECT chat_id,title,selected FROM onboarding_sources WHERE profile_id=? ORDER BY chat_id",
                    arrayOf(boot.profileId.toString()),
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(listOf(cursor.getLong(0), cursor.getString(1), cursor.getInt(2)))
                    }
                }
            }

        val invalidTarget =
            post(
                "/api/onboarding/reconfigure",
                JSONObject().put("target", "other"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, invalidTarget.statusCode())
        assertEquals("validation_error", errorCode(invalidTarget))
        assertEquals("ready", status(boot).getString("state"))

        val reconfigured = postOk("/api/onboarding/reconfigure", boot)
        assertEquals("pending_destination", reconfigured.getString("state"))
        assertTrue(reconfigured.getBoolean("telegramLinked"))
        assertEquals("ready", reconfigured.getJSONObject("telegram").getString("status"))
        assertEquals("present", reconfigured.getJSONObject("bot").getString("status"))
        assertEquals("500", reconfigured.getJSONObject("destination").getString("id"))
        assertEquals("Music Group", reconfigured.getJSONObject("destination").getString("title"))
        assertTrue(reconfigured.getJSONObject("destination").getBoolean("canPost"))
        assertEquals(1, reconfigured.getJSONArray("sources").length())
        assertEquals("restored", reconfigured.getJSONObject("cloudsync").getString("state"))
        assertTrue(reconfigured.getJSONObject("cloudsync").getBoolean("available"))
        assertEquals(before, profileColumns(boot.profileId, preservedColumns))
        assertEquals(readyAt, profileReadyAt(boot.profileId))
        val updated =
            profileColumns(boot.profileId, listOf("updated_at")).single().single().toString().toLong()
        assertTrue(updated > 1234)
        val afterSources =
            ServerDatabase(config.serverDbFile).use { db ->
                db.rawQuery(
                    "SELECT chat_id,title,selected FROM onboarding_sources WHERE profile_id=? ORDER BY chat_id",
                    arrayOf(boot.profileId.toString()),
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(listOf(cursor.getLong(0), cursor.getString(1), cursor.getInt(2)))
                    }
                }
            }
        assertEquals(beforeSources, afterSources)

        val sessionAfterReconfigure = json(request("/api/auth/session", cookie = boot.cookie))
        assertTrue(sessionAfterReconfigure.getBoolean("setupRequired"))
        assertEquals(
            "pending_destination",
            sessionAfterReconfigure.getJSONObject("profile").getString("setupState"),
        )

        val destination =
            postOk("/api/onboarding/destination", boot, JSONObject().put("chatId", "700"))
        assertEquals("pending_sources", destination.getString("state"))
        assertEquals("MLib Archive", destination.getJSONObject("destination").getString("title"))

        val gate = CompletableFuture<Unit>()
        val entered = CompletableFuture<Unit>()
        runtime.indexGate = gate
        runtime.indexStarted = entered
        val indexCallsBefore = runtime.indexCalls
        val sources =
            postOk("/api/onboarding/sources", boot, JSONObject().put("sourceIds", JSONArray().put("700")))
        assertEquals("pending_sources", sources.getString("state"))
        entered.get()
        assertTrue(runtime.indexCalls > indexCallsBefore)
        val running = waitFor(boot) { it.getJSONObject("indexing").getString("state") == "running" }
        assertTrue(running.getJSONObject("indexing").getBoolean("active"))
        gate.complete(Unit)
        runtime.indexGate = null
        runtime.indexStarted = null
        waitFor(boot) {
            it.getJSONObject("indexing").getString("state") == "done" &&
                !it.getJSONObject("indexing").getBoolean("active")
        }
        val completed = postOk("/api/onboarding/complete", boot)
        assertEquals("ready", completed.getString("state"))
        assertFalse(completed.getBoolean("canComplete"))
        assertEquals(readyAt, profileReadyAt(boot.profileId))
        val sessionAfterComplete = json(request("/api/auth/session", cookie = boot.cookie))
        assertFalse(sessionAfterComplete.getBoolean("setupRequired"))
        assertEquals("ready", sessionAfterComplete.getJSONObject("profile").getString("setupState"))

        val sourcesOnly =
            postOk(
                "/api/onboarding/reconfigure",
                boot,
                JSONObject().put("target", "sources"),
            )
        assertEquals("pending_sources", sourcesOnly.getString("state"))
        val sessionAfterSources = json(request("/api/auth/session", cookie = boot.cookie))
        assertTrue(sessionAfterSources.getBoolean("setupRequired"))
        assertEquals(
            "pending_sources",
            sessionAfterSources.getJSONObject("profile").getString("setupState"),
        )
        val indexCallsBeforeSources = runtime.indexCalls
        val sourcesAgain =
            postOk("/api/onboarding/sources", boot, JSONObject().put("sourceIds", JSONArray().put("700")))
        assertEquals("pending_sources", sourcesAgain.getString("state"))
        waitFor(boot) { runtime.indexCalls > indexCallsBeforeSources }
        waitFor(boot) {
            it.getJSONObject("indexing").getString("state") == "done" &&
                !it.getJSONObject("indexing").getBoolean("active")
        }
        val completedAgain = postOk("/api/onboarding/complete", boot)
        assertEquals("ready", completedAgain.getString("state"))
        assertEquals(readyAt, profileReadyAt(boot.profileId))
        assertFalse(json(request("/api/auth/session", cookie = boot.cookie)).getBoolean("setupRequired"))
    }

    @Test
    fun reconfigureRejectsNonReadyStateAndActiveIndexing() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        val notReady =
            post(
                "/api/onboarding/reconfigure",
                JSONObject().put("target", "destination"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(409, notReady.statusCode())
        assertEquals("invalid_state", errorCode(notReady))

        runtime.botPresent = true
        loginTelegramToReady(boot, runtime)
        assertEquals("pending_destination", status(boot).getString("state"))
        val stillNotReady = post("/api/onboarding/reconfigure", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, stillNotReady.statusCode())
        assertEquals("invalid_state", errorCode(stillNotReady))

        val gate = CompletableFuture<Unit>()
        val entered = CompletableFuture<Unit>()
        runtime.indexGate = gate
        runtime.indexStarted = entered
        postOk("/api/onboarding/bot/check", boot)
        postOk("/api/onboarding/bot/start", boot)
        postOk("/api/onboarding/destination", boot, JSONObject().put("chatId", "500"))
        postOk("/api/onboarding/sources", boot, JSONObject().put("sourceIds", JSONArray().put("600")))
        entered.get()
        val complete = postOk("/api/onboarding/complete", boot)
        assertEquals("ready", complete.getString("state"))
        assertTrue(complete.getJSONObject("indexing").getBoolean("active"))

        val busy = post("/api/onboarding/reconfigure", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, busy.statusCode())
        assertEquals("indexing_busy", errorCode(busy))
        assertEquals("ready", status(boot).getString("state"))
        assertTrue(status(boot).getJSONObject("indexing").getBoolean("active"))
        assertFalse(json(request("/api/auth/session", cookie = boot.cookie)).getBoolean("setupRequired"))

        gate.complete(Unit)
        runtime.indexGate = null
        runtime.indexStarted = null
        waitFor(boot) {
            it.getJSONObject("indexing").getString("state") == "done" &&
                !it.getJSONObject("indexing").getBoolean("active")
        }
        val reconfigured = postOk("/api/onboarding/reconfigure", boot)
        assertEquals("pending_destination", reconfigured.getString("state"))
    }

    private fun profileReadyAt(profileId: Long): Long =
        ServerDatabase(config.serverDbFile).use { db ->
            db.rawQuery(
                "SELECT COALESCE(ready_at,0) FROM server_profiles WHERE id=?",
                arrayOf(profileId.toString()),
            ).use {
                assertTrue(it.moveToFirst())
                it.getLong(0)
            }
        }

    private fun profileColumns(profileId: Long, columns: List<String>): List<List<Any?>> =
        ServerDatabase(config.serverDbFile).use { db ->
            db.rawQuery(
                "SELECT ${columns.joinToString(",")} FROM server_profiles WHERE id=?",
                arrayOf(profileId.toString()),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                listOf(columns.indices.map { index -> runCatching { cursor.getString(index) }.getOrNull() })
            }
        }

    @Test
    fun completeValidatesPrerequisitesAndIndexingFailureState() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        runtime.botPresent = true
        runtime.auth = AuthState("authorizationStateWaitPhoneNumber")

        val noTelegram = post("/api/onboarding/complete", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, noTelegram.statusCode())
        assertEquals("telegram_required", errorCode(noTelegram))
        loginTelegramToReady(boot, runtime)
        val noBot = post("/api/onboarding/complete", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, noBot.statusCode())
        assertEquals("bot_not_checked", errorCode(noBot))
        postOk("/api/onboarding/bot/check", boot)
        postOk("/api/onboarding/bot/start", boot)
        val noDestination = post("/api/onboarding/complete", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, noDestination.statusCode())
        assertEquals("destination_required", errorCode(noDestination))
        postOk("/api/onboarding/destination", boot, JSONObject().put("chatId", "500"))
        val noSources = post("/api/onboarding/complete", JSONObject(), boot.cookie, boot.csrf)
        assertEquals(409, noSources.statusCode())
        assertEquals("sources_required", errorCode(noSources))

        runtime.indexFail = true
        postOk(
            "/api/onboarding/sources",
            boot,
            JSONObject().put("sourceIds", JSONArray().put("600")),
        )
        val failed = waitFor(boot) { it.getJSONObject("indexing").getString("state") == "error" }
        assertFalse(failed.getJSONObject("indexing").getBoolean("active"))
        assertNotNull(failed.getJSONObject("indexing").getString("message"))
        runtime.indexFail = false
        val ready = postOk("/api/onboarding/complete", boot)
        assertEquals("ready", ready.getString("state"))
    }

    @Test
    fun pendingStatePersistsAcrossRestartWithoutEagerRuntime() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        loginTelegramToReady(boot, runtime)
        val before = status(boot)
        assertEquals("pending_destination", before.getString("state"))
        assertTrue(before.getBoolean("telegramLinked"))

        val newProvider = FakeProvider()
        restart(newProvider)
        val after = status(Session(boot.cookie, boot.csrf, boot.profileId))
        assertEquals("pending_destination", after.getString("state"))
        assertTrue(after.getBoolean("telegramLinked"))
        assertEquals("ready", after.getJSONObject("telegram").getString("status"))
        assertEquals(0, newProvider.withRuntimeCalls.get())
        assertEquals(0, newProvider.creationCount.get())

        // An action reconciles actual auth state before trusting persisted steps.
        val newRuntime = newProvider.runtime(boot.profileId)
        prepareChats(newRuntime)
        newRuntime.auth = AuthState("authorizationStateClosed")
        val destination =
            post(
                "/api/onboarding/destination",
                JSONObject().put("chatId", "500"),
                boot.cookie,
                csrfFor(boot),
            )
        assertEquals(409, destination.statusCode())
        assertEquals("telegram_required", errorCode(destination))
        val downgraded = status(Session(boot.cookie, csrfFor(boot), boot.profileId))
        assertEquals("pending_telegram", downgraded.getString("state"))
        assertFalse(downgraded.getBoolean("telegramLinked"))
    }

    private fun csrfFor(session: Session): String {
        // CSRF is deterministic for the session cookie under the same server secret key.
        val response = request("/api/auth/session", cookie = session.cookie)
        assertEquals(200, response.statusCode())
        return JSONObject(String(response.body())).getString("csrfToken")
    }

    @Test
    fun restartResumesInterruptedIndexingAndPersistsState() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        runtime.botPresent = true
        loginTelegramToReady(boot, runtime)
        postOk("/api/onboarding/bot/check", boot)
        postOk("/api/onboarding/bot/start", boot)
        postOk("/api/onboarding/destination", boot, JSONObject().put("chatId", "500"))
        val gate = CompletableFuture<Unit>()
        val entered = CompletableFuture<Unit>()
        runtime.indexGate = gate
        runtime.indexStarted = entered
        postOk(
            "/api/onboarding/sources",
            boot,
            JSONObject().put("sourceIds", JSONArray().put("600")),
        )
        entered.get()
        postOk("/api/onboarding/complete", boot)
        assertEquals("ready", status(boot).getString("state"))

        val newProvider = FakeProvider()
        restart(newProvider)
        val restarted = status(Session(boot.cookie, csrfFor(boot), boot.profileId))
        assertEquals("ready", restarted.getString("state"))
        assertTrue(restarted.getBoolean("telegramLinked"))
        assertTrue(restarted.getBoolean("destinationConfigured"))
        assertEquals(1, restarted.getJSONArray("sources").length())
        assertEquals("idle", restarted.getJSONObject("indexing").getString("state"))
        assertEquals(0, newProvider.withRuntimeCalls.get())

        val newRuntime = newProvider.runtime(boot.profileId)
        newRuntime.auth = AuthState("authorizationStateReady")
        newRuntime.appliedSelected = listOf(ChatInfo(600L, "Source A", "supergroup"))
        val complete = postOk("/api/onboarding/complete", Session(boot.cookie, csrfFor(boot), boot.profileId))
        assertEquals("ready", complete.getString("state"))
        val done = waitFor(boot) { it.getJSONObject("indexing").getString("state") == "done" }
        assertEquals(1, done.getJSONObject("indexing").getInt("processed"))
        assertTrue(newRuntime.indexCalls >= 1)
    }

    @Test
    fun cloudSyncUnavailableIsHonestAndDoesNotCreateRuntime() {
        val unsupported = FakeProvider(cloudSyncRestoreSupported = false)
        restart(unsupported)
        val admin = bootstrap()
        val unavailableStatus = status(admin)
        assertFalse(unavailableStatus.getJSONObject("cloudsync").getBoolean("available"))
        val unavailable =
            post(
                "/api/onboarding/cloud-sync",
                JSONObject().put("mode", "restore").put("recoveryCode", "SECRET-RECOVERY-CODE-XYZ"),
                admin.cookie,
                admin.csrf,
            )
        assertEquals(409, unavailable.statusCode())
        assertEquals("cloud_sync_unavailable", errorCode(unavailable))
        assertFalse(String(unavailable.body()).contains("SECRET-RECOVERY-CODE-XYZ"))
        assertEquals(0, unsupported.withRuntimeCalls.get())
        assertEquals(0, unsupported.creationCount.get())
        val after = status(admin)
        assertEquals("error", after.getJSONObject("cloudsync").getString("state"))
        assertEquals("CloudSync restore is unavailable.", after.getJSONObject("cloudsync").getString("message"))
    }

    @Test
    fun cloudSyncSkipRestoreAndSecretsAreNotPersistedOrEchoed() {
        val boot = bootstrap()
        val runtime = provider.runtime(boot.profileId)
        prepareChats(runtime)
        loginTelegramToReady(boot, runtime)

        val skipped = postOk("/api/onboarding/cloud-sync", boot, JSONObject().put("mode", "skip"))
        assertEquals("none", skipped.getJSONObject("cloudsync").getString("state"))
        assertTrue(skipped.getJSONObject("cloudsync").getBoolean("available"))
        assertEquals(0, runtime.restoreCodes.size)

        val recoveryCode =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 7).toByte() })
        val restored =
            postOk(
                "/api/onboarding/cloud-sync",
                boot,
                JSONObject().put("mode", "restore").put("recoveryCode", recoveryCode),
            )
        assertEquals("restored", restored.getJSONObject("cloudsync").getString("state"))
        assertEquals(listOf(recoveryCode), runtime.restoreCodes)
        assertFalse(restored.toString().contains(recoveryCode))

        runtime.restoreResult = CloudSyncRestoreResult.InvalidCode
        val invalid =
            post(
                "/api/onboarding/cloud-sync",
                JSONObject().put("mode", "restore").put("recoveryCode", "ANOTHER-SECRET-CODE"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(400, invalid.statusCode())
        assertEquals("invalid_recovery_code", errorCode(invalid))
        assertFalse(String(invalid.body()).contains("ANOTHER-SECRET-CODE"))
        val errorStatus = status(boot)
        assertEquals("error", errorStatus.getJSONObject("cloudsync").getString("state"))
        assertEquals("Recovery code is invalid.", errorStatus.getJSONObject("cloudsync").getString("message"))
        assertFalse(errorStatus.toString().contains("ANOTHER-SECRET-CODE"))

        runtime.restoreResult = CloudSyncRestoreResult.Unavailable("No existing CloudSync data")
        val unavailable =
            post(
                "/api/onboarding/cloud-sync",
                JSONObject().put("mode", "restore").put("recoveryCode", "THIRD-SECRET-CODE"),
                boot.cookie,
                boot.csrf,
            )
        assertEquals(409, unavailable.statusCode())
        assertEquals("cloud_sync_unavailable", errorCode(unavailable))

        // Phone/code/password/QR/recovery secrets never enter the auth DB.
        val secrets =
            listOf(
                "+15555550199",
                "+1 (555) 555-0199",
                "12345",
                "two-factor-secret",
                runtime.qrLink,
                recoveryCode,
                "ANOTHER-SECRET-CODE",
                "THIRD-SECRET-CODE",
            )
        val rawDb = config.serverDbFile.readBytes().toString(Charsets.ISO_8859_1)
        val db = ServerDatabase(config.serverDbFile)
        try {
            val columns =
                db.rawQuery("PRAGMA table_info(server_profiles)", null).use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(1)) }
                }
            db.rawQuery(
                "SELECT ${columns.joinToString(",")} FROM server_profiles WHERE id=?",
                arrayOf(boot.profileId.toString()),
            ).use { c ->
                assertTrue(c.moveToFirst())
                val row =
                    columns.indices.joinToString("|") { index ->
                        runCatching { c.getString(index) }.getOrDefault("")
                    }
                for (secret in secrets) {
                    assertFalse("row leaked $secret", row.contains(secret))
                    assertFalse("db file leaked $secret", rawDb.contains(secret))
                }
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun crossProfileIsolationUsesSessionProfileOnly() {
        val admin = bootstrap()
        val listener = createListener(admin, "otheruser")
        val r1 = provider.runtime(admin.profileId)
        val r2 = provider.runtime(listener.profileId)
        prepareChats(r1)
        prepareChats(r2)
        r1.botPresent = true
        r2.botPresent = true
        loginTelegramToReady(admin, r1)
        loginTelegramToReady(listener, r2)

        postOk("/api/onboarding/bot/check", listener)
        postOk("/api/onboarding/bot/start", listener)
        // A client-supplied profile_id must not redirect the write to profile 1.
        postOk(
            "/api/onboarding/destination",
            listener,
            JSONObject().put("chatId", "500").put("profile_id", admin.profileId),
        )
        postOk(
            "/api/onboarding/sources",
            listener,
            JSONObject().put("sourceIds", JSONArray().put("600")).put("profile_id", admin.profileId),
        )
        postOk("/api/onboarding/complete", listener)
        assertEquals("ready", status(listener).getString("state"))

        val adminStatus = status(admin)
        assertEquals("pending_destination", adminStatus.getString("state"))
        assertFalse(adminStatus.getBoolean("destinationConfigured"))
        assertEquals(0, adminStatus.getJSONArray("sources").length())
        assertEquals(0, r1.applyCalls)
        assertEquals(1, r2.applyCalls)
        assertEquals(1, r2.appliedSelected.size)
        assertEquals("ready", status(listener).getString("state"))
    }

    @Test
    fun gateSetupRequiredBeforeRuntimeAndReadyProfileRouting() {
        val admin = bootstrap()
        val listener = createListener(admin, "incomplete")

        // Incomplete profile: tracks/stream reject before HttpState or runtime resolution.
        val tracksIncomplete = request("/api/tracks", cookie = listener.cookie)
        assertEquals(403, tracksIncomplete.statusCode())
        assertEquals("setup_required", errorCode(tracksIncomplete))
        val streamIncomplete = request("/api/stream/track-1", cookie = listener.cookie)
        assertEquals(403, streamIncomplete.statusCode())
        assertEquals("setup_required", errorCode(streamIncomplete))
        assertEquals(0, state.tracksCalls.get())
        assertEquals(0, state.acquireCalls.get())
        assertEquals(0, state.readyCalls.get())
        assertEquals(0, provider.withRuntimeCalls.get())
        assertEquals(0, provider.creationCount.get())

        // Public endpoints remain public; onboarding remains exempt from setup gating.
        assertEquals(200, request("/healthz").statusCode())
        assertEquals(200, request("/api/version").statusCode())
        assertEquals(200, request("/api/onboarding/status", cookie = listener.cookie).statusCode())
        assertEquals(200, request("/api/admin/accounts", cookie = admin.cookie).statusCode())

        // Make both profiles ready through their own runtimes.
        val r1 = provider.runtime(admin.profileId)
        val r2 = provider.runtime(listener.profileId)
        readyProfile(admin, r1)
        readyProfile(listener, r2)
        val providerCallsAfterReady = provider.withRuntimeCalls.get()
        assertTrue(providerCallsAfterReady > 0)

        state.tracksByProfile[admin.profileId] =
            listOf(Track("p1-track", 1, 1, 1, "One", "Artist", 1, 1, "source", 0))
        state.tracksByProfile[listener.profileId] =
            listOf(Track("p2-track", 2, 2, 1, "Two", "Artist", 1, 1, "source", 0))
        val readyTracks = request("/api/tracks", cookie = listener.cookie)
        assertEquals(200, readyTracks.statusCode())
        val tracksBody = JSONObject(String(readyTracks.body()))
        assertTrue(tracksBody.toString().contains("p2-track"))
        assertFalse(tracksBody.toString().contains("p1-track"))

        val media = File(config.profileRoot(listener.profileId), "media/song.mp3").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(10) { it.toByte() })
        }
        state.readyByProfile[listener.profileId] = true
        state.acquireByProfile[listener.profileId] = {
            MediaCache.AcquireResult.Ready(MediaCache.Entry("p2-track", 1, media, media.length()))
        }
        val stream = request("/api/stream/p2-track", cookie = listener.cookie)
        assertEquals(200, stream.statusCode())
        assertEquals(10, stream.body().size)
        assertEquals(listener.profileId, state.releasedProfiles.last())

        // Cross-profile media path is confined to the session profile root.
        val foreign = File(config.profileRoot(admin.profileId), "media/foreign.mp3").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(5) { 7 })
        }
        state.acquireByProfile[listener.profileId] = {
            MediaCache.AcquireResult.Ready(MediaCache.Entry("p2-track", 1, foreign, foreign.length()))
        }
        assertEquals(404, request("/api/stream/p2-track", cookie = listener.cookie).statusCode())

        // A valid session cookie wins over a W1 bearer token and stays gated.
        val incomplete = createListener(admin, "both")
        val both = request(
            "/api/tracks",
            cookie = incomplete.cookie,
            authorization = "Bearer ${config.streamToken}",
        )
        assertEquals(403, both.statusCode())
        assertEquals("setup_required", errorCode(both))

        // No session cookie + valid W1 bearer keeps legacy profile-1 behavior.
        val legacyMedia = File(directory, "media/legacy.mp3").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(4) { 1 })
        }
        state.acquireByProfile[1] = {
            MediaCache.AcquireResult.Ready(MediaCache.Entry("p1-track", 1, legacyMedia, legacyMedia.length()))
        }
        state.readyByProfile[1] = true
        val legacyTracks = request("/api/tracks", authorization = "Bearer ${config.streamToken}")
        assertEquals(200, legacyTracks.statusCode())
        val legacyStream = request("/api/stream/p1-track", authorization = "Bearer ${config.streamToken}")
        assertEquals(200, legacyStream.statusCode())
        assertEquals(4, legacyStream.body().size)
    }

    private fun waitFor(session: Session, timeoutMillis: Long = 5_000, predicate: (JSONObject) -> Boolean): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMillis
        var last: JSONObject? = null
        while (System.currentTimeMillis() < deadline) {
            val response = request("/api/onboarding/status", cookie = session.cookie)
            if (response.statusCode() == 200) {
                last = json(response)
                if (predicate(last)) return last
            }
            Thread.sleep(25)
        }
        throw AssertionError("Timed out waiting for onboarding status; last=$last")
    }
}
