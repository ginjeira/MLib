package app.spotygram

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class AutoLibraryTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun installText() {
            TestAppText.install()
        }
    }

    private val labels =
        AutoLibrary.Labels(
            home = "Home",
            allTracks = "All tracks",
            playlists = "Playlists",
            albums = "Albums",
            artists = "Artists",
            favorites = "Favorites",
            offline = "Offline",
            recent = "Recent",
            library = "Library",
            music = "Music",
            radio = "Radio",
            podcasts = "Podcasts",
            radioFavorites = "Radio favorites",
            radioRecents = "Radio recents",
            podcastContinue = "Continue",
            podcastSubscriptions = "Subscriptions",
            podcastRecent = "Recent episodes",
        )

    @After
    fun clearArtworkState() {
        AutoLibrary.allowedLocalRoots = emptyList()
        AutoLibrary.clearArtworkCache()
    }

    private fun track(
        id: String,
        title: String = "Track $id",
        artist: String = "Artist",
        liked: Boolean = false,
        path: String = "",
        available: Boolean = true,
        temporary: Boolean = false,
        date: Long = 0,
        art: String = "",
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = title,
        artist = artist,
        duration = 200,
        size = 1_000,
        source = "GinjMusic",
        date = date,
        art = art,
        path = path,
        liked = liked,
        available = available,
        temporary = temporary,
    )

    private fun library(
        tracks: List<Track> = emptyList(),
        albums: List<Album> = emptyList(),
        playlists: List<Playlist> = emptyList(),
    ) = LibraryState(tracks = tracks, albums = albums, playlists = playlists)

    private fun station(
        uuid: String,
        name: String = "Station $uuid",
        url: String = "https://stream.example/$uuid",
        favicon: String = "",
        tags: String = "",
        countryCode: String = "",
        language: String = "",
        hls: Boolean = false,
    ) = RadioStation(
        uuid = uuid,
        name = name,
        urlResolved = url,
        homepage = "",
        favicon = favicon,
        tags = tags,
        countryCode = countryCode,
        language = language,
        codec = "MP3",
        bitrate = 128,
        hls = hls,
        lastCheckOk = true,
        sslError = false,
        clickCount = 0,
        votes = 0,
    )

    @Test
    fun rootOffersMusicRadioAndPodcasts() {
        val nodes = AutoLibrary.root(labels)
        assertEquals(
            listOf(AutoLibrary.MUSIC, AutoLibrary.RADIO, AutoLibrary.PODCASTS),
            nodes.map { it.id },
        )
        assertEquals(listOf("Music", "Radio", "Podcasts"), nodes.map { it.title })
        assertTrue(nodes.none { it.playable })
        assertTrue(nodes.none { it.playableCollection })
    }

    @Test
    fun musicGroupsHomeAndLibrary() {
        val nodes = AutoLibrary.children(AutoLibrary.MUSIC, library(), labels)
        assertEquals(
            listOf(AutoLibrary.HOME, AutoLibrary.LIBRARY),
            nodes.map { it.id },
        )
        assertEquals(listOf("Home", "Library"), nodes.map { it.title })
        assertTrue(nodes.none { it.playable })
        assertTrue(nodes.none { it.playableCollection })
    }

    @Test
    fun podcastsExposeContinueSubscriptionsAndRecentFolders() {
        val nodes = AutoLibrary.children(AutoLibrary.PODCASTS, library(), labels)
        assertEquals(
            listOf(
                AutoPodcasts.PODCAST_CONTINUE,
                AutoPodcasts.PODCAST_SUBSCRIPTIONS,
                AutoPodcasts.PODCAST_RECENT,
            ),
            nodes.map { it.id },
        )
        assertEquals(
            listOf("Continue", "Subscriptions", "Recent episodes"),
            nodes.map { it.title },
        )
        assertTrue(nodes.none { it.playable })
        assertTrue(nodes.none { it.playableCollection })
    }

    @Test
    fun itemResolvesMusicAndPodcastFolders() {
        val state = library()
        assertEquals(AutoLibrary.MUSIC, AutoLibrary.item(AutoLibrary.MUSIC, state, labels)?.id)
        assertEquals("Music", AutoLibrary.item(AutoLibrary.MUSIC, state, labels)?.title)
        assertEquals(
            AutoLibrary.PODCASTS,
            AutoLibrary.item(AutoLibrary.PODCASTS, state, labels)?.id,
        )
        assertEquals("Podcasts", AutoLibrary.item(AutoLibrary.PODCASTS, state, labels)?.title)
        assertEquals(
            AutoPodcasts.PODCAST_CONTINUE,
            AutoLibrary.item(AutoPodcasts.PODCAST_CONTINUE, state, labels)?.id,
        )
        assertEquals(
            AutoPodcasts.PODCAST_SUBSCRIPTIONS,
            AutoLibrary.item(AutoPodcasts.PODCAST_SUBSCRIPTIONS, state, labels)?.id,
        )
        assertEquals(
            AutoPodcasts.PODCAST_RECENT,
            AutoLibrary.item(AutoPodcasts.PODCAST_RECENT, state, labels)?.id,
        )
    }

    @Test
    fun libraryGroupsTheTrackSections() {
        val ids = AutoLibrary.children(AutoLibrary.LIBRARY, library(), labels).map { it.id }
        assertEquals(
            listOf(
                AutoLibrary.ALL_TRACKS,
                AutoLibrary.FAVORITES,
                AutoLibrary.OFFLINE,
                AutoLibrary.PLAYLISTS,
                AutoLibrary.ALBUMS,
                AutoLibrary.ARTISTS,
            ),
            ids,
        )
    }

    @Test
    fun radioExposesFavoritesAndRecentsFolders() {
        val nodes = AutoLibrary.children(AutoLibrary.RADIO, library(), labels)
        assertEquals(
            listOf(AutoLibrary.RADIO_FAVORITES, AutoLibrary.RADIO_RECENTS),
            nodes.map { it.id },
        )
        assertTrue(nodes.none { it.playable })
        assertTrue(nodes.none { it.playableCollection })
    }

    @Test
    fun radioCollectionsHideStationsThatCannotPlayInCar() {
        val https = station("https")
        val http = station("http", url = "http://plain.example/stream")
        val nodes =
            AutoLibrary.children(
                AutoLibrary.RADIO_FAVORITES,
                library(),
                labels,
                radioFavorites = listOf(http, https),
            )
        assertEquals(listOf("radio:https"), nodes.map { it.id })
        assertTrue(nodes.single().playable)
        assertFalse(nodes.single().playableCollection)
    }

    @Test
    fun radioStationsArePlayableLeavesWithMetadata() {
        val favorite =
            station(
                "fav-1",
                name = "Jazz FM",
                tags = "jazz",
                favicon = "https://stream.example/jazz.png",
                countryCode = "PT",
                language = "Portuguese",
            )
        val recent = station("rec-1", name = "News Radio")
        val node =
            AutoLibrary.children(
                AutoLibrary.RADIO_FAVORITES,
                library(),
                labels,
                radioFavorites = listOf(favorite),
                radioRecents = listOf(recent),
            ).single()
        assertEquals("radio:fav-1", node.id)
        assertEquals("Jazz FM", node.title)
        assertEquals("jazz", node.artist)
        assertEquals("PT/Portuguese", node.album)
        assertEquals("https://stream.example/jazz.png", node.artworkUrl)
        assertTrue(node.playable)
        assertFalse(node.playableCollection)

        val recentNode =
            AutoLibrary.children(
                AutoLibrary.RADIO_RECENTS,
                library(),
                labels,
                radioFavorites = listOf(favorite),
                radioRecents = listOf(recent),
            ).single()
        assertEquals("radio:rec-1", recentNode.id)
        assertEquals("News Radio", recentNode.title)
    }

    @Test
    fun radioFaviconNormalizesHttpsOrData() {
        val http = station("http", favicon = "http://stream.example/cover.png")
        val data = station("data", favicon = "data:image/png;base64,QQ==")
        val nodes =
            AutoLibrary.children(
                AutoLibrary.RADIO_FAVORITES,
                library(),
                labels,
                radioFavorites = listOf(http, data),
            )
        assertEquals("https://stream.example/cover.png", nodes[0].artworkUrl)
        assertNull(nodes[0].artworkData)
        assertEquals("", nodes[1].artworkUrl)
        assertArrayEquals(byteArrayOf('A'.code.toByte()), nodes[1].artworkData)
    }

    @Test
    fun itemResolvesLibraryRadioCollectionsAndStations() {
        val state = library()
        val favorite = station("fav-1", name = "Jazz FM")
        val recent = station("rec-1", name = "News Radio")
        assertEquals(AutoLibrary.LIBRARY, AutoLibrary.item(AutoLibrary.LIBRARY, state, labels)?.id)
        assertEquals(AutoLibrary.RADIO, AutoLibrary.item(AutoLibrary.RADIO, state, labels)?.id)
        assertEquals(
            AutoLibrary.RADIO_FAVORITES,
            AutoLibrary.item(AutoLibrary.RADIO_FAVORITES, state, labels)?.id,
        )
        assertEquals(
            AutoLibrary.RADIO_RECENTS,
            AutoLibrary.item(AutoLibrary.RADIO_RECENTS, state, labels)?.id,
        )
        val favoriteNode =
            AutoLibrary.item(
                "radio:fav-1",
                state,
                labels,
                listOf(favorite),
                listOf(recent),
            )
        assertEquals("radio:fav-1", favoriteNode?.id)
        assertEquals("Jazz FM", favoriteNode?.title)
        val recentNode =
            AutoLibrary.item(
                "radio:rec-1",
                state,
                labels,
                listOf(favorite),
                listOf(recent),
            )
        assertEquals("radio:rec-1", recentNode?.id)
        assertNull(AutoLibrary.item("radio:missing", state, labels, listOf(favorite)))
        assertEquals(
            AutoLibrary.ALL_TRACKS,
            AutoLibrary.item(AutoLibrary.ALL_TRACKS, state, labels)?.id,
        )
        assertEquals(AutoLibrary.PLAYLISTS, AutoLibrary.item(AutoLibrary.PLAYLISTS, state, labels)?.id)
        assertEquals(AutoLibrary.ALBUMS, AutoLibrary.item(AutoLibrary.ALBUMS, state, labels)?.id)
        assertEquals(AutoLibrary.ARTISTS, AutoLibrary.item(AutoLibrary.ARTISTS, state, labels)?.id)
        assertEquals(
            AutoLibrary.FAVORITES,
            AutoLibrary.item(AutoLibrary.FAVORITES, state, labels)?.id,
        )
        assertEquals(AutoLibrary.OFFLINE, AutoLibrary.item(AutoLibrary.OFFLINE, state, labels)?.id)
    }

    @Test
    fun homeGroupsSuggestedRecentFavoritesOfflineAndPlaylists() {
        val ids = AutoLibrary.children(AutoLibrary.HOME, library(), labels).map { it.id }
        assertEquals(
            listOf(
                AutoLibrary.SUGGESTED,
                AutoLibrary.RECENT,
                AutoLibrary.FAVORITES,
                AutoLibrary.OFFLINE,
                AutoLibrary.PLAYLISTS,
            ),
            ids,
        )
    }

    @Test
    fun homeOffersSuggestedAsABrowsableFolder() {
        val suggested =
            AutoLibrary.children(AutoLibrary.HOME, library(), labels)
                .single { it.id == AutoLibrary.SUGGESTED }
        assertFalse(suggested.playable)
        assertFalse(suggested.playableCollection)
        assertEquals("For you", suggested.title)
        assertEquals(
            AutoLibrary.SUGGESTED,
            AutoLibrary.item(AutoLibrary.SUGGESTED, library(), labels)?.id,
        )
        assertEquals(
            listOf(AutoLibrary.MUSIC, AutoLibrary.RADIO, AutoLibrary.PODCASTS),
            AutoLibrary.root(labels).map { it.id },
        )
        assertTrue(AutoLibrary.children(AutoLibrary.SUGGESTED, library(), labels).isEmpty())
    }

    @Test
    fun playableCollectionsAreMarkedForTheCar() {
        val state =
            library(
                tracks = listOf(track("1", artist = "Daft Punk")),
                playlists = listOf(Playlist(id = 7, name = "Road trip", tracks = listOf("1"))),
                albums =
                    listOf(
                        Album(
                            id = "a",
                            title = "Discovery",
                            artist = "Daft Punk",
                            year = "2001",
                            tracks = listOf("1"),
                            createdAt = 1,
                            updatedAt = 2,
                        )
                    ),
            )
        assertTrue(AutoLibrary.item(AutoLibrary.ALL_TRACKS, state, labels)!!.playableCollection)
        assertTrue(AutoLibrary.item(AutoLibrary.FAVORITES, state, labels)!!.playableCollection)
        assertTrue(
            AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels).single().playableCollection
        )
        assertTrue(
            AutoLibrary.children(AutoLibrary.ALBUMS, state, labels).single().playableCollection
        )
        assertTrue(
            AutoLibrary.children(AutoLibrary.ARTISTS, state, labels).single().playableCollection
        )
    }

    @Test
    fun collectionNodesAdvertisePlayableAlbumAndPlaylistKinds() {
        val state =
            library(
                tracks = listOf(track("1", artist = "Daft Punk")),
                playlists = listOf(Playlist(id = 7, name = "Road trip", tracks = listOf("1"))),
                albums =
                    listOf(
                        Album(
                            id = "a",
                            title = "Discovery",
                            artist = "Daft Punk",
                            tracks = listOf("1"),
                            createdAt = 1,
                            updatedAt = 2,
                        )
                    ),
            )
        val playlist = AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels).single()
        val album = AutoLibrary.children(AutoLibrary.ALBUMS, state, labels).single()
        val track = AutoLibrary.children(AutoLibrary.ALL_TRACKS, state, labels).single()
        val folder = AutoLibrary.item(AutoLibrary.PLAYLISTS, state, labels)!!

        assertTrue(playlist.isPlayableNode())
        assertEquals(AutoMediaKind.PLAYLIST, playlist.mediaKind())
        assertTrue(album.isPlayableNode())
        assertEquals(AutoMediaKind.ALBUM, album.mediaKind())
        assertTrue(track.isPlayableNode())
        assertEquals(AutoMediaKind.TRACK, track.mediaKind())
        assertFalse(folder.isPlayableNode())
        assertEquals(AutoMediaKind.FOLDER, folder.mediaKind())
    }

    @Test
    fun artworkBudgetCapsPerItemAndWholePage() {
        val budget = AutoLibrary.ArtworkBudget()
        assertNull(budget.take(ByteArray(AutoLibrary.ITEM_ARTWORK_LIMIT + 1)))

        val chunk = ByteArray(100 * 1024)
        var embedded = 0
        repeat(10) {
            if (budget.take(chunk) != null) embedded++
        }

        assertEquals(7, embedded)
        assertEquals(AutoLibrary.RESPONSE_ARTWORK_LIMIT - 700 * 1024, budget.remainingBytes)
    }

    @Test
    fun albumAndPlaylistArtworkFallBackToTrackArt() {
        val artwork = "data:image/jpeg;base64,QQ=="
        val state =
            library(
                tracks = listOf(track("1", artist = "Daft Punk", art = artwork)),
                playlists = listOf(Playlist(id = 7, name = "Road trip", tracks = listOf("1"))),
                albums =
                    listOf(
                        Album(
                            id = "a",
                            title = "Discovery",
                            artist = "Daft Punk",
                            year = "2001",
                            tracks = listOf("1"),
                            createdAt = 1,
                            updatedAt = 2,
                        )
                    ),
            )
        val album = AutoLibrary.children(AutoLibrary.ALBUMS, state, labels).single()
        val playlist = AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels).single()
        assertArrayEquals(byteArrayOf('A'.code.toByte()), album.artworkData)
        assertArrayEquals(byteArrayOf('A'.code.toByte()), playlist.artworkData)
    }

    @Test
    fun localArtworkFilesAreEmbeddedForTheCar() {
        val file = java.io.File.createTempFile("mlib-art", ".jpg")
        file.writeBytes(byteArrayOf(1, 2, 3))
        AutoLibrary.allowedLocalRoots = listOf(file.parentFile)
        try {
            val state = library(tracks = listOf(track("1", art = file.absolutePath)))
            val node = AutoLibrary.children(AutoLibrary.ALL_TRACKS, state, labels).single()
            assertArrayEquals(byteArrayOf(1, 2, 3), node.artworkData)
        } finally {
            file.delete()
        }
    }

    @Test
    fun localArtworkOutsideAnAllowedRootIsNotRead() {
        val root = java.nio.file.Files.createTempDirectory("mlib-art-root").toFile()
        val allowed = java.io.File(root, "allowed").apply { mkdirs() }
        val outside = java.io.File(root, "outside.jpg").apply { writeBytes(byteArrayOf(9, 9)) }
        AutoLibrary.allowedLocalRoots = listOf(allowed)
        try {
            val state =
                library(
                    tracks = listOf(
                        track("1", art = outside.absolutePath),
                        track("2", art = "javascript:alert(1)"),
                        track("3", art = "relative/cover.jpg"),
                        track("4", art = "content://attacker/cover"),
                    )
                )
            val items = AutoLibrary.children(AutoLibrary.ALL_TRACKS, state, labels)
            assertTrue(items.all { it.artworkData == null && it.artworkUrl.isBlank() })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun dataUriLimitIsEnforcedBeforeBase64Decode() {
        val bytes = ByteArray(3_000) { 1 }
        val encoded = java.util.Base64.getEncoder().encodeToString(bytes)
        val uri = "data:image/png;base64,$encoded"
        assertNull(AutoLibrary.decodeDataUri(uri, maxBytes = 100))
        assertArrayEquals(bytes, AutoLibrary.decodeDataUri(uri, maxBytes = bytes.size))
    }

    @Test
    fun artworkCacheIsBoundedByBytesAndCanBeCleared() {
        val root = java.nio.file.Files.createTempDirectory("mlib-art-cache").toFile()
        AutoLibrary.allowedLocalRoots = listOf(root)
        try {
            val payload = ByteArray(1_500_000) { 7 }
            val albums =
                (1..8).map { index ->
                    val file = java.io.File(root, "cover-$index.jpg").apply { writeBytes(payload) }
                    Album(
                        id = "a$index",
                        title = "Album $index",
                        artist = "Artist",
                        coverUrl = file.absolutePath,
                        createdAt = 1,
                        updatedAt = 2,
                    )
                }
            AutoLibrary.children(AutoLibrary.ALBUMS, library(albums = albums), labels)
            assertTrue(AutoLibrary.artworkCacheEntries() <= 64)
            assertTrue(AutoLibrary.artworkCacheBytes() <= AutoLibrary.ARTWORK_CACHE_MAX_BYTES)
            assertTrue(AutoLibrary.artworkCacheBytes() < payload.size.toLong() * albums.size)
            AutoLibrary.clearArtworkCache()
            assertEquals(0L, AutoLibrary.artworkCacheBytes())
            assertEquals(0, AutoLibrary.artworkCacheEntries())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun playableFiltersOutUnavailableRemoteTracks() {
        val state =
            library(
                tracks =
                    listOf(
                        track("1", available = true),
                        track("2", available = false),
                        track("3", available = false, path = "/music/3.mp3"),
                    )
            )
        val ids = AutoLibrary.children(AutoLibrary.ALL_TRACKS, state, labels).map { it.id }
        assertEquals(listOf("track:1", "track:3"), ids)
    }

    @Test
    fun favoritesOnlyIncludeLikedPlayableTracks() {
        val state =
            library(
                tracks =
                    listOf(
                        track("1", liked = true),
                        track("2", liked = false),
                        track("3", liked = true, available = false),
                    )
            )
        val ids = AutoLibrary.children(AutoLibrary.FAVORITES, state, labels).map { it.id }
        assertEquals(listOf("track:1"), ids)
    }

    @Test
    fun offlineExcludesTemporaryFiles() {
        val state =
            library(
                tracks =
                    listOf(
                        track("1", path = "/music/1.mp3"),
                        track("2", path = "/cache/2.mp3", temporary = true),
                        track("3"),
                    )
            )
        val ids = AutoLibrary.children(AutoLibrary.OFFLINE, state, labels).map { it.id }
        assertEquals(listOf("track:1"), ids)
    }

    @Test
    fun recentIsNewestFirstAndCapped() {
        val tracks =
            (1..AutoLibrary.RECENT_LIMIT + 5).map { i ->
                track(i.toString(), date = i.toLong())
            }
        val ids = AutoLibrary.children(AutoLibrary.RECENT, library(tracks), labels).map { it.id }
        assertEquals(AutoLibrary.RECENT_LIMIT, ids.size)
        assertEquals("track:${AutoLibrary.RECENT_LIMIT + 5}", ids.first())
        assertEquals("track:6", ids.last())
    }

    @Test
    fun albumsAndTheirTracksKeepStoredOrder() {
        val state =
            library(
                tracks = listOf(track("a"), track("b"), track("c", available = false)),
                albums =
                    listOf(
                        Album(
                            id = "album-1",
                            title = "Discovery",
                            artist = "Daft Punk",
                            year = "2001",
                            tracks = listOf("b", "a", "c"),
                            createdAt = 1,
                            updatedAt = 2,
                        )
                    ),
            )
        val albumNode = AutoLibrary.children(AutoLibrary.ALBUMS, state, labels).single()
        assertEquals("album:album-1", albumNode.id)
        assertEquals("Daft Punk · 2001", albumNode.artist)
        assertEquals(
            listOf("track:b", "track:a"),
            AutoLibrary.children("album:album-1", state, labels).map { it.id },
        )
    }

    @Test
    fun artistsAreGroupedAndSorted() {
        val state =
            library(
                tracks =
                    listOf(
                        track("1", artist = "Zeta"),
                        track("2", artist = "alpha"),
                        track("3", artist = "Alpha"),
                        track("4", artist = ""),
                    )
            )
        val ids = AutoLibrary.children(AutoLibrary.ARTISTS, state, labels).map { it.id }
        assertEquals(listOf("artist:alpha", "artist:Alpha", "artist:Zeta"), ids)
        assertEquals(
            listOf("track:2", "track:3"),
            AutoLibrary.children("artist:alpha", state, labels).map { it.id },
        )
    }

    @Test
    fun emptyAndAllUnavailablePlaylistsAreNotPlayable() {
        val state =
            library(
                tracks = listOf(track("dead", available = false)),
                playlists =
                    listOf(
                        Playlist(id = 7, name = "Empty", tracks = emptyList()),
                        Playlist(id = 8, name = "Dead", tracks = listOf("dead")),
                    ),
            )
        val empty = AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels)[0]
        val dead = AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels)[1]
        assertFalse(empty.playableCollection)
        assertFalse(dead.playableCollection)
        assertFalse(empty.isPlayableNode())
        assertFalse(dead.isPlayableNode())
        assertTrue(AutoLibrary.children("playlist:7", state, labels).isEmpty())
        assertTrue(AutoLibrary.children("playlist:8", state, labels).isEmpty())
        assertFalse(AutoLibrary.item("playlist:7", state, labels)!!.isPlayableNode())
        assertFalse(AutoLibrary.item("playlist:8", state, labels)!!.isPlayableNode())
    }

    @Test
    fun unavailablePlaylistMemberFallsBackToPlayableDuplicateAlias() {
        val dead =
            track("dead", title = "One More Time", artist = "Daft Punk", available = false)
        val alias =
            track("alias", title = "One More Time", artist = "Daft Punk", available = true)
        val state =
            library(
                tracks = listOf(dead, alias),
                playlists =
                    listOf(
                        Playlist(id = 7, name = "Road trip", tracks = listOf("dead"))
                    ),
            )
        val node = AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels).single()
        assertTrue(node.playableCollection)
        assertEquals(
            listOf("track:alias"),
            AutoLibrary.children("playlist:7", state, labels).map { it.id },
        )
        assertEquals(
            listOf("alias"),
            AutoRecommendations.playlistTracks("rec:playlist:7", state).map { it.id },
        )
    }

    @Test
    fun normalPlayablePlaylistStaysPlayable() {
        val state =
            library(
                tracks = listOf(track("1"), track("2")),
                playlists = listOf(Playlist(id = 7, name = "Road trip", tracks = listOf("2", "1"))),
            )
        val node = AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels).single()
        assertTrue(node.playableCollection)
        assertEquals(
            listOf("track:2", "track:1"),
            AutoLibrary.children("playlist:7", state, labels).map { it.id },
        )
    }

    @Test
    fun playlistChildrenFollowStoredOrderAndSkipUnknownTracks() {
        val state =
            library(
                tracks = listOf(track("1"), track("2")),
                playlists = listOf(Playlist(id = 7, name = "Road trip", tracks = listOf("2", "missing", "1"))),
            )
        assertEquals(
            listOf("track:2", "track:1"),
            AutoLibrary.children("playlist:7", state, labels).map { it.id },
        )
    }

    @Test
    fun searchMatchesTitleArtistAndAlbum() {
        val state =
            library(
                tracks =
                    listOf(
                        track("1", title = "One More Time", artist = "Daft Punk"),
                        track("2", title = "Aerodynamic", artist = "Daft Punk"),
                        track("3", title = "Other", artist = "Someone"),
                    ),
                albums =
                    listOf(
                        Album(
                            id = "a",
                            title = "Discovery",
                            artist = "Daft Punk",
                            tracks = listOf("1"),
                            createdAt = 1,
                            updatedAt = 1,
                        )
                    ),
            )
        assertEquals(listOf("track:3"), AutoLibrary.search("someone", state).map { it.id })
        assertEquals(listOf("track:1"), AutoLibrary.search("discovery", state).map { it.id })
        assertTrue(AutoLibrary.search("   ", state).isEmpty())
    }

    @Test
    fun searchResultsRespectTheLimit() {
        val state =
            library(
                tracks = (1..AutoLibrary.SEARCH_LIMIT + 10).map { track(it.toString(), title = "Same") }
            )
        assertEquals(AutoLibrary.SEARCH_LIMIT, AutoLibrary.search("same", state).size)
    }

    @Test
    fun artworkKeepsHttpUrlsAndDecodesDataUris() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val encoded = java.util.Base64.getEncoder().encodeToString(bytes)
        val state =
            library(
                tracks =
                    listOf(
                        track("1", art = "https://example.invalid/cover.jpg"),
                        track("2", art = "data:image/jpeg;base64,$encoded"),
                        track("3", art = "file:///tmp/cover.jpg"),
                    )
            )
        val items = AutoLibrary.children(AutoLibrary.ALL_TRACKS, state, labels)
        assertEquals("https://example.invalid/cover.jpg", items[0].artworkUrl)
        assertEquals("", items[1].artworkUrl)
        assertArrayEquals(bytes, items[1].artworkData)
        assertEquals("", items[2].artworkUrl)
        assertNull(items[2].artworkData)
    }

    @Test
    fun itemResolvesFoldersAndUnknownIds() {
        val state = library()
        assertEquals(AutoLibrary.HOME, AutoLibrary.item(AutoLibrary.HOME, state, labels)?.id)
        assertEquals(AutoLibrary.RECENT, AutoLibrary.item(AutoLibrary.RECENT, state, labels)?.id)
        assertNull(AutoLibrary.item("nope", state, labels))
        assertNull(AutoLibrary.item("track:missing", state, labels))
    }

    @Test
    fun malformedDataUriIsIgnored() {
        assertNull(AutoLibrary.decodeDataUri("data:image/jpeg,notbase64"))
        assertNull(AutoLibrary.decodeDataUri("data:image/png;base64,"))
        assertNull(AutoLibrary.decodeDataUri("https://example.invalid/x.jpg"))
    }

    @Test
    fun playlistNodesAndChildrenCarryDurableSourcePlaylistId() {
        val state =
            library(
                tracks = listOf(track("1"), track("2")),
                playlists =
                    listOf(
                        Playlist(id = 7, name = "Mix road", tracks = listOf("2", "1"), mixEnabled = true)
                    ),
            )
        val playlistNode = AutoLibrary.children(AutoLibrary.PLAYLISTS, state, labels).single()
        assertEquals(7L, playlistNode.sourcePlaylistId)
        val detailNode = AutoLibrary.item("playlist:7", state, labels)
        assertEquals(7L, detailNode?.sourcePlaylistId)
        val playlistTracks = AutoLibrary.children("playlist:7", state, labels)
        assertEquals(listOf("track:2", "track:1"), playlistTracks.map { it.id })
        assertTrue(playlistTracks.all { it.sourcePlaylistId == 7L })
        assertTrue(
            AutoLibrary.children(AutoLibrary.ALL_TRACKS, state, labels)
                .all { it.sourcePlaylistId == null }
        )

        val recommendationNode = AutoRecommendations.playlistNode("rec:playlist:7", state)
        assertEquals(7L, recommendationNode?.sourcePlaylistId)
        val recommendationItem =
            RecommendationItem(
                id = "rec:playlist:7",
                category = RecommendationCategory.MY_PLAYLISTS,
                kind = RecommendationKind.PLAYLIST,
                mediaId = "rec:playlist:7",
                title = "Mix road",
                subtitle = "2 tracks",
                artworkUri = null,
            )
        assertEquals(7L, AutoRecommendations.node(recommendationItem)?.sourcePlaylistId)
        assertEquals(
            "app.spotygram.SOURCE_PLAYLIST_ID",
            EXTRA_SOURCE_PLAYLIST_ID,
        )
        assertEquals(EXTRA_SOURCE_PLAYLIST_ID, AutoLibrary.EXTRA_SOURCE_PLAYLIST_ID)
    }
}
