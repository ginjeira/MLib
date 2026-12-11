package app.spotygram

/** HLS media type used when a stream does not expose the m3u8 extension. */
const val EXTERNAL_HLS_MIME_TYPE = "application/x-mpegURL"

private const val HLS_MIME_TYPE_VND = "application/vnd.apple.mpegurl"

/** True when [uri] is an external HTTP(S) stream instead of a spotygram Track URI. */
fun isExternalStreamUri(uri: String?): Boolean {
    val value = uri?.trim().orEmpty()
    return value.startsWith("http://", ignoreCase = true) ||
        value.startsWith("https://", ignoreCase = true)
}

/** True when the stream is HLS, detected from its MIME type or its .m3u8 path. */
fun isHlsStream(uri: String?, mimeType: String?): Boolean {
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (mime == "application/x-mpegurl" || mime == HLS_MIME_TYPE_VND) return true
    val path =
        uri?.substringBefore('?')?.substringBefore('#')?.trim()?.lowercase().orEmpty()
    return path.endsWith(".m3u8")
}

/** Returns the HLS MIME type when detected, otherwise the supplied non-blank MIME type. */
fun externalStreamMimeType(uri: String?, mimeType: String?): String? =
    if (isHlsStream(uri, mimeType)) EXTERNAL_HLS_MIME_TYPE
    else mimeType?.takeIf { it.isNotBlank() }

/** Stable media id for an external stream; never resolves through the Track catalogue. */
fun externalMediaId(uri: String, mediaId: String? = null): String =
    mediaId?.trim()?.takeIf { it.isNotEmpty() } ?: "radio:$uri"

/** Pure app-level media item for an external stream (no Media3/Android dependency). */
fun externalMediaItem(
    uri: String,
    title: String,
    artist: String?,
    artworkUri: String?,
    mediaId: String? = null,
): MediaItem =
    MediaItem(
        mediaId = externalMediaId(uri, mediaId),
        title = title.trim(),
        artist = artist?.trim().orEmpty(),
        artwork = artworkUri?.trim().orEmpty(),
    )
