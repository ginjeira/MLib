package app.spotygram

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastFeedClientTest {
    @Test
    fun successParsesFeedAndPropagatesValidators() = runBlocking {
        val transport = FakeTransport { request ->
            PodcastFeedResponse(
                status = 200,
                body = TINY_RSS,
                finalUrl = request.url,
                etag = "\"etag-1\"",
                lastModified = LAST_MODIFIED,
                contentType = "application/rss+xml; charset=UTF-8",
            )
        }
        val client = PodcastFeedClient(transport)

        val result = client.fetch("http://example.com/feed.xml", "", "")

        val success = result as PodcastFetchResult.Success
        assertEquals(1, transport.requests.size)
        assertEquals("https://example.com/feed.xml", transport.requests.single().url)
        assertEquals("https://example.com/feed.xml", success.feed.show.feedUrl)
        assertEquals("Tiny Show", success.feed.show.title)
        assertEquals(1, success.feed.episodes.size)
        assertEquals("Episode 1", success.feed.episodes.single().title)
        assertEquals("\"etag-1\"", success.etag)
        assertEquals(LAST_MODIFIED, success.lastModified)
    }

    @Test
    fun parsesWithRequestedUrlEvenWhenFinalUrlDiffers() = runBlocking {
        val transport =
            FakeTransport {
                PodcastFeedResponse(
                    status = 200,
                    body = TINY_RSS,
                    finalUrl = "https://cdn.example.com/feed.xml",
                    contentType = "application/rss+xml",
                )
            }
        val client = PodcastFeedClient(transport)

        val success =
            client.fetch("https://example.com/feed.xml", "", "") as PodcastFetchResult.Success

        assertEquals("https://example.com/feed.xml", success.feed.show.feedUrl)
        assertEquals(
            podcastShowId("https://example.com/feed.xml"),
            success.feed.show.id,
        )
    }

    @Test
    fun notModifiedReturnsNotModified() = runBlocking {
        val transport = FakeTransport { PodcastFeedResponse(status = 304) }
        val client = PodcastFeedClient(transport)

        assertEquals(
            PodcastFetchResult.NotModified,
            client.fetch("https://example.com/feed.xml", "\"etag-1\"", LAST_MODIFIED),
        )
    }

    @Test
    fun conditionalHeadersAreSentInRequest() = runBlocking {
        val transport = FakeTransport { PodcastFeedResponse(status = 304) }
        val client = PodcastFeedClient(transport)

        client.fetch("https://example.com/feed.xml", "\"etag-1\"", LAST_MODIFIED)

        val request = transport.requests.single()
        assertEquals("\"etag-1\"", request.etag)
        assertEquals(LAST_MODIFIED, request.lastModified)
    }

    @Test
    fun insecureFinalUrlFails() = runBlocking {
        val transport =
            FakeTransport {
                PodcastFeedResponse(
                    status = 200,
                    body = TINY_RSS,
                    finalUrl = "http://example.com/feed.xml",
                    contentType = "application/rss+xml",
                )
            }
        val client = PodcastFeedClient(transport)

        val failure =
            client.fetch("https://example.com/feed.xml", "", "") as PodcastFetchResult.Failure

        assertEquals("feed URL must use HTTPS", failure.message)
    }

    @Test
    fun htmlContentIsRejected() = runBlocking {
        val transport =
            FakeTransport {
                PodcastFeedResponse(
                    status = 200,
                    body = "<html><body>not a feed</body></html>",
                    finalUrl = "https://example.com/feed.xml",
                    contentType = "text/html; charset=UTF-8",
                )
            }
        val client = PodcastFeedClient(transport)

        val failure =
            client.fetch("https://example.com/feed.xml", "", "") as PodcastFetchResult.Failure

        assertEquals("not a feed", failure.message)
        assertEquals(200, failure.status)
    }

    @Test
    fun nonSuccessStatusesFailWithCode() = runBlocking {
        for (status in listOf(301, 404, 500, 503)) {
            val transport = FakeTransport { PodcastFeedResponse(status = status) }
            val client = PodcastFeedClient(transport)

            val failure =
                client.fetch("https://example.com/feed.xml", "", "") as PodcastFetchResult.Failure

            assertEquals(status, failure.status)
            assertTrue(failure.message.isNotBlank())
        }
    }

    @Test
    fun oversizedResponseFails() = runBlocking {
        val transport =
            FakeTransport {
                PodcastFeedResponse(status = 413, finalUrl = "https://example.com/feed.xml")
            }
        val client = PodcastFeedClient(transport)

        val failure =
            client.fetch("https://example.com/feed.xml", "", "") as PodcastFetchResult.Failure

        assertEquals(413, failure.status)
        assertEquals("feed too large", failure.message)
    }

    @Test
    fun blankBodyFails() = runBlocking {
        val transport =
            FakeTransport {
                PodcastFeedResponse(
                    status = 200,
                    body = "   ",
                    finalUrl = "https://example.com/feed.xml",
                    contentType = "application/rss+xml",
                )
            }
        val client = PodcastFeedClient(transport)

        val failure =
            client.fetch("https://example.com/feed.xml", "", "") as PodcastFetchResult.Failure

        assertEquals("empty feed", failure.message)
    }

    @Test
    fun parseErrorFailsWithoutThrowing() = runBlocking {
        val transport =
            FakeTransport {
                PodcastFeedResponse(
                    status = 200,
                    body = "<not-a-feed/>",
                    finalUrl = "https://example.com/feed.xml",
                    contentType = "application/xml",
                )
            }
        val client = PodcastFeedClient(transport)

        assertTrue(
            client.fetch("https://example.com/feed.xml", "", "")
                is PodcastFetchResult.Failure,
        )
    }

    @Test
    fun transportExceptionFailsWithoutThrowing() = runBlocking {
        val transport = FakeTransport { throw IOException("network down") }
        val client = PodcastFeedClient(transport)

        val failure =
            client.fetch("https://example.com/feed.xml", "", "") as PodcastFetchResult.Failure

        assertEquals("network down", failure.message)
    }

    @Test
    fun invalidUrlFailsWithoutTransportCall() = runBlocking {
        val transport = FakeTransport { error("transport must not be called") }
        val client = PodcastFeedClient(transport)

        val failure =
            client.fetch("ftp://example.com/feed.xml", "", "") as PodcastFetchResult.Failure

        assertEquals("invalid feed URL", failure.message)
        assertTrue(transport.requests.isEmpty())
    }

    private class FakeTransport(
        private val handler: (PodcastFeedRequest) -> PodcastFeedResponse,
    ) : PodcastFeedTransport {
        val requests = mutableListOf<PodcastFeedRequest>()

        override fun fetch(request: PodcastFeedRequest): PodcastFeedResponse {
            requests += request
            return handler(request)
        }
    }

    private companion object {
        const val LAST_MODIFIED = "Wed, 01 Jan 2025 00:00:00 GMT"

        val TINY_RSS =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>Tiny Show</title>
                <language>en</language>
                <item>
                  <title>Episode 1</title>
                  <guid>episode-1</guid>
                  <enclosure url="https://example.com/episode-1.mp3" type="audio/mpeg" length="1"/>
                  <pubDate>Mon, 01 Jan 2024 00:00:00 GMT</pubDate>
                </item>
              </channel>
            </rss>
            """.trimIndent()
    }
}
