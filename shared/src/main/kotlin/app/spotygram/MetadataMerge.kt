package app.spotygram

data class YearMerge(val year: Int, val source: String, val locked: Boolean)
data class GenreMerge(val genre: String, val source: String, val locked: Boolean)
data class MetadataMergePlan(
    val year: YearMerge? = null,
    val genre: GenreMerge? = null,
    val art: String? = null,
)

/**
 * Read-only plan for filling missing keeper metadata from duplicate recordings. Nothing is
 * overwritten: an existing or locked field is never changed, and the best donor is picked per
 * field independently. Donors are ranked by the documented local-first order: a locked field
 * wins first, then USER, TAG, ALBUM, MusicBrainz, iTunes/Deezer, LEGACY and finally a blank or
 * unknown source. The caller applies the returned [MetadataMergePlan] inside its own transaction.
 */
object MetadataMerge {
    private fun sourceRank(source: String): Int =
        when (source) {
            METADATA_SOURCE_USER -> 6
            METADATA_SOURCE_TAG -> 5
            METADATA_SOURCE_ALBUM -> 4
            METADATA_SOURCE_MUSICBRAINZ -> 3
            METADATA_SOURCE_ITUNES,
            METADATA_SOURCE_DEEZER -> 2
            METADATA_SOURCE_LEGACY -> 1
            else -> 0
        }

    private fun yearRank(track: Track): Int =
        if (track.yearLocked) 7 else sourceRank(track.yearSource)

    private fun genreRank(track: Track): Int =
        if (track.genreLocked) 7 else sourceRank(track.genreSource)

    private val yearOrder =
        compareByDescending<Track> { yearRank(it) }
            .thenByDescending { it.offlineCopyValid }
            .thenByDescending { it.available }
            .thenByDescending { it.size }
            .thenBy { it.id }

    private val genreOrder =
        compareByDescending<Track> { genreRank(it) }
            .thenByDescending { it.offlineCopyValid }
            .thenByDescending { it.available }
            .thenByDescending { it.size }
            .thenBy { it.id }

    private val artOrder =
        compareByDescending<Track> { it.offlineCopyValid }
            .thenByDescending { it.available }
            .thenByDescending { it.size }
            .thenBy { it.id }

    fun plan(keeper: Track, donors: List<Track>): MetadataMergePlan {
        val year =
            if (keeper.year != 0 || keeper.yearLocked) {
                null
            } else {
                donors
                    .filter { it.year != 0 }
                    .sortedWith(yearOrder)
                    .firstOrNull()
                    ?.let { YearMerge(it.year, it.yearSource, it.yearLocked) }
            }
        val genre =
            if (keeper.genre.isNotBlank() || keeper.genreLocked) {
                null
            } else {
                donors
                    .filter { it.genre.isNotBlank() }
                    .sortedWith(genreOrder)
                    .firstOrNull()
                    ?.let { GenreMerge(it.genre, it.genreSource, it.genreLocked) }
            }
        val art =
            if (keeper.art.isNotBlank()) {
                null
            } else {
                donors
                    .filter { it.art.isNotBlank() }
                    .sortedWith(artOrder)
                    .firstOrNull()
                    ?.art
            }
        return MetadataMergePlan(year = year, genre = genre, art = art)
    }
}
