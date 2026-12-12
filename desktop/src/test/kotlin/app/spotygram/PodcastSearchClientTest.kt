package app.spotygram

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastSearchClientTest {
    private class FakeTransport(
        private val handler: (PodcastSearchRequest) -> PodcastSearchResponse,
    ) : PodcastSearchTransport {
        val requests = mutableListOf<PodcastSearchRequest>()

        override fun get(request: PodcastSearchRequest): PodcastSearchResponse {
            requests += request
            return handler(request)
        }
    }

    @Test
    fun searchBuildsPodcastSearchUrlWithCountryAndEncodedTerm() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(200, """{"results":[]}""") }
        val client = PodcastSearchClient(transport, sleep = {})

        client.search("  Jazz & Soul  ", "pt")

        val url = transport.requests.single().url
        assertTrue(url.startsWith("https://itunes.apple.com/search?"))
        assertTrue("term=Jazz+%26+Soul" in url)
        assertTrue("media=podcast" in url)
        assertTrue("entity=podcast" in url)
        assertTrue("limit=25" in url)
        assertTrue("country=PT" in url)
    }

    @Test
    fun requestHasNoApiKey() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(200, """{"results":[]}""") }
        val client = PodcastSearchClient(transport, sleep = {})

        client.search("news")

        val url = transport.requests.single().url.lowercase()
        assertFalse("apikey" in url)
        assertFalse("api_key" in url)
        assertFalse("key=" in url)
    }

    @Test
    fun parsesResultsFiltersBadFeedsUpgradesHttpsAndDedupes() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(200, RESPONSE_JSON) }
        val outcome = PodcastSearchClient(transport, sleep = {}).search("technology")

        val results = (outcome as PodcastSearchOutcome.Success).results
        assertEquals(listOf(1L, 2L), results.map { it.collectionId })
        assertEquals("Show A", results[0].name)
        assertEquals("Publisher A", results[0].publisher)
        assertEquals("https://example.com/a.xml", results[0].feedUrl)
        assertEquals("https://img.example/a600.jpg", results[0].artworkUrl)
        assertEquals("Technology", results[0].genre)
        assertEquals(42, results[0].episodeCount)
        assertEquals("Show B", results[1].name)
        assertEquals("https://example.com/b.xml", results[1].feedUrl)
        assertEquals("https://img.example/b100.jpg", results[1].artworkUrl)
        assertEquals(10, results[1].episodeCount)
    }

    @Test
    fun cacheHitAvoidsSecondTransportCall() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(200, """{"results":[]}""") }
        val client = PodcastSearchClient(transport, sleep = {})

        client.search("jazz")
        client.search("  JAZZ  ")

        assertEquals(1, transport.requests.size)
    }

    @Test
    fun expiredCacheCallsTransportAgain() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(200, """{"results":[]}""") }
        var now = 1_000L
        val client = PodcastSearchClient(
            transport = transport,
            nowMillis = { now },
            sleep = {},
        )

        client.search("jazz")
        now += 10 * 60 * 1000L + 1
        client.search("jazz")

        assertEquals(2, transport.requests.size)
    }

    @Test
    fun nonSuccessStatusFailsWithoutThrowing() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(503, "") }
        val outcome = PodcastSearchClient(transport, sleep = {}).search("jazz")

        val failure = outcome as PodcastSearchOutcome.Failure
        assertEquals(503, failure.status)
        assertTrue(failure.message.isNotBlank())
    }

    @Test
    fun oversizedResponseFails() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(413, "") }
        val outcome = PodcastSearchClient(transport, sleep = {}).search("jazz")

        val failure = outcome as PodcastSearchOutcome.Failure
        assertEquals(413, failure.status)
    }

    @Test
    fun malformedJsonFailsWithoutThrowing() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(200, "<html>not json</html>") }
        val outcome = PodcastSearchClient(transport, sleep = {}).search("jazz")

        val failure = outcome as PodcastSearchOutcome.Failure
        assertEquals(200, failure.status)
        assertTrue(failure.message.isNotBlank())
    }

    @Test
    fun blankQueryReturnsEmptySuccessWithoutTransport() = runBlocking {
        val transport = FakeTransport { error("transport must not be called") }
        val outcome = PodcastSearchClient(transport, sleep = {}).search("   ")

        assertEquals(
            PodcastSearchOutcome.Success(emptyList<PodcastSearchResult>()),
            outcome,
        )
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun uncachedRequestsAreSpacedByTheMinimumInterval() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(200, """{"results":[]}""") }
        var now = 1_000L
        val delays = mutableListOf<Long>()
        val client = PodcastSearchClient(
            transport = transport,
            nowMillis = { now },
            sleep = { delayMillis ->
                delays += delayMillis
                now += delayMillis
            },
        )

        client.search("one")
        client.search("two")

        assertEquals(listOf(1_000L), delays)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun rateLimitFailureIsCachedWithoutRetryStorm() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(429, "") }
        val client = PodcastSearchClient(transport, nowMillis = { 1_000L }, sleep = {})

        assertEquals(
            429,
            (client.search("jazz") as PodcastSearchOutcome.Failure).status,
        )
        assertEquals(
            429,
            (client.search("jazz") as PodcastSearchOutcome.Failure).status,
        )
        assertEquals(1, transport.requests.size)
    }

    private companion object {
        val RESPONSE_JSON =
            """
            {
              "resultCount": 7,
              "results": [
                {"kind":"podcast","collectionId":1,"collectionName":"Show A",
                 "artistName":"Publisher A","feedUrl":"http://example.com/a.xml",
                 "artworkUrl600":"https://img.example/a600.jpg",
                 "artworkUrl100":"https://img.example/a100.jpg",
                 "primaryGenreName":"Technology","trackCount":42},
                {"kind":"podcast","collectionId":2,"collectionName":"Show B",
                 "artistName":"Publisher B","feedUrl":"https://example.com/b.xml",
                 "artworkUrl100":"https://img.example/b100.jpg",
                 "primaryGenreName":"News","trackCount":10},
                {"kind":"podcast","collectionId":3,"collectionName":"Missing feed",
                 "artistName":"Publisher C"},
                {"kind":"podcast","collectionId":4,"collectionName":"Bad scheme",
                 "feedUrl":"ftp://example.com/c.xml"},
                {"kind":"podcast","collectionId":1,"collectionName":"Duplicate id",
                 "feedUrl":"https://other.example/a.xml"},
                {"kind":"podcast","collectionId":5,"collectionName":"Duplicate feed",
                 "feedUrl":"https://example.com/a.xml"},
                {"kind":"song","collectionId":6,"collectionName":"Song",
                 "feedUrl":"https://example.com/s.xml"}
              ]
            }
            """.trimIndent()
    }
}
