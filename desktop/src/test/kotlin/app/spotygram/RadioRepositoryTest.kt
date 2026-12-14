package app.spotygram

import java.net.URLDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
