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

    /** Stored playlist order, skipping track ids that no longer exist or cannot play. */
    fun playlistTracks(mediaId: String, library: LibraryState): List<Track> =
        playableTracks(mediaId, library)

    fun playlistNode(mediaId: String, library: LibraryState): AutoNode? {
        val playlist = playlist(mediaId, library) ?: return null
        val tracks = playableTracks(mediaId, library)
        val artwork = playlistArtwork(playlist, tracks)
        return AutoNode(
            id = mediaId,
            title = playlist.name,
            artist = playlistTrackCount(tracks.size),
            artworkUrl = artwork.first,
            artworkData = artwork.second,
            playable = true,
            sourcePlaylistId = playlist.id,
        )
    }

    fun node(item: RecommendationItem): AutoNode? =
        when (item.kind) {
            RecommendationKind.PLAYLIST, RecommendationKind.RADIO -> {
                val limit =
                    if (item.kind == RecommendationKind.PLAYLIST) {
                        AutoLibrary.COLLECTION_ART_LIMIT
                    } else {
                        AutoLibrary.TRACK_ART_LIMIT
                    }
                val artwork = safeArtwork(item.artworkUri.orEmpty(), limit)
                AutoNode(
                    id = item.mediaId,
                    title = item.title,
                    artist = item.subtitle,
                    artworkUrl = artwork.first,
                    artworkData = artwork.second,
                    playable = true,
                    sourcePlaylistId =
                        if (item.kind == RecommendationKind.PLAYLIST) {
                            playlistId(item.mediaId)
                        } else {
                            null
                        },
                )
            }
            else -> null
        }

    private fun playableTracks(mediaId: String, library: LibraryState): List<Track> =
        playlist(mediaId, library)?.let { library.playablePlaylistTracks(it) }.orEmpty()

    /**
     * Recommendation artwork is limited to HTTPS/data. A blank playlist cover falls back to
     * the first playable track's artwork, matching the normal playlist nodes.
     */
    private fun playlistArtwork(
        playlist: Playlist,
        tracks: List<Track>,
    ): Pair<String, ByteArray?> {
        safeArtwork(playlist.coverUrl, AutoLibrary.COLLECTION_ART_LIMIT).let {
            if (it.first.isNotBlank() || it.second != null) return it
        }
        for (track in tracks) {
            safeArtwork(track.art, AutoLibrary.COLLECTION_ART_LIMIT).let {
                if (it.first.isNotBlank() || it.second != null) return it
            }
        }
        return "" to null
    }

    private fun safeArtwork(
        value: String,
        dataLimit: Int,
    ): Pair<String, ByteArray?> {
        val url = value.trim()
        return when {
            url.startsWith("data:image/", ignoreCase = true) ->
                "" to AutoLibrary.decodeDataUri(url, dataLimit)
            url.startsWith("https://", ignoreCase = true) -> url to null
            else -> "" to null
        }
    }

    private fun playlistTrackCount(count: Int): String = trackCount(count)
}
