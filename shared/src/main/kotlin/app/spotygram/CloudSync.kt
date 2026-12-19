package app.spotygram

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class SyncState(val phase: String = "offline", val lastSync: Long = 0, val error: String = "")

/** Encryption was introduced in protocol v4 and remains mandatory in every later format. */
internal fun syncFormatUsesEncryption(format: Int): Boolean = format >= 4

internal fun ignoredChannelIds(value: String): Set<Long> =
    value.split(',').mapNotNull { it.toLongOrNull() }.toSet()

internal fun mergeIgnoredChannels(value: String, added: Collection<Long>): String =
    (ignoredChannelIds(value) + added.filter { it != 0L })
        .distinct()
        .sorted()
        .joinToString(",")

internal const val SYNC_MAX_COMPRESSED = 32 * 1024 * 1024
internal const val SYNC_MAX_EXPANDED = 128 * 1024 * 1024
internal const val SYNC_DELTA_MAX_RECORDS = 1500
internal const val SYNC_DELTA_MAX_BYTES = 768 * 1024

/** Conservative estimate of one encoded record row, used only to bound delta packet size. */
internal fun syncRecordEncodedSize(record: LibrarySync.Record): Long =
    record.key.toByteArray(Charsets.UTF_8).size.toLong() +
        record.value.toByteArray(Charsets.UTF_8).size.toLong() + 64L

/**
 * Selects one bounded delta batch. It always contains at least one record even when a single
 * record is larger than [maxBytes], so an oversized record fails visibly instead of being
 * skipped or looping forever.
 */
internal fun syncDeltaBatch(
    records: List<LibrarySync.Record>,
    maxRecords: Int = SYNC_DELTA_MAX_RECORDS,
    maxBytes: Long = SYNC_DELTA_MAX_BYTES.toLong(),
): List<LibrarySync.Record> {
    if (records.isEmpty()) return emptyList()
    require(maxRecords > 0 && maxBytes > 0)
    val batch = mutableListOf<LibrarySync.Record>()
    var bytes = 0L
    for (record in records) {
        val size = syncRecordEncodedSize(record)
        if (
            batch.isNotEmpty() &&
                (batch.size >= maxRecords || bytes + size > maxBytes)
        ) break
        batch += record
        bytes += size
        if (batch.size >= maxRecords) break
    }
    return batch
}

/** Splits records in order without loss/duplication for chunked delta sends. */
internal fun syncDeltaBatches(
    records: List<LibrarySync.Record>,
    maxRecords: Int = SYNC_DELTA_MAX_RECORDS,
    maxBytes: Long = SYNC_DELTA_MAX_BYTES.toLong(),
): List<List<LibrarySync.Record>> {
    val batches = mutableListOf<List<LibrarySync.Record>>()
    var remaining = records
    while (remaining.isNotEmpty()) {
        val batch = syncDeltaBatch(remaining, maxRecords, maxBytes)
        batches += batch
        remaining = remaining.drop(batch.size)
    }
    return batches
}

/**
 * One event-driven worker uses the existing TDLib connection; Telegram owns transport and storage.
 */
internal class SyncPayloadTooLargeException(message: String) : Exception(message)

/** Global receive-side ceilings; a single packet is already bounded by its own decoder. */
internal const val SYNC_MAX_INCOMING_RECORDS = 300_000
internal const val SYNC_MAX_INCOMING_BYTES = 128 * 1024 * 1024

/**
 * Accumulates records from every incoming packet for one room. It enforces a global
 * count/byte ceiling so several individually valid snapshots cannot amplify memory use.
 */
internal class SyncIncomingBuffer(
    private val maxRecords: Int = SYNC_MAX_INCOMING_RECORDS,
    private val maxBytes: Int = SYNC_MAX_INCOMING_BYTES,
) {
    private val records = linkedMapOf<String, LibrarySync.Record>()
    private var bytes = 0L

    val size: Int
        get() = records.size

    fun offer(record: LibrarySync.Record) {
        val existing = records[record.key]
        if (!record.supersedes(existing)) return
        val nextBytes =
            bytes - encodedSize(existing) + encodedSize(record)
        if (records.size + (if (existing == null) 1 else 0) > maxRecords)
            throw SyncPayloadTooLargeException("Sync payload too large")
        if (nextBytes > maxBytes) throw SyncPayloadTooLargeException("Sync payload too large")
        records[record.key] = record
        bytes = nextBytes
    }

    fun values(): Collection<LibrarySync.Record> = records.values

    private fun encodedSize(record: LibrarySync.Record?): Long =
        record?.let { (it.key.length + it.value.length).toLong() } ?: 0L
}

/**
 * Encodes a packet incrementally and aborts as soon as the plain JSON would exceed
 * [maxPlain]. This avoids materialising a full expanded JSONArray/string before checking.
 */
internal fun encodeSyncPacket(
    account: Long,
    kind: String,
    through: Long,
    records: List<LibrarySync.Record>,
    maxPlain: Int = SYNC_MAX_EXPANDED,
): ByteArray {
    val output = ByteArrayOutputStream(minOf(maxPlain, 64 * 1024))
    var size = 0
    fun write(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (size + bytes.size > maxPlain) {
            throw SyncPayloadTooLargeException("Sync payload too large")
        }
        output.write(bytes)
        size += bytes.size
    }
    write(
        "{\"format\":${SyncProtocol.FORMAT},\"account\":$account," +
            "\"kind\":${JSONObject.quote(kind)},\"through\":$through,\"records\":["
    )
    LibrarySync.sanitizeRecords(records).forEachIndexed { index, record ->
        if (index > 0) write(",")
        write(record.json().toString())
    }
    write("]}")
    return output.toByteArray()
}

/** Rejects compressed output as soon as it exceeds the protocol ceiling. */
private class LimitedByteArrayOutputStream(private val limit: Int) :
    ByteArrayOutputStream(minOf(limit, 64 * 1024)) {
    override fun write(b: Int) {
        if (size() + 1 > limit) throw SyncPayloadTooLargeException("Sync payload too large")
        super.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (size() + len > limit) throw SyncPayloadTooLargeException("Sync payload too large")
        super.write(b, off, len)
    }
}

/** The channel exists but was written with a different 256-bit key. */
private class SyncKeyMismatchException(message: String) : Exception(message)

/** Restore-only needs an existing storage channel; creating one is never implicit. */
class CloudSyncUnavailableException(message: String) : Exception(message)

/** A different sync key is already configured on this device. */
class SyncKeyConflictException(message: String) : IllegalArgumentException(message)

/** A recovery code is malformed or does not encode a 32-byte sync key. */
class SyncInvalidRecoveryCodeException(message: String) : IllegalArgumentException(message)

class CloudSync(private val app: SpotygramApp) {
    val state = MutableStateFlow(SyncState())
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val scope =
        CoroutineScope(app.scope.coroutineContext + SupervisorJob(app.scope.coroutineContext[Job]))
    private var worker: Job? = null
    private var retry: Job? = null
    private var maintenance: Job? = null
    private var connected = false
    private var initialized = false
    private var failures = 0
    private var retryAt = 0L
    private var floodAt = 0L
    @Volatile private var enabledFlag: Boolean = app.prefs.getBoolean(ENABLED_PREF_KEY, true)
    @Volatile private var restoreOnlyFlag: Boolean =
        app.prefs.getBoolean(RESTORE_ONLY_PREF_KEY, false)
    val enabled: Boolean
        get() = enabledFlag
    val restoreOnly: Boolean
        get() = restoreOnlyFlag
    private var rooms = emptyList<Long>()
    private val inspected = mutableSetOf<Long>()
    private var lastPreferences = emptyMap<String, String>()
    private val store
        get() = app.library.sync

    private val telegram
        get() = app.telegram

    private val prefix = "${SyncProtocol.CAPTION_PREFIX}/${SyncProtocol.FORMAT}"
    private val marker = "mlib-storage/1"
    companion object {
        const val ENABLED_PREF_KEY = "cloud_sync_enabled"
        const val RESTORE_ONLY_PREF_KEY = "cloud_sync_restore_only"
    }
    private val heads = mutableMapOf<Long, List<JSONObject>>()
    // A full library snapshot is one message. Keep a generous ceiling for large libraries,
    // while still bounding memory and decompression. Libraries that exceed it need a future
    // chunked-snapshot protocol revision rather than an unbounded retry loop.
    private val maxCompressed = SYNC_MAX_COMPRESSED
    private val maxExpanded = SYNC_MAX_EXPANDED

    init {
        scope.launch {
            while (runCatching { app.library }.isFailure) delay(20)
            for (ignored in store.changes) signal()
        }
        scope.launch {
            while (runCatching { app.telegram }.isFailure) delay(20)
            for (ignored in telegram.cloudUpdates) signal()
        }
    }

    fun signal() {
        signals.trySend(Unit)
    }

    fun setEnabled(value: Boolean) {
        enabledFlag = value
        if (value) restoreOnlyFlag = false
        val editor = app.prefs.edit().putBoolean(ENABLED_PREF_KEY, value)
        if (value) editor.putBoolean(RESTORE_ONLY_PREF_KEY, false)
        editor.commit()
        if (!value) {
            worker?.cancel()
            worker = null
            retry?.cancel()
            retry = null
            maintenance?.cancel()
            maintenance = null
            initialized = false
            retryAt = 0
            failures = 0
            state.value = state.value.copy(phase = "disabled", error = "")
        } else {
            if (state.value.phase == "disabled") {
                state.value = state.value.copy(phase = "offline", error = "")
            }
            if (connected) startWorker()
            signal()
        }
    }

    fun setRestoreOnly(value: Boolean) {
        restoreOnlyFlag = value
        app.prefs.edit().putBoolean(RESTORE_ONLY_PREF_KEY, value).commit()
    }

    fun enable() {
        setEnabled(true)
        connection(true)
        signal()
    }

    private fun startWorker() {
        if (worker?.isActive == true) return
        worker =
            scope.launch(Dispatchers.IO) {
                for (ignored in signals) {
                    if (!connected || !enabledFlag) continue
                    if (System.currentTimeMillis() < retryAt) continue
                    delay(800)
                    while (signals.tryReceive().isSuccess) {
                        /* Coalesce a burst of library and native events. */
                    }
                    try {
                        if (app.platform.syncEncryptionKey() == null) {
                            state.value = SyncState("key_required")
                            continue
                        }
                        synchronize()
                        failures = 0
                        retry?.cancel()
                        retry = null
                        retryAt = 0
                    } catch (e: SyncPayloadTooLargeException) {
                        initialized = false
                        state.value =
                            state.value.copy(
                                phase = "error",
                                error = tr(R.string.sync_payload_too_large),
                            )
                        retry?.cancel()
                        retry = null
                        // Do not spin on a library that cannot fit the protocol bound.
                        // The explicit repair action resets this gate.
                        retryAt = Long.MAX_VALUE
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        initialized = false
                        failures++
                        state.value = state.value.copy(phase = "error", error = friendly(e))
                        retry?.cancel()
                        val flood =
                            Regex(
                                    "(?:FLOOD_WAIT_|retry after )([0-9]+)",
                                    RegexOption.IGNORE_CASE,
                                )
                                .find(e.message.orEmpty())
                                ?.groupValues
                                ?.get(1)
                                ?.toLongOrNull()
                                ?.coerceAtMost(Int.MAX_VALUE.toLong())
                                ?.times(1000)
                        val wait =
                            maxOf(
                                flood ?: 0L,
                                minOf(900_000L, 15_000L * (1L shl minOf(failures, 5))),
                            )
                        retryAt = System.currentTimeMillis() + wait
                        if (flood != null) {
                            floodAt = System.currentTimeMillis() + flood
                            store.meta("flood/${store.account}", floodAt.toString())
                        }
                        retry = scope.launch {
                            delay(wait)
                            signal()
                        }
                    }
                }
            }
    }

    fun connection(ready: Boolean) {
        connected = ready
        if (!ready) {
            worker?.cancel()
            worker = null
            retry?.cancel()
            retry = null
            maintenance?.cancel()
            maintenance = null
            initialized = false
            state.value = state.value.copy(phase = "offline")
        } else if (!enabledFlag) {
            worker?.cancel()
            worker = null
            retry?.cancel()
            retry = null
            maintenance?.cancel()
            maintenance = null
            initialized = false
            state.value = state.value.copy(phase = "disabled", error = "")
        } else {
            startWorker()
            signal()
        }
    }

    fun retryAfterSeconds(now: Long = System.currentTimeMillis()): Long =
        if (now < floodAt) ((floodAt - now + 999) / 1000).coerceAtLeast(1) else 0

    suspend fun refreshFloodDeadline() {
        val user = store.account
        if (user == 0L) return
        val persisted = store.meta("flood/$user").toLongOrNull() ?: return
        if (persisted > floodAt) floodAt = persisted
    }

    fun resetBackoff() {
        retry?.cancel()
        retry = null
        retryAt = 0
        failures = 0
    }

    fun retry(): Boolean {
        if (retryAfterSeconds() > 0) return false
        resetBackoff()
        val nextPhase =
            if (state.value.phase == "error") {
                if (connected && enabledFlag) "syncing" else "offline"
            } else state.value.phase
        state.value = state.value.copy(phase = nextPhase, error = "")
        if (connected && enabledFlag) startWorker()
        signal()
        return true
    }

    suspend fun diagnostics(): SyncCollectionDiagnostics = store.diagnostics()

    val keyConfigured: Boolean
        get() = runCatching { app.platform.syncEncryptionKey() != null }.getOrDefault(false)

    suspend fun pendingCount(): Int =
        runCatching { app.library.sync.pendingCount() }.getOrDefault(0)

    /** Returns a portable recovery code; it is never sent to Telegram. */
    fun recoveryCode(): String? =
        app.platform.syncEncryptionKey()?.let {
            Base64.getUrlEncoder().withoutPadding().encodeToString(it)
        }

    /** First device creates the shared key. Other devices must import this exact code. */
    fun createRecoveryCode(): String {
        val existing = app.platform.syncEncryptionKey()
        if (existing != null) return Base64.getUrlEncoder().withoutPadding().encodeToString(existing)
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        app.platform.storeSyncEncryptionKey(key)
        signal()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key)
    }

    /** Creates a fresh key, refusing to return an already-configured device's key. */
    fun createRecoveryCodeStrict(): String {
        if (app.platform.syncEncryptionKey() != null) {
            throw SyncKeyConflictException(tr(R.string.sync_recovery_already_configured))
        }
        return createRecoveryCode()
    }

    fun importRecoveryCode(code: String) {
        val normalized = code.filterNot { it.isWhitespace() }
        if (normalized.isEmpty()) {
            throw SyncInvalidRecoveryCodeException(tr(R.string.sync_recovery_invalid))
        }
        val key =
            try {
                Base64.getUrlDecoder().decode(normalized)
            } catch (_: IllegalArgumentException) {
                throw SyncInvalidRecoveryCodeException(tr(R.string.sync_recovery_invalid))
            }
        if (key.size != 32) {
            throw SyncInvalidRecoveryCodeException(tr(R.string.sync_recovery_invalid))
        }
        val existing = app.platform.syncEncryptionKey()
        if (existing != null && !existing.contentEquals(key)) {
            throw SyncKeyConflictException(tr(R.string.sync_recovery_already_configured))
        }
        if (existing == null) app.platform.storeSyncEncryptionKey(key)
        signal()
    }

    private fun requireSyncKey(): ByteArray =
        app.platform.syncEncryptionKey() ?: error(tr(R.string.sync_key_not_configured))

    private fun associatedData(kind: String, through: Long): ByteArray =
        SyncProtocol.associatedData(store.account, kind, through)

    private suspend fun ignoredChannels(): Set<Long> =
        ignoredChannelIds(store.meta("ignored-channels"))

    private suspend fun ignoreChannels(ids: Collection<Long>) {
        val merged = mergeIgnoredChannels(store.meta("ignored-channels"), ids)
        if (merged.isNotEmpty()) store.meta("ignored-channels", merged)
    }

    suspend fun stop() {
        connected = false
        worker?.cancelAndJoin()
        worker = null
        retry?.cancelAndJoin()
        retry = null
        maintenance?.cancelAndJoin()
        maintenance = null
        for (room in rooms) runCatching { telegram.request(json("closeChat", "chat_id" to room)) }
        initialized = false
        rooms = emptyList()
        inspected.clear()
        heads.clear()
        lastPreferences = emptyMap()
        failures = 0
        retryAt = 0
        floodAt = 0
        telegram.storageChats.clear()
        state.value = SyncState()
    }

    suspend fun close() {
        stop()
        scope.coroutineContext[Job]?.cancelAndJoin()
    }

    /**
     * Forget the discovered private channel so the next sync creates a fresh one. This is
     * intentionally explicit: automatically creating a replacement when a channel is
     * temporarily unavailable would silently split the library across two channels.
     *
     * When [clearKey] is true the device also forgets its local sync key. The local library
     * is not modified, but other devices must import the new recovery code before they can
     * read the new channel.
     */
    suspend fun repairStorage(clearKey: Boolean = false) {
        val wasConnected = connected
        val user = store.account
        // The old channel keeps packets encrypted with the old key. Forget it explicitly,
        // otherwise discovery finds it again and every sync fails to decrypt it.
        ignoreChannels(
            rooms + listOfNotNull(store.meta("channel/$user")?.toLongOrNull())
        )
        stop()
        if (user != 0L) store.removeMeta("channel/$user")
        if (clearKey) app.platform.clearSyncEncryptionKey()
        inspected.clear()
        if (wasConnected) connection(true)
        signal()
    }

    private suspend fun synchronize() {
        app.awaitLibrary()
        state.value = state.value.copy(phase = "syncing", error = "")
        if (!initialized) {
            val user = telegram.request(json("getMe")).getLong("id")
            store.bind(user)
            floodAt = store.meta("flood/$user").toLongOrNull() ?: 0
            if (floodAt > System.currentTimeMillis())
                throw TelegramException(
                    429,
                    "FLOOD_WAIT_${(floodAt - System.currentTimeMillis() + 999) / 1000}",
                )
            rooms = discover(user)
            telegram.storageChats.addAll(rooms)
            for (room in rooms) {
                quiet(room)
                telegram.request(json("openChat", "chat_id" to room))
            }
            initialized = true
        }
        // A second first-run client can create another room before either creation is visible.
        val newRoom = telegram.channelChats.any { it !in inspected }
        if (newRoom) {
            val found = discover(store.account)
            if (found != rooms) {
                rooms = found
                telegram.storageChats.addAll(rooms)
                for (room in rooms) {
                    quiet(room)
                    telegram.request(json("openChat", "chat_id" to room))
                }
            }
        }
        val changed = linkedSetOf<String>()
        heads.clear()
        for (room in rooms) changed += read(room)
        applyPreferences()
        if (changed.isNotEmpty())
            withContext(Dispatchers.Main.immediate) { app.cloudLibraryChanged(changed) }
        val room = rooms.first()
        for (storage in rooms) {
            finishCleanup(storage)
            val checkpoint = store.meta("snapshot2/$storage").toLongOrNull() ?: 0L
            // Snapshots are only for initial room setup/empty history. Established rooms
            // drain pending edits as bounded delta batches even when the queue is huge.
            if (checkpoint == 0L) {
                snapshot(storage)
            } else if (storage == room) {
                // Large pending queues are drained with bounded delta batches. Never fall
                // back to a full snapshot just because the queue is large: snapshots are only
                // for initial room setup/empty history (or explicit channel repair).
                while (true) {
                    val pending =
                        store.records(pending = true, limit = SYNC_DELTA_MAX_RECORDS)
                    if (pending.isEmpty()) break
                    val batch = syncDeltaBatch(pending)
                    send(storage, batch, snapshot = false)
                    store.acknowledge(batch)
                    dirty(storage, System.currentTimeMillis())
                    if (pending.size < SYNC_DELTA_MAX_RECORDS && batch.size == pending.size) break
                }
                if (store.records(pending = true, limit = 1).isNotEmpty()) signal()
            }
        }
        maintenance?.cancel()
        maintenance = null
        quiet(room)
        val remaining = runCatching { store.pendingCount() }.getOrDefault(0)
        if (remaining > 0) {
            // A bounded delta batch, a snapshot boundary or a concurrent local edit can
            // leave outbound records behind. Keep syncing and schedule another pass
            // instead of reporting ready/lastSync while work remains.
            state.value = state.value.copy(phase = "syncing", error = "")
            signal()
        } else {
            val now = System.currentTimeMillis()
            store.meta("last_sync/${store.account}", now.toString())
            state.value = SyncState("ready", now)
        }
    }

    private suspend fun snapshot(room: Long) {
        val all = store.snapshotRecords()
        val through = store.meta("cursor/$room").toLongOrNull() ?: 0L
        val sent = send(room, all, snapshot = true, through = through)
        store.acknowledge(all)
        checkpoint(room, sent.getLong("id"), through)
        finishCleanup(room)
    }

    private suspend fun dirty(room: Long, since: Long) {
        val existing = store.meta("dirty2/$room").toLongOrNull() ?: 0L
        if (existing == 0L || since < existing) store.meta("dirty2/$room", since.toString())
    }

    private suspend fun checkpoint(room: Long, id: Long, through: Long) {
        val previous = store.meta("through2/$room").toLongOrNull() ?: 0L
        val pending = store.meta("compact2/$room").toLongOrNull() ?: 0L
        store.meta(
            mapOf(
                "snapshot2/$room" to id.toString(),
                "through2/$room" to maxOf(previous, through).toString(),
                "compact2/$room" to maxOf(pending, through).toString(),
                "dirty2/$room" to "0",
            )
        )
    }

    private suspend fun finishCleanup(room: Long) {
        val through = store.meta("compact2/$room").toLongOrNull() ?: 0L
        if (through == 0L) return
        compact(room, through)
        store.meta("compact2/$room", "0")
    }

    private fun protocol(message: JSONObject): Boolean {
        val caption =
            message.getJSONObject("content").optJSONObject("caption")?.optString("text").orEmpty()
        return (SyncProtocol.MIN_FORMAT..SyncProtocol.FORMAT).any {
            caption.startsWith("${SyncProtocol.CAPTION_PREFIX}/$it ${store.account} ")
        }
    }

    private suspend fun discover(user: Long): List<Long> {
        val ignored = ignoredChannels()
        val candidates = linkedSetOf<Long>()
        val remembered = store.meta("channel/$user").toLongOrNull()?.takeIf { it !in ignored }
        if (remembered != null) candidates += remembered
        for (list in listOf("chatListMain", "chatListArchive")) {
            while (true) {
                try {
                    telegram.request(json("loadChats", "chat_list" to json(list), "limit" to 100))
                } catch (e: TelegramException) {
                    if (e.code != 404) throw e
                    break
                }
            }
        }
        val search =
            telegram
                .request(json("searchChatsOnServer", "query" to "mlib", "limit" to 100))
                .getJSONArray("chat_ids")
        for (i in 0 until search.length()) candidates += search.getLong(i)
        candidates += telegram.channelChats
        val valid = validStorageRooms(candidates, user, ignored)
        inspected.addAll(candidates)
        if (valid.isEmpty()) {
            require(remembered == null) { tr(R.string.sync_storage_missing) }
            val uid = UUID.randomUUID().toString()
            val chat =
                telegram.request(
                    json(
                        "createNewSupergroupChat",
                        "title" to "mlib-${uid.replace("-", "").take(12)}",
                        "is_forum" to false,
                        "is_channel" to true,
                        "description" to
                            "$marker\n${JSONObject().put("account", user).put("id", uid)}",
                        "message_auto_delete_time" to 0,
                        "for_import" to false,
                    )
                )
            valid += chat.getLong("id")
            inspected += chat.getLong("id")
        }
        val result = valid.distinct().sortedBy { -it }
        store.meta("channel/$user", result.first().toString())
        return result
    }

    /**
     * Restore-only path: incoming discovery/read/merge without creating a channel, sending
     * snapshots or deleting/compacting remote messages. The normal background worker is
     * stopped first so importing the recovery code cannot trigger outbound sync.
     */
    suspend fun restoreOnly(recoveryCode: String? = null) {
        stop()
        setEnabled(false)
        setRestoreOnly(true)
        if (recoveryCode != null) importRecoveryCode(recoveryCode)
        requireSyncKey()
        val user = telegram.request(json("getMe")).getLong("id")
        store.bind(user)
        floodAt = store.meta("flood/$user").toLongOrNull() ?: 0
        if (floodAt > System.currentTimeMillis())
            throw TelegramException(
                429,
                "FLOOD_WAIT_${(floodAt - System.currentTimeMillis() + 999) / 1000}",
            )
        val ignored = ignoredChannels()
        val candidates = linkedSetOf<Long>()
        val remembered = store.meta("channel/$user").toLongOrNull()?.takeIf { it !in ignored }
        if (remembered != null) candidates += remembered
        for (list in listOf("chatListMain", "chatListArchive")) {
            while (true) {
                try {
                    telegram.request(json("loadChats", "chat_list" to json(list), "limit" to 100))
                } catch (e: TelegramException) {
                    if (e.code != 404) throw e
                    break
                }
            }
        }
        val search =
            runCatching {
                    telegram
                        .request(json("searchChatsOnServer", "query" to "mlib", "limit" to 100))
                        .getJSONArray("chat_ids")
                }
                .getOrNull()
        if (search != null) for (i in 0 until search.length()) candidates += search.getLong(i)
        candidates += telegram.channelChats
        val valid = validStorageRooms(candidates, user, ignored)
        inspected.addAll(candidates)
        if (valid.isEmpty()) {
            throw CloudSyncUnavailableException("No existing CloudSync storage channel was found")
        }
        val result = valid.distinct().sortedBy { -it }
        rooms = result
        telegram.storageChats.addAll(result)
        store.meta("channel/$user", result.first().toString())
        heads.clear()
        val changed = linkedSetOf<String>()
        for (room in result) changed += read(room)
        applyPreferences()
        if (changed.isNotEmpty())
            withContext(Dispatchers.Main.immediate) { app.cloudLibraryChanged(changed) }
        val now = System.currentTimeMillis()
        store.meta("last_sync/${store.account}", now.toString())
        state.value = SyncState("ready", now)
    }

    private suspend fun validStorageRooms(
        candidates: Collection<Long>,
        user: Long,
        ignored: Set<Long>,
    ): MutableList<Long> {
        val valid = mutableListOf<Long>()
        for (id in candidates) {
            if (id in ignored) continue
            val chat =
                try {
                    telegram.request(json("getChat", "chat_id" to id))
                } catch (e: TelegramException) {
                    if (e.code in listOf(400, 404, 406)) continue
                    throw e
                }
            val type = chat.getJSONObject("type")
            if (type.kind() != "chatTypeSupergroup" || !type.optBoolean("is_channel")) continue
            val group = type.getLong("supergroup_id")
            val info =
                try {
                    telegram.request(json("getSupergroup", "supergroup_id" to group))
                } catch (e: TelegramException) {
                    if (e.code in listOf(400, 404, 406)) continue
                    throw e
                }
            if (info.getJSONObject("status").kind() != "chatMemberStatusCreator") continue
            val full =
                try {
                    telegram.request(json("getSupergroupFullInfo", "supergroup_id" to group))
                } catch (e: TelegramException) {
                    if (e.code in listOf(400, 404, 406)) continue
                    throw e
                }
            val description = full.getString("description")
            if (!description.startsWith("mlib-storage/")) continue
            require(description.startsWith("$marker\n")) { tr(R.string.sync_newer_version) }
            val identity = JSONObject(description.substringAfter('\n'))
            if (
                identity.getLong("account") == user &&
                    identity.optString("id").matches(Regex("[a-f0-9-]{36}"))
            )
                valid += id
        }
        return valid
    }

    private suspend fun quiet(room: Long) {
        val chat = telegram.request(json("getChat", "chat_id" to room))
        val settings = chat.getJSONObject("notification_settings")
        if (
            settings.optBoolean("use_default_mute_for", true) ||
                settings.optInt("mute_for") < 1_000_000
        ) {
            val muted =
                JSONObject(settings.toString())
                    .put("use_default_mute_for", false)
                    .put("mute_for", Int.MAX_VALUE)
                    .put("use_default_disable_pinned_message_notifications", false)
                    .put("disable_pinned_message_notifications", true)
                    .put("use_default_disable_mention_notifications", false)
                    .put("disable_mention_notifications", true)
            telegram.request(
                json(
                    "setChatNotificationSettings",
                    "chat_id" to room,
                    "notification_settings" to muted,
                )
            )
        }
        val positions = chat.optJSONArray("positions") ?: JSONArray()
        val archived =
            (0 until positions.length()).any {
                positions.getJSONObject(it).getJSONObject("list").kind() == "chatListArchive"
            }
        if (!archived)
            telegram.request(
                json("addChatToList", "chat_id" to room, "chat_list" to json("chatListArchive"))
            )
        if (chat.optInt("message_auto_delete_time") != 0)
            telegram.request(
                json(
                    "setChatMessageAutoDeleteTime",
                    "chat_id" to room,
                    "message_auto_delete_time" to 0,
                )
            )
    }

    private suspend fun read(room: Long): Set<String> {
        val previous = store.meta("cursor/$room").toLongOrNull() ?: 0L
        var covered = previous
        var from = 0L
        var newest = previous
        var stalled = 0
        var latestSnapshot = 0L
        var snapshotThrough = 0L
        val incoming = SyncIncomingBuffer()
        history@ while (true) {
            val messages =
                telegram
                    .request(
                        json(
                            "getChatHistory",
                            "chat_id" to room,
                            "from_message_id" to from,
                            "offset" to 0,
                            "limit" to 100,
                            "only_local" to false,
                        )
                    )
                    .getJSONArray("messages")
            if (messages.length() == 0) break
            if (from == 0L) heads[room] = List(messages.length()) { messages.getJSONObject(it) }
            var next = from
            for (i in 0 until messages.length()) {
                val message = messages.getJSONObject(i)
                if (message.optJSONObject("sending_state") != null) continue
                val id = message.getLong("id")
                newest = maxOf(newest, id)
                if (id <= covered) break@history
                if (from != 0L && id >= from) continue
                next = id
                val content = message.getJSONObject("content")
                if (content.kind() == "messageSupergroupChatCreate") break@history
                val caption = content.optJSONObject("caption")?.optString("text").orEmpty()
                if (!caption.startsWith("${SyncProtocol.CAPTION_PREFIX}/")) continue
                val format =
                    caption
                        .substringBefore(' ')
                        .removePrefix("${SyncProtocol.CAPTION_PREFIX}/")
                        .toIntOrNull()
                require(format != null && format in SyncProtocol.MIN_FORMAT..SyncProtocol.FORMAT) {
                    tr(R.string.sync_newer_version)
                }
                val (packet, records) =
                    try {
                        val packet = download(content, caption)
                        val through = packet.getLong("through")
                        require(through >= 0 && through < id)
                        require(packet.getString("kind") == "snapshot" || through == 0L)
                        val rows = packet.getJSONArray("records")
                        packet to
                            LibrarySync.decodeLenient(
                                rows,
                                legacy = format == 1,
                            )
                    } catch (e: Exception) {
                        if (
                            e is CancellationException ||
                                e is TelegramException ||
                                e is SyncKeyMismatchException ||
                                e is SyncPayloadTooLargeException
                        )
                            throw e
                        throw IllegalArgumentException(tr(R.string.sync_invalid_data), e)
                    }
                for (r in records) incoming.offer(r)
                if (packet.getString("kind") == "snapshot") {
                    covered = maxOf(covered, packet.getLong("through"))
                    if (format == SyncProtocol.FORMAT) {
                        latestSnapshot = maxOf(latestSnapshot, id)
                        snapshotThrough = maxOf(snapshotThrough, packet.getLong("through"))
                    }
                }
            }
            if (next == from) {
                require(++stalled <= 3) { tr(R.string.sync_history_incomplete) }
                delay(200)
            } else {
                from = next
                stalled = 0
            }
        }
        val changed = store.merge(incoming.values().toList())
        if (latestSnapshot != 0L) checkpoint(room, latestSnapshot, snapshotThrough)
        store.meta("cursor/$room", newest.toString())
        return changed
    }

    private suspend fun download(content: JSONObject, caption: String): JSONObject {
        val parts = caption.split(' ')
        val format = parts.firstOrNull()?.removePrefix("${SyncProtocol.CAPTION_PREFIX}/")?.toIntOrNull()
        require(
            parts.size == 6 &&
                format != null &&
                format in SyncProtocol.MIN_FORMAT..SyncProtocol.FORMAT &&
                parts[1].toLong() == store.account &&
                parts[2] in listOf("delta", "snapshot")
        )
        val file = content.getJSONObject("document").getJSONObject("document")
        require(file.getLong("size") in 1..maxCompressed.toLong()) {
            tr(R.string.sync_invalid_data)
        }
        val response =
            telegram.request(
                json(
                    "downloadFile",
                    "file_id" to file.getInt("id"),
                    "priority" to 4,
                    "offset" to 0,
                    "limit" to 0,
                    "synchronous" to true,
                ),
                timeout = 120_000,
            )
        val local = response.getJSONObject("local")
        require(local.getBoolean("is_downloading_completed")) {
            tr(R.string.sync_history_incomplete)
        }
        try {
            val bytes = File(local.getString("path")).readBytes()
            require(bytes.size == file.getLong("size").toInt() && digest(bytes) == parts[4]) {
                tr(R.string.sync_invalid_data)
            }
            val compressed =
                if (syncFormatUsesEncryption(format)) {
                    val through = parts[5].toLong()
                    try {
                        SyncCrypto.decrypt(bytes, requireSyncKey(), associatedData(parts[2], through))
                    } catch (e: AEADBadTagException) {
                        throw SyncKeyMismatchException(tr(R.string.sync_key_mismatch))
                    }
                } else bytes
            val plain =
                GZIPInputStream(compressed.inputStream()).use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= maxExpanded) {
                            tr(R.string.sync_invalid_data)
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            val packet = JSONObject(plain.toString(Charsets.UTF_8))
            require(
                packet.getInt("format") == format &&
                    packet.getLong("account") == store.account &&
                    packet.getString("kind") == parts[2] &&
                    packet.getLong("through") == parts[5].toLong()
            ) {
                tr(R.string.sync_invalid_data)
            }
            return packet
        } finally {
            // Metadata is already durable in SQLite; never accumulate a second document cache.
            runCatching { telegram.request(json("deleteFile", "file_id" to file.getInt("id"))) }
        }
    }

    private suspend fun send(
        room: Long,
        records: List<LibrarySync.Record>,
        snapshot: Boolean,
        through: Long = 0,
    ): JSONObject {
        val kind = if (snapshot) "snapshot" else "delta"
        val token = UUID.randomUUID().toString()
        val plain = encodeSyncPacket(store.account, kind, through, records)
        val compressed =
            LimitedByteArrayOutputStream(maxCompressed)
                .also { output -> GZIPOutputStream(output).use { it.write(plain) } }
                .toByteArray()
        val bytes = SyncCrypto.encrypt(compressed, requireSyncKey(), associatedData(kind, through))
        if (bytes.size > maxCompressed) throw SyncPayloadTooLargeException(tr(R.string.sync_payload_too_large))
        val directory = File(app.cacheDir, "sync").apply { check(isDirectory || mkdirs()) }
        val file = File(directory, "mlib-$token.mlib")
        file.writeBytes(bytes)
        try {
            return telegram.sendConfirmed(
                json(
                    "sendMessage",
                    "chat_id" to room,
                    "options" to
                        json(
                            "messageSendOptions",
                            "disable_notification" to true,
                            "from_background" to true,
                        ),
                    "input_message_content" to
                        json(
                            "inputMessageDocument",
                            "document" to
                                json(
                                    "inputDocument",
                                    "document" to
                                        json("inputFileLocal", "path" to file.absolutePath),
                                    "disable_content_type_detection" to true,
                                ),
                            "caption" to
                                json(
                                    "formattedText",
                                    "text" to
                                        "$prefix ${store.account} $kind $token ${digest(bytes)} $through",
                                ),
                        ),
                )
            )
        } finally {
            file.delete()
        }
    }

    private suspend fun compact(room: Long, through: Long) {
        if (through == 0L) return
        val ids = mutableListOf<Long>()
        var from = through
        var stalled = 0
        while (true) {
            val page =
                telegram
                    .request(
                        json(
                            "getChatHistory",
                            "chat_id" to room,
                            "from_message_id" to from,
                            "offset" to 0,
                            "limit" to 100,
                            "only_local" to false,
                        )
                    )
                    .getJSONArray("messages")
            if (page.length() == 0) break
            var next = from
            var beginning = false
            for (i in 0 until page.length()) {
                val message = page.getJSONObject(i)
                val id = message.getLong("id")
                next = minOf(next, id)
                if (message.getJSONObject("content").kind() == "messageSupergroupChatCreate")
                    beginning = true
                if (id <= through && protocol(message)) ids += id
            }
            if (beginning) break
            if (next == from) {
                require(++stalled <= 3) { tr(R.string.sync_history_incomplete) }
                delay(200)
            } else {
                from = next
                stalled = 0
            }
        }
        for (chunk in ids.distinct().chunked(100)) telegram.request(
            json(
                "deleteMessages",
                "chat_id" to room,
                "message_ids" to JSONArray(chunk),
                "revoke" to true,
            )
        )
    }

    private suspend fun applyPreferences() {
        val values = store.preferences()
        val serialized = values.mapValues { it.value.toString() }
        if (serialized == lastPreferences) return
        lastPreferences = serialized
        withContext(Dispatchers.Main.immediate) { app.applyCloudPreferences(values) }
    }

    private fun digest(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
