package app.spotygram

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

/**
 * Deterministic, pure beat-matched transition plan between two analyzed tracks.
 *
 * [fadeDurationMs] is expressed in media time of the outgoing track (a whole number of
 * beats), [incomingTempoRatio] is the playback-speed multiplier applied only to the incoming
 * engine during the overlap (pitch remains 1.0), and the start positions are rounded to the
 * millisecond grid anchored on each analysis' phase fields.
 */
data class MixTransitionPlan(
    val outgoingStartMs: Long,
    val incomingStartMs: Long,
    val fadeDurationMs: Long,
    val beats: Int,
    val incomingTempoRatio: Double,
    val confidence: Float,
    val phraseAligned: Boolean,
    val outgoingBpm: Double = 0.0,
    val incomingBpm: Double = 0.0,
)

private val MIX_TRANSITION_BEATS = intArrayOf(8, 16, 32)
private const val MIX_TRANSITION_DEFAULT_PHRASE_BEATS = 16
private const val MIX_TRANSITION_MAX_SPEED = 16f
private const val MIX_TRANSITION_BOUNDARY_EPSILON = 1e-9

/**
 * Default tolerance for a true-mix start that is late relative to the planned outgoing
 * position. The scheduler targets the beat tightly; anything later than this is treated as a
 * missed beat and falls back instead of starting a visibly misaligned overlap.
 */
const val MIX_TRANSITION_START_TOLERANCE_MS = 12L

/**
 * Shared tolerance for true-mix position and tail checks. Normal main-thread jitter can move
 * the outgoing position and shrink the remaining tail by the same amount, so both the begin
 * position checks and the tail checks use one safe bound instead of diverging 40/90 ms limits.
 */
const val MIX_TRANSITION_POSITION_TOLERANCE_MS = 90L

/** True when [errorMs] is within the unified true-mix position tolerance. */
fun mixTransitionPositionWithinTolerance(
    errorMs: Long,
    toleranceMs: Long = MIX_TRANSITION_POSITION_TOLERANCE_MS,
): Boolean = abs(errorMs) <= toleranceMs

/**
 * True when [remainingMs] of media still covers [fadeMs] within the shared true-mix tail
 * tolerance.
 */
fun mixTransitionTailFits(
    remainingMs: Long,
    fadeMs: Long,
    toleranceMs: Long = MIX_TRANSITION_POSITION_TOLERANCE_MS,
): Boolean = remainingMs > 0L && remainingMs + toleranceMs >= fadeMs

/**
 * Plans a beat-matched overlap or returns null when the pair cannot be mixed safely.
 *
 * The tempo ratio is `outgoing.bpm / incoming.bpm` and must stay within [maxTempoPercent].
 * Both analyses must carry the same supported version and satisfy the same validity rules as
 * the analyzer, with confidence at least `max(minConfidence, MIX_ANALYSIS_MIN_CONFIDENCE)`.
 * The fade length snaps to the nearest of 8/16/32 outgoing beats (16 wins ties), the outgoing
 * start snaps to the latest phrase boundary that still fits the fade inside
 * [outgoingDurationMs] (falling back to a bar/downbeat boundary), and the incoming start
 * snaps to the earliest phrase boundary at/after `firstAudibleMs` (falling back to a downbeat)
 * that still leaves enough incoming media for `ceil(fadeDurationMs * incomingTempoRatio)`.
 */
fun planMixTransition(
    outgoing: TrackMixAnalysis?,
    incoming: TrackMixAnalysis?,
    outgoingDurationMs: Long,
    configuredFadeMs: Long,
    userSpeed: Float = 1f,
    maxTempoPercent: Int = 6,
    minConfidence: Float = 0.35f,
): MixTransitionPlan? {
    if (outgoing == null || incoming == null) return null
    if (outgoing.analysisVersion != incoming.analysisVersion ||
        outgoing.analysisVersion != MIX_ANALYSIS_VERSION
    ) {
        return null
    }
    if (!isValidMixAnalysis(outgoing) || !isValidMixAnalysis(incoming)) return null
    if (outgoingDurationMs <= 0L) return null
    if (configuredFadeMs <= 0L) return null
    if (!isValidMixSpeed(userSpeed)) return null
    if (maxTempoPercent < 0) return null
    if (!minConfidence.isFinite()) return null
    val requiredConfidence = maxOf(minConfidence, MIX_ANALYSIS_MIN_CONFIDENCE)
    if (outgoing.confidence < requiredConfidence || incoming.confidence < requiredConfidence) {
        return null
    }

    val ratio = outgoing.bpm / incoming.bpm
    if (!ratio.isFinite() || ratio <= 0.0) return null
    val deviationPercent = abs(ratio - 1.0) * 100.0
    if (!deviationPercent.isFinite() ||
        deviationPercent > maxTempoPercent.toDouble() + 1e-6
    ) {
        return null
    }

    val outgoingPeriod = outgoing.beatPeriodMs
    val beats = chooseBeats(outgoingPeriod, configuredFadeMs)
    val fadeRounded = round(outgoingPeriod * beats)
    if (!fadeRounded.isFinite() || fadeRounded <= 0.0) return null
    val fadeDurationMs = fadeRounded.toLong()
    if (fadeDurationMs <= 0L) return null

    val maxOutgoingStart = outgoingDurationMs - fadeDurationMs
    if (maxOutgoingStart < 0L) return null
    val phraseBeats = sanitizePhraseBeats(outgoing.phraseBeats)
    val outgoingAnchor = outgoing.firstDownbeatMs.toDouble()
    val outgoingPhrasePeriod = outgoingPeriod * phraseBeats
    val outgoingBarPeriod = outgoingPeriod * MIX_ANALYSIS_BEATS_PER_BAR

    var outgoingPhraseStart =
        latestBoundaryAtOrBefore(outgoingAnchor, outgoingPhrasePeriod, maxOutgoingStart)
    if (outgoingPhraseStart != null && outgoingPhraseStart == outgoing.firstDownbeatMs) {
        // A boundary that only lands on the very first downbeat is not a useful phrase boundary
        // near the end of a short track; prefer the latest bar boundary when one lies later.
        val laterBar =
            latestBoundaryAtOrBefore(outgoingAnchor, outgoingBarPeriod, maxOutgoingStart)
        if (laterBar != null && laterBar > outgoingPhraseStart) outgoingPhraseStart = null
    }
    val outgoingPhraseAligned = outgoingPhraseStart != null
    val outgoingStartMs =
        outgoingPhraseStart
            ?: latestBoundaryAtOrBefore(outgoingAnchor, outgoingBarPeriod, maxOutgoingStart)
            ?: return null
    if (outgoingStartMs < 0L || outgoingStartMs > maxOutgoingStart) return null

    val incomingFadeMs = mixTransitionIncomingFadeMs(fadeDurationMs, ratio)
    if (incomingFadeMs <= 0L) return null
    val maxIncomingStart = incoming.durationMs - incomingFadeMs
    if (maxIncomingStart < 0L) return null
    if (incoming.firstAudibleMs < 0L) return null
    val minimumIncomingStart = maxOf(incoming.firstAudibleMs, 0L)
    val incomingAnchor = incoming.firstDownbeatMs.toDouble()
    val incomingPhrasePeriod = incoming.beatPeriodMs * phraseBeats
    val incomingBarPeriod = incoming.beatPeriodMs * MIX_ANALYSIS_BEATS_PER_BAR

    val incomingPhraseStart =
        firstBoundaryAtOrAfter(
            incomingAnchor,
            incomingPhrasePeriod,
            minimumIncomingStart,
            maxIncomingStart,
        )
    val incomingPhraseAligned = incomingPhraseStart != null
    val incomingStartMs =
        incomingPhraseStart
            ?: firstBoundaryAtOrAfter(
                incomingAnchor,
                incomingBarPeriod,
                minimumIncomingStart,
                maxIncomingStart,
            )
            ?: return null
    if (incomingStartMs < minimumIncomingStart || incomingStartMs > maxIncomingStart) return null

    val confidence = minOf(outgoing.confidence, incoming.confidence)
    if (!confidence.isFinite() || confidence < requiredConfidence) return null

    return MixTransitionPlan(
        outgoingStartMs = outgoingStartMs,
        incomingStartMs = incomingStartMs,
        fadeDurationMs = fadeDurationMs,
        beats = beats,
        incomingTempoRatio = ratio,
        confidence = confidence,
        phraseAligned = outgoingPhraseAligned && incomingPhraseAligned,
        outgoingBpm = outgoing.bpm,
        incomingBpm = incoming.bpm,
    )
}

/**
 * Incoming-track media consumed during the overlap: the incoming engine runs at
 * `userSpeed * incomingTempoRatio`, so the planned outgoing fade media maps to
 * `ceil(fadeDurationMs * incomingTempoRatio)` incoming media.
 */
fun mixTransitionIncomingFadeMs(
    fadeDurationMs: Long,
    incomingTempoRatio: Double,
): Long {
    if (fadeDurationMs <= 0L) return 0L
    if (!incomingTempoRatio.isFinite() || incomingTempoRatio <= 0.0) return 0L
    val value = ceil(fadeDurationMs.toDouble() * incomingTempoRatio)
    if (!value.isFinite() || value <= 0.0 || value >= Long.MAX_VALUE.toDouble()) return 0L
    return value.toLong()
}

/**
 * Wall-clock duration of a true-mix overlap. The plan fade is expressed in outgoing media
 * time, so it is divided by the outgoing playback speed and capped to the remaining wall time
 * with [trueCrossfadeFadeMs].
 */
fun mixTransitionWallFadeMs(
    fadeDurationMs: Long,
    outgoingSpeed: Float,
    outgoingDurationMs: Long,
    currentPositionMs: Long,
): Long {
    if (fadeDurationMs <= 0L) return 0L
    if (currentPositionMs < 0L) return 0L
    val safeSpeed = if (outgoingSpeed.isFinite() && outgoingSpeed > 0f) outgoingSpeed else 1f
    val wallFadeMs =
        (fadeDurationMs.toDouble() / safeSpeed.toDouble()).toLong().coerceAtLeast(1L)
    return trueCrossfadeFadeMs(
        outgoingDurationMs,
        currentPositionMs,
        wallFadeMs,
        safeSpeed,
    )
}

/**
 * Wall-clock delay before the outgoing track reaches the planned mix start.
 *
 * [currentPositionMs] and [plan.outgoingStartMs] are media time; [userSpeed] converts the
 * remaining media delta to wall time. A position ahead of the planned start by more than
 * [toleranceMs] is considered missed (null). A position within tolerance starts immediately (0).
 */
fun mixTransitionStartDelayMs(
    plan: MixTransitionPlan,
    currentPositionMs: Long,
    userSpeed: Float,
    toleranceMs: Long = MIX_TRANSITION_START_TOLERANCE_MS,
): Long? {
    if (!isUsableMixPlan(plan)) return null
    if (currentPositionMs < 0L) return null
    if (!isValidMixSpeed(userSpeed)) return null
    if (toleranceMs < 0L) return null
    val aheadMs = currentPositionMs - plan.outgoingStartMs
    if (aheadMs > toleranceMs) return null
    if (aheadMs >= 0L) return 0L
    val delayMediaMs = plan.outgoingStartMs - currentPositionMs
    val delayWall = delayMediaMs.toDouble() / userSpeed.toDouble()
    if (!delayWall.isFinite() || delayWall < 0.0) return null
    // Round up so the scheduler never returns a residual fraction early.
    return ceil(delayWall).toLong().coerceAtLeast(0L)
}

private fun isValidMixAnalysis(analysis: TrackMixAnalysis): Boolean {
    val bpm = analysis.bpm
    if (!bpm.isFinite() || bpm < MIX_ANALYSIS_MIN_BPM || bpm > MIX_ANALYSIS_MAX_BPM) return false
    val period = analysis.beatPeriodMs
    if (!period.isFinite() || period <= 0.0) return false
    val expectedPeriod = 60_000.0 / bpm
    if (abs(period - expectedPeriod) > expectedPeriod * 0.05) return false
    if (!analysis.confidence.isFinite() ||
        analysis.confidence < 0f ||
        analysis.confidence > 1f
    ) {
        return false
    }
    if (analysis.durationMs <= 0L) return false
    if (analysis.firstBeatMs < 0L ||
        analysis.firstDownbeatMs < 0L ||
        analysis.firstAudibleMs < 0L
    ) {
        return false
    }
    return true
}

private fun isUsableMixPlan(plan: MixTransitionPlan): Boolean {
    if (plan.outgoingStartMs < 0L || plan.incomingStartMs < 0L) return false
    if (plan.fadeDurationMs <= 0L) return false
    if (plan.beats <= 0) return false
    if (!plan.incomingTempoRatio.isFinite() || plan.incomingTempoRatio <= 0.0) return false
    if (!plan.confidence.isFinite() || plan.confidence < 0f || plan.confidence > 1f) return false
    return true
}

private fun isValidMixSpeed(speed: Float): Boolean =
    speed.isFinite() && speed > 0f && speed <= MIX_TRANSITION_MAX_SPEED

private fun sanitizePhraseBeats(phraseBeats: Int): Int =
    when (phraseBeats) {
        4, 8, 16 -> phraseBeats
        else -> MIX_TRANSITION_DEFAULT_PHRASE_BEATS
    }

private fun chooseBeats(beatPeriodMs: Double, configuredFadeMs: Long): Int {
    val target = configuredFadeMs.toDouble()
    var minimumDifference = Double.POSITIVE_INFINITY
    val tied = ArrayList<Int>(MIX_TRANSITION_BEATS.size)
    for (candidate in MIX_TRANSITION_BEATS) {
        val difference = abs(beatPeriodMs * candidate - target)
        if (difference < minimumDifference - 1e-9) {
            minimumDifference = difference
            tied.clear()
            tied.add(candidate)
        } else if (abs(difference - minimumDifference) <= 1e-9) {
            tied.add(candidate)
        }
    }
    return if (16 in tied) 16 else tied.minOrNull() ?: 16
}

private fun latestBoundaryAtOrBefore(
    anchorMs: Double,
    stepMs: Double,
    maximumMs: Long,
): Long? {
    if (!anchorMs.isFinite() || !stepMs.isFinite() || stepMs <= 0.0) return null
    if (maximumMs < 0L) return null
    var index =
        floor((maximumMs.toDouble() - anchorMs + MIX_TRANSITION_BOUNDARY_EPSILON) / stepMs).toLong()
    var candidate = round(anchorMs + index * stepMs).toLong()
    while (candidate > maximumMs) {
        index--
        candidate = round(anchorMs + index * stepMs).toLong()
    }
    while (candidate < 0L) {
        index++
        candidate = round(anchorMs + index * stepMs).toLong()
        if (candidate > maximumMs) return null
    }
    while (true) {
        val next = round(anchorMs + (index + 1L) * stepMs).toLong()
        if (next > maximumMs) break
        index++
        candidate = next
    }
    if (candidate < 0L || candidate > maximumMs) return null
    return candidate
}

private fun firstBoundaryAtOrAfter(
    anchorMs: Double,
    stepMs: Double,
    minimumMs: Long,
    maximumMs: Long,
): Long? {
    if (!anchorMs.isFinite() || !stepMs.isFinite() || stepMs <= 0.0) return null
    if (minimumMs < 0L || maximumMs < minimumMs) return null
    var index = ceil((minimumMs.toDouble() - anchorMs) / stepMs).toLong()
    var candidate = round(anchorMs + index * stepMs).toLong()
    while (candidate < minimumMs || candidate < 0L) {
        index++
        candidate = round(anchorMs + index * stepMs).toLong()
        if (candidate > maximumMs && candidate >= minimumMs) return null
    }
    while (true) {
        val previous = round(anchorMs + (index - 1L) * stepMs).toLong()
        if (previous < minimumMs || previous < 0L) break
        index--
        candidate = previous
    }
    if (candidate > maximumMs) return null
    return candidate
}
