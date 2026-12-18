package app.spotygram

import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

internal class ApiError(
    val status: Int,
    val code: String,
    override val message: String,
    val field: String? = null,
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message)

internal object ServerAuthSchema {
    const val STATE_PENDING_TELEGRAM = "pending_telegram"
    const val STATE_PENDING_DESTINATION = "pending_destination"
    const val STATE_PENDING_SOURCES = "pending_sources"
    const val STATE_READY = "ready"

    val STATES =
        setOf(
            STATE_PENDING_TELEGRAM,
            STATE_PENDING_DESTINATION,
            STATE_PENDING_SOURCES,
            STATE_READY,
        )

    private val profileColumns =
        linkedMapOf(
            "account_id" to "INTEGER",
            "setup_state" to "TEXT NOT NULL DEFAULT '$STATE_PENDING_TELEGRAM'",
            "telegram_user_id" to "INTEGER",
            "telegram_username" to "TEXT NOT NULL DEFAULT ''",
            "telegram_linked_at" to "INTEGER",
            "bot_username" to "TEXT NOT NULL DEFAULT ''",
            "bot_status" to "TEXT NOT NULL DEFAULT 'unknown'",
            "destination_id" to "INTEGER",
            "destination_title" to "TEXT NOT NULL DEFAULT ''",
            "destination_can_post" to "INTEGER NOT NULL DEFAULT 0",
            "cloud_sync_mode" to "TEXT NOT NULL DEFAULT 'skip'",
            "cloud_sync_state" to "TEXT NOT NULL DEFAULT 'none'",
            "cloud_sync_message" to "TEXT",
            "indexing_state" to "TEXT NOT NULL DEFAULT 'idle'",
            "indexing_processed" to "INTEGER NOT NULL DEFAULT 0",
            "indexing_total" to "INTEGER NOT NULL DEFAULT 0",
            "indexing_current_title" to "TEXT",
            "indexing_message" to "TEXT",
            "updated_at" to "INTEGER",
            "ready_at" to "INTEGER",
        )

    fun ensure(db: SqlDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS server_profiles(id INTEGER PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL)"
        )
        for ((column, definition) in profileColumns) {
            if (!hasColumn(db, "server_profiles", column)) {
                db.execSQL("ALTER TABLE server_profiles ADD COLUMN $column $definition")
            }
        }
        db.execSQL(
            "INSERT OR IGNORE INTO server_profiles(id,name,created_at) VALUES(1,'Owner',?)",
            arrayOf<Any?>(System.currentTimeMillis()),
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS server_accounts(" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "username TEXT NOT NULL COLLATE NOCASE UNIQUE," +
                "display_name TEXT NOT NULL," +
                "role TEXT NOT NULL," +
                "status TEXT NOT NULL," +
                "password_hash TEXT NOT NULL DEFAULT ''," +
                "totp_secret_enc TEXT NOT NULL DEFAULT ''," +
                "totp_confirmed INTEGER NOT NULL DEFAULT 0," +
                "profile_id INTEGER NOT NULL REFERENCES server_profiles(id)," +
                "created_at INTEGER NOT NULL," +
                "last_login_at INTEGER," +
                "invite_token_hash TEXT NOT NULL DEFAULT ''," +
                "invite_expires_at INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS server_sessions(" +
                "token_hash TEXT PRIMARY KEY," +
                "account_id INTEGER NOT NULL REFERENCES server_accounts(id) ON DELETE CASCADE," +
                "csrf_hash TEXT NOT NULL," +
                "created_at INTEGER NOT NULL," +
                "expires_at INTEGER NOT NULL," +
                "revoked_at INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS onboarding_sources(" +
                "profile_id INTEGER NOT NULL REFERENCES server_profiles(id) ON DELETE CASCADE," +
                "chat_id INTEGER NOT NULL," +
                "title TEXT NOT NULL," +
                "selected INTEGER NOT NULL DEFAULT 1," +
                "updated_at INTEGER NOT NULL," +
                "PRIMARY KEY(profile_id, chat_id))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS server_migrations(" +
                "id TEXT PRIMARY KEY," +
                "applied_at INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_server_accounts_profile_id ON server_accounts(profile_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_server_accounts_role ON server_accounts(role)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_server_accounts_invite_token_hash ON server_accounts(invite_token_hash)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_server_sessions_account_id ON server_sessions(account_id)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_server_sessions_expires_at ON server_sessions(expires_at)"
        )
    }

    fun hasColumn(db: SqlDatabase, table: String, column: String): Boolean =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            while (cursor.moveToNext()) if (cursor.getString(1) == column) return true
            false
        }
}

internal data class ProfileRecord(
    val id: Long,
    val name: String,
    val setupState: String,
    val telegramLinkedAt: Long?,
    val readyAt: Long?,
)

internal data class AccountRecord(
    val id: Long,
    val username: String,
    val displayName: String,
    val role: String,
    val status: String,
    val passwordHash: String,
    val totpSecretEnc: String,
    val totpEnabled: Boolean,
    val profileId: Long,
    val createdAt: Long,
    val lastLoginAt: Long?,
    val inviteTokenHash: String,
    val inviteExpiresAt: Long?,
)

internal data class SessionRecord(
    val tokenHash: String,
    val accountId: Long,
    val csrfHash: String,
    val createdAt: Long,
    val expiresAt: Long,
    val revokedAt: Long?,
)

internal data class AuthSession(
    val rawToken: String,
    val csrfToken: String,
    val session: SessionRecord,
    val account: AccountRecord,
    val profile: ProfileRecord,
) {
    val setupRequired: Boolean get() = profile.setupState != "ready"
}

internal data class BootstrapOutcome(
    val session: AuthSession,
    val totpSecret: String,
    val totpUri: String,
)

internal data class InviteOutcome(
    val account: AccountRecord,
    val profile: ProfileRecord,
    val token: String,
    val expiresAt: Long,
)

internal sealed class BootstrapResult {
    data class Created(val outcome: BootstrapOutcome) : BootstrapResult()
    data class AlreadyCompleted(val account: AccountRecord?) : BootstrapResult()
}

internal class SlidingWindowRateLimiter(private val clock: () -> Long) {
    private val lock = Any()
    private val attempts = mutableMapOf<String, ArrayDeque<Long>>()

    fun retryAfterSeconds(key: String, limit: Int, windowMillis: Long): Long? = synchronized(lock) {
        val now = clock()
        val queue = attempts.getOrPut(key) { ArrayDeque() }
        prune(queue, now, windowMillis)
        if (queue.size < limit) return null
        val oldest = queue.firstOrNull() ?: return null
        val remaining = oldest + windowMillis - now
        ((remaining + 999L) / 1000L).coerceAtLeast(1L)
    }

    fun recordFailure(key: String, limit: Int, windowMillis: Long) = synchronized(lock) {
        val now = clock()
        val queue = attempts.getOrPut(key) { ArrayDeque() }
        prune(queue, now, windowMillis)
        if (queue.size < limit) queue.addLast(now)
        Unit
    }

    private fun prune(queue: ArrayDeque<Long>, now: Long, windowMillis: Long) {
        while (queue.isNotEmpty() && queue.first() <= now - windowMillis) queue.removeFirst()
    }
}

internal class ServerAuthService(
    private val config: ServerConfig,
    private val db: SqlDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val secretBox = SecretBox { config.serverSecretKey() }

    init {
        ServerAuthSchema.ensure(db)
    }

    fun now(): Long = clock()

    fun profileName(profileId: Long): String? = profileById(profileId)?.name

    fun formatDate(millis: Long?): Any = if (millis == null) JSONObject.NULL else Instant.ofEpochMilli(millis).toString()

    fun adminExists(): Boolean =
        db.rawQuery("SELECT COUNT(*) FROM server_accounts WHERE role='admin'", null).use {
            it.moveToFirst()
            it.getInt(0) > 0
        }

    fun authenticate(rawSessionToken: String?): AuthSession? {
        if (rawSessionToken.isNullOrBlank()) return null
        val now = clock()
        val tokenHash = TokenHash.sha256Hex(rawSessionToken)
        val session =
            db.rawQuery(
                "SELECT account_id,csrf_hash,created_at,expires_at,COALESCE(revoked_at,0) FROM server_sessions WHERE token_hash=?",
                arrayOf(tokenHash),
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                SessionRecord(
                    tokenHash = tokenHash,
                    accountId = cursor.getLong(0),
                    csrfHash = cursor.getString(1),
                    createdAt = cursor.getLong(2),
                    expiresAt = cursor.getLong(3),
                    revokedAt = cursor.getLong(4).takeIf { it > 0 },
                )
            }
        if (session.revokedAt != null || session.expiresAt <= now) return null
        val account = accountById(session.accountId) ?: return null
        if (account.status != "active") return null
        val profile = profileById(account.profileId) ?: return null
        return AuthSession(
            rawToken = rawSessionToken,
            csrfToken = csrfFor(rawSessionToken),
            session = session,
            account = account,
            profile = profile,
        )
    }

    fun verifyCsrf(session: AuthSession, presented: String?): Boolean {
        if (presented.isNullOrEmpty()) return false
        val presentedHash = TokenHash.sha256Hex(presented)
        if (!TokenHash.constantTimeEquals(presentedHash, session.session.csrfHash)) return false
        return TokenHash.constantTimeEquals(presented, session.csrfToken)
    }

    fun bootstrap(
        providedToken: String,
        username: String,
        displayName: String,
        password: String,
        presentedSessionToken: String?,
    ): BootstrapResult {
        if (!TokenHash.constantTimeEquals(providedToken, config.adminBootstrapToken)) {
            throw ApiError(401, "invalid_bootstrap_token", "Invalid bootstrap token.")
        }
        if (adminExists()) return BootstrapResult.AlreadyCompleted(null)
        validateUsername(username)
        validateDisplayName(displayName)
        validatePassword(password)
        val now = clock()
        val passwordHash = PasswordHasher.hash(password)
        val totpSecret = Totp.generateSecret()
        val totpEncrypted = secretBox.encrypt(totpSecret)
        val rawSession = Tokens.newToken()
        val csrfToken = csrfFor(rawSession)
        val csrfHash = TokenHash.sha256Hex(csrfToken)
        val sessionHash = TokenHash.sha256Hex(rawSession)
        val expiresAt = now + SESSION_TTL_MILLIS

        return db.transaction {
            if (adminExists()) return@transaction BootstrapResult.AlreadyCompleted(null)
            db.execSQL(
                "INSERT INTO server_accounts(username,display_name,role,status,password_hash,totp_secret_enc,totp_confirmed,profile_id,created_at,last_login_at,invite_token_hash,invite_expires_at) VALUES(?,?,?,?,?,?,1,1,?,?,'',NULL)",
                arrayOf<Any?>(
                    username,
                    displayName,
                    "admin",
                    "active",
                    passwordHash,
                    totpEncrypted,
                    now,
                    now,
                ),
            )
            val accountId = lastInsertId()
            db.execSQL(
                "UPDATE server_profiles SET account_id=? WHERE id=1",
                arrayOf<Any?>(accountId),
            )
            if (!presentedSessionToken.isNullOrBlank()) {
                db.execSQL(
                    "UPDATE server_sessions SET revoked_at=? WHERE token_hash=? AND revoked_at IS NULL",
                    arrayOf<Any?>(now, TokenHash.sha256Hex(presentedSessionToken)),
                )
            }
            db.execSQL(
                "INSERT INTO server_sessions(token_hash,account_id,csrf_hash,created_at,expires_at,revoked_at) VALUES(?,?,?,?,?,NULL)",
                arrayOf<Any?>(sessionHash, accountId, csrfHash, now, expiresAt),
            )
            val account =
                AccountRecord(
                    id = accountId,
                    username = username,
                    displayName = displayName,
                    role = "admin",
                    status = "active",
                    passwordHash = passwordHash,
                    totpSecretEnc = totpEncrypted,
                    totpEnabled = true,
                    profileId = 1,
                    createdAt = now,
                    lastLoginAt = now,
                    inviteTokenHash = "",
                    inviteExpiresAt = null,
                )
            val profile = profileById(1) ?: error("Bootstrap profile missing")
            val session =
                SessionRecord(
                    tokenHash = sessionHash,
                    accountId = accountId,
                    csrfHash = csrfHash,
                    createdAt = now,
                    expiresAt = expiresAt,
                    revokedAt = null,
                )
            val auth =
                AuthSession(
                    rawToken = rawSession,
                    csrfToken = csrfToken,
                    session = session,
                    account = account,
                    profile = profile,
                )
            BootstrapResult.Created(
                BootstrapOutcome(
                    session = auth,
                    totpSecret = totpSecret,
                    totpUri = Totp.otpauthUri(totpSecret, username),
                )
            )
        }
    }

    fun login(
        username: String,
        password: String,
        totp: String?,
        presentedSessionToken: String?,
    ): AuthSession {
        val account = accountByUsername(username)
        if (account == null || account.status != "active" || !PasswordHasher.verify(password, account.passwordHash)) {
            throw ApiError(401, "invalid_credentials", "Invalid username or password.")
        }
        if (account.totpEnabled) {
            if (totp.isNullOrBlank()) {
                throw ApiError(401, "totp_required", "Two-factor authentication code required.")
            }
            val secret = secretBox.decrypt(account.totpSecretEnc)
                ?: throw ApiError(401, "invalid_totp", "Invalid two-factor authentication code.")
            if (!Totp.verify(secret, totp, clock())) {
                throw ApiError(401, "invalid_totp", "Invalid two-factor authentication code.")
            }
        }
        val now = clock()
        val rawSession = Tokens.newToken()
        val csrfToken = csrfFor(rawSession)
        val csrfHash = TokenHash.sha256Hex(csrfToken)
        val sessionHash = TokenHash.sha256Hex(rawSession)
        val expiresAt = now + SESSION_TTL_MILLIS
        return db.transaction {
            db.execSQL(
                "UPDATE server_accounts SET last_login_at=? WHERE id=?",
                arrayOf<Any?>(now, account.id),
            )
            if (!presentedSessionToken.isNullOrBlank()) {
                db.execSQL(
                    "UPDATE server_sessions SET revoked_at=? WHERE token_hash=? AND revoked_at IS NULL",
                    arrayOf<Any?>(now, TokenHash.sha256Hex(presentedSessionToken)),
                )
            }
            db.execSQL(
                "INSERT INTO server_sessions(token_hash,account_id,csrf_hash,created_at,expires_at,revoked_at) VALUES(?,?,?,?,?,NULL)",
                arrayOf<Any?>(sessionHash, account.id, csrfHash, now, expiresAt),
            )
            val profile = profileById(account.profileId) ?: error("Account profile missing")
            val session =
                SessionRecord(
                    tokenHash = sessionHash,
                    accountId = account.id,
                    csrfHash = csrfHash,
                    createdAt = now,
                    expiresAt = expiresAt,
                    revokedAt = null,
                )
            AuthSession(
                rawToken = rawSession,
                csrfToken = csrfToken,
                session = session,
                account = account.copy(lastLoginAt = now),
                profile = profile,
            )
        }
    }

    fun revokeSession(session: AuthSession) {
        val now = clock()
        db.transaction {
            db.execSQL(
                "UPDATE server_sessions SET revoked_at=? WHERE token_hash=? AND revoked_at IS NULL",
                arrayOf<Any?>(now, session.session.tokenHash),
            )
        }
    }

    fun acceptInvite(
        token: String,
        password: String,
        displayName: String?,
        presentedSessionToken: String?,
    ): AuthSession {
        if (token.isBlank()) throw ApiError(401, "invalid_invite", "Invite is invalid or has expired.")
        validatePassword(password)
        displayName?.let(::validateDisplayName)
        val tokenHash = TokenHash.sha256Hex(token)
        val now = clock()
        val candidate = accountByInviteHash(tokenHash)
        if (candidate == null || !validInvite(candidate, tokenHash, now)) {
            throw ApiError(401, "invalid_invite", "Invite is invalid or has expired.")
        }
        val passwordHash = PasswordHasher.hash(password)
        val rawSession = Tokens.newToken()
        val csrfToken = csrfFor(rawSession)
        val csrfHash = TokenHash.sha256Hex(csrfToken)
        val sessionHash = TokenHash.sha256Hex(rawSession)
        val expiresAt = now + SESSION_TTL_MILLIS
        return db.transaction {
            val account = accountByInviteHash(tokenHash)
            if (account == null || !validInvite(account, tokenHash, now)) {
                throw ApiError(401, "invalid_invite", "Invite is invalid or has expired.")
            }
            val updatedDisplayName = displayName ?: account.displayName
            db.execSQL(
                "UPDATE server_accounts SET password_hash=?, status='active', display_name=?, invite_token_hash='', invite_expires_at=NULL, last_login_at=? WHERE id=?",
                arrayOf<Any?>(passwordHash, updatedDisplayName, now, account.id),
            )
            if (displayName != null) {
                db.execSQL(
                    "UPDATE server_profiles SET name=? WHERE id=?",
                    arrayOf<Any?>(displayName, account.profileId),
                )
            }
            if (!presentedSessionToken.isNullOrBlank()) {
                db.execSQL(
                    "UPDATE server_sessions SET revoked_at=? WHERE token_hash=? AND revoked_at IS NULL",
                    arrayOf<Any?>(now, TokenHash.sha256Hex(presentedSessionToken)),
                )
            }
            db.execSQL(
                "INSERT INTO server_sessions(token_hash,account_id,csrf_hash,created_at,expires_at,revoked_at) VALUES(?,?,?,?,?,NULL)",
                arrayOf<Any?>(sessionHash, account.id, csrfHash, now, expiresAt),
            )
            val profile = profileById(account.profileId) ?: error("Account profile missing")
            val session =
                SessionRecord(
                    tokenHash = sessionHash,
                    accountId = account.id,
                    csrfHash = csrfHash,
                    createdAt = now,
                    expiresAt = expiresAt,
                    revokedAt = null,
                )
            AuthSession(
                rawToken = rawSession,
                csrfToken = csrfToken,
                session = session,
                account =
                    account.copy(
                        displayName = updatedDisplayName,
                        status = "active",
                        passwordHash = passwordHash,
                        lastLoginAt = now,
                        inviteTokenHash = "",
                        inviteExpiresAt = null,
                    ),
                profile = profile,
            )
        }
    }

    fun accounts(): List<Pair<AccountRecord, ProfileRecord>> =
        db.rawQuery(
            "SELECT a.id,a.username,a.display_name,a.role,a.status,a.password_hash,a.totp_secret_enc,a.totp_confirmed,a.profile_id,a.created_at,COALESCE(a.last_login_at,0),a.invite_token_hash,COALESCE(a.invite_expires_at,0),p.id,p.name,p.setup_state,COALESCE(p.telegram_linked_at,0),COALESCE(p.ready_at,0) " +
                "FROM server_accounts a JOIN server_profiles p ON p.id=a.profile_id ORDER BY a.id",
            null,
        ).use { cursor ->
            val list = mutableListOf<Pair<AccountRecord, ProfileRecord>>()
            while (cursor.moveToNext()) {
                val account = readAccount(cursor, 0)
                val profile =
                    ProfileRecord(
                        id = cursor.getLong(13),
                        name = cursor.getString(14),
                        setupState = cursor.getString(15),
                        telegramLinkedAt = cursor.getLong(16).takeIf { it > 0 },
                        readyAt = cursor.getLong(17).takeIf { it > 0 },
                    )
                list += account to profile
            }
            list
        }

    fun createInviteAccount(username: String, displayName: String, role: String?): InviteOutcome {
        validateUsername(username)
        validateDisplayName(displayName)
        if (role != null && role != "listener") {
            throw ApiError(400, "validation_error", "Only listener accounts can be invited.", field = "role")
        }
        if (accountByUsername(username) != null) {
            throw ApiError(409, "username_taken", "Username is already in use.", field = "username")
        }
        val now = clock()
        val rawToken = Tokens.newToken()
        val tokenHash = TokenHash.sha256Hex(rawToken)
        val expiresAt = now + INVITE_TTL_MILLIS
        return db.transaction {
            if (accountByUsername(username) != null) {
                throw ApiError(409, "username_taken", "Username is already in use.", field = "username")
            }
            db.execSQL(
                "INSERT INTO server_profiles(name,created_at,setup_state) VALUES(?,?,?)",
                arrayOf<Any?>(displayName, now, ServerAuthSchema.STATE_PENDING_TELEGRAM),
            )
            val profileId = lastInsertId()
            db.execSQL(
                "INSERT INTO server_accounts(username,display_name,role,status,password_hash,totp_secret_enc,totp_confirmed,profile_id,created_at,last_login_at,invite_token_hash,invite_expires_at) VALUES(?,?,?,?, '', '', 0, ?, ?, NULL, ?, ?)",
                arrayOf<Any?>(
                    username,
                    displayName,
                    "listener",
                    "invited",
                    profileId,
                    now,
                    tokenHash,
                    expiresAt,
                ),
            )
            val accountId = lastInsertId()
            db.execSQL(
                "UPDATE server_profiles SET account_id=? WHERE id=?",
                arrayOf<Any?>(accountId, profileId),
            )
            val profile =
                ProfileRecord(
                    id = profileId,
                    name = displayName,
                    setupState = ServerAuthSchema.STATE_PENDING_TELEGRAM,
                    telegramLinkedAt = null,
                    readyAt = null,
                )
            val account =
                AccountRecord(
                    id = accountId,
                    username = username,
                    displayName = displayName,
                    role = "listener",
                    status = "invited",
                    passwordHash = "",
                    totpSecretEnc = "",
                    totpEnabled = false,
                    profileId = profileId,
                    createdAt = now,
                    lastLoginAt = null,
                    inviteTokenHash = tokenHash,
                    inviteExpiresAt = expiresAt,
                )
            InviteOutcome(account, profile, rawToken, expiresAt)
        }
    }

    fun disableAccount(accountId: Long, actorAccountId: Long): Pair<AccountRecord, ProfileRecord> {
        val now = clock()
        return db.transaction {
            val account = accountById(accountId) ?: throw ApiError(404, "not_found", "Account not found.")
            if (accountId == actorAccountId) {
                throw ApiError(409, "self_disable", "You cannot disable your own account.")
            }
            if (account.role == "admin" && account.status == "active") {
                val activeAdmins =
                    db.rawQuery(
                        "SELECT COUNT(*) FROM server_accounts WHERE role='admin' AND status='active'",
                        null,
                    ).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                if (activeAdmins <= 1) {
                    throw ApiError(409, "last_admin", "Cannot disable the last active admin.")
                }
            }
            db.execSQL(
                "UPDATE server_accounts SET status='disabled' WHERE id=?",
                arrayOf<Any?>(accountId),
            )
            db.execSQL(
                "UPDATE server_sessions SET revoked_at=? WHERE account_id=? AND revoked_at IS NULL",
                arrayOf<Any?>(now, accountId),
            )
            val updated = account.copy(status = "disabled")
            val profile = profileById(account.profileId) ?: error("Account profile missing")
            updated to profile
        }
    }

    fun enableAccount(accountId: Long): Pair<AccountRecord, ProfileRecord> =
        db.transaction {
            val account = accountById(accountId) ?: throw ApiError(404, "not_found", "Account not found.")
            val updated =
                if (account.status == "disabled") {
                    db.execSQL(
                        "UPDATE server_accounts SET status='active' WHERE id=?",
                        arrayOf<Any?>(accountId),
                    )
                    account.copy(status = "active")
                } else {
                    account
                }
            val profile = profileById(account.profileId) ?: error("Account profile missing")
            updated to profile
        }

    fun revokeAccountSessions(accountId: Long): Boolean {
        db.transaction {
            if (accountById(accountId) == null) {
                throw ApiError(404, "not_found", "Account not found.")
            }
            db.execSQL(
                "DELETE FROM server_sessions WHERE account_id=?",
                arrayOf<Any?>(accountId),
            )
        }
        return true
    }

    fun accountJson(account: AccountRecord): JSONObject =
        JSONObject()
            .put("id", account.id.toString())
            .put("username", account.username)
            .put("displayName", account.displayName)
            .put("role", account.role)
            .put("status", account.status)
            .put("totpEnabled", account.totpEnabled)

    fun profileJson(profile: ProfileRecord): JSONObject =
        JSONObject()
            .put("id", profile.id.toString())
            .put("name", profile.name)
            .put("setupState", profile.setupState)

    fun adminAccountJson(account: AccountRecord, profile: ProfileRecord): JSONObject =
        JSONObject()
            .put("id", account.id.toString())
            .put("username", account.username)
            .put("displayName", account.displayName)
            .put("role", account.role)
            .put("status", account.status)
            .put("setupState", profile.setupState)
            .put("profileId", account.profileId.toString())
            .put("createdAt", formatDate(account.createdAt))
            .put("lastLoginAt", formatDate(account.lastLoginAt))
            .put("inviteExpiresAt", formatDate(account.inviteExpiresAt))

    fun authResponse(session: AuthSession, includeTotp: BootstrapOutcome? = null): JSONObject {
        val json =
            JSONObject()
                .put("account", accountJson(session.account))
                .put("profile", profileJson(session.profile))
                .put("csrfToken", session.csrfToken)
                .put("setupRequired", session.setupRequired)
        if (includeTotp != null) {
            json.put(
                "totp",
                JSONObject()
                    .put("secret", includeTotp.totpSecret)
                    .put("otpauthUri", includeTotp.totpUri),
            )
        }
        return json
    }

    fun sessionResponse(session: AuthSession?): JSONObject {
        if (session == null) {
            return JSONObject()
                .put("authenticated", false)
                .put("bootstrapRequired", !adminExists())
        }
        return JSONObject()
            .put("authenticated", true)
            .put("bootstrapRequired", false)
            .put("account", accountJson(session.account))
            .put("profile", profileJson(session.profile))
            .put("csrfToken", session.csrfToken)
            .put("setupRequired", session.setupRequired)
    }

    fun onboardingStatus(session: AuthSession): JSONObject {
        val profile = session.profile
        return JSONObject()
            .put(
                "profile",
                JSONObject()
                    .put("id", profile.id.toString())
                    .put("name", profile.name),
            )
            .put("state", profile.setupState)
            .put("telegramLinked", profile.telegramLinkedAt != null)
            .put("destinationConfigured", false)
            .put("sources", JSONArray())
            .put(
                "indexing",
                JSONObject().put("active", false),
            )
    }

    fun csrfFor(rawSessionToken: String): String {
        val key = Base64.getDecoder().decode(config.serverSecretKey())
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(mac.doFinal("mlib-csrf:$rawSessionToken".toByteArray(Charsets.UTF_8)))
    }

    private fun validInvite(account: AccountRecord, tokenHash: String, now: Long): Boolean =
        account.inviteTokenHash.isNotEmpty() &&
            account.inviteTokenHash == tokenHash &&
            account.status == "invited" &&
            account.inviteExpiresAt != null &&
            account.inviteExpiresAt > now

    private fun accountByUsername(username: String): AccountRecord? =
        db.rawQuery(
            "SELECT $ACCOUNT_COLUMNS FROM server_accounts WHERE username=? COLLATE NOCASE",
            arrayOf(username),
        ).use { cursor ->
            if (cursor.moveToFirst()) readAccount(cursor, 0) else null
        }

    private fun accountByInviteHash(tokenHash: String): AccountRecord? =
        db.rawQuery(
            "SELECT $ACCOUNT_COLUMNS FROM server_accounts WHERE invite_token_hash=?",
            arrayOf(tokenHash),
        ).use { cursor ->
            if (cursor.moveToFirst()) readAccount(cursor, 0) else null
        }

    private fun accountById(id: Long): AccountRecord? =
        db.rawQuery(
            "SELECT $ACCOUNT_COLUMNS FROM server_accounts WHERE id=?",
            arrayOf(id.toString()),
        ).use { cursor ->
            if (cursor.moveToFirst()) readAccount(cursor, 0) else null
        }

    private fun profileById(id: Long): ProfileRecord? =
        db.rawQuery(
            "SELECT id,name,setup_state,COALESCE(telegram_linked_at,0),COALESCE(ready_at,0) FROM server_profiles WHERE id=?",
            arrayOf(id.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            ProfileRecord(
                id = cursor.getLong(0),
                name = cursor.getString(1),
                setupState = cursor.getString(2),
                telegramLinkedAt = cursor.getLong(3).takeIf { it > 0 },
                readyAt = cursor.getLong(4).takeIf { it > 0 },
            )
        }

    private fun readAccount(cursor: SqlCursor, offset: Int): AccountRecord {
        val totpEncrypted = cursor.getString(offset + 6)
        return AccountRecord(
            id = cursor.getLong(offset + 0),
            username = cursor.getString(offset + 1),
            displayName = cursor.getString(offset + 2),
            role = cursor.getString(offset + 3),
            status = cursor.getString(offset + 4),
            passwordHash = cursor.getString(offset + 5),
            totpSecretEnc = totpEncrypted,
            totpEnabled = cursor.getInt(offset + 7) != 0 && totpEncrypted.isNotEmpty(),
            profileId = cursor.getLong(offset + 8),
            createdAt = cursor.getLong(offset + 9),
            lastLoginAt = cursor.getLong(offset + 10).takeIf { it > 0 },
            inviteTokenHash = cursor.getString(offset + 11),
            inviteExpiresAt = cursor.getLong(offset + 12).takeIf { it > 0 },
        )
    }

    private fun lastInsertId(): Long =
        db.rawQuery("SELECT last_insert_rowid()", null).use {
            it.moveToFirst()
            it.getLong(0)
        }

    private fun validateUsername(username: String) {
        if (!USERNAME_REGEX.matches(username)) {
            throw ApiError(
                400,
                "validation_error",
                "Username must be 3-32 characters using letters, numbers, dot, underscore or hyphen.",
                field = "username",
            )
        }
    }

    private fun validateDisplayName(displayName: String) {
        if (displayName.trim().isEmpty() || displayName.length > 80) {
            throw ApiError(
                400,
                "validation_error",
                "Display name must be 1-80 characters.",
                field = "displayName",
            )
        }
    }

    private fun validatePassword(password: String) {
        if (password.length < 12 || password.length > 256) {
            throw ApiError(
                400,
                "validation_error",
                "Password must be 12-256 characters.",
                field = "password",
            )
        }
    }

    companion object {
        const val SESSION_TTL_SECONDS = 2_592_000L
        const val SESSION_TTL_MILLIS = SESSION_TTL_SECONDS * 1_000L
        const val INVITE_TTL_MILLIS = 48L * 60L * 60L * 1_000L
        private val USERNAME_REGEX = Regex("^[A-Za-z0-9._-]{3,32}$")
        private const val ACCOUNT_COLUMNS =
            "id,username,display_name,role,status,password_hash,totp_secret_enc,totp_confirmed,profile_id,created_at,COALESCE(last_login_at,0),invite_token_hash,COALESCE(invite_expires_at,0)"
    }
}
