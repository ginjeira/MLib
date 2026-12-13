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
 * Retry budget for a radio stream, scaled to the configured forward buffer. A longer buffer
 * should survive a longer outage, so minimum retry counts grow from 12 to 36 attempts.
 */
fun radioRetryCount(bufferSeconds: Int): Int =
    (allowedRadioBufferSeconds(bufferSeconds) / 5 + 12).coerceIn(12, 36)

/**
 * True for HTTP statuses that will not succeed on retry: any 4xx except timeout (408),
 * too-early (425) and rate-limit (429) responses.
 */
fun isPermanentRadioHttpStatus(code: Int): Boolean =
    code in 400..499 && code != 408 && code != 425 && code != 429
