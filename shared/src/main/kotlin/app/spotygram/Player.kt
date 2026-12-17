package app.spotygram

data class MediaItem(
    val mediaId: String,
    val title: String = "",
    val artist: String = "",
    val artwork: String = "",
)

data class PlaybackParameters(val speed: Float = 1f)

class PlaybackException(val errorCode: Int, val errorCodeName: String) : Exception(errorCodeName) {
    companion object {
        const val ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED = 3003
        const val ERROR_CODE_PARSING_CONTAINER_MALFORMED = 3001
        const val ERROR_CODE_DECODING_FORMAT_UNSUPPORTED = 4005
        const val ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES = 4004
    }
}

/** A bounded physical timeline. The complete queue belongs to PlaybackQueue. */
interface Player {
    val isConnected: Boolean get() = true
    val currentMediaItem: MediaItem?
    val currentMediaItemIndex: Int
    val mediaItemCount: Int
    val currentPosition: Long
    val duration: Long
    val isPlaying: Boolean
    val playbackState: Int
    val playWhenReady: Boolean
    val playbackParameters: PlaybackParameters
    var shuffleModeEnabled: Boolean
        get() = false
        set(_) {}
    var repeatMode: Int
    /**
     * Applies the queue's repeat mode to the engine. Queue-managed looping only needs the
     * engine to report repeat-one; composite engines that also expose a controller repeat mode
     * override this to keep repeat-all visible without changing engine looping.
     */
    fun applyPlaybackRepeatMode(repeatMode: Int) {
        this.repeatMode =
            if (repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE
            else Player.REPEAT_MODE_OFF
    }
    var volume: Float
    val supportsVolumeControl: Boolean get() = false
    fun toggleMute() { volume = if (volume > 0f) 0f else 1f }

    fun prepare()
    fun play()
    fun pause()
    fun stop()
    fun seekTo(position: Long)
    fun seekToDefaultPosition()
    fun seekToPreviousMediaItem()
    fun seekToNextMediaItem()
    /** Normal hard skip that bypasses any next-command integration policy. */
    fun hardSkipToNext() {
        seekToNextMediaItem()
    }
    fun setPlaybackSpeed(speed: Float)
    fun setEqualizerCurve(curve: EqualizerCurve) {}
    fun setNormalization(enabled: Boolean, preampDb: Float) {}
    /** Attaches the safety true-peak limiter, or releases it when [config] is null. */
    fun setNormalizationLimiter(config: LimiterConfig?) {}
    /**
     * True bypass for external radio/podcast streams: 0 dB gain with the limiter disabled.
     * Passing false restores the configured limiter for music playback.
     */
    fun setNormalizationBypass(bypass: Boolean) {}
    /** Selects album vs track ReplayGain tags on engines that apply tags directly. */
    fun setReplayGainAlbum(album: Boolean) {}
    fun setTrackReplayGain(gainDb: Float?, peak: Float?) {}
    /**
     * Enables measured/ReplayGain loudness on engines that apply it directly (Android).
     * Desktop mpv keeps its tag-driven [setNormalization] path and ignores this.
     */
    fun setGainEnabled(enabled: Boolean) {}
    /** Applies the resolved gain (preamp/ceiling already included) to the current track. */
    fun setTrackGain(gainDb: Float?) {}
    /** Applies the resolved gain to the preloaded next track; composite-only. */
    fun setNextTrackGain(gainDb: Float?) {}
    /** True only for the dual-engine Android composite; other engines have no crossfade. */
    val supportsTrueCrossfade: Boolean get() = false
    /** True when a true-crossfade has overrun its own deadline (stalled ticker). */
    fun crossfadeOverdue(): Boolean = false
    /** Starts an overlapping fade; returns false when no overlap is possible. */
    fun beginCrossfade(fadeMs: Long): Boolean = false
    /** Starts an overlapping Mix transition with the DJ-style gain curve, when supported. */
    fun beginMixCrossfade(fadeMs: Long): Boolean = beginCrossfade(fadeMs)
    /**
     * Preloads [item] on the inactive engine as the incoming track for a MIX-04 blend into a
     * new queue. Engines without queue blending return false and callers keep the normal start.
     */
    fun prepareQueueBlend(item: MediaItem, gainDb: Float? = null, peak: Float? = null): Boolean =
        false
    /** True when the inactive engine holds [itemId] ready for a prepared queue blend. */
    fun isQueueBlendPrepared(itemId: String): Boolean = false
    /**
     * Starts an immediate timed MIX overlap toward the prepared queue-blend target. On handoff
     * the engine installs [window] at [index] (the new queue starting at track 0) atomically and
     * notifies [Listener.onCrossfadeHandoff]. Unsupported engines return false.
     */
    fun beginQueueBlend(
        window: List<MediaItem>,
        index: Int,
        fadeMs: Long,
        gainDb: Float? = null,
        peak: Float? = null,
    ): Boolean = false
    /** Prepares a beat-matched true-mix transition on the incoming engine, when supported. */
    fun prepareTrueMix(plan: MixTransitionPlan): Boolean = false
    /** True when the engine still holds a prepared true-mix plan (optionally matching [plan]). */
    fun hasPreparedMix(plan: MixTransitionPlan? = null): Boolean = false
    /** Starts a previously prepared beat-matched true-mix transition, when supported. */
    fun beginTrueMix(plan: MixTransitionPlan): Boolean = false
    /** Immediately finishes an active overlap/mix transition without a fade. */
    fun finishTransitionNow(): Boolean = false
    /** True when the inactive engine holds the logical next track ready for cue. */
    fun isNextCuePrepared(): Boolean = false
    /** Inactive preload error/ENDED/retry-limit diagnostics for the next logical cue. */
    fun nextCueDiagnostics(): NextCueDiagnostics = NextCueDiagnostics()
    /**
     * User-action recovery for a stalled next cue: asks the engine to reload/prepare the
     * logical next item on the inactive deck when no prepared mix/queue blend owns it.
     * Returns true when a retry was armed.
     */
    fun retryNextCue(): Boolean = false
    /** Notified when next-cue readiness can change (inactive engine state/media/error/preload). */
    fun setNextCueChangedListener(listener: (() -> Unit)?) {}
    fun cancelCrossfade() {}
    /**
     * Starts an external HTTP/HLS stream without touching the saved Track queue. Engines that
     * cannot play external media return false.
     */
    fun playExternal(
        uri: String,
        title: String,
        artist: String?,
        artworkUri: String?,
        mimeType: String?,
        isLive: Boolean,
        mediaId: String? = null,
    ): Boolean = false
    /**
     * Replaces the currently playing external stream with [uri] without touching the queue,
     * progress or saved position. Engines without external streams return false.
     */
    fun replaceExternalStream(
        uri: String,
        mimeType: String? = null,
        isLive: Boolean = true,
    ): Boolean = false
    /** True while an external stream owns the engine instead of the Track queue. */
    fun isExternalMode(): Boolean = false
    /** ReplayGain for the preloaded next track when a true crossfade is prepared. */
    fun setNextTrackReplayGain(gainDb: Float?, peak: Float?) {}
    fun isCommandAvailable(command: Int): Boolean
    fun setMediaItems(items: List<MediaItem>, index: Int, position: Long)
    /**
     * Atomically reconciles the bounded logical window while preserving the active item when
     * possible. Returns true when the engine applied the window without a full reload; false
     * lets the caller fall back to [setMediaItems].
     */
    fun syncWindow(items: List<MediaItem>, index: Int, position: Long? = null): Boolean {
        if (items.isEmpty() || index !in items.indices) return false
        val old = currentMediaItem
        val targetPosition =
            position ?: if (old?.mediaId == items[index].mediaId) currentPosition else 0L
        setMediaItems(items, index, targetPosition)
        return true
    }
    fun clearMediaItems()
    fun removeMediaItems(from: Int, to: Int)
    fun addMediaItem(index: Int, item: MediaItem)
    fun addMediaItem(item: MediaItem) = addMediaItem(mediaItemCount, item)
    fun addListener(listener: Listener)
    fun removeListener(listener: Listener)
    fun release()

    data class PositionInfo(val mediaItemIndex: Int, val mediaItem: MediaItem?, val positionMs: Long)
    class Events(private vararg val values: Int) {
        fun containsAny(vararg candidates: Int) = candidates.any { it in values }
    }
    interface Listener {
        fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {}
        fun onIsPlayingChanged(isPlaying: Boolean) {}
        fun onMediaItemTransition(item: MediaItem?, reason: Int) {}
        fun onPositionDiscontinuity(oldPosition: PositionInfo, newPosition: PositionInfo, reason: Int) {}
        fun onRepeatModeChanged(repeatMode: Int) {}
        fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {}
        fun onEvents(player: Player, events: Events) {}
        fun onPlayerError(error: PlaybackException) {}
        /** The composite handed playback from the outgoing to the incoming engine. */
        fun onCrossfadeHandoff(item: MediaItem?) {}
    }

    companion object {
        const val STATE_IDLE = 1
        const val STATE_BUFFERING = 2
        const val STATE_READY = 3
        const val STATE_ENDED = 4
        const val REPEAT_MODE_OFF = 0
        const val REPEAT_MODE_ONE = 1
        const val REPEAT_MODE_ALL = 2
        const val MEDIA_ITEM_TRANSITION_REASON_REPEAT = 0
        const val MEDIA_ITEM_TRANSITION_REASON_AUTO = 1
        const val MEDIA_ITEM_TRANSITION_REASON_SEEK = 2
        const val MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED = 3
        const val DISCONTINUITY_REASON_AUTO_TRANSITION = 0
        const val DISCONTINUITY_REASON_SEEK = 1
        const val EVENT_PLAYBACK_STATE_CHANGED = 4
        const val EVENT_PLAY_WHEN_READY_CHANGED = 5
        const val EVENT_REPEAT_MODE_CHANGED = 8
        const val EVENT_SHUFFLE_MODE_ENABLED_CHANGED = 9
        const val EVENT_POSITION_DISCONTINUITY = 11
        const val COMMAND_SET_SPEED_AND_PITCH = 13
    }
}
