package app.spotygram

/** The media kind persisted for Android Auto auto-resume. */
enum class LastMediaKind(val key: String) {
    MUSIC("music"),
    RADIO("radio"),
    PODCAST("podcast");

    companion object {
        fun from(value: String?): LastMediaKind {
            val key = value?.trim()
            return values().firstOrNull { it.key == key } ?: MUSIC
        }
    }
}

fun shouldAutoResumeOnCarConnection(
    enabled: Boolean,
    carActive: Boolean,
    isPlaying: Boolean,
    hasQueue: Boolean,
    restoring: Boolean,
): Boolean = enabled && carActive && !isPlaying && hasQueue && !restoring

/**
 * A fresh service must not install the saved music queue when the last playback was radio or
 * a podcast; Android Auto would resume the restored music item instead of the stream/episode.
 * A failed stream start therefore does not fall back to music either.
 */
fun shouldInstallRestoredMusic(kind: LastMediaKind): Boolean = kind == LastMediaKind.MUSIC

/**
 * Every Android Auto music start (collection, recommended playlist or single/multi track)
 * uses a transient ordered, repeat-off mode without overwriting the phone preference.
 */
fun autoMusicStartMode(): PlaybackMode =
    PlaybackMode(order = PlaybackOrder.ORDERED, repeat = Player.REPEAT_MODE_OFF)

/**
 * Android Auto play-all of a normal collection starts in stored order with repeat off,
 * without overwriting the user's persisted shuffle/repeat preference.
 */
fun autoCollectionStartMode(): Pair<PlaybackOrder, Int> {
    val mode = autoMusicStartMode()
    return mode.order to mode.repeat
}

/**
 * Selects the stored station to restart for car auto-resume. A missing station or a music
 * last-kind returns null so the caller does nothing. An HTTP-only snapshot is still returned
 * because playAndRecord re-resolves it and reports failure, which is also ignored rather than
 * falling back to the restored music queue.
 */
fun resumeStationForCar(
    enabled: Boolean,
    isPlaying: Boolean,
    kind: LastMediaKind,
    station: RadioStation?,
): RadioStation? =
    station.takeIf { enabled && !isPlaying && kind == LastMediaKind.RADIO }

/**
 * Selects the stored podcast episode to restart for car auto-resume. A missing episode or any
 * other last-kind returns null so the caller does nothing.
 */
fun resumePodcastEpisodeForCar(
    enabled: Boolean,
    isPlaying: Boolean,
    kind: LastMediaKind,
    episodeId: String?,
): String? =
    episodeId?.trim()?.takeIf {
        it.isNotEmpty() && enabled && !isPlaying && kind == LastMediaKind.PODCAST
    }
