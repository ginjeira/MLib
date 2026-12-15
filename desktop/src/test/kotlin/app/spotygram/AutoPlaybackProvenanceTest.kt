package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoPlaybackProvenanceTest {
    private fun track(id: String, available: Boolean = true) =
        Track(
            id = id,
            chatId = 1,
            messageId = id.hashCode().toLong(),
            fileId = 0,
            title = "Track $id",
            artist = "Artist",
            duration = 200,
            size = 1_000,
            source = "GinjMusic",
            date = 0,
            available = available,
        )

    private fun state(
        tracks: List<Track> = listOf(track("a"), track("b"), track("c")),
        playlists: List<Playlist> =
            listOf(Playlist(id = 7, name = "Mix", tracks = listOf("a", "b", "c"), mixEnabled = true)),
    ) = LibraryState(tracks = tracks, playlists = playlists)

    @Test
    fun singleTrackExtraResolvesPlaylist() {
        val items = listOf(AutoPlaybackItem("track:a", sourcePlaylistId = 7L))
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = items,
                trackIds = listOf("a"),
                state = state(),
                libraryReady = true,
            ),
        )
    }

    @Test
    fun multiTrackExtrasMustAllShareTheSamePlaylist() {
        val consistent =
            listOf(
                AutoPlaybackItem("track:a", 7L),
                AutoPlaybackItem("track:b", 7L),
            )
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = consistent,
                trackIds = listOf("a", "b"),
                state = state(),
                libraryReady = true,
            ),
        )
        val mixed =
            listOf(
                AutoPlaybackItem("track:a", 7L),
                AutoPlaybackItem("track:b", 8L),
            )
        assertNull(
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = mixed,
                trackIds = listOf("a", "b"),
                contextPlaylistId = 7L,
                state = state(),
                libraryReady = true,
            )
        )
        val partial =
            listOf(
                AutoPlaybackItem("track:a", 7L),
                AutoPlaybackItem("track:b", null),
            )
        assertNull(
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = partial,
                trackIds = listOf("a", "b"),
                contextPlaylistId = 7L,
                state = state(),
                libraryReady = true,
            )
        )
    }

    @Test
    fun collectionAndRecommendedMediaIdsWinOverExtrasAndContext() {
        val collectionItems =
            listOf(AutoPlaybackItem("playlist:7", sourcePlaylistId = 99L))
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "playlist:7",
                items = collectionItems,
                trackIds = listOf("a", "b"),
                contextPlaylistId = 99L,
                state = state(),
                libraryReady = true,
            ),
        )
        val recommendedItems = listOf(AutoPlaybackItem("rec:playlist:7"))
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "rec:playlist:7",
                items = recommendedItems,
                trackIds = listOf("c"),
                state = state(),
                libraryReady = true,
            ),
        )
    }

    @Test
    fun browseContextIsFallbackOnlyWhenExtrasAreAbsent() {
        val items = listOf(AutoPlaybackItem("track:a"), AutoPlaybackItem("track:b"))
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = items,
                trackIds = listOf("a", "b"),
                contextPlaylistId = 7L,
                state = state(),
                libraryReady = true,
            ),
        )
        val contexts = AutoBrowseContexts(capacity = 1)
        contexts.remember("playlist:7", listOf("a", "b"), 7L)
        contexts.remember("search:rock", listOf("a", "b"), null)
        assertNull(contexts.latestContaining("a")?.playlistId)
        // The durable extra still identifies the playlist after browse-context eviction.
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = listOf(AutoPlaybackItem("track:a", 7L)),
                trackIds = listOf("a"),
                contextPlaylistId = contexts.latestContaining("a")?.playlistId,
                state = state(),
                libraryReady = true,
            ),
        )
    }

    @Test
    fun coldLibraryPreservesContextUntilLoadedThenValidates() {
        val coldItems = listOf(AutoPlaybackItem("track:a", 7L))
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = coldItems,
                trackIds = listOf("a"),
                state = LibraryState(),
                libraryReady = false,
            ),
        )
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = coldItems,
                trackIds = listOf("a"),
                state = state(),
                libraryReady = true,
            ),
        )
        assertNull(
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:a",
                items = coldItems,
                trackIds = listOf("a"),
                state = state(playlists = emptyList()),
                libraryReady = true,
            )
        )
        assertNull(
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:c",
                items = listOf(AutoPlaybackItem("track:c", 7L)),
                trackIds = listOf("c"),
                state = state(playlists = listOf(Playlist(id = 7, name = "Other", tracks = listOf("a")))),
                libraryReady = true,
            )
        )
    }

    @Test
    fun duplicateAliasMembershipValidates() {
        val dead =
            track("dead", available = false).copy(
                title = "One More Time",
                artist = "Daft Punk",
            )
        val alias =
            track("alias", available = true).copy(
                title = "One More Time",
                artist = "Daft Punk",
            )
        val state =
            LibraryState(
                tracks = listOf(dead, alias),
                playlists = listOf(Playlist(id = 7, name = "Alias", tracks = listOf("dead"))),
            )
        assertEquals(
            7L,
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = "track:alias",
                items = listOf(AutoPlaybackItem("track:alias", 7L)),
                trackIds = listOf("alias"),
                state = state,
                libraryReady = true,
            ),
        )
    }
}
