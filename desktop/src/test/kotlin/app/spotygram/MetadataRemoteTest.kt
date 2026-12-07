package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataRemoteTest {
    private val iTunesTrack =
        JSONObject(
            """
            {"resultCount":1,"results":[
              {"wrapperType":"track","kind":"song","artistName":"Daft Punk",
               "trackName":"One More Time","collectionName":"Discovery",
               "releaseDate":"2001-03-12T08:00:00Z","primaryGenreName":"Electronic",
               "trackTimeMillis":320000}
            ]}
            """
        )

    private val iTunesAlbum =
        JSONObject(
            """
            {"resultCount":1,"results":[
              {"wrapperType":"collection","collectionType":"Album",
               "artistName":"Daft Punk","collectionName":"Discovery",
               "releaseDate":"2001-03-12T08:00:00Z","primaryGenreName":"Electronic"}
            ]}
            """
        )

    @Test
    fun parsesITunesTrackFields() {
        val candidate = parseITunesTracks(iTunesTrack).single()
        assertEquals(MetadataProvider.ITUNES, candidate.provider)
        assertEquals("One More Time", candidate.title)
        assertEquals("Daft Punk", candidate.artist)
        assertEquals("Discovery", candidate.album)
        assertEquals(2001, candidate.year)
        assertEquals("Electronic", candidate.genre)
        assertEquals(320_000L, candidate.durationMs)
    }

    @Test
    fun parsesITunesTrackWithMissingFields() {
        val candidate =
            parseITunesTracks(
                    JSONObject(
                        """{"results":[{"wrapperType":"track","trackName":"Mystery Song"}]}"""
                    )
                )
                .single()
        assertEquals("Mystery Song", candidate.title)
        assertEquals("", candidate.artist)
        assertEquals("", candidate.album)
        assertEquals(0, candidate.year)
        assertEquals("", candidate.genre)
        assertEquals(0L, candidate.durationMs)
    }

    @Test
    fun parsesITunesAlbumSearch() {
        val candidate =
            parseITunesAlbums(
                    JSONObject(
                        """
                        {"results":[
                          {"wrapperType":"collection","collectionType":"Album",
                           "artistName":"Daft Punk","collectionName":"Discovery",
                           "releaseDate":"2001-03-12T08:00:00Z",
                           "primaryGenreName":"Electronic"}
                        ]}
                        """
                    )
                )
                .single()
        assertEquals("Discovery", candidate.title)
        assertEquals("Discovery", candidate.album)
        assertEquals("Daft Punk", candidate.artist)
        assertEquals(2001, candidate.year)
        assertEquals("Electronic", candidate.genre)
    }

    @Test
    fun parsesDeezerTrackAndConvertsSecondsToMilliseconds() {
        val candidate =
            parseDeezerTracks(
                    JSONObject(
                        """
                        {"data":[
                          {"id":1,"title":"One More Time","duration":320,
                           "artist":{"id":2,"name":"Daft Punk"},
                           "album":{"id":3,"title":"Discovery"}}
                        ]}
                        """
                    )
                )
                .single()
        assertEquals("One More Time", candidate.title)
        assertEquals("Daft Punk", candidate.artist)
        assertEquals("Discovery", candidate.album)
        assertEquals(320_000L, candidate.durationMs)
        assertEquals("3", candidate.albumId)
    }

    @Test
    fun parsesDeezerAlbumDetailGenresAndYear() {
        val candidate =
            parseDeezerAlbumDetail(
                JSONObject(
                    """
                    {"id":3,"title":"Discovery","release_date":"2001-03-12",
                     "artist":{"name":"Daft Punk"},
                     "genres":{"data":[{"name":"Electronic"},{"name":"House"}]}}
                    """
                )
            )!!
        assertEquals(2001, candidate.year)
        assertEquals("Electronic, House", candidate.genre)
    }

    @Test
    fun parsesMusicBrainzRecording() {
        val candidate =
            parseMusicBrainzRecordings(
                    JSONObject(
                        """
                        {"recordings":[
                          {"score":95,"title":"One More Time","length":320000,
                           "artist-credit":[{"name":"Daft Punk","artist":{"name":"Daft Punk"}}],
                           "releases":[{"title":"Discovery","date":"2001-03-12"}],
                           "tags":[{"name":"house"},{"name":"electronic"}]}
                        ]}
                        """
                    )
                )
                .single()
        assertEquals("One More Time", candidate.title)
        assertEquals("Daft Punk", candidate.artist)
        assertEquals("Discovery", candidate.album)
        assertEquals(2001, candidate.year)
        assertEquals("house, electronic", candidate.genre)
        assertEquals(320_000L, candidate.durationMs)
        assertEquals(95f, candidate.score)
    }

    @Test
    fun parsesMusicBrainzReleaseGroup() {
        val candidate =
            parseMusicBrainzReleaseGroups(
                    JSONObject(
                        """
                        {"release-groups":[
                          {"score":98,"title":"Discovery","first-release-date":"2001-03-12",
                           "artist-credit":[{"name":"Daft Punk"}],
                           "genres":[{"name":"French house"}],
                           "tags":[{"name":"electronic"}]}
                        ]}
                        """
                    )
                )
                .single()
        assertEquals("Discovery", candidate.title)
        assertEquals(2001, candidate.year)
        assertEquals("French house, electronic", candidate.genre)
        assertEquals(98f, candidate.score)
    }

    @Test
    fun parsesYearOnlyWithinSaneRange() {
        assertEquals(2001, metadataYear("2001-03-12"))
        assertEquals(1999, metadataYear("1999"))
        assertEquals(0, metadataYear("not a date"))
        assertEquals(0, metadataYear("1899-01-01"))
        assertEquals(0, metadataYear("2999-01-01"))
    }

    @Test
    fun confidenceWeightsExactArtistTitleAlbumAndDuration() {
        val candidate =
            RemoteCandidate(
                provider = MetadataProvider.ITUNES,
                title = "One More Time",
                artist = "Daft Punk",
                album = "Discovery",
                durationMs = 320_000L,
            )
        assertEquals(
            1f,
            metadataConfidence("Daft Punk", "One More Time", "Discovery", 320_000L, candidate),
            0.0001f,
        )
        assertEquals(
            0.6f,
            metadataConfidence("Other Artist", "One More Time", "Discovery", 320_000L, candidate),
            0.0001f,
        )
        val wrongTitle =
            candidate.copy(title = "Different Song", artist = "Daft Punk")
        assertEquals(
            0.7f,
            metadataConfidence(
                "Daft Punk",
                "Some Other Song",
                "Discovery",
                320_000L,
                wrongTitle,
            ),
            0.0001f,
        )
    }

    @Test
    fun confidenceRequiresMatchingTitleAndArtistWithinNoise() {
        val candidate =
            RemoteCandidate(
                provider = MetadataProvider.ITUNES,
                title = "One More Time",
                artist = "Daft Punk",
                album = "Discovery",
            )
        assertTrue(
            metadataConfidence("Daft Punk", "One More Time", "", 0L, candidate) >=
                METADATA_HIGH_CONFIDENCE
        )
        assertTrue(
            metadataConfidence("Other Artist", "One More Time", "", 0L, candidate) <
                METADATA_HIGH_CONFIDENCE
        )
    }

    @Test
    fun confidenceRejectsKaraokeCoverTributeAndLiveVariants() {
        val request = Triple("Daft Punk", "One More Time", "Discovery")
        listOf(
                RemoteCandidate(
                    MetadataProvider.ITUNES,
                    "One More Time (Karaoke Version)",
                    "Daft Punk",
                    "Discovery",
                ),
                RemoteCandidate(
                    MetadataProvider.ITUNES,
                    "One More Time",
                    "Karaoke Kings",
                    "Discovery",
                ),
                RemoteCandidate(
                    MetadataProvider.ITUNES,
                    "One More Time (Cover)",
                    "Daft Punk",
                    "Discovery",
                ),
                RemoteCandidate(
                    MetadataProvider.ITUNES,
                    "One More Time",
                    "Daft Punk Tribute Band",
                    "Discovery",
                ),
                RemoteCandidate(
                    MetadataProvider.ITUNES,
                    "One More Time (Live at Wembley)",
                    "Daft Punk",
                    "Discovery",
                ),
            )
            .forEach { candidate ->
                assertEquals(
                    0f,
                    metadataConfidence(
                        request.first,
                        request.second,
                        request.third,
                        0L,
                        candidate,
                    ),
                    0.0001f,
                )
            }
    }

    @Test
    fun durationWithinToleranceAddsConfidence() {
        val close =
            RemoteCandidate(
                provider = MetadataProvider.DEEZER,
                title = "One More Time",
                artist = "Other Artist",
                durationMs = 320_500L,
            )
        val far = close.copy(durationMs = 340_000L)
        assertEquals(
            0.5f,
            metadataConfidence("Daft Punk", "One More Time", "", 320_000L, close),
            0.0001f,
        )
        assertEquals(
            0.4f,
            metadataConfidence("Daft Punk", "One More Time", "", 320_000L, far),
            0.0001f,
        )
    }

    @Test
    fun lookupUsesFakeFetcherAndCachesRawResponse() = kotlinx.coroutines.runBlocking {
        val root = Files.createTempDirectory("mlib-remote-cache").toFile()
        val cacheFile = File(root, "cache.json")
        var fetches = 0
        val remote =
            HttpMetadataRemote(cacheFile) { url ->
                fetches++
                assertTrue(url.startsWith("https://itunes.apple.com/search"))
                iTunesAlbum.toString()
            }
        try {
            val first =
                remote.lookupAlbum("Daft Punk", "Discovery", setOf(MetadataProvider.ITUNES))!!
            assertEquals(2001, first.year)
            assertEquals("Electronic", first.genre)
            assertEquals(MetadataProvider.ITUNES, first.provider)
            assertTrue(first.confidence >= METADATA_HIGH_CONFIDENCE)
            assertEquals(1, fetches)

            val second =
                HttpMetadataRemote(cacheFile) { error("cache hit must not fetch") }
                    .lookupAlbum("Daft Punk", "Discovery", setOf(MetadataProvider.ITUNES))!!
            assertEquals(first, second)
            assertTrue(cacheFile.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun lookupStopsAfterFirstCompleteHighConfidenceProvider() = kotlinx.coroutines.runBlocking {
        val root = Files.createTempDirectory("mlib-remote-order").toFile()
        val urls = mutableListOf<String>()
        val remote =
            HttpMetadataRemote(File(root, "cache.json")) { url ->
                urls += url
                iTunesAlbum.toString()
            }
        try {
            val match =
                remote.lookupAlbum(
                    "Daft Punk",
                    "Discovery",
                    setOf(MetadataProvider.ITUNES, MetadataProvider.DEEZER),
                )!!
            assertEquals(MetadataProvider.ITUNES, match.provider)
            assertEquals(1, urls.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun lookupReturnsAmbiguousMatchBelowHighThreshold() = kotlinx.coroutines.runBlocking {
        val root = Files.createTempDirectory("mlib-remote-ambiguous").toFile()
        val remote =
            HttpMetadataRemote(File(root, "cache.json")) {
                """
                {"results":[{"wrapperType":"collection","collectionType":"Album",
                 "artistName":"Other Artist","collectionName":"Discovery",
                 "releaseDate":"2001-03-12","primaryGenreName":"Electronic"}]}
                """
            }
        try {
            val match =
                remote.lookupAlbum("Daft Punk", "Discovery", setOf(MetadataProvider.ITUNES))
            assertNotNull(match)
            assertTrue(match!!.confidence >= METADATA_AMBIGUOUS_CONFIDENCE)
            assertTrue(match.confidence < METADATA_HIGH_CONFIDENCE)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun lookupRejectsKaraokeCandidate() = kotlinx.coroutines.runBlocking {
        val root = Files.createTempDirectory("mlib-remote-karaoke").toFile()
        val remote =
            HttpMetadataRemote(File(root, "cache.json")) {
                """
                {"results":[{"wrapperType":"collection","collectionType":"Album",
                 "artistName":"Karaoke Kings","collectionName":"Discovery (Karaoke)",
                 "releaseDate":"2001-03-12","primaryGenreName":"Karaoke"}]}
                """
            }
        try {
            assertNull(
                remote.lookupAlbum("Daft Punk", "Discovery", setOf(MetadataProvider.ITUNES))
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun concurrentDeezerLookupsStayWithinProviderLimit() = runBlocking {
        val root = Files.createTempDirectory("mlib-remote-concurrency").toFile()
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val remote =
            HttpMetadataRemote(
                File(root, "cache.json"),
                fetcher = { _ ->
                    val now = active.incrementAndGet()
                    maxActive.accumulateAndGet(now) { current, candidate ->
                        maxOf(current, candidate)
                    }
                    delay(40)
                    active.decrementAndGet()
                    """
                    {"data":[{"id":1,"title":"Title","duration":320,
                     "release_date":"2001-03-12",
                     "artist":{"id":2,"name":"Artist"}}]}
                    """
                },
                nowMillis = { 0L },
                sleep = {},
            )
        try {
            coroutineScope {
                (1..9)
                    .map { index ->
                        async {
                            remote.lookupTrack(
                                "Artist $index",
                                "Title $index",
                                "",
                                0L,
                                setOf(MetadataProvider.DEEZER),
                            )
                        }
                    }
                    .awaitAll()
            }
            assertTrue(maxActive.get() in 2..MetadataProvider.DEEZER.maxConcurrent)
            assertEquals(0, active.get())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun musicBrainzLookupsRemainSerial() = runBlocking {
        val root = Files.createTempDirectory("mlib-remote-mb-serial").toFile()
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val remote =
            HttpMetadataRemote(
                File(root, "cache.json"),
                fetcher = { _ ->
                    val now = active.incrementAndGet()
                    maxActive.accumulateAndGet(now) { current, candidate ->
                        maxOf(current, candidate)
                    }
                    delay(20)
                    active.decrementAndGet()
                    """
                    {"release-groups":[{"score":100,"title":"Album",
                     "first-release-date":"2001-03-12",
                     "artist-credit":[{"name":"Artist"}],
                     "tags":[{"name":"Rock"}]}]}
                    """
                },
                nowMillis = { 0L },
                sleep = {},
            )
        try {
            val results =
                coroutineScope {
                    (1..4)
                        .map { index ->
                            async {
                                remote.lookupAlbum(
                                    "Artist $index",
                                    "Album $index",
                                    setOf(MetadataProvider.MUSICBRAINZ),
                                )
                            }
                        }
                        .awaitAll()
                }
            assertEquals(4, results.size)
            assertEquals(1, maxActive.get())
            assertEquals(0, active.get())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun cacheStoresReadsExpiresEvictsAndRecoversFromCorruption() {
        val root = Files.createTempDirectory("mlib-lookup-cache").toFile()
        val file = File(root, "cache.json")
        try {
            val cache = MetadataLookupCache(file, ttlMillis = 1_000, maxEntries = 2)
            cache.put("ITUNES|ALBUM|daft punk discovery", "{\"a\":1}", now = 10_000)
            assertEquals("{\"a\":1}", cache.get("ITUNES|ALBUM|daft punk discovery", now = 10_500))
            assertNull(cache.get("ITUNES|ALBUM|daft punk discovery", now = 12_000))

            cache.put("a", "{\"a\":1}", now = 1)
            cache.put("b", "{\"b\":1}", now = 2)
            cache.put("c", "{\"c\":1}", now = 3)
            assertNull(cache.get("a", now = 3))
            assertEquals("{\"b\":1}", cache.get("b", now = 3))
            assertEquals("{\"c\":1}", cache.get("c", now = 3))

            file.writeText("{not json")
            val corrupt = MetadataLookupCache(file)
            assertNull(corrupt.get("b"))
            corrupt.put("d", "{\"d\":1}", now = 4)
            assertEquals("{\"d\":1}", corrupt.get("d", now = 4))

            val leftovers =
                root.listFiles().orEmpty().filter {
                    it.name.startsWith(".${file.name}-") && it.name.endsWith(".tmp")
                }
            assertTrue(leftovers.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingCacheFileIsANoOp() {
        val cache = MetadataLookupCache(null)
        cache.put("a", "{\"a\":1}")
        assertNull(cache.get("a"))
    }
}
