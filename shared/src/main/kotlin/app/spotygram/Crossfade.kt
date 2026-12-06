package app.spotygram

/**
 * Local, per-device fade transition between automatic tracks. A real overlapping crossfade
 * needs two engines or a custom AudioProcessor; this model only describes a fade-out at the
 * end of the current track followed by a fade-in at the start of the next one.
 */
val ALLOWED_CROSSFADE_SECONDS: List<Int> = listOf(0, 2, 4, 6, 8, 12)

/** Smallest ramp step used by the queue when animating the fade volume. */
const val CROSSFADE_STEP_MS = 50L

/**
 * Normalizes a persisted or user-supplied duration to the allowed set. `0` (and any negative
 * value) disables the feature; every positive value maps to the nearest enabled duration,
 * with ties resolving to the shorter one.
 */
fun allowedCrossfadeSeconds(seconds: Int): Int {
    if (seconds <= 0) return 0
    val enabled = ALLOWED_CROSSFADE_SECONDS.filter { it > 0 }
    return enabled.minWithOrNull(
        compareBy<Int> { kotlin.math.abs(it - seconds) }.thenBy { it }
    ) ?: 0
}

/**
 * Linear envelope used by the queue. At `step == 0` the factor is [from]; at
 * `step == steps` it is [to]. Inputs are clamped so an interrupted or misconfigured ramp can
 * never push the volume outside `0..1`.
 */
fun fadeFactor(step: Int, steps: Int, from: Float, to: Float): Float {
    val start = from.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
    val end = to.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
    if (steps <= 0) return end
    val progress = step.coerceIn(0, steps).toFloat() / steps
    return (start + (end - start) * progress).coerceIn(0f, 1f)
}

/**
 * Wall-clock delay before the fade-out must start, or a value <= 0 when there is not enough
 * time left. [durationMs] and [positionMs] are media time; [speed] converts the remaining
 * media time to real time. Invalid speeds fall back to `1x`.
 */
fun fadeOutDelayMs(durationMs: Long, positionMs: Long, speed: Float, fadeMs: Long): Long {
    val remaining = (durationMs - positionMs).coerceAtLeast(0L)
    val safeSpeed = if (speed.isFinite() && speed > 0f) speed else 1f
    return (remaining / safeSpeed).toLong() - fadeMs
}

/**
 * Policy for the whole queue: only automatic item transitions fade. Manual next/previous,
 * seeking, playlist edits and repeat-one restarts restore the full volume instead.
 */
fun shouldFadeTransition(crossfadeSeconds: Int, repeatMode: Int, reason: Int): Boolean =
    crossfadeSeconds > 0 &&
        repeatMode != Player.REPEAT_MODE_ONE &&
        reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
