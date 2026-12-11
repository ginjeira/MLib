package app.spotygram

import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioProbeTest {
    private class FakeProbeTransport(
        private val respond: (RadioProbeRequest) -> RadioProbeResponse,
    ) : RadioProbeTransport {
        val requests = mutableListOf<RadioProbeRequest>()

        override fun execute(request: RadioProbeRequest): RadioProbeResponse {
            requests += request
            return respond(request)
        }
    }

    private fun probe(transport: RadioProbeTransport) =
        RadioProbe(transport, nowMillis = { 1_000L })

    @Test
    fun headSuccessAcceptsEveryAudioContentType() {
        for (type in RadioProbe.AUDIO_CONTENT_TYPES) {
            val transport = FakeProbeTransport { RadioProbeResponse(200, type) }
            val health = probe(transport).probe("https://stream.example/live")

            assertEquals(type, RadioHealthStatus.HEALTHY, health.status)
            assertTrue(health.isHealthy)
            assertEquals(listOf("HEAD"), transport.requests.map { it.method })
        }
    }

    @Test
    fun acceptsAnyAudioSubtypeWithoutGet() {
        for (type in listOf("audio/mp3", "audio/x-mp3", "audio/opus", "audio/x-wma")) {
            val transport = FakeProbeTransport { RadioProbeResponse(200, type) }
            val health = probe(transport).probe("https://stream.example/live")

            assertEquals(type, RadioHealthStatus.HEALTHY, health.status)
            assertEquals(listOf("HEAD"), transport.requests.map { it.method })
        }
    }

    @Test
    fun acceptsAcceptedStatusCodesIncludingRedirects() {
        for (status in listOf(200, 204, 206, 301, 302, 307)) {
            val transport = FakeProbeTransport {
                RadioProbeResponse(status, "audio/mpeg", "https://redirect.example/live")
            }
            assertEquals(
                RadioHealthStatus.HEALTHY,
                probe(transport).probe("https://stream.example/live").status,
            )
        }
    }

    @Test
    fun headUnsupportedFallsBackToRangeGet() {
        val transport =
            FakeProbeTransport { request ->
                when (request.method) {
                    "HEAD" -> RadioProbeResponse(405, "text/plain")
                    else -> RadioProbeResponse(206, "audio/aacp")
                }
            }

        val health = probe(transport).probe("https://stream.example/live")

        assertTrue(health.isHealthy)
        assertEquals(listOf("HEAD", "GET"), transport.requests.map { it.method })
        assertEquals(RadioProbe.RANGE_HEADER, transport.requests.last().range)
    }

    @Test
    fun blankHeadContentTypeFallsBackToGet() {
        val transport =
            FakeProbeTransport { request ->
                if (request.method == "HEAD") RadioProbeResponse(200, "")
                else RadioProbeResponse(200, "audio/ogg")
            }

        assertTrue(probe(transport).probe("https://stream.example/live").isHealthy)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun hlsIsAcceptedByContentTypeOrM3u8Path() {
        val byType = FakeProbeTransport {
            RadioProbeResponse(200, "application/vnd.apple.mpegurl; charset=utf-8")
        }
        assertTrue(
            probe(byType).probe("https://stream.example/live").isHealthy,
        )

        val byPath = FakeProbeTransport {
            RadioProbeResponse(200, "application/octet-stream")
        }
        assertTrue(
            probe(byPath).probe("https://stream.example/live.m3u8?token=1").isHealthy,
        )
    }

    @Test
    fun htmlAndUnknownContentTypesAreRejected() {
        for (type in listOf("text/html", "text/plain", "application/json", "")) {
            val transport =
                FakeProbeTransport { request ->
                    if (request.method == "HEAD") RadioProbeResponse(405, "")
                    else RadioProbeResponse(200, type)
                }
            val health = probe(transport).probe("https://stream.example/live")
            assertFalse("$type must be rejected", health.isHealthy)
            assertEquals(RadioProbe.REASON_CONTENT_TYPE, health.reason)
        }
    }

    @Test
    fun nonHttpsIsRejectedWithoutAnyRequest() {
        val transport = FakeProbeTransport { RadioProbeResponse(200, "audio/mpeg") }

        val health = probe(transport).probe("http://stream.example/live")

        assertEquals(RadioHealthStatus.UNHEALTHY, health.status)
        assertEquals(RadioProbe.REASON_HTTPS, health.reason)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun transportTimeoutIsReportedAsUnhealthy() {
        val transport =
            FakeProbeTransport {
                throw SocketTimeoutException("slow")
            }

        val health = probe(transport).probe("https://stream.example/live")

        assertFalse(health.isHealthy)
        assertEquals(RadioProbe.REASON_TIMEOUT, health.reason)
    }

    @Test
    fun nonSuccessStatusIsRejectedAfterFallback() {
        val transport = FakeProbeTransport { RadioProbeResponse(404, "audio/mpeg") }

        val health = probe(transport).probe("https://stream.example/live")

        assertFalse(health.isHealthy)
        assertEquals(RadioProbe.REASON_STATUS, health.reason)
    }

    @Test
    fun redirectToPlainHttpIsRejected() {
        val transport = FakeProbeTransport {
            RadioProbeResponse(200, "audio/mpeg", "http://plain.example/live")
        }

        val health = probe(transport).probe("https://stream.example/live")

        assertFalse(health.isHealthy)
        assertEquals(RadioProbe.REASON_HTTPS, health.reason)
    }

    @Test
    fun octetStreamHeadRetriesRangeGetAndAcceptsAudio() {
        val transport =
            FakeProbeTransport { request ->
                when (request.method) {
                    "HEAD" -> RadioProbeResponse(200, "application/octet-stream")
                    else -> RadioProbeResponse(206, "audio/mpeg")
                }
            }

        val health = probe(transport).probe("https://stream.example/live")

        assertTrue(health.isHealthy)
        assertEquals(listOf("HEAD", "GET"), transport.requests.map { it.method })
        assertEquals(RadioProbe.RANGE_HEADER, transport.requests.last().range)
    }

    @Test
    fun octetStreamGetProvesAGenericStream() {
        val transport =
            FakeProbeTransport { request ->
                if (request.method == "HEAD") {
                    RadioProbeResponse(200, "application/octet-stream")
                } else {
                    RadioProbeResponse(206, "application/octet-stream")
                }
            }

        assertTrue(probe(transport).probe("https://stream.example/live").isHealthy)
    }

    @Test
    fun htmlHeadRetriesGetButHtmlGetIsRejected() {
        val recovering =
            FakeProbeTransport { request ->
                if (request.method == "HEAD") RadioProbeResponse(200, "text/html")
                else RadioProbeResponse(206, "audio/aac")
            }
        assertTrue(probe(recovering).probe("https://stream.example/live").isHealthy)

        val html =
            FakeProbeTransport { request ->
                if (request.method == "HEAD") RadioProbeResponse(200, "application/octet-stream")
                else RadioProbeResponse(200, "text/html; charset=utf-8")
            }
        val health = probe(html).probe("https://stream.example/live")
        assertFalse(health.isHealthy)
        assertEquals(RadioProbe.REASON_CONTENT_TYPE, health.reason)
    }
}
