package app.spotygram

import kotlin.math.ceil
import kotlin.math.roundToInt

/** The mode the user effectively hears for the configured crossfade. */
enum class CrossfadeMode {
    OFF,
    CROSSFADE,
}

/** Compact badge shown on visual surfaces; text carries the meaning, never colour alone. */
enum class CrossfadeBadge {
    NONE,
    XF,
}

/**
 * One immutable snapshot of the crossfade for every UI surface.
 *
 * The composite publishes this while an overlap is active. It is deliberately
 * presentation-ready (titles, artwork, gains and ids) so the notification/Auto metadata can
 * reuse it without a second state machine or high-frequency IPC.
 */
data class CrossfadeUiState(
    val active: Boolean = false,
    val phase: CrossfadePhase = CrossfadePhase.IDLE,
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
 * Selects what the user will actually hear. Crossfade is true overlap or nothing, so a
 * platform without the dual-engine player keeps the normal transition.
 */
fun effectiveCrossfadeMode(
    seconds: Int,
    supportsTrueCrossfade: Boolean,
): CrossfadeMode =
    when {
        allowedCrossfadeSeconds(seconds) <= 0 -> CrossfadeMode.OFF
        supportsTrueCrossfade -> CrossfadeMode.CROSSFADE
        else -> CrossfadeMode.OFF
    }

fun CrossfadeUiState.displayMode(): CrossfadeMode =
    if (visible) CrossfadeMode.CROSSFADE else CrossfadeMode.OFF

fun CrossfadeUiState.badge(): CrossfadeBadge = displayMode().badge()

fun CrossfadeMode.badge(): CrossfadeBadge =
    when (this) {
        CrossfadeMode.OFF -> CrossfadeBadge.NONE
        CrossfadeMode.CROSSFADE -> CrossfadeBadge.XF
    }

fun crossfadeModeLabel(mode: CrossfadeMode): Int =
    when (mode) {
        CrossfadeMode.OFF -> R.string.crossfade_off
        CrossfadeMode.CROSSFADE -> R.string.crossfade_mode_crossfade
    }

fun crossfadeBadgeLabel(badge: CrossfadeBadge): Int =
    when (badge) {
        CrossfadeBadge.NONE -> R.string.crossfade_off
        CrossfadeBadge.XF -> R.string.crossfade_badge_xf
    }

/**
 * Duration shown by the compact surface: the live overlap when one is running, otherwise the
 * configured value. Used by the full-player chip and its tests.
 */
fun crossfadeDisplaySeconds(state: CrossfadeUiState, configuredSeconds: Int): Int =
    if (state.fadeMs > 0) (state.fadeMs + 500) / 1000 else allowedCrossfadeSeconds(configuredSeconds)

/**
 * Progress derived from the published start clock, or the last published value when a clock is
 * not available.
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
