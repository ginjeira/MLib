package app.spotygram

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioStoreTest {
    @Test
    fun stationJsonRoundTripsApiFieldNames() {
        val station = station("uuid-1", name = "Jazz FM").copy(tags = "jazz,smooth", votes = 7)

        val json = station.toJson()

        assertEquals("uuid-1", json.getString("stationuuid"))
        assertEquals("Jazz FM", json.getString("name"))
        assertEquals("https://stream.example/uuid-1", json.getString("url_resolved"))
        assertEquals("jazz,smooth", json.getString("tags"))
        assertEquals(7, json.getInt("votes"))
        assertEquals(station, RadioStation.fromJson(json))
    }

    @Test
    fun stationAdditionalUrlsRoundTripAndFilterInvalidValues() {
        val plain = station("uuid-1")
        assertFalse(plain.toJson().has("fallback_urls"))

        val parsed =
            RadioStation.fromJson(
                JSONObject(
                    """
                    {"stationuuid":"uuid-1","name":"Jazz FM",
                     "url_resolved":"https://stream.example/primary",
                     "fallback_urls":["https://stream.example/extra",
                       "http://plain.example/http",
                       "https://opml.radiotime.com/Tune.ashx?id=s1",
                       "https://stream.example/primary",
                       "HTTPS://STREAM.example:443/extra#dup"],
                     "url":"https://stream.example/raw"}
                    """.trimIndent()
                )
            )!!
        assertEquals(
            listOf(
                "https://stream.example/extra",
                "https://stream.example/raw",
            ),
            parsed.additionalUrls,
        )

        val roundTripped = RadioStation.fromJson(parsed.toJson())!!
        assertEquals(parsed.additionalUrls, roundTripped.additionalUrls)
        assertEquals(parsed, roundTripped)

        val prefs = FakeRadioPreferences()
        val store = RadioStore(prefs)
        assertTrue(store.toggleFavorite(parsed))
        assertEquals(parsed.additionalUrls, RadioStore(prefs).favorites().single().additionalUrls)
    }

    @Test
    fun parserRejectsRowsWithoutCoreFields() {
        assertNull(RadioStation.fromJson(JSONObject("{}")))
        assertNull(
            RadioStation.fromJson(
                JSONObject(
                    """{"stationuuid":"u","name":"","url_resolved":"https://x.example/stream"}"""
                )
            )
        )
        assertNull(
            RadioStation.fromJson(
                JSONObject("""{"stationuuid":"u","name":"N","url_resolved":""}""")
            )
        )
    }

    @Test
    fun storesStartEmptyAndMalformedPayloadsNeverThrow() {
        val prefs = FakeRadioPreferences()
        val store = RadioStore(prefs)
        assertTrue(store.favorites().isEmpty())
        assertTrue(store.recents().isEmpty())

        val payloads =
            listOf(
                "not json",
                "",
                """{"version":2,"stations":[]}""",
                """{"stations":[]}""",
                """{"version":1,"stations":"nope"}""",
                """{"version":1,"stations":[{"stationuuid":""},"bad"]}""",
            )
        for (payload in payloads) {
            prefs.values[RadioStore.FAVORITES_KEY] = payload
            prefs.values[RadioStore.RECENTS_KEY] = payload
            assertTrue(store.favorites().isEmpty())
            assertTrue(store.recents().isEmpty())
        }
    }

    @Test
    fun favoritesDedupePreserveOrderAndToggle() {
        val store = RadioStore(FakeRadioPreferences())

        assertTrue(store.toggleFavorite(station("b")))
        assertTrue(store.toggleFavorite(station("a")))
        assertTrue(store.toggleFavorite(station("c")))
        assertEquals(listOf("b", "a", "c"), store.favorites().map { it.uuid })
        assertTrue(store.isFavorite("a"))

        assertFalse(store.toggleFavorite(station("b")))
        assertEquals(listOf("a", "c"), store.favorites().map { it.uuid })
        assertFalse(store.isFavorite("b"))
        assertFalse(store.isFavorite(""))
    }

    @Test
    fun favoritesCapRejectsNewStationsInsteadOfTruncating() {
        val store = RadioStore(FakeRadioPreferences())
        repeat(RadioStore.FAVORITES_CAP) {
            assertTrue(store.toggleFavorite(station(it.toString())))
        }
        repeat(5) {
            assertFalse(store.toggleFavorite(station((RadioStore.FAVORITES_CAP + it).toString())))
            assertEquals(
                RadioFavoriteResult.LIMIT,
                store.toggleFavoriteResult(station((RadioStore.FAVORITES_CAP + it).toString())),
            )
        }

        val favorites = store.favorites()
        assertEquals(RadioStore.FAVORITES_CAP, favorites.size)
        assertEquals("0", favorites.first().uuid)
        assertEquals((RadioStore.FAVORITES_CAP - 1).toString(), favorites.last().uuid)
        assertFalse(store.isFavorite(RadioStore.FAVORITES_CAP.toString()))

        // Removing an existing favorite is always allowed, even at the cap.
        assertFalse(store.toggleFavorite(station("0")))
        assertEquals(RadioStore.FAVORITES_CAP - 1, store.favorites().size)
        assertTrue(store.toggleFavorite(station("new")))
        assertEquals("new", store.favorites().last().uuid)
    }

    @Test
    fun favoritesReorderMovesOneStationAndPersists() {
        val prefs = FakeRadioPreferences()
        val store = RadioStore(prefs)
        listOf("a", "b", "c", "d").forEach { store.toggleFavorite(station(it)) }

        assertTrue(store.reorderFavorites(0, 2))
        assertEquals(listOf("b", "c", "a", "d"), store.favorites().map { it.uuid })
        assertEquals(listOf("b", "c", "a", "d"), RadioStore(prefs).favorites().map { it.uuid })

        assertTrue(store.reorderFavorites(3, 1))
        assertEquals(listOf("b", "d", "c", "a"), store.favorites().map { it.uuid })
        assertEquals(4, store.favorites().size)
    }

    @Test
    fun favoritesReorderRejectsBoundsAndNoOps() {
        val store = RadioStore(FakeRadioPreferences())
        listOf("a", "b", "c").forEach { store.toggleFavorite(station(it)) }
        val original = store.favorites().map { it.uuid }

        assertFalse(store.reorderFavorites(-1, 0))
        assertFalse(store.reorderFavorites(0, -1))
        assertFalse(store.reorderFavorites(0, 3))
        assertFalse(store.reorderFavorites(3, 0))
        assertFalse(store.reorderFavorites(1, 1))
        assertEquals(original, store.favorites().map { it.uuid })

        val empty = RadioStore(FakeRadioPreferences())
        assertFalse(empty.reorderFavorites(0, 0))
    }

    @Test
    fun reorderAndFavoriteWritesReportCommitFailure() {
        val prefs = FakeRadioPreferences()
        val store = RadioStore(prefs)
        listOf("a", "b", "c").forEach { assertTrue(store.toggleFavorite(station(it))) }
        val original = store.favorites().map { it.uuid }

        prefs.failCommits = true
        assertFalse(store.reorderFavorites(0, 2))
        assertEquals(original, store.favorites().map { it.uuid })
        assertFalse(store.toggleFavorite(station("d")))
        assertEquals(RadioFavoriteResult.FAILED, store.toggleFavoriteResult(station("d")))
        assertFalse(store.isFavorite("d"))

        prefs.failCommits = false
        assertTrue(store.reorderFavorites(0, 2))
        assertEquals(listOf("b", "c", "a"), store.favorites().map { it.uuid })
        assertTrue(store.toggleFavorite(station("d")))
        assertTrue(store.isFavorite("d"))
    }

    @Test
    fun recentsAreMostRecentFirstDedupedAndCapped() {
        val store = RadioStore(FakeRadioPreferences())
        repeat(35) { store.recordRecent(station(it.toString())) }

        val recents = store.recents()
        assertEquals(RadioStore.RECENTS_CAP, recents.size)
        assertEquals("34", recents.first().uuid)
        assertEquals("5", recents.last().uuid)
        assertEquals(recents.size, recents.map { it.uuid }.distinct().size)

        store.recordRecent(station("10", name = "Updated 10"))
        val refreshed = store.recents()
        assertEquals("10", refreshed.first().uuid)
        assertEquals("Updated 10", refreshed.first().name)
        assertEquals(1, refreshed.count { it.uuid == "10" })
        assertEquals(RadioStore.RECENTS_CAP, refreshed.size)
    }

    @Test
    fun refreshReplacesSnapshotsByUuidInBothLists() {        val store = RadioStore(FakeRadioPreferences())
        store.toggleFavorite(station("a"))
        store.toggleFavorite(station("b"))
        store.recordRecent(station("c"))
        store.recordRecent(station("a"))

        val updated = station("a", name = "Renamed", url = "https://new.example/a")
        store.refresh(updated)

        val favorites = store.favorites()
        assertEquals(listOf("a", "b"), favorites.map { it.uuid })
        assertEquals("Renamed", favorites.first().name)
        assertEquals("https://new.example/a", favorites.first().urlResolved)

        val recents = store.recents()
        assertEquals(listOf("a", "c"), recents.map { it.uuid })
        assertEquals("Renamed", recents.first().name)

        store.refresh(station("missing", name = "Ignored"))
        assertEquals(listOf("a", "b"), store.favorites().map { it.uuid })
        assertEquals(listOf("a", "c"), store.recents().map { it.uuid })
    }

    private fun station(uuid: String, name: String = "Station $uuid", url: String? = null) =
        RadioStation(
            uuid = uuid,
            name = name,
            urlResolved = url ?: "https://stream.example/$uuid",
            homepage = "https://example.com/$uuid",
            favicon = "",
            tags = "",
            countryCode = "PT",
            language = "pt",
            codec = "MP3",
            bitrate = 128,
            hls = false,
            lastCheckOk = true,
            sslError = false,
            clickCount = 0,
            votes = 0,
        )
}

private class FakeRadioPreferences : Preferences {
    val values = mutableMapOf<String, Any?>()
    var failCommits = false

    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor {
        val pending = mutableMapOf<String, Any?>()
        val removed = mutableSetOf<String>()
        return object : Preferences.Editor {
            override fun putString(key: String, value: String?) = apply {
                pending[key] = value
                removed.remove(key)
            }
            override fun putBoolean(key: String, value: Boolean) = apply {
                pending[key] = value
                removed.remove(key)
            }
            override fun putInt(key: String, value: Int) = apply {
                pending[key] = value
                removed.remove(key)
            }
            override fun putLong(key: String, value: Long) = apply {
                pending[key] = value
                removed.remove(key)
            }
            override fun putFloat(key: String, value: Float) = apply {
                pending[key] = value
                removed.remove(key)
            }
            override fun remove(key: String) = apply {
                pending.remove(key)
                removed.add(key)
            }
            override fun clear() = apply { values.clear() }
            override fun commit(): Boolean {
                if (failCommits) {
                    pending.clear()
                    removed.clear()
                    return false
                }
                removed.forEach { values.remove(it) }
                values.putAll(pending)
                pending.clear()
                removed.clear()
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }
}
