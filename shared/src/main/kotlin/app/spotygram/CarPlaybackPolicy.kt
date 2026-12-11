package app.spotygram

fun shouldAutoResumeOnCarConnection(
    enabled: Boolean,
    carActive: Boolean,
    isPlaying: Boolean,
    hasQueue: Boolean,
    restoring: Boolean,
): Boolean = enabled && carActive && !isPlaying && hasQueue && !restoring
