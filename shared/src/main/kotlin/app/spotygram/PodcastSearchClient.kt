package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

private const val PODCAST_SEARCH_ENDPOINT = "https://itunes.apple.com/search"
private val PODCAST_TOP_CHART_HOSTS =
    listOf(
        "https://rss.applemarketingtools.com/api/v2",
        "https://rss.marketingtools.apple.com/api/v2",
    )
private const val PODCAST_LOOKUP_ENDPOINT = "https://itunes.apple.com/lookup"
private const val PODCAST_SEARCH_LIMIT = 25
private const val PODCAST_TOP_CACHE_TTL_MILLIS = 30 * 60 * 1000L
private const val PODCAST_TOP_FALLBACK_TERM = "podcast"
private const val PODCAST_TOP_PORTUGUESE_FALLBACK_TERM = "notícias"
private const val PODCAST_SEARCH_MAX_BYTES = 1 * 1024 * 1024
private const val PODCAST_SEARCH_CONNECT_TIMEOUT_MILLIS = 10_000
private const val PODCAST_SEARCH_READ_TIMEOUT_MILLIS = 15_000
private const val PODCAST_SEARCH_CACHE_MAX_ENTRIES = 32
private const val PODCAST_SEARCH_READ_BUFFER_BYTES = 8 * 1024
private const val HTTP_PAYLOAD_TOO_LARGE = 413

/**
 * Maps an app locale to the two-letter storefront used by Apple's podcast charts and search.
 * Portuguese locales always default to Portugal because the app ships a PT-PT UI; other languages
 * use a valid locale country when present and otherwise fall back to the United States. The region
 * chips can still select other storefronts such as BR or GB explicitly.
 */
internal fun podcastRegionCode(locale: Locale): String {
    if (locale.language.equals("pt", ignoreCase = true)) return "PT"
    val country = locale.country.uppercase(Locale.ROOT)
    if (country.length == 2 && country.all { char -> char in 'A'..'Z' }) return country
    return "US"
}

data class PodcastSearchResult(
    val collectionId: Long,
    val name: String,
    val publisher: String,
    val feedUrl: String,
    val artworkUrl: String,
    val genre: String,
    val episodeCount: Int,
)

sealed class PodcastSearchOutcome {
    data class Success(val results: List<PodcastSearchResult>) : PodcastSearchOutcome()

    data class Failure(val message: String, val status: Int? = null) : PodcastSearchOutcome()
}

data class PodcastSearchRequest(val url: String)

data class PodcastSearchResponse(val status: Int, val body: String)

fun interface PodcastSearchTransport {
    fun get(request: PodcastSearchRequest): PodcastSearchResponse
}

/** Keyless iTunes Search discovery for podcasts. */
class PodcastSearchClient(
    private val transport: PodcastSearchTransport = HttpPodcastSearchTransport(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { if (it > 0) delay(it) },
    private val minIntervalMillis: Long = 1_000L,
    private val cacheTtlMillis: Long = 10 * 60 * 1000L,
    private val topCacheTtlMillis: Long = PODCAST_TOP_CACHE_TTL_MILLIS,
) {
    private data class CacheEntry(
        val outcome: PodcastSearchOutcome,
        val createdAt: Long,
        val ttlMillis: Long,
    )

    private data class ChartEntry(
        val collectionId: Long,
        val name: String,
        val publisher: String,
        val artwork: String,
        val genre: String,
    )

    private data class LookupEntry(
        val feedUrl: String,
        val name: String,
        val publisher: String,
        val artwork: String,
        val genre: String,
        val episodeCount: Int,
    )

    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, CacheEntry>()
    private var lastRequestAtMillis = Long.MIN_VALUE

    /**
     * Searches Apple's public iTunes Search API. A blank query is an immediate empty success.
     * Results are cached by query/country/limit, uncached requests are spaced by
     * [minIntervalMillis], and no failure escapes as an exception.
     */
    suspend fun search(query: String, countryCode: String? = null): PodcastSearchOutcome {
        val term = query.trim()
        if (term.isEmpty()) return PodcastSearchOutcome.Success(emptyList())
        val country = normalizedCountry(countryCode)
        val key = cacheKey(term, country)
        return mutex.withLock {
            val now = nowMillis()
            cached(key, now)?.let { return@withLock it }
            val wait =
                if (lastRequestAtMillis == Long.MIN_VALUE) 0L
                else minIntervalMillis - (now - lastRequestAtMillis)
            if (wait > 0) sleep(wait)
            val outcome = request(term, country)
            lastRequestAtMillis = maxOf(nowMillis(), lastRequestAtMillis)
            store(key, outcome, lastRequestAtMillis)
            outcome
        }
    }

    /**
     * Loads Apple's public top podcast chart for [countryCode], then resolves feed URLs with the
     * iTunes lookup API. The chart has no feeds, so both requests share one rate-spaced operation.
     * Chart hosts are tried in order until one returns a non-empty chart. When every host fails or
     * has no entries, a same-country iTunes Search fallback ([topFallbackTerm]) supplies discovery
     * instead; another country's chart is never requested. Results keep chart order, are capped at
     * [PODCAST_SEARCH_LIMIT], and successful results are cached under `top:<country>` for
     * [topCacheTtlMillis]. Failures are not cached, so a later call can try again. No failure
     * escapes as an exception.
     */
    suspend fun top(countryCode: String? = null): PodcastSearchOutcome {
        val country = topCountry(countryCode)
        val key = "top:$country"
        return mutex.withLock {
            val now = nowMillis()
            cached(key, now)?.let { return@withLock it }
            val wait =
                if (lastRequestAtMillis == Long.MIN_VALUE) 0L
                else minIntervalMillis - (now - lastRequestAtMillis)
            if (wait > 0) sleep(wait)
            val chartOutcome = requestTop(country)
            lastRequestAtMillis = maxOf(nowMillis(), lastRequestAtMillis)
            val finalOutcome = resolveTopOutcome(chartOutcome, country)
            lastRequestAtMillis = maxOf(nowMillis(), lastRequestAtMillis)
            if (finalOutcome is PodcastSearchOutcome.Success) {
                store(key, finalOutcome, lastRequestAtMillis, topCacheTtlMillis)
            }
            finalOutcome
        }
    }

    private suspend fun resolveTopOutcome(
        chartOutcome: PodcastSearchOutcome,
        country: String,
    ): PodcastSearchOutcome {
        if (chartOutcome is PodcastSearchOutcome.Success && chartOutcome.results.isNotEmpty()) {
            return chartOutcome
        }
        val searchOutcome = request(topFallbackTerm(country), country)
        if (searchOutcome is PodcastSearchOutcome.Success && searchOutcome.results.isNotEmpty()) {
            return searchOutcome
        }
        return when {
            chartOutcome is PodcastSearchOutcome.Failure -> chartOutcome
            searchOutcome is PodcastSearchOutcome.Failure -> searchOutcome
            else -> PodcastSearchOutcome.Failure("no podcasts found for $country")
        }
    }

    private suspend fun requestTop(country: String): PodcastSearchOutcome =
        withContext(Dispatchers.IO) {
            var bestFailure: PodcastSearchOutcome.Failure? = null
            var chart: List<ChartEntry>? = null
            for (host in PODCAST_TOP_CHART_HOSTS) {
                val chartResponse =
                    try {
                        transport.get(PodcastSearchRequest(buildTopChartUrl(host, country)))
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Exception) {
                        if (bestFailure == null) {
                            bestFailure =
                                PodcastSearchOutcome.Failure(
                                    error.message?.takeIf { it.isNotBlank() }
                                        ?: "top charts request failed",
                                )
                        }
                        continue
                    }
                if (chartResponse.status !in 200..299) {
                    if (bestFailure == null) {
                        bestFailure =
                            PodcastSearchOutcome.Failure(
                                statusMessage(chartResponse.status),
                                chartResponse.status,
                            )
                    }
                    continue
                }
                val parsed =
                    try {
                        parseChart(chartResponse.body)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        if (bestFailure == null) {
                            bestFailure =
                                PodcastSearchOutcome.Failure(
                                    "invalid top charts response",
                                    chartResponse.status,
                                )
                        }
                        continue
                    }
                if (parsed.isEmpty()) continue
                chart = parsed
                break
            }
            val chartEntries = chart
            if (chartEntries == null) {
                return@withContext bestFailure ?: PodcastSearchOutcome.Success(emptyList())
            }
            val ids = chartEntries.map { it.collectionId }.distinct()
            val lookupResponse =
                try {
                    transport.get(PodcastSearchRequest(buildLookupUrl(ids, country)))
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    return@withContext PodcastSearchOutcome.Failure(
                        error.message?.takeIf { it.isNotBlank() } ?: "podcast lookup request failed",
                    )
                }
            if (lookupResponse.status !in 200..299) {
                return@withContext PodcastSearchOutcome.Failure(
                    statusMessage(lookupResponse.status),
                    lookupResponse.status,
                )
            }
            val lookup =
                try {
                    parseLookup(lookupResponse.body)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    return@withContext PodcastSearchOutcome.Failure(
                        "invalid podcast lookup response",
                        lookupResponse.status,
                    )
                }
            PodcastSearchOutcome.Success(mergeTop(chartEntries, lookup))
        }

    private suspend fun request(term: String, country: String?): PodcastSearchOutcome =
        withContext(Dispatchers.IO) {
            val response =
                try {
                    transport.get(PodcastSearchRequest(buildUrl(term, country)))
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    return@withContext PodcastSearchOutcome.Failure(
                        error.message?.takeIf { it.isNotBlank() } ?: "search request failed",
                    )
                }
            if (response.status !in 200..299) {
                return@withContext PodcastSearchOutcome.Failure(
                    statusMessage(response.status),
                    response.status,
                )
            }
            val results =
                try {
                    parseResults(response.body)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    return@withContext PodcastSearchOutcome.Failure(
                        "invalid search response",
                        response.status,
                    )
                }
            PodcastSearchOutcome.Success(results)
        }

    private fun parseResults(body: String): List<PodcastSearchResult> {
        val array = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val results = mutableListOf<PodcastSearchResult>()
        val collectionIds = HashSet<Long>()
        val feedUrls = HashSet<String>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val kind = item.optString("kind").trim()
            if (kind.isNotEmpty() && !kind.equals("podcast", ignoreCase = true)) continue
            val rawFeed = item.optString("feedUrl").trim()
            if (rawFeed.isEmpty()) continue
            val feedUrl = podcastNormalizeFeedUrl(rawFeed) ?: continue
            val collectionId = item.optLong("collectionId", 0L)
            if (collectionId > 0L && collectionId in collectionIds) continue
            if (feedUrl in feedUrls) continue
            if (collectionId > 0L) collectionIds.add(collectionId)
            feedUrls.add(feedUrl)
            val name =
                item.optString("collectionName").trim().ifBlank {
                    item.optString("trackName").trim()
                }
            if (name.isEmpty()) continue
            val artwork =
                podcastArtwork(
                    item.optString("artworkUrl600").trim().ifBlank {
                        item.optString("artworkUrl100").trim()
                    }
                )
            results +=
                PodcastSearchResult(
                    collectionId = collectionId,
                    name = name,
                    publisher = item.optString("artistName").trim(),
                    feedUrl = feedUrl,
                    artworkUrl = artwork,
                    genre = item.optString("primaryGenreName").trim(),
                    episodeCount = item.optInt("trackCount", 0).coerceAtLeast(0),
                )
            if (results.size >= PODCAST_SEARCH_LIMIT) break
        }
        return results
    }

    private fun parseChart(body: String): List<ChartEntry> {
        val feed = JSONObject(body).optJSONObject("feed") ?: throw JSONException("missing feed")
        val array = feed.optJSONArray("results") ?: throw JSONException("missing chart results")
        val entries = mutableListOf<ChartEntry>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val collectionId = item.optString("id").trim().toLongOrNull() ?: continue
            val name = item.optString("name").trim()
            if (name.isEmpty()) continue
            entries +=
                ChartEntry(
                    collectionId = collectionId,
                    name = name,
                    publisher = item.optString("artistName").trim(),
                    artwork = podcastArtwork(item.optString("artworkUrl100").trim()),
                    genre = firstGenre(item),
                )
        }
        return entries
    }

    private fun firstGenre(item: JSONObject): String {
        val genres = item.optJSONArray("genres") ?: return ""
        for (index in 0 until genres.length()) {
            val genre = genres.optJSONObject(index) ?: continue
            val name = genre.optString("name").trim()
            if (name.isNotEmpty()) return name
        }
        return ""
    }

    private fun parseLookup(body: String): Map<Long, LookupEntry> {
        val array = JSONObject(body).optJSONArray("results") ?: throw JSONException("missing lookup results")
        val entries = LinkedHashMap<Long, LookupEntry>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val collectionId = item.optLong("collectionId", 0L)
            if (collectionId <= 0L) continue
            val feedUrl = topFeedUrl(item.optString("feedUrl")) ?: continue
            entries[collectionId] =
                LookupEntry(
                    feedUrl = feedUrl,
                    name =
                        item.optString("collectionName").trim().ifBlank {
                            item.optString("trackName").trim()
                        },
                    publisher = item.optString("artistName").trim(),
                    artwork =
                        podcastArtwork(
                            item.optString("artworkUrl600").trim().ifBlank {
                                item.optString("artworkUrl100").trim()
                            }
                        ),
                    genre = item.optString("primaryGenreName").trim(),
                    episodeCount = item.optInt("trackCount", 0).coerceAtLeast(0),
                )
        }
        return entries
    }

    private fun mergeTop(
        chart: List<ChartEntry>,
        lookup: Map<Long, LookupEntry>,
    ): List<PodcastSearchResult> {
        val results = mutableListOf<PodcastSearchResult>()
        val collectionIds = HashSet<Long>()
        val feedUrls = HashSet<String>()
        for (entry in chart) {
            val detail = lookup[entry.collectionId] ?: continue
            if (!collectionIds.add(entry.collectionId)) continue
            if (!feedUrls.add(detail.feedUrl)) continue
            results +=
                PodcastSearchResult(
                    collectionId = entry.collectionId,
                    name = entry.name.ifBlank { detail.name },
                    publisher = entry.publisher.ifBlank { detail.publisher },
                    feedUrl = detail.feedUrl,
                    artworkUrl = detail.artwork.ifBlank { entry.artwork },
                    genre = detail.genre.ifBlank { entry.genre },
                    episodeCount = detail.episodeCount,
                )
            if (results.size >= PODCAST_SEARCH_LIMIT) break
        }
        return results
    }

    private fun topFeedUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        return podcastNormalizeFeedUrl(trimmed)
    }

    private fun cached(key: String, now: Long): PodcastSearchOutcome? {
        val entry = cache[key] ?: return null
        if (now - entry.createdAt < entry.ttlMillis) return entry.outcome
        cache.remove(key)
        return null
    }

    private fun store(
        key: String,
        outcome: PodcastSearchOutcome,
        now: Long,
        ttlMillis: Long = cacheTtlMillis,
    ) {
        cache.remove(key)
        cache[key] = CacheEntry(outcome, now, ttlMillis)
        val iterator = cache.keys.iterator()
        while (cache.size > PODCAST_SEARCH_CACHE_MAX_ENTRIES && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    private fun normalizedCountry(value: String?): String? {
        val country = value?.trim().orEmpty().uppercase(Locale.ROOT)
        return country.takeIf { it.length == 2 && it.all { char -> char in 'A'..'Z' } }
    }

    private fun topCountry(value: String?): String =
        normalizedCountry(value)
            ?: normalizedCountry(Locale.getDefault().country)
            ?: "US"

    private fun topFallbackTerm(country: String): String =
        if (country == "PT" || country == "BR") PODCAST_TOP_PORTUGUESE_FALLBACK_TERM
        else PODCAST_TOP_FALLBACK_TERM

    private fun cacheKey(term: String, country: String?): String =
        "${term.lowercase(Locale.ROOT)}|${country.orEmpty()}|$PODCAST_SEARCH_LIMIT"

    private fun buildTopChartUrl(host: String, country: String): String =
        "$host/${country.lowercase(Locale.ROOT)}/podcasts/top/" +
            "$PODCAST_SEARCH_LIMIT/podcasts.json"

    private fun buildLookupUrl(ids: List<Long>, country: String): String =
        buildString {
            append(PODCAST_LOOKUP_ENDPOINT)
            append("?id=")
            append(URLEncoder.encode(ids.joinToString(","), Charsets.UTF_8.name()))
            append("&entity=podcast&country=")
            append(URLEncoder.encode(country, Charsets.UTF_8.name()))
        }

    private fun buildUrl(term: String, country: String?): String =
        buildString {
            append(PODCAST_SEARCH_ENDPOINT)
            append("?term=")
            append(URLEncoder.encode(term, Charsets.UTF_8.name()))
            append("&media=podcast&entity=podcast&limit=")
            append(PODCAST_SEARCH_LIMIT)
            if (country != null) {
                append("&country=")
                append(URLEncoder.encode(country, Charsets.UTF_8.name()))
            }
        }

    private fun statusMessage(status: Int): String =
        when {
            status == 403 -> "search access denied"
            status == 429 -> "search rate limited"
            status == 404 -> "search not found"
            status in 500..599 -> "search server error"
            else -> "HTTP $status"
        }
}

/** [PodcastSearchTransport] backed by [HttpURLConnection] with HTTPS and size bounds. */
class HttpPodcastSearchTransport : PodcastSearchTransport {
    override fun get(request: PodcastSearchRequest): PodcastSearchResponse {
        val target = URL(request.url)
        if (!target.protocol.equals("https", ignoreCase = true)) {
            throw IOException("HTTPS required")
        }
        val connection = target.openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = PODCAST_SEARCH_CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = PODCAST_SEARCH_READ_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (connection.contentLengthLong > PODCAST_SEARCH_MAX_BYTES) {
                PodcastSearchResponse(HTTP_PAYLOAD_TOO_LARGE, "")
            } else {
                val stream =
                    if (status in 200..299) connection.inputStream else connection.errorStream
                val bytes = stream?.use { readBounded(it) }
                if (bytes == null) {
                    PodcastSearchResponse(HTTP_PAYLOAD_TOO_LARGE, "")
                } else {
                    PodcastSearchResponse(status, bytes.toString(Charsets.UTF_8))
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: InputStream): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(PODCAST_SEARCH_READ_BUFFER_BYTES)
        var total = 0
        while (true) {
            val remaining = PODCAST_SEARCH_MAX_BYTES + 1 - total
            if (remaining <= 0) return null
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) return output.toByteArray()
            total += read
            if (total > PODCAST_SEARCH_MAX_BYTES) return null
            output.write(buffer, 0, read)
        }
    }
}
