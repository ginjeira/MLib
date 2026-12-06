package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class KnowledgeRelease(
    val date: String,
    val kind: String,
    val url: String,
    val genres: String,
)

data class KnowledgeInfo(
    val summary: String,
    val sourceNames: String,
    val sourceUrl: String,
    val releaseDate: String = "",
    val kind: String = "",
    val genres: String = "",
    val fetchedAt: Long = 0,
)

private const val MIN_MUSICBRAINZ_SCORE = 80
private val DIACRITICS = Regex("\\p{M}+")
private val NON_ALPHANUMERIC = Regex("[^a-z0-9]+")

/** Normalizes provider text so relevance checks ignore case, accents and punctuation. */
private fun normalizeKnowledgeText(value: String): String =
    java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKD)
        .replace(DIACRITICS, "")
        .lowercase()
        .replace(NON_ALPHANUMERIC, " ")
        .trim()

private fun normalizedContains(haystack: String, needle: String): Boolean {
    val left = normalizeKnowledgeText(haystack)
    val right = normalizeKnowledgeText(needle)
    if (right.isBlank()) return true
    if (left.isBlank()) return false
    return left == right || left.contains(right) || right.contains(left)
}

private fun normalizedArtistEquals(value: String, expected: String): Boolean =
    normalizeKnowledgeText(value) == normalizeKnowledgeText(expected)

private fun artistCreditMatches(group: JSONObject, artist: String): Boolean {
    if (artist.isBlank()) return true
    val credits = group.optJSONArray("artist-credit") ?: return false
    for (i in 0 until credits.length()) {
        val credit = credits.optJSONObject(i) ?: continue
        val name = credit.optString("name")
        val creditedArtist = credit.optJSONObject("artist")?.optString("name").orEmpty()
        if (normalizedArtistEquals(name, artist) || normalizedArtistEquals(creditedArtist, artist)) return true
    }
    return false
}

private fun releaseGroupIsRelevant(
    group: JSONObject,
    artist: String?,
    title: String?,
): Boolean {
    if (group.optInt("score", 0) < MIN_MUSICBRAINZ_SCORE) return false
    if (artist != null && !artistCreditMatches(group, artist)) return false
    if (title != null && !normalizedContains(group.optString("title"), title)) return false
    return true
}

private fun releaseFrom(group: JSONObject): KnowledgeRelease {
    val date = group.optString("first-release-date").take(10)
    val kind = group.optString("primary-type")
    val id = group.optString("id")
    val genres =
        group.optJSONArray("tags")
            ?.let { tags ->
                buildList {
                    for (i in 0 until minOf(tags.length(), 4)) {
                        tags.optJSONObject(i)?.optString("name")?.takeIf(String::isNotBlank)
                            ?.let(::add)
                    }
                }.joinToString(", ")
            }
            .orEmpty()
    return KnowledgeRelease(
        date = date,
        kind = kind,
        url = if (id.isBlank()) "" else "https://musicbrainz.org/release-group/$id",
        genres = genres,
    )
}

/**
 * Parses a MusicBrainz release-group search response. When [artist] or [title] is
 * supplied, the candidate must have an acceptable score and match the requested
 * artist credit (and title) before it can be shown or cached.
 */
fun parseReleaseGroup(json: JSONObject, artist: String? = null, title: String? = null): KnowledgeRelease? {
    val groups = json.optJSONArray("release-groups") ?: return null
    val expectedArtist = artist?.takeIf(String::isNotBlank)
    val expectedTitle = title?.takeIf(String::isNotBlank)
    if (expectedArtist == null && expectedTitle == null) {
        return groups.optJSONObject(0)?.let(::releaseFrom)?.takeIf {
            it.date.isNotBlank() || it.kind.isNotBlank() || it.genres.isNotBlank()
        }
    }
    for (i in 0 until groups.length()) {
        val group = groups.optJSONObject(i) ?: continue
        if (!releaseGroupIsRelevant(group, expectedArtist, expectedTitle)) continue
        val release = releaseFrom(group)
        if (release.date.isNotBlank() || release.kind.isNotBlank() || release.genres.isNotBlank()) {
            return release
        }
    }
    return null
}

/** Parses the first page title of a Wikipedia search response. */
fun parseWikipediaPage(search: JSONObject): String? =
    search.optJSONObject("query")
        ?.optJSONArray("search")
        ?.optJSONObject(0)
        ?.optString("title")
        ?.takeIf(String::isNotBlank)

private fun normalizePageTitle(value: String): String =
    java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKD)
        .replace(DIACRITICS, "")
        .lowercase()
        .trim()
        .replace(Regex("\\s+"), " ")

/**
 * A Wikipedia page matches when its title is the term or uses it as the subject
 * with a disambiguator ("(album)", "(band)"). A page that merely starts with the
 * same word (for example "Discovery Channel") is not a match.
 */
private fun wikipediaTitleMatchesTerm(title: String, term: String): Boolean {
    val normalizedTitle = normalizePageTitle(title)
    val normalizedTerm = normalizePageTitle(term)
    if (normalizedTerm.isBlank() || normalizedTitle.isBlank()) return false
    if (normalizedTitle == normalizedTerm) return true
    if (!normalizedTitle.startsWith("$normalizedTerm ")) return false
    val suffix = normalizedTitle.removePrefix("$normalizedTerm ").trimStart()
    return suffix.startsWith("(") || suffix.startsWith("[") ||
        suffix.startsWith(":") || suffix.startsWith("-")
}

private fun wikipediaTitleMatches(title: String, artist: String, album: String): Boolean =
    when {
        album.isNotBlank() -> wikipediaTitleMatchesTerm(title, album)
        artist.isNotBlank() -> wikipediaTitleMatchesTerm(title, artist)
        else -> false
    }

/**
 * Selects the first Wikipedia search result whose page title matches the album
 * (or the artist when no album is being looked up). Unrelated hits are ignored.
 */
fun selectWikipediaPage(search: JSONObject, artist: String, album: String): String? {
    if (artist.isBlank() && album.isBlank()) return null
    val results = search.optJSONObject("query")?.optJSONArray("search") ?: return null
    for (i in 0 until results.length()) {
        val title = results.optJSONObject(i)?.optString("title")?.takeIf(String::isNotBlank)
            ?: continue
        if (wikipediaTitleMatches(title, artist, album)) return title
    }
    return null
}

/** Parses a Wikipedia REST summary, falling back to a generated article URL. */
fun parseWikipediaSummary(
    summary: JSONObject,
    fallbackUrl: String,
): Pair<String, String>? {
    val extract = summary.optString("extract").takeIf(String::isNotBlank) ?: return null
    val url =
        summary.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page")
            .orEmpty()
            .ifBlank { fallbackUrl }
    return extract to url
}

private fun artistIsRelevant(artist: JSONObject, expectedName: String): Boolean {
    if (expectedName.isBlank()) return true
    if (artist.optInt("score", 0) < MIN_MUSICBRAINZ_SCORE) return false
    return normalizedArtistEquals(artist.optString("name"), expectedName)
}

private fun artistFrom(artist: JSONObject): KnowledgeRelease {
    val lifeSpan = artist.optJSONObject("life-span")
    val begin = lifeSpan?.optString("begin").orEmpty().take(10)
    val end = lifeSpan?.optString("end").orEmpty().take(10)
    val date = listOf(begin, end).filter(String::isNotBlank).joinToString("–")
    val kind = artist.optString("type")
    val id = artist.optString("id")
    val genres =
        artist.optJSONArray("tags")
            ?.let { tags ->
                buildList {
                    for (i in 0 until minOf(tags.length(), 4)) {
                        tags.optJSONObject(i)?.optString("name")?.takeIf(String::isNotBlank)
                            ?.let(::add)
                    }
                }.joinToString(", ")
            }
            .orEmpty()
    return KnowledgeRelease(
        date = date,
        kind = kind,
        url = if (id.isBlank()) "" else "https://musicbrainz.org/artist/$id",
        genres = genres,
    )
}

/**
 * Parses a MusicBrainz artist search response. When [expectedName] is supplied,
 * the score and artist name must match before the result is accepted.
 */
fun parseArtist(json: JSONObject, expectedName: String? = null): KnowledgeRelease? {
    val artists = json.optJSONArray("artists") ?: return null
    val expected = expectedName?.takeIf(String::isNotBlank)
    for (i in 0 until artists.length()) {
        val artist = artists.optJSONObject(i) ?: continue
        if (expected != null && !artistIsRelevant(artist, expected)) continue
        val release = artistFrom(artist)
        if (release.date.isNotBlank() || release.kind.isNotBlank() || release.genres.isNotBlank()) {
            return release
        }
    }
    return null
}

/** Reads at most [maxBytes] without allocating an unbounded response. */
internal fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
    require(maxBytes > 0)
    val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
    val buffer = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        total += count
        if (total > maxBytes) throw IOException("Response too large")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

/** Small in-memory negative cache so a failed lookup is not repeated immediately. */
internal class KnowledgeMissCache(
    private val ttlMillis: Long = 15L * 60 * 1000,
    private val maxEntries: Int = 256,
) {
    private val entries = LinkedHashMap<String, Long>()

    @Synchronized
    fun contains(key: String, now: Long = System.currentTimeMillis()): Boolean {
        val at = entries[key] ?: return false
        if (now - at > ttlMillis) {
            entries.remove(key)
            return false
        }
        return true
    }

    @Synchronized
    fun put(key: String, now: Long = System.currentTimeMillis()) {
        entries[key] = now
        while (entries.size > maxEntries) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun size(): Int = entries.size
}

object Knowledge {
    private const val MAX_RESPONSE_BYTES = 1_000_000
    private const val MUSICBRAINZ_INTERVAL_MILLIS = 1_100L
    private const val MUSICBRAINZ_LIMIT = 5

    private val requestLock = Mutex()
    private var nextMusicBrainzAt = 0L
    private val misses = KnowledgeMissCache()

    private fun appLanguage(): String =
        runCatching { AppText.platform.locale.language }
            .getOrDefault("en")
            .let { if (it.lowercase().startsWith("pt")) "pt" else "en" }

    private fun musicBrainzSource() = tr(R.string.knowledge_source_musicbrainz)
    private fun wikipediaSource() = tr(R.string.knowledge_source_wikipedia)

    /** MusicBrainz types are English facts; localize the fixed vocabulary only. */
    private fun localizedType(kind: String): String =
        when (kind.lowercase()) {
            "album" -> tr(R.string.knowledge_type_album)
            "single" -> tr(R.string.knowledge_type_single)
            "ep" -> tr(R.string.knowledge_type_ep)
            "broadcast" -> tr(R.string.knowledge_type_broadcast)
            "other" -> tr(R.string.knowledge_type_other)
            "group" -> tr(R.string.knowledge_type_group)
            "person" -> tr(R.string.knowledge_type_person)
            "orchestra" -> tr(R.string.knowledge_type_orchestra)
            "choir" -> tr(R.string.knowledge_type_choir)
            "character" -> tr(R.string.knowledge_type_character)
            else -> kind
        }

    /** Optional on-disk cache; hosts set this once at startup. */
    @Volatile
    var cache: KnowledgeCache? = null

    suspend fun album(artist: String, title: String): KnowledgeInfo? = withContext(Dispatchers.IO) {
        val term = listOf(artist, title).filter(String::isNotBlank).joinToString(" ").trim()
        if (term.isBlank()) return@withContext null
        val language = appLanguage()
        val key = "$language|" + listOf(artist, title).joinToString("|").trim().lowercase()
        cache?.get(key)?.let { return@withContext it }
        if (misses.contains(key)) return@withContext null
        val mb = quietly { musicBrainz(artist, title) }
        val wiki = quietly { wikipedia(term, language, artist, title) }
        if (mb == null && wiki == null) {
            misses.put(key)
            return@withContext null
        }
        val info =
            KnowledgeInfo(
                summary = wiki?.first.orEmpty(),
                sourceNames = listOfNotNull(
                    musicBrainzSource().takeIf { mb != null },
                    wikipediaSource().takeIf { wiki != null },
                ).joinToString(" · "),
                sourceUrl = wiki?.second ?: mb?.url.orEmpty(),
                releaseDate = mb?.date.orEmpty(),
                kind = mb?.kind?.let(::localizedType).orEmpty(),
                genres = mb?.genres.orEmpty(),
                fetchedAt = System.currentTimeMillis(),
            )
        cache?.put(key, info)
        info
    }

    suspend fun artist(name: String): KnowledgeInfo? = withContext(Dispatchers.IO) {
        val term = name.trim()
        if (term.isBlank()) return@withContext null
        val language = appLanguage()
        val key = "$language|artist|${term.lowercase()}"
        cache?.get(key)?.let { return@withContext it }
        if (misses.contains(key)) return@withContext null
        val mb = quietly { musicBrainzArtist(term) }
        val wiki = quietly { wikipedia(term, language, term, "") }
        if (mb == null && wiki == null) {
            misses.put(key)
            return@withContext null
        }
        val info =
            KnowledgeInfo(
                summary = wiki?.first.orEmpty(),
                sourceNames = listOfNotNull(
                    musicBrainzSource().takeIf { mb != null },
                    wikipediaSource().takeIf { wiki != null },
                ).joinToString(" · "),
                sourceUrl = wiki?.second ?: mb?.url.orEmpty(),
                releaseDate = mb?.date.orEmpty(),
                kind = mb?.kind?.let(::localizedType).orEmpty(),
                genres = mb?.genres.orEmpty(),
                fetchedAt = System.currentTimeMillis(),
            )
        cache?.put(key, info)
        info
    }

    private suspend fun musicBrainzArtist(name: String): KnowledgeRelease? {
        val query = "artist:\"" + name.replace("\"", "") + "\""
        val json =
            fetch(
                "https://musicbrainz.org/ws/2/artist/?query=${encode(query)}&fmt=json&limit=$MUSICBRAINZ_LIMIT"
            )
        return parseArtist(json, name)
    }

    private suspend fun <T> quietly(block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private suspend fun throttleMusicBrainz(url: String) {
        if (!URL(url).host.endsWith("musicbrainz.org")) return
        val waitMillis =
            requestLock.withLock {
                val now = System.currentTimeMillis()
                val start = maxOf(now, nextMusicBrainzAt)
                nextMusicBrainzAt = start + MUSICBRAINZ_INTERVAL_MILLIS
                start - now
            }
        if (waitMillis > 0) delay(waitMillis)
    }

    private suspend fun fetch(url: String): JSONObject {
        throttleMusicBrainz(url)
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty(
                "User-Agent",
                "MLib/1.0 (https://github.com/ginjeira/MLib)",
            )
            if (connection.responseCode !in 200..299) error("HTTP ${connection.responseCode}")
            if (connection.contentLengthLong > MAX_RESPONSE_BYTES) error("Response too large")
            val body =
                connection.inputStream.use { input ->
                    readBounded(input, MAX_RESPONSE_BYTES).toString(Charsets.UTF_8)
                }
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private suspend fun musicBrainz(
        artist: String,
        title: String,
    ): KnowledgeRelease? {
        val query = buildString {
            append("releasegroup:\"")
            append(title.replace("\"", ""))
            append("\"")
            if (artist.isNotBlank()) {
                append(" AND artist:\"")
                append(artist.replace("\"", ""))
                append("\"")
            }
        }
        val json =
            fetch(
                "https://musicbrainz.org/ws/2/release-group/?query=${encode(query)}&fmt=json&limit=$MUSICBRAINZ_LIMIT"
            )
        return parseReleaseGroup(json, artist, title)
    }

    private suspend fun wikipedia(
        term: String,
        language: String,
        artist: String,
        album: String,
    ): Pair<String, String>? {
        val domains =
            if (language == "pt") {
                listOf("pt.wikipedia.org", "en.wikipedia.org")
            } else {
                listOf("en.wikipedia.org")
            }
        for (domain in domains) {
            try {
                val search =
                    fetch(
                        "https://$domain/w/api.php?action=query&list=search&srsearch=${encode(term)}&format=json&srlimit=5"
                    )
                val page = selectWikipediaPage(search, artist, album) ?: continue
                val slug = encode(page.replace(' ', '_'))
                val summary = fetch("https://$domain/api/rest_v1/page/summary/$slug")
                parseWikipediaSummary(summary, "https://$domain/wiki/$slug")?.let { return it }
            } catch (_: Exception) {
                continue
            }
        }
        return null
    }
}

/** On-disk cache for album knowledge, keyed by artist and title with a TTL. */
class KnowledgeCache(
    private val file: File?,
    private val ttlMillis: Long = 30L * 24 * 60 * 60 * 1000,
    private val maxEntries: Int = 300,
    private val maxBytes: Int = 1_000_000,
) {
    companion object {
        const val MAX_SUMMARY_CHARS = 4_000
        const val MAX_SOURCES_CHARS = 256
        const val MAX_URL_CHARS = 2_048
        const val MAX_GENRES_CHARS = 256
    }

    private fun read(): JSONObject =
        try {
            val source = file ?: return JSONObject()
            if (!source.isFile || source.length() > maxBytes.toLong() * 2) return JSONObject()
            val text = source.readText()
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } catch (_: Exception) {
            JSONObject()
        }

    @Synchronized
    fun get(key: String, now: Long = System.currentTimeMillis()): KnowledgeInfo? {
        if (file == null) return null
        val entry = read().optJSONObject("entries")?.optJSONObject(key) ?: return null
        val at = entry.optLong("at", 0)
        if (at <= 0 || now - at > ttlMillis) return null
        val info = entry.optJSONObject("info") ?: return null
        val summary = info.optString("summary").take(MAX_SUMMARY_CHARS)
        val date = info.optString("date").take(32)
        val kind = info.optString("kind").take(64)
        if (summary.isBlank() && date.isBlank() && kind.isBlank()) return null
        return KnowledgeInfo(
            summary = summary,
            sourceNames = info.optString("sources").take(MAX_SOURCES_CHARS),
            sourceUrl = info.optString("url").take(MAX_URL_CHARS),
            releaseDate = date,
            kind = kind,
            genres = info.optString("genres").take(MAX_GENRES_CHARS),
            fetchedAt = info.optLong("fetched", at),
        )
    }

    @Synchronized
    fun put(key: String, info: KnowledgeInfo, now: Long = System.currentTimeMillis()) {
        val target = file ?: return
        val summary = info.summary.take(MAX_SUMMARY_CHARS)
        val date = info.releaseDate.take(32)
        val kind = info.kind.take(64)
        if (summary.isBlank() && date.isBlank() && kind.isBlank()) return
        val root = read()
        val entries = root.optJSONObject("entries") ?: JSONObject().also { root.put("entries", it) }
        entries.put(
            key,
            JSONObject().put("at", now).put(
                "info",
                JSONObject()
                    .put("summary", summary)
                    .put("sources", info.sourceNames.take(MAX_SOURCES_CHARS))
                    .put("url", info.sourceUrl.take(MAX_URL_CHARS))
                    .put("date", date)
                    .put("kind", kind)
                    .put("genres", info.genres.take(MAX_GENRES_CHARS))
                    .put("fetched", info.fetchedAt),
            ),
        )
        // Bound both entry count and serialized bytes, not just the number of keys.
        while (true) {
            root.put("version", 1)
            val serialized = root.toString()
            if (entries.length() <= maxEntries &&
                serialized.toByteArray(Charsets.UTF_8).size <= maxBytes
            ) {
                break
            }
            val oldest =
                entries.keys().asSequence().minByOrNull {
                    entries.optJSONObject(it)?.optLong("at", 0) ?: 0
                } ?: break
            entries.remove(oldest)
        }
        try {
            writeAtomically(target, root.put("version", 1).toString())
        } catch (_: Exception) {
            // A cache write failure must never break the lookup.
        }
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
