package app.spotygram

import java.util.LinkedHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Thrown when every Radio Browser mirror fails to answer a search. */
class RadioSearchException : Exception("radio search failed")

/**
 * Radio favorites, recents and top stations.
 *
 * Network work always runs on [Dispatchers.IO]. Only HTTPS resolved streams are stored as
 * favorites/recents or handed to the player; HTTP-only stations can still appear in the
 * transient top/search lists and are rejected by [playAndRecord].
 */
class RadioRepository(
    private val store: RadioStore,
    private val client: RadioBrowserClient,
    private val scope: CoroutineScope,
    private val playRadio: (RadioStation) -> Boolean,
    private val onLastRadio: (String) -> Unit = {},
    private val artworkLookup: RadioArtworkLookup = RadioArtworkLookup(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    constructor(app: SpotygramApp) : this(
        store = RadioStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        client = RadioBrowserClient(),
        scope = app.scope,
        playRadio = { station -> app.playRadio(station) },
        onLastRadio = { uuid -> app.recordLastRadio(uuid) },
    )

    private val indexLock = Any()
    private val index = LinkedHashMap<String, RadioStation>()

    private val _favorites = MutableStateFlow(store.favorites())
    val favorites: StateFlow<List<RadioStation>> = _favorites.asStateFlow()

    private val _recents = MutableStateFlow(store.recents())
    val recents: StateFlow<List<RadioStation>> = _recents.asStateFlow()

    private val _top = MutableStateFlow<List<RadioStation>>(emptyList())
    val top: StateFlow<List<RadioStation>> = _top.asStateFlow()

    private val _nowPlaying = MutableStateFlow(RadioNowPlaying())
    val nowPlaying: StateFlow<RadioNowPlaying> = _nowPlaying.asStateFlow()
    private var artworkJob: Job? = null

    /** Searches the Radio Browser API; results are indexed for [station]. */
    suspend fun search(query: String, limit: Int = 50): List<RadioStation> =
        withContext(Dispatchers.IO) {
            val stations =
                client.searchOrNull(RadioSearch(name = query, limit = limit))
                    ?: throw RadioSearchException()
            indexStations(stations)
            stations
        }

    /** Refreshes the cached top list from the Radio Browser API. */
    suspend fun refreshTop(limit: Int = 50): List<RadioStation> =
        withContext(Dispatchers.IO) {
            client.top(limit).also { stations ->
                _top.value = stations
                indexStations(stations)
            }
        }

    /** Looks up a station from favorites, recents, top or the bounded search index. */
    fun station(uuid: String): RadioStation? {
        val id = uuid.trim()
        if (id.isEmpty()) return null
        _favorites.value.firstOrNull { it.uuid == id }?.let { return it }
        _recents.value.firstOrNull { it.uuid == id }?.let { return it }
        _top.value.firstOrNull { it.uuid == id }?.let { return it }
        return synchronized(indexLock) { index[id] }
    }

    /** Distinct cached stations (favorites, recents, top) for the phone/AA cache. */
    fun cachedStations(): List<RadioStation> {
        val seen = LinkedHashMap<String, RadioStation>()
        for (station in _favorites.value + _recents.value + _top.value) {
            if (station.uuid.isNotBlank()) seen.putIfAbsent(station.uuid, station)
        }
        return seen.values.toList()
    }

    /**
     * Resolves a playable HTTPS station. An already-HTTPS station is returned directly;
     * otherwise the station is re-resolved by UUID and cached snapshots are refreshed.
     * When the API is unavailable the last cached HTTPS URL is used. Failures never
     * remove a favorite.
     */
    suspend fun resolveForPlayback(station: RadioStation): RadioStation? =
        withContext(Dispatchers.IO) {
            val id = station.uuid.trim()
            if (id.isEmpty()) return@withContext station.takeIf { it.isHttpsPlayable }
            if (station.isHttpsPlayable) return@withContext station
            val fresh = client.byUuid(id)
            if (fresh != null && fresh.isHttpsPlayable) {
                store.refresh(fresh)
                reloadCached()
                indexStations(listOf(fresh))
                return@withContext fresh
            }
            cachedStation(id)?.takeIf { it.isHttpsPlayable }
        }

    /** Resolves and starts [station], recording it as recent only after a successful play. */
    suspend fun playAndRecord(station: RadioStation): Boolean {
        val resolved = resolveForPlayback(station) ?: return false
        if (!resolved.isHttpsPlayable) return false
        if (!playRadio(resolved)) return false
        recordPlayed(resolved)
        return true
    }

    /**
     * Records a station that is actually playing (phone or Android Auto). Click registration
     * runs off the main thread and never fails playback.
     */
    fun recordPlayed(station: RadioStation) {
        if (station.uuid.isBlank() || !station.isHttpsPlayable) return
        store.recordRecent(station)
        _recents.value = store.recents()
        indexStations(listOf(station))
        onLastRadio(station.uuid)
        scope.launch(Dispatchers.IO) {
            runCatching { client.registerClick(station.uuid) }
        }
    }

    /**
     * Starts a fresh now-playing session for [stationUuid]. A different station replaces the
     * current song/artwork; the same station keeps an already received ICY title so duplicate
     * playlist transitions do not flicker the metadata.
     */
    fun beginNowPlaying(
        stationUuid: String,
        stationName: String,
        artworkUri: String = "",
    ) {
        val id = stationUuid.trim()
        if (id.isEmpty()) return
        val name = stationName.trim().take(200)
        val artwork = normalizedRadioArtwork(artworkUri)
        val current = _nowPlaying.value
        if (current.stationUuid == id) {
            if (current.stationName == name && current.artworkUri == artwork) return
            _nowPlaying.value =
                current.copy(
                    stationName = name.ifBlank { current.stationName },
                    artworkUri = current.artworkUri.ifBlank { artwork },
                    updatedAt = nowMillis(),
                )
            return
        }
        artworkJob?.cancel()
        artworkJob = null
        _nowPlaying.value =
            RadioNowPlaying(
                stationUuid = id,
                stationName = name,
                artworkUri = artwork,
                updatedAt = nowMillis(),
            )
    }

    /**
     * Applies an ICY `StreamTitle` to the active station. The station favicon is used until a
     * provider cover arrives, and the cover lookup runs off the caller/UI thread.
     */
    fun updateNowPlayingTitle(rawTitle: String, stationUuid: String? = null) {
        val current = _nowPlaying.value
        if (current.stationUuid.isEmpty()) return
        val expected = stationUuid?.trim().orEmpty()
        if (expected.isNotEmpty() && expected != current.stationUuid) return
        val parsed = parseIcyNowPlaying(rawTitle) ?: return
        if (current.songTitle == parsed.title && current.artist == parsed.artist) return
        val fallback = normalizedRadioArtwork(station(current.stationUuid)?.favicon)
        _nowPlaying.value =
            current.copy(
                songTitle = parsed.title,
                artist = parsed.artist,
                artworkUri = fallback,
                updatedAt = nowMillis(),
            )
        scheduleArtwork(current.stationUuid, parsed.artist, parsed.title)
    }

    /** Clears the now-playing song/artwork when external radio stops or music takes over. */
    fun clearNowPlaying() {
        if (_nowPlaying.value == RadioNowPlaying()) return
        artworkJob?.cancel()
        artworkJob = null
        _nowPlaying.value = RadioNowPlaying()
    }

    private fun scheduleArtwork(stationUuid: String, artist: String, title: String) {
        val key = radioArtworkKey(artist, title)
        if (key.isEmpty()) return
        artworkJob?.cancel()
        artworkJob =
            scope.launch {
                val artwork =
                    try {
                        withContext(Dispatchers.IO) { artworkLookup.lookup(artist, title) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                val resolved = normalizedRadioArtwork(artwork)
                if (resolved.isEmpty()) return@launch
                val current = _nowPlaying.value
                if (current.stationUuid == stationUuid &&
                    radioArtworkKey(current.artist, current.songTitle) == key
                ) {
                    _nowPlaying.value =
                        current.copy(artworkUri = resolved, updatedAt = nowMillis())
                }
            }
    }

    /** Suspend alias for callers that already run in a coroutine. */
    suspend fun play(station: RadioStation): Boolean = playAndRecord(station)

    /** Fire-and-forget play for UI/AA callbacks. */
    fun requestPlay(station: RadioStation): Job = scope.launch { playAndRecord(station) }

    /**
     * Toggles a favorite. Non-HTTPS stations are rejected unless an existing favorite is
     * being removed, so an unplayable snapshot can always be cleaned up.
     */
    fun toggleFavorite(station: RadioStation): Boolean {
        val id = station.uuid.trim()
        if (id.isEmpty()) return false
        val current = store.isFavorite(id)
        if (!current && !station.isHttpsPlayable) return false
        val favorite = store.toggleFavorite(station)
        _favorites.value = store.favorites()
        if (favorite) indexStations(listOf(station))
        return favorite
    }

    private fun cachedStation(uuid: String): RadioStation? {
        _favorites.value.firstOrNull { it.uuid == uuid }?.let { return it }
        _recents.value.firstOrNull { it.uuid == uuid }?.let { return it }
        _top.value.firstOrNull { it.uuid == uuid }?.let { return it }
        return synchronized(indexLock) { index[uuid] }
    }

    private fun reloadCached() {
        _favorites.value = store.favorites()
        _recents.value = store.recents()
    }

    private fun indexStations(stations: List<RadioStation>) {
        if (stations.isEmpty()) return
        synchronized(indexLock) {
            for (station in stations) {
                if (station.uuid.isBlank()) continue
                index.remove(station.uuid)
                index[station.uuid] = station
            }
            while (index.size > MAX_INDEX) {
                val oldest = index.keys.firstOrNull() ?: break
                index.remove(oldest)
            }
        }
    }

    companion object {
        const val RADIO_PREFERENCES = "radio"
        const val MAX_INDEX = 500
    }
}
