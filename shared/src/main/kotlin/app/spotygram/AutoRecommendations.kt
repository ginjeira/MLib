package app.spotygram

/**
 * Pure bridge between the recommendation engine and Android Auto.
 *
 * Recommendation items are playable leaves even when they represent a playlist: the car
 * cannot browse a recommended playlist, it must start it. Media ids are stable and are the
 * only contract the service needs to expand a recommendation back into tracks.
 */
object AutoRecommendations {
    const val LIMIT = 10
    const val PLAYLIST_PREFIX = "rec:playlist:"
    const val RADIO_PREFIX = "radio:"

    fun playlistMediaId(playlistId: Long): String = "$PLAYLIST_PREFIX$playlistId"

    fun radioMediaId(uuid: String): String = "$RADIO_PREFIX$uuid"

    fun playlistId(mediaId: String): Long? =
        mediaId.takeIf { it.startsWith(PLAYLIST_PREFIX) }
            ?.removePrefix(PLAYLIST_PREFIX)
            ?.toLongOrNull()

    fun radioUuid(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(RADIO_PREFIX) }
            ?.removePrefix(RADIO_PREFIX)
            ?.takeIf { it.isNotBlank() }

    fun isPlaylist(mediaId: String): Boolean = playlistId(mediaId) != null

    fun isRadio(mediaId: String): Boolean = radioUuid(mediaId) != null

    fun isRecommendation(mediaId: String): Boolean = isPlaylist(mediaId) || isRadio(mediaId)

    fun playlist(mediaId: String, library: LibraryState): Playlist? {
        val id = playlistId(mediaId) ?: return null
        return library.playlists.firstOrNull { it.id == id }
    }

    /** Stored playlist order, skipping track ids that no longer exist in the library. */
    fun playlistTracks(mediaId: String, library: LibraryState): List<Track> =
        playlist(mediaId, library)?.tracks.orEmpty().mapNotNull(library.byId::get)

    fun playlistNode(mediaId: String, library: LibraryState): AutoNode? {
        val playlist = playlist(mediaId, library) ?: return null
        val artwork = safeArtwork(playlist.coverUrl)
        return AutoNode(
            id = mediaId,
            title = playlist.name,
            artist = playlistTrackCount(playlist.tracks.size),
            artworkUrl = artwork.first,
            artworkData = artwork.second,
            playable = true,
        )
    }

    fun node(item: RecommendationItem): AutoNode? =
        when (item.kind) {
            RecommendationKind.PLAYLIST, RecommendationKind.RADIO -> {
                val artwork = safeArtwork(item.artworkUri.orEmpty())
                AutoNode(
                    id = item.mediaId,
                    title = item.title,
                    artist = item.subtitle,
                    artworkUrl = artwork.first,
                    artworkData = artwork.second,
                    playable = true,
                )
            }
            else -> null
        }

    private fun safeArtwork(value: String): Pair<String, ByteArray?> {
        val url = value.trim()
        return when {
            url.startsWith("data:image/", ignoreCase = true) ->
                "" to AutoLibrary.decodeDataUri(url, AutoLibrary.TRACK_ART_LIMIT)
            url.startsWith("https://", ignoreCase = true) -> url to null
            else -> "" to null
        }
    }

    private fun playlistTrackCount(count: Int): String =
        if (count == 1) "1 track" else "$count tracks"
}
