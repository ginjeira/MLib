package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import javax.swing.SwingUtilities
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for v0.1.67: `RadioRepository.playAndRecordResult` runs on IO, so the callback
 * must marshal `SpotygramApp.playExternal` onto the player's main/application thread or
 * Media3 throws "Player is accessed on the wrong thread" and radio start fails.
 */
class RadioPlayThreadTest {
    @Test
    fun playRadioMarshalsToMainThreadAndReportsFailure() = runBlocking {
        val root = Files.createTempDirectory("mlib-radio-thread").toFile()
        val platform = RadioThreadTestPlatform(root)
        try {
            AppText.initialize(platform)
            val app = SpotygramApp(platform)
            val player = RecordingPlayer()
            app.player = player
            app.playback = null
            val station =
                RadioStation(
                    uuid = "u1",
                    name = "Station",
                    urlResolved = "https://stream.example/live",
                    homepage = "",
                    favicon = "",
                    tags = "",
                    countryCode = "",
                    language = "",
                    codec = "MP3",
                    bitrate = 128,
                    hls = false,
                    lastCheckOk = true,
                    sslError = false,
                    clickCount = 0,
                    votes = 0,
                )
            try {
                val started = app.playRadio(station)
                assertFalse(started)
                assertTrue("playExternal must run on the EDT", player.onMain)
                assertTrue(
                    "radio-start failure must be reported",
                    "radio-start:${station.uuid}" in platform.loggedErrors,
                )
            } finally {
                app.scope.cancel()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}

/** Records the thread [playExternal] was called on; returns false to exercise failure logging. */
private class RecordingPlayer : Player {
    var onMain = false

    override fun playExternal(
        uri: String,
        title: String,
        artist: String?,
        artworkUri: String?,
        mimeType: String?,
        isLive: Boolean,
        mediaId: String?,
    ): Boolean {
        onMain = SwingUtilities.isEventDispatchThread()
        return false
    }

    override val currentMediaItem: MediaItem? = null
    override val currentMediaItemIndex = 0
    override val mediaItemCount = 0
    override val currentPosition = 0L
    override val duration = 0L
    override val isPlaying = false
    override val playbackState = Player.STATE_IDLE
    override val playWhenReady = false
    override val playbackParameters = PlaybackParameters()
    override var repeatMode = Player.REPEAT_MODE_OFF
    override var volume = 1f

    override fun prepare() = Unit
    override fun play() = Unit
    override fun pause() = Unit
    override fun stop() = Unit
    override fun seekTo(position: Long) = Unit
    override fun seekToDefaultPosition() = Unit
    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun isCommandAvailable(command: Int) = false
    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) = Unit
    override fun clearMediaItems() = Unit
    override fun removeMediaItems(from: Int, to: Int) = Unit
    override fun addMediaItem(index: Int, item: MediaItem) = Unit
    override fun addListener(listener: Player.Listener) = Unit
    override fun removeListener(listener: Player.Listener) = Unit
    override fun release() = Unit
}

private class RadioThreadTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = false
    override val deviceModel = "radio-thread-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = object : TdClient {
        override fun createClientId() = 1
        override fun send(client: Int, request: String) = Unit
        override fun receive(timeout: Double): String? = null
        override fun execute(request: String): String? = null
    }
    private val preferences = mutableMapOf<String, RadioThreadTestPreferences>()
    val loggedErrors = mutableListOf<String>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { RadioThreadTestPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase = NoopDatabase()

    override fun databaseKey() = "unused"
    override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
    override fun metadata(path: String, name: String) = AudioMetadata(0)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation =
        object : UpdateInstallation {
            override val state = MutableStateFlow(InstallState())
            override fun start(asset: UpdateAsset?) = Unit
            override fun cancel() = Unit
        }
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) {
        loggedErrors += code
    }
}

private class RadioThreadTestPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}

private class NoopDatabase : SqlDatabase {
    override fun execSQL(sql: String, arguments: Array<out Any?>) = Unit
    override fun rawQuery(sql: String, arguments: Array<out String>?): SqlCursor =
        object : SqlCursor {
            override fun moveToFirst() = false
            override fun moveToNext() = false
            override fun getString(index: Int) = ""
            override fun getInt(index: Int) = 0
            override fun getLong(index: Int) = 0L
            override fun close() = Unit
        }
    override fun update(table: String, values: Values, where: String, arguments: Array<out String>) = 0
    override fun delete(table: String, where: String?, arguments: Array<out String>?) = 0
    override fun insertOrThrow(table: String, nullColumnHack: String?, values: Values) = 0L
    override fun insertWithOnConflict(
        table: String,
        nullColumnHack: String?,
        values: Values,
        conflict: Int,
    ) = 0L
    override fun compileStatement(sql: String): SqlStatement =
        object : SqlStatement {
            override fun bindString(index: Int, value: String) = Unit
            override fun bindLong(index: Int, value: Long) = Unit
            override fun executeUpdateDelete() = 0
            override fun executeInsert() = 0L
            override fun close() = Unit
        }
    override fun beginTransaction() = Unit
    override fun setTransactionSuccessful() = Unit
    override fun endTransaction() = Unit
    override fun close() = Unit
}
