package app.spotygram

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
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
) {
    val remapper: LoudnessChannelRemapper = LoudnessChannelRemapper(sourceChannels, channelMask)
    val pipeline = LoudnessMeterPipeline(sampleRate, remapper.outputChannels, withMix)
    val decoder = LoudnessPcmDecoder(encoding, remapper)
    val framesAccepted: Long
        get() = pipeline.framesAccepted

    fun matches(sampleRate: Int, encoding: Int, sourceChannels: Int, channelMask: Int): Boolean =
        this.sampleRate == sampleRate &&
            this.encoding == encoding &&
            this.sourceChannels == sourceChannels &&
            this.channelMask == channelMask

    fun feed(buffer: ByteBuffer): Boolean =
        decoder.feed(buffer) { samples, frames -> pipeline.accept(samples, frames) }

    fun finish(): LoudnessAnalysis = pipeline.finish()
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
