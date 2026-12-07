package app.spotygram

/**
 * Wording used by non-graphical surfaces (notification, lock screen, Android Auto).
 *
 * A true overlap and the single-engine fallback are described differently so the user is
 * never told a crossfade is happening when only a fade is. [NONE] means the normal track
 * metadata must be shown instead.
 */
enum class CrossfadeMetadataMode {
    NONE,
    CROSSFADE,
    FADE,
}

fun crossfadeMetadataMode(active: Boolean, fallback: Boolean): CrossfadeMetadataMode =
    when {
        !active -> CrossfadeMetadataMode.NONE
        fallback -> CrossfadeMetadataMode.FADE
        else -> CrossfadeMetadataMode.CROSSFADE
    }

/** Localized "Crossfade: <outgoing> → <incoming>" or "Fade: ..." label, or null when idle. */
fun CrossfadeMetadataMode.labelRes(): Int? =
    when (this) {
        CrossfadeMetadataMode.NONE -> null
        CrossfadeMetadataMode.CROSSFADE -> R.string.crossfade_metadata_crossfade
        CrossfadeMetadataMode.FADE -> R.string.crossfade_metadata_fade
    }

/** Short badge text used to draw the placeholder artwork. */
fun CrossfadeMetadataMode.badgeRes(): Int? =
    when (this) {
        CrossfadeMetadataMode.NONE -> null
        CrossfadeMetadataMode.CROSSFADE -> R.string.crossfade_badge_xf
        CrossfadeMetadataMode.FADE -> R.string.crossfade_badge_fade
    }
