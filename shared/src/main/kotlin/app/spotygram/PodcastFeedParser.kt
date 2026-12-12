package app.spotygram

import java.io.StringReader
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

class PodcastParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

object PodcastFeedParser {
    const val MAX_FEED_BYTES = 5 * 1024 * 1024

    fun parse(xml: String, feedUrl: String): PodcastFeed {
        if (xml.isEmpty()) throw PodcastParseException("Empty feed")
        if (xml.length > MAX_FEED_BYTES || xml.toByteArray(Charsets.UTF_8).size > MAX_FEED_BYTES) {
            throw PodcastParseException("Feed exceeds the size limit")
        }
        if (xml.contains("<!DOCTYPE", ignoreCase = true)) {
            throw PodcastParseException("DOCTYPE is not supported")
        }
        val normalizedUrl = podcastNormalizeFeedUrl(feedUrl)
            ?: throw PodcastParseException("Invalid feed URL")
        val document =
            try {
                secureBuilder().parse(InputSource(StringReader(xml)))
            } catch (error: Exception) {
                throw PodcastParseException("Invalid feed XML", error)
            }
        val root = document.documentElement ?: throw PodcastParseException("Missing root element")
        val name = root.localNameOrNodeName()
        return when {
            name.equals("rss", ignoreCase = true) -> parseRss(root, normalizedUrl)
            name.equals("feed", ignoreCase = true) -> parseAtom(root, normalizedUrl)
            else -> throw PodcastParseException("Unsupported feed format: $name")
        }
    }

    private fun secureBuilder(): DocumentBuilder {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching {
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        runCatching {
            factory.setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true)
        }
        runCatching {
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
        }
        runCatching {
            factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
        }
        runCatching { factory.isXIncludeAware = false }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        builder.setErrorHandler(
            object : DefaultHandler() {
                override fun warning(error: SAXParseException) = Unit
                override fun error(error: SAXParseException) {
                    throw error
                }
                override fun fatalError(error: SAXParseException) {
                    throw error
                }
            },
        )
        return builder
    }

    private fun parseRss(root: Element, feedUrl: String): PodcastFeed {
        val channel = root.child("channel") ?: throw PodcastParseException("Missing RSS channel")
        val title = plainText(channel.text("title")).ifBlank { feedHost(feedUrl) }
        val author =
            firstNonBlank(
                plainText(channel.childNs(ITUNES_NAMESPACE, "author")?.textContent.orEmpty()),
                plainText(channel.text("managingEditor")),
                authorName(channel.child("author")),
            )
        val description =
            plainText(
                firstNonBlank(
                    channel.text("description"),
                    channel.childNs(ITUNES_NAMESPACE, "summary")?.textContent.orEmpty(),
                    channel.text("subtitle"),
                ),
            )
        val image =
            firstArtwork(
                buildList {
                    channel.childNs(ITUNES_NAMESPACE, "image")?.let { add(imageElementUrl(it)) }
                    channel.standardImages().forEach { add(imageElementUrl(it)) }
                },
            )
        val show =
            PodcastShow(
                id = podcastShowId(feedUrl),
                feedUrl = feedUrl,
                title = title,
                author = author,
                description = description,
                imageUrl = image,
                language = channel.text("language").trim(),
                explicit = parseExplicit(channel.text("explicit")),
                subscribed = true,
            )
        val episodes =
            channel.childrenNamed("item").mapIndexedNotNull { index, item ->
                val audio = chooseAudio(item) ?: return@mapIndexedNotNull null
                episodeFrom(item, index, show, audio)
            }
        return PodcastFeed(show, finishEpisodes(episodes))
    }

    private fun parseAtom(feed: Element, feedUrl: String): PodcastFeed {
        val title = plainText(feed.text("title")).ifBlank { feedHost(feedUrl) }
        val description =
            plainText(
                firstNonBlank(
                    feed.text("subtitle"),
                    feed.text("summary"),
                    contentText(feed),
                ),
            )
        val image =
            firstArtwork(
                listOf(
                    feed.text("logo"),
                    feed.text("icon"),
                ),
            )
        val show =
            PodcastShow(
                id = podcastShowId(feedUrl),
                feedUrl = feedUrl,
                title = title,
                author = authorName(feed.child("author")),
                description = description,
                imageUrl = image,
                language = xmlLanguage(feed),
                explicit = parseExplicit(feed.text("explicit")),
                subscribed = true,
            )
        val episodes =
            feed.childrenNamed("entry").mapIndexedNotNull { index, entry ->
                val audio = chooseAudio(entry) ?: return@mapIndexedNotNull null
                episodeFrom(entry, index, show, audio)
            }
        return PodcastFeed(show, finishEpisodes(episodes))
    }

    private fun episodeFrom(
        item: Element,
        index: Int,
        show: PodcastShow,
        audio: AudioCandidate,
    ): PodcastEpisode {
        val guid = firstNonBlank(item.text("guid"), item.text("id")).trim()
        val title =
            plainText(item.text("title"))
                .ifBlank { audioFileName(audio.url) }
                .ifBlank { "Episode ${index + 1}" }
        val description =
            plainText(
                firstNonBlank(
                    item.text("description"),
                    item.text("summary"),
                    contentText(item),
                ),
            )
        val image =
            firstArtwork(
                buildList {
                    item.childNs(ITUNES_NAMESPACE, "image")?.let { add(imageElementUrl(it)) }
                    item.standardImages().forEach { add(imageElementUrl(it)) }
                    item.descendantsNamed("thumbnail")
                        .filter { it.getAttribute("url").isNotEmpty() }
                        .forEach { add(it.getAttribute("url")) }
                },
            ).ifBlank { show.imageUrl }
        val duration =
            parseDuration(
                firstNonBlank(
                    item.text("duration"),
                    audio.duration,
                ),
            )
        val published =
            parsePublished(
                firstNonBlank(
                    item.text("pubDate"),
                    item.text("published"),
                    item.text("updated"),
                    item.text("date"),
                ),
            )
        return PodcastEpisode(
            id = podcastEpisodeId(show.id, guid, audio.url),
            showId = show.id,
            guid = guid.ifBlank { audio.url },
            title = title,
            description = description,
            audioUrl = audio.url,
            mimeType = audio.type.ifBlank { inferMimeType(audio.url) },
            durationMs = duration,
            publishedAt = published.coerceAtLeast(0),
            imageUrl = image,
            season = item.text("season").trim().toIntOrNull()?.coerceAtLeast(0) ?: 0,
            episodeNumber = item.text("episode").trim().toIntOrNull()?.coerceAtLeast(0) ?: 0,
            explicit = parseExplicit(item.text("explicit")),
        )
    }

    private fun chooseAudio(item: Element): AudioCandidate? {
        val candidates = ArrayList<AudioCandidate>()
        for (enclosure in item.childrenNamed("enclosure")) {
            val url = enclosure.getAttribute("url").trim()
            val type = enclosure.getAttribute("type").trim()
            if (isAudio(url, type, "")) {
                candidates += AudioCandidate(url, type, enclosure.getAttribute("duration"))
            }
        }
        for (link in item.childrenNamed("link")) {
            if (!link.getAttribute("rel").equals("enclosure", ignoreCase = true)) continue
            val url = link.getAttribute("href").trim()
            val type = link.getAttribute("type").trim()
            if (isAudio(url, type, "")) candidates += AudioCandidate(url, type, "")
        }
        for (content in item.descendantsNamed("content")) {
            val url = content.getAttribute("url").trim()
            if (url.isEmpty()) continue
            val type = content.getAttribute("type").trim()
            val medium = content.getAttribute("medium").trim()
            if (isAudio(url, type, medium)) {
                candidates += AudioCandidate(url, type, content.getAttribute("duration"))
            }
        }
        return candidates.firstOrNull { it.url.startsWith("https://", ignoreCase = true) }
            ?: candidates.firstOrNull()
    }

    private fun isAudio(url: String, type: String, medium: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true) &&
            !url.startsWith("http://", ignoreCase = true)
        ) {
            return false
        }
        if (medium.equals("video", ignoreCase = true)) return false
        if (medium.equals("audio", ignoreCase = true)) return true
        val normalizedType = type.trim().lowercase(Locale.ROOT)
        return when {
            normalizedType.isEmpty() -> true
            normalizedType.startsWith("audio/") -> true
            normalizedType.startsWith("application/") -> true
            else -> false
        }
    }

    private fun finishEpisodes(episodes: List<PodcastEpisode>): List<PodcastEpisode> {
        val unique = LinkedHashMap<String, PodcastEpisode>()
        for (episode in episodes) unique.putIfAbsent(episode.id, episode)
        return unique.values.sortedByDescending { it.publishedAt }.take(EPISODE_LIMIT)
    }

    private fun parseExplicit(value: String): Boolean =
        when (value.trim().lowercase(Locale.ROOT)) {
            "yes", "true", "explicit" -> true
            else -> false
        }

    private fun parseDuration(raw: String): Long {
        val text = raw.trim()
        if (text.isEmpty()) return 0
        if (text.contains(':')) {
            val parts = text.split(':')
            if (parts.size !in 2..3) return 0
            val hours = if (parts.size == 3) parts[0].toLongOrNull() ?: return 0 else 0
            val minutes = parts[parts.size - 2].toLongOrNull() ?: return 0
            val seconds = parts.last().toDoubleOrNull() ?: return 0
            if (hours < 0 || minutes < 0 || seconds < 0) return 0
            return (hours * 3600 + minutes * 60) * 1000 + (seconds * 1000).toLong()
        }
        val seconds = text.toDoubleOrNull() ?: return 0
        return (seconds * 1000).toLong().coerceAtLeast(0)
    }

    private fun parsePublished(raw: String): Long {
        val text = raw.trim()
        if (text.isEmpty()) return 0
        runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()?.let { return it }
        runCatching {
            OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()?.let { return it }
        runCatching {
            ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()?.let { return it }
        runCatching {
            LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        }.getOrNull()?.let { return it }
        runCatching {
            LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE)
                .atStartOfDay()
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        }.getOrNull()?.let { return it }
        for (formatter in RFC822_FORMATTERS) {
            runCatching { ZonedDateTime.parse(text, formatter).toInstant().toEpochMilli() }
                .getOrNull()?.let { return it }
        }
        return 0
    }

    private fun inferMimeType(url: String): String {
        val extension =
            url.substringBefore('#').substringBefore('?').substringAfterLast('.', "")
                .lowercase(Locale.ROOT)
        return when (extension) {
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            else -> ""
        }
    }

    private fun feedHost(url: String): String {
        val host = runCatching { URI(url).host }.getOrNull()
        if (!host.isNullOrBlank()) return host
        return url.substringAfter("://").substringBefore('/').ifBlank { url }
    }

    private fun xmlLanguage(feed: Element): String {
        val direct = feed.getAttributeNS(XML_NAMESPACE, "lang")
        if (direct.isNotBlank()) return direct.trim()
        val root = feed.ownerDocument?.documentElement?.getAttributeNS(XML_NAMESPACE, "lang")
        if (!root.isNullOrBlank()) return root.trim()
        return feed.getAttribute("xml:lang").trim()
    }

    private fun authorName(element: Element?): String {
        if (element == null) return ""
        val name = element.child("name")?.textContent.orEmpty().trim()
        return plainText(name.ifBlank { element.textContent })
    }

    private fun contentText(element: Element): String =
        element.childElements()
            .firstOrNull {
                it.localNameOrNodeName().equals("content", ignoreCase = true) &&
                    it.namespaceURI != MEDIA_NAMESPACE
            }
            ?.textContent
            .orEmpty()

    private fun imageElementUrl(element: Element): String {
        val href = element.getAttribute("href").trim()
        if (href.isNotEmpty()) return href
        return element.child("url")?.textContent.orEmpty().trim()
    }

    private fun firstArtwork(candidates: List<String>): String =
        candidates.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map(::podcastArtwork)
            .firstOrNull(String::isNotEmpty)
            .orEmpty()

    private fun audioFileName(url: String): String {
        val path = url.substringBefore('#').substringBefore('?')
        val name = path.substringAfterLast('/')
        if (name.isEmpty()) return ""
        return name.substringBeforeLast('.', name).trim()
    }

    private fun firstNonBlank(vararg values: String): String =
        values.firstOrNull { it.isNotBlank() }.orEmpty()

    private fun plainText(raw: String): String {
        if (raw.isEmpty()) return ""
        var text = SCRIPT_STYLE.replace(raw, " ")
        text = HTML_TAG.replace(text, " ")
        text = ENTITY.replace(text) { match ->
            val entity = match.groupValues[1]
            when (entity.lowercase(Locale.ROOT)) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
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
        text = text.replace('\u00A0', ' ')
        return WHITESPACE.replace(text, " ").trim().take(PODCAST_DESCRIPTION_MAX_CHARS).trimEnd()
    }

    private fun Element.text(local: String): String =
        child(local)?.textContent.orEmpty()

    private fun Element.child(local: String): Element? =
        childElements().firstOrNull { it.localNameOrNodeName().equals(local, ignoreCase = true) }

    private fun Element.childNs(namespace: String, local: String): Element? =
        childElements().firstOrNull {
            it.namespaceURI == namespace &&
                it.localNameOrNodeName().equals(local, ignoreCase = true)
        }

    private fun Element.childrenNamed(local: String): List<Element> =
        childElements().filter { it.localNameOrNodeName().equals(local, ignoreCase = true) }

    private fun Element.standardImages(): List<Element> =
        childElements().filter {
            it.localNameOrNodeName().equals("image", ignoreCase = true) &&
                it.namespaceURI != ITUNES_NAMESPACE
        }

    private fun Element.descendantsNamed(local: String): List<Element> {
        val nodes = getElementsByTagNameNS("*", local)
        val result = ArrayList<Element>(nodes.length)
        for (index in 0 until nodes.length) {
            (nodes.item(index) as? Element)?.let(result::add)
        }
        return result
    }

    private fun Element.childElements(): List<Element> {
        val nodes = childNodes
        val result = ArrayList<Element>(nodes.length)
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node.nodeType == Node.ELEMENT_NODE) result.add(node as Element)
        }
        return result
    }

    private fun Element.localNameOrNodeName(): String =
        localName ?: nodeName.substringAfter(':')

    private data class AudioCandidate(
        val url: String,
        val type: String,
        val duration: String,
    )

    private const val ITUNES_NAMESPACE = "http://www.itunes.com/dtds/podcast-1.0.dtd"
    private const val MEDIA_NAMESPACE = "http://search.yahoo.com/mrss/"
    private const val XML_NAMESPACE = "http://www.w3.org/XML/1998/namespace"
    private const val EPISODE_LIMIT = 500

    private val SCRIPT_STYLE = Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>")
    private val HTML_TAG = Regex("(?s)<[^>]*>")
    private val WHITESPACE = Regex("\\s+")
    private val ENTITY =
        Regex("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|amp|lt|gt|quot|apos|nbsp);")

    private val RFC822_FORMATTERS =
        listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss z",
            "EEE, d MMM yyyy HH:mm:ss Z",
            "EEE, d MMM yyyy HH:mm:ss z",
            "dd MMM yyyy HH:mm:ss Z",
            "dd MMM yyyy HH:mm:ss z",
            "EEE, dd MMM yyyy HH:mm Z",
            "EEE, dd MMM yyyy HH:mm z",
            "EEE, dd MMM yy HH:mm:ss Z",
            "EEE, dd MMM yy HH:mm:ss z",
        ).map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }
}
