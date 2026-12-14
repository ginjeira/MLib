package app.spotygram

import java.net.URLDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioRepositoryTest {
    private val https = "https://stream.example/live"
    private val otherHttps = "https://stream.example/other"

    @After
    fun clearLogos() {
        RadioLogoRegistry.clear()
    }

    @Test
    fun searchAndTopReturnAndIndexStations() = runBlocking {
        val transport =
            RoutingTransport(
                search = { 200 to arrayOf(stationJson("u1", https)) },
                top = { 200 to arrayOf(stationJson("u2", otherHttps)) },
            )
        val repository = repository(transport)

        val results = repository.search("jazz", 10)
        assertEquals(listOf("u1"), results.map { it.uuid })
        assertEquals("Station u1", repository.station("u1")?.name)

        val top = repository.refreshTop(5)
        assertEquals(listOf("u2"), top.map { it.uuid })
        assertEquals(listOf("u2"), repository.top.value.map { it.uuid })
        assertEquals("Station u2", repository.station("u2")?.name)
        assertTrue(transport.urls.any { "/json/stations/search?" in it })
        assertTrue(transport.urls.any { it.endsWith("/json/stations/topclick/5") })
    }

    @Test
    fun unknownUuidAndUnresolvableHttpStationFailSoftly() = runBlocking {
        val transport = RoutingTransport(byUuid = { 200 to "[]" })
        val played = mutableListOf<RadioStation>()
        val repository = repository(transport, played)

        assertNull(repository.station("missing"))
        assertNull(repository.resolveForPlayback(station("missing", "http://plain.example/x")))
        assertFalse(repository.playAndRecord(station("missing", "http://plain.example/x")))
        assertTrue(played.isEmpty())
        assertTrue(repository.recents.value.isEmpty())
    }

    @Test
    fun httpStationsAreRejectedForFavoritesAndPlayback() = runBlocking {
        val transport = RoutingTransport()
        val played = mutableListOf<RadioStation>()
        val repository = repository(transport, played)
        val plain = station("u1", "http://plain.example/stream")

        assertFalse(repository.toggleFavorite(plain))
        assertTrue(repository.favorites.value.isEmpty())
        assertFalse(plain.isHttpsPlayable)
        assertFalse(repository.playAndRecord(plain))
        assertTrue(played.isEmpty())
    }

    @Test
    fun favoriteResultDistinguishesHttpAndCap() = runBlocking {
        val store = RadioStore(RepoPreferences())
        repeat(RadioStore.FAVORITES_CAP) { store.toggleFavorite(station(it.toString(), https)) }
        val repository = repository(RoutingTransport(), store = store)

        assertEquals(
            RadioFavoriteResult.HTTPS_ONLY,
            repository.toggleFavoriteResult(station("plain", "http://plain.example/stream")),
        )
        assertEquals(
            RadioFavoriteResult.LIMIT,
            repository.toggleFavoriteResult(station("new", https)),
        )
        assertEquals(RadioStore.FAVORITES_CAP, repository.favorites.value.size)
    }

    @Test
    fun byUuidFallbackRefreshesCachedFavoritesAndRecents() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val cached = station("u1", "https://old.example/stream")
        store.toggleFavorite(cached)
        store.recordRecent(cached)
        val transport =
            RoutingTransport(byUuid = { 200 to arrayOf(stationJson("u1", https)) })
        val repository = repository(transport, store = store)

        val resolved = repository.resolveForPlayback(station("u1", "http://plain.example/stream"))

        assertEquals(https, resolved?.urlResolved)
        assertEquals(https, repository.favorites.value.single().urlResolved)
        assertEquals(https, repository.recents.value.single().urlResolved)
        assertTrue(repository.favorites.value.single().uuid == "u1")
    }

    @Test
    fun cachedHttpsUrlIsUsedWhenApiResolutionFails() = runBlocking {
        val store = RadioStore(RepoPreferences())
        val cached = station("u1", "https://cached.example/stream")
        store.toggleFavorite(cached)
        val transport = RoutingTransport(byUuid = { 500 to "error" })
        val repository = repository(transport, store = store)

        val resolved = repository.resolveForPlayback(station("u1", "http://plain.example/stream"))

        assertEquals("https://cached.example/stream", resolved?.urlResolved)
        assertEquals("u1", repository.favorites.value.single().uuid)
    }

    @Test
    fun playRecordsRecentOnlyAfterSuccessfulStart() = runBlocking {
        val transport = RoutingTransport()
        val played = mutableListOf<RadioStation>()
        var engineAvailable = true
        val repository =
            repository(transport, played, available = { engineAvailable })

        assertTrue(repository.playAndRecord(station("u1", https)))
        assertEquals(listOf("u1"), played.map { it.uuid })
        assertEquals(listOf("u1"), repository.recents.value.map { it.uuid })

        engineAvailable = false
        assertFalse(repository.play(station("u2", otherHttps)))
        assertEquals(listOf("u1"), played.map { it.uuid })
        assertEquals(listOf("u1"), repository.recents.value.map { it.uuid })
    }

    @Test
    fun searchFailureIsDistinctFromNoResults() = runBlocking {
        val failing =
            repository(
                RoutingTransport(search = { throw java.io.IOException("offline") }),
            )
        try {
            failing.search("jazz")
            throw AssertionError("search should surface a network failure")
        } catch (expected: RadioSearchException) {
            // Expected: the UI shows radio_search_failed instead of radio_no_results.
        }

        val empty = repository(RoutingTransport(search = { 200 to "[]" }))
        assertTrue(empty.search("jazz").isEmpty())
    }

    @Test
    fun recordPlayedRecordsRecentAndLastRadio() = runBlocking {
        val lastRadio = mutableListOf<String>()
        val transport = RoutingTransport()
        val repository = repository(transport, onLastRadio = { lastRadio += it })
        val station = station("u1", https)

        repository.recordPlayed(station)

        assertEquals(listOf("u1"), repository.recents.value.map { it.uuid })
        assertEquals(listOf("u1"), lastRadio)
        // HTTP-only stations cannot play in the car and are never recorded.
        repository.recordPlayed(station("u2", "http://plain.example/stream"))
        assertEquals(listOf("u1"), repository.recents.value.map { it.uuid })
        assertEquals(listOf("u1"), lastRadio)
    }

    @Test
    fun cachedStationsAreDistinctAcrossFavoritesRecentsAndTop() = runBlocking {
        val store = RadioStore(RepoPreferences())
        store.toggleFavorite(station("a", https))
        store.recordRecent(station("b", otherHttps))
        val transport =
            RoutingTransport(
                top = {
                    200 to
                        arrayOf(
                            stationJson("a", https),
                            stationJson("c", "https://stream.example/c"),
                        )
                }
            )
        val repository = repository(transport, store = store)

        repository.refreshTop(10)

        assertEquals(
            listOf("a", "b", "c"),
            repository.cachedStations().map { it.uuid },
        )
    }

    @Test
    fun filterOptionsAreCachedUntilTtlExpires() = runBlocking {
        var now = 1_000L
        val transport =
            RoutingTransport(
                countries = {
                    200 to
                        """[{"name":"Portugal","iso_3166_1":"PT","stationcount":9}]"""
                },
                tags = { 200 to """[{"name":"jazz","stationcount":8}]""" },
                languages = {
                    200 to
                        """[{"name":"Portuguese","iso_639":"pt","stationcount":7}]"""
                },
            )
        val repository = repository(transport, nowMillis = { now })

        assertEquals("PT", repository.filterOptions().countries.single().code)
        assertEquals(1, transport.urls.count { it.endsWith("/json/countries") })

        repository.filterOptions()
        assertEquals(1, transport.urls.count { it.endsWith("/json/countries") })

        now += RadioFilters.OPTIONS_TTL_MILLIS
        repository.filterOptions()
        assertEquals(2, transport.urls.count { it.endsWith("/json/countries") })
    }

    @Test
    fun filterOptionsFailureThrowsForRetry() = runBlocking {
        val repository = repository(RoutingTransport(countries = { 500 to "error" }))
        try {
            repository.filterOptions()
            throw AssertionError("filter options should surface a failure")
        } catch (expected: RadioSearchException) {
            // Expected: the picker shows its retry action.
        }
    }

    @Test
    fun searchMapsActiveFiltersIntoQueryParameters() = runBlocking {
        val transport = RoutingTransport(search = { 200 to "[]" })
        val repository = repository(transport)

        repository.search(
            "jazz",
            RadioFilters(
                countryCode = "PT",
                tag = "smooth",
                language = "portuguese",
                codec = "MP3",
                bitrateMin = 128,
            ),
        )

        val decoded = URLDecoder.decode(transport.urls.last(), Charsets.UTF_8.name())
        assertTrue("countrycode=PT" in decoded)
        assertTrue("tag=smooth" in decoded)
        assertTrue("language=portuguese" in decoded)
        assertTrue("codec=MP3" in decoded)
        assertTrue("bitrateMin=128" in decoded)
    }

    @Test
    fun blankQuerySearchesBrowserWithFiltersAndSkipsTuneIn() = runBlocking {
        val transport = RoutingTransport(search = { 200 to arrayOf(stationJson("f1", https)) })
        val tuneIn = FakeTuneInTransport { error("TuneIn must not be called") }
        val repository = repository(transport, tuneInTransport = tuneIn)

        val results =
            repository.search("", RadioFilters(tag = "jazz", countryCode = "PT"), 10)

        assertEquals(listOf("f1"), results.map { it.uuid })
        val decoded = URLDecoder.decode(transport.urls.last(), Charsets.UTF_8.name())
        assertTrue("tag=jazz" in decoded)
        assertTrue("countrycode=PT" in decoded)
        assertFalse("name=" in decoded)
        assertTrue(tuneIn.urls.isEmpty())
    }

    @Test
    fun topCacheIsScopedToFilterKey() = runBlocking {
        var searchCalls = 0
        val transport =
            RoutingTransport(
                top = { 200 to arrayOf(stationJson("top", https)) },
                search = {
                    searchCalls += 1
                    200 to arrayOf(stationJson("filtered-$searchCalls", https))
                },
            )
        val repository = repository(transport)
        val jazz = RadioFilters(tag = "jazz")
        val rock = RadioFilters(tag = "rock")

        assertEquals(
            listOf("filtered-1"),
            repository.refreshTop(jazz, 5).map { it.uuid },
        )
        assertEquals(
            listOf("filtered-2"),
            repository.refreshTop(rock, 5).map { it.uuid },
        )
        assertEquals(
            listOf("filtered-1"),
            repository.refreshTop(jazz, 5).map { it.uuid },
        )
        assertEquals(2, searchCalls)
        assertTrue(transport.urls.none { "/json/stations/topclick/" in it })

        assertEquals(listOf("top"), repository.refreshTop(5).map { it.uuid })
        assertTrue(transport.urls.any { it.endsWith("/json/stations/topclick/5") })
    }

    @Test
    fun reorderFavoritesUpdatesFlowAndPersists() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        listOf("a", "b", "c").forEach { store.toggleFavorite(station(it, https)) }
        val repository = repository(RoutingTransport(), store = store)

        assertTrue(repository.reorderFavorites(0, 2))
        assertEquals(listOf("b", "c", "a"), repository.favorites.value.map { it.uuid })
        assertEquals(listOf("b", "c", "a"), RadioStore(prefs).favorites().map { it.uuid })

        assertFalse(repository.reorderFavorites(0, 99))
        assertEquals(listOf("b", "c", "a"), repository.favorites.value.map { it.uuid })
    }

    @Test
    fun unhealthyProbeStillPlaysResolvedHttpsUrl() = runBlocking {
        val transport = RoutingTransport(byUuid = { 200 to "[]" })
        val played = mutableListOf<RadioStation>()
        val repository =
            repository(
                transport,
                played,
                probe = healthyProbe { RadioProbeResponse(503, "text/html") },
            )

        assertEquals(
            RadioPlayResult.STARTED,
            repository.playAndRecordResult(station("u1", https)),
        )
        assertEquals(listOf(https), played.map { it.urlResolved })
    }

    @Test
    fun unhealthyProbeAfterReResolveStillPlaysFreshUrl() = runBlocking {
        val freshUrl = "https://stream.example/fresh"
        val transport =
            RoutingTransport(byUuid = { 200 to arrayOf(stationJson("u1", freshUrl)) })
        val played = mutableListOf<RadioStation>()
        val repository =
            repository(
                transport,
                played,
                probe = healthyProbe { RadioProbeResponse(503, "text/html") },
            )

        assertEquals(
            RadioPlayResult.STARTED,
            repository.playAndRecordResult(station("u1", "https://stale.example/live")),
        )
        assertEquals(listOf(freshUrl), played.map { it.urlResolved })
        assertEquals(1, transport.urls.count { "/json/stations/byuuid/" in it })
    }

    @Test
    fun resolvePlayableIgnoresUnhealthyProbe() = runBlocking {
        val repository =
            repository(
                RoutingTransport(byUuid = { 200 to "[]" }),
                probe = healthyProbe { RadioProbeResponse(503, "text/html") },
            )

        assertEquals(https, repository.resolvePlayable(station("u1", https))?.urlResolved)
    }

    @Test
    fun failedProbeReResolvesOnceAndPlaysFreshUrl() = runBlocking {
        val freshUrl = "https://stream.example/fresh"
        val transport =
            RoutingTransport(byUuid = { 200 to arrayOf(stationJson("u1", freshUrl)) })
        val played = mutableListOf<RadioStation>()
        val urls = mutableListOf<String>()
        val repository =
            repository(
                transport,
                played,
                probe =
                    healthyProbe { url ->
                        urls += url
                        if (url.contains("stale")) RadioProbeResponse(404, "text/html")
                        else RadioProbeResponse(200, "audio/mpeg")
                    },
            )

        assertEquals(
            RadioPlayResult.STARTED,
            repository.playAndRecordResult(station("u1", "https://stale.example/live")),
        )
        assertEquals(listOf(freshUrl), played.map { it.urlResolved })
        assertEquals(2, urls.size)
        assertEquals(1, transport.urls.count { "/json/stations/byuuid/" in it })
    }

    @Test
    fun cachedHealthAvoidsRepeatedProbe() = runBlocking {
        var probes = 0
        val repository =
            repository(
                RoutingTransport(),
                probe =
                    healthyProbe {
                        probes += 1
                        RadioProbeResponse(200, "audio/mpeg")
                    },
            )

        assertTrue(repository.playAndRecord(station("u1", https)))
        assertTrue(repository.playAndRecord(station("u1", https)))
        assertEquals(1, probes)
    }

    @Test
    fun customStationIsPersistedFavoritedAndProbed() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val custom = RadioCustomStationStore(prefs)
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                customStore = custom,
            )

        val result =
            repository.addCustomStation(
                "https://Example.com:443/live?x=1#fragment",
                name = "",
            )

        assertEquals(RadioAddStationStatus.ADDED, result.status)
        val added = result.station!!
        assertTrue(added.uuid.startsWith("custom:"))
        assertEquals("example.com", added.name)
        assertEquals("custom", added.source)
        assertEquals(1, custom.stations().size)
        assertEquals(listOf(added.uuid), repository.favorites.value.map { it.uuid })
        assertEquals(
            RadioHealthStatus.HEALTHY,
            repository.health.value[added.uuid]?.status,
        )

        assertEquals(
            RadioAddStationStatus.EXISTS,
            repository.addCustomStation(added.urlResolved).status,
        )
        assertEquals(1, repository.favorites.value.size)
    }

    @Test
    fun importStationsAddsHttpsEntriesAndReportsSkips() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val custom = RadioCustomStationStore(prefs)
        val repository = repository(RoutingTransport(), store = store, customStore = custom)

        val result =
            repository.importStations(
                """
                #EXTM3U
                #EXTINF:-1,One
                https://one.example/live
                #EXTINF:-1,Plain
                http://plain.example/live
                #EXTINF:-1,Two
                https://two.example/live
                """.trimIndent()
            )

        assertEquals(2, result.added)
        assertEquals(1, result.skipped)
        assertEquals(0, result.errors)
        assertEquals(2, custom.stations().size)
        assertEquals(2, repository.favorites.value.size)
    }

    @Test
    fun removeCustomStationRemovesFavoriteAndStoreEntry() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val custom = RadioCustomStationStore(prefs)
        val repository = repository(RoutingTransport(), store = store, customStore = custom)
        val added = repository.addCustomStation(https).station!!

        assertTrue(repository.removeCustomStation(added.uuid))
        assertTrue(repository.favorites.value.isEmpty())
        assertTrue(custom.stations().isEmpty())
        assertFalse(repository.removeCustomStation(added.uuid))
    }

    @Test
    fun searchMergesTuneInAndBrowserResults() = runBlocking {
        val transport =
            RoutingTransport(search = { 200 to arrayOf(stationJson("b1", https)) })
        val tuneIn =
            FakeTuneInTransport { url ->
                if ("/Search.ashx" in url) {
                    RadioTuneInResponse(
                        200,
                        tuneInSearchBody(
                            "s1",
                            "Tune Jazz",
                            "https://opml.radiotime.com/Tune.ashx?id=s1",
                            90,
                        ),
                    )
                } else {
                    RadioTuneInResponse(200, "{}")
                }
            }
        val repository = repository(transport, tuneInTransport = tuneIn)

        val results = repository.search("jazz", 10)

        assertEquals(listOf("b1", "tunein:s1"), results.map { it.uuid })
        assertEquals(
            listOf(RADIO_SOURCE_BROWSER, RADIO_SOURCE_TUNEIN),
            results.map { it.source },
        )
        assertTrue(tuneIn.urls.any { "/Search.ashx?query=jazz&render=json" in it })
    }

    @Test
    fun searchDedupesSameStreamAcrossSources() = runBlocking {
        val same = "https://stream.example/same"
        val transport =
            RoutingTransport(search = { 200 to arrayOf(stationJson("b1", same)) })
        val tuneIn =
            FakeTuneInTransport {
                RadioTuneInResponse(200, tuneInSearchBody("s1", "Same", same, 90))
            }
        val repository = repository(transport, tuneInTransport = tuneIn)

        val results = repository.search("same", 10)

        assertEquals(1, results.size)
        assertEquals("b1", results.single().uuid)
        assertEquals(RADIO_SOURCE_BROWSER, results.single().source)
    }

    @Test
    fun emptyQueryAndTopNeverCallTuneIn() = runBlocking {
        val tuneIn =
            FakeTuneInTransport {
                RadioTuneInResponse(
                    200,
                    tuneInSearchBody(
                        "s1",
                        "Tune",
                        "https://opml.radiotime.com/Tune.ashx?id=s1",
                        90,
                    ),
                )
            }
        val transport = RoutingTransport(top = { 200 to arrayOf(stationJson("u2", https)) })
        val repository = repository(transport, tuneInTransport = tuneIn)

        repository.search("   ", 10)
        repository.refreshTop(5)

        assertTrue(tuneIn.urls.isEmpty())
    }

    @Test
    fun tuneInFailureReturnsBrowserResults() = runBlocking {
        val transport =
            RoutingTransport(search = { 200 to arrayOf(stationJson("b1", https)) })
        val tuneIn = FakeTuneInTransport { throw java.io.IOException("offline") }
        val repository = repository(transport, tuneInTransport = tuneIn)

        val results = repository.search("jazz", 10)

        assertEquals(listOf("b1"), results.map { it.uuid })
    }

    @Test
    fun tuneInStationResolvesBeforeProbeAndPersistsSource() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val placeholder = tuneInStation("s1")
        store.toggleFavorite(placeholder)
        val played = mutableListOf<RadioStation>()
        val probed = mutableListOf<String>()
        val tuneIn =
            FakeTuneInTransport { url ->
                if ("/Tune.ashx" in url) {
                    RadioTuneInResponse(200, "https://stream.example/live.m3u8\n")
                } else {
                    RadioTuneInResponse(200, "{}")
                }
            }
        val repository =
            repository(
                RoutingTransport(),
                played,
                store = store,
                tuneInTransport = tuneIn,
                probe =
                    healthyProbe { url ->
                        probed += url
                        RadioProbeResponse(200, "audio/mpeg")
                    },
            )

        assertEquals(
            RadioPlayResult.STARTED,
            repository.playAndRecordResult(placeholder),
        )

        val started = played.single()
        assertEquals("https://stream.example/live.m3u8", started.urlResolved)
        assertTrue(started.hls)
        assertEquals(RADIO_SOURCE_TUNEIN, started.source)
        assertEquals("tunein:s1", started.uuid)
        assertEquals("tunein:tunein:s1", started.healthKey())
        assertEquals(listOf("https://stream.example/live.m3u8"), probed)
        assertEquals(
            "https://stream.example/live.m3u8",
            repository.favorites.value.single().urlResolved,
        )
        assertEquals(RADIO_SOURCE_TUNEIN, repository.favorites.value.single().source)
        assertEquals(RADIO_SOURCE_TUNEIN, repository.station("tunein:s1")?.source)
        assertEquals(RadioHealthStatus.HEALTHY, repository.health.value["tunein:s1"]?.status)
        assertEquals(1, tuneIn.urls.count { "/Tune.ashx" in it })
    }

    @Test
    fun failedTuneInProbeReResolvesOnceAndPlaysFreshUrl() = runBlocking {
        var tuneCalls = 0
        val tuneIn =
            FakeTuneInTransport { url ->
                if ("/Tune.ashx" in url) {
                    tuneCalls += 1
                    val target =
                        if (tuneCalls == 1) "https://stale.example/live"
                        else "https://fresh.example/live"
                    RadioTuneInResponse(200, target)
                } else {
                    RadioTuneInResponse(200, "{}")
                }
            }
        val played = mutableListOf<RadioStation>()
        val probed = mutableListOf<String>()
        val repository =
            repository(
                RoutingTransport(),
                played,
                tuneInTransport = tuneIn,
                probe =
                    healthyProbe { url ->
                        probed += url
                        if ("stale" in url) RadioProbeResponse(404, "text/html")
                        else RadioProbeResponse(200, "audio/mpeg")
                    },
            )

        assertEquals(
            RadioPlayResult.STARTED,
            repository.playAndRecordResult(tuneInStation("s1")),
        )
        assertEquals("https://fresh.example/live", played.single().urlResolved)
        assertEquals(2, tuneCalls)
        assertEquals(
            listOf("https://stale.example/live", "https://fresh.example/live"),
            probed,
        )
    }

    @Test
    fun tuneInHttpOnlyStreamIsUnavailableWithoutProbing() = runBlocking {
        val played = mutableListOf<RadioStation>()
        val probed = mutableListOf<String>()
        val tuneIn =
            FakeTuneInTransport {
                RadioTuneInResponse(200, "http://stream.example/plain\n")
            }
        val repository =
            repository(
                RoutingTransport(),
                played,
                tuneInTransport = tuneIn,
                probe =
                    healthyProbe { url ->
                        probed += url
                        RadioProbeResponse(200, "audio/mpeg")
                    },
            )

        assertEquals(
            RadioPlayResult.UNAVAILABLE,
            repository.playAndRecordResult(tuneInStation("s1")),
        )
        assertTrue(played.isEmpty())
        assertTrue(probed.isEmpty())
    }

    @Test
    fun searchFallsBackToTuneInWhenBrowserFails() = runBlocking {
        val tuneIn =
            FakeTuneInTransport { url ->
                if ("/Search.ashx" in url) {
                    RadioTuneInResponse(
                        200,
                        tuneInSearchBody("s1", "Tune Jazz", "https://stream.example/tune", 90),
                    )
                } else {
                    RadioTuneInResponse(200, "{}")
                }
            }
        val repository =
            repository(
                RoutingTransport(search = { throw java.io.IOException("offline") }),
                tuneInTransport = tuneIn,
            )

        val results = repository.search("jazz", 10)

        assertEquals(listOf("tunein:s1"), results.map { it.uuid })
        assertEquals(RADIO_SOURCE_TUNEIN, results.single().source)
    }

    @Test
    fun tuneInKillSwitchUsesCachedDirectUrlWithoutResolution() = runBlocking {
        val store = RadioStore(RepoPreferences())
        val cached =
            tuneInStation("s1").copy(urlResolved = "https://stream.example/cached")
        store.toggleFavorite(cached)
        val tuneIn = FakeTuneInTransport { error("TuneIn must stay off") }
        val played = mutableListOf<RadioStation>()
        val repository =
            repository(
                RoutingTransport(),
                played,
                store = store,
                tuneInTransport = tuneIn,
                tuneInEnabled = { false },
            )

        assertEquals(RadioPlayResult.STARTED, repository.playAndRecordResult(cached))
        assertEquals("https://stream.example/cached", played.single().urlResolved)
        assertTrue(tuneIn.urls.isEmpty())
    }

    @Test
    fun tuneInKillSwitchFailsGracefullyWithoutACachedDirectUrl() = runBlocking {
        val tuneIn = FakeTuneInTransport { error("TuneIn must stay off") }
        val played = mutableListOf<RadioStation>()
        val repository =
            repository(
                RoutingTransport(),
                played,
                tuneInTransport = tuneIn,
                tuneInEnabled = { false },
            )

        assertEquals(
            RadioPlayResult.UNAVAILABLE,
            repository.playAndRecordResult(tuneInStation("s1")),
        )
        assertTrue(played.isEmpty())
        assertTrue(tuneIn.urls.isEmpty())
    }

    @Test
    fun resolvePlayableReturnsADirectNonPlaceholderUrlForAuto() = runBlocking {
        val repository = repository(RoutingTransport())
        val direct = station("u1", https)

        assertEquals(https, repository.resolvePlayable(direct)?.urlResolved)
    }

    @Test
    fun healthStatusHonoursFailureTtlAndUrlChanges() = runBlocking {
        var now = 1_000L
        val healthStore = RadioHealthStore(nowMillis = { now })
        healthStore.record(
            "radio_browser:u1",
            RadioHealth(RadioHealthStatus.UNHEALTHY, https, now, "status"),
        )
        val repository = repository(RoutingTransport(), nowMillis = { now }, healthStore = healthStore)

        assertEquals(RadioHealthStatus.UNHEALTHY, repository.healthStatus(station("u1", https)))
        assertEquals(
            RadioHealthStatus.UNKNOWN,
            repository.healthStatus(station("u1", otherHttps)),
        )

        now += RadioHealthStore.FAILURE_TTL_MILLIS
        assertEquals(RadioHealthStatus.UNKNOWN, repository.healthStatus(station("u1", https)))
    }

    @Test
    fun topCacheHitReappliesHealthOrderAndRespectsTtl() = runBlocking {
        var now = 1_000L
        val transport =
            RoutingTransport(
                top = {
                    200 to
                        arrayOf(
                            stationJson("dead", https),
                            stationJson("live", otherHttps),
                        )
                }
            )
        val healthStore = RadioHealthStore(nowMillis = { now })
        val repository = repository(transport, nowMillis = { now }, healthStore = healthStore)

        assertEquals(listOf("dead", "live"), repository.refreshTop(5).map { it.uuid })
        healthStore.record(
            "radio_browser:dead",
            RadioHealth(RadioHealthStatus.UNHEALTHY, https, now, "status"),
        )

        assertEquals(listOf("live", "dead"), repository.refreshTop(5).map { it.uuid })
        assertEquals(1, transport.urls.count { "/json/stations/topclick/" in it })

        now += RadioRepository.TOP_CACHE_TTL_MILLIS
        repository.refreshTop(5)
        assertEquals(2, transport.urls.count { "/json/stations/topclick/" in it })
    }

    @Test
    fun importStationsDoesNotProbeEachEntry() = runBlocking {
        var probes = 0
        val prefs = RepoPreferences()
        val repository =
            repository(
                RoutingTransport(),
                store = RadioStore(prefs),
                customStore = RadioCustomStationStore(prefs),
                probe =
                    healthyProbe {
                        probes += 1
                        RadioProbeResponse(200, "audio/mpeg")
                    },
            )

        val result =
            repository.importStations(
                """
                https://one.example/live
                https://two.example/live
                """.trimIndent()
            )

        assertEquals(2, result.added)
        assertEquals(0, probes)
    }

    @Test
    fun unfavoritingACustomStationRemovesItAndAllowsReAdd() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val custom = RadioCustomStationStore(prefs)
        val repository = repository(RoutingTransport(), store = store, customStore = custom)
        val added = repository.addCustomStation(https).station!!

        assertEquals(RadioFavoriteResult.REMOVED, repository.toggleFavoriteResult(added))
        assertTrue(custom.stations().isEmpty())
        assertTrue(repository.customStations.value.isEmpty())
        assertTrue(repository.favorites.value.isEmpty())

        val readded = repository.addCustomStation(https)
        assertEquals(RadioAddStationStatus.ADDED, readded.status)
        assertEquals(listOf(added.uuid), repository.favorites.value.map { it.uuid })
    }

    @Test
    fun updateCustomStationRefreshesRecents() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val custom = RadioCustomStationStore(prefs)
        val repository = repository(RoutingTransport(), store = store, customStore = custom)
        val added = repository.addCustomStation(https, name = "Old").station!!
        repository.recordPlayed(added)
        assertEquals("Old", repository.recents.value.single().name)

        val updated = repository.updateCustomStation(added.uuid, https, name = "New")

        assertEquals(RadioAddStationStatus.ADDED, updated.status)
        assertEquals("New", repository.favorites.value.single().name)
        assertEquals("New", repository.recents.value.single().name)
    }

    @Test
    fun nowPlayingStartsWithoutStationArtworkAndPreservesSameStationSong() = runBlocking {
        val repository = repository(RoutingTransport())

        repository.beginNowPlaying("u1", "Station")
        assertEquals("", repository.nowPlaying.value.artworkUri)
        assertEquals("Station", repository.nowPlaying.value.stationName)

        repository.updateNowPlayingTitle("Artist - Song", "u1")
        assertEquals("Artist", repository.nowPlaying.value.artist)
        assertEquals("Song", repository.nowPlaying.value.songTitle)
        assertEquals("", repository.nowPlaying.value.artworkUri)

        repository.beginNowPlaying("u1", "Renamed")
        assertEquals("Artist", repository.nowPlaying.value.artist)
        assertEquals("Song", repository.nowPlaying.value.songTitle)
        assertEquals("Renamed", repository.nowPlaying.value.stationName)
        assertEquals("u1", repository.nowPlaying.value.stationUuid)
        assertEquals("", repository.nowPlaying.value.artworkUri)

        repository.updateNowPlayingTitle("Unknown", "u1")
        assertEquals("Artist", repository.nowPlaying.value.artist)
        assertEquals("Song", repository.nowPlaying.value.songTitle)

        repository.beginNowPlaying("u2", "Other")
        assertEquals("u2", repository.nowPlaying.value.stationUuid)
        assertTrue(repository.nowPlaying.value.songTitle.isEmpty())
        assertTrue(repository.nowPlaying.value.artist.isEmpty())
        assertEquals("", repository.nowPlaying.value.artworkUri)
    }

    @Test
    fun updateNowPlayingTitleInitializesMissingState() = runBlocking {
        val repository = repository(RoutingTransport())

        repository.updateNowPlayingTitle("Artist - Song", "u1")

        assertEquals("u1", repository.nowPlaying.value.stationUuid)
        assertEquals("Artist", repository.nowPlaying.value.artist)
        assertEquals("Song", repository.nowPlaying.value.songTitle)
        assertTrue(repository.nowPlaying.value.artworkUri.isEmpty())
    }

    @Test
    fun clearNowPlayingSongKeepsStationAndClearsText() = runBlocking {
        val repository = repository(RoutingTransport())

        repository.beginNowPlaying("u1", "Station")
        repository.updateNowPlayingTitle("Artist - Song", "u1")
        assertEquals("Artist", repository.nowPlaying.value.artist)
        assertEquals("Song", repository.nowPlaying.value.songTitle)

        repository.clearNowPlayingSong("u1")
        assertEquals("u1", repository.nowPlaying.value.stationUuid)
        assertEquals("Station", repository.nowPlaying.value.stationName)
        assertTrue(repository.nowPlaying.value.songTitle.isEmpty())
        assertTrue(repository.nowPlaying.value.artist.isEmpty())
        assertTrue(repository.nowPlaying.value.artworkUri.isEmpty())

        repository.updateNowPlayingTitle("Other - Track", "u1")
        assertEquals("Other", repository.nowPlaying.value.artist)
        assertEquals("Track", repository.nowPlaying.value.songTitle)

        repository.clearNowPlayingSong("u2")
        assertEquals("Other", repository.nowPlaying.value.artist)
        assertEquals("Track", repository.nowPlaying.value.songTitle)

        repository.clearNowPlayingSong("u1")
        repository.clearNowPlayingSong("u1")
        assertEquals("u1", repository.nowPlaying.value.stationUuid)
        assertEquals("Station", repository.nowPlaying.value.stationName)
        assertTrue(repository.nowPlaying.value.songTitle.isEmpty())
        assertTrue(repository.nowPlaying.value.artist.isEmpty())
    }

    @Test
    fun requestLogoPublishesResolvedLogo() = runBlocking {
        RadioLogoRegistry.clear()
        val logo = "https://cdn.example/m80.webp"
        val resolver = RecordingLogoResolver(logo)
        val repository = repository(RoutingTransport(), logoResolver = resolver)
        val station = station("u1", https)

        repository.requestLogo(station)

        withTimeout(2_000) {
            while (RadioLogoRegistry.get(station.uuid) == null) delay(10)
        }
        assertEquals(logo, RadioLogoRegistry.get(station.uuid))
        assertEquals(listOf("u1"), resolver.requested)
    }

    @Test
    fun requestLogosDeduplicates() = runBlocking {
        RadioLogoRegistry.clear()
        val resolver = RecordingLogoResolver("https://cdn.example/m80.webp")
        val repository = repository(RoutingTransport(), logoResolver = resolver)
        val station = station("u1", https)

        repository.requestLogos(listOf(station, station.copy(name = "Other")))

        withTimeout(2_000) {
            while (resolver.requested.isEmpty()) delay(10)
        }
        delay(50)
        assertEquals(1, resolver.requested.distinct().size)
        assertEquals(1, resolver.requested.size)
    }

    @Test
    fun discoveredCandidatesSyncOnFavoriteButNotOnSearch() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val transport =
            RoutingTransport(
                search = {
                    200 to
                        arrayOf(
                            """
                            {"stationuuid":"u1","name":"Station u1",
                             "url_resolved":"$https","url":"https://stream.example/backup",
                             "lastcheckok":1,"ssl_error":0}
                            """.trimIndent()
                        )
                }
            )
        val repository = repository(transport, store = store, endpointStore = endpointStore)

        val results = repository.search("jazz", 10)

        assertEquals(listOf("https://stream.example/backup"), results.single().additionalUrls)
        assertTrue(repository.endpoints.value.isEmpty())
        assertTrue(endpointStore.all().isEmpty())

        assertTrue(repository.toggleFavorite(results.single()))
        assertEquals(
            listOf("https://stream.example/backup"),
            repository.fallbackEndpoints("u1").map { it.url },
        )
        assertEquals(
            RADIO_ENDPOINT_ORIGIN_BROWSER,
            repository.fallbackEndpoints("u1").single().origin,
        )
        assertEquals(1, repository.endpoints.value["u1"]?.size)
        assertEquals(1, RadioEndpointStore(prefs).fallbacks("u1").size)
    }

    @Test
    fun playSyncsAdditionalCandidatesToEndpointSidecar() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val played = mutableListOf<RadioStation>()
        val repository =
            repository(
                RoutingTransport(),
                played,
                store = store,
                endpointStore = endpointStore,
            )
        val station =
            station("u2", https)
                .copy(additionalUrls = listOf("https://stream.example/alt.m3u8"))

        assertTrue(repository.playAndRecord(station))

        val fallback = repository.fallbackEndpoints("u2").single()
        assertEquals("https://stream.example/alt.m3u8", fallback.url)
        assertTrue(fallback.hls)
        assertEquals(listOf("u2"), repository.recents.value.map { it.uuid })
    }

    @Test
    fun nextPlaybackEndpointRotatesIdentityHlsAndKeepsPrimary() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val diagnosticsStore = RadioDiagnosticsStore(prefs)
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                endpointStore = endpointStore,
                diagnosticsStore = diagnosticsStore,
                autoValidateEndpoints = false,
            )
        val original =
            station("u1", https)
                .copy(
                    additionalUrls =
                        listOf(
                            "https://stream.example/alt.m3u8",
                            "https://stream.example/third",
                        )
                )
        assertEquals(RadioFavoriteResult.ADDED, repository.toggleFavoriteResult(original))

        val next = repository.nextPlaybackEndpoint(original, https)

        assertTrue(next != null)
        assertEquals("u1", next!!.uuid)
        assertEquals(RADIO_SOURCE_BROWSER, next.source)
        assertEquals("Station u1", next.name)
        assertEquals("https://stream.example/alt.m3u8", next.urlResolved)
        assertTrue(next.hls)
        assertEquals(https, repository.favorites.value.single().urlResolved)
        assertEquals(https, repository.resolveForPlayback(original)?.urlResolved)
        assertEquals(2, repository.fallbackEndpoints("u1").size)
        val event = repository.diagnostics.value.single()
        assertEquals(RadioDiagnosticEvent.FAILOVER_SELECTED, event.event)
        assertEquals("u1", event.stationUuid)
        assertEquals("https://stream.example/alt.m3u8", event.url)
        assertEquals(event, diagnosticsStore.all().single())

        val second =
            repository.nextPlaybackEndpoint(next, "https://stream.example/alt.m3u8")
        assertEquals("https://stream.example/third", second?.urlResolved)
        assertNull(repository.nextPlaybackEndpoint(station("u9", https), https))
    }

    @Test
    fun refreshRadioEndpointsHonoursTtlForceAndDiagnostics() = runBlocking {
        var now = 1_000L
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val diagnosticsStore = RadioDiagnosticsStore(prefs)
        val probed = mutableListOf<String>()
        val probe =
            healthyProbe { url ->
                probed += url
                if ("bad" in url) RadioProbeResponse(503, "text/html")
                else RadioProbeResponse(200, "audio/mpeg")
            }
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                nowMillis = { now },
                probe = probe,
                endpointStore = endpointStore,
                diagnosticsStore = diagnosticsStore,
            )
        val original =
            station("u1", https)
                .copy(
                    additionalUrls =
                        listOf(
                            "https://stream.example/good",
                            "https://stream.example/bad",
                        )
                )
        assertTrue(repository.toggleFavorite(original))
        assertTrue(repository.health.value.isEmpty())

        val refreshed = repository.refreshRadioEndpoints(original)

        assertEquals(2, refreshed.size)
        assertEquals(
            RadioHealthStatus.HEALTHY,
            refreshed.first { it.url.endsWith("/good") }.status,
        )
        assertEquals(
            RadioHealthStatus.UNHEALTHY,
            refreshed.first { it.url.endsWith("/bad") }.status,
        )
        assertEquals(now, refreshed.first { it.url.endsWith("/good") }.checkedAtMillis)
        assertEquals(
            listOf("https://stream.example/good", "https://stream.example/bad"),
            probed,
        )
        assertEquals(2, repository.diagnostics.value.size)
        assertTrue(
            repository.diagnostics.value.any { it.event == RadioDiagnosticEvent.PROBE_OK }
        )
        assertTrue(
            repository.diagnostics.value.any { it.event == RadioDiagnosticEvent.PROBE_FAILED }
        )
        assertTrue(repository.health.value.isEmpty())

        now += RadioEndpointStore.FAILURE_TTL_MILLIS
        probed.clear()
        repository.refreshRadioEndpoints(original)
        assertEquals(listOf("https://stream.example/bad"), probed)

        probed.clear()
        repository.refreshRadioEndpoints(original, force = true)
        assertEquals(
            listOf("https://stream.example/good", "https://stream.example/bad"),
            probed,
        )
    }

    @Test
    fun forcedRefreshDoesNotCoalesceOntoNonForcedInFlight() = runBlocking {
        var now = 1_000L
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val probed = mutableListOf<String>()
        val probeStarted = java.util.concurrent.CountDownLatch(1)
        val releaseProbe = java.util.concurrent.CountDownLatch(1)
        var calls = 0
        val probe =
            RadioProbe(
                object : RadioProbeTransport {
                    override fun execute(request: RadioProbeRequest): RadioProbeResponse {
                        val call = synchronized(this@RadioRepositoryTest) {
                            calls += 1
                            calls
                        }
                        synchronized(probed) { probed += request.url }
                        if (call == 1) {
                            probeStarted.countDown()
                            releaseProbe.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        return RadioProbeResponse(200, "audio/mpeg")
                    }
                }
            )
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                nowMillis = { now },
                probe = probe,
                endpointStore = endpointStore,
            )
        val original =
            station("u1", https)
                .copy(additionalUrls = listOf("https://stream.example/fallback"))
        assertTrue(repository.toggleFavorite(original))

        kotlinx.coroutines.coroutineScope {
            val first =
                async(Dispatchers.Default) {
                    repository.refreshRadioEndpoints(original, force = false)
                }
            assertTrue(probeStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val forced =
                async(Dispatchers.Default) {
                    repository.refreshRadioEndpoints(original, force = true)
                }
            delay(100)
            synchronized(probed) { assertEquals(1, probed.size) }
            releaseProbe.countDown()
            first.await()
            val forcedResult = forced.await()
            assertEquals(RadioHealthStatus.HEALTHY, forcedResult.single().status)
            assertEquals(now, forcedResult.single().checkedAtMillis)
        }
        synchronized(probed) {
            assertEquals(
                listOf(
                    "https://stream.example/fallback",
                    "https://stream.example/fallback",
                ),
                probed,
            )
        }

        probed.clear()
        repository.refreshRadioEndpoints(original, force = false)
        assertTrue(probed.isEmpty())
    }

    @Test
    fun resolutionFallsBackToStoredEndpointWhenPrimaryCannotResolve() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val played = mutableListOf<RadioStation>()
        val repository =
            repository(
                RoutingTransport(byUuid = { 500 to "error" }),
                played,
                store = store,
                endpointStore = endpointStore,
            )
        val original = station("u1", "http://plain.example/stream")
        assertTrue(
            endpointStore.addManualFallback(
                original.uuid,
                original.urlResolved,
                "https://stream.example/fallback.m3u8",
                1_000L,
            )
        )

        val resolved = repository.resolveForPlayback(original)

        assertTrue(resolved != null)
        assertEquals("u1", resolved!!.uuid)
        assertEquals("Station u1", resolved.name)
        assertEquals(RADIO_SOURCE_BROWSER, resolved.source)
        assertEquals("https://stream.example/fallback.m3u8", resolved.urlResolved)
        assertTrue(resolved.hls)
        assertEquals(
            listOf("https://stream.example/fallback.m3u8"),
            repository.fallbackEndpoints("u1").map { it.url },
        )

        assertEquals(RadioPlayResult.STARTED, repository.playAndRecordResult(original))
        assertEquals("https://stream.example/fallback.m3u8", played.single().urlResolved)
    }

    @Test
    fun tuneInPlaceholderUsesStoredFallbackWhenResolutionFails() = runBlocking {
        val prefs = RepoPreferences()
        val endpointStore = RadioEndpointStore(prefs)
        val played = mutableListOf<RadioStation>()
        val tuneIn = FakeTuneInTransport { RadioTuneInResponse(503, "") }
        val repository =
            repository(
                RoutingTransport(),
                played,
                tuneInTransport = tuneIn,
                endpointStore = endpointStore,
            )
        val placeholder = tuneInStation("s1")
        assertTrue(
            endpointStore.addManualFallback(
                placeholder.uuid,
                placeholder.urlResolved,
                "https://stream.example/tune-fallback",
                1_000L,
            )
        )

        val result = repository.playAndRecordResult(placeholder)

        assertEquals(RadioPlayResult.STARTED, result)
        assertEquals("https://stream.example/tune-fallback", played.single().urlResolved)
        assertEquals("tunein:s1", played.single().uuid)
        assertEquals(RADIO_SOURCE_TUNEIN, played.single().source)
        assertTrue(tuneIn.urls.any { "/Tune.ashx" in it })
    }

    @Test
    fun tuneInKillSwitchUsesStoredFallbackWithoutTuneInRequest() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val played = mutableListOf<RadioStation>()
        val tuneIn = FakeTuneInTransport { error("TuneIn must stay off") }
        val repository =
            repository(
                RoutingTransport(),
                played,
                store = store,
                tuneInTransport = tuneIn,
                tuneInEnabled = { false },
                endpointStore = endpointStore,
            )
        val placeholder = tuneInStation("s1")
        assertTrue(
            endpointStore.addManualFallback(
                placeholder.uuid,
                placeholder.urlResolved,
                "https://stream.example/tune-fallback",
                1_000L,
            )
        )

        val result = repository.playAndRecordResult(placeholder)

        assertEquals(RadioPlayResult.STARTED, result)
        assertEquals("https://stream.example/tune-fallback", played.single().urlResolved)
        assertEquals("tunein:s1", played.single().uuid)
        assertTrue(tuneIn.urls.isEmpty())
    }

    @Test
    fun nextPlaybackEndpointUsesStationPrimaryOriginForCustomStation() = runBlocking {
        val prefs = RepoPreferences()
        val endpointStore = RadioEndpointStore(prefs)
        val diagnosticsStore = RadioDiagnosticsStore(prefs)
        val repository =
            repository(
                RoutingTransport(),
                endpointStore = endpointStore,
                diagnosticsStore = diagnosticsStore,
            )
        val custom =
            station("custom:abc", https)
                .copy(
                    source = RADIO_SOURCE_CUSTOM,
                    additionalUrls = listOf("https://stream.example/alt"),
                )
        assertTrue(repository.toggleFavorite(custom))
        val fallback = repository.fallbackEndpoints(custom.uuid).single()

        val chosen = repository.nextPlaybackEndpoint(custom, fallback.url)

        assertEquals(https, chosen?.urlResolved)
        val event = repository.diagnostics.value.single()
        assertEquals(RadioDiagnosticEvent.FAILOVER_SELECTED, event.event)
        assertEquals(RADIO_ENDPOINT_ORIGIN_IMPORT, event.detail)
    }

    @Test
    fun markRadioEndpointFailedMarksStoredFallbackAndIgnoresPrimary() = runBlocking {
        var now = 1_000L
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                nowMillis = { now },
                endpointStore = endpointStore,
            )
        val original =
            station("u1", https)
                .copy(additionalUrls = listOf("https://stream.example/fallback"))
        assertTrue(repository.toggleFavorite(original))
        assertTrue(repository.health.value.isEmpty())

        now = 5_000L
        assertTrue(
            repository.markRadioEndpointFailed(
                "u1",
                "https://stream.example/fallback",
                "player_error",
            )
        )
        val endpoint = repository.fallbackEndpoints("u1").single()
        assertEquals(RadioHealthStatus.UNHEALTHY, endpoint.status)
        assertEquals(5_000L, endpoint.checkedAtMillis)
        assertEquals("player_error", endpoint.reason)
        assertEquals(repository.fallbackEndpoints("u1"), repository.endpoints.value["u1"])
        assertEquals(
            RadioHealthStatus.UNHEALTHY,
            RadioEndpointStore(prefs).fallbacks("u1").single().status,
        )

        assertFalse(repository.markRadioEndpointFailed("u1", https, "primary"))
        assertFalse(repository.markRadioEndpointFailed("", "https://stream.example/fallback"))
        assertFalse(repository.markRadioEndpointFailed("missing", https))
        assertTrue(repository.health.value.isEmpty())
    }

    @Test
    fun diagnosticFieldsAreSanitizedBoundedAndCannotBypassCaps() = runBlocking {
        val repository = repository(RoutingTransport())
        val long = "x".repeat(1_000)
        repository.recordDiagnostic(
            stationUuid = " u1\u0000$long ",
            stationName = " Na\nme $long ",
            url = "https://stream.example/\n$long",
            event = "bad event \u00e9 $long",
            detail = " de\ntail $long ",
            errorCode = " co\rde $long ",
        )

        val first = repository.diagnostics.value.single()
        assertTrue(first.stationUuid.length <= RadioRepository.MAX_DIAGNOSTIC_UUID_CHARS)
        assertTrue(first.stationName.length <= RadioRepository.MAX_DIAGNOSTIC_NAME_CHARS)
        assertTrue(first.url.length <= RadioRepository.MAX_DIAGNOSTIC_URL_CHARS)
        assertTrue(first.event.length <= RadioRepository.MAX_DIAGNOSTIC_EVENT_CHARS)
        assertTrue(
            first.detail.orEmpty().length <= RadioRepository.MAX_DIAGNOSTIC_DETAIL_CHARS
        )
        assertTrue(
            first.errorCode.orEmpty().length <= RadioRepository.MAX_DIAGNOSTIC_ERROR_CODE_CHARS
        )
        assertTrue(first.event.all { it.code in 0x21..0x7E })
        assertFalse(first.stationName.any(Char::isISOControl))
        assertFalse(first.detail.orEmpty().any(Char::isISOControl))
        assertFalse(first.errorCode.orEmpty().any(Char::isISOControl))

        repository.recordRadioDiagnostic(
            RadioDiagnosticEvent(
                timestampMillis = 42L,
                stationUuid = "direct$long",
                stationName = "Direct\n$long",
                url = "https://stream.example/$long",
                event = "direct\u00e9 event$long",
                detail = "detail\t$long",
                errorCode = "code\n$long",
            )
        )
        val direct = repository.diagnostics.value.last()
        assertEquals(42L, direct.timestampMillis)
        assertTrue(direct.stationUuid.length <= RadioRepository.MAX_DIAGNOSTIC_UUID_CHARS)
        assertTrue(direct.stationName.length <= RadioRepository.MAX_DIAGNOSTIC_NAME_CHARS)
        assertTrue(direct.url.length <= RadioRepository.MAX_DIAGNOSTIC_URL_CHARS)
        assertTrue(direct.event.length <= RadioRepository.MAX_DIAGNOSTIC_EVENT_CHARS)
        assertTrue(direct.detail.orEmpty().length <= RadioRepository.MAX_DIAGNOSTIC_DETAIL_CHARS)
        assertTrue(
            direct.errorCode.orEmpty().length <= RadioRepository.MAX_DIAGNOSTIC_ERROR_CODE_CHARS
        )
        assertTrue(direct.event.all { it.code in 0x21..0x7E })

        val before = repository.diagnostics.value.size
        repository.recordRadioDiagnostic(RadioDiagnosticEvent(event = "\u0000\u00e9"))
        assertEquals(before, repository.diagnostics.value.size)
    }

    @Test
    fun reResolutionAndCustomUpdatePreserveStoredEndpoints() = runBlocking {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val custom = RadioCustomStationStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val original =
            station("u1", "https://old.example/live")
                .copy(additionalUrls = listOf("https://stream.example/fallback"))
        val transport =
            RoutingTransport(
                byUuid = {
                    200 to
                        arrayOf(
                            stationJson("u1", "https://fresh.example/live"),
                        )
                }
            )
        val repository =
            repository(
                transport,
                store = store,
                customStore = custom,
                endpointStore = endpointStore,
            )
        assertTrue(repository.toggleFavorite(original))

        val resolved =
            repository.resolveForPlayback(station("u1", "http://plain.example/x"))

        assertEquals("https://fresh.example/live", resolved?.urlResolved)
        assertEquals(
            listOf("https://stream.example/fallback"),
            repository.fallbackEndpoints("u1").map { it.url },
        )

        val added =
            repository.addCustomStation("https://custom.example/live", name = "Custom").station!!
        assertTrue(
            endpointStore.addManualFallback(
                added.uuid,
                added.urlResolved,
                "https://manual.example/live",
                1_000L,
            )
        )
        assertEquals(
            RadioAddStationStatus.ADDED,
            repository.updateCustomStation(added.uuid, added.urlResolved, name = "Renamed").status,
        )
        assertEquals(
            listOf("https://manual.example/live"),
            repository.fallbackEndpoints(added.uuid).map { it.url },
        )
    }

    @Test
    fun repositoryDiagnosticsAreBoundedPersistedAndClearable() = runBlocking {
        val prefs = RepoPreferences()
        val diagnosticsStore = RadioDiagnosticsStore(prefs)
        val repository =
            repository(RoutingTransport(), diagnosticsStore = diagnosticsStore)

        repeat(RadioDiagnosticsStore.MAX_EVENTS + 3) { index ->
            repository.recordDiagnostic(
                stationUuid = "u$index",
                stationName = "Station $index",
                url = "https://stream.example/$index",
                event = RadioDiagnosticEvent.LOAD_ERROR,
                detail = "detail-$index",
                errorCode = "code",
            )
        }
        assertEquals(RadioDiagnosticsStore.MAX_EVENTS, repository.diagnostics.value.size)
        assertEquals("u3", repository.diagnostics.value.first().stationUuid)
        assertEquals(RadioDiagnosticsStore.MAX_EVENTS, diagnosticsStore.all().size)

        repository.recordRadioDiagnostic(
            RadioDiagnosticEvent(
                timestampMillis = 99L,
                stationUuid = "direct",
                stationName = "Direct",
                url = https,
                event = RadioDiagnosticEvent.PLAYER_ERROR,
                errorCode = "decode",
            )
        )
        assertEquals(RadioDiagnosticsStore.MAX_EVENTS, repository.diagnostics.value.size)
        assertEquals("direct", repository.diagnostics.value.last().stationUuid)

        repository.clearRadioDiagnostics()
        assertTrue(repository.diagnostics.value.isEmpty())
        assertTrue(diagnosticsStore.all().isEmpty())
    }

    @Test
    fun radioFallbackWrappersValidateDedupeCapAndUpdateFlow() {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                endpointStore = endpointStore,
            )
        val original = station("u1", https)
        assertTrue(repository.toggleFavorite(original))
        val favoritesBefore = repository.favorites.value

        assertEquals(
            RadioFallbackAddResult.INVALID,
            repository.addRadioFallback("", https, "https://manual.example/a"),
        )
        assertEquals(
            RadioFallbackAddResult.INVALID,
            repository.addRadioFallback("u1", https, "   "),
        )
        assertEquals(
            RadioFallbackAddResult.HTTPS_ONLY,
            repository.addRadioFallback("u1", https, "http://manual.example/a"),
        )
        assertEquals(
            RadioFallbackAddResult.INVALID,
            repository.addRadioFallback(
                "u1",
                https,
                "https://opml.radiotime.com/Tune.ashx?id=s1",
            ),
        )
        assertEquals(
            RadioFallbackAddResult.HTTPS_ONLY,
            repository.addRadioFallback("u1", https, "not a url"),
        )
        assertEquals(
            RadioFallbackAddResult.INVALID,
            repository.addRadioFallback("u1", https, "https://"),
        )
        assertEquals(
            RadioFallbackAddResult.DUPLICATE,
            repository.addRadioFallback("u1", https, https),
        )

        assertEquals(
            RadioFallbackAddResult.ADDED,
            repository.addRadioFallback("u1", https, "https://manual.example/a"),
        )
        assertEquals(
            RadioFallbackAddResult.DUPLICATE,
            repository.addRadioFallback("u1", https, "HTTPS://Manual.Example:443/a#frag"),
        )
        assertEquals(
            RadioFallbackAddResult.ADDED,
            repository.addRadioFallback("u1", https, "https://manual.example/b"),
        )
        assertEquals(
            RadioFallbackAddResult.ADDED,
            repository.addRadioFallback("u1", https, "https://manual.example/c"),
        )
        assertEquals(
            RadioFallbackAddResult.LIMIT,
            repository.addRadioFallback("u1", https, "https://manual.example/d"),
        )
        assertEquals(
            listOf(
                "https://manual.example/a",
                "https://manual.example/b",
                "https://manual.example/c",
            ),
            repository.endpoints.value["u1"]?.map { it.url },
        )
        assertEquals(
            repository.endpoints.value,
            RadioEndpointStore(prefs).all(),
        )
        assertTrue(repository.fallbackEndpoints("u1").all { it.isManual })
        assertEquals(favoritesBefore, repository.favorites.value)
        assertEquals("u1", repository.favorites.value.single().uuid)
        assertEquals(https, repository.favorites.value.single().urlResolved)

        assertFalse(repository.removeRadioFallback("", "https://manual.example/a"))
        assertFalse(repository.removeRadioFallback("u1", "https://manual.example/missing"))
        assertTrue(repository.removeRadioFallback("u1", "https://manual.example/b"))
        assertEquals(
            listOf("https://manual.example/a", "https://manual.example/c"),
            repository.endpoints.value["u1"]?.map { it.url },
        )
        assertEquals(
            listOf("https://manual.example/a", "https://manual.example/c"),
            RadioEndpointStore(prefs).fallbacks("u1").map { it.url },
        )
    }

    @Test
    fun radioFallbackAddPreservesExistingDiscoveredEndpoints() {
        val prefs = RepoPreferences()
        val store = RadioStore(prefs)
        val endpointStore = RadioEndpointStore(prefs)
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                endpointStore = endpointStore,
            )
        val original =
            station("u2", https)
                .copy(additionalUrls = listOf("https://stream.example/discovered"))
        assertTrue(repository.toggleFavorite(original))

        assertEquals(
            RadioFallbackAddResult.ADDED,
            repository.addRadioFallback("u2", https, "https://manual.example/extra"),
        )
        assertEquals(
            listOf(
                "https://stream.example/discovered",
                "https://manual.example/extra",
            ),
            repository.endpoints.value["u2"]?.map { it.url },
        )
        val persisted = repository.endpoints.value["u2"].orEmpty()
        assertEquals(RADIO_ENDPOINT_ORIGIN_BROWSER, persisted.first().origin)
        assertFalse(persisted.first().isManual)
        assertTrue(persisted.last().isManual)
        assertEquals(RADIO_ENDPOINT_ORIGIN_MANUAL, persisted.last().origin)
    }

    @Test
    fun syncRadioCandidatesPublishesAdditionalUrlsWithoutFavorite() {
        val prefs = RepoPreferences()
        val endpointStore = RadioEndpointStore(prefs)
        val repository =
            repository(
                RoutingTransport(),
                store = RadioStore(prefs),
                endpointStore = endpointStore,
            )
        val candidate =
            station("u3", https)
                .copy(
                    additionalUrls =
                        listOf(
                            "https://stream.example/one",
                            "https://stream.example/two.m3u8",
                        )
                )

        repository.syncRadioCandidates(candidate)

        assertEquals(
            listOf("https://stream.example/one", "https://stream.example/two.m3u8"),
            repository.fallbackEndpoints("u3").map { it.url },
        )
        assertTrue(repository.fallbackEndpoints("u3").last().hls)
        assertEquals(
            repository.fallbackEndpoints("u3").map { it.url },
            repository.endpoints.value["u3"]?.map { it.url },
        )
        assertTrue(repository.favorites.value.isEmpty())
    }

    @Test
    fun discoveredSongCallbackFiresOnceOnValidChangeAndSkipsAdsUnknownAndBadXml() =
        runBlocking {
            var now = 5_000L
            val discovered = mutableListOf<DiscoveredSong>()
            val store = RadioStore(RepoPreferences())
            val storedStation = station("u1", https)
            store.toggleFavorite(storedStation)
            val repository =
                repository(
                    RoutingTransport(),
                    store = store,
                    nowMillis = { now },
                    onSongDiscovered = { stationUuid, stationName, artist, title, at ->
                        discovered += DiscoveredSong(stationUuid, stationName, artist, title, at)
                    },
                )

            repository.beginNowPlaying("u1", "Ignored Name")
            assertTrue(discovered.isEmpty())

            repository.updateNowPlayingTitle("Artist - Song", "u1")
            assertEquals(
                listOf(DiscoveredSong("u1", "Station u1", "Artist", "Song", 5_000L)),
                discovered,
            )

            // Repeated frames and unchanged state never fire twice.
            repository.updateNowPlayingTitle("Artist - Song", "u1")
            now = 6_000L
            repository.updateNowPlayingTitle("Artist - Song", "u1")
            assertEquals(1, discovered.size)

            // A real song state change fires with the current timestamp.
            repository.updateNowPlayingTitle("Artist - Song 2", "u1")
            assertEquals(2, discovered.size)
            assertEquals("Song 2", discovered.last().title)
            assertEquals(6_000L, discovered.last().discoveredAt)

            repository.updateNowPlayingTitle("Unknown", "u1")
            repository.updateNowPlayingTitle("N/A", "u1")
            repository.updateNowPlayingTitle("Publicidade", "u1")
            repository.updateNowPlayingTitle("Publicidade - Comercial", "u1")
            repository.updateNowPlayingTitle(
                "<DB_SONG_ID>0</DB_SONG_ID><DB_ARTIST_NAME>A</DB_ARTIST_NAME><DB_TITLE_NAME>T</DB_TITLE_NAME>",
                "u1",
            )
            repository.updateNowPlayingTitle(
                """<?xml version="1.0"?><Other><Title>Nope</Title></Other>""",
                "u1",
            )
            repository.updateNowPlayingTitle(
                "<DB_ARTIST_NAME>A</DB_ARTIST_NAME>",
                "u1",
            )
            assertEquals(2, discovered.size)
        }

    @Test
    fun discoveredSongCallbackSkipsStationSelfMetadataButKeepsNowPlayingDisplay() = runBlocking {
        var now = 5_000L
        val discovered = mutableListOf<DiscoveredSong>()
        val store = RadioStore(RepoPreferences())
        val storedStation = station("u1", https).copy(name = "M80 Radio")
        store.toggleFavorite(storedStation)
        val repository =
            repository(
                RoutingTransport(),
                store = store,
                nowMillis = { now },
                onSongDiscovered = { stationUuid, stationName, artist, title, at ->
                    discovered += DiscoveredSong(stationUuid, stationName, artist, title, at)
                },
            )

        repository.beginNowPlaying("u1", "M80 Radio")
        repository.updateNowPlayingTitle("M80 Radio - M80 96.0 FM", "u1")
        assertTrue(discovered.isEmpty())
        assertEquals("M80 Radio", repository.nowPlaying.value.artist)
        assertEquals("M80 96.0 FM", repository.nowPlaying.value.songTitle)

        now = 6_000L
        repository.updateNowPlayingTitle("Artist - https://m80.pt/stream", "u1")
        assertTrue(discovered.isEmpty())

        now = 7_000L
        repository.updateNowPlayingTitle("Queen - Radio Ga Ga", "u1")
        assertEquals(
            listOf(DiscoveredSong("u1", "M80 Radio", "Queen", "Radio Ga Ga", 7_000L)),
            discovered,
        )

        repository.beginNowPlaying("u2", "Rádio Comercial")
        repository.updateNowPlayingTitle("Rádio Comercial - Comercial FM", "u2")
        assertEquals(1, discovered.size)
        assertEquals("Rádio Comercial", repository.nowPlaying.value.artist)
        assertEquals("Comercial FM", repository.nowPlaying.value.songTitle)
    }

    @Test
    fun discoveredSongCallbackFollowsClearStationSwitchAndMismatch() = runBlocking {
        var now = 100L
        val discovered = mutableListOf<DiscoveredSong>()
        val repository =
            repository(
                RoutingTransport(),
                nowMillis = { now },
                onSongDiscovered = { stationUuid, stationName, artist, title, at ->
                    discovered += DiscoveredSong(stationUuid, stationName, artist, title, at)
                },
            )

        repository.beginNowPlaying("u1", "Station One")
        repository.updateNowPlayingTitle("A - One", "u1")
        assertEquals(
            DiscoveredSong("u1", "Station One", "A", "One", 100L),
            discovered.single(),
        )

        repository.clearNowPlayingSong("u1")
        now = 200L
        repository.updateNowPlayingTitle("A - One", "u1")
        assertEquals(2, discovered.size)
        assertEquals(200L, discovered.last().discoveredAt)

        // Expected station mismatch is ignored before parse/callback.
        repository.updateNowPlayingTitle("A - One", "u2")
        assertEquals(2, discovered.size)

        repository.beginNowPlaying("u2", "Station Two")
        now = 300L
        repository.updateNowPlayingTitle("B - Two", "u2")
        assertEquals(3, discovered.size)
        assertEquals("u2", discovered.last().stationUuid)
        assertEquals("Station Two", discovered.last().stationName)
        assertEquals("B", discovered.last().artist)
        assertEquals("Two", discovered.last().title)
        assertEquals(300L, discovered.last().discoveredAt)

        repository.beginNowPlaying("u1", "Station One")
        now = 400L
        repository.updateNowPlayingTitle("B - Two", "u1")
        assertEquals(4, discovered.size)
        assertEquals("u1", discovered.last().stationUuid)
        assertEquals(400L, discovered.last().discoveredAt)
    }

    @Test
    fun discoveredSongCallbackFailureDoesNotBreakNowPlaying() = runBlocking {
        val repository =
            repository(
                RoutingTransport(),
                onSongDiscovered = { _, _, _, _, _ -> throw IllegalStateException("boom") },
            )

        repository.beginNowPlaying("u1", "Station")
        repository.updateNowPlayingTitle("Artist - Song", "u1")

        assertEquals("u1", repository.nowPlaying.value.stationUuid)
        assertEquals("Artist", repository.nowPlaying.value.artist)
        assertEquals("Song", repository.nowPlaying.value.songTitle)
    }

    private fun repository(
        transport: RadioBrowserTransport,
        played: MutableList<RadioStation> = mutableListOf(),
        available: () -> Boolean = { true },
        store: RadioStore = RadioStore(RepoPreferences()),
        onLastRadio: (String) -> Unit = {},
        artworkLookup: RadioArtworkLookup = RadioArtworkLookup(fetcher = { null }, sleep = {}),
        nowMillis: () -> Long = System::currentTimeMillis,
        probe: RadioProbe = healthyProbe(),
        healthStore: RadioHealthStore = RadioHealthStore(nowMillis = nowMillis),
        customStore: RadioCustomStationStore? = null,
        tuneInTransport: RadioTuneInTransport =
            RadioTuneInTransport {
                RadioTuneInResponse(200, """{"head":{"status":"200"},"body":[]}""")
            },
        tuneInEnabled: () -> Boolean = { true },
        logoStore: RadioLogoStore? = null,
        logoResolver: RadioLogoResolver? = null,
        endpointStore: RadioEndpointStore = RadioEndpointStore(),
        diagnosticsStore: RadioDiagnosticsStore = RadioDiagnosticsStore(),
        autoValidateEndpoints: Boolean = true,
        onSongDiscovered:
            (
                stationUuid: String,
                stationName: String,
                artist: String,
                title: String,
                discoveredAt: Long,
            ) -> Unit = { _, _, _, _, _ -> },
    ): RadioRepository =
        RadioRepository(
            store = store,
            client =
                RadioBrowserClient(listOf("https://mirror.test"), transport).apply {
                    requestSpacingMillis = 0L
                },
            tuneIn =
                RadioTuneInClient("https://tune.test", tuneInTransport).apply {
                    requestSpacingMillis = 0L
                },
            tuneInEnabled = tuneInEnabled,
            scope = CoroutineScope(Dispatchers.Unconfined),
            playRadio = { station ->
                if (available()) {
                    played += station
                    true
                } else {
                    false
                }
            },
            onLastRadio = onLastRadio,
            artworkLookup = artworkLookup,
            nowMillis = nowMillis,
            probe = probe,
            healthStore = healthStore,
            customStore = customStore,
            logoStore = logoStore,
            logoResolver = logoResolver,
            endpointStore = endpointStore,
            diagnosticsStore = diagnosticsStore,
            autoValidateEndpoints = autoValidateEndpoints,
            onSongDiscovered = onSongDiscovered,
        )

    private fun healthyProbe(
        response: (String) -> RadioProbeResponse = {
            RadioProbeResponse(200, "audio/mpeg")
        },
    ): RadioProbe =
        RadioProbe(
            object : RadioProbeTransport {
                override fun execute(request: RadioProbeRequest): RadioProbeResponse =
                    response(request.url)
            }
        )

    private fun station(uuid: String, url: String) =
        RadioStation(
            uuid = uuid,
            name = "Station $uuid",
            urlResolved = url,
            homepage = "",
            favicon = "",
            tags = "",
            countryCode = "",
            language = "",
            codec = "",
            bitrate = 128,
            hls = false,
            lastCheckOk = true,
            sslError = false,
            clickCount = 0,
            votes = 0,
        )

    private fun arrayOf(vararg rows: String): String = rows.joinToString(",", "[", "]")

    private fun stationJson(uuid: String, url: String): String =
        """
        {"stationuuid":"$uuid","name":"Station $uuid","url_resolved":"$url",
         "lastcheckok":1,"ssl_error":0}
        """

    private fun tuneInStation(guideId: String) =
        RadioStation(
            uuid = "tunein:$guideId",
            name = "TuneIn $guideId",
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

    private fun tuneInSearchBody(
        guideId: String,
        text: String,
        url: String,
        reliability: Int = 90,
    ): String =
        """
        {"head":{"status":"200"},"body":[
          {"type":"audio","item":"station","guide_id":"$guideId","text":"$text",
           "URL":"$url","reliability":"$reliability","formats":"mp3","bitrate":"128"}
        ]}
        """
}

private data class DiscoveredSong(
    val stationUuid: String,
    val stationName: String,
    val artist: String,
    val title: String,
    val discoveredAt: Long,
)

private class RecordingLogoResolver(private val logo: String?) : RadioLogoResolver {
    val requested = mutableListOf<String>()

    override suspend fun resolve(station: RadioStation): String? {
        requested += station.uuid
        return logo
    }
}

private class FakeTuneInTransport(
    private val respond: (url: String) -> RadioTuneInResponse,
) : RadioTuneInTransport {
    val urls = mutableListOf<String>()

    override fun get(url: String): RadioTuneInResponse {
        urls += url
        return respond(url)
    }
}

private class RoutingTransport(
    private val search: () -> Pair<Int, String> = { 200 to "[]" },
    private val top: () -> Pair<Int, String> = { 200 to "[]" },
    private val byUuid: () -> Pair<Int, String> = { 200 to "[]" },
    private val countries: () -> Pair<Int, String> = { 200 to "[]" },
    private val tags: () -> Pair<Int, String> = { 200 to "[]" },
    private val languages: () -> Pair<Int, String> = { 200 to "[]" },
) : RadioBrowserTransport {
    val urls = mutableListOf<String>()

    override fun get(url: String): Pair<Int, String> {
        urls += url
        return when {
            url.endsWith("/json/countries") -> countries()
            url.endsWith("/json/tags") -> tags()
            url.endsWith("/json/languages") -> languages()
            "/json/stations/search?" in url -> search()
            "/json/stations/topclick/" in url -> top()
            "/json/stations/byuuid/" in url -> byUuid()
            else -> 404 to ""
        }
    }
}

private class RepoPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()

    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}
