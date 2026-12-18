package app.spotygram

import java.io.File
import java.time.Instant
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Profile-scoped library operations exposed by the server runtime state. Real
 * implementations wrap the profile's shared [Library]; tests may provide distinct
 * in-memory or real libraries per profile.
 */
sealed interface ArtworkFetchResult {
    data class Ready(val path: String) : ArtworkFetchResult
    data object NoThumbnail : ArtworkFetchResult
    data object Unavailable : ArtworkFetchResult
}

interface ServerLibraryAccess {
    val state: LibraryState

    /** True only when this access is backed by a real runtime able to fetch Telegram thumbnails. */
    val telegramArtworkCapable: Boolean get() = false

    fun telegramArtworkAvailable(track: Track): Boolean =
        ServerLibrary.telegramArtworkAvailable(track, telegramArtworkCapable)

    suspend fun prepareTrackArtwork(trackId: String): ArtworkFetchResult =
        ArtworkFetchResult.Unavailable

    suspend fun setFavorite(track: Track, liked: Boolean)

    /**
     * Full library removal callback. Real runtimes delegate to
     * `SpotygramApp.removeLibraryTracks(tracks, deleteFromTelegram)`; read-only
     * adapters and legacy fakes fall back to 503 runtime_unavailable.
     */
    suspend fun removeTracks(
        tracks: List<Track>,
        deleteFromTelegram: Boolean,
    ): LibraryRemovalSummary =
        throw ApiError(503, "runtime_unavailable", "Profile runtime is unavailable.")

    suspend fun removeLibraryTracks(
        tracks: List<Track>,
        deleteFromTelegram: Boolean,
    ): LibraryRemovalSummary = removeTracks(tracks, deleteFromTelegram)

    suspend fun createPlaylist(
        name: String,
        tracks: List<String> = emptyList(),
        description: String = "",
        coverUrl: String = "",
        mixEnabled: Boolean = false,
    ): Long

    suspend fun renamePlaylist(id: Long, name: String)
    suspend fun updatePlaylistMetadata(id: Long, description: String, coverUrl: String)
    suspend fun setPlaylistMixEnabled(id: Long, enabled: Boolean)
    suspend fun deletePlaylist(id: Long)
    suspend fun addToPlaylist(id: Long, tracks: List<String>)
    suspend fun removeFromPlaylist(id: Long, tracks: List<String>)
    suspend fun reorderPlaylist(id: Long, order: List<String>)
    suspend fun updateAlbumMetadata(
        id: String,
        title: String,
        artist: String,
        year: String = "",
        coverUrl: String = "",
        genre: String = "",
    )
}

internal class RealServerLibraryAccess(
    private val library: Library,
    private val prepareArtwork: (suspend (String) -> ArtworkFetchResult)? = null,
    private val removeHandler: (suspend (List<Track>, Boolean) -> LibraryRemovalSummary)? = null,
) : ServerLibraryAccess {
    override val state: LibraryState
        get() = library.state.value

    override val telegramArtworkCapable: Boolean
        get() = prepareArtwork != null

    override suspend fun prepareTrackArtwork(trackId: String): ArtworkFetchResult =
        prepareArtwork?.invoke(trackId) ?: ArtworkFetchResult.Unavailable

    override suspend fun removeTracks(
        tracks: List<Track>,
        deleteFromTelegram: Boolean,
    ): LibraryRemovalSummary = removeLibraryTracks(tracks, deleteFromTelegram)

    override suspend fun removeLibraryTracks(
        tracks: List<Track>,
        deleteFromTelegram: Boolean,
    ): LibraryRemovalSummary {
        removeHandler?.let { return it(tracks, deleteFromTelegram) }
        if (deleteFromTelegram) {
            throw ApiError(503, "runtime_unavailable", "Profile runtime is unavailable.")
        }
        return library.removeLibraryBatch(tracks, reloadAfter = true)
    }

    override suspend fun setFavorite(track: Track, liked: Boolean) {
        if (liked) {
            if (!track.liked) library.restoreLikes(listOf(track.id))
        } else if (track.liked) {
            library.like(track, sameFile = false)
        }
    }

    override suspend fun createPlaylist(
        name: String,
        tracks: List<String>,
        description: String,
        coverUrl: String,
        mixEnabled: Boolean,
    ): Long = library.createPlaylist(name, tracks, description, coverUrl, mixEnabled)

    override suspend fun renamePlaylist(id: Long, name: String) = library.renamePlaylist(id, name)

    override suspend fun updatePlaylistMetadata(id: Long, description: String, coverUrl: String) =
        library.updatePlaylistMetadata(id, description, coverUrl)

    override suspend fun setPlaylistMixEnabled(id: Long, enabled: Boolean) =
        library.setPlaylistMixEnabled(id, enabled)

    override suspend fun deletePlaylist(id: Long) = library.deletePlaylist(id)

    override suspend fun addToPlaylist(id: Long, tracks: List<String>) =
        library.addToPlaylist(id, tracks)

    override suspend fun removeFromPlaylist(id: Long, tracks: List<String>) =
        library.removeFromPlaylist(id, tracks)

    override suspend fun reorderPlaylist(id: Long, order: List<String>) =
        library.reorderPlaylist(id, order)

    override suspend fun updateAlbumMetadata(
        id: String,
        title: String,
        artist: String,
        year: String,
        coverUrl: String,
        genre: String,
    ) = library.updateAlbumMetadata(id, title, artist, year, coverUrl, genre)
}

/** Default fallback for legacy fakes: reads profile tracks and rejects mutations without a runtime. */
internal class ReadOnlyServerLibraryAccess(override val state: LibraryState) : ServerLibraryAccess {
    private fun unavailable(): Nothing =
        throw ApiError(503, "runtime_unavailable", "Profile runtime is unavailable.")

    override suspend fun setFavorite(track: Track, liked: Boolean) = unavailable()
    override suspend fun createPlaylist(
        name: String,
        tracks: List<String>,
        description: String,
        coverUrl: String,
        mixEnabled: Boolean,
    ): Long = unavailable()
    override suspend fun renamePlaylist(id: Long, name: String) = unavailable()
    override suspend fun updatePlaylistMetadata(id: Long, description: String, coverUrl: String) =
        unavailable()
    override suspend fun setPlaylistMixEnabled(id: Long, enabled: Boolean) = unavailable()
    override suspend fun deletePlaylist(id: Long) = unavailable()
    override suspend fun addToPlaylist(id: Long, tracks: List<String>) = unavailable()
    override suspend fun removeFromPlaylist(id: Long, tracks: List<String>) = unavailable()
    override suspend fun reorderPlaylist(id: Long, order: List<String>) = unavailable()
    override suspend fun updateAlbumMetadata(
        id: String,
        title: String,
        artist: String,
        year: String,
        coverUrl: String,
        genre: String,
    ) = unavailable()
}

data class ArtworkPayload(val bytes: ByteArray, val contentType: String)

/**
 * Pure library query/DTO/search/filter/sort/paging helpers over [LibraryState].
 * All validation, ordering, filtering and grouping for the W4 API happen here so
 * the HTTP layer stays a thin translation of the pinned contract.
 */
object ServerLibrary {
    const val DEFAULT_LIMIT = 50
    const val MAX_LIMIT = 200
    const val SEARCH_DEFAULT_LIMIT = 20
    const val SEARCH_MAX_LIMIT = 50
    const val SEARCH_CAP = 20
    const val ARTWORK_MAX_BYTES = 2 * 1024 * 1024
    const val MAX_PLAYLIST_NAME = 80
    const val MAX_DESCRIPTION = 512
    const val MAX_COVER_URL = 40_000
    const val MAX_REMOVAL_TRACK_IDS = 500

    private val IMAGE_MIME = Regex("^image/[a-z0-9.+-]+$")
    private val DATA_IMAGE_URI = Regex("^data:image/[a-z0-9.+-]+;base64,.+$", RegexOption.IGNORE_CASE)
    private val WINDOWS_ABSOLUTE = Regex("^[A-Za-z]:[\\\\/].*")

    data class Paging(val limit: Int, val offset: Int)

    fun telegramArtworkAvailable(track: Track, telegramArtworkCapable: Boolean): Boolean =
        telegramArtworkCapable &&
            !track.imported &&
            track.available &&
            (track.chatId != 0L || track.profileUserId != 0L)

    fun encodeId(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

    fun decodeId(value: String): String? {
        if (value.isEmpty()) return ""
        val remainder = value.length % 4
        val padded = if (remainder == 0) value else value + "=".repeat(4 - remainder)
        return runCatching {
                String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
            }
            .getOrNull()
    }

    fun isoTime(millis: Long): String = Instant.ofEpochMilli(millis).toString()

    internal fun notFound(message: String): ApiError = ApiError(404, "not_found", message)

    internal fun validationError(field: String?, message: String): ApiError =
        ApiError(400, "validation_error", message, field = field)

    fun libraryTracks(state: LibraryState): List<Track> =
        state.tracks.filter { it.inLibrary }

    fun libraryTrack(state: LibraryState, id: String): Track? =
        state.byId[id]?.takeIf { it.inLibrary }

    fun requireTrack(state: LibraryState, id: String): Track =
        libraryTrack(state, id) ?: throw notFound("Track not found.")

    fun requirePlaylist(state: LibraryState, id: Long): Playlist =
        state.playlists.firstOrNull { it.id == id } ?: throw notFound("Playlist not found.")

    fun requireAlbum(state: LibraryState, id: String): Album =
        state.albums.firstOrNull { it.id == id } ?: throw notFound("Album not found.")

    // ---- validation --------------------------------------------------------

    fun parseName(value: Any?): String {
        if (value !is String) {
            throw validationError("name", "Field 'name' is required.")
        }
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_PLAYLIST_NAME) {
            throw validationError("name", "Field 'name' must be 1..$MAX_PLAYLIST_NAME characters.")
        }
        return trimmed
    }

    fun parseDescription(value: Any?): String {
        if (value == null || value == JSONObject.NULL) return ""
        if (value !is String) {
            throw validationError("description", "Field 'description' must be a string.")
        }
        val trimmed = value.trim()
        if (trimmed.length > MAX_DESCRIPTION) {
            throw validationError(
                "description",
                "Field 'description' must be at most $MAX_DESCRIPTION characters.",
            )
        }
        return trimmed
    }

    fun parseCoverUrl(value: Any?): String {
        if (value == null || value == JSONObject.NULL) return ""
        if (value !is String) {
            throw validationError("coverUrl", "Field 'coverUrl' must be a string or null.")
        }
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length > MAX_COVER_URL) {
            throw validationError(
                "coverUrl",
                "Field 'coverUrl' must be at most $MAX_COVER_URL characters.",
            )
        }
        if (
            !trimmed.startsWith("https://", ignoreCase = true) &&
                !DATA_IMAGE_URI.matches(trimmed)
        ) {
            throw validationError(
                "coverUrl",
                "Field 'coverUrl' must be an https:// URL, a base64 data:image/ URI or empty.",
            )
        }
        return trimmed
    }

    fun parseBoolean(value: Any?, field: String): Boolean {
        if (value !is Boolean) {
            throw validationError(field, "Field '$field' must be a boolean.")
        }
        return value
    }

    fun parseRequiredBoolean(body: JSONObject, field: String): Boolean =
        parseBoolean(body.opt(field), field)

    fun parseTrackIds(value: Any?): List<String> {
        if (value !is JSONArray) {
            throw validationError("trackIds", "Field 'trackIds' must be an array of strings.")
        }
        val ids = ArrayList<String>(value.length())
        for (index in 0 until value.length()) {
            val item = value.opt(index)
            if (item !is String) {
                throw validationError("trackIds", "Field 'trackIds' must contain only strings.")
            }
            ids += item
        }
        return ids
    }

    fun parseRemovalTrackIds(value: Any?): List<String> {
        if (value !is JSONArray) {
            throw validationError("trackIds", "Field 'trackIds' must be a non-empty array of strings.")
        }
        if (value.length() == 0) {
            throw validationError("trackIds", "Field 'trackIds' must be a non-empty array of strings.")
        }
        if (value.length() > MAX_REMOVAL_TRACK_IDS) {
            throw validationError(
                "trackIds",
                "Field 'trackIds' must contain at most $MAX_REMOVAL_TRACK_IDS track ids.",
            )
        }
        val unique = LinkedHashSet<String>(value.length())
        for (index in 0 until value.length()) {
            val item = value.opt(index)
            if (item !is String) {
                throw validationError("trackIds", "Field 'trackIds' must contain only strings.")
            }
            if (item.isBlank()) {
                throw validationError("trackIds", "Field 'trackIds' must contain only non-empty strings.")
            }
            unique += item
        }
        return unique.toList()
    }

    fun parseNonBlankString(value: Any?, field: String): String {
        if (value !is String) {
            throw validationError(field, "Field '$field' must be a non-empty string.")
        }
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            throw validationError(field, "Field '$field' must not be blank.")
        }
        return trimmed
    }

    fun parseStringOrEmpty(value: Any?, field: String): String {
        if (value == null || value == JSONObject.NULL) return ""
        if (value !is String) {
            throw validationError(field, "Field '$field' must be a string.")
        }
        return value.trim()
    }

    // ---- query/paging parsing ---------------------------------------------

    fun parsePaging(params: Map<String, String>): Paging {
        val limit =
            if (params.containsKey("limit")) {
                val raw = params["limit"].orEmpty()
                val parsed = raw.toIntOrNull()
                    ?: throw validationError("limit", "Field 'limit' must be an integer.")
                if (parsed !in 1..MAX_LIMIT) {
                    throw validationError("limit", "Field 'limit' must be between 1 and $MAX_LIMIT.")
                }
                parsed
            } else {
                DEFAULT_LIMIT
            }
        val offset =
            if (params.containsKey("offset")) {
                val raw = params["offset"].orEmpty()
                val parsed = raw.toIntOrNull()
                    ?: throw validationError("offset", "Field 'offset' must be an integer.")
                if (parsed < 0) {
                    throw validationError("offset", "Field 'offset' must be zero or greater.")
                }
                parsed
            } else {
                0
            }
        return Paging(limit, offset)
    }

    private fun parseOrder(params: Map<String, String>, default: SortDirection): SortDirection {
        if (!params.containsKey("order")) return default
        return when (params["order"].orEmpty().trim().lowercase(Locale.ROOT)) {
            "asc" -> SortDirection.ASC
            "desc" -> SortDirection.DESC
            else -> throw validationError("order", "Field 'order' must be 'asc' or 'desc'.")
        }
    }

    private fun parseSort(params: Map<String, String>, allowed: Set<String>, default: String): String {
        if (!params.containsKey("sort")) return default
        val value = params["sort"].orEmpty().trim().lowercase(Locale.ROOT)
        if (value !in allowed) {
            throw validationError("sort", "Unsupported sort field.")
        }
        return value
    }

    private fun parseOptionalBoolean(params: Map<String, String>, field: String): Boolean? {
        if (!params.containsKey(field)) return null
        val raw = params[field].orEmpty().trim()
        if (raw.isEmpty()) return null
        return when (raw.lowercase(Locale.ROOT)) {
            "true" -> true
            "false" -> false
            else -> throw validationError(field, "Field '$field' must be 'true' or 'false'.")
        }
    }

    private fun <T> paged(
        items: List<T>,
        total: Int,
        paging: Paging,
        mapper: (T) -> JSONObject,
    ): JSONObject {
        val from = paging.offset.coerceAtMost(items.size)
        val to = (from + paging.limit).coerceAtMost(items.size)
        val array = JSONArray()
        for (index in from until to) array.put(mapper(items[index]))
        val next = (paging.offset.toLong() + paging.limit.toLong())
            .takeIf { it < total.toLong() }
            ?.toString()
        return JSONObject()
            .put("items", array)
            .put("total", total)
            .put("limit", paging.limit)
            .put("offset", paging.offset)
            .put("nextCursor", next ?: JSONObject.NULL)
    }

    private fun pageOnly(
        items: List<Track>,
        state: LibraryState,
        profileRoot: File?,
        paging: Paging,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject =
        paged(items, items.size, paging) {
            trackDto(it, state, profileRoot, telegramArtworkAvailable)
        }

    // ---- DTOs ---------------------------------------------------------------

    private fun stringArray(values: List<String>): JSONArray {
        val array = JSONArray()
        values.forEach { array.put(it) }
        return array
    }

    private fun removalFailureDto(
        trackIds: List<String>,
        titles: List<String>,
        reason: String,
        message: String,
    ): JSONObject =
        JSONObject()
            .put("trackIds", stringArray(trackIds))
            .put("titles", stringArray(titles))
            .put("reason", reason)
            .put("message", message)

    fun removalSummaryDto(summary: LibraryRemovalSummary): JSONObject {
        val failed = JSONArray()
        summary.failed.forEach {
            failed.put(removalFailureDto(it.trackIds, it.titles, it.reason, it.message))
        }
        val skipped = JSONArray()
        summary.skipped.forEach {
            skipped.put(removalFailureDto(it.trackIds, it.titles, it.reason, it.message))
        }
        return JSONObject()
            .put("libraryRemoved", summary.libraryRemoved)
            .put("importedDeleted", summary.importedDeleted)
            .put("copiesRemoved", summary.copiesRemoved)
            .put("streamOnlyRemoved", summary.streamOnlyRemoved)
            .put("telegramMessagesDeleted", summary.telegramMessagesDeleted)
            .put("profileAudioRemoved", summary.profileAudioRemoved)
            .put("removedTrackIds", stringArray(summary.removedTrackIds))
            .put("failed", failed)
            .put("skipped", skipped)
    }

    fun trackDto(
        track: Track,
        state: LibraryState,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val sourceKey = track.sourceKey
        val artwork = trackArtworkUrl(track, profileRoot, telegramArtworkAvailable)
        return JSONObject()
            .put("id", track.id)
            .put("title", track.title)
            .put("artist", track.artist)
            .put("album", state.albumTitleByTrack[track.id].orEmpty())
            .put("duration", track.duration)
            .put("size", track.size)
            .put("source", track.source)
            .put("sourceId", encodeId(sourceKey).takeIf { sourceKey.isNotBlank() } ?: JSONObject.NULL)
            .put("liked", track.liked)
            .put("local", track.local)
            .put("offline", track.local && !track.temporary)
            .put("available", track.available)
            .put("year", track.year.takeIf { it != 0 }?.toString().orEmpty())
            .put("genre", track.genre)
            .put("artworkUrl", artwork ?: JSONObject.NULL)
    }

    fun playlistDto(
        playlist: Playlist,
        state: LibraryState,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val count = state.playlistCounts[playlist.id] ?: playlist.tracks.count { it in state.byId }
        val artwork =
            collectionArtworkUrl(
                playlist.coverUrl,
                playlist.tracks.mapNotNull(state.byId::get),
                "playlist",
                playlist.id.toString(),
                profileRoot,
                telegramArtworkAvailable,
            )
        return JSONObject()
            .put("id", playlist.id.toString())
            .put("name", playlist.name)
            .put("description", playlist.description)
            .put("artworkUrl", artwork ?: JSONObject.NULL)
            .put("mixEnabled", playlist.mixEnabled)
            .put("trackCount", count)
            .put("createdAt", isoTime(playlist.createdAt))
            .put("updatedAt", isoTime(playlist.updatedAt))
    }

    fun albumDto(
        album: Album,
        state: LibraryState,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val count = state.albumCounts[album.id] ?: album.tracks.count { it in state.byId }
        val artwork = albumArtworkUrl(album, state, profileRoot, telegramArtworkAvailable)
        return JSONObject()
            .put("id", album.id)
            .put("title", album.title)
            .put("artist", album.artist)
            .put("year", album.year)
            .put("genre", album.genre)
            .put("artworkUrl", artwork ?: JSONObject.NULL)
            .put("autoDetected", album.isAutoDetected)
            .put("trackCount", count)
            .put("createdAt", isoTime(album.createdAt))
            .put("updatedAt", isoTime(album.updatedAt))
    }

    private fun albumArtworkUrl(
        album: Album,
        state: LibraryState,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): String? {
        val members = album.tracks.mapNotNull(state.byId::get)
        return collectionArtworkUrl(
            album.coverUrl,
            members,
            "album",
            album.id,
            profileRoot,
            telegramArtworkAvailable,
        )
    }

    fun artistDto(
        artist: ArtistProfile,
        state: LibraryState,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val artwork =
            artist.tracks
                .asSequence()
                .mapNotNull { trackArtworkUrl(it, profileRoot, telegramArtworkAvailable) }
                .firstOrNull()
                ?: artist.albums
                    .asSequence()
                    .mapNotNull { albumArtworkUrl(it, state, profileRoot, telegramArtworkAvailable) }
                    .firstOrNull()
        return JSONObject()
            .put("id", encodeId(artist.key))
            .put("name", artist.name)
            .put("trackCount", artist.tracks.size)
            .put("albumCount", artist.albums.size)
            .put("artworkUrl", artwork ?: JSONObject.NULL)
    }

    fun sourceDto(source: Source, state: LibraryState): JSONObject {
        val count =
            if (source.profile) {
                val profile = state.profiles.firstOrNull { it.id == source.id }
                val snapshot = state.tracks.count { it.profileUserId == source.id }
                profile?.count?.takeIf { it > 0 } ?: snapshot
            } else {
                state.sourceCounts[source.id]
                    ?: state.tracks.count { it.profileUserId == 0L && it.chatId == source.id }
            }
        return JSONObject()
            .put("id", encodeId(source.key))
            .put("title", source.title)
            .put("kind", if (source.profile) "profile" else "chat")
            .put("profile", source.profile)
            .put("trackCount", count)
            .put("indexed", source.complete)
            .put("fullyIndexed", source.fullyIndexed)
    }

    // ---- artwork URLs and resolution --------------------------------------

    private fun artworkEndpoint(kind: String, id: String): String =
        "/api/library/artwork/$kind/$id"

    private fun stripFileScheme(path: String): String? {
        if (!path.startsWith("file://")) return path
        val stripped = path.removePrefix("file://")
        if (stripped.isEmpty()) return null
        return if (stripped.length > 2 && stripped[0] == '/' && stripped[2] == ':') {
            stripped.substring(1)
        } else {
            stripped
        }
    }

    /** Resolves a local artwork path only when it canonically lives strictly inside the profile root. */
    fun localArtFile(rawPath: String, profileRoot: File?): File? {
        if (profileRoot == null) return null
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return null
        val path = stripFileScheme(trimmed) ?: return null
        if (!(path.startsWith("/") || path.startsWith("\\\\") || WINDOWS_ABSOLUTE.matches(path))) {
            return null
        }
        val file = File(path)
        if (!file.isAbsolute) return null
        val confined = MediaPaths.confinedToRoot(profileRoot, path) ?: return null
        if (!confined.isFile) return null
        val length = confined.length()
        if (length <= 0 || length > ARTWORK_MAX_BYTES) return null
        return confined
    }

    private fun isRemoteArt(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)

    private fun isDataImage(value: String): Boolean =
        value.startsWith("data:image/", ignoreCase = true)

    private fun trackArtworkUrl(
        track: Track,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): String? {
        val art = track.art.trim()
        if (art.isEmpty()) {
            return if (telegramArtworkAvailable(track)) artworkEndpoint("track", track.id)
            else null
        }
        return when {
            isRemoteArt(art) -> art
            isDataImage(art) -> artworkEndpoint("track", track.id)
            localArtFile(art, profileRoot) != null -> artworkEndpoint("track", track.id)
            else -> null
        }
    }

    private fun collectionArtworkUrl(
        ownCover: String,
        fallbackTracks: List<Track>,
        kind: String,
        id: String,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): String? {
        val cover = ownCover.trim()
        if (cover.isNotEmpty()) {
            return when {
                cover.startsWith("https://", ignoreCase = true) -> cover
                cover.startsWith("http://", ignoreCase = true) -> null
                isDataImage(cover) -> artworkEndpoint(kind, id)
                localArtFile(cover, profileRoot) != null -> artworkEndpoint(kind, id)
                else -> null
            }
        }
        return fallbackTracks.firstNotNullOfOrNull {
            trackArtworkUrl(it, profileRoot, telegramArtworkAvailable)
        }
    }

    /**
     * Returns the member track that a blank-artwork GET may lazily fetch, mirroring the
     * DTO fallback order (existing artwork first, then an eligible blank Telegram track).
     */
    fun telegramArtworkTarget(
        state: LibraryState,
        profileRoot: File?,
        kind: String,
        id: String,
        telegramArtworkAvailable: (Track) -> Boolean,
    ): String? {
        val fallbackTrack =
            when (kind) {
                "track" -> libraryTrack(state, id)
                "playlist" -> {
                    val playlist =
                        id.toLongOrNull()?.let { target ->
                            state.playlists.firstOrNull { it.id == target }
                        } ?: return null
                    if (playlist.coverUrl.trim().isNotEmpty()) return null
                    playlist.tracks
                        .asSequence()
                        .mapNotNull(state.byId::get)
                        .firstOrNull {
                            trackArtworkUrl(it, profileRoot, telegramArtworkAvailable) != null
                        }
                }
                "album" -> {
                    val album = state.albums.firstOrNull { it.id == id } ?: return null
                    if (album.coverUrl.trim().isNotEmpty()) return null
                    album.tracks
                        .asSequence()
                        .mapNotNull(state.byId::get)
                        .firstOrNull {
                            trackArtworkUrl(it, profileRoot, telegramArtworkAvailable) != null
                        }
                }
                else -> return null
            } ?: return null
        if (fallbackTrack.art.trim().isNotEmpty()) return null
        return if (telegramArtworkAvailable(fallbackTrack)) fallbackTrack.id else null
    }

    fun resolveArtworkPath(rawPath: String, profileRoot: File?): ArtworkPayload? =
        decodeArtwork(rawPath, profileRoot)

    private fun effectiveCollectionArt(
        ownCover: String,
        memberIds: List<String>,
        state: LibraryState,
    ): String {
        val cover = ownCover.trim()
        if (cover.isNotEmpty()) return cover
        return memberIds.asSequence()
            .mapNotNull(state.byId::get)
            .map { it.art.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
    }

    fun resolveArtwork(
        state: LibraryState,
        profileRoot: File?,
        kind: String,
        id: String,
    ): ArtworkPayload {
        val raw =
            when (kind) {
                "track" -> {
                    val track = libraryTrack(state, id) ?: throw notFound("Artwork not found.")
                    track.art
                }
                "playlist" -> {
                    val playlistId = id.toLongOrNull()
                    val playlist =
                        playlistId?.let { target ->
                            state.playlists.firstOrNull { it.id == target }
                        } ?: throw notFound("Artwork not found.")
                    effectiveCollectionArt(playlist.coverUrl, playlist.tracks, state)
                }
                "album" -> {
                    val album =
                        state.albums.firstOrNull { it.id == id }
                            ?: throw notFound("Artwork not found.")
                    effectiveCollectionArt(album.coverUrl, album.tracks, state)
                }
                else -> throw notFound("Artwork not found.")
            }
        return decodeArtwork(raw, profileRoot) ?: throw notFound("Artwork not found.")
    }

    private fun decodeArtwork(raw: String, profileRoot: File?): ArtworkPayload? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        if (isRemoteArt(value)) return null
        if (isDataImage(value)) {
            val declared = dataUriMime(value)
            val bytes = AutoLibrary.decodeDataUri(value, ARTWORK_MAX_BYTES) ?: return null
            val type = sniffImageType(bytes) ?: declared ?: return null
            return ArtworkPayload(bytes, type)
        }
        val file = localArtFile(value, profileRoot) ?: return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > ARTWORK_MAX_BYTES) return null
        val type = sniffImageType(bytes) ?: imageTypeFromExtension(file.extension) ?: return null
        return ArtworkPayload(bytes, type)
    }

    private fun dataUriMime(uri: String): String? {
        if (!uri.startsWith("data:", ignoreCase = true)) return null
        val comma = uri.indexOf(',')
        if (comma <= 5) return null
        val header = uri.substring(5, comma)
        val mime = header.substringBefore(';').trim().lowercase(Locale.ROOT)
        return mime.takeIf { IMAGE_MIME.matches(it) }
    }

    private fun sniffImageType(bytes: ByteArray): String? {
        fun startsWith(vararg expected: Int): Boolean =
            bytes.size >= expected.size &&
                expected.indices.all { index -> bytes[index].toInt() and 0xFF == expected[index] }

        fun ascii(offset: Int, value: String): Boolean =
            bytes.size >= offset + value.length &&
                value.indices.all { index ->
                    (bytes[offset + index].toInt() and 0xFF) == value[index].code
                }

        return when {
            startsWith(0xFF, 0xD8, 0xFF) -> "image/jpeg"
            startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
            ascii(0, "GIF87a") || ascii(0, "GIF89a") -> "image/gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "image/webp"
            startsWith(0x42, 0x4D) -> "image/bmp"
            startsWith(0x00, 0x00, 0x01, 0x00) -> "image/x-icon"
            startsWith(0x00, 0x00, 0x02, 0x00) -> "image/x-icon"
            ascii(4, "ftyp") -> {
                val brand =
                    if (bytes.size >= 12) String(bytes, 8, 4, Charsets.US_ASCII) else ""
                when (brand) {
                    "avif", "avis" -> "image/avif"
                    "heic", "heix", "hevc", "hevx", "mif1", "msf1" -> "image/heic"
                    else -> null
                }
            }
            run {
                val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart()
                head.startsWith("<svg", ignoreCase = true) ||
                    (head.startsWith("<?xml", ignoreCase = true) &&
                        head.contains("<svg", ignoreCase = true))
            } -> "image/svg+xml"
            else -> null
        }
    }

    private fun imageTypeFromExtension(extension: String): String? =
        when (extension.lowercase(Locale.ROOT)) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "ico" -> "image/x-icon"
            "avif" -> "image/avif"
            "heic", "heif" -> "image/heic"
            "svg" -> "image/svg+xml"
            "tif", "tiff" -> "image/tiff"
            else -> null
        }

    // ---- list/detail/search ------------------------------------------------

    fun overview(
        state: LibraryState,
        profileId: Long,
        profileName: String,
        profileRoot: File?,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val tracks = libraryTracks(state)
        val recent =
            LibrarySort.tracks(tracks, SortSpec(SortField.DATE_ADDED, SortDirection.DESC))
                .take(24)
        val playlistCounts = playlistCounts(state)
        val playlists =
            LibrarySort.playlists(
                    state.playlists,
                    SortSpec(SortField.TITLE, SortDirection.ASC),
                    playlistCounts,
                )
                .take(12)
        val albumCounts = albumCounts(state)
        val albums =
            LibrarySort.albums(
                    state.visibleAlbums,
                    SortSpec(SortField.ARTIST, SortDirection.ASC),
                    albumCounts,
                )
                .take(12)
        val artists = ArtistCatalog.entries(state)
        val sources = sortedSources(state)

        val recentArray = JSONArray()
        recent.forEach {
            recentArray.put(trackDto(it, state, profileRoot, telegramArtworkAvailable))
        }
        val playlistArray = JSONArray()
        playlists.forEach {
            playlistArray.put(playlistDto(it, state, profileRoot, telegramArtworkAvailable))
        }
        val albumArray = JSONArray()
        albums.forEach {
            albumArray.put(albumDto(it, state, profileRoot, telegramArtworkAvailable))
        }
        val sourceArray = JSONArray()
        sources.forEach { sourceArray.put(sourceDto(it, state)) }

        return JSONObject()
            .put(
                "profile",
                JSONObject().put("id", profileId.toString()).put("name", profileName),
            )
            .put(
                "counts",
                JSONObject()
                    .put("tracks", tracks.size)
                    .put("favorites", tracks.count { it.liked })
                    .put("playlists", state.playlists.size)
                    .put("albums", state.visibleAlbums.size)
                    .put("artists", artists.size)
                    .put("sources", state.allSources.size),
            )
            .put("recent", recentArray)
            .put("playlists", playlistArray)
            .put("albums", albumArray)
            .put("sources", sourceArray)
    }

    fun tracks(
        state: LibraryState,
        profileRoot: File?,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val paging = parsePaging(params)
        val sort = parseSort(params, TRACK_SORTS, "date")
        val order =
            parseOrder(
                params,
                if (sort == "date") SortDirection.DESC else SortDirection.ASC,
            )
        val query = params["q"].orEmpty().trim()
        val sourceKey = parseSourceFilter(params["source"])
        val favorite = parseOptionalBoolean(params, "favorite")
        val offline = parseOptionalBoolean(params, "offline")
        val albumId = params["album"].orEmpty().trim().takeIf { it.isNotEmpty() }
        val artistFilter = params["artist"].orEmpty().trim().takeIf { it.isNotEmpty() }

        val filtered =
            libraryTracks(state)
                .asSequence()
                .filter { track ->
                    if (query.isNotEmpty()) {
                        val album = state.albumTitleByTrack[track.id].orEmpty()
                        if (
                            !track.title.contains(query, ignoreCase = true) &&
                                !track.artist.contains(query, ignoreCase = true) &&
                                !album.contains(query, ignoreCase = true)
                        ) {
                            return@filter false
                        }
                    }
                    if (sourceKey != null && track.sourceKey != sourceKey) return@filter false
                    if (favorite != null && track.liked != favorite) return@filter false
                    if (offline != null) {
                        val isOffline = track.local && !track.temporary
                        if (isOffline != offline) return@filter false
                    }
                    if (albumId != null && state.albumIdByTrack[track.id] != albumId) {
                        return@filter false
                    }
                    if (artistFilter != null && !artistMatches(track, artistFilter)) {
                        return@filter false
                    }
                    true
                }
                .toList()
        val sorted = sortTracks(filtered, state, sort, order)
        return paged(sorted, sorted.size, paging) {
            trackDto(it, state, profileRoot, telegramArtworkAvailable)
        }
    }

    private fun parseSourceFilter(raw: String?): String? {
        if (raw == null || raw.isEmpty()) return null
        val decoded = decodeId(raw)
            ?: throw validationError("source", "Field 'source' must be a source id.")
        if (!decoded.startsWith("chat:") && !decoded.startsWith("profile:")) {
            throw validationError("source", "Field 'source' must be a source id.")
        }
        return decoded
    }

    private fun artistMatches(track: Track, filter: String): Boolean {
        val artist = ArtistCatalog.normalize(track.artist)
        if (artist == ArtistCatalog.normalize(filter)) return true
        val decoded = decodeId(filter)?.takeIf { it.isNotEmpty() } ?: return false
        return artist == ArtistCatalog.normalize(decoded)
    }

    private val TRACK_SORTS = setOf("date", "title", "artist", "album", "duration", "year", "source")

    private fun sortTracks(
        items: List<Track>,
        state: LibraryState,
        sort: String,
        order: SortDirection,
    ): List<Track> {
        val spec =
            when (sort) {
                "date" -> SortSpec(SortField.DATE_ADDED, order)
                "title" -> SortSpec(SortField.TITLE, order)
                "artist" -> SortSpec(SortField.ARTIST, order)
                "album" -> SortSpec(SortField.ALBUM, order)
                "duration" -> SortSpec(SortField.DURATION, order)
                "source" -> SortSpec(SortField.SOURCE, order)
                "year" -> {
                    val tie =
                        compareBy<Track> { it.title.lowercase(Locale.ROOT) }
                            .thenBy { it.title }
                            .thenBy { it.id }
                    val primary =
                        Comparator<Track> { left, right ->
                            val leftYear = left.year.takeIf { it > 0 }
                            val rightYear = right.year.takeIf { it > 0 }
                            when {
                                leftYear == null && rightYear == null -> 0
                                leftYear == null -> 1
                                rightYear == null -> -1
                                order == SortDirection.ASC -> leftYear.compareTo(rightYear)
                                else -> rightYear.compareTo(leftYear)
                            }
                        }
                    return items.sortedWith(primary.then(tie))
                }
                else -> SortSpec(SortField.TITLE, order)
            }
        return LibrarySort.tracks(items, spec) { state.albumTitleByTrack[it.id] }
    }

    fun trackDetail(
        state: LibraryState,
        profileRoot: File?,
        id: String,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val track = requireTrack(state, id)
        return JSONObject()
            .put("track", trackDto(track, state, profileRoot, telegramArtworkAvailable))
    }

    private fun playlistCounts(state: LibraryState): Map<Long, Int> =
        state.playlists.associate { playlist ->
            playlist.id to
                (state.playlistCounts[playlist.id]
                    ?: playlist.tracks.count { it in state.byId })
        }

    private fun albumCounts(state: LibraryState): Map<String, Int> =
        state.albums.associate { album ->
            album.id to
                (state.albumCounts[album.id] ?: album.tracks.count { it in state.byId })
        }

    fun playlists(
        state: LibraryState,
        profileRoot: File?,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val paging = parsePaging(params)
        val sort = parseSort(params, setOf("title", "created", "updated", "tracks"), "title")
        val order = parseOrder(params, SortDirection.ASC)
        val field =
            when (sort) {
                "title" -> SortField.TITLE
                "created" -> SortField.DATE_ADDED
                "updated" -> SortField.DATE_UPDATED
                "tracks" -> SortField.TRACK_COUNT
                else -> SortField.TITLE
            }
        val query = params["q"].orEmpty().trim()
        val filtered =
            state.playlists.filter { playlist ->
                query.isEmpty() ||
                    playlist.name.contains(query, ignoreCase = true) ||
                    playlist.description.contains(query, ignoreCase = true)
            }
        val sorted = LibrarySort.playlists(filtered, SortSpec(field, order), playlistCounts(state))
        return paged(sorted, sorted.size, paging) {
            playlistDto(it, state, profileRoot, telegramArtworkAvailable)
        }
    }

    fun playlistDetail(
        state: LibraryState,
        profileRoot: File?,
        playlistId: Long,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val paging = parsePaging(params)
        val playlist = requirePlaylist(state, playlistId)
        val members = playlist.tracks.mapNotNull(state.byId::get)
        return JSONObject()
            .put("playlist", playlistDto(playlist, state, profileRoot, telegramArtworkAvailable))
            .put(
                "tracks",
                pageOnly(members, state, profileRoot, paging, telegramArtworkAvailable),
            )
    }

    fun albums(
        state: LibraryState,
        profileRoot: File?,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val paging = parsePaging(params)
        val sort =
            parseSort(
                params,
                setOf("title", "artist", "year", "date", "created", "tracks"),
                "artist",
            )
        val order = parseOrder(params, SortDirection.ASC)
        val field =
            when (sort) {
                "title" -> SortField.TITLE
                "artist" -> SortField.ARTIST
                "year" -> SortField.YEAR
                "date", "created" -> SortField.DATE_ADDED
                "tracks" -> SortField.TRACK_COUNT
                else -> SortField.ARTIST
            }
        val query = params["q"].orEmpty().trim()
        val filtered =
            state.visibleAlbums.filter { album ->
                query.isEmpty() ||
                    album.title.contains(query, ignoreCase = true) ||
                    album.artist.contains(query, ignoreCase = true)
            }
        val sorted = LibrarySort.albums(filtered, SortSpec(field, order), albumCounts(state))
        return paged(sorted, sorted.size, paging) {
            albumDto(it, state, profileRoot, telegramArtworkAvailable)
        }
    }

    fun albumDetail(
        state: LibraryState,
        profileRoot: File?,
        albumId: String,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val paging = parsePaging(params)
        val album =
            state.visibleAlbums.firstOrNull { it.id == albumId }
                ?: throw notFound("Album not found.")
        val members = album.tracks.mapNotNull(state.byId::get)
        return JSONObject()
            .put("album", albumDto(album, state, profileRoot, telegramArtworkAvailable))
            .put(
                "tracks",
                pageOnly(members, state, profileRoot, paging, telegramArtworkAvailable),
            )
    }

    fun artists(
        state: LibraryState,
        profileRoot: File?,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val paging = parsePaging(params)
        val sort = parseSort(params, setOf("name", "tracks", "albums"), "name")
        val order = parseOrder(params, SortDirection.ASC)
        val field =
            when (sort) {
                "name" -> SortField.TITLE
                "tracks" -> SortField.TRACK_COUNT
                "albums" -> SortField.ALBUM_COUNT
                else -> SortField.TITLE
            }
        val query = params["q"].orEmpty().trim()
        val filtered =
            ArtistCatalog.entries(state).filter { artist ->
                query.isEmpty() || artist.name.contains(query, ignoreCase = true)
            }
        val sorted = LibrarySort.artists(filtered, SortSpec(field, order))
        return paged(sorted, sorted.size, paging) {
            artistDto(it, state, profileRoot, telegramArtworkAvailable)
        }
    }

    fun artistDetail(
        state: LibraryState,
        profileRoot: File?,
        artistId: String,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val paging = parsePaging(params)
        val decoded = decodeId(artistId) ?: throw notFound("Artist not found.")
        val key = ArtistCatalog.normalize(decoded)
        val artist =
            ArtistCatalog.entries(state).firstOrNull { it.key == key }
                ?: throw notFound("Artist not found.")
        val tracks =
            LibrarySort.tracks(artist.tracks, SortSpec(SortField.TITLE, SortDirection.ASC))
        val albums = JSONArray()
        artist.albums.forEach {
            albums.put(albumDto(it, state, profileRoot, telegramArtworkAvailable))
        }
        return JSONObject()
            .put("artist", artistDto(artist, state, profileRoot, telegramArtworkAvailable))
            .put("albums", albums)
            .put(
                "tracks",
                pageOnly(tracks, state, profileRoot, paging, telegramArtworkAvailable),
            )
    }

    fun sortedSources(state: LibraryState): List<Source> =
        state.allSources.sortedWith(
            compareBy<Source> { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.title }
                .thenBy { it.key }
        )

    fun sources(state: LibraryState): JSONObject {
        val sorted = sortedSources(state)
        val items = JSONArray()
        sorted.forEach { items.put(sourceDto(it, state)) }
        return JSONObject().put("items", items).put("total", sorted.size)
    }

    fun search(
        state: LibraryState,
        profileRoot: File?,
        params: Map<String, String>,
        telegramArtworkAvailable: (Track) -> Boolean = { false },
    ): JSONObject {
        val rawQuery = params["q"].orEmpty()
        val query = rawQuery.trim()
        val limit =
            if (params.containsKey("limit")) {
                val raw = params["limit"].orEmpty()
                val parsed = raw.toIntOrNull()
                    ?: throw validationError("limit", "Field 'limit' must be an integer.")
                if (parsed !in 1..SEARCH_MAX_LIMIT) {
                    throw validationError(
                        "limit",
                        "Field 'limit' must be between 1 and $SEARCH_MAX_LIMIT.",
                    )
                }
                parsed
            } else {
                SEARCH_DEFAULT_LIMIT
            }
        val take = minOf(limit, SEARCH_CAP)

        if (query.isEmpty()) {
            return JSONObject()
                .put("query", rawQuery)
                .put("tracks", emptySearchSection())
                .put("albums", emptySearchSection())
                .put("artists", emptySearchSection())
                .put("playlists", emptySearchSection())
        }

        val trackMatches =
            libraryTracks(state).filter { track ->
                track.title.contains(query, ignoreCase = true) ||
                    track.artist.contains(query, ignoreCase = true) ||
                    state.albumTitleByTrack[track.id]
                        .orEmpty()
                        .contains(query, ignoreCase = true)
            }
        val sortedTracks =
            LibrarySort.tracks(trackMatches, SortSpec(SortField.TITLE, SortDirection.ASC))

        val albumMatches =
            state.visibleAlbums.filter { album ->
                album.title.contains(query, ignoreCase = true) ||
                    album.artist.contains(query, ignoreCase = true)
            }
        val sortedAlbums =
            LibrarySort.albums(albumMatches, SortSpec(SortField.TITLE, SortDirection.ASC), albumCounts(state))

        val artistMatches =
            ArtistCatalog.entries(state).filter { artist ->
                artist.name.contains(query, ignoreCase = true)
            }
        val sortedArtists =
            LibrarySort.artists(artistMatches, SortSpec(SortField.TITLE, SortDirection.ASC))

        val playlistMatches =
            state.playlists.filter { playlist ->
                playlist.name.contains(query, ignoreCase = true) ||
                    playlist.description.contains(query, ignoreCase = true)
            }
        val sortedPlaylists =
            LibrarySort.playlists(
                playlistMatches,
                SortSpec(SortField.TITLE, SortDirection.ASC),
                playlistCounts(state),
            )

        return JSONObject()
            .put("query", rawQuery)
            .put(
                "tracks",
                searchSection(sortedTracks, take) {
                    trackDto(it, state, profileRoot, telegramArtworkAvailable)
                },
            )
            .put(
                "albums",
                searchSection(sortedAlbums, take) {
                    albumDto(it, state, profileRoot, telegramArtworkAvailable)
                },
            )
            .put(
                "artists",
                searchSection(sortedArtists, take) {
                    artistDto(it, state, profileRoot, telegramArtworkAvailable)
                },
            )
            .put(
                "playlists",
                searchSection(sortedPlaylists, take) {
                    playlistDto(it, state, profileRoot, telegramArtworkAvailable)
                },
            )
    }

    private fun emptySearchSection(): JSONObject =
        JSONObject().put("items", JSONArray()).put("total", 0)

    private fun <T> searchSection(
        matches: List<T>,
        take: Int,
        mapper: (T) -> JSONObject,
    ): JSONObject {
        val items = JSONArray()
        matches.take(take).forEach { items.put(mapper(it)) }
        return JSONObject().put("items", items).put("total", matches.size)
    }
}
