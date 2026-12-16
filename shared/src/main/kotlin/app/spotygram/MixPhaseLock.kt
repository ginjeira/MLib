package app.spotygram

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Tuning for [MixPhaseLock]. Corrections are dimensionless speed multipliers. */
data class MixPhaseLockConfig(
    val maxCorrection: Double = 0.02,
    val deadbandMs: Double = 8.0,
    val minRemainingFadeMs: Long = 200L,
    val smoothing: Double = 0.5,
    val maxCorrectionStep: Double = 0.01,
)

/** Diagnostic output of one [MixPhaseLock] evaluation. */
data class MixPhaseLockResult(
    val active: Boolean,
    val reason: String,
    val phaseErrorMs: Double,
    val phaseErrorBeats: Double,
    val rawCorrection: Double,
    val correction: Double,
    val baseSpeed: Double,
    val appliedSpeed: Double,
    val remainingFadeMs: Long,
    val plannedIncomingPositionMs: Double,
    val outgoingPositionMs: Long,
    val incomingPositionMs: Long,
)

/** Phase error of actual incoming media relative to the outgoing-anchored plan target. */
data class MixPhaseError(
    val phaseErrorMs: Double,
    val phaseErrorBeats: Double,
    val plannedIncomingPositionMs: Double,
    val incomingBeatPeriodMs: Double,
)

/**
 * Pure phase-error calculation using the prepared plan starts and the actual outgoing position.
 * Positive error means the incoming track is ahead of the beat-matched target (slow it down);
 * negative error means it is behind (speed it up).
 */
fun mixPhaseError(
    plan: MixTransitionPlan,
    outgoingPositionMs: Long,
    incomingPositionMs: Long,
): MixPhaseError? {
    if (!isUsablePhaseLockPlan(plan)) return null
    if (outgoingPositionMs < 0L || incomingPositionMs < 0L) return null
    val outgoingBeatMs = plan.fadeDurationMs.toDouble() / plan.beats.toDouble()
    val incomingBeatMs = outgoingBeatMs * plan.incomingTempoRatio
    if (!outgoingBeatMs.isFinite() || outgoingBeatMs <= 0.0) return null
    if (!incomingBeatMs.isFinite() || incomingBeatMs <= 0.0) return null
    val outgoingElapsed = outgoingPositionMs.toDouble() - plan.outgoingStartMs.toDouble()
    val plannedIncoming =
        plan.incomingStartMs.toDouble() + outgoingElapsed * plan.incomingTempoRatio
    val errorMs = incomingPositionMs.toDouble() - plannedIncoming
    if (!plannedIncoming.isFinite() || !errorMs.isFinite()) return null
    val errorBeats = errorMs / incomingBeatMs
    if (!errorBeats.isFinite()) return null
    return MixPhaseError(
        phaseErrorMs = errorMs,
        phaseErrorBeats = errorBeats,
        plannedIncomingPositionMs = plannedIncoming,
        incomingBeatPeriodMs = incomingBeatMs,
    )
}

/** Planned incoming speed (user speed times tempo ratio) before any phase correction. */
fun mixPhaseBaseSpeed(plan: MixTransitionPlan, userSpeed: Float): Double? {
    if (!isUsablePhaseLockPlan(plan)) return null
    if (!userSpeed.isFinite() || userSpeed <= 0f || userSpeed > 16f) return null
    val speed = userSpeed.toDouble() * plan.incomingTempoRatio
    return if (speed.isFinite() && speed > 0.0) speed else null
}

/** Remaining wall-clock fade time derived from the plan and actual outgoing media position. */
fun mixPhaseLockRemainingFadeMs(
    plan: MixTransitionPlan,
    outgoingPositionMs: Long,
    outgoingSpeed: Float,
): Long {
    if (!isUsablePhaseLockPlan(plan)) return -1L
    if (outgoingPositionMs < 0L) return -1L
    if (!outgoingSpeed.isFinite() || outgoingSpeed <= 0f || outgoingSpeed > 16f) return -1L
    val remainingMedia =
        plan.outgoingStartMs.toDouble() + plan.fadeDurationMs.toDouble() -
            outgoingPositionMs.toDouble()
    if (!remainingMedia.isFinite()) return -1L
    if (remainingMedia <= 0.0) return 0L
    val remainingWall = remainingMedia / outgoingSpeed.toDouble()
    if (!remainingWall.isFinite() || remainingWall <= 0.0) return 0L
    val rounded = ceil(remainingWall)
    if (rounded >= Long.MAX_VALUE.toDouble()) return Long.MAX_VALUE
    return rounded.toLong()
}

/**
 * Bounded, damped phase-lock controller for the incoming true-mix engine.
 *
 * The outgoing engine always remains the timing reference: its actual position maps to a
 * planned incoming media position through the plan ratio. Only the incoming engine speed is
 * adjusted, by `base * (1 + correction)` with pitch preserved, so the audio stays aligned
 * without altering the final playback speed.
 */
class MixPhaseLock(
    private val config: MixPhaseLockConfig = MixPhaseLockConfig(),
) {
    var correction: Double = 0.0
        private set
    var maxObservedCorrection: Double = 0.0
        private set
    var minObservedCorrection: Double = 0.0
        private set
    var initialErrorMs: Double = 0.0
        private set
    var initialErrorBeats: Double = 0.0
        private set
    var lastErrorMs: Double = 0.0
        private set
    var lastErrorBeats: Double = 0.0
        private set

    private var hasInitialError = false
    private var lastOutgoingPositionMs: Long? = null
    private var lastIncomingPositionMs: Long? = null

    /** Seeds the position history at true-mix begin so the first tick can detect advancement. */
    fun seed(outgoingPositionMs: Long, incomingPositionMs: Long) {
        if (outgoingPositionMs < 0L || incomingPositionMs < 0L) return
        lastOutgoingPositionMs = outgoingPositionMs
        lastIncomingPositionMs = incomingPositionMs
    }

    fun reset() {
        correction = 0.0
        maxObservedCorrection = 0.0
        minObservedCorrection = 0.0
        initialErrorMs = 0.0
        initialErrorBeats = 0.0
        lastErrorMs = 0.0
        lastErrorBeats = 0.0
        hasInitialError = false
        lastOutgoingPositionMs = null
        lastIncomingPositionMs = null
    }

    fun update(
        plan: MixTransitionPlan,
        userSpeed: Float,
        outgoingPositionMs: Long,
        incomingPositionMs: Long,
        remainingFadeMs: Long = mixPhaseLockRemainingFadeMs(
            plan,
            outgoingPositionMs,
            userSpeed,
        ),
        ready: Boolean = true,
    ): MixPhaseLockResult {
        val baseSpeed = mixPhaseBaseSpeed(plan, userSpeed)
        if (baseSpeed == null || outgoingPositionMs < 0L || incomingPositionMs < 0L) {
            return invalidResult(
                baseSpeed = baseSpeed ?: 0.0,
                outgoingPositionMs = outgoingPositionMs,
                incomingPositionMs = incomingPositionMs,
                remainingFadeMs = remainingFadeMs,
            )
        }
        if (remainingFadeMs < 0L) {
            return invalidResult(baseSpeed, outgoingPositionMs, incomingPositionMs, remainingFadeMs)
        }
        if (!ready) {
            recordPositions(outgoingPositionMs, incomingPositionMs)
            return result(
                active = false,
                reason = "not_ready",
                error = mixPhaseError(plan, outgoingPositionMs, incomingPositionMs),
                rawCorrection = 0.0,
                correction = correction,
                baseSpeed = baseSpeed,
                remainingFadeMs = remainingFadeMs,
                outgoingPositionMs = outgoingPositionMs,
                incomingPositionMs = incomingPositionMs,
            )
        }
        val error = mixPhaseError(plan, outgoingPositionMs, incomingPositionMs)
        if (error == null || !error.phaseErrorMs.isFinite() || !error.phaseErrorBeats.isFinite()) {
            return invalidResult(baseSpeed, outgoingPositionMs, incomingPositionMs, remainingFadeMs)
        }
        recordError(error.phaseErrorMs, error.phaseErrorBeats)

        val previousOutgoing = lastOutgoingPositionMs
        val previousIncoming = lastIncomingPositionMs
        recordPositions(outgoingPositionMs, incomingPositionMs)
        if (previousOutgoing == null || previousIncoming == null) {
            correction = 0.0
            return result(
                active = false,
                reason = "settling",
                error = error,
                rawCorrection = 0.0,
                correction = 0.0,
                baseSpeed = baseSpeed,
                remainingFadeMs = remainingFadeMs,
                outgoingPositionMs = outgoingPositionMs,
                incomingPositionMs = incomingPositionMs,
            )
        }
        if (outgoingPositionMs < previousOutgoing || incomingPositionMs < previousIncoming) {
            correction = 0.0
            return result(
                active = false,
                reason = "repositioned",
                error = error,
                rawCorrection = 0.0,
                correction = 0.0,
                baseSpeed = baseSpeed,
                remainingFadeMs = remainingFadeMs,
                outgoingPositionMs = outgoingPositionMs,
                incomingPositionMs = incomingPositionMs,
            )
        }
        if (remainingFadeMs < config.minRemainingFadeMs) {
            correction = decayForHandoff(correction, remainingFadeMs)
            return result(
                active = false,
                reason = "remaining_too_short",
                error = error,
                rawCorrection = 0.0,
                correction = correction,
                baseSpeed = baseSpeed,
                remainingFadeMs = remainingFadeMs,
                outgoingPositionMs = outgoingPositionMs,
                incomingPositionMs = incomingPositionMs,
            )
        }
        if (
            outgoingPositionMs == previousOutgoing ||
                incomingPositionMs == previousIncoming
        ) {
            return result(
                active = false,
                reason = "stalled",
                error = error,
                rawCorrection = 0.0,
                correction = correction,
                baseSpeed = baseSpeed,
                remainingFadeMs = remainingFadeMs,
                outgoingPositionMs = outgoingPositionMs,
                incomingPositionMs = incomingPositionMs,
            )
        }
        if (abs(error.phaseErrorMs) <= config.deadbandMs) {
            return result(
                active = false,
                reason = "deadband",
                error = error,
                rawCorrection = 0.0,
                correction = correction,
                baseSpeed = baseSpeed,
                remainingFadeMs = remainingFadeMs,
                outgoingPositionMs = outgoingPositionMs,
                incomingPositionMs = incomingPositionMs,
            )
        }
        val rawCorrection =
            -error.phaseErrorMs / (baseSpeed * remainingFadeMs.toDouble())
        if (!rawCorrection.isFinite()) {
            return invalidResult(baseSpeed, outgoingPositionMs, incomingPositionMs, remainingFadeMs)
        }
        val boundedTarget = rawCorrection.coerceIn(-config.maxCorrection, config.maxCorrection)
        val smoothed = correction + config.smoothing * (boundedTarget - correction)
        val delta = (smoothed - correction).coerceIn(
            -config.maxCorrectionStep,
            config.maxCorrectionStep,
        )
        var next = (correction + delta).coerceIn(-config.maxCorrection, config.maxCorrection)
        if (!next.isFinite()) next = 0.0
        val appliedSpeed = baseSpeed * (1.0 + next)
        if (!appliedSpeed.isFinite() || appliedSpeed <= 0.0) {
            return invalidResult(baseSpeed, outgoingPositionMs, incomingPositionMs, remainingFadeMs)
        }
        correction = next
        maxObservedCorrection = max(maxObservedCorrection, next)
        minObservedCorrection = min(minObservedCorrection, next)
        return result(
            active = true,
            reason = "correcting",
            error = error,
            rawCorrection = rawCorrection,
            correction = next,
            baseSpeed = baseSpeed,
            remainingFadeMs = remainingFadeMs,
            outgoingPositionMs = outgoingPositionMs,
            incomingPositionMs = incomingPositionMs,
        )
    }

    private fun decayForHandoff(current: Double, remainingFadeMs: Long): Double {
        if (!current.isFinite() || current == 0.0 || remainingFadeMs <= 0L) return 0.0
        val minimum = config.minRemainingFadeMs
        if (minimum <= 0L) return 0.0
        val factor =
            (remainingFadeMs.toDouble() / minimum.toDouble()).coerceIn(0.0, 1.0)
        val decayed = current * factor
        return if (!decayed.isFinite() || abs(decayed) < 1e-6) 0.0 else decayed
    }

    private fun recordError(errorMs: Double, errorBeats: Double) {
        if (!errorMs.isFinite() || !errorBeats.isFinite()) return
        if (!hasInitialError) {
            hasInitialError = true
            initialErrorMs = errorMs
            initialErrorBeats = errorBeats
        }
        lastErrorMs = errorMs
        lastErrorBeats = errorBeats
    }

    private fun recordPositions(outgoingPositionMs: Long, incomingPositionMs: Long) {
        lastOutgoingPositionMs = outgoingPositionMs
        lastIncomingPositionMs = incomingPositionMs
    }

    private fun invalidResult(
        baseSpeed: Double,
        outgoingPositionMs: Long,
        incomingPositionMs: Long,
        remainingFadeMs: Long,
    ): MixPhaseLockResult {
        correction = 0.0
        return result(
            active = false,
            reason = "invalid",
            error = null,
            rawCorrection = 0.0,
            correction = 0.0,
            baseSpeed = baseSpeed,
            remainingFadeMs = remainingFadeMs,
            outgoingPositionMs = outgoingPositionMs,
            incomingPositionMs = incomingPositionMs,
        )
    }

    private fun result(
        active: Boolean,
        reason: String,
        error: MixPhaseError?,
        rawCorrection: Double,
        correction: Double,
        baseSpeed: Double,
        remainingFadeMs: Long,
        outgoingPositionMs: Long,
        incomingPositionMs: Long,
    ): MixPhaseLockResult {
        val safeCorrection = if (correction.isFinite()) correction else 0.0
        val applied = baseSpeed * (1.0 + safeCorrection)
        val safeApplied = if (applied.isFinite() && applied > 0.0) applied else baseSpeed
        return MixPhaseLockResult(
            active = active,
            reason = reason,
            phaseErrorMs = error?.phaseErrorMs ?: 0.0,
            phaseErrorBeats = error?.phaseErrorBeats ?: 0.0,
            rawCorrection = rawCorrection,
            correction = safeCorrection,
            baseSpeed = baseSpeed,
            appliedSpeed = safeApplied,
            remainingFadeMs = remainingFadeMs,
            plannedIncomingPositionMs = error?.plannedIncomingPositionMs ?: 0.0,
            outgoingPositionMs = outgoingPositionMs,
            incomingPositionMs = incomingPositionMs,
        )
    }
}

private fun isUsablePhaseLockPlan(plan: MixTransitionPlan): Boolean {
    if (plan.outgoingStartMs < 0L || plan.incomingStartMs < 0L) return false
    if (plan.fadeDurationMs <= 0L) return false
    if (plan.beats <= 0) return false
    if (!plan.incomingTempoRatio.isFinite() || plan.incomingTempoRatio <= 0.0) return false
    if (!plan.confidence.isFinite() || plan.confidence < 0f || plan.confidence > 1f) return false
    return true
}
