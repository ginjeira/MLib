package app.spotygram

import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Known playability of a station source as observed by [RadioProbe]. */
enum class RadioHealthStatus {
    UNKNOWN,
    HEALTHY,
    UNHEALTHY,
}

/** A cached probe result. [url] ties the entry to the resolved stream URL. */
data class RadioHealth(
    val status: RadioHealthStatus = RadioHealthStatus.UNKNOWN,
    val url: String = "",
    val checkedAtMillis: Long = 0L,
    val reason: String = "",
) {
    val isHealthy: Boolean
        get() = status == RadioHealthStatus.HEALTHY

    val isUnhealthy: Boolean
        get() = status == RadioHealthStatus.UNHEALTHY
}

data class RadioProbeRequest(
    val url: String,
    val method: String,
    val range: String? = null,
)

data class RadioProbeResponse(
    val statusCode: Int,
    val contentType: String = "",
    val finalUrl: String = "",
)

/** Test seam for [RadioProbe]. Implementations must not download the stream body. */
interface RadioProbeTransport {
    fun execute(request: RadioProbeRequest): RadioProbeResponse
}

/** [HttpURLConnection] probe transport with timeouts, redirects and no body download. */
class HttpRadioProbeTransport : RadioProbeTransport {
    override fun execute(request: RadioProbeRequest): RadioProbeResponse {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = RadioProbe.RADIO_PROBE_TIMEOUT_MILLIS
            connection.readTimeout = RadioProbe.RADIO_PROBE_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = true
            connection.requestMethod = request.method
            connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
            // Do not request ICY metadata here: plain HttpURLConnection cannot parse ICY
            // status lines; Media3 handles ICY for playback.
            if (request.range != null) {
                connection.setRequestProperty("Range", request.range)
            }
            val status = connection.responseCode
            RadioProbeResponse(
                statusCode = status,
                contentType = connection.contentType.orEmpty(),
                finalUrl = connection.url?.toString().orEmpty(),
            )
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * Best-effort stream health probe.
 *
 * A `HEAD` request is attempted first; unsupported methods, blank content types, and HEAD
 * answers whose content type is not an accepted audio/HLS type fall back to a `GET` with
 * `Range: bytes=0-1`. Redirects are followed by the transport and the body is never read.
 * A `GET` may also prove a generic `application/octet-stream` stream; HTML is always
 * rejected.
 */
class RadioProbe(
    private val transport: RadioProbeTransport = HttpRadioProbeTransport(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    fun probe(rawUrl: String): RadioHealth {
        val url = rawUrl.trim()
        val checkedAt = nowMillis()
        if (!url.startsWith("https://", ignoreCase = true)) {
            return RadioHealth(RadioHealthStatus.UNHEALTHY, url, checkedAt, REASON_HTTPS)
        }
        var headError: Throwable? = null
        val head =
            try {
                transport.execute(RadioProbeRequest(url, "HEAD"))
            } catch (error: Exception) {
                headError = error
                null
            }
        val needsGet =
            head == null ||
                head.statusCode in FALLBACK_STATUSES ||
                head.contentType.isBlank() ||
                headNeedsGet(head, url)
        if (needsGet) {
            var getError: Throwable? = null
            val get =
                try {
                    transport.execute(RadioProbeRequest(url, "GET", RANGE_HEADER))
                } catch (error: Exception) {
                    getError = error
                    null
                }
            val response = get ?: head
            if (response == null) {
                val error = getError ?: headError
                val reason =
                    if (error is SocketTimeoutException) REASON_TIMEOUT else REASON_UNAVAILABLE
                return failure(url, checkedAt, reason)
            }
            return classify(response, url, checkedAt, allowOctetStream = get != null)
        }
        return classify(head, url, checkedAt, allowOctetStream = false)
    }

    /**
     * HEAD can report a generic content type for a valid stream. Retry with a ranged GET
     * unless HEAD already proves an audio type or an HLS path.
     */
    private fun headNeedsGet(head: RadioProbeResponse, originalUrl: String): Boolean {
        if (head.statusCode !in 200..399) return false
        val finalUrl = head.finalUrl.trim().ifBlank { originalUrl }
        val path = finalUrl.substringBefore('?')
        if (path.endsWith(".m3u8", ignoreCase = true)) return false
        return !isAcceptedStreamType(contentType(head.contentType))
    }

    private fun classify(
        response: RadioProbeResponse,
        originalUrl: String,
        checkedAt: Long,
        allowOctetStream: Boolean,
    ): RadioHealth {
        val status = response.statusCode
        if (status !in 200..399) {
            return failure(originalUrl, checkedAt, REASON_STATUS)
        }
        val finalUrl = response.finalUrl.trim().ifBlank { originalUrl }
        if (finalUrl.startsWith("http://", ignoreCase = true)) {
            return failure(originalUrl, checkedAt, REASON_HTTPS)
        }
        val type = contentType(response.contentType)
        val hlsPath = finalUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
        if (type in HTML_CONTENT_TYPES) {
            return failure(originalUrl, checkedAt, REASON_CONTENT_TYPE)
        }
        if (
            hlsPath ||
                isAcceptedStreamType(type) ||
                (allowOctetStream && type == APPLICATION_OCTET_STREAM)
        ) {
            return RadioHealth(RadioHealthStatus.HEALTHY, originalUrl, checkedAt)
        }
        return failure(originalUrl, checkedAt, REASON_CONTENT_TYPE)
    }

    private fun isAcceptedStreamType(type: String): Boolean =
        type.startsWith("audio/") || type in STREAM_APPLICATION_CONTENT_TYPES

    private fun failure(url: String, checkedAt: Long, reason: String) =
        RadioHealth(RadioHealthStatus.UNHEALTHY, url, checkedAt, reason)

    private fun contentType(raw: String): String =
        raw.substringBefore(';').trim().lowercase(Locale.ROOT)

    companion object {
        const val RADIO_PROBE_TIMEOUT_MILLIS = 4_000
        const val RANGE_HEADER = "bytes=0-1"

        val FALLBACK_STATUSES: Set<Int> = setOf(400, 403, 405, 501)

        const val APPLICATION_OCTET_STREAM = "application/octet-stream"

        /**
         * Non-audio application stream types accepted on their own. Any MIME type starting
         * with `audio/` is accepted as well; `application/octet-stream` only after a ranged
         * GET.
         */
        private val STREAM_APPLICATION_CONTENT_TYPES: Set<String> =
            setOf(
                "application/ogg",
                "application/vnd.apple.mpegurl",
                "application/x-mpegurl",
            )

        val AUDIO_CONTENT_TYPES: Set<String> =
            setOf(
                "audio/mpeg",
                "audio/aac",
                "audio/aacp",
                "audio/mp4",
                "audio/flac",
                "audio/x-aac",
                "audio/x-m4a",
                "audio/ogg",
                "audio/mpegurl",
                "application/ogg",
                "application/vnd.apple.mpegurl",
                "application/x-mpegurl",
                "audio/x-mpegurl",
            )

        val HTML_CONTENT_TYPES: Set<String> =
            setOf(
                "text/html",
                "application/xhtml+xml",
            )

        internal const val REASON_HTTPS = "https"
        internal const val REASON_STATUS = "status"
        internal const val REASON_CONTENT_TYPE = "content-type"
        internal const val REASON_TIMEOUT = "timeout"
        internal const val REASON_UNAVAILABLE = "unavailable"
    }
}

/**
 * Per-station health cache with success/failure TTLs. In-memory by default; when [prefs] is
 * supplied entries are also persisted as a bounded JSON envelope. An entry only matches when
 * the resolved URL is unchanged, so a refreshed station URL is re-probed.
 */
class RadioHealthStore(
    private val prefs: Preferences? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, RadioHealth>()

    internal var successTtlMillis: Long = SUCCESS_TTL_MILLIS
    internal var failureTtlMillis: Long = FAILURE_TTL_MILLIS

    init {
        load()
    }

    /** Returns the cached entry when it has not expired and still matches [url]. */
    fun get(key: String, url: String): RadioHealth? {
        val id = key.trim()
        if (id.isEmpty()) return null
        val normalizedUrl = url.trim()
        synchronized(lock) {
            val health = entries[id] ?: return null
            if (normalizedUrl.isNotEmpty() && health.url.trim() != normalizedUrl) return null
            val ttl =
                when (health.status) {
                    RadioHealthStatus.HEALTHY -> successTtlMillis
                    RadioHealthStatus.UNHEALTHY -> failureTtlMillis
                    RadioHealthStatus.UNKNOWN -> return null
                }
            val age = nowMillis() - health.checkedAtMillis
            if (age < 0L || age >= ttl) return null
            return health
        }
    }

    fun status(key: String, url: String): RadioHealthStatus =
        get(key, url)?.status ?: RadioHealthStatus.UNKNOWN

    fun record(key: String, health: RadioHealth) {
        val id = key.trim()
        if (id.isEmpty() || health.status == RadioHealthStatus.UNKNOWN) return
        synchronized(lock) {
            entries.remove(id)
            entries[id] = health
            while (entries.size > MAX_ENTRIES) {
                val oldest = entries.keys.firstOrNull() ?: break
                entries.remove(oldest)
            }
            persistLocked()
        }
    }

    /** Snapshot used to seed the UI after a process restart. */
    fun all(): Map<String, RadioHealth> =
        synchronized(lock) { LinkedHashMap(entries) }

    private fun load() {
        val preferences = prefs ?: return
        val raw = runCatching { preferences.getString(KEY, null) }.getOrNull()
        if (raw.isNullOrBlank()) return
        runCatching {
            val envelope = JSONObject(raw)
            if (envelope.optInt("version", 0) != VERSION) return
            val array = envelope.optJSONArray("entries") ?: return
            synchronized(lock) {
                for (index in 0 until array.length()) {
                    val row = array.optJSONObject(index) ?: continue
                    val key = row.optString("key").trim()
                    val status =
                        when (row.optString("status").uppercase(Locale.ROOT)) {
                            "HEALTHY" -> RadioHealthStatus.HEALTHY
                            "UNHEALTHY" -> RadioHealthStatus.UNHEALTHY
                            else -> continue
                        }
                    if (key.isEmpty()) continue
                    entries[key] =
                        RadioHealth(
                            status = status,
                            url = row.optString("url").trim(),
                            checkedAtMillis = row.optLong("checkedAt", 0L),
                            reason = row.optString("reason"),
                        )
                }
            }
        }
    }

    private fun persistLocked() {
        val preferences = prefs ?: return
        val array =
            JSONArray().apply {
                for ((key, health) in entries) {
                    put(
                        JSONObject()
                            .put("key", key)
                            .put("url", health.url)
                            .put("status", health.status.name)
                            .put("checkedAt", health.checkedAtMillis)
                            .put("reason", health.reason)
                    )
                }
            }
        val payload = JSONObject().put("version", VERSION).put("entries", array).toString()
        runCatching { preferences.edit().putString(KEY, payload).commit() }
    }

    companion object {
        const val KEY = "radio_health"
        const val VERSION = 1
        const val MAX_ENTRIES = 500
        const val SUCCESS_TTL_MILLIS = 24 * 60 * 60 * 1000L
        const val FAILURE_TTL_MILLIS = 15 * 60 * 1000L
    }
}

/** Cache key scoped by station source and stable id. */
internal fun radioHealthKey(source: String, uuid: String): String {
    val safeSource = normalizeRadioSource(source)
    return "$safeSource:${uuid.trim()}"
}

internal fun RadioStation.healthKey(): String = radioHealthKey(source, uuid)

const val RADIO_SOURCE_BROWSER = "radio_browser"
const val RADIO_SOURCE_TUNEIN = "tunein"
const val RADIO_SOURCE_CUSTOM = "custom"

private const val RADIO_SOURCE_LEGACY_BROWSER = "browser"

/**
 * Normalizes persisted source labels. Older snapshots stored Radio Browser stations as
 * `browser`; they now use [RADIO_SOURCE_BROWSER] while keeping the same UUID.
 */
internal fun normalizeRadioSource(raw: String): String =
    when (val value = raw.trim()) {
        "", RADIO_SOURCE_LEGACY_BROWSER -> RADIO_SOURCE_BROWSER
        else -> value
    }
