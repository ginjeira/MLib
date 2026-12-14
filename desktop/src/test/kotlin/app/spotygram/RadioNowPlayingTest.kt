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
    fun parsesDoubleQuotedStreamTitleWithoutTrailingSemicolon() {
        assertEquals(
            IcyTrack("Daft Punk", "Get Lucky"),
            parseIcyNowPlaying("StreamTitle=\"Daft Punk - Get Lucky\""),
        )
    }

    @Test
    fun parsesUnquotedStreamTitleWithSemicolon() {
        assertEquals(
            IcyTrack("Daft Punk", "Get Lucky"),
            parseIcyNowPlaying("StreamTitle=Daft Punk - Get Lucky;"),
        )
    }

    @Test
    fun parsesUnquotedStreamTitleWithoutSemicolon() {
        assertEquals(
            IcyTrack("Daft Punk", "Get Lucky"),
            parseIcyNowPlaying("StreamTitle=Daft Punk - Get Lucky"),
        )
    }

    @Test
    fun lastStreamTitleWins() {
        assertEquals(
            IcyTrack("Artist", "Title"),
            parseIcyNowPlaying("StreamTitle='First - One';StreamTitle=\"Artist - Title\""),
        )
    }

    @Test
    fun parsesDaletXmlSongMetadata() {
        val raw =
            """
            <?xml version="1.0" encoding="utf-8"?><Radio>
            <DB_DALET_ARTIST_NAME>Artist</DB_DALET_ARTIST_NAME>
            <DB_DALET_TITLE_NAME>Title</DB_DALET_TITLE_NAME>
            <DB_SONG_ID>123</DB_SONG_ID>
            </Radio>
            """
        assertEquals(IcyTrack("Artist", "Title"), parseIcyNowPlaying(raw))
    }

    @Test
    fun parsesDaletFallbackFieldsAndEntities() {
        val raw =
            """
            <Radio><DB_LEAD_ARTIST_NAME>Simon &amp; Garfunkel</DB_LEAD_ARTIST_NAME>
            <DB_SONG_NAME>The Boxer &#39;Live&#39;</DB_SONG_NAME></Radio>
            """
        assertEquals(IcyTrack("Simon & Garfunkel", "The Boxer 'Live'"), parseIcyNowPlaying(raw))
    }

    @Test
    fun parsesDaletXmlInsideStreamTitle() {
        assertEquals(
            IcyTrack("Artist", "Title"),
            parseIcyNowPlaying(
                "StreamTitle='<DB_DALET_ARTIST_NAME>Artist</DB_DALET_ARTIST_NAME>" +
                    "<DB_DALET_TITLE_NAME>Title</DB_DALET_TITLE_NAME>';"
            ),
        )
    }

    @Test
    fun ignoresDaletAdAndSloganMetadata() {
        val raw =
            """
            <?xml version="1.0" encoding="utf-8"?><Radio>
            <DB_DALET_TITLE_NAME>Radio Comercial - A melhor musica</DB_DALET_TITLE_NAME>
            <DB_SONG_ID>0</DB_SONG_ID>
            </Radio>
            """
        assertNull(parseIcyNowPlaying(raw))
    }

    @Test
    fun ignoresUnrecognizedRawXml() {
        val raw =
            """
            <?xml version="1.0" encoding="utf-8"?><Radio>
            <DB_RADIO_NAME>Radio Comercial</DB_RADIO_NAME>
            </Radio>
            """
        assertNull(parseIcyNowPlaying(raw))
    }

    @Test
    fun ignoresTruncatedXmlDeclarationWithoutLeadingBracket() {
        assertNull(
            parseIcyNowPlaying(
                "?xml version=\"1.0\" encoding=\"utf-8\"?><Radio>" +
                    "<STATION>Radio Comercial</STATION></Radio>"
            ),
        )
    }

    @Test
    fun parsesDaletCdataTitle() {
        val raw =
            """
            <Radio><DB_DALET_ARTIST_NAME>Artist</DB_DALET_ARTIST_NAME>
            <DB_DALET_TITLE_NAME><![CDATA[Title & More]]></DB_DALET_TITLE_NAME></Radio>
            """
        assertEquals(IcyTrack("Artist", "Title & More"), parseIcyNowPlaying(raw))
    }

    @Test
    fun parsesDaletTitleOnlyCdata() {
        val raw =
            "<Radio><DB_DALET_TITLE_NAME><![CDATA[Bare Title]]></DB_DALET_TITLE_NAME></Radio>"
        assertEquals(IcyTrack("", "Bare Title"), parseIcyNowPlaying(raw))
    }

    @Test
    fun nulPaddingAndBomAreIgnored() {
        assertEquals(
            IcyTrack("Daft Punk", "Get Lucky"),
            parseIcyNowPlaying("\uFEFF\u0000Daft Punk - Get Lucky\u0000"),
        )
    }

    @Test
    fun unknownDashUnknownIsRejected() {
        assertNull(parseIcyNowPlaying("unknown - unknown"))
        assertNull(parseIcyNowPlaying("Unknown Artist - Unknown"))
        assertNull(parseIcyNowPlaying("unknown - unknown title"))
    }

    @Test
    fun noSpaceHyphenStaysABareTitle() {
        assertEquals(IcyTrack("", "Artist-Title"), parseIcyNowPlaying("Artist-Title"))
    }

    @Test
    fun adAndNoSongPlaceholdersAreIgnored() {
        listOf(
            "Publicidade",
            "PUBLICIDADE",
            "an\u00fancio",
            "Anuncio",
            "Advertisement",
            "advertising",
            "Commercial",
            "Spot",
        ).forEach { assertNull(it, parseIcyNowPlaying(it)) }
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
    fun faviconUpgradesCleartextAndProtocolRelativeUrls() {
        assertEquals(
            "https://cdn.example/a.png",
            normalizedRadioFavicon("http://cdn.example/a.png", null, null),
        )
        assertEquals(
            "https://cdn.example/a.png",
            normalizedRadioFavicon("//cdn.example/a.png", null, null),
        )
    }

    @Test
    fun faviconResolvesRelativePathsAgainstHomepage() {
        assertEquals(
            "https://cdn.example/icon.png",
            normalizedRadioFavicon("/icon.png", "https://cdn.example/page", null),
        )
        assertEquals(
            "https://cdn.example/icon.png",
            normalizedRadioFavicon("icon.png", "https://cdn.example/page", null),
        )
    }

    @Test
    fun faviconFallsBackToHomepageOrStreamHost() {
        assertEquals(
            "https://cdn.example/favicon.ico",
            normalizedRadioFavicon("", "https://cdn.example/page", null),
        )
        assertEquals(
            "https://stream.example/favicon.ico",
            normalizedRadioFavicon("", "", "https://stream.example/live"),
        )
        assertEquals(
            "https://cdn.example/favicon.ico",
            normalizedRadioFavicon("ftp://cdn.example/x.png", "https://cdn.example/page", null),
        )
        assertEquals("", normalizedRadioFavicon("ftp://cdn.example/x.png", null, null))
        assertTrue(
            normalizedRadioFavicon("not a url", null, null).let {
                it.isEmpty() || it.startsWith("https://")
            }
        )
        assertTrue(!normalizedRadioFavicon("ftp://cdn.example/x.png", null, null).startsWith("http://"))
    }

    @Test
    fun faviconKeepsDataUrisAndStationLogoUrlDerivesFromRawFavicon() {
        assertEquals(
            "data:image/png;base64,xx",
            normalizedRadioFavicon("data:image/png;base64,xx", null, null),
        )
        val station =
            RadioStation(
                uuid = "station-1",
                name = "Station",
                urlResolved = "https://stream.example/live",
                homepage = "",
                favicon = "http://cdn.example/a.png",
                tags = "",
                countryCode = "",
                language = "",
                codec = "MP3",
                bitrate = 128,
                hls = false,
                lastCheckOk = true,
                sslError = false,
                clickCount = 0,
                votes = 0,
            )
        assertEquals("https://cdn.example/a.png", station.logoUrl)
    }

    @Test
    fun verifiedM80LogoWinsOverDeadHomepageAndStaleFavicon() {
        assertEquals(
            M80_LOGO,
            radioStationLogo(
                favicon = "http://webradiodirectory.com/x.jpg",
                homepage = "https://m80.iol.pt/",
                streamUrl = "https://stream.example/live",
                stationName = "M80 R\u00e1dio \u2013 60s",
            ),
        )
    }

    @Test
    fun verifiedM80BrandCoversWebradioVariants() {
        assertEquals(
            M80_LOGO,
            radioStationLogo(favicon = "", homepage = "", streamUrl = null, stationName = "M80 R\u00e1dio (AAC)"),
        )
        assertEquals(
            M80_LOGO,
            radioStationLogo(favicon = null, homepage = null, streamUrl = null, stationName = "M80 r\u00e1dio"),
        )
    }

    @Test
    fun verifiedRadioComercialLogoWins() {
        assertEquals(
            RADIO_COMERCIAL_LOGO,
            radioStationLogo(
                favicon = "http://webradiodirectory.com/x.jpg",
                homepage = "https://radiocomercial.iol.pt/",
                streamUrl = "https://stream.example/live",
                stationName = "R\u00e1dio Comercial",
            ),
        )
    }

    @Test
    fun verifiedLogosStripLeadingWwwFromHomepageHost() {
        assertEquals(
            M80_LOGO,
            radioStationLogo(
                favicon = "http://webradiodirectory.com/x.jpg",
                homepage = "https://www.m80.pt/",
                streamUrl = "https://stream.example/live",
                stationName = "Station",
            ),
        )
        assertEquals(
            RADIO_COMERCIAL_LOGO,
            radioStationLogo(
                favicon = "http://webradiodirectory.com/x.jpg",
                homepage = "https://www.radiocomercial.pt/",
                streamUrl = "https://stream.example/live",
                stationName = "Station",
            ),
        )
    }

    @Test
    fun unrelatedStationKeepsExistingFallback() {
        assertEquals(
            "https://stream.example/favicon.ico",
            radioStationLogo(
                favicon = "",
                homepage = "",
                streamUrl = "https://stream.example/live",
                stationName = "Station",
            ),
        )
    }

    @Test
    fun stationLogoUrlUsesVerifiedM80LogoForLegacyHomepage() {
        val station =
            RadioStation(
                uuid = "m80-legacy",
                name = "M80 R\u00e1dio \u2013 60s",
                urlResolved = "https://stream.example/live",
                homepage = "https://m80.iol.pt/",
                favicon = "http://webradiodirectory.com/x.jpg",
                tags = "",
                countryCode = "",
                language = "",
                codec = "MP3",
                bitrate = 128,
                hls = false,
                lastCheckOk = true,
                sslError = false,
                clickCount = 0,
                votes = 0,
            )
        assertEquals(M80_LOGO, station.logoUrl)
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
