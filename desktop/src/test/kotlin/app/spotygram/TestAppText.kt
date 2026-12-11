package app.spotygram

import java.io.File
import java.util.Locale

/** Installs the real desktop resources so pure shared helpers can localize in tests. */
internal object TestAppText {
    fun install() {
        AppText.initialize(TextOnlyPlatform())
    }
}

private class TextOnlyPlatform : Platform {
    private val root = File(System.getProperty("java.io.tmpdir"), "mlib-test-text")
    override val filesDir = root
    override val cacheDir = File(root, "cache").apply { mkdirs() }
    override val fullOptics = false
    override val deviceModel = "test"
    override val systemVersion = "test"
    override val locale = Locale.ENGLISH
    override val releaseAbi = "test"
    override val wifi = false
    override val tdlib = object : TdClient {
        override fun createClientId() = 1
        override fun send(client: Int, request: String) = Unit
        override fun receive(timeout: Double): String? = null
        override fun execute(request: String): String? = null
    }
    private val preferences = LinkedHashMap<String, TestTextPreferences>()
    private val text = DesktopText()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { TestTextPreferences() }

    override fun string(id: Int, vararg arguments: Any?) =
        text.string(id, Locale.ENGLISH, *arguments)

    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) =
        text.plural(id, quantity, Locale.ENGLISH, *arguments)

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase = error("Not used in text tests")

    override fun databaseKey() = "unused"
    override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
    override fun metadata(path: String, name: String) = AudioMetadata(0)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class TestTextPreferences : Preferences {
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
