package app.spotygram

import java.util.Locale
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

    @Test
    fun topParsesChartAndLookupInChartOrder() = runBlocking {
        val transport = topTransport(LOOKUP_JSON)
        val outcome = PodcastSearchClient(transport, sleep = {}).top("pt")

        val results = (outcome as PodcastSearchOutcome.Success).results
        assertEquals(listOf(111L, 222L), results.map { it.collectionId })
        assertEquals("Chart A", results[0].name)
        assertEquals("Publisher A", results[0].publisher)
        assertEquals("https://example.com/a.xml", results[0].feedUrl)
        assertEquals("https://lookup.example/a600.jpg", results[0].artworkUrl)
        assertEquals("News", results[0].genre)
        assertEquals(42, results[0].episodeCount)
        assertEquals("Chart B", results[1].name)
        assertEquals("https://example.com/b.xml", results[1].feedUrl)
        assertEquals("https://lookup.example/b100.jpg", results[1].artworkUrl)
        assertEquals("Comedy", results[1].genre)
        assertEquals(12, results[1].episodeCount)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun topSkipsEntriesMissingFromLookup() = runBlocking {
        val transport = topTransport(LOOKUP_JSON)
        val results =
            (PodcastSearchClient(transport, sleep = {}).top("pt") as PodcastSearchOutcome.Success)
                .results

        assertFalse(results.any { it.collectionId == 333L })
    }

    @Test
    fun topDropsInvalidAndHttpOnlyFeedUrls() = runBlocking {
        val transport = topTransport(INVALID_LOOKUP_JSON)
        val results =
            (PodcastSearchClient(transport, sleep = {}).top("pt") as PodcastSearchOutcome.Success)
                .results

        assertEquals(listOf(111L), results.map { it.collectionId })
        assertEquals("https://example.com/a.xml", results.single().feedUrl)
    }

    @Test
    fun topCacheHitAvoidsSecondTransportCall() = runBlocking {
        val transport = topTransport(LOOKUP_JSON)
        val client = PodcastSearchClient(transport, sleep = {})

        client.top("pt")
        client.top("PT")

        assertEquals(2, transport.requests.size)
    }

    @Test
    fun topChartFailureReturnsFailure() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(503, "") }
        val outcome = PodcastSearchClient(transport, sleep = {}).top("pt")

        val failure = outcome as PodcastSearchOutcome.Failure
        assertEquals(503, failure.status)
        assertTrue(failure.message.isNotBlank())
    }

    @Test
    fun topLookupFailureReturnsFailure() = runBlocking {
        val transport =
            FakeTransport { request ->
                if (request.url.contains("/podcasts/top/")) {
                    PodcastSearchResponse(200, CHART_JSON)
                } else {
                    PodcastSearchResponse(500, "")
                }
            }
        val outcome = PodcastSearchClient(transport, sleep = {}).top("pt")

        val failure = outcome as PodcastSearchOutcome.Failure
        assertEquals(500, failure.status)
        assertTrue(failure.message.isNotBlank())
    }

    @Test
    fun topMalformedResponsesReturnFailure() = runBlocking {
        val chartTransport = FakeTransport { PodcastSearchResponse(200, "<html>not json</html>") }
        assertTrue(
            PodcastSearchClient(chartTransport, sleep = {}).top("pt") is
                PodcastSearchOutcome.Failure
        )

        val lookupTransport =
            FakeTransport { request ->
                if (request.url.contains("/podcasts/top/")) {
                    PodcastSearchResponse(200, CHART_JSON)
                } else {
                    PodcastSearchResponse(200, "not json")
                }
            }
        assertTrue(
            PodcastSearchClient(lookupTransport, sleep = {}).top("pt") is
                PodcastSearchOutcome.Failure
        )
    }

    @Test
    fun topExplicitCountryUsesLowercaseChartPathAndUppercaseLookup() = runBlocking {
        val transport = topTransport(LOOKUP_JSON)
        PodcastSearchClient(transport, sleep = {}).top("PT")

        val chart = transport.requests[0].url
        val lookup = transport.requests[1].url
        assertTrue(
            chart.startsWith("https://rss.applemarketingtools.com/api/v2/pt/podcasts/top/25/"),
        )
        assertTrue("country=PT" in lookup)
    }

    @Test
    fun chartHostFallsBackToSecondHost() = runBlocking {
        val transport =
            FakeTransport { request ->
                when {
                    "rss.applemarketingtools.com" in request.url ->
                        PodcastSearchResponse(504, "")
                    "rss.marketingtools.apple.com" in request.url ->
                        PodcastSearchResponse(200, CHART_JSON)
                    request.url.contains("itunes.apple.com/lookup") ->
                        PodcastSearchResponse(200, LOOKUP_JSON)
                    else -> PodcastSearchResponse(404, "")
                }
            }
        val outcome = PodcastSearchClient(transport, sleep = {}).top("pt")

        val results = (outcome as PodcastSearchOutcome.Success).results
        assertEquals(listOf(111L, 222L), results.map { it.collectionId })
        assertTrue(transport.requests.any { "rss.applemarketingtools.com" in it.url })
        assertTrue(transport.requests.any { "rss.marketingtools.apple.com" in it.url })
        assertFalse(transport.requests.any { "/us/podcasts/top/" in it.url })
    }

    @Test
    fun topNullCountryUsesDefaultLocaleThenUsFallback() = runBlocking {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val usTransport = topTransport(LOOKUP_JSON)
            PodcastSearchClient(usTransport, sleep = {}).top()
            assertTrue("/us/podcasts/top/25/" in usTransport.requests[0].url)

            Locale.setDefault(Locale.ROOT)
            val fallbackTransport = topTransport(LOOKUP_JSON)
            PodcastSearchClient(fallbackTransport, sleep = {}).top()
            assertTrue("/us/podcasts/top/25/" in fallbackTransport.requests[0].url)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun topChartFailureUsesSameCountrySearchFallback() = runBlocking {
        val transport =
            FakeTransport { request ->
                when {
                    request.url.contains("/pt/podcasts/top/") -> PodcastSearchResponse(503, "")
                    request.url.contains("itunes.apple.com/search") ->
                        PodcastSearchResponse(200, RESPONSE_JSON)
                    else -> PodcastSearchResponse(404, "")
                }
            }
        val outcome = PodcastSearchClient(transport, sleep = {}).top("pt")

        val results = (outcome as PodcastSearchOutcome.Success).results
        assertEquals(listOf(1L, 2L), results.map { it.collectionId })
        val search = transport.requests.single { it.url.contains("itunes.apple.com/search") }
        assertTrue("country=PT" in search.url)
        assertTrue("term=not%C3%ADcias" in search.url)
        assertTrue("media=podcast" in search.url)
        assertTrue("entity=podcast" in search.url)
        assertTrue("limit=25" in search.url)
        assertFalse(transport.requests.any { "/us/podcasts/top/" in it.url })
    }

    @Test
    fun topEmptyChartUsesSameCountrySearchFallback() = runBlocking {
        val transport =
            FakeTransport { request ->
                when {
                    request.url.contains("/pt/podcasts/top/") ->
                        PodcastSearchResponse(200, """{"feed":{"results":[]}}""")
                    request.url.contains("itunes.apple.com/search") ->
                        PodcastSearchResponse(200, RESPONSE_JSON)
                    else -> PodcastSearchResponse(404, "")
                }
            }
        val outcome = PodcastSearchClient(transport, sleep = {}).top("pt")

        val results = (outcome as PodcastSearchOutcome.Success).results
        assertEquals(listOf(1L, 2L), results.map { it.collectionId })
        val search = transport.requests.single { it.url.contains("itunes.apple.com/search") }
        assertTrue("country=PT" in search.url)
        assertTrue("term=not%C3%ADcias" in search.url)
        assertFalse(transport.requests.any { "/us/podcasts/top/" in it.url })
    }

    @Test
    fun topSearchFallbackResultIsCachedUnderTopKey() = runBlocking {
        val transport =
            FakeTransport { request ->
                when {
                    request.url.contains("/pt/podcasts/top/") -> PodcastSearchResponse(503, "")
                    request.url.contains("itunes.apple.com/search") ->
                        PodcastSearchResponse(200, RESPONSE_JSON)
                    else -> PodcastSearchResponse(404, "")
                }
            }
        val client = PodcastSearchClient(transport, sleep = {})

        assertTrue(client.top("pt") is PodcastSearchOutcome.Success)
        assertTrue(client.top("PT") is PodcastSearchOutcome.Success)

        assertEquals(3, transport.requests.size)
        assertFalse(transport.requests.any { "/us/podcasts/top/" in it.url })
    }

    @Test
    fun topChartAndSearchFailureIsNotCachedAndRetriesNextCall() = runBlocking {
        val transport = FakeTransport { PodcastSearchResponse(503, "") }
        val client = PodcastSearchClient(transport, sleep = {})

        assertTrue(client.top("pt") is PodcastSearchOutcome.Failure)
        assertEquals(3, transport.requests.size)
        assertTrue(client.top("pt") is PodcastSearchOutcome.Failure)
        assertEquals(6, transport.requests.size)
        assertFalse(transport.requests.any { "/us/podcasts/top/" in it.url })
    }

    @Test
    fun topSuccessfulChartDoesNotUseSearchFallback() = runBlocking {
        val transport = topTransport(LOOKUP_JSON)
        val outcome = PodcastSearchClient(transport, sleep = {}).top("pt")

        assertTrue(outcome is PodcastSearchOutcome.Success)
        assertEquals(2, transport.requests.size)
        assertFalse(transport.requests.any { "itunes.apple.com/search" in it.url })
        assertFalse(transport.requests.any { "/us/podcasts/top/" in it.url })
    }

    private fun topTransport(lookupBody: String): FakeTransport =
        FakeTransport { request ->
            when {
                request.url.contains("/podcasts/top/") ->
                    PodcastSearchResponse(200, CHART_JSON)
                request.url.contains("itunes.apple.com/lookup") ->
                    PodcastSearchResponse(200, lookupBody)
                else -> PodcastSearchResponse(404, "")
            }
        }

    private companion object {
        val CHART_JSON =
            """
            {
              "feed": {
                "results": [
                  {"id":"111","name":"Chart A","artistName":"Publisher A",
                   "artworkUrl100":"https://img.example/a100.jpg",
                   "genres":[{"name":"Chart News"}],
                   "url":"https://podcasts.apple.com/a"},
                  {"id":"222","name":"Chart B","artistName":"Publisher B",
                   "artworkUrl100":"https://img.example/b100.jpg",
                   "genres":[{"name":"Chart Comedy"}],
                   "url":"https://podcasts.apple.com/b"},
                  {"id":"333","name":"Missing Lookup","artistName":"Publisher C",
                   "artworkUrl100":"https://img.example/c100.jpg",
                   "genres":[{"name":"History"}],
                   "url":"https://podcasts.apple.com/c"}
                ]
              }
            }
            """.trimIndent()

        val LOOKUP_JSON =
            """
            {
              "resultCount": 2,
              "results": [
                {"collectionId":222,"collectionName":"Lookup B",
                 "artistName":"Lookup Publisher B","feedUrl":"https://example.com/b.xml",
                 "artworkUrl100":"https://lookup.example/b100.jpg",
                 "primaryGenreName":"Comedy","trackCount":12},
                {"collectionId":111,"collectionName":"Lookup A",
                 "artistName":"Lookup Publisher A","feedUrl":"https://example.com/a.xml",
                 "artworkUrl600":"https://lookup.example/a600.jpg",
                 "artworkUrl100":"https://lookup.example/a100.jpg",
                 "primaryGenreName":"News","trackCount":42}
              ]
            }
            """.trimIndent()

        val INVALID_LOOKUP_JSON =
            """
            {
              "results": [
                {"collectionId":111,"collectionName":"Lookup A",
                 "feedUrl":"https://example.com/a.xml","primaryGenreName":"News",
                 "trackCount":42},
                {"collectionId":222,"collectionName":"Lookup B",
                 "feedUrl":"http://example.com/b.xml","primaryGenreName":"Comedy",
                 "trackCount":12},
                {"collectionId":333,"collectionName":"Lookup C",
                 "feedUrl":"ftp://example.com/c.xml","primaryGenreName":"History",
                 "trackCount":3}
              ]
            }
            """.trimIndent()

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
