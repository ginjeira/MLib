package app.spotygram

/** The media kind persisted for Android Auto auto-resume. */
enum class LastMediaKind(val key: String) {
    MUSIC("music"),
    RADIO("radio");

    companion object {
        fun from(value: String?): LastMediaKind =
            if (value?.trim() == RADIO.key) RADIO else MUSIC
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
 * Selects the stored station to restart for car auto-resume. A missing station or a music
 * last-kind returns null so the caller can fall back to the restored music queue. An
 * HTTP-only snapshot is still returned because playAndRecord re-resolves it and reports
 * failure, which triggers the same music fallback.
 */
fun resumeStationForCar(
    enabled: Boolean,
    isPlaying: Boolean,
    kind: LastMediaKind,
    station: RadioStation?,
): RadioStation? =
    station.takeIf { enabled && !isPlaying && kind == LastMediaKind.RADIO }
