package app.spotygram

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixAnalysisTest {
    private fun synthTrack(
        sampleRate: Int = 48_000,
        channels: Int = 1,
        bpm: Double = 120.0,
        durationMs: Int = 12_000,
        phaseMs: Double = 0.0,
        downbeatOffset: Int = 0,
        downbeatAmplitude: Double = 0.9,
        beatAmplitude: Double = 0.45,
        burstMs: Double = 90.0,
        decayMs: Double = 35.0,
        toneHz: Double = 110.0,
    ): FloatArray {
        val frames = (durationMs.toLong() * sampleRate / 1_000L).toInt()
        val data = FloatArray(frames * channels)
        val periodMs = 60_000.0 / bpm
        var beat = 0
        while (true) {
            val beatMs = phaseMs + beat * periodMs
            if (beatMs >= durationMs.toDouble()) break
            val amplitude =
                if (beat % 4 == downbeatOffset) downbeatAmplitude else beatAmplitude
            val startFrame = (beatMs * sampleRate / 1_000.0).roundToInt()
            val burstFrames = (burstMs * sampleRate / 1_000.0).roundToInt()
            val endFrame = (startFrame + burstFrames).coerceAtMost(frames)
            var frame = startFrame.coerceAtLeast(0)
            while (frame < endFrame) {
                val localMs = (frame - startFrame) * 1_000.0 / sampleRate
                val envelope = exp(-localMs / decayMs)
                val sample =
                    (amplitude * envelope * sin(2.0 * PI * toneHz * localMs / 1_000.0)).toFloat()
                var channel = 0
                while (channel < channels) {
                    data[frame * channels + channel] = sample
                    channel++
                }
                frame++
            }
            beat++
        }
        return data
    }

    private fun analyze(
        data: FloatArray,
        sampleRate: Int = 48_000,
        channels: Int = 1,
    ): TrackMixAnalysis? {
        val analyzer = MixAnalyzer(sampleRate, channels)
        analyzer.accept(data, data.size / channels)
        return analyzer.finish()
    }

    private fun analyzeChunked(
        data: FloatArray,
        sampleRate: Int,
        channels: Int,
        chunkFrames: IntArray,
    ): TrackMixAnalysis? {
        val analyzer = MixAnalyzer(sampleRate, channels)
        val totalFrames = data.size / channels
        var frameOffset = 0
        var index = 0
        while (frameOffset < totalFrames) {
            val frames = chunkFrames[index % chunkFrames.size].coerceAtMost(totalFrames - frameOffset)
            val chunk = FloatArray(frames * channels)
            System.arraycopy(
                data,
                frameOffset * channels,
                chunk,
                0,
                frames * channels,
            )
            analyzer.accept(chunk, frames)
            frameOffset += frames
            index++
        }
        return analyzer.finish()
    }

    @Test
    fun estimatesBpmAndPhaseForSteadyFourFourPulses() {
        val tempos = listOf(80.0, 100.0, 120.0, 128.0, 140.0)
        for (bpm in tempos) {
            val phaseMs = 220.0
            val data = synthTrack(bpm = bpm, phaseMs = phaseMs)
            val result = analyze(data)
            assertNotNull("expected analysis for $bpm BPM", result)
            val found = result!!
            assertEquals(MIX_ANALYSIS_VERSION, found.analysisVersion)
            assertEquals(MIX_ANALYSIS_PHRASE_BEATS, found.phraseBeats)
            assertEquals("bpm $bpm", bpm, found.bpm, 2.5)
            assertEquals(60_000.0 / found.bpm, found.beatPeriodMs, 1e-6)
            assertEquals(60_000.0 / bpm, found.beatPeriodMs, 25.0)
            assertTrue("phase $phaseMs for $bpm", abs(found.firstBeatMs - phaseMs) <= 55.0)
            assertTrue(
                "downbeat $phaseMs for $bpm",
                abs(found.firstDownbeatMs - phaseMs) <= 60.0,
            )
            assertTrue(abs(found.firstAudibleMs - phaseMs) <= 40.0)
            assertTrue(found.confidence in MIX_ANALYSIS_MIN_CONFIDENCE..1f)
            assertTrue(found.energy in 0f..1f)
            assertEquals(12_000L, found.durationMs)
        }
    }

    @Test
    fun detectsBarPhaseOffsetAndAnchorsDownbeat() {
        val bpm = 128.0
        val periodMs = 60_000.0 / bpm
        val phaseMs = 150.0
        for (offset in 0..3) {
            val data =
                synthTrack(
                    bpm = bpm,
                    durationMs = 14_000,
                    phaseMs = phaseMs,
                    downbeatOffset = offset,
                )
            val found = analyze(data)
            assertNotNull("offset $offset", found)
            val result = found!!
            assertEquals(bpm, result.bpm, 2.5)
            assertTrue(abs(result.firstBeatMs - phaseMs) <= 55.0)
            val expectedDownbeat = phaseMs + offset * periodMs
            assertTrue(
                "offset $offset expected $expectedDownbeat got ${result.firstDownbeatMs}",
                abs(result.firstDownbeatMs - expectedDownbeat) <= 60.0,
            )
        }
    }

    @Test
    fun chunkingSampleRatesAndChannelsAreStable() {
        val referenceData = synthTrack(sampleRate = 48_000, channels = 1, bpm = 120.0, phaseMs = 0.0)
        val reference = analyze(referenceData, 48_000, 1)
        assertNotNull(reference)

        val chunked =
            analyzeChunked(
                referenceData,
                48_000,
                1,
                intArrayOf(1, 13, 97, 441, 2_400, 7_777),
            )
        assertEquals(reference, chunked)

        val rate44 =
            analyze(synthTrack(sampleRate = 44_100, bpm = 120.0, phaseMs = 0.0), 44_100, 1)
        assertNotNull(rate44)
        assertEquals(reference!!.bpm, rate44!!.bpm, 1.0)
        assertTrue(abs(reference.firstBeatMs - rate44.firstBeatMs) <= 30.0)
        assertTrue(abs(reference.energy - rate44.energy) <= 0.1f)

        val stereoData = synthTrack(channels = 2, bpm = 120.0, phaseMs = 0.0)
        val stereo = analyze(stereoData, 48_000, 2)
        assertNotNull(stereo)
        assertEquals(reference.bpm, stereo!!.bpm, 0.5)
        assertTrue(abs(reference.firstBeatMs - stereo.firstBeatMs) <= 20.0)
        assertTrue(abs(reference.energy - stereo.energy) <= 0.01f)

        val sixData = synthTrack(channels = 6, bpm = 120.0, phaseMs = 0.0)
        val six = analyze(sixData, 48_000, 6)
        assertNotNull(six)
        assertEquals(reference.bpm, six!!.bpm, 0.5)
        assertTrue(abs(reference.firstBeatMs - six.firstBeatMs) <= 20.0)
        assertTrue(abs(reference.energy - six.energy) <= 0.01f)
    }

    @Test
    fun silenceShortNoiseAndNoBeatReturnNullSafely() {
        val silence = FloatArray(48_000 * 12)
        assertNull(analyze(silence))

        val short = synthTrack(bpm = 120.0, durationMs = 7_000)
        assertNull(analyze(short))

        val noise = FloatArray(48_000 * 12)
        var state = 0x12345678L
        for (index in noise.indices) {
            state = (state * 1_103_515_245L + 12_345L) and 0xFFFFFFFFL
            noise[index] = (((state ushr 8) and 0xFFFF).toFloat() / 32_768f - 1f) * 0.4f
        }
        assertNull(analyze(noise))

        val steady = FloatArray(48_000 * 12)
        for (frame in steady.indices) {
            steady[frame] =
                (0.5 * sin(2.0 * PI * 440.0 * frame / 48_000.0)).toFloat()
        }
        assertNull(analyze(steady))

        val nonFinite = FloatArray(48_000 * 12)
        for (index in nonFinite.indices) {
            nonFinite[index] =
                when (index % 3) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    else -> Float.NEGATIVE_INFINITY
                }
        }
        assertNull(analyze(nonFinite))
    }

    @Test
    fun handlesInvalidInputsAndDoubleFinishWithoutThrowing() {
        for (analyzer in listOf(
            MixAnalyzer(0, 2),
            MixAnalyzer(-48_000, 1),
            MixAnalyzer(48_000, 0),
            MixAnalyzer(48_000, -2),
        )) {
            analyzer.accept(FloatArray(64), 32)
            assertNull(analyzer.finish())
            assertNull(analyzer.finish())
            analyzer.accept(FloatArray(64), 32)
        }

        val empty = MixAnalyzer(48_000, 2)
        empty.accept(FloatArray(0), 0)
        empty.accept(FloatArray(0), 100)
        empty.accept(FloatArray(10), -5)
        empty.accept(FloatArray(3), 100)
        assertNull(empty.finish())
        assertNull(empty.finish())
        empty.accept(FloatArray(100), 100)

        val data = synthTrack(bpm = 100.0, phaseMs = 0.0)
        val analyzer = MixAnalyzer(48_000, 1)
        analyzer.accept(data, data.size)
        val first = analyzer.finish()
        val second = analyzer.finish()
        assertNotNull(first)
        assertEquals(first, second)
    }

    @Test
    fun sanitizesNonFiniteSamplesInLeadingSilence() {
        val data = synthTrack(bpm = 120.0, phaseMs = 100.0)
        val leadingFrames = (100L * 48_000 / 1_000L).toInt()
        for (frame in 0 until leadingFrames) {
            data[frame] =
                when (frame % 3) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    else -> Float.NEGATIVE_INFINITY
                }
        }
        val sanitized = analyze(data)
        val reference = analyze(synthTrack(bpm = 120.0, phaseMs = 100.0))
        assertNotNull(sanitized)
        assertEquals(reference, sanitized)
        assertTrue(abs(sanitized!!.firstAudibleMs - 100L) <= 20L)
    }

    @Test
    fun performanceStaysBoundedForLongInput() {
        val data = synthTrack(bpm = 124.0, durationMs = 30_000, phaseMs = 123.0)
        val started = System.nanoTime()
        val result = analyze(data)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertNotNull(result)
        assertEquals(124.0, result!!.bpm, 2.5)
        assertEquals(30_000L, result.durationMs)
        assertTrue("analysis took ${elapsedMs}ms", elapsedMs < 10_000L)
    }
}
