package app.spotygram

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.pow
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
    private var curve = EqualizerCurve.OFF
    private var loudness: LoudnessEnhancer? = null
    private var appliedLoudness: LoudnessSetting? = null
    private var normalizationEnabled = false
    private var preampDb = 0f
    private var trackGainDb: Float? = null
    private var trackPeak: Float? = null
    // Measured/ReplayGain path. Positive gain uses LoudnessEnhancer; negative gain is applied
    // by the engine volume so attenuation does not depend on OEM negative-boost support.
    private var measuredEnabled = false
    private var measuredGainDb: Float? = null
    private var appliedMeasuredMb: Int? = null
    private var appliedMeasuredEnabled = false
    @Volatile var volumeFactor: Float = 1f
        private set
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

    fun setEqualizerCurve(curve: EqualizerCurve) {
        if (released) return
        this.curve = curve
        val current = equalizer
        if (!curve.enabled || curve.bands.isEmpty()) {
            if (current != null) {
                runCatching { current.setEnabled(false) }
                releaseEqualizer()
            }
            return
        }
        if (current == null) {
            attachEqualizer()
        } else {
            applyCurve(current, curve)
        }
    }

    fun setNormalization(enabled: Boolean, preampDb: Float) {
        if (released) return
        // The measured path owns the enhancer/volume while it is active. The legacy toggle
        // only drives engines that never called setGainEnabled.
        if (measuredEnabled) {
            Log.d(TAG, "[$label] legacy normalization ignored (measured gain active)")
            return
        }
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
        if (measuredEnabled) {
            Log.d(TAG, "[$label] legacy track gain ignored (measured gain active)")
            return
        }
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

    /** Enables the measured/ReplayGain path; disabling restores unity engine volume. */
    fun setGainEnabled(enabled: Boolean) {
        if (released) return
        measuredEnabled = enabled
        if (!enabled) {
            volumeFactor = 1f
            disableMeasuredLoudness()
            Log.d(TAG, "[$label] measured gain off session=${sessionOf()}")
            return
        }
        Log.d(TAG, "[$label] measured gain on session=${sessionOf()}")
        applyMeasuredGain()
    }

    /**
     * Stores the final policy gain (preamp and ceiling already applied). Positive gain is
     * boosted with the enhancer; negative gain attenuates through the engine volume factor.
     */
    fun setTrackGain(gainDb: Float?) {
        if (released) return
        measuredGainDb = gainDb
        Log.d(
            TAG,
            "[$label] measured track gain=$gainDb enabled=$measuredEnabled " +
                "session=${sessionOf()}"
        )
        if (!measuredEnabled) {
            volumeFactor = 1f
            disableMeasuredLoudness()
            return
        }
        applyMeasuredGain()
    }

    private fun attachEqualizer() {
        releaseEqualizer()
        if (!curve.enabled || curve.bands.isEmpty()) return
        val session = runCatching { exo.audioSessionId }.getOrNull() ?: return
        if (session <= 0) return
        val created =
            runCatching { Equalizer(0, session) }
                .onFailure { Log.w(TAG, "[$label] equalizer attach failed session=$session", it) }
                .getOrNull() ?: return
        equalizer = created
        applyCurve(created, curve)
        if (equalizer === created) Log.d(TAG, "[$label] equalizer attached session=$session")
    }

    private fun applyCurve(eq: Equalizer, curve: EqualizerCurve) {
        val range = runCatching { eq.bandLevelRange }.getOrNull()
        val count = runCatching { eq.numberOfBands.toInt() }.getOrDefault(0)
        if (range == null || count <= 0) {
            disableEqualizer(eq)
            return
        }
        val min = range[0].toInt()
        val max = range[1].toInt()
        val centers =
            (0 until count).map { band ->
                runCatching { eq.getCenterFreq(band.toShort()) / 1000 }.getOrDefault(0)
            }
        val levels =
            equalizerLevels(centers, curve, min, max)
                ?: run {
                    disableEqualizer(eq)
                    return
                }
        for (band in levels.indices) {
            runCatching { eq.setBandLevel(band.toShort(), levels[band].toShort()) }
        }
        runCatching { eq.setEnabled(true) }
    }

    private fun disableEqualizer(eq: Equalizer) {
        runCatching { eq.setEnabled(false) }
        if (equalizer === eq) releaseEqualizer()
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
        if (!loudnessNeeded()) return
        ensureLoudness() ?: return
        applyLoudness()
    }

    /** Legacy normalization always wanted an enhancer; measured mode only for positive gain. */
    private fun loudnessNeeded(): Boolean =
        if (measuredEnabled) {
            val gain = measuredGainDb
            gain != null && gain.isFinite() && gain > GAIN_EPS_DB
        } else {
            normalizationEnabled
        }

    /** Creates the enhancer without applying a target; callers choose legacy or measured. */
    private fun ensureLoudness(): LoudnessEnhancer? {
        loudness?.let { return it }
        val session = runCatching { exo.audioSessionId }.getOrNull() ?: return null
        if (session <= 0) return null
        val created =
            runCatching { LoudnessEnhancer(session) }
                .onFailure { Log.w(TAG, "[$label] loudness attach failed session=$session", it) }
                .getOrNull() ?: return null
        loudness = created
        appliedLoudness = null
        appliedMeasuredMb = null
        appliedMeasuredEnabled = false
        Log.d(TAG, "[$label] loudness attached session=$session")
        return created
    }

    private fun applyLoudness() {
        if (measuredEnabled) applyMeasuredGain() else updateLoudness()
    }

    /**
     * Applies a final measured target. Positive gain is boosted by the enhancer; negative gain
     * is attenuation through [volumeFactor], so it does not rely on OEM negative-mB support.
     */
    private fun applyMeasuredGain() {
        if (released) return
        val gain = measuredGainDb
        when {
            !measuredEnabled || gain == null || !gain.isFinite() -> {
                volumeFactor = 1f
                disableMeasuredLoudness()
            }
            gain > GAIN_EPS_DB -> {
                volumeFactor = 1f
                val effect = ensureLoudness() ?: return
                val millibels = (gain * 100f).roundToInt()
                if (appliedMeasuredMb == millibels && appliedMeasuredEnabled) return
                val session = sessionOf()
                runCatching {
                        effect.setTargetGain(millibels)
                        effect.setEnabled(true)
                    }
                    .onSuccess {
                        appliedMeasuredMb = millibels
                        appliedMeasuredEnabled = true
                        Log.d(
                            TAG,
                            "[$label] measured gain target=${millibels}mB " +
                                "volumeFactor=$volumeFactor applied session=$session"
                        )
                    }
                    .onFailure {
                        Log.w(
                            TAG,
                            "[$label] measured gain target=${millibels}mB failed " +
                                "session=$session applied=${appliedMeasuredMb}",
                            it,
                        )
                    }
            }
            gain <= -GAIN_EPS_DB -> {
                volumeFactor = 10.0.pow(gain.toDouble() / 20.0).toFloat()
                disableMeasuredLoudness()
                Log.d(
                    TAG,
                    "[$label] measured attenuation gain=$gain " +
                        "volumeFactor=$volumeFactor session=${sessionOf()}"
                )
            }
            else -> {
                volumeFactor = 1f
                disableMeasuredLoudness()
                Log.d(TAG, "[$label] measured gain neutral gain=$gain")
            }
        }
    }

    private fun disableMeasuredLoudness() {
        runCatching { loudness?.setEnabled(false) }
        appliedMeasuredMb = null
        appliedMeasuredEnabled = false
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
        appliedMeasuredMb = null
        appliedMeasuredEnabled = false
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
        private const val GAIN_EPS_DB = 0.01f
    }
}
