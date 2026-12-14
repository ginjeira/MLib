package app.spotygram

/**
 * Forward buffer kept for live radio streams so a short loss of mobile network does not stop
 * playback. The value is local to the device and only affects the Android load control; music
 * and podcast buffering keeps its existing defaults.
 */
const val DEFAULT_RADIO_BUFFER_SECONDS = 30

/** Durations offered by the Radio buffer setting, in seconds. */
val RADIO_BUFFER_SECONDS: List<Int> = listOf(15, 30, 45, 60, 90, 120)

/**
 * Normalizes a persisted or user-supplied radio buffer duration to the allowed set. Every value
 * maps to the nearest enabled duration, with ties resolving to the shorter one.
 */
fun allowedRadioBufferSeconds(value: Int): Int =
    RADIO_BUFFER_SECONDS.minWithOrNull(
        compareBy<Int> { kotlin.math.abs(it.toLong() - value.toLong()) }.thenBy { it }
    ) ?: DEFAULT_RADIO_BUFFER_SECONDS

/**
 * Minimum retry count returned to Media3 while radio is selected. Radio never gives up while a
 * station is active, so the loader keeps retrying network and HTTP failures indefinitely.
 */
const val RADIO_MINIMUM_RETRY_COUNT: Int = Int.MAX_VALUE

/**
 * Finite capped delay before the next radio reconnect attempt: 1s, 2s, 4s, then 5s. `errorCount`
 * is the number of errors seen so far (1-based); values below 1 are treated as the first attempt.
 * Always returns a positive finite duration and never `C.TIME_UNSET`.
 */
fun radioLoadRetryDelayMs(errorCount: Int): Long {
    val attempt = errorCount.coerceAtLeast(1)
    return if (attempt >= 4) {
        5_000L
    } else {
        (1_000L shl (attempt - 1)).coerceAtMost(5_000L)
    }
}

/**
 * Finite capped delay for a service-level radio reconnect fallback: 1s, 2s, 4s, 8s, then 15s.
 * `attempt` is 1-based; values below 1 are treated as the first attempt and huge values are
 * clamped by the cap. Always returns a positive finite duration.
 */
fun radioReconnectDelayMs(attempt: Int): Long {
    val normalized = attempt.coerceAtLeast(1)
    return if (normalized >= 5) {
        15_000L
    } else {
        (1_000L shl (normalized - 1)).coerceAtMost(15_000L)
    }
}
