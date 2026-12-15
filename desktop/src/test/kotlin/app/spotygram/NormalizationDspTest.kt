package app.spotygram

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizationDspTest {
    private val eps = 1e-5f

    private fun concat(parts: List<FloatArray>): FloatArray {
        var total = 0
        for (part in parts) total += part.size
        val out = FloatArray(total)
        var offset = 0
        for (part in parts) {
            System.arraycopy(part, 0, out, offset, part.size)
            offset += part.size
        }
        return out
    }

    private fun renderChunked(
        dsp: NormalizationDsp,
        input: FloatArray,
        totalFrames: Int,
        sizeAt: (Int) -> Int,
        endWithDrain: Boolean = true,
    ): FloatArray {
        val channels = dsp.channels
        val parts = mutableListOf<FloatArray>()
        var frame = 0
        var index = 0
        while (frame < totalFrames) {
            val requested = sizeAt(index++).coerceAtLeast(1)
            val chunkFrames = minOf(requested, totalFrames - frame)
            val start = frame * channels
            val end = (frame + chunkFrames) * channels
            val out = dsp.processInterleaved(input.copyOfRange(start, end), chunkFrames)
            if (out.isNotEmpty()) parts.add(out)
            frame += chunkFrames
        }
        if (endWithDrain) {
            val drained = dsp.drain()
            if (drained.isNotEmpty()) parts.add(drained)
        }
        return concat(parts)
    }

    private fun sineInput(
        frames: Int,
        sampleRate: Int,
        channels: Int,
        amplitude: Float,
        frequencies: List<Double> = (0 until channels).map { 220.0 + it * 110.0 },
    ): FloatArray {
        val out = FloatArray(frames * channels)
        for (frame in 0 until frames) {
            val time = frame.toDouble() / sampleRate
            for (channel in 0 until channels) {
                out[frame * channels + channel] =
                    (sin(2.0 * PI * frequencies[channel % frequencies.size] * time) * amplitude)
                        .toFloat()
            }
        }
        return out
    }

    private fun peak(absSamples: FloatArray): Float {
        var peak = 0f
        for (value in absSamples) {
            if (!value.isFinite()) return Float.POSITIVE_INFINITY
            val magnitude = abs(value)
            if (magnitude > peak) peak = magnitude
        }
        return peak
    }

    private fun rms(samples: FloatArray): Double {
        var sum = 0.0
        for (value in samples) sum += value.toDouble() * value.toDouble()
        return sqrt(sum / samples.size)
    }

    private fun assertAllFiniteAndBounded(output: FloatArray, threshold: Float) {
        for (value in output) {
            assertTrue("sample must be finite: $value", value.isFinite())
            assertTrue(
                "sample $value exceeds threshold $threshold",
                abs(value) <= threshold + 1e-5f,
            )
        }
    }

    @Test
    fun unityGainIsTransparent() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 4_800
        val input = sineInput(frames, sampleRate, channels, 0.3f)
        val dsp = NormalizationDsp(sampleRate = sampleRate, channels = channels, gainDb = 0f)
        val output = renderChunked(dsp, input, frames, { 512 })
        assertEquals(frames * channels, output.size)
        for (i in input.indices) {
            assertEquals(input[i], output[i], 0f)
        }
    }

    @Test
    fun positiveAndNegativeGainApplyExactLinearGain() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 1_200
        val input = sineInput(frames, sampleRate, channels, 0.04f)
        for (gainDb in listOf(-12f, -6f, -0.5f, 0f, 3f, 6f)) {
            val dsp =
                NormalizationDsp(
                    sampleRate = sampleRate,
                    channels = channels,
                    gainDb = gainDb,
                    ceilingDbtp = -1f,
                )
            val output = renderChunked(dsp, input, frames, { 127 })
            val linear = 10.0.pow(gainDb / 20.0).toFloat()
            assertEquals(frames * channels, output.size)
            for (i in input.indices) {
                assertEquals(input[i] * linear, output[i], eps)
            }
        }
    }

    @Test
    fun limiterHoldsCeilingOnSuddenPeaksAndLinksMultichannel() {
        val sampleRate = 48_000
        val channels = 3
        val frames = 3_000
        val input = FloatArray(frames * channels)
        for (frame in 0 until frames) {
            val base = (0.2 * sin(2.0 * PI * 330.0 * frame / sampleRate)).toFloat()
            input[frame * channels] = base
            input[frame * channels + 1] = 0.5f
            input[frame * channels + 2] = -base
        }
        val impulseFrame = 1_500
        input[impulseFrame * channels] = 4.0f
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                ceilingDbtp = -1f,
                lookaheadMs = 5f,
            )
        val output = renderChunked(dsp, input, frames, { 333 })
        assertEquals(frames * channels, output.size)
        val threshold = dsp.thresholdLinear
        assertAllFiniteAndBounded(output, threshold)
        val ceilingLinear = 10.0.pow(-1.0 / 20.0).toFloat()
        assertTrue(peak(output) <= ceilingLinear)

        // Before the attack window the untouched channel is transparent.
        val calmFrame = 500
        assertEquals(0.5f, output[calmFrame * channels + 1], eps)
        // At the impulse frame the linked gain reduces every channel.
        val linkedChannel = abs(output[impulseFrame * channels + 1])
        assertTrue("linked gain must reduce channel 2, got $linkedChannel", linkedChannel < 0.25f)
        assertTrue(
            abs(output[impulseFrame * channels + 2]) <
                abs(input[impulseFrame * channels + 2]) + eps,
        )
    }

    @Test
    fun limiterHoldsCeilingForLargeGainAndExtremePeaks() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 2_000
        val input = sineInput(frames, sampleRate, channels, 0.1f)
        input[700 * channels] = 25f
        input[701 * channels + 1] = -18f
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 12f,
                ceilingDbtp = -2f,
                lookaheadMs = 4f,
                releaseMs = 70f,
            )
        val output = renderChunked(dsp, input, frames, { 64 })
        val threshold = dsp.thresholdLinear
        assertAllFiniteAndBounded(output, threshold)
        assertEquals(
            10.0.pow((-2.0 - NORMALIZATION_LIMITER_SAFETY_MARGIN_DB) / 20.0).toFloat(),
            threshold,
            1e-5f,
        )
    }

    @Test
    fun nonFiniteAndOverflowingInputsAreSanitized() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 1_000
        val input = FloatArray(frames * channels)
        input[100 * channels] = Float.NaN
        input[200 * channels] = Float.POSITIVE_INFINITY
        input[200 * channels + 1] = Float.NEGATIVE_INFINITY
        input[300 * channels] = Float.MAX_VALUE
        input[300 * channels + 1] = -Float.MAX_VALUE
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 6f,
                ceilingDbtp = -1f,
            )
        val output = renderChunked(dsp, input, frames, { 99 })
        assertEquals(frames * channels, output.size)
        assertAllFiniteAndBounded(output, dsp.thresholdLinear)
    }

    @Test
    fun chunkBoundariesDoNotChangeOutputStream() {
        val sampleRate = 44_100
        val channels = 2
        val frames = 4_097
        val input = sineInput(frames, sampleRate, channels, 0.25f, listOf(180.0, 260.0))
        for (frame in listOf(500, 1_200, 2_222, 3_333)) {
            input[frame * channels] += 1.8f
            input[(frame + 1) * channels + 1] -= 1.5f
        }
        val config =
            NormalizationDspConfig(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 5f,
                ceilingDbtp = -2f,
                lookaheadMs = 5f,
                releaseMs = 70f,
            )

        val singleDsp = NormalizationDsp(config)
        val single =
            singleDsp.processInterleaved(input.copyOf(), frames, endOfStream = true)
        assertEquals(frames * channels, single.size)

        val chunkSizes = listOf(1, 7, 64, 333, 1_000, 17, 4_096)
        val chunkedDsp = NormalizationDsp(config)
        val chunked =
            renderChunked(chunkedDsp, input, frames, { index ->
                chunkSizes[index % chunkSizes.size]
            })
        assertEquals(frames * channels, chunked.size)
        for (i in single.indices) {
            assertEquals("sample $i differs across chunking", single[i], chunked[i], eps)
        }

        val endOfStreamLast = NormalizationDsp(config)
        val parts = mutableListOf<FloatArray>()
        var offsetFrames = 0
        var partIndex = 0
        while (offsetFrames < frames) {
            val chunkFrames =
                minOf(
                    137 + (partIndex % 5) * 41,
                    frames - offsetFrames,
                )
            val start = offsetFrames * channels
            val end = (offsetFrames + chunkFrames) * channels
            val isLast = offsetFrames + chunkFrames == frames
            val out =
                endOfStreamLast.processInterleaved(
                    input.copyOfRange(start, end),
                    chunkFrames,
                    endOfStream = isLast,
                )
            if (out.isNotEmpty()) parts.add(out)
            offsetFrames += chunkFrames
            partIndex++
        }
        val flushedOnLast = concat(parts)
        assertEquals(frames * channels, flushedOnLast.size)
        for (i in single.indices) {
            assertEquals(single[i], flushedOnLast[i], eps)
        }
    }

    @Test
    fun lookaheadDelayReturnsFramesProgressivelyAndDrainRestoresLength() {
        val sampleRate = 48_000
        val channels = 2
        val dsp = NormalizationDsp(sampleRate = sampleRate, channels = channels)
        assertEquals(240, dsp.latencyFrames)
        assertEquals(dsp.latencyFrames, dsp.lookaheadFrames)

        val frames = 4_800
        val input = sineInput(frames, sampleRate, channels, 0.2f)
        val firstPass =
            dsp.processInterleaved(
                input.copyOfRange(0, dsp.latencyFrames * channels),
                dsp.latencyFrames,
            )
        assertEquals(0, firstPass.size)
        assertEquals(dsp.latencyFrames, dsp.bufferedFrames)

        val remainingInput =
            input.copyOfRange(
                dsp.latencyFrames * channels,
                frames * channels,
            )
        val streaming =
            dsp.processInterleaved(remainingInput, frames - dsp.latencyFrames)
        assertEquals((frames - dsp.latencyFrames) * channels, streaming.size)
        assertEquals(dsp.latencyFrames, dsp.bufferedFrames)
        val drained = dsp.drain()
        assertEquals(dsp.latencyFrames * channels, drained.size)
        assertEquals(0, dsp.bufferedFrames)
        val output = concat(listOf(streaming, drained))
        assertEquals(frames * channels, output.size)
        for (i in input.indices) {
            assertEquals(input[i], output[i], 0f)
        }
        assertTrue(dsp.drain().isEmpty())
    }

    @Test
    fun shortStreamsAreFlushedCompletely() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 50
        val input = sineInput(frames, sampleRate, channels, 0.15f)
        val dsp = NormalizationDsp(sampleRate = sampleRate, channels = channels)
        val duringStream = dsp.processInterleaved(input, frames)
        assertTrue(duringStream.isEmpty())
        val drained = dsp.drain()
        assertEquals(frames * channels, drained.size)
        for (i in input.indices) {
            assertEquals(input[i], drained[i], 0f)
        }
    }

    @Test
    fun gainChangeMidstreamIsSmoothAndReachesNewGain() {
        val sampleRate = 48_000
        val channels = 1
        val frames = 24_000
        val input = sineInput(frames, sampleRate, channels, 0.2f, listOf(440.0))
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                ceilingDbtp = -1f,
            )
        val half = frames / 2
        val first =
            dsp.processInterleaved(
                input.copyOfRange(0, half * channels),
                half,
            )
        dsp.setGainDb(6f)
        val second =
            dsp.processInterleaved(
                input.copyOfRange(half * channels, frames * channels),
                frames - half,
            )
        val drained = dsp.drain()
        val output = concat(listOf(first, second, drained))
        assertEquals(frames, output.size)

        var maxStep = 0f
        for (i in 1 until output.size) {
            val step = abs(output[i] - output[i - 1])
            if (step > maxStep) maxStep = step
        }
        assertTrue("gain change must not click, max step $maxStep", maxStep < 0.05f)

        val rampFrames = (20.0 * sampleRate / 1000.0).toInt()
        val firstAfterRamp = half + rampFrames + 2
        val boosted = 10.0.pow(6.0 / 20.0).toFloat()
        for (i in firstAfterRamp until frames - 10) {
            assertEquals(input[i] * boosted, output[i], 2e-3f)
        }
        for (i in 10 until half - 10) {
            assertEquals(input[i], output[i], 0f)
        }
    }

    @Test
    fun quietDynamicSignalBoostRaisesLoudnessWithoutExceedingCeiling() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 48_000
        val input = sineInput(frames, sampleRate, channels, 0.05f)
        input[2_000 * channels] = 0.8f
        input[2_000 * channels + 1] = -0.8f
        input[20_000 * channels] = -0.75f
        input[20_000 * channels + 1] = 0.75f
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 6f,
                ceilingDbtp = -1f,
                lookaheadMs = 5f,
                releaseMs = 80f,
            )
        val output = renderChunked(dsp, input, frames, { 1_024 })
        assertEquals(frames * channels, output.size)
        assertAllFiniteAndBounded(output, dsp.thresholdLinear)
        val inputRms = rms(input)
        val outputRms = rms(output)
        assertTrue(
            "boosted RMS $outputRms should exceed input RMS $inputRms",
            outputRms > inputRms * 1.4,
        )
        assertEquals(
            10.0.pow((-1.0 - NORMALIZATION_LIMITER_SAFETY_MARGIN_DB) / 20.0).toFloat(),
            dsp.thresholdLinear,
            1e-5f,
        )
    }

    @Test
    fun ceilingUpdateMidstreamIsEnforced() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 12_000
        val input = sineInput(frames, sampleRate, channels, 0.35f)
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 6f,
                ceilingDbtp = -1f,
            )
        val half = frames / 2
        dsp.processInterleaved(
            input.copyOfRange(0, half * channels),
            half,
        )
        dsp.setCeilingDbtp(-6f)
        val second =
            dsp.processInterleaved(
                input.copyOfRange(half * channels, frames * channels),
                frames - half,
            )
        val drained = dsp.drain()
        val output = concat(listOf(second, drained))
        val newThreshold =
            10.0.pow((-6.0 - NORMALIZATION_LIMITER_SAFETY_MARGIN_DB) / 20.0).toFloat()
        assertAllFiniteAndBounded(output, newThreshold)
        assertEquals(-6f, dsp.ceilingDbtp, 0.0001f)
    }

    @Test
    fun resetClearsDelayLimiterAndRampState() {
        val sampleRate = 48_000
        val channels = 2
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                ceilingDbtp = -1f,
            )
        val loud = FloatArray(2_000 * channels)
        loud[100] = 3f
        loud[101] = 3f
        dsp.processInterleaved(loud, 2_000)
        dsp.setGainDb(6f)
        dsp.processInterleaved(loud, 2_000)
        assertTrue(dsp.bufferedFrames > 0)
        dsp.reset()
        assertEquals(0, dsp.bufferedFrames)
        assertTrue(dsp.drain().isEmpty())

        val frames = 1_200
        val input = sineInput(frames, sampleRate, channels, 0.1f)
        val afterReset = renderChunked(dsp, input, frames, { 111 })
        val fresh =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 6f,
                ceilingDbtp = -1f,
            )
        val expected = renderChunked(fresh, input, frames, { 111 })
        assertEquals(expected.size, afterReset.size)
        for (i in expected.indices) {
            assertEquals(expected[i], afterReset[i], eps)
        }
    }

    @Test
    fun invalidConfigurationAndSettersAreSanitized() {
        val dsp =
            NormalizationDsp(
                sampleRate = 0,
                channels = -3,
                gainDb = Float.NaN,
                ceilingDbtp = Float.NaN,
                lookaheadMs = Float.NaN,
                releaseMs = Float.NaN,
            )
        assertEquals(48_000, dsp.sampleRate)
        assertEquals(2, dsp.channels)
        assertEquals(0f, dsp.gainDb, 0f)
        assertEquals(-1f, dsp.ceilingDbtp, 0f)
        assertEquals(240, dsp.lookaheadFrames)
        assertEquals(240, dsp.latencyFrames)

        val fallbackRate = NormalizationDsp(sampleRate = -1, channels = 0)
        assertEquals(48_000, fallbackRate.sampleRate)
        assertEquals(2, fallbackRate.channels)

        val nonFiniteGain = NormalizationDsp(gainDb = Float.POSITIVE_INFINITY)
        assertEquals(0f, nonFiniteGain.gainDb, 0f)
        nonFiniteGain.setGainDb(Float.NEGATIVE_INFINITY)
        assertEquals(0f, nonFiniteGain.gainDb, 0f)
        nonFiniteGain.setGainDb(100f)
        assertEquals(24f, nonFiniteGain.gainDb, 0f)
        nonFiniteGain.setGainDb(-1000f)
        assertEquals(-80f, nonFiniteGain.gainDb, 0f)

        val ceiling = NormalizationDsp(ceilingDbtp = 12f)
        assertEquals(0f, ceiling.ceilingDbtp, 0f)
        ceiling.setCeilingDbtp(-100f)
        assertEquals(-60f, ceiling.ceilingDbtp, 0f)
        ceiling.setCeilingDbtp(Float.NaN)
        assertEquals(-1f, ceiling.ceilingDbtp, 0f)
        ceiling.setCeilingDbtp(-3f)
        assertEquals(-3f, ceiling.ceilingDbtp, 0f)

        val lookahead = NormalizationDsp(lookaheadMs = 0f, releaseMs = -5f)
        assertEquals(240, lookahead.lookaheadFrames)
        val config =
            NormalizationDspConfig(
                sampleRate = 44_100,
                channels = 1,
                gainDb = -3f,
                ceilingDbtp = -2f,
                lookaheadMs = 5f,
                releaseMs = 80f,
            )
        val fromConfig = NormalizationDsp(config)
        assertEquals(44_100, fromConfig.sampleRate)
        assertEquals(1, fromConfig.channels)
        assertEquals(-3f, fromConfig.gainDb, 0f)
        assertEquals(-2f, fromConfig.ceilingDbtp, 0f)
        val frames = 500
        val input = sineInput(frames, 44_100, 1, 0.2f)
        val output = renderChunked(fromConfig, input, frames, { 10 })
        assertAllFiniteAndBounded(output, fromConfig.thresholdLinear)

        val empty = NormalizationDsp()
        assertTrue(empty.processInterleaved(FloatArray(0), 0, endOfStream = true).isEmpty())
        assertTrue(empty.drain().isEmpty())
    }

    @Test
    fun zeroLengthProcessIsSafe() {
        val dsp = NormalizationDsp(channels = 2)
        assertTrue(dsp.processInterleaved(FloatArray(0), 0).isEmpty())
        assertTrue(dsp.processInterleaved(FloatArray(10), 0).isEmpty())
        assertTrue(dsp.processInterleaved(FloatArray(0), 10, endOfStream = false).isEmpty())
        assertTrue(dsp.drain().isEmpty())
    }
    @Test
    fun limiterDisabledBypassesUnchangedWithZeroLatencyAndNoClamp() {
        val sampleRate = 48_000
        val channels = 2
        val frames = 600
        val input = FloatArray(frames * channels)
        for (i in input.indices) {
            input[i] = if (i % 2 == 0) 4f else -4f
        }
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                limiterEnabled = false,
            )
        assertTrue(!dsp.limiterEnabled)
        assertEquals(0, dsp.latencyFrames)
        assertEquals(240, dsp.lookaheadFrames)
        val output = dsp.processInterleaved(input.copyOf(), frames)
        assertEquals(frames * channels, output.size)
        for (i in input.indices) assertEquals(input[i], output[i], 0f)
        assertEquals(0, dsp.bufferedFrames)
        assertTrue(dsp.drain().isEmpty())

        val config =
            NormalizationDspConfig(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                limiterEnabled = false,
            )
        val fromConfig = NormalizationDsp(config)
        assertTrue(!fromConfig.limiterEnabled)
        assertEquals(0, fromConfig.latencyFrames)
    }

    @Test
    fun disablingLimiterMidstreamFlushesPendingFramesAndReenablingRebuildsDelay() {
        val sampleRate = 48_000
        val channels = 1
        val frames = 1_000
        val input = sineInput(frames, sampleRate, channels, 0.1f, listOf(440.0))
        val dsp = NormalizationDsp(sampleRate = sampleRate, channels = channels)
        val first =
            dsp.processInterleaved(
                input.copyOfRange(0, 500 * channels),
                500,
            )
        assertEquals(500 - dsp.lookaheadFrames, first.size)
        assertEquals(dsp.lookaheadFrames, dsp.bufferedFrames)
        dsp.setLimiterEnabled(false)
        assertEquals(0, dsp.latencyFrames)
        val second =
            dsp.processInterleaved(
                input.copyOfRange(500 * channels, frames * channels),
                500,
            )
        // 240 flushed lookahead frames + 500 new bypass frames, no frames lost.
        assertEquals((dsp.lookaheadFrames + 500) * channels, second.size)
        val all = concat(listOf(first, second))
        assertEquals(frames * channels, all.size)
        for (i in input.indices) assertEquals(input[i], all[i], eps)
        assertEquals(0, dsp.bufferedFrames)
        assertTrue(dsp.drain().isEmpty())

        // Re-enabling starts a fresh lookahead window without losing frames.
        dsp.setLimiterEnabled(true)
        assertEquals(dsp.lookaheadFrames, dsp.latencyFrames)
        val third =
            dsp.processInterleaved(
                input.copyOfRange(0, 300 * channels),
                300,
            )
        assertEquals(300 - dsp.lookaheadFrames, third.size)
        val drained = dsp.drain()
        assertEquals(dsp.lookaheadFrames * channels, drained.size)
        val restored = concat(listOf(third, drained))
        for (i in 0 until 300) assertEquals(input[i], restored[i], eps)
    }

    @Test
    fun limiterDisabledStillAppliesLinearGainWithoutClamp() {
        val sampleRate = 48_000
        val channels = 1
        val frames = 2_400
        val input = sineInput(frames, sampleRate, channels, 0.8f, listOf(440.0))
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 6f,
                ceilingDbtp = -1f,
                limiterEnabled = false,
            )
        val output = dsp.processInterleaved(input.copyOf(), frames)
        assertEquals(frames, output.size)
        val linear = 10.0.pow(6.0 / 20.0).toFloat()
        assertTrue("bypass gain must not be clamped to limiter ceiling", peak(output) > 0.95f)
        for (i in input.indices) assertEquals(input[i] * linear, output[i], eps)
    }

    @Test
    fun limiterDisabledGainChangeRampsWithoutClicks() {
        val sampleRate = 48_000
        val channels = 1
        val frames = 24_000
        val input = sineInput(frames, sampleRate, channels, 0.2f, listOf(440.0))
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                limiterEnabled = false,
            )
        val half = frames / 2
        val first = dsp.processInterleaved(input.copyOfRange(0, half), half)
        dsp.setGainDb(6f)
        val second =
            dsp.processInterleaved(
                input.copyOfRange(half, frames),
                frames - half,
            )
        val output = concat(listOf(first, second))
        assertEquals(frames, output.size)
        var maxStep = 0f
        for (i in 1 until output.size) {
            val step = abs(output[i] - output[i - 1])
            if (step > maxStep) maxStep = step
        }
        assertTrue("bypass gain change must not click, max step $maxStep", maxStep < 0.05f)
        val boosted = 10.0.pow(6.0 / 20.0).toFloat()
        val rampFrames = (20.0 * sampleRate / 1000.0).toInt()
        for (i in half + rampFrames + 2 until frames - 10) {
            assertEquals(input[i] * boosted, output[i], 2e-3f)
        }
    }

    @Test
    fun equalizerPeakingResponsePreampAndTransparentOffMatchCurveSemantics() {
        val sampleRate = 48_000
        val channels = 1
        val frames = 48_000
        val input = sineInput(frames, sampleRate, channels, 0.1f, listOf(1_000.0))
        val skip = 4_000

        val dry =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                limiterEnabled = false,
            )
        val dryOut = dry.processInterleaved(input.copyOf(), frames)
        val dryRms = rms(dryOut.copyOfRange(skip, dryOut.size))

        val boosted =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                limiterEnabled = false,
            )
        boosted.setEqualizerCurve(
            EqualizerCurve(enabled = true, bands = listOf(EqBand(1_000, 6f)), preampDb = 0f)
        )
        val boostedOut = boosted.processInterleaved(input.copyOf(), frames)
        val boostedRms = rms(boostedOut.copyOfRange(skip, boostedOut.size))
        assertEquals(2.0, boostedRms / dryRms, 0.08)

        val attenuated =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                limiterEnabled = false,
            )
        attenuated.setEqualizerCurve(
            EqualizerCurve(enabled = true, bands = listOf(EqBand(1_000, 0f)), preampDb = -6f)
        )
        val attenuatedOut = attenuated.processInterleaved(input.copyOf(), frames)
        val attenuatedRms = rms(attenuatedOut.copyOfRange(skip, attenuatedOut.size))
        assertEquals(10.0.pow(-6.0 / 20.0), attenuatedRms / dryRms, 0.01)

        // Disabled/empty curves are exactly transparent in bypass mode.
        for (curve in listOf(
            EqualizerCurve.OFF,
            EqualizerCurve(enabled = true, bands = emptyList(), preampDb = -12f),
        )) {
            val transparent =
                NormalizationDsp(
                    sampleRate = sampleRate,
                    channels = channels,
                    limiterEnabled = false,
                )
            transparent.setEqualizerCurve(curve)
            val out = transparent.processInterleaved(input.copyOf(), frames)
            for (i in input.indices) assertEquals(input[i], out[i], 0f)
        }
    }

    @Test
    fun equalizerBoostRunsBeforeGainAndLimiterCeiling() {
        val sampleRate = 48_000
        val channels = 1
        val frames = 12_000
        val input = sineInput(frames, sampleRate, channels, 0.5f, listOf(1_000.0))
        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                ceilingDbtp = -1f,
                limiterEnabled = true,
            )
        // +12 dB at the tone frequency would produce ~2.0 peak without limiting.
        dsp.setEqualizerCurve(
            EqualizerCurve(enabled = true, bands = listOf(EqBand(1_000, 12f)), preampDb = 0f)
        )
        val output = renderChunked(dsp, input, frames, { 257 })
        assertEquals(frames, output.size)
        assertAllFiniteAndBounded(output, dsp.thresholdLinear)
        val ceilingLinear = 10.0.pow(-1.0 / 20.0)
        assertTrue(estimate4xTruePeak(output) <= ceilingLinear + 1e-4)
        assertTrue("EQ boost must still produce audible output", rms(output) > 0.2)
    }

    @Test
    fun equalizerChunkInvarianceAndResetMatchFreshState() {
        val sampleRate = 44_100
        val channels = 2
        val frames = 4_097
        val input = sineInput(frames, sampleRate, channels, 0.2f, listOf(440.0, 880.0))
        val curve =
            EqualizerCurve(
                enabled = true,
                bands = listOf(EqBand(440, 6f), EqBand(2_000, -3f)),
                preampDb = -2f,
            )
        val config =
            NormalizationDspConfig(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 3f,
                ceilingDbtp = -2f,
                limiterEnabled = true,
            )
        val single =
            NormalizationDsp(config).also { it.setEqualizerCurve(curve) }
                .processInterleaved(input.copyOf(), frames, endOfStream = true)
        assertEquals(frames * channels, single.size)
        val chunkedDsp = NormalizationDsp(config).also { it.setEqualizerCurve(curve) }
        val chunked = renderChunked(chunkedDsp, input, frames, { i -> listOf(1, 7, 64, 333, 17)[i % 5] })
        assertEquals(single.size, chunked.size)
        for (i in single.indices) {
            assertEquals("EQ chunk boundary sample $i differs", single[i], chunked[i], eps)
        }

        val bypassConfig =
            NormalizationDspConfig(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                limiterEnabled = false,
            )
        val reused = NormalizationDsp(bypassConfig).also { it.setEqualizerCurve(curve) }
        val loud = FloatArray(1_000 * channels) { i -> if (i % 2 == 0) 0.9f else -0.9f }
        reused.processInterleaved(loud, 1_000)
        reused.reset()
        val afterReset = reused.processInterleaved(input.copyOf(), frames)
        val fresh =
            NormalizationDsp(bypassConfig).also { it.setEqualizerCurve(curve) }
                .processInterleaved(input.copyOf(), frames)
        assertEquals(fresh.size, afterReset.size)
        for (i in fresh.indices) assertEquals(fresh[i], afterReset[i], eps)
    }

    @Test
    fun truePeakLimiterDetectsInterSamplePeaksOnHighFrequencyTone() {
        val sampleRate = 48_000
        val channels = 1
        val frames = 4_800
        // 12 kHz at fs/4 with 45 deg phase: sample peaks are only ~0.636 while the
        // inter-sample true peak reaches ~0.9, above the -1 dBTP ceiling (~0.891).
        val input = FloatArray(frames) { i ->
            (0.9 * sin(2.0 * PI * 12_000.0 * i / sampleRate + PI / 4.0)).toFloat()
        }
        assertTrue(peak(input) < 0.7f)
        assertTrue(estimate4xTruePeak(input) > 0.88f)

        val dsp =
            NormalizationDsp(
                sampleRate = sampleRate,
                channels = channels,
                gainDb = 0f,
                ceilingDbtp = -1f,
                lookaheadMs = 5f,
            )
        val output = renderChunked(dsp, input, frames, { 211 })
        assertEquals(frames, output.size)
        assertAllFiniteAndBounded(output, dsp.thresholdLinear)
        val ceilingLinear = 10.0.pow(-1.0 / 20.0)
        val estimated = estimate4xTruePeak(output)
        assertTrue(
            "estimated 4x true peak $estimated exceeds ceiling $ceilingLinear",
            estimated <= ceilingLinear + 1e-4,
        )
        assertTrue("limiter must actually reduce the inter-sample peak", estimated < 0.9f)
        assertTrue(rms(output) > 0.2)
    }

    private fun estimate4xTruePeak(samples: FloatArray): Double {
        if (samples.isEmpty()) return 0.0
        val offsets = intArrayOf(-3, -2, -1, 0, 1, 2, 3, 4)
        val weights =
            Array(3) { phase ->
                val frac = (phase + 1) / 4.0
                val raw = DoubleArray(offsets.size) { index ->
                    val distance = frac - offsets[index]
                    val sinc =
                        if (abs(distance) < 1e-9) 1.0
                        else sin(PI * distance) / (PI * distance)
                    val window =
                        if (abs(distance) < 4.0) 0.5 * (1.0 + cos(PI * distance / 4.0))
                        else 0.0
                    sinc * window
                }
                val sum = raw.sum()
                DoubleArray(raw.size) { raw[it] / sum }
            }
        var peak = 0.0
        fun sampleAt(index: Int): Double =
            if (index in samples.indices) samples[index].toDouble() else 0.0
        for (i in samples.indices) {
            val direct = abs(samples[i].toDouble())
            if (direct > peak) peak = direct
            for (phase in 0 until 3) {
                var sum = 0.0
                for (tap in offsets.indices) {
                    sum += sampleAt(i + offsets[tap]) * weights[phase][tap]
                }
                val magnitude = abs(sum)
                if (magnitude > peak) peak = magnitude
            }
        }
        return peak
    }
}
