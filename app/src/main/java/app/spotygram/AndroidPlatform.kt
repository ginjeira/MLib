package app.spotygram

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.JsonClient

class AndroidPlatform(val context: AndroidApplication) : Platform {
    init {
        cleanupExports()
        UpdateInstaller.cleanupStale(context)
    }

    override val filesDir
        get() = context.filesDir

    override val cacheDir
        get() = context.cacheDir

    override val importsDir
        get() = java.io.File(filesDir, "imports")

    override val fullOptics
        get() = Build.VERSION.SDK_INT >= 33

    override val deviceModel
        get() = "${Build.MANUFACTURER} ${Build.MODEL}"

    override val systemVersion
        get() = Build.VERSION.RELEASE

    override val locale
        get() =
            when (preferences("settings").getString("language", "system")) {
                "pt" -> Locale.forLanguageTag("pt-PT")
                "en" -> Locale.ENGLISH
                else -> context.resources.configuration.locales[0]
            }

    override val deviceLocale
        get() =
            runCatching { Resources.getSystem().configuration.locales[0] }
                .getOrElse { Locale.getDefault() }

    @Volatile
    private var translated: Triple<Locale, Configuration, android.content.res.Resources>? = null
    private val textResources
        get(): android.content.res.Resources {
            val resources = context.resources
            val language = locale
            if (language == resources.configuration.locales[0]) return resources
            val cached = translated
            if (
                cached != null &&
                    cached.first == language &&
                    cached.second == resources.configuration
            )
                return cached.third
            val configuration = Configuration(resources.configuration)
            val localized =
                context
                    .createConfigurationContext(
                        Configuration(configuration).apply { setLocale(language) }
                    )
                    .resources
            translated = Triple(language, configuration, localized)
            return localized
        }

    override val releaseAbi
        get() =
            if (
                Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" } ==
                    "arm64-v8a"
            )
                "arm64"
            else "x86_64"

    override val testDc
        get() = BuildConfig.TELEGRAM_TEST_DC

    private val network
        get() = context.getSystemService(ConnectivityManager::class.java)

    override val wifi
        get() =
            network
                .getNetworkCapabilities(network.activeNetwork)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    override val tdlib =
        object : TdClient {
            override fun createClientId() = JsonClient.createClientId()

            override fun send(client: Int, request: String) = JsonClient.send(client, request)

            override fun receive(timeout: Double) = JsonClient.receive(timeout)

            override fun execute(request: String) = JsonClient.execute(request)
        }

    override fun preferences(name: String): Preferences =
        AndroidPreferences(context.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun string(id: Int, vararg arguments: Any?) =
        if (arguments.isEmpty()) textResources.getString(id)
        else textResources.getString(id, *arguments)

    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) =
        if (arguments.isEmpty()) textResources.getQuantityString(id, quantity)
        else textResources.getQuantityString(id, quantity, *arguments)

    /**
     * DB-at-rest policy (AND-10): MLib relies on Android file-based encryption plus the
     * app-private sandbox for the SQLite catalogue, WAL/journal, imported audio and artwork.
     * SQLCipher is intentionally not bundled: it would add a large native dependency and a
     * second key-rotation surface. Android backup is disabled in the manifest so these files
     * are not copied off-device. Keys for other secrets are wrapped by the Android Keystore
     * (see [databaseKey] and [storeSyncEncryptionKey]). A future SQLCipher migration must
     * re-encrypt existing databases before switching this helper.
     */
    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        val helper =
            object : android.database.sqlite.SQLiteOpenHelper(context, name, null, version) {
                override fun onConfigure(db: android.database.sqlite.SQLiteDatabase) {
                    db.setForeignKeyConstraintsEnabled(true)
                }

                override fun onCreate(db: android.database.sqlite.SQLiteDatabase) =
                    create(AndroidDatabase(db))

                override fun onUpgrade(
                    db: android.database.sqlite.SQLiteDatabase,
                    old: Int,
                    new: Int,
                ) = upgrade(AndroidDatabase(db), old, new)

                override fun onOpen(db: android.database.sqlite.SQLiteDatabase) =
                    opened(AndroidDatabase(db))
            }
        return AndroidDatabase(helper.writableDatabase, helper::close)
    }

    override fun observeNetwork(onType: (String) -> Unit): AutoCloseable {
        fun report(capabilities: NetworkCapabilities?) {
            onType(
                when {
                    capabilities == null -> "networkTypeNone"
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                        "networkTypeWiFi"
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                        "networkTypeMobile"
                    else -> "networkTypeOther"
                }
            )
        }
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) = report(capabilities)

                override fun onLost(network: Network) = report(null)
            }
        network.registerDefaultNetworkCallback(callback)
        report(network.getNetworkCapabilities(network.activeNetwork))
        return AutoCloseable { network.unregisterNetworkCallback(callback) }
    }

    override fun metadata(path: String, name: String): AudioMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            AudioMetadata(
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0,
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty(),
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                retriever.embeddedPicture?.takeIf { it.size < 8 * 1024 * 1024 },
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR).orEmpty(),
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty(),
            )
        } finally {
            retriever.release()
        }
    }

    /**
     * Decodes PCM synchronously for BS.1770 analysis. Callers must run this off the
     * main thread; unsupported files/layouts simply return null.
     */
    override fun analyzeLoudness(file: java.io.File): LoudnessAnalysis? =
        AndroidLoudnessAnalyzer.analyze(file)

    /** Structured analysis outcome used by on-demand retry/terminal policy. */
    override fun analyzeLoudnessOutcome(file: java.io.File): LoudnessAnalyzeOutcome =
        AndroidLoudnessAnalyzer.analyzeOutcome(file)

    override val supportsLoudnessAnalysis = true

    override fun analyzeCrossfadeEnvelope(file: java.io.File): TrackEnvelopeSummary? =
        AndroidLoudnessAnalyzer.analyze(file)?.envelope

    override val supportsCrossfadeEnvelopeAnalysis = true

    override fun analyzeMixAnalysis(file: java.io.File): TrackMixAnalysis? =
        AndroidLoudnessAnalyzer.analyze(file, withMix = true)?.mix

    override val supportsMixAnalysis = true

    override fun personalMessageLink(user: Long, message: Long, account: Long): String =
        "tg://openmessage?user_id=$user&message_id=$message" +
            if (account > 0) "&account_user_id=$account" else ""

    override fun shareFile(file: java.io.File, mime: String) {
        cleanupExports(keep = file, olderThanMs = 60 * 60 * 1000L)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(
            Intent.createChooser(send, "MLib").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        scheduleExportCleanup(file)
    }

    private fun exportsDirectory() = java.io.File(context.cacheDir, "exports")

    private fun cleanupExports(keep: java.io.File? = null, olderThanMs: Long = 24 * 60 * 60 * 1000L) {
        val directory = exportsDirectory()
        val cutoff = System.currentTimeMillis() - olderThanMs
        runCatching {
            directory.listFiles()?.forEach { candidate ->
                if (candidate.isFile && candidate != keep && candidate.lastModified() < cutoff) {
                    candidate.delete()
                }
            }
        }
    }

    private fun scheduleExportCleanup(file: java.io.File) {
        val directory = runCatching { exportsDirectory().canonicalFile }.getOrNull() ?: return
        val target = runCatching { file.canonicalFile }.getOrNull() ?: return
        if (!target.toPath().startsWith(directory.toPath())) return
        Handler(Looper.getMainLooper()).postDelayed(
            { runCatching { target.delete() } },
            10 * 60 * 1000L,
        )
    }

    /**
     * App lock is only offered when the device has a real screen lock. If the lock is
     * removed after it was enabled, MainActivity fails closed instead of showing content.
     */
    override val supportsAppLock: Boolean
        get() = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    override fun prepareCoverImage(bytes: ByteArray, maxSize: Int): ByteArray? {
        if (bytes.isEmpty() || bytes.size > 8 * 1024 * 1024) return null
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxSize * 2 || bounds.outHeight / sample > maxSize * 2) {
            sample *= 2
        }
        val decoded =
            android.graphics.BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return null
        val scale = minOf(
            maxSize.toFloat() / decoded.width,
            maxSize.toFloat() / decoded.height,
            1f,
        )
        val scaled =
            if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
        val output = java.io.ByteArrayOutputStream()
        scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, output)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return output.toByteArray()
    }

    override fun openUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https", "tg")) return
        context.startActivity(
            Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    override fun languageSettings(app: SpotygramApp) {
        app.languagePicker.value = true
    }

    override fun startDownloads(app: SpotygramApp) {
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    override fun startAudioTransfer(app: SpotygramApp) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, DownloadService::class.java).setAction("audioTransfer"),
        )
    }

    override fun stopDownloads(app: SpotygramApp) {
        if (app.downloadService != null)
            context.startService(Intent(context, DownloadService::class.java).setAction("cancel"))
        else app.action { app.library.clearDownloads() }
    }

    override fun startMetadataJob(app: SpotygramApp, providers: Set<String>) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, MetadataService::class.java)
                .putExtra(MetadataService.EXTRA_PROVIDERS, providers.toTypedArray()),
        )
    }

    override fun cancelMetadataJob(app: SpotygramApp) {
        context.startService(
            Intent(context, MetadataService::class.java).setAction(MetadataService.ACTION_CANCEL)
        )
    }

    override fun startLoudnessJob(app: SpotygramApp, trackIds: Set<String>?) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, LoudnessService::class.java)
                .setAction(LoudnessService.ACTION_START)
                .putExtra(LoudnessService.EXTRA_TRACK_IDS, trackIds?.toTypedArray()),
        )
    }

    override fun cancelLoudnessJob(app: SpotygramApp) {
        context.startService(
            Intent(context, LoudnessService::class.java).setAction(LoudnessService.ACTION_CANCEL)
        )
    }

    override fun installer(app: SpotygramApp): UpdateInstallation = UpdateInstaller(context)

    override fun assetName(version: String, abi: String) = "mlib-$version-$abi.apk"

    override fun logPlaybackError(code: String) {
        android.util.Log.w("MLibPlayback", "Playback failed: $code")
    }

    override fun logCrossfade(message: String) {
        android.util.Log.d("MLibCrossfade", message)
    }

    /**
     * Keystore rotation/fallback plan (AND-07):
     * - New wrapping keys live under versioned aliases. The sync key is generated with
     *   setUnlockedDeviceRequired where the platform supports it (API 28+), because it
     *   is only used by foreground sync UI.
     * - The database/TDLib key deliberately does NOT require an unlocked device. TDLib
     *   can initialize from the media/Auto service while the device is locked; binding
     *   that key to the unlocked state made Telegram initialization fail on such cold
     *   starts. The v2 alias and legacy migration are unchanged, and the key material
     *   still lives in the app sandbox behind file-based encryption (see openDatabase).
     * - Reads first try the current alias, then the legacy alias. A successful legacy
     *   read is immediately re-wrapped under the current alias and the legacy entry is
     *   removed, so rotation happens without changing the exported recovery code.
     * - If the wrapping key is lost or permanently invalidated, MLib fails closed:
     *   the stored ciphertext cannot be decrypted and the user must re-import the
     *   recovery code on this device. Database-key loss is reported, never guessed.
     */
    @android.annotation.SuppressLint("ApplySharedPref")
    override fun syncEncryptionKey(): ByteArray? {
        val prefs = preferences("settings")
        val encoded = prefs.getString("sync_encryption_key", null) ?: return null
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        require(data.size > 12)
        val store = keyStore()
        val current = store.getKey(SYNC_KEY_ALIAS, null) as? SecretKey
        val legacy = store.getKey(SYNC_KEY_ALIAS_LEGACY, null) as? SecretKey
        val currentPlain = tryDecrypt(current, data)
        val plain =
            currentPlain ?: tryDecrypt(legacy, data)
                ?: error(tr(R.string.sync_key_unavailable))
        require(plain.size == 32) { "Invalid MLib sync encryption key" }
        if (currentPlain == null) {
            val rotated = current ?: generateKey(SYNC_KEY_ALIAS, requireUnlockedDevice = true)
            check(
                prefs
                    .edit()
                    .putString("sync_encryption_key", encrypt(rotated, plain))
                    .commit()
            ) {
                "MLib sync encryption key could not be rotated"
            }
            runCatching { store.deleteEntry(SYNC_KEY_ALIAS_LEGACY) }
        }
        return plain
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    override fun storeSyncEncryptionKey(key: ByteArray) {
        require(key.size == 32) { "Invalid MLib sync encryption key" }
        val store = keyStore()
        val wrapping =
            (store.getKey(SYNC_KEY_ALIAS, null) as? SecretKey)
                ?: generateKey(SYNC_KEY_ALIAS, requireUnlockedDevice = true)
        val saved = encrypt(wrapping, key)
        check(preferences("settings").edit().putString("sync_encryption_key", saved).commit()) {
            "MLib sync encryption key could not be stored"
        }
        runCatching { store.deleteEntry(SYNC_KEY_ALIAS_LEGACY) }
    }

    override fun clearSyncEncryptionKey() {
        preferences("settings").edit().remove("sync_encryption_key").apply()
        runCatching {
            keyStore().apply {
                deleteEntry(SYNC_KEY_ALIAS)
                deleteEntry(SYNC_KEY_ALIAS_LEGACY)
            }
        }
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    override fun databaseKey(): String {
        val prefs = preferences("settings")
        val store = keyStore()
        val saved = prefs.getString("database_key", null)
        val current = store.getKey(DB_KEY_ALIAS, null) as? SecretKey
        val legacy = store.getKey(DB_KEY_ALIAS_LEGACY, null) as? SecretKey
        check(
            (saved == null || current != null || legacy != null) &&
                (saved != null || !java.io.File(filesDir, "telegram/db").isDirectory)
        ) {
            tr(R.string.database_key_error)
        }
        if (saved != null) {
            val data = Base64.decode(saved, Base64.NO_WRAP)
            require(data.size > 12)
            val currentPlain = tryDecrypt(current, data)
            val plain =
                currentPlain ?: tryDecrypt(legacy, data)
                    ?: error(tr(R.string.database_key_error))
            if (currentPlain == null) {
                val rotated = current ?: generateKey(DB_KEY_ALIAS, requireUnlockedDevice = false)
                check(
                    prefs
                        .edit()
                        .putString("database_key", encrypt(rotated, plain))
                        .commit()
                ) {
                    tr(R.string.database_key_error)
                }
                runCatching { store.deleteEntry(DB_KEY_ALIAS_LEGACY) }
            }
            return Base64.encodeToString(plain, Base64.NO_WRAP)
        }
        val key = current ?: generateKey(DB_KEY_ALIAS, requireUnlockedDevice = false)
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        check(prefs.edit().putString("database_key", encrypt(key, secret)).commit()) {
            tr(R.string.database_key_error)
        }
        if (current == null) runCatching { store.deleteEntry(DB_KEY_ALIAS_LEGACY) }
        return Base64.encodeToString(secret, Base64.NO_WRAP)
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun generateKey(alias: String, requireUnlockedDevice: Boolean): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .apply {
                            if (Build.VERSION.SDK_INT >= 28)
                                setUnlockedDeviceRequired(requireUnlockedDevice)
                        }
                        .build()
                )
            }
            .generateKey()

    private fun encrypt(key: SecretKey, plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
    }

    private fun decrypt(key: SecretKey, data: ByteArray): ByteArray {
        require(data.size > 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, 12)))
        return cipher.doFinal(data.copyOfRange(12, data.size))
    }

    private fun tryDecrypt(key: SecretKey?, data: ByteArray): ByteArray? {
        if (key == null) return null
        return try {
            decrypt(key, data)
        } catch (e: android.security.keystore.UserNotAuthenticatedException) {
            // The device is locked. Never treat this as corruption or rotate the key.
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val SYNC_KEY_ALIAS = "mlib.sync.encryption.v2"
        const val SYNC_KEY_ALIAS_LEGACY = "mlib.sync.encryption"
        const val DB_KEY_ALIAS = "mlib.database.v2"
        const val DB_KEY_ALIAS_LEGACY = "mlib.database"
    }

}

private class AndroidPreferences(private val preferences: SharedPreferences) : Preferences {
    override fun contains(key: String) = preferences.contains(key)

    override fun getString(key: String, default: String?) = preferences.getString(key, default)

    override fun getBoolean(key: String, default: Boolean) = preferences.getBoolean(key, default)

    override fun getInt(key: String, default: Int) = preferences.getInt(key, default)

    override fun getLong(key: String, default: Long) = preferences.getLong(key, default)

    override fun getFloat(key: String, default: Float) = preferences.getFloat(key, default)

    override fun edit(): Preferences.Editor = Editor(preferences.edit())

    private class Editor(private val editor: SharedPreferences.Editor) : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }

        override fun putBoolean(key: String, value: Boolean) = apply {
            editor.putBoolean(key, value)
        }

        override fun putInt(key: String, value: Int) = apply { editor.putInt(key, value) }

        override fun putLong(key: String, value: Long) = apply { editor.putLong(key, value) }

        override fun putFloat(key: String, value: Float) = apply { editor.putFloat(key, value) }

        override fun remove(key: String) = apply { editor.remove(key) }

        override fun clear() = apply { editor.clear() }

        override fun commit() = editor.commit()

        override fun apply() = editor.apply()
    }
}

private const val MAX_TOTAL_IMPORT_BYTES = 8L * 1024 * 1024 * 1024
private const val MAX_IMPORT_FILES = 5_000
private const val MIN_FREE_IMPORT_BYTES = 256L * 1024 * 1024

/**
 * The shared importer writes embedded artwork next to the audio as `<id>.jpg` and rejects
 * artwork of 8 MiB or more. Reserving that much up front keeps the aggregate budget valid
 * even though the cover size is only known after the audio stream has been copied.
 */
private const val MAX_EMBEDDED_ARTWORK_BYTES = 8L * 1024 * 1024
private val importQuotaLock = kotlinx.coroutines.sync.Mutex()

/**
 * Aggregate import budget (AND-03). The per-file ceiling lives in SpotygramApp; this
 * wrapper adds a device-wide cap and a free-space reserve before opening the content
 * URI. Files are pruned against the catalogue first, and embedded artwork is included
 * in the budget by reserving its maximum size while the audio is copied. The returned
 * stream counts bytes as they are copied, so providers that do not disclose a size
 * cannot bypass the quota. SpotygramApp deletes the partial file when the stream is
 * rejected or the import otherwise fails.
 */
suspend fun SpotygramApp.importAudio(uri: Uri) =
    importQuotaLock.withLock {
        withContext(Dispatchers.IO) {
            val context = (platform as AndroidPlatform).context
            awaitLibrary()
            // Refresh the catalogue so pruning never deletes a file whose row was
            // committed by an import whose state publication failed.
            library.reload()
            val directory = (platform as AndroidPlatform).importsDir.apply { mkdirs() }
            pruneOrphanedImports(directory)
            val existing = directory.listFiles()?.filter { it.isFile }.orEmpty()
            val total = existing.sumOf { it.length() }
            val artworkReserve = minOf(MAX_EMBEDDED_ARTWORK_BYTES, MAX_TOTAL_IMPORT_BYTES)
            val remaining = (MAX_TOTAL_IMPORT_BYTES - total - artworkReserve).coerceAtLeast(0)
            if (
                existing.size >= MAX_IMPORT_FILES - 1 ||
                    total >= MAX_TOTAL_IMPORT_BYTES - artworkReserve ||
                    directory.usableSpace < MIN_FREE_IMPORT_BYTES + artworkReserve
            ) {
                notices.emit(tr(R.string.import_quota_exceeded))
                return@withContext
            }
            val declared =
                runCatching {
                        context.contentResolver
                            .query(
                                uri,
                                arrayOf(android.provider.OpenableColumns.SIZE),
                                null,
                                null,
                                null,
                            )
                            ?.use { cursor ->
                                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                                    cursor.getLong(0)
                                } else {
                                    null
                                }
                            }
                    }
                    .getOrNull()
            if (declared != null && declared > 0 && declared > remaining) {
                notices.emit(tr(R.string.import_quota_exceeded))
                return@withContext
            }
            val name =
                context.contentResolver
                    .query(
                        uri,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    .orEmpty()
            importAudio(name) {
                val stream =
                    context.contentResolver.openInputStream(uri)
                        ?: error(tr(R.string.file_unavailable))
                object : java.io.FilterInputStream(stream) {
                    private var copied = 0L

                    private fun account(count: Int) {
                        if (count <= 0) return
                        copied += count
                        if (copied > remaining) {
                            throw IllegalArgumentException(tr(R.string.import_quota_exceeded))
                        }
                    }

                    override fun read(): Int {
                        val value = super.read()
                        if (value >= 0) account(1)
                        return value
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        val count = super.read(buffer, offset, length)
                        account(count)
                        return count
                    }
                }
            }
        }
    }

/**
 * Removes files left in `imports/` that no catalogue row references, for example after a
 * crash between writing the audio/cover and committing the SQLite row. Only canonical
 * paths of imported audio and its artwork are retained.
 */
private fun SpotygramApp.pruneOrphanedImports(directory: java.io.File) {
    val referenced =
        library.state.value.tracks
            .flatMap { track -> listOf(track.path, track.art) }
            .asSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { path -> runCatching { java.io.File(path).canonicalPath }.getOrNull() }
            .toSet()
    directory.listFiles()?.forEach { candidate ->
        if (!candidate.isFile) return@forEach
        val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return@forEach
        if (canonical.path !in referenced) candidate.delete()
    }
}
