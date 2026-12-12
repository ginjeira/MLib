package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPodcastsTest {
    private fun show(
        id: String = "show:abc",
        title: String = "The Show",
        author: String = "The Author",
        imageUrl: String = "https://example.invalid/show.jpg",
    ) = PodcastShow(
        id = id,
        feedUrl = "https://example.invalid/feed.xml",
        title = title,
        author = author,
        imageUrl = imageUrl,
    )

    private fun episode(
        id: String = "episode:1",
        showId: String = "show:abc",
        title: String = "Episode 1",
        audioUrl: String = "https://example.invalid/episode.mp3",
        imageUrl: String = "",
    ) = PodcastEpisode(
        id = id,
        showId = showId,
        title = title,
        audioUrl = audioUrl,
        imageUrl = imageUrl,
    )

    @Test
    fun episodeNodeUsesThePodcastNamespaceAndShowMetadata() {
        val show = show()
        val node = AutoPodcasts.podcastEpisodeNode(episode(), show)

        assertEquals("podcast:episode:1", node.id)
        assertEquals("Episode 1", node.title)
        assertEquals("The Show", node.artist)
        assertEquals("The Show", node.album)
        assertEquals("https://example.invalid/show.jpg", node.artworkUrl)
        assertTrue(node.playable)
        assertFalse(node.playableCollection)
        assertEquals(AutoMediaKind.PODCAST_EPISODE, node.mediaKind())
        assertEquals("episode:1", podcastEpisodeIdOf(node.id))
    }

    @Test
    fun episodeArtworkPrefersTheEpisodeImageOverTheShowImage() {
        val node =
            AutoPodcasts.podcastEpisodeNode(
                episode(imageUrl = "https://example.invalid/episode.jpg"),
                show(),
            )
        assertEquals("https://example.invalid/episode.jpg", node.artworkUrl)
    }

    @Test
    fun httpOnlyEpisodesStayInTheListButAreNotPlayable() {
        val node =
            AutoPodcasts.podcastEpisodeNode(
                episode(audioUrl = "http://example.invalid/episode.mp3"),
                show(),
            )
        assertEquals("podcast:episode:1", node.id)
        assertFalse(node.playable)
        assertFalse(node.playableCollection)
    }

    @Test
    fun showNodeIsBrowsableButNeverPlayable() {
        val show = show()
        val node = AutoPodcasts.podcastShowNode(show)

        assertEquals("podcast:show:abc", node.id)
        assertEquals("The Show", node.title)
        assertEquals("The Author", node.artist)
        assertEquals("https://example.invalid/show.jpg", node.artworkUrl)
        assertFalse(node.playable)
        assertFalse(node.playableCollection)
        assertFalse(node.isPlayableNode())
        assertEquals(AutoMediaKind.PODCAST_SHOW, node.mediaKind())
        assertEquals("show:abc", AutoPodcasts.podcastShowIdOf(node.id))
    }

    @Test
    fun episodeNodesPreserveOrderAndSkipMissingShows() {
        val showA = show(id = "show:a", title = "Show A")
        val showB = show(id = "show:b", title = "Show B")
        val episodes =
            listOf(
                episode(id = "episode:1", showId = "show:a"),
                episode(id = "episode:missing", showId = "show:missing"),
                episode(id = "episode:2", showId = "show:a"),
                episode(id = "episode:3", showId = "show:b"),
            )
        val nodes =
            AutoPodcasts.podcastEpisodeNodes(
                episodes,
                mapOf(showA.id to showA, showB.id to showB),
            )
        assertEquals(
            listOf("podcast:episode:1", "podcast:episode:2", "podcast:episode:3"),
            nodes.map { it.id },
        )
        assertEquals(listOf("Show A", "Show A", "Show B"), nodes.map { it.artist })
    }

    @Test
    fun blankShowTitleFallsBackToTheAuthor() {
        val node =
            AutoPodcasts.podcastEpisodeNode(
                episode(),
                show(title = "", author = "Fallback Author"),
            )
        assertEquals("Fallback Author", node.artist)
        assertEquals("Fallback Author", node.album)
    }

    @Test
    fun mediaIdHelpersOnlyMatchTheirOwnNamespaces() {
        val showId = "show:abc"
        val episodeId = "episode:1"
        val showMediaId = AutoPodcasts.podcastShowMediaId(showId)
        val episodeMediaId = podcastMediaId(episodeId)

        assertEquals("podcast:show:abc", showMediaId)
        assertEquals("podcast:episode:1", episodeMediaId)

        assertTrue(AutoPodcasts.isPodcastShow(showMediaId))
        assertFalse(AutoPodcasts.isPodcastShow(episodeMediaId))
        assertTrue(AutoPodcasts.isPodcastEpisode(episodeMediaId))
        assertFalse(AutoPodcasts.isPodcastEpisode(showMediaId))
        assertTrue(AutoPodcasts.isPodcastMediaId(showMediaId))
        assertTrue(AutoPodcasts.isPodcastMediaId(episodeMediaId))

        assertEquals(showId, AutoPodcasts.podcastShowIdOf(showMediaId))
        assertNull(AutoPodcasts.podcastShowIdOf(episodeMediaId))
        assertEquals(episodeId, podcastEpisodeIdOf(episodeMediaId))
        assertNull(podcastEpisodeIdOf(showMediaId))

        listOf("track:1", "radio:1", "rec:playlist:1", "playlist:1", "album:1", "artist:A")
            .forEach { foreign ->
                assertFalse(AutoPodcasts.isPodcastShow(foreign))
                assertFalse(AutoPodcasts.isPodcastEpisode(foreign))
                assertFalse(AutoPodcasts.isPodcastMediaId(foreign))
            }
    }

    @Test
    fun podcastIdsDoNotCollideWithExistingNamespaces() {
        val showId = AutoPodcasts.podcastShowNode(show()).id
        val episodeId = AutoPodcasts.podcastEpisodeNode(episode(), show()).id
        val foreignPrefixes =
            listOf("track:", "radio:", "rec:", "playlist:", "album:", "artist:")
        listOf(showId, episodeId).forEach { id ->
            foreignPrefixes.forEach { prefix -> assertFalse(id.startsWith(prefix)) }
        }
        assertTrue(showId != episodeId)
    }
}
