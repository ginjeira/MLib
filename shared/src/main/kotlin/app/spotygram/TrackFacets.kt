package app.spotygram

import java.util.Locale

data class TrackFacets(val year: Int, val genre: String)

internal fun albumYearValue(value: String): Int {
    val year = value.trim().toIntOrNull() ?: return 0
    return if (year in 1000..2100) year else 0
}

fun LibraryState.facets(track: Track): TrackFacets {
    val ownYear = track.year.takeIf { it in 1000..2100 } ?: 0
    val year = ownYear.takeIf { it != 0 } ?: albumYearByTrack[track.id] ?: 0
    val genre = track.genre.trim().ifBlank { albumGenreByTrack[track.id].orEmpty() }
    return TrackFacets(year, genre)
}

fun decadeStart(year: Int): Int? = if (year in 1000..2100) year / 10 * 10 else null

fun genreTokens(genre: String): List<String> =
    genre.split(';', '/', ',', '|')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

fun normalizeGenreToken(value: String): String =
    value.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
