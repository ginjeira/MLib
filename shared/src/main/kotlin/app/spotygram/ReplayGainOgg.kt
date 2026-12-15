package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

private const val MAX_OGG_BYTES = 2 * 1024 * 1024
private const val MAX_VORBIS_COMMENTS = 4096
private const val CODEC_UNKNOWN = 0
private const val CODEC_OPUS = 1
private const val CODEC_VORBIS = 2

private val OPUS_HEAD = "OpusHead".toByteArray(Charsets.ISO_8859_1)
private val OPUS_TAGS = "OpusTags".toByteArray(Charsets.ISO_8859_1)
private val VORBIS_IDENTIFICATION = byteArrayOf(1) + "vorbis".toByteArray(Charsets.ISO_8859_1)
private val VORBIS_COMMENT = byteArrayOf(3) + "vorbis".toByteArray(Charsets.ISO_8859_1)

internal object ReplayGainOgg {
    fun read(file: File): ReplayGainInfo? =
        try {
            val limit = minOf(file.length(), MAX_OGG_BYTES.toLong()).toInt()
            if (limit < 27) null
            else {
                val data = ByteArray(limit)
                val count = FileInputStream(file).use { readPrefix(it, data) }
                if (count < 27) null else parsePages(data, count)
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

private fun parsePages(data: ByteArray, size: Int): ReplayGainInfo? {
    var offset = 0
    var serial: Long? = null
    var codec = CODEC_UNKNOWN
    val packet = ByteArrayOutputStream()
    while (offset + 27 <= size) {
        if (!data.hasOggMagic(offset)) return null
        if (data[offset + 4].toInt() != 0) return null
        val segmentCount = data[offset + 26].toInt() and 0xff
        val tableStart = offset + 27
        if (tableStart + segmentCount > size) return null
        var dataLength = 0
        var index = 0
        while (index < segmentCount) {
            dataLength += data[tableStart + index].toInt() and 0xff
            index++
        }
        val dataStart = tableStart + segmentCount
        if (dataStart + dataLength > size) return null
        val pageSerial = u32Le(data, offset + 14)
        if (serial == null) serial = pageSerial
        if (pageSerial == serial) {
            var segment = 0
            var segmentOffset = dataStart
            while (segment < segmentCount) {
                val length = data[tableStart + segment].toInt() and 0xff
                packet.write(data, segmentOffset, length)
                segmentOffset += length
                if (length < 255) {
                    val completed = packet.toByteArray()
                    packet.reset()
                    if (codec == CODEC_UNKNOWN) {
                        codec = when {
                            completed.startsWith(OPUS_HEAD) -> CODEC_OPUS
                            completed.startsWith(VORBIS_IDENTIFICATION) -> CODEC_VORBIS
                            else -> return null
                        }
                    } else {
                        return when {
                            codec == CODEC_OPUS && completed.startsWith(OPUS_TAGS) ->
                                parseVorbisComments(completed, OPUS_TAGS.size)
                            codec == CODEC_VORBIS && completed.startsWith(VORBIS_COMMENT) ->
                                parseVorbisComments(completed, VORBIS_COMMENT.size)
                            else -> null
                        }
                    }
                }
                segment++
            }
        }
        offset = dataStart + dataLength
    }
    return null
}

private fun parseVorbisComments(data: ByteArray, start: Int): ReplayGainInfo? {
    var position = start
    fun readLength(): Long? {
        if (position + 4 > data.size) return null
        val value = u32Le(data, position)
        position += 4
        return value
    }
    val vendorLength = readLength() ?: return null
    if (vendorLength > data.size - position) return null
    position += vendorLength.toInt()
    val count = readLength() ?: return null
    var gain: Float? = null
    var peak: Float? = null
    var albumGain: Float? = null
    var albumPeak: Float? = null
    var r128Track: Float? = null
    var r128Album: Float? = null
    var index = 0L
    while (index < count && index < MAX_VORBIS_COMMENTS) {
        val length = readLength() ?: return null
        if (length > data.size - position) return null
        val end = position + length.toInt()
        val comment = String(data, position, length.toInt(), Charsets.UTF_8)
        val separator = comment.indexOf('=')
        if (separator > 0) {
            val key = comment.substring(0, separator).trim().uppercase()
            val value = comment.substring(separator + 1)
            when (key) {
                "REPLAYGAIN_TRACK_GAIN" -> if (gain == null) gain = parseNumber(value)
                "REPLAYGAIN_TRACK_PEAK" -> if (peak == null) peak = parseNumber(value)
                "REPLAYGAIN_ALBUM_GAIN" -> if (albumGain == null) albumGain = parseNumber(value)
                "REPLAYGAIN_ALBUM_PEAK" -> if (albumPeak == null) albumPeak = parseNumber(value)
                "R128_TRACK_GAIN" -> if (r128Track == null) r128Track = parseR128(value)
                "R128_ALBUM_GAIN" -> if (r128Album == null) r128Album = parseR128(value)
            }
        }
        position = end
        index++
    }
    val effectiveTrack = gain ?: r128Track
    val effectiveAlbum = albumGain ?: r128Album
    val effectiveGain = effectiveTrack ?: effectiveAlbum ?: return null
    return ReplayGainInfo(effectiveGain, peak, effectiveAlbum, albumPeak, effectiveTrack)
}

private fun parseNumber(value: String): Float? {
    val token = value.trim().trim('\u0000').split(' ', '\t').firstOrNull() ?: return null
    return token.toFloatOrNull()?.takeIf { it.isFinite() }
}

private fun parseR128(value: String): Float? {
    val token = value.trim().trim('\u0000').split(' ', '\t').firstOrNull() ?: return null
    val raw = token.toIntOrNull() ?: return null
    val converted = raw / 256.0f + 5.0f
    return converted.takeIf { it.isFinite() }
}

private fun ByteArray.hasOggMagic(offset: Int): Boolean =
    this[offset] == 'O'.code.toByte() &&
        this[offset + 1] == 'g'.code.toByte() &&
        this[offset + 2] == 'g'.code.toByte() &&
        this[offset + 3] == 'S'.code.toByte()

private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
    if (size < prefix.size) return false
    var index = 0
    while (index < prefix.size) {
        if (this[index] != prefix[index]) return false
        index++
    }
    return true
}

private fun u32Le(data: ByteArray, offset: Int): Long =
    (data[offset].toLong() and 0xff) or
        ((data[offset + 1].toLong() and 0xff) shl 8) or
        ((data[offset + 2].toLong() and 0xff) shl 16) or
        ((data[offset + 3].toLong() and 0xff) shl 24)
