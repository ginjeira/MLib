package app.spotygram

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessMeterTest {
    @Test
    fun stereoHalfAmplitudeMeasuresAboutMinusSixLufs() {
        val samples = sine(48_000, 2, 2.0, 1_000.0, 0.5)
        val result = analyze(48_000, 2, samples, 2.0)
        assertEquals(-6.02, result.lufs, 0.2)
        assertTrue(result.blockCount > 0)
        assertEquals(LOUDNESS_ANALYSIS_VERSION, result.analysisVersion)
    }

    @Test
    fun stereoTenthAmplitudeMeasuresAboutMinusTwentyLufs() {
        val samples = sine(48_000, 2, 2.0, 1_000.0, 0.1)
        val result = analyze(48_000, 2, samples, 2.0)
        assertEquals(-20.0, result.lufs, 0.2)
    }

    @Test
    fun silenceBlocksAreGatedOutOfIntegratedLoudness() {
        val sampleRate = 48_000
        val silence = FloatArray(sampleRate * 10 * 2)
        val tone = sine(sampleRate, 2, 10.0, 1_000.0, 0.1)
        val samples = silence + tone
        val result = analyze(sampleRate, 2, samples, 20.0)
        assertEquals(-20.0, result.lufs, 0.2)
        assertTrue(result.blockCount > 0)
    }

    @Test
    fun truePeakRecoversInterSamplePeak() {
        val samples = sine(48_000, 2, 1.0, 12_000.0, 1.0, PI / 4.0)
        val result = analyze(48_000, 2, samples, 1.0)
        assertEquals(0.0, result.truePeakDbtp, 0.3)
        assertEquals(-3.01, result.samplePeakDbfs, 0.3)
        assertTrue(result.truePeakDbtp > result.samplePeakDbfs)
    }

    @Test
    fun shortInputReturnsNegativeInfinityLufsButKeepsPeaks() {
        val samples = sine(48_000, 2, 0.1, 1_000.0, 0.5)
        val result = analyze(48_000, 2, samples, 0.1)
        assertEquals(Double.NEGATIVE_INFINITY, result.lufs, 0.0)
        assertEquals(0, result.blockCount)
        assertTrue(result.truePeakDbtp.isFinite())
        assertEquals(-6.02, result.samplePeakDbfs, 0.3)
    }

    @Test
    fun emptyInputHasNegativeInfinityPeaksAndLoudness() {
        val result = analyze(48_000, 2, FloatArray(0), 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, result.lufs, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, result.truePeakDbtp, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, result.samplePeakDbfs, 0.0)
        assertEquals(0, result.blockCount)
    }

    @Test
    fun fortyFourOneKilohertzMeasuresCorrectly() {
        val samples = sine(44_100, 2, 2.0, 1_000.0, 0.5)
        val result = analyze(44_100, 2, samples, 2.0)
        assertEquals(-6.02, result.lufs, 0.2)
        assertEquals(44_100, result.sampleRate)
    }

    @Test
    fun monoAndSixChannelLayoutsAreSupported() {
        val mono = analyze(48_000, 1, sine(48_000, 1, 2.0, 1_000.0, 0.5), 2.0)
        assertEquals(-9.03, mono.lufs, 0.2)

        val six = analyze(48_000, 6, sine(48_000, 6, 2.0, 1_000.0, 0.5), 2.0)
        assertTrue(six.lufs.isFinite())
        assertTrue(six.blockCount > 0)
        assertEquals(6, six.channels)
    }

    @Test
    fun unsupportedLayoutsAreRejectedExplicitly() {
        assertThrows(IllegalArgumentException::class.java) { LoudnessMeter(7_999, 2) }
        assertThrows(IllegalArgumentException::class.java) { LoudnessMeter(48_000, 3) }
    }

    @Test
    fun arbitrarySampleRatesAboveEightKilohertzAreSupported() {
        val samples96 = sine(96_000, 2, 2.0, 1_000.0, 0.5)
        val result = analyze(96_000, 2, samples96, 2.0)
        assertEquals(-6.02, result.lufs, 0.2)
        assertEquals(96_000, result.sampleRate)

        val result32 = analyze(32_000, 2, sine(32_000, 2, 2.0, 1_000.0, 0.5), 2.0)
        assertEquals(-6.02, result32.lufs, 0.2)
        assertEquals(32_000, result32.sampleRate)
    }

    @Test
    fun nonFiniteSamplesAreSanitizedToZero() {
        val samples = sine(48_000, 2, 2.0, 1_000.0, 0.5)
        samples[0] = Float.NaN
        samples[11] = Float.POSITIVE_INFINITY
        samples[23] = Float.NEGATIVE_INFINITY
        val result = analyze(48_000, 2, samples, 2.0)
        assertTrue(result.lufs.isFinite())
        assertEquals(-6.02, result.lufs, 0.3)
        assertTrue(result.truePeakDbtp.isFinite())
        assertTrue(result.samplePeakDbfs.isFinite())
        assertEquals(-6.02, result.samplePeakDbfs, 0.3)

        val poisoned = FloatArray(48_000 * 2) { index ->
            when (index % 3) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                else -> Float.NEGATIVE_INFINITY
            }
        }
        val silent = analyze(48_000, 2, poisoned, 1.0)
        assertEquals(Double.NEGATIVE_INFINITY, silent.lufs, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, silent.truePeakDbtp, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, silent.samplePeakDbfs, 0.0)
    }

    @Test
    fun truePeakTailFlushIncludesFinalFractionalPhases() {
        val meter = LoudnessMeter(48_000, 1)
        meter.accept(floatArrayOf(1.0f, -1.0f), 2)
        val result = meter.finish()
        assertEquals(0.0, result.samplePeakDbfs, 0.001)
        // The final sample's fractional interpolation phases must be evaluated; dropping
        // them capped this alternating tail at the 0 dB sample peak.
        assertTrue(result.truePeakDbtp > 0.3)
        assertEquals(0.629, result.truePeakDbtp, 0.1)
    }

    private fun analyze(
        sampleRate: Int,
        channels: Int,
        samples: FloatArray,
        seconds: Double,
        chunkFrames: Int = 2048,
    ): LoudnessAnalysis {
        val meter = LoudnessMeter(sampleRate, channels)
        val totalFrames = (sampleRate * seconds).toInt()
        var frame = 0
        while (frame < totalFrames) {
            val count = minOf(chunkFrames, totalFrames - frame)
            val chunk = FloatArray(count * channels)
            System.arraycopy(samples, frame * channels, chunk, 0, count * channels)
            meter.accept(chunk, count)
            frame += count
        }
        return meter.finish()
    }

    private fun sine(
        sampleRate: Int,
        channels: Int,
        seconds: Double,
        frequency: Double,
        amplitude: Double,
        phase: Double = 0.0,
    ): FloatArray {
        val frames = (sampleRate * seconds).toInt()
        val samples = FloatArray(frames * channels)
        var frame = 0
        while (frame < frames) {
            val value = (amplitude * sin(2.0 * PI * frequency * frame / sampleRate + phase)).toFloat()
            var channel = 0
            while (channel < channels) {
                samples[frame * channels + channel] = value
                channel++
            }
            frame++
        }
        return samples
    }
}
