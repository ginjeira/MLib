package app.spotygram

import java.io.File

/**
 * Result of resolving the gain for one playback item.
 *
 * [Ready] means the item has a usable local file and a target was chosen, even when the
 * target is a neutral no-op. [NotReady] means the item or its local file is not available,
 * so an overlap must not start against it yet.
 */
sealed interface PlaybackGainLookup {
    data class Ready(val target: GainTarget, val replayGain: ReplayGainInfo?) : PlaybackGainLookup

    data object NotReady : PlaybackGainLookup
}

/**
 * Resolves the gain target for a track from its cached measurement or ReplayGain tags.
 *
 * The resolver is read-only: it never writes files, changes settings or touches UI state.
 * A measured record is only used while it is READY, was produced by the current
 * [LOUDNESS_ANALYSIS_VERSION] and still matches the file's size and modification time.
 * Every other case falls back to ReplayGain tags, and finally to a resolved neutral target
 * so a known-no-data track does not block crossfade.
 */
class PlaybackGainResolver(private val app: SpotygramApp) {
    private data class CacheKey(
        val trackId: String,
        val path: String,
        val size: Long,
        val mtime: Long,
        val settings: LoudnessSettings,
    )

    private var cacheKey: CacheKey? = null
    private var cacheValue: PlaybackGainLookup? = null

    @Synchronized
    fun load(trackId: String): PlaybackGainLookup {
        val track = app.track(trackId) ?: return PlaybackGainLookup.NotReady
        if (track.path.isEmpty()) return PlaybackGainLookup.NotReady
        val file = File(track.path)
        if (!file.isFile) return PlaybackGainLookup.NotReady

        val settings = app.loudnessSettings()
        return try {
            val size = file.length()
            val mtime = file.lastModified()
            val key = CacheKey(trackId, file.path, size, mtime, settings)
            if (key == cacheKey) cacheValue?.let { return it }

            val lookup = resolve(file, trackId, size, mtime, settings)
            // An unresolved pick can become usable once analysis finishes, so it is not cached.
            val cacheable =
                lookup is PlaybackGainLookup.Ready &&
                    (lookup.target.source != GainSource.NEUTRAL || settings.mode == LoudnessMode.OFF)
            if (cacheable) {
                cacheKey = key
                cacheValue = lookup
            } else {
                invalidate()
            }
            lookup
        } catch (_: Exception) {
            PlaybackGainLookup.Ready(neutralGainTarget(settings), null)
        }
    }

    /** Drops the memoized target so the next [load] re-reads the cache and tags. */
    @Synchronized
    fun invalidate() {
        cacheKey = null
        cacheValue = null
    }

    private fun resolve(
        file: File,
        trackId: String,
        size: Long,
        mtime: Long,
        settings: LoudnessSettings,
    ): PlaybackGainLookup {
        val record = runCatching { app.library.loudnessForTrack(trackId) }.getOrNull()
        val analysis =
            record
                ?.takeIf {
                    it.status == LoudnessStatus.READY &&
                        it.analysisVersion == LOUDNESS_ANALYSIS_VERSION &&
                        it.sourceSize == size &&
                        it.sourceMtime == mtime
                }
                ?.toAnalysis()
        val replayInfo = ReplayGain.read(file)
        val target = resolveGainTarget(analysis, replayInfo, settings)
        val resolved = if (target.resolved) target else neutralGainTarget(settings)
        return PlaybackGainLookup.Ready(resolved, replayInfo)
    }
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
