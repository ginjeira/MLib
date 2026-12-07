package app.spotygram

/**
 * Wording used by non-graphical surfaces (notification, lock screen, Android Auto).
 * [NONE] means the normal track metadata must be shown instead.
 */
enum class CrossfadeMetadataMode {
    NONE,
    CROSSFADE,
}

fun crossfadeMetadataMode(active: Boolean): CrossfadeMetadataMode =
    if (active) CrossfadeMetadataMode.CROSSFADE else CrossfadeMetadataMode.NONE

/** Localized "Crossfade: <outgoing> → <incoming>" label, or null when idle. */
fun CrossfadeMetadataMode.labelRes(): Int? =
    when (this) {
        CrossfadeMetadataMode.NONE -> null
        CrossfadeMetadataMode.CROSSFADE -> R.string.crossfade_metadata_crossfade
    }

/** Short badge text used to draw the placeholder artwork. */
fun CrossfadeMetadataMode.badgeRes(): Int? =
    when (this) {
        CrossfadeMetadataMode.NONE -> null
        CrossfadeMetadataMode.CROSSFADE -> R.string.crossfade_badge_xf
    }
