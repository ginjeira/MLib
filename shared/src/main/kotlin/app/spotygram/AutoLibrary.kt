package app.spotygram

import java.io.File
import java.util.Base64
import java.util.LinkedHashMap

/** One entry exposed to Android Auto; the service maps it to a Media3 MediaItem. */
class AutoNode(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val artworkUrl: String = "",
    val artworkData: ByteArray? = null,
    val playable: Boolean = false,
    val playableCollection: Boolean = false,
    val sourcePlaylistId: Long? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is AutoNode &&
            id == other.id &&
            title == other.title &&
            artist == other.artist &&
            album == other.album &&
            artworkUrl == other.artworkUrl &&
            artworkData.contentEquals(other.artworkData) &&
            playable == other.playable &&
            playableCollection == other.playableCollection &&
            sourcePlaylistId == other.sourcePlaylistId

    override fun hashCode(): Int =
        listOf(
            id,
            title,
            artist,
            album,
            artworkUrl,
            playable,
            playableCollection,
            sourcePlaylistId,
        ).hashCode() * 31 + (artworkData?.contentHashCode() ?: 0)
}

enum class AutoMediaKind {
    TRACK,
    PLAYLIST,
    ALBUM,
    ARTIST,
    RADIO,
    PODCAST_EPISODE,
    PODCAST_SHOW,
    FOLDER,
}

/**
 * Resolves a playlist's stored members to playable tracks. A member that is missing or cannot
 * play falls back to a playable duplicate alias. Duplicates are collapsed by track id while the
 * playlist's stored order is preserved.
 */
internal fun LibraryState.playablePlaylistTracks(playlist: Playlist): List<Track> {
    val seen = HashSet<String>()
    return playlist.tracks.mapNotNull { id ->
        val track = byId[id]
        val resolved =
            track?.takeIf { it.local || it.available }
                ?: duplicates.aliases(id).firstOrNull { it.local || it.available }
        resolved?.takeIf { seen.add(it.id) }
    }
}

/** A collection node is both browsable and playable as a whole. */
fun AutoNode.isPlayableNode(): Boolean = playable || playableCollection

fun AutoNode.mediaKind(): AutoMediaKind =
    when {
        id.startsWith(AutoLibrary.TRACK_PREFIX) -> AutoMediaKind.TRACK
        id.startsWith(AutoLibrary.PLAYLIST_PREFIX) -> AutoMediaKind.PLAYLIST
        id.startsWith(AutoLibrary.ALBUM_PREFIX) -> AutoMediaKind.ALBUM
        id.startsWith(AutoLibrary.ARTIST_PREFIX) -> AutoMediaKind.ARTIST
        id.startsWith(AutoLibrary.RADIO_PREFIX) -> AutoMediaKind.RADIO
        AutoPodcasts.isPodcastEpisode(id) -> AutoMediaKind.PODCAST_EPISODE
        AutoPodcasts.isPodcastShow(id) -> AutoMediaKind.PODCAST_SHOW
        else -> AutoMediaKind.FOLDER
    }

/**
 * Pure Android Auto browse model. Keeping it out of the service makes the tree,
 * the filters and the search testable without an Android runtime.
 */
object AutoLibrary {
    const val ROOT = "mlib:root"
    const val MUSIC = "mlib:music"
    const val HOME = "mlib:home"
    const val SUGGESTED = "mlib:suggested"
    const val LIBRARY = "mlib:library"
    const val RADIO = "mlib:radio"
    const val PODCASTS = AutoPodcasts.PODCASTS
    const val RADIO_FAVORITES = "mlib:radio_favorites"
    const val RADIO_RECENTS = "mlib:radio_recents"
    const val ALL_TRACKS = "mlib:tracks"
    const val PLAYLISTS = "mlib:playlists"
    const val ALBUMS = "mlib:albums"
    const val ARTISTS = "mlib:artists"
    const val FAVORITES = "mlib:favorites"
    const val OFFLINE = "mlib:offline"
    const val RECENT = "mlib:recent"
    const val TRACK_PREFIX = "track:"
    const val PLAYLIST_PREFIX = "playlist:"
    const val ALBUM_PREFIX = "album:"
    const val ARTIST_PREFIX = "artist:"
    const val RADIO_PREFIX = "radio:"
    const val RECENT_LIMIT = 100
    const val SEARCH_LIMIT = 100
    const val EXTRA_SOURCE_PLAYLIST_ID = "app.spotygram.SOURCE_PLAYLIST_ID"

    const val TRACK_ART_LIMIT = 512 * 1024
    const val COLLECTION_ART_LIMIT = 2 * 1024 * 1024
    const val MAX_DATA_URI_BYTES = COLLECTION_ART_LIMIT
    const val ITEM_ARTWORK_LIMIT = 512 * 1024
    const val RESPONSE_ARTWORK_LIMIT = 768 * 1024
    private const val MAX_ARTWORK_URL_CHARS = 4 * 1024
    private const val ARTWORK_CACHE_MAX_ENTRIES = 64
    internal const val ARTWORK_CACHE_MAX_BYTES = 8 * 1024 * 1024
    private val WINDOWS_ABSOLUTE = Regex("^[A-Za-z]:[\\\\/].*")

    /** Per-item and whole-page embedded-artwork budgets shared by browse and SUGGESTED. */
    class ArtworkBudget(private var remaining: Int = RESPONSE_ARTWORK_LIMIT) {
        val remainingBytes: Int
            get() = remaining

        fun take(data: ByteArray?): ByteArray? {
            val bytes =
                data?.takeIf { it.size <= minOf(ITEM_ARTWORK_LIMIT, remaining) } ?: return null
            remaining -= bytes.size
            return bytes
        }
    }

    /**
     * Local artwork is read only from these app-owned roots. Hosts set this once
     * at startup; an empty list deliberately disables local file artwork (AND-11).
     */
    @Volatile
    var allowedLocalRoots: List<File> = emptyList()

    private val artworkCacheLock = Any()
    private val artworkCache = LinkedHashMap<String, ByteArray?>()
    private var artworkCacheBytes = 0L

    data class Labels(
        val home: String,
        val allTracks: String,
        val playlists: String,
        val albums: String,
        val artists: String,
        val favorites: String,
        val offline: String,
        val recent: String,
        val library: String = "",
        val music: String = "",
        val radio: String = "",
        val podcasts: String = "",
        val radioFavorites: String = "",
        val radioRecents: String = "",
        val podcastContinue: String = "",
        val podcastSubscriptions: String = "",
        val podcastRecent: String = "",
        val suggested: String = "For you",
    )

    fun root(labels: Labels): List<AutoNode> =
        listOf(
            folder(MUSIC, labels.music),
            folder(RADIO, labels.radio),
            folder(PODCASTS, labels.podcasts),
        )

    fun children(
        parentId: String,
        library: LibraryState,
        labels: Labels,
        radioFavorites: List<RadioStation> = emptyList(),
        radioRecents: List<RadioStation> = emptyList(),
    ): List<AutoNode> =
        when (parentId) {
            ROOT -> root(labels)
            MUSIC ->
                listOf(
                    folder(HOME, labels.home),
                    folder(LIBRARY, labels.library),
                )
            PODCASTS ->
                listOf(
                    folder(AutoPodcasts.PODCAST_CONTINUE, labels.podcastContinue),
                    folder(AutoPodcasts.PODCAST_SUBSCRIPTIONS, labels.podcastSubscriptions),
                    folder(AutoPodcasts.PODCAST_RECENT, labels.podcastRecent),
                )
            HOME ->
                listOf(
                    folder(SUGGESTED, labels.suggested),
                    collection(RECENT, labels.recent),
                    collection(FAVORITES, labels.favorites),
                    collection(OFFLINE, labels.offline),
                    folder(PLAYLISTS, labels.playlists),
                )
            LIBRARY ->
                listOf(
                    collection(ALL_TRACKS, labels.allTracks),
                    collection(FAVORITES, labels.favorites),
                    collection(OFFLINE, labels.offline),
                    folder(PLAYLISTS, labels.playlists),
                    folder(ALBUMS, labels.albums),
                    folder(ARTISTS, labels.artists),
                )
            RADIO ->
                listOf(
                    folder(RADIO_FAVORITES, labels.radioFavorites),
                    folder(RADIO_RECENTS, labels.radioRecents),
                )
            RADIO_FAVORITES ->
                radioFavorites.filter { it.isHttpsPlayable }.map(::stationNode)
            RADIO_RECENTS ->
                radioRecents.filter { it.isHttpsPlayable }.map(::stationNode)
            ALL_TRACKS -> library.tracks.playable().sortedByTitle().map(::trackNode)
            FAVORITES ->
                library.tracks.playable().filter { it.liked }.sortedByTitle().map(::trackNode)
            OFFLINE ->
                library.tracks.filter { it.local && !it.temporary }.sortedByTitle().map(::trackNode)
            RECENT ->
                library.tracks.playable().sortedByDescending { it.date }
                    .take(RECENT_LIMIT).map(::trackNode)
            PLAYLISTS ->
                library.playlists.map { playlistNode(it, library) }
            ARTISTS ->
                library.tracks.playable().filter { it.artist.isNotBlank() }
                    .groupBy { it.artist }
                    .toList()
                    .sortedBy { it.first.lowercase() }
                    .map { (artist, _) -> artistNode(artist, library) }
            ALBUMS -> library.visibleAlbums.map { albumNode(it, library) }
            else -> childrenOfFolder(parentId, library)
        }

    fun item(
        id: String,
        library: LibraryState,
        labels: Labels,
        radioFavorites: List<RadioStation> = emptyList(),
        radioRecents: List<RadioStation> = emptyList(),
    ): AutoNode? =
        when {
            id == ROOT -> folder(ROOT, labels.home)
            id == MUSIC -> folder(MUSIC, labels.music)
            id == HOME -> folder(HOME, labels.home)
            id == SUGGESTED -> folder(SUGGESTED, labels.suggested)
            id == LIBRARY -> folder(LIBRARY, labels.library)
            id == RADIO -> folder(RADIO, labels.radio)
            id == PODCASTS -> folder(PODCASTS, labels.podcasts)
            id == AutoPodcasts.PODCAST_CONTINUE ->
                folder(AutoPodcasts.PODCAST_CONTINUE, labels.podcastContinue)
            id == AutoPodcasts.PODCAST_SUBSCRIPTIONS ->
                folder(AutoPodcasts.PODCAST_SUBSCRIPTIONS, labels.podcastSubscriptions)
            id == AutoPodcasts.PODCAST_RECENT ->
                folder(AutoPodcasts.PODCAST_RECENT, labels.podcastRecent)
            id == RADIO_FAVORITES -> folder(RADIO_FAVORITES, labels.radioFavorites)
            id == RADIO_RECENTS -> folder(RADIO_RECENTS, labels.radioRecents)
            id == ALL_TRACKS -> collection(ALL_TRACKS, labels.allTracks)
            id == PLAYLISTS -> folder(PLAYLISTS, labels.playlists)
            id == ALBUMS -> folder(ALBUMS, labels.albums)
            id == ARTISTS -> folder(ARTISTS, labels.artists)
            id == FAVORITES -> collection(FAVORITES, labels.favorites)
            id == OFFLINE -> collection(OFFLINE, labels.offline)
            id == RECENT -> collection(RECENT, labels.recent)
            id.startsWith(RADIO_PREFIX) -> {
                val uuid = id.removePrefix(RADIO_PREFIX)
                (radioFavorites.firstOrNull { it.uuid == uuid }
                    ?: radioRecents.firstOrNull { it.uuid == uuid })?.let(::stationNode)
            }
            id.startsWith(TRACK_PREFIX) ->
                library.byId[id.removePrefix(TRACK_PREFIX)]?.let(::trackNode)
            id.startsWith(PLAYLIST_PREFIX) -> {
                val playlistId = id.removePrefix(PLAYLIST_PREFIX).toLongOrNull()
                library.playlists.firstOrNull { it.id == playlistId }?.let {
                    playlistNode(it, library)
                }
            }
            id.startsWith(ARTIST_PREFIX) ->
                artistNode(id.removePrefix(ARTIST_PREFIX), library)
            id.startsWith(ALBUM_PREFIX) -> {
                val albumId = id.removePrefix(ALBUM_PREFIX)
                library.albums.firstOrNull { it.id == albumId }?.let { albumNode(it, library) }
            }
            else -> null
        }

    fun search(query: String, library: LibraryState): List<AutoNode> {
        val term = query.trim()
        if (term.isBlank()) return emptyList()
        val albumTitles = albumTitlesByTrack(library)
        return library.tracks.playable()
            .asSequence()
            .filter { track ->
                track.title.contains(term, true) ||
                    track.artist.contains(term, true) ||
                    albumTitles[track.id].orEmpty().contains(term, true)
            }
            .distinctBy { it.id }
            .take(SEARCH_LIMIT)
            .map { trackNode(it, albumTitles) }
            .toList()
    }

    private fun childrenOfFolder(parentId: String, library: LibraryState): List<AutoNode> =
        when {
            parentId.startsWith(PLAYLIST_PREFIX) -> {
                val playlistId = parentId.removePrefix(PLAYLIST_PREFIX).toLongOrNull()
                val playlist = library.playlists.firstOrNull { it.id == playlistId }
                playlist
                    ?.let { library.playablePlaylistTracks(it) }
                    .orEmpty()
                    .map { trackNode(it, sourcePlaylistId = playlistId) }
            }
            parentId.startsWith(ARTIST_PREFIX) -> {
                val artist = parentId.removePrefix(ARTIST_PREFIX)
                library.tracks.playable()
                    .filter { it.artist.equals(artist, ignoreCase = true) }
                    .sortedByTitle().map(::trackNode)
            }
            parentId.startsWith(ALBUM_PREFIX) -> {
                val albumId = parentId.removePrefix(ALBUM_PREFIX)
                val album = library.albums.firstOrNull { it.id == albumId }
                album?.tracks.orEmpty().mapNotNull(library.byId::get)
                    .playable().map(::trackNode)
            }
            else -> emptyList()
        }

    private fun albumTitlesByTrack(library: LibraryState): Map<String, String> {
        val titles = HashMap<String, String>()
        for (album in library.albums) {
            for (trackId in album.tracks) titles.putIfAbsent(trackId, album.title)
        }
        return titles
    }

    private fun Sequence<Track>.playable(): Sequence<Track> =
        filter { it.local || it.available }

    private fun List<Track>.playable(): List<Track> = filter { it.local || it.available }

    private fun List<Track>.sortedByTitle(): List<Track> =
        sortedWith(compareBy<Track> { it.title.lowercase() }.thenBy { it.artist.lowercase() })

    private fun folder(id: String, title: String): AutoNode =
        AutoNode(id = id, title = title)

    /** A browsable folder that is also playable as a whole, like a playlist. */
    private fun collection(id: String, title: String): AutoNode =
        AutoNode(id = id, title = title, playableCollection = true)

    private fun albumNode(album: Album, library: LibraryState): AutoNode {
        val artwork =
            collectionArtwork(
                album.coverUrl,
                album.tracks.mapNotNull(library.byId::get),
            )
        return AutoNode(
            id = "$ALBUM_PREFIX${album.id}",
            title = album.title,
            artist = listOf(album.artist, album.year).filter(String::isNotBlank).joinToString(" · "),
            artworkUrl = artwork.first,
            artworkData = artwork.second,
            playableCollection = true,
        )
    }

    private fun playlistNode(playlist: Playlist, library: LibraryState): AutoNode {
        val playableTracks = library.playablePlaylistTracks(playlist)
        val artwork =
            collectionArtwork(
                playlist.coverUrl,
                playableTracks,
            )
        val fallback =
            if (artwork.first.isBlank() && artwork.second == null) {
                MusicAcquisitionRules.genreCoverPreset(playlist.name) to null
            } else {
                artwork
            }
        return AutoNode(
            id = "$PLAYLIST_PREFIX${playlist.id}",
            title = playlist.name,
            artworkUrl = fallback.first,
            artworkData = fallback.second,
            playableCollection = playableTracks.isNotEmpty(),
            sourcePlaylistId = playlist.id,
        )
    }

    private fun artistNode(artist: String, library: LibraryState): AutoNode {
        val artwork =
            collectionArtwork(
                "",
                library.tracks.filter { it.artist.equals(artist, ignoreCase = true) },
            )
        return AutoNode(
            id = "$ARTIST_PREFIX$artist",
            title = artist,
            artworkUrl = artwork.first,
            artworkData = artwork.second,
            playableCollection = true,
        )
    }

    private fun trackNode(track: Track, sourcePlaylistId: Long? = null): AutoNode =
        trackNode(track, emptyMap(), sourcePlaylistId)

    private fun trackNode(
        track: Track,
        albumTitles: Map<String, String>,
        sourcePlaylistId: Long? = null,
    ): AutoNode {
        val artwork = artworkOf(track.art, TRACK_ART_LIMIT)
        return AutoNode(
            id = "$TRACK_PREFIX${track.id}",
            title = track.title,
            artist = track.artist,
            album = albumTitles[track.id].orEmpty(),
            artworkUrl = artwork.first,
            artworkData = artwork.second,
            playable = true,
            sourcePlaylistId = sourcePlaylistId,
        )
    }

    private fun stationNode(station: RadioStation): AutoNode {
        val artwork = stationArtwork(station.logoUrl)
        return AutoNode(
            id = "$RADIO_PREFIX${station.uuid}",
            title = station.name,
            artist = station.tags,
            album = listOf(station.countryCode, station.language)
                .filter { it.isNotBlank() }
                .joinToString("/"),
            artworkUrl = artwork.first,
            artworkData = artwork.second,
            playable = station.isHttpsPlayable,
        )
    }

    /** Android Auto accepts only HTTPS or embedded data artwork for radio favicons. */
    private fun stationArtwork(favicon: String): Pair<String, ByteArray?> {
        val value = favicon.trim()
        return when {
            value.startsWith("data:image/") -> "" to decodeDataUri(value, TRACK_ART_LIMIT)
            value.startsWith("https://") ->
                if (value.length <= MAX_ARTWORK_URL_CHARS) value to null else "" to null
            else -> "" to null
        }
    }

    private fun collectionArtwork(
        coverUrl: String,
        tracks: List<Track>,
    ): Pair<String, ByteArray?> {
        val own = artworkOf(coverUrl, COLLECTION_ART_LIMIT)
        if (own.first.isNotBlank() || own.second != null) return own
        val fallback = tracks.firstOrNull { it.art.isNotBlank() } ?: return "" to null
        return artworkOf(fallback.art, COLLECTION_ART_LIMIT)
    }

    private fun artworkOf(url: String, localLimit: Int): Pair<String, ByteArray?> =
        when {
            url.startsWith("data:image/") -> "" to decodeDataUri(url, localLimit)
            url.startsWith("https://") || url.startsWith("http://") ->
                if (url.length <= MAX_ARTWORK_URL_CHARS) url to null else "" to null
            else -> "" to localArtwork(url, localLimit)
        }

    private fun localFile(path: String): File? {
        if (path.isBlank()) return null
        val raw =
            when {
                path.startsWith("file://") -> {
                    val stripped = path.removePrefix("file://")
                    if (stripped.length > 2 && stripped[0] == '/' && stripped[2] == ':') {
                        stripped.substring(1)
                    } else {
                        stripped
                    }
                }
                path.startsWith("/") || path.startsWith("\\\\") -> path
                WINDOWS_ABSOLUTE.matches(path) -> path
                else -> return null
            }
        return File(raw).takeIf { it.isAbsolute }
    }

    private fun confined(file: File, roots: List<File>): Boolean {
        if (roots.isEmpty()) return false
        return roots.any { root ->
            runCatching {
                file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
            }.getOrDefault(false)
        }
    }

    private fun localArtwork(path: String, limit: Int): ByteArray? {
        val file = localFile(path) ?: return null
        if (!confined(file, allowedLocalRoots)) return null
        if (!file.isFile) return null
        val length = file.length()
        if (length <= 0 || length > limit) return null
        val key = "${file.absolutePath}:$length:${file.lastModified()}"
        synchronized(artworkCacheLock) {
            if (artworkCache.containsKey(key)) {
                val cached = artworkCache.remove(key)
                artworkCache[key] = cached
                return cached
            }
        }
        val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size <= limit }
        synchronized(artworkCacheLock) { putArtworkLocked(key, bytes) }
        return bytes
    }

    private fun putArtworkLocked(key: String, bytes: ByteArray?) {
        artworkCache.remove(key)?.let { previous ->
            artworkCacheBytes -= previous.size
        }
        artworkCache[key] = bytes
        if (bytes != null) artworkCacheBytes += bytes.size
        val iterator = artworkCache.entries.iterator()
        while (
            iterator.hasNext() &&
            (artworkCache.size > ARTWORK_CACHE_MAX_ENTRIES ||
                artworkCacheBytes > ARTWORK_CACHE_MAX_BYTES)
        ) {
            val entry = iterator.next()
            entry.value?.let { artworkCacheBytes -= it.size }
            iterator.remove()
        }
    }

    /** Releases embedded artwork memory when the media service is torn down. */
    fun clearArtworkCache() {
        synchronized(artworkCacheLock) {
            artworkCache.clear()
            artworkCacheBytes = 0
        }
    }

    internal fun artworkCacheBytes(): Long = synchronized(artworkCacheLock) { artworkCacheBytes }

    internal fun artworkCacheEntries(): Int = synchronized(artworkCacheLock) { artworkCache.size }

    /**
     * Decodes a base64 data URI only when the encoded payload cannot exceed
     * [maxBytes]. The decoded result is checked again so a malformed encoder
     * cannot allocate more than the caller's limit.
     */
    fun decodeDataUri(url: String, maxBytes: Int = MAX_DATA_URI_BYTES): ByteArray? {
        if (maxBytes <= 0) return null
        val comma = url.indexOf(',')
        if (comma <= 0 || !url.substring(0, comma).contains(";base64")) return null
        val payload = url.substring(comma + 1)
        if (payload.isBlank()) return null
        val maxEncoded = 4L * ((maxBytes.toLong() + 2L) / 3L)
        if (payload.length.toLong() > maxEncoded) return null
        return try {
            Base64.getDecoder().decode(payload).takeIf { it.isNotEmpty() && it.size <= maxBytes }
        } catch (_: Exception) {
            null
        }
    }
}
