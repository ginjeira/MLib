package app.spotygram

/** One accumulated facet in a browse path. Facets are filters, never persisted collections. */
sealed interface FacetFilter {
    data class Decade(val start: Int) : FacetFilter

    data class Genre(val token: String) : FacetFilter

    data class Artist(val normalized: String) : FacetFilter

    data class Album(val id: String) : FacetFilter
}

data class FacetPath(val filters: List<FacetFilter> = emptyList())

/**
 * An option at one browse level. [value] is the raw facet key; an empty value marks the
 * unknown bucket (year 0, blank genre or blank artist) and the UI supplies its label.
 */
data class FacetOption(
    val value: String,
    val label: String,
    val count: Int,
    val durationMs: Long,
    val kind: Kind,
) {
    enum class Kind {
        DECADE,
        GENRE,
        ARTIST,
        ALBUM,
    }
}

/** Playable tracks in the library, optionally collapsed by the duplicate detector. */
fun LibraryState.browseTracks(hideDuplicates: Boolean): List<Track> {
    val playable = tracks.filter { it.local || it.available }
    return if (hideDuplicates) duplicates.view(playable) else playable
}

/**
 * Resolve every filter in [path]. Genre tokens are matched independently, a track with
 * several tokens matches any one of them, and the result is deduplicated by track id so a
 * track can only enter the playback queue once.
 */
fun LibraryState.tracksFor(path: FacetPath, hideDuplicates: Boolean): List<Track> {
    val filtered =
        tracks
            .asSequence()
            .filter { it.local || it.available }
            .filter { track -> path.filters.all { filter -> matches(track, filter) } }
            .distinctBy { it.id }
            .toList()
    return if (hideDuplicates) duplicates.view(filtered) else filtered
}

/** Tracks that still have neither a year nor a genre after the album fallback. */
fun LibraryState.needsMetadata(hideDuplicates: Boolean): List<Track> =
    browseTracks(hideDuplicates)
        .filter { track ->
            val facets = facets(track)
            facets.year == 0 && facets.genre.isBlank()
        }
        .sortedBy { it.title.lowercase() }

fun LibraryState.decades(hideDuplicates: Boolean): List<FacetOption> =
    groupedOptions(browseTracks(hideDuplicates), FacetOption.Kind.DECADE) { track ->
        listOf(decadeStart(facets(track).year)?.toString().orEmpty())
    }.sortedWith(
        compareBy<FacetOption> { it.value.isEmpty() }
            .thenByDescending { it.value.toIntOrNull() ?: 0 }
    )

fun LibraryState.genres(path: FacetPath, hideDuplicates: Boolean): List<FacetOption> =
    groupedOptions(tracksFor(path, hideDuplicates), FacetOption.Kind.GENRE) { track ->
        genreTokens(facets(track).genre).ifEmpty { listOf("") }
    }.sortedWith(
        compareBy<FacetOption> { it.value.isEmpty() }
            .thenBy { it.label.lowercase() }
    )

fun LibraryState.artists(path: FacetPath, hideDuplicates: Boolean): List<FacetOption> {
    val groups = LinkedHashMap<String, MutableList<Track>>()
    for (track in tracksFor(path, hideDuplicates)) {
        groups.getOrPut(ArtistCatalog.normalize(track.artist)) { mutableListOf() }.add(track)
    }
    return groups
        .map { (value, group) ->
            FacetOption(
                value = value,
                label = displayArtist(group),
                count = group.size,
                durationMs = group.sumOf { it.duration.toLong() * 1000L },
                kind = FacetOption.Kind.ARTIST,
            )
        }
        .sortedWith(
            compareBy<FacetOption> { it.value.isEmpty() }
                .thenBy { it.label.lowercase() }
        )
}

/** Most common spelling, matching ArtistCatalog's display choice without exposing its internals. */
private fun displayArtist(tracks: List<Track>): String {
    val names = tracks.map { it.artist.trim() }.filter { it.isNotEmpty() }
    if (names.isEmpty()) return ""
    return names
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .first()
        .key
}

fun LibraryState.albums(path: FacetPath, hideDuplicates: Boolean): List<FacetOption> {
    val resolved = tracksFor(path, hideDuplicates)
    if (resolved.isEmpty()) return emptyList()
    val aliases = resolved.associate { track -> track.id to duplicates.aliases(track.id).mapTo(HashSet()) { it.id } }
    return albums
        .mapNotNull { album ->
            val matching =
                resolved.filter { track ->
                    val ids = aliases[track.id].orEmpty()
                    album.tracks.any { it == track.id || it in ids }
                }
            if (matching.isEmpty()) null
            else
                FacetOption(
                    value = album.id,
                    label = album.title,
                    count = matching.size,
                    durationMs = matching.sumOf { it.duration.toLong() * 1000L },
                    kind = FacetOption.Kind.ALBUM,
                )
        }
        .sortedBy { it.label.lowercase() }
}

private fun LibraryState.matches(track: Track, filter: FacetFilter): Boolean {
    val facets = facets(track)
    return when (filter) {
        is FacetFilter.Decade -> {
            val start = decadeStart(facets.year)
            if (filter.start == 0) start == null else start == filter.start
        }
        is FacetFilter.Genre ->
            if (filter.token.isBlank()) facets.genre.isBlank()
            else genreTokens(facets.genre).any { it.equals(filter.token, ignoreCase = true) }
        is FacetFilter.Artist ->
            ArtistCatalog.normalize(track.artist) == ArtistCatalog.normalize(filter.normalized)
        is FacetFilter.Album ->
            if (filter.id.isBlank()) albums.none { track.id in it.tracks }
            else albums.any { it.id == filter.id && track.id in it.tracks }
    }
}

/**
 * Groups [tracks] by the keys returned from [keys]. Each track is counted once per key, so
 * multi-genre tracks appear under every genre without duplicating the track itself.
 */
private inline fun groupedOptions(
    tracks: List<Track>,
    kind: FacetOption.Kind,
    keys: (Track) -> List<String>,
): List<FacetOption> {
    val groups = LinkedHashMap<String, MutableList<Track>>()
    for (track in tracks) {
        for (key in keys(track).distinct()) {
            groups.getOrPut(key) { mutableListOf() }.add(track)
        }
    }
    return groups.map { (value, group) ->
        FacetOption(
            value = value,
            label = value,
            count = group.size,
            durationMs = group.sumOf { it.duration.toLong() * 1000L },
            kind = kind,
        )
    }
}
