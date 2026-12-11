package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class RecommendationSourcesTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun installText() {
            TestAppText.install()
        }
    }

    private fun playlist(
        id: Long,
        name: String,
        trackCount: Int,
        coverUrl: String = "",
    ) = Playlist(
        id = id,
        name = name,
        tracks = (1..trackCount).map { "track-$id-$it" },
        coverUrl = coverUrl,
    )

    private fun track(
        id: String,
        available: Boolean = true,
        localPath: String = "",
        art: String = "",
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = "Track $id",
        artist = "Artist",
        duration = 200,
        size = 1_000,
        source = "GinjMusic",
        date = 0,
        art = art,
        path = localPath,
        available = available,
    )

    private fun source(provider: () -> List<Playlist>) =
        MyPlaylistsSource(provider) { id -> track(id) }

    private fun station(
        uuid: String,
        url: String = "https://stream.example/$uuid",
        favicon: String = "",
        countryCode: String = "PT",
        tags: String = "jazz",
    ) = RadioStation(
        uuid = uuid,
        name = "Station $uuid",
        urlResolved = url,
        homepage = "https://example.com/$uuid",
        favicon = favicon,
        tags = tags,
        countryCode = countryCode,
        language = "pt",
        codec = "MP3",
        bitrate = 128,
        hls = false,
        lastCheckOk = true,
        sslError = false,
        clickCount = 0,
        votes = 0,
    )

    @Test
    fun myPlaylistsMapFieldsAndPreserveLibraryOrder() {
        val source =
            source {
                listOf(
                    playlist(7, "Road trip", 3, "https://images.example/road.jpg"),
                    playlist(8, "Single", 1),
                )
            }

        val items = source.recommendations(10)

        assertEquals(2, items.size)
        val first = items.first()
        assertEquals("rec:playlist:7", first.id)
        assertEquals(RecommendationCategory.MY_PLAYLISTS, first.category)
        assertEquals(RecommendationKind.PLAYLIST, first.kind)
        assertEquals("rec:playlist:7", first.mediaId)
        assertEquals("Road trip", first.title)
        assertEquals("3 tracks", first.subtitle)
        assertEquals("https://images.example/road.jpg", first.artworkUri)
        assertEquals(0f, first.rank)
        assertEquals("rec:playlist:8", items.last().mediaId)
        assertEquals("1 track", items.last().subtitle)
        assertEquals(1f, items.last().rank)
    }

    @Test
    fun myPlaylistsSkipEmptyPlaylistsButKeepLibraryRanks() {
        val source =
            source {
                listOf(
                    playlist(1, "Empty", 0),
                    playlist(2, "Two", 2),
                    playlist(3, "Three", 3),
                )
            }

        val items = source.recommendations(10)

        assertEquals(listOf("rec:playlist:2", "rec:playlist:3"), items.map { it.mediaId })
        assertEquals(listOf(1f, 2f), items.map { it.rank })
    }

    @Test
    fun myPlaylistsKeepOnlySafeArtwork() {
        val source =
            source {
                listOf(
                    playlist(1, "Http", 1, "http://images.example/a.jpg"),
                    playlist(2, "Data", 1, "data:image/png;base64,abc"),
                    playlist(3, "Https", 1, "https://images.example/b.jpg"),
                    playlist(4, "Blank", 1),
                )
            }

        val items = source.recommendations(10)

        assertNull(items[0].artworkUri)
        assertEquals("data:image/png;base64,abc", items[1].artworkUri)
        assertEquals("https://images.example/b.jpg", items[2].artworkUri)
        assertNull(items[3].artworkUri)
    }

    @Test
    fun myPlaylistsHonorLimitAndProviderFailure() {
        var called = false
        var source =
            source {
                called = true
                listOf(playlist(1, "One", 1), playlist(2, "Two", 2), playlist(3, "Three", 3))
            }
        assertEquals(2, source.recommendations(2).size)
        assertTrue(called)

        called = false
        assertEquals(0, source.recommendations(0).size)
        assertFalse(called)

        val failing = source { throw IllegalStateException("boom") }
        assertTrue(failing.recommendations(5).isEmpty())
    }

    @Test
    fun myPlaylistsRequireAtLeastOnePlayableTrackAndCountOnlyPlayableOnes() {
        val tracks =
            mapOf(
                "track-1-1" to track("track-1-1", available = false),
                "track-2-1" to track("track-2-1", available = true),
                "track-2-2" to track("track-2-2", available = false),
                "track-2-3" to track("track-2-3", available = false, localPath = "/music/3.mp3"),
            )
        val source =
            MyPlaylistsSource(
                { listOf(playlist(1, "Dead", 1), playlist(2, "Alive", 3)) },
                { tracks[it] },
            )

        val items = source.recommendations(10)

        assertEquals(listOf("rec:playlist:2"), items.map { it.mediaId })
        assertEquals("2 tracks", items.single().subtitle)
        assertEquals(1f, items.single().rank)
    }

    @Test
    fun myPlaylistsFallBackToPlayableTrackArtwork() {
        val tracks =
            mapOf(
                "track-3-1" to track(
                    "track-3-1",
                    available = false,
                    art = "https://images.example/dead.jpg",
                ),
                "track-3-2" to track(
                    "track-3-2",
                    art = "https://images.example/live.jpg",
                ),
            )
        val source =
            MyPlaylistsSource({ listOf(playlist(3, "Art", 2)) }) { tracks[it] }

        assertEquals(
            "https://images.example/live.jpg",
            source.recommendations(10).single().artworkUri,
        )
    }

    @Test
    fun favoriteRadiosFollowFavoritesOrderAndOnlyHttpsStations() {
        val source =
            FavoriteRadiosSource {
                listOf(
                    station("http", url = "http://stream.example/http"),
                    station("a", favicon = "https://images.example/a.png"),
                    station("b", countryCode = "", tags = ""),
                )
            }

        val items = source.recommendations(10)

        assertEquals(listOf("radio:a", "radio:b"), items.map { it.mediaId })
        val first = items.first()
        assertEquals("radio:a", first.id)
        assertEquals(RecommendationCategory.FAVORITE_RADIOS, first.category)
        assertEquals(RecommendationKind.RADIO, first.kind)
        assertEquals("Station a", first.title)
        assertEquals("PT · jazz", first.subtitle)
        assertEquals("https://images.example/a.png", first.artworkUri)
        assertEquals(1f, first.rank)
        assertEquals("", items.last().subtitle)
        assertEquals(2f, items.last().rank)
    }

    @Test
    fun favoriteRadioSubtitleUsesCountryAndTags() {
        val source =
            FavoriteRadiosSource {
                listOf(
                    station("both", countryCode = "PT", tags = "jazz, smooth"),
                    station("tags", countryCode = "", tags = "rock"),
                    station("country", countryCode = "FR", tags = ""),
                    station("none", countryCode = "", tags = ""),
                )
            }

        assertEquals(
            listOf("PT · jazz, smooth", "rock", "FR", ""),
            source.recommendations(10).map { it.subtitle },
        )
    }

    @Test
    fun favoriteRadiosKeepOnlySafeArtworkAndHonorLimit() {
        val source =
            FavoriteRadiosSource {
                listOf(
                    station("http", favicon = "http://images.example/a.png"),
                    station("data", favicon = "data:image/png;base64,abc"),
                    station("https", favicon = "https://images.example/b.png"),
                )
            }

        val items = source.recommendations(10)
        assertEquals("https://images.example/a.png", items[0].artworkUri)
        assertEquals("data:image/png;base64,abc", items[1].artworkUri)
        assertEquals("https://images.example/b.png", items[2].artworkUri)
        assertEquals(1, source.recommendations(1).size)
    }

    @Test
    fun favoriteRadiosHonorZeroLimitAndProviderFailure() {
        var called = false
        val source =
            FavoriteRadiosSource {
                called = true
                listOf(station("a"))
            }

        assertTrue(source.recommendations(0).isEmpty())
        assertFalse(called)
        assertEquals(1, source.recommendations(1).size)
        assertTrue(called)

        val failing = FavoriteRadiosSource { throw IllegalStateException("boom") }
        assertTrue(failing.recommendations(5).isEmpty())
    }
}
