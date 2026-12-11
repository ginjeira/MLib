package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayGainOggTest {
    @get:Rule val temporary = TemporaryFolder()

    private val opusTagsMagic = "OpusTags".toByteArray(Charsets.ISO_8859_1)
    private val vorbisCommentMagic = byteArrayOf(3) + "vorbis".toByteArray(Charsets.ISO_8859_1)

    @Test
    fun readsOpusTrackGainAndPeak() {
        val file =
            temporary.write(
                "track.opus",
                opusFile("REPLAYGAIN_TRACK_GAIN=-7.25 dB", "REPLAYGAIN_TRACK_PEAK=0.987"),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-7.25f, info.gainDb, 0.001f)
        assertEquals(0.987f, info.peak!!, 0.001f)
        assertNull(info.albumGainDb)
        assertNull(info.albumPeak)
    }

    @Test
    fun convertsOpusR128Gains() {
        val file =
            temporary.write(
                "r128.opus",
                opusFile("R128_TRACK_GAIN=-384", "R128_ALBUM_GAIN=-128"),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(3.5f, info.gainDb, 0.001f)
        assertEquals(4.5f, info.albumGainDb!!, 0.001f)
        assertNull(info.peak)
        assertNull(info.albumPeak)
    }

    @Test
    fun explicitReplayGainWinsOverR128() {
        val file =
            temporary.write(
                "preferred.opus",
                opusFile("REPLAYGAIN_TRACK_GAIN=-2.0 dB", "R128_TRACK_GAIN=-384"),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-2.0f, info.gainDb, 0.001f)
        assertNull(info.albumGainDb)
    }

    @Test
    fun readsVorbisTrackAndAlbumTags() {
        val file =
            temporary.write(
                "tags.ogg",
                vorbisFile(
                    "REPLAYGAIN_TRACK_GAIN=-8.1 dB",
                    "REPLAYGAIN_TRACK_PEAK=0.812",
                    "REPLAYGAIN_ALBUM_GAIN=-6.4 dB",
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
    fun albumOnlyGainMirrorsIntoGainDb() {
        val file =
            temporary.write(
                "album.opus",
                opusFile("REPLAYGAIN_ALBUM_GAIN=-4.5 dB", "REPLAYGAIN_ALBUM_PEAK=0.75"),
            )
        val info = ReplayGain.read(file)!!
        assertEquals(-4.5f, info.gainDb, 0.001f)
        assertEquals(-4.5f, info.albumGainDb!!, 0.001f)
        assertNull(info.peak)
        assertEquals(0.75f, info.albumPeak!!, 0.001f)
    }

    @Test
    fun readsCommentPacketContinuedAcrossPages() {
        val vendor = "v".repeat(300)
        val tags = opusTagsMagic + vorbisComments(vendor, "REPLAYGAIN_TRACK_GAIN=-3.5 dB")
        val head = opusHead()
        val first =
            oggPageRaw(
                serial = 1,
                sequence = 0,
                headerType = 0x02,
                lacing = listOf(head.size, 255),
                data = head + tags.copyOfRange(0, 255),
            )
        val second =
            oggPageRaw(
                serial = 1,
                sequence = 1,
                headerType = 0x01,
                lacing = lacingFor(tags.size - 255),
                data = tags.copyOfRange(255, tags.size),
            )
        val info = ReplayGain.read(temporary.write("continued.opus", first + second))!!
        assertEquals(-3.5f, info.gainDb, 0.001f)
    }

    @Test
    fun withoutReplayGainTagsReturnsNull() {
        assertNull(ReplayGain.read(temporary.write("plain.opus", opusFile("ARTIST=someone"))))
        assertNull(ReplayGain.read(temporary.write("plain.ogg", vorbisFile("TITLE=something"))))
    }

    @Test
    fun malformedAndTruncatedDataReturnsNull() {
        val valid = opusFile("REPLAYGAIN_TRACK_GAIN=-2 dB")
        assertNull(ReplayGain.read(temporary.write("truncated.opus", valid.copyOf(valid.size - 7))))
        assertNull(ReplayGain.read(temporary.write("bad-header.opus", valid.copyOf(27))))
        val badLength =
            oggPage(
                serial = 1,
                sequence = 0,
                headerType = 0x02,
                packets = listOf(opusHead(), opusTagsMagic + brokenComments()),
            )
        assertNull(ReplayGain.read(temporary.write("bad-length.opus", badLength)))
    }

    private fun TemporaryFolder.write(name: String, bytes: ByteArray): File =
        newFile(name).apply { writeBytes(bytes) }

    private fun opusFile(vararg comments: String): ByteArray =
        oggPage(
            serial = 1,
            sequence = 0,
            headerType = 0x02,
            packets = listOf(opusHead(), opusTagsMagic + vorbisComments("fixture", *comments)),
        )

    private fun vorbisFile(vararg comments: String): ByteArray =
        oggPage(
            serial = 2,
            sequence = 0,
            headerType = 0x02,
            packets =
                listOf(
                    vorbisIdentification(),
                    vorbisCommentMagic + vorbisComments("fixture", *comments),
                ),
        )

    private fun opusHead(): ByteArray =
        "OpusHead".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(1, 2) +
            u16LittleEndian(312) +
            u32LittleEndian(48000) +
            byteArrayOf(0, 0) +
            byteArrayOf(0)

    private fun vorbisIdentification(): ByteArray =
        byteArrayOf(1) +
            "vorbis".toByteArray(Charsets.ISO_8859_1) +
            u32LittleEndian(0) +
            byteArrayOf(2) +
            u32LittleEndian(44100) +
            u32LittleEndian(0) +
            u32LittleEndian(128000) +
            u32LittleEndian(0) +
            byteArrayOf(0xb8.toByte(), 1)

    private fun vorbisComments(vendor: String, vararg comments: String): ByteArray {
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        output.write(u32LittleEndian(vendorBytes.size))
        output.write(vendorBytes)
        output.write(u32LittleEndian(comments.size))
        comments.forEach { comment ->
            val bytes = comment.toByteArray(Charsets.UTF_8)
            output.write(u32LittleEndian(bytes.size))
            output.write(bytes)
        }
        return output.toByteArray()
    }

    private fun brokenComments(): ByteArray {
        val vendor = "fixture".toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        output.write(u32LittleEndian(vendor.size))
        output.write(vendor)
        output.write(u32LittleEndian(1))
        output.write(u32LittleEndian(Int.MAX_VALUE))
        return output.toByteArray()
    }

    private fun oggPage(
        serial: Int,
        sequence: Int,
        headerType: Int,
        packets: List<ByteArray>,
    ): ByteArray {
        val lacing = mutableListOf<Int>()
        val data = ByteArrayOutputStream()
        for (packet in packets) {
            var offset = 0
            var remaining = packet.size
            while (remaining >= 255) {
                lacing.add(255)
                data.write(packet, offset, 255)
                offset += 255
                remaining -= 255
            }
            lacing.add(remaining)
            data.write(packet, offset, remaining)
        }
        return oggPageRaw(serial, sequence, headerType, lacing, data.toByteArray())
    }

    private fun oggPageRaw(
        serial: Int,
        sequence: Int,
        headerType: Int,
        lacing: List<Int>,
        data: ByteArray,
    ): ByteArray =
        ByteArrayOutputStream()
            .apply {
                write("OggS".toByteArray(Charsets.ISO_8859_1))
                write(0)
                write(headerType)
                write(u64LittleEndian(0))
                write(u32LittleEndian(serial))
                write(u32LittleEndian(sequence))
                write(ByteArray(4))
                write(lacing.size and 0xff)
                lacing.forEach { write(it and 0xff) }
                write(data)
            }
            .toByteArray()

    private fun lacingFor(length: Int): List<Int> {
        val lacing = mutableListOf<Int>()
        var remaining = length
        while (remaining >= 255) {
            lacing.add(255)
            remaining -= 255
        }
        lacing.add(remaining)
        return lacing
    }

    private fun u16LittleEndian(value: Int): ByteArray =
        byteArrayOf((value and 0xff).toByte(), ((value shr 8) and 0xff).toByte())

    private fun u32LittleEndian(value: Int): ByteArray =
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 24) and 0xff).toByte(),
        )

    private fun u64LittleEndian(value: Long): ByteArray =
        ByteArray(8) { index -> ((value shr (8 * index)) and 0xff).toByte() }
}
