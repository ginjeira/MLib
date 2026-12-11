package app.spotygram

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumGainTest {
    @Test
    fun sameAlbumIdsAreAlbumPlayback() {
        assertTrue(albumPlayback(listOf("album", "album")))
    }

    @Test
    fun mixedAlbumIdsAreNotAlbumPlayback() {
        assertFalse(albumPlayback(listOf("album-one", "album-two")))
    }

    @Test
    fun shuffleReverseAndRepeatOneDisableAlbumMode() {
        val ids = listOf("album", "album")
        assertFalse(isAlbumPlayback(ids, shuffle = true, reversed = false, Player.REPEAT_MODE_OFF))
        assertFalse(isAlbumPlayback(ids, shuffle = false, reversed = true, Player.REPEAT_MODE_OFF))
        assertFalse(isAlbumPlayback(ids, shuffle = false, reversed = false, Player.REPEAT_MODE_ONE))
        assertTrue(isAlbumPlayback(ids, shuffle = false, reversed = false, Player.REPEAT_MODE_ALL))
    }

    @Test
    fun singleTrackAndMissingAlbumsAreNotAlbumPlayback() {
        assertFalse(albumPlayback(listOf("album")))
        assertFalse(albumPlayback(listOf("album", "album", null)))
        assertFalse(albumPlayback(listOf("album", null)))
        assertFalse(albumPlayback(listOf(null, null)))
    }

    @Test
    fun blankAlbumIdsAreNotAlbumPlayback() {
        assertFalse(albumPlayback(listOf("", "")))
        assertFalse(albumPlayback(listOf("   ", "   ")))
        assertFalse(albumPlayback(listOf("album", " ")))
    }

    private fun albumPlayback(ids: List<String?>) =
        isAlbumPlayback(
            ids,
            shuffle = false,
            reversed = false,
            repeatMode = Player.REPEAT_MODE_OFF,
        )
}
