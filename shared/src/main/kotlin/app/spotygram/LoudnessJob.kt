package app.spotygram

import java.io.File

/**
 * Observable state of the explicit library loudness-analysis job.
 *
 * This milestone only measures and caches per-track loudness. It never applies gain and
 * deliberately leaves the final Settings playback mode untouched.
 */
sealed interface LoudnessJobState {
    data object Idle : LoudnessJobState

    data class Running(
        val done: Int,
        val total: Int,
        val currentTitle: String,
    ) : LoudnessJobState

    data class Done(
        val analyzed: Int,
        val failed: Int,
    ) : LoudnessJobState

    data class Failed(val message: String) : LoudnessJobState
}

/**
 * Chooses local files that still need a per-track loudness measurement.
 *
 * A track is eligible when it has a non-empty path and that file currently exists. The same
 * payload is only selected once: the identity is `fk:<fileKey>` when the track is bound to a
 * Telegram file, otherwise the canonical path. A cached record is skipped only when it is
 * [LoudnessStatus.READY], was produced by the current [LOUDNESS_ANALYSIS_VERSION] and still
 * matches the file. A payload-identity record (`fk:`/`sha256:`) only needs the size to match;
 * a path-only record also requires the modification time. Missing, stale, pending and error
 * records are all included again.
 *
 * This helper and the job that uses it only produce per-track records; albums are aggregated
 * afterwards by [SpotygramApp.refreshAlbumLoudness] from the current READY members.
 */
internal fun selectLoudnessCandidates(
    tracks: List<Track>,
    recordFor: (Track) -> LoudnessTrackRecord?,
    fileExists: (File) -> Boolean = { it.isFile },
): List<Track> {
    val seen = HashSet<String>()
    val selected = ArrayList<Track>()
    for (track in tracks) {
        if (track.path.isEmpty()) continue
        val file = File(track.path)
        if (!fileExists(file)) continue
        val identity =
            track.fileKey.takeIf(String::isNotEmpty)?.let { "fk:$it" }
                ?: "path:" +
                runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (!seen.add(identity)) continue
        val record = recordFor(track)
        val ready =
            record != null &&
                record.status == LoudnessStatus.READY &&
                record.analysisVersion == LOUDNESS_ANALYSIS_VERSION &&
                record.sourceSize == file.length() &&
                (record.isPayloadKeyed() || record.sourceMtime == file.lastModified())
        if (ready) continue
        selected += track
    }
    return selected
}

internal fun shortLoudnessError(error: Throwable): String =
    (error.message?.takeIf(String::isNotBlank) ?: error::class.simpleName ?: "analysis failed")
        .take(200)
