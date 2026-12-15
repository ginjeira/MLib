package app.spotygram

import com.github.javakeyring.Keyring
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DesktopPlatform : Platform, AutoCloseable {
    override val isDesktop = true
    override val filesDir = System.getProperty("mlib.data.dir")?.let(::File) ?: when (DesktopTarget.os) {
        "windows" -> File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "MLib")
        "macos" -> File(System.getProperty("user.home"), "Library/Application Support/MLib")
        else -> File(System.getenv("XDG_DATA_HOME") ?: "${System.getProperty("user.home")}/.local/share", "mlib")
    }
    override val importsDir: File get() = File(filesDir, "imports")
    override val cacheDir = if (System.getProperty("mlib.data.dir") != null) File(filesDir, "cache")
        else when (DesktopTarget.os) {
            "windows" -> File(filesDir, "cache")
            "macos" -> File(System.getProperty("user.home"), "Library/Caches/MLib")
            else -> File(System.getenv("XDG_CACHE_HOME") ?: "${System.getProperty("user.home")}/.cache", "mlib")
        }
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "MLib settings").apply { isDaemon = true }
    }
    private val preferences = ConcurrentHashMap<String, DesktopPreferences>()
    private val text = DesktopText()
    private val network = DesktopNetwork()
    private val keyring by lazy { Keyring.create(when (DesktopTarget.os) {
        "windows" -> com.github.javakeyring.KeyringStorageType.WINDOWS_CREDENTIAL_STORE
        "macos" -> com.github.javakeyring.KeyringStorageType.OSX_KEYCHAIN
        else -> com.github.javakeyring.KeyringStorageType.GNOME_KEYRING
    }) }
    override val tdlib: TdClient by lazy { DesktopTdClient() }
    override val fullOptics = true
    override val deviceModel get() = "${DesktopTarget.os} ${DesktopTarget.arch}"
    override val systemVersion get() = System.getProperty("os.version")
    override val releaseAbi get() = DesktopTarget.id
    override val testDc get() = BuildConfig.DEBUG && java.lang.Boolean.getBoolean("mlib.telegram.test")
    override val locale get() = when (preferences("settings").getString("language", "system")) {
        "pt" -> Locale.forLanguageTag("pt-PT")
        "en" -> Locale.ENGLISH
        else -> Locale.getDefault()
    }
    override val wifi get() = network.wifi()

    init {
        listOf(filesDir, cacheDir).forEach { directory ->
            check(directory.isDirectory || directory.mkdirs()) { "MLib storage could not be created" }
            if (DesktopTarget.os != "windows") Files.setPosixFilePermissions(directory.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE))
        }
    }
    override fun preferences(name: String): Preferences = preferences.computeIfAbsent(name) {
        DesktopPreferences(File(filesDir, "preferences/$name.json"), writer)
    }
    override fun string(id: Int, vararg arguments: Any?) = text.string(id, locale, *arguments)
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = text.plural(id, quantity, locale, *arguments)
    override fun openDatabase(name: String, version: Int, create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit, opened: (SqlDatabase) -> Unit): SqlDatabase {
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
            check(old <= version) { "This library needs a newer MLib version" }
            if (old < version) db.transaction {
                if (old == 0) create(this) else upgrade(this, old, version)
                execSQL("PRAGMA user_version=$version")
            }
            opened(db)
            return db
        } catch (error: Throwable) { db.close(); throw error }
    }
    override fun databaseKey(): String {
        val account = MessageDigest.getInstance("SHA-256").digest(filesDir.canonicalPath.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val existing = runCatching { keyring.getPassword("pt.ginjeira.mlib", account) }.getOrNull()
        if (!existing.isNullOrBlank()) {
            check(Base64.getDecoder().decode(existing).size == 32) { tr(R.string.database_key_error) }
            return existing
        }
        check(!preferences("settings").getBoolean("database_key_created", false) &&
            !File(filesDir, "telegram/db").isDirectory) { tr(R.string.database_key_error) }
        val secret = Base64.getEncoder().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        keyring.setPassword("pt.ginjeira.mlib", account, secret)
        check(keyring.getPassword("pt.ginjeira.mlib", account) == secret &&
            preferences("settings").edit().putBoolean("database_key_created", true).commit()) {
            tr(R.string.database_key_error)
        }
        return secret
    }
    override fun syncEncryptionKey(): ByteArray? {
        val account = MessageDigest.getInstance("SHA-256").digest(filesDir.canonicalPath.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val encoded = runCatching { keyring.getPassword("pt.ginjeira.mlib.sync", account) }.getOrNull()
        if (encoded.isNullOrBlank()) return null
        return Base64.getDecoder().decode(encoded).also {
            require(it.size == 32) { "Invalid MLib sync encryption key in desktop keyring" }
        }
    }
    override fun storeSyncEncryptionKey(key: ByteArray) {
        require(key.size == 32) { "Invalid MLib sync encryption key" }
        val account = MessageDigest.getInstance("SHA-256").digest(filesDir.canonicalPath.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val encoded = Base64.getEncoder().encodeToString(key)
        keyring.setPassword("pt.ginjeira.mlib.sync", account, encoded)
        check(keyring.getPassword("pt.ginjeira.mlib.sync", account) == encoded) {
            "MLib sync encryption key could not be stored in desktop keyring"
        }
    }
    override fun clearSyncEncryptionKey() {
        val account = MessageDigest.getInstance("SHA-256").digest(filesDir.canonicalPath.toByteArray())
            .joinToString("") { "%02x".format(it) }
        runCatching { keyring.deletePassword("pt.ginjeira.mlib.sync", account) }
    }
    override fun observeNetwork(onType: (String) -> Unit): AutoCloseable {
        // TDLib owns desktop reconnection; never park it in networkTypeNone without an OS observer.
        onType("networkTypeOther")
        return AutoCloseable {}
    }
    override fun metadata(path: String, name: String) = DesktopMetadata.read(path, name)
    override fun personalMessageLink(user: Long, message: Long, account: Long): String =
        // Telegram Desktop has no openmessage handler; Web K accepts server message IDs for users.
        "https://web.telegram.org/k/#$user?message=$message"
    override fun shareFile(file: java.io.File, mime: String) {
        runCatching { java.awt.Desktop.getDesktop().open(file) }
    }

    override fun prepareCoverImage(bytes: ByteArray, maxSize: Int): ByteArray? {
        if (bytes.isEmpty() || bytes.size > 8 * 1024 * 1024) return null
        val source = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(bytes)) ?: return null
        val scale = minOf(
            maxSize.toFloat() / source.width,
            maxSize.toFloat() / source.height,
            1f,
        )
        val width = (source.width * scale).toInt().coerceAtLeast(1)
        val height = (source.height * scale).toInt().coerceAtLeast(1)
        val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.setRenderingHint(
            java.awt.RenderingHints.KEY_INTERPOLATION,
            java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR,
        )
        graphics.drawImage(source, 0, 0, width, height, null)
        graphics.dispose()
        val output = java.io.ByteArrayOutputStream()
        javax.imageio.ImageIO.write(image, "jpg", output)
        return output.toByteArray()
    }

    override fun openUrl(url: String) {
        val uri = URI(url)
        require(uri.scheme in setOf("http", "https", "tg"))
        val desktop = Desktop.getDesktop()
        desktop.browse(uri)
    }
    override fun languageSettings(app: SpotygramApp) { app.languagePicker.value = true }
    override fun startDownloads(app: SpotygramApp) {
        val downloads = app.downloadService ?: Downloads(app)
        downloads.start()
    }
    override fun stopDownloads(app: SpotygramApp) {
        app.downloadService?.cancel() ?: app.action { app.library.clearDownloads() }
    }
    override fun installer(app: SpotygramApp): UpdateInstallation = DesktopUpdateInstaller(app)
    override fun assetName(version: String, abi: String) =
        "spotygram-$version-$abi.${DesktopTarget.installerExtension ?: if (abi.startsWith("linux")) "tar.gz" else "zip"}"
    override fun logPlaybackError(code: String) { System.err.println("MLib playback failed: $code") }
    override fun close() {
        writer.shutdown()
        writer.awaitTermination(5, TimeUnit.SECONDS)
    }
}
