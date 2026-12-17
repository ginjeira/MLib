package app.spotygram

import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Session-facing player wrapper that overlays the now-playing display metadata on the current
 * MediaItem without touching the playback engine.
 *
 * The queue, crossfade player and ExoPlayer keep the original item/timeline. Only the state
 * exposed to [androidx.media3.session.MediaLibrarySession] (phone notification and Android
 * Auto) is rebuilt, so no stream is restarted and live items stay non-seekable. For radio the
 * artist (or song when the stream sends no artist) is the primary title, the song is the
 * secondary line and the station stays the album title. Music tracks use the artist-primary,
 * song-secondary order for the current item and every other non-external queue entry, so the
 * session playlist is consistent. Duplicate or blank secondary lines are cleared. External
 * podcast/radio items are never rewritten, and a running crossfade keeps its own label/badge.
 */
@UnstableApi
internal class RadioSessionPlayer(
    player: Player,
    private val nowPlaying: () -> RadioNowPlaying,
    private val station: (String) -> RadioStation?,
    private val compositeArtwork: (RadioNowPlaying, RadioStation?) -> ByteArray? = { _, _ -> null },
) : ForwardingSimpleBasePlayer(player) {
    fun refresh() = invalidateState()

    /**
     * Routes session Next/Previous/seek commands directly to the underlying player using its
     * authoritative timeline/index. ForwardingSimpleBasePlayer otherwise recomputes some seeks
     * from the metadata-overlaid wrapper state, which can be stale around window/handoff updates
     * and drop the explicit target index (Android Auto/MediaController).
     */
    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        val underlying = getPlayer()
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION -> {
                underlying.seekToDefaultPosition()
            }
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> {
                underlying.seekTo(positionMs)
            }
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> {
                // Route through the underlying Next/Previous policy instead of recomputing a
                // target index on the metadata-overlaid wrapper timeline.
                underlying.seekToPreviousMediaItem()
            }
            Player.COMMAND_SEEK_TO_PREVIOUS -> {
                underlying.seekToPrevious()
            }
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> {
                // Keep CrossfadePlayer's nextCommandHandler/quick-mix policy in the path and
                // bypass SimpleBasePlayer.seekTo: its post-seek state update emits a synthetic
                // SEEK discontinuity even when the mix handler consumed the command, which
                // would cancel the mix PlaybackQueue just started.
                val composite = underlying as? CrossfadePlayer
                if (composite != null) composite.requestNext()
                else underlying.seekToNextMediaItem()
            }
            Player.COMMAND_SEEK_TO_NEXT -> {
                val composite = underlying as? CrossfadePlayer
                if (composite != null) composite.requestNext()
                else underlying.seekToNext()
            }
            Player.COMMAND_SEEK_TO_MEDIA_ITEM -> {
                val target = mediaItemIndex
                if (target !in 0 until underlying.mediaItemCount) {
                    underlying.seekToDefaultPosition()
                } else if (positionMs == C.TIME_UNSET) {
                    underlying.seekToDefaultPosition(target)
                } else {
                    underlying.seekTo(target, positionMs)
                }
            }
            Player.COMMAND_SEEK_BACK -> underlying.seekBack()
            Player.COMMAND_SEEK_FORWARD -> underlying.seekForward()
            else -> return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        }
        return Futures.immediateVoidFuture()
    }

    override fun getState(): SimpleBasePlayer.State {
        val state = super.getState()
        val index = state.currentMediaItemIndex
        val data = state.playlist.getOrNull(index) ?: return state.withMusicMetadata()
        val item = data.mediaItem
        if (item.isExternalStreamItem()) {
            val uuid = item.radioStationUuid() ?: return state.withMusicMetadata()
            val now = nowPlaying()
            if (now.stationUuid.isBlank() || now.stationUuid != uuid) {
                return state.withMusicMetadata()
            }
            val radioStation = station(uuid)
            val metadata =
                radioSessionMetadata(
                    item = item,
                    now = now,
                    station = radioStation,
                    composite = compositeArtwork(now, radioStation),
                )
            return state.withSessionMetadata { position, entry ->
                if (position == index) entry.withMetadata(item, metadata)
                else entry.withMusicMetadata()
            }
        }
        val underlying = getPlayer()
        if (underlying is CrossfadePlayer && underlying.isCrossfadeMetadataActive) {
            // Keep the composite's crossfade label/badge instead of rewriting the item.
            return state
        }
        return state.withMusicMetadata()
    }

    private fun SimpleBasePlayer.State.withMusicMetadata(): SimpleBasePlayer.State =
        withSessionMetadata { _, entry -> entry.withMusicMetadata() }

    /**
     * Rebuilds [playlist] in place, letting [transform] rebuild each entry's media item and
     * metadata. Every other field of the [SimpleBasePlayer.MediaItemData] (uid, tracks, positions,
     * duration, periods, live configuration and the media id) is preserved.
     */
    private fun SimpleBasePlayer.State.withSessionMetadata(
        transform: (position: Int, entry: SimpleBasePlayer.MediaItemData) ->
            SimpleBasePlayer.MediaItemData,
    ): SimpleBasePlayer.State {
        val playlist = playlist.mapIndexed(transform)
        return buildUpon().setPlaylist(playlist).build()
    }

    private fun SimpleBasePlayer.MediaItemData.withMusicMetadata(): SimpleBasePlayer.MediaItemData {
        if (mediaItem.isExternalStreamItem()) return this
        val metadata = musicSessionMetadata(mediaItem) ?: return this
        return withMetadata(mediaItem, metadata)
    }

    private fun SimpleBasePlayer.MediaItemData.withMetadata(
        item: MediaItem,
        metadata: MediaMetadata,
    ): SimpleBasePlayer.MediaItemData {
        val updated = item.buildUpon().setMediaMetadata(metadata).build()
        return buildUpon().setMediaItem(updated).setMediaMetadata(metadata).build()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun radioSessionMetadata(
    item: MediaItem,
    now: RadioNowPlaying,
    station: RadioStation?,
    composite: ByteArray?,
): MediaMetadata {
    val base = item.mediaMetadata
    val baseTitle = base.title?.toString().orEmpty()
    val stationName =
        now.stationName.ifBlank { station?.name.orEmpty() }.ifBlank { baseTitle }
    val lines =
        radioNowPlayingLines(
            artist = now.artist,
            songTitle = now.songTitle,
            stationName = stationName,
            baseTitle = baseTitle,
        )
    val artwork =
        safeExternalArtworkUri(now.artworkUri)
            ?: safeExternalArtworkUri(station?.logoUrl)
            ?: safeExternalArtworkUri(base.artworkUri?.toString())
    val metadata =
        base.buildUpon()
            .setTitle(lines.primary)
            .setArtist(lines.secondary)
            .setSubtitle(lines.secondary)
            .apply { lines.album?.let { setAlbumTitle(it) } }
    if (composite != null) {
        metadata.setArtworkUri(null).setArtworkData(composite)
    } else {
        artwork?.let { metadata.setArtworkUri(it) }
    }
    return metadata.build()
}

/**
 * Reorders a music item's display metadata so Android Auto shows the artist on the primary
 * line and the song on the secondary line. The item's media id, artwork, media type and album
 * title are preserved. Items without both artist and title are left untouched.
 */
private fun musicSessionMetadata(item: MediaItem): MediaMetadata? {
    val base = item.mediaMetadata
    val lines =
        musicNowPlayingLines(
            artist = base.artist?.toString().orEmpty(),
            title = base.title?.toString().orEmpty(),
            albumTitle = base.albumTitle?.toString(),
        ) ?: return null
    return base.buildUpon()
        .setTitle(lines.primary)
        .setArtist(lines.secondary)
        .setSubtitle(lines.secondary)
        .apply { lines.album?.let { setAlbumTitle(it) } }
        .build()
}
