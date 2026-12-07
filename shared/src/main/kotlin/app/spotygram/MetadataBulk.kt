package app.spotygram

/**
 * One proposed fill for a track. A zero [year] / blank [genre] means that field could not
 * be resolved and will not be written. [yearSource]/[genreSource] are `TAG` or `ALBUM`.
 */
data class MetadataCandidate(
    val trackId: String,
    val year: Int,
    val yearSource: String,
    val genre: String,
    val genreSource: String,
)

/**
 * Result of [Library.previewMissingMetadata]. Counts are field counts, not track counts:
 * a track that fills both year and genre contributes one to each. [lockedSkipped] counts
 * empty fields discarded because the field or its track is locked. [examples] is a short
 * sample for a preview dialog; [candidates] always holds every planned fill.
 */
data class MetadataFillPreview(
    val candidates: List<MetadataCandidate>,
    val yearCount: Int,
    val genreCount: Int,
    val lockedSkipped: Int,
    val examples: List<MetadataCandidate> = emptyList(),
)

internal const val METADATA_SOURCE_TAG = "TAG"
internal const val METADATA_SOURCE_ALBUM = "ALBUM"
internal const val METADATA_SOURCE_USER = "USER"
internal const val METADATA_SOURCE_LEGACY = "LEGACY"
internal const val METADATA_SOURCE_ITUNES = "ITUNES"
internal const val METADATA_SOURCE_DEEZER = "DEEZER"
internal const val METADATA_SOURCE_MUSICBRAINZ = "MUSICBRAINZ"

/** Sources that the safe fill batch is allowed to write when a field is still empty. */
internal val METADATA_FILL_SOURCES =
    setOf(
        METADATA_SOURCE_TAG,
        METADATA_SOURCE_ALBUM,
        METADATA_SOURCE_ITUNES,
        METADATA_SOURCE_DEEZER,
        METADATA_SOURCE_MUSICBRAINZ,
    )
