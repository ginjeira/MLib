package app.spotygram

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Current ICY now-playing metadata for a Radio Browser station. */
data class RadioNowPlaying(
    val stationUuid: String = "",
    val stationName: String = "",
    val songTitle: String = "",
    val artist: String = "",
    val artworkUri: String = "",
    val updatedAt: Long = 0L,
) {
    val hasSong: Boolean
        get() = songTitle.isNotBlank() || artist.isNotBlank()

    val cacheKey: String
        get() = radioArtworkKey(artist, songTitle)
}

/** A split ICY StreamTitle. [artist] may be empty when the stream sends a bare title. */
data class IcyTrack(val artist: String, val title: String)

private const val MAX_ICY_TITLE_CHARS = 400
private const val MAX_RADIO_ARTWORK_URI_CHARS = 4 * 1024
private const val MAX_ARTWORK_RESPONSE_BYTES = 512 * 1024
private const val ARTWORK_USER_AGENT = "MLib/1.0 (https://github.com/ginjeira/MLib)"

private val icySeparator = Regex("\\s+[\\-\\u2013\\u2014]\\s+")
private val icyUnknown =
    setOf("unknown", "unknown artist", "unknown title", "n/a", "na", "null", "-", "--", "\u2013", "\u2014")
private val icyWhitespace = Regex("\\s+")
private val icyStreamTitle = Regex("StreamTitle\\s*=\\s*'([^']*)'", RegexOption.IGNORE_CASE)

/**
 * Parses the `StreamTitle` carried by an ICY metadata block. The stream convention is
 * `Artist - Title`; both ASCII hyphens and Unicode en/em dashes surrounded by spaces are
 * accepted. A bare title keeps the whole text as [IcyTrack.title]. Empty or placeholder
 * values return null so the caller keeps the current station state.
 */
internal fun parseIcyNowPlaying(raw: String?): IcyTrack? {
    var text =
        raw.orEmpty()
            .filterNot(Char::isISOControl)
            .trim()
            .take(MAX_ICY_TITLE_CHARS)
    if (text.isEmpty()) return null
    icyStreamTitle.find(text)?.let { match -> text = match.groupValues[1].trim() }
    if (text.isEmpty()) return null
    if (icyWhitespace.replace(text.lowercase(), " ").trim() in icyUnknown) return null
    val separator = icySeparator.find(text)
    if (separator != null) {
        val artist = text.substring(0, separator.range.first).trim()
        val title = text.substring(separator.range.last + 1).trim()
        if (title.isNotEmpty()) return IcyTrack(artist, title)
    }
    return IcyTrack("", text)
}

/** Stable, provider-neutral artwork cache key. */
internal fun radioArtworkKey(artist: String, title: String): String {
    val normalizedArtist = normalizeMetadataText(artist)
    val normalizedTitle = normalizeMetadataText(title)
    return when {
        normalizedTitle.isEmpty() -> ""
        normalizedArtist.isEmpty() -> normalizedTitle
        else -> "$normalizedArtist|$normalizedTitle"
    }
}

/** Keeps only artwork URLs that the phone and Android Auto loaders can render safely. */
internal fun normalizedRadioArtwork(value: String?): String {
    val url = value?.trim().orEmpty()
    if (url.isEmpty() || url.length > MAX_RADIO_ARTWORK_URI_CHARS) return ""
    return when {
        url.startsWith("https://", ignoreCase = true) -> url
        url.startsWith("data:image/", ignoreCase = true) -> url
        else -> ""
    }
}

/** Applies the now-playing → station logo → caller fallback order. */
internal fun radioArtworkChain(vararg candidates: String): String =
    candidates.asSequence().map(::normalizedRadioArtwork).firstOrNull(String::isNotEmpty).orEmpty()

/**
 * Bounded in-memory artwork cache. Access order is LRU and entries expire after [ttlMillis].
 * It is intentionally small: the now-playing surface only needs the current and a handful
 * of previous songs.
 */
class RadioArtworkCache(
    private val maxEntries: Int = 128,
    private val ttlMillis: Long = 6 * 60 * 60 * 1000L,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val artworkUri: String, val storedAt: Long)

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    @Synchronized
    fun get(key: String): String? {
        val entry = entries[key] ?: return null
        if (nowMillis() - entry.storedAt > ttlMillis) {
            entries.remove(key)
            return null
        }
        return entry.artworkUri
    }

    @Synchronized
    fun put(key: String, artworkUri: String) {
        if (key.isBlank() || artworkUri.isBlank()) return
        entries[key] = Entry(artworkUri, nowMillis())
        while (entries.size > maxEntries) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}

/**
 * Looks up song artwork from the public Deezer and iTunes search endpoints already used by
 * the metadata engine. Lookups are serialized and spaced, cache hits skip the network and
 * anything that is not HTTPS is discarded. Callers run this off the UI thread.
 */
class RadioArtworkLookup(
    private val cache: RadioArtworkCache = RadioArtworkCache(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val minIntervalMillis: Long = 500L,
    private val sleep: suspend (Long) -> Unit = { millis -> if (millis > 0L) delay(millis) },
    private val fetcher: suspend (String) -> String? = { url -> defaultRadioArtworkFetch(url) },
) {
    private val schedule = Mutex()
    private var nextRequestAt = 0L

    suspend fun lookup(artist: String, title: String): String? {
        val key = radioArtworkKey(artist, title)
        if (key.isEmpty()) return null
        cache.get(key)?.let { return it }
        val query = listOf(artist.trim(), title.trim()).filter(String::isNotBlank).joinToString(" ")
        if (query.isBlank()) return null
        val deezerJson = fetch("https://api.deezer.com/search?q=${encode(query)}&limit=5")
        parseDeezerArtwork(deezerJson)?.let {
            cache.put(key, it)
            return it
        }
        val itunesJson =
            fetch(
                "https://itunes.apple.com/search?term=${encode(query)}&entity=song&limit=5"
            )
        parseITunesArtwork(itunesJson)?.let {
            cache.put(key, it)
            return it
        }
        return null
    }

    private suspend fun fetch(url: String): JSONObject? {
        val wait =
            schedule.withLock {
                val now = nowMillis()
                val start = maxOf(now, nextRequestAt)
                nextRequestAt = start + minIntervalMillis
                start - now
            }
        sleep(wait)
        val body = fetcher(url) ?: return null
        return runCatching { JSONObject(body) }.getOrNull()
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

private suspend fun defaultRadioArtworkFetch(url: String): String? =
    withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", ARTWORK_USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) return@withContext null
            if (connection.contentLengthLong > MAX_ARTWORK_RESPONSE_BYTES) return@withContext null
            connection.inputStream.use { input ->
                val buffer = ByteArray(8 * 1024)
                val output = java.io.ByteArrayOutputStream()
                while (output.size() < MAX_ARTWORK_RESPONSE_BYTES) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
                output.toString(Charsets.UTF_8.name())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

/** Selects the largest HTTPS cover Deezer returns for a track search response. */
internal fun parseDeezerArtwork(json: JSONObject?): String? {
    val data = json?.optJSONArray("data") ?: return null
    for (index in 0 until data.length()) {
        val album = data.optJSONObject(index)?.optJSONObject("album") ?: continue
        for (key in listOf("cover_xl", "cover_big", "cover_medium", "cover")) {
            val url = album.optString(key).trim()
            if (url.startsWith("https://", ignoreCase = true)) return url
        }
    }
    return null
}

/** Selects the largest HTTPS cover from an iTunes song search response. */
internal fun parseITunesArtwork(json: JSONObject?): String? {
    val results = json?.optJSONArray("results") ?: return null
    for (index in 0 until results.length()) {
        val item = results.optJSONObject(index) ?: continue
        val raw =
            listOf("artworkUrl600", "artworkUrl100")
                .map { item.optString(it).trim() }
                .firstOrNull { it.startsWith("https://", ignoreCase = true) }
                ?: continue
        return raw
            .replace("100x100bb", "600x600bb")
            .replace("100x100", "600x600")
    }
    return null
}
