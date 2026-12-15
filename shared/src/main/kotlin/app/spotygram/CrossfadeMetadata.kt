package app.spotygram

/**
 * Wording used by non-graphical surfaces (notification, lock screen, Android Auto).
 * [NONE] means the normal track metadata must be shown instead.
 */
enum class CrossfadeMetadataMode {
    NONE,
    CROSSFADE,
    MIX,
}

fun crossfadeMetadataMode(active: Boolean): CrossfadeMetadataMode =
    if (active) CrossfadeMetadataMode.CROSSFADE else CrossfadeMetadataMode.NONE

fun transitionMetadataMode(
    active: Boolean,
    kind: CrossfadeTransitionKind,
): CrossfadeMetadataMode =
    when {
        !active -> CrossfadeMetadataMode.NONE
        kind == CrossfadeTransitionKind.MIX -> CrossfadeMetadataMode.MIX
        else -> CrossfadeMetadataMode.CROSSFADE
    }

fun crossfadeMetadataMode(
    active: Boolean,
    kind: CrossfadeTransitionKind,
): CrossfadeMetadataMode = transitionMetadataMode(active, kind)

fun metadataMode(
    active: Boolean,
    kind: CrossfadeTransitionKind,
): CrossfadeMetadataMode = transitionMetadataMode(active, kind)

/** Localized "Crossfade: <outgoing> → <incoming>" or Mix label, or null when idle. */
fun CrossfadeMetadataMode.labelRes(): Int? =
    when (this) {
        CrossfadeMetadataMode.NONE -> null
        CrossfadeMetadataMode.CROSSFADE -> R.string.crossfade_metadata_crossfade
        CrossfadeMetadataMode.MIX -> R.string.crossfade_metadata_mix
    }

/** Short badge text used to draw the placeholder artwork. */
fun CrossfadeMetadataMode.badgeRes(): Int? =
    when (this) {
        CrossfadeMetadataMode.NONE -> null
        CrossfadeMetadataMode.CROSSFADE -> R.string.crossfade_badge_xf
        CrossfadeMetadataMode.MIX -> R.string.crossfade_badge_mix
    }
