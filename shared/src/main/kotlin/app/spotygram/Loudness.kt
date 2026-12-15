package app.spotygram

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** Version of the loudness/true-peak analysis contract in this file. */
const val LOUDNESS_ANALYSIS_VERSION = 2

/**
 * Result of a BS.1770-4 analysis.
 *
 * [lufs] is the gated integrated loudness in LUFS. It is
 * [Double.NEGATIVE_INFINITY] when no complete 400 ms block exists (input shorter than
 * one block) or when every block falls below the -70 LUFS absolute gate.
 *
 * [truePeakDbtp] and [samplePeakDbfs] are `-inf` for empty input or digital silence.
 * [blockCount] counts complete 400 ms blocks (100 ms hop, 75% overlap), including
 * blocks that are later removed by gating.
 */
data class LoudnessAnalysis(
    val lufs: Double,
    val truePeakDbtp: Double,
    val samplePeakDbfs: Double,
    val blockCount: Int,
    val sampleRate: Int,
    val channels: Int,
    val analysisVersion: Int = LOUDNESS_ANALYSIS_VERSION,
    val envelope: TrackEnvelopeSummary? = null,
    val mix: TrackMixAnalysis? = null,
)

/**
 * Streaming BS.1770-4 integrated loudness and true-peak meter.
 *
 * Supported sample rates are any rate at or above [LOUDNESS_MIN_SAMPLE_RATE] (8,000 Hz),
 * including 44,100/48,000/88,200/96,000/176,400/192,000 Hz. The exact BS.1770 44.1/48 kHz
 * coefficient sets are retained; all other rates derive the two K-weighting biquads from the
 * standard BS.1770 analog prototype so the meter never silently reuses 48 kHz coefficients.
 * Supported channel layouts are:
 *
 * - `1`: mono, weight 1.0
 * - `2`: L, R, weight 1.0 each
 * - `6`: L, R, C, LFE, Ls, Rs in WAVE order; LFE weight 0.0, Ls/Rs weight 1.41
 *
 * Any other channel count throws [IllegalArgumentException].
 *
 * K-weighting is applied as the two cascaded biquads from BS.1770-4. Block loudness
 * uses 400 ms blocks with a 100 ms hop. Gating is the absolute -70 LUFS gate followed
 * by a relative gate 10 LU below the absolute-gated mean.
 *
 * True peak uses 4x oversampling with a 129-tap Blackman-windowed sinc polyphase FIR.
 * It is measured on the raw input, not the K-weighted signal. Input boundaries are
 * zero-padded, so a deliberately abrupt start/end can show the usual filter transient.
 *
 * Non-finite input samples (NaN and +/-Infinity) are treated as zero so one bad PCM sample
 * cannot poison loudness energy or true-peak measurements.
 *
 * The meter is single-threaded. Call [accept] zero or more times, then [finish] exactly
 * once (additional calls return the cached result). No per-sample heap allocation is
 * performed on the hot path.
 */
class LoudnessMeter(val sampleRate: Int, val channels: Int) {
    init {
        require(sampleRate >= LOUDNESS_MIN_SAMPLE_RATE) {
            "Unsupported sample rate $sampleRate; LoudnessMeter supports rates >= $LOUDNESS_MIN_SAMPLE_RATE Hz"
        }
        require(channels == 1 || channels == 2 || channels == 6) {
            "Unsupported channel count $channels; LoudnessMeter supports 1, 2 and 6 channels"
        }
    }

    private val coefficients: KWeightingCoefficients = KWeightingCoefficients.forRate(sampleRate)
    private val channelWeights: DoubleArray = when (channels) {
        1 -> doubleArrayOf(1.0)
        2 -> doubleArrayOf(1.0, 1.0)
        else -> doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.41, 1.41)
    }

    private val blockFrames: Int = sampleRate * 4 / 10
    private val hopFrames: Int = sampleRate / 10

    private val preZ1 = DoubleArray(channels)
    private val preZ2 = DoubleArray(channels)
    private val rlbZ1 = DoubleArray(channels)
    private val rlbZ2 = DoubleArray(channels)

    private val energyRing = DoubleArray(blockFrames)
    private var energyRingIndex = 0
    private var energyRingSum = 0.0
    private var framesSeen = 0L

    private var blockEnergyCount = 0
    private var blockEnergies = DoubleArray(32)
    private val truePeak = TruePeakMeter(channels)

    private var finished = false
    private var cached: LoudnessAnalysis? = null

    /** Accepts [frames] interleaved frames from [samples]. */
    fun accept(samples: FloatArray, frames: Int) {
        check(!finished) { "LoudnessMeter.accept() called after finish()" }
        require(frames >= 0) { "frames must be non-negative" }
        require(samples.size >= frames * channels) {
            "samples array too short: need ${frames * channels}, have ${samples.size}"
        }
        var frame = 0
        while (frame < frames) {
            val base = frame * channels
            var weightedEnergy = 0.0
            var channel = 0
            while (channel < channels) {
                val raw = samples[base + channel]
                val input = if (raw.isFinite()) raw.toDouble() else 0.0
                val filtered = kWeight(channel, input)
                weightedEnergy += channelWeights[channel] * filtered * filtered
                channel++
            }
            truePeak.pushFrame(samples, base)
            pushFrameEnergy(weightedEnergy)
            frame++
        }
    }

    /** Completes the analysis. Repeated calls return the same result. */
    fun finish(): LoudnessAnalysis {
        cached?.let { return it }
        finished = true
        truePeak.flush()
        val integrated = gatedLoudness()
        val result = LoudnessAnalysis(
            lufs = integrated,
            truePeakDbtp = truePeak.truePeakDbtp,
            samplePeakDbfs = truePeak.samplePeakDbfs,
            blockCount = blockEnergyCount,
            sampleRate = sampleRate,
            channels = channels,
        )
        cached = result
        return result
    }

    private fun kWeight(channel: Int, input: Double): Double {
        val b = coefficients.preFilter
        var y = b.b0 * input + preZ1[channel]
        preZ1[channel] = b.b1 * input - b.a1 * y + preZ2[channel]
        preZ2[channel] = b.b2 * input - b.a2 * y

        val r = coefficients.rlbFilter
        val x = y
        y = r.b0 * x + rlbZ1[channel]
        rlbZ1[channel] = r.b1 * x - r.a1 * y + rlbZ2[channel]
        rlbZ2[channel] = r.b2 * x - r.a2 * y
        return y
    }

    private fun pushFrameEnergy(energy: Double) {
        energyRingSum += energy - energyRing[energyRingIndex]
        energyRing[energyRingIndex] = energy
        energyRingIndex++
        if (energyRingIndex == blockFrames) energyRingIndex = 0
        framesSeen++
        if (framesSeen >= blockFrames && (framesSeen - blockFrames) % hopFrames == 0L) {
            addBlockEnergy(energyRingSum / blockFrames)
        }
    }

    private fun addBlockEnergy(energy: Double) {
        if (blockEnergyCount == blockEnergies.size) {
            blockEnergies = blockEnergies.copyOf(blockEnergyCount * 2)
        }
        blockEnergies[blockEnergyCount++] = energy
    }

    private fun gatedLoudness(): Double {
        if (blockEnergyCount == 0) return Double.NEGATIVE_INFINITY

        var absoluteSum = 0.0
        var absoluteCount = 0
        var index = 0
        while (index < blockEnergyCount) {
            val energy = blockEnergies[index]
            if (energy > 0.0 && loudnessOf(energy) > ABSOLUTE_GATE_LUFS) {
                absoluteSum += energy
                absoluteCount++
            }
            index++
        }
        if (absoluteCount == 0) return Double.NEGATIVE_INFINITY

        val relativeThreshold = (absoluteSum / absoluteCount) * RELATIVE_GATE_FACTOR
        var gatedSum = 0.0
        var gatedCount = 0
        index = 0
        while (index < blockEnergyCount) {
            val energy = blockEnergies[index]
            if (energy > 0.0 &&
                loudnessOf(energy) > ABSOLUTE_GATE_LUFS &&
                energy > relativeThreshold
            ) {
                gatedSum += energy
                gatedCount++
            }
            index++
        }
        if (gatedCount == 0) return Double.NEGATIVE_INFINITY
        return LOUDNESS_OFFSET + 10.0 * log10(gatedSum / gatedCount)
    }

    private fun loudnessOf(energy: Double): Double =
        if (energy <= 0.0) Double.NEGATIVE_INFINITY else LOUDNESS_OFFSET + 10.0 * log10(energy)
}

private const val SUPPORTED_RATE_44K = 44_100
private const val SUPPORTED_RATE_48K = 48_000

/** Lowest sample rate supported by [LoudnessMeter]'s BS.1770 K-weighting derivation. */
const val LOUDNESS_MIN_SAMPLE_RATE = 8_000
private const val LOUDNESS_OFFSET = -0.691
private const val ABSOLUTE_GATE_LUFS = -70.0
private const val RELATIVE_GATE_FACTOR = 0.1

private data class BiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
)

private class KWeightingCoefficients(
    val preFilter: BiquadCoefficients,
    val rlbFilter: BiquadCoefficients,
) {
    companion object {
        fun forRate(sampleRate: Int): KWeightingCoefficients = when (sampleRate) {
            SUPPORTED_RATE_48K -> KWeightingCoefficients(
                preFilter = BiquadCoefficients(
                    1.53512485958697,
                    -2.69169618940638,
                    1.19839281085285,
                    -1.69065929318241,
                    0.73248077421585,
                ),
                rlbFilter = BiquadCoefficients(
                    1.0,
                    -2.0,
                    1.0,
                    -1.99004745483398,
                    0.99007225036621,
                ),
            )
            SUPPORTED_RATE_44K -> KWeightingCoefficients(
                preFilter = BiquadCoefficients(
                    1.53084123004921,
                    -2.65097999515473,
                    1.16907907992159,
                    -1.66365511325602,
                    0.71259542807323,
                ),
                rlbFilter = BiquadCoefficients(
                    1.0,
                    -2.0,
                    1.0,
                    -1.98916967362980,
                    0.98919903578704,
                ),
            )
            else -> {
                require(sampleRate >= LOUDNESS_MIN_SAMPLE_RATE) {
                    "Unsupported sample rate $sampleRate"
                }
                derived(sampleRate.toDouble())
            }
        }

        /**
         * Standard ITU-R BS.1770-4 analog prototype re-derived for an arbitrary sample rate:
         * the high-shelf pre-filter uses the 48 kHz reference parameters (f0, gain, Q) and the
         * RLB high-pass uses the reference 38.135 Hz / 0.500327 Q, both bilinear-transformed.
         */
        private fun derived(sampleRate: Double): KWeightingCoefficients {
            val k = kotlin.math.tan(PI * 1681.974450955533 / sampleRate)
            val vh = 10.0.pow(3.999843853973347 / 20.0)
            val vb = vh.pow(0.4996667741545416)
            val q = 0.7071752369554196
            val a0 = 1.0 + k / q + k * k
            val preFilter =
                BiquadCoefficients(
                    b0 = (vh + vb * k / q + k * k) / a0,
                    b1 = 2.0 * (k * k - vh) / a0,
                    b2 = (vh - vb * k / q + k * k) / a0,
                    a1 = 2.0 * (k * k - 1.0) / a0,
                    a2 = (1.0 - k / q + k * k) / a0,
                )
            val kr = kotlin.math.tan(PI * 38.13547087602444 / sampleRate)
            val qr = 0.5003270373238773
            val a0r = 1.0 + kr / qr + kr * kr
            val rlbFilter =
                BiquadCoefficients(
                    b0 = 1.0,
                    b1 = -2.0,
                    b2 = 1.0,
                    a1 = 2.0 * (kr * kr - 1.0) / a0r,
                    a2 = (1.0 - kr / qr + kr * kr) / a0r,
                )
            return KWeightingCoefficients(preFilter, rlbFilter)
        }
    }
}

/**
 * 4x true-peak oversampler. The FIR is a 129-tap Blackman-windowed sinc with its
 * cutoff at the input Nyquist frequency and gain normalized to the 4x upsampling factor.
 */
private class TruePeakMeter(private val channels: Int) {
    private val taps = TRUE_PEAK_TAPS
    private val tapCount = taps.size
    private val center = (tapCount - 1) / 2
    private val flushFrames = center / 4
    private val historySize = (tapCount - 1) / 4 + 2
    private val history = DoubleArray(channels * historySize)
    private var head = 0
    private var frameIndex = 0L

    private var peak = 0.0
    private var samplePeak = 0.0

    val truePeakDbtp: Double
        get() = if (peak > 0.0) 20.0 * log10(peak) else Double.NEGATIVE_INFINITY
    val samplePeakDbfs: Double
        get() = if (samplePeak > 0.0) 20.0 * log10(samplePeak) else Double.NEGATIVE_INFINITY

    fun pushFrame(samples: FloatArray, base: Int) {
        var channel = 0
        while (channel < channels) {
            val raw = samples[base + channel]
            val value = if (raw.isFinite()) raw.toDouble() else 0.0
            val magnitude = abs(value)
            history[channel * historySize + head] = value
            if (magnitude > samplePeak) samplePeak = magnitude
            channel++
        }
        computeOutputs(frameIndex, Long.MAX_VALUE)
        advance()
    }

    fun flush() {
        if (frameIndex == 0L) return
        // Include all four oversampled phases of the final sample (including the final
        // fractional phases), not only phase 0.
        val lastQuarter = (frameIndex - 1L) * 4L + 3L
        var flushed = 0
        while (flushed < flushFrames) {
            var channel = 0
            while (channel < channels) {
                history[channel * historySize + head] = 0.0
                channel++
            }
            computeOutputs(frameIndex, lastQuarter)
            advance()
            flushed++
        }
    }

    private fun advance() {
        frameIndex++
        head++
        if (head == historySize) head = 0
    }

    private fun computeOutputs(frame: Long, maxQuarter: Long) {
        val firstQuarter = frame * 4L - center
        var phase = 0
        while (phase < 4) {
            val quarter = firstQuarter + phase
            if (quarter in 0..maxQuarter) {
                var channel = 0
                while (channel < channels) {
                    val base = channel * historySize
                    var accumulator = 0.0
                    var tap = phase
                    var delay = 0
                    while (tap < tapCount) {
                        var index = head - delay
                        if (index < 0) index += historySize
                        accumulator += taps[tap] * history[base + index]
                        tap += 4
                        delay++
                    }
                    val magnitude = abs(accumulator)
                    if (magnitude > peak) peak = magnitude
                    channel++
                }
            }
            phase++
        }
    }
}

private val TRUE_PEAK_TAPS: DoubleArray = buildTruePeakTaps()

private fun buildTruePeakTaps(): DoubleArray {
    val count = 129
    val center = (count - 1) / 2
    val taps = DoubleArray(count)
    var sum = 0.0
    var index = 0
    while (index < count) {
        val offset = (index - center) / 4.0
        val sinc = if (abs(offset) < 1e-12) 1.0 else sin(PI * offset) / (PI * offset)
        val angle = 2.0 * PI * index / (count - 1)
        val window = 0.42 - 0.5 * cos(angle) + 0.08 * cos(2.0 * angle)
        taps[index] = sinc * window
        sum += taps[index]
        index++
    }
    val scale = 4.0 / sum
    index = 0
    while (index < count) {
        taps[index] *= scale
        index++
    }
    return taps
}
