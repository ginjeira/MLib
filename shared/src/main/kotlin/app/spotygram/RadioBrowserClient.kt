package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

const val RADIO_USER_AGENT = "MLib/0.1.66"

/** Radio Browser API mirrors. Requests pick a random starting mirror and fail over. */
val DEFAULT_MIRRORS: List<String> =
    listOf(
        "https://de1.api.radio-browser.info",
        "https://nl1.api.radio-browser.info",
        "https://at1.api.radio-browser.info",
        "https://fi1.api.radio-browser.info",
    )

private const val RADIO_MAX_RESPONSE_BYTES = 2 * 1024 * 1024
private const val RADIO_MAX_RESPONSE_CHARS = RADIO_MAX_RESPONSE_BYTES
private const val RADIO_CONNECT_TIMEOUT_MILLIS = 8_000
private const val RADIO_READ_TIMEOUT_MILLIS = 10_000
private const val RADIO_REQUEST_SPACING_MILLIS = 250L
private const val RADIO_MIN_LIMIT = 1
private const val RADIO_MAX_LIMIT = 100
private const val RADIO_DEFAULT_LIMIT = 50

/** Test seam for Radio Browser HTTP calls. Returns the status code and body. */
interface RadioBrowserTransport {
    fun get(url: String): Pair<Int, String>
}

/** [RadioBrowserTransport] backed by [HttpURLConnection] with timeouts and size bounds. */
class HttpRadioBrowserTransport : RadioBrowserTransport {
    override fun get(url: String): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = RADIO_CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = RADIO_READ_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (connection.contentLengthLong > RADIO_MAX_RESPONSE_BYTES) {
                throw IOException("Radio Browser response exceeds $RADIO_MAX_RESPONSE_BYTES bytes")
            }
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { readBounded(it) }.orEmpty()
            status to body
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > RADIO_MAX_RESPONSE_BYTES) {
                throw IOException("Radio Browser response exceeds $RADIO_MAX_RESPONSE_BYTES bytes")
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }
}

/** Station search parameters. Values are trimmed and URL-encoded by [RadioBrowserClient]. */
data class RadioSearch(
    val name: String = "",
    val tag: String = "",
    val countryCode: String = "",
    val language: String = "",
    val order: String = "clickcount",
    val reverse: Boolean = true,
    val limit: Int = 50,
    val httpsOnly: Boolean = true,
)

/**
 * Synchronous Radio Browser API client.
 *
 * Mirrors are tried in random order: transport exceptions, non-2xx statuses, blank or
 * oversized bodies and malformed JSON move to the next mirror. All public calls are
 * best-effort and return an empty result (or null) instead of throwing when every
 * mirror fails.
 *
 * Only stations with a non-blank uuid, name and resolved URL are kept. Broken
 * (`lastcheckok=false`) and TLS-error (`ssl_error=true`) rows are always dropped; with
 * [RadioSearch.httpsOnly] the resolved URL must also start with `https://`. There is no
 * disk cache. Requests are spaced by [requestSpacingMillis] (250 ms by default).
 */
class RadioBrowserClient(
    private val mirrors: List<String> = DEFAULT_MIRRORS,
    private val transport: RadioBrowserTransport = HttpRadioBrowserTransport(),
) {
    internal var requestSpacingMillis: Long = RADIO_REQUEST_SPACING_MILLIS

    private val endpoints = mirrors.map { it.trim().trimEnd('/') }.filter { it.isNotBlank() }
    private var lastRequestAtNanos = 0L

    fun search(query: RadioSearch): List<RadioStation> {
        val limit = query.limit.coerceIn(RADIO_MIN_LIMIT, RADIO_MAX_LIMIT)
        val parameters =
            buildList {
                query.name.trim().takeIf { it.isNotEmpty() }?.let { add("name=${encode(it)}") }
                query.tag.trim().takeIf { it.isNotEmpty() }?.let { add("tag=${encode(it)}") }
                query.countryCode.trim().takeIf { it.isNotEmpty() }?.let {
                    add("countrycode=${encode(it)}")
                }
                query.language.trim().takeIf { it.isNotEmpty() }?.let {
                    add("language=${encode(it)}")
                }
                add("order=${encode(query.order.trim().ifBlank { "clickcount" })}")
                add("reverse=${query.reverse}")
                add("limit=$limit")
                add("hidebroken=true")
            }
        val suffix = "/json/stations/search?${parameters.joinToString("&")}"
        return fetchStations({ base -> base + suffix }, httpsOnly = query.httpsOnly) ?: emptyList()
    }

    fun top(limit: Int = RADIO_DEFAULT_LIMIT): List<RadioStation> {
        val clamped = limit.coerceIn(RADIO_MIN_LIMIT, RADIO_MAX_LIMIT)
        return fetchStations({ base -> "$base/json/stations/topclick/$clamped" }, httpsOnly = false)
            ?: emptyList()
    }

    fun byUuid(uuid: String): RadioStation? {
        val id = uuid.trim()
        if (id.isEmpty()) return null
        val stations =
            fetchStations(
                { base -> "$base/json/stations/byuuid/${encode(id)}" },
                httpsOnly = false,
            ) ?: return null
        return stations.firstOrNull()
    }

    /** Best-effort click registration; failures are ignored. */
    fun registerClick(uuid: String) {
        val id = uuid.trim()
        if (id.isEmpty()) return
        for (base in orderedMirrors()) {
            try {
                val (status, _) = send("$base/json/url/${encode(id)}")
                if (status in 200..299) return
            } catch (_: Exception) {
                // Best effort: try the next mirror, then give up silently.
            }
        }
    }

    private fun fetchStations(
        buildUrl: (String) -> String,
        httpsOnly: Boolean,
    ): List<RadioStation>? {
        for (base in orderedMirrors()) {
            val body =
                try {
                    requestBody(buildUrl(base))
                } catch (_: Exception) {
                    null
                } ?: continue
            val stations =
                try {
                    parseRadioStations(body)
                } catch (_: Exception) {
                    null
                } ?: continue
            return stations.filter { station -> station.isPlayable(httpsOnly) }
        }
        return null
    }

    private fun requestBody(url: String): String? {
        val (status, body) = send(url)
        if (status !in 200..299) return null
        if (body.isBlank() || body.length > RADIO_MAX_RESPONSE_CHARS) return null
        return body
    }

    private fun send(url: String): Pair<Int, String> {
        politeDelay()
        return transport.get(url)
    }

    @Synchronized
    private fun politeDelay() {
        if (requestSpacingMillis <= 0L) return
        val now = System.nanoTime()
        if (lastRequestAtNanos != 0L) {
            val elapsedMillis = (now - lastRequestAtNanos) / 1_000_000
            val remainingMillis = requestSpacingMillis - elapsedMillis
            if (remainingMillis > 0L) {
                try {
                    Thread.sleep(remainingMillis)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
        lastRequestAtNanos = System.nanoTime()
    }

    private fun orderedMirrors(): List<String> =
        if (endpoints.size <= 1) endpoints else endpoints.shuffled()

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

private fun RadioStation.isPlayable(httpsOnly: Boolean): Boolean {
    if (!lastCheckOk || sslError) return false
    return !httpsOnly || urlResolved.startsWith("https://", ignoreCase = true)
}

private fun parseRadioStations(body: String): List<RadioStation>? {
    if (body.isBlank()) return null
    return when (val root = JSONTokener(body).nextValue()) {
        is JSONArray -> parseStationArray(root)
        is JSONObject -> {
            val nested = root.optJSONArray("stations") ?: root.optJSONArray("data")
            if (nested != null) parseStationArray(nested)
            else listOfNotNull(radioStation(root))
        }
        else -> null
    }
}

private fun parseStationArray(array: JSONArray): List<RadioStation> = buildList {
    for (index in 0 until array.length()) {
        array.optJSONObject(index)?.let(::radioStation)?.let(::add)
    }
}

internal fun radioStation(row: JSONObject): RadioStation? {
    val uuid = row.text("stationuuid")
    val name = row.text("name")
    val url = row.text("url_resolved")
    if (uuid.isEmpty() || name.isEmpty() || url.isEmpty()) return null
    return RadioStation(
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
    )
}

private fun JSONObject.text(key: String): String = cleanText(opt(key))

private fun cleanText(value: Any?): String =
    when (value) {
        null, JSONObject.NULL -> ""
        else -> value.toString().trim().trim('\uFEFF').filterNot(Char::isISOControl)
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
