package app.spotygram

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.min

private const val MAX_MP4_BYTES = 8 * 1024 * 1024
private const val MAX_MP4_ATOMS = 8192
private const val MAX_MP4_TEXT_BYTES = 4096
private const val MAX_MP4_VALUE_BYTES = 4096

/**
 * Bounded ISO-BMFF (MP4/M4A) ReplayGain reader.
 *
 * Navigates `moov/udta/meta/ilst` and reads Apple freeform (`----`) items whose
 * `mean`/`name` identify a ReplayGain key. `iTunNORM` is deliberately ignored: its
 * undocumented scaling is not applied without a fixture-backed conversion, so the
 * on-demand Android measurement remains authoritative.
 */
internal object ReplayGainMp4 {
    fun read(file: File): ReplayGainInfo? =
        try {
            val limit = min(file.length(), MAX_MP4_BYTES.toLong()).toInt()
            if (limit < 8) null
            else {
                val data = ByteArray(limit)
                val count = FileInputStream(file).use { readPrefix(it, data) }
                if (count < 8) null else Mp4Parser(data, count).read()
            }
        } catch (_: Exception) {
            null
        }
}

private fun readPrefix(input: InputStream, buffer: ByteArray): Int {
    var read = 0
    while (read < buffer.size) {
        val count = input.read(buffer, read, buffer.size - read)
        if (count <= 0) break
        read += count
    }
    return read
}

private data class Box(val type: String, val contentStart: Int, val end: Int)

private class Mp4Parser(private val data: ByteArray, private val size: Int) {
    private var remainingAtoms = MAX_MP4_ATOMS

    fun read(): ReplayGainInfo? {
        val moov = findChild(0, size, "moov") ?: return null
        val udta = findChild(moov.contentStart, moov.end, "udta") ?: return null
        val meta = findChild(udta.contentStart, udta.end, "meta") ?: return null
        val metaChildren = meta.contentStart + 4
        if (metaChildren > meta.end) return null
        val ilst = findChild(metaChildren, meta.end, "ilst") ?: return null
        return parseIlst(ilst)
    }

    private fun parseIlst(ilst: Box): ReplayGainInfo? {
        var gain: Float? = null
        var peak: Float? = null
        var albumGain: Float? = null
        var albumPeak: Float? = null

        fun accept(fullName: String, shortName: String, value: String) {
            val full = fullName.lowercase().trim()
            val short = shortName.lowercase().trim()
            fun matches(key: String): Boolean =
                full == key ||
                    full == "com.apple.itunes:$key" ||
                    full.endsWith(":$key") ||
                    short == key
            when {
                matches("replaygain_track_gain") -> if (gain == null) gain = parseNumber(value)
                matches("replaygain_track_peak") -> if (peak == null) peak = parseNumber(value)
                matches("replaygain_album_gain") -> if (albumGain == null) albumGain = parseNumber(value)
                matches("replaygain_album_peak") -> if (albumPeak == null) albumPeak = parseNumber(value)
            }
        }

        forEachChild(ilst.contentStart, ilst.end) { item ->
            if (item.type == "----") parseFreeform(item, ::accept)
        }

        val effectiveGain = gain ?: albumGain ?: return null
        return ReplayGainInfo(effectiveGain, peak, albumGain, albumPeak, gain)
    }

    private fun parseFreeform(item: Box, accept: (String, String, String) -> Unit) {
        var mean = ""
        var name = ""
        var dataBox: Box? = null
        forEachChild(item.contentStart, item.end) { child ->
            when (child.type) {
                "mean" -> mean = readFullBoxString(child)
                "name" -> name = readFullBoxString(child)
                "data" -> if (dataBox == null) dataBox = child
            }
        }
        if (name.isBlank()) return
        val value = dataBox?.let { readDataValue(it) } ?: return
        accept("$mean:$name", name, value)
    }

    private fun findChild(start: Int, end: Int, type: String): Box? {
        var result: Box? = null
        forEachChild(start, end) { box ->
            if (result == null && box.type == type) result = box
        }
        return result
    }

    private fun forEachChild(start: Int, end: Int, action: (Box) -> Unit) {
        var offset = start
        while (offset + 8 <= end) {
            if (remainingAtoms <= 0) return
            remainingAtoms--
            val box = boxAt(offset, end) ?: return
            action(box)
            if (box.end <= offset) return
            offset = box.end
        }
    }

    private fun boxAt(offset: Int, limit: Int): Box? {
        if (offset < 0 || offset + 8 > limit) return null
        val size32 = u32(offset)
        val type = String(data, offset + 4, 4, Charsets.ISO_8859_1)
        var contentStart = offset + 8
        val boxSize =
            when (size32) {
                0L -> (limit - offset).toLong()
                1L -> {
                    if (offset + 16 > limit) return null
                    contentStart = offset + 16
                    u64(offset + 8)
                }
                else -> size32
            }
        if (boxSize < (contentStart - offset).toLong()) return null
        if (boxSize > (limit - offset).toLong()) return null
        val end = offset + boxSize.toInt()
        if (end < contentStart) return null
        return Box(type, contentStart, end)
    }

    private fun readFullBoxString(box: Box): String {
        val start = box.contentStart + 4
        if (start >= box.end) return ""
        val length = min(box.end - start, MAX_MP4_TEXT_BYTES)
        return String(data, start, length, Charsets.UTF_8).trim('\u0000').trim()
    }

    private fun readDataValue(box: Box): String? {
        val start = box.contentStart + 8
        if (start >= box.end) return null
        val length = box.end - start
        if (length > MAX_MP4_VALUE_BYTES) return null
        return String(data, start, length, Charsets.UTF_8).trim('\u0000').trim()
    }

    private fun u32(offset: Int): Long =
        ((data[offset].toLong() and 0xff) shl 24) or
            ((data[offset + 1].toLong() and 0xff) shl 16) or
            ((data[offset + 2].toLong() and 0xff) shl 8) or
            (data[offset + 3].toLong() and 0xff)

    private fun u64(offset: Int): Long =
        (u32(offset) shl 32) or u32(offset + 4)
}

private fun parseNumber(value: String): Float? {
    val token = value.trim().split(' ', '\t', '\u0000').firstOrNull() ?: return null
    return token.toFloatOrNull()?.takeIf { it.isFinite() }
}
