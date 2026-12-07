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

internal const val METADATA_STAGE_LOCAL = "local"
internal const val METADATA_STAGE_ONLINE = "online"

/** Local M1 field counts split by source so the combined preview can explain what came from where. */
data class LocalMetadataCounts(
    val tagYear: Int,
    val tagGenre: Int,
    val albumYear: Int,
    val albumGenre: Int,
    val lockedSkipped: Int,
)

/**
 * Result of [SpotygramApp.previewAllMetadata]. [fill] is the merged local-first payload and is
 * the only thing [Library.applyMissingMetadata] needs, so one apply call creates one undoable
 * job. [local] keeps the untouched M1 preview, [online] is `null` when the user chose local-only
 * (or no providers were selected), and [providers] records the explicit online selection.
 */
data class CombinedMetadataPreview(
    val fill: MetadataFillPreview,
    val local: MetadataFillPreview,
    val localCounts: LocalMetadataCounts,
    val online: ExternalPreview?,
    val providers: Set<MetadataProvider>,
)

/** Counts local TAG/ALBUM fills per field. Candidates with a zero/blank field are ignored. */
internal fun localMetadataCounts(preview: MetadataFillPreview): LocalMetadataCounts {
    var tagYear = 0
    var tagGenre = 0
    var albumYear = 0
    var albumGenre = 0
    for (candidate in preview.candidates) {
        if (candidate.year != 0) {
            when (candidate.yearSource) {
                METADATA_SOURCE_TAG -> tagYear++
                METADATA_SOURCE_ALBUM -> albumYear++
            }
        }
        if (candidate.genre.isNotBlank()) {
            when (candidate.genreSource) {
                METADATA_SOURCE_TAG -> tagGenre++
                METADATA_SOURCE_ALBUM -> albumGenre++
            }
        }
    }
    return LocalMetadataCounts(tagYear, tagGenre, albumYear, albumGenre, preview.lockedSkipped)
}

/**
 * Applies the M1 local candidates in memory so the online stage only considers fields that are
 * still empty. Locked fields and existing values are never changed, which is what keeps the
 * final [Library.applyMissingMetadata] call safe.
 */
internal fun tracksWithLocalFills(
    tracks: List<Track>,
    local: MetadataFillPreview,
): List<Track> {
    if (local.candidates.isEmpty()) return tracks
    val byId = local.candidates.associateBy { it.trackId }
    return tracks.map { track ->
        val candidate = byId[track.id] ?: return@map track
        val year = if (track.year == 0 && !track.yearLocked && candidate.year != 0) {
            candidate.year
        } else track.year
        val yearSource =
            if (year != track.year) candidate.yearSource else track.yearSource
        val genre =
            if (track.genre.isBlank() && !track.genreLocked && candidate.genre.isNotBlank()) {
                candidate.genre
            } else track.genre
        val genreSource =
            if (genre != track.genre) candidate.genreSource else track.genreSource
        if (year == track.year && genre == track.genre) track
        else track.copy(year = year, yearSource = yearSource, genre = genre, genreSource = genreSource)
    }
}

/**
 * Merges local candidates with the online preview. Local wins per track/field; an online value
 * is only used when that field is still empty after the local pass. Counts and examples are
 * rebuilt from the merged candidates so the preview and the applied job always agree.
 */
private class MergedCandidate(var year: Int = 0, var yearSource: String = "", var genre: String = "", var genreSource: String = "")

internal fun mergeMetadataPreviews(
    local: MetadataFillPreview,
    online: ExternalPreview?,
): MetadataFillPreview {
    if (online == null) return local
    val merged = linkedMapOf<String, MergedCandidate>()
    fun add(candidate: MetadataCandidate) {
        val current = merged.getOrPut(candidate.trackId) { MergedCandidate() }
        if (current.year == 0 && candidate.year != 0) {
            current.year = candidate.year
            current.yearSource = candidate.yearSource
        }
        if (current.genre.isBlank() && candidate.genre.isNotBlank()) {
            current.genre = candidate.genre
            current.genreSource = candidate.genreSource
        }
    }
    local.candidates.forEach(::add)
    online.fill.candidates.forEach(::add)
    val candidates =
        merged.entries
            .filter { it.value.year != 0 || it.value.genre.isNotBlank() }
            .map { (trackId, value) ->
                MetadataCandidate(
                    trackId = trackId,
                    year = value.year,
                    yearSource = value.yearSource,
                    genre = value.genre,
                    genreSource = value.genreSource,
                )
            }
    return MetadataFillPreview(
        candidates = candidates,
        yearCount = candidates.count { it.year != 0 },
        genreCount = candidates.count { it.genre.isNotBlank() },
        lockedSkipped = local.lockedSkipped,
        examples = candidates.take(5),
    )
}

internal fun combineMetadataPreviews(
    local: MetadataFillPreview,
    online: ExternalPreview?,
    providers: Set<MetadataProvider>,
): CombinedMetadataPreview =
    CombinedMetadataPreview(
        fill = mergeMetadataPreviews(local, online),
        local = local,
        localCounts = localMetadataCounts(local),
        online = online,
        providers = providers,
    )

/** One explicit bulk edit target. [year] and [genre] are the final values for that track. */
data class BulkMetadataUpdate(
    val trackId: String,
    val year: Int,
    val genre: String,
    val protect: Boolean,
)

/** Result of [planBulkMetadata]. [lockedSkipped] counts fields blocked by a lock. */
data class BulkMetadataPlan(
    val updates: List<BulkMetadataUpdate>,
    val lockedSkipped: Int,
    val includeLocked: Boolean,
)

/**
 * Plans a small bulk edit over [tracks]. Passing `null` leaves a field untouched; passing `0`
 * for [year] or a blank [genre] clears it. Locked fields are skipped unless [includeLocked] is
 * explicitly chosen, and tracks that would not change are dropped.
 */
internal fun planBulkMetadata(
    tracks: List<Track>,
    year: Int?,
    genre: String?,
    protect: Boolean,
    includeLocked: Boolean,
): BulkMetadataPlan {
    if (year == null && genre == null) {
        return BulkMetadataPlan(emptyList(), 0, includeLocked)
    }
    val normalizedGenre = genre?.trim()
    val updates = mutableListOf<BulkMetadataUpdate>()
    var lockedSkipped = 0
    for (track in tracks) {
        var nextYear = track.year
        var nextGenre = track.genre
        var changed = false
        if (year != null && year != track.year) {
            if (track.yearLocked && !includeLocked) {
                lockedSkipped++
            } else {
                nextYear = year
                changed = true
            }
        }
        if (normalizedGenre != null && normalizedGenre != track.genre) {
            if (track.genreLocked && !includeLocked) {
                lockedSkipped++
            } else {
                nextGenre = normalizedGenre
                changed = true
            }
        }
        if (!changed) continue
        updates += BulkMetadataUpdate(track.id, nextYear, nextGenre, protect)
    }
    return BulkMetadataPlan(updates, lockedSkipped, includeLocked)
}
