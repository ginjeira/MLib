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

/** Tracks selected for the active profile, deduplicated by id. The single Explore base list. */
private fun LibraryState.exploreTracks(): List<Track> = tracks.filter { it.inLibrary }.distinctBy { it.id }

/** Explore base tracks (inLibrary), optionally collapsed by duplicates. */
fun LibraryState.browseTracks(hideDuplicates: Boolean): List<Track> {
    val library = exploreTracks()
    return if (hideDuplicates) duplicates.view(library) else library
}

/**
 * Resolve every filter in [path]. Genre tokens are matched independently, a track with
 * several tokens matches any one of them, and the result is deduplicated by track id so a
 * track can only enter the playback queue once.
 */
fun LibraryState.tracksFor(path: FacetPath, hideDuplicates: Boolean): List<Track> {
    val filtered =
        exploreTracks().filter { track -> path.filters.all { filter -> matches(track, filter, hideDuplicates) } }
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

fun LibraryState.genres(path: FacetPath, hideDuplicates: Boolean): List<FacetOption> {
    val groups = LinkedHashMap<String, MutableList<Track>>()
    val spellings = LinkedHashMap<String, MutableMap<String, Int>>()
    for (track in tracksFor(path, hideDuplicates)) {
        val tokens = genreTokens(facets(track).genre)
        val seen = HashSet<String>()
        for (original in tokens) {
            val token = normalizeGenreToken(original)
            if (token.isEmpty() || !seen.add(token)) continue
            groups.getOrPut(token) { mutableListOf() }.add(track)
            val counts = spellings.getOrPut(token) { LinkedHashMap() }
            counts[original] = (counts[original] ?: 0) + 1
        }
        if (seen.isEmpty()) groups.getOrPut("") { mutableListOf() }.add(track)
    }
    return groups
        .map { (token, group) ->
            val label = if (token.isEmpty()) "" else displayGenre(spellings[token].orEmpty(), token)
            FacetOption(
                value = label,
                label = label,
                count = group.size,
                durationMs = group.sumOf { it.duration.toLong() * 1000L },
                kind = FacetOption.Kind.GENRE,
            )
        }
        .sortedWith(
            compareBy<FacetOption> { it.value.isEmpty() }
                .thenBy { it.label.lowercase() }
        )
}

/** Most common original spelling in insertion order, so case variants keep a readable label. */
private fun displayGenre(counts: Map<String, Int>, fallback: String): String =
    counts.maxByOrNull { it.value }?.key ?: fallback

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
    return visibleAlbums
        .mapNotNull { album ->
            val matching = resolved.filter { track -> matchesAlbum(track, album, hideDuplicates) }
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

private fun LibraryState.matchesAlbum(track: Track, album: Album, hideDuplicates: Boolean): Boolean {
    val aliases = if (hideDuplicates) duplicates.aliases(track.id).map { it.id } else emptyList()
    return album.tracks.any { member -> member == track.id || member in aliases }
}

private fun LibraryState.matches(track: Track, filter: FacetFilter, hideDuplicates: Boolean): Boolean {
    val facets = facets(track)
    return when (filter) {
        is FacetFilter.Decade -> {
            val start = decadeStart(facets.year)
            if (filter.start == 0) start == null else start == filter.start
        }
        is FacetFilter.Genre -> {
            val tokens = genreTokens(facets.genre)
            if (filter.token.isBlank()) tokens.isEmpty()
            else {
                val target = normalizeGenreToken(filter.token)
                tokens.any { normalizeGenreToken(it) == target }
            }
        }
        is FacetFilter.Artist ->
            ArtistCatalog.normalize(track.artist) == ArtistCatalog.normalize(filter.normalized)
        is FacetFilter.Album ->
            if (filter.id.isBlank()) visibleAlbums.none { matchesAlbum(track, it, hideDuplicates) }
            else visibleAlbums.firstOrNull { it.id == filter.id }?.let { matchesAlbum(track, it, hideDuplicates) } ?: false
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
