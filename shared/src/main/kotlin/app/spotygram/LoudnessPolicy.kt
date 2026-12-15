package app.spotygram

import kotlin.math.log10
import kotlin.math.min

/** How playback loudness should be resolved. */
enum class LoudnessMode { OFF, REPLAYGAIN, MEASURED }

/** Where a resolved gain value came from. */
enum class GainSource { MEASURED, REPLAYGAIN, NEUTRAL, FALLBACK }

/**
 * Chooses the effective mode. ReplayGain-only is a legacy/desktop mode: on a host with
 * measured analysis it migrates to MEASURED, which prefers measured data and falls back
 * to ReplayGain tags.
 */
fun migrateLoudnessMode(
    stored: LoudnessMode?,
    normalizeVolume: Boolean,
    measuredSupported: Boolean,
): LoudnessMode = when {
    stored == LoudnessMode.REPLAYGAIN && measuredSupported -> LoudnessMode.MEASURED
    stored != null -> stored
    normalizeVolume && measuredSupported -> LoudnessMode.MEASURED
    normalizeVolume -> LoudnessMode.REPLAYGAIN
    else -> LoudnessMode.OFF
}

/** Automatic normalization is on for a fresh Android install with no explicit choice. */
fun defaultLoudnessEnabled(
    hasStoredMode: Boolean,
    hasLegacyChoice: Boolean,
    measuredSupported: Boolean,
): Boolean = measuredSupported && !hasStoredMode && !hasLegacyChoice

/**
 * Loudness policy settings.
 *
 * Measured normalization is always per-track and independent, even in album queues:
 * [albumMode] only selects legacy album ReplayGain tags in [LoudnessMode.REPLAYGAIN] and is
 * ignored in [LoudnessMode.MEASURED]. Only the legacy ReplayGain mode may use album tags.
 *
 * [ceilingDbtp] is the true-peak ceiling. Non-finite values fall back to -1 dBTP.
 */
data class LoudnessSettings(
    val mode: LoudnessMode = LoudnessMode.OFF,
    val targetLufs: Float = DEFAULT_LOUDNESS_TARGET_LUFS,
    val preampDb: Float = 0f,
    val albumMode: Boolean = false,
    val ceilingDbtp: Float = -1f,
)

/** Default integrated loudness target, in LUFS. */
const val DEFAULT_LOUDNESS_TARGET_LUFS = -18f

/** Supported integrated loudness targets, in LUFS. */
val LOUDNESS_TARGET_OPTIONS = listOf(-14f, -16f, -18f, -20f, -23f)

/**
 * Resolved gain decision.
 *
 * [gainDb] is `null` only when the chosen source could not produce a value (for
 * example an unreadable measurement or missing ReplayGain tag). [resolved] mirrors
 * that distinction. [ceilingDb] records the true-peak ceiling used.
 */
data class GainTarget(
    val gainDb: Float?,
    val ceilingDb: Float,
    val source: GainSource,
    val resolved: Boolean,
)

/** Lowest gain the policy will emit, in dB. */
const val LOUDNESS_MIN_GAIN_DB = -30.0

/** Highest gain the policy will emit, in dB. */
const val LOUDNESS_MAX_GAIN_DB = 12.0

/**
 * Measured-mode gain:
 *
 * `min(target + preamp - lufs, ceiling - truePeakDb)`, clamped to
 * [[LOUDNESS_MIN_GAIN_DB], [LOUDNESS_MAX_GAIN_DB]].
 *
 * If [truePeakDbtp] is null or non-finite, the policy never boosts: the result is
 * clamped to at most 0 dB. If [lufs] is non-finite (`-inf` for silence/short input
 * or NaN) no measured gain is resolved.
 *
 * [LoudnessMode.OFF] always returns a neutral 0 dB target.
 */
fun measuredGainTarget(
    lufs: Double,
    truePeakDbtp: Double?,
    settings: LoudnessSettings,
): GainTarget {
    val ceiling = sanitizedCeiling(settings)
    if (settings.mode == LoudnessMode.OFF) return neutralGainTarget(settings)
    if (!lufs.isFinite()) {
        return GainTarget(null, ceiling, GainSource.MEASURED, false)
    }
    val target = settings.targetLufs
    if (!target.isFinite()) {
        return GainTarget(null, ceiling, GainSource.MEASURED, false)
    }
    val preamp = sanitizedPreamp(settings)

    var gain = target.toDouble() + preamp - lufs
    gain = if (truePeakDbtp != null && truePeakDbtp.isFinite()) {
        min(gain, ceiling.toDouble() - truePeakDbtp)
    } else {
        min(gain, 0.0)
    }
    if (!gain.isFinite()) {
        return GainTarget(null, ceiling, GainSource.MEASURED, false)
    }
    return GainTarget(clampGain(gain), ceiling, GainSource.MEASURED, true)
}

/** Convenience overload that consumes a completed analysis. */
fun measuredGainTarget(analysis: LoudnessAnalysis, settings: LoudnessSettings): GainTarget =
    measuredGainTarget(analysis.lufs, analysis.truePeakDbtp, settings)

/**
 * ReplayGain fallback. Composes the existing [ReplayGainInfo.gainDb] and linear
 * [ReplayGainInfo.peak] with the preamp and true-peak ceiling policy. Only legacy
 * [LoudnessMode.REPLAYGAIN] album mode may use the
 * [ReplayGainInfo.albumGainDb]/[ReplayGainInfo.albumPeak] pair when present; otherwise the
 * track pair is used. [LoudnessMode.MEASURED] always uses the per-track pair.
 *
 * A linear peak `p` maps to `20*log10(p)` dBTP. Missing or invalid peak data means
 * the result is not allowed to boost. Missing/invalid gain data is unresolved.
 */
fun replayGainTarget(info: ReplayGainInfo?, settings: LoudnessSettings): GainTarget {
    val ceiling = sanitizedCeiling(settings)
    if (settings.mode == LoudnessMode.OFF) return neutralGainTarget(settings)
    if (info == null) {
        return GainTarget(null, ceiling, GainSource.REPLAYGAIN, false)
    }
    val albumGain = info.albumGainDb
    val selected =
        if (settings.albumMode && settings.mode == LoudnessMode.REPLAYGAIN && albumGain != null) {
            info.copy(gainDb = albumGain, peak = info.albumPeak)
        } else {
            info
        }
    if (!selected.gainDb.isFinite()) {
        return GainTarget(null, ceiling, GainSource.REPLAYGAIN, false)
    }
    val preamp = sanitizedPreamp(settings)

    var gain = selected.gainDb.toDouble() + preamp
    val peak = selected.peak
    if (peak != null && peak.isFinite() && peak > 0f) {
        val peakDbtp = 20.0 * log10(peak.toDouble())
        gain = min(gain, ceiling.toDouble() - peakDbtp)
    } else {
        gain = min(gain, 0.0)
    }
    if (!gain.isFinite()) {
        return GainTarget(null, ceiling, GainSource.REPLAYGAIN, false)
    }
    return GainTarget(clampGain(gain), ceiling, GainSource.REPLAYGAIN, true)
}

/** A resolved no-op target used by [LoudnessMode.OFF]. */
fun neutralGainTarget(settings: LoudnessSettings): GainTarget =
    GainTarget(0f, sanitizedCeiling(settings), GainSource.NEUTRAL, true)

/**
 * Resolved fallback for tracks with no measured/tag data: applies only a non-positive
 * preamp, never a boost, so playback has a defined level and crossfade can proceed.
 */
fun fallbackGainTarget(settings: LoudnessSettings): GainTarget {
    if (settings.mode == LoudnessMode.OFF) return neutralGainTarget(settings)
    val preamp = if (settings.preampDb.isFinite()) settings.preampDb.toDouble() else 0.0
    return GainTarget(
        preamp.coerceIn(LOUDNESS_MIN_GAIN_DB, 0.0).toFloat(),
        sanitizedCeiling(settings),
        GainSource.FALLBACK,
        true,
    )
}

/**
 * Chooses a target for [settings.mode]. In measured mode the supplied per-track analysis is
 * preferred; if it cannot be resolved, per-track ReplayGain data is used as a fallback.
 * Measured mode never uses album data even when [LoudnessSettings.albumMode] is set. If
 * neither is usable the result stays unresolved.
 */
fun resolveGainTarget(
    analysis: LoudnessAnalysis?,
    replayGain: ReplayGainInfo?,
    settings: LoudnessSettings,
): GainTarget {
    return when (settings.mode) {
        LoudnessMode.OFF -> neutralGainTarget(settings)
        LoudnessMode.REPLAYGAIN -> replayGainTarget(replayGain, settings)
        LoudnessMode.MEASURED -> {
            val measured = analysis?.let { measuredGainTarget(it, settings) }
            if (measured != null && measured.resolved) {
                measured
            } else {
                val fallback = replayGainTarget(replayGain, settings)
                if (fallback.resolved) {
                    fallback
                } else {
                    measured ?: GainTarget(
                        null,
                        sanitizedCeiling(settings),
                        GainSource.MEASURED,
                        false,
                    )
                }
            }
        }
    }
}

private fun sanitizedCeiling(settings: LoudnessSettings): Float =
    if (settings.ceilingDbtp.isFinite()) settings.ceilingDbtp else -1f

private fun sanitizedPreamp(settings: LoudnessSettings): Double =
    if (settings.preampDb.isFinite()) settings.preampDb.toDouble() else 0.0

private fun clampGain(gain: Double): Float =
    gain.coerceIn(LOUDNESS_MIN_GAIN_DB, LOUDNESS_MAX_GAIN_DB).toFloat()
