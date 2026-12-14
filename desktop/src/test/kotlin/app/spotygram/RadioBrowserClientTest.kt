package app.spotygram

import java.net.URLDecoder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioBrowserClientTest {
    private class FakeTransport(
        private val respond: (call: Int, url: String) -> Pair<Int, String>,
    ) : RadioBrowserTransport {
        val urls = mutableListOf<String>()

        override fun get(url: String): Pair<Int, String> {
            urls += url
            return respond(urls.size, url)
        }
    }

    private fun client(
        transport: RadioBrowserTransport,
        mirrors: List<String> = listOf("https://mirror.test"),
    ): RadioBrowserClient =
        RadioBrowserClient(mirrors, transport).apply { requestSpacingMillis = 0L }

    private fun query(url: String): String =
        URLDecoder.decode(url.substringAfter('?', ""), Charsets.UTF_8.name())

    private val stationJson =
        """
        [
          {"stationuuid":"uuid-1","name":"Jazz FM","url_resolved":"https://stream.example/jazz",
           "homepage":"https://example.com","favicon":"https://example.com/f.png",
           "tags":"jazz,smooth","countrycode":"PT","language":"pt","codec":"MP3",
           "bitrate":128,"hls":1,"lastcheckok":1,"ssl_error":0,
           "clickcount":42,"votes":7}
        ]
        """

    @Test
    fun searchParsesAndMapsStationFields() {
        val transport = FakeTransport { _, _ -> 200 to stationJson }
        val station = client(transport).search(RadioSearch()).single()

        assertEquals("uuid-1", station.uuid)
        assertEquals("Jazz FM", station.name)
        assertEquals("https://stream.example/jazz", station.urlResolved)
        assertEquals("https://example.com", station.homepage)
        assertEquals("https://example.com/f.png", station.favicon)
        assertEquals("jazz,smooth", station.tags)
        assertEquals("PT", station.countryCode)
        assertEquals("pt", station.language)
        assertEquals("MP3", station.codec)
        assertEquals(128, station.bitrate)
        assertTrue(station.hls)
        assertTrue(station.lastCheckOk)
        assertFalse(station.sslError)
        assertEquals(42, station.clickCount)
        assertEquals(7, station.votes)

        val url = transport.urls.single()
        assertTrue(url.startsWith("https://mirror.test/json/stations/search?"))
        assertTrue("hidebroken=true" in url)
        assertTrue("limit=50" in url)
        assertTrue("order=clickcount" in url)
        assertTrue("reverse=true" in url)
    }

    @Test
    fun searchKeepsDistinctRawUrlAsAdditionalCandidate() {
        val fixture =
            """
            [
              {"stationuuid":"one","name":"One","url_resolved":"https://stream.example/a",
               "url":"https://stream.example/b","lastcheckok":1,"ssl_error":0},
              {"stationuuid":"two","name":"Two","url_resolved":"https://stream.example/a",
               "url":"http://plain.example/a","lastcheckok":1,"ssl_error":0},
              {"stationuuid":"three","name":"Three","url_resolved":"https://stream.example/a",
               "url":"HTTPS://STREAM.example:443/a#same","lastcheckok":1,"ssl_error":0}
            ]
            """
        val stations = client(FakeTransport { _, _ -> 200 to fixture }).search(RadioSearch())

        assertEquals(
            listOf("one", "two", "three"),
            stations.map { it.uuid },
        )
        assertEquals(listOf("https://stream.example/b"), stations[0].additionalUrls)
        assertTrue(stations[1].additionalUrls.isEmpty())
        assertTrue(stations[2].additionalUrls.isEmpty())
    }

    @Test
    fun searchEncodesFiltersAndClampsLimit() {
        val transport = FakeTransport { _, _ -> 200 to "[]" }
        val radio = client(transport)

        radio.search(
            RadioSearch(
                name = "Jazz FM",
                tag = "smooth jazz",
                countryCode = "PT",
                language = "pt",
                order = "votes",
                reverse = false,
                limit = 500,
            )
        )
        val decoded = query(transport.urls.last())
        assertTrue("name=Jazz FM" in decoded)
        assertTrue("tag=smooth jazz" in decoded)
        assertTrue("countrycode=PT" in decoded)
        assertTrue("language=pt" in decoded)
        assertTrue("order=votes" in decoded)
        assertTrue("reverse=false" in decoded)
        assertTrue("limit=100" in decoded)

        radio.search(RadioSearch(limit = -5))
        assertTrue("limit=1" in query(transport.urls.last()))
    }

    @Test
    fun searchEncodesCodecAndMinimumBitrate() {
        val transport = FakeTransport { _, _ -> 200 to "[]" }
        val radio = client(transport)

        radio.search(RadioSearch(codec = "MP3", bitrateMin = 128))
        val decoded = query(transport.urls.last())
        assertTrue("codec=MP3" in decoded)
        assertTrue("bitrateMin=128" in decoded)

        radio.search(RadioSearch(codec = " ", bitrateMin = 0))
        val plain = query(transport.urls.last())
        assertFalse("codec=" in plain)
        assertFalse("bitrateMin=" in plain)
    }

    @Test
    fun filterEndpointsParseCodesCountsAndDedupe() {
        val transport =
            FakeTransport { _, url ->
                when {
                    url.endsWith("/json/countries") ->
                        200 to
                            """
                            [
                              {"name":"Portugal","iso_3166_1":"PT","stationcount":120},
                              {"name":"Portugal","iso_3166_1":"PT","stationcount":130},
                              {"name":"Spain","iso_3166_1":"ES","stationcount":90},
                              {"name":"No code","stationcount":5}
                            ]
                            """
                    url.endsWith("/json/languages") ->
                        200 to
                            """
                            [
                              {"name":"Portuguese","iso_639":"pt","stationcount":80},
                              {"name":"English","iso_639":"en","stationcount":70}
                            ]
                            """
                    url.endsWith("/json/tags") ->
                        200 to
                            """
                            [
                              {"name":"jazz","stationcount":70},
                              {"name":"Jazz","stationcount":50}
                            ]
                            """
                    else -> 404 to ""
                }
            }
        val options = client(transport).filterOptionsOrNull()!!

        assertEquals(listOf("PT", "ES"), options.countries.map { it.code })
        assertEquals(listOf(130, 90), options.countries.map { it.stationCount })
        assertEquals(listOf("pt", "en"), options.languages.map { it.code })
        assertEquals(listOf("jazz"), options.tags.map { it.name })
        assertEquals(70, options.tags.single().stationCount)
    }

    @Test
    fun filterListCapsAndSortsByPopularity() {
        val rows =
            (0 until RadioFilters.MAX_OPTION_CAP + 25).joinToString(",", "[", "]") { index ->
                """{"name":"tag-$index","stationcount":$index}"""
            }

        val parsed = parseRadioFilterOptions(rows, cap = RadioFilters.MAX_OPTION_CAP)!!

        assertEquals(RadioFilters.MAX_OPTION_CAP, parsed.size)
        assertEquals(RadioFilters.MAX_OPTION_CAP + 24, parsed.first().stationCount)
        assertEquals(25, parsed.last().stationCount)
    }

    @Test
    fun malformedFilterListsFailOverAndReturnNull() {
        val malformed =
            FakeTransport { call, _ ->
                if (call == 1) 200 to "<html>not json</html>"
                else 200 to """[{"name":"Portugal","iso_3166_1":"PT","stationcount":1}]"""
            }
        val countries =
            client(malformed, listOf("https://first.test", "https://second.test")).countries()
        assertEquals(listOf("PT"), countries!!.map { it.code })

        val offline = FakeTransport { _, _ -> throw java.io.IOException("offline") }
        assertNull(
            client(offline, listOf("https://first.test", "https://second.test"))
                .filterOptionsOrNull()
        )
    }

    @Test
    fun searchFiltersHttpBrokenAndTlsErrorStations() {
        val fixture =
            """
            [
              {"stationuuid":"good","name":"Good","url_resolved":"https://good.example/stream",
               "lastcheckok":1,"ssl_error":0},
              {"stationuuid":"plain","name":"Plain","url_resolved":"http://plain.example/stream",
               "lastcheckok":1,"ssl_error":0},
              {"stationuuid":"broken","name":"Broken","url_resolved":"https://broken.example/stream",
               "lastcheckok":0,"ssl_error":0},
              {"stationuuid":"tls","name":"Tls","url_resolved":"https://tls.example/stream",
               "lastcheckok":1,"ssl_error":1}
            ]
            """
        val transport = FakeTransport { _, _ -> 200 to fixture }
        val radio = client(transport)

        assertEquals(listOf("good"), radio.search(RadioSearch(httpsOnly = true)).map { it.uuid })
        assertEquals(listOf("good", "plain"), radio.search(RadioSearch(httpsOnly = false)).map { it.uuid })
    }

    @Test
    fun topUsesTopClickEndpointAndClampsLimit() {
        val transport = FakeTransport { _, _ -> 200 to stationJson }
        val radio = client(transport)

        assertEquals(1, radio.top(25).size)
        assertTrue(transport.urls.single().endsWith("/json/stations/topclick/25"))

        radio.top(500)
        assertTrue(transport.urls.last().endsWith("/json/stations/topclick/100"))
    }

    @Test
    fun byUuidUsesByUuidEndpointAndReturnsFirstStation() {
        val transport = FakeTransport { _, _ -> 200 to stationJson }
        val station = client(transport).byUuid("uuid-1")!!

        assertEquals("uuid-1", station.uuid)
        assertTrue(transport.urls.single().endsWith("/json/stations/byuuid/uuid-1"))
    }

    @Test
    fun byUuidReturnsNullForEmptyOrFailedResponses() {
        val empty = FakeTransport { _, _ -> 200 to "[]" }
        assertNull(client(empty).byUuid("missing"))

        val failed = FakeTransport { _, _ -> 500 to "error" }
        assertNull(client(failed).byUuid("missing"))
    }

    @Test
    fun failsOverAfterTransportException() {
        val transport =
            FakeTransport { call, _ ->
                if (call == 1) throw java.io.IOException("boom")
                200 to stationJson
            }
        val station =
            client(transport, listOf("https://first.test", "https://second.test"))
                .search(RadioSearch())
                .single()

        assertEquals("uuid-1", station.uuid)
        assertEquals(2, transport.urls.size)
    }

    @Test
    fun failsOverAfterHttpError() {
        val transport =
            FakeTransport { call, _ ->
                if (call == 1) 500 to "error" else 200 to stationJson
            }
        val station =
            client(transport, listOf("https://first.test", "https://second.test"))
                .search(RadioSearch())
                .single()

        assertEquals("uuid-1", station.uuid)
        assertEquals(2, transport.urls.size)
    }

    @Test
    fun failsOverAfterMalformedJson() {
        val transport =
            FakeTransport { call, _ ->
                if (call == 1) 200 to "<html>not json</html>" else 200 to stationJson
            }
        val station =
            client(transport, listOf("https://first.test", "https://second.test"))
                .search(RadioSearch())
                .single()

        assertEquals("uuid-1", station.uuid)
        assertEquals(2, transport.urls.size)
    }

    @Test
    fun allMirrorsFailingReturnsEmpty() {
        val transport = FakeTransport { _, _ -> throw java.io.IOException("offline") }
        val radio = client(transport, listOf("https://first.test", "https://second.test"))

        assertTrue(radio.search(RadioSearch()).isEmpty())
        assertEquals(2, transport.urls.size)
    }

    @Test
    fun invalidJsonAndEmptyResponsesReturnEmpty() {
        assertTrue(client(FakeTransport { _, _ -> 200 to "not json" }).search(RadioSearch()).isEmpty())
        assertTrue(client(FakeTransport { _, _ -> 200 to "[]" }).search(RadioSearch()).isEmpty())
        assertTrue(client(FakeTransport { _, _ -> 200 to "" }).search(RadioSearch()).isEmpty())
    }

    @Test
    fun searchOrNullDistinguishesFailureFromNoResults() {
        val failing =
            client(
                FakeTransport { _, _ -> throw java.io.IOException("offline") },
                listOf("https://first.test", "https://second.test"),
            )
        assertNull(failing.searchOrNull(RadioSearch()))
        assertTrue(failing.search(RadioSearch()).isEmpty())

        val empty = client(FakeTransport { _, _ -> 200 to "[]" })
        assertEquals(emptyList<RadioStation>(), empty.searchOrNull(RadioSearch()))
    }

    @Test
    fun malformedStationRowsAreSkipped() {
        val fixture =
            """
            [
              {"stationuuid":"","name":"No id","url_resolved":"https://x.example/stream"},
              {"stationuuid":"no-name","name":"","url_resolved":"https://x.example/stream"},
              {"stationuuid":"no-url","name":"No url"},
              "not an object",
              {"stationuuid":"ok","name":"Good","url_resolved":"https://ok.example/stream",
               "lastcheckok":1}
            ]
            """
        val stations = client(FakeTransport { _, _ -> 200 to fixture }).search(RadioSearch())

        assertEquals(listOf("ok"), stations.map { it.uuid })
    }

    @Test
    fun objectPayloadWithStationsArrayIsHandled() {
        val fixture = """{"stations":$stationJson}"""
        val stations = client(FakeTransport { _, _ -> 200 to fixture }).search(RadioSearch())

        assertEquals("uuid-1", stations.single().uuid)
    }

    @Test
    fun parserMapsBooleanAndNumericVariants() {
        val station =
            radioStation(
                JSONObject(
                    """
                    {"stationuuid":"u","name":"N","url_resolved":"https://x.example/stream",
                     "hls":0,"lastcheckok":false,"ssl_error":"1",
                     "bitrate":"192","clickcount":12.0,"votes":-3}
                    """
                )
            )!!

        assertFalse(station.hls)
        assertFalse(station.lastCheckOk)
        assertTrue(station.sslError)
        assertEquals(192, station.bitrate)
        assertEquals(12, station.clickCount)
        assertEquals(0, station.votes)
    }

    @Test
    fun topAndByUuidEnforceHttps() {
        val fixture =
            """
            [
              {"stationuuid":"plain","name":"Plain","url_resolved":"http://plain.example/stream",
               "lastcheckok":1,"ssl_error":0}
            ]
            """
        val top = client(FakeTransport { _, _ -> 200 to fixture }).top(10)
        assertTrue(top.isEmpty())

        val byUuid = client(FakeTransport { _, _ -> 200 to fixture }).byUuid("plain")
        assertNull(byUuid)
    }

    @Test
    fun clickRegistrationUsesUrlEndpoint() {
        val transport = FakeTransport { _, _ -> 200 to "OK" }
        client(transport).registerClick("uuid-1")

        assertTrue(transport.urls.single().endsWith("/json/url/uuid-1"))
    }

    @Test
    fun clickRegistrationIgnoresFailures() {
        val transport = FakeTransport { _, _ -> throw java.io.IOException("offline") }
        client(transport, listOf("https://first.test", "https://second.test"))
            .registerClick("uuid-1")

        assertEquals(2, transport.urls.size)
    }
}
