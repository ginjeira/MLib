package app.spotygram

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import org.json.JSONObject

/**
 * TDLib reports connectionStateUpdating while it is connected and fetching updates.
 * Treating it as offline makes sync/refresh flip between offline and synced on every
 * update burst. Only waiting-for-network/connecting/proxy states are actually offline.
 */
fun telegramOnline(state: String): Boolean =
    state.isEmpty() || state == "connectionStateUpdating"

/**
 * Durable completion queue: the bounded `updates` channel may drop an event under load,
 * but a completed file remains here until its consumer acknowledges it.
 */
internal class FileCompletionQueue {
    private val pending = MutableStateFlow<Map<Int, String>>(emptyMap())
    val state: StateFlow<Map<Int, String>> = pending.asStateFlow()

    fun offer(id: Int, path: String) {
        pending.update { it + (id to path) }
    }

    fun take(id: Int, path: String? = null): Boolean {
        while (true) {
            val current = pending.value
            val stored = current[id] ?: return false
            if (path != null && stored != path) return false
            if (pending.compareAndSet(current, current - id)) return true
        }
    }

    fun clear() {
        pending.value = emptyMap()
    }
}

class Telegram(
    private val platform: Platform,
    private val scope: CoroutineScope,
    private val clearFileBindings: suspend () -> Unit,
) {
    val auth = MutableStateFlow(AuthState())
    val connection = MutableStateFlow("")
    val files = ConcurrentHashMap<Int, FileState>()
    val chats = ConcurrentHashMap<Long, ChatChoice>()
    internal val avatarSlots = Semaphore(2)
    val chatPhotos = ChatPhotos(this)
    val chatRevision = MutableStateFlow(0L)
    val recipientRevision = MutableStateFlow(0L)
    val chatFolders = MutableStateFlow<List<ShareFolder>>(emptyList())
    val fileRevision = MutableStateFlow(0L)
    // ACQ-05: acquisitions can produce thousands of audio updates while the UI
    // library writer is busy. Bound the queue and drop the oldest events instead
    // of growing without limit. Authentication, initialisation and connection
    // state travel on StateFlows, never on this channel; chat/message state is
    // reconciled by library reloads and history scans, so a dropped incremental
    // event cannot break login or startup.
    val updates =
        Channel<JSONObject>(capacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val fileCompletions = FileCompletionQueue()
    val cloudUpdates = Channel<Unit>(Channel.CONFLATED)
    val storageChats: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    val channelChats: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    // TDLib message IDs, including temporary outgoing IDs, are scoped to their chat.
    private val sendResults = ConcurrentHashMap<Pair<Long, Long>, JSONObject>()
    private val sendResultAt = ConcurrentHashMap<Pair<Long, Long>, Long>()
    // Identities a suspended sender is waiting for must survive result pruning.
    private val retainedSendResults = ConcurrentHashMap<Pair<Long, Long>, Int>()
    private val sendRevision = MutableStateFlow(0L)
    private val requests = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val sequence = AtomicLong()
    private val authenticating = AtomicBoolean()
    @Volatile private var client = 0
    private var receiving: Job? = null
    private val prefs = platform.preferences("settings")
    private val native
        get() = platform.tdlib

    private var networkObserver: AutoCloseable? = null

    private fun reportNetwork(type: String) {
        scope.launch { runCatching { request(json("setNetworkType", "type" to json(type))) } }
    }

    @Synchronized
    fun start() {
        if (client != 0) return
        auth.value = AuthState("starting", busy = true)
        native.execute(json("setLogVerbosityLevel", "new_verbosity_level" to 0).toString())
        client = native.createClientId()
        networkObserver = platform.observeNetwork(::reportNetwork)
        receiving =
            scope.launch(Dispatchers.IO) {
                while (isActive) {
                    val response = native.receive(0.5) ?: continue
                    val obj = JSONObject(response)
                    if (obj.optInt("@client_id", client) != client) continue
                    val extra = obj.optString("@extra")
                    if (extra.isNotEmpty()) requests.remove(extra)?.complete(obj)
                    when (obj.kind()) {
                        "updateChatFolders" -> {
                            val folders = obj.getJSONArray("chat_folders")
                            chatFolders.value =
                                (0 until folders.length()).map { i ->
                                    val folder = folders.getJSONObject(i)
                                    val name =
                                        folder
                                            .optJSONObject("name")
                                            ?.optJSONObject("text")
                                            ?.optString("text") ?: folder.optString("title")
                                    ShareFolder(folder.getInt("id"), name)
                                }
                        }
                        "updateAuthorizationState" ->
                            authorization(obj.getJSONObject("authorization_state"))
                        "updateConnectionState" ->
                            connection.value =
                                when (obj.getJSONObject("state").kind()) {
                                    "connectionStateReady" -> ""
                                    else -> obj.getJSONObject("state").kind()
                                }
                        "updateFile" -> updateFile(obj.getJSONObject("file"))
                        "updateNewChat" -> {
                            val chat = obj.getJSONObject("chat")
                            val type = chat.getJSONObject("type")
                            if (
                                type.kind() == "chatTypeSupergroup" && type.optBoolean("is_channel")
                            ) {
                                channelChats.add(chat.getLong("id"))
                                cloudUpdates.trySend(Unit)
                            }
                            if (chat.getJSONObject("type").kind() != "chatTypeSecret") {
                                rememberChat(chat)
                                updates.send(
                                    json(
                                        "updateChatTitle",
                                        "chat_id" to chat.getLong("id"),
                                        "title" to chat.getString("title"),
                                    )
                                )
                            }
                            if (chat.optString("title").startsWith("mlib-"))
                                cloudUpdates.trySend(Unit)
                        }
                        "updateChatTitle" -> {
                            val id = obj.getLong("chat_id")
                            chats.computeIfPresent(id) { _, chat ->
                                chat.copy(title = obj.getString("title"))
                            }
                            updates.send(obj)
                            if (
                                id in storageChats ||
                                    obj.optString("title").startsWith("mlib-")
                            )
                                cloudUpdates.trySend(Unit)
                        }
                        "updateChatPhoto" ->
                            chatPhotos.changed(obj.getLong("chat_id"), obj.optJSONObject("photo"))
                        "updateNewMessage" -> {
                            val message = obj.getJSONObject("message")
                            val content = message.optJSONObject("content")?.kind()
                            if (
                                (content == "messageAudio" || content == "messageDocument") &&
                                    message.optJSONObject("sending_state") == null
                            )
                                updates.send(obj)
                            if (obj.getJSONObject("message").optLong("chat_id") in storageChats)
                                cloudUpdates.trySend(Unit)
                        }
                        "updateMessageSendSucceeded",
                        "updateMessageSendFailed" -> {
                            val message = obj.getJSONObject("message")
                            val identity =
                                message.getLong("chat_id") to obj.getLong("old_message_id")
                            sendResults[identity] = obj
                            sendResultAt[identity] = System.currentTimeMillis()
                            pruneSendResults()
                            sendRevision.update { it + 1 }
                            if (obj.kind() == "updateMessageSendSucceeded") {
                                val content = message.optJSONObject("content")?.kind()
                                if (content == "messageAudio" || content == "messageDocument")
                                    updates.send(json("updateNewMessage", "message" to message))
                            }
                            cloudUpdates.trySend(Unit)
                        }
                        "updateMessageContent",
                        "updateDeleteMessages" -> {
                            updates.send(obj)
                            if (obj.optLong("chat_id") in storageChats) cloudUpdates.trySend(Unit)
                        }
                        "updateChatLastMessage",
                        "updateChatNotificationSettings",
                        "updateChatPosition" ->
                            if (obj.optLong("chat_id") in storageChats) cloudUpdates.trySend(Unit)
                    }
                    when (obj.kind()) {
                        "updateNewChat",
                        "updateChatTitle",
                        "updateChatPosition",
                        "updateChatLastMessage",
                        "updateChatDraftMessage",
                        "updateChatAddedToList",
                        "updateChatRemovedFromList" -> chatRevision.update { it + 1 }
                    }
                    when (obj.kind()) {
                        "updateChatPermissions",
                        "updateChatBlockList",
                        "updateChatMessageSender",
                        "updateBasicGroup",
                        "updateSupergroup",
                        "updateSupergroupFullInfo",
                        "updateUser",
                        "updateUserFullInfo",
                        "updateForumTopicInfo",
                        "updateChatHasProtectedContent",
                        "updateMessageContent",
                        "updateDeleteMessages" -> recipientRevision.update { it + 1 }
                    }
                }
            }
        scope.launch { runCatching { request(json("getAuthorizationState")) } }
    }

    private val ownerAdminCache = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()

    suspend fun isOwnerOrAdmin(chatId: Long): Boolean {
        ownerAdminCache[chatId]?.let { return it }
        val me = AppText.savedChatId
        if (me == 0L) return false
        val member =
            runCatching {
                    request(
                        json(
                            "getChatMember",
                            "chat_id" to chatId,
                            "member_id" to
                                json(
                                    "messageSenderUser",
                                    "user_id" to me,
                                ),
                        )
                    )
                }
                .getOrNull() ?: return false
        val status = member.optJSONObject("status")?.optString("@type").orEmpty()
        val owned =
            status == "chatMemberStatusCreator" || status == "chatMemberStatusAdministrator"
        ownerAdminCache[chatId] = owned
        return owned
    }
    suspend fun request(obj: JSONObject, timeout: Long = 30_000): JSONObject {
        check(client != 0) { tr(R.string.telegram_required) }
        val id = sequence.incrementAndGet().toString()
        val result = CompletableDeferred<JSONObject>()
        requests[id] = result
        try {
            native.send(client, obj.put("@extra", id).toString())
            val value =
                withTimeoutOrNull(timeout) { result.await() }
                    ?: throw TelegramException(
                        408,
                        tr(R.string.telegram_timeout),
                    )
            if (value.kind() == "error")
                throw TelegramException(value.optInt("code"), value.optString("message"))
            if (value.kind() == "file") updateFile(value)
            return value
        } finally {
            requests.remove(id)
        }
    }

    private fun pruneSendResults() {
        if (sendResults.size <= 64) return
        val now = System.currentTimeMillis()
        val removable =
            sendResults.keys
                .asSequence()
                .filter { !retainedSendResults.containsKey(it) }
                .sortedBy { sendResultAt[it] ?: 0L }
                .toList()
        for (identity in removable) {
            if (sendResults.size <= 64) break
            val at = sendResultAt[identity] ?: 0L
            if (now - at >= 300_000L || sendResults.size > 1024) {
                sendResults.remove(identity)
                sendResultAt.remove(identity)
            }
        }
    }

    fun rememberChat(chat: JSONObject): ChatChoice {
        val type = chat.optJSONObject("type")
        val kind = type?.optString("@type").orEmpty()
        val permissions = chat.optJSONObject("permissions")
        val canPost =
            when (kind) {
                "chatTypePrivate", "chatTypeSecret" -> true
                "chatTypeBasicGroup" ->
                    permissions?.optBoolean("can_send_basic_messages", true) ?: true
                "chatTypeSupergroup" -> {
                    val channel = type?.optBoolean("is_channel") == true
                    permissions?.optBoolean("can_send_basic_messages", !channel) ?: !channel
                }
                else -> true
            }
        val groupOrChannel = kind == "chatTypeBasicGroup" || kind == "chatTypeSupergroup"
        val isChannel =
            kind == "chatTypeSupergroup" && type?.optBoolean("is_channel") == true
        val choice =
            ChatChoice(
                chat.getLong("id"),
                chat.getString("title"),
                canPost,
                groupOrChannel,
                isChannel,
            )
        chats[choice.id] = choice
        chatPhotos.changed(choice.id, chat.optJSONObject("photo"))
        return choice
    }

    suspend fun sendConfirmed(
        query: JSONObject,
        timeout: Long = 120_000,
        cancelPending: Boolean = false,
    ): JSONObject {
        val message = request(query)
        val sending = message.optJSONObject("sending_state")
        if (sending == null || sending == JSONObject.NULL) return message
        if (sending.kind() == "messageSendingStateFailed") {
            val error = sending.getJSONObject("error")
            throw TelegramException(error.getInt("code"), error.getString("message"))
        }
        val temporary = message.getLong("id")
        val identity = message.getLong("chat_id") to temporary
        retainSendIdentity(identity)
        try {
            val result =
                withTimeout(timeout) {
                    sendRevision.first { sendResults.containsKey(identity) }
                    sendResults.getValue(identity)
                }
            if (result.kind() == "updateMessageSendFailed") {
                val error = result.getJSONObject("error")
                if (cancelPending)
                    withContext(NonCancellable) {
                        runCatching {
                            request(
                                json(
                                    "deleteMessages",
                                    "chat_id" to message.getLong("chat_id"),
                                    "message_ids" to org.json.JSONArray(listOf(temporary)),
                                    "revoke" to true,
                                ),
                                timeout = 5_000,
                            )
                        }
                    }
                throw TelegramException(error.getInt("code"), error.getString("message"))
            }
            return result.getJSONObject("message")
        } catch (e: CancellationException) {
            if (cancelPending)
                withContext(NonCancellable) {
                    runCatching {
                        request(
                            json(
                                "deleteMessages",
                                "chat_id" to message.getLong("chat_id"),
                                "message_ids" to listOf(temporary),
                                "revoke" to true,
                            ),
                            timeout = 5_000,
                        )
                    }
                }
            throw e
        } finally {
            releaseSendIdentity(identity)
        }
    }

    private fun retainSendIdentity(identity: Pair<Long, Long>) {
        retainedSendResults.merge(identity, 1, Int::plus)
    }

    private fun releaseSendIdentity(identity: Pair<Long, Long>) {
        retainedSendResults.computeIfPresent(identity) { _, count ->
            if (count <= 1) null else count - 1
        }
        sendResults.remove(identity)
        sendResultAt.remove(identity)
    }

    /**
     * Forward messages and wait until TDLib confirms each one with its final server message.
     * A pending forward must never be handed to callers with its temporary message id.
     */
    suspend fun forwardMessagesConfirmed(
        chatId: Long,
        fromChatId: Long,
        messageIds: List<Long>,
        timeoutMs: Long = 120_000,
        cancelPending: Boolean = true,
    ): List<JSONObject> {
        if (messageIds.isEmpty()) return emptyList()
        val response =
            request(
                json(
                    "forwardMessages",
                    "chat_id" to chatId,
                    "topic_id" to JSONObject.NULL,
                    "from_chat_id" to fromChatId,
                    "message_ids" to org.json.JSONArray(messageIds),
                    "options" to JSONObject.NULL,
                    "send_copy" to false,
                    "remove_caption" to false,
                ),
                timeout = timeoutMs,
            )
        val array = response.optJSONArray("messages") ?: org.json.JSONArray()
        val initial =
            (0 until array.length()).mapNotNull { index -> array.optJSONObject(index) }
        if (initial.isEmpty()) return emptyList()

        val confirmed = arrayOfNulls<JSONObject>(initial.size)
        val pending = LinkedHashMap<Pair<Long, Long>, Int>()
        var immediateFailure: TelegramException? = null
        initial.forEachIndexed { index, message ->
            val sending = message.optJSONObject("sending_state")
            when {
                sending == null || sending == JSONObject.NULL -> confirmed[index] = message
                sending.kind() == "messageSendingStateFailed" -> {
                    if (immediateFailure == null)
                        immediateFailure = sendingFailure(sending, message, "Forwarding message failed")
                    val temporary = message.optLong("id")
                    if (temporary != 0L)
                        pending[message.getLong("chat_id") to temporary] = index
                }
                else -> {
                    val temporary = message.getLong("id")
                    pending[message.getLong("chat_id") to temporary] = index
                }
            }
        }
        val failedNow = immediateFailure
        if (failedNow != null) {
            if (cancelPending)
                cancelTemporaryMessages(chatId, pending.keys.map { it.second })
            throw failedNow
        }
        if (pending.isEmpty()) return confirmed.mapNotNull { it }

        pending.keys.forEach(::retainSendIdentity)
        try {
            val outcomes =
                try {
                    withTimeout(timeoutMs) {
                        sendRevision.first { revision ->
                            pending.keys.all { sendResults.containsKey(it) }
                        }
                        pending.keys.associateWith { sendResults.getValue(it) }
                    }
                } catch (timeout: TimeoutCancellationException) {
                    if (cancelPending)
                        cancelTemporaryMessages(chatId, pending.keys.map { it.second })
                    throw TelegramException(
                        408,
                        "Forward confirmation timed out after ${timeoutMs}ms",
                    )
                }
            val failedTemporary = mutableListOf<Long>()
            var failure: TelegramException? = null
            for ((identity, index) in pending) {
                val result = outcomes.getValue(identity)
                if (result.kind() == "updateMessageSendFailed") {
                    failedTemporary += identity.second
                    if (failure == null) failure = updateFailure(result)
                } else {
                    confirmed[index] = result.getJSONObject("message")
                }
            }
            if (failure != null) {
                if (cancelPending) cancelTemporaryMessages(chatId, failedTemporary)
                throw failure
            }
            return confirmed.mapNotNull { it }
        } catch (error: CancellationException) {
            if (cancelPending)
                cancelTemporaryMessages(chatId, pending.keys.map { it.second })
            throw error
        } finally {
            pending.keys.forEach(::releaseSendIdentity)
        }
    }

    private fun sendingFailure(
        sending: JSONObject,
        message: JSONObject?,
        fallback: String,
    ): TelegramException {
        val error =
            sending.optJSONObject("error") ?: message?.optJSONObject("error")
        val code = error?.optInt("code")?.takeIf { it != 0 } ?: 400
        val detail =
            error?.optString("message")?.takeIf { it.isNotBlank() }
                ?: sending.optString("error_message").takeIf { it.isNotBlank() }
                ?: fallback
        return TelegramException(code, detail)
    }

    private fun updateFailure(update: JSONObject): TelegramException {
        val message = update.optJSONObject("message")
        val sending = message?.optJSONObject("sending_state")
        if (sending != null && sending.kind() == "messageSendingStateFailed")
            return sendingFailure(sending, message, "Forwarding message failed")
        val error = update.optJSONObject("error")
        val code = error?.optInt("code")?.takeIf { it != 0 } ?: 400
        val detail =
            error?.optString("message")?.takeIf { it.isNotBlank() }
                ?: "Forwarding message failed"
        return TelegramException(code, detail)
    }

    private fun cancelTemporaryMessages(chatId: Long, temporaryIds: List<Long>) {
        val ids = temporaryIds.filter { it != 0L }.distinct()
        val activeClient = client
        if (ids.isEmpty() || activeClient == 0) return
        val extra = sequence.incrementAndGet().toString()
        val query =
            json(
                "deleteMessages",
                "chat_id" to chatId,
                "message_ids" to org.json.JSONArray(ids),
                "revoke" to true,
            )
        // Fire-and-forget: cancellation must never delay the caller's timeout/failure path.
        runCatching { native.send(activeClient, query.put("@extra", extra).toString()) }
    }

    /**
     * Best-effort resolution of the MCat bot chat for deletion protection. Uses the stored
     * preference when present, otherwise queries the bot username with a bounded timeout and
     * persists the result. Failures are non-fatal and yield 0.
     */
    suspend fun resolveMusicBotChatId(timeoutMs: Long = 3_000L): Long {
        val stored = prefs.getLong(MUSIC_BOT_CHAT_ID_KEY, 0L)
        if (stored != 0L) return stored
        val chat =
            try {
                request(json("searchPublicChat", "username" to "MusicsHuntersbot"), timeout = timeoutMs)
            } catch (error: CancellationException) {
                if (error is TimeoutCancellationException) return 0L
                throw error
            } catch (_: Throwable) {
                return 0L
            }
        val id = chat.optLong("id", 0L)
        if (id != 0L) prefs.edit().putLong(MUSIC_BOT_CHAT_ID_KEY, id).apply()
        return id
    }

    /**
     * Audited message deletion grouped per chat and chunked to TDLib's 100-id limit.
     * CloudSync storage channels and the MCat bot chat are never touched; profile audio
     * uses its own server API instead of deleteMessages. Outcomes are returned per
     * (chatId, messageId) and include already-gone messages as success.
     */
    suspend fun deleteMessagesConfirmed(
        targets: Map<Long, List<Long>>,
    ): Map<Pair<Long, Long>, TelegramDeleteOutcome> {
        val outcomes = linkedMapOf<Pair<Long, Long>, TelegramDeleteOutcome>()
        val storedBotChatId = prefs.getLong(MUSIC_BOT_CHAT_ID_KEY, 0L)
        val botChatId =
            if (storedBotChatId != 0L) storedBotChatId else resolveMusicBotChatId()
        val protectedChats =
            buildSet {
                addAll(storageChats)
                for ((id, chat) in chats) {
                    if (
                        chat.title.startsWith("mlib-", ignoreCase = true) ||
                            chat.title.equals("MusicsHuntersbot", ignoreCase = true)
                    )
                        add(id)
                }
            }
        val pending = linkedMapOf<Long, MutableList<Long>>()
        for ((chatId, ids) in targets) {
            val unique = ids.distinct()
            if (unique.isEmpty()) continue
            if (TelegramDeletionRules.isProtectedChat(chatId, protectedChats, botChatId)) {
                val outcome =
                    if (chatId == 0L) TelegramDeleteOutcome.FAILED_OTHER
                    else TelegramDeleteOutcome.FAILED_PERMISSION
                unique.forEach { outcomes[chatId to it] = outcome }
                continue
            }
            val positive = mutableListOf<Long>()
            for (id in unique) {
                if (id > 0L) positive += id
                else outcomes[chatId to id] = TelegramDeleteOutcome.FAILED_OTHER
            }
            if (positive.isNotEmpty()) pending[chatId] = positive
        }
        if (pending.isEmpty()) return outcomes

        val pendingCount = pending.values.sumOf { it.size.toLong() }
        var preflightBudget =
            if (pendingCount <= TelegramDeletionRules.MAX_PREFLIGHT_MESSAGES) pendingCount else 0L
        for ((chatId, ids) in pending) {
            val remaining = mutableListOf<Long>()
            for (id in ids) {
                if (preflightBudget > 0L) {
                    preflightBudget--
                    val preflight = preflightDelete(chatId, id)
                    if (preflight != null) {
                        outcomes[chatId to id] = preflight
                        continue
                    }
                }
                remaining += id
            }
            for (chunk in TelegramDeletionRules.chunkMessageIds(remaining)) {
                if (chunk.size == 1) {
                    outcomes[chatId to chunk.single()] = deleteSingleMessage(chatId, chunk.single())
                    continue
                }
                try {
                    deleteMessageChunk(chatId, chunk)
                    chunk.forEach { outcomes[chatId to it] = TelegramDeleteOutcome.DELETED }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    val batchOutcome = TelegramDeletionRules.classifyError(error)
                    if (
                        batchOutcome == TelegramDeleteOutcome.FAILED_FLOOD ||
                            batchOutcome == TelegramDeleteOutcome.FAILED_OFFLINE
                    ) {
                        chunk.forEach { outcomes[chatId to it] = batchOutcome }
                    } else {
                        // A batch error may be caused by one missing or protected message.
                        // Resolve/retry individually for accurate per-message outcomes.
                        for (id in chunk) {
                            val preflight = preflightDelete(chatId, id)
                            outcomes[chatId to id] =
                                preflight ?: deleteSingleMessage(chatId, id)
                        }
                    }
                }
            }
        }
        return outcomes
    }

    /** Per-chat convenience overload returning messageId -> outcome for that chat. */
    suspend fun deleteMessagesConfirmed(
        chatId: Long,
        messageIds: List<Long>,
    ): Map<Long, TelegramDeleteOutcome> {
        val results = deleteMessagesConfirmed(mapOf(chatId to messageIds))
        return messageIds.distinct().associateWith { id ->
            results[chatId to id] ?: TelegramDeleteOutcome.FAILED_OTHER
        }
    }

    private suspend fun deleteMessageChunk(chatId: Long, messageIds: List<Long>) {
        request(
            json(
                "deleteMessages",
                "chat_id" to chatId,
                "message_ids" to org.json.JSONArray(messageIds),
                "revoke" to true,
            ),
            timeout = 30_000,
        )
    }

    private suspend fun deleteSingleMessage(chatId: Long, messageId: Long): TelegramDeleteOutcome =
        try {
            deleteMessageChunk(chatId, listOf(messageId))
            TelegramDeleteOutcome.DELETED
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            TelegramDeletionRules.classifyError(error)
        }

    /**
     * Returns an explicit outcome when preflight already resolves a message, or null when
     * deletion should proceed. Unsupported/inconclusive preflight never blocks deletion.
     */
    private suspend fun preflightDelete(chatId: Long, messageId: Long): TelegramDeleteOutcome? =
        try {
            val properties =
                request(
                    json(
                        "getMessageProperties",
                        "chat_id" to chatId,
                        "message_id" to messageId,
                    ),
                    timeout = 2_000,
                )
            if (!properties.optBoolean("can_be_deleted", true))
                TelegramDeleteOutcome.FAILED_PERMISSION
            else null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (TelegramDeletionRules.isUnsupportedMethod(error)) null
            else
                TelegramDeletionRules.classifyError(error).let { outcome ->
                    if (outcome == TelegramDeleteOutcome.FAILED_OTHER) null else outcome
                }
        }

    private suspend fun authorization(state: JSONObject) {
        val type = state.kind()
        val detail =
            when (type) {
                "authorizationStateWaitPassword" -> state.optString("password_hint")
                "authorizationStateWaitCode" ->
                    state.optJSONObject("code_info")?.optJSONObject("type")?.kind().orEmpty()
                "authorizationStateWaitEmailCode" ->
                    state.optJSONObject("code_info")?.optString("email_address_pattern").orEmpty()
                "authorizationStateWaitOtherDeviceConfirmation" -> state.optString("link")
                else -> ""
            }
        if (type != "authorizationStateClosed") {
            val code =
                state.optJSONObject("code_info").takeIf { type == "authorizationStateWaitCode" }
            auth.value =
                AuthState(
                    type,
                    detail,
                    busy = authenticating.get(),
                    phoneNumber = code?.optString("phone_number").orEmpty(),
                    nextCodeType = code?.optJSONObject("next_type")?.kind().orEmpty(),
                    resendAt =
                        System.nanoTime() +
                            (code?.optInt("timeout") ?: 0).coerceAtLeast(0) * 1_000_000_000L,
                    codeLink = code?.optJSONObject("type")?.optString("url").orEmpty(),
                    codeLength = code?.optJSONObject("type")?.optInt("length") ?: 0,
                )
        }
        when (type) {
            "authorizationStateWaitTdlibParameters" ->
                scope.launch {
                    auth.value = auth.value.copy(busy = true)
                    runCatching {
                        // Read the key before creating the database directory: platform key stores
                        // must still distinguish a new profile from an existing database without
                        // its key.
                        val parameters =
                            withContext(Dispatchers.IO) {
                                val key = platform.databaseKey()
                                val database = File(platform.filesDir, "telegram/db").canonicalFile
                                val files = File(platform.filesDir, "telegram/files").canonicalFile
                                Files.createDirectories(database.toPath())
                                Files.createDirectories(files.toPath())
                                Triple(database.path, files.path, key)
                            }
                        request(
                            json(
                                "setTdlibParameters",
                                "database_directory" to parameters.first,
                                "files_directory" to parameters.second,
                                "database_encryption_key" to parameters.third,
                                "use_file_database" to true,
                                "use_chat_info_database" to true,
                                "use_message_database" to true,
                                "use_secret_chats" to false,
                                "use_test_dc" to platform.testDc,
                                "api_id" to
                                    if (BuildConfig.DEBUG) {
                                        prefs.getInt("api_id", BuildConfig.TELEGRAM_API_ID)
                                    } else {
                                        BuildConfig.TELEGRAM_API_ID
                                    },
                                "api_hash" to
                                    if (BuildConfig.DEBUG) {
                                        prefs.getString("api_hash", BuildConfig.TELEGRAM_API_HASH)
                                    } else {
                                        BuildConfig.TELEGRAM_API_HASH
                                    },
                                "system_language_code" to platform.locale.language,
                                "device_model" to platform.deviceModel,
                                "system_version" to platform.systemVersion,
                                "application_version" to BuildConfig.VERSION_NAME,
                            )
                        )
                    }
                        .onFailure {
                            auth.value = auth.value.copy(busy = false, error = friendly(it))
                        }
                }
            "authorizationStateReady" -> {
                prefs.edit().putBoolean("telegram_connected", true).apply()
                scope.launch {
                    runCatching {
                        request(
                            json(
                                "setOption",
                                "name" to "use_storage_optimizer",
                                "value" to json("optionValueBoolean", "value" to false),
                            )
                        )
                        AppText.rememberSavedChat(request(json("getMe")).getLong("id"))
                    }
                }
            }
            "authorizationStateClosed" -> {
                ownerAdminCache.clear()
                requests.values.forEach {
                    it.completeExceptionally(TelegramException(401, tr(R.string.telegram_required)))
                }
                requests.clear()
                files.clear()
                sendResults.clear()
                sendRevision.update { it + 1 }
                chats.clear()
                chatFolders.value = emptyList()
                recipientRevision.update { it + 1 }
                chatPhotos.reset()
                channelChats.clear()
                networkObserver?.close()
                networkObserver = null
                // A new native client may reuse numeric IDs even within this application process.
                withContext(NonCancellable) { clearFileBindings() }
                client = 0
                auth.value = AuthState(type)
                receiving?.cancel()
            }
        }
    }

    fun submit(value: String, expected: AuthState) {
        val state = auth.value
        // A delayed frame must not submit a phone number as a code after TDLib advances.
        if (
            state.busy ||
                state.type != expected.type ||
                state.editingPhone != expected.editingPhone ||
                state.phoneNumber != expected.phoneNumber
        )
            return
        val type = if (state.editingPhone) "authorizationStateWaitPhoneNumber" else state.type
        val phone =
            if (type == "authorizationStateWaitPhoneNumber") {
                val compact = value.trim().filterNot { it.isWhitespace() || it in "()-." }
                val international = if (compact.startsWith("00")) "+" + compact.drop(2) else compact
                val digits = international.removePrefix("+")
                if (
                    digits.isEmpty() ||
                        international.count { it == '+' } > 1 ||
                        digits.any { it !in '0'..'9' } ||
                        (international.startsWith("+") && digits.length < 5)
                ) {
                    auth.value = state.copy(error = tr(R.string.phone_invalid))
                    return
                }
                val normalized = internationalPhoneNumber(international, java.util.Locale.getDefault().country)
                if (
                    !normalized.startsWith('+') ||
                        normalized.length !in 6..16 ||
                        normalized.drop(1).any { it !in '0'..'9' } ||
                        normalized.getOrNull(1) == '0'
                ) {
                    auth.value = state.copy(error = tr(R.string.phone_invalid))
                    return
                }
                normalized
            } else ""
        val request =
            when (type) {
                "authorizationStateWaitPhoneNumber" ->
                    json(
                        "setAuthenticationPhoneNumber",
                        "phone_number" to phone,
                        // Missed calls can be read manually; flash-call/Firebase flows need mobile
                        // facilities.
                        "settings" to
                            json("phoneNumberAuthenticationSettings", "allow_missed_call" to true),
                    )
                "authorizationStateWaitCode" ->
                    json("checkAuthenticationCode", "code" to value.trim())
                "authorizationStateWaitPassword" ->
                    json("checkAuthenticationPassword", "password" to value)
                "authorizationStateWaitEmailAddress" ->
                    json("setAuthenticationEmailAddress", "email_address" to value.trim())
                "authorizationStateWaitEmailCode" ->
                    json(
                        "checkAuthenticationEmailCode",
                        "code" to json("emailAddressAuthenticationCode", "code" to value.trim()),
                    )
                else -> null
            }
        if (request != null) authenticate(request)
    }

    fun resendCode() {
        val state = auth.value
        if (
            state.type != "authorizationStateWaitCode" ||
                state.editingPhone ||
                state.nextCodeType.isEmpty() ||
                state.resendSeconds() > 0
        )
            return
        authenticate(
            json("resendAuthenticationCode", "reason" to json("resendCodeReasonUserRequest"))
        )
    }

    fun useQrAuthentication() {
        if (auth.value.type == "authorizationStateWaitPhoneNumber" || auth.value.canChangePhone)
            authenticate(
                json("requestQrCodeAuthentication", "other_user_ids" to org.json.JSONArray())
            )
    }

    private fun authenticate(query: JSONObject) {
        if (auth.value.busy || !authenticating.compareAndSet(false, true)) return
        auth.update { it.copy(busy = true, error = "") }
        scope.launch {
            try {
                request(query)
                auth.update { it.copy(editingPhone = false) }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                val retry =
                    Regex("(?:FLOOD_WAIT_|retry after )(\\d+)", RegexOption.IGNORE_CASE)
                        .find(error.message.orEmpty())
                        ?.groupValues
                        ?.get(1)
                        ?.toLongOrNull()
                auth.update {
                    it.copy(
                        error = friendly(error),
                        resendAt =
                            if (it.type == "authorizationStateWaitCode" && retry != null)
                                System.nanoTime() +
                                    retry.coerceIn(0, Int.MAX_VALUE.toLong()) * 1_000_000_000L
                            else it.resendAt,
                    )
                }
            } finally {
                authenticating.set(false)
                auth.update { it.copy(busy = false) }
            }
        }
    }

    suspend fun usePhoneAuthentication() {
        if (!auth.value.canChangePhone || auth.value.busy) return
        if (auth.value.type != "authorizationStateWaitOtherDeviceConfirmation") {
            // TDLib accepts another phone number at the code, password and email stages.
            // Keep its real authorization state until the user submits the new number.
            auth.value = auth.value.copy(editingPhone = true, error = "")
            return
        }
        // TDLib cannot replace a pending QR login with setAuthenticationPhoneNumber.
        // End only this unfinished authorization; the Spotygram catalog stays intact.
        if (!authenticating.compareAndSet(false, true)) return
        auth.update { it.copy(busy = true, error = "") }
        val previousReceiver = receiving
        try {
            request(json("logOut"))
            withTimeout(10_000) { auth.first { it.type == "authorizationStateClosed" } }
            previousReceiver?.join()
        } catch (error: Throwable) {
            auth.value = auth.value.copy(busy = false, error = friendly(error))
            throw error
        } finally {
            authenticating.set(false)
            auth.update { it.copy(busy = false) }
        }
        start()
    }

    fun updateFile(file: JSONObject) {
        val local = file.optJSONObject("local") ?: return
        val f =
            FileState(
                file.getInt("id"),
                local.optString("path"),
                file.optLong("size").takeIf { it > 0 } ?: file.optLong("expected_size"),
                local.optLong("downloaded_size"),
                local.optLong("download_offset"),
                local.optLong("downloaded_prefix_size"),
                local.optBoolean("is_downloading_completed"),
                local.optBoolean("is_downloading_active"),
                file.optJSONObject("remote")?.optString("unique_id").orEmpty(),
                file.optJSONObject("remote")?.optString("id").orEmpty(),
            )
        val previous = files.put(f.id, f)
        fileRevision.value = sequence.incrementAndGet()
        if (f.complete && previous?.complete != true) {
            // Keep completion state outside the bounded channel so load cannot lose it.
            fileCompletions.offer(f.id, f.path)
            updates.trySend(json("spotygramFileComplete", "id" to f.id, "path" to f.path))
        }
    }

    suspend fun download(id: Int, offset: Long = 0, priority: Int = 16) =
        request(
            json(
                "downloadFile",
                "file_id" to id,
                "priority" to priority,
                "offset" to offset,
                "limit" to 0,
                "synchronous" to false,
            )
        )

    suspend fun reconnect() {
        close()
        if (client != 0) {
            networkObserver?.close()
            networkObserver = null
            client = 0
        }
        start()
    }

    suspend fun close() {
        if (client == 0) {
            networkObserver?.close()
            networkObserver = null
            return
        }
        if (client != 0) runCatching { request(json("close"), timeout = 5_000) }
        withTimeoutOrNull(5_000) { auth.first { it.type == "authorizationStateClosed" } }
        receiving?.cancelAndJoin()
        networkObserver?.close()
        networkObserver = null
    }
}

/**
 * Keep exceptional Telegram numbers, while normalizing known countries without dropping significant
 * zeros.
 */
internal fun internationalPhoneNumber(value: String, defaultRegion: String = "ZZ"): String =
    try {
        val phones = PhoneNumberUtil.getInstance()
        val region = defaultRegion.uppercase().takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "ZZ"
        val parsed = phones.parse(value, region)
        if (phones.isPossibleNumber(parsed))
            phones.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164)
        else value
    } catch (_: NumberParseException) {
        value
    }

class TelegramException(val code: Int, message: String) : Exception(message)

fun friendly(error: Throwable): String =
    when {
        error is TimeoutCancellationException -> tr(R.string.telegram_timeout)
        error.message.orEmpty().contains("PHONE_CODE_INVALID") -> tr(R.string.code_invalid)
        error.message.orEmpty().contains("PHONE_CODE_EXPIRED") -> tr(R.string.code_expired)
        error.message.orEmpty().contains("PASSWORD_HASH_INVALID") -> tr(R.string.password_invalid)
        error.message.orEmpty().contains("PHONE_NUMBER_INVALID") -> tr(R.string.phone_invalid)
        error.message.orEmpty().contains("FLOOD_WAIT") ||
            (error as? TelegramException)?.code == 429 ->
            tr(R.string.flood_wait, error.message.orEmpty().take(120))
        else -> error.message?.take(180) ?: tr(R.string.action_failed)
    }
