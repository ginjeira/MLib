package app.spotygram

/**
 * A Radio Browser station. This is a radio domain model, not a playable [Track].
 *
 * Text fields are trimmed and stripped of control characters when parsed, and stations
 * without a non-blank [uuid], [name] or [urlResolved] are discarded.
 */
data class RadioStation(
    val uuid: String,
    val name: String,
    val urlResolved: String,
    val homepage: String,
    val favicon: String,
    val tags: String,
    val countryCode: String,
    val language: String,
    val codec: String,
    val bitrate: Int,
    val hls: Boolean,
    val lastCheckOk: Boolean,
    val sslError: Boolean,
    val clickCount: Int,
    val votes: Int,
)
