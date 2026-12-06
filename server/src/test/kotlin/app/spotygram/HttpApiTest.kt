package app.spotygram

import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpApiTest {
    private lateinit var directory: File
    private lateinit var config: ServerConfig
    private lateinit var state: FakeState
    private lateinit var api: HttpApi
    private lateinit var client: HttpClient

    private val properties =
        listOf("mlib.server.data", "mlib.server.host", "mlib.server.port", "mlib.stream.token")

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("mlib-http-test").toFile()
        System.setProperty("mlib.server.data", directory.absolutePath)
        System.setProperty("mlib.server.host", "127.0.0.1")
        System.setProperty("mlib.server.port", "0")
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

    private val token: String get() = config.streamToken
    private val base: String get() = "http://127.0.0.1:${api.boundPort()}"

    private fun request(
        path: String,
        method: String = "GET",
        authorization: String? = null,
        range: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
        authorization?.let { builder.header("Authorization", it) }
        range?.let { builder.header("Range", it) }
        builder.method(method, HttpRequest.BodyPublishers.noBody())
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun track(id: String, fileId: Int = 1, path: String = ""): Track =
        Track(
            id = id,
            chatId = 1,
            messageId = 1,
            fileId = fileId,
            title = id,
            artist = "artist",
            duration = 1,
            size = 1,
            source = "source",
            date = 0,
            path = path,
        )

    private fun mediaFile(): File =
        File(directory, "media/song.mp3").apply {
            parentFile.mkdirs()
            writeBytes(ByteArray(10) { it.toByte() })
        }

    @Test
    fun authenticationMatrix() {
        state.trackList += track("one")
        assertEquals(401, request("/api/tracks").statusCode())
        assertEquals(401, request("/api/tracks", authorization = "Bearer wrong").statusCode())
        assertEquals(
            401,
            request("/api/tracks?token=$token", authorization = null).statusCode(),
        )
        val ok = request("/api/tracks", authorization = "Bearer $token")
        assertEquals(200, ok.statusCode())
        assertTrue(String(ok.body()).contains("\"id\":\"one\""))
    }

    @Test
    fun streamRequiresBearerAndRejectsQueryToken() {
        assertEquals(401, request("/api/stream/abc").statusCode())
        assertEquals(401, request("/api/stream/abc?token=$token").statusCode())
    }

    @Test
    fun onlyGetAndHeadAreAllowedWithAllowHeader() {
        val post = request("/healthz", method = "POST")
        assertEquals(405, post.statusCode())
        assertEquals("GET, HEAD", post.headers().firstValue("Allow").orElse(""))
        assertEquals(405, request("/api/version", method = "PUT").statusCode())
        assertEquals(
            405,
            request("/api/tracks", method = "DELETE", authorization = "Bearer $token").statusCode(),
        )
    }

    @Test
    fun headReturnsMetadataWithoutBody() {
        state.trackList += track("one")
        val get = request("/api/tracks", authorization = "Bearer $token")
        assertEquals(200, get.statusCode())
        val getLength = get.body().size
        assertTrue(getLength > 0)

        val head = request("/api/tracks", method = "HEAD", authorization = "Bearer $token")
        assertEquals(200, head.statusCode())
        assertEquals(0, head.body().size)
        assertEquals(getLength.toLong(), head.headers().firstValueAsLong("Content-Length").orElse(-1))

        val healthGet = request("/healthz")
        val healthHead = request("/healthz", method = "HEAD")
        assertEquals(200, healthHead.statusCode())
        assertEquals(0, healthHead.body().size)
        assertEquals(
            healthGet.body().size.toLong(),
            healthHead.headers().firstValueAsLong("Content-Length").orElse(-1),
        )
    }

    @Test
    fun healthzIsLivenessOnly() {
        val response = request("/healthz")
        assertEquals(200, response.statusCode())
        val json = JSONObject(String(response.body()))
        assertEquals(setOf("status"), json.keySet())
        assertEquals("ok", json.getString("status"))
    }

    @Test
    fun byteRangesAreMultiCaseOverflowAndHeadSafe() {
        val file = mediaFile()
        state.acquireResult = { MediaCache.AcquireResult.Ready(MediaCache.Entry("song", 1, file, file.length())) }

        val whole = request("/api/stream/song", authorization = "Bearer $token")
        assertEquals(200, whole.statusCode())
        assertEquals(10, whole.body().size)

        val head = request("/api/stream/song", method = "HEAD", authorization = "Bearer $token")
        assertEquals(200, head.statusCode())
        assertEquals(0, head.body().size)
        assertEquals(10L, head.headers().firstValueAsLong("Content-Length").orElse(-1))

        val ranged = request("/api/stream/song", authorization = "Bearer $token", range = "BYTES=2-4")
        assertEquals(206, ranged.statusCode())
        assertEquals("bytes 2-4/10", ranged.headers().firstValue("Content-Range").orElse(""))
        assertEquals(listOf<Byte>(2, 3, 4), ranged.body().toList())

        val multi =
            request("/api/stream/song", authorization = "Bearer $token", range = "bytes=999-,2-4")
        assertEquals(206, multi.statusCode())
        assertEquals("bytes 2-4/10", multi.headers().firstValue("Content-Range").orElse(""))

        val overflow =
            request(
                "/api/stream/song",
                authorization = "Bearer $token",
                range = "bytes=0-999999999999999999999",
            )
        assertEquals(206, overflow.statusCode())
        assertEquals("bytes 0-9/10", overflow.headers().firstValue("Content-Range").orElse(""))
        assertEquals(10, overflow.body().size)

        val unsatisfiable =
            request("/api/stream/song", authorization = "Bearer $token", range = "bytes=99-,100-")
        assertEquals(416, unsatisfiable.statusCode())
        assertEquals("bytes */10", unsatisfiable.headers().firstValue("Content-Range").orElse(""))

        val unsupported =
            request("/api/stream/song", authorization = "Bearer $token", range = "items=0-1")
        assertEquals(200, unsupported.statusCode())
        assertEquals(10, unsupported.body().size)

        val malformed =
            request("/api/stream/song", authorization = "Bearer $token", range = "bytes=abc")
        assertEquals(200, malformed.statusCode())
        assertEquals(10, malformed.body().size)
    }

    @Test
    fun httpTimeoutsAreConfiguredForTheJdkServer() {
        assertEquals(
            config.httpMaxRequestSeconds.toString(),
            System.getProperty("sun.net.httpserver.maxReqTime"),
        )
        assertEquals(
            config.httpMaxResponseSeconds.toString(),
            System.getProperty("sun.net.httpserver.maxRspTime"),
        )
    }

    @Test
    fun stopShutsDownTheExecutor() {
        api.stop()
        assertTrue(api.executorShutdown())
    }

    @Test
    fun busyDownloadAndMissingTrackUseDistinctStatuses() {
        state.acquireResult = { MediaCache.AcquireResult.Busy }
        assertEquals(
            503,
            request("/api/stream/abc", authorization = "Bearer $token").statusCode(),
        )
        state.acquireResult = { MediaCache.AcquireResult.Unavailable }
        assertEquals(
            404,
            request("/api/stream/abc", authorization = "Bearer $token").statusCode(),
        )
    }

    @Test
    fun internalErrorsAreGenericButLogged() {
        state.trackError = IllegalStateException("secret /tmp/library.sqlite")
        val response = request("/api/tracks", authorization = "Bearer $token")
        assertEquals(500, response.statusCode())
        val body = String(response.body())
        assertEquals("""{"error":"internal"}""", body)
        assertFalse(body.contains("secret"))
        assertFalse(body.contains("sqlite"))
    }

    private class FakeState : HttpState {
        val trackList = mutableListOf<Track>()
        @Volatile var ready = true
        @Volatile var trackError: Throwable? = null
        @Volatile var acquireResult: suspend (String) -> MediaCache.AcquireResult = {
            MediaCache.AcquireResult.Unavailable
        }

        override fun tracks(): List<Track> {
            trackError?.let { throw it }
            return trackList
        }

        override fun telegramReady(): Boolean = ready

        override suspend fun acquire(trackId: String): MediaCache.AcquireResult = acquireResult(trackId)

        override fun release(entry: MediaCache.Entry) {}
    }
}
