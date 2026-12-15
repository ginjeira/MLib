package app.spotygram

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.roundToInt

/** ReplayGain values stored in a local audio file's tags. */
data class ReplayGainInfo(
    val gainDb: Float,
    val peak: Float?,
    val albumGainDb: Float? = null,
    val albumPeak: Float? = null,
    /**
     * Explicit per-track ReplayGain gain when the file carries one. Album-only tags keep
     * [gainDb] populated for legacy readers but leave this null, so measured-mode fallback
     * never treats an album value as a per-track gain.
     */
    val trackGainDb: Float? = gainDb,
)

/**
 * Outcome of a local ReplayGain lookup. [Ready] with a null info means "resolved, no tags";
 * [NotReady] means the path/file is not available yet, so no overlap may start against it.
 */
sealed class ReplayGainLookup {
    data class Ready(val info: ReplayGainInfo?) : ReplayGainLookup()
    data object NotReady : ReplayGainLookup()
}

/** True only when the lookup has completed, even if it completed without tags. */
val ReplayGainLookup.resolved: Boolean
    get() = this is ReplayGainLookup.Ready

val ReplayGainLookup.infoOrNull: ReplayGainInfo?
    get() = (this as? ReplayGainLookup.Ready)?.info

/**
 * Target held by the inactive engine for the preloaded next item. [ready] is only true after
 * the lookup resolves; [info] may legitimately be null (no ReplayGain tags). [target] carries
 * the resolved policy decision (measured, ReplayGain or neutral) that Android applies.
 * An unresolved target never matches, which keeps the overlap gate deterministic.
 */
data class NextGainTarget(
    val id: String?,
    val info: ReplayGainInfo?,
    val ready: Boolean,
    val target: GainTarget? = null,
) {
    val resolved: Boolean
        get() = ready && id != null

    fun matches(mediaId: String?): Boolean = resolved && id == mediaId

    fun cleared(): NextGainTarget = NONE

    companion object {
        val NONE = NextGainTarget(null, null, false, null)
    }
}

/** Overlap gate: the next item must have a resolved target (a null gain is a known value). */
fun crossfadeTargetResolved(nextId: String?, target: NextGainTarget): Boolean =
    nextId != null && target.matches(nextId)

/**
 * True when the preloaded next target must be (re)resolved. A target that finished `NotReady`
 * is retried when no lookup is in flight, so a file that becomes available while the track is
 * still current can still authorize the overlap.
 */
fun shouldPreloadNextGain(
    nextId: String?,
    target: NextGainTarget,
    lookupInFlight: Boolean,
): Boolean {
    if (nextId == null) return false
    if (target.id != nextId) return true
    return !target.ready && !lookupInFlight
}

/**
 * Minimal, read-only ReplayGain tag reader. It understands ID3v2 TXXX frames (MP3),
 * FLAC Vorbis comments, Ogg Vorbis/Opus comment headers and MP4/M4A freeform tags.
 * Container formats without these tags return `null` instead of throwing. Reads are
 * bounded so a malformed tag cannot exhaust memory.
 */
object ReplayGain {
    fun read(file: File): ReplayGainInfo? =
        try {
            if (!file.isFile || file.length() <= 0L) null
            else {
                val magic = ByteArray(12)
                val count = FileInputStream(file).use { readFully(it, magic) }
                when {
                    count >= 3 && magic.isId3Header() -> readId3(file)
                    count >= 4 && magic.isFlacHeader() -> readFlac(file)
                    count >= 4 && magic.isOggHeader() -> ReplayGainOgg.read(file)
                    count >= 8 && magic.isMp4Header() -> ReplayGainMp4.read(file)
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }

    /**
     * Converts a tag into `LoudnessEnhancer` millibels. The track gain and preamp are
     * summed, the result is limited by the track peak (`-20*log10(peak)`) to avoid
     * clipping, then clamped to [-15, maxBoostDb] dB. Returns `null` when normalization
     * is disabled or the values are unusable.
     */
    fun normalizedGainMb(
        info: ReplayGainInfo,
        enabled: Boolean,
        preampDb: Float,
        maxBoostDb: Float = 12f,
    ): Int? {
        if (!enabled || !info.gainDb.isFinite()) return null
        val preamp = if (preampDb.isFinite()) preampDb else 0f
        val boost = if (maxBoostDb.isFinite()) maxBoostDb else 12f
        var gain = info.gainDb + preamp
        val peak = info.peak
        if (peak != null && peak.isFinite() && peak > 0f) {
            val peakLimit = (-20.0 * log10(peak.toDouble())).toFloat()
            gain = min(gain, peakLimit)
        }
        gain = gain.coerceIn(-15f, if (boost >= -15f) boost else -15f)
        if (!gain.isFinite()) return null
        return (gain * 100f).roundToInt()
    }
}

/** Convenience alias for callers that only import the gain policy. */
fun normalizedGainMb(
    info: ReplayGainInfo,
    enabled: Boolean,
    preampDb: Float,
    maxBoostDb: Float = 12f,
): Int? = ReplayGain.normalizedGainMb(info, enabled, preampDb, maxBoostDb)

private const val MAX_ID3_TAG_BYTES = 8 * 1024 * 1024
private const val MAX_FLAC_METADATA_BYTES = 8 * 1024 * 1024
private const val MAX_VORBIS_COMMENTS = 4096

private fun ByteArray.isId3Header() =
    this[0] == 'I'.code.toByte() &&
        this[1] == 'D'.code.toByte() &&
        this[2] == '3'.code.toByte() &&
        this[3].toInt() and 0xff in 2..4

private fun ByteArray.isFlacHeader() =
    this[0] == 'f'.code.toByte() &&
        this[1] == 'L'.code.toByte() &&
        this[2] == 'a'.code.toByte() &&
        this[3] == 'C'.code.toByte()

private fun ByteArray.isOggHeader() =
    this[0] == 'O'.code.toByte() &&
        this[1] == 'g'.code.toByte() &&
        this[2] == 'g'.code.toByte() &&
        this[3] == 'S'.code.toByte()

private fun ByteArray.isMp4Header() =
    this[4] == 'f'.code.toByte() &&
        this[5] == 't'.code.toByte() &&
        this[6] == 'y'.code.toByte() &&
        this[7] == 'p'.code.toByte()

private fun readFully(input: InputStream, buffer: ByteArray): Int {
    var read = 0
    while (read < buffer.size) {
        val count = input.read(buffer, read, buffer.size - read)
        if (count < 0) break
        if (count == 0) break
        read += count
    }
    return read
}

private fun skipFully(input: InputStream, count: Long): Boolean {
    var remaining = count
    val buffer = ByteArray(8192)
    while (remaining > 0) {
        val skipped = input.skip(remaining)
        if (skipped > 0) {
            remaining -= skipped
            continue
        }
        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (read <= 0) return false
        remaining -= read
    }
    return true
}

private fun readId3(file: File): ReplayGainInfo? {
    FileInputStream(file).use { input ->
        val header = ByteArray(10)
        if (readFully(input, header) != header.size) return null
        if (!header.isId3Header()) return null
        val version = header[3].toInt() and 0xff
        val flags = header[5].toInt() and 0xff
        val declared = syncSafe(header, 6).toLong()
        val available = (file.length() - header.size).coerceAtLeast(0L)
        val bodySize = minOf(declared, available, MAX_ID3_TAG_BYTES.toLong())
        if (bodySize <= 0L) return null
        val body = ByteArray(bodySize.toInt())
        if (readFully(input, body) != body.size) return null
        return parseId3Frames(body, version, flags)
    }
}

private fun parseId3Frames(body: ByteArray, version: Int, flags: Int): ReplayGainInfo? {
    var pos = 0
    if (version != 2 && flags and 0x40 != 0) {
        if (body.size < 4) return null
        val extended =
            if (version == 4) syncSafe(body, 0).toLong()
            else u32(body, 0)
        val skip = if (version == 4) extended else extended + 4
        if (skip <= 0L || skip > body.size) return null
        pos = skip.toInt()
    }
    var gain: Float? = null
    var peak: Float? = null
    var albumGain: Float? = null
    var albumPeak: Float? = null
    fun accept(key: String, value: String) {
        when (key.trim().uppercase()) {
            "REPLAYGAIN_TRACK_GAIN" -> if (gain == null) gain = parseNumber(value)
            "REPLAYGAIN_TRACK_PEAK" -> if (peak == null) peak = parseNumber(value)
            "REPLAYGAIN_ALBUM_GAIN" -> if (albumGain == null) albumGain = parseNumber(value)
            "REPLAYGAIN_ALBUM_PEAK" -> if (albumPeak == null) albumPeak = parseNumber(value)
        }
    }
    while (pos < body.size) {
        if (body[pos] == 0.toByte()) break // Padding starts here.
        if (version == 2) {
            if (pos + 6 > body.size) break
            val id = String(body, pos, 3, Charsets.ISO_8859_1)
            val size = u24(body, pos + 3)
            pos += 6
            if (size <= 0 || size > body.size - pos) break
            val end = pos + size
            if (id == "TXX") parseTxxx(body, pos, end)?.let { (key, value) -> accept(key, value) }
            pos = end
        } else {
            if (pos + 10 > body.size) break
            val id = String(body, pos, 4, Charsets.ISO_8859_1)
            val size = if (version == 4) syncSafe(body, pos + 4).toLong() else u32(body, pos + 4)
            pos += 10
            if (size <= 0L || size > body.size - pos) break
            val end = pos + size.toInt()
            if (id == "TXXX") parseTxxx(body, pos, end)?.let { (key, value) -> accept(key, value) }
            pos = end
        }
    }
    val effectiveGain = gain ?: albumGain ?: return null
    return ReplayGainInfo(effectiveGain, peak, albumGain, albumPeak, gain)
}

/** Parses a TXXX frame, returning the description/value pair. */
private fun parseTxxx(data: ByteArray, start: Int, end: Int): Pair<String, String>? {
    if (end - start < 3) return null
    val encoding = data[start].toInt() and 0xff
    if (encoding !in 0..3) return null
    val wide = encoding == 1 || encoding == 2
    val descriptionStart = start + 1
    val descriptionEnd = findTerminator(data, descriptionStart, end, wide)
    if (descriptionEnd < 0) return null
    val valueStart = descriptionEnd + if (wide) 2 else 1
    if (valueStart > end) return null
    val valueEnd =
        findTerminator(data, valueStart, end, wide).let { if (it >= 0) it else end }
    val description = decodeText(data, descriptionStart, descriptionEnd, encoding)
    val value = decodeText(data, valueStart, valueEnd, encoding)
    return description.trim().trim('\u0000') to value.trim().trim('\u0000')
}

private fun findTerminator(data: ByteArray, start: Int, end: Int, wide: Boolean): Int {
    if (wide) {
        var index = start
        while (index + 1 < end) {
            if (data[index] == 0.toByte() && data[index + 1] == 0.toByte()) return index
            index += 2
        }
    } else {
        var index = start
        while (index < end) {
            if (data[index] == 0.toByte()) return index
            index++
        }
    }
    return -1
}

private fun decodeText(data: ByteArray, start: Int, end: Int, encoding: Int): String =
    when (encoding) {
        0 -> String(data, start, end - start, Charsets.ISO_8859_1)
        1 -> String(data, start, end - start, Charsets.UTF_16)
        2 -> String(data, start, end - start, Charsets.UTF_16BE)
        else -> String(data, start, end - start, Charsets.UTF_8)
    }

private fun readFlac(file: File): ReplayGainInfo? {
    FileInputStream(file).use { input ->
        val magic = ByteArray(4)
        if (readFully(input, magic) != magic.size || !magic.isFlacHeader()) return null
        var total = 0L
        while (true) {
            val header = ByteArray(4)
            if (readFully(input, header) != header.size) return null
            val last = header[0].toInt() and 0x80 != 0
            val type = header[0].toInt() and 0x7f
            val length =
                ((header[1].toInt() and 0xff) shl 16) or
                    ((header[2].toInt() and 0xff) shl 8) or
                    (header[3].toInt() and 0xff)
            total += length
            if (length < 0 || total > MAX_FLAC_METADATA_BYTES) return null
            if (type == 4) {
                val block = ByteArray(length)
                if (readFully(input, block) != block.size) return null
                return parseVorbisComment(block)
            }
            if (!skipFully(input, length.toLong())) return null
            if (last) return null
        }
    }
}

private fun parseVorbisComment(block: ByteArray): ReplayGainInfo? {
    var pos = 0
    fun readLittleEndian(): Long? {
        if (pos + 4 > block.size) return null
        val value =
            (block[pos].toLong() and 0xff) or
                ((block[pos + 1].toLong() and 0xff) shl 8) or
                ((block[pos + 2].toLong() and 0xff) shl 16) or
                ((block[pos + 3].toLong() and 0xff) shl 24)
        pos += 4
        return value
    }
    val vendorLength = readLittleEndian() ?: return null
    if (vendorLength < 0L || vendorLength > block.size - pos) return null
    pos += vendorLength.toInt()
    val count = readLittleEndian() ?: return null
    var gain: Float? = null
    var peak: Float? = null
    var albumGain: Float? = null
    var albumPeak: Float? = null
    var index = 0L
    while (index < count && index < MAX_VORBIS_COMMENTS) {
        val length = readLittleEndian() ?: return null
        if (length < 0L || length > block.size - pos) return null
        val end = pos + length.toInt()
        val comment = String(block, pos, length.toInt(), Charsets.UTF_8)
        val separator = comment.indexOf('=')
        if (separator > 0) {
            val key = comment.substring(0, separator).trim().uppercase()
            val value = comment.substring(separator + 1)
            when (key) {
                "REPLAYGAIN_TRACK_GAIN" -> if (gain == null) gain = parseNumber(value)
                "REPLAYGAIN_TRACK_PEAK" -> if (peak == null) peak = parseNumber(value)
                "REPLAYGAIN_ALBUM_GAIN" -> if (albumGain == null) albumGain = parseNumber(value)
                "REPLAYGAIN_ALBUM_PEAK" -> if (albumPeak == null) albumPeak = parseNumber(value)
            }
        }
        pos = end
        index++
    }
    val effectiveGain = gain ?: albumGain ?: return null
    return ReplayGainInfo(effectiveGain, peak, albumGain, albumPeak, gain)
}

private fun parseNumber(value: String): Float? {
    val token = value.trim().trim('\u0000').split(' ', '\t').firstOrNull() ?: return null
    return token.toFloatOrNull()?.takeIf { it.isFinite() }
}

private fun syncSafe(data: ByteArray, offset: Int): Int =
    ((data[offset].toInt() and 0x7f) shl 21) or
        ((data[offset + 1].toInt() and 0x7f) shl 14) or
        ((data[offset + 2].toInt() and 0x7f) shl 7) or
        (data[offset + 3].toInt() and 0x7f)

private fun u24(data: ByteArray, offset: Int): Int =
    ((data[offset].toInt() and 0xff) shl 16) or
        ((data[offset + 1].toInt() and 0xff) shl 8) or
        (data[offset + 2].toInt() and 0xff)

private fun u32(data: ByteArray, offset: Int): Long =
    ((data[offset].toLong() and 0xff) shl 24) or
        ((data[offset + 1].toLong() and 0xff) shl 16) or
        ((data[offset + 2].toLong() and 0xff) shl 8) or
        (data[offset + 3].toLong() and 0xff)
