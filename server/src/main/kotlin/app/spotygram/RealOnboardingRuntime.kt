package app.spotygram

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

/**
 * Real adapter around the shared SpotygramApp/Telegram/Library/CloudSync stack.
 * Every profile owns its directories through [ServerPlatform.forProfile]. Runtime
 * switching is serialized by [ProfileRuntimeManager]; this class only translates
 * existing domain operations into the onboarding abstraction.
 */
class RealOnboardingRuntime(
    override val profileId: Long,
    val platform: Platform,
    private val config: ServerConfig,
    private val artworkTimeoutMs: Long = 8_000L,
    private val artworkNegativeTtlMs: Long = 5 * 60_000L,
    private val artworkClock: () -> Long = { System.currentTimeMillis() },
) : OnboardingRuntime {
    private var instance: SpotygramApp? = null
    private var opened = false
    private var closed = false
    @Volatile private var telegramStarted = false
    @Volatile private var lastTelegramError: String? = null
    @Volatile private var resolvedBotChatId: Long? = null
    @Volatile private var cachedUserId: Long? = null
    private val artworkSlots = Semaphore(2)
    private val noThumbnailArtwork = ConcurrentHashMap<String, Long>()

    override val supportsTelegramArtwork: Boolean = true

    val app: SpotygramApp
        get() = instance ?: error("Profile runtime is not open")

    override suspend fun open() {
        if (opened || closed) return
        val created = SpotygramApp(platform)
        instance = created
        created.start()
        withTimeoutOrNull(30_000) { created.awaitLibrary() }
        opened = true
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        opened = false
        lastTelegramError = null
        cachedUserId = null
        val created = instance
        instance = null
        noThumbnailArtwork.clear()
        if (created != null) runCatching { created.close() }
        runCatching { (platform.tdlib as? ServerTdClient)?.close() }
        telegramStarted = false
    }

    override suspend fun prepareTrackArtwork(trackId: String): ArtworkFetchResult {
        if (closed || !opened) return ArtworkFetchResult.Unavailable
        val now = artworkClock()
        noThumbnailArtwork[trackId]?.let { expiresAt ->
            if (expiresAt > now) return ArtworkFetchResult.NoThumbnail
            noThumbnailArtwork.remove(trackId, expiresAt)
        }
        val application = instance ?: return ArtworkFetchResult.Unavailable
        val track = application.library.state.value.byId[trackId]
            ?: return ArtworkFetchResult.Unavailable
        if (
            track.imported ||
                !track.available ||
                (track.chatId == 0L && track.profileUserId == 0L)
        ) {
            return ArtworkFetchResult.Unavailable
        }
        if (application.telegram.auth.value.type != "authorizationStateReady") {
            return ArtworkFetchResult.Unavailable
        }
        val timeout = artworkTimeoutMs.coerceAtLeast(1L)
        val result =
            try {
                withTimeoutOrNull(timeout) {
                        artworkSlots.withPermit { application.ensureArtwork(track, timeout) }
                    } ?: ArtworkResult.Unavailable
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                ArtworkResult.Unavailable
            }
        return when (result) {
            is ArtworkResult.Ready -> {
                runCatching { application.library.reload() }
                val confined =
                    MediaPaths.confinedToRoot(config.profileRoot(profileId), result.path)
                if (confined != null && confined.isFile) {
                    ArtworkFetchResult.Ready(confined.path)
                } else {
                    ArtworkFetchResult.Unavailable
                }
            }
            ArtworkResult.NoThumbnail -> {
                noThumbnailArtwork[trackId] = artworkClock() + artworkNegativeTtlMs
                ArtworkFetchResult.NoThumbnail
            }
            ArtworkResult.Unavailable -> ArtworkFetchResult.Unavailable
        }
    }

    override fun telegramAuthState(): AuthState? {
        if (!opened || closed) return null
        val state = app.telegram.auth.value
        if (!telegramStarted && state.type in setOf("welcome", "starting")) return null
        return state
    }

    override fun telegramRuntimeError(): String? = lastTelegramError

    override suspend fun startTelegram(): TelegramActionResult {
        if (!config.telegramEnabled) {
            lastTelegramError = "Telegram is disabled on this server."
            return TelegramActionResult(error = lastTelegramError)
        }
        return try {
            app.telegram.start()
            telegramStarted = true
            lastTelegramError = null
            val settled = awaitTelegramSettled(15_000)
            outcomeFromAuth(settled)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            lastTelegramError = "Telegram is unavailable."
            TelegramActionResult(error = lastTelegramError)
        }
    }

    override suspend fun ensureTelegramReady(): TelegramActionResult {
        if (!config.telegramEnabled) {
            lastTelegramError = "Telegram is disabled on this server."
            return TelegramActionResult(error = lastTelegramError)
        }
        if (!telegramStarted) {
            val started = startTelegram()
            if (started.error != null && started.auth == null) return started
        }
        val state = awaitTelegramSettled(15_000)
        return outcomeFromAuth(state)
    }

    private suspend fun awaitTelegramSettled(timeoutMillis: Long): AuthState {
        val transitional =
            setOf(
                "welcome",
                "starting",
                "authorizationStateWaitTdlibParameters",
                "authorizationStateWaitEncryptionKey",
            )
        val current = app.telegram.auth.value
        if (current.type !in transitional) return current
        return withTimeoutOrNull(timeoutMillis) {
                app.telegram.auth.first { it.type !in transitional }
            } ?: app.telegram.auth.value
    }

    override suspend fun submitTelegram(
        value: String,
        expected: AuthState,
        input: TelegramInput,
    ): TelegramActionResult {
        val state = app.telegram.auth.value
        if (state.busy) return TelegramActionResult(auth = state, busy = true)
        if (
            state.type != expected.type ||
                state.editingPhone != expected.editingPhone ||
                state.phoneNumber != expected.phoneNumber
        ) {
            return TelegramActionResult(auth = state, error = "Telegram authorization state changed.")
        }
        return try {
            app.telegram.submit(value, state)
            awaitAuthenticationAction(state.type, timeoutMillis = 30_000)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            lastTelegramError = "Telegram authorization failed."
            TelegramActionResult(auth = app.telegram.auth.value, error = lastTelegramError)
        }
    }

    override suspend fun resendTelegramCode(): TelegramActionResult {
        val state = app.telegram.auth.value
        if (state.busy) return TelegramActionResult(auth = state, busy = true)
        return try {
            app.telegram.resendCode()
            val busy = app.telegram.auth.value.busy
            if (busy) withTimeoutOrNull(30_000) { app.telegram.auth.first { !it.busy } }
            outcomeFromAuth(app.telegram.auth.value)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            lastTelegramError = "Could not resend the code."
            TelegramActionResult(auth = app.telegram.auth.value, error = lastTelegramError)
        }
    }

    override suspend fun requestQrTelegram(): TelegramActionResult {
        val state = app.telegram.auth.value
        if (state.busy) return TelegramActionResult(auth = state, busy = true)
        return try {
            app.telegram.useQrAuthentication()
            val busy = app.telegram.auth.value.busy
            if (busy) withTimeoutOrNull(30_000) { app.telegram.auth.first { !it.busy } }
            val after = app.telegram.auth.value
            if (after.type == state.type && after.error.isBlank()) {
                withTimeoutOrNull(5_000) {
                    app.telegram.auth.first {
                        it.type != state.type || it.error.isNotBlank()
                    }
                }
            }
            outcomeFromAuth(app.telegram.auth.value)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            lastTelegramError = "Could not start QR authentication."
            TelegramActionResult(auth = app.telegram.auth.value, error = lastTelegramError)
        }
    }

    override suspend fun cancelQrToPhone(): TelegramActionResult {
        val state = app.telegram.auth.value
        if (state.busy) return TelegramActionResult(auth = state, busy = true)
        return try {
            app.telegram.usePhoneAuthentication()
            telegramStarted = true
            val settled = awaitTelegramSettled(15_000)
            outcomeFromAuth(settled)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            lastTelegramError = "Could not switch to phone authentication."
            TelegramActionResult(auth = app.telegram.auth.value, error = lastTelegramError)
        }
    }

    override suspend fun logoutTelegram(): TelegramActionResult {
        cachedUserId = null
        return try {
            val state = app.telegram.auth.value
            if (state.type == "authorizationStateClosed") {
                return TelegramActionResult(auth = state)
            }
            if (!telegramStarted || state.type in setOf("welcome", "starting")) {
                app.telegram.start()
                telegramStarted = true
                awaitTelegramSettled(15_000)
            }
            runCatching { app.telegram.request(json("logOut"), timeout = 10_000) }
            withTimeoutOrNull(15_000) {
                app.telegram.auth.first { it.type == "authorizationStateClosed" }
            }
            outcomeFromAuth(app.telegram.auth.value)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            lastTelegramError = "Could not log out of Telegram."
            TelegramActionResult(auth = app.telegram.auth.value, error = lastTelegramError)
        }
    }

    private suspend fun awaitAuthenticationAction(
        originalType: String,
        timeoutMillis: Long,
    ): TelegramActionResult {
        val immediate = app.telegram.auth.value
        if (immediate.busy) {
            withTimeoutOrNull(timeoutMillis) { app.telegram.auth.first { !it.busy } }
        }
        val after = app.telegram.auth.value
        if (after.busy) return TelegramActionResult(auth = after, busy = true)
        if (after.type == originalType && after.error.isBlank() && after.nextCodeType.isEmpty()) {
            withTimeoutOrNull(2_000) {
                app.telegram.auth.first { it.type != originalType || it.error.isNotBlank() }
            }
        }
        return outcomeFromAuth(app.telegram.auth.value)
    }

    private fun outcomeFromAuth(auth: AuthState): TelegramActionResult {
        if (auth.busy) return TelegramActionResult(auth = auth, busy = true)
        val error = auth.error.takeIf { it.isNotBlank() }
        val flood =
            error
                ?.let {
                    Regex("(?:FLOOD_WAIT_|retry after )(\\d+)", RegexOption.IGNORE_CASE)
                        .find(it)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toLongOrNull()
                }
                ?: if (
                    error != null &&
                        auth.type == "authorizationStateWaitCode" &&
                        auth.resendSeconds() > 0
                ) {
                    auth.resendSeconds().toLong()
                } else {
                    null
                }
        lastTelegramError = error?.take(180)
        return TelegramActionResult(
            auth = auth,
            error = error,
            floodWaitSeconds = flood,
        )
    }

    override suspend fun telegramAccount(): TelegramAccount? {
        if (app.telegram.auth.value.type != "authorizationStateReady") return null
        return runCatching {
                val me = app.telegram.request(json("getMe"))
                TelegramAccount(me.getLong("id"), me.optString("username"))
            }
            .getOrNull()
    }

    override suspend fun checkBot(username: String): BotCheckResult {
        val clean = username.trim().removePrefix("@")
        if (app.telegram.auth.value.type != "authorizationStateReady") {
            return BotCheckResult("error", clean, message = "Telegram is not ready.")
        }
        val chat =
            runCatching { app.telegram.request(json("searchPublicChat", "username" to clean)) }
                .getOrNull() ?: return BotCheckResult("error", clean, message = "Bot not found.")
        val chatId = chat.optLong("id")
        val kind = chat.optJSONObject("type")?.kind().orEmpty()
        if (kind == "chatTypePrivate") {
            val userId = chat.optJSONObject("type")?.optLong("user_id") ?: 0L
            if (userId != 0L) {
                val user =
                    runCatching { app.telegram.request(json("getUser", "user_id" to userId)) }
                        .getOrNull()
                if (user != null && user.optJSONObject("type")?.kind() != "userTypeBot") {
                    return BotCheckResult("error", clean, chatId, "Resolved chat is not a bot.")
                }
            }
        }
        resolvedBotChatId = chatId
        val started =
            runCatching {
                    app.telegram
                        .request(
                            json(
                                "getChatHistory",
                                "chat_id" to chatId,
                                "from_message_id" to 0,
                                "offset" to 0,
                                "limit" to 1,
                                "only_local" to false,
                            )
                        )
                        .getJSONArray("messages")
                        .length() > 0
                }
                .getOrDefault(false)
        return BotCheckResult(if (started) "present" else "not_started", clean, chatId)
    }

    override suspend fun startBot(username: String): BotStartResult {
        val clean = username.trim().removePrefix("@")
        if (app.telegram.auth.value.type != "authorizationStateReady") {
            return BotStartResult("error", "Telegram is not ready.")
        }
        val chat =
            runCatching { app.telegram.request(json("searchPublicChat", "username" to clean)) }
                .getOrNull() ?: return BotStartResult("error", "Bot not found.")
        val chatId = chat.optLong("id")
        resolvedBotChatId = chatId
        val already =
            runCatching {
                    app.telegram
                        .request(
                            json(
                                "getChatHistory",
                                "chat_id" to chatId,
                                "from_message_id" to 0,
                                "offset" to 0,
                                "limit" to 1,
                                "only_local" to false,
                            )
                        )
                        .getJSONArray("messages")
                        .length() > 0
                }
                .getOrDefault(false)
        if (already) return BotStartResult("present")
        val type = chat.optJSONObject("type")
        val botUserId =
            if (type?.kind() == "chatTypePrivate") type.optLong("user_id") else chatId
        return try {
            app.telegram.request(
                json(
                    "sendBotStartMessage",
                    "bot_user_id" to botUserId,
                    "chat_id" to chatId,
                    "parameter" to "",
                )
            )
            BotStartResult("start_requested")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            BotStartResult("error", "Could not send /start to the music bot.")
        }
    }

    private suspend fun currentUserId(): Long? {
        cachedUserId?.let { return it }
        val id =
            runCatching { app.telegram.request(json("getMe")).optLong("id") }
                .getOrNull()
                ?.takeIf { it != 0L }
        if (id != null) cachedUserId = id
        return id
    }

    override suspend fun listChats(query: String): List<ChatInfo> {
        if (app.telegram.auth.value.type != "authorizationStateReady") return emptyList()
        if (resolvedBotChatId == null) {
            resolvedBotChatId =
                runCatching {
                        app.telegram
                            .request(
                                json(
                                    "searchPublicChat",
                                    "username" to config.musicBotUsername,
                                )
                            )
                            .optLong("id")
                    }
                    .getOrNull()
                    ?.takeIf { it != 0L }
        }
        val trimmed = query.trim()
        val choices =
            if (trimmed.isEmpty()) {
                app.loadChats()
                app.searchChats("")
            } else {
                app.searchChats(trimmed, onServer = true)
            }
        val botId = resolvedBotChatId
        val candidateIds =
            choices.asSequence()
                .filter { it.title.isNotBlank() }
                .filter { it.groupOrChannel || it.isChannel }
                .filter { it.id !in app.telegram.storageChats }
                .filter { !it.title.startsWith("mlib-", ignoreCase = true) }
                .filter { botId == null || it.id != botId }
                .map { it.id }
                .distinct()
                .take(MAX_CANDIDATE_CHATS)
                .toList()
        if (candidateIds.isEmpty()) return emptyList()
        val meId = currentUserId()
        val semaphore = Semaphore(MAX_INSPECT_CONCURRENCY)
        val inspected =
            coroutineScope {
                candidateIds
                    .map { id ->
                        async { semaphore.withPermit { inspectChatWith(id, meId) } }
                    }
                    .awaitAll()
            }
        return inspected
            .filterNotNull()
            .filter { it.type in CHAT_TYPES }
            .filter { !it.isBot && !it.isSyncStorage }
            .filter { !it.title.startsWith("mlib-", ignoreCase = true) }
            .filter { it.isMember == true && it.isOwnerOrAdmin == true }
            .distinctBy { it.id }
            .take(MAX_RESULT_CHATS)
    }

    override suspend fun inspectChat(chatId: Long): ChatInfo? =
        inspectChatWith(chatId, currentUserId())

    private suspend fun inspectChatWith(chatId: Long, meId: Long?): ChatInfo? {
        if (app.telegram.auth.value.type != "authorizationStateReady") return null
        val raw =
            runCatching { app.telegram.request(json("getChat", "chat_id" to chatId)) }
                .getOrNull() ?: return null
        val choice = runCatching { app.telegram.rememberChat(raw) }.getOrNull() ?: return null
        val typeJson = raw.optJSONObject("type")
        val kind = typeJson?.kind().orEmpty()
        val type =
            when {
                kind == "chatTypeSupergroup" && typeJson?.optBoolean("is_channel") == true -> "channel"
                kind == "chatTypeSupergroup" -> "supergroup"
                kind == "chatTypeBasicGroup" -> "group"
                else -> "private"
            }
        val title = raw.optString("title").ifBlank { choice.title }
        val sync =
            title.startsWith("mlib-", ignoreCase = true) ||
                chatId in app.telegram.storageChats
        var isBot = chatId == resolvedBotChatId
        if (kind == "chatTypePrivate") {
            val userId = typeJson?.optLong("user_id") ?: 0L
            if (userId != 0L) {
                val user =
                    runCatching { app.telegram.request(json("getUser", "user_id" to userId)) }
                        .getOrNull()
                if (user?.optJSONObject("type")?.kind() == "userTypeBot") isBot = true
            }
        }
        val groupOrChannel = type in CHAT_TYPES
        var isMember: Boolean? = null
        var isOwnerOrAdmin: Boolean? = null
        var canPost = false
        if (groupOrChannel) {
            val member =
                if (meId != null) {
                    runCatching {
                            app.telegram.request(
                                json(
                                    "getChatMember",
                                    "chat_id" to chatId,
                                    "member_id" to json("messageSenderUser", "user_id" to meId),
                                )
                            )
                        }
                        .getOrNull()
                } else {
                    null
                }
            val status = member?.optJSONObject("status")
            val statusKind = status?.kind().orEmpty()
            isOwnerOrAdmin =
                statusKind == "chatMemberStatusCreator" ||
                    statusKind == "chatMemberStatusAdministrator"
            isMember =
                when (statusKind) {
                    "chatMemberStatusCreator",
                    "chatMemberStatusAdministrator",
                    "chatMemberStatusMember" -> true
                    "chatMemberStatusRestricted" -> status?.optBoolean("is_member", false) == true
                    "chatMemberStatusLeft", "chatMemberStatusBanned" -> false
                    else -> false
                }
            canPost =
                when {
                    isMember != true -> false
                    type == "channel" ->
                        when (statusKind) {
                            "chatMemberStatusCreator" -> true
                            "chatMemberStatusAdministrator" ->
                                status
                                    ?.optJSONObject("rights")
                                    ?.optBoolean("can_post_messages", false) == true
                            else -> false
                        }
                    else -> isOwnerOrAdmin == true
                }
        } else {
            isMember = true
            isOwnerOrAdmin = false
            canPost = choice.canPost
        }
        return ChatInfo(
            id = choice.id,
            title = title,
            type = type,
            canPost = canPost,
            isMember = isMember,
            isBot = isBot,
            isSyncStorage = sync,
            isOwnerOrAdmin = isOwnerOrAdmin,
        )
    }

    override suspend fun applySources(selected: List<ChatInfo>, deselected: List<Long>) {
        app.awaitLibrary()
        for (info in selected) {
            app.library.source(
                ChatChoice(
                    info.id,
                    info.title,
                    info.canPost ?: true,
                    info.type in setOf("group", "supergroup", "channel"),
                    info.type == "channel",
                ),
                true,
            )
        }
        for (id in deselected) {
            val title = app.library.state.value.sources.firstOrNull { it.id == id }?.title ?: ""
            app.library.source(ChatChoice(id, title), false)
        }
        runCatching { app.library.reload() }
    }

    override suspend fun indexSources(
        progress: (processed: Int, total: Int, currentTitle: String?) -> Unit,
    ) {
        app.awaitLibrary()
        val ready = ensureTelegramReady()
        val auth = ready.auth ?: telegramAuthState()
        if (auth?.type != "authorizationStateReady") {
            throw IllegalStateException("Telegram is not connected.")
        }
        val sources = app.library.state.value.sources
        val total = sources.size
        if (total == 0) {
            progress(0, 0, null)
            return
        }
        progress(0, total, sources.firstOrNull()?.title)
        // app.refresh() resumes persisted source cursors through Library.refreshSources.
        app.refresh()
        progress(total, total, null)
    }

    override fun cloudSyncAvailable(): Boolean = true

    override suspend fun cloudSyncStatus(): CloudSyncStatus? {
        if (!opened || closed) return null
        val cloud = app.cloudSync
        val state = cloud.state.value
        val key = cloud.keyConfigured
        val enabled = cloud.enabled && key && !cloud.restoreOnly
        val phase =
            when {
                !key -> "key_required"
                cloud.restoreOnly || !enabled -> "disabled"
                state.phase in
                    setOf("offline", "syncing", "ready", "error") -> state.phase
                else -> "offline"
            }
        val pending = cloud.pendingCount()
        val error = if (phase == "error") safeCloudSyncError(state.error) else null
        return CloudSyncStatus(
            enabled = enabled,
            keyConfigured = key,
            phase = phase,
            lastSync = state.lastSync.takeIf { it > 0 },
            pending = pending,
            error = error,
            restoreOnly = cloud.restoreOnly,
        )
    }

    override suspend fun createCloudSyncRecoveryCode(): CloudSyncResult =
        try {
            val code = app.cloudSync.createRecoveryCodeStrict()
            app.cloudSync.setEnabled(true)
            val ready = app.telegram.auth.value.type == "authorizationStateReady"
            app.cloudSync.resetBackoff()
            app.cloudSync.connection(ready)
            app.cloudSync.signal()
            CloudSyncResult.Ok(recoveryCode = code)
        } catch (error: CancellationException) {
            throw error
        } catch (_: SyncKeyConflictException) {
            CloudSyncResult.KeyExists
        } catch (_: Throwable) {
            CloudSyncResult.Failed()
        }

    override suspend fun importCloudSyncRecoveryCode(recoveryCode: String): CloudSyncResult =
        try {
            app.cloudSync.importRecoveryCode(recoveryCode)
            app.cloudSync.setEnabled(true)
            val ready = app.telegram.auth.value.type == "authorizationStateReady"
            app.cloudSync.resetBackoff()
            app.cloudSync.connection(ready)
            app.cloudSync.signal()
            CloudSyncResult.Ok()
        } catch (error: CancellationException) {
            throw error
        } catch (_: SyncKeyConflictException) {
            CloudSyncResult.KeyConflict
        } catch (_: SyncInvalidRecoveryCodeException) {
            CloudSyncResult.InvalidCode
        } catch (_: IllegalArgumentException) {
            CloudSyncResult.InvalidCode
        } catch (_: Throwable) {
            CloudSyncResult.Failed()
        }

    override suspend fun enableCloudSync(): CloudSyncResult =
        try {
            if (!app.cloudSync.keyConfigured) return CloudSyncResult.KeyRequired
            val ready = ensureTelegramReady()
            ready.floodWaitSeconds?.let { return CloudSyncResult.FloodWait(it) }
            if (ready.busy) return CloudSyncResult.TelegramRequired
            val auth = ready.auth ?: telegramAuthState()
            if (auth?.type != "authorizationStateReady") {
                return CloudSyncResult.TelegramRequired
            }
            app.cloudSync.setEnabled(true)
            app.cloudSync.resetBackoff()
            app.cloudSync.connection(true)
            app.cloudSync.signal()
            CloudSyncResult.Ok()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            CloudSyncResult.Failed()
        }

    override suspend fun retryCloudSync(): CloudSyncResult =
        try {
            if (!app.cloudSync.keyConfigured) return CloudSyncResult.KeyRequired
            if (!app.cloudSync.enabled) return CloudSyncResult.Disabled
            app.cloudSync.refreshFloodDeadline()
            val remaining = app.cloudSync.retryAfterSeconds()
            if (remaining > 0) return CloudSyncResult.FloodWait(remaining)
            val ready = app.telegram.auth.value.type == "authorizationStateReady"
            app.cloudSync.connection(ready)
            if (!app.cloudSync.retry()) {
                val wait = app.cloudSync.retryAfterSeconds()
                return if (wait > 0) CloudSyncResult.FloodWait(wait) else CloudSyncResult.Failed()
            }
            CloudSyncResult.Ok()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            CloudSyncResult.Failed()
        }

    override suspend fun disableCloudSync(): CloudSyncResult {
        app.cloudSync.setEnabled(false)
        app.cloudSync.setRestoreOnly(false)
        return CloudSyncResult.Ok()
    }

    override suspend fun restoreCloudSync(recoveryCode: String): CloudSyncRestoreResult =
        try {
            app.cloudSync.restoreOnly(recoveryCode)
            CloudSyncRestoreResult.Restored
        } catch (error: CancellationException) {
            throw error
        } catch (error: CloudSyncUnavailableException) {
            CloudSyncRestoreResult.Unavailable(error.message)
        } catch (_: SyncKeyConflictException) {
            CloudSyncRestoreResult.Failed("Recovery key conflict.")
        } catch (_: SyncInvalidRecoveryCodeException) {
            CloudSyncRestoreResult.InvalidCode
        } catch (_: IllegalArgumentException) {
            CloudSyncRestoreResult.InvalidCode
        } catch (error: TelegramException) {
            if (error.code == 429) {
                CloudSyncRestoreResult.Failed("Too many attempts; retry later.")
            } else {
                CloudSyncRestoreResult.Failed("Telegram error while restoring.")
            }
        } catch (_: Throwable) {
            CloudSyncRestoreResult.Failed("CloudSync restore failed.")
        }

    private fun safeCloudSyncError(raw: String): String {
        val text = raw.lowercase()
        return when {
            "too large" in text || "payload" in text -> "Sync payload is too large."
            "flood" in text || "retry after" in text || "rate limit" in text ->
                "Telegram rate limit reached."
            "mismatch" in text || "does not match" in text ->
                "Recovery key does not match existing sync data."
            "not configured" in text || "key_required" in text ->
                "Recovery key is not configured."
            else -> "Cloud sync failed."
        }
    }

    companion object {
        private val CHAT_TYPES = setOf("group", "supergroup", "channel")
        private const val MAX_CANDIDATE_CHATS = 200
        private const val MAX_RESULT_CHATS = 50
        private const val MAX_INSPECT_CONCURRENCY = 8
    }
}
