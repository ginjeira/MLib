package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioEndpointStoreTest {
    private val primary = "https://stream.example/live"

    @Test
    fun endpointsAndDiagnosticsRoundTripAcrossInstances() {
        val prefs = EndpointPrefs()
        val store = RadioEndpointStore(prefs)
        assertTrue(store.all().isEmpty())
        assertTrue(store.syncDiscoveredCandidates("u1", primary, listOf(candidate("https://stream.example/a")), 1_000L))
        assertTrue(store.updateEndpointStatus("u1", "https://stream.example/a", RadioHealthStatus.HEALTHY, 2_000L, 42L, null))

        val reloaded = RadioEndpointStore(prefs)
        val endpoint = reloaded.fallbacks("u1").single()
        assertEquals("https://stream.example/a", endpoint.url)
        assertEquals(RADIO_ENDPOINT_ORIGIN_BROWSER, endpoint.origin)
        assertFalse(endpoint.isManual)
        assertFalse(endpoint.hls)
        assertEquals(RadioHealthStatus.HEALTHY, endpoint.status)
        assertEquals(2_000L, endpoint.checkedAtMillis)
        assertEquals(42L, endpoint.latencyMs)
        assertNull(endpoint.reason)
    }

    @Test
    fun malformedAndWrongVersionPayloadsLoadEmpty() {
        val payloads =
            listOf(
                "not json",
                "",
                """{"version":2,"stations":[]}""",
                """{"stations":[]}""",
                """{"version":1,"stations":"nope"}""",
                """{"version":1,"stations":[{"uuid":""}]}""",
            )
        for (payload in payloads) {
            val prefs = EndpointPrefs()
            prefs.values[RadioEndpointStore.KEY] = payload
            assertTrue(RadioEndpointStore(prefs).all().isEmpty())
        }

        val diagnosticsPrefs = EndpointPrefs()
        diagnosticsPrefs.values[RadioDiagnosticsStore.KEY] = "not json"
        assertTrue(RadioDiagnosticsStore(diagnosticsPrefs).all().isEmpty())
        diagnosticsPrefs.values[RadioDiagnosticsStore.KEY] = """{"version":2,"events":[]}"""
        assertTrue(RadioDiagnosticsStore(diagnosticsPrefs).all().isEmpty())
    }

    @Test
    fun discoveredCandidatesFilterHttpsAndPlaceholdersAndDedupe() {
        val prefs = EndpointPrefs()
        val store = RadioEndpointStore(prefs)
        val accepted =
            store.syncDiscoveredCandidates(
                "u1",
                "HTTPS://Stream.Example:443/live",
                listOf(
                    candidate("http://plain.example/live"),
                    candidate("https://opml.radiotime.com/Tune.ashx?id=s1"),
                    candidate("not a url"),
                    candidate(""),
                    candidate("HTTPS://STREAM.example:443/same#frag"),
                    candidate("https://stream.example/same"),
                    candidate("https://other.example/live"),
                ),
                1_000L,
            )
        assertTrue(accepted)
        assertEquals(
            listOf("https://stream.example/same", "https://other.example/live"),
            store.fallbacks("u1").map { it.url },
        )

        // The primary URL is never stored as its own fallback.
        store.syncDiscoveredCandidates("u2", primary, listOf(candidate(primary)), 1_000L)
        assertTrue(store.fallbacks("u2").isEmpty())
    }

    @Test
    fun fallbacksCapAtThreePerStationAndManualRefreshPreserves() {
        val prefs = EndpointPrefs()
        val store = RadioEndpointStore(prefs)
        store.syncDiscoveredCandidates(
            "u1",
            primary,
            listOf(
                candidate("https://stream.example/1"),
                candidate("https://stream.example/2"),
                candidate("https://stream.example/3"),
                candidate("https://stream.example/4"),
                candidate("https://stream.example/5"),
            ),
            1_000L,
        )
        assertEquals(
            listOf(
                "https://stream.example/1",
                "https://stream.example/2",
                "https://stream.example/3",
            ),
            store.fallbacks("u1").map { it.url },
        )

        assertTrue(store.addManualFallback("u2", primary, "https://manual.example/live", 1_000L))
        assertTrue(store.syncDiscoveredCandidates("u2", primary, listOf(candidate("https://stream.example/auto")), 2_000L))
        val endpoints = store.fallbacks("u2")
        assertEquals(2, endpoints.size)
        assertTrue(endpoints.first().isManual)
        assertEquals(RADIO_ENDPOINT_ORIGIN_MANUAL, endpoints.first().origin)
        assertEquals("https://stream.example/auto", endpoints.last().url)

        assertTrue(store.addManualFallback("u2", primary, "https://manual.example/2", 1_000L))
        assertFalse(store.addManualFallback("u2", primary, "https://manual.example/3", 1_000L))
        assertEquals(3, store.fallbacks("u2").size)
    }

    @Test
    fun manualFallbackCanBeRemovedAndPersists() {
        val prefs = EndpointPrefs()
        val store = RadioEndpointStore(prefs)
        assertTrue(store.addManualFallback("u1", primary, "HTTPS://Manual.Example:443/live#x", 1_000L))
        assertEquals(listOf("https://manual.example/live"), RadioEndpointStore(prefs).fallbacks("u1").map { it.url })

        assertTrue(store.removeFallback("u1", "https://manual.example/live"))
        assertFalse(store.removeFallback("u1", "https://manual.example/live"))
        assertTrue(RadioEndpointStore(prefs).fallbacks("u1").isEmpty())
        assertFalse(store.addManualFallback("u1", primary, primary, 1_000L))
    }

    @Test
    fun stationsCapAtFiveHundred() {
        val store = RadioEndpointStore(EndpointPrefs())
        for (index in 0 until RadioEndpointStore.MAX_STATIONS + 2) {
            store.syncDiscoveredCandidates(
                "u$index",
                primary,
                listOf(candidate("https://stream.example/$index")),
                1_000L,
            )
        }
        assertEquals(RadioEndpointStore.MAX_STATIONS, store.all().size)
        assertNotNull(store.all()["u${RadioEndpointStore.MAX_STATIONS - 1}"])
        assertNull(store.all()["u${RadioEndpointStore.MAX_STATIONS}"])
    }

    @Test
    fun statusUpdateStoresReasonAndMissingEndpointIsIgnored() {
        val store = RadioEndpointStore(EndpointPrefs())
        store.syncDiscoveredCandidates("u1", primary, listOf(candidate("https://stream.example/a")), 1_000L)

        assertTrue(
            store.updateEndpointStatus(
                "u1",
                "https://stream.example/a",
                RadioHealthStatus.UNHEALTHY,
                5_000L,
                null,
                "status",
            )
        )
        val endpoint = store.fallbacks("u1").single()
        assertEquals(RadioHealthStatus.UNHEALTHY, endpoint.status)
        assertEquals(5_000L, endpoint.checkedAtMillis)
        assertEquals("status", endpoint.reason)
        assertFalse(
            store.updateEndpointStatus(
                "u1",
                "https://stream.example/missing",
                RadioHealthStatus.HEALTHY,
                5_000L,
            )
        )
    }

    @Test
    fun selectorRotatesAfterFailedUrlAndNeverReturnsIt() {
        val fallbacks =
            listOf(
                endpoint("https://stream.example/b"),
                endpoint("https://stream.example/c"),
            )
        assertEquals("https://stream.example/b", select(primary, fallbacks, primary)?.url)
        assertEquals("https://stream.example/c", select(primary, fallbacks, "https://stream.example/b")?.url)
        assertEquals(primary, select(primary, fallbacks, "https://stream.example/c")?.url)
        assertTrue(
            select(primary, fallbacks, "https://stream.example/b")?.url != "https://stream.example/b"
        )
    }

    @Test
    fun selectorPrefersFreshHealthyThenFallsBackToRotationAfterTtl() {
        val healthyExpiresAt = 10_000L
        val fallbacks =
            listOf(
                endpoint("https://stream.example/b"),
                endpoint(
                    "https://stream.example/c",
                    status = RadioHealthStatus.HEALTHY,
                    checkedAtMillis = 5_000L,
                ),
            )
        assertEquals(
            "https://stream.example/c",
            chooseNextRadioEndpoint(
                primaryUrl = primary,
                fallbacks = fallbacks,
                failedUrl = primary,
                nowMillis = healthyExpiresAt - 1,
            )?.url,
        )
        assertEquals(
            "https://stream.example/b",
            chooseNextRadioEndpoint(
                primaryUrl = primary,
                fallbacks = fallbacks,
                failedUrl = primary,
                nowMillis = healthyExpiresAt + RadioEndpointStore.HEALTHY_TTL_MILLIS,
            )?.url,
        )
    }

    @Test
    fun selectorDeprioritizesFreshUnhealthyAndReturnsNullForSingleCandidate() {
        val fallbacks =
            listOf(
                endpoint(
                    "https://stream.example/b",
                    status = RadioHealthStatus.UNHEALTHY,
                    checkedAtMillis = 5_000L,
                ),
                endpoint("https://stream.example/c"),
            )
        val chosen =
            chooseNextRadioEndpoint(
                primaryUrl = primary,
                fallbacks = fallbacks,
                failedUrl = primary,
                nowMillis = 6_000L,
            )
        assertEquals("https://stream.example/c", chosen?.url)

        assertNull(
            chooseNextRadioEndpoint(
                primaryUrl = primary,
                fallbacks = emptyList(),
                failedUrl = primary,
                nowMillis = 1_000L,
            )
        )
        assertNull(
            chooseNextRadioEndpoint(
                primaryUrl = primary,
                fallbacks = listOf(endpoint(primary)),
                failedUrl = primary,
                nowMillis = 1_000L,
            )
        )
    }

    @Test
    fun selectorRejectsInvalidFallbacksAndHlsIsInferred() {
        val fallbacks =
            listOf(
                endpoint("http://plain.example/live"),
                endpoint("https://opml.radiotime.com/Tune.ashx?id=s1"),
                endpoint("https://stream.example/live.m3u8?t=1"),
            )
        val chosen =
            chooseNextRadioEndpoint(
                primaryUrl = primary,
                fallbacks = fallbacks,
                failedUrl = primary,
                nowMillis = 1_000L,
            )
        assertEquals("https://stream.example/live.m3u8?t=1", chosen?.url)
        assertTrue(chosen!!.hls)
    }

    @Test
    fun selectorReturnsSoleValidFallbackWhenPrimaryIsInvalidHttpOrPlaceholder() {
        val fallback = endpoint("https://stream.example/fallback")
        val invalidPrimaries =
            listOf(
                "http://plain.example/live",
                "https://opml.radiotime.com/Tune.ashx?id=s1",
                "not a url",
                "",
            )
        for (primaryUrl in invalidPrimaries) {
            val chosen =
                chooseNextRadioEndpoint(
                    primaryUrl = primaryUrl,
                    fallbacks = listOf(fallback),
                    failedUrl = primaryUrl,
                    nowMillis = 1_000L,
                )
            assertEquals("https://stream.example/fallback", chosen?.url)
        }
        assertNull(
            chooseNextRadioEndpoint(
                primaryUrl = "http://plain.example/live",
                fallbacks = listOf(fallback),
                failedUrl = "https://stream.example/fallback",
                nowMillis = 1_000L,
            )
        )
    }

    @Test
    fun selectorUsesPrimaryOriginWhenPrimaryIsSelected() {
        val fallback = endpoint("https://stream.example/other")
        val chosen =
            chooseNextRadioEndpoint(
                primaryUrl = primary,
                fallbacks = listOf(fallback),
                failedUrl = "https://stream.example/other",
                nowMillis = 1_000L,
                primaryOrigin = RADIO_ENDPOINT_ORIGIN_TUNEIN,
            )
        assertEquals(primary, chosen?.url)
        assertEquals(RADIO_ENDPOINT_ORIGIN_TUNEIN, chosen?.origin)
    }

    @Test
    fun diagnosticsRingIsBoundedPersistedAndCleared() {
        val prefs = EndpointPrefs()
        val store = RadioDiagnosticsStore(prefs)
        for (index in 0 until RadioDiagnosticsStore.MAX_EVENTS + 5) {
            assertTrue(
                store.append(
                    RadioDiagnosticEvent(
                        timestampMillis = index.toLong(),
                        stationUuid = "u1",
                        stationName = "Station",
                        url = "https://stream.example/live",
                        event = RadioDiagnosticEvent.LOAD_ERROR,
                        detail = "detail-$index",
                        errorCode = "timeout",
                    )
                )
            )
        }
        val events = store.all()
        assertEquals(RadioDiagnosticsStore.MAX_EVENTS, events.size)
        assertEquals(5L, events.first().timestampMillis)
        assertEquals(204L, events.last().timestampMillis)
        assertEquals("timeout", events.last().errorCode)
        assertFalse(store.append(RadioDiagnosticEvent(event = "")))

        val reloaded = RadioDiagnosticsStore(prefs)
        assertEquals(events, reloaded.all())
        reloaded.clear()
        assertTrue(RadioDiagnosticsStore(prefs).all().isEmpty())
    }

    @Test
    fun sharedPlayerReplaceExternalStreamDefaultsToNoOp() {
        val player = MinimalPlayer()
        assertFalse(player.isExternalMode())
        assertFalse(player.replaceExternalStream("https://stream.example/live"))
        assertFalse(
            player.replaceExternalStream(
                uri = "https://stream.example/live.m3u8",
                mimeType = EXTERNAL_HLS_MIME_TYPE,
                isLive = true,
            )
        )
    }

    private fun candidate(url: String, origin: String = RADIO_ENDPOINT_ORIGIN_BROWSER) =
        RadioEndpointCandidate(url, origin)

    private fun endpoint(
        url: String,
        status: RadioHealthStatus = RadioHealthStatus.UNKNOWN,
        checkedAtMillis: Long = 0L,
    ) = RadioEndpoint(
        url = url,
        status = status,
        checkedAtMillis = checkedAtMillis,
    )

    private fun select(primary: String, fallbacks: List<RadioEndpoint>, failed: String): RadioEndpoint? =
        chooseNextRadioEndpoint(
            primaryUrl = primary,
            fallbacks = fallbacks,
            failedUrl = failed,
            nowMillis = 1_000L,
        )
}

private class EndpointPrefs : Preferences {
    val values = mutableMapOf<String, Any?>()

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

private class MinimalPlayer : Player {
    override val currentMediaItem: MediaItem? = null
    override val currentMediaItemIndex = 0
    override val mediaItemCount = 0
    override val currentPosition = 0L
    override val duration = 0L
    override val isPlaying = false
    override val playbackState = Player.STATE_IDLE
    override val playWhenReady = false
    override val playbackParameters = PlaybackParameters()
    override var repeatMode = Player.REPEAT_MODE_OFF
    override var volume = 1f

    override fun prepare() = Unit
    override fun play() = Unit
    override fun pause() = Unit
    override fun stop() = Unit
    override fun seekTo(position: Long) = Unit
    override fun seekToDefaultPosition() = Unit
    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun isCommandAvailable(command: Int) = false
    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) = Unit
    override fun clearMediaItems() = Unit
    override fun removeMediaItems(from: Int, to: Int) = Unit
    override fun addMediaItem(index: Int, item: MediaItem) = Unit
    override fun addListener(listener: Player.Listener) = Unit
    override fun removeListener(listener: Player.Listener) = Unit
    override fun release() = Unit
}
