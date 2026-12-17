package app.spotygram

import java.io.File
import java.net.CookieManager
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Live HTTP smoke for the auth/admin contract consumed by MLib Web W5.1a.
 * Runs entirely in-process with a temp data dir and a fake HttpState, without
 * Telegram/TDLib, and uses browser-like CookieManager clients.
 */
class ServerAuthHttpContractTest {
    private lateinit var directory: File
    private lateinit var config: ServerConfig
    private lateinit var api: HttpApi
    private lateinit var adminClient: HttpClient
    private lateinit var listenerClient: HttpClient
    private lateinit var adminCookies: CookieManager
    private lateinit var listenerCookies: CookieManager

    private val properties =
        listOf(
            "mlib.server.data",
            "mlib.server.host",
            "mlib.server.port",
            "mlib.admin.bootstrap.token",
            "mlib.cookie.secure",
        )

    private val bootstrapToken = "contract-bootstrap-token"
    private val adminPassword = "correct horse battery"
    private val listenerPassword = "listener-password"

    private class FakeState : HttpState {
        override fun tracks(): List<Track> = emptyList()
        override fun telegramReady(): Boolean = false
        override suspend fun acquire(trackId: String): MediaCache.AcquireResult =
            MediaCache.AcquireResult.Unavailable
        override fun release(entry: MediaCache.Entry) {}
    }

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("mlib-auth-contract").toFile()
        System.setProperty("mlib.server.data", directory.absolutePath)
        System.setProperty("mlib.server.host", "127.0.0.1")
        System.setProperty("mlib.server.port", "0")
        System.setProperty("mlib.admin.bootstrap.token", bootstrapToken)
        System.setProperty("mlib.cookie.secure", "false")
        config = ServerConfig()
        api = HttpApi(config, FakeState())
        api.start()
        adminCookies = CookieManager()
        listenerCookies = CookieManager()
        adminClient = newClient(adminCookies)
        listenerClient = newClient(listenerCookies)
    }

    @After
    fun tearDown() {
        if (::api.isInitialized) api.stop()
        properties.forEach(System::clearProperty)
        if (::directory.isInitialized) directory.deleteRecursively()
    }

    private fun newClient(cookies: CookieManager): HttpClient =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .cookieHandler(cookies)
            .build()

    private val base: String get() = "http://127.0.0.1:${api.boundPort()}"
    private val baseUri: URI get() = URI.create(base)

    private fun request(
        client: HttpClient,
        path: String,
        method: String = "GET",
        payload: JSONObject? = null,
        csrf: String? = null,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
        csrf?.let { builder.header("X-CSRF-Token", it) }
        if (payload != null) {
            builder.header("Content-Type", "application/json")
            builder.method(method, HttpRequest.BodyPublishers.ofString(payload.toString()))
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody())
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun json(response: HttpResponse<String>): JSONObject = JSONObject(response.body())

    private fun sessionCookieHeader(response: HttpResponse<String>): String =
        response.headers().allValues("Set-Cookie").firstOrNull { it.startsWith("mlib_session=") }
            ?: error("missing mlib_session Set-Cookie header")

    private fun cookieAttributes(header: String): List<String> =
        header.split(';').drop(1).map { it.trim() }

    private fun assertSessionCookie(header: String, maxAge: String) {
        val attributes = cookieAttributes(header)
        assertTrue("HttpOnly missing in $header", attributes.contains("HttpOnly"))
        assertTrue("SameSite=Lax missing in $header", attributes.contains("SameSite=Lax"))
        assertTrue("Path=/ missing in $header", attributes.contains("Path=/"))
        assertTrue("Max-Age=$maxAge missing in $header", attributes.contains("Max-Age=$maxAge"))
        assertFalse("Secure must be off for HTTP test config: $header", attributes.contains("Secure"))
    }

    private fun assertErrorEnvelope(response: HttpResponse<String>, status: Int, code: String): JSONObject {
        assertEquals(status, response.statusCode())
        assertEquals("application/json; charset=utf-8", response.headers().firstValue("Content-Type").orElse(""))
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""))
        val error = json(response).getJSONObject("error")
        assertEquals(code, error.getString("code"))
        assertTrue(error.getString("message").isNotBlank())
        return error
    }

    @Test
    fun webAuthContractCookieBootstrapInviteAdminAndLogoutFlow() {
        // Initial anonymous session shape used by AuthProvider.
        val initial = request(adminClient, "/api/auth/session")
        assertEquals(200, initial.statusCode())
        val initialJson = json(initial)
        assertFalse(initialJson.getBoolean("authenticated"))
        assertTrue(initialJson.getBoolean("bootstrapRequired"))
        assertFalse(initialJson.has("account"))
        assertFalse(initialJson.has("csrfToken"))

        // Bootstrap admin; contract fields used by BootstrapPage/AuthProvider.
        val bootstrap =
            request(
                adminClient,
                "/api/auth/bootstrap",
                method = "POST",
                payload =
                    JSONObject()
                        .put("token", bootstrapToken)
                        .put("username", "admin")
                        .put("displayName", "Administrator")
                        .put("password", adminPassword),
            )
        assertEquals(200, bootstrap.statusCode())
        val bootstrapCookie = sessionCookieHeader(bootstrap)
        assertSessionCookie(bootstrapCookie, "2592000")
        val bootstrapJson = json(bootstrap)
        val adminAccount = bootstrapJson.getJSONObject("account")
        assertTrue(adminAccount.getString("id").isNotBlank())
        assertEquals("admin", adminAccount.getString("username"))
        assertEquals("admin", adminAccount.getString("role"))
        assertEquals("active", adminAccount.getString("status"))
        assertTrue(adminAccount.getBoolean("totpEnabled"))
        val bootstrapProfile = bootstrapJson.getJSONObject("profile")
        assertTrue(bootstrapProfile.getString("id").isNotBlank())
        assertEquals("Owner", bootstrapProfile.getString("name"))
        assertEquals("pending_telegram", bootstrapProfile.getString("setupState"))
        val csrf = bootstrapJson.getString("csrfToken")
        assertTrue(csrf.isNotBlank())
        assertTrue(bootstrapJson.getBoolean("setupRequired"))
        val totp = bootstrapJson.getJSONObject("totp")
        val totpSecret = totp.getString("secret")
        assertTrue(totpSecret.isNotBlank())
        assertEquals(
            "otpauth://totp/MLib:admin?secret=$totpSecret&issuer=MLib&algorithm=SHA1&digits=6&period=30",
            totp.getString("otpauthUri"),
        )
        assertTrue(
            adminCookies.cookieStore.get(baseUri).any { it.name == "mlib_session" && it.isHttpOnly },
        )

        // CookieManager sends the session cookie back; session response matches web types.
        val session = request(adminClient, "/api/auth/session")
        assertEquals(200, session.statusCode())
        val sessionJson = json(session)
        assertTrue(sessionJson.getBoolean("authenticated"))
        assertFalse(sessionJson.getBoolean("bootstrapRequired"))
        assertTrue(sessionJson.getBoolean("setupRequired"))
        assertEquals(csrf, sessionJson.getString("csrfToken"))
        assertEquals(adminAccount.getString("id"), sessionJson.getJSONObject("account").getString("id"))
        assertEquals(
            "pending_telegram",
            sessionJson.getJSONObject("profile").getString("setupState"),
        )

        // Onboarding status shape consumed by OnboardingPage.
        val onboarding = request(adminClient, "/api/onboarding/status")
        assertEquals(200, onboarding.statusCode())
        val onboardingJson = json(onboarding)
        assertEquals(
            bootstrapProfile.getString("id"),
            onboardingJson.getJSONObject("profile").getString("id"),
        )
        assertEquals("Owner", onboardingJson.getJSONObject("profile").getString("name"))
        assertEquals("pending_telegram", onboardingJson.getString("state"))
        assertFalse(onboardingJson.getBoolean("telegramLinked"))
        assertFalse(onboardingJson.getBoolean("destinationConfigured"))
        assertEquals(0, onboardingJson.getJSONArray("sources").length())
        assertFalse(onboardingJson.getJSONObject("indexing").getBoolean("active"))

        // Server rejects non-listener invites; error envelope carries optional field.
        val invalidRole =
            request(
                adminClient,
                "/api/admin/accounts",
                method = "POST",
                payload =
                    JSONObject()
                        .put("username", "newadmin")
                        .put("displayName", "New Admin")
                        .put("role", "admin"),
                csrf = csrf,
            )
        assertEquals("role", assertErrorEnvelope(invalidRole, 400, "validation_error").getString("field"))

        // Admin creates a listener invite; response matches AdminCreateAccountResponse.
        val created =
            request(
                adminClient,
                "/api/admin/accounts",
                method = "POST",
                payload =
                    JSONObject()
                        .put("username", "listener")
                        .put("displayName", "Listener")
                        .put("role", "listener"),
                csrf = csrf,
            )
        assertEquals(201, created.statusCode())
        val createdJson = json(created)
        val createdAccount = createdJson.getJSONObject("account")
        assertTrue(createdAccount.getString("id").isNotBlank())
        assertEquals("listener", createdAccount.getString("role"))
        assertEquals("invited", createdAccount.getString("status"))
        assertEquals("pending_telegram", createdAccount.getString("setupState"))
        assertTrue(createdAccount.getString("profileId").isNotBlank())
        Instant.parse(createdAccount.getString("createdAt"))
        assertTrue(createdAccount.isNull("lastLoginAt"))
        val invite = createdJson.getJSONObject("invite")
        val inviteToken = invite.getString("token")
        assertEquals("/invite?token=$inviteToken", invite.getString("acceptPath"))
        val inviteExpiresAt = Instant.parse(invite.getString("expiresAt"))
        Instant.parse(createdAccount.getString("inviteExpiresAt"))

        // Second client accepts the invite using acceptPath's token; auto-login cookie.
        val accepted =
            request(
                listenerClient,
                "/api/auth/invite/accept",
                method = "POST",
                payload =
                    JSONObject()
                        .put("token", inviteToken)
                        .put("password", listenerPassword)
                        .put("displayName", "Listener Renamed"),
            )
        assertEquals(200, accepted.statusCode())
        assertSessionCookie(sessionCookieHeader(accepted), "2592000")
        val acceptedJson = json(accepted)
        val listenerAccount = acceptedJson.getJSONObject("account")
        val listenerId = listenerAccount.getString("id")
        assertTrue(listenerId.isNotBlank())
        assertEquals("listener", listenerAccount.getString("username"))
        assertEquals("Listener Renamed", listenerAccount.getString("displayName"))
        assertEquals("active", listenerAccount.getString("status"))
        assertFalse(listenerAccount.getBoolean("totpEnabled"))
        assertEquals("pending_telegram", acceptedJson.getJSONObject("profile").getString("setupState"))
        assertEquals("Listener Renamed", acceptedJson.getJSONObject("profile").getString("name"))
        assertTrue(acceptedJson.getBoolean("setupRequired"))
        assertTrue(acceptedJson.getString("csrfToken").isNotBlank())
        assertTrue(
            listenerCookies.cookieStore.get(baseUri).any { it.name == "mlib_session" && it.isHttpOnly },
        )
        val listenerSession = json(request(listenerClient, "/api/auth/session"))
        assertTrue(listenerSession.getBoolean("authenticated"))

        // Admin list with CookieManager; account fields expected by AdminPage.
        val list = request(adminClient, "/api/admin/accounts")
        assertEquals(200, list.statusCode())
        val accounts = json(list).getJSONArray("accounts")
        assertEquals(2, accounts.length())
        val adminRow = accounts.getJSONObject(0)
        assertEquals("admin", adminRow.getString("username"))
        assertTrue(adminRow.getString("id").isNotBlank())
        Instant.parse(adminRow.getString("createdAt"))
        Instant.parse(adminRow.getString("lastLoginAt"))
        assertTrue(adminRow.isNull("inviteExpiresAt"))
        val listenerRow = accounts.getJSONObject(1)
        assertEquals(listenerId, listenerRow.getString("id"))
        assertEquals("listener", listenerRow.getString("role"))
        assertEquals("active", listenerRow.getString("status"))
        assertEquals("pending_telegram", listenerRow.getString("setupState"))
        assertTrue(listenerRow.getString("profileId").isNotBlank())
        Instant.parse(listenerRow.getString("createdAt"))
        Instant.parse(listenerRow.getString("lastLoginAt"))
        assertTrue(listenerRow.isNull("inviteExpiresAt"))

        // Disable, enable and revoke sessions require CSRF and update web-visible state.
        val disableWithoutCsrf =
            request(adminClient, "/api/admin/accounts/$listenerId/disable", method = "POST")
        assertErrorEnvelope(disableWithoutCsrf, 403, "csrf_invalid")
        val disabled =
            request(adminClient, "/api/admin/accounts/$listenerId/disable", method = "POST", csrf = csrf)
        assertEquals(200, disabled.statusCode())
        assertEquals("disabled", json(disabled).getJSONObject("account").getString("status"))
        assertFalse(json(request(listenerClient, "/api/auth/session")).getBoolean("authenticated"))
        val enabled =
            request(adminClient, "/api/admin/accounts/$listenerId/enable", method = "POST", csrf = csrf)
        assertEquals(200, enabled.statusCode())
        assertEquals("active", json(enabled).getJSONObject("account").getString("status"))

        val relogin =
            request(
                listenerClient,
                "/api/auth/login",
                method = "POST",
                payload =
                    JSONObject()
                        .put("username", "listener")
                        .put("password", listenerPassword),
            )
        assertEquals(200, relogin.statusCode())
        val reloginCookie = sessionCookieHeader(relogin)
        assertSessionCookie(reloginCookie, "2592000")
        assertNotEquals(sessionCookieHeader(accepted).substringBefore(';'), reloginCookie.substringBefore(';'))
        assertTrue(json(request(listenerClient, "/api/auth/session")).getBoolean("authenticated"))
        val revoked =
            request(
                adminClient,
                "/api/admin/accounts/$listenerId/revoke-sessions",
                method = "POST",
                csrf = csrf,
            )
        assertEquals(200, revoked.statusCode())
        assertTrue(json(revoked).getBoolean("ok"))
        assertFalse(json(request(listenerClient, "/api/auth/session")).getBoolean("authenticated"))

        // Admin logout needs CSRF, clears the cookie with Max-Age=0 and returns {ok:true}.
        val logoutWithoutCsrf = request(adminClient, "/api/auth/logout", method = "POST")
        assertErrorEnvelope(logoutWithoutCsrf, 403, "csrf_invalid")
        val logout = request(adminClient, "/api/auth/logout", method = "POST", csrf = csrf)
        assertEquals(200, logout.statusCode())
        assertTrue(json(logout).getBoolean("ok"))
        val clear = sessionCookieHeader(logout)
        assertSessionCookie(clear, "0")
        assertTrue(clear.contains("mlib_session=;"))
        assertFalse(json(request(adminClient, "/api/auth/session")).getBoolean("authenticated"))

        assertNotNull(inviteExpiresAt)
        assertTrue(
            adminCookies.cookieStore.get(baseUri).none { it.name == "mlib_session" },
        )
    }
}
