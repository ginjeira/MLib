package app.spotygram

import java.util.Locale

/** A bounded Radio Browser metadata row used by the filter pickers. */
data class RadioFilterOption(
    val name: String,
    val code: String = "",
    val stationCount: Int = 0,
)

/** Countries, tags and languages returned by the Radio Browser list endpoints. */
data class RadioFilterOptions(
    val countries: List<RadioFilterOption> = emptyList(),
    val tags: List<RadioFilterOption> = emptyList(),
    val languages: List<RadioFilterOption> = emptyList(),
) {
    val isEmpty: Boolean
        get() = countries.isEmpty() && tags.isEmpty() && languages.isEmpty()
}

/**
 * Immutable Radio Browser search/top filters. Values are trimmed before they reach the API
 * and [cacheKey] is stable across case-only edits so top results can be cached per filter.
 */
data class RadioFilters(
    val countryCode: String = "",
    val tag: String = "",
    val language: String = "",
    val codec: String = "",
    val bitrateMin: Int = 0,
) {
    val isEmpty: Boolean
        get() =
            countryCode.isBlank() &&
                tag.isBlank() &&
                language.isBlank() &&
                codec.isBlank() &&
                bitrateMin <= 0

    val activeCount: Int
        get() =
            listOf(countryCode, tag, language, codec).count { it.isNotBlank() } +
                if (bitrateMin > 0) 1 else 0

    val cacheKey: String
        get() =
            listOf(
                escape(countryCode.trim().uppercase(Locale.ROOT)),
                escape(tag.trim().lowercase(Locale.ROOT)),
                escape(language.trim().lowercase(Locale.ROOT)),
                escape(codec.trim().uppercase(Locale.ROOT)),
                bitrateMin.coerceAtLeast(0).toString(),
            ).joinToString("|")

    companion object {
        const val MAX_OPTION_CAP = 500
        const val OPTIONS_TTL_MILLIS = 10 * 60 * 1000L

        /** Common Radio Browser codec values; the API has no codec list endpoint. */
        val CODECS: List<String> = listOf("MP3", "AAC", "AAC+", "OGG", "HLS")
        val BITRATES: List<Int> = listOf(64, 96, 128, 192, 256, 320)

        private fun escape(value: String): String =
            value.replace("%", "%25").replace("|", "%7C")
    }
}

internal fun radioSearchActive(query: String, filters: RadioFilters): Boolean =
    query.isNotBlank() || !filters.isEmpty
