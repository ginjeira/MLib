package app.spotygram

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.media3.common.Player as NativePlayer
import androidx.media3.common.MediaItem as NativeItem

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AndroidPlayer(
    val native: NativePlayer,
    private val allowedArtworkRoots: List<File> = emptyList(),
    private val contentAuthority: String? = null,
) : Player {
    private val listeners = mutableMapOf<Player.Listener, NativePlayer.Listener>()
    private val exoPlayer = native as? ExoPlayer
    @Volatile private var released = false
    private var baseVolume = runCatching { native.volume }.getOrDefault(1f).coerceIn(0f, 1f)
    private var fadeFactor = 1f
    private var crossfadeSeconds = 0
    private var equalizer: Equalizer? = null
    private var presetKey = EqualizerPreset.OFF.key
    private var loudness: LoudnessEnhancer? = null
    private var normalizationEnabled = false
    private var preampDb = 0f
    private var trackGainDb: Float? = null
    private var trackPeak: Float? = null
    private val audioSessionListener =
        object : NativePlayer.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                exoPlayer?.let {
                    attachEqualizer(it)
                    attachLoudness(it)
                }
            }
        }

    init {
        exoPlayer?.addListener(audioSessionListener)
        exoPlayer?.let {
            attachEqualizer(it)
            attachLoudness(it)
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
    override val shuffleModeEnabled get() = native.shuffleModeEnabled
    override var repeatMode: Int
        get() = native.repeatMode
        set(value) { native.repeatMode = value }
    override var volume: Float
        get() = baseVolume
        set(value) {
            val updated = value.coerceIn(0f, 1f)
            if (released || baseVolume == updated) return
            baseVolume = updated
            applyVolume()
        }
    override fun setFade(factor: Float) {
        if (released || !factor.isFinite()) return
        val updated = factor.coerceIn(0f, 1f)
        if (fadeFactor >= 1f && updated < 1f) {
            // A fade is starting. Adopt the live engine volume because the UI may have set it
            // through a MediaController wrapper that never reached this instance's setter.
            baseVolume =
                runCatching { native.volume }.getOrDefault(baseVolume).coerceIn(0f, 1f)
        }
        fadeFactor = updated
        applyVolume()
    }
    override fun setCrossfade(seconds: Int) {
        crossfadeSeconds = seconds.coerceAtLeast(0)
    }
    private fun applyVolume() {
        if (released) return
        runCatching { native.volume = (baseVolume * fadeFactor).coerceIn(0f, 1f) }
    }
    override fun prepare() = native.prepare()
    override fun play() = native.play()
    override fun pause() = native.pause()
    override fun stop() = native.stop()
    override fun seekTo(position: Long) = native.seekTo(position)
    override fun seekToDefaultPosition() = native.seekToDefaultPosition()
    override fun seekToPreviousMediaItem() = native.seekToPreviousMediaItem()
    override fun seekToNextMediaItem() = native.seekToNextMediaItem()
    override fun setPlaybackSpeed(speed: Float) = native.setPlaybackSpeed(speed)
    override fun setEqualizer(preset: String) {
        val key = equalizerPreset(preset).key
        presetKey = key
        val current = equalizer
        if (key == EqualizerPreset.OFF.key) {
            if (current != null) {
                runCatching { current.setEnabled(false) }
                releaseEqualizer()
            }
            return
        }
        if (current == null) {
            exoPlayer?.let { attachEqualizer(it) }
        } else {
            applyPreset(current, key)
        }
    }
    private fun attachEqualizer(exo: ExoPlayer) {
        releaseEqualizer()
        if (equalizerPreset(presetKey) == EqualizerPreset.OFF) return
        val session = runCatching { exo.audioSessionId }.getOrNull() ?: return
        if (session <= 0) return
        val created = runCatching { Equalizer(0, session) }.getOrNull() ?: return
        equalizer = created
        applyPreset(created, presetKey)
    }
    private fun applyPreset(eq: Equalizer, key: String) {
        val preset = equalizerPreset(key)
        if (preset == EqualizerPreset.OFF) {
            runCatching { eq.setEnabled(false) }
            return
        }
        val bands = preset.bands()
        if (bands.isEmpty()) return
        val range = runCatching { eq.bandLevelRange }.getOrNull() ?: return
        val min = range[0].toInt()
        val max = range[1].toInt()
        val count = runCatching { eq.numberOfBands.toInt() }.getOrNull() ?: return
        for (band in 0 until count) {
            val centerHz =
                runCatching { eq.getCenterFreq(band.toShort()) / 1000 }.getOrNull() ?: continue
            val nearest = bands.minByOrNull { abs(it.hz - centerHz) } ?: bands.first()
            val level = (nearest.gainDb * 100f).roundToInt().coerceIn(min, max)
            runCatching { eq.setBandLevel(band.toShort(), level.toShort()) }
        }
        runCatching { eq.setEnabled(true) }
    }
    private fun releaseEqualizer() {
        val current = equalizer ?: return
        equalizer = null
        runCatching { current.setEnabled(false) }
        runCatching { current.release() }
    }
    override fun setNormalization(enabled: Boolean, preampDb: Float) {
        normalizationEnabled = enabled
        this.preampDb = preampDb
        if (!enabled) {
            runCatching { loudness?.setEnabled(false) }
            return
        }
        if (loudness == null) exoPlayer?.let { attachLoudness(it) } else updateLoudness()
    }
    override fun setTrackReplayGain(gainDb: Float?, peak: Float?) {
        trackGainDb = gainDb
        trackPeak = peak
        if (normalizationEnabled && gainDb != null && loudness == null) {
            exoPlayer?.let { attachLoudness(it) }
        } else {
            updateLoudness()
        }
    }
    private fun attachLoudness(exo: ExoPlayer) {
        releaseLoudness()
        if (!normalizationEnabled) return
        val session = runCatching { exo.audioSessionId }.getOrNull() ?: return
        if (session <= 0) return
        val created = runCatching { LoudnessEnhancer(session) }.getOrNull() ?: return
        loudness = created
        updateLoudness()
    }
    private fun updateLoudness() {
        val effect = loudness ?: return
        runCatching {
            val gain = trackGainDb
            val millibels =
                if (gain != null) {
                    ReplayGain.normalizedGainMb(
                        ReplayGainInfo(gain, trackPeak),
                        normalizationEnabled,
                        preampDb,
                    )
                } else {
                    null
                }
            if (millibels != null) {
                effect.setEnabled(false)
                effect.setTargetGain(millibels)
                effect.setEnabled(true)
            } else {
                effect.setEnabled(false)
            }
        }
    }
    private fun releaseLoudness() {
        val current = loudness ?: return
        loudness = null
        runCatching { current.setEnabled(false) }
        runCatching { current.release() }
    }
    override fun isCommandAvailable(command: Int) = native.isCommandAvailable(
        if (command == Player.COMMAND_SET_SPEED_AND_PITCH) NativePlayer.COMMAND_SET_SPEED_AND_PITCH else command,
    )
    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) =
        native.setMediaItems(items.map { it.native() }, index, position)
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
            override fun onEvents(player: NativePlayer, events: NativePlayer.Events) {
                val changed = buildList {
                    if (events.contains(NativePlayer.EVENT_POSITION_DISCONTINUITY))
                        add(Player.EVENT_POSITION_DISCONTINUITY)
                    if (events.contains(NativePlayer.EVENT_PLAY_WHEN_READY_CHANGED))
                        add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                    if (events.contains(NativePlayer.EVENT_PLAYBACK_STATE_CHANGED))
                        add(Player.EVENT_PLAYBACK_STATE_CHANGED)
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
        exoPlayer?.removeListener(audioSessionListener)
        releaseEqualizer()
        releaseLoudness()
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
