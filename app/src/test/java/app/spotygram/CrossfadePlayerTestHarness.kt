package app.spotygram

import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi

/**
 * Deterministic two-deck harness for CrossfadePlayer.
 *
 * The production composite is exercised through the real Media3
 * ForwardingSimpleBasePlayer/SimpleBasePlayer state machine on the Robolectric main looper,
 * while each engine is a scripted ExoPlayer whose playlist/state changes are synchronous and
 * observable. No audio, codec, MediaSource or real clock is involved.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class ScriptedExoPlayer(
    val engineName: String,
    initialAudioFocus: Boolean = false,
    var durationMs: Long = 60_000L,
    private val sessionId: Int = 0,
) : TestExoPlayerBase() {
    private val listeners = mutableListOf<Player.Listener>()
    private val playlist = mutableListOf<MediaItem>()
    private var currentIndex = C.INDEX_UNSET
    private var positionMs = 0L
    private var playbackStateValue = Player.STATE_IDLE
    private var playWhenReadyValue = false
    private var playbackSuppressionReasonValue = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    private var repeatModeValue = Player.REPEAT_MODE_OFF
    private var shuffleModeEnabledValue = false
    private var volumeValue = 1f
    private var audioAttributesValue = AudioAttributes.DEFAULT
    private var playbackParametersValue = PlaybackParameters.DEFAULT
    @Suppress("DEPRECATION")
    private var trackSelectionParametersValue = TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT
    private var releasedValue = false
    var handlesAudioFocus = initialAudioFocus
    var handlesBecomingNoisy = false
    val operations = mutableListOf<String>()
    val playWhenReadyWrites = mutableListOf<Boolean>()
    /** When set, the next [prepare] emits this error and leaves the deck IDLE. */
    var prepareError: PlaybackException? = null
    /** When set, the next [seekTo] reports this playback state (for example leaving ENDED). */
    var stateAfterNextSeek: Int? = null

    fun clearOperations() {
        operations.clear()
        playWhenReadyWrites.clear()
    }

    val mediaIds: List<String>
        get() = playlist.map { it.mediaId }

    val playlistSnapshot: List<MediaItem>
        get() = playlist.toList()

    override fun getApplicationLooper(): Looper = Looper.getMainLooper()

    override fun getPlaybackLooper(): Looper = Looper.getMainLooper()

    override fun getClock(): Clock = Clock.DEFAULT

    override fun addListener(listener: Player.Listener) {
        if (listeners.none { it === listener }) listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.removeAll { it === listener }
    }

    override fun getAvailableCommands(): Player.Commands = ALL_COMMANDS

    override fun getPlaybackState(): Int = playbackStateValue

    /** Scripts an asynchronous engine state transition (for example BUFFERING) deterministically. */
    fun scriptPlaybackState(state: Int) {
        updatePlaybackState(state)
    }

    /** Scripts a playWhenReady transition with an explicit Media3 reason (focus/noisy). */
    fun scriptPlayWhenReadyChange(playWhenReady: Boolean, reason: Int) {
        if (playWhenReadyValue == playWhenReady) return
        updatePlayWhenReady(playWhenReady, reason)
    }

    fun scriptFocusLoss(
        reason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
    ) {
        scriptPlayWhenReadyChange(false, reason)
    }

    fun scriptPlaybackSuppression(reason: Int) {
        if (playbackSuppressionReasonValue == reason) return
        playbackSuppressionReasonValue = reason
        listeners.toList().forEach { it.onPlaybackSuppressionReasonChanged(reason) }
    }

    fun scriptError(
        error: PlaybackException,
        stateAfter: Int = Player.STATE_IDLE,
    ) {
        listeners.toList().forEach { it.onPlayerError(error) }
        updatePlaybackState(stateAfter)
    }

    override fun getPlaybackSuppressionReason(): Int = playbackSuppressionReasonValue

    override fun getPlayWhenReady(): Boolean = playWhenReadyValue

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        playWhenReadyWrites.add(playWhenReady)
        if (playWhenReadyValue == playWhenReady) return
        updatePlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
    }

    /** Scripts an active-engine auto advance to another occurrence in its playlist. */
    fun scriptAutoAdvanceTo(index: Int) {
        if (releasedValue || index !in playlist.indices) return
        currentIndex = index
        positionMs = 0L
        val item = currentItem()
        listeners.toList().forEach {
            it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
    }

    /**
     * Models ExoPlayer reaching the end of the current track: it auto-advances to the next
     * physical playlist item, or reports STATE_ENDED when no next item was appended.
     */
    fun scriptTrackEnded() {
        if (releasedValue || currentIndex !in playlist.indices) return
        val nextIndex = currentIndex + 1
        if (nextIndex in playlist.indices) {
            currentIndex = nextIndex
            positionMs = 0L
            val item = currentItem()
            listeners.toList().forEach {
                it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            }
        } else {
            updatePlaybackState(Player.STATE_ENDED)
        }
    }

    private fun updatePlayWhenReady(playWhenReady: Boolean, reason: Int) {
        val oldPlaying = wasPlaying()
        playWhenReadyValue = playWhenReady
        listeners.toList().forEach { it.onPlayWhenReadyChanged(playWhenReady, reason) }
        if (oldPlaying != wasPlaying()) {
            listeners.toList().forEach { it.onIsPlayingChanged(wasPlaying()) }
        }
    }

    private fun wasPlaying(): Boolean =
        playWhenReadyValue && playbackStateValue == Player.STATE_READY && !releasedValue

    override fun prepare() {
        if (releasedValue) return
        val error = prepareError
        if (error != null) {
            prepareError = null
            listeners.toList().forEach { it.onPlayerError(error) }
            updatePlaybackState(Player.STATE_IDLE)
            return
        }
        val target =
            if (playlist.isEmpty()) Player.STATE_IDLE else Player.STATE_READY
        updatePlaybackState(target)
    }

    override fun stop() {
        updatePlaybackState(Player.STATE_IDLE)
    }

    override fun release() {
        releasedValue = true
    }

    override fun isReleased(): Boolean = releasedValue

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        setMediaItems(
            mediaItems,
            if (resetPosition) 0 else currentIndex.coerceAtLeast(0),
            C.TIME_UNSET,
        )
    }

    override fun setMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ) {
        operations.add("set:${mediaItems.joinToString(",") { it.mediaId }}@$startIndex")
        if (releasedValue) return
        val oldItem = currentItem()
        playlist.clear()
        playlist.addAll(mediaItems)
        currentIndex =
            if (mediaItems.isEmpty()) C.INDEX_UNSET
            else startIndex.coerceIn(0, mediaItems.lastIndex)
        positionMs =
            if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs.coerceAtLeast(0L)
        updatePlaybackState(Player.STATE_IDLE)
        val newItem = currentItem()
        if (oldItem?.mediaId != newItem?.mediaId) {
            listeners.toList().forEach {
                it.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            }
        }
    }

    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
        operations.add("add:$index:${mediaItems.joinToString(",") { it.mediaId }}")
        if (releasedValue || mediaItems.isEmpty()) return
        val insert = index.coerceIn(0, playlist.size)
        val oldItem = currentItem()
        val wasEmpty = playlist.isEmpty()
        playlist.addAll(insert, mediaItems)
        if (wasEmpty) {
            currentIndex = insert
        } else if (insert <= currentIndex) {
            currentIndex += mediaItems.size
        }
        val newItem = currentItem()
        if (oldItem?.mediaId != newItem?.mediaId) {
            listeners.toList().forEach {
                it.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            }
        }
    }

    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
        operations.add("move:$fromIndex:$toIndex:$newIndex")
        if (releasedValue) return
        val from = fromIndex.coerceIn(0, playlist.size)
        val to = toIndex.coerceIn(from, playlist.size)
        if (from == to) return
        val moved = playlist.subList(from, to).toList()
        playlist.subList(from, to).clear()
        playlist.addAll(newIndex.coerceIn(0, playlist.size), moved)
    }

    override fun replaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ) {
        operations.add("replace:$fromIndex:$toIndex:${mediaItems.joinToString(",") { it.mediaId }}")
        if (releasedValue) return
        val from = fromIndex.coerceIn(0, playlist.size)
        val to = toIndex.coerceIn(from, playlist.size)
        playlist.subList(from, to).clear()
        playlist.addAll(from, mediaItems)
        if (playlist.isEmpty()) {
            currentIndex = C.INDEX_UNSET
            positionMs = 0L
        } else if (currentIndex >= playlist.size) {
            currentIndex = playlist.lastIndex
        }
    }

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        operations.add("remove:$fromIndex:$toIndex")
        if (releasedValue || playlist.isEmpty()) return
        val from = fromIndex.coerceIn(0, playlist.size)
        val to = toIndex.coerceIn(from, playlist.size)
        if (from == to) return
        val oldItem = currentItem()
        val removesCurrent = currentIndex in from until to
        val removedBefore = (from until to).count { it < currentIndex }
        playlist.subList(from, to).clear()
        currentIndex =
            when {
                playlist.isEmpty() -> C.INDEX_UNSET
                removesCurrent -> from.coerceAtMost(playlist.lastIndex)
                else -> (currentIndex - removedBefore).coerceIn(0, playlist.lastIndex)
            }
        if (playlist.isEmpty()) positionMs = 0L
        updatePlaybackState(if (playlist.isEmpty()) Player.STATE_IDLE else playbackStateValue)
        val newItem = currentItem()
        if (oldItem?.mediaId != newItem?.mediaId) {
            listeners.toList().forEach {
                it.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            }
        }
    }

    override fun seekTo(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
        isRepeatedSeek: Boolean,
    ) {
        if (releasedValue || playlist.isEmpty()) return
        currentIndex = mediaItemIndex.coerceIn(0, playlist.lastIndex)
        this.positionMs =
            if (positionMs == C.TIME_UNSET) 0L else positionMs.coerceAtLeast(0L)
        val nextState = stateAfterNextSeek
        if (nextState != null) {
            stateAfterNextSeek = null
            updatePlaybackState(nextState)
        }
    }

    override fun getCurrentTimeline(): Timeline =
        if (playlist.isEmpty()) Timeline.EMPTY
        else ScriptedTimeline(playlist.toList(), durationMs)

    override fun getCurrentMediaItemIndex(): Int = currentIndex

    override fun getCurrentPeriodIndex(): Int =
        if (currentIndex == C.INDEX_UNSET) 0 else currentIndex

    override fun getDuration(): Long =
        if (currentIndex in playlist.indices) durationMs else C.TIME_UNSET

    override fun getCurrentPosition(): Long =
        if (playlist.isEmpty()) 0L else positionMs

    override fun getBufferedPosition(): Long = getCurrentPosition()

    override fun getTotalBufferedDuration(): Long = 0L

    override fun getContentPosition(): Long = getCurrentPosition()

    override fun getContentBufferedPosition(): Long = getCurrentPosition()

    override fun isLoading(): Boolean = false

    override fun isPlayingAd(): Boolean = false

    override fun getCurrentAdGroupIndex(): Int = C.INDEX_UNSET

    override fun getCurrentAdIndexInAdGroup(): Int = C.INDEX_UNSET

    override fun getSeekBackIncrement(): Long = 5_000L

    override fun getSeekForwardIncrement(): Long = 5_000L

    override fun getMaxSeekToPreviousPosition(): Long = 3_000L

    override fun getRepeatMode(): Int = repeatModeValue

    override fun setRepeatMode(repeatMode: Int) {
        repeatModeValue = repeatMode
    }

    override fun getShuffleModeEnabled(): Boolean = shuffleModeEnabledValue

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        shuffleModeEnabledValue = shuffleModeEnabled
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParametersValue

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        playbackParametersValue = playbackParameters
    }

    override fun getVolume(): Float = volumeValue

    override fun setVolume(volume: Float) {
        volumeValue = volume.coerceIn(0f, 1f)
    }

    override fun getAudioAttributes(): AudioAttributes = audioAttributesValue

    override fun setAudioAttributes(audioAttributes: AudioAttributes, handleAudioFocus: Boolean) {
        audioAttributesValue = audioAttributes
        handlesAudioFocus = handleAudioFocus
    }

    override fun getTrackSelectionParameters(): TrackSelectionParameters =
        trackSelectionParametersValue

    override fun setTrackSelectionParameters(parameters: TrackSelectionParameters) {
        trackSelectionParametersValue = parameters
    }

    override fun getCurrentTracks(): Tracks = Tracks.EMPTY

    override fun getMediaMetadata(): MediaMetadata =
        currentItem()?.mediaMetadata ?: MediaMetadata.EMPTY

    override fun getPlaylistMetadata(): MediaMetadata = MediaMetadata.EMPTY

    override fun getCurrentCues(): CueGroup = CueGroup.EMPTY_TIME_ZERO

    override fun getDeviceInfo(): DeviceInfo = DeviceInfo.UNKNOWN

    override fun getDeviceVolume(): Int = 100

    override fun isDeviceMuted(): Boolean = false

    override fun getVideoSize(): VideoSize = VideoSize.UNKNOWN

    override fun getSurfaceSize(): Size = Size.ZERO

    override fun getAudioSessionId(): Int = sessionId

    override fun setHandleAudioBecomingNoisy(handleAudioBecomingNoisy: Boolean) {
        handlesBecomingNoisy = handleAudioBecomingNoisy
    }

    override fun addAnalyticsListener(listener: androidx.media3.exoplayer.analytics.AnalyticsListener) = Unit

    override fun removeAnalyticsListener(listener: androidx.media3.exoplayer.analytics.AnalyticsListener) = Unit

    private fun currentItem(): MediaItem? = playlist.getOrNull(currentIndex)

    private fun updatePlaybackState(state: Int) {
        if (playbackStateValue == state) return
        playbackStateValue = state
        listeners.toList().forEach { it.onPlaybackStateChanged(state) }
    }

    private companion object {
        val ALL_COMMANDS: Player.Commands = Player.Commands.Builder().addAllCommands().build()
    }
}

private class ScriptedTimeline(
    private val items: List<MediaItem>,
    private val durationMs: Long,
) : Timeline() {
    private fun uidFor(index: Int): String = "${items[index].mediaId}@$index"

    private fun durationUs(): Long =
        if (durationMs > 0L) durationMs * 1_000L else C.TIME_UNSET

    override fun getWindowCount(): Int = items.size

    override fun getPeriodCount(): Int = items.size

    override fun getWindow(
        windowIndex: Int,
        window: Window,
        defaultPositionProjectionUs: Long,
    ): Window {
        val item = items[windowIndex]
        window.set(
            uidFor(windowIndex),
            item,
            null,
            C.TIME_UNSET,
            C.TIME_UNSET,
            C.TIME_UNSET,
            true,
            false,
            MediaItem.LiveConfiguration.UNSET,
            0L,
            durationUs(),
            windowIndex,
            windowIndex,
            0L,
        )
        return window
    }

    override fun getPeriod(
        periodIndex: Int,
        period: Period,
        setIds: Boolean,
    ): Period {
        val id = uidFor(periodIndex)
        period.set(id, id, periodIndex, durationUs(), 0L)
        return period
    }

    override fun getIndexOfPeriod(uid: Any): Int =
        items.indices.firstOrNull { uidFor(it) == uid } ?: C.INDEX_UNSET

    override fun getUidOfPeriod(periodIndex: Int): Any = uidFor(periodIndex)
}
