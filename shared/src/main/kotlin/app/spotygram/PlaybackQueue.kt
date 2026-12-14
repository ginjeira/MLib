package app.spotygram

import java.security.SecureRandom
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONArray

private val playbackRandom = SecureRandom()

private const val CROSSFADE_GAIN_WAIT_MS = 750L
private const val CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS = CROSSFADE_STEP_MS
private const val CROSSFADE_MAX_RESCHEDULES = 4

fun randomTrack(tracks: List<Track>): Track? {
    val playable = tracks.filter { it.local || it.available }
    return playable.takeIf { it.isNotEmpty() }?.let { it[playbackRandom.nextInt(it.size)] }
}

fun Track.mediaItem(): MediaItem = MediaItem(id, title, subtitle, art)

enum class PlaybackOrder {
    ORDERED,
    REVERSED,
    SHUFFLE,
    RANDOM;

    val shuffled
        get() = this == SHUFFLE || this == RANDOM
}

data class PlaybackMode(
    val order: PlaybackOrder = PlaybackOrder.ORDERED,
    val repeat: Int = Player.REPEAT_MODE_OFF,
) {
    val shuffle
        get() = order.shuffled

    val random
        get() = order == PlaybackOrder.RANDOM
}

/**
 * Android Auto recommendation starts are explicit normal-order playlist starts. They also
 * force repeat off so REPEAT_MODE_ONE cannot loop the first recommended track.
 */
fun recommendationStartMode(): PlaybackMode =
    PlaybackMode(order = PlaybackOrder.ORDERED, repeat = Player.REPEAT_MODE_OFF)

data class QueueSnapshot(
    val ids: List<String>,
    val order: List<Int>,
    val current: Int,
    val next: Int = -1,
)

/** Shared queue rules; each engine receives only previous, current and next. */
class PlaybackQueue(private val app: SpotygramApp, private val exo: Player) {
    private val gainResolver = PlaybackGainResolver(app)
    /** Android applies the resolved gain directly; desktop mpv keeps its tag-driven path. */
    private val measuredGainPlayback = !app.platform.isDesktop
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ids: List<String> = emptyList()
    private var path: List<Int> = emptyList()
    private var poolIndices: List<Int> = emptyList()
    private var cursor = 0
    private var anchor = 0
    private var editing = false
    private var restoring = true
    private var generation = 0L
    private var version = UUID.randomUUID().toString()
    private var positionSaving: Job? = null
    private var restoringJob: Job? = null
    private var equalizerJob: Job? = null
    private var normalizationJob: Job? = null
    private var replayGainJob: Job? = null
    private var nextReplayGainJob: Job? = null
    private var nextGain = NextGainTarget.NONE
    private var crossfadeJob: Job? = null
    private var pendingCrossfadeHandoff = false
    private var crossfadeSchedule: Job? = null
    private var crossfadeStartKey: String? = null
    private var crossfadeSkipLogKey: String? = null
    private var pendingResumeSeekId: String? = null
    private var pendingResumeSeekPosition = 0L
    private var crossfadeSeconds = 0
    private var gainSettingsVersion = 0L
    /**
     * A gain refresh was requested while a composite owned the engines. It is applied after
     * the handoff (or the next normal transition) so the incoming level is never reset mid-fade.
     */
    private var deferredGainRefresh = false
    private var cleanupPosition: Long? = null
    private var pendingStart: Job? = null
    private val progress = mutableMapOf<String, PlaybackProgress>()
    private val progressUpdates = mutableMapOf<String, PlaybackProgress?>()
    private var observedDuration = 0L
    private lateinit var writer: Job
    /**
     * A one-queue override that changes order/repeat without touching the saved playback
     * preference. Android Auto recommendation starts use it so an ORDERED start does not
     * clobber the user's persisted shuffle mode.
     */
    private var transientMode: PlaybackMode? = null
    private val savedMode: PlaybackMode
        get() = app.playbackMode.value
    private val mode: PlaybackMode
        get() = transientMode ?: savedMode

    private val current
        get() = path.getOrNull(cursor) ?: -1

    private data class Saved(
        val version: String,
        val ids: List<String>,
        val path: List<Int>,
        val cursor: Int,
        val position: Long,
        val mode: PlaybackMode,
        val progress: Map<String, PlaybackProgress?> = emptyMap(),
    )

    private val saves = Channel<Saved>(Channel.CONFLATED)
    private val handler = MainTasks(scope)
    private val sleepUntilState = MutableStateFlow(0L)
    val sleepUntil: StateFlow<Long> = sleepUntilState.asStateFlow()
    private var sleepTimer: Runnable? = null
    // Dragging changes audio immediately, but only the settled speed writes a small preference.
    private val persistSpeed = Runnable {
        val speed = exo.playbackParameters.speed
        if (app.getSharedPreferences("playback_position").getFloat("speed", 1f) == speed)
            return@Runnable
        app.getSharedPreferences("playback_position").edit().putFloat("speed", speed).apply()
    }
    private val slide = Runnable {
        window(preserve = true)
        changed(false)
    }

    init {
        exo.setPlaybackSpeed(
            app.getSharedPreferences("playback_position")
                .getFloat("speed", 1f)
                .coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
        )
        app.player = exo
        app.playback = this
        equalizerJob =
            scope.launch {
                combine(
                        app.carSession,
                        app.equalizerPreset,
                        app.customEqualizer,
                        app.carEqualizerPreset,
                        app.carCustomEqualizer,
                    ) { car, dKey, dCustom, cKey, cCustom ->
                        activeEqualizerCurve(
                            car,
                            equalizerPreset(dKey),
                            dCustom,
                            equalizerPreset(cKey),
                            cCustom,
                        )
                    }
                    .distinctUntilChanged()
                    .collect { exo.setEqualizerCurve(it) }
            }
        if (measuredGainPlayback) {
            exo.setGainEnabled(app.loudnessSettings().mode != LoudnessMode.OFF)
            exo.setNormalizationLimiter(
                if (app.loudnessSettings().mode != LoudnessMode.OFF)
                    limiterConfig(app.loudnessSettings().ceilingDbtp)
                else null
            )
            normalizationJob =
                scope.launch {
                    combine(
                        app.loudnessMode,
                        app.loudnessTargetLufs,
                        app.loudnessCeilingDbtp,
                        app.normalizePreampDb,
                    ) { mode, target, ceiling, preamp ->
                            LoudnessSettings(
                                mode = mode,
                                targetLufs = target,
                                preampDb = preamp,
                                albumMode = false,
                                ceilingDbtp = ceiling,
                            )
                        }
                        .collect { settings ->
                            exo.setNormalizationLimiter(
                                if (settings.mode != LoudnessMode.OFF)
                                    limiterConfig(settings.ceilingDbtp)
                                else null
                            )
                            gainSettingsVersion++
                            gainResolver.invalidate()
                            replayGainJob?.cancel()
                            replayGainJob = null
                            nextReplayGainJob?.cancel()
                            nextReplayGainJob = null
                            // While a composite owns the engines, never clear or re-apply the
                            // incoming gain; defer the whole refresh until the handoff.
                            if (crossfadeActive()) {
                                deferredGainRefresh = true
                                return@collect
                            }
                            // A settings change invalidates the preloaded target before the
                            // active track is refreshed asynchronously.
                            nextGain = NextGainTarget.NONE
                            exo.setNextTrackGain(null)
                            exo.setGainEnabled(settings.mode != LoudnessMode.OFF)
                            reapplyCurrentGain()
                        }
                }
        } else {
            // Desktop mpv reads ReplayGain tags itself; keep the legacy toggle/preamp path.
            exo.setNormalization(app.normalizeVolume.value, app.normalizePreampDb.value)
            normalizationJob =
                scope.launch {
                    combine(app.normalizeVolume, app.normalizePreampDb) { enabled, preamp ->
                            enabled to preamp
                        }
                        .collect { (enabled, preamp) -> exo.setNormalization(enabled, preamp) }
                }
        }
        crossfadeSeconds = allowedCrossfadeSeconds(app.crossfadeSeconds.value)
        crossfadeJob =
            scope.launch {
                app.crossfadeSeconds.collect { seconds ->
                    crossfadeSeconds = allowedCrossfadeSeconds(seconds)
                    cancelCrossfadeTransition()
                }
            }
        // One IO writer serializes immutable snapshots. Position ticks never rewrite the ID list.
        writer =
            scope.launch(Dispatchers.IO) {
                var written = ""
                val queuePrefs = app.getSharedPreferences("playback_queue")
                val positionPrefs = app.getSharedPreferences("playback_position")
                for (s in saves) {
                    if (s.progress.isNotEmpty()) {
                        app.library.savePlaybackProgress(s.progress)
                        withContext(Dispatchers.Main.immediate) {
                            for ((id, value) in s.progress) {
                                if (progressUpdates.containsKey(id) && progressUpdates[id] == value)
                                    progressUpdates.remove(id)
                            }
                        }
                    }
                    if (written != s.version) {
                        queuePrefs
                            .edit()
                            .putString("version", s.version)
                            .putString("ids", JSONArray(s.ids).toString())
                            .putString("path", JSONArray(s.path).toString())
                            .putInt("cursor", s.cursor)
                            .putLong("position", s.position)
                            .putBoolean("shuffle", s.mode.shuffle)
                            .putString("order", s.mode.order.name)
                            .putInt("repeat", s.mode.repeat)
                            .commit()
                        written = s.version
                    }
                    positionPrefs
                        .edit()
                        .putString("version", s.version)
                        .putInt("cursor", s.cursor)
                        .putLong("position", s.position)
                        .putBoolean("shuffle", s.mode.shuffle)
                        .putString("order", s.mode.order.name)
                        .putString(
                            "random_path",
                            if (s.mode.random) JSONArray(s.path).toString() else null,
                        )
                        .putInt("repeat", s.mode.repeat)
                        .commit()
                }
            }
        exo.addListener(
            object : Player.Listener {
                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                    handler.removeCallbacks(persistSpeed)
                    handler.postDelayed(persistSpeed, 300)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (exo.isExternalMode()) {
                        positionSaving?.cancel()
                        positionSaving = null
                        return
                    }
                    positionSaving?.cancel()
                    positionSaving =
                        if (isPlaying) startPositionSavingJob()
                        else null
                    // Buffering also reports false; only a real pause clears user intent.
                    if (!isPlaying && !exo.playWhenReady) cancelCrossfadeTransition()
                    else if (isPlaying) scheduleCrossfade(exo.duration)
                    save()
                }

                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    if (exo.isExternalMode()) return
                    val crossfadeHandoff = pendingCrossfadeHandoff
                    pendingCrossfadeHandoff = false
                    applyReplayGain(item?.mediaId, crossfadeHandoff, reason)
                    observedDuration = 0
                    crossfadeStartKey = null
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                        crossfadeSchedule?.cancel()
                        crossfadeSchedule = null
                        pendingResumeSeekId = null
                    }
                    if (editing || restoring || ids.isEmpty()) return
                    if (
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
                    ) {
                        cursor =
                            (cursor + exo.currentMediaItemIndex - anchor).coerceIn(path.indices)
                        // MediaSession must finish observing this transition before timeline edits.
                        anchor = exo.currentMediaItemIndex
                        // A true-crossfade handoff already starts the next track at its natural
                        // position; seeking to a resume bookmark would click and undo the ramp.
                        val resume =
                            if (crossfadeHandoff) 0
                            else item?.mediaId?.let(::resumePosition) ?: 0
                        if (resume > 0) {
                            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                                pendingResumeSeekId = item?.mediaId
                                pendingResumeSeekPosition = resume
                            }
                            exo.seekTo(resume)
                        }
                        handler.removeCallbacks(slide)
                        handler.post(slide)
                    }
                    if (crossfadeHandoff) {
                        // The composite already ramped the incoming engine to full volume.
                        crossfadeSchedule?.cancel()
                        crossfadeSchedule = null
                    } else if (
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ||
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                    )
                        cancelCrossfadeTransition()
                    // PLAYLIST_CHANGED is queue maintenance (window/preserve) and must not
                    // interrupt an automatic transition; explicit edits cancel it before editing.
                }

                override fun onCrossfadeHandoff(item: MediaItem?) {
                    pendingCrossfadeHandoff = true
                    // Incoming engine B already holds the resolved target. Drop only the queue
                    // bookkeeping and any late lookup so it cannot be re-applied/written to the
                    // wrong engine after the handoff (CF-02/CF-04).
                    val handedOff = nextGain
                    nextReplayGainJob?.cancel()
                    nextReplayGainJob = null
                    nextGain = NextGainTarget.NONE
                    app.platform.logCrossfade(
                        "handoff id=${item?.mediaId} " +
                            "oldTarget=${handedOff.target?.gainDb ?: handedOff.info?.gainDb} " +
                            "source=${handedOff.target?.source} peak=${handedOff.info?.peak} " +
                            "ready=${handedOff.ready}; next target cleared"
                    )
                    crossfadeSchedule?.cancel()
                    crossfadeSchedule = null
                    crossfadeStartKey = null
                    app.crossfadeState.value = CrossfadeUiState.IDLE
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (exo.isExternalMode()) return
                    if (editing || restoring) return
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        val expected = pendingResumeSeekId
                        if (
                            expected != null &&
                                newPosition.mediaItem?.mediaId == expected &&
                                abs(newPosition.positionMs - pendingResumeSeekPosition) < 1500
                        ) {
                            pendingResumeSeekId = null
                        } else {
                            pendingResumeSeekId = null
                            cancelCrossfadeTransition()
                        }
                    }
                    val leftItem =
                        oldPosition.mediaItemIndex != newPosition.mediaItemIndex ||
                            oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId
                    if (leftItem || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                        rememberPosition(
                            oldPosition.mediaItem?.mediaId,
                            oldPosition.positionMs,
                            observedDuration,
                            completed = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                        )
                    }
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (exo.isExternalMode()) return
                    if (exo.duration > 0) observedDuration = exo.duration
                    if (
                        events.containsAny(
                            Player.EVENT_POSITION_DISCONTINUITY,
                            Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                        )
                    )
                        save()
                    // An external stop leaves STATE_IDLE; restore the base volume.
                    if (!editing && !restoring && exo.playbackState == Player.STATE_IDLE)
                        cancelCrossfadeTransition()
                    else scheduleCrossfade(exo.duration)
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (app.musicCache.state.value.clearing) return
                    // Live radio errors are recovered by the service reconnect loop, not by a
                    // generic playback failure notice aimed at a music queue item.
                    val mediaId = exo.currentMediaItem?.mediaId
                    if (exo.isExternalMode() && mediaId != null && AutoRecommendations.isRadio(mediaId)) {
                        app.platform.logPlaybackError(error.errorCodeName)
                        return
                    }
                    app.platform.logPlaybackError(error.errorCodeName)
                    app.notices.tryEmit(
                        tr(
                            when (error.errorCode) {
                                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                                    R.string.audio_copy_unreadable
                                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                                    R.string.audio_format_unsupported
                                else -> R.string.playback_failed
                            }
                        )
                    )
                }
            }
        )
        val initialGeneration = generation
        restoringJob = scope.launch {
            try {
                app.awaitLibrary()
                progress.putAll(app.library.playbackProgress())
                val restored = withContext(Dispatchers.IO) { restore() }
                if (generation == initialGeneration && restored != null) {
                    ids = restored.ids
                    path = restored.path
                    cursor = restored.cursor
                    if (restored.mode.order != mode.order) resetOrder(current)
                    // An active radio stream owns the engine; keep the restored queue in memory
                    // without replacing the stream. A radio last-kind also keeps the saved queue
                    // in memory only, so Android Auto never installs/auto-resumes the wrong item.
                    if (!exo.isExternalMode() && shouldInstallRestoredMusic(app.lastMediaKind())) {
                        if (app.musicCache.state.value.clearing) {
                            cleanupPosition = restored.position
                        } else {
                            window(position = restored.position)
                        }
                    }
                }
                restoring = false
                changed()
                app.listeningCache.ready()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                cancelPendingStart()
                restoring = false
                app.notices.emit(friendly(e))
            }
        }
    }

    fun start(
        tracks: List<Track>,
        index: Int,
        order: PlaybackOrder = savedMode.order,
        repeat: Int = savedMode.repeat,
        persistMode: Boolean = true,
    ) {
        startAndReport(tracks, index, order, repeat, persistMode)
    }

    /**
     * Starts a queue or schedules it after restore and reports whether the request was accepted.
     * Returns false when startup failed, cache cleanup blocks playback or [index] is invalid;
     * returns true when playback was applied or the start was scheduled after restore.
     */
    fun startAndReport(
        tracks: List<Track>,
        index: Int,
        order: PlaybackOrder = savedMode.order,
        repeat: Int = savedMode.repeat,
        persistMode: Boolean = true,
    ): Boolean {
        if (app.startupError.value.isNotEmpty()) return false
        if (blockedByCleanup()) return false
        if (index !in tracks.indices) return false
        if (restoring) {
            pendingStart?.cancel()
            pendingStart = scope.launch {
                restoringJob?.join()
                start(tracks, index, order, repeat, persistMode)
            }
            return true
        }
        cancelCrossfadeTransition()
        savePosition()
        app.recordLastMusic()
        generation++
        restoring = false
        ids = tracks.map { it.id }
        val desiredMode = PlaybackMode(order, normalizedRepeat(order, repeat))
        if (persistMode) {
            transientMode = null
            if (desiredMode != savedMode) {
                app.persistPlaybackMode(desiredMode)
                gainResolver.invalidate()
            }
        } else {
            transientMode = desiredMode
        }
        resetOrder(index)
        window()
        applyFallbackTrackGain()
        ids.getOrNull(current)?.let { app.requestTrackLoudness(it) }
        exo.prepare()
        exo.play()
        ensurePositionSaveLoop()
        changed()
        return true
    }

    fun resumeForCar() {
        if (!scope.isActive) return
        scope.launch {
            restoringJob?.join()
            if (!scope.isActive) return@launch
            // A radio stream owns the engine. Never install the restored music queue over it;
            // app.resumeLastForCar() restarts a stored station through the radio path instead.
            if (exo.isExternalMode()) return@launch
            if (ids.isEmpty() || exo.mediaItemCount == 0) return@launch
            val resume =
                shouldAutoResumeOnCarConnection(
                    enabled = app.androidAutoAutoplay.value,
                    carActive = app.carSession.value,
                    isPlaying = exo.isPlaying,
                    hasQueue = ids.isNotEmpty(),
                    restoring = restoring,
                )
            if (!resume) return@launch
            if (exo.playbackState == Player.STATE_ENDED) return@launch
            if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
            exo.play()
        }
    }

    private fun permutation(): List<Int> {
        if (mode.order == PlaybackOrder.REVERSED) return ids.indices.reversed().toList()
        val result = ids.indices.toMutableList()
        if (mode.shuffle)
            for (i in result.lastIndex downTo 1) {
                val j = playbackRandom.nextInt(i + 1)
                val old = result[i]
                result[i] = result[j]
                result[j] = old
            }
        return result
    }

    private fun resetOrder(selected: Int) {
        if (mode.random) {
            path = if (selected in ids.indices) listOf(selected) else emptyList()
            cursor = 0
            return
        }
        val order = permutation().toMutableList()
        if (mode.shuffle && selected in ids.indices) {
            order.remove(selected)
            order.add(0, selected)
        }
        path = order
        cursor = path.indexOf(selected).coerceAtLeast(0)
    }

    private fun window(preserve: Boolean = false, position: Long? = null) {
        handler.removeCallbacks(slide)
        if (ids.isEmpty()) {
            app.listeningCache.setWindow(emptyList())
            editing = true
            exo.clearMediaItems()
            editing = false
            return
        }
        val n = ids.size
        if (mode.random) {
            // Keep 32 real previous selections, the current item and one independent draw.
            if (cursor > 32) {
                path = path.drop(cursor - 32)
                cursor = 32
            }
            if (cursor == path.lastIndex) path = path + playbackRandom.nextInt(n)
        } else if (
            mode.repeat == Player.REPEAT_MODE_ALL && cursor % n == n - 1 && cursor == path.lastIndex
        ) {
            val last = current
            if (cursor >= n) {
                path = path.drop(n)
                cursor -= n
            }
            val next = permutation().toMutableList()
            if (mode.shuffle && n > 1 && next[0] == last) {
                val other = 1 + playbackRandom.nextInt(n - 1)
                val first = next[0]
                next[0] = next[other]
                next[other] = first
            }
            path = path + next
            version = UUID.randomUUID().toString()
        }
        val previous = path.getOrNull(cursor - 1)?.let { app.track(ids[it])?.mediaItem() }
        val next =
            if (mode.random || cursor % n < n - 1 || mode.repeat == Player.REPEAT_MODE_ALL)
                path.getOrNull(cursor + 1)?.let { app.track(ids[it])?.mediaItem() }
            else null
        val item = app.track(ids[current])?.mediaItem() ?: return
        app.listeningCache.setWindow(listOfNotNull(previous, item, next).map { it.mediaId })
        editing = true
        try {
            exo.repeatMode =
                if (mode.repeat == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE
                else Player.REPEAT_MODE_OFF
            if (preserve && exo.currentMediaItem?.mediaId == item.mediaId) {
                val index = exo.currentMediaItemIndex
                if (index > 0) exo.removeMediaItems(0, index)
                if (exo.mediaItemCount > 1) exo.removeMediaItems(1, exo.mediaItemCount)
                if (previous != null) exo.addMediaItem(0, previous)
                if (next != null) exo.addMediaItem(next)
            } else {
                exo.setMediaItems(
                    listOfNotNull(previous, item, next),
                    if (previous == null) 0 else 1,
                    position ?: resumePosition(item.mediaId),
                )
            }
            anchor = if (previous == null) 0 else 1
        } finally {
            editing = false
        }
        preloadNextReplayGain(next)
    }

    /**
     * Gives the preloaded engine its own resolved gain so the overlap does not jump in level.
     *
     * The inactive target is cleared synchronously on every new next item (CF-03), before the
     * async lookup. A completed lookup is [PlaybackGainLookup.Ready] even when the target is a
     * resolved no-op; an empty/not-yet-available path stays [PlaybackGainLookup.NotReady] and
     * can never authorize an overlap (CF-01).
     */
    private fun preloadNextReplayGain(item: MediaItem?) {
        if (exo.isExternalMode()) return
        nextReplayGainJob?.cancel()
        nextReplayGainJob = null
        nextGain = NextGainTarget(item?.mediaId, null, false)
        // A new next item must not inherit the previous item's target while its lookup runs.
        clearNextGain()
        // Recompute album mode even when there is no next item, so a single-track queue resets
        // mpv's replaygain from album back to track.
        val albumMode = applyAlbumMode()
        if (item == null) {
            nextGain = NextGainTarget.NONE
            app.platform.logCrossfade("next gain preload cleared (no next track)")
            return
        }
        if (crossfadeSeconds > 0) app.requestCrossfadeEnvelope(item.mediaId)
        app.platform.logCrossfade("next gain preload start id=${item.mediaId}")
        nextReplayGainJob =
            scope.launch {
                val lookup = withContext(Dispatchers.IO) { gainResolver.load(item.mediaId, albumMode) }
                if (nextGain.id != item.mediaId) return@launch
                when (lookup) {
                    is PlaybackGainLookup.Ready -> {
                        // A pending target resolves the overlap at the fallback level now; the
                        // real measurement can upgrade it once the file is available.
                        if (lookup.pending) app.requestTrackLoudness(item.mediaId)
                        val resolved =
                            if (lookup.pending)
                                lookup.copy(target = fallbackGainTarget(app.loudnessSettings()))
                            else lookup
                        nextGain =
                            NextGainTarget(item.mediaId, resolved.replayGain, true, resolved.target)
                        applyNextGain(resolved)
                        app.platform.logCrossfade(
                            "next gain ready id=${item.mediaId} gain=${resolved.target.gainDb} " +
                                "source=${resolved.target.source} pending=${lookup.pending} " +
                                "peak=${resolved.replayGain?.peak}"
                        )
                    }
                    PlaybackGainLookup.NotReady -> {
                        nextGain = NextGainTarget(item.mediaId, null, false)
                        app.requestTrackLoudness(item.mediaId)
                        app.platform.logCrossfade(
                            "next gain not ready id=${item.mediaId}; overlap will be skipped"
                        )
                    }
                }
            }
    }

    /**
     * Android applies the resolved target directly; desktop keeps the legacy ReplayGain setter
     * (a no-op on mpv, which reads tags through [Player.setNormalization]).
     */
    private fun applyNextGain(lookup: PlaybackGainLookup.Ready) {
        if (measuredGainPlayback) exo.setNextTrackGain(lookup.target.gainDb)
        else exo.setNextTrackReplayGain(lookup.replayGain?.gainDb, lookup.replayGain?.peak)
    }

    private fun applyReadyTrackGain(lookup: PlaybackGainLookup.Ready) {
        if (measuredGainPlayback) exo.setTrackGain(lookup.target.gainDb)
        else exo.setTrackReplayGain(lookup.replayGain?.gainDb, lookup.replayGain?.peak)
    }

    private fun applyCachedTrackGain() {
        if (measuredGainPlayback) exo.setTrackGain(nextGain.target?.gainDb)
        else exo.setTrackReplayGain(nextGain.info?.gainDb, nextGain.info?.peak)
    }

    private fun clearTrackGain() {
        if (measuredGainPlayback) exo.setTrackGain(null) else exo.setTrackReplayGain(null, null)
    }

    private fun clearNextGain() {
        if (measuredGainPlayback) exo.setNextTrackGain(null)
        else exo.setNextTrackReplayGain(null, null)
    }

    /**
     * Starts the audible item at the policy's defined fallback level instead of 0 dB boost.
     * The fallback is the measured path's concern; legacy/desktop keeps its tag-driven state.
     */
    private fun applyFallbackTrackGain() {
        val gain = fallbackGainTarget(app.loudnessSettings()).gainDb
        if (measuredGainPlayback) exo.setTrackGain(gain)
        else exo.setTrackReplayGain(null, null) // legacy path stays neutral on the current target
    }

    /** True while a composite owns the engines' level (pre-roll, overlap or handoff). */
    private fun crossfadeActive(): Boolean =
        app.crossfadeState.value != CrossfadeUiState.IDLE

    /** Re-resolves the audible item after a loudness settings change without blocking. */
    private fun reapplyCurrentGain() {
        if (exo.isExternalMode()) return
        // Mid-fade the incoming engine's target must not be overwritten; the next
        // transition/handoff re-resolves from the freshly invalidated record.
        if (crossfadeActive()) {
            gainResolver.invalidate()
            deferredGainRefresh = true
            app.platform.logCrossfade("reapply gain deferred (crossfade active)")
            return
        }
        replayGainJob?.cancel()
        replayGainJob = null
        val id = exo.currentMediaItem?.mediaId
        if (id == null) {
            clearTrackGain()
            return
        }
        val version = gainSettingsVersion
        val albumMode = applyAlbumMode()
        app.platform.logCrossfade("reapply gain id=$id")
        replayGainJob =
            scope.launch {
                when (val lookup = withContext(Dispatchers.IO) { gainResolver.load(id, albumMode) }) {
                    is PlaybackGainLookup.Ready -> {
                        // A newer settings change or track must win over this late result.
                        if (version != gainSettingsVersion) return@launch
                        if (exo.currentMediaItem?.mediaId != id) return@launch
                        if (lookup.pending) app.requestTrackLoudness(id)
                        applyReadyTrackGain(lookup)
                        app.platform.logCrossfade(
                            "reapply gain resolved id=$id gain=${lookup.target.gainDb} " +
                                "source=${lookup.target.source}"
                        )
                    }
                    PlaybackGainLookup.NotReady -> {
                        if (version != gainSettingsVersion) return@launch
                        if (exo.currentMediaItem?.mediaId != id) return@launch
                        app.requestTrackLoudness(id)
                        applyFallbackTrackGain()
                        app.platform.logCrossfade("reapply gain fallback id=$id (not ready)")
                    }
                }
            }
    }

    /**
     * A Telegram file finished downloading: re-resolve the current and next gains.
     *
     * The library has already reloaded with the track's new [Track.path]/fileKey, so the
     * resolver can now find a real target. The current level may change mid-track; this is the
     * P0 tradeoff (a later pass can ramp it).
     */
    fun onFileReady(fileId: Int) {
        if (exo.isExternalMode()) return
        gainResolver.invalidate()
        // The active composite owns the incoming engine's level; let the next
        // transition/handoff re-resolve from the fresh record instead of clearing it.
        if (crossfadeActive()) {
            deferredGainRefresh = true
            app.platform.logCrossfade("file ready id=$fileId; gain refresh deferred (crossfade)")
            return
        }
        val currentId = exo.currentMediaItem?.mediaId
        if (currentId != null && app.track(currentId)?.fileId == fileId) {
            app.platform.logCrossfade(
                "file ready id=$fileId; re-resolving current gain id=$currentId"
            )
            reapplyCurrentGain()
        }
        preloadNextReplayGain(nextQueueItem())
    }

    /**
     * A background measurement changed the cached record: drop the memoized target and
     * re-resolve the audible and preloaded items without touching the queue.
     */
    fun onGainDataChanged() {
        if (exo.isExternalMode()) return
        gainResolver.invalidate()
        if (crossfadeActive()) {
            deferredGainRefresh = true
            app.platform.logCrossfade("gain data changed; refresh deferred (crossfade)")
            return
        }
        reapplyCurrentGain()
        preloadNextReplayGain(nextQueueItem())
    }

    private fun normalizedRepeat(order: PlaybackOrder, repeat: Int) =
        if (order == PlaybackOrder.RANDOM && repeat == Player.REPEAT_MODE_ALL)
            Player.REPEAT_MODE_OFF
        else repeat

    /**
     * Reads and applies the resolved gain for the newly selected item without blocking playback.
     *
     * On a true-crossfade handoff the incoming engine already holds the target, so the
     * transition listener normally re-applies nothing. When a refresh was deferred during the
     * fade, the handoff applies the current mode and resolves the now-current item instead.
     * A cached next target (including a known "no gain") is applied synchronously so the
     * audible engine never changes later. Automatic transitions without a resolved target
     * apply neutral and do not re-read; manual selections may still resolve asynchronously.
     */
    private fun applyReplayGain(id: String?, handoff: Boolean, reason: Int) {
        if (exo.isExternalMode()) return
        replayGainJob?.cancel()
        replayGainJob = null
        if (id == null) {
            clearTrackGain()
            return
        }
        val forceRefresh = deferredGainRefresh
        if (handoff || forceRefresh) {
            // A settings/file/measurement refresh was deferred while the composite owned the
            // engines. Drop the stale preloaded target so the item resolves with the new one.
            deferredGainRefresh = false
            nextReplayGainJob?.cancel()
            nextReplayGainJob = null
            nextGain = NextGainTarget.NONE
            exo.setGainEnabled(app.loudnessSettings().mode != LoudnessMode.OFF)
            if (handoff && !forceRefresh) {
                app.platform.logCrossfade("apply gain skipped id=$id (handoff)")
                return
            }
        }
        if (!forceRefresh && nextGain.matches(id)) {
            val target = nextGain.target
            applyCachedTrackGain()
            app.platform.logCrossfade(
                "apply gain cached id=$id gain=${target?.gainDb ?: nextGain.info?.gainDb} " +
                    "source=${target?.source} peak=${nextGain.info?.peak} reason=$reason"
            )
            nextGain = NextGainTarget.NONE
            return
        }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            // No target was resolved before the normal advance. Start at the defined fallback
            // instead of 0 dB; the async lookup below may still upgrade it while current.
            applyFallbackTrackGain()
            app.platform.logCrossfade(
                "apply gain fallback id=$id (auto transition without resolved target)"
            )
            nextGain = NextGainTarget.NONE
        }
        app.platform.logCrossfade("apply gain async id=$id reason=$reason")
        val version = gainSettingsVersion
        val albumMode = applyAlbumMode()
        replayGainJob =
            scope.launch {
                when (val lookup = withContext(Dispatchers.IO) { gainResolver.load(id, albumMode) }) {
                    is PlaybackGainLookup.Ready -> {
                        if (version != gainSettingsVersion) return@launch
                        if (exo.currentMediaItem?.mediaId != id) return@launch
                        if (lookup.pending) app.requestTrackLoudness(id)
                        applyReadyTrackGain(lookup)
                        app.platform.logCrossfade(
                            "apply gain resolved id=$id gain=${lookup.target.gainDb} " +
                                "source=${lookup.target.source}"
                        )
                    }
                    PlaybackGainLookup.NotReady -> {
                        if (version != gainSettingsVersion) return@launch
                        if (exo.currentMediaItem?.mediaId != id) return@launch
                        app.requestTrackLoudness(id)
                        applyFallbackTrackGain()
                        app.platform.logCrossfade("apply gain fallback id=$id (not ready)")
                    }
                }
            }
    }

    /** Cancels any scheduled overlap and any active composite transition. */
    private fun cancelCrossfadeTransition() {
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        crossfadeStartKey = null
        exo.cancelCrossfade()
        // A cancelled transition must not reuse a target resolved for an older decision.
        gainResolver.invalidate()
        app.crossfadeState.value = CrossfadeUiState.IDLE
        // The engines are ours again; apply any refresh that was deferred during the fade.
        // onGainDataChanged never calls back into this method, so this cannot recurse.
        if (deferredGainRefresh) {
            deferredGainRefresh = false
            onGainDataChanged()
        }
    }

    private fun nextQueueItem(): MediaItem? =
        path.getOrNull(cursor + 1)
            ?.let { index -> ids.getOrNull(index)?.let { app.track(it) } }
            ?.mediaItem()

    private fun queueAlbumMode(): Boolean {
        val state = app.library.state.value
        val albumIds = ids.map { state.albumIdByTrack[it] }
        return isAlbumPlayback(
            albumIds,
            mode.shuffle,
            mode.order == PlaybackOrder.REVERSED,
            mode.repeat,
        )
    }

    /** Recomputes album mode and hands it to engines that read album ReplayGain tags. */
    private fun applyAlbumMode(): Boolean {
        val albumMode = queueAlbumMode()
        exo.setReplayGainAlbum(albumMode)
        return albumMode
    }

    /**
     * Schedules the start of the overlap so it ends with the current track. The delay is the
     * remaining media time divided by playback speed, minus the fade duration. Only the Android
     * composite supports this; other engines keep the normal transition and never fade.
     *
     * Every early return logs a distinct reason so a single logcat line identifies the gate.
     * The start key is only claimed once the cheap validation passes, so a seek, a paused tick
     * or an unresolved gain can be retried by a later [onEvents] call.
     */
    private fun scheduleCrossfade(durationMs: Long) {
        fun skip(reason: String, id: String? = null) {
            val logKey =
                "$reason:${id.orEmpty()}:${exo.currentMediaItem?.mediaId}:${exo.duration}"
            if (logKey == crossfadeSkipLogKey) return
            crossfadeSkipLogKey = logKey
            app.platform.logCrossfade(
                "schedule skip reason=$reason" + (id?.let { " id=$it" } ?: "")
            )
        }

        if (exo.isExternalMode()) {
            skip("external")
            return
        }
        val configuredFadeMs = crossfadeSeconds * 1000L
        if (crossfadeSeconds <= 0) {
            skip("disabled")
            return
        }
        if (!exo.supportsTrueCrossfade) {
            skip("unsupported")
            return
        }
        if (exo.crossfadeOverdue()) {
            app.platform.logCrossfade("stale composite fade; cancelling and rescheduling")
            cancelCrossfadeTransition()
        }
        if (editing) {
            skip("editing")
            return
        }
        if (restoring) {
            skip("restoring")
            return
        }
        if (ids.isEmpty()) {
            skip("empty")
            return
        }
        if (mode.repeat == Player.REPEAT_MODE_ONE) {
            skip("repeat_one")
            return
        }
        if (!exo.isPlaying) {
            skip("not_playing")
            return
        }
        if (durationMs <= 0L) {
            skip("no_duration")
            return
        }
        val id =
            exo.currentMediaItem?.mediaId
                ?: run {
                    skip("no_item")
                    return
                }
        val key = "$id:$durationMs"
        // The pending job already owns this decision; logging every progress tick would be noise.
        if (key == crossfadeStartKey) return
        val nextEnvelopeItem = nextQueueItem()
        app.requestCrossfadeEnvelope(id)
        nextEnvelopeItem?.let { app.requestCrossfadeEnvelope(it.mediaId) }
        val outgoingSummary = app.cachedCrossfadeEnvelope(id)
        val incomingSummary = nextEnvelopeItem?.let { app.cachedCrossfadeEnvelope(it.mediaId) }
        // LUFS bias is intentionally omitted here: resolving measured/album loudness would
        // require database I/O on the playback path, so adaptive scheduling uses cached
        // envelope summaries only until a cheap source is available.
        val adaptiveDecision =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs,
                outgoingSummary,
                incomingSummary,
            )
        val initialFadeMs = adaptiveDecision.fadeMs
        val delayMs =
            crossfadeStartDelayMs(
                durationMs,
                exo.currentPosition,
                exo.playbackParameters.speed,
                initialFadeMs,
            )
        if (delayMs < 0L) {
            skip("ended", id)
            crossfadeStartKey = null
            return
        }
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        // Claim the track only once every cheap gate has passed and immediately before launch.
        // A zero delay still launches: the composite shortens the ramp to the time that is left.
        crossfadeStartKey = key
        crossfadeSkipLogKey = null
        app.platform.logCrossfade(
            "adaptive crossfade outgoing=$id next=${nextEnvelopeItem?.mediaId} " +
                "configuredMs=$configuredFadeMs fadeMs=$initialFadeMs " +
                "adaptive=${adaptiveDecision.adaptive} " +
                "outEnvelope=${outgoingSummary != null} inEnvelope=${incomingSummary != null}"
        )
        fun adaptiveDecisionFor(nextId: String): AdaptiveCrossfadeDecision =
            adaptiveCrossfadeFadeMs(
                configuredFadeMs,
                app.cachedCrossfadeEnvelope(id),
                app.cachedCrossfadeEnvelope(nextId),
            )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val selfJob = currentCoroutineContext()[Job]
            var nextItem: MediaItem? = null
            var fadeMs = initialFadeMs
            var currentDecision = adaptiveDecision
            var pendingDelayMs = delayMs
            var reschedules = 0

            suspend fun awaitAdaptiveStart(): Boolean {
                while (true) {
                    if (pendingDelayMs > 0L) delay(pendingDelayMs)
                    pendingDelayMs = 0L
                    if (exo.currentMediaItem?.mediaId != id) {
                        skip("id_changed", id)
                        return false
                    }
                    if (!exo.isPlaying) {
                        skip("not_playing_after_wait", id)
                        return false
                    }
                    val candidate = nextQueueItem()
                    if (candidate == null) {
                        skip("no_next", id)
                        return false
                    }
                    nextItem = candidate
                    app.requestCrossfadeEnvelope(id)
                    app.requestCrossfadeEnvelope(candidate.mediaId)
                    val decision = adaptiveDecisionFor(candidate.mediaId)
                    val liveDuration = exo.duration.takeIf { it > 0L } ?: durationMs
                    val delayNow =
                        crossfadeStartDelayMs(
                            liveDuration,
                            exo.currentPosition,
                            exo.playbackParameters.speed,
                            decision.fadeMs,
                        )
                    if (delayNow < 0L) {
                        skip("ended", id)
                        return false
                    }
                    fadeMs = decision.fadeMs
                    currentDecision = decision
                    if (delayNow <= CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS) return true
                    if (reschedules < CROSSFADE_MAX_RESCHEDULES) {
                        reschedules++
                        pendingDelayMs = delayNow
                        continue
                    }
                    // Bounded fallback: wait the remaining delay once, then revalidate the
                    // cheap gates and accept the newest decision without another loop.
                    delay(delayNow)
                    if (exo.currentMediaItem?.mediaId != id) {
                        skip("id_changed", id)
                        return false
                    }
                    if (!exo.isPlaying) {
                        skip("not_playing_after_wait", id)
                        return false
                    }
                    val finalItem = nextQueueItem()
                    if (finalItem == null) {
                        skip("no_next", id)
                        return false
                    }
                    nextItem = finalItem
                    app.requestCrossfadeEnvelope(id)
                    app.requestCrossfadeEnvelope(finalItem.mediaId)
                    val finalDecision = adaptiveDecisionFor(finalItem.mediaId)
                    val finalDelay =
                        crossfadeStartDelayMs(
                            exo.duration.takeIf { it > 0L } ?: durationMs,
                            exo.currentPosition,
                            exo.playbackParameters.speed,
                            finalDecision.fadeMs,
                        )
                    if (finalDelay < 0L) {
                        skip("ended", id)
                        return false
                    }
                    fadeMs = finalDecision.fadeMs
                    currentDecision = finalDecision
                    return true
                }
            }

            try {
                while (true) {
                    if (!awaitAdaptiveStart()) {
                        crossfadeStartKey = null
                        return@launch
                    }
                    val currentNext =
                        nextItem
                            ?: run {
                                skip("no_next", id)
                                crossfadeStartKey = null
                                return@launch
                            }
                    if (
                        shouldPreloadNextGain(
                            currentNext.mediaId,
                            nextGain,
                            nextReplayGainJob?.isActive == true,
                        )
                    ) {
                        preloadNextReplayGain(currentNext)
                    }
                    val gainJob = nextReplayGainJob?.takeIf { it.isActive }
                    val needsWait =
                        !crossfadeTargetResolved(currentNext.mediaId, nextGain) &&
                            gainJob != null
                    if (needsWait) {
                        withTimeoutOrNull(CROSSFADE_GAIN_WAIT_MS) { gainJob.join() }
                    }
                    // The wait may outlast a pause, handoff or queue edit.
                    if (exo.currentMediaItem?.mediaId != id) {
                        skip("id_changed", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    if (!exo.isPlaying) {
                        skip("not_playing_after_wait", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    if (needsWait) {
                        app.platform.logCrossfade(
                            "next gain wait result id=${currentNext.mediaId} " +
                                "resolved=${crossfadeTargetResolved(currentNext.mediaId, nextGain)} " +
                                "ready=${nextGain.ready}"
                        )
                    }
                    if (!crossfadeTargetResolved(currentNext.mediaId, nextGain)) {
                        // A timeout means "skip the overlap", never "fade without gain". The
                        // composite keeps the normal advance armed, so playback is safe (CF-01).
                        // Clearing the key lets a later tick retry the lookup instead of latching.
                        app.platform.logCrossfade(
                            "next gain not ready after up to ${CROSSFADE_GAIN_WAIT_MS}ms " +
                                "id=${currentNext.mediaId} ready=${nextGain.ready}; " +
                                "skipping overlap (normal advance) reason=gain_not_ready"
                        )
                        crossfadeStartKey = null
                        return@launch
                    }
                    // Recompute once more after the gain wait so a summary that arrived while
                    // waiting can delay the start when it shortened the fade.
                    app.requestCrossfadeEnvelope(id)
                    app.requestCrossfadeEnvelope(currentNext.mediaId)
                    val finalDecision = adaptiveDecisionFor(currentNext.mediaId)
                    val finalDelay =
                        crossfadeStartDelayMs(
                            exo.duration.takeIf { it > 0L } ?: durationMs,
                            exo.currentPosition,
                            exo.playbackParameters.speed,
                            finalDecision.fadeMs,
                        )
                    if (finalDelay < 0L) {
                        skip("ended", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    fadeMs = finalDecision.fadeMs
                    currentDecision = finalDecision
                    if (finalDelay > CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS) {
                        if (reschedules < CROSSFADE_MAX_RESCHEDULES) {
                            reschedules++
                            pendingDelayMs = finalDelay
                            continue
                        }
                        delay(finalDelay)
                        if (exo.currentMediaItem?.mediaId != id) {
                            skip("id_changed", id)
                            crossfadeStartKey = null
                            return@launch
                        }
                        if (!exo.isPlaying) {
                            skip("not_playing_after_wait", id)
                            crossfadeStartKey = null
                            return@launch
                        }
                        if (!crossfadeTargetResolved(currentNext.mediaId, nextGain)) {
                            app.platform.logCrossfade(
                                "next gain not ready after up to ${CROSSFADE_GAIN_WAIT_MS}ms " +
                                    "id=${currentNext.mediaId} ready=${nextGain.ready}; " +
                                    "skipping overlap (normal advance) reason=gain_not_ready"
                            )
                            crossfadeStartKey = null
                            return@launch
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    val info = nextGain.info
                    val target = nextGain.target
                    app.platform.logCrossfade(
                        "begin crossfade outgoing=$id next=${currentNext.mediaId} " +
                            "fadeMs=$fadeMs configuredMs=$configuredFadeMs " +
                            "adaptive=${currentDecision.adaptive} " +
                            "gain=${target?.gainDb ?: info?.gainDb} source=${target?.source} " +
                            "peak=${info?.peak}"
                    )
                    if (exo.beginCrossfade(fadeMs)) return@launch
                    // No true overlap was possible. The composite keeps the normal transition; no
                    // fade-out/fade-in is applied.
                    skip("begin_rejected", id)
                    crossfadeStartKey = null
                    return@launch
                }
            } finally {
                if (crossfadeSchedule === selfJob) crossfadeSchedule = null
            }
        }
        crossfadeSchedule = job
        job.start()
    }

    fun setMode(
        order: PlaybackOrder = savedMode.order,
        repeat: Int = savedMode.repeat,
    ) {
        if (blockedByCleanup()) return
        val previousOrder = mode.order
        val hadTransient = transientMode != null
        val updated = PlaybackMode(order, normalizedRepeat(order, repeat))
        if (updated == savedMode && !hadTransient) return
        cancelCrossfadeTransition()
        val selected = current
        val reshuffle = previousOrder != updated.order
        transientMode = null
        app.persistPlaybackMode(updated)
        if (reshuffle) resetOrder(selected)
        window(preserve = true)
        onGainDataChanged()
        changed()
    }

    fun snapshot(): QueueSnapshot {
        if (mode.random) {
            if (poolIndices.size != ids.size) poolIndices = ids.indices.toList()
            return QueueSnapshot(ids, poolIndices, current, path.getOrNull(cursor + 1) ?: -1)
        }
        val start = if (ids.isEmpty()) 0 else cursor / ids.size * ids.size
        return QueueSnapshot(
            ids,
            path.subList(start, (start + ids.size).coerceAtMost(path.size)),
            current,
        )
    }

    fun select(index: Int) {
        if (blockedByCleanup()) return
        if (index !in ids.indices) return
        cancelCrossfadeTransition()
        savePosition()
        if (mode.random) resetOrder(index)
        else {
            val start = cursor / ids.size * ids.size
            cursor = path.subList(start, start + ids.size).indexOf(index) + start
        }
        window()
        exo.prepare()
        exo.play()
        ensurePositionSaveLoop()
        changed(false)
    }

    fun addNext(track: Track) {
        if (blockedByCleanup()) return
        if (ids.isEmpty()) {
            start(listOf(track), 0)
            return
        }
        cancelCrossfadeTransition()
        val selected = current
        if (!mode.shuffle) {
            val reverse = mode.order == PlaybackOrder.REVERSED
            ids = ids.toMutableList().apply { add(selected + if (reverse) 0 else 1, track.id) }
            resetOrder(selected + if (reverse) 1 else 0)
            window(preserve = true)
            onGainDataChanged()
            changed()
            return
        }
        ids = ids + track.id
        resetOrder(selected)
        if (mode.random) {
            path = path + ids.lastIndex
            window(preserve = true)
            onGainDataChanged()
            changed()
            return
        }
        val order = path.toMutableList()
        order.remove(ids.lastIndex)
        order.add(cursor + 1, ids.lastIndex)
        path = order
        window(preserve = true)
        onGainDataChanged()
        changed()
    }

    fun remove(index: Int) = removeIndices(setOf(index))

    fun removeTrack(id: String) = removeIndices(ids.indices.filter { ids[it] == id }.toSet())

    private fun removeIndices(removed: Set<Int>) {
        if (blockedByCleanup()) return
        if (removed.isEmpty()) return
        cancelCrossfadeTransition()
        savePosition()
        val selected = current
        val retained = ids.indices.filter { it !in removed }
        val replacement = path.drop(cursor).firstOrNull { it !in removed } ?: retained.firstOrNull()
        ids = retained.map { ids[it] }
        if (ids.isEmpty()) {
            clear()
            return
        }
        resetOrder(
            retained.indexOf(if (selected in removed) replacement else selected).coerceAtLeast(0)
        )
        window(preserve = selected !in removed)
        onGainDataChanged()
        changed()
    }

    fun moveUp(index: Int) {
        if (blockedByCleanup()) return
        if (mode.shuffle || index !in ids.indices) return
        val neighbor = index + if (mode.order == PlaybackOrder.REVERSED) 1 else -1
        if (neighbor !in ids.indices) return
        cancelCrossfadeTransition()
        val selected = current
        val updated = ids.toMutableList()
        val item = updated[index]
        updated[index] = updated[neighbor]
        updated[neighbor] = item
        ids = updated
        resetOrder(
            when (selected) {
                index -> neighbor
                neighbor -> index
                else -> selected
            }
        )
        window(preserve = true)
        changed()
    }

    fun clear() {
        cancelCrossfadeTransition()
        savePosition()
        cancelPendingStart()
        generation++
        restoring = false
        ids = emptyList()
        path = emptyList()
        poolIndices = emptyList()
        cursor = 0
        exo.stop()
        window()
        changed()
    }

    private fun blockedByCleanup(): Boolean {
        val blocked = app.musicCache.state.value.clearing
        if (blocked) app.notices.tryEmit(tr(R.string.cache_clearing))
        return blocked
    }

    fun setSleepTimer(minutes: Int) {
        cancelSleepTimer()
        if (minutes <= 0) return
        val until = System.currentTimeMillis() + minutes * 60_000L
        sleepUntilState.value = until
        val timer = Runnable {
            sleepTimer = null
            sleepUntilState.value = 0
            exo.pause()
        }
        sleepTimer = timer
        handler.postDelayed(timer, minutes * 60_000L)
    }

    fun cancelSleepTimer() {
        sleepTimer?.let { handler.removeCallbacks(it) }
        sleepTimer = null
        sleepUntilState.value = 0
    }

    fun pauseForCacheCleanup() {
        // External stream mode is live radio, not a downloaded music queue. Clearing the music
        // cache must not stop the station, and finishCacheCleanup() must not try to restore the
        // radio position into the music queue, so keep cleanupPosition null.
        if (exo.isExternalMode()) {
            cleanupPosition = null
            return
        }
        cancelCrossfadeTransition()
        savePosition()
        cleanupPosition = exo.currentPosition.coerceAtLeast(0)
        exo.pause()
        exo.stop()
        handler.removeCallbacks(slide)
        editing = true
        try {
            exo.clearMediaItems()
        } finally {
            editing = false
        }
        save()
    }

    fun finishCacheCleanup() {
        val position = cleanupPosition ?: return
        cancelCrossfadeTransition()
        val selected = ids.getOrNull(current)
        cleanupPosition = null
        val missing = ids.indices.filter { app.track(ids[it]) == null }.toSet()
        if (missing.isNotEmpty()) removeIndices(missing)
        window(position = if (selected == ids.getOrNull(current)) position else null)
        changed(false)
    }

    private fun startPositionSavingJob(): Job =
        scope.launch {
            while (isActive) {
                delay(5000)
                save()
            }
        }

    private fun ensurePositionSaveLoop() {
        if (exo.isExternalMode() || !exo.playWhenReady) return
        if (positionSaving?.isActive == true) return
        positionSaving = startPositionSavingJob()
    }

    private fun changed(structural: Boolean = true) {
        if (structural) version = UUID.randomUUID().toString()
        app.queueRevision.value++
        save()
    }

    private fun eligible(duration: Long) =
        app.resumeLongAudio.value && duration >= app.resumeMinutes.value * 60_000L

    private fun resumePosition(id: String): Long {
        val saved = progress[id] ?: return 0
        val track = app.track(id) ?: return 0
        val duration = (track.duration * 1000L).takeIf { it > 0 } ?: saved.duration
        if (
            !eligible(duration) ||
                saved.position >= duration ||
                (saved.fileKey.isNotEmpty() &&
                    track.fileKey.isNotEmpty() &&
                    saved.fileKey != track.fileKey) ||
                (saved.size > 0 && track.size > 0 && saved.size != track.size)
        )
            return 0
        return saved.position.coerceAtLeast(0)
    }

    private fun rememberPosition(
        id: String?,
        position: Long,
        duration: Long,
        completed: Boolean = false,
    ) {
        val track = id?.let(app::track) ?: return
        val length =
            duration.takeIf { it > 0 }
                ?: (track.duration * 1000L).takeIf { it > 0 }
                ?: progress[id]?.duration
                ?: 0
        // Completion also retires an older bookmark while the feature is disabled.
        if (!completed && !eligible(length)) return
        val value =
            if (completed || position <= 0 || position >= length) null
            else PlaybackProgress(position, length, track.fileKey, track.size)
        if (progress[id] == value) return
        if (value == null) progress.remove(id) else progress[id] = value
        progressUpdates[id] = value
    }

    fun savePosition() {
        save()
    }

    fun cancelPendingStart() {
        pendingStart?.cancel()
        pendingStart = null
    }

    fun forgetTelegramProgress() {
        val removed = progress.keys.filter { app.track(it)?.imported != true }
        for (id in removed) {
            progress.remove(id)
            progressUpdates[id] = null
        }
        save()
    }

    private fun save() {
        if (exo.isExternalMode()) return
        if (!restoring && !editing && app.startupError.value.isEmpty()) {
            if (cleanupPosition == null)
                rememberPosition(
                    exo.currentMediaItem?.mediaId,
                    exo.currentPosition,
                    exo.duration,
                    completed = exo.playbackState == Player.STATE_ENDED,
                )
            saves.trySend(
                Saved(
                    version,
                    ids,
                    path,
                    cursor,
                    (cleanupPosition ?: exo.currentPosition.coerceAtLeast(0)).let {
                        if (exo.duration > 0 && it >= exo.duration) 0 else it
                    },
                    mode,
                    progressUpdates.toMap(),
                )
            )
            app.playbackCheckpoints.tryEmit(Unit)
        }
    }

    private fun restore(): Saved? {
        val queue = app.getSharedPreferences("playback_queue")
        val position = app.getSharedPreferences("playback_position")
        val legacy = !queue.contains("ids")
        val source = if (legacy) app.prefs else queue
        val progress =
            if (legacy) source
            else if (position.getString("version", "") == queue.getString("version", "?")) position
            else queue
        fun array(key: String) = runCatching {
            JSONArray(source.getString(key, "[]"))
        }
            .getOrDefault(JSONArray())
        val raw = array(if (legacy) "queue" else "ids")
        val retained = (0 until raw.length()).filter { app.track(raw.optString(it)) != null }
        if (retained.isEmpty()) return null
        val restoredIds = retained.map { raw.optString(it) }
        val remap = retained.withIndex().associate { it.value to it.index }
        val restoredOrder =
            runCatching { PlaybackOrder.valueOf(progress.getString("order", "")!!) }.getOrNull()
                ?: if (progress.getBoolean(if (legacy) "queue_shuffle" else "shuffle", false))
                    PlaybackOrder.SHUFFLE
                else PlaybackOrder.ORDERED
        val random = restoredOrder == PlaybackOrder.RANDOM
        val rawOrder =
            if (random)
                runCatching {
                        JSONArray(progress.getString("random_path", source.getString("path", "[]")))
                    }
                    .getOrDefault(JSONArray())
            else array(if (legacy) "queue_order" else "path")
        var restoredPath = (0 until rawOrder.length()).mapNotNull { remap[rawOrder.optInt(it, -1)] }
        val n = restoredIds.size
        if (random) {
            if (restoredPath.isEmpty()) restoredPath = listOf(0)
            restoredPath = restoredPath.take(34)
        } else if (
            restoredPath.isEmpty() ||
                restoredPath.size % n != 0 ||
                restoredPath.chunked(n).any { it.toSet().size != n }
        )
            restoredPath =
                if (restoredOrder == PlaybackOrder.REVERSED) restoredIds.indices.reversed().toList()
                else restoredIds.indices.toList()
        val oldCursor =
            if (legacy) {
                restoredPath.indexOf(remap[source.getInt("queue_index", 0)]).coerceAtLeast(0)
            } else {
                val rawCursor = progress.getInt("cursor", 0)
                if (retained.size == raw.length()) rawCursor
                else if (random)
                    (0 until rawCursor.coerceAtMost(rawOrder.length())).count {
                        rawOrder.optInt(it, -1) in remap
                    }
                else restoredPath.indexOf(remap[rawOrder.optInt(rawCursor, -1)]).coerceAtLeast(0)
            }
        val c = oldCursor.coerceIn(restoredPath.indices)
        val selectedId = restoredIds[restoredPath[c]]
        val originalId =
            raw.optString(
                if (legacy) source.getInt("queue_index", 0)
                else rawOrder.optInt(progress.getInt("cursor", 0), -1)
            )
        val duration = (app.track(restoredIds[restoredPath[c]])?.duration ?: 0) * 1000L
        val pos =
            if (originalId == selectedId)
                progress.getLong(if (legacy) "queue_position" else "position", 0).coerceAtLeast(0)
            else resumePosition(selectedId)
        return Saved(
            version,
            restoredIds,
            restoredPath,
            c,
            if (duration > 0 && pos >= duration) 0 else pos,
            PlaybackMode(
                restoredOrder,
                normalizedRepeat(
                    restoredOrder,
                    progress.getInt(
                        if (legacy) "queue_repeat" else "repeat",
                        Player.REPEAT_MODE_OFF,
                    ),
                ),
            ),
        )
    }

    fun close(): Job {
        handler.removeCallbacks(slide)
        handler.removeCallbacks(persistSpeed)
        cancelSleepTimer()
        persistSpeed.run()
        save()
        saves.close()
        positionSaving?.cancel()
        restoringJob?.cancel()
        equalizerJob?.cancel()
        normalizationJob?.cancel()
        replayGainJob?.cancel()
        nextReplayGainJob?.cancel()
        crossfadeJob?.cancel()
        // Teardown must not launch a fresh gain resolve from the cancel path.
        deferredGainRefresh = false
        cancelCrossfadeTransition()
        gainResolver.invalidate()
        cancelPendingStart()
        val finished = scope.launch {
            writer.join()
            scope.cancel()
        }
        app.player = null
        app.playback = null
        exo.release()
        app.listeningCache.setWindow(emptyList())
        app.listeningCache.ready()
        return finished
    }
}
