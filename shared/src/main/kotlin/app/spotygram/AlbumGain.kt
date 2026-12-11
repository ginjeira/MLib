package app.spotygram

/**
 * Album gain applies only to a sequential album queue: no shuffle/reverse, not repeat-one,
 * at least two tracks, all sharing the same non-blank album id.
 */
fun isAlbumPlayback(
    albumIds: List<String?>,
    shuffle: Boolean,
    reversed: Boolean,
    repeatMode: Int,
): Boolean {
    if (shuffle || reversed || repeatMode == Player.REPEAT_MODE_ONE) return false
    if (albumIds.size < 2) return false
    val album = albumIds.first()
    if (album.isNullOrBlank()) return false
    return albumIds.all { it == album }
}
