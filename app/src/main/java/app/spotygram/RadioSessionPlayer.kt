package app.spotygram

import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture

/**
 * Session-facing player wrapper that overlays the now-playing display metadata on the current
 * MediaItem without touching the playback engine.
 *
 * The queue, crossfade player and ExoPlayer keep the original item/timeline. Only the state
 * exposed to [androidx.media3.session.MediaLibrarySession] (phone notification and Android
 * Auto) is rebuilt, so no stream is restarted and live items stay non-seekable. For radio the
 * artist (or song when the stream sends no artist) is the primary title and the song is the
 * secondary artist line, with the station in album/subtitle. Music tracks use the same
 * artist-primary, song-secondary order. Playback queue entries are never rewritten.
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
        if (item.isExternalStreamItem()) {
            val uuid = item.radioStationUuid() ?: return state
            val now = nowPlaying()
            if (now.stationUuid.isBlank() || now.stationUuid != uuid) return state
            return state.withCurrentMetadata(
                index,
                item,
                radioSessionMetadata(item, now, station(uuid)),
            )
        }
        val metadata = musicSessionMetadata(item) ?: return state
        return state.withCurrentMetadata(index, item, metadata)
    }

    private fun SimpleBasePlayer.State.withCurrentMetadata(
        index: Int,
        item: MediaItem,
        metadata: MediaMetadata,
    ): SimpleBasePlayer.State {
        val updated = item.buildUpon().setMediaMetadata(metadata).build()
        val playlist =
            playlist.mapIndexed { position, entry ->
                if (position == index)
                    entry.buildUpon().setMediaItem(updated).setMediaMetadata(metadata).build()
                else entry
            }
        return buildUpon().setPlaylist(playlist).build()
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
    val title = now.artist.ifBlank { now.songTitle }.ifBlank { stationName }.ifBlank { baseTitle }
    val artist =
        now.songTitle.takeIf { it.isNotBlank() && it != title }
            ?: stationName.takeIf { it.isNotBlank() && it != title }
    val artwork =
        safeExternalArtworkUri(now.artworkUri)
            ?: safeExternalArtworkUri(station?.logoUrl)
            ?: safeExternalArtworkUri(base.artworkUri?.toString())
    return base.buildUpon()
        .setTitle(title)
        .apply { artist?.let { setArtist(it) } }
        .apply {
            stationName.takeIf(String::isNotBlank)?.let {
                setAlbumTitle(it)
                setSubtitle(it)
            }
        }
        .apply { artwork?.let { setArtworkUri(it) } }
        .build()
}

/**
 * Reorders a music item's display metadata so Android Auto shows the artist on the primary
 * line and the song on the secondary line. The item's media id, artwork, media type and all
 * other metadata fields are preserved. Items without both artist and title are left untouched.
 */
private fun musicSessionMetadata(item: MediaItem): MediaMetadata? {
    val base = item.mediaMetadata
    val artist = base.artist?.toString().orEmpty()
    val title = base.title?.toString().orEmpty()
    if (artist.isBlank() || title.isBlank()) return null
    val subtitle =
        base.subtitle?.toString().orEmpty().ifBlank { base.albumTitle?.toString().orEmpty() }
    return base.buildUpon()
        .setTitle(artist)
        .setArtist(title)
        .apply { subtitle.takeIf(String::isNotBlank)?.let { setSubtitle(it) } }
        .build()
}
