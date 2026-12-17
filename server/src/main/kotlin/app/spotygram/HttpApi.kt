package app.spotygram

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** The HTTP surface's view of the library and cache, kept fakeable for tests. */
interface HttpState {
    fun tracks(): List<Track>
    fun telegramReady(): Boolean
    suspend fun acquire(trackId: String): MediaCache.AcquireResult
    fun release(entry: MediaCache.Entry)
}

private class AppHttpState(private val app: SpotygramApp, private val cache: MediaCache) : HttpState {
    override fun tracks(): List<Track> = app.library.state.value.tracks

    override fun telegramReady(): Boolean =
        runCatching { app.telegram.auth.value.type }.getOrDefault("") == "authorizationStateReady"

    override suspend fun acquire(trackId: String): MediaCache.AcquireResult = cache.acquire(trackId)

    override fun release(entry: MediaCache.Entry) = cache.release(entry)
}

class ServerAuthRateLimits(
    val loginLimit: Int = 10,
    val loginWindowMillis: Long = 300_000L,
    val bootstrapLimit: Int = 10,
    val bootstrapWindowMillis: Long = 300_000L,
    val inviteLimit: Int = 10,
    val inviteWindowMillis: Long = 300_000L,
)

/**
 * Minimal HTTP surface: Wave 1 liveness/version/streaming plus Wave 2 auth,
 * admin account management and onboarding status.
 *
 * This listener speaks plain HTTP and is intended for loopback only. Remote
 * access must go through a TLS-terminating reverse proxy; the stream token is
 * accepted exclusively in the Authorization header, never in the query string.
 */
class HttpApi(
    private val config: ServerConfig,
    private val state: HttpState,
    private val version: String = BuildConfig.VERSION_NAME,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val rateLimits: ServerAuthRateLimits = ServerAuthRateLimits(),
) {
    constructor(app: SpotygramApp, cache: MediaCache, config: ServerConfig) :
        this(config, AppHttpState(app, cache))

    init {
        // The JDK server reads these once, when its implementation class is
        // initialized by HttpServer.create below. Bounding both request intake
        // and response writes means a slow peer cannot hold a worker or stream
        // slot forever. Defaults and overrides live in ServerConfig; an
        // explicit -Dsun.net.httpserver.* value is left untouched.
        if (System.getProperty("sun.net.httpserver.maxReqTime").isNullOrBlank()) {
            System.setProperty(
                "sun.net.httpserver.maxReqTime",
                config.httpMaxRequestSeconds.toString(),
            )
        }
        if (System.getProperty("sun.net.httpserver.maxRspTime").isNullOrBlank()) {
            System.setProperty(
                "sun.net.httpserver.maxRspTime",
                config.httpMaxResponseSeconds.toString(),
            )
        }
    }

    private val executor =
        ThreadPoolExecutor(
            config.httpThreads,
            config.httpThreads,
            0L,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(64),
            { task -> Thread(task, "MLib http").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
    private val streamGate = Semaphore(config.maxConcurrentStreams)
    private val authDb = ServerDatabase(File(config.dataDir, "library.db"))
    private val auth = ServerAuthService(config, authDb, clock)
    private val rateLimiter = SlidingWindowRateLimiter(clock)
    private val server =
        HttpServer.create(InetSocketAddress(config.host, config.port), 64).apply {
            executor = this@HttpApi.executor
            createContext("/healthz") { exchange -> handle(exchange) { health(exchange) } }
            createContext("/api/version") { exchange -> handle(exchange) { version(exchange) } }
            createContext("/api/tracks") { exchange -> handle(exchange) { tracks(exchange) } }
            createContext("/api/stream") { exchange -> handle(exchange) { stream(exchange) } }
            createContext("/api/auth") { exchange -> handle(exchange) { authRoutes(exchange) } }
            createContext("/api/admin") { exchange -> handle(exchange) { adminRoutes(exchange) } }
            createContext("/api/onboarding") { exchange -> handle(exchange) { onboardingRoutes(exchange) } }
        }

    fun start() {
        server.start()
    }

    fun stop() {
        runCatching { server.stop(0) }
        runCatching { authDb.close() }
        executor.shutdownNow()
        runCatching { executor.awaitTermination(5, TimeUnit.SECONDS) }
    }

    /** Actual bound port; useful when the configured port is 0. */
    internal fun boundPort(): Int = server.address.port

    /** Test seam: verifies that [stop] actually shuts the HTTP executor down. */
    internal fun executorShutdown(): Boolean = executor.isShutdown && executor.isTerminated

    private fun handle(exchange: HttpExchange, block: () -> Unit) {
        try {
            block()
        } catch (error: ApiError) {
            runCatching { sendApiError(exchange, error) }
        } catch (error: Throwable) {
            System.err.println("MLib server request failed: ${exchange.requestURI}")
            error.printStackTrace()
            runCatching {
                if (isNewApi(exchange.requestURI.path)) {
                    sendApiError(exchange, ApiError(500, "internal", "Internal server error."))
                } else {
                    send(
                        exchange,
                        500,
                        "application/json",
                        JSONObject().put("error", "internal").toString().toByteArray(),
                    )
                }
            }
        } finally {
            exchange.close()
        }
    }

    private fun isNewApi(path: String): Boolean =
        path.startsWith("/api/auth") || path.startsWith("/api/admin") || path.startsWith("/api/onboarding")

    private fun health(exchange: HttpExchange) {
        if (!allowedMethod(exchange)) return
        // Liveness only: no Telegram, cache or library diagnostics.
        send(exchange, 200, "application/json", JSONObject().put("status", "ok").toString().toByteArray())
    }

    private fun version(exchange: HttpExchange) {
        if (!allowedMethod(exchange)) return
        send(
            exchange,
            200,
            "application/json",
            JSONObject().put("version", version).put("format", 1).toString().toByteArray(),
        )
    }

    private fun tracks(exchange: HttpExchange) {
        if (!allowedMethod(exchange)) return
        if (!authorized(exchange)) return unauthorized(exchange)
        val limit = exchange.requestURI.query
            ?.split('&')
            ?.firstOrNull { it.startsWith("limit=") }
            ?.substringAfter('=')
            ?.toIntOrNull()
            ?.coerceIn(1, 500) ?: 100
        val all = state.tracks()
        val array = JSONArray()
        all.asSequence()
            .filter { it.fileId != 0 || it.path.isNotBlank() }
            .take(limit)
            .forEach { track ->
                array.put(
                    JSONObject()
                        .put("id", track.id)
                        .put("title", track.title)
                        .put("artist", track.artist)
                        .put("duration", track.duration)
                        .put("size", track.size)
                        .put("liked", track.liked)
                        .put("local", track.local)
                        .put("source", track.source),
                )
            }
        send(
            exchange,
            200,
            "application/json",
            JSONObject().put("tracks", array).put("total", all.size).toString().toByteArray(),
        )
    }

    private fun stream(exchange: HttpExchange) {
        if (!allowedMethod(exchange)) return
        if (!authorized(exchange)) return unauthorized(exchange)
        val trackId = exchange.requestURI.path.removePrefix("/api/stream/").trim('/')
        if (trackId.isBlank()) {
            send(exchange, 400, "text/plain", "Missing track id".toByteArray())
            return
        }
        if (!state.telegramReady()) {
            send(exchange, 503, "text/plain", "Telegram is not ready".toByteArray())
            return
        }
        if (!streamGate.tryAcquire()) {
            send(exchange, 503, "text/plain", "Too many streams".toByteArray())
            return
        }
        try {
            when (val result = runBlocking { state.acquire(trackId) }) {
                MediaCache.AcquireResult.Unavailable ->
                    send(exchange, 404, "text/plain", "Track not available".toByteArray())
                MediaCache.AcquireResult.Busy ->
                    send(exchange, 503, "text/plain", "Download already pending".toByteArray())
                is MediaCache.AcquireResult.Ready -> {
                    try {
                        serveFile(exchange, result.entry.path)
                    } finally {
                        state.release(result.entry)
                    }
                }
            }
        } finally {
            streamGate.release()
        }
    }

    private fun serveFile(exchange: HttpExchange, file: File) {
        val confined = MediaPaths.confined(config, file.path)
        if (confined == null) {
            send(exchange, 404, "text/plain", "Track not available".toByteArray())
            return
        }
        val size = confined.length()
        if (size <= 0) {
            send(exchange, 404, "text/plain", "Track not available".toByteArray())
            return
        }
        val type =
            when (confined.extension.lowercase()) {
                "flac" -> "audio/flac"
                "m4a", "mp4", "aac" -> "audio/mp4"
                "ogg", "opus" -> "audio/ogg"
                "wav" -> "audio/wav"
                else -> "audio/mpeg"
            }
        val head = exchange.requestMethod == "HEAD"
        val range = ByteRanges.parse(exchange.requestHeaders.getFirst("Range"), size)
        if (range is ByteRanges.Result.None) {
            exchange.responseHeaders.apply {
                set("Content-Type", type)
                set("Accept-Ranges", "bytes")
                set("Cache-Control", "private, max-age=3600")
            }
            sendHeaders(exchange, 200, size, head)
            if (!head) copyRange(exchange, confined, 0, size)
            return
        }
        if (range is ByteRanges.Result.Invalid) {
            exchange.responseHeaders.set("Content-Range", "bytes */$size")
            send(exchange, 416, "text/plain", "Range not satisfiable".toByteArray())
            return
        }
        val valid = range as ByteRanges.Result.Valid
        exchange.responseHeaders.apply {
            set("Content-Type", type)
            set("Accept-Ranges", "bytes")
            set("Content-Range", "bytes ${valid.start}-${valid.end}/$size")
            set("Cache-Control", "private, max-age=3600")
        }
        sendHeaders(exchange, 206, valid.length, head)
        if (!head) copyRange(exchange, confined, valid.start, valid.length)
    }

    private fun sendHeaders(exchange: HttpExchange, code: Int, length: Long, head: Boolean) {
        if (head) {
            // HEAD carries the GET metadata but no body.
            exchange.responseHeaders.set("Content-Length", length.toString())
            exchange.sendResponseHeaders(code, -1)
        } else {
            exchange.sendResponseHeaders(code, length)
        }
    }

    private fun copyRange(exchange: HttpExchange, file: File, start: Long, length: Long) {
        try {
            FileInputStream(file).use { input ->
                input.channel.position(start)
                exchange.responseBody.use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = length
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (read < 0) throw IOException("Media file truncated while streaming")
                        output.write(buffer, 0, read)
                        remaining -= read
                    }
                }
            }
        } catch (_: IOException) {
            // Client disconnect or a vanished file; headers are already sent.
        }
    }

    private fun allowedMethod(exchange: HttpExchange): Boolean {
        if (exchange.requestMethod == "GET" || exchange.requestMethod == "HEAD") return true
        exchange.responseHeaders.set("Allow", "GET, HEAD")
        send(exchange, 405, "text/plain", "Method not allowed".toByteArray())
        return false
    }

    private fun authorized(exchange: HttpExchange): Boolean {
        val token = config.streamToken
        val header = exchange.requestHeaders.getFirst("Authorization").orEmpty()
        if (!header.startsWith("Bearer ", ignoreCase = true)) return false
        val presented = header.substring(7).trim()
        if (presented.isEmpty() || token.isEmpty()) return false
        return MessageDigest.isEqual(
            presented.toByteArray(Charsets.UTF_8),
            token.toByteArray(Charsets.UTF_8),
        )
    }

    private fun unauthorized(exchange: HttpExchange) {
        exchange.responseHeaders.set("WWW-Authenticate", "Bearer")
        send(
            exchange,
            401,
            "application/json",
            JSONObject().put("error", "unauthorized").toString().toByteArray(),
        )
    }

    private fun authRoutes(exchange: HttpExchange) {
        when (exchange.requestURI.path) {
            "/api/auth/session" -> {
                requireMethod(exchange, setOf("GET", "HEAD"), "GET, HEAD")
                val session = auth.authenticate(sessionCookie(exchange))
                sendJson(exchange, 200, auth.sessionResponse(session), noStore = true)
            }
            "/api/auth/login" -> {
                requireMethod(exchange, setOf("POST"), "POST")
                login(exchange)
            }
            "/api/auth/logout" -> {
                requireMethod(exchange, setOf("POST"), "POST")
                logout(exchange)
            }
            "/api/auth/bootstrap" -> {
                requireMethod(exchange, setOf("POST"), "POST")
                bootstrap(exchange)
            }
            "/api/auth/invite/accept" -> {
                requireMethod(exchange, setOf("POST"), "POST")
                acceptInvite(exchange)
            }
            else -> throw ApiError(404, "not_found", "Not found.")
        }
    }

    private fun onboardingRoutes(exchange: HttpExchange) {
        when (exchange.requestURI.path) {
            "/api/onboarding/status" -> {
                requireMethod(exchange, setOf("GET", "HEAD"), "GET, HEAD")
                val session = requireSession(exchange)
                sendJson(exchange, 200, auth.onboardingStatus(session), noStore = true)
            }
            else -> throw ApiError(404, "not_found", "Not found.")
        }
    }

    private fun adminRoutes(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val match = ADMIN_ACTION.matchEntire(path)
        if (path == "/api/admin/accounts") {
            if (exchange.requestMethod !in setOf("GET", "HEAD", "POST")) {
                exchange.responseHeaders.set("Allow", "GET, HEAD, POST")
                throw ApiError(405, "method_not_allowed", "Method not allowed.")
            }
        } else if (match != null) {
            requireMethod(exchange, setOf("POST"), "POST")
        }
        val session = requireSession(exchange)
        if (session.account.role != "admin" || !session.account.totpEnabled) {
            throw ApiError(403, "forbidden", "Administrator access is required.")
        }
        if (path == "/api/admin/accounts") {
            when (exchange.requestMethod) {
                "GET", "HEAD" -> {
                    val accounts = JSONArray()
                    auth.accounts().forEach { (account, profile) ->
                        accounts.put(auth.adminAccountJson(account, profile))
                    }
                    sendJson(
                        exchange,
                        200,
                        JSONObject().put("accounts", accounts),
                        noStore = true,
                    )
                }
                "POST" -> {
                    requireCsrf(exchange, session)
                    val body = readJsonObject(exchange)
                    val username = requiredString(body, "username")
                    val displayName = requiredString(body, "displayName")
                    val role = optionalString(body, "role")
                    val outcome = auth.createInviteAccount(username, displayName, role)
                    val invite =
                        JSONObject()
                            .put("token", outcome.token)
                            .put("expiresAt", auth.formatDate(outcome.expiresAt))
                            .put("acceptPath", "/invite?token=${outcome.token}")
                    sendJson(
                        exchange,
                        201,
                        JSONObject()
                            .put("account", auth.adminAccountJson(outcome.account, outcome.profile))
                            .put("invite", invite),
                        noStore = true,
                    )
                }
                else -> error("unreachable")
            }
            return
        }
        if (match != null) {
            requireCsrf(exchange, session)
            val id = match.groupValues[1].toLongOrNull()
                ?: throw ApiError(404, "not_found", "Account not found.")
            when (match.groupValues[2]) {
                "disable" -> {
                    val (account, profile) = auth.disableAccount(id, session.account.id)
                    sendJson(
                        exchange,
                        200,
                        JSONObject().put("account", auth.adminAccountJson(account, profile)),
                        noStore = true,
                    )
                }
                "enable" -> {
                    val (account, profile) = auth.enableAccount(id)
                    sendJson(
                        exchange,
                        200,
                        JSONObject().put("account", auth.adminAccountJson(account, profile)),
                        noStore = true,
                    )
                }
                "revoke-sessions" -> {
                    auth.revokeAccountSessions(id)
                    if (id == session.account.id) {
                        exchange.responseHeaders.add("Set-Cookie", sessionCookieHeader("", 0))
                    }
                    sendJson(
                        exchange,
                        200,
                        JSONObject().put("ok", true),
                        noStore = true,
                    )
                }
                else -> throw ApiError(404, "not_found", "Not found.")
            }
            return
        }
        throw ApiError(404, "not_found", "Not found.")
    }

    private fun login(exchange: HttpExchange) {
        val key = "login:${remoteIp(exchange)}"
        checkRateLimit(key, rateLimits.loginLimit, rateLimits.loginWindowMillis)
        val body = readJsonObject(exchange)
        val username = requiredString(body, "username")
        val password = requiredString(body, "password")
        val totp = optionalString(body, "totp")
        try {
            val session = auth.login(username, password, totp, sessionCookie(exchange))
            sendAuthResponse(exchange, 200, auth.authResponse(session), session)
        } catch (error: ApiError) {
            if (error.status == 401) {
                rateLimiter.recordFailure(key, rateLimits.loginLimit, rateLimits.loginWindowMillis)
            }
            throw error
        }
    }

    private fun logout(exchange: HttpExchange) {
        val session = requireSession(exchange)
        requireCsrf(exchange, session)
        auth.revokeSession(session)
        exchange.responseHeaders.add("Set-Cookie", sessionCookieHeader("", 0))
        sendJson(exchange, 200, JSONObject().put("ok", true), noStore = true)
    }

    private fun bootstrap(exchange: HttpExchange) {
        val key = "bootstrap:${remoteIp(exchange)}"
        checkRateLimit(key, rateLimits.bootstrapLimit, rateLimits.bootstrapWindowMillis)
        val body = readJsonObject(exchange)
        val token = requiredString(body, "token")
        val username = requiredString(body, "username")
        val displayName = requiredString(body, "displayName")
        val password = requiredString(body, "password")
        try {
            when (val result = auth.bootstrap(token, username, displayName, password, sessionCookie(exchange))) {
                is BootstrapResult.AlreadyCompleted ->
                    throw ApiError(409, "bootstrap_already_completed", "Admin bootstrap has already been completed.")
                is BootstrapResult.Created -> {
                    val outcome = result.outcome
                    sendAuthResponse(
                        exchange,
                        200,
                        auth.authResponse(outcome.session, outcome),
                        outcome.session,
                    )
                }
            }
        } catch (error: ApiError) {
            if (error.status == 401) {
                rateLimiter.recordFailure(key, rateLimits.bootstrapLimit, rateLimits.bootstrapWindowMillis)
            }
            throw error
        }
    }

    private fun acceptInvite(exchange: HttpExchange) {
        val key = "invite:${remoteIp(exchange)}"
        checkRateLimit(key, rateLimits.inviteLimit, rateLimits.inviteWindowMillis)
        val body = readJsonObject(exchange)
        val token = requiredString(body, "token")
        val password = requiredString(body, "password")
        val displayName = optionalString(body, "displayName")
        try {
            val session = auth.acceptInvite(token, password, displayName, sessionCookie(exchange))
            sendAuthResponse(exchange, 200, auth.authResponse(session), session)
        } catch (error: ApiError) {
            if (error.status == 401) {
                rateLimiter.recordFailure(key, rateLimits.inviteLimit, rateLimits.inviteWindowMillis)
            }
            throw error
        }
    }

    private fun requireSession(exchange: HttpExchange): AuthSession =
        auth.authenticate(sessionCookie(exchange))
            ?: throw ApiError(401, "unauthenticated", "Authentication is required.")

    private fun requireCsrf(exchange: HttpExchange, session: AuthSession) {
        if (!auth.verifyCsrf(session, exchange.requestHeaders.getFirst("X-CSRF-Token"))) {
            throw ApiError(403, "csrf_invalid", "Invalid or missing CSRF token.")
        }
    }

    private fun checkRateLimit(key: String, limit: Int, windowMillis: Long) {
        val retryAfter = rateLimiter.retryAfterSeconds(key, limit, windowMillis)
        if (retryAfter != null) {
            throw ApiError(429, "rate_limited", "Too many attempts; try again later.", retryAfterSeconds = retryAfter)
        }
    }

    private fun sendAuthResponse(exchange: HttpExchange, status: Int, payload: JSONObject, session: AuthSession) {
        exchange.responseHeaders.add("Set-Cookie", sessionCookieHeader(session.rawToken, ServerAuthService.SESSION_TTL_SECONDS))
        sendJson(exchange, status, payload, noStore = true)
    }

    private fun sessionCookieHeader(token: String, maxAgeSeconds: Long): String =
        buildString {
            append("mlib_session=").append(token)
            append("; HttpOnly")
            if (config.cookieSecure) append("; Secure")
            append("; SameSite=Lax; Path=/; Max-Age=").append(maxAgeSeconds)
        }

    private fun sessionCookie(exchange: HttpExchange): String? {
        val headers = exchange.requestHeaders["Cookie"] ?: return null
        for (header in headers) {
            for (part in header.split(';')) {
                val index = part.indexOf('=')
                if (index <= 0) continue
                if (part.substring(0, index).trim() == SESSION_COOKIE_NAME) {
                    val raw = part.substring(index + 1).trim()
                    return if (raw.length >= 2 && raw.first() == '"' && raw.last() == '"') {
                        raw.substring(1, raw.length - 1)
                    } else {
                        raw
                    }
                }
            }
        }
        return null
    }

    private fun requireMethod(exchange: HttpExchange, allowed: Set<String>, allowHeader: String) {
        if (exchange.requestMethod in allowed) return
        exchange.responseHeaders.set("Allow", allowHeader)
        throw ApiError(405, "method_not_allowed", "Method not allowed.")
    }

    private fun readJsonObject(exchange: HttpExchange): JSONObject {
        val contentType = exchange.requestHeaders.getFirst("Content-Type").orEmpty()
        if (!contentType.substringBefore(';').trim().equals("application/json", ignoreCase = true)) {
            throw ApiError(400, "invalid_request", "Content-Type must be application/json.")
        }
        val declared = exchange.requestHeaders.getFirst("Content-Length")?.toLongOrNull()
        if (declared != null && declared > MAX_BODY_BYTES) {
            throw ApiError(413, "payload_too_large", "Request body is too large.")
        }
        val bytes =
            try {
                val output = ByteArrayOutputStream()
                exchange.requestBody.use { input ->
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_BODY_BYTES) {
                            throw ApiError(413, "payload_too_large", "Request body is too large.")
                        }
                        output.write(buffer, 0, read)
                    }
                }
                output.toByteArray()
            } catch (error: ApiError) {
                throw error
            } catch (_: IOException) {
                throw ApiError(400, "invalid_request", "Could not read request body.")
            }
        val text = String(bytes, Charsets.UTF_8)
        if (text.isBlank()) throw ApiError(400, "invalid_request", "Request body is required.")
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            throw ApiError(400, "invalid_request", "Malformed JSON body.")
        }
    }

    private fun requiredString(body: JSONObject, field: String): String {
        val value = body.opt(field)
        if (value !is String) {
            throw ApiError(400, "validation_error", "Field '$field' is required.", field = field)
        }
        return value
    }

    private fun optionalString(body: JSONObject, field: String): String? {
        if (!body.has(field) || body.isNull(field)) return null
        val value = body.opt(field)
        if (value !is String) {
            throw ApiError(400, "validation_error", "Field '$field' must be a string.", field = field)
        }
        return value
    }

    private fun remoteIp(exchange: HttpExchange): String =
        exchange.remoteAddress?.address?.hostAddress ?: "unknown"

    private fun sendJson(
        exchange: HttpExchange,
        code: Int,
        payload: JSONObject,
        noStore: Boolean,
    ) {
        if (noStore) exchange.responseHeaders.set("Cache-Control", "no-store")
        send(exchange, code, "application/json", payload.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendApiError(exchange: HttpExchange, error: ApiError) {
        error.retryAfterSeconds?.let {
            exchange.responseHeaders.set("Retry-After", it.toString())
        }
        val detail =
            JSONObject()
                .put("code", error.code)
                .put("message", error.message)
        error.field?.let { detail.put("field", it) }
        sendJson(
            exchange,
            error.status,
            JSONObject().put("error", detail),
            noStore = isNewApi(exchange.requestURI.path),
        )
    }

    internal fun rejectUnlessSetupReady(exchange: HttpExchange, session: AuthSession): Boolean {
        if (!session.setupRequired) return true
        sendApiError(exchange, ApiError(403, "setup_required", "Complete onboarding before using this endpoint."))
        return false
    }

    private fun send(exchange: HttpExchange, code: Int, type: String, body: ByteArray) {
        exchange.responseHeaders.apply {
            set("Content-Type", "$type; charset=utf-8")
            set("X-Content-Type-Options", "nosniff")
        }
        if (exchange.requestMethod == "HEAD") {
            exchange.responseHeaders.set("Content-Length", body.size.toString())
            exchange.sendResponseHeaders(code, -1)
        } else {
            exchange.sendResponseHeaders(code, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
    }

    private companion object {
        const val SESSION_COOKIE_NAME = "mlib_session"
        const val MAX_BODY_BYTES = 64 * 1024
        val ADMIN_ACTION = Regex("^/api/admin/accounts/([0-9]+)/(disable|enable|revoke-sessions)$")
    }
}
