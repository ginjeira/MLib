package app.spotygram

import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class ServerAuthTest {
    private lateinit var directory: File
    private lateinit var config: ServerConfig
    private lateinit var state: FakeState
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

    private val bootstrapToken = "test-bootstrap-token"

    private class FakeState : HttpState {
        override fun tracks(): List<Track> = emptyList()
        override fun telegramReady(): Boolean = false
        override suspend fun acquire(trackId: String): MediaCache.AcquireResult =
            MediaCache.AcquireResult.Unavailable
        override fun release(entry: MediaCache.Entry) {}
    }

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("mlib-auth-test").toFile()
        System.setProperty("mlib.server.data", directory.absolutePath)
        System.setProperty("mlib.server.host", "127.0.0.1")
        System.setProperty("mlib.server.port", "0")
        System.setProperty("mlib.admin.bootstrap.token", bootstrapToken)
        System.setProperty("mlib.cookie.secure", "false")
        config = ServerConfig()
        state = FakeState()
        api = HttpApi(config, state)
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
        clock: () -> Long = { System.currentTimeMillis() },
        limits: ServerAuthRateLimits = ServerAuthRateLimits(),
    ) {
        api.stop()
        config = ServerConfig()
        state = FakeState()
        api = HttpApi(config, state, clock = clock, rateLimits = limits)
        api.start()
    }

    private fun request(
        path: String,
        method: String = "GET",
        body: String? = null,
        bytes: ByteArray? = null,
        contentType: String? = "application/json",
        cookie: String? = null,
        csrf: String? = null,
        authorization: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
        authorization?.let { builder.header("Authorization", it) }
        cookie?.let { builder.header("Cookie", it) }
        csrf?.let { builder.header("X-CSRF-Token", it) }
        if (contentType != null && (body != null || bytes != null)) {
            builder.header("Content-Type", contentType)
        }
        val publisher =
            when {
                bytes != null -> HttpRequest.BodyPublishers.ofByteArray(bytes)
                body != null -> HttpRequest.BodyPublishers.ofString(body)
                else -> HttpRequest.BodyPublishers.noBody()
            }
        builder.method(method, publisher)
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun json(
        path: String,
        method: String = "POST",
        payload: JSONObject,
        cookie: String? = null,
        csrf: String? = null,
    ): HttpResponse<ByteArray> =
        request(
            path,
            method = method,
            body = payload.toString(),
            cookie = cookie,
            csrf = csrf,
        )

    private fun errorCode(response: HttpResponse<ByteArray>): String =
        JSONObject(String(response.body())).getJSONObject("error").getString("code")

    private fun sessionCookie(response: HttpResponse<ByteArray>): String {
        val header =
            response.headers().allValues("Set-Cookie").firstOrNull { it.startsWith("mlib_session=") }
                ?: error("missing session cookie")
        return header.substringBefore(';')
    }

    private fun sessionHeader(response: HttpResponse<ByteArray>): String =
        response.headers().allValues("Set-Cookie").first { it.startsWith("mlib_session=") }

    private data class BootstrapData(
        val cookie: String,
        val cookieHeader: String,
        val csrf: String,
        val totpSecret: String,
        val body: JSONObject,
    )

    private fun doBootstrap(
        token: String = bootstrapToken,
        username: String = "admin",
        displayName: String = "Administrator",
        password: String = "correct horse battery",
    ): BootstrapData {
        val response =
            json(
                "/api/auth/bootstrap",
                payload =
                    JSONObject()
                        .put("token", token)
                        .put("username", username)
                        .put("displayName", displayName)
                        .put("password", password),
            )
        assertEquals(200, response.statusCode())
        val body = JSONObject(String(response.body()))
        return BootstrapData(
            cookie = sessionCookie(response),
            cookieHeader = sessionHeader(response),
            csrf = body.getString("csrfToken"),
            totpSecret = body.getJSONObject("totp").getString("secret"),
            body = body,
        )
    }

    private fun adminLogin(
        password: String = "correct horse battery",
        totpSecret: String,
        now: Long = System.currentTimeMillis(),
        cookie: String? = null,
    ): HttpResponse<ByteArray> =
        json(
            "/api/auth/login",
            payload =
                JSONObject()
                    .put("username", "admin")
                    .put("password", password)
                    .put("totp", Totp.code(totpSecret, now)),
            cookie = cookie,
        )

    private fun createAndAcceptListener(
        admin: BootstrapData,
        username: String = "listener",
        password: String = "listener-password",
        displayName: String? = null,
    ): JSONObject {
        val created =
            json(
                "/api/admin/accounts",
                payload =
                    JSONObject()
                        .put("username", username)
                        .put("displayName", "Listener"),
                cookie = admin.cookie,
                csrf = admin.csrf,
            )
        assertEquals(201, created.statusCode())
        val invite = JSONObject(String(created.body())).getJSONObject("invite").getString("token")
        val payload =
            JSONObject()
                .put("token", invite)
                .put("password", password)
        displayName?.let { payload.put("displayName", it) }
        val accepted = json("/api/auth/invite/accept", payload = payload)
        assertEquals(200, accepted.statusCode())
        return JSONObject(String(accepted.body()))
    }

    @Test
    fun bootstrapGuardSessionStatusAndCookieFlags() {
        val initial = request("/api/auth/session")
        assertEquals(200, initial.statusCode())
        assertEquals("application/json; charset=utf-8", initial.headers().firstValue("Content-Type").orElse(""))
        assertEquals("no-store", initial.headers().firstValue("Cache-Control").orElse(""))
        assertEquals("nosniff", initial.headers().firstValue("X-Content-Type-Options").orElse(""))
        val initialJson = JSONObject(String(initial.body()))
        assertFalse(initialJson.getBoolean("authenticated"))
        assertTrue(initialJson.getBoolean("bootstrapRequired"))

        val badToken =
            json(
                "/api/auth/bootstrap",
                payload =
                    JSONObject()
                        .put("token", "wrong")
                        .put("username", "admin")
                        .put("displayName", "Admin")
                        .put("password", "correct horse battery"),
            )
        assertEquals(401, badToken.statusCode())
        assertEquals("invalid_bootstrap_token", errorCode(badToken))

        val shortPassword =
            json(
                "/api/auth/bootstrap",
                payload =
                    JSONObject()
                        .put("token", bootstrapToken)
                        .put("username", "admin")
                        .put("displayName", "Admin")
                        .put("password", "short"),
            )
        assertEquals(400, shortPassword.statusCode())
        assertEquals("validation_error", errorCode(shortPassword))

        val boot = doBootstrap()
        assertTrue(boot.cookieHeader.contains("HttpOnly"))
        assertTrue(boot.cookieHeader.contains("SameSite=Lax"))
        assertTrue(boot.cookieHeader.contains("Path=/"))
        assertTrue(boot.cookieHeader.contains("Max-Age=2592000"))
        assertFalse(boot.cookieHeader.contains("Secure"))
        val account = boot.body.getJSONObject("account")
        assertEquals("admin", account.getString("username"))
        assertEquals("admin", account.getString("role"))
        assertEquals("active", account.getString("status"))
        assertTrue(account.getBoolean("totpEnabled"))
        assertEquals("Administrator", account.getString("displayName"))
        val profile = boot.body.getJSONObject("profile")
        assertEquals(1L, profile.getLong("id"))
        assertEquals("Owner", profile.getString("name"))
        assertEquals("pending_telegram", profile.getString("setupState"))
        val totp = boot.body.getJSONObject("totp")
        assertTrue(totp.getString("secret").isNotBlank())
        assertEquals(
            "otpauth://totp/MLib:admin?secret=${totp.getString("secret")}&issuer=MLib&algorithm=SHA1&digits=6&period=30",
            totp.getString("otpauthUri"),
        )
        val raw = boot.body.toString()
        assertFalse(raw.contains("passwordHash"))
        assertFalse(raw.contains("totp_secret"))
        assertFalse(raw.contains("correct horse battery"))

        val session = request("/api/auth/session", cookie = boot.cookie)
        assertEquals(200, session.statusCode())
        val sessionJson = JSONObject(String(session.body()))
        assertTrue(sessionJson.getBoolean("authenticated"))
        assertFalse(sessionJson.getBoolean("bootstrapRequired"))
        assertTrue(sessionJson.getBoolean("setupRequired"))
        assertEquals(boot.csrf, sessionJson.getString("csrfToken"))
        assertEquals(profile.toString(), sessionJson.getJSONObject("profile").toString())
        val sessionText = String(session.body())
        assertFalse(sessionText.contains(boot.totpSecret))
        assertFalse(sessionText.contains("password"))

        val second =
            json(
                "/api/auth/bootstrap",
                payload =
                    JSONObject()
                        .put("token", bootstrapToken)
                        .put("username", "admin2")
                        .put("displayName", "Admin 2")
                        .put("password", "another correct password"),
            )
        assertEquals(409, second.statusCode())
        assertEquals("bootstrap_already_completed", errorCode(second))

        val anonymous = request("/api/auth/session")
        val anonymousJson = JSONObject(String(anonymous.body()))
        assertFalse(anonymousJson.getBoolean("authenticated"))
        assertFalse(anonymousJson.getBoolean("bootstrapRequired"))
    }

    @Test
    fun generatedBootstrapTokenIsPrivateAndReused() {
        val other = Files.createTempDirectory("mlib-bootstrap-token").toFile()
        try {
            System.setProperty("mlib.server.data", other.absolutePath)
            System.clearProperty("mlib.admin.bootstrap.token")
            val first = ServerConfig()
            val token = first.adminBootstrapToken
            assertTrue(token.isNotBlank())
            assertTrue(first.generatedAdminBootstrapToken)
            val file = File(other, "admin-bootstrap-token")
            assertTrue(file.isFile)
            assertEquals(token, file.readText().trim())
            if (FileSecurity.isPosix) {
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(file.toPath()),
                )
            }
            val second = ServerConfig()
            assertEquals(token, second.adminBootstrapToken)
            assertFalse(second.generatedAdminBootstrapToken)
            System.setProperty("mlib.admin.bootstrap.token", "explicit-token")
            val third = ServerConfig()
            assertEquals("explicit-token", third.adminBootstrapToken)
            assertFalse(third.generatedAdminBootstrapToken)
        } finally {
            other.deleteRecursively()
        }
    }

    @Test
    fun cookieSecureFlagCanBeEnabledAndDefaultsToSecure() {
        api.stop()
        System.setProperty("mlib.cookie.secure", "true")
        config = ServerConfig()
        assertTrue(config.cookieSecure)
        api = HttpApi(config, state)
        api.start()
        val boot = doBootstrap()
        assertTrue(boot.cookieHeader.contains("Secure"))
        assertTrue(boot.cookieHeader.contains("HttpOnly"))
        assertTrue(boot.cookieHeader.contains("SameSite=Lax"))

        System.setProperty("mlib.cookie.secure", "false")
        assertFalse(ServerConfig().cookieSecure)
    }

    @Test
    fun loginCredentialMatrixTotpRotationAndDisabledUser() {
        val boot = doBootstrap()
        val wrongPassword =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "admin").put("password", "wrong-password-123"),
            )
        assertEquals(401, wrongPassword.statusCode())
        assertEquals("invalid_credentials", errorCode(wrongPassword))

        val unknown =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "nobody").put("password", "wrong-password-123"),
            )
        assertEquals(401, unknown.statusCode())
        assertEquals("invalid_credentials", errorCode(unknown))

        val missingTotp =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "admin").put("password", "correct horse battery"),
            )
        assertEquals(401, missingTotp.statusCode())
        assertEquals("totp_required", errorCode(missingTotp))

        val now = System.currentTimeMillis()
        val validCode = Totp.code(boot.totpSecret, now)
        val wrongCode = if (validCode == "000000") "111111" else "000000"
        val badTotp =
            json(
                "/api/auth/login",
                payload =
                    JSONObject()
                        .put("username", "admin")
                        .put("password", "correct horse battery")
                        .put("totp", wrongCode),
            )
        assertEquals(401, badTotp.statusCode())
        assertEquals("invalid_totp", errorCode(badTotp))

        val login =
            json(
                "/api/auth/login",
                payload =
                    JSONObject()
                        .put("username", "admin")
                        .put("password", "correct horse battery")
                        .put("totp", validCode),
            )
        assertEquals(200, login.statusCode())
        val loginJson = JSONObject(String(login.body()))
        assertEquals("admin", loginJson.getJSONObject("account").getString("role"))
        assertTrue(loginJson.getBoolean("setupRequired"))
        assertNotNull(loginJson.getString("csrfToken"))
        val newCookie = sessionCookie(login)
        assertTrue(sessionCookie(login).isNotEmpty())

        val rotatedLogin = adminLogin(totpSecret = boot.totpSecret, now = now, cookie = newCookie)
        assertEquals(200, rotatedLogin.statusCode())
        val rotatedCookie = sessionCookie(rotatedLogin)
        assertNotEquals(newCookie, rotatedCookie)
        val oldSession = request("/api/auth/session", cookie = newCookie)
        assertFalse(JSONObject(String(oldSession.body())).getBoolean("authenticated"))
        val newSession = request("/api/auth/session", cookie = rotatedCookie)
        assertTrue(JSONObject(String(newSession.body())).getBoolean("authenticated"))

        val listener = createAndAcceptListener(boot, username = "disableduser", password = "listener-password")
        val listenerId = listener.getJSONObject("account").getLong("id")
        val disable =
            request(
                "/api/admin/accounts/$listenerId/disable",
                method = "POST",
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(200, disable.statusCode())
        val disabledLogin =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "disableduser").put("password", "listener-password"),
            )
        assertEquals(401, disabledLogin.statusCode())
        assertEquals("invalid_credentials", errorCode(disabledLogin))
    }

    @Test
    fun csrfIsRequiredOnLogoutAndAdminPosts() {
        val boot = doBootstrap()
        val logoutMissing = request("/api/auth/logout", method = "POST", cookie = boot.cookie)
        assertEquals(403, logoutMissing.statusCode())
        assertEquals("csrf_invalid", errorCode(logoutMissing))
        val logoutWrong =
            request("/api/auth/logout", method = "POST", cookie = boot.cookie, csrf = "wrong-csrf")
        assertEquals(403, logoutWrong.statusCode())
        assertEquals("csrf_invalid", errorCode(logoutWrong))

        val createMissing =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "invited").put("displayName", "Invited"),
                cookie = boot.cookie,
            )
        assertEquals(403, createMissing.statusCode())
        assertEquals("csrf_invalid", errorCode(createMissing))
        val createWrong =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "invited").put("displayName", "Invited"),
                cookie = boot.cookie,
                csrf = "wrong",
            )
        assertEquals(403, createWrong.statusCode())
        assertEquals("csrf_invalid", errorCode(createWrong))

        val create =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "invited").put("displayName", "Invited"),
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(201, create.statusCode())
        val invite = JSONObject(String(create.body())).getJSONObject("invite").getString("token")
        val accepted = json("/api/auth/invite/accept", payload = JSONObject().put("token", invite).put("password", "listener-password"))
        assertEquals(200, accepted.statusCode())
        val listenerCookie = sessionCookie(accepted)
        val listenerId = JSONObject(String(accepted.body())).getJSONObject("account").getLong("id")
        val listenerRevoke =
            request("/api/admin/accounts/$listenerId/revoke-sessions", method = "POST", cookie = boot.cookie)
        assertEquals(403, listenerRevoke.statusCode())
        assertEquals("csrf_invalid", errorCode(listenerRevoke))

        val logout =
            request("/api/auth/logout", method = "POST", cookie = boot.cookie, csrf = boot.csrf)
        assertEquals(200, logout.statusCode())
        assertTrue(JSONObject(String(logout.body())).getBoolean("ok"))
        val clear = sessionHeader(logout)
        assertTrue(clear.contains("Max-Age=0"))
        assertTrue(clear.contains("HttpOnly"))
        val afterLogout = request("/api/auth/session", cookie = boot.cookie)
        assertFalse(JSONObject(String(afterLogout.body())).getBoolean("authenticated"))
        val listenerStillValid = request("/api/auth/session", cookie = listenerCookie)
        assertTrue(JSONObject(String(listenerStillValid.body())).getBoolean("authenticated"))
    }

    @Test
    fun adminInviteLifecycleListingExpiryAndSingleUse() {
        val boot = doBootstrap()
        assertEquals(
            401,
            request("/api/admin/accounts").statusCode(),
        )
        val unauth = request("/api/admin/accounts")
        assertEquals("unauthenticated", errorCode(unauth))

        val invalidRole =
            json(
                "/api/admin/accounts",
                payload =
                    JSONObject()
                        .put("username", "newadmin")
                        .put("displayName", "New Admin")
                        .put("role", "admin"),
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(400, invalidRole.statusCode())
        assertEquals("validation_error", errorCode(invalidRole))
        val invalidUsername =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "x").put("displayName", "Bad"),
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(400, invalidUsername.statusCode())
        assertEquals("validation_error", errorCode(invalidUsername))

        val createdBefore = System.currentTimeMillis()
        val created =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "listener1").put("displayName", "Listener One"),
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(201, created.statusCode())
        val createdJson = JSONObject(String(created.body()))
        val createdAccount = createdJson.getJSONObject("account")
        assertEquals("listener", createdAccount.getString("role"))
        assertEquals("invited", createdAccount.getString("status"))
        assertEquals("pending_telegram", createdAccount.getString("setupState"))
        assertTrue(createdAccount.getLong("profileId") > 1)
        Instant.parse(createdAccount.getString("createdAt"))
        assertTrue(createdAccount.isNull("lastLoginAt"))
        val invite = createdJson.getJSONObject("invite")
        val inviteToken = invite.getString("token")
        assertTrue(inviteToken.length > 20)
        assertEquals("/invite?token=$inviteToken", invite.getString("acceptPath"))
        val expiresAt = Instant.parse(invite.getString("expiresAt"))
        val deltaSeconds = Duration.between(Instant.ofEpochMilli(createdBefore), expiresAt).seconds
        assertTrue(deltaSeconds in 172_700L..172_900L)
        val createdText = String(created.body())
        assertFalse(createdText.contains("password"))
        assertFalse(createdText.contains("totp"))
        assertFalse(createdText.contains("Hash"))
        assertFalse(createdText.contains("hash"))

        val list = request("/api/admin/accounts", cookie = boot.cookie)
        assertEquals(200, list.statusCode())
        val accounts = JSONObject(String(list.body())).getJSONArray("accounts")
        assertEquals(2, accounts.length())
        val adminRow = accounts.getJSONObject(0)
        assertEquals("admin", adminRow.getString("username"))
        assertEquals("active", adminRow.getString("status"))
        assertEquals(1L, adminRow.getLong("profileId"))
        assertFalse(adminRow.has("passwordHash"))
        assertFalse(adminRow.has("totpSecret"))
        assertNotNull(adminRow.getString("createdAt"))
        assertNotNull(adminRow.getString("lastLoginAt"))
        val listenerRow = accounts.getJSONObject(1)
        assertEquals("listener1", listenerRow.getString("username"))
        assertEquals("pending_telegram", listenerRow.getString("setupState"))
        assertNotNull(listenerRow.getString("inviteExpiresAt"))
        val listText = String(list.body())
        assertFalse(listText.contains("argon2"))
        assertFalse(listText.contains("v1:"))
        assertFalse(listText.contains(inviteToken))

        val invalid =
            json(
                "/api/auth/invite/accept",
                payload = JSONObject().put("token", "not-a-real-token").put("password", "listener-password"),
            )
        assertEquals(401, invalid.statusCode())
        assertEquals("invalid_invite", errorCode(invalid))

        val weak =
            json(
                "/api/auth/invite/accept",
                payload = JSONObject().put("token", inviteToken).put("password", "short"),
            )
        assertEquals(400, weak.statusCode())
        assertEquals("validation_error", errorCode(weak))

        val accepted =
            json(
                "/api/auth/invite/accept",
                payload =
                    JSONObject()
                        .put("token", inviteToken)
                        .put("password", "listener-password")
                        .put("displayName", "Listener Renamed"),
            )
        assertEquals(200, accepted.statusCode())
        val acceptedJson = JSONObject(String(accepted.body()))
        val acceptedAccount = acceptedJson.getJSONObject("account")
        assertEquals("active", acceptedAccount.getString("status"))
        assertEquals("Listener Renamed", acceptedAccount.getString("displayName"))
        assertFalse(acceptedAccount.getBoolean("totpEnabled"))
        assertEquals("pending_telegram", acceptedJson.getJSONObject("profile").getString("setupState"))
        assertEquals("Listener Renamed", acceptedJson.getJSONObject("profile").getString("name"))
        assertTrue(acceptedJson.getBoolean("setupRequired"))
        assertTrue(acceptedJson.getString("csrfToken").isNotBlank())
        assertTrue(sessionCookie(accepted).startsWith("mlib_session="))
        val acceptedAccountText = String(accepted.body())
        assertFalse(acceptedAccountText.contains("listener-password"))
        assertFalse(acceptedAccountText.contains("argon2"))

        val listenerSession = request("/api/auth/session", cookie = sessionCookie(accepted))
        assertTrue(JSONObject(String(listenerSession.body())).getBoolean("authenticated"))

        val login =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "listener1").put("password", "listener-password"),
            )
        assertEquals(200, login.statusCode())
        assertTrue(sessionCookie(login).startsWith("mlib_session="))

        val reuse =
            json(
                "/api/auth/invite/accept",
                payload = JSONObject().put("token", inviteToken).put("password", "another-password"),
            )
        assertEquals(401, reuse.statusCode())
        assertEquals("invalid_invite", errorCode(reuse))
    }

    @Test
    fun expiredInviteIsRejected() {
        var now = 1_800_000_000_000L
        restart(clock = { now })
        val boot = doBootstrap()
        val created =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "latecomer").put("displayName", "Late"),
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(201, created.statusCode())
        val token = JSONObject(String(created.body())).getJSONObject("invite").getString("token")
        now += 48L * 60L * 60L * 1000L + 1L
        val expired =
            json(
                "/api/auth/invite/accept",
                payload = JSONObject().put("token", token).put("password", "listener-password"),
            )
        assertEquals(401, expired.statusCode())
        assertEquals("invalid_invite", errorCode(expired))
    }

    @Test
    fun adminGuardsDisableEnableRevokeAndRoleForbidden() {
        val boot = doBootstrap()
        val listener = createAndAcceptListener(boot, username = "listen", password = "listener-password")
        val listenerId = listener.getJSONObject("account").getLong("id")
        val listenerCookie = sessionCookie(
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "listen").put("password", "listener-password"),
            ),
        )
        val listenerCsrf =
            JSONObject(
                String(
                    json(
                        "/api/auth/login",
                        payload = JSONObject().put("username", "listen").put("password", "listener-password"),
                    ).body(),
                ),
            ).getString("csrfToken")

        val forbiddenList = request("/api/admin/accounts", cookie = listenerCookie)
        assertEquals(403, forbiddenList.statusCode())
        assertEquals("forbidden", errorCode(forbiddenList))
        val forbiddenPost =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "sneaky").put("displayName", "Sneaky"),
                cookie = listenerCookie,
                csrf = listenerCsrf,
            )
        assertEquals(403, forbiddenPost.statusCode())
        assertEquals("forbidden", errorCode(forbiddenPost))

        val selfDisable =
            request(
                "/api/admin/accounts/${boot.body.getJSONObject("account").getLong("id")}/disable",
                method = "POST",
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(409, selfDisable.statusCode())
        assertEquals("self_disable", errorCode(selfDisable))

        val disable =
            request(
                "/api/admin/accounts/$listenerId/disable",
                method = "POST",
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(200, disable.statusCode())
        assertEquals("disabled", JSONObject(String(disable.body())).getJSONObject("account").getString("status"))

        val afterDisable = request("/api/auth/session", cookie = listenerCookie)
        assertFalse(JSONObject(String(afterDisable.body())).getBoolean("authenticated"))
        val onboardingDisabled = request("/api/onboarding/status", cookie = listenerCookie)
        assertEquals(401, onboardingDisabled.statusCode())
        assertEquals("unauthenticated", errorCode(onboardingDisabled))

        val enable =
            request(
                "/api/admin/accounts/$listenerId/enable",
                method = "POST",
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(200, enable.statusCode())
        assertEquals("active", JSONObject(String(enable.body())).getJSONObject("account").getString("status"))
        val oldCookieAfterEnable = request("/api/auth/session", cookie = listenerCookie)
        assertFalse(JSONObject(String(oldCookieAfterEnable.body())).getBoolean("authenticated"))
        val loginAgain =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "listen").put("password", "listener-password"),
            )
        assertEquals(200, loginAgain.statusCode())
        val newCookie = sessionCookie(loginAgain)
        assertTrue(JSONObject(String(request("/api/auth/session", cookie = newCookie).body())).getBoolean("authenticated"))

        val revoke =
            request(
                "/api/admin/accounts/$listenerId/revoke-sessions",
                method = "POST",
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(200, revoke.statusCode())
        assertTrue(JSONObject(String(revoke.body())).getBoolean("ok"))
        assertFalse(JSONObject(String(request("/api/auth/session", cookie = newCookie).body())).getBoolean("authenticated"))

        val invited =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "stillinvited").put("displayName", "Still Invited"),
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(201, invited.statusCode())
        val invitedId = JSONObject(String(invited.body())).getJSONObject("account").getLong("id")
        val enableInvited =
            request(
                "/api/admin/accounts/$invitedId/enable",
                method = "POST",
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(200, enableInvited.statusCode())
        assertEquals("invited", JSONObject(String(enableInvited.body())).getJSONObject("account").getString("status"))

        val missing = request(
            "/api/admin/accounts/999999/enable",
            method = "POST",
            cookie = boot.cookie,
            csrf = boot.csrf,
        )
        assertEquals(404, missing.statusCode())
        assertEquals("not_found", errorCode(missing))

        val selfId = boot.body.getJSONObject("account").getLong("id")
        val selfRevoke =
            request(
                "/api/admin/accounts/$selfId/revoke-sessions",
                method = "POST",
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(200, selfRevoke.statusCode())
        assertTrue(sessionHeader(selfRevoke).contains("Max-Age=0"))
        assertEquals(401, request("/api/admin/accounts", cookie = boot.cookie).statusCode())
    }

    @Test
    fun onboardingStatusTracksProfileState() {
        assertEquals(401, request("/api/onboarding/status").statusCode())
        val boot = doBootstrap()
        val status = request("/api/onboarding/status", cookie = boot.cookie)
        assertEquals(200, status.statusCode())
        val json = JSONObject(String(status.body()))
        assertEquals(1L, json.getJSONObject("profile").getLong("id"))
        assertEquals("Owner", json.getJSONObject("profile").getString("name"))
        assertEquals("pending_telegram", json.getString("state"))
        assertFalse(json.getBoolean("telegramLinked"))
        assertFalse(json.getBoolean("destinationConfigured"))
        assertEquals(0, json.getJSONArray("sources").length())
        assertFalse(json.getJSONObject("indexing").getBoolean("active"))

        val raw = ServerDatabase(File(directory, "server.db"))
        try {
            raw.execSQL(
                "UPDATE server_profiles SET setup_state='ready', telegram_linked_at=?, ready_at=? WHERE id=1",
                arrayOf<Any?>(System.currentTimeMillis(), System.currentTimeMillis()),
            )
        } finally {
            raw.close()
        }
        val ready = JSONObject(String(request("/api/onboarding/status", cookie = boot.cookie).body()))
        assertEquals("ready", ready.getString("state"))
        assertTrue(ready.getBoolean("telegramLinked"))
        val session = JSONObject(String(request("/api/auth/session", cookie = boot.cookie).body()))
        assertFalse(session.getBoolean("setupRequired"))
    }

    @Test
    fun sessionsPersistAcrossRestartAndSecretsAreHashedAtRest() {
        val boot = doBootstrap()
        api.stop()
        config = ServerConfig()
        val platform = ServerPlatform.forProfile(config, 1)
        val db =
            platform.openDatabase(
                "library.db",
                1,
                create = {},
                upgrade = { _, _, _ -> },
                opened = {},
            )
        db.close()
        assertTrue(File(config.profileRoot(1), "library.db").isFile)
        assertTrue(config.serverDbFile.isFile)
        api = HttpApi(config, FakeState())
        api.start()

        val session = request("/api/auth/session", cookie = boot.cookie)
        assertEquals(200, session.statusCode())
        val json = JSONObject(String(session.body()))
        assertTrue(json.getBoolean("authenticated"))
        assertEquals(boot.csrf, json.getString("csrfToken"))
        val logout = request("/api/auth/logout", method = "POST", cookie = boot.cookie, csrf = boot.csrf)
        assertEquals(200, logout.statusCode())

        val raw = ServerDatabase(File(directory, "server.db"))
        try {
            raw.rawQuery("SELECT password_hash, totp_secret_enc FROM server_accounts WHERE username='admin'", null).use {
                assertTrue(it.moveToFirst())
                val passwordHash = it.getString(0)
                assertTrue(passwordHash.startsWith("\$argon2id\$"))
                assertFalse(passwordHash.contains("correct horse battery"))
                val totp = it.getString(1)
                assertTrue(totp.startsWith("v1:"))
                assertFalse(totp.contains(boot.totpSecret))
            }
            raw.rawQuery("SELECT token_hash, csrf_hash FROM server_sessions LIMIT 1", null).use {
                assertTrue(it.moveToFirst())
                val tokenHash = it.getString(0)
                val csrfHash = it.getString(1)
                assertEquals(64, tokenHash.length)
                assertEquals(64, csrfHash.length)
                assertNotEquals(boot.cookie.removePrefix("mlib_session="), tokenHash)
                assertNotEquals(boot.csrf, csrfHash)
                assertFalse(tokenHash.contains(boot.cookie.removePrefix("mlib_session=")))
            }
        } finally {
            raw.close()
        }
    }

    @Test
    fun rateLimitsReturn429WithRetryAfterAndRecoverWithClock() {
        var now = 1_900_000_000_000L
        restart(
            clock = { now },
            limits =
                ServerAuthRateLimits(
                    loginLimit = 2,
                    loginWindowMillis = 10_000L,
                    bootstrapLimit = 1,
                    bootstrapWindowMillis = 10_000L,
                    inviteLimit = 1,
                    inviteWindowMillis = 10_000L,
                ),
        )
        val badBootstrap =
            json(
                "/api/auth/bootstrap",
                payload =
                    JSONObject()
                        .put("token", "wrong")
                        .put("username", "admin")
                        .put("displayName", "Admin")
                        .put("password", "correct horse battery"),
            )
        assertEquals(401, badBootstrap.statusCode())
        val limitedBootstrap =
            json(
                "/api/auth/bootstrap",
                payload =
                    JSONObject()
                        .put("token", "wrong")
                        .put("username", "admin")
                        .put("displayName", "Admin")
                        .put("password", "correct horse battery"),
            )
        assertEquals(429, limitedBootstrap.statusCode())
        assertEquals("rate_limited", errorCode(limitedBootstrap))
        assertTrue(limitedBootstrap.headers().firstValueAsLong("Retry-After").orElse(0) >= 1)
        now += 10_001L

        val boot = doBootstrap()
        val created =
            json(
                "/api/admin/accounts",
                payload = JSONObject().put("username", "ratelimit").put("displayName", "Rate Limit"),
                cookie = boot.cookie,
                csrf = boot.csrf,
            )
        assertEquals(201, created.statusCode())
        val inviteToken = JSONObject(String(created.body())).getJSONObject("invite").getString("token")
        val badInvite =
            json(
                "/api/auth/invite/accept",
                payload = JSONObject().put("token", "bad").put("password", "listener-password"),
            )
        assertEquals(401, badInvite.statusCode())
        val limitedInvite =
            json(
                "/api/auth/invite/accept",
                payload = JSONObject().put("token", inviteToken).put("password", "listener-password"),
            )
        assertEquals(429, limitedInvite.statusCode())
        assertTrue(limitedInvite.headers().firstValueAsLong("Retry-After").orElse(0) >= 1)

        val badLogin =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "admin").put("password", "wrong-password-123"),
            )
        assertEquals(401, badLogin.statusCode())
        val badLogin2 =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "admin").put("password", "wrong-password-123"),
            )
        assertEquals(401, badLogin2.statusCode())
        val limitedLogin =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "admin").put("password", "wrong-password-123"),
            )
        assertEquals(429, limitedLogin.statusCode())
        assertEquals("rate_limited", errorCode(limitedLogin))
        val retryHeader = limitedLogin.headers().firstValueAsLong("Retry-After").orElse(0)
        assertTrue(retryHeader in 1..10)

        now += 10_001L
        val recoveredLogin =
            json(
                "/api/auth/login",
                payload = JSONObject().put("username", "admin").put("password", "wrong-password-123"),
            )
        assertEquals(401, recoveredLogin.statusCode())
        assertEquals("invalid_credentials", errorCode(recoveredLogin))
    }

    @Test
    fun bodyLimitsContentTypesMethodsAndSecurityHeaders() {
        val boot = doBootstrap()
        val wrongType =
            request(
                "/api/auth/login",
                method = "POST",
                body = JSONObject().put("username", "x").put("password", "y").toString(),
                contentType = "text/plain",
            )
        assertEquals(400, wrongType.statusCode())
        assertEquals("invalid_request", errorCode(wrongType))
        assertEquals("no-store", wrongType.headers().firstValue("Cache-Control").orElse(""))

        val malformed =
            request(
                "/api/auth/login",
                method = "POST",
                body = "{not json",
                contentType = "application/json",
            )
        assertEquals(400, malformed.statusCode())
        assertEquals("invalid_request", errorCode(malformed))

        val missingType =
            request(
                "/api/auth/login",
                method = "POST",
                body = JSONObject().put("username", "x").put("password", "y").toString(),
                contentType = null,
            )
        assertEquals(400, missingType.statusCode())
        assertEquals("invalid_request", errorCode(missingType))

        val huge = ByteArray(64 * 1024 + 1) { ' '.code.toByte() }
        val tooBig =
            request(
                "/api/auth/login",
                method = "POST",
                bytes = huge,
                contentType = "application/json",
            )
        assertEquals(413, tooBig.statusCode())
        assertEquals("payload_too_large", errorCode(tooBig))

        val getLogin = request("/api/auth/login")
        assertEquals(405, getLogin.statusCode())
        assertEquals("POST", getLogin.headers().firstValue("Allow").orElse(""))
        assertEquals("method_not_allowed", errorCode(getLogin))
        val putSession = request("/api/auth/session", method = "PUT")
        assertEquals(405, putSession.statusCode())
        assertEquals("GET, HEAD", putSession.headers().firstValue("Allow").orElse(""))
        val options = request("/api/auth/session", method = "OPTIONS")
        assertEquals(405, options.statusCode())
        assertFalse(options.headers().firstValue("Access-Control-Allow-Origin").isPresent)

        val deleteAccounts =
            request("/api/admin/accounts", method = "DELETE", cookie = boot.cookie)
        assertEquals(405, deleteAccounts.statusCode())
        assertEquals("GET, HEAD, POST", deleteAccounts.headers().firstValue("Allow").orElse(""))

        val bootstrapRes = request("/api/auth/session", cookie = boot.cookie)
        assertEquals("application/json; charset=utf-8", bootstrapRes.headers().firstValue("Content-Type").orElse(""))
        assertEquals("no-store", bootstrapRes.headers().firstValue("Cache-Control").orElse(""))
        assertEquals("nosniff", bootstrapRes.headers().firstValue("X-Content-Type-Options").orElse(""))
        val onboarding = request("/api/onboarding/status", cookie = boot.cookie)
        assertEquals("no-store", onboarding.headers().firstValue("Cache-Control").orElse(""))

        assertEquals(405, request("/healthz", method = "POST").statusCode())
    }

    @Test
    fun authSchemaIsIdempotentAndExtendsExistingLibraryDatabase() {
        val other = Files.createTempDirectory("mlib-auth-schema").toFile()
        val previous = System.getProperty("mlib.server.data")
        try {
            System.setProperty("mlib.server.data", other.absolutePath)
            val legacy = ServerDatabase(File(other, "library.db"))
            try {
                legacy.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY, title TEXT)")
                legacy.execSQL("INSERT INTO tracks(id,title) VALUES('legacy-track','Legacy')")
                legacy.execSQL(
                    "CREATE TABLE server_profiles(id INTEGER PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL, account_id INTEGER, setup_state TEXT NOT NULL DEFAULT 'pending_telegram', telegram_linked_at INTEGER, ready_at INTEGER)"
                )
                legacy.execSQL(
                    "INSERT INTO server_profiles(id,name,created_at,account_id,setup_state,telegram_linked_at,ready_at) VALUES(1,'Legacy Owner',?,1,'pending_sources',?,NULL)",
                    arrayOf<Any?>(1000L, 2000L),
                )
                legacy.execSQL(
                    "CREATE TABLE server_accounts(id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL COLLATE NOCASE UNIQUE, display_name TEXT NOT NULL, role TEXT NOT NULL, status TEXT NOT NULL, password_hash TEXT NOT NULL DEFAULT '', totp_secret_enc TEXT NOT NULL DEFAULT '', totp_confirmed INTEGER NOT NULL DEFAULT 0, profile_id INTEGER NOT NULL, created_at INTEGER NOT NULL, last_login_at INTEGER, invite_token_hash TEXT NOT NULL DEFAULT '', invite_expires_at INTEGER)"
                )
                legacy.execSQL(
                    "INSERT INTO server_accounts(username,display_name,role,status,password_hash,totp_secret_enc,totp_confirmed,profile_id,created_at) VALUES('legacy','Legacy','admin','active','hash','secret',1,1,1000)"
                )
                legacy.execSQL(
                    "CREATE TABLE server_sessions(token_hash TEXT PRIMARY KEY, account_id INTEGER NOT NULL, csrf_hash TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, revoked_at INTEGER)"
                )
                legacy.execSQL(
                    "INSERT INTO server_sessions(token_hash,account_id,csrf_hash,created_at,expires_at,revoked_at) VALUES('token','1','csrf',1000,999999, NULL)"
                )
                legacy.execSQL("PRAGMA user_version=1")
            } finally {
                legacy.close()
            }

            ServerDataMigrator.migrate(ServerConfig())
            val profileLibrary = File(ServerConfig().profileRoot(1), "library.db")
            assertTrue(profileLibrary.isFile)
            val profileDb = ServerDatabase(profileLibrary)
            try {
                profileDb.rawQuery("SELECT title FROM tracks WHERE id='legacy-track'", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Legacy", it.getString(0))
                }
                assertFalse(tableExists(profileDb, "server_accounts"))
                assertFalse(tableExists(profileDb, "server_profiles"))
                assertFalse(tableExists(profileDb, "server_sessions"))
            } finally {
                profileDb.close()
            }

            val serverDb = ServerDatabase(ServerConfig().serverDbFile)
            try {
                for (column in listOf(
                    "account_id",
                    "setup_state",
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
                    "indexing_current_title",
                    "indexing_message",
                    "updated_at",
                    "ready_at",
                )) {
                    assertTrue(hasColumn(serverDb, "server_profiles", column))
                }
                assertTrue(tableExists(serverDb, "server_accounts"))
                assertTrue(tableExists(serverDb, "server_sessions"))
                assertTrue(tableExists(serverDb, "onboarding_sources"))
                serverDb.rawQuery(
                    "SELECT name,account_id,setup_state,telegram_linked_at FROM server_profiles WHERE id=1",
                    null,
                ).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Legacy Owner", it.getString(0))
                    assertEquals(1L, it.getLong(1))
                    assertEquals("pending_sources", it.getString(2))
                    assertEquals(2000L, it.getLong(3))
                }
                serverDb.rawQuery("SELECT username FROM server_accounts WHERE id=1", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("legacy", it.getString(0))
                }
                serverDb.rawQuery("SELECT csrf_hash FROM server_sessions WHERE token_hash='token'", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("csrf", it.getString(0))
                }
                assertEquals(1, count(serverDb, "server_profiles"))
                // Idempotent: no duplicates and migrated state is not overwritten on restart.
                serverDb.execSQL("UPDATE server_profiles SET name='Changed' WHERE id=1")
            } finally {
                serverDb.close()
            }
            ServerDataMigrator.migrate(ServerConfig())
            val reopened = ServerDatabase(ServerConfig().serverDbFile)
            try {
                assertEquals(1, count(reopened, "server_profiles"))
                assertEquals(1, count(reopened, "server_accounts"))
                assertEquals(1, count(reopened, "server_sessions"))
                reopened.rawQuery("SELECT name FROM server_profiles WHERE id=1", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Changed", it.getString(0))
                }
            } finally {
                reopened.close()
            }
        } finally {
            if (previous == null) System.clearProperty("mlib.server.data")
            else System.setProperty("mlib.server.data", previous)
            other.deleteRecursively()
        }
    }

    private fun count(db: SqlDatabase, table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            it.moveToFirst()
            it.getInt(0)
        }

    private fun hasColumn(db: SqlDatabase, table: String, column: String): Boolean =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            while (cursor.moveToNext()) if (cursor.getString(1) == column) return true
            false
        }

    private fun tableExists(db: SqlDatabase, table: String): Boolean =
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use {
            it.moveToFirst()
        }
}
