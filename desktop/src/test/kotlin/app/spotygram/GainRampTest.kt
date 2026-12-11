package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Test

class GainRampTest {
    private val eps = 0.0001f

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
