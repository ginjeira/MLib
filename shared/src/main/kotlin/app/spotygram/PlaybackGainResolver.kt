package app.spotygram

import java.io.File

/**
 * Result of resolving the gain for one playback item.
 *
 * [Ready(pending = true)] still carries a real, resolved fallback target, so playback and
 * crossfade can proceed; a later analysis may upgrade it to a measured/tag target.
 * [NotReady] means the track has no usable bytes or metadata identity at all, so an overlap
 * must not start against it yet.
 */
sealed interface PlaybackGainLookup {
    data class Ready(
        val target: GainTarget,
        val replayGain: ReplayGainInfo?,
        val pending: Boolean = false,
    ) : PlaybackGainLookup

    data object NotReady : PlaybackGainLookup
}

/**
 * Resolves the gain target for a track from its cached measurement or ReplayGain tags.
 *
 * The resolver is read-only: it never writes files, changes settings or touches UI state.
 * A measured record is only used while it is READY, was produced by the current
 * [LOUDNESS_ANALYSIS_VERSION] and still matches the source. When a local file is present the
 * record must match its size and modification time; for a stream (no usable file) the record
 * is accepted when the catalog size is unknown or matches the recorded source size.
 *
 * Measured mode is always per-track and independent, even when [load] is called with
 * `albumMode = true`: album ReplayGain tags and measured album records are ignored, and a
 * current READY per-track measurement is preferred, then per-track ReplayGain tags, then a
 * pending fallback. Only legacy [LoudnessMode.REPLAYGAIN] may select album tags in album
 * queues.
 *
 * The record is looked up by the track link first and then by `fk:<fileKey>`, so a stream
 * without [Track.path] still resolves. Every known track always yields a [PlaybackGainLookup.Ready]
 * result: [fallbackGainTarget] provides a real non-boosting level when no measured or tag data
 * exists. Only a track with no usable identity at all yields [PlaybackGainLookup.NotReady].
 *
 * A current `UNSUPPORTED` record is terminal for the same freshness rules as `READY`
 * (payload key, size, mtime and analysis version): it resolves the fallback with
 * `pending = false` instead of asking for another measurement. A current `ERROR` record is a
 * retryable measurement failure, so the fallback stays `pending = true` and can upgrade when
 * a retry succeeds. Both become eligible again when the payload identity/size/mtime or
 * [LOUDNESS_ANALYSIS_VERSION] changes.
 */
class PlaybackGainResolver(private val app: SpotygramApp) {
    private data class CacheKey(
        val trackId: String,
        val path: String,
        val fileKey: String,
        val hasFile: Boolean,
        val size: Long,
        val mtime: Long,
        val albumMode: Boolean,
        val albumId: String?,
        val albumAnalyzedAt: Long,
        val albumFingerprint: String,
        val settings: LoudnessSettings,
    )

    private var cacheKey: CacheKey? = null
    private var cacheValue: PlaybackGainLookup? = null

    @Synchronized
    fun load(trackId: String, albumMode: Boolean = false): PlaybackGainLookup {
        val track = app.track(trackId) ?: return PlaybackGainLookup.NotReady
        val file = sourceFile(track)
        val size = file?.length() ?: track.size.toLong().takeIf { it > 0 } ?: 0L
        val mtime = file?.lastModified() ?: 0L

        val baseSettings = app.loudnessSettings()
        // Measured normalization is per-track independent even in album queues.
        val effectiveAlbumMode =
            albumMode && baseSettings.mode != LoudnessMode.MEASURED
        val settings = baseSettings.copy(albumMode = effectiveAlbumMode)
        val albumId =
            if (effectiveAlbumMode) app.library.state.value.albumIdByTrack[trackId] else null
        val albumRecord =
            if (effectiveAlbumMode) {
                albumId?.let { runCatching { app.library.loudnessAlbum(it) }.getOrNull() }
            } else {
                null
            }
        return try {
            val key =
                CacheKey(
                    trackId,
                    track.path,
                    track.fileKey,
                    file != null,
                    size,
                    mtime,
                    albumMode,
                    albumId,
                    albumRecord?.analyzedAt ?: 0L,
                    albumRecord?.memberFingerprint ?: "",
                    settings,
                )
            if (key == cacheKey) cacheValue?.let { return it }

            val lookup = resolve(track, file, size, mtime, settings)
            // A pending fallback can become usable once analysis finishes, so it is not cached.
            val cacheable =
                lookup is PlaybackGainLookup.Ready &&
                    !lookup.pending &&
                    (lookup.target.source != GainSource.NEUTRAL || settings.mode == LoudnessMode.OFF)
            if (cacheable) {
                cacheKey = key
                cacheValue = lookup
            } else {
                invalidate()
            }
            lookup
        } catch (_: Exception) {
            val known = track.available || file != null || track.fileKey.isNotEmpty()
            if (!known) return PlaybackGainLookup.NotReady
            // A persistent failure must not re-request analysis forever.
            PlaybackGainLookup.Ready(fallbackGainTarget(settings), null, pending = false)
        }
    }

    /** Drops the memoized target so the next [load] re-reads the cache and tags. */
    @Synchronized
    fun invalidate() {
        cacheKey = null
        cacheValue = null
    }

    private fun sourceFile(track: Track): File? {
        val files =
            try {
                app.telegram.files
            } catch (_: Throwable) {
                emptyMap<Int, FileState>()
            }
        return loudnessSourceFile(track, files)
            ?: track.path
                .takeIf { it.isNotEmpty() }
                ?.let(::File)
                ?.takeIf { it.isFile && it.length() > 0L }
    }

    private fun resolve(
        track: Track,
        file: File?,
        size: Long,
        mtime: Long,
        settings: LoudnessSettings,
    ): PlaybackGainLookup {
        val replayInfo = file?.let { ReplayGain.read(it) }
        if (settings.mode != LoudnessMode.MEASURED && settings.albumMode) {
            // Legacy REPLAYGAIN album tags win over track tags in sequential album queues.
            if (replayInfo?.albumGainDb != null) {
                return PlaybackGainLookup.Ready(
                    replayGainTarget(replayInfo, settings),
                    replayInfo,
                    pending = false,
                )
            }
        }

        val candidates =
            listOfNotNull(
                runCatching { app.library.loudnessForTrack(track.id) }.getOrNull(),
                runCatching { app.library.loudnessForFileKey(track.fileKey) }.getOrNull(),
            )
        val analysis =
            candidates
                .firstOrNull { it.status == LoudnessStatus.READY && it.isCurrentFor(file, track) }
                ?.toAnalysis()
        val terminalCurrent =
            candidates.any {
                it.status == LoudnessStatus.UNSUPPORTED &&
                    it.isCurrentFor(file, track)
            }
        val target = resolveGainTarget(analysis, replayInfo, settings)
        if (target.resolved) {
            return PlaybackGainLookup.Ready(target, replayInfo, pending = false)
        }

        val known = track.available || file != null || track.fileKey.isNotEmpty()
        if (!known) return PlaybackGainLookup.NotReady
        // A valid READY record is final even when it cannot produce a gain (silent/short
        // input maps to a non-finite LUFS). The same holds for a current terminal
        // UNSUPPORTED record. A current ERROR record is retryable (bounded by the app's
        // retry gate), and a missing/stale record is worth analyzing.
        val pending =
            settings.mode == LoudnessMode.MEASURED &&
                target.gainDb == null &&
                analysis == null &&
                !terminalCurrent
        return PlaybackGainLookup.Ready(fallbackGainTarget(settings), replayInfo, pending)
    }
}

private fun LoudnessTrackRecord.isCurrentFor(file: File?, track: Track): Boolean =
    analysisVersion == LOUDNESS_ANALYSIS_VERSION &&
        if (file != null) {
            sourceSize == file.length() &&
                (isPayloadKeyed() || sourceMtime == file.lastModified())
        } else {
            track.size <= 0 || sourceSize == track.size.toLong()
        }

private fun LoudnessTrackRecord.toAnalysis(): LoudnessAnalysis =
    LoudnessAnalysis(
        lufs = lufs ?: Double.NEGATIVE_INFINITY,
        truePeakDbtp = truePeakDbtp ?: Double.NEGATIVE_INFINITY,
        samplePeakDbfs = samplePeakDbfs ?: Double.NEGATIVE_INFINITY,
        blockCount = 0,
        sampleRate = 0,
        channels = 0,
        analysisVersion = analysisVersion,
    )
