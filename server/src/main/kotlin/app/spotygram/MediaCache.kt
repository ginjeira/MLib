package app.spotygram

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout

/** Resolves local media paths and fails closed outside the configured roots. */
object MediaPaths {
    fun confined(config: ServerConfig, path: String): File? =
        confinedToRoots(config.mediaRoots, path)

    /** Profile-scoped confinement: media must resolve strictly inside the profile root. */
    fun confinedToRoot(root: File, path: String): File? =
        confinedToRoots(listOfNotNull(runCatching { root.canonicalFile }.getOrNull()), path)

    fun confinedToRoots(roots: List<File>, path: String): File? {
        if (path.isBlank()) return null
        val canonical = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        return canonical.takeIf { candidate ->
            roots.any { root ->
                candidate.toPath().startsWith(root.toPath()) && candidate != root
            }
        }
    }
}

/** The cache's view of the library and TDLib, separate to keep races testable. */
interface MediaSource {
    fun track(trackId: String): Track?
    suspend fun file(track: Track): File?
    suspend fun evict(fileId: Int)
}

/**
 * Shared temporary cache on top of TDLib's file store. One download per
 * fileId, many readers; idle entries are closed before TDLib deletes the copy.
 */
class MediaCache(
    private val config: ServerConfig,
    private val source: MediaSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = config.cacheTtlMillis,
    private val maxBytes: Long = config.cacheMaxBytes,
    private val downloadTimeoutMillis: Long = config.downloadTimeoutMillis,
    private val maxDownloads: Int = config.maxConcurrentDownloads,
    private val enforceInBackground: Boolean = true,
) {
    companion object {
        private fun keyFor(track: Track): String =
            if (track.fileId != 0) "file:${track.fileId}" else "path:${track.path}"
    }

    sealed interface AcquireResult {
        data class Ready(val entry: Entry) : AcquireResult
        data object Unavailable : AcquireResult
        data object Busy : AcquireResult
    }

    class Entry(
        val trackId: String,
        val fileId: Int,
        val path: File,
        val size: Long,
    ) {
        @Volatile var readers: Int = 0
        @Volatile var lastUsed: Long = System.currentTimeMillis()
        @Volatile internal var closed: Boolean = false
        internal var cacheKey: String = ""
    }

    constructor(app: SpotygramApp, config: ServerConfig) : this(config, AppMediaSource(app, config))

    private val stateLock = Any()
    private val entries = HashMap<String, Entry>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val inFlight = HashSet<String>()
    // Per-fileId eviction claims, counted to keep one fileId blocked until every
    // pending deleteFile for it finishes. Guarded by stateLock.
    private val evicting = HashMap<Int, Int>()
    private val downloadGate = Semaphore(maxDownloads)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enforcing = AtomicBoolean(false)
    @Volatile private var closed = false

    fun close() {
        closed = true
        runCatching { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
    }

    fun start() {
        scope.launch {
            while (true) {
                delay(60_000)
                sweepNow()
            }
        }
    }

    /**
     * Returns a ready entry, an unavailable track, or Busy when a download is
     * already pending or the bounded download gate is saturated. The caller
     * must release a Ready entry.
     */
    suspend fun acquire(trackId: String): AcquireResult {
        val track = source.track(trackId) ?: return AcquireResult.Unavailable
        val key = keyFor(track)

        // A pending deleteFile owns this fileId; do not serve or redownload it
        // until the eviction claim is released.
        if (isEvicting(track.fileId)) return AcquireResult.Busy
        cached(key)?.let { return AcquireResult.Ready(it) }

        if (synchronized(stateLock) { key in inFlight }) return AcquireResult.Busy
        val lock = locks.computeIfAbsent(key) { Mutex() }
        if (!lock.tryLock()) return AcquireResult.Busy
        try {
            if (isEvicting(track.fileId)) return AcquireResult.Busy
            cached(key)?.let { return AcquireResult.Ready(it) }

            val alreadyDownloading =
                synchronized(stateLock) { !inFlight.add(key) }
            if (alreadyDownloading) return AcquireResult.Busy

            var permit = false
            try {
                permit = downloadGate.tryAcquire(100, TimeUnit.MILLISECONDS)
                if (!permit) return AcquireResult.Busy
                val file =
                    try {
                        withTimeout(downloadTimeoutMillis) { source.file(track) }
                    } catch (_: TimeoutCancellationException) {
                        null
                    } catch (error: CancellationException) {
                        throw error
                    }
                if (file == null || !file.isFile || file.length() <= 0) {
                    return AcquireResult.Unavailable
                }
                val entry = Entry(track.id, track.fileId, file, file.length())
                entry.readers = 1
                entry.lastUsed = clock()
                entry.cacheKey = key
                synchronized(stateLock) {
                    // Claim and insert are serialized on stateLock: an eviction
                    // that starts first blocks this insert; an insert that wins
                    // gives the entry a reader so it cannot be claimed.
                    if (isEvicting(track.fileId)) return AcquireResult.Busy
                    val raced = entries[key]
                    if (raced != null && !raced.closed) {
                        synchronized(raced) {
                            raced.readers++
                            raced.lastUsed = clock()
                        }
                        return AcquireResult.Ready(raced)
                    }
                    entries[key] = entry
                }
                requestEnforce()
                return AcquireResult.Ready(entry)
            } finally {
                synchronized(stateLock) { inFlight.remove(key) }
                if (permit) downloadGate.release()
            }
        } finally {
            lock.unlock()
        }
    }

    private fun isEvicting(fileId: Int): Boolean =
        fileId != 0 && synchronized(stateLock) { evicting.containsKey(fileId) }

    private fun requestEnforce() {
        // Tests disable background enforcement to exercise the sweep in isolation.
        if (!enforceInBackground || closed) return
        if (!enforcing.compareAndSet(false, true)) return
        scope.launch {
            try {
                enforceLimitNow()
            } finally {
                enforcing.set(false)
            }
        }
    }

    /** Returns a live cached entry and increments its reader count. */
    private fun cached(key: String): Entry? {
        while (true) {
            val entry =
                synchronized(stateLock) {
                    entries[key] ?: return null
                }
            synchronized(entry) {
                if (!entry.closed && entry.path.isFile && entry.path.length() > 0) {
                    entry.readers++
                    entry.lastUsed = clock()
                    return entry
                }
                if (!entry.closed) entry.closed = true
            }
            // Keep a tombstoned entry visible until its deleteFile completes;
            // otherwise a concurrent acquire could reuse the file mid-delete.
            val keep = synchronized(stateLock) {
                val current = entries[key]
                when {
                    current !== entry -> false
                    entry.fileId != 0 && evicting.containsKey(entry.fileId) -> true
                    else -> {
                        entries.remove(key, entry)
                        false
                    }
                }
            }
            if (keep) return null
        }
    }

    fun release(entry: Entry) {
        synchronized(entry) {
            if (entry.readers > 0) entry.readers--
            entry.lastUsed = clock()
        }
        // A reader may have been holding the last reference while the cache was
        // over its byte ceiling; retry the limit now that it is idle.
        if (!entry.closed) {
            val overLimit = synchronized(stateLock) {
                entries.values.sumOf { it.size } > maxBytes
            }
            if (overLimit) requestEnforce()
        }
    }

    fun stats(): String = synchronized(stateLock) {
        val count = entries.size
        val bytes = entries.values.sumOf { it.size }
        val readers = entries.values.sumOf { it.readers }
        "{\"entries\":$count,\"bytes\":$bytes,\"readers\":$readers}"
    }

    /**
     * Claims entries idle past the TTL, evicts their files, then enforces the
     * byte ceiling. The periodic 60s sweep uses this, so the cap is honored
     * even when no new acquire happens to trigger it.
     */
    internal suspend fun sweepNow() {
        val cutoff = clock() - ttlMillis
        val victims = mutableListOf<Entry>()
        synchronized(stateLock) {
            for (entry in entries.values) {
                if (claimIdle(entry, cutoff)) victims += entry
            }
        }
        victims.forEach { evict(it) }
        enforceLimitNow()
    }

    /** Evicts idle entries until the byte ceiling is respected. */
    internal suspend fun enforceLimitNow() {
        val victims = mutableListOf<Entry>()
        synchronized(stateLock) {
            var total = entries.values.filter { !it.closed }.sumOf { it.size }
            if (total <= maxBytes) return
            val idle =
                entries.values
                    .filter { synchronized(it) { !it.closed && it.readers == 0 } }
                    .sortedBy { it.lastUsed }
            for (entry in idle) {
                if (total <= maxBytes) break
                if (claimIdle(entry, Long.MAX_VALUE)) {
                    total -= entry.size
                    victims += entry
                }
            }
        }
        victims.forEach { evict(it) }
    }

    /**
     * Tombstones [entry] for eviction. The entry stays in [entries] until
     * [evict] finishes so acquire can see the claim and stay out of the way.
     */
    private fun claimIdle(entry: Entry, cutoff: Long): Boolean = synchronized(stateLock) {
        synchronized(entry) {
            if (!entry.closed && entry.readers == 0 && entry.lastUsed < cutoff) {
                entry.closed = true
                if (entry.fileId != 0) {
                    evicting[entry.fileId] = (evicting[entry.fileId] ?: 0) + 1
                }
                true
            } else {
                false
            }
        }
    }

    private fun keyFor(entry: Entry): String =
        entry.cacheKey.ifEmpty {
            if (entry.fileId != 0) "file:${entry.fileId}" else "path:${entry.path.path}"
        }

    private suspend fun evict(entry: Entry) {
        try {
            // Local user files (fileId == 0) are never deleted by the cache.
            if (entry.fileId != 0) {
                val safeToDelete = synchronized(stateLock) {
                    entries[keyFor(entry)] === entry &&
                        synchronized(entry) { entry.closed && entry.readers == 0 } &&
                        entries.values.none { other ->
                            other !== entry &&
                                other.fileId == entry.fileId &&
                                synchronized(other) { !other.closed && other.readers > 0 }
                        }
                }
                // The eviction claim stays held across deleteFile. Re-checking
                // here prevents a file shared with another live entry from
                // being removed underneath its reader.
                if (safeToDelete) runCatching { source.evict(entry.fileId) }
            }
        } finally {
            synchronized(stateLock) {
                entries.remove(keyFor(entry), entry)
                if (entry.fileId != 0) {
                    val remaining = (evicting[entry.fileId] ?: 0) - 1
                    if (remaining > 0) evicting[entry.fileId] = remaining else evicting.remove(entry.fileId)
                }
            }
        }
    }
}

/** Production source: library lookups, TDLib downloads and confined paths. */
internal class AppMediaSource(
    private val app: SpotygramApp,
    private val roots: List<File>,
) : MediaSource {
    constructor(app: SpotygramApp, config: ServerConfig) : this(app, config.mediaRoots)

    override fun track(trackId: String): Track? = app.library.state.value.byId[trackId]

    override suspend fun file(track: Track): File? {
        if (track.path.isNotBlank()) {
            MediaPaths.confinedToRoots(roots, track.path)
                ?.takeIf { it.isFile && it.length() > 0 }
                ?.let { return it }
        }
        if (track.fileId == 0) return null
        completeFile(track.fileId)?.let { return it }
        try {
            app.telegram.download(track.fileId, priority = 32)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return null
        }
        while (true) {
            completeFile(track.fileId)?.let { return it }
            delay(200)
        }
    }

    private fun completeFile(fileId: Int): File? {
        val state = app.telegram.files[fileId] ?: return null
        if (!state.complete || state.path.isBlank()) return null
        return MediaPaths.confinedToRoots(roots, state.path)
            ?.takeIf { it.isFile && it.length() > 0 }
    }

    override suspend fun evict(fileId: Int) {
        if (fileId == 0) return
        runCatching {
            app.telegram.request(
                json("deleteFile", "file_id" to fileId),
                timeout = 10_000,
            )
        }
    }
}

/** Per-profile media source confined strictly to the profile's own directory. */
internal class ProfileMediaSource(
    private val app: SpotygramApp,
    private val profileRoot: File,
) : MediaSource by AppMediaSource(app, listOf(profileRoot.canonicalFile))
