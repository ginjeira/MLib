package app.spotygram

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioTuneInClientTest {
    private class FakeTransport(
        private val respond: (call: Int, url: String) -> RadioTuneInResponse,
    ) : RadioTuneInTransport {
        val urls = mutableListOf<String>()

        override fun get(url: String): RadioTuneInResponse {
            urls += url
            return respond(urls.size, url)
        }
    }

    private fun client(
        transport: RadioTuneInTransport,
        now: () -> Long = { 1_000L },
    ): RadioTuneInClient =
        RadioTuneInClient("https://tune.test", transport, now).apply {
            requestSpacingMillis = 0L
        }

    private val searchJson =
        """
        {
          "head": {"status": "200"},
          "body": [
            {"element":"outline","type":"audio","text":"Jazz FM",
             "URL":"http://opml.radiotime.com/Tune.ashx?id=s1",
             "guide_id":"s1","image":"https://cdn.example/jazz.png",
             "bitrate":"128","reliability":"95","subtext":"jazz,smooth",
             "formats":"mp3","item":"station","playing":"Jazz FM"},
            {"element":"outline","type":"link","text":"An Artist",
             "URL":"https://example.com/artist","guide_id":"p2","item":"artist"},
            {"element":"outline","type":"link","text":"A Show",
             "guide_id":"p3","item":"show"},
            {"element":"outline","type":"link","text":"A Link",
             "URL":"https://example.com","guide_id":"link1","item":"link"},
            {"element":"outline","type":"audio","text":"No Guide","item":"station"},
            {"element":"outline","type":"audio","text":"Weak",
             "URL":"https://opml.radiotime.com/Tune.ashx?id=s2",
             "guide_id":"s2","reliability":"40","item":"station"}
          ]
        }
        """

    @Test
    fun searchKeepsOnlyStationsAndMapsFields() {
        val transport = FakeTransport { _, _ -> RadioTuneInResponse(200, searchJson) }
        val stations = client(transport).search("jazz", 10)

        assertEquals(listOf("tunein:s1", "tunein:s2"), stations.map { it.uuid })
        val station = stations.first()
        assertEquals("Jazz FM", station.name)
        assertEquals("https://opml.radiotime.com/Tune.ashx?id=s1", station.urlResolved)
        assertEquals(RADIO_SOURCE_TUNEIN, station.source)
        assertEquals("jazz,smooth", station.tags)
        assertEquals("mp3", station.codec)
        assertEquals(128, station.bitrate)
        assertEquals("https://cdn.example/jazz.png", station.favicon)
        assertEquals("", station.countryCode)
        assertEquals("", station.language)
        assertFalse(station.hls)
        assertTrue(station.lastCheckOk)
        assertFalse(station.sslError)
        assertEquals(0, station.clickCount)
        assertEquals(0, station.votes)
        assertTrue(station.isTuneIn)

        assertFalse(stations.last().lastCheckOk)
        assertEquals(1, transport.urls.size)
        assertTrue(transport.urls.single().startsWith("https://tune.test/Search.ashx?"))
        assertTrue("query=jazz" in transport.urls.single())
        assertTrue("render=json" in transport.urls.single())
    }

    @Test
    fun searchDropsHttpIconsAndKeepsHttpsOnes() {
        val fixture =
            """
            {"head":{"status":"200"},"body":[
              {"type":"audio","text":"Https","guide_id":"s1","item":"station",
               "image":"https://cdn.example/a.png"},
              {"type":"audio","text":"Http","guide_id":"s2","item":"station",
               "image":"http://cdn.example/b.png"},
              {"type":"audio","text":"Relative","guide_id":"s3","item":"station",
               "image":"//cdn.example/c.png"}
            ]}
            """
        val stations = client(FakeTransport { _, _ -> RadioTuneInResponse(200, fixture) }).search("x")

        assertEquals(listOf("https://cdn.example/a.png", "", "https://cdn.example/c.png"), stations.map { it.favicon })
    }

    @Test
    fun searchCapsResultsAtThirty() {
        val rows =
            (0 until 40).joinToString(",", "[", "]") { index ->
                """{"type":"audio","text":"Station $index","guide_id":"s$index","item":"station"}"""
            }
        val fixture = """{"head":{"status":"200"},"body":$rows}"""

        val stations = client(FakeTransport { _, _ -> RadioTuneInResponse(200, fixture) }).search("x", 100)

        assertEquals(TUNEIN_MAX_RESULTS, stations.size)
        assertEquals("tunein:s0", stations.first().uuid)
        assertEquals("tunein:s29", stations.last().uuid)
    }

    @Test
    fun malformedStatusAndRateLimitReturnEmpty() {
        val malformed = client(FakeTransport { _, _ -> RadioTuneInResponse(200, "not json") })
        assertTrue(malformed.search("jazz").isEmpty())

        val failedHead =
            client(FakeTransport { _, _ -> RadioTuneInResponse(200, """{"head":{"status":"500"},"body":[]}""") })
        assertTrue(failedHead.search("jazz").isEmpty())

        val limited = client(FakeTransport { _, _ -> RadioTuneInResponse(429, "slow down") })
        assertTrue(limited.search("jazz").isEmpty())

        val forbidden = client(FakeTransport { _, _ -> RadioTuneInResponse(403, "no") })
        assertTrue(forbidden.search("jazz").isEmpty())

        val offline = client(FakeTransport { _, _ -> throw java.io.IOException("offline") })
        assertTrue(offline.search("jazz").isEmpty())
    }

    @Test
    fun searchIsCachedByQueryAndLimit() {
        var now = 1_000L
        val transport = FakeTransport { _, _ -> RadioTuneInResponse(200, searchJson) }
        val radio = client(transport) { now }

        assertEquals(2, radio.search("jazz", 10).size)
        assertEquals(1, transport.urls.size)
        assertEquals(2, radio.search("jazz", 10).size)
        assertEquals(1, transport.urls.size)

        radio.search("jazz", 5)
        assertEquals(2, transport.urls.size)

        now += 10 * 60 * 1000L
        radio.search("jazz", 10)
        assertEquals(3, transport.urls.size)
    }

    @Test
    fun rateLimitUsesCachedResult() {
        var now = 1_000L
        val transport =
            FakeTransport { call, _ ->
                if (call == 1) RadioTuneInResponse(200, searchJson)
                else RadioTuneInResponse(429, "slow down")
            }
        val radio = client(transport) { now }
        radio.cacheTtlMillis = 1_000L

        assertEquals(2, radio.search("jazz", 10).size)
        now += 2_000L
        assertEquals(2, radio.search("jazz", 10).size)
        assertEquals(2, transport.urls.size)
    }

    @Test
    fun resolvesDirectUrlAndHls() {
        val station = tuneInStation("s1")
        val direct = client(FakeTransport { _, _ -> RadioTuneInResponse(200, "https://stream.example/live\n") })
        val resolved = direct.resolveStream(station)!!

        assertEquals("https://stream.example/live", resolved.urlResolved)
        assertFalse(resolved.hls)
        assertEquals(RADIO_SOURCE_TUNEIN, resolved.source)
        assertEquals("tunein:s1", resolved.uuid)

        val hls = client(FakeTransport { _, _ -> RadioTuneInResponse(200, "https://stream.example/live.m3u8?t=1") })
        assertTrue(hls.resolveStream(station)!!.hls)
    }

    @Test
    fun resolvesM3uAndPlsPlaylists() {
        val station = tuneInStation("s1")
        val m3u =
            client(
                FakeTransport { _, _ ->
                    RadioTuneInResponse(
                        200,
                        "#EXTM3U\n#EXTINF:-1,Jazz\nhttps://stream.example/jazz\n",
                    )
                }
            )
        assertEquals("https://stream.example/jazz", m3u.resolveStream(station)?.urlResolved)

        val plsBody =
            "[playlist]\nFile1=https://stream.example/pls\nTitle1=Pls\nNumberOfEntries=1\n"
        val pls =
            client(FakeTransport { _, _ -> RadioTuneInResponse(200, plsBody) })
        assertEquals("https://stream.example/pls", pls.resolveStream(station)?.urlResolved)
    }

    @Test
    fun resolutionKeepsAdditionalPlaylistCandidatesUpToThree() {
        val station = tuneInStation("s1")
        val m3u =
            client(
                FakeTransport { _, _ ->
                    RadioTuneInResponse(
                        200,
                        """
                        #EXTM3U
                        https://stream.example/first
                        https://stream.example/second
                        http://stream.example/plain
                        https://stream.example/third?t=1
                        https://STREAM.example:443/second#dup
                        https://opml.radiotime.com/Tune.ashx?id=s9
                        https://stream.example/fourth
                        """.trimIndent(),
                    )
                }
            )
        val resolved = m3u.resolveStream(station)!!
        assertEquals("https://stream.example/first", resolved.urlResolved)
        assertEquals(
            listOf(
                "https://stream.example/second",
                "https://stream.example/third?t=1",
                "https://stream.example/fourth",
            ),
            resolved.additionalUrls,
        )

        val pls =
            client(
                FakeTransport { _, _ ->
                    RadioTuneInResponse(
                        200,
                        """
                        [playlist]
                        File1=https://stream.example/a
                        File2=https://stream.example/b
                        File3=https://stream.example/a
                        NumberOfEntries=3
                        """.trimIndent(),
                    )
                }
            )
        val fromPls = pls.resolveStream(station)!!
        assertEquals("https://stream.example/a", fromPls.urlResolved)
        assertEquals(listOf("https://stream.example/b"), fromPls.additionalUrls)
    }

    @Test
    fun resolutionRejectsHttpOnlyAndPrefersHttpsInMixedPlaylists() {
        val station = tuneInStation("s1")

        val httpDirect =
            client(FakeTransport { _, _ -> RadioTuneInResponse(200, "http://stream.example/live") })
        assertNull(httpDirect.resolveStream(station))

        val httpPlaylist =
            client(
                FakeTransport { _, _ ->
                    RadioTuneInResponse(
                        200,
                        "#EXTM3U\n#EXTINF:-1,Plain\nhttp://stream.example/plain\n",
                    )
                }
            )
        assertNull(httpPlaylist.resolveStream(station))

        val mixed =
            client(
                FakeTransport { _, _ ->
                    RadioTuneInResponse(
                        200,
                        "#EXTM3U\n#EXTINF:-1,Plain\nhttp://stream.example/plain\n" +
                            "#EXTINF:-1,Secure\nhttps://stream.example/secure\n",
                    )
                }
            )
        assertEquals("https://stream.example/secure", mixed.resolveStream(station)?.urlResolved)
    }

    @Test
    fun resolutionUsesRedirectLocationAndRejectsHttpLocation() {
        val station = tuneInStation("s1")

        val secure =
            client(FakeTransport { _, _ -> RadioTuneInResponse(302, location = "https://stream.example/live") })
        assertEquals("https://stream.example/live", secure.resolveStream(station)?.urlResolved)

        val plain =
            client(FakeTransport { _, _ -> RadioTuneInResponse(302, location = "http://stream.example/live") })
        assertNull(plain.resolveStream(station))

        val limited = client(FakeTransport { _, _ -> RadioTuneInResponse(429) })
        assertNull(limited.resolveStream(station))

        val offline = client(FakeTransport { _, _ -> throw java.io.IOException("offline") })
        assertNull(offline.resolveStream(station))
    }

    @Test
    fun resolutionIgnoresTuneInEndpointsInsideTheResponse() {
        val station = tuneInStation("s1")
        val nested =
            client(
                FakeTransport { _, _ ->
                    RadioTuneInResponse(200, "https://opml.radiotime.com/Tune.ashx?id=s9")
                }
            )

        assertNull(nested.resolveStream(station))
    }

    @Test
    fun sourceFieldRoundTripsDefaultsAndHealthKey() {
        val tuneIn = tuneInStation("s1")
        val parsed = RadioStation.fromJson(tuneIn.toJson())!!
        assertEquals("tunein:s1", parsed.uuid)
        assertEquals(RADIO_SOURCE_TUNEIN, parsed.source)
        assertEquals("tunein:tunein:s1", parsed.healthKey())

        val browser =
            RadioStation.fromJson(
                JSONObject(
                    """{"stationuuid":"u1","name":"N","url_resolved":"https://x.example/live"}"""
                )
            )!!
        assertEquals(RADIO_SOURCE_BROWSER, browser.source)
        assertEquals("radio_browser", RADIO_SOURCE_BROWSER)

        val legacy =
            RadioStation.fromJson(
                JSONObject(
                    """{"stationuuid":"u1","name":"N","url_resolved":"https://x.example/live",
                       "source":"browser"}"""
                )
            )!!
        assertEquals(RADIO_SOURCE_BROWSER, legacy.source)
    }

    private fun tuneInStation(guideId: String) =
        RadioStation(
            uuid = "tunein:$guideId",
            name = "Station $guideId",
            urlResolved = "https://opml.radiotime.com/Tune.ashx?id=$guideId",
            homepage = "",
            favicon = "",
            tags = "",
            countryCode = "",
            language = "",
            codec = "",
            bitrate = 0,
            hls = false,
            lastCheckOk = true,
            sslError = false,
            clickCount = 0,
            votes = 0,
            source = RADIO_SOURCE_TUNEIN,
        )
}
