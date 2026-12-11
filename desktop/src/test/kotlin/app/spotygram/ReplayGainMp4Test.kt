package app.spotygram

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayGainMp4Test {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun readsFreeformTrackGainAndPeak() {
        val file =
            temporary.write(
                "track.m4a",
                mp4(
                    freeform("com.apple.iTunes", "replaygain_track_gain", "+3.2 dB"),
                    freeform("com.apple.iTunes", "replaygain_track_peak", "0.95"),
                ),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(3.2f, info.gainDb, 0.001f)
        assertEquals(0.95f, info.peak!!, 0.001f)
        assertNull(info.albumGainDb)
        assertNull(info.albumPeak)
    }

    @Test
    fun readsAlbumGainAndPeak() {
        val file =
            temporary.write(
                "album.m4a",
                mp4(
                    freeform("com.apple.iTunes", "replaygain_track_gain", "-7.25 dB"),
                    freeform("com.apple.iTunes", "replaygain_track_peak", "0.987"),
                    freeform("com.apple.iTunes", "replaygain_album_gain", "-5.5 dB"),
                    freeform("com.apple.iTunes", "replaygain_album_peak", "0.876"),
                ),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-7.25f, info.gainDb, 0.001f)
        assertEquals(0.987f, info.peak!!, 0.001f)
        assertEquals(-5.5f, info.albumGainDb!!, 0.001f)
        assertEquals(0.876f, info.albumPeak!!, 0.001f)
    }

    @Test
    fun albumOnlyGainMirrorsIntoGainDb() {
        val file =
            temporary.write(
                "album-only.m4a",
                mp4(
                    freeform("com.apple.iTunes", "replaygain_album_gain", "-4.5 dB"),
                    freeform("com.apple.iTunes", "replaygain_album_peak", "0.75"),
                ),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-4.5f, info.gainDb, 0.001f)
        assertEquals(-4.5f, info.albumGainDb!!, 0.001f)
        assertNull(info.peak)
        assertEquals(0.75f, info.albumPeak!!, 0.001f)
    }

    @Test
    fun multipleFreeformItemsAndCaseInsensitiveKeys() {
        val file =
            temporary.write(
                "mixed.m4a",
                mp4(
                    freeform("com.apple.iTunes", "REPLAYGAIN_TRACK_GAIN", "-6.5 dB"),
                    freeform("com.apple.iTunes", "ReplayGain_Track_Peak", "0.8"),
                    freeform("com.apple.iTunes", "custom", "ignored"),
                    freeform("com.apple.iTunes", "iTunNORM", " 0000012C 00000258"),
                ),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-6.5f, info.gainDb, 0.001f)
        assertEquals(0.8f, info.peak!!, 0.001f)
        assertNull(info.albumGainDb)
    }

    @Test
    fun reads64BitLargesizeBox() {
        val ilst = fullBox("meta", box("ilst", freeform("com.apple.iTunes", "replaygain_track_gain", "-2.0 dB")))
        val moov = largeBox("moov", box("udta", ilst))
        val file = temporary.write("large.m4a", ftyp() + moov)
        assertEquals(-2.0f, ReplayGain.read(file)!!.gainDb, 0.001f)
    }

    @Test
    fun readsSizeZeroBoxToEndOfFile() {
        val meta = fullBox("meta", box("ilst", freeform("com.apple.iTunes", "replaygain_track_gain", "1.5 dB")))
        val moov = boxToEnd("moov", box("udta", meta))
        val file = temporary.write("open.m4a", ftyp() + moov)
        assertEquals(1.5f, ReplayGain.read(file)!!.gainDb, 0.001f)
    }

    @Test
    fun ignoresItunNormWithoutInventingAGain() {
        val file =
            temporary.write(
                "itunnorm.m4a",
                mp4(
                    freeform(
                        "com.apple.iTunes",
                        "iTunNORM",
                        " 0000012C 00000258 00000384 000004B0 00000000",
                    ),
                ),
            )
        assertNull(ReplayGain.read(file))
    }

    @Test
    fun missingIlstOrTagsReturnsNull() {
        val withoutIlst =
            ftyp() + box("moov", box("udta", fullBox("meta", box("hdlr", ByteArray(4)))))
        assertNull(ReplayGain.read(temporary.write("no-ilst.m4a", withoutIlst)))
        assertNull(ReplayGain.read(temporary.write("empty.m4a", mp4())))
        assertNull(ReplayGain.read(temporary.write("plain.m4a", mp4(freeform("com.apple.iTunes", "title", "x")))))
    }

    @Test
    fun malformedAndTruncatedBoxesReturnNull() {
        val valid = mp4(freeform("com.apple.iTunes", "replaygain_track_gain", "-3 dB"))
        assertNull(ReplayGain.read(temporary.write("truncated.m4a", valid.copyOf(valid.size - 5))))
        val shortBox = ftyp() + u32(4) + "moov".toByteArray(Charsets.ISO_8859_1)
        assertNull(ReplayGain.read(temporary.write("short.m4a", shortBox)))
        assertNull(ReplayGain.read(temporary.write("tiny.m4a", ByteArray(7))))
        val badChild = ftyp() + box("moov", u32(100) + "udta".toByteArray(Charsets.ISO_8859_1))
        assertNull(ReplayGain.read(temporary.write("bad-child.m4a", badChild)))
    }

    private fun TemporaryFolder.write(name: String, bytes: ByteArray): File =
        newFile(name).apply { writeBytes(bytes) }

    private fun mp4(vararg items: ByteArray): ByteArray {
        val ilst = box("ilst", items.fold(ByteArray(0)) { all, item -> all + item })
        return ftyp() + box("moov", box("udta", fullBox("meta", ilst)))
    }

    private fun ftyp(): ByteArray =
        box(
            "ftyp",
            "M4A ".toByteArray(Charsets.ISO_8859_1) +
                u32(0) +
                "M4A ".toByteArray(Charsets.ISO_8859_1),
        )

    private fun freeform(meanValue: String, nameValue: String, dataValue: String): ByteArray =
        box(
            "----",
            fullBox("mean", meanValue.toByteArray(Charsets.UTF_8)) +
                fullBox("name", nameValue.toByteArray(Charsets.UTF_8)) +
                box("data", u32(1) + u32(0) + dataValue.toByteArray(Charsets.UTF_8)),
        )

    private fun box(type: String, payload: ByteArray): ByteArray =
        u32(8 + payload.size) + type.toByteArray(Charsets.ISO_8859_1) + payload

    private fun fullBox(type: String, payload: ByteArray): ByteArray = box(type, ByteArray(4) + payload)

    private fun largeBox(type: String, payload: ByteArray): ByteArray =
        u32(1) + type.toByteArray(Charsets.ISO_8859_1) + u64(16L + payload.size) + payload

    private fun boxToEnd(type: String, payload: ByteArray): ByteArray =
        u32(0) + type.toByteArray(Charsets.ISO_8859_1) + payload

    private fun u32(value: Int): ByteArray =
        byteArrayOf(
            ((value ushr 24) and 0xff).toByte(),
            ((value ushr 16) and 0xff).toByte(),
            ((value ushr 8) and 0xff).toByte(),
            (value and 0xff).toByte(),
        )

    private fun u64(value: Long): ByteArray =
        ByteArray(8) { index -> ((value ushr (8 * (7 - index))) and 0xff).toByte() }
}
