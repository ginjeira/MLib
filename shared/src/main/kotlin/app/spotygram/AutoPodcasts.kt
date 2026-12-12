package app.spotygram

/**
 * Pure Android Auto model for podcasts. It owns the podcast media-ID namespaces and the
 * browse-node builders so the service and the desktop tests share one implementation.
 *
 * Podcast media IDs never reuse the `track:`, `radio:`, `rec:` or `playlist:` namespaces.
 */
object AutoPodcasts {
    const val PODCASTS = "mlib:podcasts"
    const val PODCAST_CONTINUE = "mlib:podcast_continue"
    const val PODCAST_SUBSCRIPTIONS = "mlib:podcast_subscriptions"
    const val PODCAST_RECENT = "mlib:podcast_recent"
    const val PODCAST_SHOW_PREFIX = "podcast:show:"

    /** A show ID is already `show:<uuid>`, so this yields `podcast:show:<uuid>`. */
    fun podcastShowMediaId(showId: String): String = "podcast:$showId"

    fun isPodcastShow(mediaId: String): Boolean = mediaId.startsWith(PODCAST_SHOW_PREFIX)

    fun podcastShowIdOf(mediaId: String): String? =
        if (isPodcastShow(mediaId)) mediaId.removePrefix("podcast:") else null

    fun isPodcastEpisode(mediaId: String): Boolean = podcastEpisodeIdOf(mediaId) != null

    fun isPodcastMediaId(mediaId: String): Boolean =
        isPodcastShow(mediaId) || isPodcastEpisode(mediaId)

    fun podcastEpisodeNode(episode: PodcastEpisode, show: PodcastShow): AutoNode {
        val showTitle = show.title.ifBlank { show.author }
        return AutoNode(
            id = podcastMediaId(episode.id),
            title = episode.title,
            artist = showTitle,
            album = showTitle,
            artworkUrl = podcastArtwork(episode.imageUrl.ifBlank { show.imageUrl }),
            playable = podcastAudioPlayable(episode),
        )
    }

    fun podcastShowNode(show: PodcastShow): AutoNode =
        AutoNode(
            id = podcastShowMediaId(show.id),
            title = show.title,
            artist = show.author,
            artworkUrl = podcastArtwork(show.imageUrl),
        )

    /**
     * Builds episode nodes in feed order. Episodes whose show is missing are dropped; HTTP-only
     * episodes stay in the list but are marked non-playable so the host can explain the limit.
     */
    fun podcastEpisodeNodes(
        episodes: List<PodcastEpisode>,
        showsById: Map<String, PodcastShow>,
    ): List<AutoNode> =
        episodes.mapNotNull { episode ->
            val show = showsById[episode.showId] ?: return@mapNotNull null
            podcastEpisodeNode(episode, show)
        }
}
