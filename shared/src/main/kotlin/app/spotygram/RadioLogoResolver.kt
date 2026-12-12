package app.spotygram

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Max characters accepted for a single logo URL (matches the artwork loader cap). */
private const val MAX_RADIO_LOGO_URI_CHARS = 4 * 1024

private const val RADIO_LOGO_STORE_KEY = "radio_logos_v1"
private const val RADIO_LOGO_STORE_VERSION = 1
private const val RADIO_LOGO_STORE_MAX_ENTRIES = 512
private const val RADIO_LOGO_POSITIVE_TTL_MILLIS = 30L * 24 * 60 * 60 * 1000
private const val RADIO_LOGO_NEGATIVE_TTL_MILLIS = 6L * 60 * 60 * 1000
private const val RADIO_LOGO_DIRECTORY_TTL_MILLIS = 24L * 60 * 60 * 1000
private const val RADIO_LOGO_DIRECTORY_RETRY_MILLIS = 5L * 60 * 1000
private const val RADIO_LOGO_HTML_CANDIDATE_LIMIT = 8

private const val RADIO_LOGO_DIRECTORY_URL =
    "https://jcorporation.github.io/webradiodb/db/index/webradios.min.json"
private const val RADIO_LOGO_WEBRADIODB_PICS =
    "https://jcorporation.github.io/webradiodb/db/pics/"

private const val RADIO_LOGO_DIRECTORY_MAX_BYTES = 1024 * 1024
private const val RADIO_LOGO_PAGE_MAX_BYTES = 512 * 1024
private const val RADIO_LOGO_CONNECT_TIMEOUT_MILLIS = 8_000
private const val RADIO_LOGO_READ_TIMEOUT_MILLIS = 8_000
private const val RADIO_LOGO_IMAGE_TIMEOUT_MILLIS = 5_000

private val RADIO_LOGO_STREAM_SCHEME = Regex("^[a-z][a-z0-9+.-]*://")
private val RADIO_LOGO_STREAM_EXTENSIONS =
    listOf(".m3u8", ".mp3", ".aac", ".m3u", ".pls", ".ogg", ".opus")
private val RADIO_LOGO_IMAGE_EXTENSIONS =
    listOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg", ".ico", ".avif", ".bmp")

/** Process-wide lookup of resolved station logos, keyed by station UUID. */
object RadioLogoRegistry {
    private val current = MutableStateFlow<Map<String, String>>(emptyMap())

    val logos: StateFlow<Map<String, String>> = current.asStateFlow()

    fun get(stationUuid: String): String? {
        val uuid = stationUuid.trim()
        if (uuid.isEmpty()) return null
        return normalizedRadioLogoUrl(current.value[uuid])
    }

    fun put(stationUuid: String, url: String) {
        val uuid = stationUuid.trim()
        if (uuid.isEmpty()) return
        val logo = normalizedRadioLogoUrl(url) ?: return
        current.update { it + (uuid to logo) }
    }

    fun putAll(entries: Map<String, String>) {
        val accepted =
            entries.entries.mapNotNull { (uuid, url) ->
                val id = uuid.trim()
                val logo = normalizedRadioLogoUrl(url) ?: return@mapNotNull null
                if (id.isEmpty()) null else id to logo
            }
        if (accepted.isEmpty()) return
        current.update { it + accepted }
    }

    fun clear() {
        current.update { emptyMap() }
    }
}

/**
 * Persistent logo cache. Entries are stored as a versioned JSON envelope and only unexpired
 * HTTPS/data URLs are returned. Expired rows are pruned whenever the store is written.
 */
class RadioLogoStore(
    private val prefs: Preferences? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val url: String, val expiresAt: Long)

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()

    init {
        load()
    }

    /** Copies every unexpired entry into [RadioLogoRegistry]. */
    fun loadIntoRegistry() {
        val snapshot =
            synchronized(lock) {
                pruneExpiredLocked(nowMillis())
                LinkedHashMap(entries)
            }
        if (snapshot.isEmpty()) return
        RadioLogoRegistry.putAll(snapshot.mapValues { it.value.url })
    }

    /** Returns the stored logo only when it is unexpired and still a supported URL. */
    fun get(stationUuid: String): String? {
        val uuid = stationUuid.trim()
        if (uuid.isEmpty()) return null
        val now = nowMillis()
        synchronized(lock) {
            val entry = entries[uuid] ?: return null
            if (entry.expiresAt <= now) {
                entries.remove(uuid)
                return null
            }
            return normalizedRadioLogoUrl(entry.url)
        }
    }

    /** Stores [url] for 30 days, pruning expired and overflowing entries first. */
    fun put(stationUuid: String, url: String) {
        val uuid = stationUuid.trim()
        if (uuid.isEmpty()) return
        val logo = normalizedRadioLogoUrl(url) ?: return
        val now = nowMillis()
        synchronized(lock) {
            pruneExpiredLocked(now)
            entries.remove(uuid)
            entries[uuid] = Entry(logo, now + RADIO_LOGO_POSITIVE_TTL_MILLIS)
            while (entries.size > RADIO_LOGO_STORE_MAX_ENTRIES) {
                val oldest = entries.keys.firstOrNull() ?: break
                entries.remove(oldest)
            }
            persistLocked()
        }
    }

    private fun load() {
        val preferences = prefs ?: return
        val raw = runCatching { preferences.getString(RADIO_LOGO_STORE_KEY, null) }.getOrNull()
        if (raw.isNullOrBlank()) return
        runCatching {
            val envelope = JSONObject(raw)
            if (envelope.optInt("version", 0) != RADIO_LOGO_STORE_VERSION) return
            val logos = envelope.optJSONObject("logos") ?: return
            val keys = logos.keys()
            synchronized(lock) {
                while (keys.hasNext()) {
                    val uuid = keys.next().trim()
                    if (uuid.isEmpty()) continue
                    val row = logos.optJSONObject(uuid) ?: continue
                    val url = normalizedRadioLogoUrl(row.optString("url")) ?: continue
                    val expiresAt = row.optLong("expiresAt", 0L)
                    if (expiresAt <= 0L) continue
                    entries[uuid] = Entry(url, expiresAt)
                }
            }
        }
    }

    private fun pruneExpiredLocked(now: Long) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.expiresAt <= now) iterator.remove()
        }
    }

    private fun persistLocked() {
        val preferences = prefs ?: return
        val logos = JSONObject()
        for ((uuid, entry) in entries) {
            logos.put(
                uuid,
                JSONObject().put("url", entry.url).put("expiresAt", entry.expiresAt),
            )
        }
        val payload =
            JSONObject()
                .put("version", RADIO_LOGO_STORE_VERSION)
                .put("logos", logos)
                .toString()
        runCatching { preferences.edit().putString(RADIO_LOGO_STORE_KEY, payload).commit() }
    }

    companion object {
        const val KEY = RADIO_LOGO_STORE_KEY
        const val VERSION = RADIO_LOGO_STORE_VERSION
        const val MAX_ENTRIES = RADIO_LOGO_STORE_MAX_ENTRIES
        const val POSITIVE_TTL_MILLIS = RADIO_LOGO_POSITIVE_TTL_MILLIS
        const val NEGATIVE_TTL_MILLIS = RADIO_LOGO_NEGATIVE_TTL_MILLIS
    }
}

internal data class RadioLogoPage(val url: String, val html: String)

internal class RadioLogoDirectory(
    val byStream: Map<String, String>,
    val byBrand: Map<String, String>,
)

interface RadioLogoResolver {
    suspend fun resolve(station: RadioStation): String?
}

/**
 * Generic station-logo resolver.
 *
 * Order: station favicon, webradiodb directory (stream then brand), homepage metadata, and the
 * host `/favicon.ico` fallback. Verified [radioStationLogo] overrides are applied by
 * [RadioStation.logoUrl] only when this resolver has nothing cached. Network failures and
 * malformed payloads never escape [resolve].
 */
class DefaultRadioLogoResolver internal constructor(
    private val store: RadioLogoStore? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val pageFetcher: suspend (String) -> RadioLogoPage? = {
        defaultRadioLogoPageFetch(it)
    },
    private val imageProbe: suspend (String) -> Boolean = {
        defaultRadioLogoImageProbe(it)
    },
    private val directoryLoader: suspend () -> RadioLogoDirectory? = {
        defaultRadioLogoDirectoryFetch()
    },
    private val sleep: suspend (Long) -> Unit = { if (it > 0) kotlinx.coroutines.delay(it) },
    private val minIntervalMillis: Long = 250L,
    private val negativeTtlMillis: Long = RADIO_LOGO_NEGATIVE_TTL_MILLIS,
) : RadioLogoResolver {
    private val negativeLock = Any()
    private val negativeUntil = mutableMapOf<String, Long>()

    private val directoryMutex = Mutex()
    private var directory: RadioLogoDirectory? = null
    private var directoryLoadedAt = 0L
    private var directoryRetryAt = 0L

    private val probeMutex = Mutex()
    private var nextProbeAt = 0L

    override suspend fun resolve(station: RadioStation): String? {
        val uuid = station.uuid.trim()
        if (uuid.isEmpty()) return null

        RadioLogoRegistry.get(uuid)?.let { return it }
        store?.get(uuid)?.let { cached ->
            RadioLogoRegistry.put(uuid, cached)
            return cached
        }
        if (isNegative(uuid)) return null

        val probed = LinkedHashSet<String>()
        val faviconFallback = radioLogoFaviconFallback(station)

        suspend fun probeOnce(candidate: String?): String? {
            val url = normalizedRadioLogoUrl(candidate) ?: return null
            if (!probed.add(url)) return null
            return if (probeImage(url)) url else null
        }

        if (station.favicon.isNotBlank()) {
            val favicon =
                normalizedRadioFavicon(station.favicon, station.homepage, station.urlResolved)
            if (faviconFallback == null || !favicon.equals(faviconFallback, ignoreCase = true)) {
                probeOnce(favicon)?.let { return remember(station, it) }
            }
        }

        val directory = loadDirectory()
        val streamKey = radioLogoStreamKey(station.urlResolved)
        val brandKey = radioLogoBrandKey(station.name)
        if (directory != null) {
            if (streamKey.isNotEmpty()) {
                probeOnce(directory.byStream[streamKey])?.let { return remember(station, it) }
            }
            if (brandKey.isNotEmpty()) {
                probeOnce(directory.byBrand[brandKey])?.let { return remember(station, it) }
            }
        }

        val homepage = radioLogoHomepageUrl(station)
        if (homepage != null) {
            val page = attempt { pageFetcher(homepage) }
            if (page != null) {
                val candidates =
                    runCatching { radioLogoCandidatesFromHtml(page.html, page.url) }
                        .getOrDefault(emptyList())
                for (candidate in candidates.take(RADIO_LOGO_HTML_CANDIDATE_LIMIT)) {
                    probeOnce(candidate)?.let { return remember(station, it) }
                }
            }
        }

        probeOnce(faviconFallback)?.let { return remember(station, it) }

        // A directory miss is only a genuine miss after the directory loaded successfully.
        // While it is unavailable, the station depends on it but the failure is transient, so
        // leave the negative cache untouched and let a later request retry.
        if (directory == null && (streamKey.isNotEmpty() || brandKey.isNotEmpty())) {
            return null
        }

        markNegative(uuid)
        return null
    }

    private suspend fun remember(station: RadioStation, url: String): String {
        val logo = normalizedRadioLogoUrl(url) ?: url
        store?.put(station.uuid, logo)
        RadioLogoRegistry.put(station.uuid, logo)
        clearNegative(station.uuid)
        return logo
    }

    private suspend fun probeImage(url: String): Boolean =
        probeMutex.withLock {
            val now = nowMillis()
            val wait = (nextProbeAt - now).coerceAtLeast(0L)
            if (wait > 0L) {
                attempt { sleep(wait) }
            }
            nextProbeAt = nowMillis() + minIntervalMillis.coerceAtLeast(0L)
            attempt { imageProbe(url) } ?: false
        }

    private suspend fun loadDirectory(): RadioLogoDirectory? {
        val now = nowMillis()
        val cached = directory
        if (cached != null && now - directoryLoadedAt < RADIO_LOGO_DIRECTORY_TTL_MILLIS) {
            return cached
        }
        if (cached == null && now < directoryRetryAt) return null
        return directoryMutex.withLock {
            val checkedAt = nowMillis()
            val current = directory
            if (current != null && checkedAt - directoryLoadedAt < RADIO_LOGO_DIRECTORY_TTL_MILLIS) {
                return@withLock current
            }
            if (current == null && checkedAt < directoryRetryAt) {
                return@withLock null
            }
            val loaded = attempt { directoryLoader() }
            directory = loaded
            if (loaded != null) {
                directoryLoadedAt = checkedAt
                directoryRetryAt = 0L
            } else {
                directoryRetryAt = checkedAt + RADIO_LOGO_DIRECTORY_RETRY_MILLIS
            }
            loaded
        }
    }

    private fun isNegative(uuid: String): Boolean =
        synchronized(negativeLock) {
            val until = negativeUntil[uuid] ?: return false
            if (nowMillis() >= until) {
                negativeUntil.remove(uuid)
                false
            } else {
                true
            }
        }

    private fun markNegative(uuid: String) {
        synchronized(negativeLock) {
            negativeUntil[uuid] = nowMillis() + negativeTtlMillis.coerceAtLeast(0L)
        }
    }

    private fun clearNegative(uuid: String) {
        synchronized(negativeLock) { negativeUntil.remove(uuid) }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
}

/** Lowercase host+path stream identity with scheme, query, `www.` and one codec suffix removed. */
internal fun radioLogoStreamKey(value: String?): String {
    var key = value?.trim().orEmpty().lowercase(Locale.ROOT)
    if (key.isEmpty()) return ""
    key = key.substringBefore('#').substringBefore('?').trim()
    key = key.replaceFirst(RADIO_LOGO_STREAM_SCHEME, "")
    if (key.startsWith("www.")) key = key.substring(4)
    key = key.trimEnd('/')
    val suffix = RADIO_LOGO_STREAM_EXTENSIONS.firstOrNull { key.endsWith(it) }
    if (suffix != null) key = key.dropLast(suffix.length)
    return key.trimEnd('/')
}

/** Lowercase brand key derived from the station display name. */
internal fun radioLogoBrandKey(name: String): String = normalizedStationBrand(name)

/**
 * Extracts ordered logo candidates from a station homepage.
 *
 * Priority is JSON-LD `logo`/`image`, `og:image:secure_url`, `og:image`, `twitter:image`,
 * `apple-touch-icon`, then `icon`. Values are entity-decoded, resolved against [baseUrl],
 * upgraded to HTTPS and deduplicated.
 */
internal fun radioLogoCandidatesFromHtml(html: String, baseUrl: String): List<String> {
    if (html.isBlank()) return emptyList()
    val ordered = mutableListOf<String>()

    ordered += jsonLdLogoReferences(html)

    val secureImages = mutableListOf<String>()
    val openGraphImages = mutableListOf<String>()
    val twitterImages = mutableListOf<String>()
    for (tag in RADIO_LOGO_META_TAG.findAll(html)) {
        val attributes = parseHtmlAttributes(tag.value)
        val key =
            (attributes["property"] ?: attributes["name"] ?: attributes["itemprop"])
                .orEmpty()
                .trim()
                .lowercase(Locale.ROOT)
        val content = attributes["content"] ?: continue
        when (key) {
            "og:image:secure_url" -> secureImages += content
            "og:image" -> openGraphImages += content
            "twitter:image", "twitter:image:src" -> twitterImages += content
        }
    }
    ordered += secureImages
    ordered += openGraphImages
    ordered += twitterImages

    val appleIcons = mutableListOf<String>()
    val icons = mutableListOf<String>()
    for (tag in RADIO_LOGO_LINK_TAG.findAll(html)) {
        val attributes = parseHtmlAttributes(tag.value)
        val rel = attributes["rel"].orEmpty().lowercase(Locale.ROOT)
        val href = attributes["href"] ?: continue
        val tokens = rel.split(RADIO_LOGO_WHITESPACE).filter(String::isNotEmpty)
        when {
            tokens.any {
                it == "apple-touch-icon" || it == "apple-touch-icon-precomposed"
            } -> appleIcons += href
            tokens.any { it == "icon" } -> icons += href
        }
    }
    ordered += appleIcons
    ordered += icons

    val seen = LinkedHashSet<String>()
    return ordered.mapNotNull { resolveRadioLogoCandidate(it, baseUrl) }
        .filter { seen.add(it) }
}

/**
 * Parses the public webradiodb index into stream and brand lookups.
 *
 * Rows are keyed by a sanitized stream filename; each row carries `Name`, `Image` and
 * `StreamUri`. Relative image filenames are hotlinked from the project's public `pics` folder.
 */
internal fun radioLogoDirectoryFromJson(json: String): RadioLogoDirectory? {
    val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
    val byStream = LinkedHashMap<String, String>()
    val byBrandEntries = LinkedHashMap<String, BrandEntry>()
    val keys = root.keys()
    while (keys.hasNext()) {
        val row = root.optJSONObject(keys.next()) ?: continue
        val image = webRadioDbImage(row.optString("Image")) ?: continue
        val stream = row.optString("StreamUri")
        val streamKey = radioLogoStreamKey(stream)
        if (streamKey.isNotEmpty()) byStream.putIfAbsent(streamKey, image)

        val name = row.optString("Name")
        val brandKey = radioLogoBrandKey(name)
        if (brandKey.isEmpty()) continue
        val homepage =
            row.optString("Homepage").ifBlank { row.optString("HomepageUri") }.trim()
        val score =
            (if (homepage.isNotEmpty()) 2 else 0) + (if (hasWebRadioSuffix(name)) 0 else 1)
        val existing = byBrandEntries[brandKey]
        if (existing == null || score > existing.score) {
            byBrandEntries[brandKey] = BrandEntry(image, score)
        }
    }
    return RadioLogoDirectory(
        byStream = byStream,
        byBrand = byBrandEntries.mapValues { it.value.image },
    )
}

private data class BrandEntry(val image: String, val score: Int)

private fun hasWebRadioSuffix(name: String): Boolean {
    val normalized =
        java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
    return normalized.contains("webradio") ||
        normalized.contains("web radio") ||
        normalized.contains("web-radio")
}

private fun webRadioDbImage(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    if (value.contains("://") && !value.startsWith("http://", true) &&
        !value.startsWith("https://", true)
    ) {
        return null
    }
    val candidate =
        when {
            value.startsWith("https://", ignoreCase = true) -> value
            value.startsWith("http://", ignoreCase = true) -> "https://" + value.substring(7)
            value.startsWith("//") -> "https:$value"
            else -> RADIO_LOGO_WEBRADIODB_PICS + value.trimStart('/')
        }
    return normalizedRadioLogoUrl(candidate)
}

/** Fetches and parses the public webradiodb index; returns null on any failure. */
internal suspend fun defaultRadioLogoDirectoryFetch(): RadioLogoDirectory? =
    withContext(Dispatchers.IO) {
        try {
            val connection = URL(RADIO_LOGO_DIRECTORY_URL).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = RADIO_LOGO_CONNECT_TIMEOUT_MILLIS
                connection.readTimeout = RADIO_LOGO_READ_TIMEOUT_MILLIS
                connection.instanceFollowRedirects = true
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
                connection.setRequestProperty("Accept", "application/json")
                val status = connection.responseCode
                if (status !in 200..299) return@withContext null
                if (!connection.url.protocol.equals("https", ignoreCase = true)) {
                    return@withContext null
                }
                if (connection.contentLengthLong > RADIO_LOGO_DIRECTORY_MAX_BYTES) {
                    return@withContext null
                }
                val body =
                    connection.inputStream.use {
                        readBounded(it, RADIO_LOGO_DIRECTORY_MAX_BYTES).toString(Charsets.UTF_8)
                    }
                radioLogoDirectoryFromJson(body)
            } finally {
                connection.disconnect()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

/** Fetches a station homepage as text/html, following redirects only to HTTPS. */
internal suspend fun defaultRadioLogoPageFetch(url: String): RadioLogoPage? =
    withContext(Dispatchers.IO) {
        if (!url.trim().startsWith("https://", ignoreCase = true)) return@withContext null
        try {
            val connection = URL(url.trim()).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = RADIO_LOGO_CONNECT_TIMEOUT_MILLIS
                connection.readTimeout = RADIO_LOGO_READ_TIMEOUT_MILLIS
                connection.instanceFollowRedirects = true
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
                connection.setRequestProperty("Accept", "text/html")
                val status = connection.responseCode
                if (status !in 200..299) return@withContext null
                val finalUrl = connection.url?.toString().orEmpty()
                if (!finalUrl.startsWith("https://", ignoreCase = true)) return@withContext null
                val contentType =
                    connection.contentType.orEmpty()
                        .substringBefore(';')
                        .trim()
                        .lowercase(Locale.ROOT)
                if (contentType != "text/html") return@withContext null
                if (connection.contentLengthLong > RADIO_LOGO_PAGE_MAX_BYTES) {
                    return@withContext null
                }
                val html =
                    connection.inputStream.use {
                        readBounded(it, RADIO_LOGO_PAGE_MAX_BYTES).toString(Charsets.UTF_8)
                    }
                RadioLogoPage(finalUrl, html)
            } finally {
                connection.disconnect()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

/** Probes an image URL without downloading the body; data:image URIs pass locally. */
internal suspend fun defaultRadioLogoImageProbe(url: String): Boolean =
    withContext(Dispatchers.IO) {
        val value = url.trim()
        if (value.startsWith("data:image/", ignoreCase = true)) {
            return@withContext value.length <= MAX_RADIO_LOGO_URI_CHARS
        }
        if (!value.startsWith("https://", ignoreCase = true)) return@withContext false

        val head = requestRadioLogoImage(value, "HEAD", null)
        if (head != null && head.isSuccessful(200..299)) return@withContext true

        val get = requestRadioLogoImage(value, "GET", "bytes=0-1")
        get != null && get.isSuccessful(200..206)
    }

private data class RadioLogoImageProbeResponse(
    val status: Int,
    val contentType: String,
    val finalUrl: String,
    val contentLength: Long,
) {
    fun isSuccessful(range: IntRange): Boolean {
        if (status !in range) return false
        if (!finalUrl.isBlank() && !finalUrl.startsWith("https://", ignoreCase = true)) {
            return false
        }
        if (!contentType.substringBefore(';').trim().startsWith("image/", ignoreCase = true)) {
            return false
        }
        return contentLength < 0L || contentLength > 0L
    }
}

private fun requestRadioLogoImage(
    url: String,
    method: String,
    range: String?,
): RadioLogoImageProbeResponse? {
    val connection =
        try {
            URL(url).openConnection() as HttpURLConnection
        } catch (_: Exception) {
            return null
        }
    return try {
        connection.connectTimeout = RADIO_LOGO_IMAGE_TIMEOUT_MILLIS
        connection.readTimeout = RADIO_LOGO_IMAGE_TIMEOUT_MILLIS
        connection.instanceFollowRedirects = true
        connection.requestMethod = method
        connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
        connection.setRequestProperty("Accept", "image/*")
        connection.setRequestProperty("Connection", "close")
        if (range != null) connection.setRequestProperty("Range", range)
        RadioLogoImageProbeResponse(
            status = connection.responseCode,
            contentType = connection.contentType.orEmpty(),
            finalUrl = connection.url?.toString().orEmpty(),
            contentLength = connection.contentLengthLong,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    } finally {
        connection.disconnect()
    }
}

private fun radioLogoHomepageUrl(station: RadioStation): String? {
    radioLogoPageUrl(station.homepage)?.let { return it }
    val stream = radioLogoPageUrl(station.urlResolved) ?: return null
    val host =
        runCatching { URL(stream).host }.getOrNull()?.takeIf(String::isNotBlank) ?: return null
    return "https://$host/"
}

private fun radioLogoPageUrl(value: String?): String? {
    val trimmed = value?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val candidate =
        when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) ->
                "https://" + trimmed.substring(7)
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> return null
        }
    val parsed = runCatching { URL(candidate) }.getOrNull() ?: return null
    if (!parsed.protocol.equals("https", ignoreCase = true) || parsed.host.isBlank()) return null
    return candidate
}

private fun radioLogoFaviconFallback(station: RadioStation): String? {
    val host =
        radioLogoBaseHost(station.homepage) ?: radioLogoBaseHost(station.urlResolved) ?: return null
    return "https://$host/favicon.ico"
}

private fun radioLogoBaseHost(value: String?): String? {
    val trimmed = value?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val candidate =
        when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) ->
                "https://" + trimmed.substring(7)
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> return null
        }
    return runCatching { URL(candidate).host }
        .getOrNull()
        ?.takeIf(String::isNotBlank)
        ?.lowercase(Locale.ROOT)
}

internal fun normalizedRadioLogoUrl(value: String?): String? {
    val url = value?.trim().orEmpty()
    if (url.isEmpty() || url.length > MAX_RADIO_LOGO_URI_CHARS) return null
    return when {
        url.startsWith("data:image/", ignoreCase = true) -> url
        url.startsWith("https://", ignoreCase = true) -> {
            val host = url.substring(8)
            if (host.isEmpty() || host.startsWith("/")) null else url
        }
        else -> null
    }
}

private fun resolveRadioLogoCandidate(value: String, baseUrl: String): String? {
    val raw = decodeHtmlEntities(value).trim()
    if (raw.isEmpty()) return null
    val upgraded =
        when {
            raw.startsWith("data:image/", ignoreCase = true) -> raw
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("https://", ignoreCase = true) -> raw
            raw.startsWith("http://", ignoreCase = true) -> "https://" + raw.substring(7)
            else -> {
                val base = baseUrl.trim()
                if (!base.startsWith("https://", ignoreCase = true) &&
                    !base.startsWith("http://", ignoreCase = true)
                ) {
                    return null
                }
                val baseParsed = runCatching { URL(base) }.getOrNull() ?: return null
                val relative =
                    runCatching { URI(base).resolve(raw).toString() }.getOrNull()
                        ?: runCatching { URL(baseParsed, raw).toString() }.getOrNull()
                        ?: return null
                val resolved = normalizeResolvedRadioLogoPath(relative)
                when {
                    resolved.startsWith("https://", ignoreCase = true) -> resolved
                    resolved.startsWith("http://", ignoreCase = true) ->
                        "https://" + resolved.substring(7)
                    else -> return null
                }
            }
        }
    return normalizedRadioLogoUrl(upgraded)
}

private fun normalizeResolvedRadioLogoPath(value: String): String {
    val uri = runCatching { URI(value) }.getOrNull() ?: return value
    val scheme = uri.scheme ?: return value
    val authority = uri.rawAuthority ?: return value
    val path = normalizeDotSegments(uri.rawPath.orEmpty())
    val query = uri.rawQuery?.let { "?$it" } ?: ""
    val fragment = uri.rawFragment?.let { "#$it" } ?: ""
    return "$scheme://$authority$path$query$fragment"
}

private fun normalizeDotSegments(path: String): String {
    if (path.isEmpty()) return path
    val leadingSlash = path.startsWith("/")
    val trailingSlash = path.endsWith("/")
    val segments = ArrayList<String>()
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments.add(segment)
        }
    }
    val joined = segments.joinToString("/")
    val withLeading = if (leadingSlash) "/$joined" else joined
    return if (trailingSlash && withLeading.isNotEmpty() && !withLeading.endsWith("/")) {
        "$withLeading/"
    } else {
        withLeading
    }
}

private val RADIO_LOGO_META_TAG = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
private val RADIO_LOGO_LINK_TAG = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
private val RADIO_LOGO_ATTRIBUTE = Regex(
    """([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""",
)
private val RADIO_LOGO_WHITESPACE = Regex("\\s+")
private val RADIO_LOGO_JSON_LD = Regex(
    """<script\b[^>]*\btype\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script\s*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val RADIO_LOGO_HTML_ENTITY = Regex("&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]+);")

private val RADIO_LOGO_NAMED_ENTITIES =
    mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to "\u00A0",
        "sol" to "/",
        "colon" to ":",
        "period" to ".",
        "ndash" to "\u2013",
        "mdash" to "\u2014",
    )

private fun parseHtmlAttributes(tag: String): Map<String, String> {
    val attributes = LinkedHashMap<String, String>()
    for (match in RADIO_LOGO_ATTRIBUTE.findAll(tag)) {
        val name = match.groupValues[1].lowercase(Locale.ROOT)
        val raw =
            match.groupValues[2]
                .ifEmpty { match.groupValues[3] }
                .ifEmpty { match.groupValues[4] }
        attributes.putIfAbsent(name, decodeHtmlEntities(raw))
    }
    return attributes
}

private fun decodeHtmlEntities(value: String): String {
    if ('&' !in value) return value
    return RADIO_LOGO_HTML_ENTITY.replace(value) { match ->
        val body = match.groupValues[1]
        val decoded =
            when {
                body.startsWith("#x", ignoreCase = true) ->
                    codePointToString(body.substring(2).toIntOrNull(16))
                body.startsWith("#") -> codePointToString(body.substring(1).toIntOrNull())
                else -> RADIO_LOGO_NAMED_ENTITIES[body.lowercase(Locale.ROOT)]
            }
        decoded ?: match.value
    }
}

private fun codePointToString(codePoint: Int?): String? {
    if (codePoint == null || codePoint <= 0 || codePoint > 0x10FFFF) return null
    return runCatching { String(Character.toChars(codePoint)) }.getOrNull()
}

private fun jsonLdLogoReferences(html: String): List<String> {
    val references = mutableListOf<String>()
    for (script in RADIO_LOGO_JSON_LD.findAll(html)) {
        val json = script.groupValues[1]
        for (key in listOf("logo", "image")) {
            references += extractJsonLdKey(json, key)
        }
    }
    return references
}

private fun extractJsonLdKey(json: String, key: String): List<String> {
    val pattern = Regex("\"$key\"\\s*:", RegexOption.IGNORE_CASE)
    val values = mutableListOf<String>()
    var searchFrom = 0
    while (true) {
        val match = pattern.find(json, searchFrom) ?: break
        val valueStart = match.range.last + 1
        val parsed = jsonValueAt(json, valueStart)
        if (parsed == null) {
            searchFrom = valueStart
            continue
        }
        values += parsed.first
        searchFrom = parsed.second.coerceAtLeast(valueStart + 1)
    }
    return values
}

private fun jsonValueAt(json: String, from: Int): Pair<List<String>, Int>? {
    var index = from
    while (index < json.length && json[index].isWhitespace()) index++
    if (index >= json.length) return null
    return when (json[index]) {
        '"' -> {
            val (value, end) = readJsonString(json, index) ?: return null
            val cleaned = value.trim()
            val values = if (looksLikeLogoReference(cleaned)) listOf(cleaned) else emptyList()
            values to end
        }
        '{' -> {
            val end = matchingJsonBracket(json, index, '{', '}') ?: return null
            quotedLogoReferences(json.substring(index + 1, end - 1)) to end
        }
        '[' -> {
            val end = matchingJsonBracket(json, index, '[', ']') ?: return null
            quotedLogoReferences(json.substring(index + 1, end - 1)) to end
        }
        else -> null
    }
}

private fun matchingJsonBracket(json: String, start: Int, open: Char, close: Char): Int? {
    var depth = 0
    var index = start
    var inString = false
    var escaped = false
    while (index < json.length) {
        val char = json[index]
        if (inString) {
            if (escaped) {
                escaped = false
            } else if (char == '\\') {
                escaped = true
            } else if (char == '"') {
                inString = false
            }
        } else {
            when (char) {
                '"' -> inString = true
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return index + 1
                }
            }
        }
        index++
    }
    return null
}

private fun quotedLogoReferences(fragment: String): List<String> {
    val values = mutableListOf<String>()
    var index = 0
    while (index < fragment.length) {
        if (fragment[index] == '"') {
            val (value, end) = readJsonString(fragment, index) ?: break
            val cleaned = value.trim()
            if (looksLikeLogoReference(cleaned)) values += cleaned
            index = end
        } else {
            index++
        }
    }
    return values
}

private fun readJsonString(json: String, start: Int): Pair<String, Int>? {
    if (start >= json.length || json[start] != '"') return null
    var index = start + 1
    var escaped = false
    while (index < json.length) {
        val char = json[index]
        if (escaped) {
            escaped = false
        } else if (char == '\\') {
            escaped = true
        } else if (char == '"') {
            return unescapeJsonString(json.substring(start + 1, index)) to index + 1
        }
        index++
    }
    return null
}

private fun unescapeJsonString(raw: String): String {
    if ('\\' !in raw) return raw
    val output = StringBuilder(raw.length)
    var index = 0
    while (index < raw.length) {
        val char = raw[index]
        if (char == '\\' && index + 1 < raw.length) {
            when (val next = raw[index + 1]) {
                '"' -> {
                    output.append('"')
                    index += 2
                }
                '\\' -> {
                    output.append('\\')
                    index += 2
                }
                '/' -> {
                    output.append('/')
                    index += 2
                }
                'b' -> {
                    output.append('\b')
                    index += 2
                }
                'f' -> {
                    output.append('\u000C')
                    index += 2
                }
                'n' -> {
                    output.append('\n')
                    index += 2
                }
                'r' -> {
                    output.append('\r')
                    index += 2
                }
                't' -> {
                    output.append('\t')
                    index += 2
                }
                'u' -> {
                    val codePoint =
                        if (index + 5 < raw.length) {
                            raw.substring(index + 2, index + 6).toIntOrNull(16)
                        } else {
                            null
                        }
                    if (codePoint != null) {
                        output.append(String(Character.toChars(codePoint)))
                        index += 6
                    } else {
                        output.append(next)
                        index += 2
                    }
                }
                else -> {
                    output.append(next)
                    index += 2
                }
            }
        } else {
            output.append(char)
            index++
        }
    }
    return output.toString()
}

private fun looksLikeLogoReference(value: String): Boolean {
    if (value.isEmpty() || value.any(Char::isWhitespace)) return false
    val lower = value.lowercase(Locale.ROOT)
    if (lower.startsWith("data:image/")) return true
    if (lower.startsWith("https://") || lower.startsWith("http://")) return true
    if (value.startsWith("//") || value.startsWith("/")) return true
    val path = lower.substringBefore('?').substringBefore('#')
    return RADIO_LOGO_IMAGE_EXTENSIONS.any { path.endsWith(it) }
}
