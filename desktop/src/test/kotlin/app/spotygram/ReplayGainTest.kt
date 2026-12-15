package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayGainTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun readsId3v23TrackGainAndPeak() {
        val file =
            temporary.write(
                "tags.mp3",
                id3(3, txxx("REPLAYGAIN_TRACK_GAIN", "-7.23 dB"), txxx("REPLAYGAIN_TRACK_PEAK", "0.987")),
            )
        val info = ReplayGain.read(file)
        assertEquals(-7.23f, info!!.gainDb, 0.001f)
        assertEquals(-7.23f, info.trackGainDb!!, 0.001f)
        assertEquals(0.987f, info.peak!!, 0.001f)
    }

    @Test
    fun readsId3v24AndV22Frames() {
        val v24 = temporary.write("v24.mp3", id3(4, txxx("REPLAYGAIN_TRACK_GAIN", "2.5 dB", version = 4)))
        assertEquals(2.5f, ReplayGain.read(v24)!!.gainDb, 0.001f)
        val v22 =
            temporary.write(
                "v22.mp3",
                id3(
                    2,
                    txxV22("REPLAYGAIN_TRACK_GAIN", "-1.5 dB"),
                    txxV22("REPLAYGAIN_TRACK_PEAK", "1.25"),
                ),
            )
        val v22Info = ReplayGain.read(v22)!!
        assertEquals(-1.5f, v22Info.gainDb, 0.001f)
        assertEquals(1.25f, v22Info.peak!!, 0.001f)
    }

    @Test
    fun readsFlacVorbisComment() {
        val file =
            temporary.write(
                "tags.flac",
                flac("REPLAYGAIN_TRACK_GAIN=-8.10 dB", "REPLAYGAIN_TRACK_PEAK=0.812"),
            )
        val info = ReplayGain.read(file)
        assertEquals(-8.1f, info!!.gainDb, 0.001f)
        assertEquals(0.812f, info.peak!!, 0.001f)
    }

    @Test
    fun readsId3v23TrackAndAlbumGainAndPeak() {
        val file =
            temporary.write(
                "album-track.mp3",
                id3(
                    3,
                    txxx("REPLAYGAIN_TRACK_GAIN", "-7.23 dB"),
                    txxx("REPLAYGAIN_TRACK_PEAK", "0.987"),
                    txxx("REPLAYGAIN_ALBUM_GAIN", "-5.5 dB"),
                    txxx("REPLAYGAIN_ALBUM_PEAK", "0.876"),
                ),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-7.23f, info.gainDb, 0.001f)
        assertEquals(0.987f, info.peak!!, 0.001f)
        assertEquals(-5.5f, info.albumGainDb!!, 0.001f)
        assertEquals(0.876f, info.albumPeak!!, 0.001f)
    }

    @Test
    fun readsId3v23AlbumOnlyTags() {
        val file =
            temporary.write(
                "album-only.mp3",
                id3(
                    3,
                    txxx("REPLAYGAIN_ALBUM_GAIN", "-4.5 dB"),
                    txxx("REPLAYGAIN_ALBUM_PEAK", "0.75"),
                ),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-4.5f, info.gainDb, 0.001f)
        assertEquals(-4.5f, info.albumGainDb!!, 0.001f)
        assertNull(info.trackGainDb)
        assertNull(info.peak)
        assertEquals(0.75f, info.albumPeak!!, 0.001f)
    }

    @Test
    fun readsFlacTrackAndAlbumTags() {
        val file =
            temporary.write(
                "album-tags.flac",
                flac(
                    "REPLAYGAIN_TRACK_GAIN=-8.10 dB",
                    "REPLAYGAIN_TRACK_PEAK=0.812",
                    "REPLAYGAIN_ALBUM_GAIN=-6.40 dB",
                    "REPLAYGAIN_ALBUM_PEAK=0.905",
                ),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-8.1f, info.gainDb, 0.001f)
        assertEquals(0.812f, info.peak!!, 0.001f)
        assertEquals(-6.4f, info.albumGainDb!!, 0.001f)
        assertEquals(0.905f, info.albumPeak!!, 0.001f)
    }

    @Test
    fun readsFlacAlbumOnlyTags() {
        val file =
            temporary.write(
                "album-only.flac",
                flac("REPLAYGAIN_ALBUM_GAIN=-3.25 dB", "REPLAYGAIN_ALBUM_PEAK=0.7"),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-3.25f, info.gainDb, 0.001f)
        assertEquals(-3.25f, info.albumGainDb!!, 0.001f)
        assertNull(info.trackGainDb)
        assertNull(info.peak)
        assertEquals(0.7f, info.albumPeak!!, 0.001f)
    }

    @Test
    fun missingTagsReturnNull() {
        val empty = temporary.write("empty.flac", flac())
        assertNull(ReplayGain.read(empty))
        val unrelated = temporary.write("unrelated.mp3", id3(3, txxx("ARTIST", "someone")))
        assertNull(ReplayGain.read(unrelated))
    }

    @Test
    fun malformedAlbumTagsDoNotThrow() {
        val truncated = txxx("REPLAYGAIN_ALBUM_GAIN", "-3 dB").let { it.copyOf(it.size - 2) }
        assertNull(ReplayGain.read(temporary.write("bad-album.mp3", id3(3, truncated))))
        val badNumber = temporary.write("bad-number.flac", flac("REPLAYGAIN_ALBUM_GAIN=not-a-number"))
        assertNull(ReplayGain.read(badNumber))
    }

    @Test
    fun malformedAndUnsupportedFilesReturnNull() {
        assertNull(ReplayGain.read(temporary.write("short.mp3", "ID3\u0003".toByteArray())))
        val truncatedTag =
            "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0, 0) + syncSafe(100)
        assertNull(ReplayGain.read(temporary.write("truncated.mp3", truncatedTag)))
        assertNull(ReplayGain.read(temporary.write("truncated.flac", flacHeaderOnly(0x84, 100))))
        assertNull(ReplayGain.read(temporary.write("unsupported.ogg", "OggS....".toByteArray())))
        assertNull(ReplayGain.read(temporary.write("unsupported.m4a", ByteArray(32))))
        assertNull(ReplayGain.read(File(temporary.root, "missing.mp3")))
    }

    @Test
    fun peakClampLimitsBoostAndCut() {
        assertEquals(602, ReplayGain.normalizedGainMb(ReplayGainInfo(10f, 0.5f), true, 0f))
        assertEquals(-602, ReplayGain.normalizedGainMb(ReplayGainInfo(0f, 2f), true, 0f))
        assertEquals(0, ReplayGain.normalizedGainMb(ReplayGainInfo(6f, 1f), true, 0f))
        assertEquals(1200, ReplayGain.normalizedGainMb(ReplayGainInfo(30f, null), true, 0f))
    }

    @Test
    fun preampIsAddedAndRangeIsClamped() {
        assertEquals(-423, ReplayGain.normalizedGainMb(ReplayGainInfo(-7.23f, null), true, 3f))
        assertEquals(-1500, ReplayGain.normalizedGainMb(ReplayGainInfo(-50f, null), true, 0f))
        assertEquals(600, ReplayGain.normalizedGainMb(ReplayGainInfo(10f, null), true, -4f, 6f))
        assertEquals(1000, ReplayGain.normalizedGainMb(ReplayGainInfo(10f, null), true, 0f))
    }

    @Test
    fun disabledReturnsNull() {
        assertNull(ReplayGain.normalizedGainMb(ReplayGainInfo(-7.23f, 0.9f), false, 0f))
    }

    private fun TemporaryFolder.write(name: String, bytes: ByteArray): File =
        newFile(name).apply { writeBytes(bytes) }

    private fun id3(version: Int, vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArray(0)) { all, frame -> all + frame }
        return "ID3".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(version.toByte(), 0, 0) +
            syncSafe(body.size) +
            body
    }

    private fun txxx(description: String, value: String, version: Int = 3): ByteArray {
        val content = txxxContent(description, value)
        val size = if (version == 4) syncSafe(content.size) else u32(content.size)
        return "TXXX".toByteArray(Charsets.ISO_8859_1) + size + byteArrayOf(0, 0) + content
    }

    private fun txxV22(description: String, value: String): ByteArray {
        val content = txxxContent(description, value)
        return "TXX".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(
                ((content.size shr 16) and 0xff).toByte(),
                ((content.size shr 8) and 0xff).toByte(),
                (content.size and 0xff).toByte(),
            ) +
            content
    }

    private fun txxxContent(description: String, value: String): ByteArray =
        byteArrayOf(0) +
            description.toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(0) +
            value.toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(0)

    private fun flac(vararg comments: String): ByteArray {
        val vendor = "fixture".toByteArray(Charsets.UTF_8)
        val commentBlock =
            ByteArrayOutputStream().apply {
                write(u32LittleEndian(vendor.size))
                write(vendor)
                write(u32LittleEndian(comments.size))
                comments.forEach { comment ->
                    val bytes = comment.toByteArray(Charsets.UTF_8)
                    write(u32LittleEndian(bytes.size))
                    write(bytes)
                }
            }
                .toByteArray()
        val output = ByteArrayOutputStream()
        output.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        output.write(byteArrayOf(0, 0, 0, 34)) // STREAMINFO, not last.
        output.write(ByteArray(34))
        output.write(flacBlockHeader(0x84, commentBlock.size))
        output.write(commentBlock)
        return output.toByteArray()
    }

    private fun flacHeaderOnly(type: Int, length: Int): ByteArray =
        "fLaC".toByteArray(Charsets.ISO_8859_1) + flacBlockHeader(type, length)

    private fun flacBlockHeader(type: Int, length: Int): ByteArray =
        byteArrayOf(
            type.toByte(),
            ((length shr 16) and 0xff).toByte(),
            ((length shr 8) and 0xff).toByte(),
            (length and 0xff).toByte(),
        )

    private fun syncSafe(value: Int): ByteArray =
        byteArrayOf(
            ((value shr 21) and 0x7f).toByte(),
            ((value shr 14) and 0x7f).toByte(),
            ((value shr 7) and 0x7f).toByte(),
            (value and 0x7f).toByte(),
        )

    private fun u32(value: Int): ByteArray =
        byteArrayOf(
            ((value shr 24) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            (value and 0xff).toByte(),
        )

    private fun u32LittleEndian(value: Int): ByteArray =
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 24) and 0xff).toByte(),
        )
}
