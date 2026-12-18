package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ServerLibraryTest {
    private lateinit var root: File
    private lateinit var outside: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("mlib-server-library").toFile()
        outside = Files.createTempDirectory("mlib-server-library-outside").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        outside.deleteRecursively()
    }

    private fun expectError(block: () -> Unit): ApiError {
        try {
            block()
        } catch (error: ApiError) {
            return error
        }
        fail("Expected ApiError")
        error("unreachable")
    }

    private fun track(
        id: String,
        title: String = id,
        artist: String = "Artist",
        albumInfo: String? = null,
        chatId: Long = 1L,
        messageId: Long = 1L,
        fileId: Int = 1,
        source: String = "Source",
        date: Long = 0L,
        art: String = "",
        path: String = "",
        liked: Boolean = false,
        available: Boolean = true,
        temporary: Boolean = false,
        profileUserId: Long = 0L,
        inLibrary: Boolean = true,
        year: Int = 0,
        genre: String = "",
        duration: Int = 100,
        size: Long = 1_000L,
    ): Track =
        Track(
            id = id,
            chatId = chatId,
            messageId = messageId,
            fileId = fileId,
            title = title,
            artist = artist,
            duration = duration,
            size = size,
            source = source,
            date = date,
            art = art,
            path = path,
            liked = liked,
            available = available,
            temporary = temporary,
            profileUserId = profileUserId,
            inLibrary = inLibrary,
            year = year,
            genre = genre,
        )

    @Test
    fun tracksPaginationSortingFiltersAndDtoSafety() {
        val tracks = mutableListOf<Track>()
        for (i in 0 until 1005) {
            tracks +=
                track(
                    id = "1:${i + 1}",
                    title = "Track %04d".format(i),
                    artist =
                        when (i % 3) {
                            0 -> "Artist A"
                            1 -> "Artist B"
                            else -> "Artist C"
                        },
                    chatId = if (i % 2 == 0) 10L else 20L,
                    messageId = (i + 1).toLong(),
                    fileId = i + 1,
                    source = if (i % 2 == 0) "Archive" else "Other",
                    date = (i % 13).toLong() * 100L,
                    duration = i,
                    year = when {
                        i == 3 -> 2020
                        i == 4 -> 2010
                        else -> 0
                    },
                )
        }
        tracks += track(id = "hidden", title = "Hidden", inLibrary = false)
        val album =
            Album(
                id = "alb1",
                title = "Album One",
                artist = "Artist A",
                year = "2020",
                createdAt = 1000L,
                updatedAt = 2000L,
                tracks = listOf("1:1", "1:2", "hidden"),
            )
        val albumTwo =
            Album(
                id = "alb2",
                title = "Album Two",
                artist = "Artist B",
                year = "2021",
                createdAt = 3000L,
                updatedAt = 4000L,
                tracks = listOf("1:3"),
            )
        val state =
            LibraryState(
                tracks = tracks,
                albums = listOf(album, albumTwo),
                sources = listOf(Source(10, "Archive", complete = true, documentsComplete = true)),
                profiles = listOf(UserProfile(5, "Me", selected = true, count = 7)),
            )

        // Signed/unsigned default sort date desc with stable pagination and limit cap.
        val firstPage = ServerLibrary.tracks(state, root, emptyMap())
        assertEquals(1005, firstPage.getInt("total"))
        assertEquals(50, firstPage.getInt("limit"))
        assertEquals(0, firstPage.getInt("offset"))
        assertEquals("50", firstPage.getString("nextCursor"))
        assertEquals(50, firstPage.getJSONArray("items").length())
        val repeatPage = ServerLibrary.tracks(state, root, emptyMap())
        assertEquals(firstPage.toString(), repeatPage.toString())
        // fileId/path are not used to hide remote tracks.
        assertTrue(firstPage.getJSONArray("items").length() == 50)

        val page = ServerLibrary.tracks(
            state,
            root,
            mapOf("sort" to "title", "order" to "asc", "limit" to "200", "offset" to "800"),
        )
        assertEquals(1005, page.getInt("total"))
        assertEquals(200, page.getJSONArray("items").length())
        assertEquals("1000", page.getString("nextCursor"))
        val pageItems = page.getJSONArray("items")
        for (index in 0 until pageItems.length()) {
            assertEquals(
                "Track %04d".format(800 + index),
                pageItems.getJSONObject(index).getString("title"),
            )
        }
        val tail = ServerLibrary.tracks(
            state,
            root,
            mapOf("sort" to "title", "order" to "asc", "limit" to "200", "offset" to "1000"),
        )
        assertEquals(5, tail.getJSONArray("items").length())
        assertTrue(tail.isNull("nextCursor"))

        // Invalid paging/sort/order are validation errors.
        assertEquals("limit", expectError { ServerLibrary.tracks(state, root, mapOf("limit" to "201")) }.field)
        assertEquals("limit", expectError { ServerLibrary.tracks(state, root, mapOf("limit" to "0")) }.field)
        assertEquals("limit", expectError { ServerLibrary.tracks(state, root, mapOf("limit" to "x")) }.field)
        assertEquals("offset", expectError { ServerLibrary.tracks(state, root, mapOf("offset" to "-1")) }.field)
        assertEquals("sort", expectError { ServerLibrary.tracks(state, root, mapOf("sort" to "bogus")) }.field)
        assertEquals("order", expectError { ServerLibrary.tracks(state, root, mapOf("order" to "up")) }.field)

        // Filters: q matches title/artist/album title, album filter uses album id, artist
        // accepts normalized name and artist id, source uses base64url source key.
        val albumQuery = ServerLibrary.tracks(state, root, mapOf("q" to "album two"))
        assertEquals(1, albumQuery.getInt("total"))
        assertEquals("1:3", albumQuery.getJSONArray("items").getJSONObject(0).getString("id"))
        assertEquals("Album Two", albumQuery.getJSONArray("items").getJSONObject(0).getString("album"))
        val byAlbum = ServerLibrary.tracks(state, root, mapOf("album" to "alb1"))
        assertEquals(2, byAlbum.getInt("total"))
        val artistName = ServerLibrary.tracks(state, root, mapOf("artist" to "artist a", "limit" to "200"))
        val artistId =
            ServerLibrary.tracks(
                state,
                root,
                mapOf("artist" to ServerLibrary.encodeId(ArtistCatalog.normalize("Artist A")), "limit" to "200"),
            )
        assertEquals(artistName.getJSONArray("items").toString(), artistId.getJSONArray("items").toString())
        assertEquals(335, artistName.getInt("total"))
        val bySource =
            ServerLibrary.tracks(
                state,
                root,
                mapOf("source" to ServerLibrary.encodeId("chat:10"), "limit" to "200"),
            )
        assertEquals(503, bySource.getInt("total"))
        assertEquals("source", expectError {
            ServerLibrary.tracks(state, root, mapOf("source" to ServerLibrary.encodeId("bad")))
        }.field)
        assertEquals("source", expectError {
            ServerLibrary.tracks(state, root, mapOf("source" to "!!!not-base64"))
        }.field)

        val likedState =
            state.copy(
                tracks =
                    state.tracks.map {
                        when (it.id) {
                            "1:1" -> it.copy(liked = true)
                            "1:2" -> it.copy(path = "/tmp/a.mp3", temporary = false)
                            "1:3" -> it.copy(path = "/tmp/b.mp3", temporary = true)
                            else -> it
                        }
                    },
            )
        val favorite = ServerLibrary.tracks(likedState, root, mapOf("favorite" to "true"))
        assertEquals(1, favorite.getInt("total"))
        assertEquals("1:1", favorite.getJSONArray("items").getJSONObject(0).getString("id"))
        val notFavorite = ServerLibrary.tracks(likedState, root, mapOf("favorite" to "false"))
        assertEquals(1004, notFavorite.getInt("total"))
        val offline = ServerLibrary.tracks(likedState, root, mapOf("offline" to "true"))
        assertEquals(1, offline.getInt("total"))
        assertEquals("1:2", offline.getJSONArray("items").getJSONObject(0).getString("id"))
        assertEquals(true, offline.getJSONArray("items").getJSONObject(0).getBoolean("offline"))
        val notOffline = ServerLibrary.tracks(likedState, root, mapOf("offline" to "false"))
        assertEquals(1004, notOffline.getInt("total"))
        assertFalse(
            (0 until notOffline.getJSONArray("items").length()).any {
                notOffline.getJSONArray("items").getJSONObject(it).getString("id") == "1:2"
            }
        )
        assertEquals("favorite", expectError {
            ServerLibrary.tracks(state, root, mapOf("favorite" to "maybe"))
        }.field)
        assertEquals("offline", expectError {
            ServerLibrary.tracks(state, root, mapOf("offline" to "1"))
        }.field)

        // Year sorting keeps unknown years last in both directions.
        val byYear = ServerLibrary.tracks(
            state,
            root,
            mapOf("q" to "Track 00", "sort" to "year", "order" to "asc", "limit" to "200"),
        )
        val titles = byYear.getJSONArray("items").let { array ->
            (0 until array.length()).map { array.getJSONObject(it).getString("title") }
        }
        assertEquals("Track 0004", titles.first()) // 2010
        assertEquals("Track 0003", titles[1]) // 2020
        assertEquals("Track 0099", titles.last()) // unknown years last

        // DTO carries only the pinned public fields and no local path/file identifiers.
        val localArt = File(root, "art/local.png").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        val outsideArt = File(outside, "outside.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val dtoTrack =
            track(
                id = "1:99999",
                art = localArt.absolutePath,
                path = "/secret/local/path.mp3",
                fileId = 4242,
                chatId = 987654321L,
                messageId = 123456789L,
                profileUserId = 0L,
                year = 1999,
                genre = "Rock",
            ).copy(fileKey = "file-key-secret", remoteId = "remote-secret")
        val dtoState = state.copy(tracks = state.tracks + dtoTrack)
        val dto = ServerLibrary.trackDetail(dtoState, root, dtoTrack.id).getJSONObject("track")
        assertEquals(
            setOf(
                "id",
                "title",
                "artist",
                "album",
                "duration",
                "size",
                "source",
                "sourceId",
                "liked",
                "local",
                "offline",
                "available",
                "year",
                "genre",
                "artworkUrl",
            ),
            dto.keySet(),
        )
        assertEquals(ServerLibrary.encodeId(dtoTrack.sourceKey), dto.getString("sourceId"))
        assertEquals("1999", dto.getString("year"))
        assertEquals("/api/library/artwork/track/${dtoTrack.id}", dto.getString("artworkUrl"))
        val dtoText = dto.toString()
        assertFalse(dtoText.contains(localArt.absolutePath))
        assertFalse(dtoText.contains("/secret/local/path.mp3"))
        assertFalse(dtoText.contains("file-key-secret"))
        assertFalse(dtoText.contains("remote-secret"))
        assertFalse(dtoText.contains("4242"))
        assertEquals(404, expectError { ServerLibrary.trackDetail(state, root, "hidden") }.status)
        assertEquals(404, expectError { ServerLibrary.trackDetail(state, root, "missing") }.status)

        // Artwork URL policy per track art source.
        val remote = ServerLibrary.trackDto(track("r", art = "https://example.com/a.jpg"), state, root)
        assertEquals("https://example.com/a.jpg", remote.getString("artworkUrl"))
        val httpRemote = ServerLibrary.trackDto(track("h", art = "http://example.com/a.jpg"), state, root)
        assertEquals("http://example.com/a.jpg", httpRemote.getString("artworkUrl"))
        val data =
            ServerLibrary.trackDto(
                track("d", art = "data:image/png;base64,AAAA"),
                state,
                root,
            )
        assertEquals("/api/library/artwork/track/d", data.getString("artworkUrl"))
        val escaped =
            ServerLibrary.trackDto(track("o", art = outsideArt.absolutePath), state, root)
        assertTrue(escaped.isNull("artworkUrl"))
        val missingLocal =
            ServerLibrary.trackDto(track("m", art = File(root, "missing.png").absolutePath), state, root)
        assertTrue(missingLocal.isNull("artworkUrl"))
        val traversal =
            ServerLibrary.trackDto(
                track("t", art = "${root.absolutePath}/../${outside.name}/cover.png"),
                state,
                root,
            )
        assertTrue(traversal.isNull("artworkUrl"))
        val symlink =
            runCatching {
                val link = File(root, "art/link.png")
                Files.createSymbolicLink(link.toPath(), outsideArt.toPath())
                ServerLibrary.trackDto(track("s", art = link.absolutePath), state, root)
            }.getOrNull()
        if (symlink != null) assertTrue(symlink.isNull("artworkUrl"))
        // A file whose art path is the profile root itself is rejected.
        val rootPath = ServerLibrary.trackDto(track("root", art = root.absolutePath), state, root)
        assertTrue(rootPath.isNull("artworkUrl"))
    }

    @Test
    fun playlistAlbumArtistSourceAndSearchQueries() {
        val trackA = track(id = "1:1", title = "Alpha", artist = "The Beta", chatId = 10, art = "https://example.com/a.jpg")
        val trackB = track(id = "1:2", title = "Bravo", artist = "The Beta", chatId = 10, profileUserId = 0)
        val trackC = track(id = "profile:7", title = "Charlie", artist = "Gamma", profileUserId = 7, source = "My Profile")
        val trackHidden = track(id = "1:3", title = "Hidden", artist = "The Beta", inLibrary = false)
        val albumA =
            Album(
                id = "album-a",
                title = "Zulu Album",
                artist = "The Beta",
                year = "2020",
                coverUrl = "",
                genre = "Rock",
                isAutoDetected = false,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_100_000L,
                tracks = listOf("1:1", "1:2", "missing"),
            )
        val albumInvisible =
            Album(
                id = "album-invisible",
                title = "Invisible",
                artist = "Nobody",
                createdAt = 0L,
                updatedAt = 0L,
                tracks = listOf("missing"),
            )
        val playlistOne =
            Playlist(
                id = 4,
                name = "Bravo List",
                tracks = listOf("1:2", "missing", "1:1"),
                description = "Road trip",
                coverUrl = "",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_200_000L,
                mixEnabled = true,
            )
        val playlistTwo =
            Playlist(
                id = 9,
                name = "Alpha List",
                tracks = listOf("1:1"),
                description = "Quiet",
                coverUrl = "https://example.com/cover.jpg",
                createdAt = 1_700_000_050_000L,
                updatedAt = 1_700_000_150_000L,
            )
        val playlistData =
            playlistTwo.copy(
                id = 10,
                name = "Data List",
                description = "Bytes",
                coverUrl = "data:image/png;base64,AAAA",
            )
        val state =
            LibraryState(
                tracks = listOf(trackA, trackB, trackC, trackHidden),
                albums = listOf(albumA, albumInvisible),
                playlists = listOf(playlistOne, playlistTwo, playlistData),
                sources =
                    listOf(
                        Source(10, "Archive", complete = true, documentsComplete = false),
                        Source(11, "Chat", complete = false, documentsComplete = false),
                    ),
                profiles =
                    listOf(
                        UserProfile(7, "My Profile", selected = true, count = 0),
                        UserProfile(8, "Unselected", selected = false, count = 9),
                    ),
            )

        // Playlists: default title asc, q name/description, default paging envelope.
        val playlists = ServerLibrary.playlists(state, root, emptyMap())
        assertEquals(3, playlists.getInt("total"))
        assertEquals("Alpha List", playlists.getJSONArray("items").getJSONObject(0).getString("name"))
        assertEquals("Bravo List", playlists.getJSONArray("items").getJSONObject(1).getString("name"))
        assertEquals(1, ServerLibrary.playlists(state, root, mapOf("q" to "road")).getInt("total"))
        val playlistQ = ServerLibrary.playlists(state, root, mapOf("q" to "quiet"))
        assertEquals(1, playlistQ.getInt("total"))
        val sortedByTracks =
            ServerLibrary.playlists(state, root, mapOf("sort" to "tracks", "order" to "desc"))
        assertEquals("Bravo List", sortedByTracks.getJSONArray("items").getJSONObject(0).getString("name"))
        assertEquals("sort", expectError {
            ServerLibrary.playlists(state, root, mapOf("sort" to "bogus"))
        }.field)

        val playlistDto = ServerLibrary.playlists(state, root, mapOf("q" to "Bravo")).getJSONArray("items").getJSONObject(0)
        assertEquals(
            setOf(
                "id",
                "name",
                "description",
                "artworkUrl",
                "mixEnabled",
                "trackCount",
                "createdAt",
                "updatedAt",
            ),
            playlistDto.keySet(),
        )
        assertEquals("4", playlistDto.getString("id"))
        assertEquals(2, playlistDto.getInt("trackCount"))
        assertEquals("2023-11-14T22:13:20Z", playlistDto.getString("createdAt"))
        assertEquals("2023-11-14T22:16:40Z", playlistDto.getString("updatedAt"))
        // Blank cover falls back to the first member track artwork (remote URL).
        assertEquals("https://example.com/a.jpg", playlistDto.getString("artworkUrl"))
        val remoteCoverDto =
            ServerLibrary.playlistDto(playlistTwo, state, root)
        assertEquals("https://example.com/cover.jpg", remoteCoverDto.getString("artworkUrl"))
        val dataCoverDto = ServerLibrary.playlistDto(playlistData, state, root)
        assertEquals("/api/library/artwork/playlist/10", dataCoverDto.getString("artworkUrl"))

        val localCover = File(root, "art/playlist.png").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        val localCoverDto =
            ServerLibrary.playlistDto(playlistTwo.copy(coverUrl = localCover.absolutePath), state, root)
        assertEquals("/api/library/artwork/playlist/9", localCoverDto.getString("artworkUrl"))
        assertFalse(localCoverDto.toString().contains(localCover.absolutePath))
        val badCoverDto =
            ServerLibrary.playlistDto(
                playlistTwo.copy(coverUrl = File(outside, "x.png").absolutePath),
                state,
                root,
            )
        assertTrue(badCoverDto.isNull("artworkUrl"))

        // Playlist detail preserves membership order, skips missing IDs and paginates.
        val detail = ServerLibrary.playlistDetail(state, root, 4, mapOf("limit" to "1", "offset" to "0"))
        assertEquals(2, detail.getJSONObject("tracks").getInt("total"))
        assertEquals("1", detail.getJSONObject("tracks").getString("nextCursor"))
        assertEquals("1:2", detail.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"))
        val detailTail = ServerLibrary.playlistDetail(state, root, 4, mapOf("limit" to "1", "offset" to "1"))
        assertEquals("1:1", detailTail.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"))
        assertTrue(detailTail.getJSONObject("tracks").isNull("nextCursor"))
        assertEquals(404, expectError { ServerLibrary.playlistDetail(state, root, 77, emptyMap()) }.status)

        // Albums: visible only, default artist asc, q and detail membership.
        val albums = ServerLibrary.albums(state, root, emptyMap())
        assertEquals(1, albums.getInt("total"))
        assertEquals("album-a", albums.getJSONArray("items").getJSONObject(0).getString("id"))
        assertEquals(1, ServerLibrary.albums(state, root, mapOf("q" to "zulu")).getInt("total"))
        assertEquals(0, ServerLibrary.albums(state, root, mapOf("q" to "nobody")).getInt("total"))
        assertEquals(
            "sort",
            expectError { ServerLibrary.albums(state, root, mapOf("sort" to "bogus")) }.field,
        )
        val albumDto = albums.getJSONArray("items").getJSONObject(0)
        assertEquals(
            setOf(
                "id",
                "title",
                "artist",
                "year",
                "genre",
                "artworkUrl",
                "autoDetected",
                "trackCount",
                "createdAt",
                "updatedAt",
            ),
            albumDto.keySet(),
        )
        assertEquals(2, albumDto.getInt("trackCount"))
        assertEquals("https://example.com/a.jpg", albumDto.getString("artworkUrl"))
        val albumDetail = ServerLibrary.albumDetail(state, root, "album-a", mapOf("limit" to "1"))
        assertEquals(2, albumDetail.getJSONObject("tracks").getInt("total"))
        assertEquals("1:1", albumDetail.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"))
        assertEquals(404, expectError { ServerLibrary.albumDetail(state, root, "album-invisible", emptyMap()) }.status)
        assertEquals(404, expectError { ServerLibrary.albumDetail(state, root, "nope", emptyMap()) }.status)

        // Artists: opaque normalized ids, counts, artwork fallback, ordering and detail.
        val artists = ServerLibrary.artists(state, root, emptyMap())
        assertEquals(2, artists.getInt("total"))
        val artistItems = artists.getJSONArray("items")
        assertEquals("Gamma", artistItems.getJSONObject(0).getString("name"))
        assertEquals("The Beta", artistItems.getJSONObject(1).getString("name"))
        val gammaDto = artistItems.getJSONObject(0)
        assertEquals(ServerLibrary.encodeId("gamma"), gammaDto.getString("id"))
        assertTrue(gammaDto.isNull("artworkUrl"))
        val betaDto = artistItems.getJSONObject(1)
        assertEquals(ServerLibrary.encodeId(ArtistCatalog.normalize("The Beta")), betaDto.getString("id"))
        assertEquals(2, betaDto.getInt("trackCount"))
        assertEquals(1, betaDto.getInt("albumCount"))
        assertEquals("https://example.com/a.jpg", betaDto.getString("artworkUrl"))
        assertEquals(1, ServerLibrary.artists(state, root, mapOf("q" to "beta")).getInt("total"))
        val artistDetail =
            ServerLibrary.artistDetail(
                state,
                root,
                ServerLibrary.encodeId(ArtistCatalog.normalize("The Beta")),
                mapOf("limit" to "1", "offset" to "0"),
            )
        assertEquals("The Beta", artistDetail.getJSONObject("artist").getString("name"))
        assertEquals(1, artistDetail.getJSONArray("albums").length())
        assertEquals(2, artistDetail.getJSONObject("tracks").getInt("total"))
        assertEquals("1", artistDetail.getJSONObject("tracks").getString("nextCursor"))
        assertEquals("1:1", artistDetail.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"))
        assertEquals(404, expectError {
            ServerLibrary.artistDetail(state, root, "The Beta", emptyMap())
        }.status)

        // Sources include selected profiles + state sources, with snapshot/profile counts.
        val sources = ServerLibrary.sources(state)
        assertEquals(3, sources.getInt("total"))
        val sourceItems = sources.getJSONArray("items")
        assertEquals("Archive", sourceItems.getJSONObject(0).getString("title"))
        assertEquals("chat", sourceItems.getJSONObject(0).getString("kind"))
        assertFalse(sourceItems.getJSONObject(0).getBoolean("profile"))
        assertEquals(2, sourceItems.getJSONObject(0).getInt("trackCount"))
        assertTrue(sourceItems.getJSONObject(0).getBoolean("indexed"))
        assertFalse(sourceItems.getJSONObject(0).getBoolean("fullyIndexed"))
        assertEquals("Chat", sourceItems.getJSONObject(1).getString("title"))
        assertFalse(sourceItems.getJSONObject(1).getBoolean("indexed"))
        assertEquals("My Profile", sourceItems.getJSONObject(2).getString("title"))
        assertEquals("profile", sourceItems.getJSONObject(2).getString("kind"))
        assertTrue(sourceItems.getJSONObject(2).getBoolean("profile"))
        assertTrue(sourceItems.getJSONObject(2).getBoolean("fullyIndexed"))
        // Profile.count=0 falls back to snapshot counts (one profile track).
        assertEquals(1, sourceItems.getJSONObject(2).getInt("trackCount"))
        assertEquals(ServerLibrary.encodeId("profile:7"), sourceItems.getJSONObject(2).getString("id"))
        assertFalse(sources.toString().contains("Unselected"))

        // Search matches title/artist/album, album title/artist, artist name, playlist text.
        val search = ServerLibrary.search(state, root, mapOf("q" to "alpha"))
        assertEquals("alpha", search.getString("query"))
        assertEquals(1, search.getJSONObject("tracks").getInt("total"))
        assertEquals("Alpha", search.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("title"))
        assertEquals(1, search.getJSONObject("playlists").getInt("total"))
        val albumTitleSearch = ServerLibrary.search(state, root, mapOf("q" to "zulu"))
        assertEquals(1, albumTitleSearch.getJSONObject("albums").getInt("total"))
        assertEquals(2, albumTitleSearch.getJSONObject("tracks").getInt("total"))
        val albumArtistSearch = ServerLibrary.search(state, root, mapOf("q" to "beta"))
        assertEquals(1, albumArtistSearch.getJSONObject("albums").getInt("total"))
        assertEquals(1, albumArtistSearch.getJSONObject("artists").getInt("total"))
        val playlistSearch = ServerLibrary.search(state, root, mapOf("q" to "road"))
        assertEquals(1, playlistSearch.getJSONObject("playlists").getInt("total"))
        assertEquals(0, playlistSearch.getJSONObject("tracks").getInt("total"))
        val blank = ServerLibrary.search(state, root, mapOf("q" to "   "))
        assertEquals(0, blank.getJSONObject("tracks").getInt("total"))
        assertEquals(0, blank.getJSONObject("albums").getInt("total"))
        assertEquals(0, blank.getJSONObject("artists").getInt("total"))
        assertEquals(0, blank.getJSONObject("playlists").getInt("total"))
        assertEquals("limit", expectError { ServerLibrary.search(state, root, mapOf("q" to "a", "limit" to "51")) }.field)
        assertEquals("limit", expectError { ServerLibrary.search(state, root, mapOf("q" to "a", "limit" to "0")) }.field)

        // Search caps items at 20 (and respects smaller limits) while total counts all matches.
        val many = (0 until 25).map { track(id = "2:${it + 1}", title = "Match ${it.toString().padStart(2, '0')}") }
        val searchState = LibraryState(tracks = many)
        val defaultSearch = ServerLibrary.search(searchState, root, mapOf("q" to "match"))
        assertEquals(25, defaultSearch.getJSONObject("tracks").getInt("total"))
        assertEquals(20, defaultSearch.getJSONObject("tracks").getJSONArray("items").length())
        val limited = ServerLibrary.search(searchState, root, mapOf("q" to "match", "limit" to "5"))
        assertEquals(5, limited.getJSONObject("tracks").getJSONArray("items").length())
        assertEquals(25, limited.getJSONObject("tracks").getInt("total"))
        val capped = ServerLibrary.search(searchState, root, mapOf("q" to "match", "limit" to "50"))
        assertEquals(20, capped.getJSONObject("tracks").getJSONArray("items").length())
        fromJsonOrder(capped.getJSONObject("tracks")).let { titles ->
            assertEquals("Match 00", titles.first())
            assertEquals("Match 19", titles.last())
        }

        // Overview counts use the inLibrary track set and cap recent/collections.
        val overviewTracks =
            (0 until 26).mapIndexed { index, _ ->
                track(
                    id = "3:${index + 1}",
                    title = "Recent ${(25 - index).toString().padStart(2, '0')}",
                    date = (index + 1).toLong() * 1000L,
                    liked = index % 2 == 0,
                )
            } + track(id = "3:hidden", inLibrary = false, liked = true)
        val overviewPlaylists = (0 until 14).map {
            Playlist(id = (100 + it).toLong(), name = "P${it.toString().padStart(2, '0')}", tracks = emptyList())
        }
        val overviewAlbums = (0 until 14).map {
            Album(
                id = "a$it",
                title = "Album ${it.toString().padStart(2, '0')}",
                artist = "Artist ${it.toString().padStart(2, '0')}",
                createdAt = it.toLong(),
                updatedAt = it.toLong(),
                tracks = listOf("3:1"),
            )
        }
        val overviewState =
            LibraryState(
                tracks = overviewTracks,
                playlists = overviewPlaylists,
                albums = overviewAlbums,
                sources = listOf(Source(10, "Source", profile = false)),
            )
        val overview = ServerLibrary.overview(overviewState, 3, "Profile Three", root)
        assertEquals("3", overview.getJSONObject("profile").getString("id"))
        assertEquals("Profile Three", overview.getJSONObject("profile").getString("name"))
        val counts = overview.getJSONObject("counts")
        assertEquals(26, counts.getInt("tracks"))
        assertEquals(13, counts.getInt("favorites"))
        assertEquals(14, counts.getInt("playlists"))
        assertEquals(14, counts.getInt("albums"))
        assertEquals(1, counts.getInt("artists"))
        assertEquals(1, counts.getInt("sources"))
        assertEquals(24, overview.getJSONArray("recent").length())
        assertEquals("Recent 00", overview.getJSONArray("recent").getJSONObject(0).getString("title"))
        assertEquals(12, overview.getJSONArray("playlists").length())
        assertEquals("P00", overview.getJSONArray("playlists").getJSONObject(0).getString("name"))
        assertEquals(12, overview.getJSONArray("albums").length())
        assertEquals("Album 00", overview.getJSONArray("albums").getJSONObject(0).getString("title"))
        assertEquals(1, overview.getJSONArray("sources").length())
    }

    private fun fromJsonOrder(section: JSONObject): List<String> {
        val array = section.getJSONArray("items")
        return (0 until array.length()).map { array.getJSONObject(it).getString("title") }
    }

    @Test
    fun validationHelpersCoverPinnedPolicies() {
        assertEquals("Name", ServerLibrary.parseName(" Name "))
        assertEquals("name", expectError { ServerLibrary.parseName("   ") }.field)
        assertEquals("name", expectError { ServerLibrary.parseName("x".repeat(81)) }.field)
        assertEquals("description", expectError { ServerLibrary.parseDescription("x".repeat(513)) }.field)
        assertEquals("", ServerLibrary.parseDescription(null))
        assertEquals("https://example.com/a.jpg", ServerLibrary.parseCoverUrl(" https://example.com/a.jpg "))
        assertEquals("data:image/png;base64,AAAA", ServerLibrary.parseCoverUrl("data:image/png;base64,AAAA"))
        assertEquals("", ServerLibrary.parseCoverUrl(null))
        assertEquals("coverUrl", expectError { ServerLibrary.parseCoverUrl("http://example.com/a.jpg") }.field)
        assertEquals("coverUrl", expectError { ServerLibrary.parseCoverUrl("/tmp/local.jpg") }.field)
        assertEquals("coverUrl", expectError { ServerLibrary.parseCoverUrl("file:///tmp/a.jpg") }.field)
        val tooLong = "data:image/png;base64," + "A".repeat(ServerLibrary.MAX_COVER_URL)
        assertEquals("coverUrl", expectError { ServerLibrary.parseCoverUrl(tooLong) }.field)
        assertEquals("liked", expectError { ServerLibrary.parseBoolean("yes", "liked") }.field)
        assertEquals(listOf("a", "b"), ServerLibrary.parseTrackIds(org.json.JSONArray().put("a").put("b")))
        assertEquals("trackIds", expectError { ServerLibrary.parseTrackIds(org.json.JSONArray().put(1)) }.field)
        assertEquals("trackIds", expectError { ServerLibrary.parseTrackIds("nope") }.field)
        assertEquals("title", expectError { ServerLibrary.parseNonBlankString("  ", "title") }.field)
    }

    @Test
    fun artworkResolutionCoversDataLocalConfinementAndRemoteRejection() {
        val png = ByteArray(20).also {
            val header = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            header.copyInto(it)
        }
        val dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)
        val inside = File(root, "art/cover.png").apply {
            parentFile.mkdirs()
            writeBytes(png)
        }
        val outsideFile = File(outside, "cover.png").apply { writeBytes(png) }
        val trackData = track(id = "1:1", title = "Data", art = dataUri)
        val trackLocal = track(id = "1:2", title = "Local", art = inside.absolutePath)
        val trackOutside = track(id = "1:3", title = "Outside", art = outsideFile.absolutePath)
        val trackRemote = track(id = "1:4", title = "Remote", art = "https://example.com/art.png")
        val playlist =
            Playlist(
                id = 7,
                name = "List",
                tracks = listOf("1:2"),
                coverUrl = "",
            )
        val album =
            Album(
                id = "album",
                title = "Album",
                artist = "Artist",
                createdAt = 0,
                updatedAt = 0,
                tracks = listOf("1:1"),
            )
        val state =
            LibraryState(
                tracks = listOf(trackData, trackLocal, trackOutside, trackRemote),
                playlists = listOf(playlist),
                albums = listOf(album),
            )
        val data = ServerLibrary.resolveArtwork(state, root, "track", "1:1")
        assertEquals("image/png", data.contentType)
        assertTrue(data.bytes.contentEquals(png))
        val local = ServerLibrary.resolveArtwork(state, root, "track", "1:2")
        assertEquals("image/png", local.contentType)
        assertTrue(local.bytes.contentEquals(png))
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(state, root, "track", "1:3") }.status)
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(state, root, "track", "1:4") }.status)
        // Playlist without cover falls back to first member track's local art.
        val playlistArt = ServerLibrary.resolveArtwork(state, root, "playlist", "7")
        assertEquals("image/png", playlistArt.contentType)
        assertTrue(playlistArt.bytes.contentEquals(png))
        // Album owns data cover.
        val albumArt = ServerLibrary.resolveArtwork(state, root, "album", "album")
        assertEquals("image/png", albumArt.contentType)
        // Missing/unknown IDs are uniform 404s.
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(state, root, "track", "missing") }.status)
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(state, root, "playlist", "99") }.status)
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(state, root, "album", "none") }.status)
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(state, root, "other", "x") }.status)
        // Oversized local file is rejected.
        val huge = File(root, "art/huge.png").apply {
            parentFile.mkdirs()
            writeBytes(png + ByteArray(ServerLibrary.ARTWORK_MAX_BYTES))
        }
        val hugeState = LibraryState(tracks = listOf(track("huge", art = huge.absolutePath)))
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(hugeState, root, "track", "huge") }.status)
        // Symlink escaping the profile root is rejected.
        runCatching {
            val link = File(root, "art/escape.png")
            Files.createSymbolicLink(link.toPath(), outsideFile.toPath())
            val linkState = LibraryState(tracks = listOf(track("link", art = link.absolutePath)))
            assertEquals(404, expectError { ServerLibrary.resolveArtwork(linkState, root, "track", "link") }.status)
        }
        // Data URI bounded decode rejects malformed/oversized payloads.
        val malformed = LibraryState(tracks = listOf(track("bad", art = "data:image/png;base64,not-base64!!")))
        assertEquals(404, expectError { ServerLibrary.resolveArtwork(malformed, root, "track", "bad") }.status)
        assertNull(ServerLibrary.localArtFile("", root))
        assertNotNull(ServerLibrary.localArtFile(inside.absolutePath, root))
    }

    @Test
    fun removalValidationDedupesAndSerializesSummaryContract() {
        val parsed =
            ServerLibrary.parseRemovalTrackIds(
                JSONArray().put("1:2").put("1:1").put("1:2").put("local:x")
            )
        assertEquals(listOf("1:2", "1:1", "local:x"), parsed)
        for (bad in listOf<Any?>(
            null,
            "1:1",
            JSONArray(),
            JSONArray().put(1),
            JSONArray().put("   "),
            JSONArray().apply { for (i in 0..ServerLibrary.MAX_REMOVAL_TRACK_IDS) put("x$i") },
        )) {
            val error = expectError { ServerLibrary.parseRemovalTrackIds(bad) }
            assertEquals(400, error.status)
            assertEquals("validation_error", error.code)
            assertEquals("trackIds", error.field)
        }

        val summary =
            LibraryRemovalSummary(
                libraryRemoved = 2,
                importedDeleted = 1,
                copiesRemoved = 1,
                streamOnlyRemoved = 0,
                telegramMessagesDeleted = 3,
                profileAudioRemoved = 1,
                removedTrackIds = listOf("1:1", "local:x"),
                failed =
                    listOf(
                        LibraryRemovalFailure(
                            trackIds = listOf("1:2"),
                            titles = listOf("Two"),
                            reason = LocalRemovalReason.TELEGRAM_PERMISSION,
                            message = "denied",
                        )
                    ),
                skipped =
                    listOf(
                        LibraryRemovalSkip(
                            trackIds = listOf("empty"),
                            titles = listOf("Empty"),
                            reason = LocalRemovalReason.STREAM_ONLY,
                            message = "stream only",
                        )
                    ),
            )
        val dto = ServerLibrary.removalSummaryDto(summary)
        assertEquals(
            setOf(
                "libraryRemoved",
                "importedDeleted",
                "copiesRemoved",
                "streamOnlyRemoved",
                "telegramMessagesDeleted",
                "profileAudioRemoved",
                "removedTrackIds",
                "failed",
                "skipped",
            ),
            dto.keySet(),
        )
        assertEquals(2, dto.getInt("libraryRemoved"))
        assertEquals(1, dto.getInt("importedDeleted"))
        assertEquals(1, dto.getInt("copiesRemoved"))
        assertEquals(0, dto.getInt("streamOnlyRemoved"))
        assertEquals(3, dto.getInt("telegramMessagesDeleted"))
        assertEquals(1, dto.getInt("profileAudioRemoved"))
        assertEquals("1:1", dto.getJSONArray("removedTrackIds").getString(0))
        val failure = dto.getJSONArray("failed").getJSONObject(0)
        assertEquals("1:2", failure.getJSONArray("trackIds").getString(0))
        assertEquals("Two", failure.getJSONArray("titles").getString(0))
        assertEquals("telegram_permission", failure.getString("reason"))
        assertEquals("denied", failure.getString("message"))
        val skipped = dto.getJSONArray("skipped").getJSONObject(0)
        assertEquals("empty", skipped.getJSONArray("trackIds").getString(0))
        assertEquals("stream_only", skipped.getString("reason"))
    }
}
