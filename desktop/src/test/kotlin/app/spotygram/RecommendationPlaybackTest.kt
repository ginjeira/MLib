package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class RecommendationPlaybackTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun installText() {
            TestAppText.install()
        }
    }

    private fun track(id: String, title: String = "Track $id") =
        Track(
            id = id,
            chatId = 1,
            messageId = id.hashCode().toLong(),
            fileId = 0,
            title = title,
            artist = "Artist",
            duration = 200,
            size = 1_000,
            source = "GinjMusic",
            date = 0,
        )

    @Test
    fun recommendationMediaIdsRoundTripWithoutCollidingWithTracks() {
        assertEquals("rec:playlist:7", AutoRecommendations.playlistMediaId(7))
        assertEquals("radio:uuid-1", AutoRecommendations.radioMediaId("uuid-1"))
        assertEquals(7L, AutoRecommendations.playlistId("rec:playlist:7"))
        assertEquals("uuid-1", AutoRecommendations.radioUuid("radio:uuid-1"))
        assertNull(AutoRecommendations.playlistId("rec:playlist:not-a-number"))
        assertNull(AutoRecommendations.playlistId("track:7"))
        assertNull(AutoRecommendations.radioUuid("radio:"))
        assertTrue(AutoRecommendations.isRecommendation("rec:playlist:7"))
        assertTrue(AutoRecommendations.isRecommendation("radio:uuid-1"))
        assertFalse(AutoRecommendations.isRecommendation("track:1"))
    }

    @Test
    fun playlistExpansionKeepsStoredOrderAndSkipsUnknownTracks() {
        val state =
            LibraryState(
                tracks = listOf(track("a"), track("b"), track("c"), track("d").copy(available = false)),
                playlists =
                    listOf(
                        Playlist(
                            id = 7,
                            name = "Road trip",
                            tracks = listOf("c", "missing", "a", "d", "b"),
                        )
                    ),
            )

        assertEquals(
            listOf("c", "a", "b"),
            AutoRecommendations.playlistTracks("rec:playlist:7", state).map { it.id },
        )
        assertTrue(AutoRecommendations.playlistTracks("rec:playlist:8", state).isEmpty())
        assertTrue(AutoRecommendations.playlistTracks("track:1", state).isEmpty())
    }

    @Test
    fun recommendationPlaylistLookupResolvesExistingPlaylistOnly() {
        val state =
            LibraryState(
                tracks = listOf(track("a")),
                playlists = listOf(Playlist(id = 7, name = "Road trip", tracks = listOf("a"))),
            )

        assertEquals("Road trip", AutoRecommendations.playlist("rec:playlist:7", state)?.name)
        assertEquals(
            listOf("a"),
            AutoRecommendations.playlist("rec:playlist:7", state)?.tracks,
        )
        assertNull(AutoRecommendations.playlist("rec:playlist:8", state))
        assertNull(AutoRecommendations.playlist("playlist:7", state))
    }

    @Test
    fun playlistExpansionIsEmptyWhenNoTrackCanPlay() {
        val state =
            LibraryState(
                tracks = listOf(track("a").copy(available = false)),
                playlists = listOf(Playlist(id = 7, name = "Dead", tracks = listOf("a"))),
            )

        assertTrue(AutoRecommendations.playlistTracks("rec:playlist:7", state).isEmpty())
    }

    @Test
    fun queueMediaItemsKeepBareTrackIdsForWindowConsistency() {
        val state =
            LibraryState(
                tracks = listOf(track("a"), track("b"), track("c")),
                playlists =
                    listOf(
                        Playlist(id = 7, name = "Road trip", tracks = listOf("c", "a", "b"))
                    ),
            )
        val tracks = AutoRecommendations.playlistTracks("rec:playlist:7", state)

        // PlaybackQueue installs ids.map { it.id } and Track.mediaItem() must use the same
        // bare id. The recommended-playlist future now returns this window, not track:<id>.
        assertEquals(listOf("c", "a", "b"), tracks.map { it.mediaItem().mediaId })
    }

    @Test
    fun recommendationStartIsNormalOrderWithRepeatOff() {
        val mode = recommendationStartMode()

        assertEquals(PlaybackOrder.ORDERED, mode.order)
        assertEquals(Player.REPEAT_MODE_OFF, mode.repeat)
        assertFalse(mode.shuffle)
    }

    @Test
    fun collectionPlayAllIsOrderedWithoutChangingRecommendations() {
        val collection = autoCollectionStartMode()

        assertEquals(PlaybackOrder.ORDERED, collection.first)
        assertEquals(Player.REPEAT_MODE_OFF, collection.second)
        // Recommendation starts stay exactly as before.
        assertEquals(recommendationStartMode(), PlaybackMode(collection.first, collection.second))
    }

    @Test
    fun playlistNodeIsAPlayableLeafWithSafeArtwork() {
        val state =
            LibraryState(
                tracks = listOf(track("a")),
                playlists =
                    listOf(
                        Playlist(
                            id = 7,
                            name = "Road trip",
                            tracks = listOf("a"),
                            coverUrl = "https://images.example/road.jpg",
                        )
                    ),
            )

        val node = AutoRecommendations.playlistNode("rec:playlist:7", state)
        assertEquals("rec:playlist:7", node?.id)
        assertEquals("Road trip", node?.title)
        assertEquals("1 track", node?.artist)
        assertEquals("https://images.example/road.jpg", node?.artworkUrl)
        assertTrue(node?.playable == true)
        assertFalse(node?.playableCollection == true)
        assertNull(AutoRecommendations.playlistNode("rec:playlist:8", state))
    }

    @Test
    fun playlistNodeCountsPlayableTracksAndFallsBackToTrackArt() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a").copy(available = false, art = "https://images.example/dead.jpg"),
                        track("b").copy(art = "https://images.example/live.jpg"),
                    ),
                playlists =
                    listOf(
                        Playlist(
                            id = 7,
                            name = "Road trip",
                            tracks = listOf("a", "b", "missing"),
                        )
                    ),
            )

        val node = AutoRecommendations.playlistNode("rec:playlist:7", state)
        assertEquals("1 track", node?.artist)
        assertEquals("https://images.example/live.jpg", node?.artworkUrl)
    }

    @Test
    fun browseContextsKeepLatestPerParentAndCommonPlaylistMembership() {
        val contexts = AutoBrowseContexts(capacity = 4)
        contexts.remember("playlist:1", listOf("a", "b"), 1L)
        contexts.remember("mlib:tracks", listOf("a", "c", "only-tracks"), null)
        contexts.remember("search:rock", listOf("b", "c"), null)

        assertEquals("search:rock", contexts.latestContaining("b")?.parentId)
        assertEquals(null, contexts.latestContaining("b")?.playlistId)
        assertEquals("search:rock", contexts.latestContaining("c")?.parentId)
        assertEquals("playlist:1", contexts.latestContainingAll(listOf("a", "b"))?.parentId)
        assertEquals(1L, contexts.latestContainingAll(listOf("a", "b"))?.playlistId)
        assertEquals(null, contexts.latestContainingAll(emptyList()))
        assertEquals("search:rock", contexts.latestContainingAll(listOf("b", "c"))?.parentId)

        // Out-of-order callbacks update only their own key.
        contexts.remember("playlist:1", listOf("a", "b", "d"), 1L)
        assertEquals("playlist:1", contexts.latestContaining("a")?.parentId)
        assertEquals("mlib:tracks", contexts.latestContaining("only-tracks")?.parentId)
        assertEquals(listOf("a", "b", "d"), contexts.latestContaining("d")?.trackIds)
        assertEquals("playlist:1", contexts.latestContaining("b")?.parentId)
        assertEquals("search:rock", contexts.latestContaining("c")?.parentId)

        // Bounded capacity evicts the oldest context.
        contexts.remember("mlib:albums", listOf("e"), null)
        contexts.remember("mlib:artists", listOf("f"), null)
        assertEquals(null, contexts.latestContaining("only-tracks"))
        assertEquals("mlib:artists", contexts.latestContaining("f")?.parentId)
    }

    @Test
    fun recommendationItemNodeOnlyAcceptsTheSupportedKinds() {
        val playlist =
            RecommendationItem(
                id = "rec:playlist:7",
                category = RecommendationCategory.MY_PLAYLISTS,
                kind = RecommendationKind.PLAYLIST,
                mediaId = "rec:playlist:7",
                title = "Road trip",
                subtitle = "3 tracks",
                artworkUri = "https://images.example/road.jpg",
            )
        val radio =
            RecommendationItem(
                id = "radio:uuid-1",
                category = RecommendationCategory.FAVORITE_RADIOS,
                kind = RecommendationKind.RADIO,
                mediaId = "radio:uuid-1",
                title = "Jazz FM",
                subtitle = "PT",
                artworkUri = null,
            )
        val track =
            RecommendationItem(
                id = "track:1",
                category = RecommendationCategory.RECENTLY_PLAYED,
                kind = RecommendationKind.TRACK,
                mediaId = "track:1",
                title = "Song",
                subtitle = "Artist",
                artworkUri = null,
            )

        assertEquals("https://images.example/road.jpg", AutoRecommendations.node(playlist)?.artworkUrl)
        assertEquals("PT", AutoRecommendations.node(radio)?.artist)
        assertNull(AutoRecommendations.node(track))
    }
}
