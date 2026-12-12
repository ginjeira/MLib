package app.spotygram

import org.json.JSONObject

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
    /**
     * Origin of the station: [RADIO_SOURCE_BROWSER], [RADIO_SOURCE_TUNEIN] or
     * [RADIO_SOURCE_CUSTOM].
     */
    val source: String = RADIO_SOURCE_BROWSER,
) {
    /** Android playback only accepts an HTTPS resolved stream. */
    val isHttpsPlayable: Boolean
        get() = urlResolved.trim().startsWith("https://", ignoreCase = true)

    /** Resolved registry logo, falling back to the verified favicon/site overrides. */
    val logoUrl: String
        get() = RadioLogoRegistry.get(uuid) ?: radioStationLogo(favicon, homepage, urlResolved, name)

    val isCustom: Boolean
        get() = source == RADIO_SOURCE_CUSTOM || uuid.startsWith("custom:")

    val isTuneIn: Boolean
        get() = source == RADIO_SOURCE_TUNEIN || uuid.startsWith("tunein:")

    /** True for a TuneIn directory snapshot whose URL still points at `Tune.ashx`. */
    val isTuneInPlaceholder: Boolean
        get() = isTuneIn && isTuneInResolveEndpoint(urlResolved)

    /** Serializes with the same field names returned by the Radio Browser API. */
    fun toJson(): JSONObject =
        JSONObject()
            .put("stationuuid", uuid)
            .put("name", name)
            .put("url_resolved", urlResolved)
            .put("homepage", homepage)
            .put("favicon", favicon)
            .put("tags", tags)
            .put("countrycode", countryCode)
            .put("language", language)
            .put("codec", codec)
            .put("bitrate", bitrate)
            .put("hls", hls)
            .put("lastcheckok", lastCheckOk)
            .put("ssl_error", sslError)
            .put("clickcount", clickCount)
            .put("votes", votes)
            .put("source", source)

    companion object {
        /** Parses an API row or a persisted snapshot; malformed rows return null. */
        fun fromJson(row: JSONObject): RadioStation? =
            try {
                val uuid = row.text("stationuuid")
                val name = row.text("name")
                val url = row.text("url_resolved")
                if (uuid.isEmpty() || name.isEmpty() || url.isEmpty()) {
                    null
                } else {
                    RadioStation(
                        uuid = uuid,
                        name = name,
                        urlResolved = url,
                        homepage = row.text("homepage"),
                        favicon = row.text("favicon"),
                        tags = row.text("tags"),
                        countryCode = row.text("countrycode"),
                        language = row.text("language"),
                        codec = row.text("codec"),
                        bitrate = row.number("bitrate"),
                        hls = row.flag("hls"),
                        lastCheckOk = row.flag("lastcheckok"),
                        sslError = row.flag("ssl_error"),
                        clickCount = row.number("clickcount"),
                        votes = row.number("votes"),
                        source =
                            normalizeRadioSource(row.text("source")),
                    )
                }
            } catch (_: Exception) {
                null
            }

        private fun JSONObject.text(key: String): String = cleanText(opt(key))

        private fun cleanText(value: Any?): String =
            when (value) {
                null, JSONObject.NULL -> ""
                else ->
                    value.toString().trim().trim('\uFEFF').filterNot(Char::isISOControl)
            }

        private fun JSONObject.flag(key: String): Boolean =
            when (val value = opt(key)) {
                is Boolean -> value
                is Number -> value.toDouble() != 0.0
                is String -> value.trim().lowercase() in setOf("1", "true", "yes", "on")
                else -> false
            }

        private fun JSONObject.number(key: String): Int {
            val parsed =
                when (val value = opt(key)) {
                    is Number -> value.toDouble()
                    is String -> value.trim().toDoubleOrNull() ?: return 0
                    else -> return 0
                }
            return parsed.coerceIn(0.0, Int.MAX_VALUE.toDouble()).toInt()
        }
    }
}

/** A TuneIn `Tune.ashx` endpoint is a resolver placeholder, never a playable stream URL. */
fun isTuneInResolveEndpoint(url: String): Boolean =
    url.contains("opml.radiotime.com/Tune.ashx", ignoreCase = true) ||
        url.contains("/Tune.ashx", ignoreCase = true)
