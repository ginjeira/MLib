package app.spotygram

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Media3 [AudioProcessor] wrapper around the shared [NormalizationDsp].
 *
 * One instance is inserted in each ExoPlayer engine's audio sink chain, after Media3's PCM16
 * conversion and before the default silence/Sonic processors. The processor accepts linear PCM
 * input (PCM16 little endian in the normal ExoPlayer path, plus PCM8/24/32/float and big-endian
 * variants converted safely) and always emits PCM16 little endian at the same rate/channel count.
 * It supports 1..8 channels; unsupported formats are passed through by returning NOT_SET from
 * `onConfigure` instead of failing playback.
 *
 * Partial frames split across input [ByteBuffer]s are carried over so no samples or byte length
 * are lost. The DSP lookahead delays output by [NormalizationDsp.latencyFrames] frames; the
 * delayed tail is drained lazily after `queueEndOfStream` so the total output frame count equals
 * the input frame count. Streams shorter than the lookahead are padded by at most one frame if
 * their final input frame is incomplete.
 *
 * [setGainDb], [setCeilingDbtp], [setLimiterEnabled] and [setEqualizerCurve] are safe to call
 * from another thread; values are volatile and are picked up before every processed chunk.
 * The default gain is the policy's conservative unknown-track fallback
 * ([normalizationFallbackGainDb]) rather than 0 dB, so a preloaded engine that has not received
 * a target yet never starts at a raw unity/boost level. The processor owns the unified chain:
 * peaking-biquad equalizer (from [EqualizerCurve]) -> linear gain -> lookahead true-peak
 * limiter. The limiter is therefore the last stage before PCM16 output/AudioTrack. Its ceiling
 * comes from [LimiterConfig] via [normalizationProcessorCeilingDb]; a null config disables the
 * limiter and gain 0 dB becomes a zero-latency unclamped bypass. No Android system Equalizer or
 * DynamicsProcessing effect is attached anywhere in this chain.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class GainAudioProcessor(
    initialGainDb: Float = normalizationFallbackGainDb(),
    initialCeilingDbtp: Float = DEFAULT_NORMALIZATION_CEILING_DBTP,
    initialLimiterEnabled: Boolean = true,
    initialEqualizerCurve: EqualizerCurve = EqualizerCurve.OFF,
) : BaseAudioProcessor() {
    @Volatile private var targetGainDb: Float = sanitizeGain(initialGainDb)
    @Volatile private var targetCeilingDbtp: Float = sanitizeCeiling(initialCeilingDbtp)
    @Volatile private var targetLimiterEnabled: Boolean = initialLimiterEnabled
    @Volatile private var targetEqualizerCurve: EqualizerCurve = initialEqualizerCurve

    private var configuredSampleRate = 0
    private var configuredChannels = 0
    private var configuredInputEncoding = C.ENCODING_INVALID
    private var configuredInputBytesPerFrame = 0
    private var activeFormat = false

    private var dsp: NormalizationDsp? = null
    private var dspLastGainDb: Float = targetGainDb
    private var dspLastCeilingDbtp: Float = targetCeilingDbtp
    private var dspLastLimiterEnabled: Boolean = targetLimiterEnabled
    private var dspLastEqualizerCurve: EqualizerCurve = targetEqualizerCurve

    private var pendingBytes = ByteArray(0)
    private var pendingSize = 0
    private var samples = FloatArray(0)

    private var eosReceived = false
    private var eosDrained = false

    /** Target gain in dB applied to the next chunk (sanitized to the DSP range). */
    val gainDb: Float
        get() = targetGainDb

    /** Target true-peak ceiling in dBTP applied to the next chunk. */
    val ceilingDbtp: Float
        get() = targetCeilingDbtp

    /** Whether the DSP limiter is enabled; false is a true bypass when gain is 0 dB. */
    val limiterEnabled: Boolean
        get() = targetLimiterEnabled

    /** Current equalizer curve routed into the unified DSP before gain/limiter. */
    val equalizerCurve: EqualizerCurve
        get() = targetEqualizerCurve

    /** Lookahead delay of the configured DSP in frames, or 0 before configuration/bypass. */
    val latencyFrames: Int
        get() = if (!targetLimiterEnabled) 0 else dsp?.lookaheadFrames ?: 0

    /** Output sample rate once configured, or 0 before configuration. */
    val sampleRate: Int
        get() = configuredSampleRate

    /** Output channel count once configured, or 0 before configuration. */
    val channels: Int
        get() = configuredChannels

    /** Updates the normalization gain in dB; picked up on the next processed chunk. */
    fun setGainDb(gainDb: Float) {
        targetGainDb = sanitizeGain(gainDb)
    }

    /** Updates the true-peak ceiling in dBTP; picked up on the next processed chunk. */
    fun setCeilingDbtp(ceilingDbtp: Float) {
        targetCeilingDbtp = sanitizeCeiling(ceilingDbtp)
    }

    /** Enables or bypasses the limiter; picked up on the next processed chunk. */
    fun setLimiterEnabled(enabled: Boolean) {
        targetLimiterEnabled = enabled
    }

    /** Replaces the unified equalizer curve before gain and the limiter. */
    fun setEqualizerCurve(curve: EqualizerCurve) {
        targetEqualizerCurve = curve
    }

    /**
     * Routes a [LimiterConfig] to the unified DSP. A null config disables the limiter; a
     * non-null config enables it at the configured/default ceiling.
     */
    fun setLimiterConfig(config: LimiterConfig?) {
        val ceiling = normalizationProcessorCeilingDb(config)
        if (ceiling == null) {
            targetLimiterEnabled = false
        } else {
            targetCeilingDbtp = sanitizeCeiling(ceiling)
            targetLimiterEnabled = true
        }
    }

    protected override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val encoding = inputAudioFormat.encoding
        val channels = inputAudioFormat.channelCount
        val sampleRate = inputAudioFormat.sampleRate
        val bytesPerSample = pcmBytesPerSample(encoding)
        val supported =
            bytesPerSample > 0 &&
                channels in 1..MAX_CHANNELS &&
                sampleRate > 0
        if (!supported) {
            activeFormat = false
            configuredSampleRate = 0
            configuredChannels = 0
            configuredInputEncoding = C.ENCODING_INVALID
            configuredInputBytesPerFrame = 0
            return AudioFormat.NOT_SET
        }
        configuredSampleRate = sampleRate
        configuredChannels = channels
        configuredInputEncoding = encoding
        configuredInputBytesPerFrame = bytesPerSample * channels
        activeFormat = true
        return AudioFormat(sampleRate, channels, C.ENCODING_PCM_16BIT)
    }

    override fun isActive(): Boolean = super.isActive() && activeFormat

    protected override fun onFlush() {
        pendingSize = 0
        eosReceived = false
        eosDrained = false
        samples = FloatArray(0)
        if (!activeFormat || configuredChannels <= 0 || configuredSampleRate <= 0) {
            dsp = null
            return
        }
        val current = dsp
        if (
            current != null &&
                current.sampleRate == configuredSampleRate &&
                current.channels == configuredChannels
        ) {
            current.setGainDb(targetGainDb)
            current.setCeilingDbtp(targetCeilingDbtp)
            current.setLimiterEnabled(targetLimiterEnabled)
            current.setEqualizerCurve(targetEqualizerCurve)
            current.reset()
        } else {
            dsp =
                NormalizationDsp(
                    sampleRate = configuredSampleRate,
                    channels = configuredChannels,
                    gainDb = targetGainDb,
                    ceilingDbtp = targetCeilingDbtp,
                    limiterEnabled = targetLimiterEnabled,
                ).also { it.setEqualizerCurve(targetEqualizerCurve) }
        }
        dspLastGainDb = targetGainDb
        dspLastCeilingDbtp = targetCeilingDbtp
        dspLastLimiterEnabled = targetLimiterEnabled
        dspLastEqualizerCurve = targetEqualizerCurve
    }

    protected override fun onReset() {
        pendingSize = 0
        samples = FloatArray(0)
        eosReceived = false
        eosDrained = false
        activeFormat = false
        configuredSampleRate = 0
        configuredChannels = 0
        configuredInputEncoding = C.ENCODING_INVALID
        configuredInputBytesPerFrame = 0
        dsp = null
        dspLastGainDb = targetGainDb
        dspLastCeilingDbtp = targetCeilingDbtp
        dspLastLimiterEnabled = targetLimiterEnabled
        dspLastEqualizerCurve = targetEqualizerCurve
    }

    protected override fun onQueueEndOfStream() {
        eosReceived = true
        eosDrained = false
    }

    /** Ended only after the EOS drain has emitted its final output buffer. */
    override fun isEnded(): Boolean =
        super.isEnded() && eosReceived && eosDrained && !hasPendingOutput()

    override fun queueInput(input: ByteBuffer) {
        if (!activeFormat) {
            if (input.hasRemaining()) input.position(input.limit())
            return
        }
        if (eosReceived) {
            if (!eosDrained) drainEndOfStream()
            if (input.hasRemaining()) input.position(input.limit())
            return
        }
        val remaining = input.remaining()
        if (remaining <= 0) return
        appendPending(input, remaining)
        val frameBytes = configuredInputBytesPerFrame
        if (frameBytes <= 0) {
            pendingSize = 0
            return
        }
        val frames = pendingSize / frameBytes
        if (frames <= 0) return
        val activeDsp = ensureDsp() ?: return
        val needed = frames * configuredChannels
        if (samples.size < needed) samples = FloatArray(needed)
        decodeFrames(pendingBytes, frames, samples)
        syncDspTargets(activeDsp)
        val output = activeDsp.processInterleaved(samples, frames, endOfStream = false)
        if (output.isNotEmpty()) emitPcm16(output)
        val consumed = frames * frameBytes
        val leftover = pendingSize - consumed
        if (leftover > 0) {
            System.arraycopy(pendingBytes, consumed, pendingBytes, 0, leftover)
        }
        pendingSize = leftover
    }

    private fun drainEndOfStream() {
        if (eosDrained) return
        eosDrained = true
        val activeDsp = ensureDsp()
        if (activeDsp == null) {
            pendingSize = 0
            return
        }
        syncDspTargets(activeDsp)
        var processed: FloatArray? = null
        if (pendingSize > 0) {
            val frameBytes = configuredInputBytesPerFrame
            if (frameBytes > 0) {
                // Malformed trailing partial frame: keep its samples by zero-padding one frame.
                val padded = ByteArray(frameBytes)
                System.arraycopy(pendingBytes, 0, padded, 0, minOf(pendingSize, frameBytes))
                if (samples.size < configuredChannels) {
                    samples = FloatArray(configuredChannels)
                }
                decodeFrames(padded, 1, samples)
                processed = activeDsp.processInterleaved(samples, 1, endOfStream = false)
            }
            pendingSize = 0
        }
        val drained = activeDsp.drain()
        val combined =
            when {
                processed == null || processed.isEmpty() -> drained
                drained.isEmpty() -> processed
                else ->
                    FloatArray(processed.size + drained.size).also { combined ->
                        System.arraycopy(processed, 0, combined, 0, processed.size)
                        System.arraycopy(drained, 0, combined, processed.size, drained.size)
                    }
            }
        if (combined.isNotEmpty()) emitPcm16(combined)
    }

    private fun ensureDsp(): NormalizationDsp? {
        if (!activeFormat || configuredChannels <= 0 || configuredSampleRate <= 0) return null
        val current = dsp
        if (
            current != null &&
                current.sampleRate == configuredSampleRate &&
                current.channels == configuredChannels
        ) {
            return current
        }
        val created =
            NormalizationDsp(
                sampleRate = configuredSampleRate,
                channels = configuredChannels,
                gainDb = targetGainDb,
                ceilingDbtp = targetCeilingDbtp,
                limiterEnabled = targetLimiterEnabled,
            ).also { it.setEqualizerCurve(targetEqualizerCurve) }
        dsp = created
        dspLastGainDb = targetGainDb
        dspLastCeilingDbtp = targetCeilingDbtp
        dspLastLimiterEnabled = targetLimiterEnabled
        dspLastEqualizerCurve = targetEqualizerCurve
        return created
    }

    private fun syncDspTargets(activeDsp: NormalizationDsp) {
        val gain = targetGainDb
        if (gain != dspLastGainDb) {
            activeDsp.setGainDb(gain)
            dspLastGainDb = gain
        }
        val ceiling = targetCeilingDbtp
        if (ceiling != dspLastCeilingDbtp) {
            activeDsp.setCeilingDbtp(ceiling)
            dspLastCeilingDbtp = ceiling
        }
        val limiterEnabled = targetLimiterEnabled
        if (limiterEnabled != dspLastLimiterEnabled) {
            activeDsp.setLimiterEnabled(limiterEnabled)
            dspLastLimiterEnabled = limiterEnabled
        }
        val curve = targetEqualizerCurve
        if (curve != dspLastEqualizerCurve) {
            activeDsp.setEqualizerCurve(curve)
            dspLastEqualizerCurve = curve
        }
    }

    private fun appendPending(input: ByteBuffer, count: Int) {
        val needed = pendingSize + count
        if (pendingBytes.size < needed) {
            var capacity = maxOf(pendingBytes.size * 2, 256)
            while (capacity < needed) capacity *= 2
            pendingBytes = pendingBytes.copyOf(capacity)
        }
        input.get(pendingBytes, pendingSize, count)
        pendingSize = needed
    }

    private fun decodeFrames(bytes: ByteArray, frames: Int, out: FloatArray) {
        val channels = configuredChannels
        val encoding = configuredInputEncoding
        val bytesPerSample = pcmBytesPerSample(encoding)
        var byteOffset = 0
        var sampleIndex = 0
        for (frame in 0 until frames) {
            for (channel in 0 until channels) {
                out[sampleIndex++] = decodeSample(bytes, byteOffset, encoding)
                byteOffset += bytesPerSample
            }
        }
    }

    private fun decodeSample(bytes: ByteArray, offset: Int, encoding: Int): Float =
        when (encoding) {
            C.ENCODING_PCM_8BIT -> ((bytes[offset].toInt() and 0xff) - 128) / 128f
            C.ENCODING_PCM_16BIT -> {
                val value =
                    (bytes[offset].toInt() and 0xff) or
                        (bytes[offset + 1].toInt() shl 8)
                value.toShort().toFloat() / 32768f
            }
            C.ENCODING_PCM_16BIT_BIG_ENDIAN -> {
                val value =
                    (bytes[offset].toInt() shl 8) or
                        (bytes[offset + 1].toInt() and 0xff)
                value.toShort().toFloat() / 32768f
            }
            C.ENCODING_PCM_24BIT -> {
                val value =
                    (bytes[offset].toInt() and 0xff) or
                        ((bytes[offset + 1].toInt() and 0xff) shl 8) or
                        (bytes[offset + 2].toInt() shl 16)
                ((value shl 8) shr 8).toFloat() / 8388608f
            }
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                val value =
                    (bytes[offset].toInt() shl 16) or
                        ((bytes[offset + 1].toInt() and 0xff) shl 8) or
                        (bytes[offset + 2].toInt() and 0xff)
                ((value shl 8) shr 8).toFloat() / 8388608f
            }
            C.ENCODING_PCM_32BIT -> {
                val value =
                    (bytes[offset].toInt() and 0xff) or
                        ((bytes[offset + 1].toInt() and 0xff) shl 8) or
                        ((bytes[offset + 2].toInt() and 0xff) shl 16) or
                        (bytes[offset + 3].toInt() shl 24)
                value.toFloat() / 2147483648f
            }
            C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
                val value =
                    (bytes[offset].toInt() shl 24) or
                        ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                        ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                        (bytes[offset + 3].toInt() and 0xff)
                value.toFloat() / 2147483648f
            }
            C.ENCODING_PCM_FLOAT -> {
                val bits =
                    (bytes[offset].toInt() and 0xff) or
                        ((bytes[offset + 1].toInt() and 0xff) shl 8) or
                        ((bytes[offset + 2].toInt() and 0xff) shl 16) or
                        (bytes[offset + 3].toInt() shl 24)
                java.lang.Float.intBitsToFloat(bits)
            }
            else -> 0f
        }

    private fun emitPcm16(output: FloatArray) {
        val totalSamples = output.size
        if (totalSamples <= 0) return
        val bytes = totalSamples * 2
        val buffer = replaceOutputBuffer(bytes)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until totalSamples) {
            val raw = output[index]
            val clamped = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
            val sample = (clamped * 32768f).roundToInt().coerceIn(-32768, 32767)
            buffer.put((sample and 0xff).toByte())
            buffer.put(((sample shr 8) and 0xff).toByte())
        }
        buffer.flip()
    }

    private fun sanitizeGain(value: Float): Float =
        if (!value.isFinite()) normalizationFallbackGainDb() else value.coerceIn(-80f, 24f)

    private fun sanitizeCeiling(value: Float): Float =
        if (!value.isFinite()) DEFAULT_NORMALIZATION_CEILING_DBTP else value.coerceIn(-60f, 0f)

    private companion object {
        private const val MAX_CHANNELS = 8

        private fun pcmBytesPerSample(encoding: Int): Int =
            when (encoding) {
                C.ENCODING_PCM_8BIT -> 1
                C.ENCODING_PCM_16BIT,
                C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
                C.ENCODING_PCM_24BIT,
                C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
                C.ENCODING_PCM_32BIT,
                C.ENCODING_PCM_32BIT_BIG_ENDIAN,
                C.ENCODING_PCM_FLOAT -> 4
                else -> 0
            }
    }
}
