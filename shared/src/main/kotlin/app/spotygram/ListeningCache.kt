package app.spotygram

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

data class TemporaryAudio(val key: String, val remote: String, val path: String)

data class ListeningCacheState(
    val enabled: Boolean = false,
    val changing: Boolean = false,
    val deferred: Boolean = false,
)

/** Owns only playback-created temporary files. No directory scan or periodic cleanup. */
class ListeningCache(private val app: SpotygramApp) {
    val state =
        MutableStateFlow(ListeningCacheState(app.prefs.getBoolean("discard_listened", false)))
    private val guard = Any()

    private class Gate(val mutex: Mutex = Mutex(), var users: Int = 0)

    private val gates = mutableMapOf<String, Gate>()
    private val readers = mutableSetOf<Lease>()
    private val readerCount = MutableStateFlow(0)
    private var window = emptySet<String>()
    private var playbackReady = false
    private val pendingPins = mutableMapOf<String, Int>()
    private val failures = ConcurrentHashMap<String, Long>()
    private val cleanup = Mutex()
    private val signals = Channel<Unit>(Channel.CONFLATED)

    init {
        app.scope.launch(Dispatchers.IO) {
            for (signal in signals) {
                try {
                    cleanup.withLock { sweep() }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    state.update { it.copy(deferred = true) }
                }
            }
        }
    }

    fun signal() {
        signals.trySend(Unit)
    }

    fun retry() {
        failures.clear()
        signal()
    }

    fun setWindow(ids: List<String>) {
        synchronized(guard) { window = ids.toSet() }
        signal()
    }

    fun ready() {
        synchronized(guard) { playbackReady = true }
        signal()
    }

    fun setEnabled(enabled: Boolean, publish: Boolean = true) {
        if (state.value.changing || state.value.enabled == enabled) return
        val before = state.value.enabled
        state.update { it.copy(enabled = enabled, changing = true) }
        app.scope.launch {
            try {
                cleanup.withLock {
                    if (!enabled) app.library.retainTemporaryFiles()
                    withContext(Dispatchers.IO) {
                        check(app.prefs.edit().putBoolean("discard_listened", enabled).commit())
                        if (publish && !app.suppressCloudWrites)
                            app.library.sync.setting("discard_listened", enabled)
                    }
                    app.library.reload()
                }
                state.update { it.copy(changing = false, deferred = false) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                state.update { it.copy(enabled = before, changing = false, deferred = true) }
            }
            signal()
        }
    }

    private suspend fun <T> gated(key: String, block: suspend () -> T): T {
        val gate = synchronized(guard) { gates.getOrPut(key) { Gate() }.also { it.users++ } }
        try {
            return gate.mutex.withLock { block() }
        } finally {
            synchronized(guard) { if (--gate.users == 0) gates.remove(key) }
        }
    }

    inner class Lease(val fileId: Int, val path: String, val key: String) {
        private val released = AtomicBoolean(false)

        fun release() {
            if (key.isEmpty() || !released.compareAndSet(false, true)) return
            synchronized(guard) {
                readers.remove(this)
                readerCount.value = readers.size
            }
            signal()
        }
    }

    private fun lease(id: Int, path: String, key: String): Lease =
        synchronized(guard) {
            check(!app.musicCache.state.value.clearing) { tr(R.string.cache_clearing) }
            val lease = Lease(id, path, key)
            if (key.isNotEmpty()) {
                readers.add(lease)
                readerCount.value = readers.size
            }
            lease
        }

    /** Called on the loader's IO coroutine; there is no suspension after registering the lease. */
    suspend fun acquire(track: Track): Lease {
        check(!app.musicCache.state.value.clearing) { tr(R.string.cache_clearing) }
        if (track.imported) {
            check(track.local) { tr(R.string.audio_unavailable) }
            return lease(0, track.path, "")
        }
        if (track.fileKey.isNotEmpty()) {
            val local =
                gated(track.fileKey) {
                    if (!validAudioCopy(track.path, track.size)) return@gated null
                    classify(track, track.fileKey, track.remoteId, track.path, preexisting = true)
                    lease(0, track.path, track.fileKey)
                }
            if (local != null) return local
        } else if (validAudioCopy(track.path, track.size)) {
            // A legacy local copy has no trustworthy file identity: never delete it automatically.
            return lease(0, track.path, "legacy:${track.id}")
        }
        if (!track.available) {
            app.platform.logPlaybackError("cache-unavailable ${trackFailureLog(track)}")
            check(track.available) { tr(R.string.message_deleted_no_copy) }
        }
        val id =
            try {
                app.resolve(track)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                app.platform.logPlaybackError("cache-resolve ${trackFailureLog(track, e)}")
                throw e
            }
        val snapshot =
            try {
                app.telegram.files[id]
                    ?: run {
                        val result = app.telegram.request(json("getFile", "file_id" to id))
                        app.telegram.updateFile(result)
                        checkNotNull(app.telegram.files[id])
                    }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                app.platform.logPlaybackError("cache-file ${trackFailureLog(track, e)}")
                throw e
            }
        if (snapshot.key.isEmpty() || snapshot.remote.isEmpty()) {
            app.library.retainTracks(listOf(track.id))
            return lease(id, "", "unidentified:${track.id}")
        }
        return gated(snapshot.key) {
            val file = app.telegram.files[id] ?: snapshot
            check(file.key == snapshot.key)
            val latest = app.track(track.id) ?: track
            classify(latest, file.key, file.remote, file.path, file.downloaded > 0 || file.complete)
            val path = file.path.takeIf { file.complete && validAudioCopy(it, file.size) }.orEmpty()
            lease(if (path.isEmpty()) id else 0, path, file.key)
        }
    }

    private suspend fun classify(
        track: Track,
        key: String,
        remote: String,
        path: String,
        preexisting: Boolean,
    ) {
        val temporary = app.library.ownsTemporary(key)
        val pin = synchronized(guard) { pendingPins.keys.any { matches(it, key, path) } }
        if (
            !state.value.enabled ||
                state.value.changing ||
                pin ||
                track.saved ||
                app.library.savedCopy(key, path) ||
                (!temporary && preexisting) ||
                remote.isEmpty()
        ) {
            if (temporary || !track.saved) app.library.retainTracks(listOf(track.id))
        } else if (!temporary) {
            app.library.claimTemporary(TemporaryAudio(key, remote, path))
            // A pin or mode change may have completed while the journal write was suspended.
            val saved = app.library.savedCopy(key, path)
            val retaining = synchronized(guard) { pendingPins.keys.any { matches(it, key, path) } }
            if (saved || retaining || !state.value.enabled || state.value.changing)
                app.library.retainTracks(listOf(track.id))
        }
    }

    private fun matches(id: String, key: String, path: String): Boolean {
        val track = app.track(id) ?: return false
        return (key.isNotEmpty() && track.fileKey == key) ||
            (path.isNotEmpty() && track.path == path)
    }

    private fun isProtected(key: String, path: String): Boolean =
        synchronized(guard) {
            readers.any { it.key == key || (path.isNotEmpty() && it.path == path) } ||
                window.any { matches(it, key, path) } ||
                pendingPins.keys.any { matches(it, key, path) }
        }

    fun protectsFile(id: Int): Boolean {
        val file = app.telegram.files[id] ?: return false
        return isProtected(file.key, file.path) ||
            synchronized(guard) {
                readers.any { it.fileId == id } || window.any { app.track(it)?.fileId == id }
            }
    }

    suspend fun retain(ids: List<String>) {
        if (ids.isEmpty()) return
        synchronized(guard) { ids.forEach { pendingPins[it] = (pendingPins[it] ?: 0) + 1 } }
        try {
            cleanup.withLock {
                app.library.retainTracks(ids)
                app.library.reload()
            }
        } finally {
            synchronized(guard) {
                ids.forEach { id ->
                    val n = pendingPins.getValue(id) - 1
                    if (n == 0) pendingPins.remove(id) else pendingPins[id] = n
                }
            }
            signal()
        }
    }

    suspend fun awaitCleanup() {
        cleanup.withLock {}
    }

    suspend fun awaitReaders() {
        // Clearing is already set. Drain any lease registration that passed its check.
        synchronized(guard) {}
        withTimeout(10_000) { readerCount.first { it == 0 } }
    }

    suspend fun <T> exclusive(block: suspend () -> T): T = cleanup.withLock { block() }

    suspend fun removeCopy(track: Track) {
        val outcome = removeCopyOutcome(track, reload = true)
        if (!outcome.removed) {
            error(
                outcome.message.ifBlank {
                    when (outcome.reason) {
                        LocalRemovalReason.FILE_IN_USE -> tr(R.string.audio_in_use)
                        else -> tr(R.string.file_unavailable)
                    }
                }
            )
        }
    }

    internal suspend fun removeLibraryCopyOutcome(
        track: Track,
        excludeIds: Set<String> = setOf(track.id),
    ): CopyRemovalOutcome {
        if (app.library.hasRetainedLocalAlias(track, excludeIds)) {
            return CopyRemovalOutcome(true)
        }
        return removeCopyOutcome(track, reload = false, clearBindings = false, notifyRemoved = true)
    }

    internal suspend fun removeCopyOutcome(
        track: Track,
        reload: Boolean,
        clearBindings: Boolean = true,
        notifyRemoved: Boolean = true,
    ): CopyRemovalOutcome {
        if (track.imported)
            return CopyRemovalOutcome(false, LocalRemovalReason.UNSUPPORTED, tr(R.string.file_unavailable))
        val out = runCatching { app.cancelPendingDownloadsFor(listOf(track.id)) }
        if (out.isFailure) {
            val error = out.exceptionOrNull()
            if (error is CancellationException) throw error
        }
        val known = knownFile(track)
        val key =
            known?.key?.takeIf { it.isNotEmpty() }
                ?: track.fileKey.takeIf { it.isNotEmpty() }
                ?: "legacy:${track.id}"
        val effectiveKey = track.fileKey.ifBlank { known?.key.orEmpty() }
        val effectivePath = track.path.ifBlank { known?.path.orEmpty() }
        val paths =
            listOf(track.path, known?.path.orEmpty(), effectivePath)
                .filter { it.isNotBlank() }
                .distinct()
        val candidateId =
            known?.id ?: track.fileId.takeIf { it > 0 && app.telegram.files.containsKey(it) }
        val removed =
            cleanup.withLock {
                gated(key) {
                    if (!awaitUnprotected(key, paths, candidateId)) {
                        return@gated CopyRemovalOutcome(
                            false,
                            LocalRemovalReason.FILE_IN_USE,
                            tr(R.string.audio_in_use),
                        )
                    }
                    // Best-effort TDLib cancellation/deletion; never required for success.
                    if (candidateId != null && candidateId > 0) {
                        if (known?.active == true)
                            safeTelegramRequest(
                                json(
                                    "cancelDownloadFile",
                                    "file_id" to candidateId,
                                    "only_if_pending" to false,
                                )
                            )
                        if (
                            app.telegram.files.containsKey(candidateId) ||
                                known?.complete == true ||
                                (known?.downloaded ?: 0L) > 0L ||
                                known?.path?.isNotEmpty() == true
                        ) {
                            safeTelegramRequest(json("deleteFile", "file_id" to candidateId))
                        }
                    }
                    if (notifyRemoved) app.noteLocalCopyRemoved(track, candidateId, paths)
                    for (path in paths) {
                        val file = File(path)
                        if (!file.exists()) continue
                        if (!file.delete()) {
                            return@gated CopyRemovalOutcome(
                                false,
                                LocalRemovalReason.FILE_DELETE_FAILED,
                                tr(R.string.file_unavailable),
                            )
                        }
                    }
                    val cleanupResult =
                        runCatching {
                            if (clearBindings)
                                app.library.clearLocalCopy(
                                    track.copy(
                                        fileKey = effectiveKey,
                                        path = effectivePath,
                                    )
                                )
                            if (reload) app.library.reload()
                        }
                    cleanupResult.exceptionOrNull()?.let { error ->
                        if (error is CancellationException) throw error
                        return@gated CopyRemovalOutcome(
                            false,
                            LocalRemovalReason.DELETE_FAILED,
                            friendly(error),
                        )
                    }
                    CopyRemovalOutcome(true)
                }
            }
        signal()
        return removed
    }

    private fun knownFile(track: Track): FileState? {
        val files = app.telegram.files
        val pathHint = track.path
        val match =
            files.values.firstOrNull { file ->
                (track.fileKey.isNotEmpty() && file.key == track.fileKey) ||
                    (pathHint.isNotEmpty() && file.path == pathHint)
            }
        if (match != null) return match
        val id = track.fileId
        if (id > 0) {
            val file = files[id] ?: return null
            if (track.fileKey.isEmpty() || file.key.isEmpty() || file.key == track.fileKey)
                return file
        }
        return null
    }

    private fun protectedFor(
        key: String,
        paths: Collection<String>,
        fileId: Int?,
    ): Boolean {
        if (paths.any { isProtected(key, it) }) return true
        return synchronized(guard) {
            readers.any { reader ->
                (fileId != null && fileId > 0 && reader.fileId == fileId) ||
                    (reader.key.isNotEmpty() && reader.key == key) ||
                    (reader.path.isNotEmpty() && reader.path in paths)
            } ||
                window.any { id ->
                    val track = app.track(id)
                    track != null &&
                        ((fileId != null && fileId > 0 && track.fileId == fileId) ||
                            (key.isNotEmpty() &&
                                !key.startsWith("legacy:") &&
                                track.fileKey == key) ||
                            (track.path.isNotEmpty() && track.path in paths))
                } ||
                pendingPins.keys.any { id ->
                    val track = app.track(id)
                    track != null &&
                        ((key.isNotEmpty() &&
                            !key.startsWith("legacy:") &&
                            track.fileKey == key) ||
                            (track.path.isNotEmpty() && track.path in paths))
                }
        }
    }

    private suspend fun awaitUnprotected(
        key: String,
        paths: Collection<String>,
        fileId: Int?,
        timeoutMs: Long = 2_000L,
    ): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            if (!protectedFor(key, paths, fileId)) return true
            if (System.nanoTime() >= deadline) return false
            delay(10)
        }
    }

    private suspend fun safeTelegramRequest(request: JSONObject) {
        try {
            if (app.telegram.auth.value.type != "authorizationStateReady") return
            withTimeoutOrNull(1_000L) { app.telegram.request(request, timeout = 800L) }
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) return
            throw e
        } catch (_: Exception) {
        }
    }

    private fun allowed(): Boolean =
        state.value.enabled &&
            !state.value.changing &&
            synchronized(guard) { playbackReady } &&
            !app.musicCache.state.value.clearing &&
            app.telegram.auth.value.type == "authorizationStateReady"

    private suspend fun sweep() {
        if (!state.value.enabled && !state.value.changing) {
            // Recover a process death between a concurrent claim and disabling the mode.
            if (app.library.temporaryFiles().isNotEmpty()) {
                app.library.retainTemporaryFiles()
                app.library.reload()
            }
            failures.clear()
            return
        }
        if (!allowed()) return
        val entries = app.library.temporaryFiles()
        failures.keys.retainAll(entries.map { it.key }.toSet())
        var changed = false
        var attempted = 0
        var more = false
        for (entry in entries) {
            if (!allowed()) break
            if (
                isProtected(entry.key, entry.path) ||
                    (failures[entry.key] ?: 0) > System.nanoTime() / 1_000_000
            )
                continue
            if (attempted++ == 4) {
                more = true
                break
            }
            try {
                val result =
                    app.telegram.request(
                        json(
                            "getRemoteFile",
                            "remote_file_id" to entry.remote,
                            "file_type" to null,
                        ),
                        5_000,
                    )
                app.telegram.updateFile(result)
                val file = checkNotNull(app.telegram.files[result.getInt("id")])
                check(file.key == entry.key)
                gated(entry.key) {
                    if (!allowed() || isProtected(entry.key, file.path)) return@gated
                    if (app.library.savedCopy(entry.key, file.path)) {
                        val ids =
                            app.library.state.value.tracks
                                .filter { it.fileKey == entry.key }
                                .map { it.id }
                        app.library.retainTracks(ids)
                        changed = true
                        return@gated
                    }
                    if (file.path.isEmpty() && entry.path.isNotEmpty() && File(entry.path).exists())
                        error("Temporary file is not known to TDLib")
                    // TDLib drops its location before unlink, and its unlink result ignores errors.
                    // Keep the actual path durable until both native state and disk agree.
                    app.library.rememberTemporaryPath(entry.key, file.path)
                    if (!allowed() || isProtected(entry.key, file.path)) return@gated
                    if (file.active)
                        app.telegram.request(
                            json(
                                "cancelDownloadFile",
                                "file_id" to file.id,
                                "only_if_pending" to false,
                            ),
                            5_000,
                        )
                    if (!allowed() || isProtected(entry.key, file.path)) return@gated
                    if (file.downloaded > 0 || file.complete || file.path.isNotEmpty())
                        app.telegram.request(json("deleteFile", "file_id" to file.id), 5_000)
                    val after = app.telegram.request(json("getFile", "file_id" to file.id), 5_000)
                    app.telegram.updateFile(after)
                    val cleared = checkNotNull(app.telegram.files[file.id])
                    check(
                        cleared.key == entry.key &&
                            !cleared.complete &&
                            !cleared.active &&
                            cleared.downloaded == 0L
                    )
                    check(file.path.isEmpty() || !File(file.path).exists())
                    app.library.forgetTemporary(entry, file.path)
                    failures.remove(entry.key)
                    changed = true
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                failures[entry.key] = System.nanoTime() / 1_000_000 + 60_000
            }
        }
        if (changed) app.library.reload()
        state.update { it.copy(deferred = failures.isNotEmpty()) }
        if (more) signal()
    }
}
