package app.spotygram

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.min

/** Year/genre metadata read from a local file's tags. Missing fields keep their defaults. */
data class TagMetadata(val year: Int = 0, val genre: String = "")

/**
 * Minimal, read-only metadata reader for local audio files.
 *
 * Supported containers:
 * - ID3v2.2/2.3/2.4 (MP3): `TYER`/`TDRC` for the year and `TCON` for the genre.
 * - FLAC with Vorbis comments: `DATE`/`YEAR` and `GENRE`.
 *
 * MP4/M4A, OGG and every other container return `null`. Reads are bounded so a malformed
 * tag cannot exhaust memory, and no exception escapes: unsupported or truncated files are
 * simply treated as having no usable metadata.
 */
object MetadataTags {
    fun read(file: File): TagMetadata? =
        try {
            if (!file.isFile || file.length() <= 0L) null
            else {
                val magic = ByteArray(4)
                val count = FileInputStream(file).use { readFully(it, magic) }
                when {
                    count >= 3 && magic.isId3Header() -> readId3(file)
                    count == 4 && magic.isFlacHeader() -> readFlac(file)
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }
}

private const val MAX_ID3_TAG_BYTES = 8 * 1024 * 1024
private const val MAX_FLAC_METADATA_BYTES = 8 * 1024 * 1024
private const val MAX_VORBIS_COMMENTS = 4096
private const val MAX_TAG_TEXT = 512

private val fourDigitYear = Regex("[0-9]{4}")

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

private fun readId3(file: File): TagMetadata? {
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

private fun parseId3Frames(body: ByteArray, version: Int, flags: Int): TagMetadata? {
    var pos = 0
    if (version != 2 && flags and 0x40 != 0) {
        if (body.size < 4) return null
        val extended = if (version == 4) syncSafe(body, 0).toLong() else u32(body, 0)
        val skip = if (version == 4) extended else extended + 4
        if (skip <= 0L || skip > body.size) return null
        pos = skip.toInt()
    }
    var year = 0
    var genre = ""
    fun accept(id: String, text: String) {
        when (id) {
            "TYER", "TDRC", "TYE" -> if (year == 0) year = parseYear(text)
            "TCON", "TCO" -> if (genre.isEmpty()) genre = parseGenre(text)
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
            if (id == "TYE" || id == "TCO") parseTextFrame(body, pos, end)?.let { accept(id, it) }
            pos = end
        } else {
            if (pos + 10 > body.size) break
            val id = String(body, pos, 4, Charsets.ISO_8859_1)
            val size = if (version == 4) syncSafe(body, pos + 4).toLong() else u32(body, pos + 4)
            pos += 10
            if (size <= 0L || size > body.size - pos) break
            val end = pos + size.toInt()
            if (id == "TYER" || id == "TDRC" || id == "TCON") {
                parseTextFrame(body, pos, end)?.let { accept(id, it) }
            }
            pos = end
        }
    }
    return if (year == 0 && genre.isEmpty()) null else TagMetadata(year, genre.take(MAX_TAG_TEXT))
}

private fun parseTextFrame(data: ByteArray, start: Int, end: Int): String? {
    if (end - start < 1) return null
    val encoding = data[start].toInt() and 0xff
    if (encoding !in 0..3) return null
    val textStart = start + 1
    if (textStart >= end) return null
    val wide = encoding == 1 || encoding == 2
    val textEnd = findTerminator(data, textStart, end, wide).let { if (it >= 0) it else end }
    return decodeText(data, textStart, textEnd, encoding).trim()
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

private fun parseYear(value: String): Int {
    val token = fourDigitYear.find(value)?.value ?: return 0
    val year = token.toIntOrNull() ?: return 0
    return if (year in 1000..2100) year else 0
}

/**
 * Parses a year returned by [Platform.metadata] (for example `2001`, `2001-03-12` or a
 * localized string). Blank, zero and out-of-range values resolve to `0`.
 */
internal fun localMetadataYear(value: String?): Int {
    if (value.isNullOrBlank()) return 0
    return parseYear(value)
}

private fun parseGenre(value: String): String {
    var text = value.substringBefore('\u0000').trim().trim('\u0000').trim()
    while (text.startsWith("(")) {
        val close = text.indexOf(')')
        if (close <= 1) break
        val number = text.substring(1, close).toIntOrNull() ?: break
        val rest = text.substring(close + 1).trim().trim('\u0000').trim()
        if (rest.isNotEmpty()) return rest.take(MAX_TAG_TEXT)
        return id3Genre(number)?.take(MAX_TAG_TEXT).orEmpty()
    }
    return text.take(MAX_TAG_TEXT)
}

private val id3Genres =
    arrayOf(
        "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop",
        "Jazz", "Metal", "New Age", "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock",
        "Techno", "Industrial", "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack",
        "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk", "Fusion", "Trance",
        "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
        "AlternRock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop",
        "Instrumental Rock", "Ethnic", "Gothic", "Darkwave", "Techno-Industrial", "Electronic",
        "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta",
        "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret",
        "New Wave", "Psychedelic", "Rave", "Showtunes", "Trailer", "Lo-Fi", "Tribal",
        "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
    )

private fun id3Genre(number: Int): String? = id3Genres.getOrNull(number)

private fun readFlac(file: File): TagMetadata? {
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

private fun parseVorbisComment(block: ByteArray): TagMetadata? {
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
    var year = 0
    var genre = ""
    var index = 0L
    while (index < count && index < MAX_VORBIS_COMMENTS) {
        val length = readLittleEndian() ?: return null
        if (length < 0L || length > block.size - pos) return null
        val end = pos + length.toInt()
        val comment = String(block, pos, length.toInt(), Charsets.UTF_8)
        val separator = comment.indexOf('=')
        if (separator > 0) {
            val key = comment.substring(0, separator).trim().uppercase()
            val value = comment.substring(separator + 1).trim()
            when (key) {
                "DATE" -> if (year == 0) year = parseYear(value)
                "YEAR" -> if (year == 0) year = parseYear(value)
                "GENRE" -> if (genre.isEmpty() && value.isNotEmpty()) {
                    genre = value.take(MAX_TAG_TEXT)
                }
            }
        }
        pos = end
        index++
    }
    return if (year == 0 && genre.isEmpty()) null else TagMetadata(year, genre)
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
