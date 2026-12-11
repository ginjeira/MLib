package app.spotygram

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioLocaleDefaultsTest {
    @Test
    fun derivesCountryAndLanguageFromLocale() {
        val portuguese = RadioLocaleDefaults.from(Locale.forLanguageTag("pt-PT"))
        assertEquals("PT", portuguese.countryCode)
        assertEquals("portuguese", portuguese.language)

        val english = RadioLocaleDefaults.from(Locale.forLanguageTag("en-US"))
        assertEquals("US", english.countryCode)
        assertEquals("english", english.language)

        val spanish = RadioLocaleDefaults.from(Locale.forLanguageTag("es-ES"))
        assertEquals("ES", spanish.countryCode)
        assertEquals("spanish", spanish.language)
    }

    @Test
    fun missingRegionLeavesCountryEmpty() {
        val defaults = RadioLocaleDefaults.from(Locale.forLanguageTag("pt"))
        assertEquals("", defaults.countryCode)
        assertEquals("portuguese", defaults.language)
    }

    @Test
    fun valuesAreNotHardcodedToPortugal() {
        val defaults = RadioLocaleDefaults.from(Locale.forLanguageTag("fr-CA"))
        assertEquals("CA", defaults.countryCode)
        assertEquals("french", defaults.language)
    }

    @Test
    fun filterStoreDefaultsToLocaleThenPersistsOverridesAndClears() {
        val prefs = TestPreferences()
        val store = RadioFilterStore(prefs)
        val locale = Locale.forLanguageTag("de-AT")

        val initial = store.initialFilters(locale)
        assertEquals("AT", initial.countryCode)
        assertEquals("german", initial.language)

        store.save(RadioFilters(countryCode = "CH", language = "italian", tag = "jazz"))
        val saved = store.initialFilters(locale)
        assertEquals("CH", saved.countryCode)
        assertEquals("italian", saved.language)
        assertEquals("jazz", saved.tag)

        store.save(RadioFilters())
        val cleared = store.initialFilters(locale)
        assertEquals("", cleared.countryCode)
        assertEquals("", cleared.language)
        assertTrue(prefs.contains(RadioFilterStore.KEY_COUNTRY))
        assertTrue(prefs.contains(RadioFilterStore.KEY_LANGUAGE))
    }
}

private class TestPreferences : Preferences {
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
