package app.spotygram

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Player as NativePlayer
import kotlin.math.abs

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
    private var limiterConfig: LimiterConfig? = null
    private var limiter: DynamicsProcessing? = null
    private var normalizationEnabled = false
    private var preampDb = 0f
    private var trackGainDb: Float? = null
    private var trackPeak: Float? = null
    // Measured/ReplayGain path. Positive gain uses LoudnessEnhancer; negative gain is applied
    // by the engine volume so attenuation does not depend on OEM negative-boost support.
    private var measuredEnabled = false
    private var measuredGainDb: Float? = null
    // Measured gain is ramped instead of stepped. targetGainDb is the destination (null means
    // neutral/clear) and appliedGainDb is the value currently reflected in the effects.
    private var targetGainDb: Float? = null
    @Volatile private var appliedGainDb: Float = 0f
    private var rampGeneration = 0
    private var rampActive = false
    private var rampStartDb = 0f
    private var rampTargetDb = 0f
    private var rampStartedAtMs = 0L
    private var rampTick: Runnable? = null
    private var lastLoudnessMb: Int? = null
    private var lastLoudnessEnabled: Boolean? = null
    private var lastVolumeFactor: Float = 1f
    private val handler = Handler(exo.applicationLooper)
    @Volatile var volumeFactor: Float = 1f
        private set
    var onVolumeFactorChanged: (() -> Unit)? = null
    @Volatile private var released = false
    private val sessionListener =
        object : NativePlayer.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (released) return
                attachEqualizer()
                attachLoudness()
                attachLimiter()
            }
        }

    init {
        exo.addListener(sessionListener)
        attachEqualizer()
        attachLoudness()
        attachLimiter()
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

    /**
     * Stores the safety limiter configuration. A null config releases it; a new non-null config
     * (re)attaches it when the API and audio session allow. The static policy ceiling remains
     * the only guard when the platform rejects the effect.
     *
     * The limiter coexists with [LoudnessEnhancer] and [Equalizer] on the same session. Effect
     * order and true-peak accuracy are device-defined; this is a safety stage, not a
     * sample-accurate true-peak meter.
     */
    fun setNormalizationLimiter(config: LimiterConfig?) {
        if (released) return
        if (config == limiterConfig) {
            if (config != null && limiter == null) attachLimiter()
            return
        }
        limiterConfig = config
        if (config == null) releaseLimiter() else attachLimiter()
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
        runOnAudioLooper { setGainEnabledOnLooper(enabled) }
    }

    private fun setGainEnabledOnLooper(enabled: Boolean) {
        if (released) return
        if (measuredEnabled == enabled) {
            Log.d(
                TAG,
                "[$label] measured gain ${if (enabled) "on" else "off"} unchanged " +
                    "session=${sessionOf()}",
            )
            return
        }
        measuredEnabled = enabled
        if (!enabled) {
            cancelGainRamp()
            rampStartDb = 0f
            rampTargetDb = 0f
            rampStartedAtMs = 0L
            measuredGainDb = null
            targetGainDb = null
            appliedGainDb = 0f
            volumeFactor = 1f
            lastVolumeFactor = 1f
            lastLoudnessMb = null
            lastLoudnessEnabled = false
            disableMeasuredLoudness()
            onVolumeFactorChanged?.invoke()
            Log.d(TAG, "[$label] measured gain off session=${sessionOf()}")
            return
        }
        Log.d(TAG, "[$label] measured gain on session=${sessionOf()}")
        applyMeasuredGain()
    }

    /**
     * Stores the final policy gain (preamp and ceiling already applied) and ramps to it.
     * Positive gain is boosted with the enhancer; negative gain attenuates through the engine
     * volume factor. A null target means neutral/clear.
     */
    fun setTrackGain(gainDb: Float?) {
        if (released) return
        val sanitized = if (gainDb != null && gainDb.isFinite()) gainDb else 0f
        runOnAudioLooper { setTrackGainOnLooper(sanitized) }
    }

    private fun setTrackGainOnLooper(gainDb: Float) {
        if (released) return
        measuredGainDb = gainDb
        targetGainDb = gainDb
        Log.d(
            TAG,
            "[$label] measured track gain=$gainDb enabled=$measuredEnabled " +
                "session=${sessionOf()}"
        )
        // Keep the target so enabling later can apply it, but the disabled policy stays neutral.
        if (!measuredEnabled) return
        startGainRamp(gainDb)
    }

    /** Applies [gainDb] immediately for the first automatic transition of an engine. */
    fun setTrackGainImmediate(gainDb: Float?) {
        if (released) return
        val sanitized = if (gainDb != null && gainDb.isFinite()) gainDb else 0f
        runOnAudioLooper { setTrackGainImmediateOnLooper(sanitized) }
    }

    private fun setTrackGainImmediateOnLooper(gainDb: Float) {
        if (released) return
        measuredGainDb = gainDb
        targetGainDb = gainDb
        Log.d(
            TAG,
            "[$label] measured track gain immediate=$gainDb enabled=$measuredEnabled " +
                "session=${sessionOf()}",
        )
        if (!measuredEnabled) return
        cancelGainRamp()
        rampStartDb = gainDb
        rampTargetDb = gainDb
        rampStartedAtMs = SystemClock.uptimeMillis()
        if (gainDb > GAIN_EPS_DB) ensureLoudness()
        applyGainValue(gainDb, force = true)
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
        // Cancel smoothing before the effect/session goes away, then resume afterwards so a
        // curve or session change can never freeze the gain mid-ramp.
        cancelGainRamp()
        runCatching { current.setEnabled(false) }
        runCatching { current.release() }
        Log.d(TAG, "[$label] equalizer released session=${sessionOf()}")
        resumeGainRampIfNeeded()
    }

    private fun attachLoudness() {
        releaseLoudness()
        if (!loudnessNeeded()) return
        ensureLoudness() ?: return
        if (measuredEnabled) {
            val now = SystemClock.uptimeMillis()
            val current = currentMeasuredGainDb(now)
            applyGainValue(current, force = true)
            val target = targetGainDb ?: measuredGainDb ?: 0f
            if (rampActive) {
                if (rampTick == null) {
                    scheduleRampTick(rampGeneration, GAIN_RAMP_STEP_MS.toLong())
                }
            } else if (!current.isCloseTo(target)) {
                startGainRamp(target)
            }
        } else {
            applyLoudness()
        }
    }

    /** Legacy normalization always wanted an enhancer; measured mode only while gain is positive. */
    private fun loudnessNeeded(): Boolean =
        if (measuredEnabled) {
            // A ramp can still be boosting while the destination is already negative, so keep
            // the enhancer until both the target and the applied value are neutral.
            maxOf(appliedGainDb, targetGainDb ?: 0f) > GAIN_EPS_DB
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
        lastLoudnessMb = null
        lastLoudnessEnabled = null
        Log.d(TAG, "[$label] loudness attached session=$session")
        return created
    }

    private fun applyLoudness() {
        if (measuredEnabled) applyMeasuredGain() else updateLoudness()
    }

    /**
     * Starts (or resumes) the ramp towards the stored target. Called when the measured path is
     * enabled, when the audio session reattaches and when the target changes.
     */
    private fun applyMeasuredGain() {
        if (released) return
        if (!measuredEnabled) {
            cancelGainRamp()
            appliedGainDb = 0f
            volumeFactor = 1f
            lastVolumeFactor = 1f
            disableMeasuredLoudness()
            onVolumeFactorChanged?.invoke()
            return
        }
        startGainRamp(targetGainDb ?: measuredGainDb ?: 0f)
    }

    /** Starts (or continues) a smooth dB ramp from the current value to [targetDb]. */
    private fun startGainRamp(targetDb: Float) {
        if (released) return
        val target = if (targetDb.isFinite()) targetDb else 0f
        val now = SystemClock.uptimeMillis()
        val plan =
            planGainRamp(
                appliedDb = appliedGainDb,
                active = rampActive,
                activeStartDb = rampStartDb,
                activeTargetDb = rampTargetDb,
                activeStartedAtMs = rampStartedAtMs,
                targetDb = target,
                nowMs = now,
                durationMs = GAIN_RAMP_MS.toLong(),
                epsilonDb = GAIN_EPS_DB,
            )
        targetGainDb = target
        when (plan.action) {
            GainRampAction.NO_OP -> {
                cancelGainRamp()
                rampStartDb = target
                rampTargetDb = target
                rampStartedAtMs = now
                Log.d(
                    TAG,
                    "[$label] gain ramp no-op target=$target applied=$appliedGainDb " +
                        "session=${sessionOf()}",
                )
                return
            }
            GainRampAction.CONTINUE -> {
                rampStartDb = plan.startDb
                rampTargetDb = target
                rampStartedAtMs = plan.startedAtMs
                Log.d(
                    TAG,
                    "[$label] gain ramp continue target=$target start=${plan.startDb} " +
                        "startedAt=${plan.startedAtMs} session=${sessionOf()}",
                )
                return
            }
            GainRampAction.SETTLE -> {
                cancelGainRamp()
                rampStartDb = target
                rampTargetDb = target
                rampStartedAtMs = now
                if (target > GAIN_EPS_DB) ensureLoudness()
                applyGainValue(target, force = true)
                Log.d(
                    TAG,
                    "[$label] gain ramp settled target=$target from=${plan.currentDb} " +
                        "session=${sessionOf()}",
                )
                return
            }
            GainRampAction.START -> Unit
        }
        cancelGainRamp()
        val generation = ++rampGeneration
        rampActive = true
        rampStartDb = plan.startDb
        rampTargetDb = target
        rampStartedAtMs = now
        // Positive gain needs the enhancer; create it before the ramp so every step can boost.
        if (target > GAIN_EPS_DB) ensureLoudness()
        // Reflect the starting value immediately, especially after a fresh enhancer attach.
        applyGainValue(rampStartDb)
        Log.d(
            TAG,
            "[$label] gain ramp start from=${plan.startDb} target=$target " +
                "durationMs=$GAIN_RAMP_MS session=${sessionOf()}",
        )
        if (abs(rampStartDb - target) <= GAIN_EPS_DB) {
            rampActive = false
            rampStartedAtMs = now
            applyGainValue(target, force = true)
            return
        }
        scheduleRampTick(generation, GAIN_RAMP_STEP_MS.toLong())
    }

    private fun scheduleRampTick(generation: Int, delayMs: Long) {
        val tick =
            object : Runnable {
                override fun run() {
                    if (released || generation != rampGeneration) return
                    rampTick = null
                    val elapsed = (SystemClock.uptimeMillis() - rampStartedAtMs).coerceAtLeast(0L)
                    val value = rampGainDb(rampStartDb, rampTargetDb, elapsed)
                    applyGainValue(value)
                    val total = GAIN_RAMP_MS.toLong()
                    if (elapsed < total) {
                        scheduleRampTick(
                            generation,
                            (total - elapsed).coerceAtMost(GAIN_RAMP_STEP_MS.toLong()),
                        )
                    } else {
                        rampActive = false
                        targetGainDb = rampTargetDb
                        Log.d(
                            TAG,
                            "[$label] gain ramp complete target=$rampTargetDb session=${sessionOf()}",
                        )
                    }
                }
            }
        rampTick = tick
        handler.postDelayed(tick, delayMs)
    }

    private fun cancelGainRamp() {
        rampGeneration++
        rampTick?.let { handler.removeCallbacks(it) }
        rampTick = null
        rampActive = false
    }

    private fun resumeGainRampIfNeeded() {
        if (released || !measuredEnabled) return
        val target = targetGainDb ?: return
        startGainRamp(target)
    }

    private fun currentMeasuredGainDb(nowMs: Long): Float =
        if (rampActive) {
            rampGainDb(
                rampStartDb,
                rampTargetDb,
                (nowMs - rampStartedAtMs).coerceAtLeast(0L),
                GAIN_RAMP_MS.toLong(),
            )
        } else {
            appliedGainDb
        }

    private fun runOnAudioLooper(block: () -> Unit) {
        if (Looper.myLooper() == handler.looper) {
            block()
        } else {
            handler.post { if (!released) block() }
        }
    }

    /**
     * Publishes one ramp step: attenuation through [volumeFactor], boost through the enhancer.
     * The callback lets the crossfade composite re-compose each engine's volume.
     */
    private fun applyGainValue(db: Float, force: Boolean = false) {
        if (released) return
        val safe = if (db.isFinite()) db else 0f
        val changed = !appliedGainDb.isCloseTo(safe)
        if (!force && !changed) return
        appliedGainDb = safe
        val factor = dbToVolumeFactor(safe.coerceAtMost(0f))
        if (force || !lastVolumeFactor.isCloseTo(factor)) {
            volumeFactor = factor
            lastVolumeFactor = factor
            onVolumeFactorChanged?.invoke()
        }
        val positive = safe.coerceAtLeast(0f)
        val millibels = (positive * 100f).toInt()
        val effect = loudness
        if (effect != null) {
            val enable = millibels > 0
            if (
                force ||
                    lastLoudnessMb != millibels ||
                    lastLoudnessEnabled != enable
            ) {
                if (enable) {
                    runCatching {
                            effect.setTargetGain(millibels)
                            effect.setEnabled(true)
                        }
                        .onFailure {
                            Log.w(
                                TAG,
                                "[$label] measured gain target=${millibels}mB failed " +
                                    "session=${sessionOf()}",
                                it,
                            )
                        }
                } else {
                    runCatching { effect.setEnabled(false) }
                }
                lastLoudnessMb = millibels
                lastLoudnessEnabled = enable
            }
        }
    }

    private fun Float.isCloseTo(other: Float): Boolean {
        val a = if (isFinite()) this else 0f
        val b = if (other.isFinite()) other else 0f
        return abs(a - b) <= GAIN_EPS_DB
    }

    private fun disableMeasuredLoudness() {
        runCatching { loudness?.setEnabled(false) }
        lastLoudnessMb = null
        lastLoudnessEnabled = false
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

    private fun attachLimiter() {
        releaseLimiter()
        val config = limiterConfig ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val session = runCatching { exo.audioSessionId }.getOrNull() ?: return
        if (session <= 0) return
        val channels =
            runCatching { exo.audioFormat?.channelCount }
                .getOrNull()
                ?.takeIf { it in 1..8 } ?: 2
        val created =
            try {
                val stage =
                    DynamicsProcessing.Limiter(
                        true,
                        true,
                        0,
                        // LimiterConfig keeps seconds; the platform expects milliseconds.
                        config.attackSeconds * 1000f,
                        config.releaseSeconds * 1000f,
                        config.ratio,
                        config.thresholdDbtp,
                        0f,
                    )
                val cfg =
                    DynamicsProcessing.Config.Builder(
                            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                            channels,
                            false,
                            0,
                            false,
                            0,
                            false,
                            0,
                            true,
                        )
                        .setLimiterAllChannelsTo(stage)
                        .build()
                DynamicsProcessing(0, session, cfg).also { it.setEnabled(true) }
            } catch (e: Exception) {
                Log.w(TAG, "[$label] limiter attach failed session=$session", e)
                null
            }
        limiter = created
        if (created != null) {
            Log.d(
                TAG,
                "[$label] limiter attached session=$session channels=$channels " +
                    "limit=${config.limitDbtp} threshold=${config.thresholdDbtp} " +
                    "attackMs=${config.attackSeconds * 1000f} " +
                    "releaseMs=${config.releaseSeconds * 1000f} ratio=${config.ratio}"
            )
        }
    }

    private fun releaseLimiter() {
        val current = limiter ?: return
        limiter = null
        runCatching { current.setEnabled(false) }
        runCatching { current.release() }
        Log.d(TAG, "[$label] limiter released session=${sessionOf()}")
    }

    private fun releaseLoudness() {
        appliedLoudness = null
        lastLoudnessMb = null
        lastLoudnessEnabled = null
        val current = loudness ?: return
        loudness = null
        runCatching { current.setEnabled(false) }
        runCatching { current.release() }
        Log.d(TAG, "[$label] loudness released session=${sessionOf()}")
    }

    fun release() {
        if (released) return
        released = true
        cancelGainRamp()
        rampStartDb = 0f
        rampTargetDb = 0f
        rampStartedAtMs = 0L
        handler.removeCallbacksAndMessages(null)
        exo.removeListener(sessionListener)
        releaseEqualizer()
        releaseLoudness()
        releaseLimiter()
        Log.d(TAG, "[$label] effects released session=${sessionOf()}")
    }

    private fun sessionOf(): Int = runCatching { exo.audioSessionId }.getOrDefault(0)

    private companion object {
        private const val TAG = "MLibCrossfade"
        private const val GAIN_EPS_DB = 0.01f
    }
}
