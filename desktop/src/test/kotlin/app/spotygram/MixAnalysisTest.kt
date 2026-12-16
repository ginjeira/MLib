package app.spotygram

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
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

    private fun addToneBurst(
        data: FloatArray,
        sampleRate: Int,
        channels: Int,
        startMs: Double,
        amplitude: Double,
        durationMs: Double,
        decayMs: Double,
        toneHz: Double,
        useCosine: Boolean = false,
    ) {
        val totalFrames = data.size / channels
        val startFrame = (startMs * sampleRate / 1_000.0).roundToInt()
        val burstFrames = (durationMs * sampleRate / 1_000.0).roundToInt()
        val endFrame = (startFrame + burstFrames).coerceAtMost(totalFrames)
        var frame = startFrame.coerceAtLeast(0)
        while (frame < endFrame) {
            val localMs = (frame - startFrame) * 1_000.0 / sampleRate
            val envelope = exp(-localMs / decayMs)
            val wave =
                if (useCosine) {
                    cos(2.0 * PI * toneHz * localMs / 1_000.0)
                } else {
                    sin(2.0 * PI * toneHz * localMs / 1_000.0)
                }
            val sample = (amplitude * envelope * wave).toFloat()
            var channel = 0
            while (channel < channels) {
                val offset = frame * channels + channel
                data[offset] = (data[offset] + sample).coerceIn(-1f, 1f)
                channel++
            }
            frame++
        }
    }

    private fun addNoiseBurst(
        data: FloatArray,
        sampleRate: Int,
        channels: Int,
        startMs: Double,
        amplitude: Double,
        durationMs: Double,
        decayMs: Double,
        seed: Long,
        tonalHz: Double = 0.0,
    ) {
        val totalFrames = data.size / channels
        val startFrame = (startMs * sampleRate / 1_000.0).roundToInt()
        val burstFrames = (durationMs * sampleRate / 1_000.0).roundToInt()
        val endFrame = (startFrame + burstFrames).coerceAtMost(totalFrames)
        var state = seed
        var frame = startFrame.coerceAtLeast(0)
        while (frame < endFrame) {
            state = (state * 1_103_515_245L + 12_345L) and 0xFFFFFFFFL
            val noise = ((state ushr 8) and 0xFFFF).toDouble() / 32_768.0 - 1.0
            val localMs = (frame - startFrame) * 1_000.0 / sampleRate
            val envelope = exp(-localMs / decayMs)
            val tonal =
                if (tonalHz > 0.0) {
                    0.5 * sin(2.0 * PI * tonalHz * localMs / 1_000.0)
                } else {
                    0.0
                }
            val sample = (amplitude * envelope * (noise + tonal)).toFloat()
            var channel = 0
            while (channel < channels) {
                val offset = frame * channels + channel
                data[offset] = (data[offset] + sample).coerceIn(-1f, 1f)
                channel++
            }
            frame++
        }
    }

    private fun synthBandTrack(
        sampleRate: Int = 48_000,
        channels: Int = 1,
        bpm: Double = 124.0,
        durationMs: Int = 24_000,
        phaseMs: Double = 180.0,
        downbeatOffset: Int = 0,
        kickAmplitude: Double = 0.55,
        snareAmplitude: Double = 0.30,
        hatAmplitude: Double = 0.14,
        syncopated: Boolean = true,
        includeKick: Boolean = true,
        maxBeats: Int? = null,
        driftToBpm: Double? = null,
    ): FloatArray {
        val frames = (durationMs.toLong() * sampleRate / 1_000L).toInt()
        val data = FloatArray(frames * channels)
        var beat = 0
        var beatMs = phaseMs
        val startBpm = bpm
        val totalBeats = ((durationMs - phaseMs) * startBpm / 60_000.0).toInt() + 4
        while (beatMs < durationMs.toDouble() && (maxBeats == null || beat < maxBeats)) {
            val progress =
                if (driftToBpm != null) {
                    ((beatMs - phaseMs) / (durationMs - phaseMs).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
            val currentBpm =
                if (driftToBpm != null) startBpm + (driftToBpm - startBpm) * progress else startBpm
            val periodMs = 60_000.0 / currentBpm
            val group = beat % 4
            val accent = group == downbeatOffset
            if (includeKick) {
                val amplitude = kickAmplitude * if (accent) 1.35 else 1.0
                addToneBurst(
                    data,
                    sampleRate,
                    channels,
                    beatMs,
                    amplitude,
                    150.0,
                    55.0,
                    62.0,
                    useCosine = true,
                )
            }
            val snareGroup = (downbeatOffset + 1) % 4
            val snareGroup2 = (downbeatOffset + 3) % 4
            if (group == snareGroup || group == snareGroup2) {
                addNoiseBurst(
                    data,
                    sampleRate,
                    channels,
                    beatMs,
                    snareAmplitude,
                    130.0,
                    40.0,
                    0x1234L + beat * 17L,
                    tonalHz = 190.0,
                )
            }
            if (accent) {
                addNoiseBurst(
                    data,
                    sampleRate,
                    channels,
                    beatMs,
                    hatAmplitude * 1.4,
                    180.0,
                    90.0,
                    0x5678L + beat * 31L,
                    tonalHz = 6_200.0,
                )
            }
            if (syncopated) {
                addToneBurst(
                    data,
                    sampleRate,
                    channels,
                    beatMs + periodMs * 0.5,
                    hatAmplitude,
                    45.0,
                    14.0,
                    7_100.0,
                )
                if (beat % 2 == 1) {
                    addToneBurst(
                        data,
                        sampleRate,
                        channels,
                        beatMs + periodMs * 0.75,
                        hatAmplitude * 0.65,
                        35.0,
                        10.0,
                        8_300.0,
                    )
                }
                if (beat % 4 == 2) {
                    addToneBurst(
                        data,
                        sampleRate,
                        channels,
                        beatMs + periodMs * 0.25,
                        hatAmplitude * 0.65,
                        35.0,
                        10.0,
                        5_700.0,
                    )
                }
            }
            beatMs += periodMs
            beat++
        }
        return data
    }

    private fun synthSoftToneTrack(
        sampleRate: Int = 48_000,
        bpm: Double = 96.0,
        durationMs: Int = 18_000,
        phaseMs: Double = 140.0,
        amplitude: Double = 0.018,
        toneHz: Double = 440.0,
    ): FloatArray {
        val frames = (durationMs.toLong() * sampleRate / 1_000L).toInt()
        val data = FloatArray(frames)
        val periodMs = 60_000.0 / bpm
        var beat = 0
        while (true) {
            val beatMs = phaseMs + beat * periodMs
            if (beatMs >= durationMs) break
            val accent = beat % 4 == 0
            addToneBurst(
                data,
                sampleRate,
                1,
                beatMs,
                amplitude * if (accent) 1.5 else 1.0,
                170.0,
                80.0,
                if (accent) toneHz else toneHz * 0.75,
            )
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

    private fun gridTimeNear(
        analysis: TrackMixAnalysis,
        targetMs: Double,
    ): Double {
        val beats = ((targetMs - analysis.firstBeatMs) / analysis.beatPeriodMs).roundToInt()
        return analysis.firstBeatMs + beats * analysis.beatPeriodMs
    }

    @Test
    fun estimatesBpmAndPhaseForSteadyFourFourPulses() {
        val tempos = listOf(60.0, 80.0, 100.0, 120.0, 128.0, 140.0, 200.0)
        for (bpm in tempos) {
            val phaseMs = 220.0
            val data = synthTrack(bpm = bpm, phaseMs = phaseMs)
            val result = analyze(data)
            assertNotNull("expected analysis for $bpm BPM", result)
            val found = result!!
            assertEquals(MIX_ANALYSIS_VERSION, found.analysisVersion)
            assertEquals(MIX_ANALYSIS_PHRASE_BEATS, found.phraseBeats)
            assertEquals("bpm $bpm", bpm, found.bpm, 0.05)
            assertEquals(60_000.0 / found.bpm, found.beatPeriodMs, 1e-6)
            assertEquals(60_000.0 / bpm, found.beatPeriodMs, 0.5)
            assertTrue(
                "phase $phaseMs for $bpm got ${found.firstBeatMs}",
                abs(found.firstBeatMs - phaseMs) <= 6.0,
            )
            assertTrue(
                "downbeat $phaseMs for $bpm got ${found.firstDownbeatMs}",
                abs(found.firstDownbeatMs - phaseMs) <= 7.0,
            )
            assertTrue(
                "audible $phaseMs for $bpm got ${found.firstAudibleMs}",
                abs(found.firstAudibleMs - phaseMs) <= 10.0,
            )
            assertTrue(found.confidence >= 0.70f && found.confidence <= 1f)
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
            assertEquals(bpm, result.bpm, 0.1)
            assertTrue(abs(result.firstBeatMs - phaseMs) <= 8.0)
            val expectedDownbeat = phaseMs + offset * periodMs
            assertTrue(
                "offset $offset expected $expectedDownbeat got ${result.firstDownbeatMs}",
                abs(result.firstDownbeatMs - expectedDownbeat) <= 8.0,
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
        assertEquals(reference!!.bpm, rate44!!.bpm, 0.1)
        assertTrue(abs(reference.firstBeatMs - rate44.firstBeatMs) <= 8.0)
        assertTrue(abs(reference.energy - rate44.energy) <= 0.05f)

        val rate96 =
            analyze(synthTrack(sampleRate = 96_000, bpm = 120.0, phaseMs = 220.0), 96_000, 1)
        assertNotNull(rate96)
        assertEquals(120.0, rate96!!.bpm, 0.1)
        assertTrue(abs(rate96.firstBeatMs - 220.0) <= 8.0)

        val stereoData = synthTrack(channels = 2, bpm = 120.0, phaseMs = 0.0)
        val stereo = analyze(stereoData, 48_000, 2)
        assertNotNull(stereo)
        assertEquals(reference.bpm, stereo!!.bpm, 0.05)
        assertTrue(abs(reference.firstBeatMs - stereo.firstBeatMs) <= 5.0)
        assertTrue(abs(reference.energy - stereo.energy) <= 0.01f)

        val sixData = synthTrack(channels = 6, bpm = 120.0, phaseMs = 0.0)
        val six = analyze(sixData, 48_000, 6)
        assertNotNull(six)
        assertEquals(reference.bpm, six!!.bpm, 0.05)
        assertTrue(abs(reference.firstBeatMs - six.firstBeatMs) <= 5.0)
        assertTrue(abs(reference.energy - six.energy) <= 0.01f)
    }

    @Test
    fun longTracksKeepGridPhaseAtLateCue() {
        val bpm = 128.0
        val periodMs = 60_000.0 / bpm
        val phaseMs = 220.0
        val durationMs = 180_000
        val data = synthTrack(bpm = bpm, durationMs = durationMs, phaseMs = phaseMs)
        val started = System.nanoTime()
        val result = analyze(data)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertTrue("3 min analysis took ${elapsedMs}ms", elapsedMs < 15_000L)
        assertNotNull(result)
        val found = result!!
        assertEquals(MIX_ANALYSIS_VERSION, found.analysisVersion)
        assertEquals(durationMs.toLong(), found.durationMs)
        assertEquals(bpm, found.bpm, 0.02)
        assertTrue("first beat ${found.firstBeatMs}", abs(found.firstBeatMs - phaseMs) <= 8.0)
        assertTrue(
            "first downbeat ${found.firstDownbeatMs}",
            abs(found.firstDownbeatMs - phaseMs) <= 8.0,
        )
        val targetMs = 180_000.0
        val expectedCue = phaseMs + ((targetMs - phaseMs) / periodMs).roundToInt() * periodMs
        val actualCue = gridTimeNear(found, targetMs)
        assertTrue(
            "late cue expected $expectedCue got $actualCue",
            abs(actualCue - expectedCue) <= 10.0,
        )
    }

    @Test
    fun multibandFourFourHandlesKickSnareAndSyncopatedHats() {
        val bpm = 124.0
        val periodMs = 60_000.0 / bpm
        val phaseMs = 180.0
        for (offset in 0..3) {
            val data =
                synthBandTrack(
                    bpm = bpm,
                    durationMs = 28_000,
                    phaseMs = phaseMs,
                    downbeatOffset = offset,
                )
            val result = analyze(data)
            assertNotNull("offset $offset analysis null", result)
            val found = result!!
            assertEquals("offset $offset bpm", bpm, found.bpm, 0.2)
            assertTrue(
                "offset $offset phase ${found.firstBeatMs}",
                abs(found.firstBeatMs - phaseMs) <= 12.0,
            )
            val expectedDownbeat = phaseMs + offset * periodMs
            assertTrue(
                "offset $offset downbeat expected $expectedDownbeat got ${found.firstDownbeatMs}",
                abs(found.firstDownbeatMs - expectedDownbeat) <= 12.0,
            )
            assertTrue(found.confidence >= MIX_ANALYSIS_MIN_CONFIDENCE)
        }
    }

    @Test
    fun softSparseAndNonKickTracksRemainDetectable() {
        val softData =
            synthBandTrack(
                bpm = 112.0,
                durationMs = 24_000,
                phaseMs = 260.0,
                kickAmplitude = 0.02,
                snareAmplitude = 0.012,
                hatAmplitude = 0.006,
                maxBeats = 44,
            )
        val soft = analyze(softData)
        assertNotNull("soft track", soft)
        assertEquals(112.0, soft!!.bpm, 0.2)
        assertTrue(abs(soft.firstBeatMs - 260.0) <= 12.0)

        val sparseData =
            synthBandTrack(
                bpm = 90.0,
                durationMs = 20_000,
                phaseMs = 120.0,
                kickAmplitude = 0.03,
                snareAmplitude = 0.0,
                hatAmplitude = 0.0,
                syncopated = false,
                maxBeats = 28,
            )
        val sparse = analyze(sparseData)
        assertNotNull("sparse track", sparse)
        assertEquals(90.0, sparse!!.bpm, 0.2)
        assertTrue(abs(sparse.firstBeatMs - 120.0) <= 12.0)

        val toneData = synthSoftToneTrack()
        val tone = analyze(toneData)
        assertNotNull("non-kick tone track", tone)
        assertEquals(96.0, tone!!.bpm, 0.25)
        assertTrue("tone phase ${tone.firstBeatMs}", abs(tone.firstBeatMs - 140.0) <= 14.0)
        val periodMs = 60_000.0 / 96.0
        assertTrue(
            "tone downbeat ${tone.firstDownbeatMs}",
            abs(tone.firstDownbeatMs - 140.0) <= 14.0 ||
                abs(tone.firstDownbeatMs - (140.0 + periodMs)) <= 14.0 ||
                abs(tone.firstDownbeatMs - (140.0 + 2 * periodMs)) <= 14.0 ||
                abs(tone.firstDownbeatMs - (140.0 + 3 * periodMs)) <= 14.0,
        )
    }

    @Test
    fun tracksSlightTempoDriftAcrossLongTrack() {
        val startBpm = 120.0
        val endBpm = 120.4
        val durationMs = 90_000
        val phaseMs = 150.0
        val data =
            synthBandTrack(
                bpm = startBpm,
                driftToBpm = endBpm,
                durationMs = durationMs,
                phaseMs = phaseMs,
            )
        val result = analyze(data)
        assertNotNull(result)
        val found = result!!
        val midpointBpm = (startBpm + endBpm) / 2.0
        assertEquals(midpointBpm, found.bpm, 0.35)
        assertTrue(found.confidence >= MIX_ANALYSIS_MIN_CONFIDENCE)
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
        assertTrue(abs(sanitized!!.firstAudibleMs - 100L) <= 15L)
    }

    @Test
    fun ignoresLongLeadingAndTrailingSilenceForBeatActivity() {
        val sampleRate = 48_000
        val bpm = 120.0
        val periodMs = 60_000.0 / bpm
        val phaseMs = 65_220.0
        val durationMs = 80_000
        val data = FloatArray((durationMs.toLong() * sampleRate / 1_000L).toInt())
        var beat = 0
        while (true) {
            val beatMs = phaseMs + beat * periodMs
            if (beatMs >= 72_000.0) break
            val amplitude = if (beat % 4 == 0) 0.9 else 0.45
            addToneBurst(data, sampleRate, 1, beatMs, amplitude, 90.0, 35.0, 110.0)
            beat++
        }
        val result = analyze(data)
        assertNotNull(result)
        val found = result!!
        assertEquals(durationMs.toLong(), found.durationMs)
        assertEquals(bpm, found.bpm, 0.15)
        assertTrue(
            "first audible ${found.firstAudibleMs}",
            abs(found.firstAudibleMs - phaseMs) <= 20.0,
        )
        assertTrue("first beat ${found.firstBeatMs}", abs(found.firstBeatMs - 220.0) <= 15.0)
        val expectedDownbeat = phaseMs % (periodMs * MIX_ANALYSIS_BEATS_PER_BAR)
        assertTrue(
            "first downbeat ${found.firstDownbeatMs} expected $expectedDownbeat",
            abs(found.firstDownbeatMs - expectedDownbeat) <= 15.0,
        )
    }


    @Test
    fun antiPhaseStereoChannelsDoNotCancelBeatEnergy() {
        val mono = synthTrack(bpm = 120.0, phaseMs = 120.0)
        val anti = FloatArray(mono.size * 2)
        for (index in mono.indices) {
            anti[index * 2] = mono[index]
            anti[index * 2 + 1] = -mono[index]
        }
        val monoResult = analyze(mono, 48_000, 1)
        val antiResult = analyze(anti, 48_000, 2)
        assertNotNull("anti-phase stereo must not collapse to null", antiResult)
        assertNotNull(monoResult)
        monoResult!!
        antiResult!!
        assertEquals(monoResult.bpm, antiResult.bpm, 0.05)
        assertTrue(abs(monoResult.firstBeatMs - antiResult.firstBeatMs) <= 5.0)
        assertTrue(abs(monoResult.energy - antiResult.energy) <= 0.01f)
        assertTrue(antiResult.confidence >= MIX_ANALYSIS_MIN_CONFIDENCE)

        val chunked =
            analyzeChunked(
                anti,
                48_000,
                2,
                intArrayOf(1, 7, 113, 2_001, 9_973),
            )
        assertEquals(antiResult, chunked)

        val six = FloatArray(mono.size * 6)
        for (index in mono.indices) {
            for (channel in 0 until 6) {
                six[index * 6 + channel] = if (channel % 2 == 0) mono[index] else -mono[index]
            }
        }
        val sixResult = analyze(six, 48_000, 6)
        assertNotNull("anti-phase multichannel must remain detectable", sixResult)
        assertTrue(abs(monoResult.energy - sixResult!!.energy) <= 0.01f)
        assertEquals(monoResult.bpm, sixResult.bpm, 0.05)
    }

    @Test
    fun stereoChannelPowerImbalancePreservesMonoTimingAndPowerAverage() {
        val mono = synthTrack(bpm = 124.0, phaseMs = 180.0)
        val monoResult = analyze(mono, 48_000, 1)
        assertNotNull(monoResult)
        val stereo = FloatArray(mono.size * 2)
        for (index in mono.indices) {
            stereo[index * 2] = mono[index]
            stereo[index * 2 + 1] = mono[index] * 0.25f
        }
        val stereoResult = analyze(stereo, 48_000, 2)
        assertNotNull("unequal channel powers must still analyze", stereoResult)
        stereoResult!!
        assertEquals(monoResult!!.bpm, stereoResult.bpm, 0.05)
        assertTrue(abs(monoResult.firstBeatMs - stereoResult.firstBeatMs) <= 5.0)
        assertTrue(stereoResult.energy in 0f..1f)
        assertTrue(
            "expected averaged channel power to lower reported energy",
            stereoResult.energy < monoResult.energy,
        )
        assertTrue(abs(monoResult.energy - stereoResult.energy) <= 0.1f)

        val chunked =
            analyzeChunked(
                stereo,
                48_000,
                2,
                intArrayOf(3, 257, 4_096, 13, 1_027),
            )
        assertEquals(stereoResult, chunked)
    }

}
