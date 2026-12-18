package app.spotygram

import java.io.File
import java.util.Base64
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

enum class TelegramInput { PHONE, CODE, PASSWORD, EMAIL }

data class TelegramAccount(val id: Long, val username: String = "")

/** Outcome of one Telegram auth action, mapped to the onboarding HTTP contract. */
data class TelegramActionResult(
    val auth: AuthState? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val invalidInput: Boolean = false,
    val floodWaitSeconds: Long? = null,
    val account: TelegramAccount? = null,
)

data class BotCheckResult(
    val status: String,
    val username: String? = null,
    val chatId: Long? = null,
    val message: String? = null,
)

data class BotStartResult(
    val status: String,
    val message: String? = null,
)

data class ChatInfo(
    val id: Long,
    val title: String,
    val type: String,
    val canPost: Boolean? = null,
    val isMember: Boolean? = null,
    val isBot: Boolean = false,
    val isSyncStorage: Boolean = false,
    val isOwnerOrAdmin: Boolean? = null,
)

sealed interface CloudSyncRestoreResult {
    data object Restored : CloudSyncRestoreResult
    data object InvalidCode : CloudSyncRestoreResult
    data class Unavailable(val message: String? = null) : CloudSyncRestoreResult
    data class Failed(val message: String? = null) : CloudSyncRestoreResult
}

data class CloudSyncStatus(
    val enabled: Boolean = false,
    val keyConfigured: Boolean = false,
    val phase: String = "offline",
    val lastSync: Long? = null,
    val pending: Int = 0,
    val error: String? = null,
    val restoreOnly: Boolean = false,
)

sealed interface CloudSyncResult {
    data class Ok(
        val recoveryCode: String? = null,
        val status: CloudSyncStatus? = null,
        val retryAfterSeconds: Long? = null,
    ) : CloudSyncResult

    data object KeyExists : CloudSyncResult
    data object KeyConflict : CloudSyncResult
    data object InvalidCode : CloudSyncResult
    data object KeyRequired : CloudSyncResult
    data object Disabled : CloudSyncResult
    data object TelegramRequired : CloudSyncResult
    data class FloodWait(val seconds: Long) : CloudSyncResult
    data class RateLimited(val seconds: Long) : CloudSyncResult
    data class Unavailable(val message: String? = null) : CloudSyncResult
    data class Failed(val message: String? = null) : CloudSyncResult
}

/**
 * Testable boundary around the real SpotygramApp/Telegram/Library/CloudSync stack.
 * The HTTP onboarding service never talks to TDLib directly; fake runtimes drive tests.
 */
interface OnboardingRuntime {
    val profileId: Long

    suspend fun open()
    suspend fun close()

    fun telegramAuthState(): AuthState?
    fun telegramRuntimeError(): String? = null

    suspend fun startTelegram(): TelegramActionResult
    suspend fun ensureTelegramReady(): TelegramActionResult
    suspend fun submitTelegram(
        value: String,
        expected: AuthState,
        input: TelegramInput,
    ): TelegramActionResult

    suspend fun resendTelegramCode(): TelegramActionResult
    suspend fun requestQrTelegram(): TelegramActionResult
    suspend fun cancelQrToPhone(): TelegramActionResult
    suspend fun logoutTelegram(): TelegramActionResult
    suspend fun telegramAccount(): TelegramAccount?

    suspend fun checkBot(username: String): BotCheckResult
    suspend fun startBot(username: String): BotStartResult

    suspend fun listChats(query: String): List<ChatInfo>
    suspend fun inspectChat(chatId: Long): ChatInfo?

    suspend fun applySources(selected: List<ChatInfo>, deselected: List<Long>)
    suspend fun indexSources(progress: (processed: Int, total: Int, currentTitle: String?) -> Unit)

    /** True only for runtimes that can lazily resolve Telegram track artwork. */
    val supportsTelegramArtwork: Boolean get() = false

    /** Bounded lazy artwork preparation; fakes default to unavailable. */
    suspend fun prepareTrackArtwork(trackId: String): ArtworkFetchResult =
        ArtworkFetchResult.Unavailable

    fun cloudSyncAvailable(): Boolean = false
    suspend fun restoreCloudSync(recoveryCode: String): CloudSyncRestoreResult =
        CloudSyncRestoreResult.Unavailable("CloudSync restore is not available")

    suspend fun cloudSyncStatus(): CloudSyncStatus? = null

    suspend fun createCloudSyncRecoveryCode(): CloudSyncResult =
        CloudSyncResult.Unavailable("CloudSync is not available")

    suspend fun importCloudSyncRecoveryCode(recoveryCode: String): CloudSyncResult =
        CloudSyncResult.Unavailable("CloudSync is not available")

    suspend fun enableCloudSync(): CloudSyncResult =
        CloudSyncResult.Unavailable("CloudSync is not available")

    suspend fun retryCloudSync(): CloudSyncResult =
        CloudSyncResult.Unavailable("CloudSync is not available")

    suspend fun disableCloudSync(): CloudSyncResult = CloudSyncResult.Ok()
}

interface OnboardingRuntimeProvider {
    /** Capability is code-level so status GET can report it without creating a runtime. */
    val cloudSyncRestoreSupported: Boolean get() = false

    /** Never creates a runtime or TDLib client. */
    fun peekRuntime(profileId: Long): OnboardingRuntime? = null

    suspend fun <T> withRuntime(
        profileId: Long,
        block: suspend (OnboardingRuntime) -> T,
    ): T

    suspend fun <T> withRuntimeLease(
        profileId: Long,
        block: suspend (OnboardingRuntime) -> T,
    ): T = withRuntime(profileId, block)

    fun setRuntimeOpenedListener(listener: (Long) -> Unit) {}
}

internal data class ProfileOnboardingRecord(
    val id: Long,
    val name: String,
    val setupState: String,
    val telegramUserId: Long?,
    val telegramUsername: String,
    val telegramLinkedAt: Long?,
    val botUsername: String,
    val botStatus: String,
    val destinationId: Long?,
    val destinationTitle: String,
    val destinationCanPost: Boolean,
    val cloudSyncMode: String,
    val cloudSyncState: String,
    val cloudSyncMessage: String?,
    val indexingState: String,
    val indexingProcessed: Int,
    val indexingTotal: Int,
    val indexingCurrentTitle: String?,
    val indexingMessage: String?,
    val updatedAt: Long?,
    val readyAt: Long?,
)

internal data class OnboardingSourceRow(
    val chatId: Long,
    val title: String,
    val selected: Boolean,
)

internal fun normalizeOnboardingPhone(
    value: String,
    defaultRegion: String = Locale.getDefault().country,
): String? {
    val compact = value.trim().filterNot { it.isWhitespace() || it in "()-." }
    val international = if (compact.startsWith("00")) "+" + compact.drop(2) else compact
    val digits = international.removePrefix("+")
    if (
        digits.isEmpty() ||
            international.count { it == '+' } > 1 ||
            digits.any { it !in '0'..'9' } ||
            (international.startsWith("+") && digits.length < 5)
    ) {
        return null
    }
    val normalized = internationalPhoneNumber(international, defaultRegion)
    if (
        !normalized.startsWith('+') ||
            normalized.length !in 6..16 ||
            normalized.drop(1).any { it !in '0'..'9' } ||
            normalized.getOrNull(1) == '0'
    ) {
        return null
    }
    return normalized
}

internal fun maskOnboardingPhone(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return ""
    val digits = trimmed.filter { it.isDigit() }
    if (digits.isEmpty()) return ""
    if (digits.length <= 4) return "*".repeat(digits.length)
    val head = digits.take(2)
    val tail = digits.takeLast(2)
    return if (trimmed.startsWith("+")) "+$head***$tail" else "$head***$tail"
}

/**
 * Session-scoped onboarding orchestrator. All state is keyed by the profile derived
 * from the authenticated session; client-supplied profile ids are never read.
 */
class OnboardingService(
    private val config: ServerConfig,
    private val db: SqlDatabase,
    private val provider: OnboardingRuntimeProvider,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val backgroundScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val enqueue: (suspend () -> Unit) -> Unit = { block ->
        backgroundScope.launch { block() }
    },
) {
    private val indexLock = Any()
    private val CLOUD_SYNC_PHASES =
        setOf("offline", "key_required", "syncing", "ready", "error", "disabled")
    private val activeIndexing = mutableSetOf<Long>()

    init {
        ServerAuthSchema.ensure(db)
        // A running job from a previous process is resumable, not actively running.
        db.execSQL(
            "UPDATE server_profiles SET indexing_state='idle', indexing_current_title=NULL WHERE indexing_state='running'"
        )
        provider.setRuntimeOpenedListener { profileId -> resumeIndexing(profileId) }
    }

    fun close() {
        val job = backgroundScope.coroutineContext[Job] ?: return
        runBlocking { withTimeoutOrNull(2_000) { job.cancelAndJoin() } }
    }

    // ---- status -------------------------------------------------------------

    fun statusJson(profileId: Long): JSONObject {
        val profile = loadProfile(profileId)
        val sources = loadSources(profileId)
        val active = synchronized(indexLock) { profileId in activeIndexing }
        val telegram = telegramJson(profile)
        val selectedSources = sources.filter { it.selected }
        val botChecked = profile.botStatus == "present" || profile.botStatus == "start_requested"
        val destinationOk =
            profile.destinationId != null && profile.destinationCanPost
        val canComplete =
            profile.setupState != ServerAuthSchema.STATE_READY &&
                profile.telegramLinkedAt != null &&
                botChecked &&
                destinationOk &&
                selectedSources.isNotEmpty()
        val indexingState =
            if (active) "running"
            else profile.indexingState.ifBlank { "idle" }.let {
                if (it in setOf("idle", "running", "done", "error")) it else "idle"
            }
        val cloudAvailable = provider.cloudSyncRestoreSupported
        val cloudState =
            profile.cloudSyncState.ifBlank { "none" }.let {
                if (it in setOf("none", "available", "restored", "error", "enabled")) it
                else "none"
            }
        val cloudStatus = cloudSyncSnapshot(profile, requireReady = false).status
        return JSONObject()
            .put(
                "profile",
                JSONObject().put("id", profile.id.toString()).put("name", profile.name),
            )
            .put("state", profile.setupState)
            .put("telegramLinked", profile.telegramLinkedAt != null)
            .put("telegram", telegram)
            .put(
                "bot",
                JSONObject()
                    .put("username", profile.botUsername.ifBlank { config.musicBotUsername })
                    .put("status", profile.botStatus.ifBlank { "unknown" }),
            )
            .put("destinationConfigured", profile.destinationId != null)
            .put(
                "destination",
                profile.destinationId?.let { id ->
                    JSONObject()
                        .put("id", id.toString())
                        .put("title", profile.destinationTitle)
                        .put("canPost", profile.destinationCanPost)
                } ?: JSONObject.NULL,
            )
            .put(
                "sources",
                JSONArray().apply {
                    sources.forEach { source ->
                        put(
                            JSONObject()
                                .put("id", source.chatId.toString())
                                .put("title", source.title)
                                .put("selected", source.selected),
                        )
                    }
                },
            )
            .put(
                "cloudsync",
                JSONObject()
                    .put("available", cloudAvailable)
                    .put("state", cloudState)
                    .put("message", profile.cloudSyncMessage ?: JSONObject.NULL)
                    .put("enabled", cloudStatus.enabled)
                    .put("keyConfigured", cloudStatus.keyConfigured)
                    .put("phase", cloudStatus.phase)
                    .put("lastSync", cloudStatus.lastSync ?: JSONObject.NULL)
                    .put("pending", cloudStatus.pending)
                    .put("error", cloudStatus.error ?: JSONObject.NULL)
                    .put("restoreOnly", cloudStatus.restoreOnly),
            )
            .put(
                "indexing",
                JSONObject()
                    .put("active", active)
                    .put("state", indexingState)
                    .put("processed", profile.indexingProcessed)
                    .put("total", profile.indexingTotal)
                    .put("currentTitle", profile.indexingCurrentTitle ?: JSONObject.NULL)
                    .put("message", profile.indexingMessage ?: JSONObject.NULL),
            )
            .put("canComplete", canComplete)
    }

    private fun telegramJson(profile: ProfileOnboardingRecord): JSONObject {
        val runtime = provider.peekRuntime(profile.id)
        val auth = runtime?.telegramAuthState()
        val effectiveAuth =
            if (auth != null && auth.type !in setOf("welcome", "starting")) auth else null
        if (effectiveAuth == null) {
            val runtimeError = runtime?.telegramRuntimeError()
            if (!runtimeError.isNullOrBlank()) {
                return telegramObject("error", null, runtimeError)
            }
            val status =
                if (profile.telegramLinkedAt != null) "ready" else "closed"
            return telegramObject(status, null, null)
        }
        val status = mapTelegramStatus(effectiveAuth)
        return telegramObject(
            status = status,
            auth = effectiveAuth,
            runtimeError = runtime?.telegramRuntimeError(),
        )
    }

    private fun telegramObject(
        status: String,
        auth: AuthState?,
        runtimeError: String?,
    ): JSONObject {
        val phone = auth?.phoneNumber?.trim().orEmpty()
        val error =
            when {
                !runtimeError.isNullOrBlank() -> runtimeError
                !auth?.error.isNullOrBlank() -> auth.error
                else -> null
            }
        return JSONObject()
            .put("status", status)
            .put("phoneMasked", if (phone.isBlank()) JSONObject.NULL else maskOnboardingPhone(phone))
            .put(
                "codeLength",
                if (status == "waiting_code" && (auth?.codeLength ?: 0) > 0) auth?.codeLength
                else JSONObject.NULL,
            )
            .put(
                "resendSeconds",
                if (status == "waiting_code") auth?.resendSeconds() ?: 0 else JSONObject.NULL,
            )
            .put(
                "qr",
                if (status == "waiting_qr" && auth != null)
                    JSONObject().put("link", auth.detail)
                else JSONObject.NULL,
            )
            .put("error", error ?: JSONObject.NULL)
    }

    private fun mapTelegramStatus(auth: AuthState?): String =
        when (auth?.type) {
            "authorizationStateClosed" -> "closed"
            "authorizationStateWaitPhoneNumber" -> "waiting_phone"
            "authorizationStateWaitCode",
            "authorizationStateWaitEmailAddress",
            "authorizationStateWaitEmailCode" -> "waiting_code"
            "authorizationStateWaitPassword" -> "waiting_password"
            "authorizationStateWaitOtherDeviceConfirmation" -> "waiting_qr"
            "authorizationStateReady" -> "ready"
            "welcome", "starting" -> "closed"
            null -> "closed"
            else -> if (!auth.error.isNullOrBlank()) "error" else "closed"
        }

    // ---- Telegram auth actions ---------------------------------------------

    fun startTelegram(profileId: Long): JSONObject {
        runAction(profileId) { runtime ->
            val result = runtime.startTelegram()
            if (result.floodWaitSeconds != null) throw floodWait(result.floodWaitSeconds)
            if (result.busy) throw busyError()
            if (!result.error.isNullOrBlank() && result.auth == null) {
                throw ApiError(503, "telegram_unavailable", "Telegram is unavailable.")
            }
            if (result.auth != null || result.error == null) {
                reconcileTelegram(profileId, runtime, result)
            }
        }
        return statusJson(profileId)
    }

    fun submitPhone(profileId: Long, rawPhone: String): JSONObject {
        val phone = normalizeOnboardingPhone(rawPhone)
            ?: throw ApiError(400, "invalid_phone", "Enter a valid international phone number.", field = "phone")
        runAction(profileId) { runtime ->
            val auth = currentAuth(runtime)
            if (auth.busy) throw busyError()
            if (
                auth.type != "authorizationStateWaitPhoneNumber" &&
                    !auth.canChangePhone &&
                    !auth.editingPhone
            ) {
                throw invalidState("Telegram is not waiting for a phone number.")
            }
            val result = runtime.submitTelegram(phone, auth, TelegramInput.PHONE)
            finishTelegramAction(profileId, runtime, result, TelegramInput.PHONE)
        }
        return statusJson(profileId)
    }

    fun submitCode(profileId: Long, code: String): JSONObject {
        if (code.isBlank()) {
            throw ApiError(400, "validation_error", "Field 'code' is required.", field = "code")
        }
        runAction(profileId) { runtime ->
            val auth = currentAuth(runtime)
            if (auth.busy) throw busyError()
            if (
                auth.type != "authorizationStateWaitCode" &&
                    auth.type != "authorizationStateWaitEmailCode"
            ) {
                throw invalidState("Telegram is not waiting for a login code.")
            }
            val result = runtime.submitTelegram(code.trim(), auth, TelegramInput.CODE)
            finishTelegramAction(profileId, runtime, result, TelegramInput.CODE)
        }
        return statusJson(profileId)
    }

    fun resendCode(profileId: Long): JSONObject {
        runAction(profileId) { runtime ->
            val auth = currentAuth(runtime)
            if (auth.busy) throw busyError()
            if (auth.type != "authorizationStateWaitCode") {
                throw invalidState("Telegram is not waiting for a login code.")
            }
            if (auth.resendSeconds() > 0) throw floodWait(auth.resendSeconds().toLong())
            val result = runtime.resendTelegramCode()
            finishTelegramAction(profileId, runtime, result, TelegramInput.CODE)
        }
        return statusJson(profileId)
    }

    fun submitPassword(profileId: Long, password: String): JSONObject {
        if (password.isEmpty()) {
            throw ApiError(400, "validation_error", "Field 'password' is required.", field = "password")
        }
        runAction(profileId) { runtime ->
            val auth = currentAuth(runtime)
            if (auth.busy) throw busyError()
            if (auth.type != "authorizationStateWaitPassword") {
                throw invalidState("Telegram is not waiting for a password.")
            }
            val result = runtime.submitTelegram(password, auth, TelegramInput.PASSWORD)
            finishTelegramAction(profileId, runtime, result, TelegramInput.PASSWORD)
        }
        return statusJson(profileId)
    }

    fun requestQr(profileId: Long): JSONObject {
        runAction(profileId) { runtime ->
            val auth = currentAuth(runtime)
            if (auth.busy) throw busyError()
            if (auth.type == "authorizationStateWaitOtherDeviceConfirmation") {
                reconcileTelegram(profileId, runtime, TelegramActionResult(auth = auth))
                return@runAction
            }
            if (
                auth.type != "authorizationStateWaitPhoneNumber" &&
                    !auth.canChangePhone
            ) {
                throw invalidState("QR login is not available in the current Telegram state.")
            }
            val result = runtime.requestQrTelegram()
            finishQrAction(profileId, runtime, result)
        }
        return statusJson(profileId)
    }

    fun cancelQr(profileId: Long): JSONObject {
        runAction(profileId) { runtime ->
            val auth = currentAuth(runtime)
            if (auth.busy) throw busyError()
            if (auth.type == "authorizationStateWaitPhoneNumber") {
                reconcileTelegram(profileId, runtime, TelegramActionResult(auth = auth))
                return@runAction
            }
            if (
                auth.type != "authorizationStateWaitOtherDeviceConfirmation" &&
                    !auth.canChangePhone
            ) {
                throw invalidState("Telegram is not waiting for QR authentication.")
            }
            val result = runtime.cancelQrToPhone()
            finishQrAction(profileId, runtime, result)
        }
        return statusJson(profileId)
    }

    private suspend fun finishQrAction(
        profileId: Long,
        runtime: OnboardingRuntime,
        result: TelegramActionResult,
    ) {
        if (result.busy) throw busyError()
        if (result.floodWaitSeconds != null) throw floodWait(result.floodWaitSeconds)
        if (!result.error.isNullOrBlank()) {
            throw invalidState(result.error.orEmpty().take(180))
        }
        reconcileTelegram(profileId, runtime, result)
    }

    fun logoutTelegram(profileId: Long): JSONObject {
        val profile = loadProfile(profileId)
        if (profile.telegramLinkedAt != null || provider.peekRuntime(profileId) != null) {
            runBlocking {
                provider.withRuntime(profileId) { runtime ->
                    val result = runCatching { runtime.logoutTelegram() }.getOrNull()
                    if (result?.floodWaitSeconds != null) throw floodWait(result.floodWaitSeconds)
                    if (result?.busy == true) throw busyError()
                }
            }
        }
        resetTelegramState(profileId)
        return statusJson(profileId)
    }

    private fun currentAuth(runtime: OnboardingRuntime): AuthState =
        runtime.telegramAuthState()
            ?: throw invalidState("Telegram authorization has not been started.")

    private suspend fun finishTelegramAction(
        profileId: Long,
        runtime: OnboardingRuntime,
        result: TelegramActionResult,
        input: TelegramInput,
    ) {
        if (result.busy) throw busyError()
        if (result.floodWaitSeconds != null) throw floodWait(result.floodWaitSeconds)
        if (result.invalidInput) {
            throw when (input) {
                TelegramInput.PHONE ->
                    ApiError(400, "invalid_phone", "Enter a valid international phone number.", field = "phone")
                TelegramInput.PASSWORD ->
                    ApiError(400, "invalid_password", "The password is invalid.", field = "password")
                else -> ApiError(400, "invalid_code", "The code is invalid.", field = "code")
            }
        }
        if (!result.error.isNullOrBlank()) {
            val message = result.error.orEmpty().take(180)
            val code =
                when (input) {
                    TelegramInput.PHONE -> "invalid_phone"
                    TelegramInput.PASSWORD -> "invalid_password"
                    TelegramInput.CODE -> "invalid_code"
                    TelegramInput.EMAIL -> "invalid_code"
                }
            throw ApiError(400, code, message)
        }
        reconcileTelegram(profileId, runtime, result)
    }

    private suspend fun reconcileTelegram(
        profileId: Long,
        runtime: OnboardingRuntime,
        result: TelegramActionResult,
    ) {
        val auth = result.auth ?: runtime.telegramAuthState() ?: return
        val status = mapTelegramStatus(auth)
        val profile = loadProfile(profileId)
        if (status == "ready") {
            val account = result.account ?: runCatching { runtime.telegramAccount() }.getOrNull()
            if (
                account != null &&
                    profile.telegramUserId != null &&
                    profile.telegramUserId != account.id
            ) {
                // Guard: a different Telegram account must not silently reuse the profile's
                // destination/library metadata. The library itself is never deleted here.
                resetTelegramState(profileId)
                throw ApiError(
                    409,
                    "telegram_account_mismatch",
                    "The Telegram account does not match this profile.",
                )
            }
            val now = clock()
            val nextState =
                when {
                    profile.setupState == ServerAuthSchema.STATE_READY -> ServerAuthSchema.STATE_READY
                    profile.setupState == ServerAuthSchema.STATE_PENDING_SOURCES ->
                        ServerAuthSchema.STATE_PENDING_SOURCES
                    profile.destinationId != null && profile.destinationCanPost ->
                        ServerAuthSchema.STATE_PENDING_SOURCES
                    else -> ServerAuthSchema.STATE_PENDING_DESTINATION
                }
            db.execSQL(
                "UPDATE server_profiles SET telegram_user_id=COALESCE(?, telegram_user_id), telegram_username=CASE WHEN ?<>'' THEN ? ELSE telegram_username END, telegram_linked_at=COALESCE(telegram_linked_at,?), setup_state=?, updated_at=? WHERE id=?",
                arrayOf<Any?>(
                    account?.id,
                    account?.username.orEmpty(),
                    account?.username.orEmpty(),
                    now,
                    nextState,
                    now,
                    profileId,
                ),
            )
            return
        }
        if (profile.telegramLinkedAt != null) {
            // Actions reconcile actual auth state before trusting persisted onboarding steps.
            resetTelegramState(profileId)
        }
    }

    private fun resetTelegramState(profileId: Long) {
        val now = clock()
        db.execSQL(
            "UPDATE server_profiles SET telegram_user_id=NULL, telegram_username='', telegram_linked_at=NULL, bot_status='unknown', setup_state=?, updated_at=? WHERE id=?",
            arrayOf<Any?>(ServerAuthSchema.STATE_PENDING_TELEGRAM, now, profileId),
        )
    }

    private suspend fun ensureTelegramLinked(
        profileId: Long,
        runtime: OnboardingRuntime,
        requireBot: Boolean = false,
    ) {
        val profile = loadProfile(profileId)
        if (profile.telegramLinkedAt == null) {
            throw ApiError(409, "telegram_required", "Link Telegram before continuing.")
        }
        val result = runtime.ensureTelegramReady()
        if (result.floodWaitSeconds != null) throw floodWait(result.floodWaitSeconds)
        if (result.busy) throw busyError()
        if (!result.error.isNullOrBlank() && result.auth == null) {
            resetTelegramState(profileId)
            throw ApiError(409, "telegram_required", "Telegram is not connected.")
        }
        val auth = result.auth ?: runtime.telegramAuthState()
        if (mapTelegramStatus(auth) != "ready") {
            resetTelegramState(profileId)
            throw ApiError(409, "telegram_required", "Telegram is not connected.")
        }
        val account = result.account ?: runCatching { runtime.telegramAccount() }.getOrNull()
        if (
            account != null &&
                profile.telegramUserId != null &&
                profile.telegramUserId != account.id
        ) {
            resetTelegramState(profileId)
            throw ApiError(
                409,
                "telegram_account_mismatch",
                "The Telegram account does not match this profile.",
            )
        }
        if (profile.telegramUserId == null && account != null) {
            val now = clock()
            db.execSQL(
                "UPDATE server_profiles SET telegram_user_id=?, telegram_username=?, updated_at=? WHERE id=?",
                arrayOf<Any?>(account.id, account.username, now, profileId),
            )
        }
        if (requireBot) {
            val refreshed = loadProfile(profileId)
            if (refreshed.botStatus != "present" && refreshed.botStatus != "start_requested") {
                throw ApiError(409, "bot_not_checked", "Check and start the music bot first.")
            }
        }
    }

    // ---- Bot ----------------------------------------------------------------

    fun checkBot(profileId: Long): JSONObject {
        val profile = loadProfile(profileId)
        if (profile.telegramLinkedAt == null) {
            throw ApiError(409, "telegram_required", "Link Telegram before continuing.")
        }
        val username = config.musicBotUsername
        runAction(profileId) { runtime ->
            ensureTelegramLinked(profileId, runtime)
            val result = runtime.checkBot(username)
            val status =
                when (result.status) {
                    "present", "not_started", "error" -> result.status
                    else -> "error"
                }
            val now = clock()
            db.execSQL(
                "UPDATE server_profiles SET bot_username=?, bot_status=?, updated_at=? WHERE id=?",
                arrayOf<Any?>(result.username?.takeIf { it.isNotBlank() } ?: username, status, now, profileId),
            )
        }
        return statusJson(profileId)
    }

    fun startBot(profileId: Long): JSONObject {
        val profile = loadProfile(profileId)
        if (profile.telegramLinkedAt == null) {
            throw ApiError(409, "telegram_required", "Link Telegram before continuing.")
        }
        val username = profile.botUsername.ifBlank { config.musicBotUsername }
        runAction(profileId) { runtime ->
            ensureTelegramLinked(profileId, runtime)
            val result = runtime.startBot(username)
            val status =
                when (result.status) {
                    "present", "start_requested" -> result.status
                    else -> "error"
                }
            if (status == "error") {
                val now = clock()
                db.execSQL(
                    "UPDATE server_profiles SET bot_username=?, bot_status='error', updated_at=? WHERE id=?",
                    arrayOf<Any?>(username, now, profileId),
                )
                throw ApiError(409, "bot_start_failed", "The music bot could not be started.")
            }
            val now = clock()
            db.execSQL(
                "UPDATE server_profiles SET bot_username=?, bot_status=?, updated_at=? WHERE id=?",
                arrayOf<Any?>(username, status, now, profileId),
            )
        }
        return statusJson(profileId)
    }

    // ---- Chats / destination / sources -------------------------------------

    fun reconfigure(profileId: Long, target: String?): JSONObject {
        val resolvedTarget = target ?: "destination"
        if (resolvedTarget != "destination" && resolvedTarget != "sources") {
            throw ApiError(
                400,
                "validation_error",
                "Field 'target' must be 'destination' or 'sources'.",
                field = "target",
            )
        }
        val profile = loadProfile(profileId)
        if (profile.setupState != ServerAuthSchema.STATE_READY) {
            throw invalidState("Onboarding can only be reconfigured when the profile is ready.")
        }
        val indexing =
            synchronized(indexLock) { profileId in activeIndexing } ||
                profile.indexingState == "running"
        if (indexing) {
            throw ApiError(409, "indexing_busy", "Indexing is currently running for this profile.")
        }
        val nextState =
            when (resolvedTarget) {
                "destination" -> ServerAuthSchema.STATE_PENDING_DESTINATION
                else -> ServerAuthSchema.STATE_PENDING_SOURCES
            }
        val now = clock()
        db.execSQL(
            "UPDATE server_profiles SET setup_state=?, updated_at=? WHERE id=?",
            arrayOf<Any?>(nextState, now, profileId),
        )
        return statusJson(profileId)
    }

    fun chats(profileId: Long, role: String, query: String): JSONObject {
        if (role != "destination" && role != "source") {
            throw ApiError(400, "validation_error", "Field 'role' must be destination or source.", field = "role")
        }
        val profile = loadProfile(profileId)
        if (profile.telegramLinkedAt == null) {
            throw ApiError(409, "telegram_required", "Link Telegram before continuing.")
        }
        val selected = loadSources(profileId).filter { it.selected }.map { it.chatId }.toSet()
        val items =
            runBlocking {
                provider.withRuntime(profileId) { runtime ->
                    ensureTelegramLinked(profileId, runtime)
                    val chats = runtime.listChats(query.trim())
                    filterChats(chats, role).take(MAX_CHAT_RESULTS).map { info ->
                        val json =
                            JSONObject()
                                .put("id", info.id.toString())
                                .put("title", info.title)
                                .put("type", info.type)
                        info.canPost?.let { json.put("canPost", it) }
                        info.isMember?.let { json.put("isMember", it) }
                        info.isOwnerOrAdmin?.let { json.put("isOwnerOrAdmin", it) }
                        if (role == "source") json.put("selected", info.id in selected)
                        json
                    }
                }
            }
        return JSONObject().put("items", JSONArray(items))
    }

    internal fun filterChats(chats: List<ChatInfo>, role: String): List<ChatInfo> {
        return chats.asSequence()
            .filter { isAllowedChatType(it.type) }
            .filter { !it.isSyncStorage && !it.title.startsWith("mlib-", ignoreCase = true) }
            .filter { !it.isBot }
            .filter { it.isMember == true }
            .filter { it.isOwnerOrAdmin == true }
            .filter { role != "destination" || it.canPost == true }
            .distinctBy { it.id }
            .toList()
    }

    fun setDestination(profileId: Long, rawChatId: String): JSONObject {
        val chatId =
            rawChatId.trim().toLongOrNull()
                ?: throw ApiError(400, "validation_error", "Field 'chatId' must be a chat id.", field = "chatId")
        val profile = loadProfile(profileId)
        if (profile.telegramLinkedAt == null) {
            throw ApiError(409, "telegram_required", "Link Telegram before continuing.")
        }
        runAction(profileId) { runtime ->
            ensureTelegramLinked(profileId, runtime, requireBot = true)
            val info = runtime.inspectChat(chatId)
                ?: throw ApiError(404, "chat_not_found", "Destination chat was not found.")
            if (isInvalidChat(info)) {
                throw ApiError(400, "invalid_destination", "This chat cannot be used as a destination.")
            }
            if (info.isMember != true) {
                throw ApiError(422, "cannot_post", "You are not a member of this chat.")
            }
            if (info.isOwnerOrAdmin != true) {
                throw ApiError(422, "cannot_post", "You do not own or administer this chat.")
            }
            if (info.canPost != true) {
                throw ApiError(422, "cannot_post", "You cannot post to this chat.")
            }
            val current = loadProfile(profileId)
            val nextState =
                when (current.setupState) {
                    ServerAuthSchema.STATE_READY -> ServerAuthSchema.STATE_READY
                    ServerAuthSchema.STATE_PENDING_SOURCES -> ServerAuthSchema.STATE_PENDING_SOURCES
                    else -> ServerAuthSchema.STATE_PENDING_SOURCES
                }
            val now = clock()
            db.execSQL(
                "UPDATE server_profiles SET destination_id=?, destination_title=?, destination_can_post=1, setup_state=?, updated_at=? WHERE id=?",
                arrayOf<Any?>(chatId, info.title.shorten(TITLE_LIMIT), nextState, now, profileId),
            )
        }
        return statusJson(profileId)
    }

    fun setSources(profileId: Long, rawIds: List<String>): JSONObject {
        if (rawIds.size > MAX_SOURCE_CHOICES) {
            throw ApiError(400, "validation_error", "Too many source chats.", field = "sourceIds")
        }
        val ids =
            rawIds.map { value ->
                value.trim().toLongOrNull()
                    ?: throw ApiError(400, "validation_error", "Field 'sourceIds' must contain chat ids.", field = "sourceIds")
            }.distinct()
        val profile = loadProfile(profileId)
        if (profile.telegramLinkedAt == null) {
            throw ApiError(409, "telegram_required", "Link Telegram before continuing.")
        }
        var launchIndex = false
        runAction(profileId) { runtime ->
            ensureTelegramLinked(profileId, runtime)
            val infos = mutableListOf<ChatInfo>()
            for (id in ids) {
                val info = runtime.inspectChat(id)
                    ?: throw ApiError(404, "chat_not_found", "Source chat was not found.")
                if (isInvalidChat(info)) {
                    throw ApiError(400, "invalid_source", "This chat cannot be used as a source.")
                }
                if (info.isMember != true) {
                    throw ApiError(422, "source_not_accessible", "You do not have access to this chat.")
                }
                if (info.isOwnerOrAdmin != true) {
                    throw ApiError(422, "source_not_accessible", "You do not own or administer this chat.")
                }
                infos += info
            }
            val previous = loadSources(profileId)
            val selectedIds = infos.map { it.id }.toSet()
            val deselected = previous.filter { it.selected && it.chatId !in selectedIds }.map { it.chatId }
            val now = clock()
            db.transaction {
                for (info in infos) {
                    db.execSQL(
                        "INSERT INTO onboarding_sources(profile_id,chat_id,title,selected,updated_at) VALUES(?,?,?,1,?) " +
                            "ON CONFLICT(profile_id,chat_id) DO UPDATE SET title=excluded.title, selected=1, updated_at=excluded.updated_at",
                        arrayOf<Any?>(profileId, info.id, info.title.shorten(TITLE_LIMIT), now),
                    )
                }
                for (row in previous) {
                    if (row.chatId !in selectedIds && row.selected) {
                        db.execSQL(
                            "UPDATE onboarding_sources SET selected=0, updated_at=? WHERE profile_id=? AND chat_id=?",
                            arrayOf<Any?>(now, profileId, row.chatId),
                        )
                    }
                }
            }
            runtime.applySources(infos, deselected)
            val current = loadProfile(profileId)
            if (
                current.setupState == ServerAuthSchema.STATE_PENDING_DESTINATION &&
                    current.destinationId != null &&
                    current.destinationCanPost
            ) {
                db.execSQL(
                    "UPDATE server_profiles SET setup_state=?, updated_at=? WHERE id=?",
                    arrayOf<Any?>(ServerAuthSchema.STATE_PENDING_SOURCES, now, profileId),
                )
            }
            launchIndex = infos.isNotEmpty()
        }
        if (launchIndex) launchIndexing(profileId)
        return statusJson(profileId)
    }

    // ---- CloudSync ----------------------------------------------------------

    private data class CloudSyncSnapshot(
        val status: CloudSyncStatus,
        val active: Boolean,
        val available: Boolean,
    )

    private fun cloudSyncSnapshot(
        profile: ProfileOnboardingRecord,
        requireReady: Boolean,
    ): CloudSyncSnapshot {
        if (requireReady && profile.setupState != ServerAuthSchema.STATE_READY) {
            throw ApiError(403, "setup_required", "Complete onboarding before using this endpoint.")
        }
        val runtime = provider.peekRuntime(profile.id)
        val active = runtime != null
        val live =
            if (runtime != null && runtime.cloudSyncAvailable()) {
                runCatching { runBlocking { runtime.cloudSyncStatus() } }.getOrNull()
            } else {
                null
            }
        val available = provider.cloudSyncRestoreSupported || active
        val mode = profile.cloudSyncMode.ifBlank { "skip" }
        if (live != null) {
            val key = live.keyConfigured
            val restoreOnly = live.restoreOnly || mode == "restore"
            val enabled = live.enabled && key && !restoreOnly
            val phase =
                when {
                    !key -> "key_required"
                    restoreOnly || !enabled -> "disabled"
                    live.phase in CLOUD_SYNC_PHASES &&
                        live.phase !in setOf("key_required", "disabled") -> live.phase
                    else -> "offline"
                }
            val error = if (phase == "error") safeCloudSyncError(live.error) else null
            return CloudSyncSnapshot(
                CloudSyncStatus(
                    enabled = enabled,
                    keyConfigured = key,
                    phase = phase,
                    lastSync = live.lastSync?.takeIf { it > 0 },
                    pending = live.pending.coerceAtLeast(0),
                    error = error,
                    restoreOnly = restoreOnly,
                ),
                active,
                available,
            )
        }
        val key = syncKeyConfigured(profile.id)
        val restoreOnly = mode == "restore"
        val enabled = key && mode == "enabled"
        val phase =
            when {
                !key -> "key_required"
                profile.cloudSyncState == "error" -> "error"
                !enabled -> "disabled"
                else -> "offline"
            }
        val error = if (phase == "error") safeCloudSyncError(profile.cloudSyncMessage) else null
        return CloudSyncSnapshot(
            CloudSyncStatus(
                enabled = enabled,
                keyConfigured = key,
                phase = phase,
                lastSync = null,
                pending = readOnlyPendingCount(profile.id),
                error = error,
                restoreOnly = restoreOnly,
            ),
            active,
            available,
        )
    }

    private fun cloudSyncStatusJson(snapshot: CloudSyncSnapshot): JSONObject {
        val status = snapshot.status
        return JSONObject()
            .put("available", snapshot.available)
            .put("enabled", status.enabled)
            .put("keyConfigured", status.keyConfigured)
            .put("phase", status.phase)
            .put("lastSync", status.lastSync ?: JSONObject.NULL)
            .put("pending", status.pending)
            .put("error", status.error ?: JSONObject.NULL)
            .put("restoreOnly", status.restoreOnly)
            .put("active", snapshot.active)
    }

    fun cloudSyncStatusJson(profileId: Long): JSONObject {
        val profile = loadProfile(profileId)
        return cloudSyncStatusJson(cloudSyncSnapshot(profile, requireReady = true))
    }

    private fun requireReadyProfile(profileId: Long): ProfileOnboardingRecord {
        val profile = loadProfile(profileId)
        if (profile.setupState != ServerAuthSchema.STATE_READY) {
            throw ApiError(403, "setup_required", "Complete onboarding before using this endpoint.")
        }
        return profile
    }

    private fun runCloudSyncOperation(
        profileId: Long,
        block: suspend (OnboardingRuntime) -> CloudSyncResult,
    ): CloudSyncResult =
        try {
            runBlocking { provider.withRuntime(profileId, block) }
        } catch (error: ApiError) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            CloudSyncResult.Unavailable()
        }

    fun createCloudSyncRecoveryCode(profileId: Long): JSONObject {
        requireReadyProfile(profileId)
        val result =
            runCloudSyncOperation(profileId) { runtime ->
                if (!runtime.cloudSyncAvailable()) CloudSyncResult.Unavailable()
                else runtime.createCloudSyncRecoveryCode()
            }
        if (result !is CloudSyncResult.Ok) throw cloudSyncError(result)
        val code =
            result.recoveryCode
                ?: throw ApiError(422, "cloud_sync_failed", "Cloud sync failed.")
        updateCloudSyncRecord(profileId, "enabled", "enabled", null)
        val status = cloudSyncSnapshot(loadProfile(profileId), requireReady = true)
        return JSONObject()
            .put("recoveryCode", code)
            .put("status", cloudSyncStatusJson(status))
    }

    fun importCloudSyncRecoveryCode(profileId: Long, recoveryCode: String): JSONObject {
        requireReadyProfile(profileId)
        if (recoveryCode.isBlank()) {
            throw ApiError(400, "invalid_recovery_code", "The recovery code is invalid.")
        }
        val result =
            runCloudSyncOperation(profileId) { runtime ->
                if (!runtime.cloudSyncAvailable()) CloudSyncResult.Unavailable()
                else runtime.importCloudSyncRecoveryCode(recoveryCode)
            }
        if (result !is CloudSyncResult.Ok) throw cloudSyncError(result)
        updateCloudSyncRecord(profileId, "enabled", "enabled", null)
        val status = cloudSyncSnapshot(loadProfile(profileId), requireReady = true)
        return JSONObject().put("status", cloudSyncStatusJson(status))
    }

    private fun enableCloudSyncCore(profileId: Long, requireReady: Boolean): CloudSyncSnapshot {
        if (requireReady) requireReadyProfile(profileId) else loadProfile(profileId)
        val result =
            try {
                runBlocking {
                    provider.withRuntime(profileId) { runtime ->
                        if (!runtime.cloudSyncAvailable()) {
                            return@withRuntime CloudSyncResult.Unavailable()
                        }
                        if (loadProfile(profileId).telegramLinkedAt == null) {
                            return@withRuntime CloudSyncResult.TelegramRequired
                        }
                        val enabled = runtime.enableCloudSync()
                        if (enabled is CloudSyncResult.Ok) {
                            try {
                                ensureTelegramLinked(profileId, runtime)
                            } catch (error: Throwable) {
                                runCatching { runtime.disableCloudSync() }
                                throw error
                            }
                        }
                        enabled
                    }
                }
            } catch (error: ApiError) {
                throw error
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                CloudSyncResult.Unavailable()
            }
        if (result !is CloudSyncResult.Ok) throw cloudSyncError(result)
        updateCloudSyncRecord(profileId, "enabled", "enabled", null)
        return cloudSyncSnapshot(loadProfile(profileId), requireReady)
    }

    fun enableCloudSync(profileId: Long): JSONObject {
        val snapshot = enableCloudSyncCore(profileId, requireReady = true)
        return JSONObject().put("status", cloudSyncStatusJson(snapshot))
    }

    fun enableCloudSyncOnboarding(profileId: Long): JSONObject {
        enableCloudSyncCore(profileId, requireReady = false)
        return statusJson(profileId)
    }

    fun retryCloudSync(profileId: Long): JSONObject {
        val profile = requireReadyProfile(profileId)
        if (profile.cloudSyncMode == "skip" || profile.cloudSyncMode == "restore") {
            throw ApiError(409, "sync_disabled", "Enable cloud sync first.")
        }
        val result =
            runCloudSyncOperation(profileId) { runtime ->
                if (!runtime.cloudSyncAvailable()) CloudSyncResult.Unavailable()
                else runtime.retryCloudSync()
            }
        if (result !is CloudSyncResult.Ok) throw cloudSyncError(result)
        val status = cloudSyncSnapshot(loadProfile(profileId), requireReady = true)
        return JSONObject().put("status", cloudSyncStatusJson(status))
    }

    fun configureCloudSync(profileId: Long, mode: String, recoveryCode: String?): JSONObject {
        when (mode) {
            "skip" -> {
                val now = clock()
                updateCloudSyncRecord(profileId, "skip", "none", null, now)
                provider.peekRuntime(profileId)?.takeIf { it.cloudSyncAvailable() }?.let { runtime ->
                    runCatching { runBlocking { runtime.disableCloudSync() } }
                }
            }
            "restore" -> {
                if (!provider.cloudSyncRestoreSupported) {
                    val now = clock()
                    db.execSQL(
                        "UPDATE server_profiles SET cloud_sync_mode='restore', cloud_sync_state='error', cloud_sync_message=?, updated_at=? WHERE id=?",
                        arrayOf<Any?>("CloudSync restore is unavailable.", now, profileId),
                    )
                    throw ApiError(
                        409,
                        "cloud_sync_unavailable",
                        "CloudSync restore is unavailable on this server.",
                    )
                }
                if (recoveryCode.isNullOrBlank()) {
                    throw ApiError(
                        400,
                        "validation_error",
                        "Field 'recoveryCode' is required for restore.",
                        field = "recoveryCode",
                    )
                }
                val profile = loadProfile(profileId)
                if (profile.telegramLinkedAt == null) {
                    throw ApiError(409, "telegram_required", "Link Telegram before restoring.")
                }
                val result =
                    runBlocking {
                        provider.withRuntime(profileId) { runtime ->
                            ensureTelegramLinked(profileId, runtime)
                            runtime.restoreCloudSync(recoveryCode)
                        }
                    }
                val now = clock()
                when (result) {
                    CloudSyncRestoreResult.Restored -> {
                        updateCloudSyncRecord(profileId, "restore", "restored", null, now)
                    }
                    CloudSyncRestoreResult.InvalidCode -> {
                        storeCloudError(profileId, "Recovery code is invalid.", now)
                        throw ApiError(400, "invalid_recovery_code", "The recovery code is invalid.")
                    }
                    is CloudSyncRestoreResult.Unavailable -> {
                        storeCloudError(profileId, "CloudSync restore is unavailable.", now)
                        throw ApiError(
                            409,
                            "cloud_sync_unavailable",
                            "No existing CloudSync data is available to restore.",
                        )
                    }
                    is CloudSyncRestoreResult.Failed -> {
                        storeCloudError(profileId, "CloudSync restore failed.", now)
                        throw ApiError(422, "cloud_sync_failed", "Cloud sync restore failed.")
                    }
                }
            }
            else -> throw ApiError(
                400,
                "validation_error",
                "Field 'mode' must be 'skip' or 'restore'.",
                field = "mode",
            )
        }
        return statusJson(profileId)
    }

    private fun cloudSyncError(result: CloudSyncResult): ApiError =
        when (result) {
            is CloudSyncResult.Ok -> error("Unexpected CloudSync result")
            CloudSyncResult.KeyExists ->
                ApiError(409, "recovery_key_exists", "A recovery key already exists for this profile.")
            CloudSyncResult.KeyConflict ->
                ApiError(
                    409,
                    "recovery_key_conflict",
                    "A different recovery key is already configured.",
                )
            CloudSyncResult.InvalidCode ->
                ApiError(400, "invalid_recovery_code", "The recovery code is invalid.")
            CloudSyncResult.KeyRequired ->
                ApiError(409, "sync_key_required", "Create or import a recovery key first.")
            CloudSyncResult.Disabled ->
                ApiError(409, "sync_disabled", "Enable cloud sync first.")
            CloudSyncResult.TelegramRequired ->
                ApiError(409, "telegram_required", "Link Telegram before continuing.")
            is CloudSyncResult.FloodWait ->
                ApiError(
                    429,
                    "flood_wait",
                    "Too many attempts; retry later.",
                    retryAfterSeconds = result.seconds.coerceAtLeast(1),
                )
            is CloudSyncResult.RateLimited ->
                ApiError(
                    429,
                    "rate_limited",
                    "Too many attempts; retry later.",
                    retryAfterSeconds = result.seconds.coerceAtLeast(1),
                )
            is CloudSyncResult.Unavailable ->
                ApiError(409, "cloud_sync_unavailable", "Cloud sync is unavailable.")
            is CloudSyncResult.Failed ->
                ApiError(422, "cloud_sync_failed", "Cloud sync failed.")
        }

    private fun updateCloudSyncRecord(
        profileId: Long,
        mode: String,
        state: String,
        message: String?,
        now: Long = clock(),
    ) {
        db.execSQL(
            "UPDATE server_profiles SET cloud_sync_mode=?, cloud_sync_state=?, cloud_sync_message=?, updated_at=? WHERE id=?",
            arrayOf<Any?>(mode, state, message, now, profileId),
        )
    }

    private fun syncKeyConfigured(profileId: Long): Boolean {
        val file = File(config.profileRoot(profileId), "sync.key")
        if (!file.isFile) return false
        return runCatching {
            val text = file.readText().trim()
            val key =
                runCatching { Base64.getDecoder().decode(text) }
                    .recoverCatching { Base64.getUrlDecoder().decode(text) }
                    .getOrThrow()
            key.size == 32
        }.getOrDefault(false)
    }

    private fun readOnlyPendingCount(profileId: Long): Int {
        val file = File(config.profileRoot(profileId), "library.db")
        if (!file.isFile) return 0
        return runCatching {
            Class.forName("org.sqlite.JDBC")
            val config = org.sqlite.SQLiteConfig().apply { setReadOnly(true) }
            config.createConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
                val bound =
                    connection
                        .prepareStatement("SELECT value FROM sync_meta WHERE key='account'")
                        .use { statement ->
                            statement.executeQuery().use { rows ->
                                if (rows.next()) rows.getString(1)?.toLongOrNull() ?: 0L else 0L
                            }
                        }
                val sql =
                    if (bound == 0L) {
                        "SELECT COUNT(*) FROM sync_values WHERE pending=1 AND account=0"
                    } else {
                        "SELECT COUNT(*) FROM sync_values WHERE pending=1 AND (account=? OR account=0)"
                    }
                connection.prepareStatement(sql).use { statement ->
                    if (bound != 0L) statement.setLong(1, bound)
                    statement.executeQuery().use { rows -> if (rows.next()) rows.getInt(1) else 0 }
                }
            }
        }.getOrDefault(0)
    }

    private fun safeCloudSyncError(raw: String?): String {
        if (raw.isNullOrBlank()) return "Cloud sync failed."
        val text = raw.lowercase()
        return when {
            "too large" in text || "payload" in text -> "Sync payload is too large."
            "flood" in text || "retry after" in text || "rate limit" in text ->
                "Telegram rate limit reached."
            "mismatch" in text || "does not match" in text ->
                "Recovery key does not match existing sync data."
            "not configured" in text || "key_required" in text || "key required" in text ->
                "Recovery key is not configured."
            "invalid" in text && "code" in text -> "The recovery code is invalid."
            "unavailable" in text -> "Cloud sync is unavailable."
            "too many" in text -> "Too many attempts; retry later."
            else -> "Cloud sync failed."
        }
    }

    private fun storeCloudError(profileId: Long, message: String, now: Long) {
        updateCloudSyncRecord(profileId, "restore", "error", message, now)
    }

    // ---- Complete / indexing ------------------------------------------------

    fun complete(profileId: Long): JSONObject {
        val profile = loadProfile(profileId)
        if (profile.setupState == ServerAuthSchema.STATE_READY) {
            val selected = loadSources(profileId).count { it.selected }
            if (selected > 0 && loadProfile(profileId).indexingState != "done") {
                launchIndexing(profileId)
            }
            return statusJson(profileId)
        }
        if (profile.telegramLinkedAt == null) {
            throw ApiError(409, "telegram_required", "Link Telegram before completing onboarding.")
        }
        runAction(profileId) { runtime ->
            ensureTelegramLinked(profileId, runtime, requireBot = true)
            val current = loadProfile(profileId)
            val destinationId = current.destinationId
                ?: throw ApiError(409, "destination_required", "Choose a destination chat first.")
            val info = runtime.inspectChat(destinationId)
                ?: throw ApiError(409, "destination_required", "The destination chat is no longer available.")
            if (isInvalidChat(info)) {
                throw ApiError(409, "invalid_destination", "The destination chat is not valid.")
            }
            if (info.isMember != true || info.isOwnerOrAdmin != true || info.canPost != true) {
                val now = clock()
                db.execSQL(
                    "UPDATE server_profiles SET destination_can_post=0, updated_at=? WHERE id=?",
                    arrayOf<Any?>(now, profileId),
                )
                throw ApiError(422, "cannot_post", "You cannot post to the destination chat.")
            }
            val selected = loadSources(profileId).filter { it.selected }
            if (selected.isEmpty()) {
                throw ApiError(409, "sources_required", "Select at least one source chat.")
            }
            for (source in selected) {
                val sourceInfo = runtime.inspectChat(source.chatId)
                    ?: throw ApiError(
                        409,
                        "source_not_accessible",
                        "A selected source chat is no longer available.",
                    )
                if (isInvalidChat(sourceInfo)) {
                    throw ApiError(409, "invalid_source", "A selected source chat is not valid.")
                }
                if (sourceInfo.isMember != true || sourceInfo.isOwnerOrAdmin != true) {
                    throw ApiError(
                        422,
                        "source_not_accessible",
                        "You no longer have access to a selected source chat.",
                    )
                }
            }
            val now = clock()
            db.execSQL(
                "UPDATE server_profiles SET destination_title=?, destination_can_post=1, setup_state=?, ready_at=COALESCE(ready_at,?), updated_at=? WHERE id=?",
                arrayOf<Any?>(
                    info.title.shorten(TITLE_LIMIT),
                    ServerAuthSchema.STATE_READY,
                    now,
                    now,
                    profileId,
                ),
            )
        }
        launchIndexing(profileId)
        return statusJson(profileId)
    }

    private fun launchIndexing(profileId: Long) {
        val selected = loadSources(profileId).filter { it.selected }
        if (selected.isEmpty()) return
        synchronized(indexLock) {
            if (!activeIndexing.add(profileId)) return
        }
        val initialTotal = selected.size
        updateIndexing(profileId, "running", 0, initialTotal, null, null)
        enqueue {
            var processed = 0
            var total = initialTotal
            var currentTitle: String? = null
            try {
                provider.withRuntime(profileId) { runtime ->
                    runtime.indexSources { done, count, title ->
                        processed = done.coerceAtLeast(0)
                        total = if (count > 0) count else initialTotal
                        currentTitle = title
                        updateIndexing(profileId, "running", processed, total, currentTitle, null)
                    }
                }
                val finalTotal = maxOf(total, initialTotal)
                val finalProcessed = maxOf(processed, finalTotal)
                updateIndexing(profileId, "done", finalProcessed, finalTotal, null, null)
            } catch (error: CancellationException) {
                updateIndexing(profileId, "idle", processed, total, null, "Indexing interrupted")
                throw error
            } catch (_: Throwable) {
                updateIndexing(profileId, "error", processed, total, null, "Indexing failed")
            } finally {
                synchronized(indexLock) { activeIndexing.remove(profileId) }
            }
        }
    }

    private fun resumeIndexing(profileId: Long) {
        val profile = runCatching { loadProfile(profileId) }.getOrNull() ?: return
        if (profile.setupState == ServerAuthSchema.STATE_PENDING_TELEGRAM) return
        val selected = loadSources(profileId).count { it.selected }
        if (selected == 0) return
        if (profile.indexingState == "done") return
        launchIndexing(profileId)
    }

    private fun updateIndexing(
        profileId: Long,
        state: String,
        processed: Int,
        total: Int,
        currentTitle: String?,
        message: String?,
    ) {
        db.execSQL(
            "UPDATE server_profiles SET indexing_state=?, indexing_processed=?, indexing_total=?, indexing_current_title=?, indexing_message=?, updated_at=? WHERE id=?",
            arrayOf<Any?>(
                state,
                processed.coerceAtLeast(0),
                total.coerceAtLeast(0),
                currentTitle,
                message,
                clock(),
                profileId,
            ),
        )
    }

    // ---- Shared helpers -----------------------------------------------------

    private inline fun runAction(
        profileId: Long,
        crossinline block: suspend (OnboardingRuntime) -> Unit,
    ) {
        runBlocking {
            provider.withRuntime(profileId) { runtime -> block(runtime) }
        }
    }

    private fun busyError(): ApiError =
        ApiError(409, "telegram_busy", "A Telegram authorization request is already in progress.")

    private fun invalidState(message: String): ApiError =
        ApiError(409, "invalid_state", message)

    private fun floodWait(seconds: Long): ApiError =
        ApiError(
            429,
            "flood_wait",
            "Too many attempts; retry later.",
            retryAfterSeconds = seconds.coerceAtLeast(1),
        )

    private fun loadProfile(profileId: Long): ProfileOnboardingRecord =
        db.rawQuery(
            "SELECT id,name,setup_state,telegram_user_id,telegram_username,telegram_linked_at," +
                "bot_username,bot_status,destination_id,destination_title,destination_can_post," +
                "cloud_sync_mode,cloud_sync_state,cloud_sync_message,indexing_state," +
                "indexing_processed,indexing_total,indexing_current_title,indexing_message," +
                "updated_at,ready_at FROM server_profiles WHERE id=?",
            arrayOf(profileId.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) {
                throw ApiError(404, "not_found", "Profile not found.")
            }
            ProfileOnboardingRecord(
                id = cursor.getLong(0),
                name = cursor.getString(1),
                setupState = cursor.getString(2),
                telegramUserId = cursor.getLong(3).takeIf { it > 0 },
                telegramUsername = cursor.getString(4),
                telegramLinkedAt = cursor.getLong(5).takeIf { it > 0 },
                botUsername = cursor.getString(6),
                botStatus = cursor.getString(7),
                destinationId = cursor.getLong(8).takeIf { it != 0L },
                destinationTitle = cursor.getString(9),
                destinationCanPost = cursor.getInt(10) != 0,
                cloudSyncMode = cursor.getString(11),
                cloudSyncState = cursor.getString(12),
                cloudSyncMessage = cursor.getString(13).takeIf { it.isNotEmpty() },
                indexingState = cursor.getString(14),
                indexingProcessed = cursor.getInt(15),
                indexingTotal = cursor.getInt(16),
                indexingCurrentTitle = cursor.getString(17).takeIf { it.isNotEmpty() },
                indexingMessage = cursor.getString(18).takeIf { it.isNotEmpty() },
                updatedAt = cursor.getLong(19).takeIf { it > 0 },
                readyAt = cursor.getLong(20).takeIf { it > 0 },
            )
        }

    private fun loadSources(profileId: Long): List<OnboardingSourceRow> =
        db.rawQuery(
            "SELECT chat_id,title,selected FROM onboarding_sources WHERE profile_id=? ORDER BY title,chat_id",
            arrayOf(profileId.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        OnboardingSourceRow(
                            chatId = cursor.getLong(0),
                            title = cursor.getString(1),
                            selected = cursor.getInt(2) != 0,
                        )
                    )
                }
            }
        }

    private fun isAllowedChatType(type: String): Boolean =
        type.lowercase(Locale.ROOT) in ALLOWED_CHAT_TYPES

    private fun isInvalidChat(info: ChatInfo): Boolean =
        info.isSyncStorage ||
            info.isBot ||
            info.title.startsWith("mlib-", ignoreCase = true) ||
            !isAllowedChatType(info.type)

    private fun String.shorten(limit: Int): String =
        if (length <= limit) this else take(limit)

    companion object {
        private const val MAX_CHAT_RESULTS = 50
        private const val MAX_SOURCE_CHOICES = 200
        private const val TITLE_LIMIT = 256
        private val ALLOWED_CHAT_TYPES = setOf("group", "supergroup", "channel")
    }
}
