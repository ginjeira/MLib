package app.spotygram

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Off-main-thread owner of the local radio song history and wishlist.
 *
 * The store is resolved lazily on every operation so the repository can be constructed
 * (and radio playback can start) before [SpotygramApp.start] initializes the library;
 * when the library is unavailable the operation is dropped safely. All SQLite work is
 * serialized on the injected [ioDispatcher] and failures never crash playback.
 */
class RadioHistoryRepository(
    private val scope: CoroutineScope,
    private val storeProvider: () -> RadioSongHistoryStore?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    constructor(
        scope: CoroutineScope,
        store: RadioSongHistoryStore,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        nowMillis: () -> Long = System::currentTimeMillis,
    ) : this(scope, { store }, ioDispatcher, nowMillis)

    constructor(app: SpotygramApp) : this(
        scope = app.scope,
        storeProvider = {
            runCatching { app.library.radioSongHistoryStore }.getOrNull()
        },
    )

    private val mutex = Mutex()

    private val _history = MutableStateFlow<List<RadioSongHistoryEntry>>(emptyList())
    val history: StateFlow<List<RadioSongHistoryEntry>> = _history.asStateFlow()

    private val _wishlist = MutableStateFlow<Set<String>>(emptySet())
    val wishlist: StateFlow<Set<String>> = _wishlist.asStateFlow()

    fun record(
        stationUuid: String,
        stationName: String,
        artist: String,
        title: String,
        timestamp: Long = nowMillis(),
    ) {
        scope.launch(ioDispatcher) {
            if (isRadioHistoryStationMetadata(artist, title, stationName)) return@launch
            mutex.withLock {
                try {
                    val store = storeProvider() ?: return@withLock
                    if (store.record(stationUuid, stationName, artist, title, timestamp)) {
                        publishLocked(store)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Radio playback must never fail because local history is unavailable.
                }
            }
        }
    }

    fun toggleWishlist(entry: RadioSongHistoryEntry) {
        scope.launch(ioDispatcher) {
            mutex.withLock {
                try {
                    val store = storeProvider() ?: return@withLock
                    val toggled =
                        store.toggleWishlistResult(
                            songKey = entry.songKey,
                            artist = entry.artist,
                            title = entry.title,
                            stationUuid = entry.stationUuid,
                            stationName = entry.stationName,
                            timestamp = nowMillis(),
                        )
                    if (toggled == null) return@withLock
                    val wishlist = store.wishlistKeysOrNull() ?: return@withLock
                    _wishlist.value = wishlist
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Wishlist writes are best-effort.
                }
            }
        }
    }

    fun clearAll() {
        scope.launch(ioDispatcher) {
            mutex.withLock {
                try {
                    clearAllLocked()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Clearing is best-effort; keep published state intact on failure.
                }
            }
        }
    }

    suspend fun clearAllNow(): Boolean = mutex.withLock {
        withContext(ioDispatcher) {
            try {
                clearAllLocked()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun clearAllLocked(): Boolean {
        val store = storeProvider() ?: return false
        if (!store.clearAllResult()) return false
        _history.value = emptyList()
        _wishlist.value = emptySet()
        return true
    }

    fun refresh() {
        scope.launch(ioDispatcher) {
            mutex.withLock {
                try {
                    val store = storeProvider() ?: return@withLock
                    store.pruneStationMetadata()
                    publishLocked(store)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Lazy refresh is best-effort.
                }
            }
        }
    }

    private fun publishLocked(store: RadioSongHistoryStore) {
        val history = store.historyOrNull(RADIO_SONG_HISTORY_MAX_ENTRIES)
        if (history != null) _history.value = history
        val wishlist = store.wishlistKeysOrNull()
        if (wishlist != null) _wishlist.value = wishlist
    }
}
