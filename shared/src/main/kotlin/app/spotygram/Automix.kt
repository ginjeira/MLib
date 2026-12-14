package app.spotygram

import kotlin.math.abs

/**
 * Local, per-device Automix preferences. These settings are intentionally not part of
 * [LibrarySync.settings] or CloudSync/export: each device tunes beat matching on its own.
 */
const val AUTOMIX_ENABLED_PREF_KEY = "automix_enabled"
const val AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY = "automix_max_tempo_percent"
const val DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT = 6
val ALLOWED_AUTOMIX_TEMPO_PERCENTS: List<Int> = listOf(4, 6, 8)

/**
 * Normalizes a persisted or user-supplied tempo tolerance to [ALLOWED_AUTOMIX_TEMPO_PERCENTS],
 * choosing the nearest allowed value with ties resolving to the smaller percentage.
 */
fun allowedAutomixMaxTempoPercent(value: Int): Int =
    ALLOWED_AUTOMIX_TEMPO_PERCENTS.minWithOrNull(
        compareBy<Int> { abs(it - value) }.thenBy { it }
    ) ?: DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT
