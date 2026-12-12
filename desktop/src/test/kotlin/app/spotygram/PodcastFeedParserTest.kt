package app.spotygram

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastFeedParserTest {
    private val feedUrl = "https://example.com/feed.xml"

    @Test
    fun rssItunesFeedParsesShowAndEpisode() {
        val feed = PodcastFeedParser.parse(RSS_FEED, feedUrl)
        val show = feed.show
        assertEquals(podcastShowId(feedUrl), show.id)
        assertEquals(feedUrl, show.feedUrl)
        assertEquals("Test Show", show.title)
        assertEquals("Jane Doe", show.author)
        assertEquals("Hello & welcome", show.description)
        assertEquals("https://example.com/show.jpg", show.imageUrl)
        assertEquals("en-us", show.language)
        assertTrue(show.explicit)
        assertTrue(show.subscribed)
        assertEquals(1, feed.episodes.size)

        val episode = feed.episodes.single()
        assertEquals(podcastEpisodeId(show.id, "guid-1", "https://example.com/ep1.mp3"), episode.id)
        assertEquals(show.id, episode.showId)
        assertEquals("guid-1", episode.guid)
        assertEquals("Episode One", episode.title)
        assertEquals("First & best", episode.description)
        assertEquals("https://example.com/ep1.mp3", episode.audioUrl)
        assertEquals("audio/mpeg", episode.mimeType)
        assertEquals(3_723_000L, episode.durationMs)
        assertEquals(Instant.parse("2002-10-02T13:00:00Z").toEpochMilli(), episode.publishedAt)
        assertEquals("https://example.com/ep1.jpg", episode.imageUrl)
        assertEquals(2, episode.season)
        assertEquals(5, episode.episodeNumber)
        assertTrue(episode.explicit)
        assertTrue(podcastAudioPlayable(episode))
    }

    @Test
    fun atomFeedParsesShowAndEntry() {
        val feed = PodcastFeedParser.parse(ATOM_FEED, "https://example.com/atom.xml")
        val show = feed.show
        assertEquals("Atom Show", show.title)
        assertEquals("Atom Author", show.author)
        assertEquals("An & Atom show", show.description)
        assertEquals("https://example.com/logo.png", show.imageUrl)
        assertEquals("pt-PT", show.language)
        assertFalse(show.explicit)

        val episode = feed.episodes.single()
        assertEquals("atom-ep-1", episode.guid)
        assertEquals("Atom Episode", episode.title)
        assertEquals("Summary & more", episode.description)
        assertEquals("https://example.com/atom.m4a", episode.audioUrl)
        assertEquals("audio/mp4", episode.mimeType)
        assertEquals(Instant.parse("2024-01-02T03:04:05Z").toEpochMilli(), episode.publishedAt)
    }

    @Test
    fun durationAndDateVariantsAreParsed() {
        val feed =
            PodcastFeedParser.parse(
                rssFeed(
                    """
                    <item>
                      <title>Bare seconds</title><guid>d1</guid>
                      <enclosure url="https://example.com/d1.mp3" type="audio/mpeg"/>
                      <itunes:duration>3600</itunes:duration>
                    </item>
                    <item>
                      <title>Minutes seconds</title><guid>d2</guid>
                      <enclosure url="https://example.com/d2.mp3" type="audio/mpeg"/>
                      <itunes:duration>05:30</itunes:duration>
                    </item>
                    <item>
                      <title>Hours minutes seconds</title><guid>d3</guid>
                      <enclosure url="https://example.com/d3.mp3" type="audio/mpeg"/>
                      <itunes:duration>01:02:03</itunes:duration>
                    </item>
                    <item>
                      <title>No duration</title><guid>d4</guid>
                      <enclosure url="https://example.com/d4.mp3" type="audio/mpeg"/>
                    </item>
                    <item>
                      <title>ISO instant</title><guid>d5</guid>
                      <enclosure url="https://example.com/d5.mp3" type="audio/mpeg"/>
                      <pubDate>2024-01-02T03:04:05Z</pubDate>
                    </item>
                    <item>
                      <title>RFC 822</title><guid>d6</guid>
                      <enclosure url="https://example.com/d6.mp3" type="audio/mpeg"/>
                      <pubDate>Tue, 02 Jan 2024 03:04:05 +0000</pubDate>
                    </item>
                    <item>
                      <title>Offset</title><guid>d7</guid>
                      <enclosure url="https://example.com/d7.mp3" type="audio/mpeg"/>
                      <pubDate>2024-01-02T03:04:05+02:00</pubDate>
                    </item>
                    <item>
                      <title>No date</title><guid>d8</guid>
                      <enclosure url="https://example.com/d8.mp3" type="audio/mpeg"/>
                    </item>
                    """,
                ),
                feedUrl,
            )
        val byTitle = feed.episodes.associateBy { it.title }
        assertEquals(3_600_000L, byTitle.getValue("Bare seconds").durationMs)
        assertEquals(330_000L, byTitle.getValue("Minutes seconds").durationMs)
        assertEquals(3_723_000L, byTitle.getValue("Hours minutes seconds").durationMs)
        assertEquals(0L, byTitle.getValue("No duration").durationMs)
        assertEquals(
            Instant.parse("2024-01-02T03:04:05Z").toEpochMilli(),
            byTitle.getValue("ISO instant").publishedAt,
        )
        assertEquals(
            Instant.parse("2024-01-02T03:04:05Z").toEpochMilli(),
            byTitle.getValue("RFC 822").publishedAt,
        )
        assertEquals(
            Instant.parse("2024-01-02T01:04:05Z").toEpochMilli(),
            byTitle.getValue("Offset").publishedAt,
        )
        assertEquals(0L, byTitle.getValue("No date").publishedAt)
    }

    @Test
    fun enclosureAndMediaContentPreferHttpsButKeepHttp() {
        val feed =
            PodcastFeedParser.parse(
                rssFeed(
                    """
                    <item>
                      <title>HTTPS media wins</title><guid>a1</guid>
                      <enclosure url="http://example.com/a.mp3" type="audio/mpeg"/>
                      <media:content url="https://example.com/b.mp3" type="audio/mpeg"/>
                    </item>
                    <item>
                      <title>HTTP fallback</title><guid>a2</guid>
                      <enclosure url="http://example.com/c.mp3" type="audio/mpeg"/>
                    </item>
                    <item>
                      <title>Video is skipped</title><guid>a3</guid>
                      <enclosure url="https://example.com/d.mp4" type="video/mp4"/>
                      <media:content url="https://example.com/e.ogg" medium="audio"/>
                    </item>
                    <item>
                      <title>No audio</title><guid>a4</guid>
                      <description>Nothing to play</description>
                    </item>
                    """,
                ),
                feedUrl,
            )
        assertEquals(3, feed.episodes.size)
        val byTitle = feed.episodes.associateBy { it.title }
        assertEquals("https://example.com/b.mp3", byTitle.getValue("HTTPS media wins").audioUrl)
        assertEquals("audio/mpeg", byTitle.getValue("HTTPS media wins").mimeType)
        val http = byTitle.getValue("HTTP fallback")
        assertEquals("http://example.com/c.mp3", http.audioUrl)
        assertFalse(podcastAudioPlayable(http))
        val ogg = byTitle.getValue("Video is skipped")
        assertEquals("https://example.com/e.ogg", ogg.audioUrl)
        assertEquals("audio/ogg", ogg.mimeType)
        assertTrue(podcastAudioPlayable(ogg))
    }

    @Test
    fun missingGuidFallsBackToAudioUrl() {
        val url = "https://example.com/no-guid.mp3"
        val feed =
            PodcastFeedParser.parse(
                rssFeed(
                    """
                    <item>
                      <title>No GUID</title>
                      <enclosure url="$url" type="audio/mpeg"/>
                    </item>
                    """,
                ),
                feedUrl,
            )
        val episode = feed.episodes.single()
        assertEquals(url, episode.guid)
        assertEquals(podcastEpisodeId(feed.show.id, "", url), episode.id)
    }

    @Test
    fun titleFallsBackToFileNameThenEpisodeNumber() {
        val feed =
            PodcastFeedParser.parse(
                rssFeed(
                    """
                    <item>
                      <guid>t1</guid>
                      <enclosure url="https://cdn.example.com/my-episode.mp3" type="audio/mpeg"/>
                    </item>
                    <item>
                      <guid>t2</guid>
                      <enclosure url="https://cdn.example.com/" type="audio/mpeg"/>
                    </item>
                    """,
                ),
                feedUrl,
            )
        val byGuid = feed.episodes.associateBy { it.guid }
        assertEquals("my-episode", byGuid.getValue("t1").title)
        assertEquals("Episode 2", byGuid.getValue("t2").title)
    }

    @Test
    fun imagesMustBeHttpsOrDataAndFallBack() {
        val feed =
            PodcastFeedParser.parse(
                rssFeed(
                    """
                    <item>
                      <title>Episode</title><guid>i1</guid>
                      <enclosure url="https://example.com/i1.mp3" type="audio/mpeg"/>
                      <itunes:image href="http://example.com/http-episode.jpg"/>
                      <media:thumbnail url="https://example.com/thumb.jpg"/>
                    </item>
                    """,
                    """
                    <itunes:image href="http://example.com/http-show.jpg"/>
                    <image><url>https://example.com/show.png</url></image>
                    """,
                ),
                feedUrl,
            )
        assertEquals("https://example.com/show.png", feed.show.imageUrl)
        assertEquals("https://example.com/thumb.jpg", feed.episodes.single().imageUrl)

        val filtered =
            PodcastFeedParser.parse(
                rssFeed(
                    """
                    <item>
                      <title>Episode</title><guid>i2</guid>
                      <enclosure url="https://example.com/i2.mp3" type="audio/mpeg"/>
                      <itunes:image href="http://example.com/still-http.jpg"/>
                    </item>
                    """,
                    """<itunes:image href="http://example.com/show-http.jpg"/>""",
                ),
                feedUrl,
            )
        assertEquals("", filtered.show.imageUrl)
        assertEquals("", filtered.episodes.single().imageUrl)
    }

    @Test
    fun episodesAreDedupedAndCappedKeepingTheFirst() {
        val items =
            buildString {
                for (index in 0 until 501) {
                    append(
                        "<item><title>Ep $index</title><guid>g$index</guid>" +
                            "<enclosure url=\"https://example.com/$index.mp3\" type=\"audio/mpeg\"/></item>",
                    )
                }
                append(
                    "<item><title>Duplicate</title><guid>g0</guid>" +
                        "<enclosure url=\"https://example.com/duplicate.mp3\" type=\"audio/mpeg\"/></item>",
                )
            }
        val feed = PodcastFeedParser.parse(rssFeed(items), feedUrl)
        assertEquals(500, feed.episodes.size)
        val first = feed.episodes.first { it.guid == "g0" }
        assertEquals("Ep 0", first.title)
        assertTrue(feed.episodes.none { it.title == "Duplicate" })
    }

    @Test
    fun episodesAreSortedByPublishedDescendingWithZeroLast() {
        val feed =
            PodcastFeedParser.parse(
                rssFeed(
                    """
                    <item>
                      <title>Missing date</title><guid>s1</guid>
                      <enclosure url="https://example.com/s1.mp3" type="audio/mpeg"/>
                    </item>
                    <item>
                      <title>Older</title><guid>s2</guid>
                      <enclosure url="https://example.com/s2.mp3" type="audio/mpeg"/>
                      <pubDate>2023-01-01T00:00:00Z</pubDate>
                    </item>
                    <item>
                      <title>Newer</title><guid>s3</guid>
                      <enclosure url="https://example.com/s3.mp3" type="audio/mpeg"/>
                      <pubDate>2024-01-01T00:00:00Z</pubDate>
                    </item>
                    """,
                ),
                feedUrl,
            )
        assertEquals(listOf("Newer", "Older", "Missing date"), feed.episodes.map { it.title })
    }

    @Test
    fun emptyShowTitleFallsBackToFeedHost() {
        val feed =
            PodcastFeedParser.parse(
                rssFeed("", titleTag = "<title>  </title>"),
                feedUrl,
            )
        assertEquals("example.com", feed.show.title)
    }

    @Test
    fun malformedXmlIsRejected() {
        assertThrows(PodcastParseException::class.java) {
            PodcastFeedParser.parse("<rss><channel>", feedUrl)
        }
    }

    @Test
    fun rdfFeedIsUnsupported() {
        assertThrows(PodcastParseException::class.java) {
            PodcastFeedParser.parse(
                """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"></rdf:RDF>""",
                feedUrl,
            )
        }
    }

    @Test
    fun doctypeAndEntityExpansionAreRejected() {
        val xxe =
            """
            <?xml version="1.0"?>
            <!DOCTYPE rss [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <rss version="2.0"><channel><title>&xxe;</title></channel></rss>
            """.trimIndent()
        assertThrows(PodcastParseException::class.java) {
            PodcastFeedParser.parse(xxe, feedUrl)
        }

        val billionLaughs =
            """
            <?xml version="1.0"?>
            <!DOCTYPE rss [
              <!ENTITY a "1234567890">
              <!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">
              <!ENTITY c "&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;">
              <!ENTITY d "&c;&c;&c;&c;&c;&c;&c;&c;&c;&c;">
            ]>
            <rss version="2.0"><channel><title>&d;</title></channel></rss>
            """.trimIndent()
        assertThrows(PodcastParseException::class.java) {
            PodcastFeedParser.parse(billionLaughs, feedUrl)
        }
    }

    @Test
    fun oversizedFeedIsRejected() {
        val oversized = " ".repeat(PodcastFeedParser.MAX_FEED_BYTES + 1)
        assertThrows(PodcastParseException::class.java) {
            PodcastFeedParser.parse(oversized, feedUrl)
        }
    }

    @Test
    fun domainHelpersNormalizeAndMapMediaIds() {
        assertEquals("https://example.com/feed.xml", podcastNormalizeFeedUrl(" http://example.com/feed.xml#top "))
        assertEquals("https://example.com/feed.xml", podcastNormalizeFeedUrl("//example.com/feed.xml"))
        assertEquals("https://example.com/feed.xml", podcastNormalizeFeedUrl("example.com/feed.xml"))
        assertNull(podcastNormalizeFeedUrl("ftp://example.com/feed.xml"))
        assertNull(podcastNormalizeFeedUrl("mailto:user@example.com"))
        assertNull(podcastNormalizeFeedUrl("https://"))
        assertEquals("", podcastArtwork("http://example.com/art.jpg"))
        assertEquals("https://example.com/art.jpg", podcastArtwork("https://example.com/art.jpg"))

        val episodeId = podcastEpisodeId("show:test", "guid", "https://example.com/a.mp3")
        assertEquals("podcast:$episodeId", podcastMediaId(episodeId))
        assertEquals(episodeId, podcastEpisodeIdOf(podcastMediaId(episodeId)))
        assertNull(podcastEpisodeIdOf("radio:episode:test"))
    }

    private fun rssFeed(
        items: String,
        channelExtras: String = "",
        titleTag: String = "<title>Variants</title>",
    ): String =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0"
             xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
             xmlns:media="http://search.yahoo.com/mrss/">
          <channel>
            $titleTag
            $channelExtras
            $items
          </channel>
        </rss>
        """.trimIndent()

    private companion object {
        val RSS_FEED =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"
                 xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
                 xmlns:media="http://search.yahoo.com/mrss/">
              <channel>
                <title>Test Show</title>
                <itunes:author>Jane Doe</itunes:author>
                <description><![CDATA[<p>Hello &amp; welcome</p><script>alert(1)</script>]]></description>
                <language>en-us</language>
                <itunes:explicit>yes</itunes:explicit>
                <itunes:image href="https://example.com/show.jpg"/>
                <item>
                  <title>Episode One</title>
                  <guid isPermaLink="false">guid-1</guid>
                  <description><![CDATA[<p>First &amp; best</p>]]></description>
                  <enclosure url="https://example.com/ep1.mp3" type="audio/mpeg" length="123"/>
                  <itunes:duration>01:02:03</itunes:duration>
                  <pubDate>Wed, 02 Oct 2002 13:00:00 GMT</pubDate>
                  <itunes:season>2</itunes:season>
                  <itunes:episode>5</itunes:episode>
                  <itunes:explicit>true</itunes:explicit>
                  <itunes:image href="https://example.com/ep1.jpg"/>
                </item>
              </channel>
            </rss>
            """.trimIndent()

        val ATOM_FEED =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xml:lang="pt-PT">
              <title>Atom Show</title>
              <subtitle>An &amp; Atom show</subtitle>
              <author><name>Atom Author</name></author>
              <logo>https://example.com/logo.png</logo>
              <entry>
                <id>atom-ep-1</id>
                <title>Atom Episode</title>
                <summary type="html"><![CDATA[<p>Summary &amp; more</p>]]></summary>
                <published>2024-01-02T03:04:05Z</published>
                <link rel="enclosure" href="https://example.com/atom.m4a" type="audio/mp4"/>
              </entry>
            </feed>
            """.trimIndent()
    }
}
