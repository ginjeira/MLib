package app.spotygram

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
 * are filled fields per provider; [ambiguous] and [noMatch] count candidate tracks
 * left unresolved, while [errors] counts failed lookup units (albums or tracks).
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
 * Builds a safe fill preview from external providers. Only empty, unlocked fields are
 * considered; existing values (including LEGACY) are never overwritten. Albums are
 * looked up once first, then individual tracks fill anything still missing.
 *
 * This class has no database dependency and performs no writes. [MetadataEnrichment.preview]
 * is cancelled cooperatively through [ensureActive].
 */
class MetadataEnrichment(private val remote: MetadataRemote) {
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
                providerCounts[provider] = (providerCounts[provider] ?: 0) + 1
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
                providerCounts[provider] = (providerCounts[provider] ?: 0) + 1
            }
        }

        fun reportProgress() {
            onProgress(done.size, total)
        }

        val trackAlbum = HashMap<String, Album>()
        for (album in albums) {
            for (trackId in album.tracks) {
                if (trackId in candidateIds) trackAlbum.putIfAbsent(trackId, album)
            }
        }

        val groups = LinkedHashMap<String, AlbumGroup>()
        for (album in albums) {
            val ids = album.tracks.filter { it in candidateIds }
            if (ids.isEmpty()) continue
            val key =
                normalizeMetadataText(album.artist) + "|" + normalizeMetadataText(album.title)
            val group = groups.getOrPut(key) { AlbumGroup(album.title, album.artist) }
            group.trackIds += ids
        }

        for (group in groups.values) {
            currentCoroutineContext().ensureActive()
            if (group.title.isBlank()) continue
            val groupTracks =
                group.trackIds.mapNotNull { tracksById[it] }.filter(::stillMissing)
            if (groupTracks.isEmpty()) {
                done += group.trackIds
                reportProgress()
                continue
            }
            var match: RemoteMatch? = null
            var failed = false
            try {
                match = remote.lookupAlbum(group.artist, group.title, providers)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errors++
                failed = true
                markOutcome(groupTracks.map { it.id }, Outcome.ERROR)
            }
            if (match != null && match.confidence >= METADATA_HIGH_CONFIDENCE) {
                groupTracks.forEach { applyMatch(it, match, match.provider.source) }
            } else if (!failed) {
                if (match != null && match.confidence >= METADATA_AMBIGUOUS_CONFIDENCE) {
                    markOutcome(groupTracks.map { it.id }, Outcome.AMBIGUOUS)
                } else {
                    markOutcome(groupTracks.map { it.id }, Outcome.NO_MATCH)
                }
            }
            done += group.trackIds
            reportProgress()
        }

        for (track in candidateTracks) {
            currentCoroutineContext().ensureActive()
            if (!stillMissing(track)) {
                done += track.id
                reportProgress()
                continue
            }
            val albumTitle = trackAlbum[track.id]?.title.orEmpty()
            var match: RemoteMatch? = null
            var failed = false
            try {
                match =
                    remote.lookupTrack(
                        track.artist,
                        track.title,
                        albumTitle,
                        track.duration.toLong() * 1_000L,
                        providers,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errors++
                failed = true
                markOutcome(listOf(track.id), Outcome.ERROR)
            }
            if (match != null && match.confidence >= METADATA_HIGH_CONFIDENCE) {
                applyMatch(track, match, match.provider.source)
            } else if (!failed) {
                if (match != null && match.confidence >= METADATA_AMBIGUOUS_CONFIDENCE) {
                    markOutcome(listOf(track.id), Outcome.AMBIGUOUS)
                } else {
                    markOutcome(listOf(track.id), Outcome.NO_MATCH)
                }
            }
            done += track.id
            reportProgress()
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
