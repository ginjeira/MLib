package app.spotygram

import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Persistent user-added radio stations, stored as a versioned JSON envelope. */
class RadioCustomStationStore(private val prefs: Preferences) {
    fun stations(): List<RadioStation> = load()

    fun station(uuid: String): RadioStation? {
        val id = uuid.trim()
        if (id.isEmpty()) return null
        return stations().firstOrNull { it.uuid == id }
    }

    fun add(station: RadioStation): Boolean {
        if (station.uuid.isBlank() || station.source != RADIO_SOURCE_CUSTOM) return false
        val current = stations()
        if (current.any { it.uuid == station.uuid }) return false
        val updated = current + station
        if (updated.size > CAP) return false
        return save(updated)
    }

    /** Replaces a custom station snapshot, keeping its position. */
    fun update(station: RadioStation): Boolean {
        val current = stations()
        if (current.none { it.uuid == station.uuid }) return false
        return save(current.map { if (it.uuid == station.uuid) station else it })
    }

    fun remove(uuid: String): Boolean {
        val id = uuid.trim()
        if (id.isEmpty()) return false
        val current = stations()
        if (current.none { it.uuid == id }) return false
        return save(current.filterNot { it.uuid == id })
    }

    private fun load(): List<RadioStation> {
        val raw = runCatching { prefs.getString(KEY, null) }.getOrNull()
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val envelope = JSONObject(raw)
            if (envelope.optInt("version", 0) != VERSION) return emptyList()
            val array = envelope.optJSONArray("stations") ?: return emptyList()
            val seen = LinkedHashMap<String, RadioStation>()
            for (index in 0 until array.length()) {
                val station = array.optJSONObject(index)?.let(RadioStation::fromJson) ?: continue
                if (station.source != RADIO_SOURCE_CUSTOM) continue
                seen.putIfAbsent(station.uuid, station)
            }
            seen.values.toList().take(CAP)
        }.getOrDefault(emptyList())
    }

    private fun save(stations: List<RadioStation>): Boolean {
        val envelope =
            JSONObject()
                .put("version", VERSION)
                .put(
                    "stations",
                    JSONArray().apply {
                        for (station in stations.take(CAP)) put(station.toJson())
                    },
                )
        return runCatching { prefs.edit().putString(KEY, envelope.toString()).commit() }
            .getOrDefault(false)
    }

    companion object {
        const val KEY = "radio_custom_stations"
        const val VERSION = 1
        const val CAP = 200

        /** Normalizes an HTTPS stream URL, or null when it is not a valid HTTPS URL. */
        fun normalizeUrl(raw: String): String? {
            val value = raw.trim()
            if (!value.startsWith("https://", ignoreCase = true)) return null
            return runCatching {
                val uri = URI(value)
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                val host = uri.host?.lowercase(Locale.ROOT)?.trim()
                if (scheme != "https" || host.isNullOrEmpty()) return null
                val userInfo = uri.rawUserInfo.orEmpty().let { if (it.isEmpty()) "" else "$it@" }
                val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
                val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
                val query = uri.rawQuery.orEmpty().let { if (it.isEmpty()) "" else "?$it" }
                "https://$userInfo$host$port$path$query"
            }.getOrNull()
        }

        /** Stable id derived from the normalized URL. */
        fun idFor(normalizedUrl: String): String {
            val digest =
                MessageDigest.getInstance("SHA-1")
                    .digest(normalizedUrl.toByteArray(Charsets.UTF_8))
            return "custom:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        /** Display name derived from the host (without a leading `www.`). */
        fun nameFromHost(normalizedUrl: String): String =
            runCatching {
                val host = URI(normalizedUrl).host.orEmpty()
                host.removePrefix("www.").ifBlank { host }
            }
                .getOrDefault("")

        /** Builds a custom station, or null when [rawUrl] is not a valid HTTPS URL. */
        fun build(rawUrl: String, name: String = "", logo: String = ""): RadioStation? {
            val url = normalizeUrl(rawUrl) ?: return null
            val label = name.trim().ifBlank { nameFromHost(url) }
            if (label.isEmpty()) return null
            val artwork = logo.trim().takeIf { it.startsWith("https://", ignoreCase = true) }.orEmpty()
            return RadioStation(
                uuid = idFor(url),
                name = label.take(200),
                urlResolved = url,
                homepage = runCatching { URI(url).let { "${it.scheme}://${it.host}" } }
                    .getOrDefault(""),
                favicon = artwork,
                tags = "",
                countryCode = "",
                language = "",
                codec = "",
                bitrate = 0,
                hls = url.substringBefore('?').endsWith(".m3u8", ignoreCase = true),
                lastCheckOk = true,
                sslError = false,
                clickCount = 0,
                votes = 0,
                source = RADIO_SOURCE_CUSTOM,
            )
        }
    }
}
