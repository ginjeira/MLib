package app.spotygram

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Safety margin kept below the configured ceiling. The limiter uses a 4x oversampled
 * inter-sample peak estimate and applies this margin so quantisation/estimator differences
 * cannot push the reconstructed true peak above the requested ceiling.
 */
const val NORMALIZATION_LIMITER_SAFETY_MARGIN_DB = 0.25f

/** Configuration for [NormalizationDsp]. Invalid values are sanitized by the processor. */
data class NormalizationDspConfig(
    val sampleRate: Int = 48_000,
    val channels: Int = 2,
    val gainDb: Float = 0f,
    val ceilingDbtp: Float = -1f,
    val lookaheadMs: Float = 5f,
    val releaseMs: Float = 80f,
    val limiterEnabled: Boolean = true,
)

private const val DEFAULT_SAMPLE_RATE = 48_000
private const val DEFAULT_CHANNELS = 2
private const val DEFAULT_CEILING_DBTP = -1f
private const val DEFAULT_LOOKAHEAD_MS = 5f
private const val DEFAULT_RELEASE_MS = 80f
private const val MAX_SAMPLE_RATE = 384_000
private const val MAX_CHANNELS = 32
private const val MIN_GAIN_DB = -80f
private const val MAX_GAIN_DB = 24f
private const val MIN_CEILING_DBTP = -60f
private const val MAX_CEILING_DBTP = 0f
private const val MIN_LOOKAHEAD_MS = 0.1f
private const val MAX_LOOKAHEAD_MS = 50f
private const val MIN_RELEASE_MS = 1f
private const val MAX_RELEASE_MS = 2000f
private const val DSP_GAIN_RAMP_MS = 20.0
private const val MAX_SAMPLE_MAGNITUDE = 1.0e30
private const val TRUE_PEAK_HISTORY = 12
private const val TRUE_PEAK_DELAY_FRAMES = 6
private const val TRUE_PEAK_PHASES = 3
private const val EQ_Q = 1.0

/**
 * Pure, deterministic streaming normalizer for interleaved float PCM.
 *
 * Signal order per frame/channel is: optional peaking-biquad equalizer (curve from
 * [EqualizerCurve], Q=1 bands plus preamp) -> linked linear gain -> linked lookahead
 * true-peak limiter. The limiter is therefore always the last stage before the caller's
 * output stage, so positive EQ boost cannot bypass the ceiling.
 *
 * The limiter delays audio by [lookaheadFrames] frames so it can anticipate sudden peaks.
 * Its detector estimates inter-sample peaks with a 4x oversampled windowed-sinc kernel per
 * channel (using neighbouring samples across chunk boundaries and a 6-frame detection
 * lookahead, 12-tap Hann-windowed sinc at 4x) and enforces the ceiling minus [NORMALIZATION_LIMITER_SAFETY_MARGIN_DB]. The
 * estimate is a robust 4x true-peak approximation rather than an infinitely oversampled
 * theorem: content close to Nyquist can still have residual sub-sample peaks beyond the
 * estimator, which the safety margin covers for normal programme material.
 *
 * When [limiterEnabled] is false and gain is 0 dB with no buffered lookahead frames, PCM is
 * passed through unchanged with no clamping and zero latency (including EQ when configured,
 * which is causal and zero-latency). With a non-zero gain the linear gain is still applied
 * without limiter/clamping. Toggling the limiter off mid-stream first flushes any pending
 * lookahead frames in order (so no frames are lost or reordered); toggling it back on starts
 * a fresh lookahead window from the next frame. [processInterleaved] may therefore return
 * more frames than the input chunk on the single transition call that flushes the delay.
 *
 * [setGainDb], [setCeilingDbtp], [setLimiterEnabled] and [setEqualizerCurve] are safe to call
 * from another thread. Gain changes are ramped over a short window to avoid clicks; ceiling
 * changes are picked up on the next processed chunk; equalizer changes reset the biquad
 * states on the audio thread to avoid stale ringing while preserving chunk continuity and
 * total frame count. Processing itself must be called from one audio thread at a time.
 *
 * The processor contains no Android, database or native dependencies. It is intended to be
 * wrapped by an Android `AudioProcessor` (which can report [latencyFrames] and buffer the
 * initial lookahead delay). The policy allows at most +6 dB extra boost above the static
 * true-peak cap ([LIMITER_HEADROOM_DB]); this processor's ceiling protection assumes that
 * bounded headroom when the limiter is enabled.
 */
class NormalizationDsp(
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
    channels: Int = DEFAULT_CHANNELS,
    gainDb: Float = 0f,
    ceilingDbtp: Float = DEFAULT_CEILING_DBTP,
    lookaheadMs: Float = DEFAULT_LOOKAHEAD_MS,
    releaseMs: Float = DEFAULT_RELEASE_MS,
    limiterEnabled: Boolean = true,
) {
    constructor(config: NormalizationDspConfig) : this(
        sampleRate = config.sampleRate,
        channels = config.channels,
        gainDb = config.gainDb,
        ceilingDbtp = config.ceilingDbtp,
        lookaheadMs = config.lookaheadMs,
        releaseMs = config.releaseMs,
        limiterEnabled = config.limiterEnabled,
    )

    val sampleRate: Int =
        if (sampleRate in 1..MAX_SAMPLE_RATE) sampleRate else DEFAULT_SAMPLE_RATE
    val channels: Int =
        if (channels in 1..MAX_CHANNELS) channels else DEFAULT_CHANNELS
    private val sanitizedLookaheadMs: Float =
        if (lookaheadMs.isFinite() && lookaheadMs > 0f) {
            lookaheadMs.coerceIn(MIN_LOOKAHEAD_MS, MAX_LOOKAHEAD_MS)
        } else {
            DEFAULT_LOOKAHEAD_MS
        }
    private val sanitizedReleaseMs: Float =
        if (releaseMs.isFinite() && releaseMs > 0f) {
            releaseMs.coerceIn(MIN_RELEASE_MS, MAX_RELEASE_MS)
        } else {
            DEFAULT_RELEASE_MS
        }

    /** Lookahead delay in frames; also the maximum processor latency reported to callers. */
    val lookaheadFrames: Int =
        (sanitizedLookaheadMs.toDouble() * this.sampleRate / 1000.0).roundToInt().coerceAtLeast(1)

    /** Effective latency: zero while bypassed, [lookaheadFrames] while the limiter is enabled. */
    val latencyFrames: Int
        get() = if (targetLimiterEnabled) lookaheadFrames else 0

    @Volatile
    private var targetGainDb: Float = sanitizeGainDb(gainDb)

    @Volatile
    private var targetCeilingDbtp: Float = sanitizeCeilingDbtp(ceilingDbtp)

    @Volatile
    private var targetLimiterEnabled: Boolean = limiterEnabled

    val gainDb: Float
        get() = targetGainDb

    val ceilingDbtp: Float
        get() = targetCeilingDbtp

    val limiterEnabled: Boolean
        get() = targetLimiterEnabled

    /** Linear sample-peak threshold enforced by the limiter (ceiling minus safety margin). */
    val thresholdLinear: Float
        get() = linearThresholdFor(targetCeilingDbtp).toFloat()

    /** Frames still waiting in the lookahead delay line. */
    val bufferedFrames: Int
        get() = delayCount

    private val delayCapacity = lookaheadFrames + 1
    private val delayBuffer = FloatArray(delayCapacity * this.channels)
    private var delayHead = 0
    private var delayCount = 0
    private var limiterWasDisabled = !targetLimiterEnabled

    private val releaseCoefficient: Double =
        exp(-1.0 / (sanitizedReleaseMs.toDouble() * this.sampleRate / 1000.0))

    private val dequeCapacity = lookaheadFrames + 2
    private val dequeIndex = LongArray(dequeCapacity)
    private val dequeValue = DoubleArray(dequeCapacity)
    private var dequeHead = 0
    private var dequeSize = 0

    private val mRing = DoubleArray(lookaheadFrames)
    private var mRingPos = 0
    private var mCount = 0
    private var mSum = 0.0

    private var rState = 1.0
    private var frameIndex = 0L

    private var appliedTargetGainDb: Float = targetGainDb
    private var currentGainDb: Double = targetGainDb.toDouble()
    private var currentLinearGain: Double = dbToLinear(currentGainDb)
    private var rampRemainingFrames = 0
    private var rampStepDb = 0.0
    private var rampMultiplier = 1.0
    private var hasProcessedAnyFrame = false

    // True-peak detector history: the last TRUE_PEAK_HISTORY gained frames per channel.
    private val tpHistory = FloatArray(TRUE_PEAK_HISTORY * this.channels)
    private val tpDelay: Int = minOf(TRUE_PEAK_DELAY_FRAMES, lookaheadFrames).coerceAtLeast(1)
    private val tpOffsets: IntArray =
        IntArray(TRUE_PEAK_HISTORY) { it + (tpDelay - (TRUE_PEAK_HISTORY - 1)) }
    private val tpWeights: Array<DoubleArray> = buildTruePeakWeights(tpOffsets)

    // Equalizer state. The requested config is immutable and published atomically; the audio
    // thread owns all mutable biquad state.
    private class EqualizerConfig(
        val active: Boolean,
        val preampLinear: Double,
        val bands: Int,
        val b0: DoubleArray,
        val b1: DoubleArray,
        val b2: DoubleArray,
        val a1: DoubleArray,
        val a2: DoubleArray,
    ) {
        companion object {
            val OFF =
                EqualizerConfig(
                    active = false,
                    preampLinear = 1.0,
                    bands = 0,
                    b0 = DoubleArray(0),
                    b1 = DoubleArray(0),
                    b2 = DoubleArray(0),
                    a1 = DoubleArray(0),
                    a2 = DoubleArray(0),
                )
        }
    }

    @Volatile
    private var requestedEqualizer: EqualizerConfig = EqualizerConfig.OFF
    private var appliedEqualizer: EqualizerConfig = EqualizerConfig.OFF
    private var eqZ1 = DoubleArray(0)
    private var eqZ2 = DoubleArray(0)
    private var eqActive = false
    private var eqBands = 0
    private var eqPreampLinear = 1.0
    private var eqB0 = DoubleArray(0)
    private var eqB1 = DoubleArray(0)
    private var eqB2 = DoubleArray(0)
    private var eqA1 = DoubleArray(0)
    private var eqA2 = DoubleArray(0)

    /** Updates the target linear gain, ramping smoothly if audio is already streaming. */
    fun setGainDb(value: Float) {
        targetGainDb = sanitizeGainDb(value)
    }

    /** Updates the true-peak ceiling in dBTP. Invalid values fall back to -1 dBTP. */
    fun setCeilingDbtp(value: Float) {
        targetCeilingDbtp = sanitizeCeilingDbtp(value)
    }

    /**
     * Enables or bypasses the limiter. Disabling flushes any pending lookahead frames on the
     * next process/drain call in order; enabling starts a new lookahead window.
     */
    fun setLimiterEnabled(value: Boolean) {
        targetLimiterEnabled = value
    }

    /** Replaces the equalizer curve atomically; filter states reset on the next process call. */
    @Synchronized
    fun setEqualizerCurve(curve: EqualizerCurve) {
        requestedEqualizer = buildEqualizerConfig(curve)
    }

    /**
     * Processes interleaved PCM. Returns available interleaved frames, which may be fewer
     * than [frames] while the lookahead window is filling. If [endOfStream] is true, the
     * remaining delayed frames are included in the returned array. On the single chunk where
     * the limiter is switched off with pending delay, the flushed frames are prepended.
     */
    fun processInterleaved(
        samples: FloatArray,
        frames: Int = samples.size / channels,
        endOfStream: Boolean = false,
    ): FloatArray {
        val availableFrames = samples.size / channels
        val usableFrames =
            when {
                frames <= 0 || availableFrames <= 0 -> 0
                frames > availableFrames -> availableFrames
                else -> frames
            }
        syncEqualizer()
        if (!targetLimiterEnabled) {
            var flushed: FloatArray? = null
            if (!limiterWasDisabled || delayCount > 0) {
                if (delayCount > 0) flushed = flushDelayBypass()
                resetLimiterState()
                limiterWasDisabled = true
            }
            val bypass =
                if (usableFrames > 0) processBypassChunk(samples, usableFrames) else FloatArray(0)
            return combine(flushed, bypass)
        }
        if (limiterWasDisabled) {
            resetLimiterState()
            limiterWasDisabled = false
        }
        val threshold = linearThresholdFor(targetCeilingDbtp)
        val out = FloatArray(usableFrames * channels)
        val produced =
            if (usableFrames > 0) {
                processChunk(samples, usableFrames, threshold, out)
            } else {
                0
            }
        val realOut =
            if (produced == usableFrames) out else out.copyOf(produced * channels)
        if (!endOfStream) return realOut
        val drained = drain()
        return combine(realOut, drained)
    }

    /** Alias for [processInterleaved]. */
    fun process(
        samples: FloatArray,
        frames: Int = samples.size / channels,
        endOfStream: Boolean = false,
    ): FloatArray = processInterleaved(samples, frames, endOfStream)

    /** Alias for [drain]: flushes all delayed frames. */
    fun flush(): FloatArray = drain()

    /** Flushes all delayed frames, advancing the limiter with virtual silence. */
    fun drain(): FloatArray {
        if (!targetLimiterEnabled) {
            var out = FloatArray(0)
            if (delayCount > 0) out = flushDelayBypass()
            if (!limiterWasDisabled || delayCount > 0) {
                resetLimiterState()
                limiterWasDisabled = true
            }
            return out
        }
        if (limiterWasDisabled) {
            resetLimiterState()
            limiterWasDisabled = false
        }
        if (delayCount == 0) return FloatArray(0)
        val remaining = delayCount
        val out = FloatArray(remaining * channels)
        val threshold = linearThresholdFor(targetCeilingDbtp)
        var written = 0
        while (delayCount > 0) {
            val t = frameIndex
            pushTruePeakFrame(t, null)
            val segmentPeak = if (t >= tpDelay) truePeakForSegment(t) else 0.0
            val desired = desiredGain(segmentPeak, threshold)
            updateEnvelope(t, desired)
            if (t >= lookaheadFrames) {
                val g = advanceOutputGain()
                emitDelayedFrame(g, threshold, out, written * channels)
                written++
            }
            frameIndex++
        }
        return if (written == remaining) out else out.copyOf(written * channels)
    }

    /** Clears delay, limiter, filter and ramp state. Configured targets/curve are preserved. */
    fun reset() {
        resetLimiterState()
        limiterWasDisabled = !targetLimiterEnabled
        appliedTargetGainDb = targetGainDb
        currentGainDb = targetGainDb.toDouble()
        currentLinearGain = dbToLinear(currentGainDb)
        rampRemainingFrames = 0
        rampStepDb = 0.0
        rampMultiplier = 1.0
        hasProcessedAnyFrame = false
        eqZ1.fill(0.0)
        eqZ2.fill(0.0)
    }

    private fun resetLimiterState() {
        delayBuffer.fill(0f)
        delayHead = 0
        delayCount = 0
        dequeHead = 0
        dequeSize = 0
        mRing.fill(0.0)
        mRingPos = 0
        mCount = 0
        mSum = 0.0
        rState = 1.0
        frameIndex = 0L
        tpHistory.fill(0f)
    }

    private fun processBypassChunk(samples: FloatArray, frames: Int): FloatArray {
        val out = FloatArray(frames * channels)
        syncGainRamp(targetGainDb)
        if (
            !eqActive &&
                targetGainDb == 0f &&
                rampRemainingFrames == 0 &&
                currentGainDb == 0.0 &&
                currentLinearGain == 1.0
        ) {
            System.arraycopy(samples, 0, out, 0, out.size)
            hasProcessedAnyFrame = true
            return out
        }
        var inputBase = 0
        var outBase = 0
        for (frame in 0 until frames) {
            val linear = nextLinearGain()
            for (channel in 0 until channels) {
                val raw = samples[inputBase + channel]
                val clean = if (raw.isFinite()) raw.toDouble() else 0.0
                val equalized = applyEqualizer(clean, channel)
                var gained = equalized * linear
                if (!gained.isFinite()) {
                    gained =
                        if (gained > 0.0) MAX_SAMPLE_MAGNITUDE else -MAX_SAMPLE_MAGNITUDE
                }
                if (gained > MAX_SAMPLE_MAGNITUDE) gained = MAX_SAMPLE_MAGNITUDE
                if (gained < -MAX_SAMPLE_MAGNITUDE) gained = -MAX_SAMPLE_MAGNITUDE
                out[outBase + channel] = gained.toFloat()
            }
            inputBase += channels
            outBase += channels
        }
        if (frames > 0) hasProcessedAnyFrame = true
        return out
    }

    private fun processChunk(
        samples: FloatArray,
        frames: Int,
        threshold: Double,
        out: FloatArray,
    ): Int {
        syncGainRamp(targetGainDb)
        var outFrames = 0
        var inputBase = 0
        for (frame in 0 until frames) {
            val linear = nextLinearGain()
            val t = frameIndex
            val tailSlot = (delayHead + delayCount) % delayCapacity
            val tailBase = tailSlot * channels
            var samplePeak = 0.0
            for (channel in 0 until channels) {
                val raw = samples[inputBase + channel]
                val clean = if (raw.isFinite()) raw.toDouble() else 0.0
                val equalized = applyEqualizer(clean, channel)
                var gained = equalized * linear
                if (!gained.isFinite()) {
                    gained =
                        if (gained > 0.0) MAX_SAMPLE_MAGNITUDE else -MAX_SAMPLE_MAGNITUDE
                }
                if (gained > MAX_SAMPLE_MAGNITUDE) gained = MAX_SAMPLE_MAGNITUDE
                if (gained < -MAX_SAMPLE_MAGNITUDE) gained = -MAX_SAMPLE_MAGNITUDE
                val stored = gained.toFloat()
                delayBuffer[tailBase + channel] = stored
                val magnitude = abs(stored.toDouble())
                if (magnitude > samplePeak) samplePeak = magnitude
            }
            delayCount++
            pushTruePeakFrame(t, delayBuffer, tailBase)
            var peak = samplePeak
            if (t >= tpDelay) {
                val segmentPeak = truePeakForSegment(t)
                if (segmentPeak > peak) peak = segmentPeak
            }
            val desired = desiredGain(peak, threshold)
            updateEnvelope(t, desired)
            inputBase += channels
            if (t >= lookaheadFrames) {
                val g = advanceOutputGain()
                emitDelayedFrame(g, threshold, out, outFrames * channels)
                outFrames++
            }
            frameIndex++
        }
        if (frames > 0) hasProcessedAnyFrame = true
        return outFrames
    }

    private fun desiredGain(peak: Double, threshold: Double): Double =
        if (peak > threshold && peak > 0.0) (threshold / peak).coerceIn(0.0, 1.0) else 1.0

    private fun pushTruePeakFrame(t: Long, source: FloatArray?, sourceBase: Int? = null) {
        val slotBase = ((t % TRUE_PEAK_HISTORY) * channels).toInt()
        if (source != null && sourceBase != null) {
            for (channel in 0 until channels) {
                tpHistory[slotBase + channel] = source[sourceBase + channel]
            }
        } else {
            for (channel in 0 until channels) {
                tpHistory[slotBase + channel] = 0f
            }
        }
    }

    private fun truePeakForSegment(t: Long): Double {
        val left = t - tpDelay
        if (left < 0L) return 0.0
        var peak = 0.0
        val tapCount = tpOffsets.size
        for (channel in 0 until channels) {
            val a0 = abs(tpSample(left, channel))
            if (a0 > peak) peak = a0
            val a1 = abs(tpSample(left + 1, channel))
            if (a1 > peak) peak = a1
            for (phase in 0 until TRUE_PEAK_PHASES) {
                var sum = 0.0
                val weights = tpWeights[phase]
                for (tap in 0 until tapCount) {
                    val index = left + tpOffsets[tap]
                    sum += tpSample(index, channel) * weights[tap]
                }
                val magnitude = abs(sum)
                if (magnitude > peak) peak = magnitude
            }
        }
        return peak
    }

    private fun tpSample(index: Long, channel: Int): Double {
        if (index < 0L) return 0.0
        val slot = ((index % TRUE_PEAK_HISTORY) * channels + channel).toInt()
        return tpHistory[slot].toDouble()
    }

    private fun buildTruePeakWeights(offsets: IntArray): Array<DoubleArray> {
        val taps = offsets.size
        return Array(TRUE_PEAK_PHASES) { phase ->
            val frac = (phase + 1) / (TRUE_PEAK_PHASES + 1).toDouble()
            val weights = DoubleArray(taps)
            var sum = 0.0
            for (tap in 0 until taps) {
                val distance = frac - offsets[tap]
                val sinc =
                    if (abs(distance) < 1e-9) 1.0
                    else sin(PI * distance) / (PI * distance)
                val halfWindow = TRUE_PEAK_HISTORY / 2.0
                val window =
                    if (abs(distance) < halfWindow) {
                        0.5 * (1.0 + cos(PI * distance / halfWindow))
                    } else {
                        0.0
                    }
                val weight = sinc * window
                weights[tap] = weight
                sum += weight
            }
            if (sum != 0.0) {
                for (tap in 0 until taps) weights[tap] /= sum
            }
            weights
        }
    }

    private fun syncEqualizer() {
        val requested = requestedEqualizer
        if (requested === appliedEqualizer) return
        appliedEqualizer = requested
        eqActive = requested.active
        eqPreampLinear = requested.preampLinear
        eqBands = requested.bands
        eqB0 = requested.b0
        eqB1 = requested.b1
        eqB2 = requested.b2
        eqA1 = requested.a1
        eqA2 = requested.a2
        eqZ1 = DoubleArray(channels * eqBands)
        eqZ2 = DoubleArray(channels * eqBands)
    }

    private fun applyEqualizer(input: Double, channel: Int): Double {
        if (!eqActive || eqBands == 0) return input
        var value = input * eqPreampLinear
        val stateBase = channel * eqBands
        for (band in 0 until eqBands) {
            val index = stateBase + band
            val b0 = eqB0[band]
            val b1 = eqB1[band]
            val b2 = eqB2[band]
            val a1 = eqA1[band]
            val a2 = eqA2[band]
            val y = b0 * value + eqZ1[index]
            eqZ1[index] = b1 * value - a1 * y + eqZ2[index]
            eqZ2[index] = b2 * value - a2 * y
            value = y
        }
        return value
    }

    @Synchronized
    private fun buildEqualizerConfig(curve: EqualizerCurve): EqualizerConfig {
        if (!curve.enabled || curve.bands.isEmpty()) return EqualizerConfig.OFF
        val preamp =
            if (curve.preampDb.isFinite()) {
                curve.preampDb.toDouble().coerceIn(-60.0, 24.0)
            } else {
                0.0
            }
        val nyquist = sampleRate / 2.0
        val sorted =
            curve.bands
                .filter { it.hz > 0 && it.hz < nyquist && it.gainDb.isFinite() }
                .sortedBy { it.hz }
        if (sorted.isEmpty()) return EqualizerConfig.OFF
        val count = sorted.size
        val b0 = DoubleArray(count)
        val b1 = DoubleArray(count)
        val b2 = DoubleArray(count)
        val a1 = DoubleArray(count)
        val a2 = DoubleArray(count)
        for (index in 0 until count) {
            val band = sorted[index]
            val gainDb = band.gainDb.toDouble().coerceIn(EQ_MIN_GAIN_DB.toDouble(), EQ_MAX_GAIN_DB.toDouble())
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * band.hz.toDouble() / sampleRate
            val alpha = sin(w0) / (2.0 * EQ_Q)
            val cosW0 = cos(w0)
            val a0 = 1.0 + alpha / a
            b0[index] = (1.0 + alpha * a) / a0
            b1[index] = (-2.0 * cosW0) / a0
            b2[index] = (1.0 - alpha * a) / a0
            a1[index] = (-2.0 * cosW0) / a0
            a2[index] = (1.0 - alpha / a) / a0
        }
        return EqualizerConfig(
            active = true,
            preampLinear = dbToLinear(preamp),
            bands = count,
            b0 = b0,
            b1 = b1,
            b2 = b2,
            a1 = a1,
            a2 = a2,
        )
    }

    private fun flushDelayBypass(): FloatArray {
        val count = delayCount
        if (count <= 0) return FloatArray(0)
        val out = FloatArray(count * channels)
        var written = 0
        while (delayCount > 0) {
            val base = delayHead * channels
            for (channel in 0 until channels) {
                out[written * channels + channel] = delayBuffer[base + channel]
            }
            delayHead = (delayHead + 1) % delayCapacity
            delayCount--
            written++
        }
        return out
    }

    private fun combine(first: FloatArray?, second: FloatArray): FloatArray {
        if (first == null || first.isEmpty()) return second
        if (second.isEmpty()) return first
        val combined = FloatArray(first.size + second.size)
        System.arraycopy(first, 0, combined, 0, first.size)
        System.arraycopy(second, 0, combined, first.size, second.size)
        return combined
    }

    private fun syncGainRamp(target: Float) {
        if (target == appliedTargetGainDb) return
        appliedTargetGainDb = target
        if (!hasProcessedAnyFrame) {
            currentGainDb = target.toDouble()
            currentLinearGain = dbToLinear(currentGainDb)
            rampRemainingFrames = 0
            rampStepDb = 0.0
            rampMultiplier = 1.0
        } else {
            val rampFrames =
                (DSP_GAIN_RAMP_MS * sampleRate / 1000.0).roundToInt().coerceAtLeast(1)
            rampRemainingFrames = rampFrames
            rampStepDb = (target.toDouble() - currentGainDb) / rampFrames
            rampMultiplier = dbToLinear(rampStepDb)
        }
    }

    private fun nextLinearGain(): Double {
        if (rampRemainingFrames > 0) {
            currentGainDb += rampStepDb
            rampRemainingFrames--
            if (rampRemainingFrames == 0) {
                currentGainDb = appliedTargetGainDb.toDouble()
                currentLinearGain = dbToLinear(currentGainDb)
            } else {
                currentLinearGain *= rampMultiplier
            }
        }
        return currentLinearGain
    }

    private fun updateEnvelope(t: Long, desiredGain: Double) {
        if (t >= lookaheadFrames) {
            val minIndex = t - lookaheadFrames
            while (dequeSize > 0 && dequeIndex[dequeHead] < minIndex) {
                dequeHead = (dequeHead + 1) % dequeCapacity
                dequeSize--
            }
        }
        val previous = rState
        rState =
            if (desiredGain < previous) {
                desiredGain
            } else {
                val released = 1.0 - (1.0 - previous) * releaseCoefficient
                if (desiredGain < released) desiredGain else released
            }.coerceIn(0.0, 1.0)
        while (dequeSize > 0) {
            val tailPos = (dequeHead + dequeSize - 1) % dequeCapacity
            if (dequeValue[tailPos] >= rState) {
                dequeSize--
            } else {
                break
            }
        }
        val pos = (dequeHead + dequeSize) % dequeCapacity
        dequeIndex[pos] = t
        dequeValue[pos] = rState
        dequeSize++
    }

    private fun advanceOutputGain(): Double {
        val m = dequeValue[dequeHead]
        if (mCount < lookaheadFrames) {
            mRing[mRingPos] = m
            mRingPos = (mRingPos + 1) % lookaheadFrames
            mSum += m
            mCount++
        } else {
            val old = mRing[mRingPos]
            mRing[mRingPos] = m
            mRingPos = (mRingPos + 1) % lookaheadFrames
            mSum += m - old
        }
        return (mSum / mCount).coerceIn(0.0, 1.0)
    }

    private fun emitDelayedFrame(
        gain: Double,
        threshold: Double,
        out: FloatArray,
        outOffset: Int,
    ) {
        val headBase = delayHead * channels
        for (channel in 0 until channels) {
            val value = delayBuffer[headBase + channel].toDouble() * gain
            val clamped =
                when {
                    !value.isFinite() -> 0.0
                    value > threshold -> threshold
                    value < -threshold -> -threshold
                    else -> value
                }
            out[outOffset + channel] = clamped.toFloat()
        }
        delayHead = (delayHead + 1) % delayCapacity
        delayCount--
    }

    private fun linearThresholdFor(ceiling: Float): Double =
        dbToLinear(ceiling.toDouble() - NORMALIZATION_LIMITER_SAFETY_MARGIN_DB)

    private fun sanitizeGainDb(value: Float): Float =
        if (!value.isFinite()) 0f else value.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)

    private fun sanitizeCeilingDbtp(value: Float): Float =
        if (!value.isFinite()) {
            DEFAULT_CEILING_DBTP
        } else {
            value.coerceIn(MIN_CEILING_DBTP, MAX_CEILING_DBTP)
        }

    private fun dbToLinear(db: Double): Double = 10.0.pow(db / 20.0)
}
