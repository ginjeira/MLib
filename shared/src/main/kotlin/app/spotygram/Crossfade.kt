package app.spotygram

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Local, per-device overlapping crossfade between automatic tracks. A true crossfade needs two
 * engines; the Android composite owns them. Desktop does not support the feature and leaves the
 * normal track transition untouched.
 */
val ALLOWED_CROSSFADE_SECONDS: List<Int> = listOf(0, 2, 4, 6, 8, 12, 15, 20, 30, 45, 60)

/** Smallest tick used by the composite while applying the overlap envelope. */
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
 * Wall-clock delay before the overlap must start, or a value <= 0 when there is not enough
 * time left. [durationMs] and [positionMs] are media time; [speed] converts the remaining
 * media time to real time. Invalid speeds fall back to `1x`.
 */
fun crossfadeDelayMs(durationMs: Long, positionMs: Long, speed: Float, fadeMs: Long): Long {
    val remaining = (durationMs - positionMs).coerceAtLeast(0L)
    val safeSpeed = if (speed.isFinite() && speed > 0f) speed else 1f
    return (remaining / safeSpeed).toLong() - fadeMs
}

/**
 * Wall-clock delay before the overlap must start. A track already inside the fade window returns
 * 0 so the composite can start a shortened ramp with [trueCrossfadeFadeMs]; a negative result
 * means there is nothing to fade (disabled/unknown duration/already ended).
 */
fun crossfadeStartDelayMs(
    durationMs: Long,
    positionMs: Long,
    speed: Float,
    fadeMs: Long,
): Long {
    if (fadeMs <= 0L || durationMs <= 0L) return -1L
    val safeSpeed = if (speed.isFinite() && speed > 0f) speed else 1f
    val remainingWall = ((durationMs - positionMs).coerceAtLeast(0L) / safeSpeed).toLong()
    if (remainingWall <= 0L) return -1L
    return (remainingWall - fadeMs).coerceAtLeast(0L)
}

/**
 * True when a composite overlap has exceeded its expected duration, which means its ticker
 * stopped before the handoff. The 1 s grace allows for scheduling jank before declaring the
 * ticker stalled. The composite can cancel/reset and fall back to a normal advance.
 */
fun crossfadeMachineOverdue(nowMs: Long, startedAtMs: Long, fadeMs: Long): Boolean =
    fadeMs > 0L && nowMs - startedAtMs > fadeMs + CROSSFADE_STEP_MS * 20

// --- True (overlapping) crossfade ---------------------------------------------------------

/** Lifecycle of one true-crossfade attempt. */
enum class CrossfadePhase {
    IDLE,
    PREROLL,
    CROSSFADING,
    HANDOFF,
    CANCELLED,
}

/** Envelope used by a true overlap. Existing crossfades stay equal-power; Mix is DJ-style. */
enum class CrossfadeCurve {
    EQUAL_POWER,
    MIX,
}

/** Per-engine gains in `0..1`. The idle state plays the outgoing engine only. */
data class CrossfadeGains(val outgoing: Float, val incoming: Float) {
    companion object {
        val IDLE = CrossfadeGains(1f, 0f)
    }
}

data class CrossfadeTick(val phase: CrossfadePhase, val gains: CrossfadeGains) {
    val handoff: Boolean get() = phase == CrossfadePhase.HANDOFF
}

/** Equal-power envelope: `cos/sin` keep the summed power roughly constant. */
fun equalPowerGains(progress: Float): CrossfadeGains {
    val safe = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    return CrossfadeGains(
        cos(safe * PI / 2.0).toFloat().coerceIn(0f, 1f),
        sin(safe * PI / 2.0).toFloat().coerceIn(0f, 1f),
    )
}

/** Plateau gain used by the Mix curve to trim headroom without creating a midpoint dip. */
private const val MIX_PLATEAU_GAIN = 0.85f
private const val MIX_RISE_END = 0.32f
private const val MIX_FALL_START = 0.65f

private fun smoothStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/**
 * DJ-style Mix overlap: incoming rises quickly to a near-full plateau while the outgoing track
 * trims slightly for headroom, both hold the plateau through the middle, then outgoing falls out
 * while incoming eases to full gain. Exact endpoints are `(1, 0)` and `(0, 1)`.
 */
fun mixGains(progress: Float): CrossfadeGains {
    val safe = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val outgoing =
        when {
            safe <= MIX_RISE_END -> 1f - (1f - MIX_PLATEAU_GAIN) * smoothStep(safe / MIX_RISE_END)
            safe <= MIX_FALL_START -> MIX_PLATEAU_GAIN
            else -> MIX_PLATEAU_GAIN * (1f - smoothStep((safe - MIX_FALL_START) / (1f - MIX_FALL_START)))
        }
    val incoming =
        when {
            safe <= MIX_RISE_END -> MIX_PLATEAU_GAIN * smoothStep(safe / MIX_RISE_END)
            safe <= MIX_FALL_START -> MIX_PLATEAU_GAIN
            else -> MIX_PLATEAU_GAIN + (1f - MIX_PLATEAU_GAIN) * smoothStep((safe - MIX_FALL_START) / (1f - MIX_FALL_START))
        }
    return CrossfadeGains(
        outgoing.coerceIn(0f, 1f),
        incoming.coerceIn(0f, 1f),
    )
}

/**
 * Wall-clock duration of the overlap. A short track (or a seek close to its end) can never
 * produce a longer ramp than the time that is actually left, and the ramp never exceeds half
 * of an unknown/zero duration. Speed converts the remaining media time to wall time.
 */
fun trueCrossfadeFadeMs(
    durationMs: Long,
    positionMs: Long,
    configuredFadeMs: Long,
    speed: Float,
): Long {
    if (configuredFadeMs <= 0L) return 0L
    if (durationMs <= 0L) return configuredFadeMs
    val safeSpeed = if (speed.isFinite() && speed > 0f) speed else 1f
    val remainingWall = ((durationMs - positionMs).coerceAtLeast(0L) / safeSpeed).toLong()
    if (remainingWall <= 0L) return 0L
    return configuredFadeMs.coerceAtMost(remainingWall)
}

/**
 * PREROLL trigger. `remainingMediaMs` is media time; [fadeMs] and [marginMs] are wall time, so
 * the comparison converts the remaining media time to wall time using [speed].
 */
fun shouldPreloadNext(
    remainingMediaMs: Long,
    speed: Float,
    fadeMs: Long,
    marginMs: Long,
): Boolean {
    if (fadeMs <= 0L) return false
    val safeSpeed = if (speed.isFinite() && speed > 0f) speed else 1f
    val remainingWall = (remainingMediaMs.coerceAtLeast(0L) / safeSpeed).toLong()
    return remainingWall <= fadeMs + marginMs
}

/**
 * State machine for one overlap. All timing is injected so tests can use a fake clock.
 * A machine instance is reused for consecutive transitions by calling [completeHandoff] or
 * [reset] after the queue has installed the next window.
 */
class TrueCrossfadeMachine {
    var phase: CrossfadePhase = CrossfadePhase.IDLE
        private set
    var fadeMs: Long = 0L
        private set
    var startedAtMs: Long = 0L
        private set
    var curve: CrossfadeCurve = CrossfadeCurve.EQUAL_POWER
        private set

    private var handedOff = false

    /**
     * Starts a fade when a next item exists, the incoming engine is ready, the user did not
     * select repeat-one and the duration is positive. Returns false when no overlap can start;
     * the caller then keeps the normal single-engine transition.
     */
    fun begin(
        nowMs: Long,
        fadeMs: Long,
        repeatMode: Int,
        hasNext: Boolean,
        incomingReady: Boolean,
        curve: CrossfadeCurve = CrossfadeCurve.EQUAL_POWER,
    ): Boolean {
        if (phase == CrossfadePhase.CROSSFADING) return false
        if (!hasNext || !incomingReady || repeatMode == Player.REPEAT_MODE_ONE || fadeMs <= 0L) {
            this.fadeMs = 0L
            this.curve = CrossfadeCurve.EQUAL_POWER
            phase = if (hasNext) CrossfadePhase.PREROLL else CrossfadePhase.IDLE
            handedOff = false
            return false
        }
        this.fadeMs = fadeMs
        this.curve = curve
        startedAtMs = nowMs
        handedOff = false
        phase = CrossfadePhase.CROSSFADING
        return true
    }

    /** Marks that the next item is prepared on the incoming engine. */
    fun markPrerolled() {
        if (phase == CrossfadePhase.IDLE) phase = CrossfadePhase.PREROLL
    }

    /** Advances the envelope. Returns HANDOFF exactly once, on the tick that crosses 100 %. */
    fun tick(nowMs: Long): CrossfadeTick {
        if (phase != CrossfadePhase.CROSSFADING) {
            val gains =
                when (phase) {
                    CrossfadePhase.IDLE,
                    CrossfadePhase.PREROLL,
                    CrossfadePhase.CANCELLED -> CrossfadeGains.IDLE
                    CrossfadePhase.HANDOFF -> CrossfadeGains(0f, 1f)
                    CrossfadePhase.CROSSFADING -> CrossfadeGains.IDLE
                }
            return CrossfadeTick(phase, gains)
        }
        val elapsed = (nowMs - startedAtMs).coerceAtLeast(0L)
        val progress = (elapsed.toFloat() / fadeMs).coerceIn(0f, 1f)
        if (progress >= 1f) {
            handedOff = true
            phase = CrossfadePhase.HANDOFF
            return CrossfadeTick(CrossfadePhase.HANDOFF, CrossfadeGains(0f, 1f))
        }
        val gains =
            when (curve) {
                CrossfadeCurve.EQUAL_POWER -> equalPowerGains(progress)
                CrossfadeCurve.MIX -> mixGains(progress)
            }
        return CrossfadeTick(CrossfadePhase.CROSSFADING, gains)
    }

    /** Aborts an active fade. The caller restores the outgoing engine to full volume. */
    fun cancel() {
        phase =
            when (phase) {
                // A completed ramp has nothing left to restore; collapsing to IDLE lets the
                // caller safely re-arm the normal transition (CF-08).
                CrossfadePhase.HANDOFF -> CrossfadePhase.IDLE
                CrossfadePhase.CROSSFADING,
                CrossfadePhase.PREROLL -> CrossfadePhase.CANCELLED
                else -> phase
            }
        fadeMs = 0L
        curve = CrossfadeCurve.EQUAL_POWER
        handedOff = false
    }

    /** Returns to IDLE after the queue has installed the new window post-handoff. */
    fun completeHandoff() {
        if (phase == CrossfadePhase.HANDOFF) phase = CrossfadePhase.IDLE
        fadeMs = 0L
        curve = CrossfadeCurve.EQUAL_POWER
        handedOff = false
    }

    fun reset() {
        phase = CrossfadePhase.IDLE
        fadeMs = 0L
        curve = CrossfadeCurve.EQUAL_POWER
        startedAtMs = 0L
        handedOff = false
    }
}
