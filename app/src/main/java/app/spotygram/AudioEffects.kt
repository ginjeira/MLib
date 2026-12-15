package app.spotygram

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs

/**
 * Unified DSP configuration for one ExoPlayer engine.
 *
 * The true-crossfade composite owns two engines and therefore two instances, each with its own
 * [GainAudioProcessor] wired into that engine's audio sink. A single-engine service owns exactly
 * one, preserving the 0.1.46 behaviour. [label] identifies the engine in the `MLibCrossfade`
 * diagnostic log (A/B for the composite, `single` otherwise).
 *
 * Normalization gain (positive and negative), the true-peak safety limiter and the equalizer
 * are all applied by [GainAudioProcessor]/[NormalizationDsp] in one chain before AudioTrack:
 * equalizer curve -> linear gain -> lookahead true-peak limiter. No platform `Equalizer`,
 * `LoudnessEnhancer` or `DynamicsProcessing` effect is attached to the audio session, so EQ
 * boosts cannot bypass the limiter ceiling and disabling normalization gets a true zero-latency
 * bypass. Engine volume remains purely userVolume * crossfadeGain. The gain ramp timing,
 * immediate mode, idempotence and legacy ReplayGain target computation are preserved.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioEffects(
    private val exo: ExoPlayer,
    private val label: String = "single",
    private val gainProcessor: GainAudioProcessor = GainAudioProcessor(),
) {
    private var curve = EqualizerCurve.OFF
    private var limiterConfig: LimiterConfig? = null
    private var limiterConfigured = false
    private var bypass = false
    private var normalizationEnabled = false
    private var preampDb = 0f
    private var trackGainDb: Float? = null
    private var trackPeak: Float? = null
    // Measured/ReplayGain path. All gain — attenuation and boost — is applied by the processor.
    private var measuredEnabled = false
    private var measuredGainDb: Float? = null
    // targetGainDb is the destination (null before the first target) and appliedGainDb is the
    // value already published to the processor.
    private var targetGainDb: Float? = null
    @Volatile private var appliedGainDb: Float = gainProcessor.gainDb
    private var rampGeneration = 0
    private var rampActive = false
    private var rampStartDb = 0f
    private var rampTargetDb = 0f
    private var rampStartedAtMs = 0L
    private var rampTick: Runnable? = null
    private val handler = Handler(exo.applicationLooper)
    // Kept at unity for source compatibility; engine volume no longer carries normalization gain.
    @Volatile var volumeFactor: Float = 1f
        private set
    var onVolumeFactorChanged: (() -> Unit)? = null
    @Volatile private var released = false

    init {
        gainProcessor.setEqualizerCurve(curve)
        Log.d(
            TAG,
            "[$label] effects init session=${sessionOf()} gain=${gainProcessor.gainDb} " +
                "ceiling=${gainProcessor.ceilingDbtp} limiter=${gainProcessor.limiterEnabled}",
        )
    }

    /** Routes the curve to the unified DSP so EQ runs before gain and the limiter. */
    fun setEqualizerCurve(curve: EqualizerCurve) {
        if (released) return
        this.curve = curve
        gainProcessor.setEqualizerCurve(curve)
        Log.d(
            TAG,
            "[$label] equalizer curve enabled=${curve.enabled} bands=${curve.bands.size} " +
                "preamp=${curve.preampDb} session=${sessionOf()}",
        )
    }

    fun setNormalization(enabled: Boolean, preampDb: Float) {
        if (released) return
        this.preampDb = if (preampDb.isFinite()) preampDb else 0f
        // The measured path owns the processor gain while it is active. The legacy toggle
        // only drives engines that never called setGainEnabled.
        if (measuredEnabled) {
            Log.d(TAG, "[$label] legacy normalization ignored (measured gain active)")
            return
        }
        normalizationEnabled = enabled
        if (!enabled) {
            measuredGainDb = null
            targetGainDb = null
            disableProcessorGain()
            Log.d(TAG, "[$label] normalization off (bypass) session=${sessionOf()}")
            return
        }
        applyLimiterState()
        Log.d(TAG, "[$label] normalization on preamp=$preampDb session=${sessionOf()}")
        startGainRamp(legacyTargetGainDb())
    }

    /**
     * Routes the limiter configuration to the unified DSP. A null config disables the limiter
     * completely (bypass); a non-null config with an invalid limit enables the limiter at the
     * conservative default ceiling.
     */
    fun setNormalizationLimiter(config: LimiterConfig?) {
        if (released) return
        limiterConfig = config
        limiterConfigured = true
        applyLimiterState()
        val ceiling = normalizationProcessorCeilingDb(config)
        val state = if (ceiling == null) "disabled" else "ceiling=$ceiling dbtp"
        Log.d(
            TAG,
            "[$label] limiter $state config=${config?.limitDbtp} session=${sessionOf()}",
        )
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
                "session=${sessionOf()}",
        )
        if (!normalizationEnabled) {
            targetGainDb = null
            disableProcessorGain()
            return
        }
        applyLimiterState()
        startGainRamp(legacyTargetGainDb())
    }

    /** Enables the measured/ReplayGain path; disabling sets 0 dB gain and bypasses the limiter. */
    fun setGainEnabled(enabled: Boolean) {
        if (released) return
        runOnAudioLooper { setGainEnabledOnLooper(enabled) }
    }

    private fun setGainEnabledOnLooper(enabled: Boolean) {
        if (released) return
        if (measuredEnabled == enabled) {
            if (!enabled) {
                // The processor API defaults to the conservative unknown-track fallback; an
                // explicit disabled/normalization-off call must leave the chain at 0 dB with
                // the limiter bypassed.
                disableProcessorGain()
            }
            Log.d(
                TAG,
                "[$label] measured gain ${if (enabled) "on" else "off"} unchanged " +
                    "session=${sessionOf()}",
            )
            return
        }
        measuredEnabled = enabled
        if (!enabled) {
            measuredGainDb = null
            targetGainDb = null
            disableProcessorGain()
            Log.d(TAG, "[$label] measured gain off (bypass) session=${sessionOf()}")
            return
        }
        applyLimiterState()
        Log.d(TAG, "[$label] measured gain on session=${sessionOf()}")
        applyMeasuredGain()
    }

    /**
     * Stores the final policy gain (preamp and ceiling already applied) and ramps to it.
     * A null target resolves to the conservative unknown-track fallback instead of raw 0 dB.
     */
    fun setTrackGain(gainDb: Float?) {
        if (released) return
        runOnAudioLooper { setTrackGainOnLooper(gainDb) }
    }

    private fun setTrackGainOnLooper(gainDb: Float?) {
        if (released) return
        val target = normalizationTargetGainDb(gainDb, preampDb)
        measuredGainDb = target
        targetGainDb = target
        Log.d(
            TAG,
            "[$label] measured track gain=$gainDb target=$target enabled=$measuredEnabled " +
                "bypass=$bypass session=${sessionOf()}",
        )
        // Keep the target so enabling later can apply it, but the disabled/bypassed policy
        // stays neutral.
        if (!measuredEnabled || bypass) return
        startGainRamp(target)
    }

    /** Applies [gainDb] immediately for the first automatic transition of an engine. */
    fun setTrackGainImmediate(gainDb: Float?) {
        if (released) return
        runOnAudioLooper { setTrackGainImmediateOnLooper(gainDb) }
    }

    private fun setTrackGainImmediateOnLooper(gainDb: Float?) {
        if (released) return
        val target = normalizationTargetGainDb(gainDb, preampDb)
        measuredGainDb = target
        targetGainDb = target
        Log.d(
            TAG,
            "[$label] measured track gain immediate=$gainDb target=$target " +
                "enabled=$measuredEnabled bypass=$bypass session=${sessionOf()}",
        )
        if (!measuredEnabled || bypass) return
        cancelGainRamp()
        rampStartDb = target
        rampTargetDb = target
        rampStartedAtMs = SystemClock.uptimeMillis()
        applyGainValue(target, force = true)
    }

    /**
     * True bypass for external radio/podcast streams and other neutral paths: 0 dB gain with
     * the limiter disabled, or restoration of the configured limiter when [bypass] is false.
     */
    fun setNormalizationBypass(bypass: Boolean) {
        if (released) return
        this.bypass = bypass
        cancelGainRamp()
        rampStartDb = 0f
        rampTargetDb = 0f
        rampStartedAtMs = 0L
        measuredGainDb = null
        targetGainDb = null
        appliedGainDb = 0f
        gainProcessor.setGainDb(0f)
        if (bypass) {
            gainProcessor.setLimiterEnabled(false)
        } else {
            applyLimiterState()
        }
        Log.d(
            TAG,
            "[$label] normalization bypass=$bypass session=${sessionOf()}",
        )
    }

    private fun applyLimiterState() {
        if (released) return
        if (bypass) {
            gainProcessor.setLimiterEnabled(false)
            return
        }
        if (!limiterConfigured) {
            gainProcessor.setCeilingDbtp(DEFAULT_NORMALIZATION_CEILING_DBTP)
            gainProcessor.setLimiterEnabled(true)
            return
        }
        val ceiling = normalizationProcessorCeilingDb(limiterConfig)
        if (ceiling == null) {
            gainProcessor.setLimiterEnabled(false)
        } else {
            gainProcessor.setCeilingDbtp(ceiling)
            gainProcessor.setLimiterEnabled(true)
        }
    }

    /** Starts (or resumes) the ramp towards the stored target. */
    private fun applyMeasuredGain() {
        if (released || bypass) return
        if (!measuredEnabled) {
            disableProcessorGain()
            return
        }
        val target = targetGainDb ?: measuredGainDb ?: normalizationFallbackGainDb(preampDb)
        startGainRamp(target)
    }

    /** Cancels any ramp, applies 0 dB and disables the limiter (true bypass). */
    private fun disableProcessorGain() {
        cancelGainRamp()
        rampStartDb = 0f
        rampTargetDb = 0f
        rampStartedAtMs = 0L
        appliedGainDb = 0f
        gainProcessor.setGainDb(0f)
        gainProcessor.setLimiterEnabled(false)
    }

    /** Starts (or continues) a smooth dB ramp from the current value to [targetDb]. */
    private fun startGainRamp(targetDb: Float) {
        if (released || bypass) return
        val target =
            if (targetDb.isFinite()) targetDb else normalizationFallbackGainDb(preampDb)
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
                gainProcessor.setGainDb(target)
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
        // Reflect the starting value immediately, including on a newly enabled engine.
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

    private fun runOnAudioLooper(block: () -> Unit) {
        if (Looper.myLooper() == handler.looper) {
            block()
        } else {
            handler.post { if (!released) block() }
        }
    }

    /** Publishes one ramp step directly to the unified DSP gain stage. */
    private fun applyGainValue(db: Float, force: Boolean = false) {
        if (released || bypass) return
        val safe = if (db.isFinite()) db else normalizationFallbackGainDb(preampDb)
        val changed = !appliedGainDb.isCloseTo(safe)
        if (!force && !changed) return
        appliedGainDb = safe
        gainProcessor.setGainDb(safe)
    }

    private fun Float.isCloseTo(other: Float): Boolean {
        val a = if (isFinite()) this else 0f
        val b = if (other.isFinite()) other else 0f
        return abs(a - b) <= GAIN_EPS_DB
    }

    private fun legacyTargetGainDb(): Float {
        val setting = loudnessSetting(trackGainDb, trackPeak, normalizationEnabled, preampDb)
        val millibels = setting.gainMb
        return when {
            millibels != null -> millibels / 100f
            normalizationEnabled -> normalizationFallbackGainDb(preampDb)
            else -> 0f
        }
    }

    fun release() {
        if (released) return
        released = true
        cancelGainRamp()
        rampStartDb = 0f
        rampTargetDb = 0f
        rampStartedAtMs = 0L
        handler.removeCallbacksAndMessages(null)
        Log.d(TAG, "[$label] effects released session=${sessionOf()}")
    }

    private fun sessionOf(): Int = runCatching { exo.audioSessionId }.getOrDefault(0)

    private companion object {
        private const val TAG = "MLibCrossfade"
        private const val GAIN_EPS_DB = 0.01f
    }
}
