package app.spotygram

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed class PodcastResult {
    data class Success(val show: PodcastShow) : PodcastResult()

    object NotModified : PodcastResult()

    data class Failure(val message: String, val status: Int? = null) : PodcastResult()
}

class PodcastRepository(
    private val scope: CoroutineScope,
    private val store: PodcastStore,
    private val source: PodcastFeedSource,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val _shows = MutableStateFlow<List<PodcastShow>>(emptyList())
    val shows: StateFlow<List<PodcastShow>> = _shows.asStateFlow()

    private val _continueListening = MutableStateFlow<List<PodcastEpisode>>(emptyList())
    val continueListening: StateFlow<List<PodcastEpisode>> = _continueListening.asStateFlow()

    private val _recent = MutableStateFlow<List<PodcastEpisode>>(emptyList())
    val recent: StateFlow<List<PodcastEpisode>> = _recent.asStateFlow()

    private val episodeFlows = ConcurrentHashMap<String, MutableStateFlow<List<PodcastEpisode>>>()
    private val indexLock = Any()
    private val index = LinkedHashMap<String, PodcastEpisode>()
    private val reloadMutex = Mutex()
    private val refreshAllRunning = AtomicBoolean(false)

    init {
        scope.launch(Dispatchers.IO) { reloadNow() }
    }

    fun episodes(showId: String): StateFlow<List<PodcastEpisode>> =
        episodeFlow(showId).asStateFlow()

    suspend fun loadEpisodes(showId: String): List<PodcastEpisode> =
        withContext(Dispatchers.IO) {
            val episodes = store.episodes(showId)
            episodeFlow(showId).value = episodes
            synchronized(indexLock) {
                for (episode in episodes) index[episode.id] = episode
            }
            episodes
        }

    suspend fun subscribe(feedUrl: String): PodcastResult {
        val normalized = podcastNormalizeFeedUrl(feedUrl)
            ?: return PodcastResult.Failure("invalid feed URL")
        val existing = withContext(Dispatchers.IO) { store.showByFeed(normalized) }
        if (existing != null) return refresh(existing)
        return when (val fetched = fetch(normalized, "", "")) {
            is PodcastFetchResult.Success -> {
                val feed =
                    fetched.feed.copy(
                        show =
                            fetched.feed.show.copy(
                                etag = fetched.etag,
                                lastModified = fetched.lastModified,
                                lastFetchedAt = nowMillis(),
                                lastError = "",
                            ),
                    )
                val stored = withContext(Dispatchers.IO) { store.upsertFeed(feed) }
                if (!stored) {
                    reloadNow()
                    return PodcastResult.Failure("subscription limit")
                }
                reloadNow()
                loadEpisodes(feed.show.id)
                PodcastResult.Success(feed.show)
            }
            PodcastFetchResult.NotModified -> PodcastResult.NotModified
            is PodcastFetchResult.Failure ->
                PodcastResult.Failure(fetched.message, fetched.status)
        }
    }

    suspend fun refresh(show: PodcastShow): PodcastResult =
        when (val fetched = fetch(show.feedUrl, show.etag, show.lastModified)) {
            is PodcastFetchResult.Success -> {
                val feed =
                    fetched.feed.copy(
                        show =
                            fetched.feed.show.copy(
                                etag = fetched.etag,
                                lastModified = fetched.lastModified,
                                lastFetchedAt = nowMillis(),
                                lastError = "",
                            ),
                    )
                val stored = withContext(Dispatchers.IO) { store.upsertFeed(feed) }
                if (!stored) {
                    reloadNow()
                    return PodcastResult.Failure("subscription limit")
                }
                reloadNow()
                loadEpisodes(feed.show.id)
                PodcastResult.Success(feed.show)
            }
            PodcastFetchResult.NotModified -> {
                withContext(Dispatchers.IO) {
                    store.updateFetch(
                        show.id,
                        show.etag,
                        show.lastModified,
                        nowMillis(),
                        "",
                    )
                }
                reloadNow()
                PodcastResult.NotModified
            }
            is PodcastFetchResult.Failure -> {
                withContext(Dispatchers.IO) {
                    store.updateFetch(
                        show.id,
                        show.etag,
                        show.lastModified,
                        show.lastFetchedAt,
                        fetched.message,
                    )
                }
                reloadNow()
                PodcastResult.Failure(fetched.message, fetched.status)
            }
        }

    suspend fun refreshAll() {
        if (!refreshAllRunning.compareAndSet(false, true)) return
        try {
            for (show in shows.value) {
                try {
                    refresh(show)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // A single failing show must not stop the rest of the refresh.
                }
            }
        } finally {
            refreshAllRunning.set(false)
        }
    }

    suspend fun reorderShows(ids: List<String>): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val reordered = store.reorderShows(ids)
                if (reordered) reloadNow()
                reordered
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                false
            }
        }

    fun remove(showId: String) {
        scope.launch(Dispatchers.IO) {
            store.removeShow(showId)
            episodeFlows.remove(showId)?.value = emptyList()
            synchronized(indexLock) {
                index.entries.removeAll { it.value.showId == showId }
            }
            reloadNow()
        }
    }

    fun updateProgress(episodeId: String, positionMs: Long, durationMs: Long) {
        val existing = synchronized(indexLock) { index[episodeId] }
        if (existing != null) {
            val position = positionMs.coerceAtLeast(0)
            val duration = if (durationMs > 0) durationMs else existing.durationMs
            val played =
                if (duration > 0L && position.toDouble() >= duration.toDouble() * PLAYED_RATIO) {
                    true
                } else {
                    existing.played
                }
            val updated =
                existing.copy(
                    positionMs = position,
                    played = played,
                    updatedAt = nowMillis(),
                )
            synchronized(indexLock) { index[episodeId] = updated }
            publishEpisode(updated)
        }
        scope.launch(Dispatchers.IO) {
            store.updateProgress(episodeId, positionMs, durationMs)
        }
    }

    fun setPlayed(episodeId: String, played: Boolean) {
        val existing = synchronized(indexLock) { index[episodeId] }
        if (existing != null) {
            val updated = existing.copy(played = played, updatedAt = nowMillis())
            synchronized(indexLock) { index[episodeId] = updated }
            publishEpisode(updated)
        }
        scope.launch(Dispatchers.IO) {
            store.setPlayed(episodeId, played)
        }
    }

    fun episode(id: String): PodcastEpisode? = synchronized(indexLock) { index[id] }

    suspend fun episodeById(id: String): PodcastEpisode? =
        withContext(Dispatchers.IO) { store.episode(id) }

    fun show(id: String): PodcastShow? = _shows.value.firstOrNull { it.id == id }

    fun reload() {
        scope.launch(Dispatchers.IO) { reloadNow() }
    }

    internal suspend fun reloadNow() {
        withContext(Dispatchers.IO) {
            reloadMutex.withLock {
                val loadedShows = store.shows()
                val continueEpisodes = store.continueListening()
                val recentEpisodes = store.recentEpisodes()
                _shows.value = loadedShows
                _continueListening.value = continueEpisodes
                _recent.value = recentEpisodes
                val subscribed = loadedShows.mapTo(HashSet()) { it.id }
                synchronized(indexLock) {
                    index.entries.removeAll { it.value.showId !in subscribed }
                    for (episode in recentEpisodes) index[episode.id] = episode
                    for (episode in continueEpisodes) index[episode.id] = episode
                }
            }
        }
    }

    private suspend fun fetch(
        url: String,
        etag: String,
        lastModified: String,
    ): PodcastFetchResult =
        try {
            source.fetch(url, etag, lastModified)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            PodcastFetchResult.Failure(
                error.message?.takeIf { it.isNotBlank() } ?: "feed request failed",
            )
        }

    private fun episodeFlow(showId: String): MutableStateFlow<List<PodcastEpisode>> =
        episodeFlows.computeIfAbsent(showId) { MutableStateFlow(emptyList()) }

    private fun publishEpisode(updated: PodcastEpisode) {
        episodeFlows[updated.showId]?.let { flow ->
            val current = flow.value
            val next = current.map { if (it.id == updated.id) updated else it }
            if (next != current) flow.value = next
        }
        val currentRecent = _recent.value
        val nextRecent = currentRecent.map { if (it.id == updated.id) updated else it }
        if (nextRecent != currentRecent) _recent.value = nextRecent
        val currentContinue = _continueListening.value
        val remaining = currentContinue.filterNot { it.id == updated.id }
        val candidates =
            if (updated.positionMs > 0L && !updated.played) remaining + updated else remaining
        val nextContinue =
            candidates
                .sortedWith(
                    compareByDescending<PodcastEpisode> { it.updatedAt }.thenBy { it.id },
                )
                .take(CONTINUE_LIMIT)
        if (nextContinue != currentContinue) _continueListening.value = nextContinue
    }

    private companion object {
        const val CONTINUE_LIMIT = 20
        const val PLAYED_RATIO = 0.95
    }
}
