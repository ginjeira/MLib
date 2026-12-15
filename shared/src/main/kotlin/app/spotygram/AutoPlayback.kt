package app.spotygram

/** MediaItem request metadata extras key carrying the playlist that owns a browsed Android Auto track. */
const val EXTRA_SOURCE_PLAYLIST_ID = "app.spotygram.SOURCE_PLAYLIST_ID"

/** Minimal media item shape used by the pure Android Auto start/provenance helpers. */
data class AutoPlaybackItem(
    val mediaId: String,
    val sourcePlaylistId: Long? = null,
)

/**
 * Pure Android Auto playlist provenance rules.
 *
 * Priority is the explicit collection/recommended media id, then the playlist id carried by
 * the requested media items (single or multi), then the browsed context. Multi-item requests
 * are only attributed when every item carries the same playlist id; mixed or partial extras
 * are treated as inconsistent rather than guessing.
 */
object AutoPlaybackProvenance {
    fun normalizePlaylistId(id: Long?): Long? = id?.takeIf { it > 0L }

    fun playlistIdFromMediaId(mediaId: String): Long? {
        AutoRecommendations.playlistId(mediaId)?.let { return normalizePlaylistId(it) }
        return mediaId
            .takeIf { it.startsWith(AutoLibrary.PLAYLIST_PREFIX) }
            ?.removePrefix(AutoLibrary.PLAYLIST_PREFIX)
            ?.toLongOrNull()
            ?.let(::normalizePlaylistId)
    }

    fun sourcePlaylistIdCandidate(
        selectedMediaId: String?,
        items: List<AutoPlaybackItem>,
        contextPlaylistId: Long? = null,
    ): Long? {
        val explicitIds =
            items.mapNotNull { playlistIdFromMediaId(it.mediaId) }.distinct()
        if (explicitIds.size > 1) return null
        explicitIds.singleOrNull()?.let { return it }
        playlistIdFromMediaId(selectedMediaId.orEmpty())?.let { return it }

        val extras = items.map { normalizePlaylistId(it.sourcePlaylistId) }
        if (items.size > 1) {
            if (extras.any { it != null }) {
                if (extras.any { it == null }) return null
                val distinct = extras.filterNotNull().distinct()
                return distinct.singleOrNull()
            }
        } else if (extras.isNotEmpty()) {
            extras[0]?.let { return it }
        }
        return normalizePlaylistId(contextPlaylistId)
    }

    fun resolveSourcePlaylistId(
        selectedMediaId: String?,
        items: List<AutoPlaybackItem>,
        trackIds: List<String>,
        contextPlaylistId: Long? = null,
        state: LibraryState = LibraryState(),
        libraryReady: Boolean = true,
    ): Long? {
        val candidate = sourcePlaylistIdCandidate(selectedMediaId, items, contextPlaylistId)
            ?: return null
        if (!libraryReady) return candidate
        val playlist = state.playlists.firstOrNull { it.id == candidate } ?: return null
        if (
            trackIds.isNotEmpty() &&
                !trackIds.all { playlistContainsTrack(state, playlist, it) }
        ) {
            return null
        }
        return candidate
    }

    private fun playlistContainsTrack(
        state: LibraryState,
        playlist: Playlist,
        trackId: String,
    ): Boolean =
        playlist.tracks.any { memberId ->
            memberId == trackId ||
                state.duplicates.aliases(memberId).any { it.id == trackId }
        }
}
