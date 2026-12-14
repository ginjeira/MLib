package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixSettingsTest {
    @Test
    fun tempoPercentNormalizationUsesAllowedSet() {
        assertEquals(listOf(4, 6, 8), ALLOWED_AUTOMIX_TEMPO_PERCENTS)
        assertEquals(6, DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT)
        for (value in ALLOWED_AUTOMIX_TEMPO_PERCENTS) {
            assertEquals(value, allowedAutomixMaxTempoPercent(value))
        }
        assertEquals(4, allowedAutomixMaxTempoPercent(0))
        assertEquals(4, allowedAutomixMaxTempoPercent(-5))
        assertEquals(4, allowedAutomixMaxTempoPercent(5))
        assertEquals(6, allowedAutomixMaxTempoPercent(7))
        assertEquals(8, allowedAutomixMaxTempoPercent(9))
        assertEquals(8, allowedAutomixMaxTempoPercent(100))
    }

    @Test
    fun preferencesAreLocalPersistedRestoredAndIgnoredByCloudSync() {
        val root = Files.createTempDirectory("mlib-automix-pref").toFile()
        val platform = AutomixTestPlatform(root)
        val apps = ArrayList<SpotygramApp>()
        try {
            assertFalse(AUTOMIX_ENABLED_PREF_KEY in LibrarySync.settings)
            assertFalse(AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY in LibrarySync.settings)

            val app = SpotygramApp(platform).also { apps += it }
            assertFalse(app.automixEnabled.value)
            assertEquals(DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT, app.automixMaxTempoPercent.value)

            app.changeAutomixEnabled(true)
            assertTrue(app.automixEnabled.value)
            assertTrue(
                platform.preferences("settings").getBoolean(AUTOMIX_ENABLED_PREF_KEY, false)
            )

            app.changeAutomixMaxTempoPercent(8)
            assertEquals(8, app.automixMaxTempoPercent.value)
            assertEquals(
                8,
                platform.preferences("settings").getInt(AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY, 6),
            )

            app.changeAutomixMaxTempoPercent(5)
            assertEquals(4, app.automixMaxTempoPercent.value)
            assertEquals(
                4,
                platform.preferences("settings").getInt(AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY, 6),
            )

            runBlocking {
                app.applyCloudPreferences(
                    mapOf(
                        AUTOMIX_ENABLED_PREF_KEY to false,
                        AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY to 8,
                    )
                )
            }
            assertTrue(app.automixEnabled.value)
            assertEquals(4, app.automixMaxTempoPercent.value)
            assertTrue(
                platform.preferences("settings").getBoolean(AUTOMIX_ENABLED_PREF_KEY, false)
            )
            assertEquals(
                4,
                platform.preferences("settings").getInt(AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY, 6),
            )

            app.changeAutomixMaxTempoPercent(9)
            app.changeAutomixEnabled(false)
            assertFalse(app.automixEnabled.value)
            assertEquals(8, app.automixMaxTempoPercent.value)

            val reloaded = SpotygramApp(platform).also { apps += it }
            assertFalse(reloaded.automixEnabled.value)
            assertEquals(8, reloaded.automixMaxTempoPercent.value)

            platform
                .preferences("settings")
                .edit()
                .putBoolean(AUTOMIX_ENABLED_PREF_KEY, true)
                .putInt(AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY, 7)
                .apply()
            val normalized = SpotygramApp(platform).also { apps += it }
            assertTrue(normalized.automixEnabled.value)
            assertEquals(6, normalized.automixMaxTempoPercent.value)
        } finally {
            apps.forEach { it.scope.cancel() }
            root.deleteRecursively()
        }
    }
}

private class AutomixTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "automix-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib =
        object : TdClient {
            override fun createClientId() = 1
            override fun send(client: Int, request: String) = Unit
            override fun receive(timeout: Double): String? = null
            override fun execute(request: String): String? = null
        }
    private val preferences = mutableMapOf<String, AutomixMemoryPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { AutomixMemoryPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase = error("Not used in automix preference tests")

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

private class AutomixMemoryPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply {
            if (value == null) values.remove(key) else values[key] = value
        }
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
