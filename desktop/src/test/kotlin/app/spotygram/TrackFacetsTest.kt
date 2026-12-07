package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackFacetsTest {
    private fun track(id: String, year: Int = 0, genre: String = "") =
        Track(
            id = id,
            chatId = 1,
            messageId = 1,
            fileId = 0,
            title = "Song",
            artist = "Artist",
            duration = 180,
            size = 1_000,
            source = "Source",
            date = 1,
            year = year,
            genre = genre,
        )

    private fun album(year: String, genre: String, tracks: List<String>) =
        Album(
            id = "album",
            title = "Album",
            artist = "Artist",
            year = year,
            genre = genre,
            createdAt = 1,
            updatedAt = 1,
            tracks = tracks,
        )

    @Test
    fun fallsBackToTheLinkedAlbum() {
        val song = track("1:10")
        val state = LibraryState(tracks = listOf(song), albums = listOf(album("1985", "Rock", listOf(song.id))))

        assertEquals(TrackFacets(1985, "Rock"), state.facets(song))
    }

    @Test
    fun trackValuesTakePrecedenceOverTheAlbum() {
        val song = track("1:10", year = 1990, genre = "Pop")
        val state = LibraryState(tracks = listOf(song), albums = listOf(album("1985", "Rock", listOf(song.id))))

        assertEquals(TrackFacets(1990, "Pop"), state.facets(song))
    }

    @Test
    fun eachFieldFallsBackIndependently() {
        val song = track("1:10", year = 1990)
        val state = LibraryState(tracks = listOf(song), albums = listOf(album("1985", "Rock", listOf(song.id))))

        assertEquals(TrackFacets(1990, "Rock"), state.facets(song))
    }

    @Test
    fun unknownMetadataStaysUnknown() {
        val song = track("1:10")
        val state = LibraryState(tracks = listOf(song), albums = emptyList())

        assertEquals(TrackFacets(0, ""), state.facets(song))
        assertNull(decadeStart(0))
    }

    @Test
    fun decadeBoundariesAreInclusivePerDecade() {
        assertEquals(1980, decadeStart(1980))
        assertEquals(1980, decadeStart(1989))
        assertEquals(1990, decadeStart(1990))
        assertEquals(2020, decadeStart(2029))
        assertNull(decadeStart(999))
        assertNull(decadeStart(2101))
    }

    @Test
    fun genreTokensSplitTrimDeduplicateAndIgnoreBlanks() {
        assertEquals(
            listOf("Rock", "Pop", "Jazz", "Blues"),
            genreTokens("Rock; Pop / Jazz, Blues | Rock"),
        )
        assertEquals(emptyList<String>(), genreTokens(" ; , | "))
        assertEquals(emptyList<String>(), genreTokens(""))
    }
}
