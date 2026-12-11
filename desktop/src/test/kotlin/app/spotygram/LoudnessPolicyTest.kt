package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessPolicyTest {
    private val settings = LoudnessSettings(mode = LoudnessMode.MEASURED)

    @Test
    fun measuredGainUsesTargetPreampAndCeiling() {
        val target = measuredGainTarget(-20.0, -2.0, settings)
        assertEquals(1f, target.gainDb!!, 0.001f)
        assertEquals(-1f, target.ceilingDb, 0.001f)
        assertEquals(GainSource.MEASURED, target.source)
        assertTrue(target.resolved)

        val withPreamp = measuredGainTarget(-20.0, -2.0, settings.copy(preampDb = 3f))
        assertEquals(1f, withPreamp.gainDb!!, 0.001f)

        val ceilingLimited = measuredGainTarget(-20.0, -0.5, settings)
        assertEquals(-0.5f, ceilingLimited.gainDb!!, 0.001f)
    }

    @Test
    fun measuredGainCanBeNegative() {
        val target = measuredGainTarget(-10.0, -3.0, settings)
        assertEquals(-6f, target.gainDb!!, 0.001f)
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
        assertEquals(-6f, measuredGainTarget(-10.0, null, settings).gainDb!!, 0.001f)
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

        val peakLimited = replayGainTarget(ReplayGainInfo(3f, 0.9f), settings)
        assertEquals(-0.0849f, peakLimited.gainDb!!, 0.01f)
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
        val negative = fallbackGainTarget(settings.copy(preampDb = -4f))
        assertEquals(-4f, negative.gainDb!!, 0.001f)
        assertEquals(GainSource.FALLBACK, negative.source)
        assertEquals(-1f, negative.ceilingDb, 0.001f)
        assertTrue(negative.resolved)

        val positive = fallbackGainTarget(settings.copy(preampDb = 6f))
        assertEquals(0f, positive.gainDb!!, 0.001f)
        assertEquals(GainSource.FALLBACK, positive.source)
        assertTrue(positive.resolved)

        val nonFinite = fallbackGainTarget(settings.copy(preampDb = Float.NaN))
        assertEquals(0f, nonFinite.gainDb!!, 0.001f)
        assertEquals(GainSource.FALLBACK, nonFinite.source)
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
    fun albumModeUsesAlbumTagsWhenPresent() {
        val info = ReplayGainInfo(-7f, 0.9f, albumGainDb = -3f, albumPeak = 0.5f)
        for (mode in listOf(LoudnessMode.REPLAYGAIN, LoudnessMode.MEASURED)) {
            val target = resolveGainTarget(null, info, settings.copy(mode = mode, albumMode = true))
            assertEquals(GainSource.REPLAYGAIN, target.source)
            assertEquals(-3f, target.gainDb!!, 0.001f)
        }

        val peakLimited =
            resolveGainTarget(
                null,
                ReplayGainInfo(-7f, 0.1f, albumGainDb = 3f, albumPeak = 0.9f),
                settings.copy(albumMode = true),
            )
        assertEquals(-0.0849f, peakLimited.gainDb!!, 0.01f)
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
        assertEquals(1f, target.gainDb!!, 0.001f)
    }

    private fun assertUnresolved(target: GainTarget, source: GainSource) {
        assertNull(target.gainDb)
        assertFalse(target.resolved)
        assertEquals(source, target.source)
    }
}
