package app.spotygram

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi

private const val MAX_EXTERNAL_ARTWORK_URI_CHARS = 4 * 1024

/** True when this Media3 item is an HTTP(S) stream rather than a spotygram Track. */
@UnstableApi
internal fun MediaItem.isExternalStreamItem(): Boolean =
    isExternalStreamUri(localConfiguration?.uri?.toString())

/** Stable Radio Browser UUID carried by a radio media item, or null for music/external items. */
internal fun MediaItem.radioStationUuid(): String? =
    mediaId
        .takeIf { it.startsWith(AutoLibrary.RADIO_PREFIX) }
        ?.removePrefix(AutoLibrary.RADIO_PREFIX)
        ?.takeIf { it.isNotBlank() }

/**
 * Builds the session MediaItem for an external radio stream. The URI is the stream URL, the
 * media id never resolves through the Track catalogue, and HLS gets an explicit MIME type so
 * DefaultMediaSourceFactory can select the HLS module even without an .m3u8 suffix.
 */
@UnstableApi
internal fun radioNativeMediaItem(
    uri: String,
    title: String,
    artist: String?,
    artworkUri: String?,
    mimeType: String?,
    isLive: Boolean,
    mediaId: String? = null,
): MediaItem {
    val metadata =
        MediaMetadata.Builder()
            .setTitle(title.trim())
            .setIsPlayable(true)
            .setIsBrowsable(false)
    artist?.trim()?.takeIf { it.isNotEmpty() }?.let(metadata::setArtist)
    safeExternalArtworkUri(artworkUri)?.let(metadata::setArtworkUri)
    val streamUri = Uri.parse(uri)
    val builder =
        MediaItem.Builder()
            .setMediaId(externalMediaId(uri, mediaId))
            .setUri(streamUri)
            .setMediaMetadata(metadata.build())
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder().setMediaUri(streamUri).build()
            )
    externalStreamMimeType(uri, mimeType)?.let(builder::setMimeType)
    if (isLive) builder.setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
    return builder.build()
}

/**
 * Builds the native MediaItem for a podcast episode. The audio URI is an external HTTPS stream,
 * but the media id stays in the `podcast:episode:*` namespace so the service can recognize it
 * before Media3 resolves any URI. Podcasts are never live, so no LiveConfiguration is attached.
 */
@UnstableApi
internal fun podcastNativeMediaItem(episode: PodcastEpisode, show: PodcastShow?): MediaItem {
    val streamUri = Uri.parse(episode.audioUrl)
    val showTitle = show?.title?.trim()?.takeIf { it.isNotEmpty() }
    val artwork = podcastArtwork(episode.imageUrl.ifBlank { show?.imageUrl.orEmpty() })
    val metadata =
        MediaMetadata.Builder()
            .setTitle(episode.title.trim())
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
    showTitle?.let {
        metadata.setArtist(it)
        metadata.setAlbumTitle(it)
    }
    safeExternalArtworkUri(artwork)?.let(metadata::setArtworkUri)
    val builder =
        MediaItem.Builder()
            .setMediaId(podcastMediaId(episode.id))
            .setUri(streamUri)
            .setMediaMetadata(metadata.build())
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder().setMediaUri(streamUri).build()
            )
    val safeMime =
        episode.mimeType.trim().takeIf {
            it.startsWith("audio/", ignoreCase = true) ||
                it.startsWith("application/", ignoreCase = true)
        }
    externalStreamMimeType(episode.audioUrl, safeMime)?.let(builder::setMimeType)
    return builder.build()
}

/** Normalizes a controller-supplied external item without losing its live hint. */
@UnstableApi
internal fun MediaItem.asExternalStreamItem(): MediaItem {
    val uri = localConfiguration?.uri?.toString() ?: return this
    val live = liveConfiguration != MediaItem.LiveConfiguration.UNSET
    return radioNativeMediaItem(
        uri = uri,
        title = mediaMetadata.title?.toString().orEmpty(),
        artist = mediaMetadata.artist?.toString(),
        artworkUri = mediaMetadata.artworkUri?.toString(),
        mimeType = localConfiguration?.mimeType,
        isLive = live,
        mediaId = mediaId.takeIf { it.isNotBlank() },
    )
}

internal fun safeExternalArtworkUri(value: String?): Uri? {
    val url = value?.trim().orEmpty()
    if (url.isEmpty() || url.length > MAX_EXTERNAL_ARTWORK_URI_CHARS) return null
    val lower = url.lowercase()
    return when {
        lower.startsWith("https://") || lower.startsWith("data:image/") -> Uri.parse(url)
        else -> null
    }
}
