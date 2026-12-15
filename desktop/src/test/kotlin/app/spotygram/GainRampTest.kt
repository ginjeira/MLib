package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Test

class GainRampTest {
    private val eps = 0.0001f

    @Test
    fun rampPlanNoOpsAtTargetAndContinuesInFlightSameTarget() {
        val target = planGainRamp(
            appliedDb = -6f,
            active = false,
            activeStartDb = 0f,
            activeTargetDb = 0f,
            activeStartedAtMs = 0L,
            targetDb = -6f,
            nowMs = 1_000L,
        )
        assertEquals(GainRampAction.NO_OP, target.action)
        assertEquals(-6f, target.currentDb, eps)

        val continuePlan = planGainRamp(
            appliedDb = 0f,
            active = true,
            activeStartDb = 0f,
            activeTargetDb = -12f,
            activeStartedAtMs = 1_000L,
            targetDb = -12f,
            nowMs = 1_125L,
        )
        assertEquals(GainRampAction.CONTINUE, continuePlan.action)
        assertEquals(0f, continuePlan.startDb, eps)
        assertEquals(1_000L, continuePlan.startedAtMs)
        assertEquals(-6f, continuePlan.currentDb, eps)
    }

    @Test
    fun rampPlanStartsFromInterpolatedCurrentAndSettlesWhenTargetMatches() {
        val changed = planGainRamp(
            appliedDb = 0f,
            active = true,
            activeStartDb = 0f,
            activeTargetDb = -12f,
            activeStartedAtMs = 1_000L,
            targetDb = -3f,
            nowMs = 1_125L,
        )
        assertEquals(GainRampAction.START, changed.action)
        assertEquals(-6f, changed.startDb, eps)
        assertEquals(-3f, changed.targetDb, eps)
        assertEquals(1_125L, changed.startedAtMs)

        val settle = planGainRamp(
            appliedDb = 0f,
            active = true,
            activeStartDb = 0f,
            activeTargetDb = -12f,
            activeStartedAtMs = 1_000L,
            targetDb = -6f,
            nowMs = 1_125L,
        )
        assertEquals(GainRampAction.SETTLE, settle.action)
        assertEquals(-6f, settle.targetDb, eps)

        val start = planGainRamp(
            appliedDb = 0f,
            active = false,
            activeStartDb = 0f,
            activeTargetDb = 0f,
            activeStartedAtMs = 0L,
            targetDb = -12f,
            nowMs = 500L,
        )
        assertEquals(GainRampAction.START, start.action)
        assertEquals(0f, start.startDb, eps)
        assertEquals(500L, start.startedAtMs)
    }

    @Test
    fun endpointsReturnTheExactBounds() {
        assertEquals(0f, rampGainDb(0f, -12f, 0L), eps)
        assertEquals(0f, rampGainDb(0f, -12f, -25L), eps)
        assertEquals(-12f, rampGainDb(0f, -12f, GAIN_RAMP_MS.toLong()), eps)
        assertEquals(-12f, rampGainDb(0f, -12f, GAIN_RAMP_MS.toLong() + 1L), eps)
    }

    @Test
    fun interpolatesLinearDbAtTheMidpoint() {
        val half = GAIN_RAMP_MS / 2L
        assertEquals(-6f, rampGainDb(0f, -12f, half), eps)
        assertEquals(-6f, rampGainDb(-12f, 0f, half), eps)
        assertEquals(-1.5f, rampGainDb(-6f, 3f, half), eps)
    }

    @Test
    fun neverOvershootsTheEndpoints() {
        assertEquals(-6f, rampGainDb(3f, -6f, GAIN_RAMP_MS.toLong() * 10), eps)
        assertEquals(3f, rampGainDb(-6f, 3f, GAIN_RAMP_MS.toLong() * 10), eps)
        assertEquals(-12f, rampGainDb(0f, -12f, 1L, durationMs = 0L), eps)
        assertEquals(-12f, rampGainDb(0f, -12f, 1L, durationMs = -1L), eps)
    }

    @Test
    fun positiveAndNegativeRatiosShareTheSameSlope() {
        assertEquals(-3f, rampGainDb(0f, -6f, GAIN_RAMP_MS.toLong() / 2L), eps)
        assertEquals(3f, rampGainDb(0f, 6f, GAIN_RAMP_MS.toLong() / 2L), eps)
        assertEquals(0f, rampGainDb(-3f, 3f, GAIN_RAMP_MS.toLong() / 2L), eps)
    }

    @Test
    fun nonFiniteEndpointsAreSanitizedToNeutral() {
        assertEquals(0f, rampGainDb(Float.NaN, Float.NaN, 0L), eps)
        assertEquals(3f, rampGainDb(Float.NaN, 6f, GAIN_RAMP_MS.toLong() / 2L), eps)
        assertEquals(0f, rampGainDb(6f, Float.POSITIVE_INFINITY, GAIN_RAMP_MS.toLong()), eps)
        assertEquals(-6f, rampGainDb(Float.NEGATIVE_INFINITY, -12f, GAIN_RAMP_MS.toLong() / 2L), eps)
    }

    @Test
    fun dbToVolumeFactorAttenuatesButNeverBoosts() {
        assertEquals(1f, dbToVolumeFactor(0f), eps)
        assertEquals(1f, dbToVolumeFactor(6f), eps)
        assertEquals(0.501187f, dbToVolumeFactor(-6f), eps)
        assertEquals(0.251189f, dbToVolumeFactor(-12f), eps)
        assertEquals(0.1f, dbToVolumeFactor(-20f), eps)
        assertEquals(0f, dbToVolumeFactor(-1000f), eps)
    }

    @Test
    fun dbToVolumeFactorSanitizesNonFiniteInput() {
        assertEquals(1f, dbToVolumeFactor(Float.NaN), eps)
        assertEquals(1f, dbToVolumeFactor(Float.POSITIVE_INFINITY), eps)
        assertEquals(1f, dbToVolumeFactor(Float.NEGATIVE_INFINITY), eps)
    }
}
