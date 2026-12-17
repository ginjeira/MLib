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
import kotlinx.coroutines.flow.first
import org.json.JSONArray

private val playbackRandom = SecureRandom()

private const val CROSSFADE_GAIN_WAIT_MS = 750L
/**
 * User-initiated Mix/Next waits through the incoming deck becoming playable for longer than
 * the automatic scheduler bound. The outgoing track keeps playing during this wait; the
 * automatic scheduler/queue-blend paths keep [CROSSFADE_GAIN_WAIT_MS].
 */
const val DEFAULT_USER_MIX_READY_WAIT_MS = 8_000L
/** Bounded wait before a perpetually PREPARING next cue is published as STALLED. */
const val DEFAULT_CUE_STALL_TIMEOUT_MS = 8_000L
private const val CROSSFADE_ADAPTIVE_RESCHEDULE_TOLERANCE_MS = 8L
private const val CROSSFADE_RESIDUAL_SLEEP_MIN_MS = 1L
private const val CROSSFADE_SCHEDULER_LATE_ALLOWANCE_MS = MIX_TRANSITION_POSITION_TOLERANCE_MS
private const val CROSSFADE_MAX_RESCHEDULES = 4
private const val MIX_ANALYSIS_WAIT_STEP_MS = 1_000L
/**
 * Practical bounded lookahead (previous + current + upcoming) materialized in the engine
 * window. The bound is deliberately large enough for long rapid Next/advance bursts, but it is
 * still a practical bound rather than infinite: beyond it, Next/advance degrades to a safe
 * no-op until the asynchronous window slide rebuilds the lookahead around the new current.
 */
private const val WINDOW_MAX_ITEMS = 64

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
class PlaybackQueue(
    private val app: SpotygramApp,
    private val exo: Player,
    private val userMixWaitMs: Long = DEFAULT_USER_MIX_READY_WAIT_MS,
    private val cueStallTimeoutMs: Long = DEFAULT_CUE_STALL_TIMEOUT_MS,
) {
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
    private var preparedTrueMixCurrentId: String? = null
    private var preparedTrueMixNextId: String? = null
    private var interactionMixActive = false
    private var mixInteractionJob: Job? = null
    private var pendingInteractionCurrentId: String? = null
    private var pendingInteractionNextId: String? = null
    private var pendingInteractionKind: PlaybackInteractionKind? = null
    private var cueInvalidatedUntilEvent = false
    private var lastCueDiagnosticKey: String? = null
    private var cuePreparingNextId: String? = null
    private var cuePreparingSinceNs = 0L
    private val cueStallCheck = Runnable { if (!closed) refreshCueState() }
    val interactionState: StateFlow<PlaybackInteractionState>
        get() = app.playbackInteraction
    /** Test-only override for async gain resolution; production uses [gainResolver]. */
    internal var gainLookupOverride: ((String, Boolean) -> PlaybackGainLookup)? = null
    private var crossfadeSchedule: Job? = null
    private var crossfadeStartKey: String? = null
    private var crossfadeSkipLogKey: String? = null
    private var schedulerAwaitingGain = false
    private var pendingResumeSeekId: String? = null
    private var pendingResumeSeekPosition = 0L
    private var queueBlendJob: Job? = null
    private var queueBlendPending = false
    private var queueBlendActive = false
    private var queueBlendToken = 0L
    private var queueBlendOutgoingId: String? = null
    private var queueBlendIncomingId: String? = null
    private var pendingQueueBlendHandoff = false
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
    private val nextCueSignal = MutableStateFlow(0L)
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

    private fun setPreparedTrueMix(value: Boolean) {
        if (value && pendingMixInteraction()) return
        if (preparedTrueMix == value) return
        preparedTrueMix = value
        if (!value) {
            preparedTrueMixCurrentId = null
            preparedTrueMixNextId = null
        }
        refreshCueState()
    }

    private fun preparedTrueMixTargetStillValid(): Boolean =
        preparedTrueMixCurrentId != null &&
            exo.currentMediaItem?.mediaId == preparedTrueMixCurrentId &&
            nextQueueItem()?.mediaId == preparedTrueMixNextId

    /**
     * Drops the queue-side prepared true-mix flag and, when requested, clears the engine-side
     * prepared plan too. Only cancels the composite when a prepared plan was actually owned so
     * an unrelated active transition is never disturbed.
     */
    private fun clearPreparedTrueMix(clearEngine: Boolean = true) {
        val hadQueuePrepared = preparedTrueMix
        val enginePrepared = runCatching { exo.hasPreparedMix() }.getOrDefault(false)
        if (hadQueuePrepared) setPreparedTrueMix(false)
        preparedTrueMixCurrentId = null
        preparedTrueMixNextId = null
        if (clearEngine && (hadQueuePrepared || enginePrepared)) {
            runCatching { exo.cancelCrossfade() }
            if (
                !pendingCrossfadeHandoff &&
                    app.crossfadeState.value != CrossfadeUiState.IDLE &&
                    !compositeTransitionActive()
            ) {
                app.crossfadeState.value = CrossfadeUiState.IDLE
            }
        }
        if (enginePrepared && !hadQueuePrepared) refreshCueState()
    }

    private fun cancelPendingForExternal() {
        if (pendingMixInteraction()) {
            cancelPendingInteraction(
                "external",
                pendingInteractionCurrentId ?: exo.currentMediaItem?.mediaId.orEmpty(),
                pendingInteractionNextId ?: nextQueueItem()?.mediaId.orEmpty(),
            )
        }
    }

    /** Scheduler state must not survive an external stream takeover. */
    private fun clearSchedulerForExternal() {
        cancelPendingForExternal()
        cancelPendingMixInteraction()
        val hadQueueBlend =
            queueBlendPending || queueBlendActive || queueBlendJob != null
        if (hadQueueBlend) {
            app.platform.logCrossfade(
                "queue blend cancelled reason=external " +
                    "outgoing=${queueBlendOutgoingId.orEmpty()} " +
                    "incoming=${queueBlendIncomingId.orEmpty()}"
            )
        }
        // External radio/podcast owns the audible engine: retire any pending blend job/token
        // and all queue/handoff bookkeeping so a late blend can never install a music window.
        queueBlendToken++
        queueBlendJob?.cancel()
        queueBlendJob = null
        queueBlendPending = false
        queueBlendActive = false
        queueBlendOutgoingId = null
        queueBlendIncomingId = null
        pendingQueueBlendHandoff = false
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        crossfadeStartKey = null
        schedulerAwaitingGain = false
        val enginePrepared = runCatching { exo.hasPreparedMix() }.getOrDefault(false)
        val hadPrepared = preparedTrueMix
        setPreparedTrueMix(false)
        preparedTrueMixCurrentId = null
        preparedTrueMixNextId = null
        if (enginePrepared || hadPrepared || hadQueueBlend) {
            runCatching { exo.cancelCrossfade() }
        }
        interactionMixActive = false
        pendingCrossfadeHandoff = false
        pendingHandoffGainId = null
        pendingHandoffGainDb = null
        nextReplayGainJob?.cancel()
        nextReplayGainJob = null
        nextGain = NextGainTarget.NONE
        deferredGainRefresh = false
        gainResolver.invalidate()
        if (app.crossfadeState.value != CrossfadeUiState.IDLE) {
            app.crossfadeState.value = CrossfadeUiState.IDLE
        }
        publishIdleInteraction("external")
        refreshCueState()
    }

    private fun loadGain(id: String, albumMode: Boolean): PlaybackGainLookup =
        gainLookupOverride?.invoke(id, albumMode) ?: gainResolver.load(id, albumMode)

    private data class QueueBlendPlan(
        val outgoingId: String,
        val incomingId: String,
        val fadeMs: Long,
    )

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
        if (!closed && exo.isPlaying) scheduleCrossfade(exo.duration)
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
                            // While a composite overlap/handoff or pending interaction owns
                            // the engines, never clear or re-apply the incoming gain; defer the
                            // whole refresh until the handoff or cancellation restores them.
                            // A merely prepared true mix still needs its preloaded target, so
                            // it must not block the next-gain refresh below.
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
                            preloadNextGainIfNeeded()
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
                    val fallbackFailed = resolvePendingBeforeSettingsReset("crossfade_seconds")
                    cancelCrossfadeTransition(clearFailed = !fallbackFailed)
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
                        resumeDeferredGainWork()
                        refreshCueState()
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
                    val fallbackFailed = resolvePendingBeforeSettingsReset("automix_tempo")
                    cancelCrossfadeTransition(clearFailed = !fallbackFailed)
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
                        effectiveCrossfadeSeconds() > 0 &&
                            (crossfadeSchedule?.isActive == true ||
                                crossfadeStartKey != null ||
                                crossfadeActive())
                    ) {
                        val fallbackFailed = resolvePendingBeforeSettingsReset("playback_speed")
                        cancelCrossfadeTransition(clearFailed = !fallbackFailed)
                        if (exo.isPlaying) scheduleCrossfade(exo.duration)
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (exo.isExternalMode()) {
                        positionSaving?.cancel()
                        positionSaving = null
                        clearSchedulerForExternal()
                        return
                    }
                    positionSaving?.cancel()
                    positionSaving =
                        if (isPlaying) startPositionSavingJob()
                        else null
                    // Buffering also reports false; only a real pause clears user intent.
                    if (!isPlaying && !exo.playWhenReady) {
                        if (pendingMixInteraction()) {
                            cancelPendingInteraction(
                                "paused",
                                pendingInteractionCurrentId ?: exo.currentMediaItem?.mediaId.orEmpty(),
                                pendingInteractionNextId ?: nextQueueItem()?.mediaId.orEmpty(),
                            )
                        }
                        cancelCrossfadeTransition()
                        if (!moodInternalStart) pauseMoodContinuation()
                    } else if (isPlaying) {
                        moodPaused = false
                        scheduleCrossfade(exo.duration)
                        requestMoodCheck()
                    }
                    prefetchUpcomingAnalysis()
                    refreshCueState(clearInvalidation = isPlaying)
                    save()
                }

                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    if (exo.isExternalMode()) {
                        clearSchedulerForExternal()
                        return
                    }
                    val queueBlendHandoff = pendingCrossfadeHandoff && pendingQueueBlendHandoff
                    if ((queueBlendPending || queueBlendActive) && !queueBlendHandoff) {
                        // Any engine transition before the blend handoff belongs to the outgoing
                        // queue and must not corrupt the newly installed queue cursor.
                        if (!editing && !restoring) {
                            app.platform.logCrossfade(
                                "queue blend cancelled reason=engine_transition " +
                                    "item=${item?.mediaId}"
                            )
                            cancelCrossfadeTransition()
                        } else {
                            refreshCueState()
                        }
                        return
                    }
                    cueInvalidatedUntilEvent = false
                    val engineIndex = exo.currentMediaItemIndex
                    val playlistChangedItemMoved =
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                            !editing &&
                            !restoring &&
                            !queueBlendHandoff &&
                            ids.isNotEmpty() &&
                            item != null &&
                            (item.mediaId != ids.getOrNull(current) || engineIndex != anchor)
                    if (
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                            !playlistChangedItemMoved
                    ) {
                        // PLAYLIST_CHANGED is queue maintenance (window/preserve). Preserve a
                        // pending interaction while its current/next items are unchanged; if
                        // maintenance changed them, cancel with an explicit logged reason so
                        // no stale interaction survives.
                        if (pendingMixInteraction() && !pendingInteractionMatches(item?.mediaId)) {
                            cancelPendingInteraction(
                                "playlist_changed",
                                pendingInteractionCurrentId.orEmpty(),
                                pendingInteractionNextId.orEmpty(),
                            )
                        }
                    } else {
                        cancelPendingMixInteraction()
                        interactionMixActive = false
                        // A real track transition retires pending/running/failed interaction
                        // state from the previous track; maintenance keeps its active state.
                        publishIdleInteraction("media_transition")
                    }
                    val crossfadeHandoff = pendingCrossfadeHandoff
                    val maintenanceWindowChange =
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                            !playlistChangedItemMoved
                    val preservePreparedMix =
                        preparedTrueMix &&
                            maintenanceWindowChange &&
                            !crossfadeHandoff &&
                            preparedTrueMixTargetStillValid() &&
                            exo.hasPreparedMix()
                    if (!preservePreparedMix) {
                        if (editing || restoring) setPreparedTrueMix(false)
                        else clearPreparedTrueMix()
                    }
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
                        pendingQueueBlendHandoff = false
                        refreshCueState()
                        return
                    }
                    val reconciledCursor =
                        if (playlistChangedItemMoved) {
                            reconcilePathIndexForItem(item.mediaId, engineIndex)
                        } else {
                            null
                        }
                    val engineDrivenPlaylistChange = reconciledCursor != null
                    if (
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
                            engineDrivenPlaylistChange
                    ) {
                        if (queueBlendHandoff) {
                            // The new queue was installed atomically at index 0; its cursor is
                            // already the incoming item, so never apply the old-window increment.
                            anchor = exo.currentMediaItemIndex
                        } else if (reconciledCursor != null) {
                            // A composite-engine item change can still arrive as
                            // PLAYLIST_CHANGED; reconcile the queue cursor by item identity so
                            // the next cue/preload cannot target the now-playing track.
                            cursor = reconciledCursor
                            anchor = exo.currentMediaItemIndex
                        } else {
                            cursor =
                                (cursor + exo.currentMediaItemIndex - anchor)
                                    .coerceIn(path.indices)
                            // MediaSession must finish observing this transition before timeline edits.
                            anchor = exo.currentMediaItemIndex
                        }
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
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                            engineDrivenPlaylistChange
                    )
                        cancelCrossfadeTransition()
                    // Handoff is only complete once the transition has updated the cursor.
                    pendingCrossfadeHandoff = false
                    if (queueBlendHandoff) {
                        queueBlendPending = false
                        queueBlendActive = false
                        queueBlendOutgoingId = null
                        queueBlendIncomingId = null
                        pendingQueueBlendHandoff = false
                        queueBlendToken++
                        queueBlendJob = null
                    }
                    if (deferredGainRefresh && !transitionBusy()) {
                        deferredGainRefresh = false
                        onGainDataChanged(item?.mediaId)
                    }
                    preloadNextGainIfNeeded()
                    // PLAYLIST_CHANGED is queue maintenance (window/preserve) and must not
                    // interrupt an automatic transition; explicit edits cancel it before editing.
                    prefetchUpcomingAnalysis()
                    refreshCueState()
                }

                override fun onCrossfadeHandoff(item: MediaItem?) {
                    pendingCrossfadeHandoff = true
                    pendingQueueBlendHandoff = queueBlendActive || queueBlendPending
                    cueInvalidatedUntilEvent = false
                    interactionMixActive = false
                    publishIdleInteraction("handoff")
                    setPreparedTrueMix(false)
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
                    schedulerAwaitingGain = false
                    // The composite publishes IDLE after switching the active engine and
                    // emitting the media transition; prefetch waits for the cursor update.
                    requestMoodCheck()
                    refreshCueState()
                }

                override fun onRepeatModeChanged(repeatMode: Int) {
                    if (exo.isExternalMode()) {
                        clearSchedulerForExternal()
                        return
                    }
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
                    refreshCueState(clearInvalidation = true)
                }

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    if (exo.isExternalMode()) {
                        clearSchedulerForExternal()
                        return
                    }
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
                    refreshCueState(clearInvalidation = true)
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (exo.isExternalMode()) {
                        clearSchedulerForExternal()
                        return
                    }
                    if (editing || restoring) {
                        refreshCueState()
                        return
                    }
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
                    refreshCueState(clearInvalidation = true)
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (exo.isExternalMode()) {
                        clearSchedulerForExternal()
                        return
                    }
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
                    if (!editing && !restoring) preloadNextGainIfNeeded()
                    refreshCueState()
                }

                override fun onPlayerError(error: PlaybackException) {
                    invalidateCueState(untilNextEvent = true)
                    if (queueBlendPending || queueBlendActive || pendingQueueBlendHandoff) {
                        app.platform.logCrossfade("queue blend cancelled reason=player_error")
                        cancelCrossfadeTransition()
                    }
                    val hadInteraction = interactionMixActive
                    val hadPrepared = preparedTrueMix
                    cancelPendingMixInteraction()
                    clearInteractionBookkeeping(
                        resetUiState =
                            hadInteraction ||
                                hadPrepared ||
                                app.playbackInteraction.value.isFailed
                    )
                    if (hadInteraction) runCatching { exo.cancelCrossfade() }
                    if ((hadInteraction || hadPrepared) && !pendingCrossfadeHandoff) {
                        app.crossfadeState.value = CrossfadeUiState.IDLE
                    }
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
        exo.setNextCueChangedListener {
            if (!closed) {
                nextCueSignal.value += 1
                refreshCueState()
            }
        }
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
                refreshCueState()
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
        cueInvalidatedUntilEvent = false
        cancelPendingMixInteraction()
        publishIdleInteraction("start")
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
        val state = app.library.state.value
        val resolvedSourcePlaylistId =
            if (app.isLibraryReady()) {
                sourcePlaylistId?.takeIf { id -> state.playlists.any { it.id == id } }
            } else {
                sourcePlaylistId
            }
        val desiredMode = PlaybackMode(order, normalizedRepeat(order, repeat))
        val blendPlan =
            planQueueBlend(
                tracks = tracks,
                index = index,
                desiredMode = desiredMode,
                resolvedSourcePlaylistId = resolvedSourcePlaylistId,
                mixOverride = mixOverride,
            )
        if (blendPlan != null) {
            // Cancel any stale gain target before preloading the new queue's first track on the
            // inactive engine. A refused prepare falls through to the unchanged normal start.
            nextReplayGainJob?.cancel()
            nextReplayGainJob = null
            nextGain = NextGainTarget(blendPlan.incomingId, null, false)
            val incomingItem = tracks[index].mediaItem()
            val prepared =
                runCatching { exo.prepareQueueBlend(incomingItem) }
                    .onFailure { app.platform.logCrossfade("queue blend prepare failed error=${it.message}") }
                    .getOrDefault(false)
            if (prepared) {
                prepareForNewQueueBlendStart()
                savePosition()
                app.recordLastMusic()
                generation++
                restoring = false
                installStartQueueState(
                    tracks = tracks,
                    index = index,
                    desiredMode = desiredMode,
                    persistMode = persistMode,
                    resolvedSourcePlaylistId = resolvedSourcePlaylistId,
                    mixOverride = mixOverride,
                )
                applyEngineMode()
                lastPrefetchKey = null
                // Reuse the next-gain/ReplayGain lookup while the inactive engine preloads the
                // incoming track. Preload before marking the queue blend pending so the lookup
                // is not deferred by the transition guard.
                preloadNextReplayGain(incomingItem, allowPrepared = true)
                queueBlendToken++
                val token = queueBlendToken
                queueBlendPending = true
                queueBlendActive = false
                queueBlendOutgoingId = blendPlan.outgoingId
                queueBlendIncomingId = blendPlan.incomingId
                pendingQueueBlendHandoff = false
                pendingCrossfadeHandoff = false
                app.requestTrackLoudness(blendPlan.incomingId)
                prefetchUpcomingAnalysis()
                ensurePositionSaveLoop()
                changed()
                if (moodContinuation) {
                    prepareForcedMoodContinuation()
                    evaluateMoodContinuation()
                } else {
                    evaluateMoodContinuation()
                }
                launchQueueBlendJob(blendPlan, token)
                return true
            }
            app.platform.logCrossfade(
                "queue blend prepare refused outgoing=${blendPlan.outgoingId} " +
                    "incoming=${blendPlan.incomingId}; fallback normal start"
            )
        }
        cancelCrossfadeTransition(installQueueBlendWindow = false)
        savePosition()
        app.recordLastMusic()
        generation++
        restoring = false
        installStartQueueState(
            tracks = tracks,
            index = index,
            desiredMode = desiredMode,
            persistMode = persistMode,
            resolvedSourcePlaylistId = resolvedSourcePlaylistId,
            mixOverride = mixOverride,
        )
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

    private fun installStartQueueState(
        tracks: List<Track>,
        index: Int,
        desiredMode: PlaybackMode,
        persistMode: Boolean,
        resolvedSourcePlaylistId: Long?,
        mixOverride: Boolean,
    ) {
        ids = tracks.map { it.id }
        sourcePlaylistIdState.value = resolvedSourcePlaylistId
        mixOverrideState.value = mixOverride
        syncMixContextBaseline()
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
    }

    private fun planQueueBlend(
        tracks: List<Track>,
        index: Int,
        desiredMode: PlaybackMode,
        resolvedSourcePlaylistId: Long?,
        mixOverride: Boolean,
    ): QueueBlendPlan? {
        if (closed || editing || restoring) return null
        if (app.startupError.value.isNotEmpty()) return null
        if (app.musicCache.state.value.clearing) return null
        if (index != 0) return null
        val state = app.library.state.value
        val playlist =
            resolvedSourcePlaylistId?.let { id -> state.playlists.firstOrNull { it.id == id } }
        if (!(mixOverride || playlist?.mixEnabled == true)) return null
        if (exo.isExternalMode()) return null
        if (transitionBusy()) return null
        if (!exo.supportsTrueCrossfade || app.platform.isDesktop) return null
        if (mode.repeat == Player.REPEAT_MODE_ONE || desiredMode.repeat == Player.REPEAT_MODE_ONE) {
            return null
        }
        val outgoingId =
            currentMusicId()?.takeIf { id -> exo.currentMediaItem?.mediaId == id } ?: return null
        if (!exo.isPlaying) return null
        // MIX-04 is only valid when the outgoing track is absent from the entire requested
        // new queue. Any occurrence (including later indices or duplicates) must use the
        // existing normal hard-switch start with the requested queue unchanged.
        if (tracks.any { it.id == outgoingId }) return null
        val incomingId = tracks.getOrNull(index)?.id ?: return null
        if (prefetchPlayableId(incomingId) == null) return null
        val fadeMs =
            manualMixFadeMs(
                configuredSeconds = app.crossfadeSeconds.value,
                durationMs = exo.duration,
                positionMs = exo.currentPosition,
                speed = exo.playbackParameters.speed,
            )
        if (fadeMs <= 0L) return null
        return QueueBlendPlan(outgoingId, incomingId, fadeMs)
    }

    private fun prepareForNewQueueBlendStart() {
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        crossfadeStartKey = null
        schedulerAwaitingGain = false
        cancelPendingMixInteraction()
        interactionMixActive = false
        // Cancelling a transition retires any stale Running/Failed interaction marker just
        // like track change/external/new command/clear/close so feedback cannot survive a cancel.
        if (app.playbackInteraction.value != PlaybackInteractionState.Idle) {
            publishIdleInteraction("transition_cancel")
        }
        setPreparedTrueMix(false)
        pendingCrossfadeHandoff = false
        pendingHandoffGainId = null
        pendingHandoffGainDb = null
        gainResolver.invalidate()
        app.crossfadeState.value = CrossfadeUiState.IDLE
    }

    private fun launchQueueBlendJob(plan: QueueBlendPlan, token: Long) {
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = currentCoroutineContext()[Job]
                try {
                    val deadlineNs = System.nanoTime() + CROSSFADE_GAIN_WAIT_MS * 1_000_000L
                    while (
                        isActive &&
                            queueBlendToken == token &&
                            queueBlendPending &&
                            !(
                                crossfadeTargetResolved(plan.incomingId, nextGain) &&
                                    exo.isQueueBlendPrepared(plan.incomingId)
                            ) &&
                            System.nanoTime() < deadlineNs
                    ) {
                        val gainLookupActive = nextReplayGainJob?.isActive == true
                        if (
                            !crossfadeTargetResolved(plan.incomingId, nextGain) &&
                                !gainLookupActive
                        ) {
                            break
                        }
                        delay(10)
                    }
                    if (!isActive || queueBlendToken != token || !queueBlendPending) {
                        return@launch
                    }
                    if (closed) return@launch
                    val invalid = queueBlendInvalidReason(plan.outgoingId, plan.incomingId)
                    if (invalid != null) {
                        fallbackQueueBlend(
                            plan,
                            token,
                            invalid,
                            keepPlayback = exo.isPlaying || exo.playWhenReady,
                        )
                        return@launch
                    }
                    val gainReady = crossfadeTargetResolved(plan.incomingId, nextGain)
                    val engineReady = exo.isQueueBlendPrepared(plan.incomingId)
                    if (!gainReady || !engineReady) {
                        val reason = if (gainReady) "incoming_not_ready" else "gain_not_ready"
                        app.platform.logCrossfade(
                            "queue blend not ready after ${CROSSFADE_GAIN_WAIT_MS}ms " +
                                "outgoing=${plan.outgoingId} incoming=${plan.incomingId} " +
                                "gainReady=$gainReady engineReady=$engineReady"
                        )
                        fallbackQueueBlend(plan, token, reason, keepPlayback = true)
                        return@launch
                    }
                    val fadeMs =
                        manualMixFadeMs(
                            configuredSeconds = app.crossfadeSeconds.value,
                            durationMs = exo.duration,
                            positionMs = exo.currentPosition,
                            speed = exo.playbackParameters.speed,
                        )
                    if (fadeMs <= 0L) {
                        fallbackQueueBlend(plan, token, "fade_zero", keepPlayback = true)
                        return@launch
                    }
                    val window = queueBlendWindowItems()
                    if (window.isEmpty() || window.firstOrNull()?.mediaId != plan.incomingId) {
                        fallbackQueueBlend(plan, token, "window_changed", keepPlayback = true)
                        return@launch
                    }
                    val replay = nextGain.info
                    val target = nextGain.target
                    val gainDb =
                        if (measuredGainPlayback) target?.gainDb else replay?.gainDb
                    val peak = if (measuredGainPlayback) null else replay?.peak
                    val started =
                        try {
                            exo.beginQueueBlend(window, 0, fadeMs, gainDb, peak)
                        } catch (t: Exception) {
                            app.platform.logCrossfade(
                                "queue blend begin error outgoing=${plan.outgoingId} " +
                                    "incoming=${plan.incomingId} error=${t.message}"
                            )
                            runCatching { exo.cancelCrossfade() }
                            false
                        }
                    if (queueBlendToken != token) {
                        if (started) runCatching { exo.cancelCrossfade() }
                        return@launch
                    }
                    if (!started) {
                        fallbackQueueBlend(plan, token, "begin_rejected", keepPlayback = true)
                        return@launch
                    }
                    queueBlendPending = false
                    queueBlendActive = true
                    app.platform.logCrossfade(
                        "begin queue blend outgoing=${plan.outgoingId} " +
                            "incoming=${plan.incomingId} fadeMs=$fadeMs gain=$gainDb " +
                            "peak=$peak window=${window.map { it.mediaId }}"
                    )
                    refreshCueState()
                } finally {
                    if (queueBlendJob === self) queueBlendJob = null
                }
            }
        queueBlendJob = job
        job.start()
    }

    private fun queueBlendInvalidReason(outgoingId: String, incomingId: String): String? {
        if (closed) return "closed"
        if (editing || restoring) return "busy"
        if (app.musicCache.state.value.clearing) return "cleanup"
        if (exo.isExternalMode()) return "external"
        if (exo.currentMediaItem?.mediaId != outgoingId) return "outgoing_changed"
        if (queueBlendIncomingId != incomingId) return "incoming_changed"
        if (ids.getOrNull(current) != incomingId) return "queue_changed"
        if (mode.repeat == Player.REPEAT_MODE_ONE) return "repeat_one"
        if (!exo.supportsTrueCrossfade || app.platform.isDesktop) return "unsupported"
        if (!exo.isPlaying && !exo.playWhenReady) return "paused"
        if (preparedTrueMix) return "prepared_mix"
        if (app.crossfadeState.value != CrossfadeUiState.IDLE || pendingCrossfadeHandoff) {
            return "transition_active"
        }
        return null
    }

    private fun queueBlendWindowItems(): List<MediaItem> {
        if (ids.isEmpty() || current !in ids.indices) return emptyList()
        val n = ids.size
        val item = app.track(ids[current])?.mediaItem() ?: return emptyList()
        // Materialize the path's next entry for modes whose path is expanded lazily (random
        // and repeat-all wrapping at the end of a cycle). The handoff window must preload the
        // same next item the queue will expose after the atomic new-queue install.
        extendPathAhead()
        return listOf(item) + upcomingWindowItems(cursor, WINDOW_MAX_ITEMS - 1)
    }

    private fun fallbackQueueBlend(
        plan: QueueBlendPlan,
        token: Long,
        reason: String,
        keepPlayback: Boolean,
    ) {
        if (queueBlendToken != token || !queueBlendPending) return
        val resolved = nextGain.takeIf { it.matches(plan.incomingId) && it.ready }
        queueBlendToken++
        queueBlendPending = false
        queueBlendActive = false
        queueBlendOutgoingId = null
        queueBlendIncomingId = null
        pendingQueueBlendHandoff = false
        pendingCrossfadeHandoff = false
        pendingHandoffGainId = null
        pendingHandoffGainDb = null
        interactionMixActive = false
        setPreparedTrueMix(false)
        nextReplayGainJob?.cancel()
        nextReplayGainJob = null
        nextGain = NextGainTarget.NONE
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        crossfadeStartKey = null
        if (exo.isExternalMode() || reason == "external") {
            // External radio/podcast owns the engine: never install a music window or call
            // prepare/play over it. Only the queue-side blend bookkeeping is retired.
            app.crossfadeState.value = CrossfadeUiState.IDLE
            app.platform.logCrossfade(
                "queue blend fallback reason=$reason outgoing=${plan.outgoingId} " +
                    "incoming=${plan.incomingId} aborted external"
            )
            refreshCueState()
            return
        }
        runCatching { exo.cancelCrossfade() }
        app.crossfadeState.value = CrossfadeUiState.IDLE
        app.platform.logCrossfade(
            "queue blend fallback reason=$reason outgoing=${plan.outgoingId} " +
                "incoming=${plan.incomingId} hard switch"
        )
        if (closed || ids.isEmpty()) return
        moodInternalStart = true
        try {
            window()
            applyNewQueueCurrentGain(resolved)
            ids.getOrNull(current)?.let { app.requestTrackLoudness(it) }
            prefetchUpcomingAnalysis()
            exo.prepare()
            if (keepPlayback) exo.play()
        } finally {
            moodInternalStart = false
        }
        ensurePositionSaveLoop()
        changed(false)
        refreshCueState()
    }

    private fun applyNewQueueCurrentGain(resolved: NextGainTarget?) {
        val currentId = exo.currentMediaItem?.mediaId
        val target = resolved?.takeIf { it.matches(currentId) && it.ready }
        if (measuredGainPlayback) {
            val gain =
                target?.target?.gainDb
                    ?: fallbackGainTarget(app.loudnessSettings()).gainDb
            applyMeasuredCurrentGain(gain, immediate = true)
        } else {
            exo.setTrackReplayGain(target?.info?.gainDb, target?.info?.peak)
        }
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

    /**
     * Expands [path] lazily so the next item after [cursor] exists for random playback and
     * for REPEAT_MODE_ALL wrapping at the end of a cycle. Shared by the normal window and the
     * MIX-04 queue-blend window so both preload and expose the same next item.
     */
    private fun extendPathAhead() {
        if (ids.isEmpty() || path.isEmpty() || cursor !in path.indices) return
        val n = ids.size
        if (mode.random) {
            // Keep 32 real previous selections, the current item and the bounded lookahead.
            if (cursor > 32) {
                path = path.drop(cursor - 32)
                cursor = 32
            }
            var appended = 0
            val maxAppended = maxOf(64, WINDOW_MAX_ITEMS * 2)
            while (path.lastIndex < cursor + WINDOW_MAX_ITEMS && appended < maxAppended) {
                path = path + playbackRandom.nextInt(n)
                appended++
            }
        } else if (mode.repeat == Player.REPEAT_MODE_ALL) {
            var appendedCycles = 0
            val maxCycles = maxOf(8, WINDOW_MAX_ITEMS)
            while (path.lastIndex < cursor + WINDOW_MAX_ITEMS && appendedCycles < maxCycles) {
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
                appendedCycles++
            }
        }
    }

    private fun upcomingWindowItems(startCursor: Int, slotCount: Int): List<MediaItem> {
        if (slotCount <= 0 || ids.isEmpty()) return emptyList()
        val n = ids.size
        val result = mutableListOf<MediaItem>()
        for (offset in 1..slotCount) {
            val position = startCursor + offset
            val allowed =
                mode.random ||
                    mode.repeat == Player.REPEAT_MODE_ALL ||
                    (startCursor % n + offset < n)
            if (!allowed) break
            val trackId = path.getOrNull(position)?.let { ids.getOrNull(it) } ?: break
            val item = app.track(trackId)?.mediaItem() ?: break
            result.add(item)
        }
        return result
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
            refreshCueState()
            return
        }
        extendPathAhead()
        val previous = path.getOrNull(cursor - 1)?.let { app.track(ids[it])?.mediaItem() }
        val item = app.track(ids[current])?.mediaItem() ?: return
        val previousSlots = if (previous != null) 1 else 0
        val upcoming =
            upcomingWindowItems(cursor, WINDOW_MAX_ITEMS - previousSlots - 1)
        val windowItems = listOfNotNull(previous, item) + upcoming
        val targetIndex = previousSlots
        app.listeningCache.setWindow(windowItems.map { it.mediaId })
        editing = true
        try {
            applyEngineMode()
            val preserved =
                preserve &&
                    exo.currentMediaItem?.mediaId == item.mediaId &&
                    exo.syncWindow(windowItems, targetIndex, position)
            if (!preserved) {
                exo.setMediaItems(
                    windowItems,
                    targetIndex,
                    position ?: resumePosition(item.mediaId),
                )
            }
            anchor = targetIndex
        } finally {
            editing = false
        }
        val enginePrepared = runCatching { exo.hasPreparedMix() }.getOrDefault(false)
        if (preparedTrueMix || enginePrepared) {
            val samePreparedTarget = preparedTrueMixTargetStillValid()
            if (!samePreparedTarget || !enginePrepared) {
                clearPreparedTrueMix()
            }
        }
        // Reuse the readiness gate so an already-resolved/in-flight target is not looked up
        // again, while a prepared true mix no longer leaves the next gain stale.
        preloadNextGainIfNeeded()
        prefetchUpcomingAnalysis()
        refreshCueState()
    }

    /**
     * Gives the preloaded engine its own resolved gain so the overlap does not jump in level.
     *
     * The inactive target is cleared synchronously on every new next item (CF-03), before the
     * async lookup. A completed lookup is [PlaybackGainLookup.Ready] even when the target is a
     * resolved no-op; an empty/not-yet-available path stays [PlaybackGainLookup.NotReady] and
     * can never authorize an overlap (CF-01).
     */
    /** Retries a next-gain preload that was skipped while a transition owned the engines. */
    private fun preloadNextGainIfNeeded() {
        // A prepared true mix only parks the incoming engine at its start position; the
        // next track still needs its resolved target gain. Only a real overlap/handoff/queue
        // blend or a pending interaction protects the incoming target.
        if (closed || exo.isExternalMode() || crossfadeActive()) return
        val next = nextQueueItem()
        if (
            shouldPreloadNextGain(
                next?.mediaId,
                nextGain,
                nextReplayGainJob?.isActive == true,
            )
        ) {
            preloadNextReplayGain(next)
        }
    }

    /** Applies or retries deferred gain work once the engines are idle and safe to touch. */
    private fun resumeDeferredGainWork() {
        if (closed || exo.isExternalMode() || crossfadeActive()) return
        if (deferredGainRefresh) {
            deferredGainRefresh = false
            onGainDataChanged()
            return
        }
        preloadNextGainIfNeeded()
    }

    private fun preloadNextReplayGain(item: MediaItem?, allowPrepared: Boolean = false) {
        if (exo.isExternalMode()) return
        // A prepared true mix has not started the overlap yet: it only owns a parked incoming
        // engine position, so preloading the same logical next gain is safe and required for
        // cue readiness and quick/manual mix. Defer only while an actual composite transition
        // owns the engines, or while a pending interaction waits unless explicitly allowed.
        if (
            compositeTransitionActive() ||
                (pendingMixInteraction() && !allowPrepared)
        ) {
            app.platform.logCrossfade(
                "next gain preload deferred (transition busy) id=${item?.mediaId} " +
                    "prepared=$preparedTrueMix pending=${pendingMixInteraction()}"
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
            refreshCueState()
            return
        }
        refreshCueState()
        if (
            mode.repeat != Player.REPEAT_MODE_ONE &&
                effectiveCrossfadeSeconds() > 0
        )
            app.requestCrossfadeEnvelope(item.mediaId)
        app.platform.logCrossfade("next gain preload start id=${item.mediaId}")
        nextReplayGainJob =
            scope.launch {
                val lookup =
                    try {
                        withContext(Dispatchers.IO) { loadGain(item.mediaId, albumMode) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        app.platform.logCrossfade(
                            "next gain load error id=${item.mediaId} error=${e.message}"
                        )
                        PlaybackGainLookup.NotReady
                    }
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
                        // A late gain resolution must re-arm the transition that an earlier
                        // scheduler gain timeout/NotReady gave up on. Only do this after the
                        // scheduler actually gave up on this gain, so a startup/preload gain
                        // never claims the schedule key before the normal scheduling event.
                        if (!closed && exo.isPlaying && schedulerAwaitingGain) {
                            scheduleCrossfade(exo.duration)
                        }
                    }
                    PlaybackGainLookup.NotReady -> {
                        nextGain = NextGainTarget(item.mediaId, null, false)
                        app.requestTrackLoudness(item.mediaId)
                        app.platform.logCrossfade(
                            "next gain not ready id=${item.mediaId}; overlap will be skipped"
                        )
                    }
                }
                refreshCueState()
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

    /** True while the composite already owns the engines' level (pre-roll, overlap or handoff). */
    private fun compositeTransitionActive(): Boolean =
        interactionMixActive ||
            queueBlendPending ||
            queueBlendActive ||
            pendingQueueBlendHandoff ||
            app.crossfadeState.value != CrossfadeUiState.IDLE ||
            pendingCrossfadeHandoff

    /**
     * True while a transition is active or a pending mix interaction is waiting for gain
     * readiness. Pending interactions must protect mood/window maintenance and automatic
     * scheduling from mutating the window before the mix can start.
     */
    private fun crossfadeActive(): Boolean = compositeTransitionActive() || pendingMixInteraction()

    private fun pendingMixInteraction(): Boolean = mixInteractionJob?.isActive == true

    /** True while a mix action is waiting for next-track gain/cue readiness. */
    fun isMixInteractionPending(): Boolean = pendingMixInteraction()

    private fun publishInteraction(state: PlaybackInteractionState) {
        app.publishPlaybackInteractionState(state)
    }

    private fun interactionStateLabel(state: PlaybackInteractionState): String =
        when (state) {
            PlaybackInteractionState.Idle -> "idle"
            is PlaybackInteractionState.Pending -> "pending:${state.kind}"
            is PlaybackInteractionState.Running -> "running:${state.kind}"
            is PlaybackInteractionState.Failed -> "failed:${state.kind}:${state.reason}"
        }

    /** Clears any pending/running/failed interaction state and republishes the queue revision. */
    private fun publishIdleInteraction(reason: String) {
        val state = app.playbackInteraction.value
        if (state == PlaybackInteractionState.Idle) return
        app.platform.logCrossfade(
            "interaction state reset reason=$reason previous=${interactionStateLabel(state)}"
        )
        publishInteraction(PlaybackInteractionState.Idle)
    }

    /** New interaction commands retire stale failure feedback before evaluating the new one. */
    private fun clearFailedInteraction(reason: String) {
        if (app.playbackInteraction.value.isFailed) {
            app.platform.logCrossfade("interaction state reset reason=$reason previous=failed")
            publishInteraction(PlaybackInteractionState.Idle)
        }
    }

    /** Called when external radio/podcast playback takes the engine; never hard-skips it. */
    fun onExternalPlaybackEntered() {
        if (closed) return
        clearSchedulerForExternal()
    }

    /**
     * A settings change must never silently swallow a handled Next/Mix command. Resolve the
     * pending interaction deterministically (hard-skip) unless external playback now owns the
     * engine, in which case it is only cancelled.
     */
    private fun resolvePendingBeforeSettingsReset(source: String): Boolean {
        if (!pendingMixInteraction()) return false
        val currentId = pendingInteractionCurrentId ?: exo.currentMediaItem?.mediaId.orEmpty()
        val nextId = pendingInteractionNextId ?: nextQueueItem()?.mediaId.orEmpty()
        if (exo.isExternalMode()) {
            cancelPendingInteraction("external", currentId, nextId)
            return false
        }
        app.platform.logCrossfade(
            "mix interaction settings changed source=$source outgoing=$currentId next=$nextId"
        )
        fallbackInteractionToHardSkip("settings_changed", currentId, nextId)
        return true
    }

    private fun pendingInteractionMatches(itemId: String? = null): Boolean {
        if (!pendingMixInteraction()) return false
        val currentId = itemId ?: exo.currentMediaItem?.mediaId
        return currentId == pendingInteractionCurrentId &&
            nextQueueItem()?.mediaId == pendingInteractionNextId
    }

    /** True while a composite overlaps, hands off, has a pending interaction or prepared mix. */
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
        cueInvalidatedUntilEvent = false
        lastPrefetchKey = null
        val fallbackFailed = resolvePendingBeforeSettingsReset("mix_toggled")
        cancelCrossfadeTransition(clearFailed = !fallbackFailed)
        if (mixEnabled) {
            requestMixAnalyses(exo.currentMediaItem?.mediaId, nextQueueItem()?.mediaId)
        }
        prefetchUpcomingAnalysis()
        app.queueRevision.value++
        refreshCueState()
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
                when (val lookup = withContext(Dispatchers.IO) { loadGain(id, albumMode) }) {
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
        if (exo.isExternalMode()) {
            refreshCueState()
            return
        }
        cueInvalidatedUntilEvent = false
        prefetchUpcomingAnalysis()
        gainResolver.invalidate()
        // The active composite overlap/handoff owns the incoming engine's level; let the
        // next transition re-resolve from the fresh record instead of clearing it. A merely
        // prepared true mix still needs the newly available next gain, so refresh it now.
        if (crossfadeActive()) {
            deferredGainRefresh = true
            app.platform.logCrossfade("file ready id=$fileId; gain refresh deferred (transition)")
            refreshCueState(clearInvalidation = true)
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
        refreshCueState(clearInvalidation = true)
    }

    /**
     * A background measurement changed the cached record: drop the memoized target and
     * re-resolve the audible and preloaded items without touching the queue. When [trackId]
     * is known, an unrelated upcoming track only warms prefetch and never touches the current
     * or preloaded target; a null id keeps the original broad refresh for callers/tests.
     */
    fun onGainDataChanged(trackId: String? = null) {
        if (exo.isExternalMode()) {
            refreshCueState()
            return
        }
        val currentId = exo.currentMediaItem?.mediaId
        val nextId = nextQueueItem()?.mediaId
        if (trackId != null && trackId != currentId && trackId != nextId) {
            app.platform.logCrossfade(
                "gain data changed id=$trackId unrelated (current=$currentId next=$nextId); ignored"
            )
            refreshCueState()
            return
        }
        cueInvalidatedUntilEvent = false
        prefetchUpcomingAnalysis()
        gainResolver.invalidate()
        // An actual overlap/handoff/queue blend or a pending interaction protects the
        // incoming target; a prepared true mix does not. Its next gain must still refresh so
        // the cue cannot stay PREPARING and quick/manual mix can start.
        if (crossfadeActive()) {
            deferredGainRefresh = true
            app.platform.logCrossfade(
                "gain data changed id=${trackId ?: "all"}; refresh deferred (transition busy)"
            )
            refreshCueState(clearInvalidation = true)
            return
        }
        if (trackId == null || trackId == currentId) reapplyCurrentGain()
        if (trackId == null || trackId == nextId) preloadNextReplayGain(nextQueueItem())
        refreshCueState(clearInvalidation = true)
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
                            withContext(Dispatchers.IO) { loadGain(id, albumMode) }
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
                when (val lookup = withContext(Dispatchers.IO) { loadGain(id, albumMode) }) {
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
    private fun cancelCrossfadeTransition(
        installQueueBlendWindow: Boolean = true,
        clearFailed: Boolean = true,
    ) {
        val hadQueueBlend = queueBlendPending || queueBlendActive
        val blendIncomingId = queueBlendIncomingId
        val pendingResolved =
            if (hadQueueBlend) {
                nextGain.takeIf { it.matches(blendIncomingId) && it.ready }
            } else {
                null
            }
        val wasPlaying = exo.isPlaying || exo.playWhenReady
        if (hadQueueBlend) {
            queueBlendToken++
            queueBlendJob?.cancel()
            queueBlendJob = null
            queueBlendPending = false
            queueBlendActive = false
            queueBlendOutgoingId = null
            queueBlendIncomingId = null
            pendingQueueBlendHandoff = false
            app.platform.logCrossfade(
                "queue blend cancelled incoming=${blendIncomingId.orEmpty()} " +
                    "installWindow=$installQueueBlendWindow"
            )
        }
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        crossfadeStartKey = null
        schedulerAwaitingGain = false
        cancelPendingMixInteraction()
        interactionMixActive = false
        // Cancelling a transition retires any stale Running/Failed interaction marker just
        // like track change/external/new command/clear/close so feedback cannot survive a cancel.
        // A settings reset that just published a deterministic Failed fallback keeps it visible.
        val interaction = app.playbackInteraction.value
        if (
            interaction != PlaybackInteractionState.Idle &&
                (clearFailed || !interaction.isFailed)
        ) {
            publishIdleInteraction("transition_cancel")
        }
        setPreparedTrueMix(false)
        pendingCrossfadeHandoff = false
        pendingHandoffGainId = null
        pendingHandoffGainDb = null
        if (hadQueueBlend) {
            nextReplayGainJob?.cancel()
            nextReplayGainJob = null
            nextGain = NextGainTarget.NONE
        }
        exo.cancelCrossfade()
        // A cancelled transition must not reuse a target resolved for an older decision.
        gainResolver.invalidate()
        app.crossfadeState.value = CrossfadeUiState.IDLE
        if (hadQueueBlend && installQueueBlendWindow && !closed && ids.isNotEmpty()) {
            // The queue already points at the new queue's index 0. Cancelling the blend must
            // never leave the outgoing engine audible while the queue points elsewhere.
            moodInternalStart = true
            try {
                window(position = 0)
                applyNewQueueCurrentGain(pendingResolved)
                exo.prepare()
                if (wasPlaying) exo.play()
            } finally {
                moodInternalStart = false
            }
        }
        requestMoodCheck()
        // The engines are ours again; apply any refresh that was deferred during the fade.
        // onGainDataChanged never calls back into this method, so this cannot recurse.
        if (deferredGainRefresh) {
            deferredGainRefresh = false
            onGainDataChanged()
        }
        preloadNextGainIfNeeded()
        refreshCueState()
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

    private fun moodMutationEligible(): Boolean = moodBaseEligible() && !transitionBusy()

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
        if (transitionBusy()) return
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
        if (transitionBusy()) return false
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
        cueInvalidatedUntilEvent = false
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

    /**
     * Finds the path position for an engine-driven item change that arrived as
     * PLAYLIST_CHANGED. Prefers the expected next occurrence, disambiguating duplicate track ids
     * in shuffle/repeat paths; otherwise chooses the nearest path occurrence to the cursor.
     */
    private fun reconcilePathIndexForItem(id: String?, engineIndex: Int? = null): Int? {
        if (id == null || ids.isEmpty() || path.isEmpty()) return null
        if (engineIndex != null) {
            val expected = cursor + engineIndex - anchor
            if (
                expected in path.indices &&
                    expected != cursor &&
                    ids.getOrNull(path[expected]) == id
            ) {
                return expected
            }
        }
        if (cursor + 1 in path.indices && ids.getOrNull(path[cursor + 1]) == id) {
            return cursor + 1
        }
        for (index in cursor + 1 until path.size) {
            if (ids.getOrNull(path[index]) == id) return index
        }
        for (index in cursor downTo 0) {
            if (ids.getOrNull(path[index]) == id) return index
        }
        return null
    }

    private fun currentMusicId(): String? {
        if (exo.isExternalMode()) return null
        val id = ids.getOrNull(current) ?: return null
        if (AutoRecommendations.isRadio(id) || AutoPodcasts.isPodcastMediaId(id)) return null
        return prefetchPlayableId(id)
    }

    private fun mixEligibility(
        nextItem: MediaItem? = nextQueueItem(),
        isPlaying: Boolean = exo.isPlaying,
    ): MixEligibility {
        val nextId = nextItem?.mediaId
        return MixEligibility(
            isMusic = currentMusicId() != null,
            isPlaying = isPlaying,
            hasNext = nextItem != null,
            nextPlayable = prefetchPlayableId(nextId) != null,
            repeatOne = mode.repeat == Player.REPEAT_MODE_ONE,
            supportsOverlap = exo.supportsTrueCrossfade && !app.platform.isDesktop,
            externalMode = exo.isExternalMode(),
            busyEditingOrRestoring =
                closed || editing || restoring || app.musicCache.state.value.clearing,
        )
    }

    private fun cancelPendingMixInteraction() {
        val wasPending = pendingInteractionCurrentId != null || pendingInteractionNextId != null
        mixInteractionJob?.cancel()
        mixInteractionJob = null
        pendingInteractionCurrentId = null
        pendingInteractionNextId = null
        pendingInteractionKind = null
        if (wasPending && app.playbackInteraction.value.isPending) {
            publishInteraction(PlaybackInteractionState.Idle)
        }
    }

    @Synchronized
    private fun resetCueStallTimer() {
        cuePreparingNextId = null
        cuePreparingSinceNs = 0L
        handler.removeCallbacks(cueStallCheck)
    }

    @Synchronized
    private fun invalidateCueState(untilNextEvent: Boolean = false) {
        if (untilNextEvent) cueInvalidatedUntilEvent = true
        resetCueStallTimer()
        app.cueState.value = PlaybackCueState()
    }

    /**
     * Publishes the derived next-track cue state (MIX-03). This is observation only: it never
     * starts playback, mutates the queue or triggers network work. Metadata is limited to the
     * display fields of the known next MediaItem/track (never paths, URLs or credentials).
     */
    @Synchronized
    private fun refreshCueState(clearInvalidation: Boolean = false) {
        if (clearInvalidation) cueInvalidatedUntilEvent = false
        if (closed || cueInvalidatedUntilEvent) {
            invalidateCueState()
            logCueDiagnosticIfChanged(
                status = CueStatus.UNAVAILABLE,
                nextId = null,
                eligible = false,
                nextPrepared = false,
                gainReady = false,
                invalidated = true,
            )
            return
        }
        val next = nextQueueItem()
        val eligibility = mixEligibility(next, isPlaying = true)
        val nextId = next?.mediaId
        val track = nextId?.let { app.track(it) }
        val album = track?.let { app.library.state.value.albumTitleByTrack[it.id] }
        val nextPrepared = exo.isNextCuePrepared()
        val gainReady = crossfadeTargetResolved(nextId, nextGain)
        val diagnostics = exo.nextCueDiagnostics()
        val derived =
            PlaybackCueState.derive(
                eligibility = eligibility,
                nextPrepared = nextPrepared,
                gainReady = gainReady,
                trueMixPlanAvailable = preparedTrueMix,
                nextTrackId = nextId,
                title = next?.title?.takeIf { it.isNotEmpty() } ?: track?.title?.takeIf { it.isNotEmpty() },
                artist =
                    next?.artist?.takeIf { it.isNotEmpty() }
                        ?: track?.artist?.takeIf { it.isNotEmpty() },
                album = album?.takeIf { it.isNotEmpty() },
                artwork = sanitizeCueArtwork(next?.artwork),
                nextCueDiagnostics = diagnostics,
            )
        val state =
            if (derived.status == CueStatus.PREPARING) {
                val nowNs = System.nanoTime()
                if (cuePreparingNextId != nextId) {
                    cuePreparingNextId = nextId
                    cuePreparingSinceNs = nowNs
                }
                val elapsedMs = (nowNs - cuePreparingSinceNs) / 1_000_000L
                if (cueStallTimeoutMs > 0L && elapsedMs >= cueStallTimeoutMs) {
                    derived.copy(
                        status = CueStatus.STALLED,
                        reason = "timeout",
                        retryable = true,
                    )
                } else {
                    handler.removeCallbacks(cueStallCheck)
                    handler.postDelayed(
                        cueStallCheck,
                        (cueStallTimeoutMs - elapsedMs).coerceAtLeast(1L),
                    )
                    derived
                }
            } else {
                resetCueStallTimer()
                derived
            }
        app.cueState.value = state
        logCueDiagnosticIfChanged(
            status = state.status,
            nextId = nextId,
            eligible = isCueEligible(eligibility),
            nextPrepared = nextPrepared,
            gainReady = gainReady,
            invalidated = false,
        )
    }

    /** One compact line whenever the derived cue readiness changes (low-frequency). */
    private fun logCueDiagnosticIfChanged(
        status: CueStatus,
        nextId: String?,
        eligible: Boolean,
        nextPrepared: Boolean,
        gainReady: Boolean,
        invalidated: Boolean,
    ) {
        val key = "$status|${nextId.orEmpty()}|$nextPrepared|$gainReady|$preparedTrueMix|$invalidated"
        if (key == lastCueDiagnosticKey) return
        lastCueDiagnosticKey = key
        val crossfade = app.crossfadeState.value
        app.platform.logCrossfade(
            "cue status=$status nextId=${nextId.orEmpty()} eligible=$eligible " +
                "nextPrepared=$nextPrepared gainReady=$gainReady " +
                "nextGainId=${nextGain.id.orEmpty()} nextGainReady=${nextGain.ready} " +
                "gainJobActive=${nextReplayGainJob?.isActive == true} " +
                "preparedTrueMix=$preparedTrueMix crossfadeVisible=${crossfade.visible} " +
                "crossfade=${crossfade.phase} pendingInteraction=${pendingMixInteraction()} " +
                "supportsTrueCrossfade=${exo.supportsTrueCrossfade} isPlaying=${exo.isPlaying} " +
                "repeatOne=${mode.repeat == Player.REPEAT_MODE_ONE} " +
                "external=${exo.isExternalMode()} playbackState=${exo.playbackState}"
        )
    }

    private fun prepareInteractionMix(): String? {
        if (closed) return null
        val currentId = exo.currentMediaItem?.mediaId ?: return null
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        val enginePrepared = runCatching { exo.hasPreparedMix() }.getOrDefault(false)
        if (preparedTrueMix || enginePrepared) {
            app.platform.logCrossfade(
                "prepared true mix cleared for interaction outgoing=$currentId"
            )
            setPreparedTrueMix(false)
            runCatching { exo.cancelCrossfade() }
            if (!pendingCrossfadeHandoff && app.crossfadeState.value != CrossfadeUiState.IDLE) {
                app.crossfadeState.value = CrossfadeUiState.IDLE
            }
        }
        crossfadeStartKey = "$currentId:${exo.duration}"
        return currentId
    }

    private fun retryNextCueForUserAction(next: MediaItem): Boolean {
        if (closed) return false
        if (nextQueueItem()?.mediaId != next.mediaId) return false
        // A retry (automatic second attempt or explicit user action) resets a failed/stalled
        // cue state and restarts the bounded timeout window.
        resetCueStallTimer()
        if (exo.isNextCuePrepared()) {
            refreshCueState()
            return true
        }
        val armed = runCatching { exo.retryNextCue() }.getOrDefault(false)
        app.platform.logCrossfade(
            "next cue retry next=${next.mediaId} armed=$armed " +
                "cueReady=${exo.isNextCuePrepared()}"
        )
        refreshCueState()
        return armed
    }

    private fun cueIssueReason(): String? {
        val diagnostics = exo.nextCueDiagnostics()
        return when (diagnostics.issue) {
            NextCueIssue.ERROR -> "error"
            NextCueIssue.ENDED -> "ended"
            NextCueIssue.RETRY_LIMIT -> "retry_limit"
            null -> null
        }
    }

    private suspend fun awaitNextReady(next: MediaItem, deadlineNs: Long): String? {
        val nextId = next.mediaId
        val currentId = pendingInteractionCurrentId ?: exo.currentMediaItem?.mediaId.orEmpty()
        if (
            shouldPreloadNextGain(
                nextId,
                nextGain,
                nextReplayGainJob?.isActive == true,
            )
        ) {
            preloadNextReplayGain(next, allowPrepared = true)
        }
        var cueRetryRequested = false
        while (true) {
            val invalid = interactionInvalidReason(currentId, nextId)
            if (invalid != null) return invalid
            val gainReady = crossfadeTargetResolved(nextId, nextGain)
            val cueReady = exo.isNextCuePrepared()
            val playingIntent = exo.isPlaying || exo.playWhenReady
            if (gainReady && cueReady && exo.isPlaying) return null
            if (!cueReady && !cueRetryRequested) {
                cueRetryRequested = true
                val armed = retryNextCueForUserAction(next)
                if (!armed) {
                    val afterRetryInvalid = interactionInvalidReason(currentId, nextId)
                    if (afterRetryInvalid != null) return afterRetryInvalid
                    cueIssueReason()?.let { return it }
                    if (exo.playbackState == Player.STATE_ENDED) return "ended"
                    if (!exo.isPlaying && !exo.playWhenReady) return "paused"
                    // A cue that is still preparing/transient stays on the bounded wait.
                }
                continue
            }
            if (!cueReady && cueRetryRequested) {
                cueIssueReason()?.let { return it }
                if (exo.playbackState == Player.STATE_ENDED) return "ended"
            }
            if (!gainReady && nextReplayGainJob?.isActive != true) return null
            val remainingNs = deadlineNs - System.nanoTime()
            if (remainingNs <= 0L) {
                return if (!exo.isPlaying && gainReady && cueReady && playingIntent) {
                    "buffering_timeout"
                } else {
                    null
                }
            }
            val remainingMs = (remainingNs / 1_000_000L).coerceAtLeast(1L)
            val stepMs = minOf(remainingMs, 10L)
            val gainJob = if (!gainReady) nextReplayGainJob?.takeIf { it.isActive } else null
            if (gainJob != null) {
                withTimeoutOrNull(stepMs) { gainJob.join() }
            } else if (!cueReady) {
                val signal = nextCueSignal.value
                withTimeoutOrNull(stepMs) { nextCueSignal.first { it != signal } }
            } else {
                delay(stepMs)
            }
        }
    }

    private fun interactionInvalidReason(currentId: String, nextId: String): String? {
        if (closed) return "closed"
        if (exo.isExternalMode()) return "external"
        if (exo.currentMediaItem?.mediaId != currentId) return "current_changed"
        if (nextQueueItem()?.mediaId != nextId) return "next_changed"
        if (mode.repeat == Player.REPEAT_MODE_ONE) return "repeat_one"
        if (!exo.supportsTrueCrossfade || app.platform.isDesktop) return "unsupported"
        if (app.crossfadeState.value != CrossfadeUiState.IDLE || pendingCrossfadeHandoff) {
            return "transition_active"
        }
        if (preparedTrueMix) return "prepared_mix"
        if (exo.playbackState == Player.STATE_ENDED) return "ended"
        // Buffering (isPlaying=false while playWhenReady remains true) is transient: wait until
        // the outgoing intent is actually paused/lost or the bounded deadline expires.
        if (!exo.isPlaying && !exo.playWhenReady) return "paused"
        return null
    }

    private fun interactionStillValid(currentId: String, nextId: String): Boolean =
        interactionInvalidReason(currentId, nextId) == null

    private fun cancelPendingInteraction(
        reason: String,
        currentId: String,
        nextId: String,
    ) {
        app.platform.logCrossfade(
            "mix interaction cancelled reason=$reason outgoing=$currentId next=$nextId"
        )
        // A track change or an already-active transition belongs to the engine; clearing the
        // pending interaction must not overwrite that real transition's published state.
        val preserveUiState = reason == "current_changed" || reason == "transition_active"
        clearInteractionBookkeeping(resetUiState = !preserveUiState)
        refreshCueState()
    }

    private enum class MixStartResult {
        STARTED,
        REJECTED,
        INVALID,
    }

    private fun tryStartTimedMix(
        currentId: String,
        next: MediaItem,
        fadeMs: Long,
        curve: CrossfadeCurve,
        label: String,
    ): MixStartResult {
        if (!interactionStillValid(currentId, next.mediaId)) return MixStartResult.INVALID
        return try {
            val started =
                when (curve) {
                    CrossfadeCurve.MIX -> exo.beginMixCrossfade(fadeMs)
                    CrossfadeCurve.EQUAL_POWER -> exo.beginCrossfade(fadeMs)
                }
            val kind = if (curve == CrossfadeCurve.MIX) "mix" else "crossfade"
            if (started) {
                interactionMixActive = true
                app.platform.logCrossfade(
                    "begin $label outgoing=$currentId next=${next.mediaId} " +
                        "kind=$kind fadeMs=$fadeMs"
                )
                MixStartResult.STARTED
            } else {
                app.platform.logCrossfade(
                    "begin $label rejected outgoing=$currentId next=${next.mediaId} " +
                        "fadeMs=$fadeMs; falling back to hard skip"
                )
                MixStartResult.REJECTED
            }
        } catch (t: Exception) {
            app.platform.logCrossfade(
                "begin $label failed outgoing=$currentId next=${next.mediaId} " +
                    "fadeMs=$fadeMs error=${t.message}; falling back to hard skip"
            )
            runCatching { exo.cancelCrossfade() }
            MixStartResult.REJECTED
        }
    }

    private fun clearInteractionBookkeeping(resetUiState: Boolean = true) {
        cancelPendingMixInteraction()
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        crossfadeStartKey = null
        schedulerAwaitingGain = false
        interactionMixActive = false
        val hadPrepared = preparedTrueMix
        setPreparedTrueMix(false)
        // A prepared true-mix plan lives on the engine too; dropping only the queue flag would
        // leave the engine and queue out of sync.
        if (hadPrepared && !pendingCrossfadeHandoff) {
            runCatching { exo.cancelCrossfade() }
            if (app.crossfadeState.value != CrossfadeUiState.IDLE) {
                app.crossfadeState.value = CrossfadeUiState.IDLE
            }
        }
        if (
            resetUiState &&
                !pendingCrossfadeHandoff &&
                app.crossfadeState.value != CrossfadeUiState.IDLE
        ) {
            app.crossfadeState.value = CrossfadeUiState.IDLE
        }
        if (resetUiState) publishIdleInteraction("clear_bookkeeping")
    }

    private fun fallbackInteractionToHardSkip(
        reason: String,
        currentId: String?,
        nextId: String?,
        kind: PlaybackInteractionKind? = pendingInteractionKind,
        label: String = "mix interaction",
    ) {
        val failedKind = kind ?: PlaybackInteractionKind.MANUAL_MIX
        clearInteractionBookkeeping()
        app.platform.logCrossfade(
            "$label fallback reason=$reason outgoing=$currentId next=$nextId hard skip"
        )
        exo.hardSkipToNext()
        publishInteraction(
            PlaybackInteractionState.Failed(
                kind = failedKind,
                outgoingId = currentId.orEmpty(),
                incomingId = nextId.orEmpty(),
                reason = reason,
            )
        )
        refreshCueState()
    }

    /**
     * Resolves a pending interaction whose state became invalid after the async wait. A queue
     * or track change the user already made, closing, an explicit pause or external playback
     * never hard-skips; every other invalidation cancels the pending bookkeeping and performs a
     * deterministic hard skip so a handled Next/Mix Next Now command can never be silently
     * swallowed.
     */
    private fun resolveInvalidInteraction(
        reason: String,
        currentId: String,
        nextId: String,
        label: String,
    ) {
        when (reason) {
            "closed", "current_changed", "paused", "external" ->
                cancelPendingInteraction(reason, currentId, nextId)
            else -> {
                val kind = pendingInteractionKind
                pendingCrossfadeHandoff = false
                pendingHandoffGainId = null
                pendingHandoffGainDb = null
                clearInteractionBookkeeping()
                app.platform.logCrossfade(
                    "$label fallback reason=$reason outgoing=$currentId " +
                        "next=$nextId hard skip"
                )
                exo.hardSkipToNext()
                publishInteraction(
                    PlaybackInteractionState.Failed(
                        kind = kind ?: PlaybackInteractionKind.MANUAL_MIX,
                        outgoingId = currentId,
                        incomingId = nextId,
                        reason = reason,
                    )
                )
                refreshCueState()
            }
        }
    }

    /**
     * True when "Misturar Próxima Agora" (MIX-01) can start now. Eligibility and cue readiness
     * are separate: a mixable next track may still be PREPARING for cue observation.
     */
    fun canMixNow(): Boolean {
        if (closed) return false
        if (crossfadeActive()) return false
        if (!isMixEligible(mixEligibility())) return false
        val fadeMs =
            manualMixFadeMs(
                configuredSeconds = app.crossfadeSeconds.value,
                durationMs = exo.duration,
                positionMs = exo.currentPosition,
                speed = exo.playbackParameters.speed,
            )
        return fadeMs > 0L
    }

    /**
     * Starts the immediate manual MIX blend (MIX-01) or, while a transition is active, hard
     * finishes it to the incoming track. Timed [Player.beginMixCrossfade] is used instead of
     * explicit true-mix plan reuse so the action never waits for beat analysis or plan reuse;
     * that keeps the command deterministic and compliant with D-061.
     */
    fun mixNextNow(): Boolean {
        if (closed) return false
        clearFailedInteraction("new_manual_mix")
        if (pendingMixInteraction()) {
            // A second press while the first is still waiting for gain readiness must not be a
            // silent no-op: cancel the pending interaction/bookkeeping and perform a normal
            // hard skip deterministically (D-061 second-touch semantics).
            val pendingCurrent = pendingInteractionCurrentId.orEmpty()
            val pendingNext = pendingInteractionNextId.orEmpty()
            app.platform.logCrossfade(
                "manual mix pending cancelled; hard skipping outgoing=$pendingCurrent next=$pendingNext"
            )
            clearInteractionBookkeeping(resetUiState = true)
            pendingCrossfadeHandoff = false
            pendingHandoffGainId = null
            pendingHandoffGainDb = null
            if (app.crossfadeState.value != CrossfadeUiState.IDLE) {
                app.crossfadeState.value = CrossfadeUiState.IDLE
            }
            exo.hardSkipToNext()
            refreshCueState()
            return true
        }
        if (transitionBusy()) {
            val activeTransition = compositeTransitionActive()
            val beforeId = exo.currentMediaItem?.mediaId
            val expectedIncomingId = nextQueueItem()?.mediaId
            // For a queue blend the installed queue already points at index 0 while the old
            // engine still plays the outgoing track, so nextQueueItem() is the track after the
            // incoming one. Capture the blend's real incoming id before the handoff clears it.
            val expectedBlendIncomingId = queueBlendIncomingId
            val finished = runCatching { exo.finishTransitionNow() }.getOrDefault(false)
            if (finished) {
                clearInteractionBookkeeping(resetUiState = true)
                if (app.crossfadeState.value != CrossfadeUiState.IDLE) {
                    app.crossfadeState.value = CrossfadeUiState.IDLE
                }
                app.platform.logCrossfade("manual mix finish now")
                refreshCueState()
                return true
            }
            val afterId = exo.currentMediaItem?.mediaId
            val advanced =
                activeTransition &&
                    afterId != null &&
                    afterId != beforeId &&
                    (expectedIncomingId == null ||
                        afterId == expectedIncomingId ||
                        (expectedBlendIncomingId != null &&
                            afterId == expectedBlendIncomingId))
            if (advanced) {
                // A partial handoff already moved to the incoming track before failing. Do
                // not hard-skip a second time; clean up to a coherent idle state instead.
                clearInteractionBookkeeping(resetUiState = true)
                runCatching { exo.cancelCrossfade() }
                pendingCrossfadeHandoff = false
                pendingHandoffGainId = null
                pendingHandoffGainDb = null
                app.crossfadeState.value = CrossfadeUiState.IDLE
                app.platform.logCrossfade(
                    "manual mix finish failed after handoff; completing without extra hard skip"
                )
                refreshCueState()
                return true
            }
            if (activeTransition) {
                // The engine refused or failed to finish the active transition. Cancel it and
                // hard-skip deterministically so the second press can never stack a new mix on
                // top of the old transition or leave the UI busy forever.
                clearInteractionBookkeeping(resetUiState = true)
                runCatching { exo.cancelCrossfade() }
                pendingCrossfadeHandoff = false
                pendingHandoffGainId = null
                pendingHandoffGainDb = null
                app.crossfadeState.value = CrossfadeUiState.IDLE
                app.platform.logCrossfade(
                    "manual mix finish failed; cancelling transition and hard skipping"
                )
                exo.hardSkipToNext()
                refreshCueState()
                return true
            }
            // Only a prepared true-mix plan or a stale interaction marker was present: clean
            // it up and allow this press to start a fresh manual mix.
            app.platform.logCrossfade(
                "manual mix cleared prepared/stale state outgoing=${beforeId.orEmpty()} " +
                    "next=${expectedIncomingId.orEmpty()}"
            )
            clearInteractionBookkeeping(resetUiState = true)
            runCatching { exo.cancelCrossfade() }
        }
        if (!canMixNow()) {
            val next = nextQueueItem()
            val eligibility = mixEligibility(next)
            val fadeMs =
                manualMixFadeMs(
                    configuredSeconds = app.crossfadeSeconds.value,
                    durationMs = exo.duration,
                    positionMs = exo.currentPosition,
                    speed = exo.playbackParameters.speed,
                )
            val reason =
                when {
                    closed -> "closed"
                    crossfadeActive() -> "crossfade_active"
                    next == null -> "no_next"
                    !isMixEligible(eligibility) -> "ineligible"
                    fadeMs <= 0L -> "fade_zero"
                    else -> "not_ready"
                }
            app.platform.logCrossfade(
                "manual mix reject reason=$reason next=${next?.mediaId.orEmpty()} " +
                    "eligibility=$eligibility fadeMs=$fadeMs " +
                    "crossfadeVisible=${app.crossfadeState.value.visible} " +
                    "crossfadeActive=${crossfadeActive()} prepared=$preparedTrueMix " +
                    "pending=${pendingMixInteraction()}"
            )
            return false
        }
        val next =
            nextQueueItem()
                ?: run {
                    app.platform.logCrossfade("manual mix reject reason=no_next")
                    return false
                }
        val currentId =
            prepareInteractionMix()
                ?: run {
                    app.platform.logCrossfade(
                        "manual mix reject reason=prepare_interaction_failed " +
                            "next=${next.mediaId} " +
                            "current=${exo.currentMediaItem?.mediaId.orEmpty()}"
                    )
                    return false
                }
        val fadeMs =
            manualMixFadeMs(
                configuredSeconds = app.crossfadeSeconds.value,
                durationMs = exo.duration,
                positionMs = exo.currentPosition,
                speed = exo.playbackParameters.speed,
            )
        if (fadeMs <= 0L) {
            app.platform.logCrossfade(
                "manual mix reject reason=fade_zero outgoing=$currentId next=${next.mediaId} " +
                    "configuredSeconds=${app.crossfadeSeconds.value} durationMs=${exo.duration} " +
                    "positionMs=${exo.currentPosition} speed=${exo.playbackParameters.speed}"
            )
            clearInteractionBookkeeping()
            return false
        }
        if (
            shouldPreloadNextGain(
                next.mediaId,
                nextGain,
                nextReplayGainJob?.isActive == true,
            )
        ) {
            preloadNextReplayGain(next, allowPrepared = true)
        }
        if (crossfadeTargetResolved(next.mediaId, nextGain) && exo.isNextCuePrepared()) {
            app.platform.logCrossfade(
                "manual mix start mode=immediate outgoing=$currentId next=${next.mediaId} " +
                    "fadeMs=$fadeMs"
            )
            when (
                tryStartTimedMix(
                    currentId,
                    next,
                    fadeMs,
                    curve = mixCurve(true),
                    label = "manual mix",
                )
            ) {
                MixStartResult.STARTED -> {
                    publishInteraction(
                        PlaybackInteractionState.Running(
                            PlaybackInteractionKind.MANUAL_MIX,
                            currentId,
                            next.mediaId,
                        )
                    )
                    refreshCueState()
                    return true
                }
                MixStartResult.REJECTED -> {
                    fallbackInteractionToHardSkip(
                        "manual_begin_rejected",
                        currentId,
                        next.mediaId,
                        kind = PlaybackInteractionKind.MANUAL_MIX,
                    )
                    refreshCueState()
                    return true
                }
                MixStartResult.INVALID -> {
                    clearInteractionBookkeeping()
                    refreshCueState()
                    return false
                }
            }
        }
        app.platform.logCrossfade(
            "manual mix start mode=async outgoing=$currentId next=${next.mediaId} " +
                "fadeMs=$fadeMs gainReady=${crossfadeTargetResolved(next.mediaId, nextGain)} " +
                "cueReady=${exo.isNextCuePrepared()}"
        )
        val waitMs = userMixWaitMs.coerceAtLeast(0L)
        val deadlineMs = System.currentTimeMillis() + waitMs
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = currentCoroutineContext()[Job]
                try {
                    val deadlineNs = System.nanoTime() + waitMs * 1_000_000L
                    val awaitReason = awaitNextReady(next, deadlineNs)
                    if (closed || !isActive || mixInteractionJob !== self) return@launch
                    val invalid =
                        awaitReason ?: interactionInvalidReason(currentId, next.mediaId)
                    if (invalid != null) {
                        resolveInvalidInteraction(invalid, currentId, next.mediaId, "manual mix")
                        return@launch
                    }
                    if (!crossfadeTargetResolved(next.mediaId, nextGain)) {
                        fallbackInteractionToHardSkip("manual_gain_not_ready", currentId, next.mediaId)
                        refreshCueState()
                        return@launch
                    }
                    if (!exo.isNextCuePrepared()) {
                        fallbackInteractionToHardSkip("manual_cue_not_ready", currentId, next.mediaId)
                        refreshCueState()
                        return@launch
                    }
                    when (
                        tryStartTimedMix(
                            currentId,
                            next,
                            fadeMs,
                            curve = mixCurve(true),
                            label = "manual mix",
                        )
                    ) {
                        MixStartResult.STARTED -> {
                            publishInteraction(
                                PlaybackInteractionState.Running(
                                    PlaybackInteractionKind.MANUAL_MIX,
                                    currentId,
                                    next.mediaId,
                                )
                            )
                            refreshCueState()
                        }
                        MixStartResult.REJECTED -> {
                            fallbackInteractionToHardSkip(
                                "manual_begin_rejected",
                                currentId,
                                next.mediaId,
                                kind = PlaybackInteractionKind.MANUAL_MIX,
                            )
                            refreshCueState()
                        }
                        MixStartResult.INVALID -> {
                            val reason =
                                interactionInvalidReason(currentId, next.mediaId) ?: "state_changed"
                            resolveInvalidInteraction(reason, currentId, next.mediaId, "manual mix")
                        }
                    }
                } finally {
                    if (mixInteractionJob === self) {
                        mixInteractionJob = null
                        pendingInteractionCurrentId = null
                        pendingInteractionNextId = null
                        pendingInteractionKind = null
                    }
                }
            }
        pendingInteractionCurrentId = currentId
        pendingInteractionNextId = next.mediaId
        pendingInteractionKind = PlaybackInteractionKind.MANUAL_MIX
        publishInteraction(
            PlaybackInteractionState.Pending(
                kind = PlaybackInteractionKind.MANUAL_MIX,
                outgoingId = currentId,
                incomingId = next.mediaId,
                deadlineMs = deadlineMs,
            )
        )
        mixInteractionJob = job
        job.start()
        return true
    }

    /**
     * Engine next-command path (MIX-02). Returns true when the command was handled by a quick
     * mix or by an async readiness attempt; returns false when the engine should perform its
     * normal hard skip (fade 0, ineligible, transition active, or immediate refusal).
     */
    fun attemptQuickMixNext(): Boolean {
        if (closed) {
            app.platform.logCrossfade("quick mix reject reason=closed")
            return false
        }
        clearFailedInteraction("new_quick_mix")
        if (pendingMixInteraction()) {
            // A pending interaction must not start twice; cancel it and let the engine execute
            // this next command as a normal hard skip.
            app.platform.logCrossfade(
                "quick mix reject reason=pending_interaction " +
                    "outgoing=${pendingInteractionCurrentId.orEmpty()} " +
                    "next=${pendingInteractionNextId.orEmpty()}; cancelling pending and hard skipping"
            )
            cancelPendingMixInteraction()
            clearInteractionBookkeeping()
            refreshCueState()
            return false
        }
        if (crossfadeActive() || app.crossfadeState.value.visible) {
            app.platform.logCrossfade(
                "quick mix reject reason=crossfade_active " +
                    "composite=${compositeTransitionActive()} " +
                    "pending=${pendingMixInteraction()} " +
                    "crossfadeVisible=${app.crossfadeState.value.visible} " +
                    "crossfade=${app.crossfadeState.value.phase}"
            )
            return false
        }
        val next =
            nextQueueItem()
                ?: run {
                    app.platform.logCrossfade("quick mix reject reason=no_next")
                    return false
                }
        val engineIndex = exo.currentMediaItemIndex
        if (
            exo.mediaItemCount > 0 &&
                (engineIndex !in 0 until exo.mediaItemCount - 1 ||
                    exo.currentMediaItem?.mediaId != ids.getOrNull(current))
        ) {
            // The wrapper window is at its logical end or stale (for example after a burst of
            // Next commands before the slide ran). Reject safely instead of starting a pending
            // interaction that cannot become ready; the pending slide rebuilds the lookahead.
            app.platform.logCrossfade(
                "quick mix reject reason=window_end next=${next.mediaId} " +
                    "index=$engineIndex count=${exo.mediaItemCount} " +
                    "current=${exo.currentMediaItem?.mediaId.orEmpty()}"
            )
            return false
        }
        val effectiveFadeSeconds = effectiveCrossfadeSeconds()
        val eligibility = mixEligibility(next)
        val eligible = isMixEligible(eligibility)
        if (nextTransportAction(effectiveFadeSeconds, eligible) != NextTransportAction.QUICK_MIX) {
            if (!eligible) {
                app.platform.logCrossfade(
                    "quick mix reject reason=ineligible next=${next.mediaId} " +
                        "eligibility=$eligibility effectiveFadeSeconds=$effectiveFadeSeconds"
                )
            } else {
                app.platform.logCrossfade(
                    "quick mix reject reason=fade_zero next=${next.mediaId} " +
                        "effectiveFadeSeconds=$effectiveFadeSeconds"
                )
            }
            return false
        }
        val fadeMs =
            quickMixFadeMs(
                effectiveFadeSeconds = effectiveFadeSeconds,
                durationMs = exo.duration,
                positionMs = exo.currentPosition,
                speed = exo.playbackParameters.speed,
            )
        if (fadeMs <= 0L) {
            app.platform.logCrossfade(
                "quick mix reject reason=fade_zero_fit next=${next.mediaId} " +
                    "effectiveFadeSeconds=$effectiveFadeSeconds durationMs=${exo.duration} " +
                    "positionMs=${exo.currentPosition} speed=${exo.playbackParameters.speed}"
            )
            return false
        }
        val currentId =
            prepareInteractionMix()
                ?: run {
                    app.platform.logCrossfade(
                        "quick mix reject reason=prepare_interaction_failed " +
                            "next=${next.mediaId} " +
                            "current=${exo.currentMediaItem?.mediaId.orEmpty()}"
                    )
                    return false
                }
        val curve = mixCurve(isMixQueueActive())
        if (
            shouldPreloadNextGain(
                next.mediaId,
                nextGain,
                nextReplayGainJob?.isActive == true,
            )
        ) {
            preloadNextReplayGain(next, allowPrepared = true)
        }
        if (crossfadeTargetResolved(next.mediaId, nextGain) && exo.isNextCuePrepared()) {
            app.platform.logCrossfade(
                "quick mix start mode=immediate outgoing=$currentId next=${next.mediaId} " +
                    "fadeMs=$fadeMs curve=$curve"
            )
            when (
                tryStartTimedMix(
                    currentId,
                    next,
                    fadeMs,
                    curve = curve,
                    label = "quick next mix",
                )
            ) {
                MixStartResult.STARTED -> {
                    publishInteraction(
                        PlaybackInteractionState.Running(
                            PlaybackInteractionKind.QUICK_MIX_NEXT,
                            currentId,
                            next.mediaId,
                        )
                    )
                    refreshCueState()
                    return true
                }
                MixStartResult.REJECTED -> {
                    clearInteractionBookkeeping()
                    publishInteraction(
                        PlaybackInteractionState.Failed(
                            PlaybackInteractionKind.QUICK_MIX_NEXT,
                            currentId,
                            next.mediaId,
                            "begin_rejected",
                        )
                    )
                    refreshCueState()
                    return false
                }
                MixStartResult.INVALID -> {
                    clearInteractionBookkeeping()
                    refreshCueState()
                    return false
                }
            }
        }
        app.platform.logCrossfade(
            "quick mix start mode=async outgoing=$currentId next=${next.mediaId} " +
                "fadeMs=$fadeMs curve=$curve " +
                "gainReady=${crossfadeTargetResolved(next.mediaId, nextGain)} " +
                "cueReady=${exo.isNextCuePrepared()}"
        )
        val waitMs = userMixWaitMs.coerceAtLeast(0L)
        val deadlineMs = System.currentTimeMillis() + waitMs
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = currentCoroutineContext()[Job]
                try {
                    val deadlineNs = System.nanoTime() + waitMs * 1_000_000L
                    val awaitReason = awaitNextReady(next, deadlineNs)
                    if (closed || !isActive || mixInteractionJob !== self) return@launch
                    val invalid =
                        awaitReason ?: interactionInvalidReason(currentId, next.mediaId)
                    if (invalid != null) {
                        resolveInvalidInteraction(invalid, currentId, next.mediaId, "quick mix")
                        return@launch
                    }
                    if (!crossfadeTargetResolved(next.mediaId, nextGain)) {
                        fallbackInteractionToHardSkip("quick_next_gain_not_ready", currentId, next.mediaId)
                        refreshCueState()
                        return@launch
                    }
                    if (!exo.isNextCuePrepared()) {
                        fallbackInteractionToHardSkip("quick_next_cue_not_ready", currentId, next.mediaId)
                        refreshCueState()
                        return@launch
                    }
                    when (
                        tryStartTimedMix(
                            currentId,
                            next,
                            fadeMs,
                            curve = curve,
                            label = "quick next mix",
                        )
                    ) {
                        MixStartResult.STARTED -> {
                            publishInteraction(
                                PlaybackInteractionState.Running(
                                    PlaybackInteractionKind.QUICK_MIX_NEXT,
                                    currentId,
                                    next.mediaId,
                                )
                            )
                            refreshCueState()
                        }
                        MixStartResult.REJECTED -> {
                            fallbackInteractionToHardSkip(
                                "quick_next_begin_rejected",
                                currentId,
                                next.mediaId,
                                kind = PlaybackInteractionKind.QUICK_MIX_NEXT,
                            )
                            refreshCueState()
                        }
                        MixStartResult.INVALID -> {
                            val reason =
                                interactionInvalidReason(currentId, next.mediaId) ?: "state_changed"
                            resolveInvalidInteraction(reason, currentId, next.mediaId, "quick mix")
                        }
                    }
                } finally {
                    if (mixInteractionJob === self) {
                        mixInteractionJob = null
                        pendingInteractionCurrentId = null
                        pendingInteractionNextId = null
                        pendingInteractionKind = null
                    }
                }
            }
        pendingInteractionCurrentId = currentId
        pendingInteractionNextId = next.mediaId
        pendingInteractionKind = PlaybackInteractionKind.QUICK_MIX_NEXT
        publishInteraction(
            PlaybackInteractionState.Pending(
                kind = PlaybackInteractionKind.QUICK_MIX_NEXT,
                outgoingId = currentId,
                incomingId = next.mediaId,
                deadlineMs = deadlineMs,
            )
        )
        mixInteractionJob = job
        job.start()
        return true
    }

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
            schedulerAwaitingGain = false
            val logKey =
                "$reason:${id.orEmpty()}:${exo.currentMediaItem?.mediaId}:${exo.duration}"
            if (logKey == crossfadeSkipLogKey) return
            crossfadeSkipLogKey = logKey
            app.platform.logCrossfade(
                "schedule skip reason=$reason" + (id?.let { " id=$it" } ?: "")
            )
        }

        val effectiveFadeSeconds = effectiveCrossfadeSeconds()
        val configuredFadeMs = effectiveFadeSeconds * 1000L
        val nextEnvelopeItem = nextQueueItem()
        if (exo.isExternalMode()) {
            skip("external")
            return
        }
        if (interactionMixActive || pendingMixInteraction()) {
            skip("mix_interaction")
            return
        }
        if (queueBlendPending || queueBlendActive || pendingQueueBlendHandoff) {
            skip("queue_blend")
            return
        }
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
        // Warm the mix cache on every scheduling path (including while a job is already
        // waiting); SpotygramApp collapses duplicate in-flight requests and no-ops when off.
        requestMixAnalyses(id, nextEnvelopeItem?.mediaId)
        // The pending job already owns this decision; logging every progress tick would be noise.
        if (key == crossfadeStartKey) {
            schedulerAwaitingGain = false
            return
        }
        app.requestCrossfadeEnvelope(id)
        nextEnvelopeItem?.let { app.requestCrossfadeEnvelope(it.mediaId) }
        val outgoingSummary = app.cachedCrossfadeEnvelope(id)
        val incomingSummary = nextEnvelopeItem?.let { app.cachedCrossfadeEnvelope(it.mediaId) }
        val mixActiveAtStart = isMixQueueActive()
        val outgoingMix = if (mixActiveAtStart) app.cachedMixAnalysis(id) else null
        val incomingMix =
            if (mixActiveAtStart) nextEnvelopeItem?.let { app.cachedMixAnalysis(it.mediaId) }
            else null
        var lastFailedPlan: MixTransitionPlan? = null
        var lastFailedSpeed: Float? = null
        fun prepareTrueMixOnce(plan: MixTransitionPlan, nextId: String?): Boolean {
            if (pendingMixInteraction() || crossfadeActive()) return false
            val speed = exo.playbackParameters.speed
            fun markPrepared() {
                preparedTrueMixCurrentId = id
                preparedTrueMixNextId = nextId ?: nextQueueItem()?.mediaId
                setPreparedTrueMix(true)
            }
            // The engine may have cleared its prepared plan without the scheduler noticing
            // (for example after an edit, cancel or engine-side reset). Trust the engine
            // query, not a local memo, and re-prepare before allowing a true mix to start.
            if (exo.hasPreparedMix(plan)) {
                markPrepared()
                lastFailedPlan = null
                lastFailedSpeed = null
                return true
            }
            if (lastFailedPlan == plan && lastFailedSpeed == speed) return false
            if (preparedTrueMix || exo.hasPreparedMix()) {
                setPreparedTrueMix(false)
                runCatching { exo.cancelCrossfade() }
            }
            return if (exo.prepareTrueMix(plan)) {
                markPrepared()
                lastFailedPlan = null
                lastFailedSpeed = null
                true
            } else {
                setPreparedTrueMix(false)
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
                prepareTrueMix = { plan -> prepareTrueMixOnce(plan, nextId) },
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
                prepareTrueMix = { plan ->
                    prepareTrueMixOnce(plan, nextEnvelopeItem?.mediaId)
                },
            )
        val initialFadeMs = initialTarget.fadeMs
        val delayMs = initialTarget.delayMs
        if (delayMs < 0L) {
            skip("ended", id)
            crossfadeStartKey = null
            clearPreparedTrueMix()
            return
        }
        crossfadeSchedule?.cancel()
        crossfadeSchedule = null
        if (
            initialTarget.plan == null &&
                (preparedTrueMix || runCatching { exo.hasPreparedMix() }.getOrDefault(false))
        ) {
            clearPreparedTrueMix()
        }
        // Claim the track only once every cheap gate has passed and immediately before launch.
        // A zero delay still launches: the composite shortens the ramp to the time that is left.
        crossfadeStartKey = key
        schedulerAwaitingGain = false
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
            var transitionStarted = false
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
                schedulerAwaitingGain = true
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
                        // Far from the beat, keep the prepared plan and retry closer to the
                        // transition instead of destroying it 16+ seconds early. Near the
                        // start, a missing gain is terminal and the finally below clears any
                        // prepared state so a stale plan never survives.
                        val liveDuration =
                            exo.duration.takeIf { it > 0L } ?: durationMs
                        val farTarget =
                            resolveTarget(
                                candidate.mediaId,
                                liveDuration,
                                exo.currentPosition,
                                exo.playbackParameters.speed,
                            )
                        if (farTarget.delayMs > CROSSFADE_GAIN_WAIT_MS) {
                            noteTarget(farTarget, candidate.mediaId, "schedule")
                            currentTarget = farTarget
                            fadeMs = farTarget.fadeMs
                            planNextId =
                                if (farTarget.plan != null) candidate.mediaId else null
                            delay(farTarget.delayMs - CROSSFADE_GAIN_WAIT_MS)
                            continue
                        }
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
                                prepareTrueMixOnce(savedPlan, confirmed.mediaId)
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
                    fun beginAdaptiveFallback(fallbackReason: String): Boolean {
                        val fallbackFadeMs =
                            currentTarget.fadeMs.takeIf { it > 0L } ?: plan.fadeDurationMs
                        val fallbackSkipReason =
                            when {
                                fallbackFadeMs <= 0L -> "fade_zero"
                                effectiveCrossfadeSeconds() <= 0 -> "disabled"
                                closed -> "closed"
                                exo.isExternalMode() -> "external"
                                mode.repeat == Player.REPEAT_MODE_ONE -> "repeat_one"
                                !exo.supportsTrueCrossfade -> "unsupported"
                                exo.currentMediaItem?.mediaId != id -> "id_changed"
                                !exo.isPlaying -> "not_playing"
                                currentMusicId() == null -> "ineligible"
                                prefetchPlayableId(currentNext.mediaId) == null -> "ineligible"
                                else -> null
                            }
                        setPreparedTrueMix(false)
                        if (fallbackSkipReason != null) {
                            app.platform.logCrossfade(
                                "adaptive fallback skipped outgoing=$id " +
                                    "next=${currentNext.mediaId} reason=$fallbackSkipReason"
                            )
                            return false
                        }
                        val fallbackCurve =
                            mixCurve(currentTarget.kind == CrossfadeTransitionKind.MIX)
                        if (fallbackCurve == CrossfadeCurve.MIX) {
                            app.platform.logCrossfade(
                                "begin mix crossfade outgoing=$id next=${currentNext.mediaId} " +
                                    "kind=adaptiveMix trueMix=false " +
                                    "bpm=${currentTarget.outgoingBpm}/${currentTarget.incomingBpm} " +
                                    "confidence=${currentTarget.outgoingConfidence}/${currentTarget.incomingConfidence} " +
                                    "fadeMs=$fallbackFadeMs configuredMs=$configuredFadeMs " +
                                    "adaptive=${currentTarget.adaptive} " +
                                    "fallbackReason=$fallbackReason " +
                                    "gain=${target?.gainDb ?: info?.gainDb} " +
                                    "source=${target?.source} peak=${info?.peak}"
                            )
                            if (exo.beginMixCrossfade(fallbackFadeMs)) return true
                            app.platform.logCrossfade(
                                "begin mix crossfade rejected outgoing=$id " +
                                    "next=${currentNext.mediaId} kind=adaptiveMix trueMix=false " +
                                    "fallbackReason=$fallbackReason " +
                                    "fadeMs=$fallbackFadeMs " +
                                    "reason=begin_false; falling back to normal advance"
                            )
                            return false
                        }
                        app.platform.logCrossfade(
                            "begin crossfade outgoing=$id next=${currentNext.mediaId} " +
                                "kind=crossfade trueMix=false " +
                                "fadeMs=$fallbackFadeMs configuredMs=$configuredFadeMs " +
                                "adaptive=${currentTarget.adaptive} " +
                                "fallbackReason=$fallbackReason " +
                                "gain=${target?.gainDb ?: info?.gainDb} " +
                                "source=${target?.source} peak=${info?.peak}"
                        )
                        return exo.beginCrossfade(fallbackFadeMs)
                    }
                    val planPrepared =
                        exo.hasPreparedMix(plan) ||
                            prepareTrueMixOnce(plan, currentNext.mediaId)
                    if (!planPrepared) {
                        app.platform.logCrossfade(
                            "true mix prepare failed outgoing=$id next=${currentNext.mediaId} " +
                                "kind=trueMix fallbackReason=prepare_failed " +
                                "bpm=${currentTarget.outgoingBpm}/${currentTarget.incomingBpm} " +
                                "confidence=${currentTarget.outgoingConfidence}/${currentTarget.incomingConfidence} " +
                                "fadeMs=${plan.fadeDurationMs} " +
                                "delay=${currentTarget.delayMs} " +
                                "reason=prepare_failed; falling back to adaptive"
                        )
                        if (beginAdaptiveFallback("prepare_failed")) {
                            transitionStarted = true
                            return@launch
                        }
                        skip("begin_rejected", id)
                        crossfadeStartKey = null
                        resumeDeferredGainWork()
                        return@launch
                    }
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
                        transitionStarted = true
                        setPreparedTrueMix(false)
                        return@launch
                    }
                    setPreparedTrueMix(false)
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
                            "reason=begin_false; falling back to adaptive"
                    )
                    if (beginAdaptiveFallback("begin_true_mix_rejected")) {
                        transitionStarted = true
                        return@launch
                    }
                    skip("begin_rejected", id)
                    crossfadeStartKey = null
                    resumeDeferredGainWork()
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
                if (
                    mixCurve(currentTarget.kind == CrossfadeTransitionKind.MIX) ==
                        CrossfadeCurve.MIX
                ) {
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
                    setPreparedTrueMix(false)
                    if (exo.beginMixCrossfade(fadeMs)) {
                        transitionStarted = true
                        return@launch
                    }
                    app.platform.logCrossfade(
                        "begin mix crossfade rejected outgoing=$id " +
                            "next=${currentNext.mediaId} kind=adaptiveMix trueMix=false " +
                            "fallbackReason=begin_position_or_state fadeMs=$fadeMs " +
                            "reason=begin_false; falling back to normal advance"
                    )
                    crossfadeStartKey = null
                    resumeDeferredGainWork()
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
                setPreparedTrueMix(false)
                if (exo.beginCrossfade(fadeMs)) {
                    transitionStarted = true
                    return@launch
                }
                // No true overlap was possible. The composite keeps the normal transition; no
                // fade-out/fade-in is applied.
                skip("begin_rejected", id)
                crossfadeStartKey = null
                resumeDeferredGainWork()
                return@launch
            } finally {
                if (crossfadeSchedule === selfJob) {
                    crossfadeSchedule = null
                    if (!transitionStarted) {
                        crossfadeStartKey = null
                        clearPreparedTrueMix()
                    }
                }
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
        cueInvalidatedUntilEvent = false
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
            refreshCueState()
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
        cueInvalidatedUntilEvent = false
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
            refreshCueState()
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
        cueInvalidatedUntilEvent = false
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
        cueInvalidatedUntilEvent = false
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
        cueInvalidatedUntilEvent = false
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
        cueInvalidatedUntilEvent = false
        resetCueStallTimer()
        moodPendingStart?.cancel()
        moodPendingStart = null
        cancelMoodObservers()
        interruptMoodContinuation(clearActive = true, resetPrompt = true, markCancelled = false)
        resetMoodQueueState()
        cancelCrossfadeTransition(installQueueBlendWindow = false)
        publishIdleInteraction("clear")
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
            refreshCueState()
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
        refreshCueState()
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
        refreshCueState()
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
        refreshCueState()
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
        val blending =
            queueBlendPending || queueBlendActive || pendingQueueBlendHandoff
        if (!restoring && !editing && app.startupError.value.isEmpty()) {
            if (cleanupPosition == null && !blending)
                rememberPosition(
                    exo.currentMediaItem?.mediaId,
                    exo.currentPosition,
                    exo.duration,
                    completed = exo.playbackState == Player.STATE_ENDED,
                )
            val rawPosition =
                cleanupPosition
                    ?: if (blending) 0L else exo.currentPosition.coerceAtLeast(0)
            saves.trySend(
                Saved(
                    version = version,
                    ids = ids,
                    path = path,
                    cursor = cursor,
                    position =
                        rawPosition.let {
                            if (!blending && exo.duration > 0 && it >= exo.duration) 0 else it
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
            // Preserve 32 previous selections, the current item and the raised lookahead.
            restoredPath = restoredPath.take(32 + 1 + WINDOW_MAX_ITEMS)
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
        exo.setNextCueChangedListener(null)
        lastPrefetchKey = null
        // Teardown must not launch a fresh gain resolve from the cancel path.
        deferredGainRefresh = false
        cancelCrossfadeTransition()
        publishIdleInteraction("close")
        invalidateCueState()
        if (app.playbackInteraction.value != PlaybackInteractionState.Idle) {
            publishInteraction(PlaybackInteractionState.Idle)
        }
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
