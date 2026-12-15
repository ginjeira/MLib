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
 * [limiterHeadroomDb] is the extra boost above the static peak cap granted only while the
 * playback limiter is enabled; it is 0 dB when the limiter is disabled. The default remains
 * [LIMITER_HEADROOM_DB] for direct callers that explicitly model an active limiter.
 */
data class LoudnessSettings(
    val mode: LoudnessMode = LoudnessMode.OFF,
    val targetLufs: Float = DEFAULT_LOUDNESS_TARGET_LUFS,
    val preampDb: Float = 0f,
    val albumMode: Boolean = false,
    val ceilingDbtp: Float = -1f,
    val limiterHeadroomDb: Float = LIMITER_HEADROOM_DB,
)

/** Default integrated loudness target, in LUFS. */
const val DEFAULT_LOUDNESS_TARGET_LUFS = -18f

/** Reference integrated loudness of ReplayGain 1.0/2.0 tags, in LUFS. */
const val REPLAYGAIN_REFERENCE_LUFS = -18f

/**
 * Conservative level used when a track has no measured or ReplayGain data yet (or when a
 * measurement is terminally unusable). It keeps playback well below a raw 0 dB blast while
 * remaining a resolved, crossfade-safe target that can later upgrade to measured data.
 */
const val DEFAULT_UNKNOWN_FALLBACK_DB = -6f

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
 * Extra gain above the static true-peak headroom allowed when the playback DSP limiter is
 * available. The limiter controls the resulting peaks to the configured ceiling, so policy
 * boosts may exceed `ceiling - truePeak` by up to this amount (documented maximum +6 dB).
 */
const val LIMITER_HEADROOM_DB = 6f

/**
 * Limiter headroom for the playback policy. Only measured normalization with a valid limiter
 * configuration gets the +6 dB headroom; every other mode/configuration must stay within the
 * static true-peak cap.
 */
fun limiterHeadroomFor(mode: LoudnessMode, ceilingDbtp: Float): Float =
    if (mode == LoudnessMode.MEASURED && limiterConfig(ceilingDbtp) != null) {
        LIMITER_HEADROOM_DB
    } else {
        0f
    }

/**
 * Measured-mode gain:
 *
 * `min(target + preamp - lufs, ceiling - truePeakDb + limiterHeadroomDb)`, clamped to
 * [[LOUDNESS_MIN_GAIN_DB], [LOUDNESS_MAX_GAIN_DB]].
 *
 * When the DSP limiter is available, [LoudnessSettings.limiterHeadroomDb] permits up to
 * +6 dB beyond the static `ceiling - truePeakDb` headroom so quiet dynamic tracks can be
 * raised without clipping; the limiter still enforces the true-peak ceiling at playback.
 * When the limiter is disabled the setting is 0 dB and this resolves to the static cap.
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
        val staticCap = ceiling.toDouble() - truePeakDbtp
        min(gain, staticCap + sanitizedLimiterHeadroom(settings))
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
 * ReplayGain fallback. Composes the per-track ReplayGain gain ([ReplayGainInfo.trackGainDb])
 * and linear track peak with preamp and true-peak ceiling policy.
 *
 * Only legacy [LoudnessMode.REPLAYGAIN] album mode may use the
 * [ReplayGainInfo.albumGainDb]/[ReplayGainInfo.albumPeak] pair when present;
 * [LoudnessMode.MEASURED] always uses the per-track pair and ignores album tags, even in
 * album queues. An album-only file has no `trackGainDb`, so it stays unresolved instead of
 * applying its album gain as a per-track fallback.
 *
 * In measured mode the ReplayGain reference (-18 LUFS) is corrected to
 * [LoudnessSettings.targetLufs] by adding `targetLufs - (-18)`. Legacy ReplayGain mode keeps
 * the raw tag gain. A linear peak `p` maps to `20*log10(p)` dBTP. The peak clamp uses the
 * same limiter-assisted effective cap as [measuredGainTarget]: up to
 * [LoudnessSettings.limiterHeadroomDb] beyond `ceiling - peakDbtp` when the DSP limiter is
 * available (zero when disabled). Missing or invalid peak
 * data means the result is not allowed to boost. Missing/invalid gain data is unresolved.
 */
fun replayGainTarget(info: ReplayGainInfo?, settings: LoudnessSettings): GainTarget {
    val ceiling = sanitizedCeiling(settings)
    if (settings.mode == LoudnessMode.OFF) return neutralGainTarget(settings)
    if (info == null) {
        return GainTarget(null, ceiling, GainSource.REPLAYGAIN, false)
    }
    val useAlbum =
        settings.mode == LoudnessMode.REPLAYGAIN &&
            settings.albumMode &&
            info.albumGainDb != null
    val gainDb = if (useAlbum) info.albumGainDb else info.trackGainDb
    val peak = if (useAlbum) info.albumPeak else info.peak
    if (gainDb == null || !gainDb.isFinite()) {
        return GainTarget(null, ceiling, GainSource.REPLAYGAIN, false)
    }
    val referenceCorrection =
        if (settings.mode == LoudnessMode.MEASURED) {
            val target = settings.targetLufs
            if (!target.isFinite()) {
                return GainTarget(null, ceiling, GainSource.REPLAYGAIN, false)
            }
            target.toDouble() - REPLAYGAIN_REFERENCE_LUFS.toDouble()
        } else {
            0.0
        }
    val preamp = sanitizedPreamp(settings)

    var gain = gainDb.toDouble() + referenceCorrection + preamp
    if (peak != null && peak.isFinite() && peak > 0f) {
        val peakDbtp = 20.0 * log10(peak.toDouble())
        val staticCap = ceiling.toDouble() - peakDbtp
        gain = min(gain, staticCap + sanitizedLimiterHeadroom(settings))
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
 * Resolved conservative fallback for unknown/pending/unresolved tracks: starts at
 * [DEFAULT_UNKNOWN_FALLBACK_DB] (-6 dB) and applies only a non-positive preamp, never a
 * boost, so playback has a defined safe level and crossfade can proceed. The target stays
 * pending-upgradable via [GainSource.FALLBACK] and is identical for terminal fallbacks.
 */
fun fallbackGainTarget(settings: LoudnessSettings): GainTarget {
    if (settings.mode == LoudnessMode.OFF) return neutralGainTarget(settings)
    val gain = normalizationFallbackGainDb(settings.preampDb)
    return GainTarget(
        gain,
        sanitizedCeiling(settings),
        GainSource.FALLBACK,
        true,
    )
}

/**
 * Conservative gain in dB used whenever a normalization target is unknown, cleared or not yet
 * resolved: [DEFAULT_UNKNOWN_FALLBACK_DB] plus only a non-positive preamp, never a boost and
 * clamped to the policy's supported speaker range. Shared by the Android DSP processor default,
 * the audio effects clear path and [fallbackGainTarget].
 */
fun normalizationFallbackGainDb(preampDb: Float = 0f): Float {
    val preamp = if (preampDb.isFinite()) preampDb.toDouble().coerceAtMost(0.0) else 0.0
    return (DEFAULT_UNKNOWN_FALLBACK_DB + preamp)
        .coerceIn(LOUDNESS_MIN_GAIN_DB, 0.0)
        .toFloat()
}

/**
 * Resolves a requested processor gain. An explicit finite value is kept within the policy's
 * gain range; a null or non-finite request falls back to [normalizationFallbackGainDb].
 */
fun normalizationTargetGainDb(gainDb: Float?, preampDb: Float = 0f): Float =
    if (gainDb != null && gainDb.isFinite()) {
        gainDb.toDouble().coerceIn(LOUDNESS_MIN_GAIN_DB, LOUDNESS_MAX_GAIN_DB).toFloat()
    } else {
        normalizationFallbackGainDb(preampDb)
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

private fun sanitizedLimiterHeadroom(settings: LoudnessSettings): Double =
    if (settings.limiterHeadroomDb.isFinite()) {
        settings.limiterHeadroomDb.toDouble().coerceIn(0.0, LIMITER_HEADROOM_DB.toDouble())
    } else {
        0.0
    }

private fun clampGain(gain: Double): Float =
    gain.coerceIn(LOUDNESS_MIN_GAIN_DB, LOUDNESS_MAX_GAIN_DB).toFloat()
