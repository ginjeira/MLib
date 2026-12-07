package app.spotygram

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

/**
 * External metadata providers supported by the M2 lookup engine. [maxConcurrent] bounds
 * in-flight requests per provider; [minIntervalMillis] spaces request starts so a provider
 * is never hammered even when several album/track lookups run in parallel.
 */
enum class MetadataProvider(
    val source: String,
    val minIntervalMillis: Long,
    val maxConcurrent: Int,
) {
    ITUNES("ITUNES", 250L, 2),
    DEEZER("DEEZER", 250L, 3),
    MUSICBRAINZ("MUSICBRAINZ", 1_100L, 1),
}

/** A resolved external catalog match. Confidence is 0..1. */
data class RemoteMatch(
    val provider: MetadataProvider,
    val year: Int,
    val genre: String,
    val confidence: Float,
    val title: String,
    val artist: String,
    val album: String,
)

/** Performs album/track lookups against the selected external providers. */
interface MetadataRemote {
    suspend fun lookupAlbum(
        artist: String,
        title: String,
        providers: Set<MetadataProvider>,
    ): RemoteMatch?

    suspend fun lookupTrack(
        artist: String,
        title: String,
        album: String,
        durationMs: Long,
        providers: Set<MetadataProvider>,
    ): RemoteMatch?
}

internal const val METADATA_HIGH_CONFIDENCE = 0.75f
internal const val METADATA_AMBIGUOUS_CONFIDENCE = 0.5f

private const val METADATA_USER_AGENT = "MLib/1.0 (https://github.com/ginjeira/MLib)"
private const val METADATA_MAX_RESPONSE_BYTES = 1_000_000
private const val METADATA_RETRY_LIMIT = 2
private const val METADATA_RETRY_BASE_DELAY_MILLIS = 1_200L
private const val METADATA_MAX_GENRE_CHARS = 128

private val metadataDiacritics = Regex("\\p{M}+")
private val metadataPunctuation = Regex("[^a-z0-9]+")
private val metadataSpaces = Regex("\\s+")
private val metadataFeaturingBrackets =
    Regex("\\((?:[^)]*\\b(?:feat|ft|featuring|prod|produced)\\b[^)]*)\\)")
private val metadataVariantTail =
    Regex("\\b(?:feat|ft|featuring|prod|produced)\\b[\\s\\S]*$")
private val metadataYearPattern = Regex("\\b(?:19\\d{2}|20\\d{2})\\b")

/**
 * Normalizes catalog text for lookup keys and fuzzy matching: lowercase, NFKD,
 * accents/punctuation removed, feat/prod segments dropped and spaces collapsed.
 */
internal fun normalizeMetadataText(value: String): String {
    if (value.isBlank()) return ""
    var text =
        java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKD)
            .replace(metadataDiacritics, "")
            .lowercase()
            .replace('&', ' ')
            .replace(metadataFeaturingBrackets, " ")
            .replace(metadataVariantTail, " ")
            .replace(metadataPunctuation, " ")
    text = metadataSpaces.replace(text, " ").trim()
    return text
}

/** Parses a four-digit release year from a provider date, bounded to a sane range. */
internal fun metadataYear(value: String?): Int {
    val match = metadataYearPattern.find(value.orEmpty()) ?: return 0
    val year = match.value.toIntOrNull() ?: return 0
    val maximum = java.time.Year.now().value + 1
    return if (year in 1900..maximum) year else 0
}

/** Normalizes a provider genre/tag value and bounds it to the metadata column size. */
internal fun metadataGenre(value: String?): String =
    metadataSpaces.replace(value.orEmpty().trim(), " ").take(METADATA_MAX_GENRE_CHARS)

private fun joinGenres(values: List<String>): String =
    metadataGenre(
        values.asSequence()
            .map { metadataSpaces.replace(it.trim(), " ") }
            .filter { it.isNotBlank() }
            .distinctBy { normalizeMetadataText(it) }
            .take(3)
            .joinToString(", ")
    )

private fun JSONObject.arrayObjects(name: String): List<JSONObject> {
    val array = optJSONArray(name) ?: return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            array.optJSONObject(index)?.let(::add)
        }
    }
}

private fun musicBrainzArtist(obj: JSONObject): String {
    val credits = obj.arrayObjects("artist-credit")
    if (credits.isEmpty()) return ""
    return credits
        .mapNotNull { credit ->
            credit.optJSONObject("artist")?.optString("name")?.takeIf(String::isNotBlank)
                ?: credit.optString("name").takeIf(String::isNotBlank)
        }
        .joinToString(" & ")
}

private fun musicBrainzGenre(obj: JSONObject): String {
    val values = buildList {
        obj.arrayObjects("genres").forEach { add(it.optString("name")) }
        obj.arrayObjects("tags").forEach { add(it.optString("name")) }
    }
    return joinGenres(values)
}

private fun musicBrainzYear(obj: JSONObject): Int {
    metadataYear(obj.optString("first-release-date")).takeIf { it != 0 }?.let { return it }
    metadataYear(obj.optString("date")).takeIf { it != 0 }?.let { return it }
    for (release in obj.arrayObjects("releases")) {
        metadataYear(release.optString("date")).takeIf { it != 0 }?.let { return it }
        metadataYear(
                release.optJSONObject("release-group")?.optString("first-release-date")
            )
            .takeIf { it != 0 }
            ?.let { return it }
    }
    return 0
}

private fun musicBrainzAlbum(obj: JSONObject): String {
    obj.arrayObjects("releases").firstOrNull()?.let { release ->
        release.optString("title").takeIf(String::isNotBlank)?.let { return it }
        release.optJSONObject("release-group")?.optString("title")
            ?.takeIf(String::isNotBlank)
            ?.let { return it }
    }
    return obj.optJSONObject("release-group")?.optString("title").orEmpty()
}

/** An intermediate parsed provider row. */
internal data class RemoteCandidate(
    val provider: MetadataProvider,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val year: Int = 0,
    val genre: String = "",
    val durationMs: Long = 0L,
    val score: Float = 0f,
    val albumId: String = "",
)

internal fun parseITunesTracks(json: JSONObject): List<RemoteCandidate> =
    json.arrayObjects("results").mapNotNull { item ->
        val wrapper = item.optString("wrapperType")
        val kind = item.optString("kind")
        if (wrapper == "collection" || (wrapper.isNotBlank() && wrapper != "track")) return@mapNotNull null
        if (kind.isNotBlank() && kind != "song") return@mapNotNull null
        val title = item.optString("trackName")
        if (title.isBlank()) return@mapNotNull null
        RemoteCandidate(
            provider = MetadataProvider.ITUNES,
            title = title,
            artist = item.optString("artistName"),
            album = item.optString("collectionName"),
            year = metadataYear(item.optString("releaseDate")),
            genre = metadataGenre(item.optString("primaryGenreName")),
            durationMs = item.optLong("trackTimeMillis", 0L).coerceAtLeast(0L),
        )
    }

internal fun parseITunesAlbums(json: JSONObject): List<RemoteCandidate> =
    json.arrayObjects("results").mapNotNull { item ->
        val wrapper = item.optString("wrapperType")
        if (wrapper == "track") return@mapNotNull null
        val collectionType = item.optString("collectionType")
        if (collectionType.isNotBlank() && collectionType != "Album") return@mapNotNull null
        val title = item.optString("collectionName")
        if (title.isBlank()) return@mapNotNull null
        RemoteCandidate(
            provider = MetadataProvider.ITUNES,
            title = title,
            artist = item.optString("artistName"),
            album = title,
            year = metadataYear(item.optString("releaseDate")),
            genre = metadataGenre(item.optString("primaryGenreName")),
        )
    }

internal fun parseDeezerTracks(json: JSONObject): List<RemoteCandidate> =
    json.arrayObjects("data").mapNotNull { item ->
        val title = item.optString("title")
        if (title.isBlank()) return@mapNotNull null
        val artist = item.optJSONObject("artist")?.optString("name").orEmpty()
        val album = item.optJSONObject("album")
        RemoteCandidate(
            provider = MetadataProvider.DEEZER,
            title = title,
            artist = artist,
            album = album?.optString("title").orEmpty(),
            year = metadataYear(item.optString("release_date")),
            durationMs = item.optLong("duration", 0L).coerceAtLeast(0L) * 1_000L,
            albumId = album?.optString("id").orEmpty(),
        )
    }

internal fun parseDeezerAlbums(json: JSONObject): List<RemoteCandidate> =
    json.arrayObjects("data").mapNotNull { item ->
        val title = item.optString("title")
        if (title.isBlank()) return@mapNotNull null
        RemoteCandidate(
            provider = MetadataProvider.DEEZER,
            title = title,
            artist = item.optJSONObject("artist")?.optString("name").orEmpty(),
            album = title,
            year = metadataYear(item.optString("release_date")),
            albumId = item.optString("id"),
        )
    }

internal fun parseDeezerAlbumDetail(json: JSONObject): RemoteCandidate? {
    val title = json.optString("title")
    if (title.isBlank()) return null
    return RemoteCandidate(
        provider = MetadataProvider.DEEZER,
        title = title,
        artist = json.optJSONObject("artist")?.optString("name").orEmpty(),
        album = title,
        year = metadataYear(json.optString("release_date")),
        genre =
            joinGenres(
                json.optJSONObject("genres")?.optJSONArray("data")?.let { array ->
                    buildList {
                        for (index in 0 until array.length()) {
                            array.optJSONObject(index)?.optString("name")?.let(::add)
                        }
                    }
                }.orEmpty()
            ),
        albumId = json.optString("id"),
    )
}

internal fun parseMusicBrainzRecordings(json: JSONObject): List<RemoteCandidate> =
    json.arrayObjects("recordings").mapNotNull { item ->
        val title = item.optString("title")
        if (title.isBlank()) return@mapNotNull null
        RemoteCandidate(
            provider = MetadataProvider.MUSICBRAINZ,
            title = title,
            artist = musicBrainzArtist(item),
            album = musicBrainzAlbum(item),
            year = musicBrainzYear(item),
            genre = musicBrainzGenre(item),
            durationMs = item.optLong("length", 0L).coerceAtLeast(0L),
            score = item.optDouble("score", 0.0).toFloat().coerceIn(0f, 100f),
        )
    }

internal fun parseMusicBrainzReleaseGroups(json: JSONObject): List<RemoteCandidate> =
    json.arrayObjects("release-groups").mapNotNull { item ->
        val title = item.optString("title")
        if (title.isBlank()) return@mapNotNull null
        RemoteCandidate(
            provider = MetadataProvider.MUSICBRAINZ,
            title = title,
            artist = musicBrainzArtist(item),
            album = title,
            year = musicBrainzYear(item),
            genre = musicBrainzGenre(item),
            score = item.optDouble("score", 0.0).toFloat().coerceIn(0f, 100f),
        )
    }

private val badVariantMarkers =
    listOf(
        "karaoke",
        "cover",
        "tribute",
        "in the style of",
        "made famous by",
        "originally performed by",
        "instrumental version",
        "backing track",
        "live",
        "live version",
        "live at",
        "live from",
    )

private val badVariantPatterns =
    badVariantMarkers.map { marker -> Regex("\\b" + Regex.escape(marker) + "\\b") }

private fun variantConflict(request: String, candidate: String): Boolean {
    val requestText = request.lowercase()
    val candidateText = candidate.lowercase()
    return badVariantPatterns.any { pattern ->
        pattern.containsMatchIn(candidateText) && !pattern.containsMatchIn(requestText)
    }
}

private fun candidateText(candidate: RemoteCandidate): String =
    listOf(candidate.title, candidate.artist, candidate.album).joinToString(" ")

private fun confidence(
    requestArtist: String,
    requestTitle: String,
    requestAlbum: String,
    requestDurationMs: Long,
    candidate: RemoteCandidate,
): Float {
    if (variantConflict("$requestArtist $requestTitle $requestAlbum", candidateText(candidate))) {
        return 0f
    }
    val artist = normalizeMetadataText(requestArtist)
    val title = normalizeMetadataText(requestTitle)
    val album = normalizeMetadataText(requestAlbum)
    val candidateArtist = normalizeMetadataText(candidate.artist)
    val candidateTitle = normalizeMetadataText(candidate.title)
    val candidateAlbum = normalizeMetadataText(candidate.album)
    var score = 0f
    if (artist.isNotBlank() && candidateArtist.isNotBlank()) {
        score +=
            when {
                candidateArtist == artist -> 0.5f
                candidateArtist.contains(artist) || artist.contains(candidateArtist) -> 0.3f
                else -> 0f
            }
    }
    if (title.isNotBlank() && candidateTitle.isNotBlank()) {
        score +=
            when {
                candidateTitle == title -> 0.4f
                candidateTitle.contains(title) || title.contains(candidateTitle) -> 0.2f
                else -> 0f
            }
    }
    if (album.isNotBlank() && candidateAlbum.isNotBlank() && candidateAlbum == album) score += 0.1f
    if (requestDurationMs > 0 && candidate.durationMs > 0) {
        val difference = abs(requestDurationMs - candidate.durationMs)
        if (difference <= 3_000L) score += 0.1f
        else if (difference <= 8_000L) score += 0.05f
    }
    if (candidate.provider == MetadataProvider.MUSICBRAINZ) {
        score += (candidate.score.coerceIn(0f, 100f) / 100f) * 0.1f
    }
    return score.coerceIn(0f, 1f)
}

/** Pure confidence calculation used by the provider matcher; exposed for fixture tests. */
internal fun metadataConfidence(
    requestArtist: String,
    requestTitle: String,
    requestAlbum: String,
    requestDurationMs: Long,
    candidate: RemoteCandidate,
): Float = confidence(requestArtist, requestTitle, requestAlbum, requestDurationMs, candidate)

private data class ScoredCandidate(val candidate: RemoteCandidate, val confidence: Float)

private fun bestCandidate(
    candidates: List<RemoteCandidate>,
    artist: String,
    title: String,
    album: String,
    durationMs: Long,
): ScoredCandidate? {
    var best: ScoredCandidate? = null
    for (candidate in candidates) {
        val score = confidence(artist, title, album, durationMs, candidate)
        if (score >= METADATA_AMBIGUOUS_CONFIDENCE &&
            (best == null || score > best.confidence)
        ) {
            best = ScoredCandidate(candidate, score)
        }
    }
    return best
}

private class MetadataRetryableHttpException(status: Int) :
    Exception("HTTP $status retryable")

/**
 * HTTP-backed [MetadataRemote]. Responses are cached as raw JSON with a 30-day TTL
 * and bounded entry count. Requests are bounded per provider by
 * [MetadataProvider.maxConcurrent] and spaced by [MetadataProvider.minIntervalMillis];
 * cache hits skip both the request and the provider delay.
 */
class HttpMetadataRemote(
    cacheFile: File?,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { millis ->
        if (millis > 0L) delay(millis)
    },
    private val fetcher: suspend (String) -> String? = { url -> defaultMetadataFetch(url) },
) : MetadataRemote {
    private enum class LookupKind { ALBUM, TRACK }

    private val cache = MetadataLookupCache(cacheFile)
    private val providerSlots =
        MetadataProvider.entries.associateWith { provider -> Semaphore(provider.maxConcurrent) }
    private val scheduleLock = Mutex()
    private val nextRequestAt = LongArray(MetadataProvider.entries.size)

    override suspend fun lookupAlbum(
        artist: String,
        title: String,
        providers: Set<MetadataProvider>,
    ): RemoteMatch? = lookup(LookupKind.ALBUM, artist, title, title, 0L, providers)

    override suspend fun lookupTrack(
        artist: String,
        title: String,
        album: String,
        durationMs: Long,
        providers: Set<MetadataProvider>,
    ): RemoteMatch? = lookup(LookupKind.TRACK, artist, title, album, durationMs, providers)

    private suspend fun lookup(
        kind: LookupKind,
        artist: String,
        title: String,
        album: String,
        durationMs: Long,
        providers: Set<MetadataProvider>,
    ): RemoteMatch? {
        val selected = MetadataProvider.entries.filter { it in providers }
        if (selected.isEmpty()) return null
        var best: RemoteMatch? = null
        var highIncomplete: RemoteMatch? = null
        var queriedAfterIncomplete = false
        for (provider in selected) {
            if (highIncomplete != null && queriedAfterIncomplete) break
            val hadIncomplete = highIncomplete != null
            currentCoroutineContext().ensureActive()
            val match =
                try {
                    lookupProvider(provider, kind, artist, title, album, durationMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (hadIncomplete) queriedAfterIncomplete = true
            if (match == null) continue
            if (best == null || match.confidence > best.confidence) best = match
            if (match.confidence >= METADATA_HIGH_CONFIDENCE) {
                val complete = match.year != 0 && match.genre.isNotBlank()
                if (complete) return match
                if (highIncomplete == null || fieldCount(match) > fieldCount(highIncomplete)) {
                    highIncomplete = match
                }
            }
        }
        return highIncomplete ?: best
    }

    private fun fieldCount(match: RemoteMatch): Int =
        (if (match.year != 0) 1 else 0) + (if (match.genre.isNotBlank()) 1 else 0)

    private suspend fun lookupProvider(
        provider: MetadataProvider,
        kind: LookupKind,
        artist: String,
        title: String,
        album: String,
        durationMs: Long,
    ): RemoteMatch? {
        val term = listOf(artist, title).filter(String::isNotBlank).joinToString(" ").trim()
        if (term.isBlank()) return null
        val candidates =
            when (provider) {
                MetadataProvider.ITUNES -> {
                    val url =
                        when (kind) {
                            LookupKind.ALBUM ->
                                "https://itunes.apple.com/search?term=${encode(term)}&entity=album&limit=10"
                            LookupKind.TRACK ->
                                "https://itunes.apple.com/search?term=${encode(term)}&entity=song&limit=10"
                        }
                    val json = fetchJson(provider, kind, term, url) ?: return null
                    if (kind == LookupKind.ALBUM) parseITunesAlbums(json)
                    else parseITunesTracks(json)
                }
                MetadataProvider.DEEZER -> {
                    val url =
                        when (kind) {
                            LookupKind.ALBUM ->
                                "https://api.deezer.com/search/album?q=${encode(term)}&limit=10"
                            LookupKind.TRACK ->
                                "https://api.deezer.com/search?q=${encode(term)}&limit=10"
                        }
                    val json = fetchJson(provider, kind, term, url) ?: return null
                    if (kind == LookupKind.ALBUM) parseDeezerAlbums(json)
                    else parseDeezerTracks(json)
                }
                MetadataProvider.MUSICBRAINZ -> {
                    val query =
                        when (kind) {
                            LookupKind.ALBUM ->
                                buildString {
                                    append("releasegroup:\"")
                                    append(title.replace("\"", ""))
                                    append("\"")
                                    if (artist.isNotBlank()) {
                                        append(" AND artist:\"")
                                        append(artist.replace("\"", ""))
                                        append("\"")
                                    }
                                }
                            LookupKind.TRACK ->
                                buildString {
                                    append("recording:\"")
                                    append(title.replace("\"", ""))
                                    append("\"")
                                    if (artist.isNotBlank()) {
                                        append(" AND artist:\"")
                                        append(artist.replace("\"", ""))
                                        append("\"")
                                    }
                                }
                        }
                    val url =
                        when (kind) {
                            LookupKind.ALBUM ->
                                "https://musicbrainz.org/ws/2/release-group/?query=${encode(query)}&fmt=json&limit=10"
                            LookupKind.TRACK ->
                                "https://musicbrainz.org/ws/2/recording/?query=${encode(query)}&fmt=json&limit=10"
                        }
                    val json = fetchJson(provider, kind, term, url) ?: return null
                    if (kind == LookupKind.ALBUM) parseMusicBrainzReleaseGroups(json)
                    else parseMusicBrainzRecordings(json)
                }
            }
        val best = bestCandidate(candidates, artist, title, album, durationMs) ?: return null
        var resolved = best.candidate
        if (provider == MetadataProvider.DEEZER &&
            (resolved.year == 0 || resolved.genre.isBlank()) &&
            resolved.albumId.isNotBlank()
        ) {
            val detail = deezerAlbumDetail(resolved.albumId)
            if (detail != null) {
                resolved =
                    resolved.copy(
                        year = resolved.year.takeIf { it != 0 } ?: detail.year,
                        genre = resolved.genre.ifBlank { detail.genre },
                        album = resolved.album.ifBlank { detail.album },
                    )
            }
        }
        return RemoteMatch(
            provider = provider,
            year = resolved.year,
            genre = resolved.genre,
            confidence = best.confidence,
            title = resolved.title,
            artist = resolved.artist,
            album = resolved.album,
        )
    }

    private suspend fun deezerAlbumDetail(albumId: String): RemoteCandidate? {
        val key = "DEEZER|DETAIL|${normalizeMetadataText(albumId)}"
        cache.get(key)?.let { body ->
            parseJson(body)?.let { return parseDeezerAlbumDetail(it) }
        }
        val body = fetchWithRetries(MetadataProvider.DEEZER, "https://api.deezer.com/album/${encode(albumId)}")
            ?: return null
        val json = parseJson(body) ?: return null
        cache.put(key, body)
        return parseDeezerAlbumDetail(json)
    }

    private suspend fun fetchJson(
        provider: MetadataProvider,
        kind: LookupKind,
        term: String,
        url: String,
    ): JSONObject? {
        val key =
            "${provider.source}|${kind.name}|${normalizeMetadataText(term)}"
        cache.get(key)?.let { body ->
            parseJson(body)?.let { return it }
        }
        val body = fetchWithRetries(provider, url) ?: return null
        val json = parseJson(body) ?: return null
        cache.put(key, body)
        return json
    }

    private suspend fun fetchWithRetries(provider: MetadataProvider, url: String): String? {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return providerSlots.getValue(provider).withPermit {
                    throttle(provider)
                    fetcher(url)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: MetadataRetryableHttpException) {
                if (attempt >= METADATA_RETRY_LIMIT) return null
                attempt++
                delay(METADATA_RETRY_BASE_DELAY_MILLIS shl (attempt - 1))
            } catch (_: Exception) {
                return null
            }
        }
    }

    /**
     * Reserves the next start slot under [scheduleLock] and waits for it while holding the
     * provider permit. Reserving in permit order keeps request starts at least
     * [MetadataProvider.minIntervalMillis] apart even when requests overlap.
     */
    private suspend fun throttle(provider: MetadataProvider) {
        val waitMillis =
            scheduleLock.withLock {
                val now = nowMillis()
                val start = maxOf(now, nextRequestAt[provider.ordinal])
                nextRequestAt[provider.ordinal] = start + provider.minIntervalMillis
                start - now
            }
        sleep(waitMillis)
        currentCoroutineContext().ensureActive()
    }

    private fun parseJson(body: String): JSONObject? =
        try {
            if (body.isBlank() || body.length > METADATA_MAX_RESPONSE_BYTES) null
            else JSONObject(body)
        } catch (_: Exception) {
            null
        }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

private suspend fun defaultMetadataFetch(url: String): String? {
    val connection = URL(url).openConnection() as HttpURLConnection
    return try {
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", METADATA_USER_AGENT)
        connection.setRequestProperty("Accept", "application/json")
        val status = connection.responseCode
        if (status == 429 || status in 500..599) throw MetadataRetryableHttpException(status)
        if (status !in 200..299) null
        else if (connection.contentLengthLong > METADATA_MAX_RESPONSE_BYTES) null
        else
            connection.inputStream.use { input ->
                readBounded(input, METADATA_MAX_RESPONSE_BYTES).toString(Charsets.UTF_8)
            }
    } catch (e: CancellationException) {
        throw e
    } catch (e: MetadataRetryableHttpException) {
        throw e
    } catch (_: IOException) {
        null
    } catch (_: Exception) {
        null
    } finally {
        connection.disconnect()
    }
}

/**
 * Raw-response cache for external metadata lookups. Keys are prepared by
 * [HttpMetadataRemote]; entries expire after the TTL and the cache is bounded by
 * entry count. Writes are atomic and a corrupt file is treated as empty.
 */
class MetadataLookupCache(
    private val file: File?,
    private val ttlMillis: Long = 30L * 24 * 60 * 60 * 1_000,
    private val maxEntries: Int = 500,
    private val maxBytes: Int = 8_000_000,
) {
    private data class Entry(val at: Long, val body: String)

    private val entries = LinkedHashMap<String, Entry>()
    private var loaded = false
    private var estimatedBytes = 0L

    private fun estimate(key: String, body: String): Long =
        key.toByteArray(Charsets.UTF_8).size.toLong() +
            body.toByteArray(Charsets.UTF_8).size.toLong() +
            64L

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val source = file ?: return
        try {
            if (!source.isFile || source.length() > maxBytes.toLong() * 2) return
            val text = source.readText()
            if (text.isBlank()) return
            val root = JSONObject(text)
            val json = root.optJSONObject("entries") ?: return
            for (key in json.keys()) {
                val entry = json.optJSONObject(key) ?: continue
                val at = entry.optLong("at", 0L)
                val body = entry.optString("body")
                if (at > 0 && body.isNotBlank()) {
                    entries[key] = Entry(at, body)
                    estimatedBytes += estimate(key, body)
                }
            }
        } catch (_: Exception) {
            entries.clear()
            estimatedBytes = 0L
        }
    }

    @Synchronized
    fun get(key: String, now: Long = System.currentTimeMillis()): String? {
        if (file == null) return null
        ensureLoaded()
        val entry = entries[key] ?: return null
        if (now - entry.at > ttlMillis) {
            entries.remove(key)
            estimatedBytes -= estimate(key, entry.body)
            return null
        }
        return entry.body
    }

    @Synchronized
    fun put(key: String, body: String, now: Long = System.currentTimeMillis()) {
        val target = file ?: return
        if (key.isBlank() || body.isBlank()) return
        ensureLoaded()
        entries.remove(key)?.let { estimatedBytes -= estimate(key, it.body) }
        entries[key] = Entry(now, body)
        estimatedBytes += estimate(key, body)
        while (true) {
            if (entries.size <= maxEntries && estimatedBytes <= maxBytes) break
            val oldest =
                entries.entries.minByOrNull { it.value.at } ?: break
            entries.remove(oldest.key)
            estimatedBytes -= estimate(oldest.key, oldest.value.body)
        }
        try {
            writeAtomically(target, serialize())
        } catch (_: Exception) {
            // Cache writes must never break a lookup.
        }
    }

    @Synchronized
    fun size(): Int {
        ensureLoaded()
        return entries.size
    }

    private fun serialize(): String {
        val root = JSONObject().put("version", 1)
        val json = JSONObject()
        for ((key, entry) in entries) {
            json.put(key, JSONObject().put("at", entry.at).put("body", entry.body))
        }
        root.put("entries", json)
        return root.toString()
    }

    private fun writeAtomically(target: File, text: String) {
        val parent = target.absoluteFile.parentFile ?: return
        parent.mkdirs()
        val temporary = Files.createTempFile(parent.toPath(), ".${target.name}-", ".tmp")
        try {
            Files.write(temporary, text.toByteArray(Charsets.UTF_8))
            try {
                Files.move(
                    temporary,
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
