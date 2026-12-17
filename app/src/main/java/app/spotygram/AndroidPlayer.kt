package app.spotygram

import android.net.Uri
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import java.io.File
import androidx.media3.common.Player as NativePlayer
import androidx.media3.common.MediaItem as NativeItem

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AndroidPlayer(
    val native: NativePlayer,
    private val allowedArtworkRoots: List<File> = emptyList(),
    private val contentAuthority: String? = null,
    gainProcessor: GainAudioProcessor? = null,
) : Player, ImmediateGainPlayer {
    private val listeners = mutableMapOf<Player.Listener, NativePlayer.Listener>()
    private val exoPlayer = native as? ExoPlayer
    private val crossfadePlayer = native as? CrossfadePlayer
    private val effects =
        exoPlayer?.let { engine ->
            val processor =
                gainProcessor
                    ?: GainAudioProcessor().also {
                        Log.w(
                            TAG,
                            "single engine has no attached GainAudioProcessor; " +
                                "normalization gain will not reach the audio sink",
                        )
                    }
            AudioEffects(engine, "single", processor)
        }
    @Volatile private var released = false
    private var baseVolume = runCatching { native.volume }.getOrDefault(1f).coerceIn(0f, 1f)

    init {
        crossfadePlayer?.setHandoffListener { item ->
            listeners.keys.toList().forEach { listener ->
                runCatching { listener.onCrossfadeHandoff(item?.shared()) }
            }
        }
    }

    override val isConnected get() = (native as? MediaController)?.isConnected ?: true
    override val currentMediaItem get() = native.currentMediaItem?.shared()
    override val currentMediaItemIndex get() = native.currentMediaItemIndex
    override val mediaItemCount get() = native.mediaItemCount
    override val currentPosition get() = native.currentPosition
    override val duration get() = native.duration
    override val isPlaying get() = native.isPlaying
    override val playbackState get() = native.playbackState
    override val playWhenReady get() = native.playWhenReady
    override val playbackParameters get() = PlaybackParameters(native.playbackParameters.speed)
    override var shuffleModeEnabled: Boolean
        get() = native.shuffleModeEnabled
        set(value) {
            // CrossfadePlayer keeps only a logical shuffle flag (its engines never shuffle).
            // The single-engine fallback must never let native shuffle reorder the bounded
            // previous/current/next window; the queue owns order/shuffle path cycling.
            if (crossfadePlayer != null) native.setShuffleModeEnabled(value)
            else native.setShuffleModeEnabled(false)
        }
    private fun engineRepeatMode(repeatMode: Int): Int =
        if (crossfadePlayer != null) {
            repeatMode
        } else if (repeatMode == Player.REPEAT_MODE_ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
    override var repeatMode: Int
        get() = native.repeatMode
        set(value) { native.repeatMode = engineRepeatMode(value) }
    override fun applyPlaybackRepeatMode(repeatMode: Int) {
        // Apply unconditionally: a stale native REPEAT_ALL from a controller must be
        // downgraded to OFF even when the logical queue repeat mode is REPEAT_ALL.
        native.repeatMode = engineRepeatMode(repeatMode)
    }
    override var volume: Float
        get() = baseVolume
        set(value) {
            val updated = value.coerceIn(0f, 1f)
            if (released || baseVolume == updated) return
            baseVolume = updated
            applyVolume()
        }
    override val supportsTrueCrossfade get() = crossfadePlayer != null
    override fun isExternalMode(): Boolean =
        crossfadePlayer?.isExternalMode()
            ?: (native.currentMediaItem?.isExternalStreamItem() == true)
    override fun playExternal(
        uri: String,
        title: String,
        artist: String?,
        artworkUri: String?,
        mimeType: String?,
        isLive: Boolean,
        mediaId: String?,
    ): Boolean {
        if (released || !isExternalStreamUri(uri)) return false
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.e(
                TAG,
                "playExternal called off the main thread: ${Thread.currentThread().name}",
            )
            return false
        }
        return runCatching {
            val item =
                radioNativeMediaItem(uri, title, artist, artworkUri, mimeType, isLive, mediaId)
            // Single-engine external playback must bypass normalization and the limiter.
            effects?.setNormalizationBypass(true)
            native.setMediaItems(listOf(item))
            native.prepare()
            native.play()
            true
        }
            .onFailure { Log.e(TAG, "playExternal failed uri=$uri", it) }
            .getOrDefault(false)
    }
    override fun replaceExternalStream(
        uri: String,
        mimeType: String?,
        isLive: Boolean,
    ): Boolean {
        if (released || !uri.trim().startsWith("https://", ignoreCase = true)) return false
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.e(
                TAG,
                "replaceExternalStream called off the main thread: ${Thread.currentThread().name}",
            )
            return false
        }
        val composite = crossfadePlayer
        if (composite != null) {
            return runCatching {
                    composite.replaceCurrentExternalStream(uri, mimeType, isLive)
                }
                .onFailure { Log.e(TAG, "replaceExternalStream failed uri=$uri", it) }
                .getOrDefault(false)
        }
        return runCatching {
                val index = native.currentMediaItemIndex
                val count = native.mediaItemCount
                val current = native.currentMediaItem ?: return@runCatching false
                if (!current.isExternalStreamItem()) return@runCatching false
                if (index !in 0 until count) return@runCatching false
                val playlist = (0 until count).map(native::getMediaItemAt)
                if (playlist[index].mediaId != current.mediaId) return@runCatching false
                val expectedId = current.mediaId.trim()
                if (expectedId.isEmpty()) return@runCatching false
                val metadata = current.mediaMetadata
                val live =
                    isLive ||
                        current.liveConfiguration !=
                            androidx.media3.common.MediaItem.LiveConfiguration.UNSET
                val item =
                    radioNativeMediaItem(
                        uri = uri,
                        title = metadata.title?.toString().orEmpty(),
                        artist = metadata.artist?.toString(),
                        artworkUri = metadata.artworkUri?.toString(),
                        mimeType = mimeType,
                        isLive = live,
                        mediaId = expectedId,
                    )
                if (item.mediaId != expectedId) return@runCatching false
                val rebuilt = playlist.toMutableList()
                rebuilt[index] = item
                val shouldPlay = native.playWhenReady
                native.setMediaItems(rebuilt, index, 0L)
                native.prepare()
                native.playWhenReady = shouldPlay
                if (shouldPlay) native.play()
                true
            }
            .onFailure { Log.e(TAG, "replaceExternalStream failed uri=$uri", it) }
            .getOrDefault(false)
    }
    override fun crossfadeOverdue(): Boolean = crossfadePlayer?.crossfadeOverdue() ?: false
    override fun beginCrossfade(fadeMs: Long) = crossfadePlayer?.beginCrossfade(fadeMs) ?: false
    override fun beginMixCrossfade(fadeMs: Long): Boolean =
        runCatching { crossfadePlayer?.beginMixCrossfade(fadeMs) ?: false }
            .onFailure { Log.e(TAG, "beginMixCrossfade failed", it) }
            .getOrDefault(false)
    override fun prepareQueueBlend(item: MediaItem, gainDb: Float?, peak: Float?): Boolean =
        runCatching { crossfadePlayer?.prepareQueueBlend(item.native(), gainDb, peak) ?: false }
            .onFailure { Log.e(TAG, "prepareQueueBlend failed", it) }
            .getOrDefault(false)
    override fun isQueueBlendPrepared(itemId: String): Boolean =
        runCatching { crossfadePlayer?.isQueueBlendPrepared(itemId) ?: false }
            .onFailure { Log.e(TAG, "isQueueBlendPrepared failed", it) }
            .getOrDefault(false)
    override fun beginQueueBlend(
        window: List<MediaItem>,
        index: Int,
        fadeMs: Long,
        gainDb: Float?,
        peak: Float?,
    ): Boolean =
        runCatching {
                crossfadePlayer?.beginQueueBlend(
                    window.map { it.native() },
                    index,
                    fadeMs,
                    gainDb,
                    peak,
                ) ?: false
            }
            .onFailure { Log.e(TAG, "beginQueueBlend failed", it) }
            .getOrDefault(false)
    override fun prepareTrueMix(plan: MixTransitionPlan): Boolean =
        runCatching { crossfadePlayer?.prepareTrueMix(plan) ?: false }
            .onFailure { Log.e(TAG, "prepareTrueMix failed", it) }
            .getOrDefault(false)
    override fun hasPreparedMix(plan: MixTransitionPlan?): Boolean =
        runCatching { crossfadePlayer?.hasPreparedMix(plan) ?: false }
            .onFailure { Log.e(TAG, "hasPreparedMix failed", it) }
            .getOrDefault(false)
    override fun beginTrueMix(plan: MixTransitionPlan): Boolean =
        runCatching { crossfadePlayer?.beginTrueMix(plan) ?: false }
            .onFailure { Log.e(TAG, "beginTrueMix failed", it) }
            .getOrDefault(false)
    override fun finishTransitionNow(): Boolean =
        runCatching { crossfadePlayer?.finishTransitionNow() ?: false }
            .onFailure { Log.e(TAG, "finishTransitionNow failed", it) }
            .getOrDefault(false)
    override fun isNextCuePrepared(): Boolean =
        crossfadePlayer?.isNextCuePrepared() ?: false
    override fun nextCueDiagnostics(): NextCueDiagnostics =
        runCatching { crossfadePlayer?.nextCueDiagnostics() ?: NextCueDiagnostics() }
            .onFailure { Log.w(TAG, "nextCueDiagnostics failed", it) }
            .getOrDefault(NextCueDiagnostics())
    override fun retryNextCue(): Boolean =
        runCatching { crossfadePlayer?.retryNextCue() ?: false }
            .onFailure { Log.e(TAG, "retryNextCue failed", it) }
            .getOrDefault(false)
    override fun setNextCueChangedListener(listener: (() -> Unit)?) {
        crossfadePlayer?.setNextCueChangedListener(listener)
    }
    override fun hardSkipToNext() {
        val composite = crossfadePlayer
        if (composite != null) {
            val failed =
                runCatching { composite.hardSkipToNext() }
                    .onFailure { Log.e(TAG, "hardSkipToNext failed", it) }
                    .isFailure
            if (!failed) return
            // Fallback must not call seekToNextMediaItem(), which would re-enter the
            // composite nextCommandHandler quick-mix policy.
            runCatching { composite.seekToNextMediaItemBypassingNextCommand() }
                .onFailure { Log.e(TAG, "hardSkipToNext fallback failed", it) }
            return
        }
        seekToNextMediaItem()
    }
    override fun cancelCrossfade() {
        crossfadePlayer?.cancelCrossfade()
    }
    private fun applyVolume() {
        if (released) return
        // The composite owns the crossfade envelope; single-engine volume is user volume only.
        // Normalization gain/limiting lives in the per-engine GainAudioProcessor, never here.
        runCatching { native.volume = baseVolume.coerceIn(0f, 1f) }
    }
    override fun prepare() = native.prepare()
    override fun play() = native.play()
    override fun pause() = native.pause()
    override fun stop() = native.stop()
    override fun seekTo(position: Long) = native.seekTo(position)
    override fun seekToDefaultPosition() = native.seekToDefaultPosition()
    override fun seekToPreviousMediaItem() = native.seekToPreviousMediaItem()
    override fun seekToNextMediaItem() {
        val composite = crossfadePlayer
        if (composite != null) composite.requestNext()
        else native.seekToNextMediaItem()
    }
    override fun setPlaybackSpeed(speed: Float) = native.setPlaybackSpeed(speed)
    override fun setEqualizerCurve(curve: EqualizerCurve) {
        crossfadePlayer?.setEqualizerCurve(curve) ?: effects?.setEqualizerCurve(curve)
    }
    override fun setNormalization(enabled: Boolean, preampDb: Float) {
        crossfadePlayer?.setNormalization(enabled, preampDb)
            ?: effects?.setNormalization(enabled, preampDb)
    }
    override fun setNormalizationLimiter(config: LimiterConfig?) {
        crossfadePlayer?.setNormalizationLimiter(config)
            ?: effects?.setNormalizationLimiter(config)
    }
    override fun setNormalizationBypass(bypass: Boolean) {
        crossfadePlayer?.setNormalizationBypass(bypass)
            ?: effects?.setNormalizationBypass(bypass)
    }
    override fun setTrackReplayGain(gainDb: Float?, peak: Float?) {
        crossfadePlayer?.setTrackReplayGain(gainDb, peak)
            ?: effects?.setTrackReplayGain(gainDb, peak)
    }
    override fun setGainEnabled(enabled: Boolean) {
        val composite = crossfadePlayer
        if (composite != null) {
            composite.setGainEnabled(enabled)
        } else {
            effects?.setGainEnabled(enabled)
            applyVolume()
        }
    }
    override fun setTrackGain(gainDb: Float?) {
        val composite = crossfadePlayer
        if (composite != null) {
            composite.setTrackGain(gainDb)
        } else {
            effects?.setTrackGain(gainDb)
            applyVolume()
        }
    }
    override fun setTrackGainImmediate(gainDb: Float?) {
        val composite = crossfadePlayer
        if (composite != null) {
            composite.setTrackGainImmediate(gainDb)
        } else {
            effects?.setTrackGainImmediate(gainDb)
            applyVolume()
        }
    }
    override fun setNextTrackGain(gainDb: Float?) {
        crossfadePlayer?.setNextTrackGain(gainDb)
    }
    override fun setNextTrackReplayGain(gainDb: Float?, peak: Float?) {
        crossfadePlayer?.setNextTrackReplayGain(gainDb, peak)
    }
    override fun isCommandAvailable(command: Int) = native.isCommandAvailable(
        if (command == Player.COMMAND_SET_SPEED_AND_PITCH) NativePlayer.COMMAND_SET_SPEED_AND_PITCH else command,
    )
    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) {
        if (crossfadePlayer == null) effects?.setNormalizationBypass(false)
        native.setMediaItems(items.map { it.native() }, index, position)
    }
    override fun syncWindow(items: List<MediaItem>, index: Int, position: Long?): Boolean {
        val composite = crossfadePlayer
        if (composite != null) {
            val handled =
                runCatching { composite.syncWindow(items.map { it.native() }, index, position) }
                    .onFailure { Log.w(TAG, "syncWindow failed", it) }
                    .getOrDefault(false)
            if (handled) return true
        }
        if (items.isEmpty() || index !in items.indices) return false
        val targetPosition =
            position ?: if (currentMediaItem?.mediaId == items[index].mediaId) currentPosition else 0L
        setMediaItems(items, index, targetPosition)
        return true
    }
    override fun clearMediaItems() = native.clearMediaItems()
    override fun removeMediaItems(from: Int, to: Int) = native.removeMediaItems(from, to)
    override fun addMediaItem(index: Int, item: MediaItem) = native.addMediaItem(index, item.native())
    override fun addListener(listener: Player.Listener) {
        if (listener in listeners) return
        val forwarding = object : NativePlayer.Listener {
            override fun onPlaybackParametersChanged(parameters: androidx.media3.common.PlaybackParameters) =
                listener.onPlaybackParametersChanged(PlaybackParameters(parameters.speed))
            override fun onIsPlayingChanged(isPlaying: Boolean) = listener.onIsPlayingChanged(isPlaying)
            override fun onMediaItemTransition(item: NativeItem?, reason: Int) =
                listener.onMediaItemTransition(item?.shared(), reason)
            override fun onPositionDiscontinuity(old: NativePlayer.PositionInfo,
                new: NativePlayer.PositionInfo, reason: Int) =
                listener.onPositionDiscontinuity(old.shared(), new.shared(), reason)
            override fun onRepeatModeChanged(repeatMode: Int) {
                listener.onRepeatModeChanged(repeatMode)
            }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                listener.onShuffleModeEnabledChanged(shuffleModeEnabled)
            }
            override fun onEvents(player: NativePlayer, events: NativePlayer.Events) {
                val changed = buildList {
                    if (events.contains(NativePlayer.EVENT_POSITION_DISCONTINUITY))
                        add(Player.EVENT_POSITION_DISCONTINUITY)
                    if (events.contains(NativePlayer.EVENT_PLAY_WHEN_READY_CHANGED))
                        add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                    if (events.contains(NativePlayer.EVENT_PLAYBACK_STATE_CHANGED))
                        add(Player.EVENT_PLAYBACK_STATE_CHANGED)
                    if (events.contains(NativePlayer.EVENT_REPEAT_MODE_CHANGED))
                        add(Player.EVENT_REPEAT_MODE_CHANGED)
                    if (events.contains(NativePlayer.EVENT_SHUFFLE_MODE_ENABLED_CHANGED))
                        add(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
                }
                listener.onEvents(this@AndroidPlayer, Player.Events(*changed.toIntArray()))
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) =
                listener.onPlayerError(PlaybackException(error.errorCode, error.errorCodeName))
        }
        listeners[listener] = forwarding
        native.addListener(forwarding)
    }
    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let(native::removeListener)
    }
    override fun release() {
        if (released) return
        released = true
        effects?.release()
        listeners.values.forEach(native::removeListener)
        listeners.clear()
        native.release()
    }

    private fun MediaItem.native(): NativeItem {
        val metadata =
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
        when (val art = artworkOf(artwork, allowedArtworkRoots, contentAuthority)) {
            null -> {}
            else ->
                if (art.data != null) {
                    metadata.setArtworkData(art.data)
                } else if (art.uri != null) {
                    metadata.setArtworkUri(art.uri)
                }
        }
        return NativeItem.Builder()
            .setMediaId(mediaId)
            .setUri(Uri.parse("spotygram://track/${Uri.encode(mediaId)}"))
            .setMediaMetadata(metadata.build())
            .build()
    }

    private companion object {
        const val TAG = "MLibAndroidPlayer"
    }
}

private data class Artwork(val data: ByteArray? = null, val uri: Uri? = null)

private const val MAX_ARTWORK_BYTES = 512 * 1024
private const val MAX_ARTWORK_URI_CHARS = 4 * 1024
private const val MAX_ARTWORK_DATA_URI_CHARS = 700 * 1024

/**
 * Readers of synced covers accept only http(s), data:image, app-owned content URIs and
 * confined local files (AND-11). Local files must sit below an app-owned root; the only
 * accepted `content://` authority is MLib's own FileProvider, so a synced or crafted row
 * cannot make the platform controller read another app's documents. Everything else is
 * dropped instead of being handed to the platform controller as a file:// URI (AND-05).
 */
private fun artworkOf(
    art: String,
    allowedRoots: List<File>,
    contentAuthority: String?,
): Artwork? {
    if (art.isBlank()) return null
    return when {
        art.startsWith("data:image/") ->
            if (art.length > MAX_ARTWORK_DATA_URI_CHARS) null
            else
                AutoLibrary.decodeDataUri(art)
                    ?.takeIf { it.size <= MAX_ARTWORK_BYTES }
                    ?.let { Artwork(data = it) }
        art.startsWith("https://") || art.startsWith("http://") ->
            if (art.length > MAX_ARTWORK_URI_CHARS) null else Artwork(uri = Uri.parse(art))
        art.startsWith("content://") -> {
            if (art.length > MAX_ARTWORK_URI_CHARS) null
            else {
                val uri = Uri.parse(art)
                val authority = contentAuthority
                if (authority != null && uri.authority == authority) Artwork(uri = uri) else null
            }
        }
        else -> {
            val file = File(art.removePrefix("file://"))
            if (!file.isFile || file.length() !in 1..MAX_ARTWORK_BYTES.toLong()) return null
            if (!confined(file, allowedRoots)) return null
            runCatching { file.readBytes() }.getOrNull()?.let { Artwork(data = it) }
        }
    }
}

private fun confined(file: File, allowedRoots: List<File>): Boolean =
    allowedRoots.any { root ->
        runCatching {
                file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
            }
            .getOrDefault(false)
    }

private fun NativeItem.shared() = MediaItem(mediaId, mediaMetadata.title?.toString().orEmpty(),
    mediaMetadata.artist?.toString().orEmpty(), mediaMetadata.artworkUri?.toString().orEmpty())
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun NativePlayer.PositionInfo.shared() = Player.PositionInfo(mediaItemIndex, mediaItem?.shared(), positionMs)
