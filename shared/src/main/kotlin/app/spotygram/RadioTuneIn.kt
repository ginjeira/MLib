package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import org.json.JSONObject
import org.json.JSONTokener

private const val TUNEIN_DEFAULT_BASE = "https://opml.radiotime.com"
private const val TUNEIN_MAX_RESPONSE_BYTES = 512 * 1024
private const val TUNEIN_CONNECT_TIMEOUT_MILLIS = 8_000
private const val TUNEIN_READ_TIMEOUT_MILLIS = 10_000
private const val TUNEIN_REQUEST_SPACING_MILLIS = 250L
private const val TUNEIN_CACHE_TTL_MILLIS = 10 * 60 * 1000L
private const val TUNEIN_CACHE_LIMIT = 32
private const val TUNEIN_RELIABILITY_THRESHOLD = 60

internal const val TUNEIN_MAX_RESULTS = 30

/** One bounded response from a TuneIn OPML endpoint. */
data class RadioTuneInResponse(
    val statusCode: Int,
    val body: String = "",
    val location: String = "",
    val contentType: String = "",
)

/** Test seam for the public TuneIn OPML/JSON endpoints. */
fun interface RadioTuneInTransport {
    fun get(url: String): RadioTuneInResponse
}

/**
 * [RadioTuneInTransport] backed by [HttpURLConnection].
 *
 * Redirects are never followed: a `3xx` answer is returned with its `Location` so the
 * resolver can inspect it without opening the stream behind it. Audio/video bodies are not
 * read, and every other body is bounded by [TUNEIN_MAX_RESPONSE_BYTES].
 */
class HttpRadioTuneInTransport : RadioTuneInTransport {
    override fun get(url: String): RadioTuneInResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = TUNEIN_CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = TUNEIN_READ_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            val status = connection.responseCode
            val contentType = connection.contentType.orEmpty()
            val location = connection.getHeaderField("Location").orEmpty()
            if (status in 300..399) {
                return RadioTuneInResponse(status, location = location, contentType = contentType)
            }
            if (connection.contentLengthLong > TUNEIN_MAX_RESPONSE_BYTES) {
                throw IOException("TuneIn response exceeds $TUNEIN_MAX_RESPONSE_BYTES bytes")
            }
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body =
                stream?.use { input ->
                    // Audio, video and generic binary bodies are never buffered. Generic
                    // octet-stream redirects can point at a live stream, so only close them.
                    if (shouldReadBody(contentType)) readBounded(input) else ""
                }.orEmpty()
            RadioTuneInResponse(status, body, location, contentType)
        } finally {
            connection.disconnect()
        }
    }

    /** Playlist/JSON bodies are text; audio, video and generic binary bodies are not read. */
    private fun shouldReadBody(contentType: String): Boolean {
        val type = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (type.isEmpty() || "mpegurl" in type) return true
        if (type.startsWith("audio/") || type.startsWith("video/")) return false
        if (type == "application/octet-stream" || type == "binary/octet-stream") return false
        return true
    }

    private fun readBounded(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > TUNEIN_MAX_RESPONSE_BYTES) {
                throw IOException("TuneIn response exceeds $TUNEIN_MAX_RESPONSE_BYTES bytes")
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }
}

/**
 * TuneIn/RadioTime directory client.
 *
 * Search uses the public, keyless `Search.ashx` JSON endpoint. Only station outlines
 * (`guide_id` starting with `s`, plus `item=station` or `type=audio`) are kept; artists,
 * shows and links are ignored. Results are capped at [TUNEIN_MAX_RESULTS] and cached by
 * query and limit for ten minutes. Requests are spaced by 250 ms, and every failure
 * (network, malformed JSON, 403/429) returns an empty list or the last cached result
 * instead of throwing.
 *
 * [resolveStream] asks `Tune.ashx` for a station's stream. A direct URL or an M3U/PLS
 * playlist is accepted only when it resolves to HTTPS; an HTTP-only stream is rejected
 * because Android playback has cleartext disabled. `.m3u8` targets are marked as HLS.
 */
class RadioTuneInClient(
    baseUrl: String = TUNEIN_DEFAULT_BASE,
    private val transport: RadioTuneInTransport = HttpRadioTuneInTransport(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    internal var requestSpacingMillis: Long = TUNEIN_REQUEST_SPACING_MILLIS
    internal var cacheTtlMillis: Long = TUNEIN_CACHE_TTL_MILLIS

    private val endpoint = baseUrl.trim().trimEnd('/')
    private val cacheLock = Any()
    private val cache = LinkedHashMap<String, CacheEntry>()
    private var lastRequestAtNanos = 0L

    private data class CacheEntry(
        val stations: List<RadioStation>,
        val storedAtMillis: Long,
    )

    /**
     * Searches TuneIn for [query]. A blank query never performs a request. Results are
     * capped at 30 and a cached result is reused while fresh; after a 403/429 or network
     * failure a stale cached result is still preferred to an empty list.
     */
    fun search(query: String, limit: Int = TUNEIN_MAX_RESULTS): List<RadioStation> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val cap = limit.coerceIn(1, TUNEIN_MAX_RESULTS)
        val key = "${text.lowercase(Locale.ROOT)}|$cap"
        val cached = synchronized(cacheLock) { cache[key] }
        val now = nowMillis()
        if (cached != null && isFresh(cached, now)) return cached.stations
        val response =
            try {
                send("$endpoint/Search.ashx?query=${encode(text)}&render=json")
            } catch (_: Exception) {
                null
            } ?: return cached?.stations.orEmpty()
        if (response.statusCode == 403 || response.statusCode == 429) {
            return cached?.stations.orEmpty()
        }
        if (response.statusCode !in 200..299) return emptyList()
        val stations =
            try {
                parseTuneInStations(response.body, cap)
            } catch (_: Exception) {
                emptyList()
            }
        synchronized(cacheLock) {
            cache.remove(key)
            cache[key] = CacheEntry(stations, now)
            while (cache.size > TUNEIN_CACHE_LIMIT) {
                val oldest = cache.keys.firstOrNull() ?: break
                cache.remove(oldest)
            }
        }
        return stations
    }

    /**
     * Resolves [station] through `Tune.ashx?id=<guide_id>`, accepting a direct HTTPS URL or
     * an HTTPS entry from an M3U/PLS response. Returns an updated snapshot with the direct
     * URL and HLS flag, or null when the station has no HTTPS stream.
     */
    fun resolveStream(station: RadioStation): RadioStation? {
        if (!station.isTuneIn) return null
        val guideId = tuneInGuideId(station)
        if (guideId.isEmpty()) return null
        val response =
            try {
                send("$endpoint/Tune.ashx?id=${encode(guideId)}")
            } catch (_: Exception) {
                null
            } ?: return null
        if (response.statusCode == 403 || response.statusCode == 429) return null
        val candidates =
            when {
                response.statusCode in 300..399 -> listOf(response.location)
                response.statusCode in 200..299 ->
                    parseRadioPlaylist(response.body).entries.map { it.url }
                else -> emptyList()
            }
        val resolved =
            candidates
                .asSequence()
                .map { it.trim() }
                .firstOrNull { url ->
                    url.startsWith("https://", ignoreCase = true) &&
                        !url.contains("Tune.ashx", ignoreCase = true)
                } ?: return null
        val additional = ArrayList<String>(RADIO_MAX_FALLBACK_ENDPOINTS)
        val seen = HashSet<String>()
        seen += radioEndpointCanonicalUrl(resolved)
        fun addCandidate(raw: String) {
            if (additional.size >= RADIO_MAX_FALLBACK_ENDPOINTS) return
            val normalized = normalizeRadioEndpointUrl(raw) ?: return
            if (seen.add(normalized)) additional += normalized
        }
        for (candidate in candidates) addCandidate(candidate.trim())
        for (existing in station.additionalUrls) addCandidate(existing)
        return station.copy(
            urlResolved = resolved,
            hls = resolved.substringBefore('?').endsWith(".m3u8", ignoreCase = true),
            lastCheckOk = true,
            sslError = false,
            source = RADIO_SOURCE_TUNEIN,
            additionalUrls = additional.toList(),
        )
    }

    private fun isFresh(entry: CacheEntry, now: Long): Boolean {
        val age = now - entry.storedAtMillis
        return age in 0 until cacheTtlMillis
    }

    private fun send(url: String): RadioTuneInResponse {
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

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

/** Parses a TuneIn `Search.ashx?render=json` response, keeping station outlines only. */
internal fun parseTuneInStations(
    body: String,
    cap: Int = TUNEIN_MAX_RESULTS,
): List<RadioStation> {
    if (body.isBlank()) return emptyList()
    val root =
        try {
            JSONTokener(body).nextValue()
        } catch (_: Exception) {
            return emptyList()
        }
    val objectRoot = root as? JSONObject ?: return emptyList()
    val status = (objectRoot.optJSONObject("head")?.opt("status"))?.toString()?.trim()
    if (!status.isNullOrEmpty() && status != "200") return emptyList()
    val array = objectRoot.optJSONArray("body") ?: return emptyList()
    val limit = cap.coerceIn(0, TUNEIN_MAX_RESULTS)
    val result = ArrayList<RadioStation>(limit)
    for (index in 0 until array.length()) {
        if (result.size >= limit) break
        val row = array.optJSONObject(index) ?: continue
        tuneInStation(row)?.let(result::add)
    }
    return result
}

private fun tuneInStation(row: JSONObject): RadioStation? {
    val guideId = tuneInText(row.opt("guide_id"))
    if (!guideId.startsWith("s", ignoreCase = true)) return null
    val item = tuneInText(row.opt("item")).lowercase(Locale.ROOT)
    val type = tuneInText(row.opt("type")).lowercase(Locale.ROOT)
    if (item != "station" && type != "audio") return null
    val name =
        tuneInText(row.opt("text")).ifBlank { tuneInText(row.opt("name")) }
    if (name.isEmpty()) return null
    val reliability = tuneInNumber(row.opt("reliability"))
    return RadioStation(
        uuid = "tunein:$guideId",
        name = name.take(200),
        urlResolved = tuneInEndpoint(row, guideId),
        homepage = tuneInHomepage(row),
        favicon = tuneInImage(row.opt("image")),
        tags = tuneInText(row.opt("subtext")),
        countryCode = "",
        language = "",
        codec = tuneInText(row.opt("formats")),
        bitrate = tuneInNumber(row.opt("bitrate")),
        hls = false,
        lastCheckOk = reliability >= TUNEIN_RELIABILITY_THRESHOLD,
        sslError = false,
        clickCount = 0,
        votes = 0,
        source = RADIO_SOURCE_TUNEIN,
    )
}

private fun tuneInEndpoint(row: JSONObject, guideId: String): String {
    val raw = tuneInText(row.opt("URL")).ifBlank { tuneInText(row.opt("url")) }
    val fallback = "https://opml.radiotime.com/Tune.ashx?id=$guideId"
    return when {
        raw.isEmpty() -> fallback
        raw.startsWith("//") -> "https:$raw"
        raw.startsWith("http://", ignoreCase = true) && isTuneInHost(raw) ->
            "https://" + raw.substring("http://".length)
        else -> raw
    }
}

private fun tuneInHomepage(row: JSONObject): String {
    val homepage = tuneInText(row.opt("homepage"))
    if (homepage.startsWith("https://", ignoreCase = true)) return homepage
    val url = tuneInText(row.opt("URL")).ifBlank { tuneInText(row.opt("url")) }
    return if (url.startsWith("https://", ignoreCase = true) &&
        !url.contains("Tune.ashx", ignoreCase = true)
    ) {
        url
    } else {
        ""
    }
}

private fun tuneInImage(value: Any?): String {
    val raw = tuneInText(value)
    return when {
        raw.startsWith("https://", ignoreCase = true) -> raw
        raw.startsWith("//") -> "https:$raw"
        else -> ""
    }
}

private fun tuneInGuideId(station: RadioStation): String {
    val uuid = station.uuid.trim()
    if (uuid.startsWith("tunein:", ignoreCase = true)) {
        val id = uuid.substringAfter(':').trim()
        if (id.isNotEmpty()) return id
    }
    return runCatching {
        URI(station.urlResolved.trim())
            .query
            .orEmpty()
            .split('&')
            .firstOrNull { it.startsWith("id=") }
            ?.substringAfter('=')
            .orEmpty()
    }
        .getOrDefault("")
}

private fun isTuneInHost(url: String): Boolean =
    runCatching {
        val host = URI(url).host.orEmpty().lowercase(Locale.ROOT)
        host == "radiotime.com" || host.endsWith(".radiotime.com") ||
            host == "tunein.com" || host.endsWith(".tunein.com")
    }
        .getOrDefault(false)

private fun tuneInText(value: Any?): String =
    when (value) {
        null, JSONObject.NULL -> ""
        else -> value.toString().trim().trim('\uFEFF').filterNot(Char::isISOControl)
    }

private fun tuneInNumber(value: Any?): Int {
    val parsed =
        when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull() ?: return 0
            else -> return 0
        }
    return parsed.coerceIn(0.0, Int.MAX_VALUE.toDouble()).toInt()
}
