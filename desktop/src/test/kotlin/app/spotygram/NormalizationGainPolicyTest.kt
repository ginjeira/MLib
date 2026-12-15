package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Test

class NormalizationGainPolicyTest {
    private val eps = 0.0001f

    @Test
    fun fallbackGainUsesUnknownFallbackAndOnlyNegativePreamp() {
        assertEquals(-6f, normalizationFallbackGainDb(), eps)
        assertEquals(-10f, normalizationFallbackGainDb(-4f), eps)
        assertEquals(-6f, normalizationFallbackGainDb(6f), eps)
        assertEquals(-6f, normalizationFallbackGainDb(Float.NaN), eps)
        assertEquals(-6f, normalizationFallbackGainDb(Float.POSITIVE_INFINITY), eps)
        assertEquals(-30f, normalizationFallbackGainDb(-100f), eps)
    }

    @Test
    fun targetGainKeepsExplicitFiniteValuesAndFallsBackOnNull() {
        assertEquals(-3.5f, normalizationTargetGainDb(-3.5f), eps)
        assertEquals(12f, normalizationTargetGainDb(30f), eps)
        assertEquals(-30f, normalizationTargetGainDb(-100f), eps)
        assertEquals(-6f, normalizationTargetGainDb(null), eps)
        assertEquals(-9f, normalizationTargetGainDb(null, -3f), eps)
        assertEquals(-6f, normalizationTargetGainDb(null, 3f), eps)
        assertEquals(-6f, normalizationTargetGainDb(Float.NaN), eps)
        assertEquals(-6f, normalizationTargetGainDb(Float.NEGATIVE_INFINITY), eps)
    }

    @Test
    fun limiterConfigMapsToProcessorCeilingWithSafeDefault() {
        assertEquals(-1f, DEFAULT_NORMALIZATION_CEILING_DBTP, eps)
        // A null config explicitly disables the limiter instead of applying a default.
        assertEquals(null, normalizationProcessorCeilingDb(null))
        assertEquals(-3f, normalizationProcessorCeilingDb(limiterConfig(-3f))!!, eps)
        assertEquals(0f, normalizationProcessorCeilingDb(limiterConfig(0f))!!, eps)
        assertEquals(-6f, normalizationProcessorCeilingDb(limiterConfig(-20f))!!, eps)
        assertEquals(0f, normalizationProcessorCeilingDb(LimiterConfig(5f, 0f, 0.005f, 0.1f, 20f))!!, eps)
        assertEquals(-6f, normalizationProcessorCeilingDb(LimiterConfig(-20f, 0f, 0.005f, 0.1f, 20f))!!, eps)
    }

    @Test
    fun invalidLimiterConfigCeilingFallsBackToDefault() {
        val invalid = LimiterConfig(Float.NaN, 0f, 0.005f, 0.1f, 20f)
        assertEquals(-1f, normalizationProcessorCeilingDb(invalid)!!, eps)
    }

    @Test
    fun limiterHeadroomIsOnlyGrantedForMeasuredModeWithLimiter() {
        assertEquals(0f, limiterHeadroomFor(LoudnessMode.OFF, -1f), eps)
        assertEquals(0f, limiterHeadroomFor(LoudnessMode.REPLAYGAIN, -1f), eps)
        assertEquals(0f, limiterHeadroomFor(LoudnessMode.MEASURED, Float.NaN), eps)
        assertEquals(LIMITER_HEADROOM_DB, limiterHeadroomFor(LoudnessMode.MEASURED, -1f), eps)
        assertEquals(LIMITER_HEADROOM_DB, limiterHeadroomFor(LoudnessMode.MEASURED, -6f), eps)
    }

    @Test
    fun settingsWithoutLimiterHaveZeroHeadroom() {
        val settings =
            LoudnessSettings(
                mode = LoudnessMode.MEASURED,
                limiterHeadroomDb = 0f,
            )
        // Static cap: -1 - (-3) = +2 dB (no +6 dB limiter allowance).
        val limited = measuredGainTarget(-30.0, -3.0, settings).gainDb!!
        assertEquals(2f, limited, eps)
        // Same for ReplayGain peak cap.
        val peakDb = 20.0 * kotlin.math.log10(0.9)
        val staticCap = -1.0 - peakDb
        val replay = replayGainTarget(ReplayGainInfo(20f, 0.9f), settings).gainDb!!
        assertEquals((staticCap).toFloat(), replay, 0.001f)
    }
}
