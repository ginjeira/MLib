package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioPlaylistParserTest {
    @Test
    fun m3uReadsExtinfNamesPlainUrlsAndComments() {
        val result =
            parseRadioPlaylist(
                """
                #EXTM3U
                #EXTINF:-1,Jazz FM
                https://jazz.example/live
                # a comment
                https://plain.example/live
                """.trimIndent()
            )

        assertEquals(listOf("Jazz FM", ""), result.entries.map { it.name })
        assertEquals(
            listOf("https://jazz.example/live", "https://plain.example/live"),
            result.entries.map { it.url },
        )
        assertEquals(0, result.skipped)
        assertEquals(0, result.errors)
    }

    @Test
    fun m3uSkipsHttpAndCountsInvalidLines() {
        val result =
            parseRadioPlaylist(
                """
                #EXTM3U
                #EXTINF:-1,Ok
                https://ok.example/live
                #EXTINF:-1,Plain
                http://plain.example/live
                not a url
                """.trimIndent()
            )

        assertEquals(1, result.entries.size)
        assertEquals(1, result.skipped)
        assertEquals(1, result.errors)
    }

    @Test
    fun m3uCapsEntriesAtTwoHundred() {
        val text =
            (0 until 250).joinToString("\n") { index ->
                "#EXTINF:-1,Station $index\nhttps://s$index.example/live"
            }
        val result = parseRadioPlaylist(text)

        assertEquals(RADIO_PLAYLIST_CAP, result.entries.size)
        assertEquals("Station 0", result.entries.first().name)
        assertEquals("Station 199", result.entries.last().name)
    }

    @Test
    fun plsPairsFilesAndTitles() {
        val result =
            parseRadioPlaylist(
                """
                [playlist]
                File1=https://one.example/live
                Title1=One
                File2=http://plain.example/live
                Title2=Plain
                File3=https://three.example/live
                Title3=Three
                NumberOfEntries=3
                Version=2
                """.trimIndent()
            )

        assertEquals(listOf("One", "Three"), result.entries.map { it.name })
        assertEquals(
            listOf("https://one.example/live", "https://three.example/live"),
            result.entries.map { it.url },
        )
        assertEquals(1, result.skipped)
    }

    @Test
    fun plsCapsEntriesAndToleratesMissingTitles() {
        val rows =
            (0 until 220).joinToString("\n") { index ->
                "File$index=https://s$index.example/live"
            }
        val result = parseRadioPlaylist("[playlist]\n$rows")

        assertEquals(RADIO_PLAYLIST_CAP, result.entries.size)
        assertTrue(result.entries.all { it.name.isEmpty() })
    }

    @Test
    fun emptyAndUnsupportedTextYieldEmptyResult() {
        assertTrue(parseRadioPlaylist("").isEmpty)
        assertTrue(parseRadioPlaylist("   \n#EXTM3U\n").isEmpty)
    }
}
