package app.spotygram

import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture

/**
 * Session-facing player wrapper that overlays the current radio now-playing metadata on the
 * external MediaItem without touching the playback engine.
 *
 * The queue, crossfade player and ExoPlayer keep the original item/timeline. Only the state
 * exposed to [androidx.media3.session.MediaLibrarySession] (phone notification and Android
 * Auto) is rebuilt when `RadioNowPlaying` changes, so no stream is restarted and live items
 * stay non-seekable. The station stays in album/subtitle and the song/artist in
 * title/artist.
 */
@UnstableApi
internal class RadioSessionPlayer(
    player: Player,
    private val nowPlaying: () -> RadioNowPlaying,
    private val station: (String) -> RadioStation?,
    private val onStopped: () -> Unit,
) : ForwardingSimpleBasePlayer(player) {
    fun refresh() = invalidateState()

    override fun getState(): SimpleBasePlayer.State {
        val state = super.getState()
        val index = state.currentMediaItemIndex
        val data = state.playlist.getOrNull(index) ?: return state
        val item = data.mediaItem
        if (!item.isExternalStreamItem()) return state
        val uuid = item.radioStationUuid() ?: return state
        val now = nowPlaying()
        if (now.stationUuid.isBlank() || now.stationUuid != uuid) return state
        val metadata = radioSessionMetadata(item, now, station(uuid))
        val updated = item.buildUpon().setMediaMetadata(metadata).build()
        val playlist =
            state.playlist.mapIndexed { position, entry ->
                if (position == index)
                    entry.buildUpon().setMediaItem(updated).setMediaMetadata(metadata).build()
                else entry
            }
        return state.buildUpon().setPlaylist(playlist).build()
    }

    override fun handleStop(): ListenableFuture<*> {
        if (getPlayer().currentMediaItem?.isExternalStreamItem() == true) onStopped()
        return super.handleStop()
    }
}

private fun radioSessionMetadata(
    item: MediaItem,
    now: RadioNowPlaying,
    station: RadioStation?,
): MediaMetadata {
    val base = item.mediaMetadata
    val baseTitle = base.title?.toString().orEmpty()
    val stationName =
        now.stationName.ifBlank { station?.name.orEmpty() }.ifBlank { baseTitle }
    val title = now.songTitle.ifBlank { stationName }.ifBlank { baseTitle }
    val artist =
        now.artist.ifBlank { station?.tags.orEmpty() }.ifBlank {
            base.artist?.toString().orEmpty()
        }
    val artwork =
        safeExternalArtworkUri(now.artworkUri)
            ?: safeExternalArtworkUri(station?.favicon)
            ?: safeExternalArtworkUri(base.artworkUri?.toString())
    return base.buildUpon()
        .setTitle(title)
        .apply { artist.takeIf(String::isNotBlank)?.let { setArtist(it) } }
        .apply {
            stationName.takeIf(String::isNotBlank)?.let {
                setAlbumTitle(it)
                setSubtitle(it)
            }
        }
        .apply { artwork?.let { setArtworkUri(it) } }
        .build()
}
