package app.spotygram

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

const val RADIO_ENDPOINT_ORIGIN_BROWSER = "radio_browser"
const val RADIO_ENDPOINT_ORIGIN_TUNEIN = "tunein"
const val RADIO_ENDPOINT_ORIGIN_MANUAL = "manual"
const val RADIO_ENDPOINT_ORIGIN_IMPORT = "import"

/** Maximum number of stored fallback endpoints per station. */
const val RADIO_MAX_FALLBACK_ENDPOINTS = 3

/** One playable fallback stream URL for a radio station. */
data class RadioEndpoint(
    val url: String,
    val origin: String = RADIO_ENDPOINT_ORIGIN_BROWSER,
    val isManual: Boolean = false,
    val hls: Boolean = false,
    val status: RadioHealthStatus = RadioHealthStatus.UNKNOWN,
    val checkedAtMillis: Long = 0L,
    val latencyMs: Long? = null,
    val reason: String? = null,
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("url", url)
            .put("origin", origin)
            .put("isManual", isManual)
            .put("hls", hls)
            .put("status", status.name)
            .put("checkedAtMillis", checkedAtMillis)
            .put("latencyMs", latencyMs ?: JSONObject.NULL)
            .put("reason", reason ?: JSONObject.NULL)

    companion object {
        fun fromJson(row: JSONObject): RadioEndpoint? {
            val url = normalizeRadioEndpointUrl(row.text("url")) ?: return null
            val manualFlag = row.flag("isManual")
            val origin = normalizeRadioEndpointOrigin(row.text("origin"), manualFlag)
            val isManual = origin == RADIO_ENDPOINT_ORIGIN_MANUAL || manualFlag
            val status =
                when (row.text("status").uppercase(Locale.ROOT)) {
                    "HEALTHY" -> RadioHealthStatus.HEALTHY
                    "UNHEALTHY" -> RadioHealthStatus.UNHEALTHY
                    else -> RadioHealthStatus.UNKNOWN
                }
            return RadioEndpoint(
                url = url,
                origin = origin,
                isManual = isManual,
                hls = row.flag("hls") || isRadioHlsUrl(url),
                status = status,
                checkedAtMillis = row.optLong("checkedAtMillis", 0L),
                latencyMs =
                    row.opt("latencyMs")
                        .takeIf { it != null && it != JSONObject.NULL }
                        ?.let { value ->
                            when (value) {
                                is Number -> value.toLong()
                                is String -> value.trim().toLongOrNull()
                                else -> null
                            }
                        },
                reason = row.text("reason").takeIf { it.isNotEmpty() },
            )
        }

        private fun JSONObject.text(key: String): String =
            when (val value = opt(key)) {
                null, JSONObject.NULL -> ""
                else ->
                    value.toString().trim().trim('\uFEFF').filterNot(Char::isISOControl)
            }

        private fun JSONObject.flag(key: String): Boolean =
            when (val value = opt(key)) {
                is Boolean -> value
                is Number -> value.toDouble() != 0.0
                is String -> value.trim().lowercase(Locale.ROOT) in setOf("1", "true", "yes", "on")
                else -> false
            }
    }
}

/** A discovered candidate URL together with where it came from. */
data class RadioEndpointCandidate(
    val url: String,
    val origin: String = RADIO_ENDPOINT_ORIGIN_BROWSER,
)

internal fun radioEndpointOriginFor(station: RadioStation): String =
    when {
        station.isTuneIn -> RADIO_ENDPOINT_ORIGIN_TUNEIN
        station.isCustom -> RADIO_ENDPOINT_ORIGIN_IMPORT
        else -> RADIO_ENDPOINT_ORIGIN_BROWSER
    }

internal fun normalizeRadioEndpointOrigin(raw: String, isManual: Boolean = false): String {
    val value = raw.trim().lowercase(Locale.ROOT)
    if (isManual) return RADIO_ENDPOINT_ORIGIN_MANUAL
    return when (value) {
        RADIO_ENDPOINT_ORIGIN_BROWSER,
        RADIO_ENDPOINT_ORIGIN_TUNEIN,
        RADIO_ENDPOINT_ORIGIN_MANUAL,
        RADIO_ENDPOINT_ORIGIN_IMPORT -> value
        else -> RADIO_ENDPOINT_ORIGIN_BROWSER
    }
}

internal fun isRadioHlsUrl(url: String): Boolean =
    url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

/**
 * Normalizes an HTTPS stream URL for endpoint storage, or returns null when the value is
 * blank, not HTTPS, invalid, or a TuneIn `Tune.ashx` resolver placeholder.
 */
internal fun normalizeRadioEndpointUrl(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || isTuneInResolveEndpoint(value)) return null
    val normalized = RadioCustomStationStore.normalizeUrl(value) ?: return null
    if (isTuneInResolveEndpoint(normalized)) return null
    return normalized
}

internal fun radioEndpointCanonicalUrl(raw: String): String =
    normalizeRadioEndpointUrl(raw) ?: raw.trim().lowercase(Locale.ROOT)

/**
 * Pure failover selection.
 *
 * Candidates are the primary URL plus stored [fallbacks], deduplicated canonically, with
 * invalid/non-HTTPS/placeholder URLs ignored. The failed URL is never returned; null is only
 * returned when no usable candidate remains after excluding it (a sole valid fallback is
 * returned even when the primary is invalid/HTTP/placeholder). A fresh healthy candidate is
 * preferred; otherwise selection rotates to the next distinct candidate after [failedUrl],
 * skipping fresh unhealthy entries when a better option exists.
 */
fun chooseNextRadioEndpoint(
    primaryUrl: String,
    fallbacks: List<RadioEndpoint>,
    failedUrl: String,
    nowMillis: Long,
    healthyTtlMillis: Long = RadioEndpointStore.HEALTHY_TTL_MILLIS,
    failureTtlMillis: Long = RadioEndpointStore.FAILURE_TTL_MILLIS,
    primaryOrigin: String = RADIO_ENDPOINT_ORIGIN_BROWSER,
): RadioEndpoint? {
    val ordered = LinkedHashMap<String, RadioEndpoint>()
    val primaryTrimmed = primaryUrl.trim()
    val primaryNormalized = normalizeRadioEndpointUrl(primaryTrimmed)
    if (primaryNormalized != null) {
        ordered[primaryNormalized] =
            RadioEndpoint(
                url = primaryTrimmed,
                origin = normalizeRadioEndpointOrigin(primaryOrigin),
                hls = isRadioHlsUrl(primaryTrimmed),
            )
    }
    for (fallback in fallbacks) {
        val normalized = normalizeRadioEndpointUrl(fallback.url) ?: continue
        if (ordered.containsKey(normalized)) continue
        ordered[normalized] =
            fallback.copy(
                url = normalized,
                hls = fallback.hls || isRadioHlsUrl(normalized),
            )
    }
    val failedKey = radioEndpointCanonicalUrl(failedUrl)
    val keys = ordered.keys.toList()
    val available = keys.filter { it != failedKey }.mapNotNull { ordered[it] }
    if (available.isEmpty()) return null

    fun fresh(endpoint: RadioEndpoint, ttlMillis: Long): Boolean {
        val age = nowMillis - endpoint.checkedAtMillis
        return age in 0 until ttlMillis
    }

    fun isFreshHealthy(endpoint: RadioEndpoint): Boolean =
        endpoint.status == RadioHealthStatus.HEALTHY &&
            fresh(endpoint, healthyTtlMillis)

    fun isFreshUnhealthy(endpoint: RadioEndpoint): Boolean =
        endpoint.status == RadioHealthStatus.UNHEALTHY &&
            fresh(endpoint, failureTtlMillis)

    available.firstOrNull(::isFreshHealthy)?.let { return it }

    val failedIndex = keys.indexOf(failedKey)
    val start = if (failedIndex >= 0) (failedIndex + 1) % keys.size else 0
    val rotated = ArrayList<RadioEndpoint>(available.size)
    for (offset in keys.indices) {
        val key = keys[(start + offset) % keys.size]
        if (key == failedKey) continue
        ordered[key]?.let(rotated::add)
    }
    return rotated.firstOrNull { !isFreshUnhealthy(it) } ?: rotated.firstOrNull()
}

/**
 * Local-only fallback endpoint sidecar keyed by station UUID.
 *
 * Persisted as a versioned JSON envelope under [KEY] in the shared `"radio"` preferences.
 * Loading is defensive: malformed, empty or wrong-version payloads yield an empty store.
 * Candidates must be HTTPS, non-placeholder stream URLs; manual entries survive discovered
 * candidate refreshes and each station keeps at most [MAX_FALLBACKS_PER_STATION] endpoints.
 */
class RadioEndpointStore(private val prefs: Preferences? = null) {
    private val lock = Any()
    private val stations = LinkedHashMap<String, List<RadioEndpoint>>()

    init {
        loadFromPrefs()
    }

    /** Reloads persisted endpoints and returns an immutable snapshot. */
    fun load(): Map<String, List<RadioEndpoint>> {
        loadFromPrefs()
        return all()
    }

    /** Immutable snapshot of every station's fallback endpoints. */
    fun all(): Map<String, List<RadioEndpoint>> =
        synchronized(lock) {
            val snapshot = LinkedHashMap<String, List<RadioEndpoint>>()
            for ((uuid, endpoints) in stations) snapshot[uuid] = endpoints.toList()
            snapshot
        }

    fun fallbacks(uuid: String): List<RadioEndpoint> {
        val id = uuid.trim()
        if (id.isEmpty()) return emptyList()
        return synchronized(lock) { stations[id]?.toList().orEmpty() }
    }

    /**
     * Merges discovered [candidates] for [uuid], excluding the primary URL. Manual entries
     * and existing endpoint status are preserved; new candidates fill remaining slots up to
     * the station cap. Returns true when a persisted change occurred.
     */
    fun syncDiscoveredCandidates(
        uuid: String,
        primaryUrl: String,
        candidates: List<RadioEndpointCandidate>,
        nowMillis: Long,
    ): Boolean {
        val id = uuid.trim()
        if (id.isEmpty()) return false
        val primaryNormalized = normalizeRadioEndpointUrl(primaryUrl)
        val incoming =
            candidates.mapNotNull { candidate ->
                val normalized = normalizeRadioEndpointUrl(candidate.url) ?: return@mapNotNull null
                if (primaryNormalized != null && normalized == primaryNormalized) {
                    return@mapNotNull null
                }
                RadioEndpoint(
                    url = normalized,
                    origin = normalizeRadioEndpointOrigin(candidate.origin),
                    isManual = false,
                    hls = isRadioHlsUrl(normalized),
                    status = RadioHealthStatus.UNKNOWN,
                    checkedAtMillis = nowMillis,
                )
            }
        synchronized(lock) {
            val existing = stations[id].orEmpty()
            val result = ArrayList<RadioEndpoint>(RADIO_MAX_FALLBACK_ENDPOINTS)
            val seen = HashSet<String>()
            for (endpoint in existing) {
                val normalized = normalizeRadioEndpointUrl(endpoint.url) ?: continue
                if (primaryNormalized != null && normalized == primaryNormalized) continue
                if (!seen.add(normalized)) continue
                if (result.size >= RADIO_MAX_FALLBACK_ENDPOINTS) break
                result +=
                    endpoint.copy(
                        url = normalized,
                        hls = endpoint.hls || isRadioHlsUrl(normalized),
                    )
            }
            for (candidate in incoming) {
                if (result.size >= RADIO_MAX_FALLBACK_ENDPOINTS) break
                if (seen.contains(candidate.url)) continue
                seen += candidate.url
                result += candidate
            }
            if (result == existing) return false
            if (result.isEmpty()) {
                if (stations.remove(id) == null) return false
            } else {
                if (!stations.containsKey(id) && stations.size >= MAX_STATIONS) return false
                stations[id] = result
            }
            persistLocked()
            return true
        }
    }

    /** Adds or promotes a manual fallback. Returns false when invalid or at a cap. */
    fun addManualFallback(
        uuid: String,
        primaryUrl: String,
        url: String,
        nowMillis: Long,
    ): Boolean {
        val id = uuid.trim()
        if (id.isEmpty()) return false
        val normalized = normalizeRadioEndpointUrl(url) ?: return false
        val primaryNormalized = normalizeRadioEndpointUrl(primaryUrl)
        if (primaryNormalized != null && normalized == primaryNormalized) return false
        synchronized(lock) {
            val existing = stations[id].orEmpty()
            val index = existing.indexOfFirst { it.url == normalized }
            if (index >= 0) {
                val current = existing[index]
                if (current.isManual && current.origin == RADIO_ENDPOINT_ORIGIN_MANUAL) {
                    return true
                }
                val updated = existing.toMutableList()
                updated[index] =
                    current.copy(
                        origin = RADIO_ENDPOINT_ORIGIN_MANUAL,
                        isManual = true,
                        hls = current.hls || isRadioHlsUrl(normalized),
                    )
                stations[id] = updated
                persistLocked()
                return true
            }
            if (existing.size >= RADIO_MAX_FALLBACK_ENDPOINTS) return false
            if (!stations.containsKey(id) && stations.size >= MAX_STATIONS) return false
            val updated =
                existing +
                    RadioEndpoint(
                        url = normalized,
                        origin = RADIO_ENDPOINT_ORIGIN_MANUAL,
                        isManual = true,
                        hls = isRadioHlsUrl(normalized),
                        status = RadioHealthStatus.UNKNOWN,
                        checkedAtMillis = nowMillis,
                    )
            stations[id] = updated
            persistLocked()
            return true
        }
    }

    fun removeFallback(uuid: String, url: String): Boolean {
        val id = uuid.trim()
        val normalized = normalizeRadioEndpointUrl(url) ?: return false
        synchronized(lock) {
            val existing = stations[id] ?: return false
            val updated = existing.filterNot { it.url == normalized }
            if (updated.size == existing.size) return false
            if (updated.isEmpty()) {
                stations.remove(id)
            } else {
                stations[id] = updated
            }
            persistLocked()
            return true
        }
    }

    fun updateEndpointStatus(
        uuid: String,
        url: String,
        status: RadioHealthStatus,
        checkedAtMillis: Long,
        latencyMs: Long? = null,
        reason: String? = null,
    ): Boolean {
        val id = uuid.trim()
        val normalized = normalizeRadioEndpointUrl(url) ?: return false
        synchronized(lock) {
            val existing = stations[id] ?: return false
            val index = existing.indexOfFirst { it.url == normalized }
            if (index < 0) return false
            val updated = existing.toMutableList()
            updated[index] =
                updated[index].copy(
                    status = status,
                    checkedAtMillis = checkedAtMillis,
                    latencyMs = latencyMs,
                    reason = reason,
                )
            stations[id] = updated
            persistLocked()
            return true
        }
    }

    private fun loadFromPrefs() {
        val parsed = LinkedHashMap<String, List<RadioEndpoint>>()
        val preferences = prefs
        if (preferences != null) {
            val raw = runCatching { preferences.getString(KEY, null) }.getOrNull()
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val envelope = JSONObject(raw)
                    if (envelope.optInt("version", 0) != VERSION) return@runCatching
                    val array = envelope.optJSONArray("stations") ?: return@runCatching
                    for (index in 0 until array.length()) {
                        if (parsed.size >= MAX_STATIONS) break
                        val row = array.optJSONObject(index) ?: continue
                        val uuid = row.optString("uuid").trim()
                        if (uuid.isEmpty()) continue
                        val endpointArray = row.optJSONArray("endpoints") ?: continue
                        val endpoints = ArrayList<RadioEndpoint>(RADIO_MAX_FALLBACK_ENDPOINTS)
                        val seen = HashSet<String>()
                        for (i in 0 until endpointArray.length()) {
                            if (endpoints.size >= RADIO_MAX_FALLBACK_ENDPOINTS) break
                            val endpoint =
                                endpointArray.optJSONObject(i)?.let(RadioEndpoint::fromJson)
                                    ?: continue
                            if (!seen.add(endpoint.url)) continue
                            endpoints += endpoint
                        }
                        if (endpoints.isNotEmpty()) parsed.putIfAbsent(uuid, endpoints)
                    }
                }
            }
        }
        synchronized(lock) {
            stations.clear()
            stations.putAll(parsed)
        }
    }

    private fun persistLocked() {
        val preferences = prefs ?: return
        val array =
            JSONArray().apply {
                for ((uuid, endpoints) in stations) {
                    if (length() >= MAX_STATIONS) break
                    put(
                        JSONObject()
                            .put("uuid", uuid)
                            .put(
                                "endpoints",
                                JSONArray().apply {
                                    for (endpoint in endpoints.take(RADIO_MAX_FALLBACK_ENDPOINTS)) {
                                        put(endpoint.toJson())
                                    }
                                },
                            )
                    )
                }
            }
        val payload = JSONObject().put("version", VERSION).put("stations", array).toString()
        runCatching { preferences.edit().putString(KEY, payload).apply() }
    }

    companion object {
        const val KEY = "radio_endpoints_v1"
        const val VERSION = 1
        const val MAX_FALLBACKS_PER_STATION = RADIO_MAX_FALLBACK_ENDPOINTS
        const val MAX_STATIONS = 500
        const val HEALTHY_TTL_MILLIS = RadioHealthStore.SUCCESS_TTL_MILLIS
        const val FAILURE_TTL_MILLIS = RadioHealthStore.FAILURE_TTL_MILLIS
    }
}
