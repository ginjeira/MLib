package app.spotygram

import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import kotlin.math.abs

/**
 * Composite player that owns two ExoPlayers so consecutive tracks can overlap.
 *
 * The active engine holds `previous + current`; the inactive engine preloads `next` (never the
 * active engine, which would auto-advance and double-play during the overlap). The logical
 * timeline exposed to MediaSession is synthesized as `previous, current, next`, and the logical
 * current item stays on the outgoing track until the handoff.
 *
 * If the incoming engine is not ready, [beginCrossfade] skips the overlap and appends `next` to
 * the active engine so playback continues with the normal transition; no fade is applied.
 */
@UnstableApi
class CrossfadePlayer(
    private val engineA: ExoPlayer,
    private val engineB: ExoPlayer,
    private val text: CrossfadeText,
    gainProcessorA: GainAudioProcessor = GainAudioProcessor(),
    gainProcessorB: GainAudioProcessor = GainAudioProcessor(),
) : ForwardingSimpleBasePlayer(engineA) {
    private val effectsA = AudioEffects(engineA, "A", gainProcessorA)
    private val effectsB = AudioEffects(engineB, "B", gainProcessorB)
    private val handler = Handler(engineA.applicationLooper)
    private val machine = TrueCrossfadeMachine()

    private var logicalItems: List<MediaItem> = emptyList()
    private var currentIndex = 0
    private var logicalRepeatMode = Player.REPEAT_MODE_OFF
    private var logicalShuffle = false
    private var logicalPlayWhenReady = false
    private var userVolume = runCatching { engineA.volume }.getOrDefault(1f).coerceIn(0f, 1f)
    private var audioAttributes: AudioAttributes = engineA.audioAttributes
    private var active: ExoPlayer = engineA
    private var externalMode = false
    private var outgoingEngine: ExoPlayer? = null
    private var incomingEngine: ExoPlayer? = null
    private var currentGains = CrossfadeGains.IDLE
    private var nextTargetGainDb: Float? = null
    private var nextTargetPeak: Float? = null
    private var currentTargetGainDb: Float? = null
    private var currentTargetPeak: Float? = null
    private var lastTickLogProgress = -1
    private var pendingDiscontinuity: Pair<Int, Long>? = null
    private var normalAdvanceArmed = false
    private var userPlaybackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
    private var preparedMixPlan: MixTransitionPlan? = null
    private var activeMixPlan: MixTransitionPlan? = null
    private var blendPreparedItem: MediaItem? = null
    private var queueBlendActive = false
    private var queueBlendWindow: List<MediaItem>? = null
    private var queueBlendIndex = 0
    private var queueBlendIncomingItem: MediaItem? = null
    private val phaseLock = MixPhaseLock()
    private var phaseLockLastAppliedSpeed: Float? = null
    private var phaseLockLastLogMs = 0L
    private var phaseLockTicks = 0
    private var phaseLockInitialErrorMs = 0.0
    private var phaseLockInitialErrorBeats = 0.0
    private var phaseLockLastErrorMs = 0.0
    private var phaseLockLastErrorBeats = 0.0
    private var phaseLockMaxApplied = 0.0
    private var phaseLockMinApplied = 0.0
    private var phaseLockLastReason = "idle"
    private var released = false
    private var exitingExternal = false
    private var handoffInProgress = false
    /** Set as soon as the handoff commits the logical window/index switch. */
    private var handoffCommitted = false
    private var handoffListener: ((MediaItem?) -> Unit)? = null
    private var externalItemListener: ((MediaItem) -> Unit)? = null
    private var uiStateListener: ((CrossfadeUiState) -> Unit)? = null
    private var nextCueChangedListener: (() -> Unit)? = null
    private var lastNotifiedNextCuePrepared: Boolean? = null
    private var preloadRetryItemId: String? = null
    private var preloadRetryUsed = false
    private var preloadRetryPending = false
    /** Intercepts the music Next command; return true when the command was handled. */
    var nextCommandHandler: (() -> Boolean)? = null
    private var bypassNextCommandHandler = false
    private val engineAPlayWhenReadyListener = enginePlayWhenReadyListener(engineA)
    private val engineBPlayWhenReadyListener = enginePlayWhenReadyListener(engineB)

    // Notification/Auto metadata is switched only when an overlap actually starts or ends; the
    // ramp ticker never rewrites it.
    private var metadataMode = CrossfadeMetadataMode.NONE
    private var metadataLabel = ""
    private var metadataArtwork: ByteArray? = null
    private var transitionKind = CrossfadeTransitionKind.CROSSFADE

    private val ticker =
        object : Runnable {
            override fun run() = tick()
        }
    private val phaseLockTicker =
        object : Runnable {
            override fun run() = phaseLockTick()
        }
    private val preloadRetryRunnable =
        object : Runnable {
            override fun run() = runPreloadRetry()
        }

    init {
        engineA.addListener(engineAPlayWhenReadyListener)
        engineB.addListener(engineBPlayWhenReadyListener)
        applyEngineRepeat()
        applyVolumes()
    }

    fun setHandoffListener(listener: (MediaItem?) -> Unit) {
        handoffListener = listener
        Log.d(TAG, "listener registered name=handoff")
    }

    /** Notified when a Next/Previous seek switches to another external queue item. */
    fun setExternalItemListener(listener: ((MediaItem) -> Unit)?) {
        externalItemListener = listener
        Log.d(TAG, "listener registered name=externalItem present=${listener != null}")
    }

    /** Publishes presentation-ready snapshots to the in-process UI state. */
    fun setUiStateListener(listener: ((CrossfadeUiState) -> Unit)?) {
        uiStateListener = listener
        Log.d(TAG, "listener registered name=uiState present=${listener != null}")
    }

    /** Notified when inactive-engine next-cue readiness (or eligibility) may have changed. */
    fun setNextCueChangedListener(listener: (() -> Unit)?) {
        nextCueChangedListener = listener
        if (listener != null) lastNotifiedNextCuePrepared = null
        Log.d(TAG, "listener registered name=nextCueChanged present=${listener != null}")
    }

    /** True while an external (HTTP/HLS) stream owns the active engine. */
    fun isExternalMode(): Boolean = externalMode

    /** True when the inactive engine holds the logical next item in a prepared state. */
    fun isNextCuePrepared(): Boolean {
        if (released || externalMode) return false
        if (logicalRepeatMode == Player.REPEAT_MODE_ONE) return false
        val next = logicalItems.getOrNull(currentIndex + 1) ?: return false
        val incoming = other(active)
        if (incoming.currentMediaItem?.mediaId != next.mediaId) return false
        return incoming.playbackState == Player.STATE_READY
    }

    /**
     * User-action recovery for a stalled next cue (MCat-style re-cue near the end): force a
     * fresh load/prepare of the logical next item on the inactive engine when it is not ready
     * and no prepared/active mix or queue blend owns the engines. Returns true when a retry
     * was armed.
     */
    fun retryNextCue(): Boolean {
        if (released || externalMode) return false
        if (logicalRepeatMode == Player.REPEAT_MODE_ONE) return false
        if (activeMixPlan != null || preparedMixPlan != null) return false
        if (queueBlendActive || blendPreparedItem != null) return false
        if (handoffInProgress) return false
        if (machine.phase == CrossfadePhase.CROSSFADING || machine.phase == CrossfadePhase.HANDOFF) {
            return false
        }
        val next = logicalItems.getOrNull(currentIndex + 1) ?: return false
        if (isNextCuePrepared()) return false
        val target = other(active)
        val previousState = target.playbackState
        val previousId = target.currentMediaItem?.mediaId
        handler.removeCallbacks(preloadRetryRunnable)
        preloadRetryPending = false
        preloadRetryItemId = next.mediaId
        preloadRetryUsed = false
        val hadSameItem =
            previousId == next.mediaId && target.mediaItemCount == 1
        if (hadSameItem) {
            // preloadNext() treats an already-loaded item as a no-op, so clear/rewind the
            // inactive target first to recover stalled BUFFERING/error/idle preloads.
            runCatching {
                    target.playWhenReady = false
                    target.seekTo(0)
                    target.clearMediaItems()
                }
                .onFailure {
                    Log.w(TAG, "retry next cue clear failed engine=${labelOf(target)}", it)
                }
        }
        val armed =
            try {
                preloadNext()
                true
            } catch (t: Exception) {
                Log.e(
                    TAG,
                    "retry next cue preload failed engine=${labelOf(target)} nextId=${next.mediaId}",
                    t,
                )
                false
            }
        Log.d(
            TAG,
            "retry next cue engine=${labelOf(target)} nextId=${next.mediaId} " +
                "armed=$armed hadSameItem=$hadSameItem previousState=$previousState " +
                "previousMediaId=${previousId.orEmpty()} " +
                "state=${target.playbackState} " +
                "currentMediaId=${target.currentMediaItem?.mediaId.orEmpty()}",
        )
        if (armed) notifyNextCueChanged(force = true, reason = "retry_cue")
        return armed
    }

    private fun notifyNextCueChanged(force: Boolean = false, reason: String = "") {
        if (released) return
        val prepared = isNextCuePrepared()
        val changed = lastNotifiedNextCuePrepared != prepared
        lastNotifiedNextCuePrepared = prepared
        if (!force && !changed) return
        val nextId = logicalItems.getOrNull(currentIndex + 1)?.mediaId
        val incoming = other(active)
        val listener = nextCueChangedListener
        Log.d(
            TAG,
            "next cue changed reason=${reason.ifEmpty { "none" }} changed=$changed " +
                "forced=$force prepared=$prepared nextId=$nextId active=${labelOf(active)} " +
                "incomingMediaId=${incoming.currentMediaItem?.mediaId} " +
                "incomingState=${incoming.playbackState} " +
                "incomingPlayWhenReady=${incoming.playWhenReady} listener=${listener != null}",
        )
        if (listener == null) return
        runCatching { listener() }
            .onFailure { Log.w(TAG, "next cue listener failed", it) }
    }

    private fun onEngineCueRelevantChange(engine: ExoPlayer, kind: String, detail: String) {
        if (released || exitingExternal) return
        val inactive = engine !== active
        val prepared = isNextCuePrepared()
        val label = labelOf(engine)
        val state = engine.playbackState
        val currentId = engine.currentMediaItem?.mediaId
        val expectedNext = logicalItems.getOrNull(currentIndex + 1)?.mediaId
        if (inactive) {
            val changed = lastNotifiedNextCuePrepared != prepared
            Log.d(
                TAG,
                "inactive engine=$label $kind=$detail state=$state currentMediaId=$currentId " +
                    "nextId=$expectedNext playWhenReady=${engine.playWhenReady} " +
                    "nextCuePrepared=$prepared changed=$changed",
            )
            if (kind == "error") {
                scheduleInactivePreloadRetry(
                    engine,
                    if (currentId != null && currentId == expectedNext) currentId else expectedNext,
                    "error",
                )
            }
            invalidateState()
            notifyNextCueChanged(force = true, reason = "inactive_$kind")
        } else if (kind == "error") {
            Log.e(
                TAG,
                "active engine=$label error=$detail state=$state currentMediaId=$currentId " +
                    "nextId=$expectedNext playWhenReady=${engine.playWhenReady} " +
                    "nextCuePrepared=$prepared",
            )
            invalidateState()
            notifyNextCueChanged(force = true, reason = "active_error")
        }
    }

    /**
     * Ends an active overlap/mix immediately on the incoming engine without applying a fade.
     * Handoff ordering, target gain transfer and phase-lock restoration follow [finishHandoff].
     */
    fun finishTransitionNow(): Boolean {
        if (released || externalMode || handoffInProgress) return false
        val phase = machine.phase
        if (phase != CrossfadePhase.CROSSFADING && phase != CrossfadePhase.HANDOFF) return false
        val outgoing = outgoingEngine ?: return false
        val incoming = incomingEngine ?: return false
        if (outgoing === incoming || incoming.currentMediaItem == null) return false
        if (phase == CrossfadePhase.CROSSFADING) {
            val tick = machine.tick(machine.startedAtMs + machine.fadeMs.coerceAtLeast(1L))
            if (tick.phase != CrossfadePhase.HANDOFF) return false
        }
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(phaseLockTicker)
        val indexBefore = currentIndex
        handoffCommitted = false
        return try {
            currentGains = CrossfadeGains(0f, 1f)
            applyVolumes()
            publishUiState(CrossfadePhase.HANDOFF, 1f, machine.fadeMs)
            finishHandoff()
            handoffCommitted = false
            true
        } catch (t: Exception) {
            if (handoffCommitted || currentIndex != indexBefore) {
                // The handoff already committed the logical item/window switch before a later
                // step failed. A queue blend resets the new queue to index 0, so an index
                // comparison alone cannot detect it; finalize the switch instead of returning
                // false so callers do not hard-skip again onto a second track.
                Log.e(TAG, "finishTransitionNow failed after handoff advanced; finalizing", t)
                runCatching {
                    outgoingEngine = null
                    incomingEngine = null
                    currentGains = CrossfadeGains.IDLE
                    preparedMixPlan = null
                    activeMixPlan = null
                    blendPreparedItem = null
                    queueBlendActive = false
                    queueBlendWindow = null
                    queueBlendIndex = 0
                    queueBlendIncomingItem = null
                    resetPhaseLockTracking()
                    machine.completeHandoff()
                    normalAdvanceArmed = false
                    active = incoming
                    currentTargetGainDb = nextTargetGainDb
                    currentTargetPeak = nextTargetPeak
                    nextTargetGainDb = null
                    nextTargetPeak = null
                    applyEngineRepeat()
                    setPlayer(incoming)
                    active.playWhenReady = logicalPlayWhenReady
                    applyVolumes()
                    transitionKind = CrossfadeTransitionKind.CROSSFADE
                    publishUiState(CrossfadePhase.IDLE)
                    invalidateState()
                }
                handoffCommitted = false
                true
            } else {
                Log.e(TAG, "finishTransitionNow failed; cancelling transition", t)
                handoffCommitted = false
                runCatching { cancelCrossfade() }
                false
            }
        }
    }

    /**
     * Swaps the current external stream URI in place while keeping the logical queue, index,
     * media id, metadata and now-playing identity unchanged. The inactive engine is untouched
     * and [externalItemListener] is not notified because the station itself did not change.
     */
    fun replaceCurrentExternalStream(
        uri: String,
        mimeType: String?,
        isLive: Boolean = true,
    ): Boolean {
        if (released || !externalMode) return false
        if (!isExternalStreamUri(uri)) return false
        if (currentIndex !in logicalItems.indices) return false
        val current = logicalItems.getOrNull(currentIndex) ?: return false
        val oldMediaId = current.mediaId.trim()
        if (oldMediaId.isEmpty()) return false
        if (active.currentMediaItem?.mediaId != oldMediaId) return false
        val metadata = current.mediaMetadata
        val live = isLive || current.liveConfiguration != MediaItem.LiveConfiguration.UNSET
        val newItem =
            radioNativeMediaItem(
                uri = uri,
                title = metadata?.title?.toString().orEmpty(),
                artist = metadata?.artist?.toString(),
                artworkUri = metadata?.artworkUri?.toString(),
                mimeType = mimeType,
                isLive = live,
                mediaId = oldMediaId,
            )
        if (newItem.mediaId != oldMediaId) return false
        val updated = logicalItems.toMutableList().apply { this[currentIndex] = newItem }
        return try {
            active.setMediaItems(listOf(newItem), 0, C.TIME_UNSET)
            logicalItems = updated
            clearMetadata(invalidate = false)
            active.prepare()
            active.playWhenReady = logicalPlayWhenReady
            if (logicalPlayWhenReady) active.play()
            invalidateState()
            true
        } catch (error: Exception) {
            Log.e(TAG, "replace external stream failed uri=$uri", error)
            false
        }
    }

    /** True while the notification/Auto metadata carries the crossfade label and badge. */
    val isCrossfadeMetadataActive: Boolean
        get() = metadataMode != CrossfadeMetadataMode.NONE

    fun setEqualizerCurve(curve: EqualizerCurve) {
        effectsA.setEqualizerCurve(curve)
        effectsB.setEqualizerCurve(curve)
    }

    fun setNormalization(enabled: Boolean, preampDb: Float) {
        effectsA.setNormalization(enabled, preampDb)
        effectsB.setNormalization(enabled, preampDb)
    }

    fun setNormalizationLimiter(config: LimiterConfig?) {
        effectsA.setNormalizationLimiter(config)
        effectsB.setNormalizationLimiter(config)
    }

    fun setNormalizationBypass(bypass: Boolean) {
        effectsA.setNormalizationBypass(bypass)
        effectsB.setNormalizationBypass(bypass)
    }

    /** Applies to the audible engine; the preloaded next track keeps its own gain. */
    fun setTrackReplayGain(gainDb: Float?, peak: Float?) {
        val engine = if (active === engineA) "A" else "B"
        currentTargetGainDb = gainDb
        currentTargetPeak = peak
        if (active === engineA) effectsA.setTrackReplayGain(gainDb, peak)
        else effectsB.setTrackReplayGain(gainDb, peak)
        Log.d(TAG, "track target engine=$engine gain=$gainDb peak=$peak")
    }

    fun setNextTrackReplayGain(gainDb: Float?, peak: Float?) {
        if (released || externalMode) return
        val engine = if (active === engineA) "B" else "A"
        if (gainDb == null && peak == null && transitionInProgress() && nextTargetGainDb != null) {
            Log.d(
                TAG,
                "next replay gain clear ignored during transition engine=$engine " +
                    "preserved=${nextTargetGainDb}",
            )
            return
        }
        nextTargetGainDb = gainDb
        nextTargetPeak = peak
        if (active === engineA) effectsB.setTrackReplayGain(gainDb, peak)
        else effectsA.setTrackReplayGain(gainDb, peak)
        Log.d(TAG, "next target engine=$engine gain=$gainDb peak=$peak")
    }

    /** Enables the measured path on both engines; each keeps its own attenuation factor. */
    fun setGainEnabled(enabled: Boolean) {
        effectsA.setGainEnabled(enabled)
        effectsB.setGainEnabled(enabled)
        applyVolumes()
        Log.d(TAG, "measured gain enabled=$enabled ${engineVolumes()}")
    }

    /** Applies the resolved final gain to the audible engine and refreshes its volume factor. */
    fun setTrackGain(gainDb: Float?) {
        val engine = if (active === engineA) "A" else "B"
        if (gainDb == null && transitionInProgress() && currentTargetGainDb != null) {
            Log.d(
                TAG,
                "measured track clear ignored during transition engine=$engine " +
                    "preserved=$currentTargetGainDb",
            )
            return
        }
        currentTargetGainDb = gainDb
        currentTargetPeak = null
        if (active === engineA) effectsA.setTrackGain(gainDb)
        else effectsB.setTrackGain(gainDb)
        applyVolumes()
        Log.d(TAG, "measured track target engine=$engine gain=$gainDb")
    }

    /** First automatic transition: start the new item at its target without an old-gain ramp. */
    fun setTrackGainImmediate(gainDb: Float?) {
        val engine = if (active === engineA) "A" else "B"
        currentTargetGainDb = gainDb
        currentTargetPeak = null
        if (active === engineA) effectsA.setTrackGainImmediate(gainDb)
        else effectsB.setTrackGainImmediate(gainDb)
        applyVolumes()
        Log.d(TAG, "measured track target immediate engine=$engine gain=$gainDb")
    }

    /** Applies the resolved final gain to the preloaded engine; never re-applied at handoff. */
    fun setNextTrackGain(gainDb: Float?) {
        if (released || externalMode) return
        val engine = if (active === engineA) "B" else "A"
        if (gainDb == null) {
            clearNextTarget("measured")
            return
        }
        nextTargetGainDb = gainDb
        nextTargetPeak = null
        if (active === engineA) effectsB.setTrackGain(gainDb)
        else effectsA.setTrackGain(gainDb)
        applyVolumes()
        Log.d(TAG, "measured next target engine=$engine gain=$gainDb")
    }

    /** True while an overlap is active or a true-mix transition is prepared on the other engine. */
    private fun transitionInProgress(): Boolean =
        machine.phase == CrossfadePhase.CROSSFADING ||
            machine.phase == CrossfadePhase.HANDOFF ||
            activeMixPlan != null ||
            preparedMixPlan != null

    fun prepareTrueMix(plan: MixTransitionPlan): Boolean {
        if (released || externalMode) return false
        if (!isUsableMixPlan(plan)) return false
        if (activeMixPlan != null) return false
        if (machine.phase == CrossfadePhase.CROSSFADING || machine.phase == CrossfadePhase.HANDOFF) {
            return false
        }
        val next = logicalItems.getOrNull(currentIndex + 1) ?: return false
        val incoming = other(active)
        if (incoming === active) return false
        if (incoming.currentMediaItem?.mediaId != next.mediaId) return false
        return try {
            if (preparedMixPlan != null) clearPreparedMixState(rewindIncoming = true)
            if (incoming.playbackState == Player.STATE_IDLE) {
                incoming.prepare()
            }
            if (incoming.playbackState == Player.STATE_IDLE) return false
            incoming.pause()
            incoming.playWhenReady = false
            val mixSpeed = incomingMixPlaybackSpeed(plan)
            incoming.playbackParameters = PlaybackParameters(mixSpeed, 1f)
            val incomingPositionBefore = runCatching { incoming.currentPosition }.getOrDefault(-1L)
            val needsSeek =
                abs(incomingPositionBefore - plan.incomingStartMs) > MIX_SEEK_TOLERANCE_MS
            if (needsSeek) {
                incoming.seekTo(plan.incomingStartMs)
            }
            val incomingPositionAfter = runCatching { incoming.currentPosition }.getOrDefault(-1L)
            applyVolumes()
            preparedMixPlan = plan
            Log.d(
                TAG,
                "prepare true mix incoming=${labelOf(incoming)} next=${next.mediaId} " +
                    "outgoingStartMs=${plan.outgoingStartMs} " +
                    "incomingStartMs=${plan.incomingStartMs} fadeMs=${plan.fadeDurationMs} " +
                    "beats=${plan.beats} ratio=${plan.incomingTempoRatio} " +
                    "confidence=${plan.confidence} incomingSpeed=$mixSpeed pitch=1 " +
                    "userSpeed=${userPlaybackParameters.speed} " +
                    "incomingBeforeMs=$incomingPositionBefore seek=$needsSeek " +
                    "incomingAfterMs=$incomingPositionAfter",
            )
            true
        } catch (t: Exception) {
            Log.e(TAG, "prepare true mix failed; restoring incoming", t)
            preparedMixPlan = null
            restoreMixIncoming(incoming, rewind = true, pause = true)
            false
        }
    }

    fun beginTrueMix(plan: MixTransitionPlan): Boolean {
        if (released || externalMode) return false
        if (!isUsableMixPlan(plan)) return false
        if (activeMixPlan != null) return false
        val prepared = preparedMixPlan
        if (prepared == null || !sameMixPlan(prepared, plan)) {
            if (prepared != null) abortPreparedTrueMix()
            return false
        }
        val next = logicalItems.getOrNull(currentIndex + 1)
        if (next == null || logicalRepeatMode == Player.REPEAT_MODE_ONE) {
            abortPreparedTrueMix()
            return false
        }
        if (machine.phase == CrossfadePhase.CROSSFADING || machine.phase == CrossfadePhase.HANDOFF) {
            return false
        }
        val outgoing = active
        val incoming = other(outgoing)
        val incomingMediaOk = incoming.currentMediaItem?.mediaId == next.mediaId
        val ready =
            incoming.playbackState == Player.STATE_READY && incomingMediaOk
        val outgoingDuration = runCatching { outgoing.duration }.getOrDefault(0L)
        val outgoingPosition = runCatching { outgoing.currentPosition }
            .getOrDefault(-1L)
            .coerceAtLeast(0L)
        val incomingPositionRaw = runCatching { incoming.currentPosition }.getOrDefault(-1L)
        val incomingPosition = if (incomingPositionRaw >= 0L) incomingPositionRaw else -1L
        val outgoingErrorMs = outgoingPosition - plan.outgoingStartMs
        val incomingErrorMs =
            if (incomingPosition >= 0L) incomingPosition - plan.incomingStartMs else 0L
        val outgoingBeatMs = plan.fadeDurationMs.toDouble() / plan.beats.toDouble()
        val incomingBeatMs = outgoingBeatMs * plan.incomingTempoRatio
        val outgoingErrorBeats =
            if (outgoingBeatMs > 0.0 && outgoingBeatMs.isFinite()) {
                outgoingErrorMs.toDouble() / outgoingBeatMs
            } else {
                0.0
            }
        val incomingErrorBeats =
            if (incomingBeatMs > 0.0 && incomingBeatMs.isFinite()) {
                incomingErrorMs.toDouble() / incomingBeatMs
            } else {
                0.0
            }
        val phaseError =
            if (incomingPosition >= 0L) {
                mixPhaseError(plan, outgoingPosition, incomingPosition)
            } else {
                null
            }
        val positionOk =
            incomingPosition >= 0L &&
                abs(incomingErrorMs) <= MIX_INCOMING_POSITION_TOLERANCE_MS
        val outgoingPositionOk =
            abs(outgoingErrorMs) <= MIX_OUTGOING_POSITION_TOLERANCE_MS
        val outgoingRemaining =
            if (outgoingDuration > 0L) {
                (outgoingDuration - outgoingPosition).coerceAtLeast(0L)
            } else {
                0L
            }
        val enoughOutgoing =
            outgoingDuration > 0L &&
                outgoingRemaining > 0L &&
                outgoingRemaining + MIX_START_TOLERANCE_MS >= plan.fadeDurationMs
        val incomingDuration = runCatching { incoming.duration }.getOrDefault(0L)
        val incomingFadeMs =
            mixTransitionIncomingFadeMs(plan.fadeDurationMs, plan.incomingTempoRatio)
        val enoughIncoming =
            incomingDuration <= 0L ||
                (incomingFadeMs > 0L &&
                    incomingDuration - plan.incomingStartMs >=
                        incomingFadeMs - MIX_START_TOLERANCE_MS)
        val rejectReason =
            when {
                !incomingMediaOk -> "incoming_media"
                !ready -> "incoming_not_ready"
                !positionOk -> "incoming_position"
                !outgoingPositionOk -> "outgoing_position"
                !enoughOutgoing -> "outgoing_tail"
                !enoughIncoming -> "incoming_tail"
                else -> null
            }
        if (rejectReason != null) {
            Log.d(
                TAG,
                "reject true mix reason=$rejectReason kind=trueMix fallback=normal_advance " +
                    "active=${labelOf(outgoing)} incoming=${labelOf(incoming)} " +
                    "ready=$ready positionOk=$positionOk outgoingPositionOk=$outgoingPositionOk " +
                    "outgoingStartMs=${plan.outgoingStartMs} actualOutgoingMs=$outgoingPosition " +
                    "outgoingErrorMs=$outgoingErrorMs outgoingErrorBeats=${fmt(outgoingErrorBeats)} " +
                    "incomingStartMs=${plan.incomingStartMs} actualIncomingMs=$incomingPosition " +
                    "incomingErrorMs=$incomingErrorMs incomingErrorBeats=${fmt(incomingErrorBeats)} " +
                    "incomingToleranceMs=$MIX_INCOMING_POSITION_TOLERANCE_MS " +
                    "outgoingToleranceMs=$MIX_OUTGOING_POSITION_TOLERANCE_MS " +
                    "outgoingMs=$outgoingRemaining incomingDurationMs=$incomingDuration " +
                    "fadeMs=${plan.fadeDurationMs} incomingFadeMs=$incomingFadeMs",
            )
            abortPreparedTrueMix()
            return false
        }
        val outgoingSpeed = outgoing.playbackParameters.speed
        val fade =
            mixTransitionWallFadeMs(
                fadeDurationMs = plan.fadeDurationMs,
                outgoingSpeed = outgoingSpeed,
                outgoingDurationMs = outgoingDuration,
                currentPositionMs = outgoingPosition,
            )
        if (fade <= 0L) {
            Log.d(
                TAG,
                "reject true mix reason=fade_zero kind=trueMix fallback=normal_advance " +
                    "outgoingSpeed=$outgoingSpeed outgoingMs=$outgoingRemaining " +
                    "fadeMediaMs=${plan.fadeDurationMs} outgoingStartMs=${plan.outgoingStartMs} " +
                    "actualOutgoingMs=$outgoingPosition outgoingErrorMs=$outgoingErrorMs",
            )
            abortPreparedTrueMix()
            return false
        }
        if (!machine.begin(nowMs(), fade, logicalRepeatMode, true, ready, curve = CrossfadeCurve.MIX)) {
            Log.d(
                TAG,
                "reject true mix reason=machine_begin kind=trueMix fallback=normal_advance " +
                    "phase=${machine.phase} fadeMs=$fade",
            )
            abortPreparedTrueMix()
            return false
        }
        return try {
            disarmNormalAdvance()
            outgoingEngine = outgoing
            incomingEngine = incoming
            currentGains = CrossfadeGains(1f, 0f)
            lastTickLogProgress = 0
            transitionKind = CrossfadeTransitionKind.MIX
            applyVolumes()
            incoming.playWhenReady = true
            incoming.play()
            resetPhaseLockTracking()
            phaseLock.seed(outgoingPosition, incomingPosition)
            phaseLockInitialErrorMs = phaseError?.phaseErrorMs ?: 0.0
            phaseLockInitialErrorBeats = phaseError?.phaseErrorBeats ?: 0.0
            phaseLockLastErrorMs = phaseLockInitialErrorMs
            phaseLockLastErrorBeats = phaseLockInitialErrorBeats
            phaseLockLastLogMs = nowMs()
            phaseLockLastAppliedSpeed =
                runCatching { incoming.playbackParameters.speed }.getOrNull()
            val (outgoingBpm, incomingBpm) = planBpms(plan)
            Log.d(
                TAG,
                "begin true mix active=${labelOf(outgoing)} incoming=${labelOf(incoming)} " +
                    "kind=trueMix fallbackReason=none " +
                    "bpm=${fmt(outgoingBpm)}/${fmt(incomingBpm)} " +
                    "confidence=${plan.confidence} phraseAligned=${plan.phraseAligned} " +
                    "fadeMs=$fade mediaFadeMs=${plan.fadeDurationMs} " +
                    "outgoingSpeed=$outgoingSpeed beats=${plan.beats} " +
                    "outgoingStartMs=${plan.outgoingStartMs} actualOutgoingMs=$outgoingPosition " +
                    "outgoingErrorMs=$outgoingErrorMs outgoingErrorBeats=${fmt(outgoingErrorBeats)} " +
                    "incomingStartMs=${plan.incomingStartMs} actualIncomingMs=$incomingPosition " +
                    "incomingErrorMs=$incomingErrorMs incomingErrorBeats=${fmt(incomingErrorBeats)} " +
                    "initialPhaseErrorMs=${fmt(phaseLockInitialErrorMs)} " +
                    "initialPhaseErrorBeats=${fmt(phaseLockInitialErrorBeats)} " +
                    "correctionRange=[0.0000,0.0000] " +
                    "ratio=${plan.incomingTempoRatio} initialCompensation=" +
                    "${abs(outgoingErrorMs) > MIX_PHASE_LOCK_INITIAL_COMPENSATION_MS} " +
                    "${engineVolumes()} ${engineSessions()}",
            )
            beginMetadata(fadeMs = fade, mode = CrossfadeMetadataMode.MIX)
            publishUiState(CrossfadePhase.CROSSFADING, 0f, fade)
            activeMixPlan = plan
            preparedMixPlan = null
            handler.postDelayed(ticker, CROSSFADE_STEP_MS)
            handler.postDelayed(phaseLockTicker, MIX_PHASE_LOCK_INTERVAL_MS)
            true
        } catch (t: Exception) {
            Log.e(TAG, "begin true mix failed; resetting", t)
            runCatching { cancelCrossfade() }
            false
        }
    }

    fun beginCrossfade(fadeMs: Long): Boolean =
        beginOverlap(
            fadeMs = fadeMs,
            curve = CrossfadeCurve.EQUAL_POWER,
            kind = CrossfadeTransitionKind.CROSSFADE,
        )

    fun beginMixCrossfade(fadeMs: Long): Boolean =
        beginOverlap(
            fadeMs = fadeMs,
            curve = CrossfadeCurve.MIX,
            kind = CrossfadeTransitionKind.MIX,
        )

    /**
     * Preloads [item] on the inactive engine for a manual blend into a new queue (MIX-04).
     * The outgoing engine keeps playing until [beginQueueBlend] hands off to the new window.
     */
    fun prepareQueueBlend(
        item: MediaItem,
        gainDb: Float? = null,
        peak: Float? = null,
    ): Boolean {
        if (released || externalMode) return false
        if (isExternalMediaItem(item)) return false
        if (activeMixPlan != null || preparedMixPlan != null || queueBlendActive) return false
        if (machine.phase == CrossfadePhase.CROSSFADING || machine.phase == CrossfadePhase.HANDOFF) {
            return false
        }
        val outgoing = active
        val incoming = other(outgoing)
        if (incoming === outgoing) return false
        return try {
            blendPreparedItem = null
            queueBlendWindow = null
            queueBlendIndex = 0
            queueBlendIncomingItem = null
            clearNextTarget("queue blend")
            incoming.pause()
            incoming.playWhenReady = false
            incoming.setMediaItems(listOf(item), 0, 0)
            incoming.prepare()
            if (gainDb != null || peak != null) {
                nextTargetGainDb = gainDb
                nextTargetPeak = peak
                if (peak != null) effectsOf(incoming).setTrackReplayGain(gainDb, peak)
                else effectsOf(incoming).setTrackGain(gainDb)
            }
            applyVolumes()
            blendPreparedItem = item
            Log.d(
                TAG,
                "prepare queue blend outgoing=${labelOf(outgoing)} incoming=${labelOf(incoming)} " +
                    "item=${item.mediaId} gain=$gainDb peak=$peak",
            )
            true
        } catch (t: Exception) {
            Log.e(TAG, "prepare queue blend failed; restoring incoming", t)
            abortQueueBlendPrepared(rewind = true, clearItems = true, force = true)
            false
        }
    }

    /** True when the inactive engine has [itemId] ready as the queue-blend target. */
    fun isQueueBlendPrepared(itemId: String): Boolean {
        if (released || externalMode) return false
        val prepared = blendPreparedItem ?: return false
        if (prepared.mediaId != itemId) return false
        val incoming = other(active)
        if (incoming.currentMediaItem?.mediaId != itemId) return false
        return incoming.playbackState == Player.STATE_READY
    }

    /**
     * Starts an immediate timed MIX overlap toward the prepared queue-blend target. The
     * outgoing engine stays active/logical until the handoff, when [window] replaces the
     * logical timeline at [index] (new queue index 0) atomically.
     */
    fun beginQueueBlend(
        window: List<MediaItem>,
        index: Int,
        fadeMs: Long,
        gainDb: Float? = null,
        peak: Float? = null,
    ): Boolean {
        if (released || externalMode) return false
        val prepared = blendPreparedItem ?: return false
        if (index !in window.indices) {
            abortQueueBlendPrepared(rewind = true)
            return false
        }
        val incomingItem = window[index]
        if (incomingItem.mediaId != prepared.mediaId) {
            abortQueueBlendPrepared(rewind = true)
            return false
        }
        if (activeMixPlan != null || preparedMixPlan != null) return false
        if (machine.phase == CrossfadePhase.CROSSFADING) {
            if (!crossfadeMachineOverdue(nowMs(), machine.startedAtMs, machine.fadeMs)) {
                Log.d(TAG, "begin queue blend rejected: overlap already running")
                return false
            }
            runCatching { cancelCrossfade() }
            return false
        }
        if (machine.phase == CrossfadePhase.HANDOFF) return false
        val outgoing = active
        val incoming = other(outgoing)
        if (incoming === outgoing) return false
        val ready =
            incoming.playbackState == Player.STATE_READY &&
                incoming.currentMediaItem?.mediaId == incomingItem.mediaId
        val fade =
            trueCrossfadeFadeMs(
                outgoing.duration,
                outgoing.currentPosition,
                fadeMs,
                outgoing.playbackParameters.speed,
            )
        if (
            logicalRepeatMode == Player.REPEAT_MODE_ONE ||
                !ready ||
                fade <= 0L
        ) {
            Log.d(
                TAG,
                "reject queue blend ready=$ready fadeMs=$fade repeat=$logicalRepeatMode " +
                    "fallback=normal_start",
            )
            abortQueueBlendPrepared(rewind = true)
            machine.reset()
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            return false
        }
        if (!machine.begin(nowMs(), fade, logicalRepeatMode, true, ready, curve = CrossfadeCurve.MIX)) {
            Log.d(
                TAG,
                "reject queue blend reason=machine_begin phase=${machine.phase} fadeMs=$fade",
            )
            abortQueueBlendPrepared(rewind = true)
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            return false
        }
        return try {
            disarmNormalAdvance()
            outgoingEngine = outgoing
            incomingEngine = incoming
            if (gainDb != null || peak != null) {
                nextTargetGainDb = gainDb
                nextTargetPeak = peak
                if (peak != null) effectsOf(incoming).setTrackReplayGain(gainDb, peak)
                else if (gainDb != null) effectsOf(incoming).setTrackGain(gainDb)
            }
            currentGains = CrossfadeGains(1f, 0f)
            lastTickLogProgress = 0
            transitionKind = CrossfadeTransitionKind.MIX
            applyVolumes()
            incoming.playWhenReady = true
            incoming.play()
            blendPreparedItem = null
            queueBlendActive = true
            queueBlendWindow = window
            queueBlendIndex = index
            queueBlendIncomingItem = incomingItem
            Log.d(
                TAG,
                "begin queue blend active=${labelOf(outgoing)} incoming=${labelOf(incoming)} " +
                    "outgoing=${logicalItems.getOrNull(currentIndex)?.mediaId} " +
                    "incomingId=${incomingItem.mediaId} fadeMs=$fade " +
                    "targetGain=$nextTargetGainDb targetPeak=$nextTargetPeak " +
                    "userVolume=$userVolume gains=$currentGains ${engineVolumes()} " +
                    "${engineSessions()}",
            )
            beginMetadata(fadeMs = fade, mode = CrossfadeMetadataMode.MIX)
            publishUiState(CrossfadePhase.CROSSFADING, 0f, fade)
            handler.postDelayed(ticker, CROSSFADE_STEP_MS)
            true
        } catch (t: Exception) {
            Log.e(TAG, "begin queue blend failed; resetting", t)
            runCatching { cancelCrossfade() }
            false
        }
    }

    private fun abortQueueBlendPrepared(
        rewind: Boolean,
        clearItems: Boolean = false,
        force: Boolean = false,
    ) {
        val hadPrepared = blendPreparedItem != null
        blendPreparedItem = null
        queueBlendWindow = null
        queueBlendIndex = 0
        queueBlendIncomingItem = null
        queueBlendActive = false
        if ((!hadPrepared && !force) || released || externalMode) return
        val incoming = other(active)
        if (incoming === active) return
        nextTargetGainDb = null
        nextTargetPeak = null
        runCatching { incoming.pause() }
        runCatching { incoming.playWhenReady = false }
        if (rewind) {
            runCatching { incoming.seekTo(0) }
                .onFailure { Log.w(TAG, "abort queue blend rewind failed", it) }
        }
        if (clearItems) {
            runCatching { incoming.clearMediaItems() }
                .onFailure { Log.w(TAG, "abort queue blend clear failed", it) }
        }
        runCatching { effectsOf(incoming).setTrackGain(null) }
            .onFailure { Log.w(TAG, "abort queue blend gain reset failed", it) }
        applyVolumes()
        invalidateState()
        notifyNextCueChanged(force = true, reason = "queue_blend_abort")
    }

    private fun beginOverlap(
        fadeMs: Long,
        curve: CrossfadeCurve,
        kind: CrossfadeTransitionKind,
    ): Boolean {
        if (released || externalMode) return false
        if (queueBlendActive || blendPreparedItem != null) {
            Log.d(TAG, "begin rejected: queue blend active or prepared")
            return false
        }
        if (preparedMixPlan != null) {
            if (kind == CrossfadeTransitionKind.MIX) {
                Log.d(TAG, "beginMixCrossfade clearing prepared true mix for unplanned mix fallback")
            } else {
                Log.d(TAG, "beginCrossfade clearing prepared true mix for adaptive fallback")
            }
            clearPreparedMixState(rewindIncoming = true)
        }
        if (machine.phase == CrossfadePhase.CROSSFADING) {
            if (!crossfadeMachineOverdue(nowMs(), machine.startedAtMs, machine.fadeMs)) {
                Log.d(TAG, "begin rejected: overlap already running")
                return false
            }
            Log.w(TAG, "stale overlap detected; resetting before a new begin")
            runCatching { cancelCrossfade() }
        }
        val next = logicalItems.getOrNull(currentIndex + 1)
        if (next == null) {
            machine.reset()
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            return false
        }
        val outgoing = active
        val incoming = other(outgoing)
        val ready =
            incoming.playbackState == Player.STATE_READY &&
                incoming.currentMediaItem?.mediaId == next.mediaId
        val fade =
            trueCrossfadeFadeMs(
                outgoing.duration,
                outgoing.currentPosition,
                fadeMs,
                outgoing.playbackParameters.speed,
            )
        if (logicalRepeatMode == Player.REPEAT_MODE_ONE || !ready || fade <= 0L) {
            machine.reset()
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            if (logicalRepeatMode != Player.REPEAT_MODE_ONE) {
                Log.d(
                    TAG,
                    "skip overlap ready=$ready fadeMs=$fade; normal transition",
                )
                armNormalAdvance(next)
            }
            invalidateState()
            return false
        }
        if (!machine.begin(nowMs(), fade, logicalRepeatMode, true, ready, curve = curve)) {
            Log.d(TAG, "skip overlap; normal transition")
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            armNormalAdvance(next)
            invalidateState()
            return false
        }
        // The overlap takes over the transition, so the active engine no longer needs the
        // queued next item used by the normal auto-advance path.
        return try {
            disarmNormalAdvance()
            outgoingEngine = outgoing
            incomingEngine = incoming
            currentGains = CrossfadeGains(1f, 0f)
            lastTickLogProgress = 0
            transitionKind = kind
            applyVolumes()
            incoming.playWhenReady = true
            incoming.play()
            val prefix = if (kind == CrossfadeTransitionKind.MIX) "begin mix crossfade" else "begin"
            Log.d(
                TAG,
                "$prefix active=${labelOf(outgoing)} incoming=${labelOf(incoming)} fadeMs=$fade " +
                    "targetGain=$nextTargetGainDb targetPeak=$nextTargetPeak " +
                    "userVolume=$userVolume gains=$currentGains ${engineVolumes()} " +
                    "${engineSessions()}"
            )
            beginMetadata(
                fadeMs = fade,
                mode = transitionMetadataMode(active = true, kind = kind),
            )
            publishUiState(CrossfadePhase.CROSSFADING, 0f, fade)
            handler.postDelayed(ticker, CROSSFADE_STEP_MS)
            true
        } catch (t: Exception) {
            Log.e(TAG, "begin crossfade failed; resetting", t)
            runCatching { cancelCrossfade() }
            false
        }
    }

    fun crossfadeOverdue(): Boolean =
        machine.phase == CrossfadePhase.CROSSFADING &&
            crossfadeMachineOverdue(nowMs(), machine.startedAtMs, machine.fadeMs)

    fun cancelCrossfade() {
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(phaseLockTicker)
        val incoming = incomingEngine
        val phaseBefore = machine.phase
        val wasFading =
            phaseBefore == CrossfadePhase.CROSSFADING || phaseBefore == CrossfadePhase.HANDOFF
        val hadMetadata = metadataMode != CrossfadeMetadataMode.NONE
        val hadPreparedMix = preparedMixPlan != null
        val hadMix = hadPreparedMix || activeMixPlan != null
        val hadQueueBlend =
            queueBlendActive || blendPreparedItem != null || queueBlendWindow != null
        val blendIncoming = queueBlendIncomingItem ?: blendPreparedItem
        val summary = if (activeMixPlan != null) mixDiagnosticsSummary("cancel") else ""
        val mixIncoming =
            incoming ?: if (hadPreparedMix || hadQueueBlend) other(active) else null
        machine.cancel()
        outgoingEngine = null
        incomingEngine = null
        currentGains = CrossfadeGains.IDLE
        lastTickLogProgress = -1
        preparedMixPlan = null
        activeMixPlan = null
        blendPreparedItem = null
        queueBlendActive = false
        queueBlendWindow = null
        queueBlendIndex = 0
        queueBlendIncomingItem = null
        if (hadQueueBlend) {
            nextTargetGainDb = null
            nextTargetPeak = null
        }
        resetPhaseLockTracking()
        if (hadMix && mixIncoming != null && mixIncoming !== active) {
            restoreMixPlaybackParameters(mixIncoming)
        }
        if (
            (wasFading || hadPreparedMix || hadQueueBlend) &&
                mixIncoming != null &&
                mixIncoming !== active
        ) {
            runCatching {
                    mixIncoming.pause()
                    mixIncoming.playWhenReady = false
                    mixIncoming.seekTo(0)
                }
                .onFailure { Log.w(TAG, "cancel incoming reset failed", it) }
        }
        if (wasFading || hadMetadata || hadMix || hadQueueBlend) {
            Log.d(
                TAG,
                "cancel phase=$phaseBefore incoming=${mixIncoming?.let(::labelOf)} " +
                    "metadata=$metadataMode trueMix=$hadMix " +
                    "preparedMix=$hadPreparedMix queueBlend=$hadQueueBlend " +
                    "blendIncoming=${blendIncoming?.mediaId} $summary ${engineVolumes()}"
            )
        }
        clearMetadata(invalidate = false)
        transitionKind = CrossfadeTransitionKind.CROSSFADE
        applyVolumes()
        publishUiState(CrossfadePhase.IDLE)
        // Keep normal playback safe after cancelling (seek, pause, edits): the active engine
        // must still be able to auto-advance to the next item without any fade. A cancelled
        // queue blend is replaced by the queue's new window, so the old next must not be armed.
        if (!externalMode && !hadQueueBlend) {
            logicalItems.getOrNull(currentIndex + 1)?.let(::armNormalAdvance)
        }
        invalidateState()
        notifyNextCueChanged(force = true, reason = "cancel")
    }

    override fun getState(): SimpleBasePlayer.State {
        val base = super.getState()
        val builder = base.buildUpon()
        builder.setAvailableCommands(availableCommands(base))
        builder.setVolume(userVolume)
        if (externalMode) {
            // Expose the logical external queue while the active engine keeps only the current
            // stream item. Live streams must never advertise seek.
            builder.setRepeatMode(Player.REPEAT_MODE_OFF)
            builder.setShuffleModeEnabled(false)
            if (logicalItems.isEmpty()) {
                return builder
                    .setPlaylist(emptyList())
                    .setPlaybackState(Player.STATE_IDLE)
                    .build()
            }
            val safeIndex = currentIndex.coerceIn(logicalItems.indices)
            currentIndex = safeIndex
            val live = runCatching { active.isCurrentMediaItemLive }.getOrDefault(false)
            val seekable = runCatching { active.isCurrentMediaItemSeekable }.getOrDefault(true)
            val nonSeekable = live || !seekable
            builder.setPlaylist(
                logicalItems.mapIndexed { index, item ->
                    val data = mediaItemData(item, index)
                    if (nonSeekable) data.buildUpon().setIsSeekable(false).build() else data
                }
            )
            builder.setCurrentMediaItemIndex(safeIndex)
            builder.setContentPositionMs(
                object : SimpleBasePlayer.PositionSupplier {
                    override fun get(): Long = active.currentPosition
                }
            )
            val discontinuity = pendingDiscontinuity
            if (discontinuity != null) {
                pendingDiscontinuity = null
                builder.setPositionDiscontinuity(discontinuity.first, discontinuity.second)
            }
            return builder.build()
        }
        builder.setRepeatMode(logicalRepeatMode)
        builder.setShuffleModeEnabled(logicalShuffle)
        if (logicalItems.isEmpty()) {
            return builder
                .setPlaylist(emptyList())
                .setPlaybackState(Player.STATE_IDLE)
                .build()
        }
        syncNormalAdvanceIndex()
        builder.setPlaylist(logicalItems.mapIndexed { index, item -> mediaItemData(item, index) })
        builder.setCurrentMediaItemIndex(currentIndex.coerceIn(logicalItems.indices))
        builder.setContentPositionMs(
            object : SimpleBasePlayer.PositionSupplier {
                override fun get(): Long = active.currentPosition
            }
        )
        val discontinuity = pendingDiscontinuity
        if (discontinuity != null) {
            pendingDiscontinuity = null
            builder.setPositionDiscontinuity(discontinuity.first, discontinuity.second)
        }
        return builder.build()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        if (mediaItems.isEmpty()) {
            clearEverything()
            return Futures.immediateVoidFuture()
        }
        val index = if (startIndex in mediaItems.indices) startIndex else 0
        val nextCurrent = mediaItems[index]
        if (isExternalMediaItem(nextCurrent)) {
            enterExternal(mediaItems, index, startPositionMs)
            return Futures.immediateVoidFuture()
        }
        if (externalMode) exitExternal()
        val previousCurrent = logicalItems.getOrNull(currentIndex)
        logicalItems = mediaItems
        currentIndex = index
        if (
            previousCurrent?.mediaId == nextCurrent.mediaId &&
                active.currentMediaItem?.mediaId == nextCurrent.mediaId
        ) {
            rebuildActive()
            if (
                startPositionMs != C.TIME_UNSET &&
                    abs(active.currentPosition - startPositionMs) > 250
            ) {
                active.seekTo(startPositionMs)
                pendingDiscontinuity = Player.DISCONTINUITY_REASON_SEEK to active.currentPosition
            }
            preloadNext()
            invalidateState()
        } else {
            loadCurrent(startPositionMs)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleAddMediaItems(
        index: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        if (released || externalMode || mediaItems.isEmpty()) return Futures.immediateVoidFuture()
        val insert = index.coerceIn(0, logicalItems.size)
        val beforeCurrent = insert <= currentIndex
        logicalItems =
            logicalItems.toMutableList().apply { addAll(insert, mediaItems) }
        if (beforeCurrent) currentIndex += mediaItems.size
        normalAdvanceArmed = false
        cancelCrossfade()
        refreshAfterPlaylistEdit()
        return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (released || externalMode || logicalItems.isEmpty()) return Futures.immediateVoidFuture()
        val from = fromIndex.coerceIn(0, logicalItems.size)
        val to = toIndex.coerceIn(from, logicalItems.size)
        if (from == to) return Futures.immediateVoidFuture()
        val removesCurrent = currentIndex in from until to
        val removedBefore = (from until to).count { it < currentIndex }
        logicalItems =
            logicalItems.toMutableList().apply { subList(from, to).clear() }
        normalAdvanceArmed = false
        cancelCrossfade()
        if (logicalItems.isEmpty()) {
            clearEverything()
            return Futures.immediateVoidFuture()
        }
        if (removesCurrent) {
            currentIndex = from.coerceAtMost(logicalItems.lastIndex)
            loadCurrent(C.TIME_UNSET)
        } else {
            currentIndex -= removedBefore
            refreshAfterPlaylistEdit()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleMoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
        newIndex: Int,
    ): ListenableFuture<*> {
        if (released || externalMode || logicalItems.isEmpty()) return Futures.immediateVoidFuture()
        val from = fromIndex.coerceIn(0, logicalItems.size)
        val to = toIndex.coerceIn(from, logicalItems.size)
        val target = newIndex.coerceIn(0, logicalItems.size - (to - from))
        if (from == to) return Futures.immediateVoidFuture()
        val currentItem = logicalItems.getOrNull(currentIndex)
        val mutable = logicalItems.toMutableList()
        val moved = mutable.subList(from, to).toList()
        mutable.subList(from, to).clear()
        mutable.addAll(target, moved)
        logicalItems = mutable
        currentIndex =
            currentItem?.let { item ->
                logicalItems.indexOfFirst { it.mediaId == item.mediaId }.coerceAtLeast(0)
            } ?: 0
        normalAdvanceArmed = false
        cancelCrossfade()
        refreshAfterPlaylistEdit()
        return Futures.immediateVoidFuture()
    }

    override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        if (released || externalMode) return Futures.immediateVoidFuture()
        val from = fromIndex.coerceIn(0, logicalItems.size)
        val to = toIndex.coerceIn(from, logicalItems.size)
        val currentItem = logicalItems.getOrNull(currentIndex)
        val mutable = logicalItems.toMutableList()
        mutable.subList(from, to).clear()
        mutable.addAll(from, mediaItems)
        logicalItems = mutable
        normalAdvanceArmed = false
        cancelCrossfade()
        if (logicalItems.isEmpty()) {
            clearEverything()
            return Futures.immediateVoidFuture()
        }
        val retained =
            currentItem?.let { item ->
                logicalItems.indexOfFirst { it.mediaId == item.mediaId }
            } ?: -1
        currentIndex =
            if (retained >= 0) retained else from.coerceAtMost(logicalItems.lastIndex)
        if (active.currentMediaItem?.mediaId == logicalItems[currentIndex].mediaId) {
            refreshAfterPlaylistEdit()
        } else {
            loadCurrent(C.TIME_UNSET)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        logicalPlayWhenReady = playWhenReady
        if (externalMode) {
            if (playWhenReady) {
                if (active.playbackState == Player.STATE_IDLE) active.prepare()
                active.play()
            } else {
                active.pause()
            }
            invalidateState()
            return Futures.immediateVoidFuture()
        }
        if (!playWhenReady) {
            cancelCrossfade()
            active.pause()
        } else {
            active.play()
        }
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        if (externalMode) {
            active.prepare()
            invalidateState()
            return Futures.immediateVoidFuture()
        }
        active.prepare()
        preloadNext()
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        logicalPlayWhenReady = false
        if (externalMode) {
            handler.removeCallbacks(ticker)
            handler.removeCallbacks(phaseLockTicker)
            resetPhaseLockTracking()
            clearMixStateAndRestoreParameters(rewindPreparedIncoming = true)
            blendPreparedItem = null
            queueBlendActive = false
            queueBlendWindow = null
            queueBlendIndex = 0
            queueBlendIncomingItem = null
            machine.reset()
            normalAdvanceArmed = false
            outgoingEngine = null
            incomingEngine = null
            currentGains = CrossfadeGains.IDLE
            lastTickLogProgress = -1
            pendingDiscontinuity = null
            clearMetadata(invalidate = false)
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            runCatching {
                engineA.stop()
                engineB.stop()
                engineA.playWhenReady = false
                engineB.playWhenReady = false
            }
            publishUiState(CrossfadePhase.IDLE)
        } else {
            cancelCrossfade()
            runCatching {
                active.stop()
                other(active).stop()
                active.playWhenReady = false
                other(active).playWhenReady = false
            }
        }
        applyVolumes()
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        if (externalMode) {
            val hasQueue = logicalItems.isNotEmpty()
            val target =
                if (hasQueue && mediaItemIndex in logicalItems.indices) mediaItemIndex
                else currentIndex
            if (!hasQueue || target == currentIndex) {
                if (positionMs == C.TIME_UNSET) active.seekToDefaultPosition()
                else active.seekTo(positionMs)
                pendingDiscontinuity =
                    Player.DISCONTINUITY_REASON_SEEK to active.currentPosition
                invalidateState()
                return Futures.immediateVoidFuture()
            }
            val item = logicalItems[target]
            val start =
                if (positionMs == C.TIME_UNSET) C.TIME_UNSET
                else positionMs.coerceAtLeast(0L)
            currentIndex = target
            normalAdvanceArmed = false
            runCatching {
                active.setMediaItems(listOf(item), 0, start)
                active.prepare()
                active.playWhenReady = logicalPlayWhenReady
            }
            pendingDiscontinuity = Player.DISCONTINUITY_REASON_SEEK to active.currentPosition
            externalItemListener?.invoke(item)
            invalidateState()
            return Futures.immediateVoidFuture()
        }
        if (logicalItems.isEmpty()) return Futures.immediateVoidFuture()
        if (!bypassNextCommandHandler && isMusicNextCommand(seekCommand, mediaItemIndex)) {
            val handler = nextCommandHandler
            if (handler != null && handler()) return Futures.immediateVoidFuture()
        }
        return performMusicSeek(mediaItemIndex, positionMs)
    }

    /**
     * Normal hard skip that bypasses [nextCommandHandler] so queue-initiated fallbacks cannot
     * re-enter the next-command quick-mix policy.
     */
    fun hardSkipToNext() {
        if (released) return
        if (externalMode) {
            if (currentIndex + 1 in logicalItems.indices) {
                handleSeek(
                    currentIndex + 1,
                    C.TIME_UNSET,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                )
            }
            return
        }
        if (logicalItems.isEmpty()) return
        val target = currentIndex + 1
        if (target !in logicalItems.indices) return
        performMusicSeek(target, C.TIME_UNSET)
    }

    /**
     * Non-intercepting fallback for [AndroidPlayer.hardSkipToNext] when [hardSkipToNext]
     * itself throws. It routes the normal Next seek command while bypassing
     * [nextCommandHandler], so a fallback can never re-enter the quick-mix policy.
     */
    fun seekToNextMediaItemBypassingNextCommand(): Boolean {
        if (released) return false
        val target = currentIndex + 1
        if (target !in logicalItems.indices) return false
        bypassNextCommandHandler = true
        return try {
            handleSeek(target, C.TIME_UNSET, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            true
        } catch (t: Exception) {
            Log.e(TAG, "fallback next seek failed", t)
            false
        } finally {
            bypassNextCommandHandler = false
        }
    }

    private fun isMusicNextCommand(seekCommand: Int, mediaItemIndex: Int): Boolean {
        if (released || externalMode) return false
        if (logicalRepeatMode == Player.REPEAT_MODE_ONE) return false
        if (
            seekCommand != Player.COMMAND_SEEK_TO_NEXT &&
                seekCommand != Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
        ) {
            return false
        }
        if (logicalItems.getOrNull(currentIndex + 1) == null) return false
        return mediaItemIndex == currentIndex + 1
    }

    private fun performMusicSeek(
        mediaItemIndex: Int,
        positionMs: Long,
    ): ListenableFuture<*> {
        cancelCrossfade()
        val target =
            if (mediaItemIndex in logicalItems.indices) mediaItemIndex else currentIndex
        if (target == currentIndex && active.currentMediaItem?.mediaId ==
            logicalItems[target].mediaId
        ) {
            if (positionMs == C.TIME_UNSET) active.seekToDefaultPosition()
            else active.seekTo(positionMs)
            pendingDiscontinuity = Player.DISCONTINUITY_REASON_SEEK to active.currentPosition
            invalidateState()
        } else {
            currentIndex = target
            loadCurrent(positionMs, Player.DISCONTINUITY_REASON_SEEK)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        userVolume = volume.coerceIn(0f, 1f)
        applyVolumes()
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        if (repeatMode == logicalRepeatMode) {
            // PlaybackQueue applies the desired mode on every window/mode change. Reassert
            // the safe engine mapping without cancelling an adaptive crossfade or prepared
            // Mix transition when the logical mode itself did not change.
            applyEngineRepeat()
            return Futures.immediateVoidFuture()
        }
        logicalRepeatMode = repeatMode
        if (!externalMode && repeatMode == Player.REPEAT_MODE_ONE) {
            cancelCrossfade()
        } else if (preparedMixPlan != null) {
            clearPreparedMixState(rewindIncoming = true)
            machine.reset()
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            if (!externalMode) logicalItems.getOrNull(currentIndex + 1)?.let(::armNormalAdvance)
            invalidateState()
            notifyNextCueChanged(force = true, reason = "repeat_mode")
        }
        applyEngineRepeat()
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(
        shuffleModeEnabled: Boolean,
    ): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        if (shuffleModeEnabled == logicalShuffle) {
            // The composite exposes logical shuffle only; its engines remain unshuffled so
            // the queue-managed previous/current/next window can never be reordered.
            return Futures.immediateVoidFuture()
        }
        logicalShuffle = shuffleModeEnabled
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(
        playbackParameters: PlaybackParameters,
    ): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        if (preparedMixPlan != null || activeMixPlan != null) {
            Log.d(TAG, "playback parameters changed; cancelling true mix")
            runCatching { cancelCrossfade() }
        }
        userPlaybackParameters = playbackParameters
        engineA.playbackParameters = playbackParameters
        engineB.playbackParameters = playbackParameters
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetAudioAttributes(
        audioAttributes: AudioAttributes,
        handleAudioFocus: Boolean,
    ): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        this.audioAttributes = audioAttributes
        active.setAudioAttributes(audioAttributes, handleAudioFocus)
        other(active).setAudioAttributes(audioAttributes, false)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetTrackSelectionParameters(
        trackSelectionParameters: TrackSelectionParameters,
    ): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        active.trackSelectionParameters = trackSelectionParameters
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        if (released) return Futures.immediateVoidFuture()
        released = true
        nextCommandHandler = null
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(phaseLockTicker)
        handler.removeCallbacks(preloadRetryRunnable)
        preloadRetryPending = false
        preloadRetryItemId = null
        resetPhaseLockTracking()
        clearMixStateAndRestoreParameters(rewindPreparedIncoming = true)
        blendPreparedItem = null
        queueBlendActive = false
        queueBlendWindow = null
        queueBlendIndex = 0
        queueBlendIncomingItem = null
        machine.reset()
        transitionKind = CrossfadeTransitionKind.CROSSFADE
        outgoingEngine = null
        incomingEngine = null
        effectsA.release()
        effectsB.release()
        runCatching {
            engineA.removeListener(engineAPlayWhenReadyListener)
            engineB.removeListener(engineBPlayWhenReadyListener)
            engineA.release()
            engineB.release()
        }
        return Futures.immediateVoidFuture()
    }

    private fun tick() {
        if (released || externalMode) return
        try {
            tickOnce()
        } catch (t: Exception) {
            Log.e(TAG, "crossfade tick failed; resetting", t)
            runCatching { cancelCrossfade() }
        }
    }

    private fun tickOnce() {
        val now = nowMs()
        val result = machine.tick(now)
        currentGains = result.gains
        applyVolumes()
        when (result.phase) {
            CrossfadePhase.CROSSFADING -> {
                val fadeMs = machine.fadeMs
                val progress =
                    if (fadeMs > 0L)
                        ((now - machine.startedAtMs).toFloat() / fadeMs).coerceIn(0f, 1f)
                    else 0f
                val quarter = (progress * 4f).toInt().coerceIn(0, 4)
                if (quarter > lastTickLogProgress) {
                    lastTickLogProgress = quarter
                    Log.d(
                        TAG,
                        "tick active=${labelOf(active)} progress=$progress " +
                            "userVolume=$userVolume gains=$currentGains ${engineVolumes()} " +
                            "${engineSessions()}"
                    )
                }
                publishUiState(CrossfadePhase.CROSSFADING, progress, fadeMs)
                handler.postDelayed(ticker, CROSSFADE_STEP_MS)
            }
            CrossfadePhase.HANDOFF -> {
                Log.d(
                    TAG,
                    "tick handoff active=${labelOf(active)} targetGain=$nextTargetGainDb " +
                        "targetPeak=$nextTargetPeak userVolume=$userVolume " +
                        "gains=$currentGains ${engineVolumes()} ${engineSessions()}"
                )
                publishUiState(CrossfadePhase.HANDOFF, 1f, machine.fadeMs)
                finishHandoff()
            }
            else -> {}
        }
    }

    private fun finishHandoff() {
        if (handoffInProgress) return
        handoffInProgress = true
        try {
            finishHandoffInternal()
        } finally {
            handoffInProgress = false
        }
    }

    private fun finishHandoffInternal() {
        handler.removeCallbacks(phaseLockTicker)
        val outgoing = outgoingEngine ?: active
        val incoming = incomingEngine ?: other(active)
        if (incoming.currentMediaItem == null) {
            cancelCrossfade()
            return
        }
        val summary = if (activeMixPlan != null) mixDiagnosticsSummary("handoff") else ""
        runCatching {
            outgoing.pause()
            outgoing.playWhenReady = false
        }
        Log.d(
            TAG,
            "handoff ${labelOf(outgoing)}->${labelOf(incoming)} " +
                "outgoing=${outgoing.currentMediaItem?.mediaId} " +
                "incoming=${incoming.currentMediaItem?.mediaId} " +
                "$summary " +
                "targetGain=$currentTargetGainDb->$nextTargetGainDb " +
                "targetPeak=$currentTargetPeak->$nextTargetPeak " +
                "userVolume=$userVolume gains=$currentGains " +
                "${engineVolumes()} ${engineSessions()}"
        )
        clearMetadata(invalidate = false)
        val queueBlend = queueBlendActive
        val window = queueBlendWindow
        if (queueBlend && window != null && window.isNotEmpty()) {
            logicalItems = window
            currentIndex = queueBlendIndex.coerceIn(0, logicalItems.lastIndex)
            queueBlendActive = false
            queueBlendWindow = null
            queueBlendIndex = 0
            queueBlendIncomingItem = null
        } else {
            currentIndex = (currentIndex + 1).coerceAtMost(logicalItems.lastIndex)
        }
        handoffCommitted = true
        pendingDiscontinuity =
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION to incoming.currentPosition
        // Notify the queue before setPlayer() can emit the media-item transition, so the
        // queue suppresses its fade-in for this handoff.
        val handoffItem = logicalItems.getOrNull(currentIndex)
        Log.d(TAG, "handoff listener callback item=${handoffItem?.mediaId}")
        runCatching { handoffListener?.invoke(handoffItem) }
            .onFailure { Log.w(TAG, "handoff listener failed", it) }
        if (activeMixPlan != null || preparedMixPlan != null) {
            // Restore the user speed before the incoming engine becomes active so the matched
            // tempo ratio never leaks into exposed playback parameters or persisted speed.
            restoreMixPlaybackParameters(incoming)
        }
        resetPhaseLockTracking()
        activeMixPlan = null
        preparedMixPlan = null
        transferFocus(incoming)
        outgoingEngine = null
        incomingEngine = null
        currentGains = CrossfadeGains.IDLE
        lastTickLogProgress = -1
        machine.completeHandoff()
        normalAdvanceArmed = false
        active = incoming
        currentTargetGainDb = nextTargetGainDb
        currentTargetPeak = nextTargetPeak
        nextTargetGainDb = null
        nextTargetPeak = null
        applyEngineRepeat()
        runCatching { setPlayer(incoming) }
            .onFailure { Log.w(TAG, "handoff setPlayer failed", it) }
        runCatching { active.playWhenReady = logicalPlayWhenReady }
            .onFailure { Log.w(TAG, "handoff playWhenReady failed", it) }
        applyVolumes()
        runCatching { preloadNext() }
            .onFailure { Log.w(TAG, "handoff preload failed", it) }
        transitionKind = CrossfadeTransitionKind.CROSSFADE
        runCatching { publishUiState(CrossfadePhase.IDLE) }
            .onFailure { Log.w(TAG, "handoff ui publish failed", it) }
        runCatching { invalidateState() }
            .onFailure { Log.w(TAG, "handoff state invalidation failed", it) }
        notifyNextCueChanged(force = true, reason = "handoff")
    }

    /** Publishes the current ramp to the shared in-process UI state at the existing tick. */
    private fun publishUiState(
        phase: CrossfadePhase,
        progress: Float = 0f,
        fadeMs: Long = 0L,
    ) {
        val listener = uiStateListener ?: return
        val outgoing = logicalItems.getOrNull(currentIndex)
        val incoming = transitionIncomingItem()
        val active =
            phase == CrossfadePhase.PREROLL ||
                phase == CrossfadePhase.CROSSFADING ||
                phase == CrossfadePhase.HANDOFF
        listener(
            CrossfadeUiState(
                active = active,
                phase = phase,
                progress = clampCrossfadeProgress(progress),
                fadeMs = fadeMs.coerceAtLeast(0L).toInt(),
                outgoingTitle = titleOf(outgoing),
                outgoingSubtitle = artistOf(outgoing),
                outgoingArt = artworkOf(outgoing),
                incomingTitle = titleOf(incoming),
                incomingSubtitle = artistOf(incoming),
                incomingArt = artworkOf(incoming),
                outgoingGain = clampCrossfadeGain(currentGains.outgoing),
                incomingGain = clampCrossfadeGain(currentGains.incoming),
                outgoingId = outgoing?.mediaId.orEmpty(),
                incomingId = incoming?.mediaId.orEmpty(),
                startedAtMs = if (active) machine.startedAtMs else 0L,
                kind = transitionKind,
            )
        )
    }

    private fun transitionIncomingItem(): MediaItem? =
        if (queueBlendActive) queueBlendIncomingItem
        else logicalItems.getOrNull(currentIndex + 1)

    private fun titleOf(item: MediaItem?): String =
        item?.mediaMetadata?.title?.toString().orEmpty()

    private fun artistOf(item: MediaItem?): String =
        item?.mediaMetadata?.artist?.toString().orEmpty()

    private fun artworkOf(item: MediaItem?): String =
        item?.mediaMetadata?.artworkUri?.toString().orEmpty()

    /** Appends next to the active engine only when overlap is impossible. */
    private fun armNormalAdvance(next: MediaItem) {
        if (normalAdvanceArmed) return
        if (active.currentMediaItem?.mediaId != logicalItems.getOrNull(currentIndex)?.mediaId) return
        if (active.mediaItemCount == 0) return
        if (active.mediaItemCount > 1 &&
            active.currentMediaItemIndex < active.mediaItemCount - 1
        ) return
        active.addMediaItem(next)
        normalAdvanceArmed = true
    }

    /** Removes the queued next item when a true overlap takes over the transition. */
    private fun disarmNormalAdvance() {
        if (!normalAdvanceArmed) return
        normalAdvanceArmed = false
        val currentAt = active.currentMediaItemIndex
        if (currentAt < 0 || active.mediaItemCount <= currentAt + 1) return
        runCatching { active.removeMediaItems(currentAt + 1, active.mediaItemCount) }
    }

    private fun loadCurrent(positionMs: Long, discontinuityReason: Int? = null) {
        val item = logicalItems.getOrNull(currentIndex) ?: return
        cancelCrossfade()
        disarmNormalAdvance()
        val target =
            when {
                // The very first item must stay on engine A, the engine that owns focus.
                active.currentMediaItem == null && active.mediaItemCount == 0 -> active
                active.currentMediaItem?.mediaId == item.mediaId -> active
                else -> other(active)
            }
        val previous = logicalItems.getOrNull(currentIndex - 1)
        val playlist = listOfNotNull(previous, item)
        val targetIndex = if (previous == null) 0 else 1
        val start = if (positionMs == C.TIME_UNSET) 0L else positionMs.coerceAtLeast(0L)
        if (target.currentMediaItem?.mediaId != item.mediaId) {
            if (target === active) {
                clearActiveTarget("load")
            } else {
                clearNextTarget("load")
                // The engine being loaded becomes active with a safe fallback target until
                // the queue resolves and applies this item's real gain.
                currentTargetGainDb = null
                currentTargetPeak = null
            }
        }
        runCatching {
                target.setMediaItems(playlist, targetIndex, start)
                target.prepare()
                target.playWhenReady = logicalPlayWhenReady
            }
            .onFailure { Log.e(TAG, "load current failed engine=${labelOf(target)} item=${item.mediaId}", it) }
        if (target !== active) {
            val previousEngine = active
            transferFocus(target)
            runCatching {
                    previousEngine.pause()
                    previousEngine.playWhenReady = false
                }
                .onFailure { Log.w(TAG, "load previous pause failed", it) }
        }
        active = target
        normalAdvanceArmed = false
        if (discontinuityReason != null) {
            pendingDiscontinuity = discontinuityReason to target.currentPosition
        }
        setPlayer(target)
        applyEngineRepeat()
        applyVolumes()
        preloadNext()
        invalidateState()
        notifyNextCueChanged(force = true, reason = "load")
    }

    /** Keeps the current item playing while previous/next around it change. */
    private fun refreshAfterPlaylistEdit() {
        val item = logicalItems.getOrNull(currentIndex) ?: return
        if (active.currentMediaItem?.mediaId != item.mediaId) {
            loadCurrent(C.TIME_UNSET)
            return
        }
        rebuildActive()
        preloadNext()
        applyVolumes()
        invalidateState()
    }

    private fun rebuildActive() {
        val current = active.currentMediaItem ?: return
        // The caller always preloads afterwards, so the normal auto-advance is re-armed
        // against the rebuilt window.
        normalAdvanceArmed = false
        val previous = logicalItems.getOrNull(currentIndex - 1)
        val currentAt = active.currentMediaItemIndex
        if (currentAt < 0) return
        if (active.mediaItemCount > currentAt + 1) {
            active.removeMediaItems(currentAt + 1, active.mediaItemCount)
        }
        val before = active.currentMediaItemIndex
        if (before > 0) active.removeMediaItems(0, before)
        if (previous != null) active.addMediaItem(0, previous)
        if (active.currentMediaItem?.mediaId != current.mediaId) {
            loadCurrent(C.TIME_UNSET)
        }
    }

    private fun preloadNext() {
        if (released || externalMode) {
            Log.d(
                TAG,
                "preload skip engine=${labelOf(active)} " +
                    "reason=${if (released) "released" else "external"} " +
                    "state=${active.playbackState} nextId=${logicalItems.getOrNull(currentIndex + 1)?.mediaId}",
            )
            return
        }
        if (queueBlendActive || blendPreparedItem != null) {
            Log.d(
                TAG,
                "preload skip engine=${labelOf(other(active))} reason=queue_blend " +
                    "state=${other(active).playbackState} " +
                    "nextId=${logicalItems.getOrNull(currentIndex + 1)?.mediaId}",
            )
            return
        }
        val next = logicalItems.getOrNull(currentIndex + 1)
        val target = other(active)
        if (next?.mediaId != preloadRetryItemId) {
            handler.removeCallbacks(preloadRetryRunnable)
            preloadRetryPending = false
            preloadRetryItemId = next?.mediaId
            preloadRetryUsed = false
        }
        val already =
            next != null &&
                target.currentMediaItem?.mediaId == next.mediaId &&
                target.mediaItemCount == 1
        if (preparedMixPlan != null && (next == null || !already)) {
            clearPreparedMixState(rewindIncoming = true, incoming = target)
        }
        if (activeMixPlan != null && (next == null || !already)) {
            // Replacing the incoming engine invalidates an active phase-lock correction; never
            // leak the temporary ratio/correction into the new preload.
            handler.removeCallbacks(phaseLockTicker)
            resetPhaseLockTracking()
            if (target !== active) restoreMixPlaybackParameters(target)
        }
        if (next == null) {
            disarmNormalAdvance()
            Log.d(
                TAG,
                "preload clear engine=${labelOf(target)} nextId=none " +
                    "state=${target.playbackState} currentMediaId=${target.currentMediaItem?.mediaId}",
            )
            runCatching {
                    if (target.mediaItemCount > 0) target.clearMediaItems()
                    target.playWhenReady = false
                }
                .onFailure { Log.w(TAG, "preload clear next failed engine=${labelOf(target)}", it) }
            machine.reset()
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            applyVolumes()
            invalidateState()
            notifyNextCueChanged(force = true, reason = "preload_none")
            return
        }
        if (!already) {
            // Route the preloaded engine's old target through the guarded next-clear path so
            // transition/mix targets are preserved and a fresh preload gets the safe fallback
            // instead of a raw 0 dB engine. The queue can still overwrite it when resolved.
            clearNextTarget("preload")
            Log.d(
                TAG,
                "preload set engine=${labelOf(target)} nextId=${next.mediaId} " +
                    "state=${target.playbackState} currentMediaId=${target.currentMediaItem?.mediaId} " +
                    "playWhenReady=${target.playWhenReady}",
            )
            runCatching {
                    target.setMediaItems(listOf(next), 0, 0)
                    target.playWhenReady = false
                    target.prepare()
                }
                .onFailure {
                    Log.e(
                        TAG,
                        "preload next failed engine=${labelOf(target)} item=${next.mediaId} " +
                            "state=${target.playbackState} currentMediaId=${target.currentMediaItem?.mediaId} " +
                            "playWhenReady=${target.playWhenReady}",
                        it,
                    )
                    scheduleInactivePreloadRetry(target, next.mediaId, "prepare_failed")
                }
        } else if (target.playbackState == Player.STATE_IDLE) {
            Log.d(
                TAG,
                "preload prepare engine=${labelOf(target)} nextId=${next.mediaId} " +
                    "state=${target.playbackState} currentMediaId=${target.currentMediaItem?.mediaId} " +
                    "playWhenReady=${target.playWhenReady}",
            )
            runCatching {
                    target.playWhenReady = false
                    target.prepare()
                }
                .onFailure {
                    Log.e(
                        TAG,
                        "preload prepare failed engine=${labelOf(target)} item=${next.mediaId} " +
                            "state=${target.playbackState} currentMediaId=${target.currentMediaItem?.mediaId} " +
                            "playWhenReady=${target.playWhenReady}",
                        it,
                    )
                    scheduleInactivePreloadRetry(target, next.mediaId, "prepare_failed")
                }
        } else {
            Log.d(
                TAG,
                "preload already engine=${labelOf(target)} nextId=${next.mediaId} " +
                    "state=${target.playbackState} currentMediaId=${target.currentMediaItem?.mediaId} " +
                    "playWhenReady=${target.playWhenReady}",
            )
        }
        target.playWhenReady = false
        machine.markPrerolled()
        // Keep the active engine able to continue when no overlap is requested or when the
        // second engine never becomes ready. A real overlap disarms this again.
        armNormalAdvance(next)
        applyVolumes()
        invalidateState()
        notifyNextCueChanged(force = true, reason = "preload")
    }

    /**
     * Schedules one bounded retry for an inactive-engine error or prepare failure, keyed by the
     * expected next media id. A second failure for the same id only logs and never loops.
     */
    private fun scheduleInactivePreloadRetry(
        engine: ExoPlayer,
        itemId: String?,
        reason: String,
    ) {
        if (released || externalMode) return
        val next = logicalItems.getOrNull(currentIndex + 1) ?: return
        if (itemId == null || itemId != next.mediaId) return
        if (preloadRetryItemId != next.mediaId) {
            handler.removeCallbacks(preloadRetryRunnable)
            preloadRetryPending = false
            preloadRetryItemId = next.mediaId
            preloadRetryUsed = false
        }
        if (preloadRetryUsed) {
            Log.d(
                TAG,
                "preload retry limit reached engine=${labelOf(engine)} nextId=${next.mediaId} " +
                    "reason=$reason state=${engine.playbackState}",
            )
            return
        }
        if (preloadRetryPending) return
        preloadRetryPending = true
        handler.postDelayed(preloadRetryRunnable, PRELOAD_RETRY_DELAY_MS)
        Log.d(
            TAG,
            "preload retry scheduled engine=${labelOf(engine)} nextId=${next.mediaId} " +
                "reason=$reason delayMs=$PRELOAD_RETRY_DELAY_MS state=${engine.playbackState} " +
                "currentMediaId=${engine.currentMediaItem?.mediaId}",
        )
    }

    private fun runPreloadRetry() {
        preloadRetryPending = false
        if (released || externalMode) return
        val itemId = preloadRetryItemId ?: return
        val next = logicalItems.getOrNull(currentIndex + 1) ?: return
        if (next.mediaId != itemId) return
        val target = other(active)
        val ready =
            target.currentMediaItem?.mediaId == next.mediaId &&
                target.playbackState == Player.STATE_READY
        if (ready) {
            Log.d(TAG, "preload retry skipped nextId=${next.mediaId} reason=already_ready")
            return
        }
        preloadRetryUsed = true
        Log.d(
            TAG,
            "preload retry attempt engine=${labelOf(target)} nextId=${next.mediaId} " +
                "state=${target.playbackState} currentMediaId=${target.currentMediaItem?.mediaId} " +
                "playWhenReady=${target.playWhenReady}",
        )
        preloadNext()
    }

    private fun isExternalMediaItem(item: MediaItem): Boolean =
        isExternalStreamUri(item.localConfiguration?.uri?.toString())

    /**
     * Takes exclusive ownership of the active engine for an HTTP/HLS stream: crossfade is
     * cancelled, the inactive engine is released from its preloaded track and the stream is
     * prepared without any measured-gain or overlap scheduling.
     */
    private fun enterExternal(
        mediaItems: List<MediaItem>,
        index: Int,
        startPositionMs: Long,
    ) {
        val item = mediaItems.getOrNull(index) ?: return
        val start = if (startPositionMs == C.TIME_UNSET) C.TIME_UNSET else startPositionMs.coerceAtLeast(0L)
        if (externalMode && active.currentMediaItem?.mediaId == item.mediaId) {
            clearMixStateAndRestoreParameters(rewindPreparedIncoming = true)
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            logicalItems = mediaItems
            currentIndex = index
            neutralizeEngineGain(active, bypass = true)
            if (startPositionMs != C.TIME_UNSET && abs(active.currentPosition - start) > 250) {
                active.seekTo(start)
                pendingDiscontinuity =
                    Player.DISCONTINUITY_REASON_SEEK to active.currentPosition
            }
            invalidateState()
            return
        }
        // Already-external transitions must not run cancelCrossfade(), because it would arm the
        // next logical item on the active engine and preload another live stream.
        if (!externalMode) {
            cancelCrossfade()
        } else {
            clearMixStateAndRestoreParameters(rewindPreparedIncoming = true)
        }
        normalAdvanceArmed = false
        externalMode = true
        logicalItems = mediaItems
        currentIndex = index
        currentGains = CrossfadeGains.IDLE
        lastTickLogProgress = -1
        transitionKind = CrossfadeTransitionKind.CROSSFADE
        clearMetadata(invalidate = false)
        neutralizeEngineGain(active, bypass = true)
        currentTargetGainDb = null
        currentTargetPeak = null
        nextTargetGainDb = null
        nextTargetPeak = null
        val inactive = other(active)
        handler.removeCallbacks(preloadRetryRunnable)
        preloadRetryPending = false
        preloadRetryItemId = null
        runCatching {
                inactive.pause()
                inactive.playWhenReady = false
                inactive.clearMediaItems()
                inactive.stop()
            }
            .onFailure { Log.w(TAG, "external inactive clear failed", it) }
        runCatching {
                active.setMediaItems(listOf(item), 0, start)
                active.prepare()
                active.playWhenReady = logicalPlayWhenReady
            }
            .onFailure { Log.e(TAG, "external active prepare failed", it) }
        setPlayer(active)
        applyEngineRepeat()
        applyVolumes()
        Log.d(
            TAG,
            "external mode uri=${item.localConfiguration?.uri} " +
                "mime=${item.localConfiguration?.mimeType} playWhenReady=$logicalPlayWhenReady",
        )
        invalidateState()
        notifyNextCueChanged(force = true, reason = "external_enter")
    }

    /** Leaves external mode and clears the stream so the music window can install cleanly. */
    private fun exitExternal() {
        if (!externalMode) return
        exitingExternal = true
        try {
            clearMixStateAndRestoreParameters(rewindPreparedIncoming = true)
            handler.removeCallbacks(preloadRetryRunnable)
            preloadRetryPending = false
            preloadRetryItemId = null
            normalAdvanceArmed = false
            currentGains = CrossfadeGains.IDLE
            lastTickLogProgress = -1
            transitionKind = CrossfadeTransitionKind.CROSSFADE
            clearMetadata(invalidate = false)
            neutralizeEngineGain(active, bypass = false)
            effectsOf(other(active)).setNormalizationBypass(false)
            currentTargetGainDb = null
            currentTargetPeak = null
            nextTargetGainDb = null
            nextTargetPeak = null
            runCatching {
                    active.pause()
                    active.playWhenReady = false
                    active.stop()
                    active.clearMediaItems()
                }
                .onFailure { Log.w(TAG, "external exit clear failed", it) }
            applyVolumes()
            externalMode = false
            Log.d(TAG, "external mode exited")
        } finally {
            exitingExternal = false
        }
        invalidateState()
        notifyNextCueChanged(force = true, reason = "external_exit")
    }

    private fun enginePlayWhenReadyListener(engine: ExoPlayer): Player.Listener =
        object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (released || exitingExternal || !externalMode || engine !== active) return
                if (
                    reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS &&
                        reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY &&
                        reason !=
                            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG
                ) {
                    return
                }
                if (logicalPlayWhenReady != playWhenReady) {
                    logicalPlayWhenReady = playWhenReady
                    invalidateState()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                onEngineCueRelevantChange(engine, "playback", "state=$playbackState")
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                onEngineCueRelevantChange(
                    engine,
                    "media",
                    "item=${mediaItem?.mediaId} reason=$reason",
                )
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (released) return
                Log.e(
                    TAG,
                    "engine=${labelOf(engine)} error code=${error.errorCode} " +
                        "name=${error.errorCodeName}",
                    error,
                )
                onEngineCueRelevantChange(engine, "error", "code=${error.errorCode}")
            }
        }

    private fun clearEverything() {
        cancelCrossfade()
        handler.removeCallbacks(preloadRetryRunnable)
        preloadRetryPending = false
        preloadRetryItemId = null
        preloadRetryUsed = false
        machine.reset()
        logicalItems = emptyList()
        currentIndex = 0
        normalAdvanceArmed = false
        runCatching {
                engineA.clearMediaItems()
                engineB.clearMediaItems()
                engineA.stop()
                engineB.stop()
                engineA.playWhenReady = false
                engineB.playWhenReady = false
            }
            .onFailure { Log.w(TAG, "clear everything failed", it) }
        applyVolumes()
        externalMode = false
        effectsA.setNormalizationBypass(false)
        effectsB.setNormalizationBypass(false)
        invalidateState()
        notifyNextCueChanged(force = true, reason = "clear")
    }

    private fun mediaItemData(item: MediaItem, index: Int): SimpleBasePlayer.MediaItemData {
        val current = index == currentIndex
        val durationMs = if (current) active.duration else C.TIME_UNSET
        val durationUs = if (durationMs > 0L) durationMs * 1000L else C.TIME_UNSET
        val liveConfiguration = item.liveConfiguration
        val isLive = liveConfiguration != MediaItem.LiveConfiguration.UNSET
        val builder =
            SimpleBasePlayer.MediaItemData.Builder(uid(item, index))
                .setMediaItem(item)
                .setLiveConfiguration(if (isLive) liveConfiguration else null)
                .setIsDynamic(isLive)
                .setDurationUs(durationUs)
                .setIsSeekable(true)
        if (current) {
            runCatching {
                builder.setTracks(active.currentTracks)
                val metadata = active.mediaMetadata
                builder.setMediaMetadata(
                    if (metadataMode == CrossfadeMetadataMode.NONE) metadata
                    else crossfadeMetadata(metadata)
                )
            }
        }
        return builder.build()
    }

    /**
     * Notification and Android Auto read the logical current item, which stays on the outgoing
     * track until the handoff. The title is kept (the song still playing) and both subtitle and
     * artist carry the crossfade label because Auto surfaces differ in which field they render.
     */
    private fun crossfadeMetadata(base: MediaMetadata): MediaMetadata =
        base.buildUpon()
            .setSubtitle(metadataLabel)
            .setArtist(metadataLabel)
            .apply {
                metadataArtwork?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
            }
            .build()

    private fun beginMetadata(
        fadeMs: Long,
        mode: CrossfadeMetadataMode = crossfadeMetadataMode(active = true),
    ) {
        val outgoing = logicalItems.getOrNull(currentIndex) ?: return
        val incoming = transitionIncomingItem() ?: return
        val outgoingTitle = titleOf(outgoing).ifBlank { outgoing.mediaId }
        val incomingTitle = titleOf(incoming).ifBlank { incoming.mediaId }
        metadataMode = mode
        metadataLabel = text.labelFor(mode, outgoingTitle, incomingTitle)
        metadataArtwork = CrossfadeArtwork.badge(text.badgeFor(mode))
        Log.d(
            TAG,
            "start metadata mode=$mode outgoing=${outgoing.mediaId} " +
                "incoming=${incoming.mediaId} fadeMs=$fadeMs",
        )
        invalidateState()
    }

    private fun clearMetadata(invalidate: Boolean) {
        if (metadataMode == CrossfadeMetadataMode.NONE && metadataLabel.isEmpty()) return
        metadataMode = CrossfadeMetadataMode.NONE
        metadataLabel = ""
        metadataArtwork = null
        if (invalidate) invalidateState()
    }

    private fun uid(item: MediaItem, index: Int): String = "${item.mediaId}:$index"

    private fun availableCommands(base: SimpleBasePlayer.State): Player.Commands {
        val builder = base.availableCommands.buildUpon()
        EXTRA_COMMANDS.forEach { builder.add(it) }
        if (externalMode) {
            // Live external streams must not advertise seek, repeat, shuffle or speed.
            val live = runCatching { active.isCurrentMediaItemLive }.getOrDefault(false)
            val seekable = runCatching { active.isCurrentMediaItemSeekable }.getOrDefault(true)
            if (live || !seekable) {
                builder.removeAll(
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                    Player.COMMAND_SET_SPEED_AND_PITCH,
                    Player.COMMAND_SET_REPEAT_MODE,
                    Player.COMMAND_SET_SHUFFLE_MODE,
                )
            }
        }
        return builder.build()
    }

    private fun applyEngineRepeat() {
        val activeMode =
            if (!externalMode && logicalRepeatMode == Player.REPEAT_MODE_ONE)
                Player.REPEAT_MODE_ONE
            else Player.REPEAT_MODE_OFF
        runCatching {
            engineA.repeatMode =
                if (engineA === active) activeMode else Player.REPEAT_MODE_OFF
            engineB.repeatMode =
                if (engineB === active) activeMode else Player.REPEAT_MODE_OFF
        }
    }

    private fun resetPhaseLockTracking() {
        handler.removeCallbacks(phaseLockTicker)
        phaseLock.reset()
        phaseLockLastAppliedSpeed = null
        phaseLockLastLogMs = 0L
        phaseLockTicks = 0
        phaseLockInitialErrorMs = 0.0
        phaseLockInitialErrorBeats = 0.0
        phaseLockLastErrorMs = 0.0
        phaseLockLastErrorBeats = 0.0
        phaseLockMaxApplied = 0.0
        phaseLockMinApplied = 0.0
        phaseLockLastReason = "idle"
    }

    private fun applyIncomingMixSpeed(
        engine: ExoPlayer,
        plan: MixTransitionPlan,
        correction: Double,
    ) {
        val speed = incomingMixPlaybackSpeed(plan, correction)
        val previous = phaseLockLastAppliedSpeed
        if (previous != null && abs(previous - speed) <= 1e-4f) return
        runCatching { engine.playbackParameters = PlaybackParameters(speed, 1f) }
            .onSuccess { phaseLockLastAppliedSpeed = speed }
            .onFailure {
                phaseLockLastAppliedSpeed = null
                Log.w(TAG, "phase lock apply failed ${labelOf(engine)} speed=$speed", it)
            }
    }

    /**
     * Dedicated monotonic monitor for active true mixes. It only reads both engines' positions
     * and adjusts the incoming engine speed (pitch preserved); the outgoing engine, the user
     * speed and the final handoff parameters are never changed here.
     */
    private fun phaseLockTick() {
        if (released || externalMode) return
        val plan = activeMixPlan ?: return
        if (machine.phase != CrossfadePhase.CROSSFADING) return
        val outgoing = outgoingEngine ?: return
        val incoming = incomingEngine ?: return
        try {
            val now = nowMs()
            val elapsed = (now - machine.startedAtMs).coerceAtLeast(0L)
            val remainingFadeMs = (machine.fadeMs - elapsed).coerceAtLeast(0L)
            val outgoingPosition = runCatching { outgoing.currentPosition }.getOrDefault(-1L)
            val incomingPosition = runCatching { incoming.currentPosition }.getOrDefault(-1L)
            val nextId = logicalItems.getOrNull(currentIndex + 1)?.mediaId
            val ready =
                incoming.playbackState == Player.STATE_READY &&
                    incoming.currentMediaItem?.mediaId == nextId &&
                    runCatching { incoming.isPlaying }.getOrDefault(false)
            val result =
                phaseLock.update(
                    plan = plan,
                    userSpeed = userPlaybackParameters.speed,
                    outgoingPositionMs = outgoingPosition,
                    incomingPositionMs = incomingPosition,
                    remainingFadeMs = remainingFadeMs,
                    ready = ready,
                )
            phaseLockTicks++
            phaseLockLastErrorMs = result.phaseErrorMs
            phaseLockLastErrorBeats = result.phaseErrorBeats
            applyIncomingMixSpeed(incoming, plan, result.correction)
            if (result.reason == "correcting") {
                if (result.correction > phaseLockMaxApplied) {
                    phaseLockMaxApplied = result.correction
                }
                if (result.correction < phaseLockMinApplied) {
                    phaseLockMinApplied = result.correction
                }
            }
            logPhaseLockTick(
                plan,
                result,
                outgoingPosition,
                incomingPosition,
                now,
                force = result.reason == "remaining_too_short" && remainingFadeMs <= 0L,
            )
            if (remainingFadeMs <= 0L) return
            handler.postDelayed(phaseLockTicker, MIX_PHASE_LOCK_INTERVAL_MS)
        } catch (t: Exception) {
            Log.e(TAG, "phase lock tick failed; restoring base mix speed", t)
            runCatching { applyIncomingMixSpeed(incoming, plan, 0.0) }
            handler.removeCallbacks(phaseLockTicker)
            phaseLock.reset()
            phaseLockLastAppliedSpeed = null
        }
    }

    private fun logPhaseLockTick(
        plan: MixTransitionPlan,
        result: MixPhaseLockResult,
        outgoingPosition: Long,
        incomingPosition: Long,
        now: Long,
        force: Boolean = false,
    ) {
        val reasonChanged = result.reason != phaseLockLastReason
        phaseLockLastReason = result.reason
        if (!force && !reasonChanged && now - phaseLockLastLogMs < MIX_PHASE_LOCK_LOG_INTERVAL_MS) {
            return
        }
        phaseLockLastLogMs = now
        val (outgoingBpm, incomingBpm) = planBpms(plan)
        Log.d(
            TAG,
            "phase lock tick kind=trueMix fallbackReason=none active=${labelOf(active)} " +
                "bpm=${fmt(outgoingBpm)}/${fmt(incomingBpm)} confidence=${plan.confidence} " +
                "outgoingStartMs=${plan.outgoingStartMs} incomingStartMs=${plan.incomingStartMs} " +
                "fadeMs=${plan.fadeDurationMs} beats=${plan.beats} ratio=${plan.incomingTempoRatio} " +
                "remainingFadeMs=${result.remainingFadeMs} actualOutgoingMs=$outgoingPosition " +
                "actualIncomingMs=$incomingPosition " +
                "plannedIncomingMs=${fmt(result.plannedIncomingPositionMs)} " +
                "initialErrorMs=${fmt(phaseLockInitialErrorMs)} " +
                "initialErrorBeats=${fmt(phaseLockInitialErrorBeats)} " +
                "errorMs=${fmt(result.phaseErrorMs)} errorBeats=${fmt(result.phaseErrorBeats)} " +
                "rawCorrection=${fmtCorrection(result.rawCorrection)} " +
                "correction=${fmtCorrection(result.correction)} " +
                "correctionRange=[${fmtCorrection(phaseLockMinApplied)},${fmtCorrection(phaseLockMaxApplied)}] " +
                "baseSpeed=${fmtCorrection(result.baseSpeed)} " +
                "appliedSpeed=${fmtCorrection(result.appliedSpeed)} pitch=1 " +
                "ticks=$phaseLockTicks reason=${result.reason}",
        )
    }

    private fun mixDiagnosticsSummary(stage: String): String {
        val plan = activeMixPlan ?: return ""
        val outgoing = outgoingEngine ?: active
        val incoming = incomingEngine ?: other(active)
        val outgoingPosition = runCatching { outgoing.currentPosition }.getOrDefault(-1L)
        val incomingPosition = runCatching { incoming.currentPosition }.getOrDefault(-1L)
        val finalError =
            if (outgoingPosition >= 0L && incomingPosition >= 0L) {
                mixPhaseError(plan, outgoingPosition, incomingPosition)
            } else {
                null
            }
        val finalErrorMs = finalError?.phaseErrorMs ?: phaseLockLastErrorMs
        val finalErrorBeats = finalError?.phaseErrorBeats ?: phaseLockLastErrorBeats
        val (outgoingBpm, incomingBpm) = planBpms(plan)
        val maxAbs = maxOf(abs(phaseLockMaxApplied), abs(phaseLockMinApplied))
        return "mixStage=$stage kind=trueMix fallbackReason=none " +
            "bpm=${fmt(outgoingBpm)}/${fmt(incomingBpm)} confidence=${plan.confidence} " +
            "outgoingStartMs=${plan.outgoingStartMs} incomingStartMs=${plan.incomingStartMs} " +
            "fadeMs=${plan.fadeDurationMs} beats=${plan.beats} ratio=${plan.incomingTempoRatio} " +
            "actualOutgoingMs=$outgoingPosition actualIncomingMs=$incomingPosition " +
            "initialPhaseErrorMs=${fmt(phaseLockInitialErrorMs)} " +
            "initialPhaseErrorBeats=${fmt(phaseLockInitialErrorBeats)} " +
            "finalPhaseErrorMs=${fmt(finalErrorMs)} " +
            "finalPhaseErrorBeats=${fmt(finalErrorBeats)} " +
            "correctionRange=[${fmtCorrection(phaseLockMinApplied)},${fmtCorrection(phaseLockMaxApplied)}] " +
            "maxAbsCorrection=${fmtCorrection(maxAbs)} ticks=$phaseLockTicks " +
            "appliedSpeed=restored pitch=1"
    }

    private fun planBpms(plan: MixTransitionPlan): Pair<Double, Double> {
        val derivedOutgoing =
            if (plan.fadeDurationMs > 0L && plan.beats > 0) {
                plan.beats.toDouble() * 60_000.0 / plan.fadeDurationMs.toDouble()
            } else {
                0.0
            }
        val derivedIncoming =
            if (plan.incomingTempoRatio.isFinite() && plan.incomingTempoRatio > 0.0) {
                derivedOutgoing / plan.incomingTempoRatio
            } else {
                0.0
            }
        val outgoing =
            if (plan.outgoingBpm.isFinite() && plan.outgoingBpm > 0.0) plan.outgoingBpm
            else derivedOutgoing
        val incoming =
            if (plan.incomingBpm.isFinite() && plan.incomingBpm > 0.0) plan.incomingBpm
            else derivedIncoming
        return outgoing to incoming
    }

    private fun fmt(value: Double): String =
        if (value.isFinite()) String.format(Locale.US, "%.2f", value) else value.toString()

    private fun fmtCorrection(value: Double): String =
        if (value.isFinite()) String.format(Locale.US, "%.4f", value) else value.toString()

    private fun isUsableMixPlan(plan: MixTransitionPlan): Boolean {
        if (plan.outgoingStartMs < 0L || plan.incomingStartMs < 0L) return false
        if (plan.fadeDurationMs <= 0L) return false
        if (plan.beats <= 0) return false
        if (!plan.incomingTempoRatio.isFinite() || plan.incomingTempoRatio <= 0.0) return false
        if (!plan.confidence.isFinite() || plan.confidence < 0f || plan.confidence > 1f) return false
        return true
    }

    private fun sameMixPlan(a: MixTransitionPlan, b: MixTransitionPlan): Boolean =
        a == b ||
            (a.outgoingStartMs == b.outgoingStartMs &&
                a.incomingStartMs == b.incomingStartMs &&
                a.fadeDurationMs == b.fadeDurationMs &&
                a.beats == b.beats &&
                abs(a.incomingTempoRatio - b.incomingTempoRatio) <= 1e-6 &&
                a.confidence == b.confidence &&
                a.phraseAligned == b.phraseAligned)

    private fun incomingMixPlaybackSpeed(
        plan: MixTransitionPlan,
        correction: Double = 0.0,
    ): Float {
        val userSpeed = userPlaybackParameters.speed
        val safeUser = if (userSpeed.isFinite() && userSpeed > 0f) userSpeed else 1f
        val ratio = plan.incomingTempoRatio
        if (!ratio.isFinite() || ratio <= 0.0) return safeUser
        val safeCorrection = if (correction.isFinite()) correction else 0.0
        val matched = (safeUser.toDouble() * ratio * (1.0 + safeCorrection)).toFloat()
        return if (matched.isFinite() && matched > 0f) {
            matched.coerceIn(MIX_MIN_PLAYBACK_SPEED, MIX_MAX_PLAYBACK_SPEED)
        } else {
            safeUser
        }
    }

    private fun restoreMixPlaybackParameters(engine: ExoPlayer) {
        runCatching { engine.playbackParameters = userPlaybackParameters }
            .onFailure { Log.w(TAG, "restore playback parameters failed ${labelOf(engine)}", it) }
    }

    private fun restoreMixIncoming(engine: ExoPlayer, rewind: Boolean, pause: Boolean) {
        if (engine === active) return
        restoreMixPlaybackParameters(engine)
        if (pause || rewind) {
            runCatching {
                if (pause) {
                    engine.pause()
                    engine.playWhenReady = false
                }
                if (rewind) engine.seekTo(0)
            }
        }
    }

    private fun clearPreparedMixState(
        rewindIncoming: Boolean,
        incoming: ExoPlayer? = null,
    ) {
        if (preparedMixPlan == null) return
        preparedMixPlan = null
        if (activeMixPlan == null) {
            handler.removeCallbacks(phaseLockTicker)
            resetPhaseLockTracking()
        }
        val engine = incoming ?: other(active)
        restoreMixIncoming(engine, rewind = rewindIncoming, pause = rewindIncoming)
    }

    private fun clearMixStateAndRestoreParameters(rewindPreparedIncoming: Boolean) {
        val hadPrepared = preparedMixPlan != null
        val hadActive = activeMixPlan != null
        if (!hadPrepared && !hadActive) return
        handler.removeCallbacks(phaseLockTicker)
        resetPhaseLockTracking()
        val mixIncoming = incomingEngine ?: other(active)
        preparedMixPlan = null
        activeMixPlan = null
        if (mixIncoming !== active) {
            restoreMixPlaybackParameters(mixIncoming)
            if (hadPrepared && rewindPreparedIncoming) {
                runCatching {
                    mixIncoming.pause()
                    mixIncoming.playWhenReady = false
                    mixIncoming.seekTo(0)
                }
            }
        }
    }

    private fun abortPreparedTrueMix() {
        clearPreparedMixState(rewindIncoming = true)
        machine.reset()
        if (!externalMode) logicalItems.getOrNull(currentIndex + 1)?.let(::armNormalAdvance)
        invalidateState()
    }

    private fun applyVolumes() {
        // Normalization gain and limiting are owned by each engine's GainAudioProcessor.
        // Engine volume is only the user volume times the crossfade envelope.
        val a = (userVolume * gainOf(engineA)).coerceIn(0f, 1f)
        val b = (userVolume * gainOf(engineB)).coerceIn(0f, 1f)
        runCatching { engineA.volume = a }
        runCatching { engineB.volume = b }
    }

    private fun gainOf(engine: ExoPlayer): Float {
        val outgoing = outgoingEngine
        val incoming = incomingEngine
        if (outgoing != null && incoming != null) {
            return when (engine) {
                outgoing -> currentGains.outgoing
                incoming -> currentGains.incoming
                else -> 0f
            }
        }
        return if (engine === active) 1f else 0f
    }

    /**
     * Keeps the logical timeline in sync when the engine auto-advances. This also repairs a
     * missed [armNormalAdvance] (for example an engine-driven transition that was not armed),
     * so the logical index still follows the engine instead of drifting behind it.
     */
    private fun syncNormalAdvanceIndex() {
        val playing = active.currentMediaItem?.mediaId ?: return
        if (machine.phase == CrossfadePhase.CROSSFADING || machine.phase == CrossfadePhase.HANDOFF) return
        val index = logicalItems.indexOfFirst { it.mediaId == playing }
        if (index > currentIndex) {
            currentIndex = index
            normalAdvanceArmed = false
            pendingDiscontinuity =
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION to active.currentPosition
        }
    }

    /** Audio focus and becoming-noisy belong to the audible engine only, including after handoff. */
    private fun transferFocus(target: ExoPlayer) {
        if (target === active) return
        runCatching {
            other(target).setAudioAttributes(audioAttributes, false)
            target.setAudioAttributes(audioAttributes, true)
        }
            .onFailure { Log.w(TAG, "focus transfer failed ${engineSessions()}", it) }
        runCatching {
            target.setHandleAudioBecomingNoisy(true)
            other(target).setHandleAudioBecomingNoisy(false)
        }
            .onFailure { Log.w(TAG, "becoming-noisy transfer failed ${engineSessions()}", it) }
        Log.d(
            TAG,
            "focus/noisy target=${labelOf(target)} other=${labelOf(other(target))} " +
                "${engineSessions()}"
        )
    }

    private fun effectsOf(engine: ExoPlayer): AudioEffects =
        if (engine === engineA) effectsA else effectsB

    /**
     * Clears the inactive/preloaded engine's target to the conservative fallback through the
     * same transition guard as next-target updates. During a crossfade/handoff/prepared mix the
     * existing incoming target is preserved (CF-01); otherwise bookkeeping is cleared and the
     * queue's resolved target can overwrite the fallback at any time.
     */
    private fun clearNextTarget(reason: String): Boolean {
        if (released || externalMode) return false
        val engine = other(active)
        if (transitionInProgress() && nextTargetGainDb != null) {
            Log.d(
                TAG,
                "$reason next clear ignored during transition engine=${labelOf(engine)} " +
                    "preserved=$nextTargetGainDb",
            )
            return false
        }
        nextTargetGainDb = null
        nextTargetPeak = null
        effectsOf(engine).setTrackGain(null)
        Log.d(TAG, "$reason next target cleared to fallback engine=${labelOf(engine)}")
        applyVolumes()
        return true
    }

    private fun clearActiveTarget(reason: String): Boolean {
        if (released || externalMode) return false
        if (transitionInProgress() && currentTargetGainDb != null) {
            Log.d(
                TAG,
                "$reason current clear ignored during transition engine=${labelOf(active)} " +
                    "preserved=$currentTargetGainDb",
            )
            return false
        }
        currentTargetGainDb = null
        currentTargetPeak = null
        effectsOf(active).setTrackGain(null)
        Log.d(TAG, "$reason current target cleared to fallback engine=${labelOf(active)}")
        applyVolumes()
        return true
    }

    /**
     * Explicit neutral (0 dB) reset for external live streams and stop paths. [bypass] also
     * disables the limiter so radio/podcasts are unclamped and zero-latency while external;
     * false restores the configured limiter for the next music playback. Gain bookkeeping is
     * cleared but no conservative fallback attenuation is applied.
     */
    private fun neutralizeEngineGain(engine: ExoPlayer, bypass: Boolean) {
        if (released) return
        effectsOf(engine).setNormalizationBypass(bypass)
        if (engine === active) {
            currentTargetGainDb = null
            currentTargetPeak = null
        } else {
            nextTargetGainDb = null
            nextTargetPeak = null
        }
        Log.d(TAG, "engine=${labelOf(engine)} gain neutralized bypass=$bypass")
    }

    private fun other(engine: ExoPlayer): ExoPlayer = if (engine === engineA) engineB else engineA

    private fun labelOf(engine: ExoPlayer): String = if (engine === engineA) "A" else "B"

    private fun sessionOf(engine: ExoPlayer): Int =
        runCatching { engine.audioSessionId }.getOrDefault(0)

    private fun volumeOf(engine: ExoPlayer): Float =
        runCatching { engine.volume }.getOrDefault(0f)

    private fun engineSessions(): String =
        "sessionA=${sessionOf(engineA)} sessionB=${sessionOf(engineB)}"

    private fun engineVolumes(): String =
        "volumeA=${volumeOf(engineA)} volumeB=${volumeOf(engineB)}"

    private fun nowMs(): Long = SystemClock.elapsedRealtime()

    private companion object {
        private const val TAG = "MLibCrossfade"
        private const val MIX_SEEK_TOLERANCE_MS = 20L
        private const val MIX_INCOMING_POSITION_TOLERANCE_MS = 40L
        private const val MIX_OUTGOING_POSITION_TOLERANCE_MS = 90L
        private const val MIX_START_TOLERANCE_MS = 40L
        private const val MIX_PHASE_LOCK_INTERVAL_MS = 20L
        private const val MIX_PHASE_LOCK_LOG_INTERVAL_MS = 500L
        private const val MIX_PHASE_LOCK_INITIAL_COMPENSATION_MS = 10L
        private const val MIX_MIN_PLAYBACK_SPEED = 0.05f
        private const val MIX_MAX_PLAYBACK_SPEED = 8f
        private const val PRELOAD_RETRY_DELAY_MS = 500L

        private val EXTRA_COMMANDS =
            intArrayOf(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_RELEASE,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SET_SPEED_AND_PITCH,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TRACKS,
                Player.COMMAND_GET_VOLUME,
                Player.COMMAND_SET_VOLUME,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
                Player.COMMAND_SET_AUDIO_ATTRIBUTES,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_SET_PLAYLIST_METADATA,
                Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            )
    }
}
