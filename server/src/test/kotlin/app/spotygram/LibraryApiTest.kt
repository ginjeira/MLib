package app.spotygram

import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibraryApiTest {
    private lateinit var directory: File
    private lateinit var config: ServerConfig
    private lateinit var state: TestHttpState
    private lateinit var api: HttpApi
    private lateinit var client: HttpClient

    private val properties =
        listOf(
            "mlib.server.data",
            "mlib.server.host",
            "mlib.server.port",
            "mlib.stream.token",
            "mlib.admin.bootstrap.token",
            "mlib.cookie.secure",
        )

    private val bootstrapToken = "library-bootstrap-token"
    private val streamToken = "library-stream-token"

    private fun pngBytes(size: Int = 32): ByteArray =
        ByteArray(size).also {
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(it)
        }

    private fun track(
        id: String,
        title: String = id,
        artist: String = "Artist",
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

    /** In-memory profile library with pinned mutation semantics for HTTP contract tests. */
    private class FakeLibraryAccess(initial: LibraryState = LibraryState()) : ServerLibraryAccess {
        private var current = initial
        private var nextPlaylistId = (initial.playlists.maxOfOrNull { it.id } ?: 0L) + 1L
        private var clock = 1_700_000_000_000L
        var stateWrites = AtomicInteger()
        val prepareCalls = AtomicInteger()
        var artworkHandler: (suspend (String) -> ArtworkFetchResult)? = null
        var removalHandler: (suspend (List<Track>, Boolean) -> LibraryRemovalSummary)? = null
        val removalCalls = mutableListOf<Pair<List<String>, Boolean>>()

        override val state: LibraryState
            get() = current

        override val telegramArtworkCapable: Boolean
            get() = artworkHandler != null

        override suspend fun prepareTrackArtwork(trackId: String): ArtworkFetchResult {
            prepareCalls.incrementAndGet()
            return artworkHandler?.invoke(trackId) ?: ArtworkFetchResult.Unavailable
        }

        fun updateArt(trackId: String, art: String) {
            current =
                current.copy(
                    tracks =
                        current.tracks.map {
                            if (it.id == trackId) it.copy(art = art) else it
                        },
                )
        }

        private fun now(): Long {
            clock += 1000L
            return clock
        }

        override suspend fun removeLibraryTracks(
            tracks: List<Track>,
            deleteFromTelegram: Boolean,
        ): LibraryRemovalSummary {
            removalCalls += tracks.map { it.id } to deleteFromTelegram
            val handler =
                removalHandler
                    ?: throw ApiError(503, "runtime_unavailable", "Profile runtime is unavailable.")
            val summary = handler(tracks, deleteFromTelegram)
            val removed = summary.removedTrackIds.toSet()
            if (removed.isNotEmpty()) {
                current =
                    current.copy(
                        tracks = current.tracks.filterNot { it.id in removed },
                        playlists =
                            current.playlists.map { playlist ->
                                playlist.copy(tracks = playlist.tracks.filterNot { it in removed })
                            },
                    )
                stateWrites.incrementAndGet()
            }
            return summary
        }

        override suspend fun setFavorite(track: Track, liked: Boolean) {
            if (track.liked == liked) return
            current = current.copy(
                tracks =
                    current.tracks.map {
                        if (it.id == track.id) it.copy(liked = liked) else it
                    },
            )
            stateWrites.incrementAndGet()
        }

        override suspend fun createPlaylist(
            name: String,
            tracks: List<String>,
            description: String,
            coverUrl: String,
            mixEnabled: Boolean,
        ): Long {
            val id = nextPlaylistId++
            val now = now()
            val playlist =
                Playlist(
                    id = id,
                    name = name,
                    tracks = tracks.distinct().filter { it in current.byId },
                    description = description,
                    coverUrl = coverUrl,
                    createdAt = now,
                    updatedAt = now,
                    mixEnabled = mixEnabled,
                )
            current = current.copy(playlists = current.playlists + playlist)
            stateWrites.incrementAndGet()
            return id
        }

        private fun editPlaylist(id: Long, transform: (Playlist) -> Playlist) {
            current = current.copy(
                playlists = current.playlists.map { if (it.id == id) transform(it) else it },
            )
            stateWrites.incrementAndGet()
        }

        override suspend fun renamePlaylist(id: Long, name: String) {
            editPlaylist(id) { it.copy(name = name.trim(), updatedAt = now()) }
        }

        override suspend fun updatePlaylistMetadata(id: Long, description: String, coverUrl: String) {
            editPlaylist(id) {
                it.copy(
                    description = description.trim(),
                    coverUrl = coverUrl.trim(),
                    updatedAt = now(),
                )
            }
        }

        override suspend fun setPlaylistMixEnabled(id: Long, enabled: Boolean) {
            editPlaylist(id) { it.copy(mixEnabled = enabled, updatedAt = now()) }
        }

        override suspend fun deletePlaylist(id: Long) {
            current = current.copy(playlists = current.playlists.filter { it.id != id })
            stateWrites.incrementAndGet()
        }

        override suspend fun addToPlaylist(id: Long, tracks: List<String>) {
            editPlaylist(id) { playlist ->
                val existing = playlist.tracks.toMutableList()
                for (trackId in tracks.distinct()) {
                    if (trackId in current.byId && trackId !in existing) existing += trackId
                }
                playlist.copy(tracks = existing, updatedAt = now())
            }
        }

        override suspend fun removeFromPlaylist(id: Long, tracks: List<String>) {
            val removed = tracks.toSet()
            editPlaylist(id) {
                it.copy(tracks = it.tracks.filterNot(removed::contains), updatedAt = now())
            }
        }

        override suspend fun reorderPlaylist(id: Long, order: List<String>) {
            editPlaylist(id) { playlist ->
                val members = playlist.tracks.toSet()
                val requested = order.distinct()
                val merged =
                    requested.filter { it in members } +
                        playlist.tracks.filter { it !in requested }
                playlist.copy(tracks = merged, updatedAt = now())
            }
        }

        override suspend fun updateAlbumMetadata(
            id: String,
            title: String,
            artist: String,
            year: String,
            coverUrl: String,
            genre: String,
        ) {
            current = current.copy(
                albums =
                    current.albums.map { album ->
                        if (album.id != id) album
                        else
                            album.copy(
                                title = title.trim(),
                                artist = artist.trim(),
                                year = year.trim().ifEmpty { album.year },
                                coverUrl = coverUrl.trim().ifEmpty { album.coverUrl },
                                genre = genre.trim().ifEmpty { album.genre },
                                updatedAt = now(),
                            )
                    },
            )
            stateWrites.incrementAndGet()
        }
    }

    private class TestHttpState : HttpState {
        val libraries = ConcurrentHashMap<Long, FakeLibraryAccess>()
        val withLibraryCalls = ConcurrentHashMap<Long, AtomicInteger>()

        fun library(profileId: Long): FakeLibraryAccess =
            libraries.computeIfAbsent(profileId) { FakeLibraryAccess() }

        fun install(profileId: Long, state: LibraryState): FakeLibraryAccess =
            FakeLibraryAccess(state).also { libraries[profileId] = it }

        fun calls(profileId: Long): Int =
            withLibraryCalls[profileId]?.get() ?: 0

        override fun tracks(): List<Track> = library(1).state.tracks
        override fun telegramReady(): Boolean = false
        override suspend fun acquire(trackId: String): MediaCache.AcquireResult =
            MediaCache.AcquireResult.Unavailable
        override fun release(entry: MediaCache.Entry) {}

        override suspend fun profileTracks(profileId: Long): List<Track> =
            library(profileId).state.tracks

        override suspend fun <T> withProfileLibrary(
            profileId: Long,
            block: suspend (ServerLibraryAccess) -> T,
        ): T {
            withLibraryCalls.computeIfAbsent(profileId) { AtomicInteger() }.incrementAndGet()
            return block(library(profileId))
        }
    }

    /** Real shared Library per profile backed by isolated profile directories. */
    private class RealLibraryHttpState(private val config: ServerConfig) : HttpState {
        private val libraries = ConcurrentHashMap<Long, Library>()
        private val loaded = ConcurrentHashMap<Long, Boolean>()

        fun library(profileId: Long): Library =
            libraries.computeIfAbsent(profileId) {
                val platform = ServerPlatform.forProfile(config, profileId)
                AppText.initialize(platform)
                Library(platform)
            }

        override fun tracks(): List<Track> = library(1).state.value.tracks
        override fun telegramReady(): Boolean = false
        override suspend fun acquire(trackId: String): MediaCache.AcquireResult =
            MediaCache.AcquireResult.Unavailable
        override fun release(entry: MediaCache.Entry) {}

        override suspend fun profileTracks(profileId: Long): List<Track> =
            library(profileId).state.value.tracks

        override suspend fun <T> withProfileLibrary(
            profileId: Long,
            block: suspend (ServerLibraryAccess) -> T,
        ): T {
            val library = library(profileId)
            if (loaded.putIfAbsent(profileId, true) == null) library.reload()
            return block(RealServerLibraryAccess(library))
        }

        fun close() {
            libraries.values.forEach { runCatching { it.close() } }
            libraries.clear()
            loaded.clear()
        }
    }

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("mlib-library-api").toFile()
        System.setProperty("mlib.server.data", directory.absolutePath)
        System.setProperty("mlib.server.host", "127.0.0.1")
        System.setProperty("mlib.server.port", "0")
        System.setProperty("mlib.stream.token", streamToken)
        System.setProperty("mlib.admin.bootstrap.token", bootstrapToken)
        System.setProperty("mlib.cookie.secure", "false")
        config = ServerConfig()
        state = TestHttpState()
        api = HttpApi(config, state)
        api.start()
        client =
            HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build()
    }

    @After
    fun tearDown() {
        if (::api.isInitialized) runCatching { api.stop() }
        properties.forEach(System::clearProperty)
        if (::directory.isInitialized) directory.deleteRecursively()
    }

    private val base: String get() = "http://127.0.0.1:${api.boundPort()}"

    private fun request(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
        csrf: String? = null,
        authorization: String? = null,
        contentType: String? = "application/json",
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20))
        authorization?.let { builder.header("Authorization", it) }
        cookie?.let { builder.header("Cookie", it) }
        csrf?.let { builder.header("X-CSRF-Token", it) }
        if (contentType != null && body != null) builder.header("Content-Type", contentType)
        val publisher =
            if (body != null) HttpRequest.BodyPublishers.ofString(body)
            else HttpRequest.BodyPublishers.noBody()
        builder.method(method, publisher)
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun send(
        path: String,
        method: String,
        payload: JSONObject,
        session: Session,
        includeCsrf: Boolean = true,
    ): HttpResponse<ByteArray> =
        request(
            path,
            method = method,
            body = payload.toString(),
            cookie = session.cookie,
            csrf = if (includeCsrf) session.csrf else null,
        )

    private fun json(response: HttpResponse<ByteArray>): JSONObject {
        assertEquals(
            "no-store",
            response.headers().firstValue("Cache-Control").orElse(""),
        )
        return JSONObject(String(response.body()))
    }

    private fun error(
        response: HttpResponse<ByteArray>,
        status: Int,
        code: String,
        field: String? = null,
    ): JSONObject {
        assertEquals(String(response.body()), status, response.statusCode())
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""))
        val payload = JSONObject(String(response.body()))
        val detail = payload.getJSONObject("error")
        assertEquals(code, detail.getString("code"))
        assertTrue(detail.getString("message").isNotBlank())
        if (field != null) assertEquals(field, detail.getString("field"))
        return detail
    }

    private data class Session(val cookie: String, val csrf: String, val profileId: Long, val name: String)

    private fun sessionCookie(response: HttpResponse<ByteArray>): String =
        response
            .headers()
            .allValues("Set-Cookie")
            .first { it.startsWith("mlib_session=") }
            .substringBefore(';')

    private fun bootstrap(): Session {
        val response =
            request(
                "/api/auth/bootstrap",
                method = "POST",
                body =
                    JSONObject()
                        .put("token", bootstrapToken)
                        .put("username", "admin")
                        .put("displayName", "Administrator")
                        .put("password", "correct horse battery")
                        .toString(),
            )
        assertEquals(String(response.body()), 200, response.statusCode())
        val body = JSONObject(String(response.body()))
        return Session(
            sessionCookie(response),
            body.getString("csrfToken"),
            body.getJSONObject("profile").getLong("id"),
            body.getJSONObject("profile").getString("name"),
        )
    }

    private fun createListener(admin: Session, username: String): Session {
        val created =
            send(
                "/api/admin/accounts",
                "POST",
                JSONObject().put("username", username).put("displayName", username),
                admin,
            )
        assertEquals(String(created.body()), 201, created.statusCode())
        val invite = JSONObject(String(created.body())).getJSONObject("invite").getString("token")
        val accepted =
            request(
                "/api/auth/invite/accept",
                method = "POST",
                body =
                    JSONObject()
                        .put("token", invite)
                        .put("password", "listener-password")
                        .toString(),
            )
        assertEquals(String(accepted.body()), 200, accepted.statusCode())
        val body = JSONObject(String(accepted.body()))
        return Session(
            sessionCookie(accepted),
            body.getString("csrfToken"),
            body.getJSONObject("profile").getLong("id"),
            body.getJSONObject("profile").getString("name"),
        )
    }

    private fun markReady(profileId: Long) {
        val now = System.currentTimeMillis()
        ServerDatabase(config.serverDbFile).use { db ->
            db.execSQL(
                "UPDATE server_profiles SET setup_state='ready', telegram_linked_at=?, ready_at=? WHERE id=?",
                arrayOf<Any?>(now, now, profileId),
            )
        }
    }

    private fun readyListener(admin: Session, username: String): Session {
        val listener = createListener(admin, username)
        markReady(listener.profileId)
        return listener
    }

    @Test
    fun readsUseProductAuthBearerProfileOneAndNoStore() {
        state.install(1, LibraryState(tracks = listOf(track("1:1", title = "P1 Track"))))
        state.install(2, LibraryState(tracks = listOf(track("2:1", title = "P2 Track", chatId = 2))))
        val admin = bootstrap()
        markReady(admin.profileId)
        val listener = readyListener(admin, "listener")

        val anonymous = request("/api/library/overview")
        assertEquals(401, anonymous.statusCode())
        assertTrue(String(anonymous.body()).contains("unauthorized"))
        assertEquals(401, request("/api/library/overview", authorization = "Bearer wrong").statusCode())

        // Valid legacy Bearer maps to profile 1 for reads only.
        val bearer = request("/api/library/overview", authorization = "Bearer $streamToken")
        assertEquals(String(bearer.body()), 200, bearer.statusCode())
        val bearerJson = json(bearer)
        assertEquals("1", bearerJson.getJSONObject("profile").getString("id"))
        assertEquals("Owner", bearerJson.getJSONObject("profile").getString("name"))
        assertEquals(1, bearerJson.getJSONObject("counts").getInt("tracks"))
        val bearerTracks = json(request("/api/library/tracks", authorization = "Bearer $streamToken"))
        assertEquals(1, bearerTracks.getInt("total"))
        assertEquals("1:1", bearerTracks.getJSONArray("items").getJSONObject(0).getString("id"))

        // Session profile derives exclusively from the cookie; query profile_id is ignored.
        val listenerOverview = json(request("/api/library/overview?profile_id=1", cookie = listener.cookie))
        assertEquals("2", listenerOverview.getJSONObject("profile").getString("id"))
        assertEquals("listener", listenerOverview.getJSONObject("profile").getString("name"))
        val listenerTracks = json(request("/api/library/tracks?profile_id=1", cookie = listener.cookie))
        assertEquals(1, listenerTracks.getInt("total"))
        assertEquals("2:1", listenerTracks.getJSONArray("items").getJSONObject(0).getString("id"))
        assertTrue(state.calls(2) > 0)
        // Incomplete sessions are rejected before touching runtime/library state.
        val incomplete = createListener(admin, "incomplete")
        val before = state.calls(incomplete.profileId)
        val blocked = request("/api/library/overview", cookie = incomplete.cookie)
        error(blocked, 403, "setup_required")
        assertEquals(before, state.calls(incomplete.profileId))
        error(request("/api/library/tracks", cookie = incomplete.cookie), 403, "setup_required")
        assertEquals(before, state.calls(incomplete.profileId))
        error(request("/api/library/artists", cookie = incomplete.cookie), 403, "setup_required")
        assertEquals(before, state.calls(incomplete.profileId))
    }

    @Test
    fun writesRequireSessionSetupGateAndCsrfAndRejectBearerOnly() {
        val library = state.install(1, LibraryState(tracks = listOf(track("1:1"), track("1:2"))))
        val admin = bootstrap()
        markReady(admin.profileId)
        val incomplete = createListener(admin, "notready")
        val puts =
            listOf(
                Triple("/api/library/tracks/1:1/favorite", "PUT", JSONObject().put("liked", true)),
                Triple(
                    "/api/library/playlists",
                    "POST",
                    JSONObject().put("name", "A").put("trackIds", JSONArray().put("1:1")),
                ),
            )
        for ((path, method, body) in puts) {
            val bearerOnly =
                request(
                    path,
                    method = method,
                    body = body.toString(),
                    authorization = "Bearer $streamToken",
                    csrf = "anything",
                )
            error(bearerOnly, 401, "unauthenticated")
            val missingCsrf =
                request(path, method = method, body = body.toString(), cookie = admin.cookie)
            error(missingCsrf, 403, "csrf_invalid")
            val wrongCsrf =
                request(
                    path,
                    method = method,
                    body = body.toString(),
                    cookie = admin.cookie,
                    csrf = "wrong",
                )
            error(wrongCsrf, 403, "csrf_invalid")
        }
        assertEquals(0, library.stateWrites.get())
        // Incomplete profile writes are gated before library/runtime access.
        val incompleteBefore = state.calls(incomplete.profileId)
        val gateFavorite =
            request(
                "/api/library/tracks/1:1/favorite",
                method = "PUT",
                body = JSONObject().put("liked", true).toString(),
                cookie = incomplete.cookie,
                csrf = incomplete.csrf,
            )
        error(gateFavorite, 403, "setup_required")
        val gateCreate =
            request(
                "/api/library/playlists",
                method = "POST",
                body = JSONObject().put("name", "Nope").toString(),
                cookie = incomplete.cookie,
                csrf = incomplete.csrf,
            )
        error(gateCreate, 403, "setup_required")
        assertEquals(incompleteBefore, state.calls(incomplete.profileId))
        // A ready session with CSRF succeeds.
        val ok =
            send(
                "/api/library/tracks/1:1/favorite",
                "PUT",
                JSONObject().put("liked", true),
                admin,
            )
        assertEquals(200, ok.statusCode())
        assertEquals("1:1", json(ok).getString("trackId"))
    }

    @Test
    fun methodsAndHeadFollowPinnedContract() {
        state.install(
            1,
            LibraryState(
                tracks = listOf(track("1:1")),
                playlists = listOf(Playlist(1, "List", listOf("1:1"))),
                albums =
                    listOf(
                        Album("alb", "Album", "Artist", createdAt = 0, updatedAt = 0, tracks = listOf("1:1")),
                    ),
            ),
        )
        val admin = bootstrap()
        markReady(admin.profileId)

        val methodChecks =
            listOf(
                Triple("/api/library/tracks", "POST", "GET, HEAD, DELETE"),
                Triple("/api/library/tracks/1:1", "POST", "GET, HEAD, DELETE"),
                Triple("/api/library/overview", "DELETE", "GET, HEAD"),
                Triple("/api/library/playlists", "PATCH", "GET, HEAD, POST"),
                Triple("/api/library/tracks/1:1/favorite", "GET", "PUT"),
                Triple("/api/library/tracks/1:1/favorite", "POST", "PUT"),
                Triple("/api/library/playlists/1", "PUT", "GET, HEAD, PATCH, DELETE"),
                Triple("/api/library/playlists/1/tracks", "GET", "POST, DELETE"),
                Triple("/api/library/playlists/1/order", "GET", "PUT"),
                Triple("/api/library/albums/alb", "POST", "GET, HEAD, PATCH"),
                Triple("/api/library/artists", "POST", "GET, HEAD"),
                Triple("/api/library/artwork/track/1:1", "POST", "GET, HEAD"),
            )
        for ((path, method, allow) in methodChecks) {
            val response =
                request(
                    path,
                    method = method,
                    cookie = admin.cookie,
                    csrf = admin.csrf,
                )
            error(response, 405, "method_not_allowed")
            assertEquals(allow, response.headers().firstValue("Allow").orElse(""))
        }

        val getOverview = request("/api/library/overview", cookie = admin.cookie)
        assertEquals(200, getOverview.statusCode())
        val headOverview = request("/api/library/overview", method = "HEAD", cookie = admin.cookie)
        assertEquals(200, headOverview.statusCode())
        assertEquals(0, headOverview.body().size)
        assertEquals(
            getOverview.body().size.toLong(),
            headOverview.headers().firstValueAsLong("Content-Length").orElse(-1),
        )
        assertEquals("no-store", headOverview.headers().firstValue("Cache-Control").orElse(""))
    }

    @Test
    fun tracksPaginationFiltersSearchAndValidationOverHttp() {
        val tracks = mutableListOf<Track>()
        for (i in 0 until 1005) {
            tracks +=
                track(
                    id = "1:${i + 1}",
                    title = "Track %04d".format(i),
                    artist = if (i % 2 == 0) "Artist A" else "Artist B",
                    chatId = if (i % 2 == 0) 10L else 20L,
                    messageId = (i + 1).toLong(),
                    fileId = 0,
                    source = if (i % 2 == 0) "Archive" else "Other",
                    date = (i % 5).toLong() * 1000L,
                    duration = i,
                    year = when (i) {
                        4 -> 2010
                        3 -> 2020
                        else -> 0
                    },
                )
        }
        state.install(
            1,
            LibraryState(
                tracks = tracks,
                albums =
                    listOf(
                        Album(
                            "alb",
                            "Special Album",
                            "Artist A",
                            "2020",
                            createdAt = 0,
                            updatedAt = 0,
                            tracks = listOf("1:1", "1:2"),
                        ),
                    ),
                sources = listOf(Source(10, "Archive", complete = true)),
            ),
        )
        val admin = bootstrap()
        markReady(admin.profileId)

        val first = json(request("/api/library/tracks", cookie = admin.cookie))
        assertEquals(1005, first.getInt("total"))
        assertEquals(50, first.getInt("limit"))
        assertEquals(0, first.getInt("offset"))
        assertEquals("50", first.getString("nextCursor"))
        assertEquals(50, first.getJSONArray("items").length())
        // Remote tracks with fileId=0/path="" remain listed.
        assertEquals(1005, json(request("/api/library/tracks?limit=200", cookie = admin.cookie)).getLong("total").toInt())

        val page =
            json(
                request(
                    "/api/library/tracks?sort=title&order=asc&limit=200&offset=800",
                    cookie = admin.cookie,
                )
            )
        assertEquals("1000", page.getString("nextCursor"))
        assertEquals(200, page.getJSONArray("items").length())
        assertEquals(
            "Track 0800",
            page.getJSONArray("items").getJSONObject(0).getString("title"),
        )
        val tail =
            json(
                request(
                    "/api/library/tracks?sort=title&order=asc&limit=200&offset=1000",
                    cookie = admin.cookie,
                )
            )
        assertEquals(5, tail.getJSONArray("items").length())
        assertTrue(tail.isNull("nextCursor"))

        error(request("/api/library/tracks?limit=201", cookie = admin.cookie), 400, "validation_error", "limit")
        error(request("/api/library/tracks?limit=0", cookie = admin.cookie), 400, "validation_error", "limit")
        error(request("/api/library/tracks?limit=x", cookie = admin.cookie), 400, "validation_error", "limit")
        error(request("/api/library/tracks?offset=-1", cookie = admin.cookie), 400, "validation_error", "offset")
        error(request("/api/library/tracks?sort=bogus", cookie = admin.cookie), 400, "validation_error", "sort")
        error(request("/api/library/tracks?order=sideways", cookie = admin.cookie), 400, "validation_error", "order")

        val albumQuery = json(request("/api/library/tracks?q=special%20album", cookie = admin.cookie))
        assertEquals(2, albumQuery.getInt("total"))
        assertEquals(
            "Special Album",
            albumQuery.getJSONArray("items").getJSONObject(0).getString("album"),
        )
        val byAlbum = json(request("/api/library/tracks?album=alb", cookie = admin.cookie))
        assertEquals(2, byAlbum.getInt("total"))
        val byArtist = json(request("/api/library/tracks?artist=artist%20a&limit=200", cookie = admin.cookie))
        assertEquals(503, byArtist.getInt("total"))
        val byArtistId =
            json(
                request(
                    "/api/library/tracks?artist=${ServerLibrary.encodeId("artist a")}&limit=200",
                    cookie = admin.cookie,
                )
            )
        assertEquals(byArtist.getJSONArray("items").toString(), byArtistId.getJSONArray("items").toString())
        val bySource =
            json(
                request(
                    "/api/library/tracks?source=${ServerLibrary.encodeId("chat:10")}&limit=200",
                    cookie = admin.cookie,
                )
            )
        assertEquals(503, bySource.getInt("total"))
        error(request("/api/library/tracks?source=bad", cookie = admin.cookie), 400, "validation_error", "source")
        error(request("/api/library/tracks?favorite=maybe", cookie = admin.cookie), 400, "validation_error", "favorite")
        error(request("/api/library/tracks?offline=1", cookie = admin.cookie), 400, "validation_error", "offline")

        val detail = json(request("/api/library/tracks/1:100", cookie = admin.cookie))
        assertEquals("1:100", detail.getJSONObject("track").getString("id"))
        assertFalse(detail.toString().contains("fileId"))
        error(request("/api/library/tracks/missing", cookie = admin.cookie), 404, "not_found")

        val search = json(request("/api/library/search?q=special", cookie = admin.cookie))
        assertEquals("special", search.getString("query"))
        assertEquals(2, search.getJSONObject("tracks").getInt("total"))
        assertEquals(1, search.getJSONObject("albums").getInt("total"))
        assertEquals(setOf("query", "tracks", "albums", "artists", "playlists"), search.keySet())
        val blankSearch = json(request("/api/library/search?q=", cookie = admin.cookie))
        assertEquals(0, blankSearch.getJSONObject("tracks").getInt("total"))
        assertEquals(0, blankSearch.getJSONObject("albums").getInt("total"))
        error(request("/api/library/search?q=a&limit=51", cookie = admin.cookie), 400, "validation_error", "limit")
        error(request("/api/library/search?q=a&limit=0", cookie = admin.cookie), 400, "validation_error", "limit")
    }

    @Test
    fun favoritesAreIdempotentValidatedAndProfileIsolated() {
        val libraryOne = state.install(1, LibraryState(tracks = listOf(track("1:1"))))
        state.install(2, LibraryState(tracks = listOf(track("2:1", chatId = 2))))
        val admin = bootstrap()
        markReady(admin.profileId)
        val listener = readyListener(admin, "listener")

        val first = send("/api/library/tracks/1:1/favorite", "PUT", JSONObject().put("liked", true), admin)
        assertEquals(200, first.statusCode())
        val firstJson = json(first)
        assertEquals("1:1", firstJson.getString("trackId"))
        assertTrue(firstJson.getBoolean("liked"))
        assertEquals(1, libraryOne.stateWrites.get())
        val repeat = send("/api/library/tracks/1:1/favorite", "PUT", JSONObject().put("liked", true), admin)
        assertEquals(200, repeat.statusCode())
        assertTrue(json(repeat).getBoolean("liked"))
        assertEquals(1, libraryOne.stateWrites.get())
        val favorites = json(request("/api/library/tracks?favorite=true", cookie = admin.cookie))
        assertEquals(1, favorites.getInt("total"))
        assertEquals("1:1", favorites.getJSONArray("items").getJSONObject(0).getString("id"))

        val off = send("/api/library/tracks/1:1/favorite", "PUT", JSONObject().put("liked", false), admin)
        assertFalse(json(off).getBoolean("liked"))
        val offAgain = send("/api/library/tracks/1:1/favorite", "PUT", JSONObject().put("liked", false), admin)
        assertFalse(json(offAgain).getBoolean("liked"))
        assertEquals(0, json(request("/api/library/tracks?favorite=true", cookie = admin.cookie)).getInt("total"))

        error(
            send("/api/library/tracks/1:1/favorite", "PUT", JSONObject(), admin),
            400,
            "validation_error",
            "liked",
        )
        error(
            send("/api/library/tracks/1:1/favorite", "PUT", JSONObject().put("liked", "yes"), admin),
            400,
            "validation_error",
            "liked",
        )
        val malformed =
            request(
                "/api/library/tracks/1:1/favorite",
                method = "PUT",
                body = "{bad",
                cookie = admin.cookie,
                csrf = admin.csrf,
            )
        error(malformed, 400, "validation_error")
        error(request("/api/library/tracks/missing/favorite", method = "PUT", body = "{\"liked\":true}", cookie = admin.cookie, csrf = admin.csrf), 404, "not_found")
        // Cross-profile track ID -> 404, profile 1 unchanged.
        error(
            send("/api/library/tracks/1:1/favorite", "PUT", JSONObject().put("liked", true), listener),
            404,
            "not_found",
        )
        error(
            send("/api/library/tracks/2:1/favorite", "PUT", JSONObject().put("liked", true), admin),
            404,
            "not_found",
        )
        assertEquals(0, json(request("/api/library/tracks?favorite=true", cookie = admin.cookie)).getInt("total"))
    }

    @Test
    fun playlistCrudValidationOrderingPersistenceAndIsolation() {
        val libraryOne =
            state.install(
                1,
                LibraryState(
                    tracks = listOf(track("1:1"), track("1:2"), track("1:3"), track("1:4")),
                ),
            )
        val libraryTwo =
            state.install(
                2,
                LibraryState(
                    tracks = listOf(track("2:1", chatId = 2)),
                    playlists = listOf(Playlist(5, "Foreign List", listOf("2:1"))),
                ),
            )
        val admin = bootstrap()
        markReady(admin.profileId)
        val listener = readyListener(admin, "listener")

        fun postPlaylist(payload: JSONObject): HttpResponse<ByteArray> =
            send("/api/library/playlists", "POST", payload, admin)

        error(postPlaylist(JSONObject()), 400, "validation_error", "name")
        error(postPlaylist(JSONObject().put("name", "   ")), 400, "validation_error", "name")
        error(postPlaylist(JSONObject().put("name", "x".repeat(81))), 400, "validation_error", "name")
        error(
            postPlaylist(JSONObject().put("name", "A").put("description", "x".repeat(513))),
            400,
            "validation_error",
            "description",
        )
        error(
            postPlaylist(JSONObject().put("name", "A").put("coverUrl", "http://example.com/a.jpg")),
            400,
            "validation_error",
            "coverUrl",
        )
        error(
            postPlaylist(JSONObject().put("name", "A").put("coverUrl", "/tmp/a.jpg")),
            400,
            "validation_error",
            "coverUrl",
        )
        error(
            postPlaylist(
                JSONObject()
                    .put("name", "A")
                    .put("coverUrl", "data:image/png;base64," + "A".repeat(40_000))
            ),
            400,
            "validation_error",
            "coverUrl",
        )
        error(
            postPlaylist(JSONObject().put("name", "A").put("mixEnabled", "yes")),
            400,
            "validation_error",
            "mixEnabled",
        )
        error(
            postPlaylist(JSONObject().put("name", "A").put("trackIds", "1:1")),
            400,
            "validation_error",
            "trackIds",
        )
        error(
            postPlaylist(JSONObject().put("name", "A").put("trackIds", JSONArray().put(3))),
            400,
            "validation_error",
            "trackIds",
        )
        // Unknown/foreign track IDs reject before any playlist is created.
        error(
            postPlaylist(
                JSONObject()
                    .put("name", "A")
                    .put("trackIds", JSONArray().put("1:1").put("2:1"))
            ),
            404,
            "not_found",
        )
        assertEquals(0, libraryOne.state.playlists.size)

        val created =
            postPlaylist(
                JSONObject()
                    .put("name", "  List  ")
                    .put("description", " Desc ")
                    .put("coverUrl", "https://example.com/cover.jpg")
                    .put("mixEnabled", true)
                    .put("trackIds", JSONArray().put("1:2").put("1:1").put("1:2"))
                    .put("profile_id", 2)
            )
        assertEquals(String(created.body()), 201, created.statusCode())
        val createdJson = json(created).getJSONObject("playlist")
        assertEquals("1", createdJson.getString("id"))
        assertEquals("List", createdJson.getString("name"))
        assertEquals("Desc", createdJson.getString("description"))
        assertEquals(2, createdJson.getInt("trackCount"))
        assertTrue(createdJson.getBoolean("mixEnabled"))
        assertEquals("https://example.com/cover.jpg", createdJson.getString("artworkUrl"))
        assertTrue(createdJson.getString("createdAt").endsWith("Z"))
        assertTrue(createdJson.getString("updatedAt").endsWith("Z"))
        assertEquals(1, libraryOne.state.playlists.size)
        assertEquals(1, libraryTwo.state.playlists.size) // client profile_id ignored

        val listed = json(request("/api/library/playlists?sort=title&order=asc&q=list", cookie = admin.cookie))
        assertEquals(1, listed.getInt("total"))
        error(request("/api/library/playlists?sort=bogus", cookie = admin.cookie), 400, "validation_error", "sort")

        // Detail preserves membership order and paginates it.
        val detail = json(request("/api/library/playlists/1?limit=1&offset=0", cookie = admin.cookie))
        assertEquals(2, detail.getJSONObject("tracks").getInt("total"))
        assertEquals("1", detail.getJSONObject("tracks").getString("nextCursor"))
        assertEquals(
            "1:2",
            detail.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"),
        )
        val detailTail = json(request("/api/library/playlists/1?limit=1&offset=1", cookie = admin.cookie))
        assertEquals(
            "1:1",
            detailTail.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"),
        )
        error(request("/api/library/playlists/99", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/playlists/5", cookie = admin.cookie), 404, "not_found")
        val ownForeign = json(request("/api/library/playlists/5", cookie = listener.cookie))
        assertEquals("Foreign List", ownForeign.getJSONObject("playlist").getString("name"))
    }

    @Test
    fun playlistMutationsOrderingAndDeleteFollowContract() {
        val libraryOne =
            state.install(
                1,
                LibraryState(
                    tracks = listOf(track("1:1"), track("1:2"), track("1:3"), track("1:4")),
                ),
            )
        state.install(
            2,
            LibraryState(
                tracks = listOf(track("2:1", chatId = 2)),
                playlists = listOf(Playlist(5, "Foreign", listOf("2:1"))),
            ),
        )
        val admin = bootstrap()
        markReady(admin.profileId)
        val listener = readyListener(admin, "listener")

        val created =
            send(
                "/api/library/playlists",
                "POST",
                JSONObject()
                    .put("name", "List")
                    .put("description", "Desc")
                    .put("coverUrl", "https://example.com/cover.jpg")
                    .put("mixEnabled", true)
                    .put("trackIds", JSONArray().put("1:2").put("1:1")),
                admin,
            )
        assertEquals(201, created.statusCode())

        // PATCH subsets preserve unspecified fields.
        val renamed = send("/api/library/playlists/1", "PATCH", JSONObject().put("name", " Renamed "), admin)
        assertEquals(200, renamed.statusCode())
        val renamedJson = json(renamed).getJSONObject("playlist")
        assertEquals("Renamed", renamedJson.getString("name"))
        assertEquals("Desc", renamedJson.getString("description"))
        assertEquals("https://example.com/cover.jpg", renamedJson.getString("artworkUrl"))
        assertTrue(renamedJson.getBoolean("mixEnabled"))
        assertEquals(2, renamedJson.getInt("trackCount"))

        val descOnly = send("/api/library/playlists/1", "PATCH", JSONObject().put("description", "New"), admin)
        val descJson = json(descOnly).getJSONObject("playlist")
        assertEquals("Renamed", descJson.getString("name"))
        assertEquals("New", descJson.getString("description"))
        assertEquals("https://example.com/cover.jpg", descJson.getString("artworkUrl"))

        val clear = send("/api/library/playlists/1", "PATCH", JSONObject().put("coverUrl", JSONObject.NULL), admin)
        assertTrue(json(clear).getJSONObject("playlist").isNull("artworkUrl"))
        var current = libraryOne.state.playlists.first { it.id == 1L }
        assertEquals("", current.coverUrl)
        assertEquals("New", current.description)
        assertEquals(true, current.mixEnabled)

        val mixOff = send("/api/library/playlists/1", "PATCH", JSONObject().put("mixEnabled", false), admin)
        assertEquals(false, json(mixOff).getJSONObject("playlist").getBoolean("mixEnabled"))
        error(
            send("/api/library/playlists/1", "PATCH", JSONObject().put("name", ""), admin),
            400,
            "validation_error",
            "name",
        )
        error(
            send("/api/library/playlists/1", "PATCH", JSONObject().put("coverUrl", "http://x"), admin),
            400,
            "validation_error",
            "coverUrl",
        )
        error(request("/api/library/playlists/99", method = "PATCH", body = "{\"name\":\"x\"}", cookie = admin.cookie, csrf = admin.csrf), 404, "not_found")
        error(send("/api/library/playlists/1", "PATCH", JSONObject().put("name", "Nope"), listener), 404, "not_found")

        // Add tracks: rejects unknown/foreign before mutating; duplicates ignored.
        val failedAdd =
            send(
                "/api/library/playlists/1/tracks",
                "POST",
                JSONObject().put("trackIds", JSONArray().put("1:4").put("2:1")),
                admin,
            )
        error(failedAdd, 404, "not_found")
        current = libraryOne.state.playlists.first { it.id == 1L }
        assertEquals(listOf("1:2", "1:1"), current.tracks)
        val add =
            send(
                "/api/library/playlists/1/tracks",
                "POST",
                JSONObject().put("trackIds", JSONArray().put("1:3").put("1:2").put("1:4")),
                admin,
            )
        assertEquals(200, add.statusCode())
        assertEquals(4, json(add).getJSONObject("playlist").getInt("trackCount"))
        current = libraryOne.state.playlists.first { it.id == 1L }
        assertEquals(listOf("1:2", "1:1", "1:3", "1:4"), current.tracks)
        error(
            send("/api/library/playlists/1/tracks", "POST", JSONObject(), admin),
            400,
            "validation_error",
            "trackIds",
        )

        // Remove tracks (DELETE with JSON body).
        val remove =
            send(
                "/api/library/playlists/1/tracks",
                "DELETE",
                JSONObject().put("trackIds", JSONArray().put("1:2")),
                admin,
            )
        assertEquals(200, remove.statusCode())
        current = libraryOne.state.playlists.first { it.id == 1L }
        assertEquals(listOf("1:1", "1:3", "1:4"), current.tracks)
        error(
            send(
                "/api/library/playlists/1/tracks",
                "DELETE",
                JSONObject().put("trackIds", JSONArray().put("2:1")),
                admin,
            ),
            404,
            "not_found",
        )

        // Reorder requires current membership; unknown/foreign IDs are isolated 404s.
        val order =
            send(
                "/api/library/playlists/1/order",
                "PUT",
                JSONObject().put("trackIds", JSONArray().put("1:4").put("1:1")),
                admin,
            )
        assertEquals(200, order.statusCode())
        current = libraryOne.state.playlists.first { it.id == 1L }
        assertEquals(listOf("1:4", "1:1", "1:3"), current.tracks)
        error(
            send(
                "/api/library/playlists/1/order",
                "PUT",
                JSONObject().put("trackIds", JSONArray().put("1:2")),
                admin,
            ),
            400,
            "validation_error",
            "trackIds",
        )
        error(
            send(
                "/api/library/playlists/1/order",
                "PUT",
                JSONObject().put("trackIds", JSONArray().put("2:1")),
                admin,
            ),
            404,
            "not_found",
        )
        error(send("/api/library/playlists/1/order", "PUT", JSONObject(), admin), 400, "validation_error", "trackIds")

        // Delete and unknown paths.
        error(send("/api/library/playlists/99", "DELETE", JSONObject(), admin), 404, "not_found")
        error(send("/api/library/playlists/1", "DELETE", JSONObject(), listener), 404, "not_found")
        val deleted = send("/api/library/playlists/1", "DELETE", JSONObject(), admin)
        assertEquals(200, deleted.statusCode())
        assertTrue(json(deleted).getBoolean("ok"))
        error(request("/api/library/playlists/1", cookie = admin.cookie), 404, "not_found")
        error(send("/api/library/playlists/1", "DELETE", JSONObject(), admin), 404, "not_found")
    }

    @Test
    fun albumsArtistsSourcesAndOverviewShapesAndProfileIsolation() {
        val tracks =
            (0 until 26).map { index ->
                track(
                    id = "1:${index + 1}",
                    title = "Song ${index.toString().padStart(2, '0')}",
                    artist = if (index % 2 == 0) "Artist A" else "Artist B",
                    chatId = 10L,
                    messageId = (index + 1).toLong(),
                    date = (index + 1).toLong() * 1000L,
                    liked = index % 2 == 0,
                )
            } + track(id = "hidden", inLibrary = false, liked = true)
        val albums =
            (0 until 13).map { index ->
                Album(
                    id = "alb$index",
                    title = "Album ${index.toString().padStart(2, '0')}",
                    artist = if (index % 2 == 0) "Artist A" else "Artist B",
                    year = "20${index.toString().padStart(2, '0')}",
                    coverUrl = if (index == 0) "https://example.com/a.jpg" else "",
                    genre = "Rock",
                    isAutoDetected = index == 0,
                    createdAt = (index + 1).toLong(),
                    updatedAt = (index + 1).toLong(),
                    tracks = listOf("1:${index + 1}", "1:${index + 2}"),
                )
            }
        val playlists =
            (0 until 13).map { index ->
                Playlist(
                    id = (100 + index).toLong(),
                    name = "List ${index.toString().padStart(2, '0')}",
                    tracks = listOf("1:1"),
                    createdAt = (index + 1).toLong(),
                    updatedAt = (index + 1).toLong(),
                )
            }
        state.install(
            1,
            LibraryState(
                tracks = tracks,
                albums = albums,
                playlists = playlists,
                sources = listOf(Source(10, "Archive", complete = true)),
                profiles = listOf(UserProfile(1, "Owner", selected = true, count = 26)),
            ),
        )
        state.install(
            2,
            LibraryState(
                tracks = listOf(track("2:1", title = "Other", chatId = 2)),
                albums = listOf(Album("foreign", "Foreign", "Other", createdAt = 0, updatedAt = 0, tracks = listOf("2:1"))),
            ),
        )
        val admin = bootstrap()
        markReady(admin.profileId)
        val listener = readyListener(admin, "listener")

        // Albums list/detail/PATCH.
        val albumsPage = json(request("/api/library/albums", cookie = admin.cookie))
        assertEquals(13, albumsPage.getInt("total"))
        assertEquals("alb0", albumsPage.getJSONArray("items").getJSONObject(0).getString("id"))
        assertEquals(
            "Album 00",
            albumsPage.getJSONArray("items").getJSONObject(0).getString("title"),
        )
        val albumQ = json(request("/api/library/albums?q=album%2003", cookie = admin.cookie))
        assertEquals(1, albumQ.getInt("total"))
        error(request("/api/library/albums?sort=bogus", cookie = admin.cookie), 400, "validation_error", "sort")
        val albumDetail = json(request("/api/library/albums/alb0?limit=1", cookie = admin.cookie))
        assertEquals(2, albumDetail.getJSONObject("tracks").getInt("total"))
        assertEquals("1", albumDetail.getJSONObject("tracks").getString("nextCursor"))
        assertEquals(
            "1:1",
            albumDetail.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"),
        )
        error(request("/api/library/albums/foreign", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/albums/alb0", cookie = listener.cookie), 404, "not_found")

        val patchedTitle = send("/api/library/albums/alb0", "PATCH", JSONObject().put("title", " Changed "), admin)
        assertEquals(200, patchedTitle.statusCode())
        val patchedJson = json(patchedTitle).getJSONObject("album")
        assertEquals("Changed", patchedJson.getString("title"))
        assertEquals("Artist A", patchedJson.getString("artist"))
        assertEquals("2000", patchedJson.getString("year"))
        assertEquals("Rock", patchedJson.getString("genre"))
        assertEquals("https://example.com/a.jpg", patchedJson.getString("artworkUrl"))
        assertTrue(patchedJson.getBoolean("autoDetected"))
        val patchedMeta =
            send(
                "/api/library/albums/alb0",
                "PATCH",
                JSONObject()
                    .put("artist", "New Artist")
                    .put("year", "2024")
                    .put("genre", "Jazz")
                    .put("coverUrl", "data:image/png;base64,AAAA"),
                admin,
            )
        val metaJson = json(patchedMeta).getJSONObject("album")
        assertEquals("Changed", metaJson.getString("title"))
        assertEquals("New Artist", metaJson.getString("artist"))
        assertEquals("2024", metaJson.getString("year"))
        assertEquals("Jazz", metaJson.getString("genre"))
        assertEquals("/api/library/artwork/album/alb0", metaJson.getString("artworkUrl"))
        error(
            send("/api/library/albums/alb0", "PATCH", JSONObject().put("title", "  "), admin),
            400,
            "validation_error",
            "title",
        )
        error(
            send("/api/library/albums/alb0", "PATCH", JSONObject().put("artist", ""), admin),
            400,
            "validation_error",
            "artist",
        )
        error(
            send("/api/library/albums/alb0", "PATCH", JSONObject().put("coverUrl", "http://x"), admin),
            400,
            "validation_error",
            "coverUrl",
        )
        error(send("/api/library/albums/foreign", "PATCH", JSONObject().put("title", "X"), admin), 404, "not_found")
        error(send("/api/library/albums/alb0", "PATCH", JSONObject().put("title", "X"), listener), 404, "not_found")
        val noopPatch = send("/api/library/albums/alb0", "PATCH", JSONObject(), admin)
        assertEquals(200, noopPatch.statusCode())

        // Artists list/detail/isolation.
        val artists = json(request("/api/library/artists", cookie = admin.cookie))
        assertEquals(2, artists.getInt("total"))
        assertEquals("Artist A", artists.getJSONArray("items").getJSONObject(0).getString("name"))
        assertEquals(
            ServerLibrary.encodeId("artist a"),
            artists.getJSONArray("items").getJSONObject(0).getString("id"),
        )
        val artistId = ServerLibrary.encodeId("artist a")
        val artistDetail = json(request("/api/library/artists/$artistId?limit=2&offset=0", cookie = admin.cookie))
        assertEquals("Artist A", artistDetail.getJSONObject("artist").getString("name"))
        assertTrue(artistDetail.getJSONArray("albums").length() > 0)
        assertEquals(13, artistDetail.getJSONObject("tracks").getInt("total"))
        assertEquals(2, artistDetail.getJSONObject("tracks").getJSONArray("items").length())
        error(request("/api/library/artists/2", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/artists/$artistId", cookie = listener.cookie), 404, "not_found")

        // Sources include chat + selected profile sources with deterministic order.
        val sources = json(request("/api/library/sources", cookie = admin.cookie))
        assertEquals(2, sources.getInt("total"))
        assertEquals(2, sources.getJSONArray("items").length())
        assertFalse(sources.toString().contains("profileUserId"))
        assertEquals(26, sourceOfType(sources, "chat").getInt("trackCount"))
        assertEquals(26, sourceOfType(sources, "profile").getInt("trackCount"))

        // Overview shape/caps/counts use inLibrary base and ISO timestamps.
        val overview = json(request("/api/library/overview", cookie = admin.cookie))
        assertEquals(setOf("profile", "counts", "recent", "playlists", "albums", "sources"), overview.keySet())
        assertEquals("1", overview.getJSONObject("profile").getString("id"))
        assertEquals("Owner", overview.getJSONObject("profile").getString("name"))
        val counts = overview.getJSONObject("counts")
        assertEquals(26, counts.getInt("tracks"))
        assertEquals(13, counts.getInt("favorites"))
        assertEquals(13, counts.getInt("playlists"))
        assertEquals(13, counts.getInt("albums"))
        assertEquals(2, counts.getInt("artists"))
        assertEquals(2, counts.getInt("sources"))
        assertEquals(24, overview.getJSONArray("recent").length())
        assertEquals(12, overview.getJSONArray("playlists").length())
        assertEquals(12, overview.getJSONArray("albums").length())
        assertEquals(2, overview.getJSONArray("sources").length())
        assertTrue(overview.getJSONArray("playlists").getJSONObject(0).getString("createdAt").endsWith("Z"))
    }

    private fun sourceOfType(sources: JSONObject, kind: String): JSONObject {
        val array = sources.getJSONArray("items")
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            if (item.getString("kind") == kind) return item
        }
        throw AssertionError("missing source kind $kind")
    }

    @Test
    fun artworkEndpointServesDataAndConfinedLocalRejectsRemoteAndEscapes() {
        val profileRoot = config.profileRoot(1)
        val png = pngBytes(40)
        val inside = File(profileRoot, "art/cover.png").apply {
            parentFile.mkdirs()
            writeBytes(png)
        }
        val sniffed = File(profileRoot, "art/cover.dat").apply {
            parentFile.mkdirs()
            writeBytes(png)
        }
        val outside = File(directory.parentFile, "mlib-art-outside-${System.nanoTime()}.png").apply {
            writeBytes(png)
        }
        val dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)
        val huge = File(profileRoot, "art/huge.png").apply {
            parentFile.mkdirs()
            writeBytes(png + ByteArray(ServerLibrary.ARTWORK_MAX_BYTES))
        }
        val symlink =
            runCatching {
                File(profileRoot, "art/escape.png").also {
                    Files.createSymbolicLink(it.toPath(), outside.toPath())
                }
            }.getOrNull()
        val playlistData = Playlist(1, "Data Cover", emptyList(), coverUrl = dataUri)
        val playlistLocal = Playlist(2, "Local Cover", emptyList(), coverUrl = inside.absolutePath)
        val playlistFallback = Playlist(3, "Fallback", listOf("data"), coverUrl = "")
        val playlistRemote = Playlist(4, "Remote Cover", emptyList(), coverUrl = "https://example.com/cover.jpg")
        val playlistOutside = Playlist(5, "Outside Cover", emptyList(), coverUrl = outside.absolutePath)
        val albumData = Album("alb-data", "Album", "Artist", coverUrl = dataUri, createdAt = 0, updatedAt = 0)
        val albumFallback = Album("alb-fallback", "Album", "Artist", coverUrl = "", createdAt = 0, updatedAt = 0, tracks = listOf("data"))
        val albumLocal = Album("alb-local", "Album", "Artist", coverUrl = inside.absolutePath, createdAt = 0, updatedAt = 0)
        state.install(
            1,
            LibraryState(
                tracks =
                    listOf(
                        track("data", art = dataUri),
                        track("local", art = inside.absolutePath),
                        track("sniffed", art = sniffed.absolutePath),
                        track("outside", art = outside.absolutePath),
                        track("remote", art = "https://example.com/track.jpg"),
                        track("missing", art = File(profileRoot, "art/nope.png").absolutePath),
                        track("huge", art = huge.absolutePath),
                    ) + listOfNotNull(symlink?.let { track("symlink", art = it.absolutePath) }),
                playlists = listOf(playlistData, playlistLocal, playlistFallback, playlistRemote, playlistOutside),
                albums = listOf(albumData, albumFallback, albumLocal),
            ),
        )
        state.install(2, LibraryState(tracks = listOf(track("2:1", chatId = 2, art = dataUri))))
        val admin = bootstrap()
        markReady(admin.profileId)
        val readyTwo = readyListener(admin, "listener")
        val incomplete = createListener(admin, "notready")

        val anonymous = request("/api/library/artwork/track/data")
        assertEquals(401, anonymous.statusCode())
        val bearer = request("/api/library/artwork/track/data", authorization = "Bearer $streamToken")
        assertEquals(200, bearer.statusCode())
        assertTrue(bearer.body().contentEquals(png))
        assertEquals("image/png", bearer.headers().firstValue("Content-Type").orElse(""))
        assertEquals("private, max-age=300", bearer.headers().firstValue("Cache-Control").orElse(""))
        assertEquals("nosniff", bearer.headers().firstValue("X-Content-Type-Options").orElse(""))

        val get = request("/api/library/artwork/track/data", cookie = admin.cookie)
        assertEquals(200, get.statusCode())
        assertTrue(get.body().contentEquals(png))
        val head = request("/api/library/artwork/track/data", method = "HEAD", cookie = admin.cookie)
        assertEquals(200, head.statusCode())
        assertEquals(0, head.body().size)
        assertEquals(png.size.toLong(), head.headers().firstValueAsLong("Content-Length").orElse(-1))
        assertEquals("image/png", head.headers().firstValue("Content-Type").orElse(""))

        assertEquals(200, request("/api/library/artwork/track/local", cookie = admin.cookie).statusCode())
        val sniffedResponse = request("/api/library/artwork/track/sniffed", cookie = admin.cookie)
        assertEquals(200, sniffedResponse.statusCode())
        assertEquals("image/png", sniffedResponse.headers().firstValue("Content-Type").orElse(""))
        error(request("/api/library/artwork/track/outside", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/artwork/track/remote", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/artwork/track/missing", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/artwork/track/huge", cookie = admin.cookie), 404, "not_found")
        if (symlink != null) {
            error(request("/api/library/artwork/track/symlink", cookie = admin.cookie), 404, "not_found")
        }
        error(request("/api/library/artwork/track/unknown", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/artwork/other/data", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/artwork/track/2:1", cookie = admin.cookie), 404, "not_found")

        // Playlist and album own/fallback artwork.
        assertEquals(200, request("/api/library/artwork/playlist/1", cookie = admin.cookie).statusCode())
        assertEquals(200, request("/api/library/artwork/playlist/2", cookie = admin.cookie).statusCode())
        assertEquals(200, request("/api/library/artwork/playlist/3", cookie = admin.cookie).statusCode())
        error(request("/api/library/artwork/playlist/4", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/artwork/playlist/5", cookie = admin.cookie), 404, "not_found")
        assertEquals(200, request("/api/library/artwork/album/alb-data", cookie = admin.cookie).statusCode())
        assertEquals(200, request("/api/library/artwork/album/alb-fallback", cookie = admin.cookie).statusCode())
        assertEquals(200, request("/api/library/artwork/album/alb-local", cookie = admin.cookie).statusCode())
        error(request("/api/library/artwork/album/missing", cookie = admin.cookie), 404, "not_found")

        // Setup gate for artwork and cross-profile 404.
        val before = state.calls(incomplete.profileId)
        error(request("/api/library/artwork/track/data", cookie = incomplete.cookie), 403, "setup_required")
        assertEquals(before, state.calls(incomplete.profileId))
        error(request("/api/library/artwork/track/data", cookie = readyTwo.cookie), 404, "not_found")
        assertEquals(
            200,
            request("/api/library/artwork/track/2:1", cookie = readyTwo.cookie).statusCode(),
        )

        // JSON never exposes raw local art/cover paths or internal identifiers.
        val jsonEndpoints =
            listOf(
                "/api/library/tracks",
                "/api/library/tracks/local",
                "/api/library/playlists",
                "/api/library/playlists/2",
                "/api/library/albums",
                "/api/library/albums/alb-fallback",
                "/api/library/overview",
                "/api/library/search?q=local",
            )
        for (path in jsonEndpoints) {
            val response = request(path, cookie = admin.cookie)
            assertEquals("$path status", 200, response.statusCode())
            val text = String(response.body())
            assertFalse("$path leaks local path", text.contains(inside.absolutePath))
            assertFalse("$path leaks outside path", text.contains(outside.absolutePath))
            assertFalse("$path leaks fileId", text.contains("fileId"))
        }
        outside.delete()
    }

    @Test
    fun telegramArtworkIsAdvertisedFetchedLazilyAndThenServedLocally() {
        val profileRoot = config.profileRoot(1)
        val png = pngBytes(48)
        val image = File(profileRoot, "art/tg.png").apply {
            parentFile.mkdirs()
            writeBytes(png)
        }
        val secondImage = File(profileRoot, "art/tg2.png").apply {
            parentFile.mkdirs()
            writeBytes(png)
        }
        val tg = track("tg", title = "Tg", artist = "Telegram Artist", chatId = 1L)
        val tg2 = track("tg2", title = "Tg2", artist = "Telegram Artist", chatId = 1L)
        val unavailable = track("offline", chatId = 1L, available = false)
        val imported = track("imported", chatId = 0L, messageId = 0L)
        val library =
            state.install(
                1,
                LibraryState(
                    tracks = listOf(tg, tg2, unavailable, imported),
                    playlists = listOf(Playlist(1, "List", listOf("tg"))),
                    albums =
                        listOf(
                            Album(
                                id = "alb",
                                title = "Album",
                                artist = "Telegram Artist",
                                createdAt = 0L,
                                updatedAt = 0L,
                                tracks = listOf("tg"),
                            )
                        ),
                ),
            )
        library.artworkHandler = { trackId ->
            when (trackId) {
                "tg" -> {
                    library.updateArt("tg", image.absolutePath)
                    ArtworkFetchResult.Ready(image.absolutePath)
                }
                "tg2" -> {
                    library.updateArt("tg2", secondImage.absolutePath)
                    ArtworkFetchResult.Ready(secondImage.absolutePath)
                }
                else -> ArtworkFetchResult.NoThumbnail
            }
        }
        val otherLibrary =
            state.install(
                2,
                LibraryState(
                    tracks = listOf(track("other", chatId = 2L)),
                ),
            )
        otherLibrary.artworkHandler = { ArtworkFetchResult.Unavailable }
        val admin = bootstrap()
        markReady(admin.profileId)
        val listener = readyListener(admin, "listener")

        val tracks = json(request("/api/library/tracks", cookie = admin.cookie))
        val items = tracks.getJSONArray("items")
        fun artworkOf(id: String): Any? {
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                if (item.getString("id") == id) return item.opt("artworkUrl")
            }
            error("missing track $id")
        }
        assertEquals("/api/library/artwork/track/tg", artworkOf("tg"))
        assertEquals("/api/library/artwork/track/tg2", artworkOf("tg2"))
        val trackList = json(request("/api/library/tracks", cookie = admin.cookie)).getJSONArray("items")
        for (i in 0 until trackList.length()) {
            val item = trackList.getJSONObject(i)
            if (item.getString("id") in setOf("offline", "imported")) {
                assertTrue(item.isNull("artworkUrl"))
            }
        }
        val playlistDto = json(request("/api/library/playlists", cookie = admin.cookie))
            .getJSONArray("items").getJSONObject(0)
        assertEquals("/api/library/artwork/track/tg", playlistDto.getString("artworkUrl"))
        val albumDto = json(request("/api/library/albums", cookie = admin.cookie))
            .getJSONArray("items").getJSONObject(0)
        assertEquals("/api/library/artwork/track/tg", albumDto.getString("artworkUrl"))
        val artists = json(request("/api/library/artists", cookie = admin.cookie))
            .getJSONArray("items")
        var artistArtwork: String? = null
        for (i in 0 until artists.length()) {
            val artist = artists.getJSONObject(i)
            if (artist.getString("name") == "Telegram Artist") {
                artistArtwork = artist.getString("artworkUrl")
            }
        }
        assertEquals("/api/library/artwork/track/tg", artistArtwork)

        // HEAD only serves the fast path and never triggers a Telegram fetch.
        val headBefore = request("/api/library/artwork/track/tg", method = "HEAD", cookie = admin.cookie)
        assertEquals(404, headBefore.statusCode())
        assertEquals(0, library.prepareCalls.get())

        val first = request("/api/library/artwork/track/tg", cookie = admin.cookie)
        assertEquals(200, first.statusCode())
        assertTrue(first.body().contentEquals(png))
        assertEquals("image/png", first.headers().firstValue("Content-Type").orElse(""))
        assertEquals("private, max-age=300", first.headers().firstValue("Cache-Control").orElse(""))
        assertEquals("nosniff", first.headers().firstValue("X-Content-Type-Options").orElse(""))
        assertEquals(1, library.prepareCalls.get())

        val cached = request("/api/library/artwork/track/tg", cookie = admin.cookie)
        assertEquals(200, cached.statusCode())
        assertTrue(cached.body().contentEquals(png))
        assertEquals(1, library.prepareCalls.get())
        val headCached = request("/api/library/artwork/track/tg", method = "HEAD", cookie = admin.cookie)
        assertEquals(200, headCached.statusCode())
        assertEquals(0, headCached.body().size)
        assertEquals(png.size.toLong(), headCached.headers().firstValueAsLong("Content-Length").orElse(-1))
        assertEquals(1, library.prepareCalls.get())

        // Collection fallback lazily prepares its first eligible blank member track.
        val playlistArt = request("/api/library/artwork/playlist/1", cookie = admin.cookie)
        assertEquals(200, playlistArt.statusCode())
        assertTrue(playlistArt.body().contentEquals(png))
        val detailAfter = json(request("/api/library/tracks/tg", cookie = admin.cookie))
            .getJSONObject("track")
        assertEquals("/api/library/artwork/track/tg", detailAfter.getString("artworkUrl"))

        // Another blank track triggers its own preparation and fallback path.
        val secondHead = request("/api/library/artwork/album/alb", method = "HEAD", cookie = admin.cookie)
        assertEquals(200, secondHead.statusCode())
        val second = request("/api/library/artwork/album/alb", cookie = admin.cookie)
        assertEquals(200, second.statusCode())
        assertTrue(second.body().contentEquals(png))

        // Cross-profile requests only see their own profile library and never prepare other tracks.
        val cross = request("/api/library/artwork/track/other", cookie = admin.cookie)
        error(cross, 404, "not_found")
        assertEquals(0, otherLibrary.prepareCalls.get())
        val otherTracks = json(request("/api/library/tracks", cookie = listener.cookie))
        assertEquals(
            "/api/library/artwork/track/other",
            otherTracks.getJSONArray("items").getJSONObject(0).getString("artworkUrl"),
        )
        val otherArt = request("/api/library/artwork/track/other", cookie = listener.cookie)
        assertEquals(404, otherArt.statusCode())
        assertEquals(1, otherLibrary.prepareCalls.get())

        val plain = createListener(admin, "plain-listener")
        val plainLibrary =
            state.install(plain.profileId, LibraryState(tracks = listOf(track("fake", chatId = plain.profileId))))
        markReady(plain.profileId)
        val plainTracks = json(request("/api/library/tracks", cookie = plain.cookie))
        assertTrue(plainTracks.getJSONArray("items").getJSONObject(0).isNull("artworkUrl"))
        val plainArt = request("/api/library/artwork/track/fake", cookie = plain.cookie)
        error(plainArt, 404, "not_found")
        assertEquals(0, plainLibrary.prepareCalls.get())

        // Auth/setup gates still reject before any artwork preparation.
        val before = library.prepareCalls.get()
        assertEquals(401, request("/api/library/artwork/track/tg2").statusCode())
        val incomplete = createListener(admin, "art-notready")
        error(request("/api/library/artwork/track/tg2", cookie = incomplete.cookie), 403, "setup_required")
        assertEquals(before, library.prepareCalls.get())
    }

    @Test
    fun telegramArtworkNoThumbnailTimeoutAndInvalidPathsReturn404WithoutLeaks() {
        val profileRoot = config.profileRoot(1)
        val outside = File(directory.parentFile, "mlib-art-lazy-outside-${System.nanoTime()}.png").apply {
            writeBytes(pngBytes(32))
        }
        val library =
            state.install(
                1,
                LibraryState(
                    tracks =
                        listOf(
                            track("none", chatId = 1L),
                            track("slow", chatId = 1L),
                            track("broken", chatId = 1L),
                            track("escape", chatId = 1L),
                        )
                ),
            )
        library.artworkHandler = { trackId ->
            when (trackId) {
                "none" -> ArtworkFetchResult.NoThumbnail
                "slow" -> {
                    throw IllegalStateException("timeout at /secret/path/cover.png")
                }
                "broken" -> ArtworkFetchResult.Unavailable
                "escape" -> ArtworkFetchResult.Ready(outside.absolutePath)
                else -> ArtworkFetchResult.Unavailable
            }
        }
        val admin = bootstrap()
        markReady(admin.profileId)

        for (id in listOf("none", "slow", "broken", "escape")) {
            val response = request("/api/library/artwork/track/$id", cookie = admin.cookie)
            val body = String(response.body())
            assertEquals(body, 404, response.statusCode())
            assertTrue(body.contains("not_found"))
            assertFalse(body.contains("secret"))
            assertFalse(body.contains(outside.absolutePath))
            assertFalse(body.contains(profileRoot.absolutePath))
        }
        assertEquals(4, library.prepareCalls.get())
        outside.delete()
    }

    @Test
    fun realLibraryFavoritesAndPlaylistsPersistAcrossRestart() {
        api.stop()
        val realState = RealLibraryHttpState(config)
        api = HttpApi(config, realState)
        api.start()

        val admin = bootstrap()
        markReady(admin.profileId)
        val seeded =
            runBlocking {
                val library = realState.library(1)
                library.reload()
                library.source(ChatChoice(10L, "Archive", canPost = true, groupOrChannel = true), true)
                library.upsert(
                    listOf(
                        track(
                            id = "1:100",
                            title = "One Hundred",
                            artist = "Band",
                            chatId = 10L,
                            messageId = 100L,
                            source = "Archive",
                            date = 1000L,
                        ),
                        track(
                            id = "1:101",
                            title = "One Hundred One",
                            artist = "Band",
                            chatId = 10L,
                            messageId = 101L,
                            source = "Archive",
                            date = 2000L,
                            liked = true,
                        ),
                    ),
                )
                library.reload()
                library.createOrUpdateAlbum(
                    title = "Persisted Album",
                    artist = "Band",
                    tracks = listOf("1:100", "1:101"),
                    year = "2020",
                    coverUrl = "https://example.com/album.jpg",
                    genre = "Rock",
                    isAutoDetected = true,
                )
                library.restoreLikes(listOf("1:101"))
                true
            }
        assertTrue(seeded)

        val before = json(request("/api/library/tracks/1:100", cookie = admin.cookie))
        assertFalse(before.getJSONObject("track").getBoolean("liked"))
        val favorite =
            send("/api/library/tracks/1:100/favorite", "PUT", JSONObject().put("liked", true), admin)
        assertTrue(json(favorite).getBoolean("liked"))
        val favoriteAgain =
            send("/api/library/tracks/1:100/favorite", "PUT", JSONObject().put("liked", true), admin)
        assertTrue(json(favoriteAgain).getBoolean("liked"))

        val created =
            send(
                "/api/library/playlists",
                "POST",
                JSONObject()
                    .put("name", "Persisted List")
                    .put("description", "Before restart")
                    .put("coverUrl", "https://example.com/list.jpg")
                    .put("mixEnabled", true)
                    .put("trackIds", JSONArray().put("1:100").put("1:101")),
                admin,
            )
        assertEquals(String(created.body()), 201, created.statusCode())
        val playlistId = json(created).getJSONObject("playlist").getString("id")
        val patched =
            send(
                "/api/library/playlists/$playlistId",
                "PATCH",
                JSONObject().put("description", "After patch"),
                admin,
            )
        assertEquals(200, patched.statusCode())
        val ordered =
            send(
                "/api/library/playlists/$playlistId/order",
                "PUT",
                JSONObject().put("trackIds", JSONArray().put("1:101").put("1:100")),
                admin,
            )
        assertEquals(200, ordered.statusCode())
        val albumId =
            json(request("/api/library/albums", cookie = admin.cookie))
                .getJSONArray("items")
                .getJSONObject(0)
                .getString("id")

        // Restart API + real libraries against the same profile directories and server.db.
        api.stop()
        realState.close()
        val reopened = RealLibraryHttpState(ServerConfig())
        api = HttpApi(ServerConfig(), reopened)
        api.start()

        val trackAfter = json(request("/api/library/tracks/1:100", cookie = admin.cookie))
        assertTrue(trackAfter.getJSONObject("track").getBoolean("liked"))
        assertEquals(2, json(request("/api/library/tracks?favorite=true", cookie = admin.cookie)).getInt("total"))
        val playlistsAfter = json(request("/api/library/playlists", cookie = admin.cookie))
        val playlistJson = playlistsAfter.getJSONArray("items").getJSONObject(0)
        assertEquals("Persisted List", playlistJson.getString("name"))
        assertEquals("After patch", playlistJson.getString("description"))
        assertEquals("https://example.com/list.jpg", playlistJson.getString("artworkUrl"))
        assertTrue(playlistJson.getBoolean("mixEnabled"))
        assertEquals(2, playlistJson.getInt("trackCount"))
        val detailAfter =
            json(request("/api/library/playlists/$playlistId", cookie = admin.cookie))
        assertEquals(
            "1:101",
            detailAfter.getJSONObject("tracks").getJSONArray("items").getJSONObject(0).getString("id"),
        )
        assertEquals(
            "1:100",
            detailAfter.getJSONObject("tracks").getJSONArray("items").getJSONObject(1).getString("id"),
        )
        val albumAfter = json(request("/api/library/albums/$albumId", cookie = admin.cookie))
        val albumJson = albumAfter.getJSONObject("album")
        assertEquals("Persisted Album", albumJson.getString("title"))
        assertEquals("2020", albumJson.getString("year"))
        assertEquals("https://example.com/album.jpg", albumJson.getString("artworkUrl"))
        assertTrue(albumJson.getBoolean("autoDetected"))

        // Persisted off toggles too.
        val off = send("/api/library/tracks/1:100/favorite", "PUT", JSONObject().put("liked", false), admin)
        assertFalse(json(off).getBoolean("liked"))
        api.stop()
        reopened.close()
        val reopenedAgain = RealLibraryHttpState(ServerConfig())
        api = HttpApi(ServerConfig(), reopenedAgain)
        api.start()
        val trackAfterOff = json(request("/api/library/tracks/1:100", cookie = admin.cookie))
        assertFalse(trackAfterOff.getJSONObject("track").getBoolean("liked"))
        assertEquals(1, json(request("/api/library/tracks?favorite=true", cookie = admin.cookie)).getInt("total"))
        api.stop()
        reopenedAgain.close()
    }

    @Test
    fun deleteTracksRequiresWriteGatesAndValidatesInput() {
        val library = state.install(1, LibraryState(tracks = listOf(track("1:1"), track("1:2"))))
        val admin = bootstrap()
        markReady(admin.profileId)
        val incomplete = createListener(admin, "delete-incomplete")
        val validBody = JSONObject().put("trackIds", JSONArray().put("1:1"))
        val incompleteBefore = state.calls(incomplete.profileId)
        for ((path, body) in listOf(
            "/api/library/tracks" to validBody,
            "/api/library/tracks/1:1" to JSONObject().put("deleteFromTelegram", true),
        )) {
            val bearerOnly =
                request(
                    path,
                    method = "DELETE",
                    body = body.toString(),
                    authorization = "Bearer $streamToken",
                    csrf = "anything",
                )
            error(bearerOnly, 401, "unauthenticated")
            val missingCsrf =
                request(path, method = "DELETE", body = body.toString(), cookie = admin.cookie)
            error(missingCsrf, 403, "csrf_invalid")
            val wrongCsrf =
                request(
                    path,
                    method = "DELETE",
                    body = body.toString(),
                    cookie = admin.cookie,
                    csrf = "wrong",
                )
            error(wrongCsrf, 403, "csrf_invalid")
            val gate =
                request(
                    path,
                    method = "DELETE",
                    body = body.toString(),
                    cookie = incomplete.cookie,
                    csrf = incomplete.csrf,
                )
            error(gate, 403, "setup_required")
        }
        assertEquals(incompleteBefore, state.calls(incomplete.profileId))
        assertEquals(0, library.stateWrites.get())
        assertTrue(library.removalCalls.isEmpty())

        library.removalHandler = { tracks, _ ->
            LibraryRemovalSummary(
                libraryRemoved = tracks.size,
                streamOnlyRemoved = tracks.size,
                removedTrackIds = tracks.map { it.id },
            )
        }
        val invalidBodies =
            listOf(
                JSONObject(),
                JSONObject().put("trackIds", "1:1"),
                JSONObject().put("trackIds", JSONArray()),
                JSONObject().put("trackIds", JSONArray().put(3)),
                JSONObject().put("trackIds", JSONArray().put("   ")),
                JSONObject().put("trackIds", JSONArray().put("1:1").put("1:1")).put("deleteFromTelegram", "yes"),
                JSONObject().put("trackIds", JSONArray().put("1:1")).put("deleteFromTelegram", JSONObject.NULL),
                JSONObject().put("trackIds", JSONArray().apply { for (i in 0..500) put("id-$i") }),
            )
        for (body in invalidBodies) {
            error(send("/api/library/tracks", "DELETE", body, admin), 400, "validation_error")
        }
        error(
            send("/api/library/tracks", "DELETE", JSONObject(), admin),
            400,
            "validation_error",
            "trackIds",
        )
        error(
            send(
                "/api/library/tracks",
                "DELETE",
                JSONObject().put("trackIds", JSONArray().put("1:1")).put("deleteFromTelegram", "yes"),
                admin,
            ),
            400,
            "validation_error",
            "deleteFromTelegram",
        )
        val malformed =
            request(
                "/api/library/tracks",
                method = "DELETE",
                body = "{bad",
                cookie = admin.cookie,
                csrf = admin.csrf,
            )
        error(malformed, 400, "validation_error")
        val wrongType =
            request(
                "/api/library/tracks",
                method = "DELETE",
                body = validBody.toString(),
                cookie = admin.cookie,
                csrf = admin.csrf,
                contentType = "text/plain",
            )
        error(wrongType, 400, "validation_error")
        assertTrue(library.removalCalls.isEmpty())
        assertEquals(2, library.state.tracks.size)

        // Dedupe preserves request order and defaults deleteFromTelegram to false.
        val first =
            send(
                "/api/library/tracks",
                "DELETE",
                JSONObject().put("trackIds", JSONArray().put("1:2").put("1:1").put("1:2")),
                admin,
            )
        assertEquals(String(first.body()), 200, first.statusCode())
        val firstJson = json(first)
        assertEquals(listOf("1:2", "1:1"), library.removalCalls.last().first)
        assertEquals(false, library.removalCalls.last().second)
        assertEquals(2, firstJson.getInt("libraryRemoved"))
        assertEquals(2, firstJson.getInt("streamOnlyRemoved"))
        assertEquals(listOf("1:2", "1:1"), firstJson.getJSONArray("removedTrackIds").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        })
        assertTrue(library.state.tracks.isEmpty())
        assertEquals(0, json(request("/api/library/tracks", cookie = admin.cookie)).getInt("total"))

        // Single endpoint defaults false, accepts an explicit true flag, and no body is valid.
        val singleLibrary =
            state.install(
                1,
                LibraryState(tracks = listOf(track("1:3"), track("1:4"), track("1:5"))),
            )
        singleLibrary.removalHandler = { tracks, _ ->
            LibraryRemovalSummary(
                libraryRemoved = tracks.size,
                streamOnlyRemoved = tracks.size,
                removedTrackIds = tracks.map { it.id },
            )
        }
        val singleTrue =
            send(
                "/api/library/tracks/1:3",
                "DELETE",
                JSONObject().put("deleteFromTelegram", true),
                admin,
            )
        assertEquals(200, singleTrue.statusCode())
        assertEquals(listOf("1:3"), singleLibrary.removalCalls.last().first)
        assertEquals(true, singleLibrary.removalCalls.last().second)
        val singleNoBody =
            request(
                "/api/library/tracks/1:4",
                method = "DELETE",
                cookie = admin.cookie,
                csrf = admin.csrf,
            )
        assertEquals(String(singleNoBody.body()), 200, singleNoBody.statusCode())
        assertEquals(listOf("1:4"), singleLibrary.removalCalls.last().first)
        assertEquals(false, singleLibrary.removalCalls.last().second)
        error(
            send(
                "/api/library/tracks/1:5",
                "DELETE",
                JSONObject().put("deleteFromTelegram", "true"),
                admin,
            ),
            400,
            "validation_error",
            "deleteFromTelegram",
        )

        // Unknown, hidden and cross-profile ids fail 404 before any removal/mutation.
        val protectedLibrary =
            state.install(
                1,
                LibraryState(
                    tracks = listOf(track("1:6"), track("hidden", inLibrary = false)),
                ),
            )
        protectedLibrary.removalHandler = { tracks, _ ->
            LibraryRemovalSummary(removedTrackIds = tracks.map { it.id })
        }
        val listener = readyListener(admin, "delete-listener")
        val listenerLibrary =
            state.install(2, LibraryState(tracks = listOf(track("2:1", chatId = 2))))
        listenerLibrary.removalHandler = { tracks, _ ->
            LibraryRemovalSummary(removedTrackIds = tracks.map { it.id })
        }
        val rejects =
            listOf(
                Triple(
                    "/api/library/tracks",
                    JSONObject().put("trackIds", JSONArray().put("1:6").put("missing")),
                    admin,
                ),
                Triple(
                    "/api/library/tracks",
                    JSONObject().put("trackIds", JSONArray().put("hidden")),
                    admin,
                ),
                Triple(
                    "/api/library/tracks",
                    JSONObject().put("trackIds", JSONArray().put("2:1")),
                    admin,
                ),
                Triple(
                    "/api/library/tracks/1:6",
                    JSONObject().put("deleteFromTelegram", false),
                    listener,
                ),
            )
        for ((path, body, session) in rejects) {
            error(send(path, "DELETE", body, session), 404, "not_found")
        }
        error(
            send("/api/library/tracks/hidden", "DELETE", JSONObject(), admin),
            404,
            "not_found",
        )
        error(
            send("/api/library/tracks/missing", "DELETE", JSONObject(), admin),
            404,
            "not_found",
        )
        assertTrue(protectedLibrary.removalCalls.isEmpty())
        assertTrue(listenerLibrary.removalCalls.isEmpty())
        assertEquals(0, protectedLibrary.stateWrites.get())
        assertEquals(listOf("1:6", "hidden"), protectedLibrary.state.tracks.map { it.id })
    }

    @Test
    fun deleteTracksAcceptsPartialFailureAndRejectsReadOnlyAccess() {
        val library =
            state.install(
                1,
                LibraryState(
                    tracks = listOf(track("1:1", title = "One"), track("1:2", title = "Two"), track("1:3", title = "Three")),
                ),
            )
        library.removalHandler = { _, _ ->
            LibraryRemovalSummary(
                libraryRemoved = 1,
                importedDeleted = 0,
                copiesRemoved = 1,
                streamOnlyRemoved = 0,
                telegramMessagesDeleted = 2,
                profileAudioRemoved = 0,
                removedTrackIds = listOf("1:1"),
                failed =
                    listOf(
                        LibraryRemovalFailure(
                            trackIds = listOf("1:2"),
                            titles = listOf("Two"),
                            reason = LocalRemovalReason.TELEGRAM_PERMISSION,
                            message = "Telegram denied message deletion",
                        )
                    ),
                skipped =
                    listOf(
                        LibraryRemovalSkip(
                            trackIds = listOf("1:3"),
                            titles = listOf("Three"),
                            reason = LocalRemovalReason.STREAM_ONLY,
                            message = "Stream-only track",
                        )
                    ),
            )
        }
        val admin = bootstrap()
        markReady(admin.profileId)
        val response =
            send(
                "/api/library/tracks",
                "DELETE",
                JSONObject().put("trackIds", JSONArray().put("1:1").put("1:2").put("1:3")),
                admin,
            )
        assertEquals(String(response.body()), 200, response.statusCode())
        val payload = json(response)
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
            payload.keySet(),
        )
        assertEquals(1, payload.getInt("libraryRemoved"))
        assertEquals(0, payload.getInt("importedDeleted"))
        assertEquals(1, payload.getInt("copiesRemoved"))
        assertEquals(0, payload.getInt("streamOnlyRemoved"))
        assertEquals(2, payload.getInt("telegramMessagesDeleted"))
        assertEquals(0, payload.getInt("profileAudioRemoved"))
        assertEquals("1:1", payload.getJSONArray("removedTrackIds").getString(0))
        val failed = payload.getJSONArray("failed").getJSONObject(0)
        assertEquals("1:2", failed.getJSONArray("trackIds").getString(0))
        assertEquals("Two", failed.getJSONArray("titles").getString(0))
        assertEquals(LocalRemovalReason.TELEGRAM_PERMISSION, failed.getString("reason"))
        assertEquals("Telegram denied message deletion", failed.getString("message"))
        val skipped = payload.getJSONArray("skipped").getJSONObject(0)
        assertEquals("1:3", skipped.getJSONArray("trackIds").getString(0))
        assertEquals(LocalRemovalReason.STREAM_ONLY, skipped.getString("reason"))
        assertEquals(listOf("1:2", "1:3"), library.state.tracks.map { it.id })
        assertEquals(2, json(request("/api/library/tracks", cookie = admin.cookie)).getInt("total"))

        val readOnly = state.install(1, LibraryState(tracks = listOf(track("1:9"))))
        error(
            send(
                "/api/library/tracks",
                "DELETE",
                JSONObject().put("trackIds", JSONArray().put("1:9")),
                admin,
            ),
            503,
            "runtime_unavailable",
        )
        error(
            send("/api/library/tracks/1:9", "DELETE", JSONObject(), admin),
            503,
            "runtime_unavailable",
        )
        assertEquals(0, readOnly.stateWrites.get())
        assertEquals(listOf("1:9"), readOnly.state.tracks.map { it.id })
    }

    @Test
    fun deleteTracksPersistsThroughRealLibraryWithTombstones() {
        api.stop()
        val realState = RealLibraryHttpState(config)
        api = HttpApi(config, realState)
        api.start()
        val admin = bootstrap()
        markReady(admin.profileId)
        val seeded =
            runBlocking {
                val library = realState.library(1)
                library.reload()
                library.source(ChatChoice(10L, "Archive", canPost = true, groupOrChannel = true), true)
                library.upsert(
                    listOf(
                        track(
                            id = "1:100",
                            title = "One Hundred",
                            artist = "Band",
                            chatId = 10L,
                            messageId = 100L,
                            source = "Archive",
                            date = 1000L,
                            liked = true,
                        ),
                        track(
                            id = "1:101",
                            title = "One Hundred One",
                            artist = "Band",
                            chatId = 10L,
                            messageId = 101L,
                            source = "Archive",
                            date = 2000L,
                        ),
                    ),
                )
                library.reload()
                library.createOrUpdateAlbum(
                    title = "Persisted Album",
                    artist = "Band",
                    tracks = listOf("1:100", "1:101"),
                    year = "2020",
                )
                library.restoreLikes(listOf("1:100"))
                true
            }
        assertTrue(seeded)
        val created =
            send(
                "/api/library/playlists",
                "POST",
                JSONObject()
                    .put("name", "Removal List")
                    .put("trackIds", JSONArray().put("1:100").put("1:101")),
                admin,
            )
        assertEquals(201, created.statusCode())
        val playlistId = json(created).getJSONObject("playlist").getString("id")

        val single =
            request(
                "/api/library/tracks/1:100",
                method = "DELETE",
                cookie = admin.cookie,
                csrf = admin.csrf,
            )
        assertEquals(String(single.body()), 200, single.statusCode())
        val singleJson = json(single)
        assertEquals(1, singleJson.getInt("libraryRemoved"))
        assertEquals(0, singleJson.getInt("telegramMessagesDeleted"))
        assertEquals("1:100", singleJson.getJSONArray("removedTrackIds").getString(0))
        error(request("/api/library/tracks/1:100", cookie = admin.cookie), 404, "not_found")

        val bulk =
            send(
                "/api/library/tracks",
                "DELETE",
                JSONObject()
                    .put("trackIds", JSONArray().put("1:101"))
                    .put("deleteFromTelegram", false),
                admin,
            )
        assertEquals(200, bulk.statusCode())
        val bulkJson = json(bulk)
        assertEquals(1, bulkJson.getInt("libraryRemoved"))
        assertEquals(listOf("1:101"), bulkJson.getJSONArray("removedTrackIds").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        })
        assertEquals(0, json(request("/api/library/tracks", cookie = admin.cookie)).getInt("total"))
        val playlistAfter = json(request("/api/library/playlists/$playlistId", cookie = admin.cookie))
        assertEquals(0, playlistAfter.getJSONObject("tracks").getInt("total"))

        // Tombstones win over a later rescan/upsert of the same Telegram row.
        runBlocking {
            val library = realState.library(1)
            library.upsert(
                listOf(
                    track(
                        id = "1:100",
                        title = "One Hundred",
                        artist = "Band",
                        chatId = 10L,
                        messageId = 100L,
                        source = "Archive",
                        date = 1000L,
                    ),
                ),
            )
            library.reload()
        }
        error(request("/api/library/tracks/1:100", cookie = admin.cookie), 404, "not_found")

        api.stop()
        realState.close()
        val reopened = RealLibraryHttpState(ServerConfig())
        api = HttpApi(ServerConfig(), reopened)
        api.start()
        error(request("/api/library/tracks/1:100", cookie = admin.cookie), 404, "not_found")
        error(request("/api/library/tracks/1:101", cookie = admin.cookie), 404, "not_found")
        api.stop()
        reopened.close()
    }
}
