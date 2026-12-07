package app.spotygram

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Reads local file metadata for the M2 preview. Returning `null` means the track has no
 * readable local tags; the provider lookup then proceeds normally.
 */
typealias LocalMetadataSource = suspend (Track) -> AudioMetadata?

internal const val METADATA_DEFAULT_CONCURRENCY = 4

/** One external lookup example for a preview dialog. */
data class ExternalExample(
    val trackId: String,
    val title: String,
    val artist: String,
    val year: Int,
    val genre: String,
    val provider: String,
    val confidence: Float,
)

/**
 * Result of [MetadataEnrichment.preview]. [fill] is the safe M1 fill payload and can
 * be passed directly to [Library.applyMissingMetadata]. Counts in [providerCounts]
 * are filled fields per provider; `TAG` counts local file fills that needed no network.
 * [ambiguous] and [noMatch] count candidate tracks left unresolved, while [errors]
 * counts failed lookup units (albums or tracks).
 */
data class ExternalPreview(
    val fill: MetadataFillPreview,
    val providerCounts: Map<String, Int>,
    val ambiguous: Int,
    val noMatch: Int,
    val errors: Int,
    val examples: List<ExternalExample>,
)

/**
 * Builds a safe fill preview from local tags and external providers. Only empty, unlocked
 * fields are considered; existing values (including LEGACY) are never overwritten.
 *
 * Local metadata is applied first (source `TAG`) and resolved fields skip network lookups.
 * Linked albums and local album/artist tags are grouped so each album is looked up once.
 * Album groups and the remaining per-track lookups run in bounded parallel chunks; results
 * are applied sequentially by the calling coroutine, so maps and counters never race.
 * [MetadataEnrichment.preview] is cancelled cooperatively through [ensureActive].
 */
class MetadataEnrichment(
    private val remote: MetadataRemote,
    private val concurrency: Int = METADATA_DEFAULT_CONCURRENCY,
    private val localMetadata: LocalMetadataSource? = null,
) {
    private data class Fill(
        var year: Int = 0,
        var yearSource: String = "",
        var genre: String = "",
        var genreSource: String = "",
        var provider: String = "",
        var confidence: Float = 0f,
    )

    private data class AlbumGroup(
        val title: String,
        val artist: String,
        val trackIds: LinkedHashSet<String> = LinkedHashSet(),
    )

    private data class AlbumWork(val group: AlbumGroup, val tracks: List<Track>)

    private sealed interface LookupOutcome {
        data class Resolved(val match: RemoteMatch?) : LookupOutcome

        data object Failed : LookupOutcome
    }

    private enum class Outcome { AMBIGUOUS, NO_MATCH, ERROR }

    suspend fun preview(
        tracks: List<Track>,
        albums: List<Album>,
        providers: Set<MetadataProvider>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ExternalPreview {
        val candidateTracks =
            tracks.filter { track ->
                (track.year == 0 && !track.yearLocked) ||
                    (track.genre.isBlank() && !track.genreLocked)
            }
        val lockedSkipped =
            tracks.sumOf { track ->
                (if (track.year == 0 && track.yearLocked) 1 else 0) +
                    (if (track.genre.isBlank() && track.genreLocked) 1 else 0)
            }
        if (candidateTracks.isEmpty() || providers.isEmpty()) {
            return ExternalPreview(
                fill = MetadataFillPreview(emptyList(), 0, 0, lockedSkipped),
                providerCounts = emptyMap(),
                ambiguous = 0,
                noMatch = 0,
                errors = 0,
                examples = emptyList(),
            )
        }

        val total = candidateTracks.size
        val candidateIds = candidateTracks.mapTo(HashSet()) { it.id }
        val tracksById = tracks.associateBy { it.id }
        val fills = HashMap<String, Fill>()
        val providerCounts = linkedMapOf<String, Int>()
        var ambiguous = 0
        var noMatch = 0
        var errors = 0
        val done = HashSet<String>()
        val trackOutcomes = HashMap<String, Outcome>()

        fun countFill(source: String) {
            providerCounts[source] = (providerCounts[source] ?: 0) + 1
        }

        fun markOutcome(trackIds: Iterable<String>, outcome: Outcome) {
            for (trackId in trackIds) {
                val current = trackOutcomes[trackId]
                trackOutcomes[trackId] =
                    when {
                        current == Outcome.AMBIGUOUS -> Outcome.AMBIGUOUS
                        outcome == Outcome.AMBIGUOUS -> Outcome.AMBIGUOUS
                        current == Outcome.NO_MATCH -> Outcome.NO_MATCH
                        outcome == Outcome.NO_MATCH -> Outcome.NO_MATCH
                        current == Outcome.ERROR -> Outcome.ERROR
                        else -> outcome
                    }
            }
        }

        fun stillMissing(track: Track): Boolean {
            val fill = fills[track.id]
            val yearMissing =
                track.year == 0 && !track.yearLocked && (fill?.year ?: 0) == 0
            val genreMissing =
                track.genre.isBlank() && !track.genreLocked && fill?.genre.isNullOrBlank()
            return yearMissing || genreMissing
        }

        fun applyMatch(track: Track, match: RemoteMatch, provider: String) {
            if (match.confidence < METADATA_HIGH_CONFIDENCE) return
            val fill = fills.getOrPut(track.id) { Fill() }
            if (track.year == 0 && !track.yearLocked && fill.year == 0 && match.year != 0) {
                fill.year = match.year
                fill.yearSource = provider
                fill.provider = provider
                fill.confidence = match.confidence
                countFill(provider)
            }
            if (track.genre.isBlank() &&
                !track.genreLocked &&
                fill.genre.isBlank() &&
                match.genre.isNotBlank()
            ) {
                fill.genre = match.genre
                fill.genreSource = provider
                fill.provider = provider
                fill.confidence = match.confidence
                countFill(provider)
            }
        }

        fun applyLocalMatch(track: Track, metadata: AudioMetadata) {
            val year = localMetadataYear(metadata.year)
            val genre = metadata.genre.trim().take(128)
            if (year != 0 && track.year == 0 && !track.yearLocked) {
                val fill = fills.getOrPut(track.id) { Fill() }
                if (fill.year == 0) {
                    fill.year = year
                    fill.yearSource = METADATA_SOURCE_TAG
                    fill.provider = METADATA_SOURCE_TAG
                    fill.confidence = 1f
                    countFill(METADATA_SOURCE_TAG)
                }
            }
            if (genre.isNotEmpty() && track.genre.isBlank() && !track.genreLocked) {
                val fill = fills.getOrPut(track.id) { Fill() }
                if (fill.genre.isBlank()) {
                    fill.genre = genre
                    fill.genreSource = METADATA_SOURCE_TAG
                    fill.provider = METADATA_SOURCE_TAG
                    fill.confidence = 1f
                    countFill(METADATA_SOURCE_TAG)
                }
            }
        }

        fun reportProgress() {
            onProgress(done.size, total)
        }

        fun applyAlbumOutcome(work: AlbumWork, outcome: LookupOutcome) {
            val ids = work.tracks.map { it.id }
            when (outcome) {
                LookupOutcome.Failed -> {
                    if (ids.isNotEmpty()) {
                        errors++
                        markOutcome(ids, Outcome.ERROR)
                    }
                }
                is LookupOutcome.Resolved -> {
                    val match = outcome.match
                    if (ids.isNotEmpty()) {
                        if (match != null && match.confidence >= METADATA_HIGH_CONFIDENCE) {
                            work.tracks.forEach { applyMatch(it, match, match.provider.source) }
                        } else if (
                            match != null && match.confidence >= METADATA_AMBIGUOUS_CONFIDENCE
                        ) {
                            markOutcome(ids, Outcome.AMBIGUOUS)
                        } else {
                            markOutcome(ids, Outcome.NO_MATCH)
                        }
                    }
                }
            }
            done += work.group.trackIds
            reportProgress()
        }

        fun applyTrackOutcome(track: Track, outcome: LookupOutcome) {
            when (outcome) {
                LookupOutcome.Failed -> {
                    errors++
                    markOutcome(listOf(track.id), Outcome.ERROR)
                }
                is LookupOutcome.Resolved -> {
                    val match = outcome.match
                    if (match != null && match.confidence >= METADATA_HIGH_CONFIDENCE) {
                        applyMatch(track, match, match.provider.source)
                    } else if (
                        match != null && match.confidence >= METADATA_AMBIGUOUS_CONFIDENCE
                    ) {
                        markOutcome(listOf(track.id), Outcome.AMBIGUOUS)
                    } else {
                        markOutcome(listOf(track.id), Outcome.NO_MATCH)
                    }
                }
            }
            done += track.id
            reportProgress()
        }

        val trackAlbum = HashMap<String, Album>()
        for (album in albums) {
            for (trackId in album.tracks) {
                if (trackId in candidateIds) trackAlbum.putIfAbsent(trackId, album)
            }
        }

        val localAlbums = LinkedHashMap<String, Pair<String, String>>()
        if (localMetadata != null) {
            for (track in candidateTracks) {
                currentCoroutineContext().ensureActive()
                if (track.path.isBlank()) continue
                val metadata =
                    try {
                        localMetadata(track)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    } ?: continue
                applyLocalMatch(track, metadata)
                val album = metadata.album.trim()
                val artist = metadata.artist.trim().ifBlank { track.artist.trim() }
                if (album.isNotEmpty() && track.id !in trackAlbum) {
                    localAlbums[track.id] = album to artist
                }
                if (!stillMissing(track)) done += track.id
            }
            if (done.isNotEmpty()) reportProgress()
        }

        val groups = LinkedHashMap<String, AlbumGroup>()
        fun addToGroup(title: String, artist: String, trackId: String) {
            val groupTitle = title.trim()
            if (groupTitle.isEmpty()) return
            val groupArtist = artist.trim()
            val key = normalizeMetadataText(groupArtist) + "|" + normalizeMetadataText(groupTitle)
            groups.getOrPut(key) { AlbumGroup(groupTitle, groupArtist) }.trackIds += trackId
        }
        for (track in candidateTracks) {
            val linked = trackAlbum[track.id]
            if (linked != null) {
                addToGroup(linked.title, linked.artist, track.id)
            } else {
                localAlbums[track.id]?.let { (title, artist) ->
                    addToGroup(title, artist, track.id)
                }
            }
        }

        val albumTitleByTrack = HashMap<String, String>()
        for (track in candidateTracks) {
            val title = trackAlbum[track.id]?.title ?: localAlbums[track.id]?.first
            if (!title.isNullOrBlank()) albumTitleByTrack[track.id] = title
        }

        val chunkSize = concurrency.coerceAtLeast(1)
        for (chunk in groups.values.toList().chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            val work =
                chunk.map { group ->
                    val groupTracks =
                        group.trackIds.mapNotNull { tracksById[it] }.filter(::stillMissing)
                    AlbumWork(group, groupTracks)
                }
            val outcomes =
                coroutineScope {
                    work.map { item ->
                            async {
                                currentCoroutineContext().ensureActive()
                                if (item.tracks.isEmpty() || item.group.title.isBlank()) {
                                    LookupOutcome.Resolved(null)
                                } else {
                                    try {
                                        LookupOutcome.Resolved(
                                            remote.lookupAlbum(
                                                item.group.artist,
                                                item.group.title,
                                                providers,
                                            )
                                        )
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        LookupOutcome.Failed
                                    }
                                }
                            }
                        }
                        .awaitAll()
                }
            for ((item, outcome) in work.zip(outcomes)) {
                applyAlbumOutcome(item, outcome)
            }
        }

        val remaining = candidateTracks.filter(::stillMissing)
        for (chunk in remaining.chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            val outcomes =
                coroutineScope {
                    chunk.map { track ->
                            async {
                                currentCoroutineContext().ensureActive()
                                try {
                                    LookupOutcome.Resolved(
                                        remote.lookupTrack(
                                            track.artist,
                                            track.title,
                                            albumTitleByTrack[track.id].orEmpty(),
                                            track.duration.toLong() * 1_000L,
                                            providers,
                                        )
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    LookupOutcome.Failed
                                }
                            }
                        }
                        .awaitAll()
                }
            for ((track, outcome) in chunk.zip(outcomes)) {
                applyTrackOutcome(track, outcome)
            }
        }

        for (track in candidateTracks) {
            if (!stillMissing(track)) continue
            when (trackOutcomes[track.id]) {
                Outcome.AMBIGUOUS -> ambiguous++
                Outcome.NO_MATCH -> noMatch++
                Outcome.ERROR -> Unit
                null -> noMatch++
            }
        }

        val candidates =
            candidateTracks.mapNotNull { track ->
                val fill = fills[track.id] ?: return@mapNotNull null
                if (fill.year == 0 && fill.genre.isBlank()) return@mapNotNull null
                MetadataCandidate(
                    trackId = track.id,
                    year = fill.year,
                    yearSource = fill.yearSource,
                    genre = fill.genre,
                    genreSource = fill.genreSource,
                )
            }
        val yearCount = candidates.count { it.year != 0 }
        val genreCount = candidates.count { it.genre.isNotBlank() }
        val examples =
            candidates.take(5).mapNotNull { candidate ->
                val track = tracksById[candidate.trackId] ?: return@mapNotNull null
                val fill = fills[candidate.trackId] ?: return@mapNotNull null
                ExternalExample(
                    trackId = candidate.trackId,
                    title = track.title,
                    artist = track.artist,
                    year = candidate.year,
                    genre = candidate.genre,
                    provider = fill.provider,
                    confidence = fill.confidence,
                )
            }
        return ExternalPreview(
            fill =
                MetadataFillPreview(
                    candidates = candidates,
                    yearCount = yearCount,
                    genreCount = genreCount,
                    lockedSkipped = lockedSkipped,
                    examples = candidates.take(5),
                ),
            providerCounts = providerCounts,
            ambiguous = ambiguous,
            noMatch = noMatch,
            errors = errors,
            examples = examples,
        )
    }
}
