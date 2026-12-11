package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioCustomStationStoreTest {
    @Test
    fun normalizesHttpsUrlAndDerivesHostName() {
        val normalized =
            RadioCustomStationStore.normalizeUrl(" HTTPS://Example.COM:443/live?x=1#frag ")

        assertEquals("https://example.com/live?x=1", normalized)
        assertEquals("example.com", RadioCustomStationStore.nameFromHost(normalized!!))
    }

    @Test
    fun stableIdIgnoresHostCaseDefaultPortAndFragment() {
        val first = RadioCustomStationStore.normalizeUrl("https://EXAMPLE.com:443/live#a")!!
        val second = RadioCustomStationStore.normalizeUrl("https://example.com/live#b")!!

        assertEquals(first, second)
        assertEquals(
            RadioCustomStationStore.idFor(first),
            RadioCustomStationStore.idFor(second),
        )
        assertTrue(RadioCustomStationStore.idFor(first).startsWith("custom:"))
        assertNotEquals(
            RadioCustomStationStore.idFor(first),
            RadioCustomStationStore.idFor("https://example.com/other"),
        )
    }

    @Test
    fun rejectsNonHttpsAndInvalidUrls() {
        assertNull(RadioCustomStationStore.normalizeUrl("http://plain.example/live"))
        assertNull(RadioCustomStationStore.normalizeUrl("ftp://files.example/live"))
        assertNull(RadioCustomStationStore.normalizeUrl("not a url"))
        assertNull(RadioCustomStationStore.build("http://plain.example/live"))
    }

    @Test
    fun buildUsesCustomSourceAndOnlyHttpsLogos() {
        val station =
            RadioCustomStationStore.build(
                "https://radio.example/live",
                name = " My Station ",
                logo = "http://insecure.example/logo.png",
            )!!

        assertEquals("My Station", station.name)
        assertEquals(RADIO_SOURCE_CUSTOM, station.source)
        assertTrue(station.uuid.startsWith("custom:"))
        assertEquals("", station.favicon)

        val withLogo =
            RadioCustomStationStore.build(
                "https://radio.example/live",
                name = "",
                logo = "https://cdn.example/logo.png",
            )!!
        assertEquals("https://cdn.example/logo.png", withLogo.favicon)
    }

    @Test
    fun addUpdateRemoveArePersisted() {
        val prefs = PreferencesStub()
        val store = RadioCustomStationStore(prefs)
        val station = RadioCustomStationStore.build("https://one.example/live", "One")!!

        assertTrue(store.add(station))
        assertFalse(store.add(station))
        assertEquals(listOf(station.uuid), store.stations().map { it.uuid })

        val updated = station.copy(name = "Renamed")
        assertTrue(store.update(updated))
        assertEquals("Renamed", store.stations().single().name)

        assertTrue(RadioCustomStationStore(prefs).remove(station.uuid))
        assertTrue(store.stations().isEmpty())
    }
}

private class PreferencesStub : Preferences {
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
