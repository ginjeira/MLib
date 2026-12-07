package app.spotygram

/** The state requested from one engine's LoudnessEnhancer. */
internal data class LoudnessSetting(val gainMb: Int?, val enabled: Boolean)

/** Resolves the enhancer target for the current track and normalization settings. */
internal fun loudnessSetting(
    gainDb: Float?,
    peak: Float?,
    normalizationEnabled: Boolean,
    preampDb: Float,
): LoudnessSetting {
    val gain = gainDb ?: return LoudnessSetting(gainMb = null, enabled = false)
    val millibels =
        ReplayGain.normalizedGainMb(
            ReplayGainInfo(gain, peak),
            normalizationEnabled,
            preampDb,
        )
    return LoudnessSetting(gainMb = millibels, enabled = millibels != null)
}

/**
 * Re-applying the same target must be a no-op. Toggling the LoudnessEnhancer off and on during
 * a crossfade handoff temporarily disables it, which is audible as a level dip.
 */
internal fun loudnessNeedsUpdate(
    lastApplied: LoudnessSetting?,
    target: LoudnessSetting,
): Boolean = lastApplied != target
