package app.spotygram

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RadioLogoResolverTest {
    @Before
    fun setUp() {
        RadioLogoRegistry.clear()
    }

    @After
    fun tearDown() {
        RadioLogoRegistry.clear()
    }

    @Test
    fun webRadioDbBrandMatchResolvesM80() = runBlocking {
        val logo = "https://cdn.example/m80.webp"
        var pageCalls = 0
        val resolver =
            DefaultRadioLogoResolver(
                directoryLoader = {
                    RadioLogoDirectory(emptyMap(), mapOf("m80 radio" to logo))
                },
                pageFetcher = {
                    pageCalls++
                    null
                },
                imageProbe = { it == logo },
                sleep = {},
                minIntervalMillis = 0L,
            )
        val station = station(name = "M80 Rádio – 60s", favicon = "", homepage = "")

        assertEquals(logo, resolver.resolve(station))
        assertEquals(0, pageCalls)
    }

    @Test
    fun streamKeyMatchesDifferentCodecExtensions() {
        val mp3 = radioLogoStreamKey("http://stream-icy.bauermedia.pt/m80.mp3")
        val aac = radioLogoStreamKey("https://stream-icy.bauermedia.pt/m80.aac")

        assertEquals(mp3, aac)
        assertEquals("stream-icy.bauermedia.pt/m80", mp3)
    }

    @Test
    fun homepageMetadataCandidatesAreOrderedResolvedAndUpgraded() {
        val html =
            """
            <html><head>
            <script type="application/ld+json">{"@type":"RadioStation","logo":"https:\/\/cdn.example\/logo.png"}</script>
            <meta property="og:image" content="../img/og.png">
            <link rel="apple-touch-icon" href="http://cdn.example/touch.png">
            <link rel="icon" href="/favicon.png">
            </head></html>
            """
                .trimIndent()

        val candidates = radioLogoCandidatesFromHtml(html, "https://site.example/page")

        assertEquals(
            listOf(
                "https://cdn.example/logo.png",
                "https://site.example/img/og.png",
                "https://cdn.example/touch.png",
                "https://site.example/favicon.png",
            ),
            candidates,
        )
    }

    @Test
    fun htmlEntityAndProtocolRelativeAreDecoded() {
        val html =
            """
            <meta property="og:image" content="//cdn.example/a&amp;b.png">
            <link rel="icon" href="&#x2F;img&#x2F;icon.png">
            """
                .trimIndent()

        val candidates = radioLogoCandidatesFromHtml(html, "https://site.example/root")

        assertEquals(
            listOf("https://cdn.example/a&b.png", "https://site.example/img/icon.png"),
            candidates,
        )
    }

    @Test
    fun resolverUsesHomepageWhenDirectoryMisses() = runBlocking {
        val accepted = "https://cdn.example/second.png"
        val html =
            """
            <meta property="og:image" content="https://cdn.example/first.png">
            <meta property="og:image" content="https://cdn.example/second.png">
            """
                .trimIndent()
        var pageCalls = 0
        val resolver =
            DefaultRadioLogoResolver(
                directoryLoader = { RadioLogoDirectory(emptyMap(), emptyMap()) },
                pageFetcher = {
                    pageCalls++
                    RadioLogoPage("https://site.example/page", html)
                },
                imageProbe = { it == accepted },
                sleep = {},
                minIntervalMillis = 0L,
            )
        val station =
            station(
                uuid = "homepage-station",
                name = "Some Radio",
                favicon = "",
                homepage = "https://site.example",
            )

        assertEquals(accepted, resolver.resolve(station))
        assertEquals(1, pageCalls)
    }

    @Test
    fun resolverCachesPositiveResult() = runBlocking {
        val prefs = MapPreferences()
        var now = 1_000L
        val logo = "https://cdn.example/stream.png"
        var directoryCalls = 0
        var pageCalls = 0
        var probeCalls = 0
        val resolver =
            DefaultRadioLogoResolver(
                store = RadioLogoStore(prefs, nowMillis = { now }),
                nowMillis = { now },
                directoryLoader = {
                    directoryCalls++
                    RadioLogoDirectory(mapOf("stream.example/live" to logo), emptyMap())
                },
                pageFetcher = {
                    pageCalls++
                    null
                },
                imageProbe = {
                    probeCalls++
                    it == logo
                },
                sleep = {},
                minIntervalMillis = 0L,
            )
        val station = station(uuid = "cache-positive", name = "Test Radio")

        assertEquals(logo, resolver.resolve(station))
        assertEquals(logo, resolver.resolve(station))
        assertEquals(1, directoryCalls)
        assertEquals(0, pageCalls)
        assertEquals(1, probeCalls)

        RadioLogoRegistry.clear()
        val restored = RadioLogoStore(prefs, nowMillis = { now })
        assertEquals(logo, restored.get(station.uuid))
    }

    @Test
    fun resolverCachesNegativeBriefly() = runBlocking {
        var now = 5_000L
        var pageCalls = 0
        var probeCalls = 0
        val resolver =
            DefaultRadioLogoResolver(
                nowMillis = { now },
                directoryLoader = { RadioLogoDirectory(emptyMap(), emptyMap()) },
                pageFetcher = {
                    pageCalls++
                    null
                },
                imageProbe = {
                    probeCalls++
                    false
                },
                sleep = {},
                minIntervalMillis = 0L,
                negativeTtlMillis = 60_000L,
            )
        val station =
            station(
                uuid = "cache-negative",
                name = "Unknown Radio",
                favicon = "",
                homepage = "https://site.example",
            )

        assertNull(resolver.resolve(station))
        val pagesAfterFirst = pageCalls
        val probesAfterFirst = probeCalls

        assertNull(resolver.resolve(station))
        assertEquals(pagesAfterFirst, pageCalls)
        assertEquals(probesAfterFirst, probeCalls)

        now += 60_001L
        assertNull(resolver.resolve(station))
        assertTrue(pageCalls > pagesAfterFirst)
        assertTrue(probeCalls > probesAfterFirst)
    }

    @Test
    fun failedDirectoryRetriesAndDoesNotNegativeCache() = runBlocking {
        var now = 10_000L
        val logo = "https://cdn.example/m80.webp"
        var directoryCalls = 0
        val resolver =
            DefaultRadioLogoResolver(
                nowMillis = { now },
                directoryLoader = {
                    directoryCalls++
                    if (directoryCalls == 1) {
                        null
                    } else {
                        RadioLogoDirectory(emptyMap(), mapOf("m80 radio" to logo))
                    }
                },
                pageFetcher = { null },
                imageProbe = { it == logo },
                sleep = {},
                minIntervalMillis = 0L,
            )
        val station =
            station(
                uuid = "directory-retry",
                name = "M80 Rádio",
                favicon = "",
                homepage = "",
            )

        assertNull(resolver.resolve(station))
        assertEquals(1, directoryCalls)

        now += 6 * 60 * 1000L

        // A negative-cached station would return null here without touching the directory
        // because the default 6-hour negative TTL has not elapsed, so the logo proves the
        // transient directory failure was not cached.
        assertEquals(logo, resolver.resolve(station))
        assertEquals(2, directoryCalls)
    }

    @Test
    fun storeRoundTripsAndExpires() {
        var now = 1_000L
        val prefs = MapPreferences()
        val logo = "https://cdn.example/logo.png"
        val store = RadioLogoStore(prefs, nowMillis = { now })

        store.put("u1", logo)
        assertEquals(logo, store.get("u1"))

        store.put("u2", "http://insecure.example/logo.png")
        assertNull(store.get("u2"))

        now += RadioLogoStore.POSITIVE_TTL_MILLIS
        assertNull(store.get("u1"))

        now = 1_000L
        RadioLogoRegistry.clear()
        val restored = RadioLogoStore(prefs, nowMillis = { now })
        restored.loadIntoRegistry()
        assertEquals(logo, RadioLogoRegistry.get("u1"))
    }

    @Test
    fun radioStationLogoUrlUsesRegistryOverride() {
        val station =
            station(
                uuid = "override-station",
                name = "M80 Rádio",
                favicon = "",
                homepage = "",
            )
        val override = "https://cdn.example/override.png"

        RadioLogoRegistry.put(station.uuid, override)

        assertEquals(override, station.logoUrl)
    }

    @Test
    fun directoryJsonParsingMatchesNameAndImage() {
        val json =
            """
            {
              "m80_row": {
                "Name": "M80 Rádio",
                "Image": "m80.webp",
                "StreamUri": "https://stream-icy.bauermedia.pt/m80.aac"
              },
              "custom_row": {
                "Name": "Custom FM",
                "Image": "https://cdn.example/custom.png",
                "StreamUri": "http://stream.example/custom.mp3"
              }
            }
            """
                .trimIndent()

        val directory = radioLogoDirectoryFromJson(json)

        assertNotNull(directory)
        val m80 = "https://jcorporation.github.io/webradiodb/db/pics/m80.webp"
        assertEquals(m80, directory!!.byBrand["m80 radio"])
        assertEquals(m80, directory.byStream["stream-icy.bauermedia.pt/m80"])
        assertEquals("https://cdn.example/custom.png", directory.byBrand["custom fm"])
        assertEquals("https://cdn.example/custom.png", directory.byStream["stream.example/custom"])
    }
}

private fun station(
    uuid: String = "station-1",
    name: String = "Test Radio",
    urlResolved: String = "https://stream.example/live",
    homepage: String = "",
    favicon: String = "",
): RadioStation =
    RadioStation(
        uuid = uuid,
        name = name,
        urlResolved = urlResolved,
        homepage = homepage,
        favicon = favicon,
        tags = "",
        countryCode = "",
        language = "",
        codec = "",
        bitrate = 0,
        hls = false,
        lastCheckOk = true,
        sslError = false,
        clickCount = 0,
        votes = 0,
    )

private class MapPreferences(
    val values: MutableMap<String, Any?> = mutableMapOf(),
) : Preferences {
    override fun contains(key: String) = values.containsKey(key)

    override fun getString(key: String, default: String?) = values[key] as? String ?: default

    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default

    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default

    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default

    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor =
        object : Preferences.Editor {
            override fun putString(key: String, value: String?) = apply { values[key] = value }

            override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }

            override fun putInt(key: String, value: Int) = apply { values[key] = value }

            override fun putLong(key: String, value: Long) = apply { values[key] = value }

            override fun putFloat(key: String, value: Float) = apply { values[key] = value }

            override fun remove(key: String) = apply { values.remove(key) }

            override fun clear() = apply { values.clear() }

            override fun commit() = true

            override fun apply() = Unit
        }
}
