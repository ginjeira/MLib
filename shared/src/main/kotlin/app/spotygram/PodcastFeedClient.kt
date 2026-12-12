package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PodcastFeedRequest(
    val url: String,
    val etag: String = "",
    val lastModified: String = "",
)

data class PodcastFeedResponse(
    val status: Int,
    val body: String = "",
    val finalUrl: String = "",
    val etag: String = "",
    val lastModified: String = "",
    val contentType: String = "",
)

fun interface PodcastFeedTransport {
    fun fetch(request: PodcastFeedRequest): PodcastFeedResponse
}

sealed class PodcastFetchResult {
    data class Success(
        val feed: PodcastFeed,
        val etag: String,
        val lastModified: String,
    ) : PodcastFetchResult()

    object NotModified : PodcastFetchResult()

    data class Failure(val message: String, val status: Int? = null) : PodcastFetchResult()
}

interface PodcastFeedSource {
    suspend fun fetch(url: String, etag: String, lastModified: String): PodcastFetchResult
}

class PodcastFeedClient(
    private val transport: PodcastFeedTransport = HttpPodcastFeedTransport(),
    private val parser: (String, String) -> PodcastFeed = PodcastFeedParser::parse,
) : PodcastFeedSource {
    override suspend fun fetch(
        url: String,
        etag: String,
        lastModified: String,
    ): PodcastFetchResult {
        val normalized = podcastNormalizeFeedUrl(url)
            ?: return PodcastFetchResult.Failure("invalid feed URL")
        return withContext(Dispatchers.IO) {
            val response =
                try {
                    transport.fetch(PodcastFeedRequest(normalized, etag, lastModified))
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    return@withContext PodcastFetchResult.Failure(
                        error.message?.takeIf { it.isNotBlank() } ?: "feed request failed",
                    )
                }
            when {
                response.status == HTTP_NOT_MODIFIED -> PodcastFetchResult.NotModified
                response.status in 200..299 -> successResult(response, normalized)
                response.status in 300..399 ->
                    PodcastFetchResult.Failure("redirect not followed", response.status)
                else -> PodcastFetchResult.Failure(statusMessage(response.status), response.status)
            }
        }
    }

    private fun successResult(
        response: PodcastFeedResponse,
        requestedUrl: String,
    ): PodcastFetchResult {
        val finalUrl = response.finalUrl.ifBlank { requestedUrl }
        if (!finalUrl.startsWith("https://", ignoreCase = true)) {
            return PodcastFetchResult.Failure("feed URL must use HTTPS")
        }
        if (isHtml(response.contentType)) {
            return PodcastFetchResult.Failure("not a feed", response.status)
        }
        if (response.body.isBlank()) {
            return PodcastFetchResult.Failure("empty feed", response.status)
        }
        val feed =
            try {
                parser(response.body, requestedUrl)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                return PodcastFetchResult.Failure(
                    error.message?.takeIf { it.isNotBlank() } ?: "invalid feed",
                    response.status,
                )
            }
        return PodcastFetchResult.Success(feed, response.etag, response.lastModified)
    }

    private fun isHtml(contentType: String): Boolean =
        contentType.substringBefore(';').trim().equals("text/html", ignoreCase = true)

    private fun statusMessage(status: Int): String =
        when (status) {
            401, 403 -> "feed access denied"
            404 -> "feed not found"
            413 -> "feed too large"
            in 500..599 -> "feed server error"
            else -> "HTTP $status"
        }

    private companion object {
        const val HTTP_NOT_MODIFIED = 304
    }
}

class HttpPodcastFeedTransport : PodcastFeedTransport {
    override fun fetch(request: PodcastFeedRequest): PodcastFeedResponse {
        val target = URL(request.url)
        if (!target.protocol.equals("https", ignoreCase = true)) {
            throw IOException("HTTPS required")
        }
        val connection = target.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", RADIO_USER_AGENT)
            connection.setRequestProperty("Accept", FEED_ACCEPT)
            if (request.etag.isNotBlank()) {
                connection.setRequestProperty("If-None-Match", request.etag)
            }
            if (request.lastModified.isNotBlank()) {
                connection.setRequestProperty("If-Modified-Since", request.lastModified)
            }
            val status = connection.responseCode
            val finalUrl = connection.url?.toString().orEmpty()
            if (finalUrl.isNotEmpty() &&
                !finalUrl.startsWith("https://", ignoreCase = true)
            ) {
                throw IOException("cleartext feed URL")
            }
            val etag = connection.getHeaderField("ETag").orEmpty()
            val lastModified = connection.getHeaderField("Last-Modified").orEmpty()
            val contentType = connection.contentType.orEmpty()
            if (status == HTTP_NOT_MODIFIED) {
                return PodcastFeedResponse(
                    status = status,
                    finalUrl = finalUrl,
                    etag = etag,
                    lastModified = lastModified,
                    contentType = contentType,
                )
            }
            if (connection.contentLengthLong > MAX_FEED_BYTES) {
                return PodcastFeedResponse(
                    status = HTTP_PAYLOAD_TOO_LARGE,
                    finalUrl = finalUrl,
                    etag = etag,
                    lastModified = lastModified,
                    contentType = contentType,
                )
            }
            val stream =
                if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = if (stream == null) ByteArray(0) else stream.use { readBounded(it) }
            if (bytes == null) {
                return PodcastFeedResponse(
                    status = HTTP_PAYLOAD_TOO_LARGE,
                    finalUrl = finalUrl,
                    etag = etag,
                    lastModified = lastModified,
                    contentType = contentType,
                )
            }
            return PodcastFeedResponse(
                status = status,
                body = decode(bytes, contentType),
                finalUrl = finalUrl,
                etag = etag,
                lastModified = lastModified,
                contentType = contentType,
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: InputStream): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        var total = 0
        while (true) {
            val remaining = MAX_FEED_BYTES + 1 - total
            if (remaining <= 0) return null
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) return output.toByteArray()
            total += read
            if (total > MAX_FEED_BYTES) return null
            output.write(buffer, 0, read)
        }
    }

    private fun decode(bytes: ByteArray, contentType: String): String {
        val charset = charsetFrom(contentType) ?: Charsets.UTF_8
        var text = String(bytes, charset)
        if (charset.name().equals("UTF-8", ignoreCase = true) &&
            text.indexOf(REPLACEMENT_CHAR) >= 0
        ) {
            text = String(bytes, Charsets.ISO_8859_1)
        }
        if (text.startsWith(BOM)) text = text.substring(1)
        return text
    }

    private fun charsetFrom(contentType: String): Charset? {
        val match = CHARSET.find(contentType) ?: return null
        return runCatching {
            Charset.forName(match.groupValues[1].trim('"', '\''))
        }.getOrNull()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val READ_TIMEOUT_MILLIS = 20_000
        const val MAX_FEED_BYTES = PodcastFeedParser.MAX_FEED_BYTES
        const val HTTP_NOT_MODIFIED = 304
        const val HTTP_PAYLOAD_TOO_LARGE = 413
        const val READ_BUFFER_BYTES = 8 * 1024
        const val FEED_ACCEPT =
            "application/rss+xml, application/atom+xml, application/xml, text/xml, */*;q=0.5"
        const val BOM = '\uFEFF'
        const val REPLACEMENT_CHAR = '\uFFFD'
        val CHARSET =
            Regex("(?i)charset\\s*=\\s*\"?([^;\"\\s]+)")
    }
}
