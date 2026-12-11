package app.spotygram

import java.util.Locale

/**
 * Locale-derived Discover/Top defaults. The region is the ISO 3166-1 alpha-2 country code and
 * the language is the English display name used by the Radio Browser language filter (both
 * lower-cased for the API). Nothing here is country-specific: an empty region/language simply
 * yields no default filter.
 */
data class RadioLocaleDefaults(
    val countryCode: String = "",
    val language: String = "",
) {
    val isEmpty: Boolean
        get() = countryCode.isBlank() && language.isBlank()

    fun toFilters(): RadioFilters =
        RadioFilters(countryCode = countryCode, language = language)

    companion object {
        fun from(locale: Locale = Locale.getDefault()): RadioLocaleDefaults {
            val country = locale.country.trim().uppercase(Locale.ROOT)
            val rawLanguage = locale.getDisplayLanguage(Locale.ENGLISH).trim()
            val language =
                rawLanguage.lowercase(Locale.ROOT).takeIf {
                    it.isNotEmpty() && it != "und" && it != locale.language.lowercase(Locale.ROOT)
                }.orEmpty()
            return RadioLocaleDefaults(countryCode = country, language = language)
        }
    }
}

/**
 * Persists the user's filters and country/language overrides. The first run uses
 * [RadioLocaleDefaults]; once a key exists (including an explicitly cleared empty value) the
 * stored value wins so clearing a filter is not undone on restart.
 */
class RadioFilterStore(private val prefs: Preferences) {
    fun initialFilters(locale: Locale = Locale.getDefault()): RadioFilters {
        val defaults = RadioLocaleDefaults.from(locale)
        val country =
            if (prefs.contains(KEY_COUNTRY)) prefs.getString(KEY_COUNTRY, null).orEmpty()
            else defaults.countryCode
        val language =
            if (prefs.contains(KEY_LANGUAGE)) prefs.getString(KEY_LANGUAGE, null).orEmpty()
            else defaults.language
        return RadioFilters(
            countryCode = country,
            tag = prefs.getString(KEY_TAG, null).orEmpty(),
            language = language,
            codec = prefs.getString(KEY_CODEC, null).orEmpty(),
            bitrateMin = prefs.getInt(KEY_BITRATE, 0).coerceAtLeast(0),
        )
    }

    fun save(filters: RadioFilters) {
        prefs.edit()
            .putString(KEY_COUNTRY, filters.countryCode.trim())
            .putString(KEY_LANGUAGE, filters.language.trim())
            .putString(KEY_TAG, filters.tag.trim())
            .putString(KEY_CODEC, filters.codec.trim())
            .putInt(KEY_BITRATE, filters.bitrateMin.coerceAtLeast(0))
            .apply()
    }

    companion object {
        const val KEY_COUNTRY = "radio_filter_country"
        const val KEY_LANGUAGE = "radio_filter_language"
        const val KEY_TAG = "radio_filter_tag"
        const val KEY_CODEC = "radio_filter_codec"
        const val KEY_BITRATE = "radio_filter_bitrate"
    }
}
