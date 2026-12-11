package app.spotygram

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioNowPlayingTest {
    @Test
    fun parsesAsciiHyphenArtistAndTitle() {
        assertEquals(IcyTrack("Daft Punk", "Get Lucky"), parseIcyNowPlaying("Daft Punk - Get Lucky"))
    }

    @Test
    fun parsesEnAndEmDashSeparators() {
        assertEquals(IcyTrack("Daft Punk", "Get Lucky"), parseIcyNowPlaying("Daft Punk \u2013 Get Lucky"))
        assertEquals(IcyTrack("Daft Punk", "Get Lucky"), parseIcyNowPlaying("Daft Punk \u2014 Get Lucky"))
    }

    @Test
    fun bareTitleKeepsArtistEmpty() {
        assertEquals(IcyTrack("", "Get Lucky"), parseIcyNowPlaying("Get Lucky"))
    }

    @Test
    fun bracketedRemixStayInTitle() {
        assertEquals(
            IcyTrack("Daft Punk", "Get Lucky (Club Mix)"),
            parseIcyNowPlaying("Daft Punk - Get Lucky (Club Mix)"),
        )
    }

    @Test
    fun emptyAndUnknownValuesAreIgnored() {
        assertNull(parseIcyNowPlaying(null))
        assertNull(parseIcyNowPlaying(""))
        assertNull(parseIcyNowPlaying("   "))
        assertNull(parseIcyNowPlaying("-"))
        assertNull(parseIcyNowPlaying("N/A"))
        assertNull(parseIcyNowPlaying("Unknown"))
    }

    @Test
    fun streamTitleWrapperAndControlCharactersAreCleaned() {
        assertEquals(
            IcyTrack("Daft Punk", "Get Lucky"),
            parseIcyNowPlaying("StreamTitle='Daft Punk - Get Lucky';"),
        )
        assertEquals(
            IcyTrack("Daft Punk", "Get Lucky"),
            parseIcyNowPlaying("\u0000Daft\u0001 Punk - Get Lucky"),
        )
    }

    @Test
    fun artworkKeyNormalizesCaseAccentsAndPunctuation() {
        assertEquals(
            radioArtworkKey("Beyonc\u00e9", "Halo"),
            radioArtworkKey("  BEYONCE  ", "  halo! "),
        )
        assertTrue(radioArtworkKey("", "  ").isEmpty())
        assertEquals("halo", radioArtworkKey("", "Halo"))
    }

    @Test
    fun artworkCacheIsLruAndExpires() {
        var now = 0L
        val cache =
            RadioArtworkCache(
                maxEntries = 2,
                ttlMillis = 100L,
                nowMillis = { now },
            )
        cache.put("a", "https://cdn.example/a.jpg")
        cache.put("b", "https://cdn.example/b.jpg")
        assertEquals("https://cdn.example/a.jpg", cache.get("a"))
        cache.put("c", "https://cdn.example/c.jpg")
        assertNull(cache.get("b"))
        assertEquals("https://cdn.example/a.jpg", cache.get("a"))
        assertEquals("https://cdn.example/c.jpg", cache.get("c"))
        assertEquals(2, cache.size())

        now = 101L
        assertNull(cache.get("a"))
        assertEquals(1, cache.size())
    }

    @Test
    fun artworkRejectsNonHttpsValues() {
        assertTrue(normalizedRadioArtwork("http://cdn.example/a.jpg").isEmpty())
        assertTrue(normalizedRadioArtwork("file:///tmp/a.jpg").isEmpty())
        assertEquals(
            "https://cdn.example/a.jpg",
            normalizedRadioArtwork("  https://cdn.example/a.jpg  "),
        )
        assertEquals("data:image/png;base64,xx", normalizedRadioArtwork("data:image/png;base64,xx"))
    }

    @Test
    fun artworkChainUsesSongThenStationThenIconFallback() {
        assertEquals(
            "https://cdn.example/cover.jpg",
            radioArtworkChain(
                "https://cdn.example/cover.jpg",
                "https://cdn.example/logo.png",
                "https://cdn.example/other.png",
            ),
        )
        assertEquals(
            "https://cdn.example/logo.png",
            radioArtworkChain("http://cdn.example/cover.jpg", "https://cdn.example/logo.png"),
        )
        assertEquals("", radioArtworkChain("", "http://cdn.example/logo.png"))
    }

    @Test
    fun deezerArtworkPrefersLargestSecureCover() {
        val json =
            JSONObject(
                """
                {"data":[
                  {"album":{"cover":"http://cdn.example/small.jpg"}},
                  {"album":{"cover_xl":"https://cdn.example/1000.jpg",
                            "cover_big":"https://cdn.example/500.jpg"}}
                ]}
                """
            )

        assertEquals("https://cdn.example/1000.jpg", parseDeezerArtwork(json))
        assertNull(parseDeezerArtwork(JSONObject("""{"data":[]}""")))
        assertNull(parseDeezerArtwork(null))
    }

    @Test
    fun itunesArtworkIsUpscaledAndMustBeSecure() {
        val json =
            JSONObject(
                """
                {"results":[
                  {"artworkUrl100":"https://is1.mzstatic.com/image/100x100bb.jpg"}
                ]}
                """
            )

        assertEquals(
            "https://is1.mzstatic.com/image/600x600bb.jpg",
            parseITunesArtwork(json),
        )
        assertNotNull(parseITunesArtwork(json))
        assertNull(
            parseITunesArtwork(
                JSONObject("""{"results":[{"artworkUrl100":"http://is1.example/100x100.jpg"}]}""")
            )
        )
    }
}
