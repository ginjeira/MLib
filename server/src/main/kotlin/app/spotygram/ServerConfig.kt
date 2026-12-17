package app.spotygram

import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/** Environment-driven configuration for the headless MLib server. */
class ServerConfig {
    private fun setting(property: String, environment: String): String? =
        System.getProperty(property) ?: System.getenv(environment)?.takeIf { it.isNotBlank() }

    val dataDir: File =
        (System.getProperty("mlib.server.data")
            ?: System.getenv("MLIB_SERVER_DATA")
            ?: defaultDataDirectory())
            .let(::File)
            .canonicalFile
    /** Server-wide cache (shared process services); profile caches live under each profile root. */
    val cacheDir = File(dataDir, "cache")
    /**
     * Server Wave 3 architecture decision: accounts, sessions, profiles and onboarding
     * metadata live in one global auth database; profile-owned Telegram/library data lives
     * under [profileRoot]. Legacy `<data>/library.db` auth tables and profile-1 library are
     * migrated by [ServerDataMigrator].
     */
    val serverDbFile: File = File(dataDir, "server.db")
    val nativeDir: String? =
        System.getProperty("spotygram.native.dir") ?: System.getenv("MLIB_NATIVE_DIR")

    /** Profile-owned directory: library.db, preferences, telegram, tdlib.key, sync.key. */
    fun profileRoot(profileId: Long): File =
        File(dataDir, "profiles/${profileId.coerceAtLeast(1)}").canonicalFile

    fun profileCacheDir(profileId: Long): File = File(profileRoot(profileId), "cache")

    /** Trusted MTProto bot username used by onboarding; configurable per deployment. */
    val musicBotUsername: String =
        (System.getenv("MLIB_MUSIC_BOT_USERNAME") ?: "MusicsHuntersbot")
            .trim()
            .removePrefix("@")
            .ifBlank { "MusicsHuntersbot" }
    val port: Int =
        (setting("mlib.server.port", "MLIB_SERVER_PORT") ?: "8080")
            .toIntOrNull()
            ?.coerceIn(0, 65_535) ?: 8080

    /** "Safe by default": plain HTTP is bound to loopback unless explicitly widened. */
    val host: String = setting("mlib.server.host", "MLIB_SERVER_HOST") ?: "127.0.0.1"

    /** Service token for Wave 1; replaced by accounts in Wave 2. Never null. */
    val streamToken: String by lazy { resolveStreamToken() }

    /**
     * True only when this process milled a fresh token. Callers may print it
     * once; environment-provided or reused tokens are never echoed.
     */
    @Volatile
    var generatedStreamToken: Boolean = false
        private set

    /** Session cookies are Secure by default; only explicit local HTTP dev disables it. */
    val cookieSecure: Boolean =
        when ((setting("mlib.cookie.secure", "MLIB_COOKIE_SECURE") ?: "true").trim().lowercase()) {
            "false", "0", "no" -> false
            else -> true
        }

    /** One-time admin bootstrap token: env/system property or a private generated file. */
    val adminBootstrapToken: String by lazy { resolveAdminBootstrapToken() }

    @Volatile
    var generatedAdminBootstrapToken: Boolean = false
        private set

    val cacheTtlMillis: Long =
        ((System.getenv("MLIB_CACHE_TTL_MINUTES") ?: "10").toLongOrNull() ?: 10L) * 60_000L
    val cacheMaxBytes: Long =
        ((System.getenv("MLIB_CACHE_MAX_MB") ?: "5000").toLongOrNull() ?: 5_000L) * 1_048_576L

    /** How long one stream request may wait for a TDLib download. */
    val downloadTimeoutMillis: Long =
        ((setting("mlib.download.timeout.seconds", "MLIB_DOWNLOAD_TIMEOUT_SECONDS") ?: "120")
            .toLongOrNull() ?: 120L)
            .coerceIn(1L, 3_600L) * 1_000L
    val maxConcurrentDownloads: Int =
        (setting("mlib.downloads.max", "MLIB_MAX_DOWNLOADS")?.toIntOrNull() ?: 2)
            .coerceIn(1, 32)
    val maxConcurrentStreams: Int =
        (setting("mlib.streams.max", "MLIB_MAX_STREAMS")?.toIntOrNull() ?: 8)
            .coerceIn(1, 64)
    val httpThreads: Int =
        (setting("mlib.http.threads", "MLIB_HTTP_THREADS")?.toIntOrNull() ?: 8)
            .coerceIn(4, 64)
        .coerceAtLeast(maxConcurrentStreams + 1)

    /**
     * Bounds for the JDK HTTP server (`sun.net.httpserver.maxReqTime` /
     * `maxRspTime`). They stop a slow request or reader from holding a worker
     * and stream slot forever. Defaults: 30s to receive a request, 300s to
     * send a response; override with MLIB_HTTP_MAX_REQ_SECONDS /
     * MLIB_HTTP_MAX_RSP_SECONDS (or the matching system properties).
     */
    val httpMaxRequestSeconds: Int =
        (setting("mlib.http.maxreq.seconds", "MLIB_HTTP_MAX_REQ_SECONDS")
            ?: System.getProperty("sun.net.httpserver.maxReqTime")
            ?: "30")
            .toIntOrNull()
            ?.coerceIn(1, 3_600) ?: 30
    val httpMaxResponseSeconds: Int =
        (setting("mlib.http.maxrsp.seconds", "MLIB_HTTP_MAX_RSP_SECONDS")
            ?: System.getProperty("sun.net.httpserver.maxRspTime")
            ?: "300")
            .toIntOrNull()
            ?.coerceIn(1, 3_600) ?: 300

    /** Local media roots. Track paths outside these roots are never served. */
    val mediaRoots: List<File> =
        buildList {
            add(dataDir)
            val configured =
                System.getProperty("mlib.media.roots")
                    ?: System.getenv("MLIB_MEDIA_ROOTS")
            configured
                ?.split(File.pathSeparatorChar)
                ?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                ?.forEach { add(File(it)) }
        }
            .mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
            .distinct()

    val telegramEnabled: Boolean =
        (System.getenv("MLIB_TELEGRAM_ENABLED") ?: "1") != "0"
    val consoleLogin: Boolean =
        (System.getenv("MLIB_CONSOLE_LOGIN") ?: "1") != "0"
    val phone: String? = System.getenv("MLIB_TELEGRAM_PHONE")?.takeIf { it.isNotBlank() }
    val sourceChat: Long? = System.getenv("MLIB_SOURCE_CHAT")?.toLongOrNull()
    val sourceTitle: String = System.getenv("MLIB_SOURCE_TITLE") ?: "MLib source"
    val code: String? = System.getenv("MLIB_TELEGRAM_CODE")?.takeIf { it.isNotBlank() }
    val password: String? = System.getenv("MLIB_TELEGRAM_PASSWORD")?.takeIf { it.isNotBlank() }
    val locale: Locale =
        when ((System.getenv("MLIB_LANGUAGE") ?: "system").lowercase()) {
            "pt" -> Locale.forLanguageTag("pt-PT")
            "en" -> Locale.ENGLISH
            else -> Locale.getDefault()
        }

    init {
        FileSecurity.ensureDirectory(dataDir)
        FileSecurity.ensureDirectory(cacheDir)
    }

    /** Profile-scoped key helper used by runtimes; env override still takes precedence. */
    fun profileDatabaseKey(profileId: Long): String = databaseKey(profileRoot(profileId))

    private fun defaultDataDirectory(): String = when {
        System.getProperty("os.name").startsWith("Windows") ->
            File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "MLibServer").absolutePath
        System.getProperty("os.name").startsWith("Mac") ->
            File(System.getProperty("user.home"), "Library/Application Support/MLibServer").absolutePath
        else ->
            File(System.getenv("XDG_DATA_HOME") ?: "${System.getProperty("user.home")}/.local/share", "mlib-server").absolutePath
    }

    /**
     * TDLib database key: env override, an existing private file, or a new
     * 32-byte key created atomically. A malformed key always fails closed.
     */
    fun databaseKey(): String = databaseKey(dataDir)

    /**
     * TDLib database key for an explicit profile root (or the legacy server root when
     * called with the default). Explicit env/system property overrides still apply to the
     * whole process; everything else is stored inside the profile's own directory.
     */
    fun databaseKey(root: File): String {
        val provided =
            System.getProperty("mlib.tdlib.key")?.takeIf { it.isNotBlank() }
                ?: System.getenv("MLIB_TDLIB_KEY")?.takeIf { it.isNotBlank() }
        if (provided != null) {
            validateDatabaseKey(provided, "mlib.tdlib.key/MLIB_TDLIB_KEY")
            return provided
        }
        FileSecurity.ensureDirectory(root)
        val file = File(root, "tdlib.key")
        synchronized(keyLock) {
            if (file.isFile) {
                val stored = readKeyFile(file, "tdlib.key")
                validateDatabaseKey(stored, "tdlib.key")
                FileSecurity.setPrivateFile(file)
                return stored
            }
            val encoded = newDatabaseKey()
            if (FileSecurity.createExclusive(file, encoded.toByteArray(Charsets.UTF_8))) {
                FileSecurity.syncDirectory(root)
                return encoded
            }
            val stored = readKeyFile(file, "tdlib.key")
            validateDatabaseKey(stored, "tdlib.key")
            FileSecurity.setPrivateFile(file)
            return stored
        }
    }

    /**
     * Stable server-wide key for auth secrets (TOTP encryption and CSRF derivation).
     * Prefers the dedicated `server.key`; on upgraded W2 installs falls back to the legacy
     * root `tdlib.key` so existing sessions/TOTP secrets remain readable.
     */
    fun serverSecretKey(): String {
        val provided =
            System.getProperty("mlib.server.key")?.takeIf { it.isNotBlank() }
                ?: System.getenv("MLIB_SERVER_KEY")?.takeIf { it.isNotBlank() }
        if (provided != null) {
            validateDatabaseKey(provided, "mlib.server.key/MLIB_SERVER_KEY")
            return provided
        }
        val legacy = File(dataDir, "tdlib.key")
        val file = if (!File(dataDir, "server.key").isFile && legacy.isFile) legacy else File(dataDir, "server.key")
        if (file.isFile) {
            val stored = readKeyFile(file, file.name)
            validateDatabaseKey(stored, file.name)
            FileSecurity.setPrivateFile(file)
            return stored
        }
        synchronized(keyLock) {
            if (file.isFile) {
                val stored = readKeyFile(file, file.name)
                validateDatabaseKey(stored, file.name)
                FileSecurity.setPrivateFile(file)
                return stored
            }
            val encoded = newDatabaseKey()
            if (FileSecurity.createExclusive(file, encoded.toByteArray(Charsets.UTF_8))) {
                FileSecurity.syncDirectory(dataDir)
                return encoded
            }
            val stored = readKeyFile(file, file.name)
            validateDatabaseKey(stored, file.name)
            FileSecurity.setPrivateFile(file)
            return stored
        }
    }

    private val keyLock = Any()

    private fun newDatabaseKey(): String {
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.getEncoder().encodeToString(secret)
    }

    private fun validateDatabaseKey(value: String, label: String) {
        val decoded =
            try {
                Base64.getDecoder().decode(value)
            } catch (_: IllegalArgumentException) {
                throw IllegalStateException("$label must be a base64-encoded 32-byte key")
            }
        if (decoded.size != 32) {
            throw IllegalStateException("$label must be a base64-encoded 32-byte key")
        }
    }

    private fun resolveStreamToken(): String {
        val provided =
            System.getProperty("mlib.stream.token")
                ?: System.getenv("MLIB_STREAM_TOKEN")?.takeIf { it.isNotBlank() }
        if (provided != null) {
            require(provided.isNotBlank()) { "MLIB_STREAM_TOKEN must not be blank" }
            return provided
        }
        val file = File(dataDir, "stream-token")
        if (file.isFile) {
            val token = readTokenFile(file, "stream-token")
            FileSecurity.setPrivateFile(file)
            return token
        }
        val token = newStreamToken()
        if (FileSecurity.createExclusive(file, token.toByteArray(Charsets.UTF_8))) {
            FileSecurity.syncDirectory(dataDir)
            generatedStreamToken = true
            return token
        }
        val stored = readTokenFile(file, "stream-token")
        FileSecurity.setPrivateFile(file)
        return stored
    }

    private fun resolveAdminBootstrapToken(): String {
        val provided =
            System.getProperty("mlib.admin.bootstrap.token")
                ?: System.getenv("MLIB_ADMIN_BOOTSTRAP_TOKEN")?.takeIf { it.isNotBlank() }
        if (provided != null) {
            require(provided.isNotBlank()) { "MLIB_ADMIN_BOOTSTRAP_TOKEN must not be blank" }
            return provided
        }
        val file = File(dataDir, "admin-bootstrap-token")
        if (file.isFile) {
            val token = readTokenFile(file, "admin-bootstrap-token")
            FileSecurity.setPrivateFile(file)
            return token
        }
        val token = newStreamToken()
        if (FileSecurity.createExclusive(file, token.toByteArray(Charsets.UTF_8))) {
            FileSecurity.syncDirectory(dataDir)
            generatedAdminBootstrapToken = true
            return token
        }
        val stored = readTokenFile(file, "admin-bootstrap-token")
        FileSecurity.setPrivateFile(file)
        return stored
    }

    private fun newStreamToken(): String {
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
    }

    /**
     * Another process may have claimed the file but not yet renamed the token
     * into place. Wait briefly, then fail closed instead of minting a new one.
     */
    private fun readTokenFile(file: File, label: String): String {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            if (file.isFile) {
                val text = runCatching { file.readText().trim() }.getOrNull()
                if (!text.isNullOrEmpty()) return text
            }
            if (System.currentTimeMillis() >= deadline) {
                throw IllegalStateException("$label is unusable at ${file.absolutePath}")
            }
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException("Interrupted while reading $label")
            }
        }
    }

    private fun readKeyFile(file: File, label: String): String {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            val text = runCatching { file.readText().trim() }.getOrNull()
            if (!text.isNullOrEmpty()) return text
            if (System.currentTimeMillis() >= deadline) {
                throw IllegalStateException("$label is unusable at ${file.absolutePath}")
            }
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException("Interrupted while reading $label")
            }
        }
    }
}
