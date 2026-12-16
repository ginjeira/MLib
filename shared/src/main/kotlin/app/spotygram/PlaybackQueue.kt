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
private const val CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS = 8L
private const val CROSSFADE_RESIDUAL_SLEEP_MIN_MS = 1L
private const val CROSSFADE_SCHEDULER_LATE_ALLOWANCE_MS = 40L
private const val CROSSFADE_MAX_RESCHEDULES = 4
private const val MIX_ANALYSIS_WAIT_STEP_MS = 1_000L

private fun fmtMixValue(value: Double): String =
    if (value.isFinite()) String.format(java.util.Locale.US, "%.2f", value) else value.toString()

const val DEFAULT_MIX_CROSSFADE_SECONDS = 8

private const val GAIN_TARGET_EPS_DB = 0.01f

/**
 * Optional fast path for a first automatic transition where the outgoing and incoming items
 * share one engine: the new track must start at its resolved target instead of ramping from
 * the outgoing track's applied gain. Engines without a separate per-track effect can keep the
 * default ramp by not implementing this.
 */
interface ImmediateGainPlayer {
    fun setTrackGainImmediate(gainDb: Float?)
}

enum class GainRampAction {
    NO_OP,
    CONTINUE,
    SETTLE,
    START,
}

data class GainRampPlan(
    val action: GainRampAction,
    val startDb: Float,
    val targetDb: Float,
    val startedAtMs: Long,
    val currentDb: Float,
)

/**
 * Pure decision for [AudioEffects]' measured-gain ramp.
 *
 * A target already reached is a no-op, and a repeated request for the target of an in-flight
 * ramp continues the original start/time instead of restarting it. A changed target starts
 * from the gain interpolated at [nowMs], never from a stale tick value.
 */
fun planGainRamp(
    appliedDb: Float,
    active: Boolean,
    activeStartDb: Float,
    activeTargetDb: Float,
    activeStartedAtMs: Long,
    targetDb: Float,
    nowMs: Long,
    durationMs: Long = GAIN_RAMP_MS.toLong(),
    epsilonDb: Float = 0.01f,
): GainRampPlan {
    val applied = if (appliedDb.isFinite()) appliedDb else 0f
    val target = if (targetDb.isFinite()) targetDb else 0f
    val start = if (activeStartDb.isFinite()) activeStartDb else 0f
    val activeTarget = if (activeTargetDb.isFinite()) activeTargetDb else 0f
    val current =
        if (active) {
            rampGainDb(
                start,
                activeTarget,
                (nowMs - activeStartedAtMs).coerceAtLeast(0L),
                durationMs,
            )
        } else {
            applied
        }
    if (active && abs(activeTarget - target) <= epsilonDb) {
        return GainRampPlan(GainRampAction.CONTINUE, start, target, activeStartedAtMs, current)
    }
    if (abs(current - target) <= epsilonDb) {
        return GainRampPlan(
            if (active) GainRampAction.SETTLE else GainRampAction.NO_OP,
            target,
            target,
            activeStartedAtMs,
            current,
        )
    }
    return GainRampPlan(GainRampAction.START, current, target, nowMs, current)
}

private const val MOOD_MIN_UPCOMING_TRACKS = 3
private const val MOOD_MAX_EXTENSIONS = 20
private const val MOOD_MAX_APPENDED_TRACKS = 400
private const val MOOD_CONTINUATION_LIMIT = 20
private const val MOOD_MAX_PER_ARTIST = 2
private const val MOOD_SEED_TRACKS = 4
private const val ANALYSIS_LOOKAHEAD_TRACKS = 5

private enum class MoodTrigger {
    AUTO,
    CONFIRM,
    MANUAL,
}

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
    val mixActive: Boolean = false,
)

private data class MixContext(
    val playlistId: Long?,
    val exists: Boolean,
    val mixEnabled: Boolean,
    val mixOverride: Boolean = false,
    val libraryReady: Boolean = true,
) {
    val mixActive: Boolean
        get() = mixOverride || (playlistId != null && exists && mixEnabled)
}

data class MoodContinuationState(
    val promptVisible: Boolean = false,
    val appendedCount: Int = 0,
    val continuationActive: Boolean = false,
    val busy: Boolean = false,
    val exhausted: Boolean = false,
)

/**
 * Outcome of choosing between a beat-matched Mix true transition and the existing adaptive
 * crossfade. A non-null [plan] is a ready true-mix target; otherwise [fadeMs]/[delayMs] carry
 * the adaptive envelope decision. For a Mix queue that fallback still uses [CrossfadeTransitionKind.MIX]
 * so it never degrades into an equal-power crossfade; non-Mix queues stay CROSSFADE.
 */
data class CrossfadeTransitionTarget(
    val plan: MixTransitionPlan? = null,
    val fadeMs: Long,
    val delayMs: Long,
    val adaptive: Boolean,
    val outgoingBpm: Double? = null,
    val incomingBpm: Double? = null,
    val outgoingConfidence: Float? = null,
    val incomingConfidence: Float? = null,
    val automixFallbackReason: String? = null,
    val kind: CrossfadeTransitionKind = CrossfadeTransitionKind.CROSSFADE,
) {
    val trueMix: Boolean
        get() = plan != null
}

/**
 * Pure scheduling decision for the current/next pair. With a Mix queue active it first tries
 * [planMixTransition] with only the supplied cached analyses and [prepareTrueMix]; any
 * missing/invalid/missed plan or failed prepare falls back to the adaptive envelope decision
 * with kind MIX. Non-Mix queues return byte-for-byte the adaptive CROSSFADE decision.
 */
fun resolveCrossfadeTransition(
    configuredFadeMs: Long,
    durationMs: Long,
    positionMs: Long,
    speed: Float,
    mixActive: Boolean = false,
    maxTempoPercent: Int = DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT,
    outgoingMix: TrackMixAnalysis? = null,
    incomingMix: TrackMixAnalysis? = null,
    outgoingEnvelope: TrackEnvelopeSummary? = null,
    incomingEnvelope: TrackEnvelopeSummary? = null,
    prepareTrueMix: (MixTransitionPlan) -> Boolean = { true },
    automixEnabled: Boolean? = null,
): CrossfadeTransitionTarget {
    val mix = mixActive || automixEnabled == true
    var fallbackReason: String? = null
    if (mix) {
        val plan =
            planMixTransition(
                outgoing = outgoingMix,
                incoming = incomingMix,
                outgoingDurationMs = durationMs,
                configuredFadeMs = configuredFadeMs,
                userSpeed = speed,
                maxTempoPercent = maxTempoPercent,
            )
        if (outgoingMix == null || incomingMix == null) {
            fallbackReason = "analysis_missing"
        } else if (plan == null) {
            fallbackReason = "plan_rejected"
        } else {
            val mixDelay = mixTransitionStartDelayMs(plan, positionMs, speed)
            if (mixDelay == null) {
                fallbackReason = "missed"
            } else if (!prepareTrueMix(plan)) {
                fallbackReason = "prepare_failed"
            } else {
                return CrossfadeTransitionTarget(
                    plan = plan,
                    fadeMs = plan.fadeDurationMs,
                    delayMs = mixDelay,
                    adaptive = false,
                    outgoingBpm = outgoingMix.bpm,
                    incomingBpm = incomingMix.bpm,
                    outgoingConfidence = outgoingMix.confidence,
                    incomingConfidence = incomingMix.confidence,
                    kind = CrossfadeTransitionKind.MIX,
                )
            }
        }
    }
    val adaptive = adaptiveCrossfadeFadeMs(configuredFadeMs, outgoingEnvelope, incomingEnvelope)
    val delay =
        crossfadeStartDelayMs(
            durationMs = durationMs,
            positionMs = positionMs,
            speed = speed,
            fadeMs = adaptive.fadeMs,
        )
    return CrossfadeTransitionTarget(
        plan = null,
        fadeMs = adaptive.fadeMs,
        delayMs = delay,
        adaptive = adaptive.adaptive,
        outgoingBpm = if (mix) outgoingMix?.bpm else null,
        incomingBpm = if (mix) incomingMix?.bpm else null,
        outgoingConfidence = if (mix) outgoingMix?.confidence else null,
        incomingConfidence = if (mix) incomingMix?.confidence else null,
        automixFallbackReason = fallbackReason,
        kind = if (mix) CrossfadeTransitionKind.MIX else CrossfadeTransitionKind.CROSSFADE,
    )
}

/** Shared queue rules; each engine receives only previous, current and next. */
class PlaybackQueue(private val app: SpotygramApp, private val exo: Player) {
    private val gainResolver = PlaybackGainResolver(app)
    /** Android applies the resolved gain directly; desktop mpv keeps its tag-driven path. */
    private val measuredGainPlayback = !app.platform.isDesktop
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var ids: List<String> = emptyList()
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
    private var automixJob: Job? = null
    private var mixContextJob: Job? = null
    private val sourcePlaylistIdState = MutableStateFlow<Long?>(null)
    val sourcePlaylistId: StateFlow<Long?> = sourcePlaylistIdState.asStateFlow()
    private val mixOverrideState = MutableStateFlow(false)
    val mixOverride: Boolean
        get() = mixOverrideState.value
    private var lastMixContext: MixContext? = null
    private var pendingCrossfadeHandoff = false
    private var pendingHandoffGainId: String? = null
    private var pendingHandoffGainDb: Float? = null
    private var currentGainId: String? = null
    private var currentGainDb: Float? = null
    private var preparedTrueMix = false
    private var crossfadeSchedule: Job? = null
    private var crossfadeStartKey: String? = null
    private var crossfadeSkipLogKey: String? = null
    private var pendingResumeSeekId: String? = null
    private var pendingResumeSeekPosition = 0L
    private var gainSettingsVersion = 0L
    /**
     * A gain refresh was requested while a composite owned the engines. It is applied after
     * the handoff (or the next normal transition) so the incoming level is never reset mid-fade.
     */
    private var deferredGainRefresh = false
    private var cleanupPosition: Long? = null
    private var pendingStart: Job? = null
    private var closed = false
    private var applyingEngineMode = false
    private var observedRepeatDuringApply: Int? = null
    private var observedShuffleDuringApply: Boolean? = null
    private var pendingEngineRepeatEcho: Int? = null
    private var pendingEngineShuffleEcho: Boolean? = null
    private var pendingControllerRepeat: Int? = null
    private var pendingControllerShuffle: Boolean? = null
    private val clearRepeatEcho = Runnable { pendingEngineRepeatEcho = null }
    private val clearShuffleEcho = Runnable { pendingEngineShuffleEcho = null }
    private val moodState = MutableStateFlow(MoodContinuationState())
    val moodContinuation: StateFlow<MoodContinuationState> = moodState.asStateFlow()
    private var moodJob: Job? = null
    private var moodModeJob: Job? = null
    private var moodSettingsJob: Job? = null
    private var moodToken = 0L
    private var moodForced = false
    private var moodCancelled = false
    private var moodPromptShown = false
    private var moodPromptDismissed = false
    private var moodPromptVisible = false
    private var moodExhausted = false
    private var moodExtensionsApplied = 0
    private var moodAppendedTotal = 0
    private var moodAnchorIds: List<String> = emptyList()
    private var moodActive = false
    private var moodBusy = false
    private var moodPendingUserStart = false
    private var moodPendingCheck = false
    private var moodPendingStart: Job? = null
    private var moodPaused = false
    private var moodInternalStart = false
    private var crossfadeStateJob: Job? = null
    private var lastPrefetchKey: String? = null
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
        val pathMode: PlaybackMode = mode,
        val progress: Map<String, PlaybackProgress?> = emptyMap(),
        val sourcePlaylistId: Long? = null,
        val mixOverride: Boolean = false,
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
    private val moodCheck = Runnable { evaluateMoodContinuation() }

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
            if (exo.isExternalMode()) {
                exo.setNormalizationBypass(true)
            } else {
                exo.setGainEnabled(app.loudnessSettings().mode != LoudnessMode.OFF)
                exo.setNormalizationLimiter(
                    if (app.loudnessSettings().mode != LoudnessMode.OFF)
                        limiterConfig(app.loudnessSettings().ceilingDbtp)
                    else null
                )
            }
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
                                limiterHeadroomDb = limiterHeadroomFor(mode, ceiling),
                            )
                        }
                        .collect { settings ->
                            val external = exo.isExternalMode()
                            // Keep the stored limiter config and enabled flag current even while
                            // an external stream is active, then reassert the bypass so radio or
                            // podcasts never pick up music normalization/limiting.
                            exo.setNormalizationLimiter(
                                if (settings.mode != LoudnessMode.OFF)
                                    limiterConfig(settings.ceilingDbtp)
                                else null
                            )
                            if (external) {
                                exo.setGainEnabled(settings.mode != LoudnessMode.OFF)
                                exo.setNormalizationBypass(true)
                            }
                            gainSettingsVersion++
                            gainResolver.invalidate()
                            replayGainJob?.cancel()
                            replayGainJob = null
                            nextReplayGainJob?.cancel()
                            nextReplayGainJob = null
                            lastPrefetchKey = null
                            prefetchUpcomingAnalysis()
                            if (external) return@collect
                            // While a composite owns or prepares the engines, never clear or
                            // re-apply the incoming gain; defer the whole refresh until the
                            // handoff or cancellation restores them.
                            if (transitionBusy()) {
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
                    combine(
                            app.normalizeVolume,
                            app.normalizePreampDb,
                            app.loudnessMode,
                        ) { enabled, preamp, _ -> enabled to preamp }
                        .collect { (enabled, preamp) ->
                            exo.setNormalization(enabled, preamp)
                            lastPrefetchKey = null
                            prefetchUpcomingAnalysis()
                        }
                }
        }
        crossfadeJob =
            scope.launch {
                app.crossfadeSeconds.collect {
                    lastPrefetchKey = null
                    cancelCrossfadeTransition()
                    prefetchUpcomingAnalysis()
                }
            }
        crossfadeStateJob =
            scope.launch {
                var previous = app.crossfadeState.value
                app.crossfadeState.collect { state ->
                    val was = previous
                    previous = state
                    if (was != CrossfadeUiState.IDLE && state == CrossfadeUiState.IDLE) {
                        requestMoodCheck()
                        // The queue cursor is updated by the media transition; prefetching
                        // before that would warm the old window. The transition listener
                        // prefetches once the cursor has moved.
                        if (!pendingCrossfadeHandoff) prefetchUpcomingAnalysis()
                    }
                }
            }
        mixContextJob =
            scope.launch {
                combine(
                        app.library.state,
                        app.libraryLoaded,
                        sourcePlaylistIdState,
                        mixOverrideState,
                    ) { state, loaded, id, override ->
                        val playlist = id?.let { pid -> state.playlists.firstOrNull { it.id == pid } }
                        val ready = loaded || state != LibraryState()
                        MixContext(
                            id,
                            playlist != null,
                            playlist?.mixEnabled == true,
                            override,
                            libraryReady = ready,
                        )
                    }
                    .distinctUntilChanged()
                    .collect { context ->
                        if (closed || restoring) return@collect
                        handleMixContext(context)
                    }
            }
        automixJob =
            scope.launch {
                var previousPercent = app.automixMaxTempoPercent.value
                app.automixMaxTempoPercent.collect { percent ->
                    if (percent == previousPercent) return@collect
                    previousPercent = percent
                    if (!isMixQueueActive()) return@collect
                    cancelCrossfadeTransition()
                    if (exo.isPlaying) scheduleCrossfade(exo.duration)
                }
            }
        // One IO writer serializes immutable snapshots. Position ticks never rewrite the ID list.
        writer =
            scope.launch(Dispatchers.IO) {
                var written = ""
                var writtenPlaylistId: Long? = null
                var writtenMixOverride = false
                var writtenSavedMode: PlaybackMode? = null
                var writtenPathMode: PlaybackMode? = null
                var playlistWritten = false
                var writtenPosition: List<Any?>? = null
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
                    val contextChanged =
                        !playlistWritten ||
                            writtenPlaylistId != s.sourcePlaylistId ||
                            writtenMixOverride != s.mixOverride
                    if (
                        written != s.version ||
                            contextChanged ||
                            writtenSavedMode != s.mode ||
                            writtenPathMode != s.pathMode
                    ) {
                        queuePrefs
                            .edit()
                            .putString("version", s.version)
                            .putString("ids", JSONArray(s.ids).toString())
                            .putString("path", JSONArray(s.path).toString())
                            .putInt("cursor", s.cursor)
                            .putLong("position", s.position)
                            // Legacy mode keys always carry the saved phone mode. Transient
                            // Android Auto/controller modes are only reflected by the path
                            // snapshot fields below so a restart restores the saved mode.
                            .putBoolean("shuffle", s.mode.shuffle)
                            .putString("order", s.mode.order.name)
                            .putInt("repeat", s.mode.repeat)
                            .putString("path_order", s.pathMode.order.name)
                            .putInt("path_repeat", s.pathMode.repeat)
                            .putLong("playlist_id", s.sourcePlaylistId ?: 0L)
                            .putBoolean("mix_override", s.mixOverride)
                            .commit()
                        written = s.version
                        writtenPlaylistId = s.sourcePlaylistId
                        writtenMixOverride = s.mixOverride
                        writtenSavedMode = s.mode
                        writtenPathMode = s.pathMode
                        playlistWritten = true
                    }
                    val randomPath =
                        if (s.pathMode.random) JSONArray(s.path).toString() else null
                    val positionState =
                        listOf(
                            s.version,
                            s.cursor,
                            s.position,
                            s.mode.shuffle,
                            s.mode.order.name,
                            s.mode.repeat,
                            s.pathMode.order.name,
                            s.pathMode.repeat,
                            randomPath,
                        )
                    if (writtenPosition != positionState) {
                        positionPrefs
                            .edit()
                            .putString("version", s.version)
                            .putInt("cursor", s.cursor)
                            .putLong("position", s.position)
                            .putBoolean("shuffle", s.mode.shuffle)
                            .putString("order", s.mode.order.name)
                            .putString("path_order", s.pathMode.order.name)
                            .putInt("path_repeat", s.pathMode.repeat)
                            .putString("random_path", randomPath)
                            .putInt("repeat", s.mode.repeat)
                            .commit()
                        writtenPosition = positionState
                    }
                }
            }
        exo.addListener(
            object : Player.Listener {
                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                    handler.removeCallbacks(persistSpeed)
                    handler.postDelayed(persistSpeed, 300)
                    if (
                        isMixQueueActive() &&
                            effectiveCrossfadeSeconds() > 0 &&
                            (crossfadeSchedule?.isActive == true ||
                                crossfadeStartKey != null ||
                                crossfadeActive())
                    ) {
                        cancelCrossfadeTransition()
                        if (exo.isPlaying) scheduleCrossfade(exo.duration)
                    }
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
                    if (!isPlaying && !exo.playWhenReady) {
                        cancelCrossfadeTransition()
                        if (!moodInternalStart) pauseMoodContinuation()
                    } else if (isPlaying) {
                        moodPaused = false
                        scheduleCrossfade(exo.duration)
                        requestMoodCheck()
                    }
                    prefetchUpcomingAnalysis()
                    save()
                }

                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    if (exo.isExternalMode()) return
                    val crossfadeHandoff = pendingCrossfadeHandoff
                    preparedTrueMix = false
                    if (crossfadeHandoff) {
                        // The incoming engine kept its preloaded target through the handoff.
                        currentGainId = item?.mediaId
                        currentGainDb =
                            if (pendingHandoffGainId == item?.mediaId) pendingHandoffGainDb
                            else null
                    } else if (item?.mediaId != currentGainId) {
                        currentGainId = null
                        currentGainDb = null
                    }
                    pendingHandoffGainId = null
                    pendingHandoffGainDb = null
                    applyReplayGain(item?.mediaId, crossfadeHandoff, reason)
                    observedDuration = 0
                    crossfadeStartKey = null
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                        crossfadeSchedule?.cancel()
                        crossfadeSchedule = null
                        pendingResumeSeekId = null
                    }
                    if (editing || restoring || ids.isEmpty()) {
                        pendingCrossfadeHandoff = false
                        return
                    }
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
                        if (exo.isPlaying || exo.playWhenReady) moodPaused = false
                        requestMoodCheck()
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
                    // Handoff is only complete once the transition has updated the cursor.
                    pendingCrossfadeHandoff = false
                    if (deferredGainRefresh && !transitionBusy()) {
                        deferredGainRefresh = false
                        onGainDataChanged(item?.mediaId)
                    }
                    // PLAYLIST_CHANGED is queue maintenance (window/preserve) and must not
                    // interrupt an automatic transition; explicit edits cancel it before editing.
                    prefetchUpcomingAnalysis()
                }

                override fun onCrossfadeHandoff(item: MediaItem?) {
                    pendingCrossfadeHandoff = true
                    preparedTrueMix = false
                    // Incoming engine B already holds the resolved target. Drop only the queue
                    // bookkeeping and any late lookup so it cannot be re-applied/written to the
                    // wrong engine after the handoff (CF-02/CF-04).
                    val handedOff = nextGain
                    pendingHandoffGainId = item?.mediaId
                    pendingHandoffGainDb =
                        if (handedOff.matches(item?.mediaId)) handedOff.target?.gainDb else null
                    nextReplayGainJob?.cancel()
                    nextReplayGainJob = null
                    nextGain = NextGainTarget.NONE
                    app.platform.logCrossfade(
                        "handoff id=${item?.mediaId} " +
                            "oldTarget=${handedOff.target?.gainDb ?: handedOff.info?.gainDb} " +
                            "source=${handedOff.target?.source} peak=${handedOff.info?.peak} " +
                            "ready=${handedOff.ready}; pending engine switch"
                    )
                    crossfadeSchedule?.cancel()
                    crossfadeSchedule = null
                    crossfadeStartKey = null
                    // The composite publishes IDLE after switching the active engine and
                    // emitting the media transition; prefetch waits for the cursor update.
                    requestMoodCheck()
                }

                override fun onRepeatModeChanged(repeatMode: Int) {
                    if (exo.isExternalMode()) return
                    if (applyingEngineMode) {
                        observedRepeatDuringApply = repeatMode
                        return
                    }
                    if (pendingEngineRepeatEcho == repeatMode) {
                        pendingEngineRepeatEcho = null
                        handler.removeCallbacks(clearRepeatEcho)
                        return
                    }
                    handleControllerModeChange(repeat = repeatMode)
                }

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    if (exo.isExternalMode()) return
                    if (applyingEngineMode) {
                        observedShuffleDuringApply = shuffleModeEnabled
                        return
                    }
                    if (pendingEngineShuffleEcho == shuffleModeEnabled) {
                        pendingEngineShuffleEcho = null
                        handler.removeCallbacks(clearShuffleEcho)
                        return
                    }
                    handleControllerModeChange(shuffle = shuffleModeEnabled)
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
                    if (
                        events.containsAny(
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                            Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_POSITION_DISCONTINUITY,
                        )
                    ) {
                        if (restoring) {
                            if (exo.playbackState == Player.STATE_ENDED) requestMoodCheck()
                        } else if (!editing) {
                            if (
                                !exo.playWhenReady &&
                                    !exo.isPlaying &&
                                    exo.playbackState != Player.STATE_ENDED
                            ) {
                                if (!moodInternalStart) pauseMoodContinuation()
                            } else if (
                                exo.playbackState == Player.STATE_ENDED ||
                                    exo.isPlaying ||
                                    exo.playWhenReady
                            ) {
                                if (exo.isPlaying || exo.playWhenReady) moodPaused = false
                                requestMoodCheck()
                            }
                        }
                    }
                    prefetchUpcomingAnalysis()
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
        ensureMoodObservers()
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
                    sourcePlaylistIdState.value = restored.sourcePlaylistId
                    mixOverrideState.value = restored.mixOverride
                    lastPrefetchKey = null
                    if (restored.pathMode.order != mode.order) resetOrder(current)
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
                val pendingMoodCheck = moodPendingCheck
                val pendingStartWaiting = hasPendingQueueStart()
                val pendingMoodStart = moodPendingStart != null && moodPendingStart?.isActive == true
                val pendingForced = pendingMoodStart && moodForced
                resetMoodQueueState()
                // A queued mood start owns the forced flag until it installs its own queue.
                if (pendingForced) moodForced = true
                restoring = false
                syncMixContextBaseline()
                applyPendingControllerMode()
                changed()
                prefetchUpcomingAnalysis()
                app.listeningCache.ready()
                if (
                    !pendingStartWaiting &&
                        !hasPendingQueueStart() &&
                        !exo.isExternalMode()
                ) {
                    if (pendingMoodCheck) evaluateMoodContinuation()
                    else requestMoodCheck()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                cancelPendingStart()
                moodPendingStart?.cancel()
                moodPendingStart = null
                resetMoodQueueState()
                restoring = false
                pendingControllerRepeat = null
                pendingControllerShuffle = null
                lastPrefetchKey = null
                syncMixContextBaseline()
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
        sourcePlaylistId: Long? = null,
        mixOverride: Boolean = false,
    ) {
        startAndReport(tracks, index, order, repeat, persistMode, sourcePlaylistId, mixOverride)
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
        sourcePlaylistId: Long? = null,
        mixOverride: Boolean = false,
    ): Boolean =
        startInternal(
            tracks,
            index,
            order,
            repeat,
            persistMode,
            moodContinuation = false,
            sourcePlaylistId = sourcePlaylistId,
            mixOverride = mixOverride,
        )

    fun startWithMoodContinuation(
        tracks: List<Track>,
        index: Int = 0,
        persistMode: Boolean = false,
        sourcePlaylistId: Long? = null,
        mixOverride: Boolean = false,
    ): Boolean =
        startInternal(
            tracks,
            index,
            PlaybackOrder.ORDERED,
            Player.REPEAT_MODE_OFF,
            persistMode,
            moodContinuation = true,
            sourcePlaylistId = sourcePlaylistId,
            mixOverride = mixOverride,
        )

    private fun startInternal(
        tracks: List<Track>,
        index: Int,
        order: PlaybackOrder,
        repeat: Int,
        persistMode: Boolean,
        moodContinuation: Boolean,
        sourcePlaylistId: Long? = null,
        mixOverride: Boolean = false,
    ): Boolean {
        if (app.startupError.value.isNotEmpty()) return false
        if (blockedByCleanup()) return false
        if (index !in tracks.indices) return false
        ensureMoodObservers()
        moodPendingStart?.cancel()
        moodPendingStart = null
        cancelPendingStart()
        resetMoodQueueState()
        if (restoring) {
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    restoringJob?.join()
                    val self = currentCoroutineContext()[Job]
                    if (moodContinuation) {
                        if (moodPendingStart === self) moodPendingStart = null
                    } else if (pendingStart === self) {
                        pendingStart = null
                    }
                    if (!scope.isActive) return@launch
                    if (moodContinuation) {
                        startWithMoodContinuation(
                            tracks,
                            index,
                            persistMode,
                            sourcePlaylistId,
                            mixOverride,
                        )
                    } else {
                        start(
                            tracks,
                            index,
                            order,
                            repeat,
                            persistMode,
                            sourcePlaylistId,
                            mixOverride,
                        )
                    }
                }
            if (moodContinuation) {
                moodPendingStart = job
                prepareForcedMoodContinuation()
            } else {
                pendingStart = job
            }
            job.start()
            return true
        }
        cancelCrossfadeTransition()
        savePosition()
        app.recordLastMusic()
        generation++
        restoring = false
        ids = tracks.map { it.id }
        val state = app.library.state.value
        val resolvedSourcePlaylistId =
            if (app.isLibraryReady()) {
                sourcePlaylistId?.takeIf { id -> state.playlists.any { it.id == id } }
            } else {
                sourcePlaylistId
            }
        sourcePlaylistIdState.value = resolvedSourcePlaylistId
        mixOverrideState.value = mixOverride
        syncMixContextBaseline()
        val desiredMode = PlaybackMode(order, normalizedRepeat(order, repeat))
        if (persistMode) {
            transientMode = null
            if (
                desiredMode != savedMode ||
                    !app.getSharedPreferences("playback_mode").contains("order")
            ) {
                app.persistPlaybackMode(desiredMode)
                gainResolver.invalidate()
            }
        } else {
            transientMode = desiredMode
        }
        resetOrder(index)
        lastPrefetchKey = null
        window()
        applyFallbackTrackGain()
        ids.getOrNull(current)?.let { app.requestTrackLoudness(it) }
        prefetchUpcomingAnalysis()
        moodInternalStart = true
        try {
            exo.prepare()
            exo.play()
        } finally {
            moodInternalStart = false
        }
        ensurePositionSaveLoop()
        changed()
        if (moodContinuation) {
            prepareForcedMoodContinuation()
            evaluateMoodContinuation()
        } else {
            evaluateMoodContinuation()
        }
        return true
    }

    fun confirmMoodContinuation() {
        handler.removeCallbacks(moodCheck)
        if (effectiveMoodMode() == MoodContinuationMode.OFF) {
            dismissMoodPrompt()
            return
        }
        moodPromptVisible = false
        moodPromptShown = true
        moodCancelled = false
        syncMoodState()
        if (!moodMutationEligible() || !moodNeedsUpcomingTopUp() || moodExhausted) return
        if (moodBusy || moodJob?.isActive == true) {
            val ended = exo.playbackState == Player.STATE_ENDED
            val paused =
                !ended &&
                    !exo.isPlaying &&
                    !exo.playWhenReady &&
                    (moodPaused || exo.playbackState == Player.STATE_READY)
            if (ended || paused) moodPendingUserStart = true
            return
        }
        if (moodCapReached()) {
            moodExhausted = true
            syncMoodState()
            return
        }
        launchMoodGeneration(MoodTrigger.CONFIRM, startWhenEnded = true)
    }

    fun dismissMoodPrompt() {
        handler.removeCallbacks(moodCheck)
        cancelMoodJob()
        moodPromptVisible = false
        moodPromptShown = true
        moodPromptDismissed = true
        if (moodExtensionsApplied == 0) moodActive = false
        syncMoodState()
    }

    fun continueMoodNow() {
        if (!moodMutationEligible() || moodExhausted) return
        if (moodBusy || moodJob?.isActive == true) return
        if (moodCapReached()) {
            moodExhausted = true
            syncMoodState()
            return
        }
        moodCancelled = false
        moodPromptDismissed = false
        moodPromptVisible = false
        moodPromptShown = true
        syncMoodState()
        val wasFinal = moodAtFinalTrack()
        launchMoodGeneration(MoodTrigger.MANUAL, startWhenEnded = wasFinal)
    }

    fun cancelMoodContinuation() {
        handler.removeCallbacks(moodCheck)
        cancelMoodJob()
        moodCancelled = true
        moodPromptVisible = false
        moodActive = false
        syncMoodState()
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

    /**
     * Keeps the engine's native repeat/shuffle subordinate to the queue-managed path. The
     * queue always owns shuffle ordering and REPEAT_ALL path cycling, so the native engine
     * only ever sees REPEAT_MODE_ONE for repeat-one and REPEAT_MODE_OFF otherwise; native
     * shuffle is always disabled. Both are applied unconditionally on every window/mode
     * change so a stale native REPEAT_ALL/shuffle left by a controller cannot loop or
     * reorder the bounded previous/current/next window.
     */
    private fun applyEngineMode() {
        handler.removeCallbacks(clearRepeatEcho)
        handler.removeCallbacks(clearShuffleEcho)
        val previousRepeat =
            runCatching { exo.repeatMode }.getOrDefault(Player.REPEAT_MODE_OFF)
        val previousShuffle =
            runCatching { exo.shuffleModeEnabled }.getOrDefault(false)
        observedRepeatDuringApply = null
        observedShuffleDuringApply = null
        applyingEngineMode = true
        var appliedRepeat = previousRepeat
        try {
            exo.applyPlaybackRepeatMode(mode.repeat)
            appliedRepeat =
                runCatching { exo.repeatMode }.getOrDefault(previousRepeat)
            exo.shuffleModeEnabled = false
        } finally {
            applyingEngineMode = false
        }
        val observedRepeat = observedRepeatDuringApply
        val observedShuffle = observedShuffleDuringApply
        observedRepeatDuringApply = null
        observedShuffleDuringApply = null
        pendingEngineRepeatEcho =
            if (appliedRepeat != previousRepeat && observedRepeat == null) {
                handler.post(clearRepeatEcho)
                appliedRepeat
            } else {
                null
            }
        pendingEngineShuffleEcho =
            if (previousShuffle && observedShuffle == null) {
                handler.post(clearShuffleEcho)
                false
            } else {
                null
            }
    }

    private fun window(preserve: Boolean = false, position: Long? = null) {
        handler.removeCallbacks(slide)
        if (ids.isEmpty()) {
            lastPrefetchKey = null
            app.listeningCache.setWindow(emptyList())
            editing = true
            try {
                applyEngineMode()
                exo.clearMediaItems()
            } finally {
                editing = false
            }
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
            applyEngineMode()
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
        prefetchUpcomingAnalysis()
    }

    /**
     * Gives the preloaded engine its own resolved gain so the overlap does not jump in level.
     *
     * The inactive target is cleared synchronously on every new next item (CF-03), before the
     * async lookup. A completed lookup is [PlaybackGainLookup.Ready] even when the target is a
     * resolved no-op; an empty/not-yet-available path stays [PlaybackGainLookup.NotReady] and
     * can never authorize an overlap (CF-01).
     */
    private fun preloadNextReplayGain(item: MediaItem?, allowPrepared: Boolean = false) {
        if (exo.isExternalMode()) return
        if (crossfadeActive() || (preparedTrueMix && !allowPrepared)) {
            app.platform.logCrossfade(
                "next gain preload deferred (transition busy) id=${item?.mediaId} " +
                    "prepared=$preparedTrueMix"
            )
            return
        }
        requestMixAnalyses(exo.currentMediaItem?.mediaId, item?.mediaId)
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
        if (
            mode.repeat != Player.REPEAT_MODE_ONE &&
                effectiveCrossfadeSeconds() > 0
        )
            app.requestCrossfadeEnvelope(item.mediaId)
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

    private fun applyReadyTrackGain(
        lookup: PlaybackGainLookup.Ready,
        immediate: Boolean = false,
    ) {
        if (measuredGainPlayback) applyMeasuredCurrentGain(lookup.target.gainDb, immediate)
        else exo.setTrackReplayGain(lookup.replayGain?.gainDb, lookup.replayGain?.peak)
    }

    private fun applyCachedTrackGain(immediate: Boolean = false) {
        if (measuredGainPlayback) applyMeasuredCurrentGain(nextGain.target?.gainDb, immediate)
        else exo.setTrackReplayGain(nextGain.info?.gainDb, nextGain.info?.peak)
    }

    private fun clearTrackGain() {
        if (measuredGainPlayback) {
            currentGainId = null
            currentGainDb = null
            exo.setTrackGain(null)
        } else {
            exo.setTrackReplayGain(null, null)
        }
    }

    private fun normalizedGainDb(gainDb: Float?): Float =
        normalizationTargetGainDb(gainDb, app.loudnessSettings().preampDb)

    /**
     * Applies a resolved gain to the audible item, skipping an identical installed target so a
     * late measurement callback cannot restart a ramp or rewrite the effect. The first
     * automatic transition uses the immediate path when the engine provides one.
     */
    private fun applyMeasuredCurrentGain(gainDb: Float?, immediate: Boolean): Boolean {
        val id = exo.currentMediaItem?.mediaId
        val target = normalizedGainDb(gainDb)
        if (
            id != null &&
                currentGainId == id &&
                currentGainDb?.let { abs(it - target) <= GAIN_TARGET_EPS_DB } == true
        ) {
            app.platform.logCrossfade(
                "current gain unchanged id=$id gain=$target skip (immediate=$immediate)"
            )
            return false
        }
        if (immediate && exo is ImmediateGainPlayer) exo.setTrackGainImmediate(gainDb)
        else exo.setTrackGain(gainDb)
        currentGainId = id
        currentGainDb = target
        return true
    }

    private fun clearNextGain() {
        if (measuredGainPlayback) exo.setNextTrackGain(null)
        else exo.setNextTrackReplayGain(null, null)
    }

    /**
     * Starts the audible item at the policy's defined fallback level instead of 0 dB boost.
     * The fallback is the measured path's concern; legacy/desktop keeps its tag-driven state.
     */
    private fun applyFallbackTrackGain(immediate: Boolean = false) {
        val gain = fallbackGainTarget(app.loudnessSettings()).gainDb
        if (measuredGainPlayback) applyMeasuredCurrentGain(gain, immediate)
        else exo.setTrackReplayGain(null, null) // legacy path stays neutral on the current target
    }

    /** True while a composite owns the engines' level (pre-roll, overlap or handoff). */
    private fun crossfadeActive(): Boolean =
        app.crossfadeState.value != CrossfadeUiState.IDLE || pendingCrossfadeHandoff

    /** True while a composite overlaps, hands off, or has prepared an incoming engine. */
    private fun transitionBusy(): Boolean = crossfadeActive() || preparedTrueMix

    private fun currentMixContext(): MixContext {
        val id = sourcePlaylistIdState.value
        val override = mixOverrideState.value
        val libraryReady = app.isLibraryReady()
        if (id == null) return MixContext(null, false, false, override, libraryReady)
        val playlist = app.library.state.value.playlists.firstOrNull { it.id == id }
        return MixContext(
            id,
            playlist != null,
            playlist?.mixEnabled == true,
            override,
            libraryReady = libraryReady,
        )
    }

    /**
     * True when the queue explicitly overrides to Mix (Smart DJ) or when the queue's source
     * playlist still exists and has Mix enabled.
     */
    fun isMixQueueActive(): Boolean = currentMixContext().mixActive

    private fun effectiveCrossfadeSeconds(): Int {
        val configured = allowedCrossfadeSeconds(app.crossfadeSeconds.value)
        if (!isMixQueueActive()) return configured
        return if (configured <= 0) DEFAULT_MIX_CROSSFADE_SECONDS else configured
    }

    private fun queueIdAt(pathPosition: Int): String? =
        path.getOrNull(pathPosition)?.let { ids.getOrNull(it) }

    private fun prefetchPlayableId(id: String?): String? {
        if (id.isNullOrBlank()) return null
        if (AutoRecommendations.isRadio(id) || AutoPodcasts.isPodcastMediaId(id)) return null
        val track = app.track(id) ?: return null
        if (!track.local && !track.available) return null
        return id
    }

    /**
     * Warms normalization, adaptive crossfade and true-mix analysis for the current track and the
     * next [ANALYSIS_LOOKAHEAD_TRACKS] upcoming playable tracks. All requests are fire-and-forget
     * and idempotent in [SpotygramApp]; [lastPrefetchKey] suppresses duplicate work per event.
     */
    private fun prefetchUpcomingAnalysis() {
        if (closed) return
        if (exo.isExternalMode()) {
            lastPrefetchKey = null
            return
        }
        if (ids.isEmpty() || path.isEmpty() || cursor !in path.indices || current !in ids.indices) {
            lastPrefetchKey = null
            return
        }
        val currentId = prefetchPlayableId(ids.getOrNull(current))
        val upcoming = ArrayList<String>(ANALYSIS_LOOKAHEAD_TRACKS)
        val seen = HashSet<String>()
        if (currentId != null) seen.add(currentId)
        val endExclusive =
            if (mode.random) {
                path.size
            } else {
                val cycleStart = (cursor / ids.size) * ids.size
                minOf(path.size, cycleStart + ids.size)
            }
        var position = cursor + 1
        while (position < endExclusive && upcoming.size < ANALYSIS_LOOKAHEAD_TRACKS) {
            val id = prefetchPlayableId(queueIdAt(position))
            if (id != null && seen.add(id)) upcoming += id
            position++
        }
        val mix = isMixQueueActive()
        val fade = effectiveCrossfadeSeconds()
        val loudnessMode = app.loudnessSettings().mode
        val repeatOne = mode.repeat == Player.REPEAT_MODE_ONE
        val currentAvailability =
            currentId?.let { id -> "$id@${app.loudnessAvailabilityKey(id)}" }.orEmpty()
        val upcomingAvailability =
            upcoming.joinToString(",") { id -> "$id@${app.loudnessAvailabilityKey(id)}" }
        val key =
            buildString {
                append(currentId.orEmpty())
                append('|')
                append(upcoming.joinToString(","))
                append('|')
                append(currentAvailability)
                append('|')
                append(upcomingAvailability)
                append('|')
                append(fade)
                append('|')
                append(if (mix) 1 else 0)
                append('|')
                append(loudnessMode.name)
                append('|')
                append(if (repeatOne) 1 else 0)
            }
        if (key == lastPrefetchKey) return
        lastPrefetchKey = key
        // Envelopes claim the shared loudness decode with requireEnvelope=true, so request
        // them before plain loudness warming; the following loudness requests then no-op
        // while those tracks are in flight or reuse the saved records.
        if (fade > 0 && !repeatOne) {
            for (id in upcoming.take(2)) app.requestCrossfadeEnvelope(id)
        }
        if (currentId != null) app.requestTrackLoudness(currentId)
        for (id in upcoming) app.requestTrackLoudness(id)
        if (mix && !repeatOne) {
            val mixIds = LinkedHashSet<String>()
            if (currentId != null) mixIds += currentId
            mixIds += upcoming.take(3)
            for (id in mixIds) app.requestMixAnalysis(id)
        }
    }

    private fun syncMixContextBaseline() {
        lastMixContext = currentMixContext()
    }

    private fun handleMixContext(context: MixContext) {
        val previous = lastMixContext
        if (previous == null) {
            lastMixContext = context
            if (context.libraryReady && context.playlistId != null && !context.exists) {
                handleMissingSourcePlaylist(context.mixActive, context.mixActive)
            }
            return
        }
        if (previous == context) return
        lastMixContext = context
        if (previous.playlistId != context.playlistId) {
            if (context.libraryReady && context.playlistId != null && !context.exists) {
                handleMissingSourcePlaylist(previous.mixActive, context.mixActive)
            }
            return
        }
        if (context.playlistId == null) {
            if (previous.mixActive != context.mixActive) handleMixToggled(context.mixActive)
            return
        }
        if (!context.exists) {
            // While the library is still loading an unknown playlist is deferred, not dropped.
            if (context.libraryReady) {
                handleMissingSourcePlaylist(previous.mixActive, context.mixActive)
            }
            return
        }
        if (previous.mixActive != context.mixActive) handleMixToggled(context.mixActive)
    }

    private fun handleMixToggled(mixEnabled: Boolean) {
        lastPrefetchKey = null
        cancelCrossfadeTransition()
        if (mixEnabled) {
            requestMixAnalyses(exo.currentMediaItem?.mediaId, nextQueueItem()?.mediaId)
        }
        prefetchUpcomingAnalysis()
        app.queueRevision.value++
        if (exo.isPlaying) scheduleCrossfade(exo.duration)
    }

    private fun handleMissingSourcePlaylist(
        mixActiveBefore: Boolean,
        mixActiveAfter: Boolean,
    ) {
        if (closed || sourcePlaylistIdState.value == null) return
        sourcePlaylistIdState.value = null
        syncMixContextBaseline()
        lastPrefetchKey = null
        if (mixActiveBefore != mixActiveAfter) {
            cancelCrossfadeTransition()
            if (mixActiveAfter) {
                requestMixAnalyses(exo.currentMediaItem?.mediaId, nextQueueItem()?.mediaId)
            }
        }
        prefetchUpcomingAnalysis()
        changed(structural = false)
        if (mixActiveBefore != mixActiveAfter && exo.isPlaying) scheduleCrossfade(exo.duration)
    }

    /** Requests cached/background mix analyses only while a Mix queue is active. */
    private fun requestMixAnalyses(outgoingId: String?, incomingId: String?) {
        if (mode.repeat == Player.REPEAT_MODE_ONE) return
        if (effectiveCrossfadeSeconds() <= 0) return
        if (!isMixQueueActive()) return
        outgoingId?.takeIf { it.isNotBlank() }?.let { app.requestMixAnalysis(it) }
        incomingId
            ?.takeIf { it.isNotBlank() && it != outgoingId }
            ?.let { app.requestMixAnalysis(it) }
    }

    /** Re-resolves the audible item after a loudness settings change without blocking. */
    private fun reapplyCurrentGain() {
        if (exo.isExternalMode()) return
        // Mid-fade the incoming engine's target must not be overwritten; the next
        // transition/handoff re-resolves from the freshly invalidated record.
        if (transitionBusy()) {
            gainResolver.invalidate()
            deferredGainRefresh = true
            app.platform.logCrossfade("reapply gain deferred (transition busy)")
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
        prefetchUpcomingAnalysis()
        gainResolver.invalidate()
        // The active composite owns the incoming engine's level; let the next
        // transition/handoff re-resolve from the fresh record instead of clearing it.
        if (transitionBusy()) {
            deferredGainRefresh = true
            app.platform.logCrossfade("file ready id=$fileId; gain refresh deferred (transition)")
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
     * re-resolve the audible and preloaded items without touching the queue. When [trackId]
     * is known, an unrelated upcoming track only warms prefetch and never touches the current
     * or preloaded target; a null id keeps the original broad refresh for callers/tests.
     */
    fun onGainDataChanged(trackId: String? = null) {
        if (exo.isExternalMode()) return
        val currentId = exo.currentMediaItem?.mediaId
        val nextId = nextQueueItem()?.mediaId
        if (trackId != null && trackId != currentId && trackId != nextId) {
            app.platform.logCrossfade(
                "gain data changed id=$trackId unrelated (current=$currentId next=$nextId); ignored"
            )
            return
        }
        prefetchUpcomingAnalysis()
        gainResolver.invalidate()
        if (transitionBusy()) {
            deferredGainRefresh = true
            app.platform.logCrossfade(
                "gain data changed id=${trackId ?: "all"}; refresh deferred (transition busy)"
            )
            return
        }
        if (trackId == null || trackId == currentId) reapplyCurrentGain()
        if (trackId == null || trackId == nextId) preloadNextReplayGain(nextQueueItem())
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
        if (handoff) {
            // The incoming engine already holds the preloaded target. Never apply an
            // intermediate fallback to it: either keep that target or resolve the deferred
            // refresh once and apply the resolved target directly.
            nextReplayGainJob?.cancel()
            nextReplayGainJob = null
            nextGain = NextGainTarget.NONE
            if (!forceRefresh) {
                app.platform.logCrossfade(
                    "apply gain skipped id=$id (handoff kept=${currentGainDb})"
                )
                return
            }
            deferredGainRefresh = false
            exo.setGainEnabled(app.loudnessSettings().mode != LoudnessMode.OFF)
            app.platform.logCrossfade(
                "apply gain handoff refresh id=$id installed=${currentGainDb}"
            )
            val version = gainSettingsVersion
            val albumMode = applyAlbumMode()
            replayGainJob =
                scope.launch {
                    when (
                        val lookup =
                            withContext(Dispatchers.IO) { gainResolver.load(id, albumMode) }
                    ) {
                        is PlaybackGainLookup.Ready -> {
                            if (version != gainSettingsVersion) return@launch
                            if (exo.currentMediaItem?.mediaId != id) return@launch
                            if (lookup.pending) {
                                app.requestTrackLoudness(id)
                                if (measuredGainPlayback) {
                                    app.platform.logCrossfade(
                                        "apply gain handoff pending id=$id " +
                                            "kept=${currentGainDb}"
                                    )
                                    return@launch
                                }
                            }
                            applyReadyTrackGain(lookup, immediate = true)
                            app.platform.logCrossfade(
                                "apply gain handoff resolved id=$id " +
                                    "gain=${lookup.target.gainDb} " +
                                    "source=${lookup.target.source} pending=${lookup.pending}"
                            )
                        }
                        PlaybackGainLookup.NotReady -> {
                            if (version != gainSettingsVersion) return@launch
                            if (exo.currentMediaItem?.mediaId != id) return@launch
                            app.requestTrackLoudness(id)
                            if (!measuredGainPlayback) applyFallbackTrackGain()
                            app.platform.logCrossfade(
                                "apply gain handoff not ready id=$id kept=${currentGainDb}"
                            )
                        }
                    }
                }
            return
        }
        if (forceRefresh) {
            // A settings/file/measurement refresh was deferred while the composite owned the
            // engines. Drop the stale preloaded target so the item resolves with the new one.
            deferredGainRefresh = false
            nextReplayGainJob?.cancel()
            nextReplayGainJob = null
            nextGain = NextGainTarget.NONE
            exo.setGainEnabled(app.loudnessSettings().mode != LoudnessMode.OFF)
        }
        if (!forceRefresh && nextGain.matches(id)) {
            val target = nextGain.target
            applyCachedTrackGain(immediate = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            app.platform.logCrossfade(
                "apply gain cached id=$id gain=${target?.gainDb ?: nextGain.info?.gainDb} " +
                    "source=${target?.source} peak=${nextGain.info?.peak} reason=$reason"
            )
            nextGain = NextGainTarget.NONE
            return
        }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            // No target was resolved before the normal advance. Start at the defined fallback
            // instead of ramping from the outgoing target; the async lookup below may still
            // upgrade it while current.
            applyFallbackTrackGain(immediate = true)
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
        preparedTrueMix = false
        pendingCrossfadeHandoff = false
        pendingHandoffGainId = null
        pendingHandoffGainDb = null
        exo.cancelCrossfade()
        // A cancelled transition must not reuse a target resolved for an older decision.
        gainResolver.invalidate()
        app.crossfadeState.value = CrossfadeUiState.IDLE
        requestMoodCheck()
        // The engines are ours again; apply any refresh that was deferred during the fade.
        // onGainDataChanged never calls back into this method, so this cannot recurse.
        if (deferredGainRefresh) {
            deferredGainRefresh = false
            onGainDataChanged()
        }
    }

    private fun syncMoodState() {
        moodState.value =
            MoodContinuationState(
                promptVisible = moodPromptVisible,
                appendedCount = moodAppendedTotal,
                continuationActive = moodActive,
                busy = moodBusy,
                exhausted = moodExhausted,
            )
    }

    private fun cancelMoodJob() {
        moodJob?.cancel()
        moodJob = null
        moodToken++
        moodBusy = false
        moodPendingUserStart = false
    }

    private fun resetMoodQueueState() {
        handler.removeCallbacks(moodCheck)
        cancelMoodJob()
        lastPrefetchKey = null
        moodForced = false
        moodCancelled = false
        moodPromptShown = false
        moodPromptDismissed = false
        moodPromptVisible = false
        moodExhausted = false
        moodExtensionsApplied = 0
        moodAppendedTotal = 0
        moodAnchorIds = emptyList()
        moodActive = false
        moodPendingCheck = false
        moodPaused = false
        syncMoodState()
    }

    private fun prepareForcedMoodContinuation() {
        handler.removeCallbacks(moodCheck)
        cancelMoodJob()
        moodForced = true
        moodCancelled = false
        moodPromptShown = false
        moodPromptDismissed = false
        moodPromptVisible = false
        moodExhausted = false
        moodExtensionsApplied = 0
        moodAppendedTotal = 0
        moodAnchorIds = emptyList()
        moodActive = false
        moodPendingCheck = false
        moodPaused = false
        syncMoodState()
    }

    private fun interruptMoodContinuation(
        resetPrompt: Boolean = true,
        clearActive: Boolean = true,
        markCancelled: Boolean = false,
        resetSuppression: Boolean = false,
    ) {
        handler.removeCallbacks(moodCheck)
        cancelMoodJob()
        if (resetSuppression) {
            moodCancelled = false
            moodPromptDismissed = false
            moodExhausted = false
            moodPromptShown = false
        }
        if (markCancelled) moodCancelled = true
        moodPromptVisible = false
        if (resetPrompt) moodPromptShown = false
        if (clearActive) moodActive = false
        moodPaused = false
        syncMoodState()
    }

    private fun pauseMoodContinuation() {
        handler.removeCallbacks(moodCheck)
        cancelMoodJob()
        moodPromptVisible = false
        moodPromptShown = false
        moodActive = false
        moodPaused = true
        syncMoodState()
    }

    private fun failMoodGeneration() {
        moodActive = false
        moodPromptVisible = false
        moodPromptShown = false
        moodExhausted = false
        moodPendingUserStart = false
        syncMoodState()
    }

    private fun ensureMoodObservers() {
        if (closed) return
        if (moodModeJob?.isActive != true) {
            val initialMode = app.moodContinuationMode.value
            moodModeJob =
                scope.launch {
                    var previous = initialMode
                    app.moodContinuationMode.collect { mode ->
                        if (mode == previous) return@collect
                        previous = mode
                        handleMoodModeChanged(mode)
                    }
                }
        }
        if (moodSettingsJob?.isActive != true) {
            val initialHideDuplicates = app.hideDuplicates.value
            moodSettingsJob =
                scope.launch {
                    var previous = initialHideDuplicates
                    app.hideDuplicates.collect { enabled ->
                        if (enabled == previous) return@collect
                        previous = enabled
                        handleMoodSettingsChanged()
                    }
                }
        }
    }

    private fun cancelMoodObservers() {
        moodModeJob?.cancel()
        moodModeJob = null
        moodSettingsJob?.cancel()
        moodSettingsJob = null
    }

    private fun handleMoodModeChanged(mode: MoodContinuationMode) {
        if (closed || moodForced) return
        handler.removeCallbacks(moodCheck)
        val hadWork = moodBusy || moodJob?.isActive == true
        if (mode == MoodContinuationMode.OFF) {
            cancelMoodJob()
            moodPromptVisible = false
            moodPromptShown = false
            moodActive = false
            moodPendingUserStart = false
            syncMoodState()
            return
        }
        if (hadWork) {
            cancelMoodJob()
            moodActive = false
        }
        moodPromptVisible = false
        moodPromptShown = false
        syncMoodState()
        if (moodCancelled || moodPromptDismissed || moodExhausted) return
        if (hasPendingQueueStart()) return
        if (restoring) {
            moodPendingCheck = true
            return
        }
        if (!moodBaseEligible() || !moodNeedsUpcomingTopUp()) return
        evaluateMoodContinuation()
    }

    private fun handleMoodSettingsChanged() {
        if (closed) return
        interruptMoodContinuation(
            resetPrompt = true,
            clearActive = true,
            resetSuppression = true,
        )
        if (hasPendingQueueStart()) return
        if (restoring) {
            moodPendingCheck = true
            return
        }
        if (moodBaseEligible() && moodNeedsUpcomingTopUp()) requestMoodCheck()
    }

    private fun hasPendingQueueStart(): Boolean =
        pendingStart != null || moodPendingStart != null

    private fun requestMoodCheck() {
        if (closed) return
        if (hasPendingQueueStart()) return
        if (restoring) {
            moodPendingCheck = true
            return
        }
        handler.post(moodCheck)
    }

    private fun moodBaseEligible(): Boolean {
        if (closed || restoring || hasPendingQueueStart()) return false
        if (app.musicCache.state.value.clearing) return false
        if (app.startupError.value.isNotEmpty()) return false
        if (exo.isExternalMode()) return false
        if (ids.isEmpty() || path.isEmpty()) return false
        if (mode.repeat != Player.REPEAT_MODE_OFF) return false
        if (mode.order == PlaybackOrder.RANDOM) return false
        if (path.size != ids.size) return false
        if (cursor !in path.indices) return false
        if (current !in ids.indices) return false
        val seen = HashSet<Int>(path.size)
        for (index in path) {
            if (index !in ids.indices || !seen.add(index)) return false
        }
        return true
    }

    private fun moodMutationEligible(): Boolean = moodBaseEligible() && !crossfadeActive()

    private fun moodNeedsUpcomingTopUp(): Boolean =
        cursor in path.indices &&
            path.lastIndex - cursor < MOOD_MIN_UPCOMING_TRACKS

    private fun moodAtFinalTrack(): Boolean =
        cursor == path.lastIndex && nextQueueItem() == null

    private fun moodCapReached(): Boolean =
        moodExtensionsApplied >= MOOD_MAX_EXTENSIONS ||
            moodAppendedTotal >= MOOD_MAX_APPENDED_TRACKS

    private fun effectiveMoodMode(): MoodContinuationMode =
        if (moodForced) MoodContinuationMode.ALWAYS else app.moodContinuationMode.value

    private fun evaluateMoodContinuation() {
        if (!moodBaseEligible()) return
        if (moodCancelled || moodPromptDismissed || moodExhausted) return
        if (moodBusy || moodJob?.isActive == true) return
        if (!moodNeedsUpcomingTopUp()) return
        val mode = effectiveMoodMode()
        if (mode == MoodContinuationMode.OFF) {
            if (moodPromptVisible) {
                moodPromptVisible = false
                syncMoodState()
            }
            return
        }
        if (moodCapReached()) {
            moodExhausted = true
            syncMoodState()
            return
        }
        val ended = exo.playbackState == Player.STATE_ENDED
        val paused = !ended && moodPaused && !exo.isPlaying && !exo.playWhenReady
        if (paused) return
        if (mode == MoodContinuationMode.PROMPT) {
            if (!moodPromptShown && !moodPromptVisible) {
                moodPromptShown = true
                moodPromptVisible = true
                syncMoodState()
            }
            return
        }
        if (crossfadeActive()) return
        launchMoodGeneration(MoodTrigger.AUTO, startWhenEnded = false)
    }

    private fun moodResultStillValid(
        trigger: MoodTrigger,
        snapshotIds: List<String>,
        snapshotPath: List<Int>,
        snapshotCursor: Int,
    ): Boolean {
        if (closed || restoring || moodCancelled) return false
        if (exo.isExternalMode()) return false
        if (app.musicCache.state.value.clearing) return false
        if (app.startupError.value.isNotEmpty()) return false
        if (ids != snapshotIds || path != snapshotPath || cursor != snapshotCursor) return false
        if (crossfadeActive()) return false
        if (trigger == MoodTrigger.AUTO && !moodForced &&
            app.moodContinuationMode.value != MoodContinuationMode.ALWAYS
        )
            return false
        return true
    }

    private fun moodSeedTracks(
        state: LibraryState,
        snapshotIds: List<String>,
        snapshotPath: List<Int>,
        snapshotCursor: Int,
    ): List<Track> {
        if (moodAnchorIds.isNotEmpty()) {
            val resolved = ArrayList<Track>(MOOD_SEED_TRACKS)
            var missing = false
            for (id in moodAnchorIds) {
                val track = state.byId[id] ?: app.track(id)
                if (track == null) {
                    missing = true
                    break
                }
                if (resolved.size < MOOD_SEED_TRACKS) resolved += track
            }
            if (!missing && resolved.isNotEmpty()) return resolved
        }
        val seeds = ArrayList<Track>(MOOD_SEED_TRACKS)
        val seenSeeds = HashSet<String>()
        var pathIndex = snapshotCursor.coerceIn(0, snapshotPath.lastIndex)
        while (pathIndex >= 0 && seeds.size < MOOD_SEED_TRACKS) {
            val trackIndex = snapshotPath.getOrNull(pathIndex)
            val trackId = trackIndex?.let { snapshotIds.getOrNull(it) }
            val track = trackId?.let { state.byId[it] ?: app.track(it) }
            if (track != null && seenSeeds.add(track.id)) seeds += track
            pathIndex--
        }
        moodAnchorIds = seeds.map { it.id }
        return seeds
    }

    private fun launchMoodGeneration(trigger: MoodTrigger, startWhenEnded: Boolean) {
        if (!moodMutationEligible() || closed || restoring) return
        if (moodBusy || moodJob?.isActive == true || moodExhausted) return
        if (moodCapReached()) {
            moodExhausted = true
            syncMoodState()
            return
        }
        val launchWasFinal = moodAtFinalTrack()
        if (trigger != MoodTrigger.MANUAL && !moodNeedsUpcomingTopUp()) return
        val state = app.library.state.value
        val snapshotIds = ids
        val snapshotPath = path
        val snapshotCursor = cursor
        val seedTracks = moodSeedTracks(state, snapshotIds, snapshotPath, snapshotCursor)
        val excludedIds = snapshotIds.toSet()
        val options =
            MoodContinuationOptions(
                limit = MOOD_CONTINUATION_LIMIT,
                maxPerArtist = MOOD_MAX_PER_ARTIST,
                hideDuplicates = app.hideDuplicates.value,
            )
        val token = ++moodToken
        moodBusy = true
        moodActive = true
        moodPromptVisible = false
        moodJob?.cancel()
        syncMoodState()
        moodJob =
            scope.launch {
                var recheck = false
                try {
                    val result =
                        withContext(Dispatchers.Default) {
                            SmartMix.continueMood(
                                state = state,
                                seeds = seedTracks,
                                excludedIds = excludedIds,
                                options = options,
                            )
                        }
                    if (moodToken != token) return@launch
                    if (
                        !moodResultStillValid(
                            trigger,
                            snapshotIds,
                            snapshotPath,
                            snapshotCursor,
                        )
                    ) {
                        moodActive = false
                        syncMoodState()
                        recheck = true
                        return@launch
                    }
                    val extensionIds = result.tracks.map { it.id }
                    if (extensionIds.isEmpty()) {
                        moodExhausted = true
                        moodActive = false
                        return@launch
                    }
                    val remaining = MOOD_MAX_APPENDED_TRACKS - moodAppendedTotal
                    if (remaining <= 0) {
                        moodExhausted = true
                        moodActive = false
                        return@launch
                    }
                    val selectedIds =
                        if (extensionIds.size > remaining) extensionIds.take(remaining)
                        else extensionIds
                    val append = appendMoodContinuation(ids, path, selectedIds)
                    if (append == null) {
                        failMoodGeneration()
                        return@launch
                    }
                    ids = append.ids
                    path = append.path
                    moodExtensionsApplied++
                    moodAppendedTotal += selectedIds.size
                    moodActive = true
                    moodPromptVisible = false
                    moodExhausted =
                        moodExhausted ||
                            result.exhausted ||
                            selectedIds.size < extensionIds.size ||
                            moodCapReached()
                    window(preserve = true)
                    changed()
                    prefetchUpcomingAnalysis()
                    syncMoodState()
                    recheck = !moodExhausted && moodNeedsUpcomingTopUp()
                    val ended = exo.playbackState == Player.STATE_ENDED
                    val pausedAtFinal =
                        !ended &&
                            launchWasFinal &&
                            !exo.isPlaying &&
                            !exo.playWhenReady &&
                            (moodPaused || exo.playbackState == Player.STATE_READY)
                    val shouldStart =
                        launchWasFinal &&
                            when {
                                moodPendingUserStart -> ended || pausedAtFinal
                                trigger == MoodTrigger.AUTO ->
                                    ended && exo.playWhenReady && sleepUntilState.value <= 0L
                                else -> startWhenEnded && (ended || pausedAtFinal)
                            }
                    moodPendingUserStart = false
                    if (shouldStart) {
                        selectTrack(append.appendedIndices.first(), structural = true)
                    } else if (exo.isPlaying) {
                        scheduleCrossfade(exo.duration)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (moodToken == token) failMoodGeneration()
                } finally {
                    if (moodToken == token) {
                        moodJob = null
                        moodBusy = false
                        syncMoodState()
                        if (recheck && !closed) requestMoodCheck()
                    }
                }
            }
    }

    private fun selectTrack(index: Int, structural: Boolean = false) {
        if (index !in ids.indices) return
        moodPaused = false
        cancelCrossfadeTransition()
        savePosition()
        if (mode.random) resetOrder(index)
        else {
            val start = cursor / ids.size * ids.size
            val end = (start + ids.size).coerceAtMost(path.size)
            val offset = path.subList(start, end).indexOf(index)
            if (offset < 0) return
            cursor = offset + start
        }
        moodInternalStart = true
        try {
            window()
            exo.prepare()
            exo.play()
        } finally {
            moodInternalStart = false
        }
        ensurePositionSaveLoop()
        changed(structural)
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
        val effectiveFadeSeconds = effectiveCrossfadeSeconds()
        val configuredFadeMs = effectiveFadeSeconds * 1000L
        if (effectiveFadeSeconds <= 0) {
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
        val nextEnvelopeItem = nextQueueItem()
        // Warm the mix cache on every scheduling path (including while a job is already
        // waiting); SpotygramApp collapses duplicate in-flight requests and no-ops when off.
        requestMixAnalyses(id, nextEnvelopeItem?.mediaId)
        // The pending job already owns this decision; logging every progress tick would be noise.
        if (key == crossfadeStartKey) return
        app.requestCrossfadeEnvelope(id)
        nextEnvelopeItem?.let { app.requestCrossfadeEnvelope(it.mediaId) }
        val outgoingSummary = app.cachedCrossfadeEnvelope(id)
        val incomingSummary = nextEnvelopeItem?.let { app.cachedCrossfadeEnvelope(it.mediaId) }
        val mixActiveAtStart = isMixQueueActive()
        val outgoingMix = if (mixActiveAtStart) app.cachedMixAnalysis(id) else null
        val incomingMix =
            if (mixActiveAtStart) nextEnvelopeItem?.let { app.cachedMixAnalysis(it.mediaId) }
            else null
        var lastPreparedPlan: MixTransitionPlan? = null
        var lastPreparedSpeed: Float? = null
        var lastFailedPlan: MixTransitionPlan? = null
        var lastFailedSpeed: Float? = null
        fun prepareTrueMixOnce(plan: MixTransitionPlan): Boolean {
            if (crossfadeActive()) return false
            val speed = exo.playbackParameters.speed
            if (lastPreparedPlan == plan && lastPreparedSpeed == speed) return true
            if (lastFailedPlan == plan && lastFailedSpeed == speed) return false
            return if (exo.prepareTrueMix(plan)) {
                preparedTrueMix = true
                lastPreparedPlan = plan
                lastPreparedSpeed = speed
                lastFailedPlan = null
                lastFailedSpeed = null
                true
            } else {
                preparedTrueMix = false
                lastFailedPlan = plan
                lastFailedSpeed = speed
                false
            }
        }
        fun logTrueMix(stage: String, nextId: String?, target: CrossfadeTransitionTarget) {
            val plan = target.plan ?: return
            app.platform.logCrossfade(
                "true mix $stage outgoing=$id next=$nextId kind=trueMix fallbackReason=none " +
                    "bpm=${target.outgoingBpm}/${target.incomingBpm} " +
                    "confidence=${target.outgoingConfidence}/${target.incomingConfidence} " +
                    "planConfidence=${plan.confidence} phraseAligned=${plan.phraseAligned} " +
                    "beats=${plan.beats} fadeMs=${plan.fadeDurationMs} " +
                    "outgoingStart=${plan.outgoingStartMs} incomingStart=${plan.incomingStartMs} " +
                    "ratio=${plan.incomingTempoRatio} delay=${target.delayMs}"
            )
        }
        fun resolveTarget(
            nextId: String,
            liveDurationMs: Long,
            positionMs: Long,
            speed: Float,
        ): CrossfadeTransitionTarget {
            app.requestCrossfadeEnvelope(id)
            app.requestCrossfadeEnvelope(nextId)
            val mixActive = isMixQueueActive()
            requestMixAnalyses(id, nextId)
            return resolveCrossfadeTransition(
                configuredFadeMs = configuredFadeMs,
                durationMs = liveDurationMs,
                positionMs = positionMs,
                speed = speed,
                mixActive = mixActive,
                maxTempoPercent = app.automixMaxTempoPercent.value,
                outgoingMix = if (mixActive) app.cachedMixAnalysis(id) else null,
                incomingMix = if (mixActive) app.cachedMixAnalysis(nextId) else null,
                outgoingEnvelope = app.cachedCrossfadeEnvelope(id),
                incomingEnvelope = app.cachedCrossfadeEnvelope(nextId),
                prepareTrueMix = ::prepareTrueMixOnce,
            )
        }
        val initialTarget =
            resolveCrossfadeTransition(
                configuredFadeMs = configuredFadeMs,
                durationMs = durationMs,
                positionMs = exo.currentPosition,
                speed = exo.playbackParameters.speed,
                mixActive = mixActiveAtStart,
                maxTempoPercent = app.automixMaxTempoPercent.value,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
                outgoingEnvelope = outgoingSummary,
                incomingEnvelope = incomingSummary,
                prepareTrueMix = ::prepareTrueMixOnce,
            )
        val initialFadeMs = initialTarget.fadeMs
        val delayMs = initialTarget.delayMs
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
        val adaptiveLog =
            "adaptive crossfade outgoing=$id next=${nextEnvelopeItem?.mediaId} " +
                "configuredMs=$configuredFadeMs fadeMs=$initialFadeMs " +
                "adaptive=${initialTarget.adaptive} " +
                "outEnvelope=${outgoingSummary != null} inEnvelope=${incomingSummary != null}"
        if (initialTarget.plan != null) {
            logTrueMix("schedule", nextEnvelopeItem?.mediaId, initialTarget)
        } else if (initialTarget.kind == CrossfadeTransitionKind.MIX) {
            app.platform.logCrossfade(
                "$adaptiveLog kind=adaptiveMix trueMix=false " +
                    "bpm=${initialTarget.outgoingBpm}/${initialTarget.incomingBpm} " +
                    "confidence=${initialTarget.outgoingConfidence}/${initialTarget.incomingConfidence} " +
                    "automixFallback=${initialTarget.automixFallbackReason ?: "adaptive"}"
            )
        } else {
            app.platform.logCrossfade(adaptiveLog)
        }
        val pollWindowMs = delayMs.coerceIn(0L, Long.MAX_VALUE / 1_000_000L)
        val mixAnalysisPollDeadlineNs =
            if (pollWindowMs > 0L) System.nanoTime() + pollWindowMs * 1_000_000L else null
        fun mixAnalysisPending(nextId: String?): Boolean =
            !app.mixAnalysisSettled(id) ||
                (nextId != null && nextId != id && !app.mixAnalysisSettled(nextId))
        fun waitingForMixAnalysis(
            target: CrossfadeTransitionTarget,
            nextId: String? = nextEnvelopeItem?.mediaId,
        ): Boolean {
            if (
                target.plan != null ||
                    target.kind != CrossfadeTransitionKind.MIX ||
                    target.automixFallbackReason != "analysis_missing" ||
                    !isMixQueueActive() ||
                    !exo.supportsTrueCrossfade ||
                    !app.platform.supportsMixAnalysis ||
                    !mixAnalysisPending(nextId)
            ) {
                return false
            }
            val deadline = mixAnalysisPollDeadlineNs ?: return false
            return System.nanoTime() - deadline < 0L
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val selfJob = currentCoroutineContext()[Job]
            var nextItem: MediaItem? = null
            var fadeMs = initialFadeMs
            var currentTarget = initialTarget
            var reschedules = 0
            var nextChangeReschedules = 0
            var planNextId: String? =
                if (initialTarget.plan != null) nextEnvelopeItem?.mediaId else null
            var loggedPlan: MixTransitionPlan? = initialTarget.plan
            fun noteTarget(
                target: CrossfadeTransitionTarget,
                nextId: String?,
                stage: String,
            ) {
                val plan = target.plan
                if (plan != null) {
                    if (loggedPlan != plan) {
                        loggedPlan = plan
                        logTrueMix(stage, nextId, target)
                    }
                } else if (loggedPlan != null) {
                    loggedPlan = null
                    app.platform.logCrossfade(
                        "true mix fallback outgoing=$id next=$nextId kind=adaptiveMix " +
                            "trueMix=false bpm=${target.outgoingBpm}/${target.incomingBpm} " +
                            "confidence=${target.outgoingConfidence}/${target.incomingConfidence} " +
                            "reason=${target.automixFallbackReason ?: "adaptive"} " +
                            "fadeMs=${target.fadeMs} delay=${target.delayMs}"
                    )
                }
            }

            fun logGainNotReady(nextId: String) {
                // A timeout means "skip the overlap", never "fade without gain". The
                // composite keeps the normal advance armed, so playback is safe (CF-01).
                // Clearing the key lets a later tick retry the lookup instead of latching.
                app.platform.logCrossfade(
                    "next gain not ready after up to ${CROSSFADE_GAIN_WAIT_MS}ms " +
                        "id=$nextId ready=${nextGain.ready}; " +
                        "skipping overlap (normal advance) reason=gain_not_ready"
                )
            }

            try {
                while (true) {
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
                    val candidate =
                        nextQueueItem()
                            ?: run {
                                skip("no_next", id)
                                crossfadeStartKey = null
                                return@launch
                            }
                    nextItem = candidate
                    // Preload and pre-wait the next gain before any long/residual timing
                    // sleep. Waiting early leaves the timing pass free to recompute the plan
                    // from the live position while still enforcing the CF-01 gate.
                    if (
                        shouldPreloadNextGain(
                            candidate.mediaId,
                            nextGain,
                            nextReplayGainJob?.isActive == true,
                        )
                    ) {
                        preloadNextReplayGain(candidate, allowPrepared = true)
                    }
                    val gainJob = nextReplayGainJob?.takeIf { it.isActive }
                    val needsWait =
                        !crossfadeTargetResolved(candidate.mediaId, nextGain) &&
                            gainJob != null
                    if (needsWait) {
                        withTimeoutOrNull(CROSSFADE_GAIN_WAIT_MS) { gainJob.join() }
                    }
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
                            "next gain wait result id=${candidate.mediaId} " +
                                "resolved=${crossfadeTargetResolved(candidate.mediaId, nextGain)} " +
                                "ready=${nextGain.ready}"
                        )
                    }
                    if (!crossfadeTargetResolved(candidate.mediaId, nextGain)) {
                        logGainNotReady(candidate.mediaId)
                        crossfadeStartKey = null
                        return@launch
                    }
                    val confirmed = nextQueueItem()
                    if (confirmed == null) {
                        skip("no_next", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    if (confirmed.mediaId != candidate.mediaId) {
                        nextItem = confirmed
                        if (nextChangeReschedules < CROSSFADE_MAX_RESCHEDULES) {
                            nextChangeReschedules++
                            continue
                        }
                        skip("next_changed", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    nextItem = confirmed
                    // Always recompute the plan after the gain wait: the wait can consume
                    // real time and analyses/envelopes can arrive while it is in flight.
                    val liveDuration = exo.duration.takeIf { it > 0L } ?: durationMs
                    val resumePosition = exo.currentPosition
                    val savedPlan = currentTarget.plan
                    val savedLateMs =
                        if (savedPlan != null) resumePosition - savedPlan.outgoingStartMs else 0L
                    // Main-dispatcher jitter or a short gain wait can wake slightly past the
                    // beat. Keep a prepared true mix within the scheduler's late allowance
                    // (bounded by the composite's begin check and phase lock) instead of
                    // degrading to fallback for a few milliseconds of delay.
                    val latePlan: MixTransitionPlan? =
                        if (
                            savedPlan != null &&
                                planNextId == confirmed.mediaId &&
                                savedLateMs > CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS &&
                                savedLateMs <= CROSSFADE_SCHEDULER_LATE_ALLOWANCE_MS &&
                                prepareTrueMixOnce(savedPlan)
                        ) {
                            savedPlan
                        } else {
                            null
                        }
                    var target =
                        if (latePlan != null) {
                            currentTarget.copy(
                                plan = latePlan,
                                fadeMs = latePlan.fadeDurationMs,
                                delayMs = 0L,
                                adaptive = false,
                                automixFallbackReason = null,
                                kind = CrossfadeTransitionKind.MIX,
                            )
                        } else {
                            resolveTarget(
                                confirmed.mediaId,
                                liveDuration,
                                resumePosition,
                                exo.playbackParameters.speed,
                            )
                        }
                    noteTarget(target, confirmed.mediaId, "schedule")
                    if (target.delayMs < 0L) {
                        skip("ended", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    planNextId = if (target.plan != null) confirmed.mediaId else null
                    fadeMs = target.fadeMs
                    currentTarget = target

                    val delayNow = target.delayMs
                    if (delayNow <= CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS) {
                        // Wait the remaining residual instead of returning early inside the
                        // tolerance window. Dispatcher jitter after this wait is bounded by the
                        // composite's begin position checks + phase lock.
                        if (delayNow > 0L) delay(delayNow)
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
                        if (!crossfadeTargetResolved(confirmed.mediaId, nextGain)) {
                            logGainNotReady(confirmed.mediaId)
                            crossfadeStartKey = null
                            return@launch
                        }
                        val afterWaitNext = nextQueueItem()
                        if (afterWaitNext?.mediaId != confirmed.mediaId) {
                            if (nextChangeReschedules < CROSSFADE_MAX_RESCHEDULES) {
                                nextChangeReschedules++
                                continue
                            }
                            skip("next_changed", id)
                            crossfadeStartKey = null
                            return@launch
                        }
                        break
                    }
                    if (waitingForMixAnalysis(target, confirmed.mediaId)) {
                        // Cached analyses arrive asynchronously; wake in bounded steps so a
                        // true-mix plan can replace the adaptive fallback before its start.
                        delay(minOf(delayNow, MIX_ANALYSIS_WAIT_STEP_MS))
                        continue
                    }
                    if (reschedules < CROSSFADE_MAX_RESCHEDULES) {
                        reschedules++
                        // Wake just before the target so the final residual is recomputed from
                        // the live position instead of oversleeping through the beat.
                        delay(
                            (delayNow - CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS)
                                .coerceAtLeast(CROSSFADE_RESIDUAL_SLEEP_MIN_MS)
                        )
                        continue
                    }
                    // Bounded fallback: wait through the start once, revalidate the cheap gates
                    // and accept/recompute the newest decision without another reschedule loop.
                    delay(delayNow)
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
                    val afterBudgetNext = nextQueueItem()
                    if (afterBudgetNext == null) {
                        skip("no_next", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    if (afterBudgetNext.mediaId != confirmed.mediaId) {
                        nextItem = afterBudgetNext
                        if (nextChangeReschedules < CROSSFADE_MAX_RESCHEDULES) {
                            nextChangeReschedules++
                            reschedules = 0
                            continue
                        }
                        skip("next_changed", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    if (!crossfadeTargetResolved(confirmed.mediaId, nextGain)) {
                        logGainNotReady(confirmed.mediaId)
                        crossfadeStartKey = null
                        return@launch
                    }
                    val afterBudgetDuration = exo.duration.takeIf { it > 0L } ?: durationMs
                    val afterBudgetTarget =
                        resolveTarget(
                            confirmed.mediaId,
                            afterBudgetDuration,
                            exo.currentPosition,
                            exo.playbackParameters.speed,
                        )
                    noteTarget(afterBudgetTarget, confirmed.mediaId, "schedule")
                    if (afterBudgetTarget.delayMs < 0L) {
                        skip("ended", id)
                        crossfadeStartKey = null
                        return@launch
                    }
                    planNextId = if (afterBudgetTarget.plan != null) confirmed.mediaId else null
                    target = afterBudgetTarget
                    fadeMs = target.fadeMs
                    currentTarget = target
                    val remainingDelay = target.delayMs
                    if (remainingDelay > 0L) {
                        delay(remainingDelay)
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
                        val afterRemainingNext = nextQueueItem()
                        if (afterRemainingNext == null) {
                            skip("no_next", id)
                            crossfadeStartKey = null
                            return@launch
                        }
                        if (afterRemainingNext.mediaId != confirmed.mediaId) {
                            nextItem = afterRemainingNext
                            if (nextChangeReschedules < CROSSFADE_MAX_RESCHEDULES) {
                                nextChangeReschedules++
                                reschedules = 0
                                continue
                            }
                            skip("next_changed", id)
                            crossfadeStartKey = null
                            return@launch
                        }
                        if (!crossfadeTargetResolved(confirmed.mediaId, nextGain)) {
                            logGainNotReady(confirmed.mediaId)
                            crossfadeStartKey = null
                            return@launch
                        }
                    }
                    break
                }
                currentCoroutineContext().ensureActive()
                val currentNext =
                    nextItem
                        ?: run {
                            skip("no_next", id)
                            crossfadeStartKey = null
                            return@launch
                        }
                val info = nextGain.info
                val target = nextGain.target
                val plan = currentTarget.plan
                if (plan != null) {
                    val actualOutgoingMs = exo.currentPosition
                    val outgoingErrorMs = actualOutgoingMs - plan.outgoingStartMs
                    val outgoingBeatMs =
                        plan.fadeDurationMs.toDouble() / plan.beats.toDouble()
                    val outgoingErrorBeats =
                        if (outgoingBeatMs > 0.0 && outgoingBeatMs.isFinite()) {
                            outgoingErrorMs.toDouble() / outgoingBeatMs
                        } else {
                            0.0
                        }
                    val expectedIncomingMs =
                        plan.incomingStartMs.toDouble() +
                            (actualOutgoingMs - plan.outgoingStartMs).toDouble() *
                                plan.incomingTempoRatio
                    app.platform.logCrossfade(
                        "begin true mix outgoing=$id next=${currentNext.mediaId} " +
                            "kind=trueMix fallbackReason=none " +
                            "bpm=${currentTarget.outgoingBpm}/${currentTarget.incomingBpm} " +
                            "confidence=${currentTarget.outgoingConfidence}/${currentTarget.incomingConfidence} " +
                            "beats=${plan.beats} fadeMs=${plan.fadeDurationMs} " +
                            "outgoingStart=${plan.outgoingStartMs} " +
                            "incomingStart=${plan.incomingStartMs} " +
                            "ratio=${plan.incomingTempoRatio} delay=${currentTarget.delayMs} " +
                            "actualOutgoingMs=$actualOutgoingMs " +
                            "outgoingErrorMs=$outgoingErrorMs " +
                            "outgoingErrorBeats=${fmtMixValue(outgoingErrorBeats)} " +
                            "expectedIncomingAtActualOutgoingMs=${fmtMixValue(expectedIncomingMs)} " +
                            "gain=${target?.gainDb ?: info?.gainDb} " +
                            "source=${target?.source} peak=${info?.peak}"
                    )
                    if (exo.beginTrueMix(plan)) {
                        preparedTrueMix = false
                        return@launch
                    }
                    preparedTrueMix = false
                    app.platform.logCrossfade(
                        "true mix begin rejected outgoing=$id next=${currentNext.mediaId} " +
                            "kind=trueMix fallbackReason=begin_position_or_state " +
                            "bpm=${currentTarget.outgoingBpm}/${currentTarget.incomingBpm} " +
                            "confidence=${currentTarget.outgoingConfidence}/${currentTarget.incomingConfidence} " +
                            "fadeMs=${plan.fadeDurationMs} " +
                            "outgoingStart=${plan.outgoingStartMs} " +
                            "incomingStart=${plan.incomingStartMs} " +
                            "delay=${currentTarget.delayMs} " +
                            "actualOutgoingMs=$actualOutgoingMs " +
                            "outgoingErrorMs=$outgoingErrorMs " +
                            "outgoingErrorBeats=${fmtMixValue(outgoingErrorBeats)} " +
                            "reason=begin_false; falling back to normal advance"
                    )
                    skip("begin_rejected", id)
                    crossfadeStartKey = null
                    return@launch
                }
                val automixFallback =
                    if (currentTarget.kind == CrossfadeTransitionKind.MIX) {
                        currentTarget.automixFallbackReason?.let {
                            "automixFallback=$it "
                        } ?: ""
                    } else {
                        ""
                    }
                if (currentTarget.kind == CrossfadeTransitionKind.MIX) {
                    app.platform.logCrossfade(
                        "begin mix crossfade outgoing=$id next=${currentNext.mediaId} " +
                            "kind=adaptiveMix trueMix=false " +
                            "bpm=${currentTarget.outgoingBpm}/${currentTarget.incomingBpm} " +
                            "confidence=${currentTarget.outgoingConfidence}/${currentTarget.incomingConfidence} " +
                            "fadeMs=$fadeMs configuredMs=$configuredFadeMs " +
                            "adaptive=${currentTarget.adaptive} " +
                            "$automixFallback" +
                            "gain=${target?.gainDb ?: info?.gainDb} source=${target?.source} " +
                            "peak=${info?.peak}"
                    )
                    preparedTrueMix = false
                    if (exo.beginMixCrossfade(fadeMs)) return@launch
                    app.platform.logCrossfade(
                        "begin mix crossfade rejected outgoing=$id " +
                            "next=${currentNext.mediaId} kind=adaptiveMix trueMix=false " +
                            "fallbackReason=begin_position_or_state fadeMs=$fadeMs " +
                            "reason=begin_false; falling back to normal advance"
                    )
                    crossfadeStartKey = null
                    return@launch
                }
                app.platform.logCrossfade(
                    "begin crossfade outgoing=$id next=${currentNext.mediaId} " +
                        "kind=crossfade trueMix=false " +
                        "fadeMs=$fadeMs configuredMs=$configuredFadeMs " +
                        "adaptive=${currentTarget.adaptive} " +
                        "$automixFallback" +
                        "gain=${target?.gainDb ?: info?.gainDb} source=${target?.source} " +
                        "peak=${info?.peak}"
                )
                preparedTrueMix = false
                if (exo.beginCrossfade(fadeMs)) return@launch
                // No true overlap was possible. The composite keeps the normal transition; no
                // fade-out/fade-in is applied.
                skip("begin_rejected", id)
                crossfadeStartKey = null
                return@launch
            } finally {
                if (crossfadeSchedule === selfJob) crossfadeSchedule = null
            }
        }
        crossfadeSchedule = job
        job.start()
    }

    /**
     * Applies a controller-originated repeat/shuffle change as a transient queue mode so the
     * Android Auto controls stay in sync without overwriting the phone's saved preference.
     */
    private fun handleControllerModeChange(
        repeat: Int? = null,
        shuffle: Boolean? = null,
    ) {
        if (closed) return
        if (restoring) {
            if (repeat != null) pendingControllerRepeat = repeat
            if (shuffle != null) pendingControllerShuffle = shuffle
            return
        }
        if (blockedByCleanup()) return
        val currentMode = mode
        val requestedOrder =
            when (shuffle) {
                null -> currentMode.order
                true ->
                    if (currentMode.shuffle) currentMode.order else PlaybackOrder.SHUFFLE
                false -> PlaybackOrder.ORDERED
            }
        val requestedRepeat =
            (repeat ?: currentMode.repeat).coerceIn(
                Player.REPEAT_MODE_OFF,
                Player.REPEAT_MODE_ALL,
            )
        val updated =
            PlaybackMode(requestedOrder, normalizedRepeat(requestedOrder, requestedRepeat))
        if (updated == currentMode) {
            // A controller command can leave the native engine in the raw requested state
            // (for example REPEAT_ALL on a single engine). Reassert the subordinate mapping
            // even when the logical queue mode does not change.
            applyEngineMode()
            return
        }
        val previousOrder = currentMode.order
        val selected = current
        moodForced = false
        interruptMoodContinuation(
            resetPrompt = true,
            clearActive = true,
            resetSuppression = true,
        )
        cancelCrossfadeTransition()
        transientMode = updated
        if (previousOrder != updated.order) resetOrder(selected)
        lastPrefetchKey = null
        window(preserve = true)
        prefetchUpcomingAnalysis()
        changed()
        if (exo.isPlaying) scheduleCrossfade(exo.duration)
        requestMoodCheck()
    }

    private fun applyPendingControllerMode() {
        val repeat = pendingControllerRepeat
        val shuffle = pendingControllerShuffle
        pendingControllerRepeat = null
        pendingControllerShuffle = null
        if (closed || restoring) return
        if (repeat != null || shuffle != null) {
            handleControllerModeChange(repeat = repeat, shuffle = shuffle)
        }
    }

    /** True while the startup restore is still running. */
    fun isRestoring(): Boolean = restoring

    /** True while a start is queued behind startup restore. */
    fun hasPendingStart(): Boolean = hasPendingQueueStart()

    /** Suspends until the initial restore finishes (successfully or after reporting failure). */
    suspend fun awaitRestore() {
        restoringJob?.join()
    }

    /** Suspends until every queued start behind restore has run or been cancelled. */
    suspend fun awaitPendingStart() {
        while (true) {
            val job = pendingStart ?: moodPendingStart ?: return
            if (!job.isActive) {
                if (pendingStart === job) pendingStart = null
                if (moodPendingStart === job) moodPendingStart = null
                return
            }
            job.join()
            if (pendingStart === job) pendingStart = null
            if (moodPendingStart === job) moodPendingStart = null
        }
    }

    /** Suspends until restore and any deferred start have installed their window. */
    suspend fun awaitReady() {
        awaitRestore()
        awaitPendingStart()
    }

    fun setMode(
        order: PlaybackOrder = savedMode.order,
        repeat: Int = savedMode.repeat,
    ) {
        if (blockedByCleanup()) return
        val previousOrder = mode.order
        val hadTransient = transientMode != null
        val updated = PlaybackMode(order, normalizedRepeat(order, repeat))
        if (updated == savedMode && !hadTransient) {
            if (moodForced) {
                moodForced = false
                interruptMoodContinuation(
                    resetPrompt = true,
                    clearActive = true,
                    resetSuppression = true,
                )
                requestMoodCheck()
            }
            return
        }
        moodForced = false
        interruptMoodContinuation(
            resetPrompt = true,
            clearActive = true,
            resetSuppression = true,
        )
        cancelCrossfadeTransition()
        val selected = current
        val reshuffle = previousOrder != updated.order
        transientMode = null
        app.persistPlaybackMode(updated)
        if (reshuffle) resetOrder(selected)
        window(preserve = true)
        onGainDataChanged()
        changed()
        requestMoodCheck()
    }

    fun snapshot(): QueueSnapshot {
        if (mode.random) {
            if (poolIndices.size != ids.size) poolIndices = ids.indices.toList()
            return QueueSnapshot(
                ids,
                poolIndices,
                current,
                path.getOrNull(cursor + 1) ?: -1,
                mixActive = isMixQueueActive(),
            )
        }
        val start = if (ids.isEmpty()) 0 else cursor / ids.size * ids.size
        return QueueSnapshot(
            ids,
            path.subList(start, (start + ids.size).coerceAtMost(path.size)),
            current,
            mixActive = isMixQueueActive(),
        )
    }

    fun select(index: Int) {
        if (blockedByCleanup()) return
        if (index !in ids.indices) return
        interruptMoodContinuation(
            resetPrompt = true,
            clearActive = true,
            resetSuppression = true,
        )
        selectTrack(index)
        evaluateMoodContinuation()
    }

    fun addNext(track: Track) {
        if (blockedByCleanup()) return
        if (ids.isEmpty()) {
            start(listOf(track), 0)
            return
        }
        interruptMoodContinuation(
            resetPrompt = true,
            clearActive = true,
            resetSuppression = true,
        )
        cancelCrossfadeTransition()
        val selected = current
        if (!mode.shuffle) {
            val reverse = mode.order == PlaybackOrder.REVERSED
            ids = ids.toMutableList().apply { add(selected + if (reverse) 0 else 1, track.id) }
            resetOrder(selected + if (reverse) 1 else 0)
            window(preserve = true)
            onGainDataChanged()
            changed()
            requestMoodCheck()
            return
        }
        ids = ids + track.id
        resetOrder(selected)
        if (mode.random) {
            path = path + ids.lastIndex
            window(preserve = true)
            onGainDataChanged()
            changed()
            requestMoodCheck()
            return
        }
        val order = path.toMutableList()
        order.remove(ids.lastIndex)
        order.add(cursor + 1, ids.lastIndex)
        path = order
        window(preserve = true)
        onGainDataChanged()
        changed()
        requestMoodCheck()
    }

    fun remove(index: Int) = removeIndices(setOf(index))

    fun removeTrack(id: String) = removeTracks(listOf(id))

    /**
     * Removes every queue occurrence of [ids] in one structural edit. Current, previous and
     * preloaded items are rebuilt together; an emptied queue is cleared without touching a
     * stale media item.
     */
    fun removeTracks(
        ids: Collection<String>,
        suppressMoodContinuation: Boolean = false,
    ) {
        if (ids.isEmpty()) return
        val targets = ids.toSet()
        val removed = this.ids.indices.filter { this.ids[it] in targets }.toSet()
        if (removed.isEmpty()) return
        removeIndices(removed, requestMood = !suppressMoodContinuation)
    }

    private fun removeIndices(removed: Set<Int>, requestMood: Boolean = true) {
        if (blockedByCleanup()) return
        if (removed.isEmpty()) return
        interruptMoodContinuation(
            resetPrompt = true,
            clearActive = true,
            resetSuppression = true,
            markCancelled = !requestMood,
        )
        cancelCrossfadeTransition()
        cancelPendingStart()
        savePosition()
        val selected = current
        val retained = ids.indices.filter { it !in removed }
        val replacement = path.drop(cursor).firstOrNull { it !in removed } ?: retained.firstOrNull()
        val currentRemoved = selected in removed
        ids = retained.map { ids[it] }
        if (ids.isEmpty()) {
            clear()
            return
        }
        if (currentRemoved) {
            pendingResumeSeekId = null
            observedDuration = 0
        }
        resetOrder(retained.indexOf(if (currentRemoved) replacement else selected).coerceAtLeast(0))
        window(preserve = !currentRemoved)
        onGainDataChanged()
        changed()
        if (requestMood) requestMoodCheck()
    }

    fun moveUp(index: Int) {
        if (blockedByCleanup()) return
        if (mode.shuffle || index !in ids.indices) return
        val neighbor = index + if (mode.order == PlaybackOrder.REVERSED) 1 else -1
        if (neighbor !in ids.indices) return
        interruptMoodContinuation(
            resetPrompt = true,
            clearActive = true,
            resetSuppression = true,
        )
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
        requestMoodCheck()
    }

    fun clear() {
        moodPendingStart?.cancel()
        moodPendingStart = null
        cancelMoodObservers()
        interruptMoodContinuation(clearActive = true, resetPrompt = true, markCancelled = false)
        resetMoodQueueState()
        cancelCrossfadeTransition()
        savePosition()
        cancelPendingStart()
        generation++
        restoring = false
        ids = emptyList()
        path = emptyList()
        poolIndices = emptyList()
        sourcePlaylistIdState.value = null
        mixOverrideState.value = false
        syncMixContextBaseline()
        lastPrefetchKey = null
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
        interruptMoodContinuation(clearActive = true, resetPrompt = true, markCancelled = false)
        lastPrefetchKey = null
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
        lastPrefetchKey = null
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
                    version = version,
                    ids = ids,
                    path = path,
                    cursor = cursor,
                    position =
                        (cleanupPosition ?: exo.currentPosition.coerceAtLeast(0)).let {
                            if (exo.duration > 0 && it >= exo.duration) 0 else it
                        },
                    mode = savedMode,
                    pathMode = mode,
                    progress = progressUpdates.toMap(),
                    sourcePlaylistId = sourcePlaylistIdState.value,
                    mixOverride = mixOverrideState.value,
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
        val restoredRepeat =
            normalizedRepeat(
                restoredOrder,
                progress.getInt(
                    if (legacy) "queue_repeat" else "repeat",
                    Player.REPEAT_MODE_OFF,
                ),
            )
        val restoredPathOrder =
            runCatching { PlaybackOrder.valueOf(progress.getString("path_order", "")!!) }
                .getOrNull() ?: restoredOrder
        val restoredPathRepeat =
            normalizedRepeat(
                restoredPathOrder,
                progress.getInt("path_repeat", restoredRepeat),
            )
        val random = restoredPathOrder == PlaybackOrder.RANDOM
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
                if (restoredPathOrder == PlaybackOrder.REVERSED)
                    restoredIds.indices.reversed().toList()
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
        val rawPlaylistId =
            if (legacy) null else queue.getLong("playlist_id", 0L).takeIf { it > 0L }
        val restoredPlaylistId =
            if (legacy) {
                null
            } else if (!app.isLibraryReady()) {
                rawPlaylistId
            } else {
                rawPlaylistId?.takeIf { id ->
                    app.library.state.value.playlists.any { it.id == id }
                }
            }
        val restoredMixOverride =
            if (legacy) false else queue.getBoolean("mix_override", false)
        return Saved(
            version = version,
            ids = restoredIds,
            path = restoredPath,
            cursor = c,
            position = if (duration > 0 && pos >= duration) 0 else pos,
            mode = PlaybackMode(restoredOrder, restoredRepeat),
            pathMode = PlaybackMode(restoredPathOrder, restoredPathRepeat),
            sourcePlaylistId = restoredPlaylistId,
            mixOverride = restoredMixOverride,
        )
    }

    fun close(): Job {
        closed = true
        cancelMoodObservers()
        moodPendingStart?.cancel()
        moodPendingStart = null
        handler.removeCallbacks(slide)
        handler.removeCallbacks(persistSpeed)
        handler.removeCallbacks(clearRepeatEcho)
        handler.removeCallbacks(clearShuffleEcho)
        pendingControllerRepeat = null
        pendingControllerShuffle = null
        pendingEngineRepeatEcho = null
        pendingEngineShuffleEcho = null
        resetMoodQueueState()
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
        automixJob?.cancel()
        mixContextJob?.cancel()
        crossfadeStateJob?.cancel()
        lastPrefetchKey = null
        // Teardown must not launch a fresh gain resolve from the cancel path.
        deferredGainRefresh = false
        cancelCrossfadeTransition()
        currentGainId = null
        currentGainDb = null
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
