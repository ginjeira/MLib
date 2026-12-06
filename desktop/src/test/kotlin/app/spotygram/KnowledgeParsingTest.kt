package app.spotygram

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KnowledgeParsingTest {
    @Test
    fun releaseGroupFixtureProducesDateTypeGenresAndLink() {
        val json =
            JSONObject(
                """
                {"release-groups":[{"id":"rg-1","first-release-date":"2001-03-12",
                "primary-type":"Album","tags":[{"name":"french house"},{"name":"disco"}]}]}
                """.trimIndent()
            )
        val release = parseReleaseGroup(json)
        assertEquals("2001-03-12", release?.date)
        assertEquals("Album", release?.kind)
        assertEquals("french house, disco", release?.genres)
        assertEquals("https://musicbrainz.org/release-group/rg-1", release?.url)
    }

    @Test
    fun releaseGroupWithoutTagArrayStillParses() {
        val json =
            JSONObject(
                """{"release-groups":[{"id":"rg-2","first-release-date":"1999","primary-type":"Single"}]}"""
            )
        assertEquals("Single", parseReleaseGroup(json)?.kind)
        assertEquals("", parseReleaseGroup(json)?.genres)
    }

    @Test
    fun emptyReleaseGroupSearchYieldsNull() {
        assertNull(parseReleaseGroup(JSONObject("""{"release-groups":[]}""")))
        assertNull(parseReleaseGroup(JSONObject("""{}""")))
    }

    @Test
    fun releaseGroupWithOnlyUnknownFieldsYieldsNull() {
        assertNull(parseReleaseGroup(JSONObject("""{"release-groups":[{"id":"rg-3"}]}""")))
    }

    @Test
    fun wikipediaSearchPicksFirstTitle() {
        val json =
            JSONObject(
                """{"query":{"search":[{"title":"Discovery (Daft Punk album)"},{"title":"Other"}]}}"""
            )
        assertEquals("Discovery (Daft Punk album)", parseWikipediaPage(json))
        assertNull(parseWikipediaPage(JSONObject("""{"query":{"search":[]}}""")))
    }

    @Test
    fun wikipediaSummaryUsesDesktopUrlWhenPresent() {
        val json =
            JSONObject(
                """
                {"extract":"Discovery is the second studio album by Daft Punk.",
                "content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/Discovery"}}}
                """.trimIndent()
            )
        val parsed = parseWikipediaSummary(json, "https://en.wikipedia.org/wiki/Fallback")
        assertEquals("https://en.wikipedia.org/wiki/Discovery", parsed?.second)
        assertEquals("Discovery is the second studio album by Daft Punk.", parsed?.first)
    }

    @Test
    fun wikipediaSummaryFallsBackToGeneratedUrl() {
        val json = JSONObject("""{"extract":"A summary."}""")
        assertEquals(
            "https://en.wikipedia.org/wiki/Discovery",
            parseWikipediaSummary(json, "https://en.wikipedia.org/wiki/Discovery")?.second,
        )
    }

    @Test
    fun wikipediaSummaryWithoutExtractYieldsNull() {
        assertNull(parseWikipediaSummary(JSONObject("""{"content_urls":{}}"""), "fallback"))
    }
    @Test
    fun releaseGroupRejectsLowScoreEvenWhenArtistMatches() {
        val json =
            JSONObject(
                """
                {"release-groups":[{"id":"rg-low","score":40,"title":"Discovery",
                "first-release-date":"2001-03-12","primary-type":"Album",
                "artist-credit":[{"name":"Daft Punk"}]}]}
                """.trimIndent()
            )
        assertNull(parseReleaseGroup(json, "Daft Punk", "Discovery"))
    }

    @Test
    fun releaseGroupRejectsWrongArtistCredit() {
        val json =
            JSONObject(
                """
                {"release-groups":[{"id":"rg-wrong","score":100,"title":"Discovery",
                "first-release-date":"2001-03-12","primary-type":"Album",
                "artist-credit":[{"name":"Justice"}]}]}
                """.trimIndent()
            )
        assertNull(parseReleaseGroup(json, "Daft Punk", "Discovery"))
    }

    @Test
    fun releaseGroupSkipsIrrelevantFirstHitAndAcceptsRelevantCandidate() {
        val json =
            JSONObject(
                """
                {"release-groups":[
                {"id":"rg-wrong","score":100,"title":"Discovery Channel",
                 "first-release-date":"1998","primary-type":"Album",
                 "artist-credit":[{"name":"Somebody Else"}]},
                {"id":"rg-right","score":100,"title":"Discovery",
                 "first-release-date":"2001-03-12","primary-type":"Album",
                 "artist-credit":[{"artist":{"name":"Daft Punk"},"name":"Daft Punk"}]}]}
                """.trimIndent()
            )
        val release = parseReleaseGroup(json, "Daft Punk", "Discovery")
        assertEquals("https://musicbrainz.org/release-group/rg-right", release?.url)
        assertEquals("2001-03-12", release?.date)
    }

    @Test
    fun artistSearchValidatesScoreAndName() {
        val json =
            JSONObject(
                """
                {"artists":[
                {"id":"a-wrong","score":100,"name":"Daft Punk Tribute","type":"Group"},
                {"id":"a-right","score":95,"name":"Daft Punk","type":"Group",
                 "life-span":{"begin":"1993"}}]}
                """.trimIndent()
            )
        val artist = parseArtist(json, "Daft Punk")
        assertEquals("https://musicbrainz.org/artist/a-right", artist?.url)
        assertEquals("Group", artist?.kind)
        assertEquals("1993", artist?.date)
        assertNull(
            parseArtist(
                JSONObject(
                    """{"artists":[{"id":"a-low","score":20,"name":"Daft Punk","type":"Group"}]}"""
                ),
                "Daft Punk",
            )
        )
    }

    @Test
    fun wikipediaSelectionIgnoresUnrelatedPagesAndRequiresAlbumMatch() {
        val search =
            JSONObject(
                """
                {"query":{"search":[
                {"title":"Discovery Channel"},
                {"title":"Discovery (Daft Punk album)"},
                {"title":"Other"}]}}
                """.trimIndent()
            )
        assertEquals(
            "Discovery (Daft Punk album)",
            selectWikipediaPage(search, "Daft Punk", "Discovery"),
        )
        assertNull(selectWikipediaPage(search, "Daft Punk", "Homework"))
        assertNull(selectWikipediaPage(JSONObject("""{"query":{"search":[]}}"""), "Daft Punk", "Discovery"))
    }

    @Test
    fun wikipediaArtistSelectionRequiresArtistTitleMatch() {
        val search =
            JSONObject(
                """{"query":{"search":[{"title":"Daft Punk Tribute Band"},{"title":"Daft Punk"}]}}"""
            )
        assertEquals("Daft Punk", selectWikipediaPage(search, "Daft Punk", ""))
        assertNull(selectWikipediaPage(search, "Justice", ""))
    }

}
