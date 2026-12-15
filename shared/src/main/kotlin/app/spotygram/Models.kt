package app.spotygram

import org.json.JSONObject

data class Track(
    val id: String,
    val chatId: Long,
    val messageId: Long,
    val fileId: Int,
    val title: String,
    val artist: String,
    val duration: Int,
    val size: Long,
    val source: String,
    val date: Long,
    val art: String = "",
    val path: String = "",
    val liked: Boolean = false,
    val available: Boolean = true,
    val document: Boolean = false,
    val fileKey: String = "",
    val remoteId: String = "",
    val saved: Boolean = chatId == 0L,
    val temporary: Boolean = false,
    val profileUserId: Long = 0,
    val profilePosition: Int = -1,
    val inLibrary: Boolean = true,
    val year: Int = 0,
    val genre: String = "",
    val yearSource: String = "",
    val yearLocked: Boolean = false,
    val genreSource: String = "",
    val genreLocked: Boolean = false,
    val originChatId: Long = 0L,
    val originMessageId: Long = 0L,
) {
    val local
        get() = path.isNotEmpty()

    val offlineCopyValid
        get() = !temporary && validAudioCopy(path, size)

    val subtitle
        get() = artist.ifBlank {
            if (imported) tr(R.string.from_device) else sourceTitle
        }

    val imported
        get() = chatId == 0L && profileUserId == 0L

    val sourceKey
        get() = if (profileUserId != 0L) "profile:$profileUserId" else "chat:$chatId"

    val sourceTitle
        get() =
            if (profileUserId != 0L) tr(R.string.profile_music_named, source)
            else chatTitle(chatId, source)

    // Most searches need no temporary concatenated string. Keep cross-field phrases working.
    fun matches(query: String): Boolean =
        query.isEmpty() ||
            title.contains(query, ignoreCase = true) ||
            artist.contains(query, ignoreCase = true) ||
            source.contains(query, ignoreCase = true) ||
            (' ' in query && "$title $artist $source".contains(query, ignoreCase = true))
}

data class PlaybackProgress(
    val position: Long,
    val duration: Long,
    val fileKey: String,
    val size: Long,
)

data class Source(
    val id: Long,
    val title: String,
    val cursor: Long = 0,
    val complete: Boolean = false,
    val documentCursor: Long = 0,
    val documentsComplete: Boolean = false,
    val newest: Long = 0,
    val documentNewest: Long = 0,
    val profile: Boolean = false,
) {
    val fullyIndexed
        get() = complete && documentsComplete

    val displayTitle
        get() = if (profile) title else chatTitle(id, title)

    val key
        get() = if (profile) "profile:$id" else "chat:$id"
}

data class UserProfile(
    val id: Long,
    val title: String,
    val username: String = "",
    val photo: String = "",
    val selected: Boolean = false,
    val count: Int = 0,
    val loadedAt: Long = 0,
    val openedAt: Long = 0,
) {
    fun source() = Source(id, title, complete = true, documentsComplete = true, profile = true)
}

data class ChatChoice(
    val id: Long,
    val title: String,
    val canPost: Boolean = true,
    val groupOrChannel: Boolean = false,
    val isChannel: Boolean = false,
) {
    val displayTitle
        get() = chatTitle(id, title)
}

data class Playlist(
    val id: Long,
    val name: String,
    val tracks: List<String>,
    val description: String = "",
    val coverUrl: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val mixEnabled: Boolean = false,
)

data class AlbumEnrichment(
    val title: String = "",
    val artist: String = "",
    val year: String = "",
    val genre: String = "",
    val coverUrl: String = "",
) {
    val isEmpty: Boolean
        get() = title.isBlank() && artist.isBlank() && year.isBlank() &&
            genre.isBlank() && coverUrl.isBlank()
}
data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val year: String = "",
    val coverUrl: String = "",
    val genre: String = "",
    val isAutoDetected: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val tracks: List<String> = emptyList(),
)

data class LibraryState(
    val tracks: List<Track> = emptyList(),
    val sources: List<Source> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val profiles: List<UserProfile> = emptyList(),
    val albums: List<Album> = emptyList(),
) {
    val byId by lazy { tracks.associateBy { it.id } }
    val duplicates by lazy { TrackDuplicates(tracks) }
    val localGroups by lazy { tracks.filter { it.local && !it.temporary }.groupBy { it.path } }
    val localTracks by lazy { localView(tracks) }
    val localSize by lazy { localTracks.sumOf { it.size } }
    val localRecordingCount by lazy {
        localTracks.asSequence().map { duplicates.key(it.id) }.distinct().count()
    }
    val allSources by lazy { sources + profiles.filter { it.selected }.map { it.source() } }
    val sourceCounts by lazy {
        tracks.asSequence().filter { it.profileUserId == 0L }.groupingBy { it.chatId }.eachCount()
    }
    val playlistCounts by lazy {
        playlists.associate { playlist -> playlist.id to playlist.tracks.count { it in byId } }
    }
    val albumCounts by lazy {
        albums.associate { album -> album.id to album.tracks.count { it in byId } }
    }
    val visibleAlbums by lazy { albums.filter { album -> album.tracks.any { it in byId } } }
    /** Album id for tracks that belong to an Album row; first association wins. */
    val albumIdByTrack: Map<String, String> by lazy {
        buildMap {
            albums.forEach { album -> album.tracks.forEach { trackId -> putIfAbsent(trackId, album.id) } }
        }
    }
    /** Album title for tracks that belong to an Album row; first association wins. */
    val albumTitleByTrack: Map<String, String> by lazy {
        buildMap {
            albums.forEach { album ->
                val title = album.title.trim()
                if (title.isNotEmpty()) album.tracks.forEach { putIfAbsent(it, title) }
            }
        }
    }
    internal val albumYearByTrack by lazy {
        buildMap {
            albums.forEach { album ->
                val year = albumYearValue(album.year)
                if (year != 0) album.tracks.forEach { putIfAbsent(it, year) }
            }
        }
    }
    internal val albumGenreByTrack by lazy {
        buildMap {
            albums.forEach { album ->
                val genre = album.genre.trim()
                if (genre.isNotEmpty()) album.tracks.forEach { putIfAbsent(it, genre) }
            }
        }
    }
    private val radioSongMatchIndex by lazy {
        val byArtistTitle = HashMap<String, LinkedHashSet<String>>()
        val byTitle = HashMap<String, LinkedHashSet<String>>()
        for (track in tracks) {
            if (!track.inLibrary) continue
            val titleKey = radioSongNormalizeText(track.title, RADIO_SONG_HISTORY_MAX_TITLE_CHARS)
            if (titleKey.isEmpty()) continue
            val artistKey = radioSongNormalizeText(track.artist, RADIO_SONG_HISTORY_MAX_ARTIST_CHARS)
            if (artistKey.isNotEmpty()) {
                byArtistTitle
                    .getOrPut("$artistKey|$titleKey") { LinkedHashSet() }
                    .add(track.id)
            }
            byTitle.getOrPut(titleKey) { LinkedHashSet() }.add(track.id)
        }
        RadioSongMatchIndex(
            byArtistTitle.mapValues { it.value.toList() },
            byTitle.mapValues { it.value.toList() },
        )
    }

    /**
     * Matches a radio song against the tracks in this snapshot. Exact normalized
     * artist+title yields [RadioSongMatchStatus.IN_LIBRARY]; a title-only match (blank or
     * different artist) yields [RadioSongMatchStatus.POSSIBLE]. The index is built lazily
     * once per snapshot, so a new LibraryState instance always gets a fresh cache.
     */
    fun matchRadioSong(artist: String, title: String): RadioSongMatch {
        val titleKey = radioSongNormalizeText(title, RADIO_SONG_HISTORY_MAX_TITLE_CHARS)
        if (titleKey.isEmpty()) {
            return RadioSongMatch(RadioSongMatchStatus.MISSING, emptyList())
        }
        val artistKey = radioSongNormalizeText(artist, RADIO_SONG_HISTORY_MAX_ARTIST_CHARS)
        val index = radioSongMatchIndex
        if (artistKey.isNotEmpty()) {
            val exact = index.byArtistTitle["$artistKey|$titleKey"]
            if (!exact.isNullOrEmpty()) {
                return RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, exact)
            }
        }
        val possible = index.byTitle[titleKey]
        if (!possible.isNullOrEmpty()) {
            return RadioSongMatch(RadioSongMatchStatus.POSSIBLE, possible)
        }
        return RadioSongMatch(RadioSongMatchStatus.MISSING, emptyList())
    }

    fun localDisplay(track: Track): Track {
        val liked = localGroups[track.path]?.any { it.liked } ?: track.liked
        return if (liked == track.liked) track else track.copy(liked = liked)
    }

    // Message references remain intact. Only the local-file view groups their shared paths.
    fun localView(candidates: List<Track>): List<Track> {
        val seen = HashSet<String>()
        return candidates.mapNotNull { track ->
            if (track.local && !track.temporary && seen.add(track.path)) localDisplay(track)
            else null
        }
    }
}

private data class RadioSongMatchIndex(
    val byArtistTitle: Map<String, List<String>>,
    val byTitle: Map<String, List<String>>,
)

data class AuthState(
    val type: String = "welcome",
    val detail: String = "",
    val busy: Boolean = false,
    val error: String = "",
    val editingPhone: Boolean = false,
    val phoneNumber: String = "",
    val nextCodeType: String = "",
    val resendAt: Long = 0,
    val codeLink: String = "",
    val codeLength: Int = 0,
) {
    fun resendSeconds(): Int =
        ((resendAt - System.nanoTime() + 999_999_999L) / 1_000_000_000L).coerceAtLeast(0).toInt()

    val canChangePhone: Boolean
        get() =
            type in
                listOf(
                    "authorizationStateWaitCode",
                    "authorizationStateWaitPassword",
                    "authorizationStateWaitEmailAddress",
                    "authorizationStateWaitEmailCode",
                    "authorizationStateWaitRegistration",
                    "authorizationStateWaitPremiumPurchase",
                    "authorizationStateWaitOtherDeviceConfirmation",
                )
}

internal fun validAudioCopy(path: String, expectedSize: Long): Boolean {
    if (path.isEmpty()) return false
    val file = java.io.File(path)
    val length = file.length()
    return file.isFile && length > 0 && (expectedSize <= 0 || length == expectedSize)
}

data class FileState(
    val id: Int,
    val path: String,
    val size: Long,
    val downloaded: Long,
    val offset: Long,
    val prefix: Long,
    val complete: Boolean,
    val active: Boolean,
    val key: String = "",
    val remote: String = "",
)

data class DownloadState(val trackId: String = "", val progress: Float = 0f, val queued: Int = 0)

fun json(type: String, vararg fields: Pair<String, Any?>) =
    JSONObject().put("@type", type).apply {
        fields.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
    }

fun JSONObject.kind() = optString("@type")

fun seconds(value: Long): String {
    val positive = value.coerceAtLeast(0)
    val remainder = positive % 60
    return "${positive / 60}:${if (remainder < 10) "0" else ""}$remainder"
}

fun bytes(value: Long): String =
    if (value >= 1_073_741_824) tr(R.string.gigabytes).format(value / 1_073_741_824.0)
    else tr(R.string.megabytes).format(value / 1_048_576.0)

fun trackCount(value: Int): String = AppText.plural(R.plurals.track_count, value, value)
