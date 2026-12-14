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
    setOf(
        "unknown",
        "unknown artist",
        "unknown title",
        "unknown - unknown",
        "unknown artist - unknown",
        "unknown artist - unknown title",
        "unknown - unknown title",
        "n/a",
        "na",
        "null",
        "-",
        "--",
        "\u2013",
        "\u2014",
        "publicidade",
        "an\u00fancio",
        "anuncio",
        "advertisement",
        "advertising",
        "commercial",
        "spot",
    )
private val icyWhitespace = Regex("\\s+")

/** Accepts double, single and unquoted `StreamTitle` values, with or without `;`. */
private val icyStreamTitle =
    Regex(
        """StreamTitle\s*=\s*(?:"([^"]*)"|'([^']*)'|([^;\r\n]*))""",
        RegexOption.IGNORE_CASE,
    )

/** The last `StreamTitle` value, or the original text when no wrapper is present. */
private fun extractIcyStreamTitle(raw: String): String {
    val text = raw.filterNot(Char::isISOControl).trim()
    val streamTitle = icyStreamTitle.findAll(text).lastOrNull() ?: return text
    return streamTitle.groupValues
        .drop(1)
        .firstOrNull(String::isNotEmpty)
        .orEmpty()
}

private val daletArtistTags =
    listOf("DB_DALET_ARTIST_NAME", "DB_LEAD_ARTIST_NAME", "DB_ARTIST_NAME")
private val daletTitleTags = listOf("DB_DALET_TITLE_NAME", "DB_SONG_NAME", "DB_TITLE_NAME")

private val daletClosingTag = Regex("</DB_[^>]*>", RegexOption.IGNORE_CASE)

private val xmlEntity =
    Regex("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|amp|lt|gt|quot|apos);")

/** Decodes the standard XML/HTML entities once; replacement text is never decoded again. */
private fun decodeXmlEntities(value: String): String =
    xmlEntity.replace(value) { match ->
        val entity = match.groupValues[1]
        when (entity) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val codePoint =
                    if (entity.startsWith("#x", ignoreCase = true)) {
                        entity.substring(2).toIntOrNull(16)
                    } else {
                        entity.substring(1).toIntOrNull()
                    }
                codePoint
                    ?.takeIf(Character::isValidCodePoint)
                    ?.let { String(Character.toChars(it)) }
                    ?: match.value
            }
        }
    }

/** First non-blank value of [tag], allowing attributes and matching case-insensitively. */
private fun daletTagValue(text: String, tag: String): String? {
    val pattern =
        Regex(
            "<$tag(?:\\s[^>]*)?>([\\s\\S]*?)</$tag\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
    for (match in pattern.findAll(text)) {
        val trimmedValue = match.groupValues[1].trim()
        val unwrapped =
            if (trimmedValue.startsWith("<![CDATA[") && trimmedValue.endsWith("]]>")) {
                trimmedValue.substring(9, trimmedValue.length - 3)
            } else {
                match.groupValues[1]
            }
        val value = decodeXmlEntities(unwrapped).trim()
        if (value.isNotEmpty()) return value
    }
    return null
}

/** Reads Dalet/Bauer structured XML metadata; null means no usable song was present. */
private fun parseDaletNowPlaying(text: String): IcyTrack? {
    val songId = daletTagValue(text, "DB_SONG_ID")?.trim()
    if (songId == "0") return null
    val artist = daletArtistTags.firstNotNullOfOrNull { daletTagValue(text, it) }
    val title = daletTitleTags.firstNotNullOfOrNull { daletTagValue(text, it) }
    return when {
        artist != null && title != null -> IcyTrack(artist, title)
        title != null -> IcyTrack("", title)
        else -> null
    }
}

private fun looksLikeXml(text: String): Boolean {
    val trimmed = text.trimStart()
    return trimmed.startsWith("<?xml", ignoreCase = true) ||
        trimmed.startsWith("?xml", ignoreCase = true) ||
        trimmed.startsWith("<Radio", ignoreCase = true) ||
        trimmed.startsWith("<DB_", ignoreCase = true) ||
        daletClosingTag.containsMatchIn(trimmed)
}

/**
 * Parses the `StreamTitle` carried by an ICY metadata block. The stream convention is
 * `Artist - Title`; both ASCII hyphens and Unicode en/em dashes surrounded by spaces are
 * accepted. A no-space hyphen (`Artist-Title`) is not a separator and stays a bare title.
 * A bare title keeps the whole text as [IcyTrack.title]. Dalet/Bauer streams may instead
 * send structured XML, which is parsed before the generic fallback. Empty, placeholder or
 * unrecognized XML values return null so the caller keeps the current station state.
 */
internal fun parseIcyNowPlaying(raw: String?): IcyTrack? {
    val text = extractIcyStreamTitle(raw.orEmpty()).trim().trim('\uFEFF', '\u0000').trim()
    if (text.isEmpty()) return null
    parseDaletNowPlaying(text)?.let { track ->
        return IcyTrack(
            track.artist.take(MAX_ICY_TITLE_CHARS),
            track.title.take(MAX_ICY_TITLE_CHARS),
        )
    }
    if (looksLikeXml(text)) return null
    val cappedText = text.take(MAX_ICY_TITLE_CHARS)
    val unknownKey =
        icyWhitespace.replace(
            cappedText.lowercase().filterNot { it == '\uFEFF' || it == '\u0000' },
            " ",
        ).trim()
    if (unknownKey in icyUnknown) return null
    val separator = icySeparator.find(cappedText)
    if (separator != null) {
        val artist = cappedText.substring(0, separator.range.first).trim()
        val title = cappedText.substring(separator.range.last + 1).trim()
        if (title.isNotEmpty()) return IcyTrack(artist, title)
    }
    return IcyTrack("", cappedText)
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

internal const val M80_LOGO = "https://m80.pt/images/seo-logo-512.png"
internal const val RADIO_COMERCIAL_LOGO = "https://radiocomercial.pt/images/seo-logo-512.png"

private val logoCombiningMarks = Regex("\\p{M}+")
private val logoWhitespace = Regex("\\s+")

/** Lowercase brand key with accents, suffixes and qualifiers removed. */
internal fun normalizedStationBrand(stationName: String): String {
    val normalized =
        java.text.Normalizer.normalize(stationName, java.text.Normalizer.Form.NFD)
            .replace(logoCombiningMarks, "")
            .lowercase()
    val cut =
        listOf(" \u2013 ", " - ", "(", "|")
            .map { normalized.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull()
    val brand = if (cut != null) normalized.substring(0, cut) else normalized
    return logoWhitespace.replace(brand, " ").trim()
}

/** Lowercase homepage host, ignoring scheme and port. */
private fun radioHomepageHost(homepage: String?): String {
    val trimmed = homepage?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val candidate =
        when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
    return runCatching { URL(candidate).host }.getOrNull()?.lowercase().orEmpty()
}

/**
 * Resolves a station logo, preferring verified brand/host overrides over the raw favicon so a
 * dead homepage or stale third-party favicon cannot hide the official artwork.
 */
internal fun radioStationLogo(
    favicon: String?,
    homepage: String?,
    streamUrl: String?,
    stationName: String,
): String {
    when (normalizedStationBrand(stationName)) {
        "m80", "m80 radio" -> return M80_LOGO
        "radio comercial" -> return RADIO_COMERCIAL_LOGO
    }
    when (radioHomepageHost(homepage).removePrefix("www.")) {
        "m80.iol.pt", "m80.pt" -> return M80_LOGO
        "radiocomercial.iol.pt", "radiocomercial.pt" -> return RADIO_COMERCIAL_LOGO
    }
    return normalizedRadioFavicon(favicon, homepage, streamUrl)
}

private val radioFaviconScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

/** Parses an HTTPS-capable homepage or stream base, upgrading cleartext URLs. */
private fun radioFaviconBase(value: String?): URL? {
    val trimmed = value?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val upgraded =
        when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> return null
        }
    return runCatching { URL(upgraded) }
        .getOrNull()
        ?.takeIf { it.protocol.equals("https", ignoreCase = true) && it.host.isNotBlank() }
}

/** Host-derived favicon used when a station has no usable logo of its own. */
private fun radioFaviconFallback(homepage: String?, streamUrl: String?): String {
    val host =
        radioFaviconBase(homepage)?.host?.takeIf(String::isNotBlank)
            ?: radioFaviconBase(streamUrl)?.host?.takeIf(String::isNotBlank)
            ?: return ""
    return "https://$host/favicon.ico"
}

/**
 * Normalizes a station favicon into an HTTPS (or data) URL the loaders can render.
 * Cleartext and protocol-relative URLs are upgraded, relative paths are resolved against
 * the homepage/stream, and a missing or unsupported value falls back to the site's
 * `favicon.ico`. The persisted raw [RadioStation.favicon] is never mutated.
 */
internal fun normalizedRadioFavicon(
    favicon: String?,
    homepage: String?,
    streamUrl: String?,
): String {
    val fallback = radioFaviconFallback(homepage, streamUrl)
    val raw = favicon?.trim().orEmpty()
    if (raw.isEmpty()) return fallback
    if (raw.startsWith("data:image/", ignoreCase = true)) {
        return if (raw.length <= MAX_RADIO_ARTWORK_URI_CHARS) raw else fallback
    }
    val candidate =
        when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http://", ignoreCase = true) -> "https://" + raw.substring(7)
            raw.startsWith("https://", ignoreCase = true) -> raw
            radioFaviconScheme.containsMatchIn(raw) -> return fallback
            else -> {
                val base = radioFaviconBase(homepage) ?: radioFaviconBase(streamUrl)
                    ?: return fallback
                runCatching { URL(base, raw).toString() }.getOrNull() ?: return fallback
            }
        }
    val parsed = runCatching { URL(candidate) }.getOrNull() ?: return fallback
    if (!parsed.protocol.equals("https", ignoreCase = true) || parsed.host.isBlank()) {
        return fallback
    }
    return if (candidate.length <= MAX_RADIO_ARTWORK_URI_CHARS) candidate else fallback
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
