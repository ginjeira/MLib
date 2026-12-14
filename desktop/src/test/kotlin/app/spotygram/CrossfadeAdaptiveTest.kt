package app.spotygram

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeAdaptiveTest {
    private fun pcm(
        segments: List<Pair<Int, Float>>,
        sampleRate: Int = 48_000,
        channels: Int = 1,
    ): FloatArray {
        val frames = segments.sumOf { (durationMs, _) -> durationMs * sampleRate / 1_000 }
        val data = FloatArray(frames * channels)
        var frame = 0
        for ((durationMs, amplitude) in segments) {
            val segmentFrames = durationMs * sampleRate / 1_000
            repeat(segmentFrames) {
                repeat(channels) { channel ->
                    data[frame * channels + channel] = amplitude
                }
                frame++
            }
        }
        return data
    }

    private fun measure(
        segments: List<Pair<Int, Float>>,
        sampleRate: Int = 48_000,
        channels: Int = 1,
    ): TrackEnvelopeSummary {
        val data = pcm(segments, sampleRate, channels)
        val meter = EnvelopeMeter(sampleRate, channels)
        meter.accept(data, data.size / channels)
        return meter.finish()
    }

    private fun summary(
        headSilenceMs: Long = 0L,
        headAttackMs: Long = 0L,
        tailSilenceMs: Long = 0L,
        tailFadeMs: Long = 0L,
        bodyRmsDbfs: Double = -14.0,
        durationMs: Long = 180_000L,
    ) = TrackEnvelopeSummary(
        headSilenceMs = headSilenceMs,
        headAttackMs = headAttackMs,
        tailSilenceMs = tailSilenceMs,
        tailFadeMs = tailFadeMs,
        bodyRmsDbfs = bodyRmsDbfs,
        durationMs = durationMs,
    )

    @Test
    fun meterComputesBonusSilenceAttackFadeAndTailSilence() {
        val result =
            measure(
                listOf(
                    300 to 0f,
                    2_000 to 0.5f,
                    500 to 0.05f,
                    400 to 0f,
                ),
            )
        assertEquals(ENVELOPE_ANALYSIS_VERSION, result.analysisVersion)
        assertEquals(3_200L, result.durationMs)
        assertEquals(300L, result.headSilenceMs)
        assertEquals(0L, result.headAttackMs)
        assertEquals(400L, result.tailSilenceMs)
        assertEquals(500L, result.tailFadeMs)
        assertEquals(-6.98, result.bodyRmsDbfs, 0.05)
    }

    @Test
    fun meterMeasuresHeadAttackFromFirstActiveWindowUntilBodyThreshold() {
        val result =
            measure(
                listOf(
                    200 to 0.02f,
                    2_000 to 0.5f,
                    200 to 0f,
                ),
            )
        assertEquals(2_400L, result.durationMs)
        assertEquals(0L, result.headSilenceMs)
        assertEquals(200L, result.headAttackMs)
        assertEquals(200L, result.tailSilenceMs)
        assertEquals(0L, result.tailFadeMs)
        assertTrue(result.bodyRmsDbfs.isFinite())
    }

    @Test
    fun meterHandlesChunkBoundariesIdenticallyToSingleAccept() {
        val data =
            pcm(
                listOf(
                    120 to 0f,
                    1_000 to 0.3f,
                    230 to 0.03f,
                    310 to 0f,
                ),
            )
        val single = EnvelopeMeter(48_000, 1)
        single.accept(data, data.size)
        val expected = single.finish()
        assertEquals(expected, single.finish())

        val chunked = EnvelopeMeter(48_000, 1)
        chunked.accept(FloatArray(0), 0)
        val sizes = intArrayOf(1, 13, 97, 2_400, 7_777)
        var offset = 0
        var index = 0
        while (offset < data.size) {
            val chunk = sizes[index % sizes.size].coerceAtMost(data.size - offset)
            chunked.accept(data.copyOfRange(offset, offset + chunk), chunk)
            offset += chunk
            index++
        }
        assertEquals(expected, chunked.finish())
    }

    @Test
    fun meterHandlesMonoStereoAndSixChannels() {
        val segments = listOf(100 to 0f, 900 to 0.5f, 200 to 0f)
        val mono = measure(segments, channels = 1)
        val stereo = measure(segments, channels = 2)
        val six = measure(segments, channels = 6)
        assertEquals(mono, stereo)
        assertEquals(mono, six)
        assertEquals(100L, stereo.headSilenceMs)
        assertEquals(200L, stereo.tailSilenceMs)
        assertEquals(-6.02, six.bodyRmsDbfs, 0.02)

        val frames = 48_000
        val interleaved = FloatArray(frames * 2)
        for (frame in 0 until frames) {
            interleaved[frame * 2] = 0.5f
            interleaved[frame * 2 + 1] = 0f
        }
        val stereoMeter = EnvelopeMeter(48_000, 2)
        stereoMeter.accept(interleaved, frames)
        val stereoResult = stereoMeter.finish()
        assertEquals(-9.03, stereoResult.bodyRmsDbfs, 0.02)
        assertEquals(1_000L, stereoResult.durationMs)
    }

    @Test
    fun meterHandlesEmptyShortSilentAndNonFiniteInput() {
        val emptyMeter = EnvelopeMeter(48_000, 2)
        val empty = emptyMeter.finish()
        assertEquals(0L, empty.durationMs)
        assertEquals(0L, empty.headSilenceMs)
        assertEquals(0L, empty.headAttackMs)
        assertEquals(0L, empty.tailSilenceMs)
        assertEquals(0L, empty.tailFadeMs)
        assertEquals(-120.0, empty.bodyRmsDbfs, 0.0)
        assertEquals(empty, emptyMeter.finish())

        val shortActive = measure(listOf(10 to 0.5f))
        assertEquals(10L, shortActive.durationMs)
        assertEquals(0L, shortActive.headSilenceMs)
        assertEquals(0L, shortActive.headAttackMs)
        assertEquals(0L, shortActive.tailSilenceMs)
        assertEquals(0L, shortActive.tailFadeMs)
        assertEquals(-6.02, shortActive.bodyRmsDbfs, 0.02)

        val shortSilent = measure(listOf(20 to 0f))
        assertEquals(20L, shortSilent.durationMs)
        assertEquals(20L, shortSilent.headSilenceMs)
        assertEquals(20L, shortSilent.tailSilenceMs)
        assertEquals(0L, shortSilent.headAttackMs)
        assertEquals(0L, shortSilent.tailFadeMs)
        assertEquals(-120.0, shortSilent.bodyRmsDbfs, 0.0)

        val longSilent = measure(listOf(1_000 to 0f))
        assertEquals(1_000L, longSilent.durationMs)
        assertEquals(1_000L, longSilent.headSilenceMs)
        assertEquals(1_000L, longSilent.tailSilenceMs)
        assertEquals(-120.0, longSilent.bodyRmsDbfs, 0.0)

        val nonFinite = FloatArray(4_800)
        for (index in nonFinite.indices) {
            nonFinite[index] =
                when (index % 4) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    2 -> Float.NEGATIVE_INFINITY
                    else -> 0f
                }
        }
        val finiteMeter = EnvelopeMeter(48_000, 1)
        finiteMeter.accept(nonFinite, nonFinite.size)
        val nonFiniteResult = finiteMeter.finish()
        assertEquals(100L, nonFiniteResult.durationMs)
        assertEquals(-120.0, nonFiniteResult.bodyRmsDbfs, 0.0)
        assertEquals(100L, nonFiniteResult.headSilenceMs)
        assertEquals(100L, nonFiniteResult.tailSilenceMs)

        val mixed = FloatArray(4_800) { index -> if (index % 2 == 0) 0.5f else Float.NaN }
        val mixedMeter = EnvelopeMeter(48_000, 1)
        mixedMeter.accept(mixed, mixed.size)
        val mixedResult = mixedMeter.finish()
        assertTrue(mixedResult.bodyRmsDbfs.isFinite())
        assertEquals(0L, mixedResult.headSilenceMs)
        assertEquals(0L, mixedResult.tailSilenceMs)
    }

    @Test
    fun meterBoundsBoundaryWindowsAndSummaryMonotonicity() {
        val longTailSilence =
            measure(
                listOf(
                    30_000 to 0.5f,
                    35_000 to 0f,
                ),
            )
        assertEquals(65_000L, longTailSilence.durationMs)
        assertEquals(0L, longTailSilence.headSilenceMs)
        assertEquals(30_000L, longTailSilence.tailSilenceMs)

        val longHeadSilence =
            measure(
                listOf(
                    35_000 to 0f,
                    30_000 to 0.5f,
                ),
            )
        assertEquals(65_000L, longHeadSilence.durationMs)
        assertEquals(30_000L, longHeadSilence.headSilenceMs)
        assertEquals(0L, longHeadSilence.tailSilenceMs)

        val shapes =
            listOf(
                listOf(300 to 0f, 2_000 to 0.5f, 500 to 0.05f, 400 to 0f),
                listOf(200 to 0.02f, 2_000 to 0.5f, 200 to 0f),
                listOf(10 to 0.5f),
                listOf(20 to 0f),
            )
        for (shape in shapes) {
            val result = measure(shape)
            assertTrue(result.headSilenceMs >= 0L)
            assertTrue(result.headAttackMs >= 0L)
            assertTrue(result.tailSilenceMs >= 0L)
            assertTrue(result.tailFadeMs >= 0L)
            assertTrue(result.headSilenceMs + result.headAttackMs <= result.durationMs)
            assertTrue(result.tailSilenceMs + result.tailFadeMs <= result.durationMs)
            assertTrue(result.bodyRmsDbfs.isFinite())
        }
    }

    @Test
    fun disabledOrNegativeConfiguredFadeIsZeroAndNotAdaptive() {
        val cues = summary(tailSilenceMs = 4_000L, tailFadeMs = 2_000L, headSilenceMs = 4_000L)
        val zero = adaptiveCrossfadeFadeMs(0L, cues, cues, -10f, -25f)
        assertFalse(zero.adaptive)
        assertEquals(0L, zero.fadeMs)
        val negative = adaptiveCrossfadeFadeMs(-5_000L, cues, cues, -10f, -25f)
        assertFalse(negative.adaptive)
        assertEquals(0L, negative.fadeMs)
    }

    @Test
    fun missingSummariesUseFixedFallbackEvenWithLoudnessMismatch() {
        for (base in listOf(2_000L, 4_000L, 12_000L, 60_000L)) {
            val noInputs = adaptiveCrossfadeFadeMs(base)
            assertEquals(base, noInputs.fadeMs)
            assertFalse(noInputs.adaptive)
            val loudnessOnly =
                adaptiveCrossfadeFadeMs(
                    configuredFadeMs = base,
                    outgoingLufs = -8f,
                    incomingLufs = -28f,
                )
            assertEquals(base, loudnessOnly.fadeMs)
            assertFalse(loudnessOnly.adaptive)
        }
    }

    @Test
    fun configuredBasesRetainValueWithoutCues() {
        for (base in listOf(2_000L, 4_000L, 12_000L, 60_000L)) {
            val decision =
                adaptiveCrossfadeFadeMs(
                    configuredFadeMs = base,
                    outgoing = summary(),
                    incoming = summary(),
                )
            assertEquals(base, decision.fadeMs)
            assertTrue(decision.adaptive)
        }
    }

    @Test
    fun tailSilenceShortensFade() {
        val decision =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailSilenceMs = 5_000L),
            )
        assertEquals(7_000L, decision.fadeMs)
        assertTrue(decision.adaptive)
        assertTrue(decision.fadeMs < 12_000L)
    }

    @Test
    fun tailNaturalFadeShortensFade() {
        val decision =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailFadeMs = 4_000L),
            )
        assertEquals(10_000L, decision.fadeMs)
        assertTrue(decision.adaptive)
    }

    @Test
    fun combinedTailCueIsQuantizedToFiftyMilliseconds() {
        val combined =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailSilenceMs = 5_000L, tailFadeMs = 2_000L),
            )
        assertEquals(6_000L, combined.fadeMs)
        assertEquals(0L, combined.fadeMs % 50L)

        val fractional =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailSilenceMs = 333L),
            )
        assertEquals(11_650L, fractional.fadeMs)
        assertEquals(0L, fractional.fadeMs % 50L)
    }

    @Test
    fun incomingHeadSilencePreventsOverShortening() {
        val protected =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailSilenceMs = 12_000L),
                incoming = summary(headSilenceMs = 6_000L),
            )
        assertEquals(6_500L, protected.fadeMs)
        assertTrue(protected.adaptive)

        val withoutPadding =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailSilenceMs = 12_000L),
                incoming = summary(headSilenceMs = 0L),
            )
        assertEquals(1_000L, withoutPadding.fadeMs)

        val fullyProtected =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailSilenceMs = 12_000L),
                incoming = summary(headSilenceMs = 20_000L),
            )
        assertEquals(12_000L, fullyProtected.fadeMs)
    }

    @Test
    fun largeLoudnessMismatchBoostsShortenedFadeByTenPercent() {
        val outgoing = summary(tailSilenceMs = 4_000L)
        val boosted =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = outgoing,
                outgoingLufs = -10f,
                incomingLufs = -20f,
            )
        assertEquals(8_800L, boosted.fadeMs)
        assertTrue(boosted.adaptive)

        val threshold =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = outgoing,
                outgoingLufs = -10f,
                incomingLufs = -18f,
            )
        assertEquals(8_800L, threshold.fadeMs)

        val belowThreshold =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = outgoing,
                outgoingLufs = -10f,
                incomingLufs = -17f,
            )
        assertEquals(8_000L, belowThreshold.fadeMs)

        val capped =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(),
                outgoingLufs = -10f,
                incomingLufs = -30f,
            )
        assertEquals(12_000L, capped.fadeMs)
    }

    @Test
    fun decisionRespectsMinimumBaseAndConfiguredBases() {
        assertEquals(
            1_000L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 2_000L,
                outgoing = summary(tailSilenceMs = 10_000L),
            ).fadeMs,
        )
        assertEquals(
            1_000L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 60_000L,
                outgoing = summary(tailSilenceMs = 100_000L),
            ).fadeMs,
        )
        assertEquals(
            400L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 400L,
                outgoing = summary(tailSilenceMs = 10_000L),
            ).fadeMs,
        )
        assertEquals(
            1L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 1L,
                outgoing = summary(tailSilenceMs = 10_000L),
            ).fadeMs,
        )
        assertEquals(
            1_500L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 2_000L,
                outgoing = summary(tailSilenceMs = 500L),
            ).fadeMs,
        )
        assertEquals(
            3_000L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 4_000L,
                outgoing = summary(tailSilenceMs = 1_000L),
            ).fadeMs,
        )
        assertEquals(
            9_000L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 12_000L,
                outgoing = summary(tailSilenceMs = 3_000L),
            ).fadeMs,
        )
        assertEquals(
            50_000L,
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 60_000L,
                outgoing = summary(tailSilenceMs = 10_000L),
            ).fadeMs,
        )
    }

    @Test
    fun invalidSummaryAndLoudnessValuesStayRobust() {
        val invalid =
            TrackEnvelopeSummary(
                headSilenceMs = -500L,
                headAttackMs = -1L,
                tailSilenceMs = -400L,
                tailFadeMs = -1_000L,
                bodyRmsDbfs = Double.NaN,
                durationMs = -1L,
            )
        val decision =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 4_000L,
                outgoing = invalid,
                incoming = invalid,
                outgoingLufs = Float.NaN,
                incomingLufs = Float.POSITIVE_INFINITY,
            )
        assertTrue(decision.adaptive)
        assertEquals(4_000L, decision.fadeMs)
        assertEquals(0L, abs(decision.fadeMs) % 50L)

        val nullLufs =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs = 4_000L,
                outgoing = summary(tailSilenceMs = 1_000L),
                incoming = summary(),
                outgoingLufs = -12f,
                incomingLufs = null,
            )
        assertEquals(3_000L, nullLufs.fadeMs)
    }
}
