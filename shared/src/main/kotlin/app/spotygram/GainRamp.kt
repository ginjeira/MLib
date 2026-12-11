package app.spotygram

import kotlin.math.pow

/** Default duration of a normalization gain ramp, in milliseconds. */
const val GAIN_RAMP_MS = 250

/** Interval between intermediate ramp updates, in milliseconds. */
const val GAIN_RAMP_STEP_MS = 20

/**
 * Linearly interpolates a gain in dB between [startDb] and [targetDb].
 *
 * The result never overshoots the endpoints. A non-positive [elapsedMs] returns the start and
 * an elapsed time at or past [durationMs] returns the target. Non-finite endpoints are treated
 * as neutral (`0` dB) so a bad measurement can never drive the engine to an extreme.
 */
fun rampGainDb(
    startDb: Float,
    targetDb: Float,
    elapsedMs: Long,
    durationMs: Long = GAIN_RAMP_MS.toLong(),
): Float {
    val start = if (startDb.isFinite()) startDb else 0f
    val target = if (targetDb.isFinite()) targetDb else 0f
    if (elapsedMs <= 0L) return start
    if (durationMs <= 0L || elapsedMs >= durationMs) return target
    val progress = (elapsedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
    val value = start + (target - start) * progress.toFloat()
    return value.coerceIn(minOf(start, target), maxOf(start, target))
}

/**
 * Converts attenuation in dB to a linear engine-volume multiplier in `0..1`.
 *
 * Positive gain is intentionally ignored: boosts go through the loudness enhancer, so the
 * engine volume stays at unity and the two paths never multiply. Non-finite input is neutral.
 */
fun dbToVolumeFactor(db: Float): Float {
    if (!db.isFinite() || db >= 0f) return 1f
    return 10.0.pow(db.toDouble() / 20.0).toFloat().coerceIn(0f, 1f)
}
