package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetadataTagsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun readsId3v23YearAndGenre() {
        val file =
            temporary.write(
                "v23.mp3",
                id3(3, textFrame("TYER", "1999", version = 3), textFrame("TCON", "Rock", version = 3)),
            )
        val metadata = MetadataTags.read(file)!!
        assertEquals(1999, metadata.year)
        assertEquals("Rock", metadata.genre)
    }

    @Test
    fun readsId3v24RecordingDateAndGenre() {
        val file =
            temporary.write(
                "v24.mp3",
                id3(4, textFrame("TDRC", "2001-05-01", version = 4), textFrame("TCON", "Pop", version = 4)),
            )
        val metadata = MetadataTags.read(file)!!
        assertEquals(2001, metadata.year)
        assertEquals("Pop", metadata.genre)
    }

    @Test
    fun numericId3GenreIsMappedWhenNoTextFollows() {
        val file = temporary.write("numeric.mp3", id3(3, textFrame("TCON", "(17)", version = 3)))
        assertEquals("Rock", MetadataTags.read(file)!!.genre)
    }

    @Test
    fun readsFlacVorbisDateAndGenre() {
        val file = temporary.write("tags.flac", flac("DATE=1984-06-01", "GENRE=Synthpop"))
        val metadata = MetadataTags.read(file)!!
        assertEquals(1984, metadata.year)
        assertEquals("Synthpop", metadata.genre)
    }

    @Test
    fun readsFlacVorbisYearFallback() {
        val file = temporary.write("year.flac", flac("YEAR=1977", "GENRE=Punk"))
        val metadata = MetadataTags.read(file)!!
        assertEquals(1977, metadata.year)
        assertEquals("Punk", metadata.genre)
    }

    @Test
    fun missingTagsReturnNull() {
        val id3 = temporary.write("album.mp3", id3(3, textFrame("TPE1", "Artist", version = 3)))
        assertNull(MetadataTags.read(id3))
        val flac = temporary.write("album.flac", flac("ALBUM=Album", "ARTIST=Artist"))
        assertNull(MetadataTags.read(flac))
    }

    @Test
    fun malformedAndUnsupportedFilesReturnNull() {
        assertNull(MetadataTags.read(temporary.write("short.mp3", "ID3\u0003".toByteArray())))
        val truncatedTag = "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0, 0) + syncSafe(100)
        assertNull(MetadataTags.read(temporary.write("truncated.mp3", truncatedTag)))
        assertNull(MetadataTags.read(temporary.write("truncated.flac", flacHeaderOnly(0x84, 100))))
        assertNull(MetadataTags.read(temporary.write("unsupported.ogg", "OggS....".toByteArray())))
        assertNull(MetadataTags.read(temporary.write("unsupported.m4a", ByteArray(32))))
        assertNull(MetadataTags.read(File(temporary.root, "missing.mp3")))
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

    private fun textFrame(id: String, value: String, version: Int): ByteArray {
        val content = byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1)
        val size = if (version == 4) syncSafe(content.size) else u32(content.size)
        return id.toByteArray(Charsets.ISO_8859_1) + size + byteArrayOf(0, 0) + content
    }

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
