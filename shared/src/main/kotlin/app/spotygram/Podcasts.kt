package app.spotygram

import java.net.URI
import java.util.UUID

data class PodcastShow(
    val id: String,
    val feedUrl: String,
    val title: String,
    val author: String = "",
    val description: String = "",
    val imageUrl: String = "",
    val language: String = "",
    val explicit: Boolean = false,
    val subscribed: Boolean = true,
    val etag: String = "",
    val lastModified: String = "",
    val lastFetchedAt: Long = 0,
    val lastError: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

data class PodcastEpisode(
    val id: String,
    val showId: String,
    val guid: String = "",
    val title: String,
    val description: String = "",
    val audioUrl: String,
    val mimeType: String = "",
    val durationMs: Long = 0,
    val publishedAt: Long = 0,
    val imageUrl: String = "",
    val season: Int = 0,
    val episodeNumber: Int = 0,
    val explicit: Boolean = false,
    val played: Boolean = false,
    val positionMs: Long = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

data class PodcastFeed(val show: PodcastShow, val episodes: List<PodcastEpisode>)

const val PODCAST_FEED_URL_MAX_CHARS = 2048
const val PODCAST_DESCRIPTION_MAX_CHARS = 4000

private val feedScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
private val foreignScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:(?!//)(?!\\d)")

fun podcastNormalizeFeedUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val candidate =
        when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("https://", ignoreCase = true) -> "https://" + trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            feedScheme.containsMatchIn(trimmed) -> return null
            foreignScheme.containsMatchIn(trimmed) -> return null
            else -> "https://$trimmed"
        }
    val normalized = candidate.substringBefore('#')
    if (normalized.isEmpty() || normalized.length > PODCAST_FEED_URL_MAX_CHARS) return null
    val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (uri.host.isNullOrBlank()) return null
    return normalized
}

fun podcastShowId(feedUrl: String): String {
    val normalized = podcastNormalizeFeedUrl(feedUrl) ?: feedUrl.trim()
    return "show:" + UUID.nameUUIDFromBytes(normalized.toByteArray()).toString()
}

fun podcastEpisodeId(showId: String, guid: String, audioUrl: String): String {
    val identity = showId + "|" + guid.ifBlank { audioUrl }
    return "episode:" + UUID.nameUUIDFromBytes(identity.toByteArray()).toString()
}

fun podcastMediaId(episodeId: String): String = "podcast:$episodeId"

fun podcastEpisodeIdOf(mediaId: String): String? =
    if (mediaId.startsWith("podcast:episode:")) mediaId.removePrefix("podcast:") else null

fun podcastAudioPlayable(episode: PodcastEpisode): Boolean =
    episode.audioUrl.startsWith("https://", ignoreCase = true)

fun podcastArtwork(url: String?): String = normalizedRadioArtwork(url)
