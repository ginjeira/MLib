package app.spotygram

/**
 * Two display lines shared by the phone and Android Auto now-playing surfaces.
 *
 * [primary] is the bold/primary line (artist for music, artist or song for radio),
 * [secondary] the line below it and [album] the album/station line. A null [secondary]
 * means the line should be cleared instead of showing a duplicate value.
 */
data class NowPlayingLines(
    val primary: String,
    val secondary: String?,
    val album: String?,
)

/**
 * Picks the radio display lines in the order artist → song → station → [baseTitle].
 * The song is only promoted to the secondary line when it differs from the primary. When there is
 * neither an artist nor a song, the resolved station (or [baseTitle]) is repeated on the secondary
 * line so hosts that render it still show the station name. The resolved station is the album title
 * only when it differs from the primary line.
 */
fun radioNowPlayingLines(
    artist: String,
    songTitle: String,
    stationName: String,
    baseTitle: String,
): NowPlayingLines {
    val cleanArtist = artist.trim()
    val cleanSong = songTitle.trim()
    val cleanBase = baseTitle.trim()
    val station = stationName.trim().ifBlank { cleanBase }
    val primary =
        cleanArtist.ifBlank { cleanSong }
            .ifBlank { station }
            .ifBlank { cleanBase }
    val secondary =
        when {
            cleanSong.isNotEmpty() && cleanSong != primary -> cleanSong
            cleanArtist.isEmpty() && cleanSong.isEmpty() -> primary.takeIf { it.isNotEmpty() }
            else -> null
        }
    return NowPlayingLines(
        primary = primary,
        secondary = secondary,
        album = station.takeIf { it.isNotEmpty() && it != primary },
    )
}

/**
 * Picks the music display lines: the artist is the primary line and the song the secondary
 * one. Returns null when either is blank so the caller keeps the original metadata unchanged.
 * The album title is preserved when the item has one.
 */
fun musicNowPlayingLines(
    artist: String,
    title: String,
    albumTitle: String?,
): NowPlayingLines? {
    val cleanArtist = artist.trim()
    val cleanTitle = title.trim()
    if (cleanArtist.isEmpty() || cleanTitle.isEmpty()) return null
    return NowPlayingLines(
        primary = cleanArtist,
        secondary = cleanTitle,
        album = albumTitle?.trim()?.takeIf { it.isNotEmpty() },
    )
}
