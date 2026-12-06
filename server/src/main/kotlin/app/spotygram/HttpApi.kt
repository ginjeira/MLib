package app.spotygram

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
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

/**
 * Minimal Wave 1 HTTP surface: liveness, version, track index and ranged streaming.
 *
 * This listener speaks plain HTTP and is intended for loopback only. Remote
 * access must go through a TLS-terminating reverse proxy; the token is accepted
 * exclusively in the Authorization header, never in the query string.
 */
class HttpApi(
    private val config: ServerConfig,
    private val state: HttpState,
    private val version: String = BuildConfig.VERSION_NAME,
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
    private val server =
        HttpServer.create(InetSocketAddress(config.host, config.port), 64).apply {
            executor = this@HttpApi.executor
            createContext("/healthz") { exchange -> handle(exchange) { health(exchange) } }
            createContext("/api/version") { exchange -> handle(exchange) { version(exchange) } }
            createContext("/api/tracks") { exchange -> handle(exchange) { tracks(exchange) } }
            createContext("/api/stream") { exchange -> handle(exchange) { stream(exchange) } }
        }

    fun start() {
        server.start()
    }

    fun stop() {
        runCatching { server.stop(0) }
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
        } catch (error: Throwable) {
            System.err.println("MLib server request failed: ${exchange.requestURI}")
            error.printStackTrace()
            runCatching {
                send(
                    exchange,
                    500,
                    "application/json",
                    JSONObject().put("error", "internal").toString().toByteArray(),
                )
            }
        } finally {
            exchange.close()
        }
    }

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
}
