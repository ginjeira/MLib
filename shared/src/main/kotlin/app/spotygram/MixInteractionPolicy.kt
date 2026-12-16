package app.spotygram

/** Owner decision D-061: upper bound for an explicit manual mix. */
const val MANUAL_MIX_MAX_FADE_SECONDS = 12

/** Owner decision D-062: bounds for the quick mix triggered by "Next". */
const val QUICK_MIX_MIN_FADE_SECONDS = 2
const val QUICK_MIX_MAX_FADE_SECONDS = 4

/** Fallback used by manual mix when the configured crossfade is disabled. */
const val DEFAULT_MANUAL_MIX_FADE_SECONDS = DEFAULT_MIX_CROSSFADE_SECONDS

/**
 * Effective duration of an explicit manual mix in whole seconds. The configured preference is
 * normalized through [allowedCrossfadeSeconds]; `0`/negative falls back to
 * [DEFAULT_MANUAL_MIX_FADE_SECONDS] and every value is capped at [MANUAL_MIX_MAX_FADE_SECONDS].
 */
fun manualMixFadeSeconds(configuredSeconds: Int): Int {
    val normalized = allowedCrossfadeSeconds(configuredSeconds)
    val effective = if (normalized > 0) normalized else DEFAULT_MANUAL_MIX_FADE_SECONDS
    return effective.coerceAtMost(MANUAL_MIX_MAX_FADE_SECONDS)
}

/**
 * Wall-clock manual mix fade, clamped to the remaining track time/speed by
 * [trueCrossfadeFadeMs]. Returns `0` when no overlap is feasible.
 */
fun manualMixFadeMs(
    configuredSeconds: Int,
    durationMs: Long,
    positionMs: Long,
    speed: Float,
): Long =
    trueCrossfadeFadeMs(
        durationMs = durationMs,
        positionMs = positionMs,
        configuredFadeMs = manualMixFadeSeconds(configuredSeconds).toLong() * 1_000L,
        speed = speed,
    )

/**
 * Wall-clock quick mix fade for "Next". A non-positive effective fade means a hard skip (`0`);
 * otherwise the duration is clamped to [QUICK_MIX_MIN_FADE_SECONDS]..[QUICK_MIX_MAX_FADE_SECONDS]
 * and then clamped to the remaining track time/speed by [trueCrossfadeFadeMs].
 */
fun quickMixFadeMs(
    effectiveFadeSeconds: Int,
    durationMs: Long,
    positionMs: Long,
    speed: Float,
): Long {
    if (effectiveFadeSeconds <= 0) return 0L
    val quickSeconds =
        effectiveFadeSeconds.coerceIn(QUICK_MIX_MIN_FADE_SECONDS, QUICK_MIX_MAX_FADE_SECONDS)
    return trueCrossfadeFadeMs(
        durationMs = durationMs,
        positionMs = positionMs,
        configuredFadeMs = quickSeconds.toLong() * 1_000L,
        speed = speed,
    )
}

/** Manual mixes always use the DJ-style curve; normal playback keeps equal-power. */
fun mixCurve(mixQueueActive: Boolean): CrossfadeCurve =
    if (mixQueueActive) CrossfadeCurve.MIX else CrossfadeCurve.EQUAL_POWER

/**
 * Shared inputs for the mix/cue predicate (Wave 2 §5.1). Eligibility is independent from cue
 * readiness: an eligible next track may still be [CueStatus.PREPARING].
 */
data class MixEligibility(
    val isMusic: Boolean = false,
    val isPlaying: Boolean = false,
    val hasNext: Boolean = false,
    val nextPlayable: Boolean = false,
    val repeatOne: Boolean = false,
    val supportsOverlap: Boolean = false,
    val externalMode: Boolean = false,
    val busyEditingOrRestoring: Boolean = false,
)

/** Manual mix/automatic transition eligibility: all conditions must hold. */
fun isMixEligible(eligibility: MixEligibility): Boolean =
    eligibility.isMusic &&
        eligibility.isPlaying &&
        eligibility.hasNext &&
        eligibility.nextPlayable &&
        !eligibility.repeatOne &&
        eligibility.supportsOverlap &&
        !eligibility.externalMode &&
        !eligibility.busyEditingOrRestoring

fun isMixEligible(
    isMusic: Boolean,
    isPlaying: Boolean,
    hasNext: Boolean,
    nextPlayable: Boolean,
    repeatOne: Boolean,
    supportsOverlap: Boolean,
    externalMode: Boolean,
    busyEditingOrRestoring: Boolean,
): Boolean =
    isMixEligible(
        MixEligibility(
            isMusic = isMusic,
            isPlaying = isPlaying,
            hasNext = hasNext,
            nextPlayable = nextPlayable,
            repeatOne = repeatOne,
            supportsOverlap = supportsOverlap,
            externalMode = externalMode,
            busyEditingOrRestoring = busyEditingOrRestoring,
        )
    )

/**
 * Cue eligibility for the next logical track. Paused music is allowed because observing the
 * cue state has no audible effect and starts no playback.
 */
fun isCueEligible(eligibility: MixEligibility): Boolean =
    eligibility.isMusic &&
        eligibility.hasNext &&
        eligibility.nextPlayable &&
        !eligibility.repeatOne &&
        eligibility.supportsOverlap &&
        !eligibility.externalMode &&
        !eligibility.busyEditingOrRestoring

/** Transport outcome for "Next". Active transition hard-finish is handled before this decision. */
enum class NextTransportAction {
    NORMAL_SKIP,
    QUICK_MIX,
}

/** True when an eligible "Next" should use the quick mix instead of a hard skip. */
fun nextQuickMixEnabled(effectiveFadeSeconds: Int, eligible: Boolean): Boolean =
    eligible && effectiveFadeSeconds > 0

/**
 * Decides the "Next" behaviour from eligibility and the effective fade. Callers handle an
 * active transition (cancel + immediate hard skip) before consulting this helper.
 */
fun nextTransportAction(effectiveFadeSeconds: Int, eligible: Boolean): NextTransportAction =
    if (nextQuickMixEnabled(effectiveFadeSeconds, eligible)) {
        NextTransportAction.QUICK_MIX
    } else {
        NextTransportAction.NORMAL_SKIP
    }
