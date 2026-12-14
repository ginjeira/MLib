package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowPlayingDisplayTest {
    @Test
    fun radioUsesArtistThenSongAndKeepsStationAsAlbum() {
        val lines =
            radioNowPlayingLines(
                artist = "Artist",
                songTitle = "Song",
                stationName = "Station",
                baseTitle = "Fallback",
            )
        assertEquals("Artist", lines.primary)
        assertEquals("Song", lines.secondary)
        assertEquals("Station", lines.album)
    }

    @Test
    fun radioSongOnlyFallsBackToSongAndShowsStationAsAlbum() {
        val lines =
            radioNowPlayingLines(
                artist = "",
                songTitle = "Song",
                stationName = "Station",
                baseTitle = "Fallback",
            )
        assertEquals("Song", lines.primary)
        assertNull(lines.secondary)
        assertEquals("Station", lines.album)
    }

    @Test
    fun radioArtistOnlyHasNoSecondaryAndShowsStationAsAlbum() {
        val lines =
            radioNowPlayingLines(
                artist = "Artist",
                songTitle = "",
                stationName = "Station",
                baseTitle = "Fallback",
            )
        assertEquals("Artist", lines.primary)
        assertNull(lines.secondary)
        assertEquals("Station", lines.album)
    }

    @Test
    fun radioStationOnlyShowsStationOnBothLines() {
        val lines =
            radioNowPlayingLines(
                artist = "",
                songTitle = "",
                stationName = "Station",
                baseTitle = "Fallback",
            )
        assertEquals("Station", lines.primary)
        assertEquals("Station", lines.secondary)
        assertNull(lines.album)
    }

    @Test
    fun radioBaseTitleFillsBothLinesWhenStationMissing() {
        val lines =
            radioNowPlayingLines(
                artist = "",
                songTitle = "",
                stationName = "",
                baseTitle = "Base",
            )
        assertEquals("Base", lines.primary)
        assertEquals("Base", lines.secondary)
        assertNull(lines.album)
    }

    @Test
    fun radioDoesNotRepeatTheSongOnBothLines() {
        val lines =
            radioNowPlayingLines(
                artist = "Artist",
                songTitle = "Artist",
                stationName = "Station",
                baseTitle = "",
            )
        assertEquals("Artist", lines.primary)
        assertNull(lines.secondary)
        assertEquals("Station", lines.album)
    }

    @Test
    fun musicUsesArtistFirstAndPreservesTheAlbum() {
        val lines =
            musicNowPlayingLines(
                artist = " Artist ",
                title = " Song ",
                albumTitle = " Album ",
            )
        assertEquals("Artist", lines?.primary)
        assertEquals("Song", lines?.secondary)
        assertEquals("Album", lines?.album)
    }

    @Test
    fun musicWithoutAnArtistOrTitleIsLeftUntouched() {
        assertNull(musicNowPlayingLines(artist = "", title = "Song", albumTitle = "Album"))
        assertNull(musicNowPlayingLines(artist = "Artist", title = "", albumTitle = "Album"))
    }

    @Test
    fun musicBlankAlbumBecomesNull() {
        val lines = musicNowPlayingLines(artist = "Artist", title = "Song", albumTitle = "  ")
        assertEquals("Artist", lines?.primary)
        assertEquals("Song", lines?.secondary)
        assertNull(lines?.album)
    }
}
