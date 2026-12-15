package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessPolicyTest {
    private val settings = LoudnessSettings(mode = LoudnessMode.MEASURED)

    @Test
    fun measuredGainUsesTargetPreampAndLimiterHeadroom() {
        assertEquals(LIMITER_HEADROOM_DB, 6f, 0f)
        val target = measuredGainTarget(-20.0, -2.0, settings)
        assertEquals(2f, target.gainDb!!, 0.001f)
        assertEquals(-1f, target.ceilingDb, 0.001f)
        assertEquals(GainSource.MEASURED, target.source)
        assertTrue(target.resolved)

        val withPreamp = measuredGainTarget(-20.0, -2.0, settings.copy(preampDb = 3f))
        assertEquals(5f, withPreamp.gainDb!!, 0.001f)

        // Static peak cap is -1 - (-0.5) = -0.5 dB; limiter headroom allows up to +5.5 dB.
        val ceilingLimited = measuredGainTarget(-29.0, -0.5, settings)
        assertEquals(5.5f, ceilingLimited.gainDb!!, 0.001f)
    }

    @Test
    fun measuredGainCanBeNegative() {
        val target = measuredGainTarget(-10.0, -3.0, settings)
        assertEquals(-8f, target.gainDb!!, 0.001f)
    }

    @Test
    fun defaultTargetIsMinus18AndMinus20IsAllowed() {
        assertEquals(-18f, DEFAULT_LOUDNESS_TARGET_LUFS)
        assertEquals(-18f, LoudnessSettings().targetLufs)
        assertEquals(listOf(-14f, -16f, -18f, -20f, -23f), LOUDNESS_TARGET_OPTIONS)
        for (target in LOUDNESS_TARGET_OPTIONS) {
            assertEquals(target, loudnessTargetFrom(target))
        }
        assertEquals(-18f, loudnessTargetFrom(-15f))
    }

    @Test
    fun defaultTargetProducesExpectedMeasuredGain() {
        val target = measuredGainTarget(-24.0, -6.0, settings)
        assertEquals(6f, target.gainDb!!, 0.001f)
        val cut = measuredGainTarget(-10.0, -1.0, settings)
        assertEquals(-8f, cut.gainDb!!, 0.001f)
    }

    @Test
    fun limiterHeadroomAllowsUpToSixDbBeyondStaticCap() {
        val staticCap = -1.0 - (-3.0)
        // Quiet dynamic track: desired 6 dB, static cap 2 dB, effective cap 8 dB.
        val quietDynamic = measuredGainTarget(-24.0, -3.0, settings)
        assertEquals(6f, quietDynamic.gainDb!!, 0.001f)

        // Exact boundary: desired 7 dB == static cap 1 dB + 6 dB headroom.
        val boundary = measuredGainTarget(-25.0, -2.0, settings)
        assertEquals(7f, boundary.gainDb!!, 0.001f)
        val beyond = measuredGainTarget(-25.001, -2.0, settings)
        assertEquals(7f, beyond.gainDb!!, 0.001f)

        // Very quiet peak-limited track is capped at static cap + LIMITER_HEADROOM_DB.
        val headroomLimited = measuredGainTarget(-30.0, -3.0, settings).gainDb!!
        assertEquals(8f, headroomLimited, 0.001f)
        assertEquals(LIMITER_HEADROOM_DB.toDouble(), headroomLimited - staticCap, 0.001)

        // Loud tracks remain cut exactly as before and missing peak still never boosts.
        assertEquals(-8f, measuredGainTarget(-10.0, -1.0, settings).gainDb!!, 0.001f)
        assertEquals(0f, measuredGainTarget(-24.0, null, settings).gainDb!!, 0.001f)
    }

    @Test
    fun replayGainLimiterHeadroomCapsAtSixDbBeyondStaticCap() {
        val staticCap = -1.0 - 20.0 * kotlin.math.log10(0.9)
        val limited =
            replayGainTarget(ReplayGainInfo(20f, 0.9f), settings).gainDb!!.toDouble()
        assertEquals(staticCap + 6.0, limited, 0.001)
        assertEquals(LIMITER_HEADROOM_DB.toDouble(), limited - staticCap, 0.001)
        val withinHeadroom = replayGainTarget(ReplayGainInfo(3f, 0.9f), settings)
        assertEquals(3f, withinHeadroom.gainDb!!, 0.001f)
        assertEquals(-7f, replayGainTarget(ReplayGainInfo(-7f, 0.9f), settings).gainDb!!, 0.001f)
    }

    @Test
    fun measuredGainNeverBoostsWhenTruePeakIsUnknown() {
        assertEquals(0f, measuredGainTarget(-20.0, null, settings).gainDb!!, 0.001f)
        assertEquals(0f, measuredGainTarget(-20.0, Double.NaN, settings).gainDb!!, 0.001f)
        assertEquals(
            0f,
            measuredGainTarget(-20.0, Double.NEGATIVE_INFINITY, settings).gainDb!!,
            0.001f,
        )
        assertEquals(-8f, measuredGainTarget(-10.0, null, settings).gainDb!!, 0.001f)
    }

    @Test
    fun measuredGainIsClampedToPolicyRange() {
        val boosted = measuredGainTarget(-50.0, -20.0, settings.copy(ceilingDbtp = 0f))
        assertEquals(LOUDNESS_MAX_GAIN_DB.toFloat(), boosted.gainDb!!, 0.001f)

        val cut = measuredGainTarget(30.0, -5.0, settings.copy(ceilingDbtp = 20f))
        assertEquals(LOUDNESS_MIN_GAIN_DB.toFloat(), cut.gainDb!!, 0.001f)
    }

    @Test
    fun nonFiniteLoudnessIsUnresolved() {
        assertUnresolved(measuredGainTarget(Double.NaN, -1.0, settings), GainSource.MEASURED)
        assertUnresolved(
            measuredGainTarget(Double.NEGATIVE_INFINITY, -1.0, settings),
            GainSource.MEASURED,
        )
        assertUnresolved(
            measuredGainTarget(Double.POSITIVE_INFINITY, -1.0, settings),
            GainSource.MEASURED,
        )
    }

    @Test
    fun replayGainComposesPeakPreampAndCeiling() {
        val info = ReplayGainInfo(-7f, 0.5f)
        val target = replayGainTarget(info, settings.copy(preampDb = 2f))
        assertEquals(-5f, target.gainDb!!, 0.001f)
        assertEquals(GainSource.REPLAYGAIN, target.source)
        assertTrue(target.resolved)

        // Gain 3 dB is within static cap (-0.0849 dB) + 6 dB limiter headroom.
        val peakLimited = replayGainTarget(ReplayGainInfo(3f, 0.9f), settings)
        assertEquals(3f, peakLimited.gainDb!!, 0.001f)
        val headroomLimited = replayGainTarget(ReplayGainInfo(10f, 0.9f), settings)
        assertEquals(5.915f, headroomLimited.gainDb!!, 0.01f)
    }

    @Test
    fun replayGainNeverBoostsWithoutPeak() {
        assertEquals(0f, replayGainTarget(ReplayGainInfo(3f, null), settings).gainDb!!, 0.001f)
        assertEquals(0f, replayGainTarget(ReplayGainInfo(3f, 0f), settings).gainDb!!, 0.001f)
        assertEquals(0f, replayGainTarget(ReplayGainInfo(3f, Float.NaN), settings).gainDb!!, 0.001f)
        assertEquals(-3f, replayGainTarget(ReplayGainInfo(-3f, null), settings).gainDb!!, 0.001f)
    }

    @Test
    fun missingReplayGainIsUnresolved() {
        assertUnresolved(replayGainTarget(null, settings), GainSource.REPLAYGAIN)
        assertUnresolved(
            replayGainTarget(ReplayGainInfo(Float.NaN, 0.5f), settings),
            GainSource.REPLAYGAIN,
        )
    }

    @Test
    fun offModeReturnsNeutral() {
        val off = settings.copy(mode = LoudnessMode.OFF)
        val neutral = neutralGainTarget(off)
        assertEquals(0f, neutral.gainDb!!, 0.001f)
        assertEquals(GainSource.NEUTRAL, neutral.source)
        assertTrue(neutral.resolved)

        val measuredOff = measuredGainTarget(-20.0, -2.0, off)
        assertEquals(neutral, measuredOff)
        assertEquals(GainSource.NEUTRAL, resolveGainTarget(null, null, off).source)
    }

    @Test
    fun fallbackGainTargetIsResolvedAndNeverBoosts() {
        assertEquals(-6f, DEFAULT_UNKNOWN_FALLBACK_DB, 0.001f)
        val default = fallbackGainTarget(settings)
        assertEquals(-6f, default.gainDb!!, 0.001f)
        assertEquals(GainSource.FALLBACK, default.source)
        assertEquals(-1f, default.ceilingDb, 0.001f)
        assertTrue(default.resolved)

        val negative = fallbackGainTarget(settings.copy(preampDb = -4f))
        assertEquals(-10f, negative.gainDb!!, 0.001f)
        assertEquals(GainSource.FALLBACK, negative.source)
        assertEquals(-1f, negative.ceilingDb, 0.001f)
        assertTrue(negative.resolved)

        val positive = fallbackGainTarget(settings.copy(preampDb = 6f))
        assertEquals(-6f, positive.gainDb!!, 0.001f)
        assertEquals(GainSource.FALLBACK, positive.source)
        assertTrue(positive.resolved)

        val nonFinite = fallbackGainTarget(settings.copy(preampDb = Float.NaN))
        assertEquals(-6f, nonFinite.gainDb!!, 0.001f)
        assertEquals(GainSource.FALLBACK, nonFinite.source)
    }

    @Test
    fun measuredReplayGainFallbackAppliesTargetReferenceCorrection() {
        val info = ReplayGainInfo(-7f, 0.5f)
        val target14 = replayGainTarget(info, settings.copy(targetLufs = -14f))
        assertEquals(-3f, target14.gainDb!!, 0.001f)
        assertEquals(GainSource.REPLAYGAIN, target14.source)
        assertTrue(target14.resolved)

        val target20 = replayGainTarget(info, settings.copy(targetLufs = -20f))
        assertEquals(-9f, target20.gainDb!!, 0.001f)

        val target23 = replayGainTarget(info, settings.copy(targetLufs = -23f))
        assertEquals(-12f, target23.gainDb!!, 0.001f)

        val legacy = replayGainTarget(info, settings.copy(mode = LoudnessMode.REPLAYGAIN, targetLufs = -14f))
        assertEquals(-7f, legacy.gainDb!!, 0.001f)
    }

    @Test
    fun measuredReplayGainFallbackKeepsPeakClampAfterTargetCorrection() {
        val info = ReplayGainInfo(0f, 0.9f)
        val target = replayGainTarget(info, settings.copy(targetLufs = -14f))
        assertEquals(4f, target.gainDb!!, 0.001f)
        val capped =
            replayGainTarget(ReplayGainInfo(10f, 0.9f), settings.copy(targetLufs = -14f))
        assertEquals(5.915f, capped.gainDb!!, 0.01f)
    }

    @Test
    fun albumOnlyReplayGainTagsAreIgnoredInMeasuredFallback() {
        val albumOnly =
            ReplayGainInfo(
                gainDb = -4.5f,
                peak = null,
                albumGainDb = -4.5f,
                albumPeak = 0.75f,
                trackGainDb = null,
            )
        assertUnresolved(replayGainTarget(albumOnly, settings), GainSource.REPLAYGAIN)
        assertUnresolved(
            resolveGainTarget(null, albumOnly, settings.copy(albumMode = true)),
            GainSource.MEASURED,
        )
        assertUnresolved(
            replayGainTarget(albumOnly, settings.copy(mode = LoudnessMode.REPLAYGAIN)),
            GainSource.REPLAYGAIN,
        )
        val legacyAlbum =
            resolveGainTarget(
                null,
                albumOnly,
                settings.copy(mode = LoudnessMode.REPLAYGAIN, albumMode = true),
            )
        assertTrue(legacyAlbum.resolved)
        assertEquals(-4.5f, legacyAlbum.gainDb!!, 0.001f)
    }

    @Test
    fun fallbackGainTargetOffModeIsNeutral() {
        val off = settings.copy(mode = LoudnessMode.OFF, preampDb = -6f)
        val target = fallbackGainTarget(off)
        assertEquals(0f, target.gainDb!!, 0.001f)
        assertEquals(GainSource.NEUTRAL, target.source)
        assertTrue(target.resolved)
    }

    @Test
    fun resolvePrefersMeasuredThenFallsBackToReplayGain() {
        val analysis = LoudnessAnalysis(-20.0, -2.0, -3.0, 10, 48_000, 2)
        assertEquals(
            GainSource.MEASURED,
            resolveGainTarget(analysis, ReplayGainInfo(-7f, 0.5f), settings).source,
        )

        val replayOnly = resolveGainTarget(null, ReplayGainInfo(-7f, 0.5f), settings)
        assertEquals(GainSource.REPLAYGAIN, replayOnly.source)
        assertEquals(-7f, replayOnly.gainDb!!, 0.001f)

        val silent = LoudnessAnalysis(
            Double.NEGATIVE_INFINITY,
            -2.0,
            -3.0,
            0,
            48_000,
            2,
        )
        assertEquals(
            GainSource.REPLAYGAIN,
            resolveGainTarget(silent, ReplayGainInfo(-7f, 0.5f), settings).source,
        )
        assertUnresolved(resolveGainTarget(silent, null, settings), GainSource.MEASURED)
    }

    @Test
    fun replayGainModeUsesReplayGainInfo() {
        val replaySettings = settings.copy(mode = LoudnessMode.REPLAYGAIN)
        val target = resolveGainTarget(
            LoudnessAnalysis(-20.0, -2.0, -3.0, 10, 48_000, 2),
            ReplayGainInfo(-4f, 0.5f),
            replaySettings,
        )
        assertEquals(GainSource.REPLAYGAIN, target.source)
        assertEquals(-4f, target.gainDb!!, 0.001f)
    }

    @Test
    fun replayGainAlbumModeUsesAlbumTagsWhenPresent() {
        val info = ReplayGainInfo(-7f, 0.9f, albumGainDb = -3f, albumPeak = 0.5f)
        val target =
            resolveGainTarget(
                null,
                info,
                settings.copy(mode = LoudnessMode.REPLAYGAIN, albumMode = true),
            )
        assertEquals(GainSource.REPLAYGAIN, target.source)
        assertEquals(-3f, target.gainDb!!, 0.001f)

        val peakLimited =
            resolveGainTarget(
                null,
                ReplayGainInfo(-7f, 0.1f, albumGainDb = 3f, albumPeak = 0.9f),
                settings.copy(mode = LoudnessMode.REPLAYGAIN, albumMode = true),
            )
        assertEquals(3f, peakLimited.gainDb!!, 0.001f)
    }

    @Test
    fun measuredAlbumModeIgnoresAlbumTags() {
        val info = ReplayGainInfo(-7f, 0.9f, albumGainDb = -3f, albumPeak = 0.5f)
        val target = resolveGainTarget(null, info, settings.copy(albumMode = true))
        assertEquals(GainSource.REPLAYGAIN, target.source)
        assertEquals(-7f, target.gainDb!!, 0.001f)

        val peakLimited =
            resolveGainTarget(
                null,
                ReplayGainInfo(-7f, 0.1f, albumGainDb = 3f, albumPeak = 0.9f),
                settings.copy(albumMode = true),
            )
        assertEquals(-7f, peakLimited.gainDb!!, 0.001f)
    }

    @Test
    fun albumModeWithoutAlbumTagsFallsBackToTrackTags() {
        val info = ReplayGainInfo(-7f, 0.9f)
        val target = resolveGainTarget(null, info, settings.copy(albumMode = true))
        assertEquals(GainSource.REPLAYGAIN, target.source)
        assertEquals(-7f, target.gainDb!!, 0.001f)
    }

    @Test
    fun nonAlbumModeUsesTrackTags() {
        val info = ReplayGainInfo(-7f, 0.9f, albumGainDb = -3f, albumPeak = 0.5f)
        val target = resolveGainTarget(null, info, settings.copy(albumMode = false))
        assertEquals(GainSource.REPLAYGAIN, target.source)
        assertEquals(-7f, target.gainDb!!, 0.001f)
    }

    @Test
    fun albumModeDoesNotOverrideMeasuredTrackData() {
        val analysis = LoudnessAnalysis(-20.0, -2.0, -3.0, 10, 48_000, 2)
        val info = ReplayGainInfo(-7f, 0.9f, albumGainDb = -3f, albumPeak = 0.5f)
        val target = resolveGainTarget(analysis, info, settings.copy(albumMode = true))
        assertEquals(GainSource.MEASURED, target.source)
        assertEquals(2f, target.gainDb!!, 0.001f)
    }

    private fun assertUnresolved(target: GainTarget, source: GainSource) {
        assertNull(target.gainDb)
        assertFalse(target.resolved)
        assertEquals(source, target.source)
    }
}
