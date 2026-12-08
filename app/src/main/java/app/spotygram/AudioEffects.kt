package app.spotygram

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.media3.common.Player as NativePlayer

/**
 * Session-backed equalizer and loudness enhancer for one ExoPlayer engine.
 *
 * The true-crossfade composite owns two engines and therefore two instances. A single-engine
 * service owns exactly one, preserving the 0.1.46 behaviour. [label] identifies the engine in
 * the `MLibCrossfade` diagnostic log (A/B for the composite, `single` otherwise).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioEffects(private val exo: ExoPlayer, private val label: String = "single") {
    private var equalizer: Equalizer? = null
    private var presetKey = EqualizerPreset.OFF.key
    private var loudness: LoudnessEnhancer? = null
    private var appliedLoudness: LoudnessSetting? = null
    private var normalizationEnabled = false
    private var preampDb = 0f
    private var trackGainDb: Float? = null
    private var trackPeak: Float? = null
    private var released = false
    private val sessionListener =
        object : NativePlayer.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (released) return
                attachEqualizer()
                attachLoudness()
            }
        }

    init {
        exo.addListener(sessionListener)
        attachEqualizer()
        attachLoudness()
        Log.d(TAG, "[$label] effects init session=${sessionOf()}")
    }

    fun setEqualizer(preset: String) {
        if (released) return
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
            attachEqualizer()
        } else {
            applyPreset(current, key)
        }
    }

    fun setNormalization(enabled: Boolean, preampDb: Float) {
        if (released) return
        normalizationEnabled = enabled
        this.preampDb = preampDb
        if (!enabled) {
            runCatching { loudness?.setEnabled(false) }
            appliedLoudness = LoudnessSetting(gainMb = null, enabled = false)
            Log.d(TAG, "[$label] normalization off session=${sessionOf()}")
            return
        }
        Log.d(TAG, "[$label] normalization on preamp=$preampDb session=${sessionOf()}")
        if (loudness == null) attachLoudness() else updateLoudness()
    }

    fun setTrackReplayGain(gainDb: Float?, peak: Float?) {
        if (released) return
        trackGainDb = gainDb
        trackPeak = peak
        Log.d(
            TAG,
            "[$label] track gain=$gainDb peak=$peak enabled=$normalizationEnabled " +
                "session=${sessionOf()}"
        )
        if (normalizationEnabled && gainDb != null && loudness == null) {
            attachLoudness()
        } else {
            updateLoudness()
        }
    }

    private fun attachEqualizer() {
        releaseEqualizer()
        if (equalizerPreset(presetKey) == EqualizerPreset.OFF) return
        val session = runCatching { exo.audioSessionId }.getOrNull() ?: return
        if (session <= 0) return
        val created =
            runCatching { Equalizer(0, session) }
                .onFailure { Log.w(TAG, "[$label] equalizer attach failed session=$session", it) }
                .getOrNull() ?: return
        equalizer = created
        applyPreset(created, presetKey)
        Log.d(TAG, "[$label] equalizer attached session=$session preset=$presetKey")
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
        Log.d(TAG, "[$label] equalizer released session=${sessionOf()}")
    }

    private fun attachLoudness() {
        releaseLoudness()
        if (!normalizationEnabled) return
        val session = runCatching { exo.audioSessionId }.getOrNull() ?: return
        if (session <= 0) return
        val created =
            runCatching { LoudnessEnhancer(session) }
                .onFailure { Log.w(TAG, "[$label] loudness attach failed session=$session", it) }
                .getOrNull() ?: return
        loudness = created
        Log.d(TAG, "[$label] loudness attached session=$session")
        updateLoudness()
    }

    private fun updateLoudness() {
        val effect = loudness ?: run {
            appliedLoudness = null
            return
        }
        val target = loudnessSetting(trackGainDb, trackPeak, normalizationEnabled, preampDb)
        if (!loudnessNeedsUpdate(appliedLoudness, target)) return
        val millibels = target.gainMb
        val session = sessionOf()
        // Changing a non-null target must not disable the effect first: setting the target
        // while enabled avoids an audible gap during a crossfade. Only a null target disables.
        runCatching {
                if (millibels != null) {
                    effect.setTargetGain(millibels)
                    effect.setEnabled(true)
                } else {
                    effect.setEnabled(false)
                }
            }
            .onSuccess {
                appliedLoudness = target
                Log.d(
                    TAG,
                    "[$label] loudness target=${millibels}mB enabled=${target.enabled} " +
                        "applied session=$session"
                )
            }
            .onFailure {
                Log.w(
                    TAG,
                    "[$label] loudness target=${millibels}mB failed session=$session " +
                        "applied=${appliedLoudness?.gainMb}",
                    it,
                )
            }
    }

    private fun releaseLoudness() {
        appliedLoudness = null
        val current = loudness ?: return
        loudness = null
        runCatching { current.setEnabled(false) }
        runCatching { current.release() }
        Log.d(TAG, "[$label] loudness released session=${sessionOf()}")
    }

    fun release() {
        if (released) return
        released = true
        exo.removeListener(sessionListener)
        releaseEqualizer()
        releaseLoudness()
        Log.d(TAG, "[$label] effects released session=${sessionOf()}")
    }

    private fun sessionOf(): Int = runCatching { exo.audioSessionId }.getOrDefault(0)

    private companion object {
        private const val TAG = "MLibCrossfade"
    }
}
