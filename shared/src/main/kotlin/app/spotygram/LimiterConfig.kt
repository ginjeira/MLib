package app.spotygram

/**
 * Safety true-peak limiter settings. Times are in seconds; the unified Android DSP consumes
 * the ceiling directly and keeps its own lookahead/release timing.
 */
data class LimiterConfig(
    val limitDbtp: Float,
    val thresholdDbtp: Float,
    val attackSeconds: Float,
    val releaseSeconds: Float,
    val ratio: Float,
)

private const val LIMITER_MIN_LIMIT_DBTP = -6f
private const val LIMITER_MAX_LIMIT_DBTP = 0f
private const val LIMITER_THRESHOLD_OFFSET_DB = 2f

private const val LIMITER_MIN_ATTACK_SECONDS = 0.001f
private const val LIMITER_MAX_ATTACK_SECONDS = 0.01f
private const val LIMITER_DEFAULT_ATTACK_SECONDS = 0.005f

private const val LIMITER_MIN_RELEASE_SECONDS = 0.05f
private const val LIMITER_MAX_RELEASE_SECONDS = 0.2f
private const val LIMITER_DEFAULT_RELEASE_SECONDS = 0.1f

private const val LIMITER_MIN_RATIO = 10f
private const val LIMITER_MAX_RATIO = 40f
private const val LIMITER_DEFAULT_RATIO = 20f

/** Null when no limiter should attach (ceiling invalid/OFF). */
fun limiterConfig(ceilingDbtp: Float?): LimiterConfig? {
    if (ceilingDbtp == null || !ceilingDbtp.isFinite()) return null
    val limit = ceilingDbtp.coerceIn(LIMITER_MIN_LIMIT_DBTP, LIMITER_MAX_LIMIT_DBTP)
    return LimiterConfig(
        limitDbtp = limit,
        // The limiter starts working below the ceiling so its finite ratio still protects it.
        thresholdDbtp = limit - LIMITER_THRESHOLD_OFFSET_DB,
        attackSeconds =
            LIMITER_DEFAULT_ATTACK_SECONDS.coerceIn(
                LIMITER_MIN_ATTACK_SECONDS,
                LIMITER_MAX_ATTACK_SECONDS,
            ),
        releaseSeconds =
            LIMITER_DEFAULT_RELEASE_SECONDS.coerceIn(
                LIMITER_MIN_RELEASE_SECONDS,
                LIMITER_MAX_RELEASE_SECONDS,
            ),
        ratio = LIMITER_DEFAULT_RATIO.coerceIn(LIMITER_MIN_RATIO, LIMITER_MAX_RATIO),
    )
}

/** Default true-peak ceiling (dBTP) used when a limiter is enabled without a valid limit. */
const val DEFAULT_NORMALIZATION_CEILING_DBTP = -1f

/**
 * Maps a [LimiterConfig] to the unified normalization DSP ceiling. A null configuration
 * explicitly disables the limiter (`null` result); a present but non-finite limit keeps the
 * conservative -1 dBTP default while still enabling the limiter. The DSP applies its own
 * 0.25 dB safety margin below this value.
 */
fun normalizationProcessorCeilingDb(config: LimiterConfig?): Float? {
    if (config == null) return null
    val limit = config.limitDbtp
    if (!limit.isFinite()) return DEFAULT_NORMALIZATION_CEILING_DBTP
    return limit.coerceIn(LIMITER_MIN_LIMIT_DBTP, LIMITER_MAX_LIMIT_DBTP)
}
