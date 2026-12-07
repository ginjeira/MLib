package app.spotygram

import kotlin.math.ceil
import kotlin.math.roundToInt

/** The mode the user effectively hears for the configured crossfade. */
enum class CrossfadeMode {
    OFF,
    FADE,
    CROSSFADE,
    FALLBACK,
}

/** Compact badge shown on visual surfaces; text carries the meaning, never colour alone. */
enum class CrossfadeBadge {
    NONE,
    XF,
    FADE,
}

/**
 * One immutable snapshot of the crossfade for every UI surface.
 *
 * The engine publishes this at the existing ramp steps. It is deliberately presentation-ready
 * (titles, artwork, gains and ids) so the notification/Auto phase can reuse it without a second
 * state machine or high-frequency IPC.
 */
data class CrossfadeUiState(
    val active: Boolean = false,
    val phase: CrossfadePhase = CrossfadePhase.IDLE,
    val trueCrossfade: Boolean = false,
    /** Overlap progress in `0..1`. */
    val progress: Float = 0f,
    /** Effective overlap duration in milliseconds. */
    val fadeMs: Int = 0,
    val outgoingTitle: String = "",
    val outgoingSubtitle: String = "",
    val outgoingArt: String = "",
    val incomingTitle: String = "",
    val incomingSubtitle: String = "",
    val incomingArt: String = "",
    /** Outgoing engine gain in `0..1`. */
    val outgoingGain: Float = 1f,
    /** Incoming engine gain in `0..1`. */
    val incomingGain: Float = 0f,
    /** True when the simple fade is used instead of a true overlap. */
    val fallback: Boolean = false,
    val outgoingId: String = "",
    val incomingId: String = "",
    /** Engine clock at the start of the fade; lets the UI animate without service ticks. */
    val startedAtMs: Long = 0L,
) {
    val safeProgress: Float
        get() = clampCrossfadeProgress(progress)

    val safeOutgoingGain: Float
        get() = clampCrossfadeGain(outgoingGain)

    val safeIncomingGain: Float
        get() = clampCrossfadeGain(incomingGain)

    /** A transition surface (including the preparing pre-roll) is currently relevant. */
    val visible: Boolean
        get() = active && phase != CrossfadePhase.IDLE && phase != CrossfadePhase.CANCELLED

    companion object {
        val IDLE = CrossfadeUiState()
    }
}

fun clampCrossfadeProgress(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

fun clampCrossfadeGain(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

/**
 * Linear gains for the single-engine fade. The outgoing track fades `1 -> 0` before the
 * transition and the incoming track fades `0 -> 1` afterwards, so the pair never overlaps.
 */
fun simpleFadeGains(progress: Float, incoming: Boolean): CrossfadeGains {
    val value = clampCrossfadeProgress(progress)
    return if (incoming) CrossfadeGains(0f, value)
    else CrossfadeGains(1f - value, 0f)
}

/**
 * Selects what the user will actually hear. A true-crossfade request without a dual-engine
 * player is a fallback, not a crossfade; a disabled duration always wins.
 */
fun effectiveCrossfadeMode(
    seconds: Int,
    trueCrossfade: Boolean,
    supportsTrueCrossfade: Boolean,
): CrossfadeMode =
    when {
        allowedCrossfadeSeconds(seconds) <= 0 -> CrossfadeMode.OFF
        !trueCrossfade -> CrossfadeMode.FADE
        supportsTrueCrossfade -> CrossfadeMode.CROSSFADE
        else -> CrossfadeMode.FALLBACK
    }

fun CrossfadeUiState.displayMode(): CrossfadeMode =
    when {
        !active -> CrossfadeMode.OFF
        fallback -> if (trueCrossfade) CrossfadeMode.FALLBACK else CrossfadeMode.FADE
        trueCrossfade -> CrossfadeMode.CROSSFADE
        else -> CrossfadeMode.FADE
    }

fun CrossfadeUiState.badge(): CrossfadeBadge = displayMode().badge()

fun CrossfadeMode.badge(): CrossfadeBadge =
    when (this) {
        CrossfadeMode.OFF -> CrossfadeBadge.NONE
        CrossfadeMode.FADE,
        CrossfadeMode.FALLBACK -> CrossfadeBadge.FADE
        CrossfadeMode.CROSSFADE -> CrossfadeBadge.XF
    }

fun crossfadeModeLabel(mode: CrossfadeMode): Int =
    when (mode) {
        CrossfadeMode.OFF -> R.string.crossfade_off
        CrossfadeMode.FADE -> R.string.crossfade_mode_fade
        CrossfadeMode.CROSSFADE -> R.string.crossfade_mode_crossfade
        CrossfadeMode.FALLBACK -> R.string.crossfade_mode_fallback
    }

fun crossfadeBadgeLabel(badge: CrossfadeBadge): Int =
    when (badge) {
        CrossfadeBadge.NONE -> R.string.crossfade_off
        CrossfadeBadge.XF -> R.string.crossfade_badge_xf
        CrossfadeBadge.FADE -> R.string.crossfade_badge_fade
    }

/**
 * Progress derived from the published start clock, or the last published value when a clock is
 * not available (the simple fade path publishes each step directly).
 */
fun crossfadeProgressAt(state: CrossfadeUiState, nowMs: Long): Float {
    if (state.fadeMs <= 0) return state.safeProgress
    if (state.startedAtMs <= 0L || nowMs < state.startedAtMs) return state.safeProgress
    return clampCrossfadeProgress((nowMs - state.startedAtMs).toFloat() / state.fadeMs)
}

fun crossfadeRemainingMs(state: CrossfadeUiState, nowMs: Long = 0L): Long {
    if (state.fadeMs <= 0) return 0L
    if (state.phase == CrossfadePhase.HANDOFF) return 0L
    val remaining =
        if (state.startedAtMs > 0L && nowMs >= state.startedAtMs)
            state.fadeMs - (nowMs - state.startedAtMs)
        else (state.fadeMs * (1f - state.safeProgress)).roundToInt().toLong()
    return remaining.coerceIn(0L, state.fadeMs.toLong())
}

fun crossfadeCountdownSeconds(state: CrossfadeUiState, nowMs: Long = 0L): Int =
    ceil(crossfadeRemainingMs(state, nowMs) / 1000.0).toInt().coerceAtLeast(0)

fun crossfadePercent(state: CrossfadeUiState): Int =
    (state.safeProgress * 100f).roundToInt().coerceIn(0, 100)
