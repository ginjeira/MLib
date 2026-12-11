package app.spotygram

/**
 * Safety true-peak limiter settings. Times are in seconds; the Android effect API takes
 * milliseconds, so the attach layer converts them.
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
