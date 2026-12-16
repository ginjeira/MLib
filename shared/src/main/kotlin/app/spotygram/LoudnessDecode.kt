package app.spotygram

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.sqrt

/** PCM encodings mirroring `MediaFormat.ENCODING_PCM_*` without Android dependencies. */
internal object LoudnessPcmEncoding {
    const val PCM_8_BIT = 3
    const val PCM_16_BIT = 2
    const val PCM_FLOAT = 4
    const val PCM_24_BIT_PACKED = 21
    const val PCM_32_BIT = 22

    fun bytesPerSample(encoding: Int): Int? =
        when (encoding) {
            PCM_8_BIT -> 1
            PCM_16_BIT -> 2
            PCM_24_BIT_PACKED -> 3
            PCM_32_BIT, PCM_FLOAT -> 4
            else -> null
        }

    fun isSupported(encoding: Int): Boolean = bytesPerSample(encoding) != null
}

/** Android `AudioFormat.CHANNEL_OUT_*` bit values used by `MediaFormat.KEY_CHANNEL_MASK`. */
internal object LoudnessChannelMask {
    const val FRONT_LEFT = 0x4
    const val FRONT_RIGHT = 0x8
    const val FRONT_CENTER = 0x10
    const val LOW_FREQUENCY = 0x20
    const val BACK_LEFT = 0x40
    const val BACK_RIGHT = 0x80
    const val FRONT_LEFT_OF_CENTER = 0x100
    const val FRONT_RIGHT_OF_CENTER = 0x200
    const val BACK_CENTER = 0x400
    const val SIDE_LEFT = 0x800
    const val SIDE_RIGHT = 0x1000
    const val TOP_CENTER = 0x2000
    const val TOP_FRONT_LEFT = 0x4000
    const val TOP_FRONT_RIGHT = 0x8000
    const val TOP_FRONT_CENTER = 0x10000
    const val TOP_BACK_LEFT = 0x20000
    const val TOP_BACK_RIGHT = 0x40000
    const val TOP_BACK_CENTER = 0x80000
}

/**
 * Converts a WAVE_FORMAT_EXTENSIBLE `dwChannelMask` (WAV speaker bits starting at bit 0) to
 * Android `AudioFormat.CHANNEL_OUT_*` bits (starting at bit 2). Every known WAV bit maps to
 * the Android bit two positions higher, so the conversion is a masked shift.
 */
internal fun wavChannelMaskToAndroid(wavMask: Int): Int =
    (wavMask and 0x3ffff) shl 2

/**
 * Best-effort classification of a MediaExtractor/container error message as a permanent
 * unsupported/malformed container rather than a transient I/O or permission failure.
 */
internal fun isUnsupportedContainerFailure(message: String?): Boolean {
    if (message.isNullOrBlank()) return false
    val lower = message.lowercase()
    return listOf(
            "unsupported",
            "not supported",
            "malformed",
            "invalid data",
            "failed to instantiate",
            "no such format",
            "unrecognized",
            "unknown format",
            "parse error",
            "failed to parse",
        )
        .any { lower.contains(it) }
}

internal enum class LoudnessChannelRole {
    FRONT_LEFT,
    FRONT_RIGHT,
    FRONT_CENTER,
    LFE,
    SURROUND_LEFT,
    SURROUND_RIGHT,
    BACK_CENTER,
    TOP_CENTER,
    LEFT_EXTRA,
    RIGHT_EXTRA,
}

/**
 * Pure channel-layout normalizer for the loudness/envelope/mix meters.
 *
 * The shared meter only understands mono (1), stereo (2) and WAVE-order 5.1 (6). Every
 * decoded PCM stream is therefore mapped to one of those canonical layouts before it reaches
 * [LoudnessMeter], [EnvelopeMeter] or [MixAnalyzer]:
 *
 * - 1/2/6 channels keep their layout (stereo and 5.1 are exact identity mappings).
 * - 3, 4, 5, 7 and 8 channels map into the canonical 6-channel bed using the channel mask
 *   when it matches the channel count; missing positions stay silent. Duplicate surround
 *   roles (for example 7.1 side + back pairs) are folded with an equal-power factor.
 * - More than 8 channels downmix to stereo with standard non-clipping coefficients; LFE is
 *   ignored because BS.1770 gives LFE zero weight.
 */
internal class LoudnessChannelRemapper(
    val sourceChannels: Int,
    channelMask: Int = 0,
) {
    val outputChannels: Int
    private val matrix: Array<FloatArray>
    val isIdentity: Boolean

    init {
        require(sourceChannels > 0) { "sourceChannels must be positive" }
        outputChannels =
            when {
                sourceChannels == 1 -> 1
                sourceChannels == 2 -> 2
                sourceChannels == 6 -> 6
                sourceChannels in 3..8 -> 6
                else -> 2
            }
        val roles = channelRoles(sourceChannels, channelMask)
        matrix =
            if (outputChannels == sourceChannels && roles == canonicalRoles(outputChannels)) {
                Array(outputChannels) { target ->
                    FloatArray(sourceChannels) { source -> if (source == target) 1f else 0f }
                }
            } else {
                buildMatrix(sourceChannels, outputChannels, roles)
            }
        isIdentity =
            outputChannels == sourceChannels &&
                matrix.indices.all { target ->
                    matrix[target].indices.all { source ->
                        matrix[target][source] == if (target == source) 1f else 0f
                    }
                }
    }

    /** Converts [frames] interleaved source frames at the start of [input] into [out]. */
    fun remap(input: FloatArray, frames: Int, out: FloatArray) {
        if (isIdentity) {
            System.arraycopy(input, 0, out, 0, frames * sourceChannels)
            return
        }
        var frame = 0
        while (frame < frames) {
            val sourceBase = frame * sourceChannels
            val targetBase = frame * outputChannels
            mapFrame(input, sourceBase, out, targetBase)
            frame++
        }
    }

    fun mapFrame(input: FloatArray, sourceBase: Int, out: FloatArray, targetBase: Int) {
        if (isIdentity) {
            var channel = 0
            while (channel < sourceChannels) {
                out[targetBase + channel] = input[sourceBase + channel]
                channel++
            }
            return
        }
        var target = 0
        while (target < outputChannels) {
            val row = matrix[target]
            var sum = 0.0
            var source = 0
            while (source < sourceChannels) {
                val coefficient = row[source]
                if (coefficient != 0f) {
                    val value = input[sourceBase + source]
                    if (value.isFinite()) sum += coefficient * value
                }
                source++
            }
            out[targetBase + target] = sum.toFloat()
            target++
        }
    }

    private fun buildMatrix(
        sourceChannels: Int,
        outputChannels: Int,
        roles: List<LoudnessChannelRole>,
    ): Array<FloatArray> {
        val rows = Array(outputChannels) { FloatArray(sourceChannels) }
        val counts = IntArray(outputChannels)
        fun add(target: Int, source: Int, coefficient: Float) {
            if (coefficient == 0f) return
            rows[target][source] += coefficient
            counts[target]++
        }
        if (outputChannels == 1) {
            rows[0][0] = 1f
            return rows
        }
        if (outputChannels == 6) {
            roles.forEachIndexed { source, role ->
                when (role) {
                    LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelRole.LEFT_EXTRA -> add(0, source, 1f)
                    LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelRole.RIGHT_EXTRA -> add(1, source, 1f)
                    LoudnessChannelRole.FRONT_CENTER,
                    LoudnessChannelRole.TOP_CENTER -> add(2, source, 1f)
                    LoudnessChannelRole.LFE -> add(3, source, 1f)
                    LoudnessChannelRole.SURROUND_LEFT -> add(4, source, 1f)
                    LoudnessChannelRole.SURROUND_RIGHT -> add(5, source, 1f)
                    LoudnessChannelRole.BACK_CENTER -> {
                        val split = 1f / sqrt(2f)
                        add(4, source, split)
                        add(5, source, split)
                    }
                }
            }
            // Fold duplicate roles into the same canonical channel with equal power so a
            // 7.1 or arbitrary layout never sums correlated channels unboundedly.
            for (target in 0 until outputChannels) {
                if (counts[target] > 1) {
                    val scale = (1.0 / sqrt(counts[target].toDouble())).toFloat()
                    for (source in 0 until sourceChannels) {
                        rows[target][source] *= scale
                    }
                }
            }
            return rows
        }
        // Stereo downmix. The coefficients are bounded and LFE (BS.1770 weight zero) is
        // dropped. Channel roles are folded into equal-power stereo contributions.
        val invSqrt2 = 1f / sqrt(2f)
        roles.forEachIndexed { source, role ->
            when (role) {
                LoudnessChannelRole.FRONT_LEFT,
                LoudnessChannelRole.LEFT_EXTRA -> add(0, source, 1f)
                LoudnessChannelRole.FRONT_RIGHT,
                LoudnessChannelRole.RIGHT_EXTRA -> add(1, source, 1f)
                LoudnessChannelRole.FRONT_CENTER,
                LoudnessChannelRole.TOP_CENTER -> {
                    add(0, source, invSqrt2)
                    add(1, source, invSqrt2)
                }
                LoudnessChannelRole.LFE -> Unit
                LoudnessChannelRole.SURROUND_LEFT -> add(0, source, invSqrt2)
                LoudnessChannelRole.SURROUND_RIGHT -> add(1, source, invSqrt2)
                LoudnessChannelRole.BACK_CENTER -> {
                    add(0, source, 0.5f)
                    add(1, source, 0.5f)
                }
            }
        }
        return rows
    }

    private fun channelRoles(channels: Int, mask: Int): List<LoudnessChannelRole> {
        if (mask != 0 && mask.countOneBits() == channels) {
            val roles = ArrayList<LoudnessChannelRole>(channels)
            val bits =
                listOf(
                    LoudnessChannelMask.FRONT_LEFT to LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelMask.FRONT_RIGHT to LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelMask.FRONT_CENTER to LoudnessChannelRole.FRONT_CENTER,
                    LoudnessChannelMask.LOW_FREQUENCY to LoudnessChannelRole.LFE,
                    LoudnessChannelMask.BACK_LEFT to LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelMask.BACK_RIGHT to LoudnessChannelRole.SURROUND_RIGHT,
                    LoudnessChannelMask.FRONT_LEFT_OF_CENTER to LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelMask.FRONT_RIGHT_OF_CENTER to LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelMask.BACK_CENTER to LoudnessChannelRole.BACK_CENTER,
                    LoudnessChannelMask.SIDE_LEFT to LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelMask.SIDE_RIGHT to LoudnessChannelRole.SURROUND_RIGHT,
                    LoudnessChannelMask.TOP_CENTER to LoudnessChannelRole.TOP_CENTER,
                    LoudnessChannelMask.TOP_FRONT_LEFT to LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelMask.TOP_FRONT_RIGHT to LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelMask.TOP_FRONT_CENTER to LoudnessChannelRole.FRONT_CENTER,
                    LoudnessChannelMask.TOP_BACK_LEFT to LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelMask.TOP_BACK_RIGHT to LoudnessChannelRole.SURROUND_RIGHT,
                    LoudnessChannelMask.TOP_BACK_CENTER to LoudnessChannelRole.BACK_CENTER,
                )
            for ((bit, role) in bits) {
                if (mask and bit != 0) roles += role
            }
            if (roles.size == channels) return roles
        }
        return positionalRoles(channels)
    }

    private fun positionalRoles(channels: Int): List<LoudnessChannelRole> =
        when (channels) {
            1 -> listOf(LoudnessChannelRole.FRONT_CENTER)
            2 -> listOf(LoudnessChannelRole.FRONT_LEFT, LoudnessChannelRole.FRONT_RIGHT)
            3 ->
                listOf(
                    LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelRole.FRONT_CENTER,
                )
            4 ->
                listOf(
                    LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelRole.SURROUND_RIGHT,
                )
            5 ->
                listOf(
                    LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelRole.FRONT_CENTER,
                    LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelRole.SURROUND_RIGHT,
                )
            6 -> canonicalRoles(6)
            7 -> canonicalRoles(6) + LoudnessChannelRole.BACK_CENTER
            8 ->
                listOf(
                    LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelRole.FRONT_CENTER,
                    LoudnessChannelRole.LFE,
                    LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelRole.SURROUND_RIGHT,
                    LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelRole.SURROUND_RIGHT,
                )
            else -> {
                val cycle =
                    listOf(
                        LoudnessChannelRole.FRONT_LEFT,
                        LoudnessChannelRole.FRONT_RIGHT,
                        LoudnessChannelRole.FRONT_CENTER,
                        LoudnessChannelRole.LFE,
                        LoudnessChannelRole.SURROUND_LEFT,
                        LoudnessChannelRole.SURROUND_RIGHT,
                    )
                List(channels) { cycle[it % cycle.size] }
            }
        }

    private fun canonicalRoles(channels: Int): List<LoudnessChannelRole> =
        when (channels) {
            1 -> listOf(LoudnessChannelRole.FRONT_CENTER)
            2 -> listOf(LoudnessChannelRole.FRONT_LEFT, LoudnessChannelRole.FRONT_RIGHT)
            else ->
                listOf(
                    LoudnessChannelRole.FRONT_LEFT,
                    LoudnessChannelRole.FRONT_RIGHT,
                    LoudnessChannelRole.FRONT_CENTER,
                    LoudnessChannelRole.LFE,
                    LoudnessChannelRole.SURROUND_LEFT,
                    LoudnessChannelRole.SURROUND_RIGHT,
                )
        }
}

/**
 * Pure PCM decoder that converts arbitrary encodings/channel layouts into canonical
 * interleaved float frames. Partial frames are retained across calls so buffer boundaries
 * never cause channel/time misalignment.
 */
internal class LoudnessPcmDecoder(
    val encoding: Int,
    val remapper: LoudnessChannelRemapper,
) {
    val outputChannels: Int
        get() = remapper.outputChannels
    private val sampleBytes: Int = LoudnessPcmEncoding.bytesPerSample(encoding) ?: 0
    private val frameBytes: Int = sampleBytes * remapper.sourceChannels
    private var residual = ByteArray(0)
    private var residualSize = 0
    private var work = ByteArray(0)
    private var sourceFrame = FloatArray(remapper.sourceChannels)
    private var outputSamples = FloatArray(CHUNK_FRAMES * outputChannels)

    init {
        require(remapper.sourceChannels > 0)
    }

    val supported: Boolean
        get() = sampleBytes > 0

    /**
     * Decodes [buffer] (from its current position to limit) and invokes [sink] with
     * canonical interleaved samples. Returns false when this decoder's encoding is not
     * supported. The buffer position is not modified.
     */
    fun feed(buffer: ByteBuffer, sink: (FloatArray, Int) -> Unit): Boolean {
        if (!supported) return false
        val availableIn = buffer.remaining()
        if (availableIn < 0) return true
        val total = residualSize + availableIn
        if (total <= 0) return true
        if (work.size < total) work = ByteArray(maxOf(total, work.size * 2))
        if (residualSize > 0) System.arraycopy(residual, 0, work, 0, residualSize)
        if (availableIn > 0) {
            val duplicate = buffer.duplicate()
            duplicate.position(buffer.position())
            duplicate.get(work, residualSize, availableIn)
        }
        val completeFrames = total / frameBytes
        val consumed = completeFrames * frameBytes
        var frameBase = 0
        while (frameBase < completeFrames) {
            val count = minOf(CHUNK_FRAMES, completeFrames - frameBase)
            var frame = 0
            while (frame < count) {
                val sourceBase = (frameBase + frame) * frameBytes
                var channel = 0
                while (channel < remapper.sourceChannels) {
                    val sampleOffset = sourceBase + channel * sampleBytes
                    sourceFrame[channel] = decodeSample(work, sampleOffset)
                    channel++
                }
                val targetBase = frame * outputChannels
                if (remapper.isIdentity) {
                    var outChannel = 0
                    while (outChannel < outputChannels) {
                        outputSamples[targetBase + outChannel] = sourceFrame[outChannel]
                        outChannel++
                    }
                } else {
                    remapper.mapFrame(sourceFrame, 0, outputSamples, targetBase)
                }
                frame++
            }
            sink(outputSamples, count)
            frameBase += count
        }
        val leftover = total - consumed
        if (leftover > 0) {
            if (residual.size < leftover) residual = ByteArray(leftover)
            System.arraycopy(work, consumed, residual, 0, leftover)
            residualSize = leftover
        } else {
            residualSize = 0
        }
        return true
    }

    /** Number of incomplete trailing bytes currently retained (zero or one partial frame). */
    internal val residualBytes: Int
        get() = residualSize

    private fun decodeSample(data: ByteArray, offset: Int): Float =
        when (encoding) {
            LoudnessPcmEncoding.PCM_8_BIT ->
                ((data[offset].toInt() and 0xff) - 128) / 128f
            LoudnessPcmEncoding.PCM_16_BIT -> {
                val raw =
                    (data[offset].toInt() and 0xff) or
                        (data[offset + 1].toInt() shl 8)
                raw.toShort().toFloat() / 32768f
            }
            LoudnessPcmEncoding.PCM_24_BIT_PACKED -> {
                val low = data[offset].toInt() and 0xff
                val middle = data[offset + 1].toInt() and 0xff
                val high = data[offset + 2].toInt()
                (low or (middle shl 8) or (high shl 16)).toFloat() / 8388608f
            }
            LoudnessPcmEncoding.PCM_32_BIT -> {
                val raw =
                    (data[offset].toInt() and 0xff) or
                        ((data[offset + 1].toInt() and 0xff) shl 8) or
                        ((data[offset + 2].toInt() and 0xff) shl 16) or
                        (data[offset + 3].toInt() shl 24)
                raw.toFloat() / 2147483648f
            }
            else -> {
                val bits =
                    (data[offset].toInt() and 0xff) or
                        ((data[offset + 1].toInt() and 0xff) shl 8) or
                        ((data[offset + 2].toInt() and 0xff) shl 16) or
                        (data[offset + 3].toInt() shl 24)
                Float.fromBits(bits)
            }
        }

    private companion object {
        const val CHUNK_FRAMES = 4096
    }
}

internal data class ContainerEncoderTrim(
    val startFrames: Long,
    val endFrames: Long,
    val referenceSampleRate: Int,
    val source: String,
)

internal data class DecodeTimelineTrim(
    val trimStartFrames: Long,
    val trimEndFrames: Long,
    val source: String,
)

private const val DECODE_TRIM_MAX_SECONDS = 2L

private fun sanitizeTrimFrames(frames: Long, sampleRate: Int): Long {
    if (frames <= 0L || sampleRate <= 0) return 0L
    val maximum = sampleRate.toLong() * DECODE_TRIM_MAX_SECONDS
    return frames.coerceAtMost(maximum)
}

private fun scaleTrimFrames(frames: Long, fromRate: Int, toRate: Int): Long {
    if (frames <= 0L || toRate <= 0) return 0L
    if (fromRate <= 0 || fromRate == toRate) return frames
    val scaled = frames.toDouble() * toRate.toDouble() / fromRate.toDouble()
    if (!scaled.isFinite() || scaled <= 0.0) return 0L
    return kotlin.math.round(scaled).toLong().coerceAtLeast(1L)
}

/**
 * Pure resolver for gapless/encoder-delay trimming shared by the Android decoder and tests.
 *
 * Authoritative decoder/extractor `encoder-delay`/`encoder-padding` values win. Container
 * metadata (LAME/Xing MP3, OpusHead pre-skip, iTunes MP4 gapless metadata) is used only
 * when the format carries neither key, so the same trim is never applied twice. A negative
 * first presentation timestamp indicates pre-roll before track time zero; it is converted to
 * a frame trim and combined with the metadata trim using max rather than sum to avoid
 * double-trimming. All values are bounded to [DECODE_TRIM_MAX_SECONDS] per side.
 */
internal fun resolveDecodeTimelineTrim(
    sampleRate: Int,
    mime: String? = null,
    formatEncoderDelay: Long? = null,
    formatEncoderPadding: Long? = null,
    containerTrim: ContainerEncoderTrim? = null,
    presentationTrimFrames: Long = 0L,
): DecodeTimelineTrim {
    if (sampleRate <= 0) return DecodeTimelineTrim(0L, 0L, "none")
    val hasFormatTrim = formatEncoderDelay != null || formatEncoderPadding != null
    var startFrames: Long
    var endFrames: Long
    val source: String
    if (hasFormatTrim) {
        startFrames = sanitizeTrimFrames(formatEncoderDelay ?: 0L, sampleRate)
        endFrames = sanitizeTrimFrames(formatEncoderPadding ?: 0L, sampleRate)
        source = "format"
    } else if (containerTrim != null) {
        startFrames =
            sanitizeTrimFrames(
                scaleTrimFrames(
                    containerTrim.startFrames,
                    containerTrim.referenceSampleRate,
                    sampleRate,
                ),
                sampleRate,
            )
        endFrames =
            sanitizeTrimFrames(
                scaleTrimFrames(
                    containerTrim.endFrames,
                    containerTrim.referenceSampleRate,
                    sampleRate,
                ),
                sampleRate,
            )
        source = "container:${containerTrim.source}"
    } else {
        startFrames = 0L
        endFrames = 0L
        source = if (mime.isNullOrBlank()) "none" else "none:${mime.lowercase()}"
    }
    if (presentationTrimFrames > 0L) {
        val presentation = sanitizeTrimFrames(presentationTrimFrames, sampleRate)
        if (presentation > startFrames) startFrames = presentation
    }
    return DecodeTimelineTrim(startFrames, endFrames, source)
}

/** Converts a negative first presentation timestamp (pre-roll) to leading frames to skip. */
internal fun presentationStartTrimFrames(
    firstPresentationTimeUs: Long?,
    sampleRate: Int,
): Long {
    if (firstPresentationTimeUs == null || firstPresentationTimeUs >= 0L || sampleRate <= 0) {
        return 0L
    }
    val micros = -firstPresentationTimeUs
    val maxMicros = Long.MAX_VALUE / sampleRate.toLong()
    val safeMicros = micros.coerceAtMost(maxMicros)
    val numerator = safeMicros * sampleRate.toLong()
    return (numerator + 999_999L) / 1_000_000L
}

/**
 * Pure streaming trimmer that skips leading encoder-delay frames and drops trailing
 * encoder-padding frames while preserving chunk boundaries and bounded memory.
 */
internal class PcmTimelineTrimmer(
    private val channels: Int,
    trimStartFrames: Long,
    trimEndFrames: Long,
) {
    init {
        require(channels > 0) { "channels must be positive" }
    }

    private var skipFrames = trimStartFrames.coerceAtLeast(0L)
    private val tailLimitFrames =
        trimEndFrames.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong() / channels).toInt()
    private val tail = FloatArray(tailLimitFrames * channels)
    private var tailFrames = 0
    private var scratch = FloatArray(0)
    private     var finished = false
    var framesEmitted: Long = 0L
        private set

    fun accept(
        samples: FloatArray,
        frames: Int,
        sink: (FloatArray, Int) -> Unit,
    ) {
        if (finished || frames <= 0) return
        val availableFrames = min(frames, samples.size / channels)
        if (availableFrames <= 0) return
        var offsetFrames = 0
        var remaining = availableFrames
        if (skipFrames > 0L) {
            val skip = min(skipFrames, remaining.toLong()).toInt()
            skipFrames -= skip.toLong()
            offsetFrames += skip
            remaining -= skip
        }
        if (remaining <= 0) return
        if (tailLimitFrames == 0) {
            if (offsetFrames == 0) {
                sink(samples, remaining)
            } else {
                ensureScratch(remaining)
                System.arraycopy(
                    samples,
                    offsetFrames * channels,
                    scratch,
                    0,
                    remaining * channels,
                )
                sink(scratch, remaining)
            }
            framesEmitted += remaining
            return
        }
        val totalFrames = tailFrames + remaining
        ensureScratch(totalFrames)
        if (tailFrames > 0) {
            System.arraycopy(tail, 0, scratch, 0, tailFrames * channels)
        }
        System.arraycopy(
            samples,
            offsetFrames * channels,
            scratch,
            tailFrames * channels,
            remaining * channels,
        )
        val keepFrames = min(totalFrames, tailLimitFrames)
        val emitFrames = totalFrames - keepFrames
        if (emitFrames > 0) {
            sink(scratch, emitFrames)
            framesEmitted += emitFrames
        }
        if (keepFrames > 0) {
            System.arraycopy(scratch, emitFrames * channels, tail, 0, keepFrames * channels)
        }
        tailFrames = keepFrames
    }

    /** Drops any held trailing padding frames. */
    fun finish() {
        if (finished) return
        finished = true
        tailFrames = 0
        skipFrames = 0L
    }

    private fun ensureScratch(frames: Int) {
        val required = frames * channels
        if (scratch.size < required) scratch = FloatArray(maxOf(required, scratch.size * 2))
    }
}

private fun readFileRange(file: File, start: Long, length: Int): ByteArray? {
    if (length <= 0 || start < 0L || start >= file.length()) return null
    val bound = min(length.toLong(), file.length() - start).toInt()
    if (bound <= 0) return null
    return try {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buffer = ByteArray(bound)
            raf.readFully(buffer)
            buffer
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Reads MP3 LAME/Xing encoder delay and padding from the first MPEG audio frame. Returns
 * null when the file is not MP3, has no Xing/Info LAME tag, or metadata is malformed.
 */
internal fun parseMp3EncoderTrim(file: File): ContainerEncoderTrim? {
    if (!file.isFile || file.length() < 16L) return null
    return try {
        var startOffset = 0L
        val id3 = readFileRange(file, 0L, 10)
        if (id3 != null && id3[0] == 'I'.code.toByte() && id3[1] == 'D'.code.toByte() &&
                id3[2] == '3'.code.toByte()
        ) {
            val size =
                ((id3[6].toLong() and 0x7f) shl 21) or
                    ((id3[7].toLong() and 0x7f) shl 14) or
                    ((id3[8].toLong() and 0x7f) shl 7) or
                    (id3[9].toLong() and 0x7f)
            startOffset = 10L + size
            if ((id3[5].toInt() and 0x10) != 0) startOffset += 10L
        }
        val window = readFileRange(file, startOffset, 65_536) ?: return null
        var frameStart = -1
        var sync = 0
        while (sync <= window.size - 4) {
            val b0 = window[sync].toInt() and 0xff
            val b1 = window[sync + 1].toInt() and 0xff
            if (b0 == 0xff && (b1 and 0xe0) == 0xe0) {
                val versionBits = (b1 shr 3) and 0x03
                val layerBits = (b1 shr 1) and 0x03
                val bitrateIndex = (window[sync + 2].toInt() and 0xf0) ushr 4
                val rateIndex = (window[sync + 2].toInt() shr 2) and 0x03
                if (versionBits != 1 && layerBits != 0 && bitrateIndex != 0 &&
                        bitrateIndex != 15 && rateIndex != 3
                ) {
                    frameStart = sync
                    break
                }
            }
            sync++
        }
        if (frameStart < 0) return null
        val b1 = window[frameStart + 1].toInt() and 0xff
        val b3 = window[frameStart + 3].toInt() and 0xff
        val versionBits = (b1 shr 3) and 0x03
        val layerBits = (b1 shr 1) and 0x03
        // Layer III Xing/Info tags only (layerBits == 1).
        if (layerBits != 1) return null
        val mono = ((b3 shr 6) and 0x03) == 3
        val sideInfoSize =
            if (versionBits == 3) {
                if (mono) 17 else 32
            } else {
                if (mono) 9 else 17
            }
        val rateIndex = (window[frameStart + 2].toInt() shr 2) and 0x03
        val sampleRate =
            when (versionBits) {
                3 -> intArrayOf(44_100, 48_000, 32_000)[rateIndex]
                2 -> intArrayOf(22_050, 24_000, 16_000)[rateIndex]
                0 -> intArrayOf(11_025, 12_000, 8_000)[rateIndex]
                else -> return null
            }
        val hasCrc = (b1 and 0x01) == 0
        val crcSize = if (hasCrc) 2 else 0
        val xing = frameStart + 4 + crcSize + sideInfoSize
        if (xing + 8 > window.size) return null
        val tag = String(window, xing, 4, Charsets.ISO_8859_1)
        if (tag != "Xing" && tag != "Info") return null
        val flags =
            ((window[xing + 4].toInt() and 0xff) shl 24) or
                ((window[xing + 5].toInt() and 0xff) shl 16) or
                ((window[xing + 6].toInt() and 0xff) shl 8) or
                (window[xing + 7].toInt() and 0xff)
        var position = xing + 8
        if ((flags and 0x1) != 0) position += 4
        if ((flags and 0x2) != 0) position += 4
        if ((flags and 0x4) != 0) position += 100
        if ((flags and 0x8) != 0) position += 4
        if (position + 24 > window.size) return null
        val encoder = String(window, position, 4, Charsets.ISO_8859_1)
        val recognized =
            encoder.startsWith("LAME") ||
                encoder.startsWith("Lavf") ||
                encoder.startsWith("Lavc") ||
                encoder.startsWith("GOGO")
        if (!recognized) return null
        val d0 = window[position + 21].toInt() and 0xff
        val d1 = window[position + 22].toInt() and 0xff
        val d2 = window[position + 23].toInt() and 0xff
        val delay = ((d0 shl 4) or (d1 shr 4)).toLong()
        val padding = (((d1 and 0x0f) shl 8) or d2).toLong()
        if (delay <= 0L && padding <= 0L) return null
        ContainerEncoderTrim(delay, padding, sampleRate, "mp3-lame")
    } catch (_: Exception) {
        null
    }
}

/** Parses Ogg Opus `OpusHead` pre-skip (48 kHz samples). */
internal fun parseOpusPreSkipTrim(file: File): ContainerEncoderTrim? {
    if (!file.isFile || file.length() < 28L) return null
    return try {
        RandomAccessFile(file, "r").use { raf ->
            var position = 0L
            val limit = min(file.length(), 512L * 1024L)
            val header = ByteArray(27)
            while (position + 27L <= limit) {
                raf.seek(position)
                raf.readFully(header)
                if (
                    header[0] != 'O'.code.toByte() ||
                        header[1] != 'g'.code.toByte() ||
                        header[2] != 'g'.code.toByte() ||
                        header[3] != 'S'.code.toByte()
                ) {
                    return null
                }
                val segments = header[26].toInt() and 0xff
                val segmentTable = ByteArray(segments)
                raf.readFully(segmentTable)
                var payloadSize = 0
                for (segment in segmentTable) payloadSize += segment.toInt() and 0xff
                if (payloadSize > 0 && position + 27L + segments + payloadSize <= file.length()) {
                    val payloadStart = position + 27L + segments
                    val probeLength = min(payloadSize, 19)
                    val payload = ByteArray(probeLength)
                    raf.seek(payloadStart)
                    raf.readFully(payload)
                    val signature = String(payload, 0, min(8, payload.size), Charsets.ISO_8859_1)
                    if (signature == "OpusHead" && payload.size >= 12) {
                        val preSkip =
                            (payload[10].toInt() and 0xff) or
                                ((payload[11].toInt() and 0xff) shl 8)
                        if (preSkip > 0) {
                            return ContainerEncoderTrim(
                                preSkip.toLong(),
                                0L,
                                48_000,
                                "opus-preskip",
                            )
                        }
                        return null
                    }
                }
                position += 27L + segments + payloadSize
            }
            null
        }
    } catch (_: Exception) {
        null
    }
}

private data class Mp4BoxRange(
    val type: String,
    val start: Long,
    val dataStart: Long,
    val end: Long,
)

private class Mp4TrackRateInfo {
    var audioHandler = false
    var audioSampleEntry = false
    var timescale = 0
    var sampleEntryRate = 0
    var ascRate = 0

    fun referenceRate(): Int =
        when {
            ascRate > 0 -> ascRate
            sampleEntryRate > 0 -> sampleEntryRate
            timescale > 0 -> timescale
            else -> 0
        }
}

private fun readMp4Box(raf: RandomAccessFile, position: Long, limit: Long): Mp4BoxRange? {
    if (position < 0L || position + 8L > limit) return null
    raf.seek(position)
    val header = ByteArray(8)
    raf.readFully(header)
    var size =
        ((header[0].toLong() and 0xff) shl 24) or
            ((header[1].toLong() and 0xff) shl 16) or
            ((header[2].toLong() and 0xff) shl 8) or
            (header[3].toLong() and 0xff)
    val type = String(header, 4, 4, Charsets.ISO_8859_1)
    var dataStart = position + 8L
    if (size == 1L) {
        if (position + 16L > limit) return null
        val large = ByteArray(8)
        raf.readFully(large)
        size = 0L
        var valid = true
        for (byte in large) {
            if (size > (Long.MAX_VALUE shr 8)) {
                valid = false
                break
            }
            size = (size shl 8) or (byte.toLong() and 0xff)
        }
        if (!valid || size < 16L) return null
        dataStart = position + 16L
    } else if (size == 0L) {
        size = limit - position
    }
    if (size < dataStart - position) return null
    if (position > Long.MAX_VALUE - size) return null
    val end = position + size
    if (end > limit || end <= position) return null
    return Mp4BoxRange(type, position, dataStart, end)
}

private fun u16be(data: ByteArray, offset: Int): Int =
    ((data[offset].toInt() and 0xff) shl 8) or (data[offset + 1].toInt() and 0xff)

private fun u32be(data: ByteArray, offset: Int): Long =
    ((data[offset].toLong() and 0xff) shl 24) or
        ((data[offset + 1].toLong() and 0xff) shl 16) or
        ((data[offset + 2].toLong() and 0xff) shl 8) or
        (data[offset + 3].toLong() and 0xff)

private fun parseMp4AscSampleRate(data: ByteArray, start: Int, end: Int): Int {
    if (end - start < 2) return 0
    var bitPosition = start * 8
    val bitLimit = end * 8
    fun readBits(count: Int): Int? {
        if (count <= 0) return 0
        if (bitPosition < 0 || bitPosition + count > bitLimit) return null
        var value = 0
        var remaining = count
        while (remaining > 0) {
            val byteIndex = bitPosition / 8
            val bitOffset = bitPosition % 8
            val available = 8 - bitOffset
            val take = minOf(remaining, available)
            val shift = available - take
            val mask = (1 shl take) - 1
            val bits = ((data[byteIndex].toInt() and 0xff) shr shift) and mask
            value = (value shl take) or bits
            bitPosition += take
            remaining -= take
        }
        return value
    }
    val sampleRates =
        intArrayOf(
            96_000,
            88_200,
            64_000,
            48_000,
            44_100,
            32_000,
            24_000,
            22_050,
            16_000,
            12_000,
            11_025,
            8_000,
            7_350,
        )
    fun readFrequency(): Int {
        val index = readBits(4) ?: return 0
        if (index == 15) return readBits(24) ?: 0
        return sampleRates.getOrElse(index) { 0 }
    }
    fun readAudioObjectType(): Int {
        var type = readBits(5) ?: return 0
        if (type == 31) type = 32 + (readBits(6) ?: 0)
        return type
    }
    val objectType = readAudioObjectType()
    if (objectType <= 0) return 0
    // For explicit SBR/PS signaling the initial frequency is the core AAC rate; the extension
    // sampling frequency read later in the config is the decoded output rate.
    return readFrequency()
}

private fun parseEsdsDescriptorSampleRate(data: ByteArray, start: Int, end: Int, depth: Int): Int {
    if (depth > 6 || start >= end) return 0
    var position = start
    while (position + 2 <= end) {
        val tag = data[position].toInt() and 0xff
        position++
        var length = 0
        var lengthBytes = 0
        var finished = false
        while (position < end && lengthBytes < 4) {
            val byte = data[position].toInt() and 0xff
            position++
            length = (length shl 7) or (byte and 0x7f)
            lengthBytes++
            if (byte and 0x80 == 0) {
                finished = true
                break
            }
        }
        if (!finished) return 0
        val descriptorEnd = minOf(end, position + length)
        if (descriptorEnd < position) return 0
        when (tag) {
            0x03 -> {
                if (position + 3 <= descriptorEnd) {
                    val flags = data[position + 2].toInt() and 0xff
                    var child = position + 3
                    if (flags and 0x80 != 0) child += 2
                    if (flags and 0x40 != 0 && child < descriptorEnd) {
                        val urlLength = data[child].toInt() and 0xff
                        child += 1 + urlLength
                    }
                    if (flags and 0x20 != 0) child += 2
                    if (child < descriptorEnd) {
                        val nested = parseEsdsDescriptorSampleRate(data, child, descriptorEnd, depth + 1)
                        if (nested > 0) return nested
                    }
                }
            }
            0x04 -> {
                if (position + 13 <= descriptorEnd) {
                    val nested =
                        parseEsdsDescriptorSampleRate(
                            data,
                            position + 13,
                            descriptorEnd,
                            depth + 1,
                        )
                    if (nested > 0) return nested
                }
            }
            0x05 -> {
                val ascEnd = minOf(descriptorEnd, position + 16)
                val rate = parseMp4AscSampleRate(data, position, ascEnd)
                if (rate > 0) return rate
            }
        }
        if (descriptorEnd <= position) break
        position = descriptorEnd
    }
    return 0
}

private fun parseMp4AudioReferenceSampleRate(file: File): Int {
    if (!file.isFile || file.length() < 16L) return 0
    return try {
        RandomAccessFile(file, "r").use { raf ->
            val limit = file.length()
            val tracks = ArrayList<Mp4TrackRateInfo>()
            var scannedBoxes = 0
            val maxBoxes = 4096

            fun readRange(box: Mp4BoxRange, length: Int): ByteArray? {
                val available = minOf(length.toLong(), box.end - box.dataStart).toInt()
                if (available <= 0) return null
                raf.seek(box.dataStart)
                val buffer = ByteArray(available)
                raf.readFully(buffer)
                return buffer
            }

            fun scanEsds(box: Mp4BoxRange): Int {
                val available = minOf(65_536L, box.end - box.dataStart).toInt()
                if (available <= 4) return 0
                raf.seek(box.dataStart + 4L)
                val payload = ByteArray(available - 4)
                raf.readFully(payload)
                return parseEsdsDescriptorSampleRate(payload, 0, payload.size, 0)
            }

            fun scanSampleEntryChildren(
                start: Long,
                end: Long,
                info: Mp4TrackRateInfo,
                depth: Int,
            ) {
                if (depth > 6) return
                var position = start
                while (position + 8L <= end && scannedBoxes++ < maxBoxes) {
                    val child = readMp4Box(raf, position, end) ?: break
                    when (child.type) {
                        "esds" -> {
                            val rate = scanEsds(child)
                            if (rate > 0 && info.ascRate == 0) info.ascRate = rate
                        }
                        "wave" -> scanSampleEntryChildren(child.dataStart, child.end, info, depth + 1)
                    }
                    position = child.end
                }
            }

            fun scanStsd(box: Mp4BoxRange, info: Mp4TrackRateInfo) {
                val header = readRange(box, 8) ?: return
                if (header.size < 8) return
                val entryCount = u32be(header, 4).coerceAtMost(32L).toInt()
                var position = box.dataStart + 8L
                var entryIndex = 0
                while (
                    entryIndex < entryCount &&
                        position + 8L <= box.end &&
                        scannedBoxes++ < maxBoxes
                ) {
                    val entry = readMp4Box(raf, position, box.end) ?: break
                    val audioEntry =
                        entry.type == "mp4a" ||
                            entry.type == "enca" ||
                            entry.type == "alac" ||
                            entry.type == "ac-3" ||
                            entry.type == "ec-3" ||
                            entry.type == "Opus" ||
                            entry.type == "fLaC"
                    if (audioEntry) {
                        info.audioSampleEntry = true
                        val fields = readRange(entry, 32)
                        if (fields != null && fields.size >= 28) {
                            val version = u16be(fields, 8)
                            val fixedRate = (u32be(fields, 24) ushr 16).toInt()
                            if (fixedRate > 0 && info.sampleEntryRate == 0) {
                                info.sampleEntryRate = fixedRate
                            }
                            val extra =
                                when (version) {
                                    1 -> 16
                                    2 -> 36
                                    else -> 0
                                }
                            scanSampleEntryChildren(
                                entry.dataStart + 28L + extra,
                                entry.end,
                                info,
                                0,
                            )
                        }
                    }
                    if (entry.end <= position) break
                    position = entry.end
                    entryIndex++
                }
            }

            fun scanTrak(start: Long, end: Long, info: Mp4TrackRateInfo, depth: Int) {
                if (depth > 8) return
                var position = start
                while (position + 8L <= end && scannedBoxes++ < maxBoxes) {
                    val box = readMp4Box(raf, position, end) ?: break
                    when (box.type) {
                        "mdia",
                        "minf",
                        "stbl",
                        "edts" -> scanTrak(box.dataStart, box.end, info, depth + 1)
                        "hdlr" -> {
                            val fields = readRange(box, 12)
                            if (fields != null && fields.size >= 12) {
                                val handler = String(fields, 8, 4, Charsets.ISO_8859_1)
                                if (handler == "soun") info.audioHandler = true
                            }
                        }
                        "mdhd" -> {
                            val fields = readRange(box, 32)
                            if (fields != null && fields.size >= 20) {
                                val version = fields[0].toInt() and 0xff
                                val offset = if (version == 1) 20 else 12
                                if (fields.size >= offset + 4) {
                                    val scale = u32be(fields, offset)
                                    if (scale > 0L && scale <= 1_000_000L) {
                                        info.timescale = scale.toInt()
                                    }
                                }
                            }
                        }
                        "stsd" -> scanStsd(box, info)
                    }
                    if (box.end <= position) break
                    position = box.end
                }
            }

            fun scanTop(start: Long, end: Long, depth: Int) {
                if (depth > 6) return
                var position = start
                while (position + 8L <= end && scannedBoxes++ < maxBoxes) {
                    val box = readMp4Box(raf, position, end) ?: break
                    when (box.type) {
                        "moov" -> scanTop(box.dataStart, box.end, depth + 1)
                        "trak" -> {
                            val info = Mp4TrackRateInfo()
                            scanTrak(box.dataStart, box.end, info, 0)
                            tracks.add(info)
                        }
                    }
                    if (box.end <= position) break
                    position = box.end
                }
            }

            scanTop(0L, limit, 0)
            val audioTracks =
                tracks.filter {
                    it.audioHandler || it.audioSampleEntry || it.ascRate > 0
                }
            val preferredRate =
                audioTracks.firstOrNull { it.referenceRate() > 0 }?.referenceRate() ?: 0
            if (preferredRate > 0) return@use preferredRate
            val audioTimescale =
                audioTracks.firstOrNull { it.timescale > 0 }?.timescale ?: 0
            if (audioTimescale > 0) return@use audioTimescale
            tracks.firstOrNull { it.timescale > 0 }?.timescale ?: 0
        }
    } catch (_: Exception) {
        0
    }
}

/** Parses iTunes `iTunSMPB` gapless metadata in an MP4/M4A file when present. */
internal fun parseMp4EncoderTrim(
    file: File,
    referenceSampleRate: Int = 0,
): ContainerEncoderTrim? {
    if (!file.isFile || file.length() < 32L) return null
    return try {
        val marker = "iTunSMPB".toByteArray(Charsets.ISO_8859_1)
        val length = file.length()
        val windowSize = 2 * 1024 * 1024
        val windows =
            buildList {
                add(0L)
                val tailStart = (length - windowSize).coerceAtLeast(0L)
                if (tailStart > 0L) add(tailStart)
            }
        for (windowStart in windows) {
            val data = readFileRange(file, windowStart, windowSize) ?: continue
            var index = 0
            while (index <= data.size - marker.size) {
                var matches = true
                var offset = 0
                while (offset < marker.size) {
                    if (data[index + offset] != marker[offset]) {
                        matches = false
                        break
                    }
                    offset++
                }
                if (matches) {
                    var cursor = index + marker.size
                    val tokens = ArrayList<Long>(4)
                    while (cursor < data.size && tokens.size < 4) {
                        while (cursor < data.size && !isHexAscii(data[cursor])) cursor++
                        if (cursor >= data.size) break
                        val start = cursor
                        while (cursor < data.size && isHexAscii(data[cursor]) && cursor - start < 16) {
                            cursor++
                        }
                        if (cursor - start < 8) continue
                        val token = String(data, start, cursor - start, Charsets.ISO_8859_1)
                        val parsed = token.toLongOrNull(16) ?: break
                        tokens.add(parsed)
                    }
                    if (tokens.size >= 3) {
                        val delay = tokens[1]
                        val padding = tokens[2]
                        if (delay > 0L || padding > 0L) {
                            val rate =
                                parseMp4AudioReferenceSampleRate(file).takeIf { it > 0 }
                                    ?: referenceSampleRate.takeIf { it > 0 }
                                    ?: 0
                            return ContainerEncoderTrim(
                                delay,
                                padding,
                                rate,
                                "mp4-itunsmpb",
                            )
                        }
                    }
                }
                index++
            }
        }
        null
    } catch (_: Exception) {
        null
    }
}

private fun isHexAscii(value: Byte): Boolean {
    val character = value.toInt() and 0xff
    return (character in '0'.code..'9'.code) ||
        (character in 'a'.code..'f'.code) ||
        (character in 'A'.code..'F'.code)
}

/** Best-effort container-level encoder trim detection by MIME type. */
internal fun parseContainerEncoderTrim(
    file: File,
    mime: String?,
    referenceSampleRate: Int = 0,
): ContainerEncoderTrim? {
    val lower = mime?.lowercase().orEmpty()
    return when {
        lower == "audio/mpeg" || lower == "audio/mp3" -> parseMp3EncoderTrim(file)
        lower == "audio/opus" || lower == "audio/ogg" -> parseOpusPreSkipTrim(file)
        lower == "audio/mp4" ||
            lower == "audio/mp4a-latm" ||
            lower == "audio/aac" ||
            lower.contains("mp4") ||
            lower.contains("aac") -> parseMp4EncoderTrim(file, referenceSampleRate)
        else -> null
    }
}

/** Canonical loudness/envelope/mix meter pipeline fed with already-normalized chunks. */
internal class LoudnessMeterPipeline(
    val sampleRate: Int,
    channels: Int,
    withMix: Boolean,
) {
    val meter = LoudnessMeter(sampleRate, channels)
    val envelopeMeter = EnvelopeMeter(sampleRate, channels)
    val mixAnalyzer = if (withMix) MixAnalyzer(sampleRate, channels) else null
    var framesAccepted: Long = 0L
        private set

    fun accept(samples: FloatArray, frames: Int) {
        if (frames <= 0) return
        framesAccepted += frames
        meter.accept(samples, frames)
        envelopeMeter.accept(samples, frames)
        mixAnalyzer?.accept(samples, frames)
    }

    fun finish(): LoudnessAnalysis =
        meter.finish().copy(
            envelope = envelopeMeter.finish(),
            mix = mixAnalyzer?.finish(),
        )
}

/**
 * Decoding sink used by Android: one PCM decoder feeds the canonical meters. The Android
 * analyzer recreates this sink when a codec publishes an authoritative output format before
 * any frames have been accepted.
 */
internal class LoudnessPcmSink(
    val sampleRate: Int,
    val encoding: Int,
    val sourceChannels: Int,
    val channelMask: Int,
    withMix: Boolean,
    val trimStartFrames: Long = 0L,
    val trimEndFrames: Long = 0L,
) {
    val remapper: LoudnessChannelRemapper = LoudnessChannelRemapper(sourceChannels, channelMask)
    val pipeline = LoudnessMeterPipeline(sampleRate, remapper.outputChannels, withMix)
    val decoder = LoudnessPcmDecoder(encoding, remapper)
    private val trimmer =
        PcmTimelineTrimmer(remapper.outputChannels, trimStartFrames, trimEndFrames)
    val framesAccepted: Long
        get() = pipeline.framesAccepted
    val framesTrimmedAtStart: Long
        get() = trimStartFrames.coerceAtLeast(0L).coerceAtMost(framesDecoded)
    private var framesDecoded: Long = 0L

    fun matches(sampleRate: Int, encoding: Int, sourceChannels: Int, channelMask: Int): Boolean =
        this.sampleRate == sampleRate &&
            this.encoding == encoding &&
            this.sourceChannels == sourceChannels &&
            this.channelMask == channelMask

    fun feed(buffer: ByteBuffer): Boolean =
        decoder.feed(buffer) { samples, frames ->
            framesDecoded += frames.toLong()
            trimmer.accept(samples, frames) { trimmed, count -> pipeline.accept(trimmed, count) }
        }

    fun finish(): LoudnessAnalysis {
        trimmer.finish()
        return pipeline.finish()
    }
}

internal data class WavPcmHeader(
    val encoding: Int,
    val channels: Int,
    val sampleRate: Int,
    val channelMask: Int = 0,
)

/**
 * Reads the RIFF/WAVE `fmt ` chunk to infer PCM encoding/rate/channels. Bounded and
 * defensive: malformed, non-WAV or unsupported headers return null.
 */
internal fun parseWavPcmHeader(file: File): WavPcmHeader? {
    if (!file.isFile || file.length() < 12L) return null
    return try {
        FileInputStream(file).use { input ->
            val header = ByteArray(12)
            if (!readFully(input, header) ||
                header.ascii(0, 4) != "RIFF" ||
                header.ascii(8, 4) != "WAVE"
            ) {
                return null
            }
            var scanned = 0L
            var chunks = 0
            val maxScan = 4L * 1024 * 1024
            while (scanned < maxScan && chunks++ < 1024) {
                val chunkHeader = ByteArray(8)
                if (!readFully(input, chunkHeader)) return null
                scanned += 8
                val id = chunkHeader.ascii(0, 4)
                val size =
                    ((chunkHeader[4].toLong() and 0xff) or
                        ((chunkHeader[5].toLong() and 0xff) shl 8) or
                        ((chunkHeader[6].toLong() and 0xff) shl 16) or
                        ((chunkHeader[7].toLong() and 0xff) shl 24))
                if (size < 0L || size > maxScan) return null
                if (id == "fmt ") {
                    if (size < 16L) return null
                    val length = minOf(size, 40L).toInt()
                    val body = ByteArray(length)
                    if (!readFully(input, body)) return null
                    return parseWavFmt(body)
                }
                if (id == "data") return null
                if (!skipFully(input, size + (size and 1L))) return null
                scanned += size + (size and 1L)
            }
            null
        }
    } catch (_: Exception) {
        null
    }
}

private fun parseWavFmt(body: ByteArray): WavPcmHeader? {
    if (body.size < 16) return null
    fun u16(offset: Int): Int =
        (body[offset].toInt() and 0xff) or ((body[offset + 1].toInt() and 0xff) shl 8)
    fun u32(offset: Int): Long =
        (body[offset].toLong() and 0xff) or
            ((body[offset + 1].toLong() and 0xff) shl 8) or
            ((body[offset + 2].toLong() and 0xff) shl 16) or
            ((body[offset + 3].toLong() and 0xff) shl 24)
    var format = u16(0)
    val channels = u16(2)
    val sampleRateLong = u32(4)
    val bits = u16(14)
    var channelMask = 0
    if (format == 0xFFFE && body.size >= 40) {
        // WAVE speaker bits are 0-based; Android CHANNEL_OUT bits start at bit 2.
        channelMask = wavChannelMaskToAndroid(u32(20).toInt())
        format = u16(24)
    }
    if (channels <= 0 || sampleRateLong <= 0L || sampleRateLong > Int.MAX_VALUE) return null
    val encoding =
        when (format) {
            1 ->
                when (bits) {
                    8 -> LoudnessPcmEncoding.PCM_8_BIT
                    16 -> LoudnessPcmEncoding.PCM_16_BIT
                    24 -> LoudnessPcmEncoding.PCM_24_BIT_PACKED
                    32 -> LoudnessPcmEncoding.PCM_32_BIT
                    else -> return null
                }
            3 -> if (bits == 32) LoudnessPcmEncoding.PCM_FLOAT else return null
            else -> return null
        }
    return WavPcmHeader(encoding, channels, sampleRateLong.toInt(), channelMask)
}

private fun ByteArray.ascii(offset: Int, length: Int): String =
    String(this, offset, length, Charsets.ISO_8859_1)

private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
    var read = 0
    while (read < buffer.size) {
        val count = input.read(buffer, read, buffer.size - read)
        if (count <= 0) return false
        read += count
    }
    return true
}

private fun skipFully(input: InputStream, count: Long): Boolean {
    var remaining = count
    val scratch = ByteArray(minOf(8192L, count.coerceAtLeast(0L)).toInt().coerceAtLeast(1))
    while (remaining > 0L) {
        val skipped = input.skip(remaining)
        if (skipped > 0L) {
            remaining -= skipped
            continue
        }
        val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
        if (read <= 0) return false
        remaining -= read.toLong()
    }
    return true
}
