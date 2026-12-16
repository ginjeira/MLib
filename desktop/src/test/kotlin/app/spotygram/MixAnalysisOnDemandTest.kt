package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixAnalysisOnDemandTest {
    @Test
    fun requestRunsRegardlessOfGlobalToggleAndIsNoOpWhenUnsupported() {
        val calls = AtomicInteger()
        val expected = analysis(128.0)
        withApp(
            supported = true,
            mixAnalyzer = {
                calls.incrementAndGet()
                expected
            },
        ) { app, root, _ ->
            val cached = File(root, "enabled.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(7, "enabled-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))

            // The global compatibility toggle no longer gates direct requests; callers do.
            app.requestMixAnalysis(track.id)
            assertEquals(expected, awaitMix(app, track.id))
            assertEquals(1, calls.get())
        }

        val unsupportedCalls = AtomicInteger()
        withApp(
            supported = false,
            mixAnalyzer = {
                unsupportedCalls.incrementAndGet()
                analysis(128.0)
            },
        ) { app, root, _ ->
            val cached = File(root, "unsupported.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track =
                track(7, "unsupported-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))

            app.requestMixAnalysis(track.id)
            delay(100)
            assertEquals(0, unsupportedCalls.get())
            assertNull(app.cachedMixAnalysis(track.id))
        }
    }

    @Test
    fun requestAnalyzesOnceDedupesInFlightAndServesCache() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val expected = analysis(128.0)
        withApp(
            mixAnalyzer = {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                calls.incrementAndGet()
                expected
            },
        ) { app, root, _ ->
            val cached = File(root, "once.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val track = track(7, "once-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))

            app.requestMixAnalysis(track.id)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            app.requestMixAnalysis(track.id)
            release.countDown()

            assertEquals(expected, awaitMix(app, track.id))
            delay(50)
            assertEquals(1, calls.get())

            val stored = app.library.mixAnalysisStore.get(track.id)
            assertNotNull(stored)
            assertEquals("once-key", stored!!.fileKey)
            assertEquals(cached.length(), stored.sourceSize)
            assertEquals(cached.lastModified(), stored.sourceMtime)
            assertEquals(MIX_ANALYSIS_VERSION, stored.analysisVersion)
            assertEquals(expected, stored.analysis)

            app.requestMixAnalysis(track.id)
            assertEquals(1, calls.get())
            assertEquals(expected, app.cachedMixAnalysis(track.id))
        }
    }

    @Test
    fun staleFileKeyAndSizeInvalidateCacheAndRefetch() {
        val calls = AtomicInteger()
        val analyses =
            listOf(
                analysis(120.0),
                analysis(128.0),
                analysis(140.0),
            )
        withApp(
            mixAnalyzer = {
                analyses[calls.getAndIncrement().coerceAtMost(analyses.lastIndex)]
            },
        ) { app, root, _ ->
            val cached = File(root, "freshness.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val original =
                track(7, "fresh-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(original))

            app.requestMixAnalysis(original.id)
            assertEquals(analyses[0], awaitMix(app, original.id))
            assertEquals(1, calls.get())

            val renamed = original.copy(fileKey = "renamed-key")
            app.library.state.value = LibraryState(tracks = listOf(renamed))
            assertNull(app.cachedMixAnalysis(renamed.id))
            app.requestMixAnalysis(renamed.id)
            assertEquals(analyses[1], awaitMix(app, renamed.id))
            assertEquals(2, calls.get())
            val replaced = app.library.mixAnalysisStore.get(renamed.id)
            assertEquals("renamed-key", replaced?.fileKey)
            assertEquals(cached.length(), replaced?.sourceSize)

            cached.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
            val resized = renamed.copy(size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(resized))
            assertNull(app.cachedMixAnalysis(resized.id))
            app.requestMixAnalysis(resized.id)
            assertEquals(analyses[2], awaitMix(app, resized.id))
            assertEquals(3, calls.get())
            assertEquals(
                cached.length(),
                app.library.mixAnalysisStore.get(resized.id)?.sourceSize,
            )
        }
    }

    @Test
    fun persistedFreshnessChecksMtimeAndInvalidVersionIsReplaced() {
        val calls = AtomicInteger()
        val fresh = analysis(132.0)
        withApp(
            mixAnalyzer = {
                calls.incrementAndGet()
                fresh
            },
        ) { app, root, _ ->
            val cached = File(root, "mtime.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(7, "mtime-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))
            val store = app.library.mixAnalysisStore
            store.put(
                MixAnalysisRecord(
                    trackId = track.id,
                    fileKey = track.fileKey,
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified() - 10_000L,
                    analysisVersion = MIX_ANALYSIS_VERSION,
                    analyzedAt = 1L,
                    analysis = analysis(90.0),
                ),
            )
            assertNull(app.cachedMixAnalysis(track.id))

            app.requestMixAnalysis(track.id)
            assertEquals(fresh, awaitMix(app, track.id))
            assertEquals(1, calls.get())
            val replaced = store.get(track.id)
            assertEquals(cached.lastModified(), replaced?.sourceMtime)
            assertMixEquals(fresh, replaced?.analysis)

            app.invalidateMixAnalysis(track.id)
            store.put(
                MixAnalysisRecord(
                    trackId = track.id,
                    fileKey = track.fileKey,
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    analysisVersion = MIX_ANALYSIS_VERSION + 1,
                    analyzedAt = 2L,
                    analysis = analysis(99.0),
                ),
            )
            assertNull(app.cachedMixAnalysis(track.id))
            app.requestMixAnalysis(track.id)
            assertEquals(fresh, awaitMix(app, track.id))
            assertEquals(2, calls.get())
            assertEquals(MIX_ANALYSIS_VERSION, store.get(track.id)?.analysisVersion)
            assertMixEquals(fresh, store.get(track.id)?.analysis)

            app.invalidateMixAnalysis(track.id)
            store.put(
                MixAnalysisRecord(
                    trackId = track.id,
                    fileKey = track.fileKey,
                    sourceSize = cached.length(),
                    sourceMtime = cached.lastModified(),
                    analysisVersion = MIX_ANALYSIS_VERSION - 1,
                    analyzedAt = 3L,
                    analysis = analysis(98.0),
                ),
            )
            assertNull(app.cachedMixAnalysis(track.id))
            app.requestMixAnalysis(track.id)
            assertEquals(fresh, awaitMix(app, track.id))
            assertEquals(3, calls.get())
            assertEquals(MIX_ANALYSIS_VERSION, store.get(track.id)?.analysisVersion)
            assertMixEquals(fresh, store.get(track.id)?.analysis)
            assertNull(app.cachedMixAnalysis("missing"))
            assertNull(app.cachedMixAnalysis("  "))
        }
    }

    @Test
    fun nullMixAnalysisIsTerminalAndResetsOnInvalidation() {
        val calls = AtomicInteger()
        val nextAnalysis = AtomicReference<TrackMixAnalysis?>(null)
        withApp(
            mixAnalyzer = {
                calls.incrementAndGet()
                nextAnalysis.get()
            },
        ) { app, root, _ ->
            val cached = File(root, "terminal.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val track = track(7, "terminal-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))

            app.requestMixAnalysis(track.id)
            awaitSettled(app, track.id)
            assertTrue(app.mixAnalysisUnavailable(track.id))
            assertTrue(app.mixAnalysisSettled(track.id))
            assertNull(app.cachedMixAnalysis(track.id))
            assertEquals(1, calls.get())

            app.requestMixAnalysis(track.id)
            delay(100)
            assertEquals(1, calls.get())

            app.invalidateMixAnalysis(track.id)
            assertFalse(app.mixAnalysisUnavailable(track.id))
            assertFalse(app.mixAnalysisSettled(track.id))
            val expected = analysis(128.0)
            nextAnalysis.set(expected)
            app.requestMixAnalysis(track.id)
            assertEquals(expected, awaitMix(app, track.id))
            assertEquals(2, calls.get())
            assertFalse(app.mixAnalysisUnavailable(track.id))
            assertTrue(app.mixAnalysisSettled(track.id))
        }
    }

    @Test
    fun terminalMixAnalysisMarkerResetsWhenFileMetadataChanges() {
        val calls = AtomicInteger()
        withApp(
            mixAnalyzer = {
                calls.incrementAndGet()
                null
            },
        ) { app, root, _ ->
            val cached = File(root, "terminal-change.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            val original =
                track(7, "terminal-change-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(original))

            app.requestMixAnalysis(original.id)
            awaitSettled(app, original.id)
            assertEquals(1, calls.get())
            assertTrue(app.mixAnalysisUnavailable(original.id))

            val renamed = original.copy(fileKey = "terminal-change-key-2")
            app.library.state.value = LibraryState(tracks = listOf(renamed))
            assertFalse(app.mixAnalysisUnavailable(renamed.id))
            assertFalse(app.mixAnalysisSettled(renamed.id))
            app.requestMixAnalysis(renamed.id)
            awaitSettled(app, renamed.id)
            assertEquals(2, calls.get())

            val resized = renamed.copy(size = cached.length() + 10)
            app.library.state.value = LibraryState(tracks = listOf(resized))
            assertFalse(app.mixAnalysisUnavailable(resized.id))
            assertFalse(app.mixAnalysisSettled(resized.id))
            app.requestMixAnalysis(resized.id)
            awaitSettled(app, resized.id)
            assertEquals(3, calls.get())
        }
    }

    @Test
    fun storeReadNormalizesMismatchedAnalysisVersionToRecordVersion() {
        withApp(mixAnalyzer = { analysis(120.0) }) { app, _, _ ->
            val store = app.library.mixAnalysisStore
            val recordVersion = MIX_ANALYSIS_VERSION + 1
            val record =
                MixAnalysisRecord(
                    trackId = "version-mismatch",
                    fileKey = "fk",
                    sourceSize = 1L,
                    sourceMtime = 2L,
                    analysisVersion = recordVersion,
                    analyzedAt = 3L,
                    analysis = analysis(120.0),
                )
            assertTrue(store.put(record))
            val loaded = store.get("version-mismatch")
            assertNotNull(loaded)
            assertEquals(recordVersion, loaded!!.analysisVersion)
            assertEquals(loaded.analysisVersion, loaded.analysis.analysisVersion)
            assertNull(store.getFresh("version-mismatch"))
        }
    }

    @Test
    fun globalAutomixToggleDoesNotGateOnDemandRequests() {
        val calls = AtomicInteger()
        val expected = analysis(124.0)
        withApp(
            mixAnalyzer = {
                calls.incrementAndGet()
                expected
            },
        ) { app, root, _ ->
            val first = File(root, "first.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            val firstTrack = track(7, "first-key").copy(path = first.path, size = first.length())
            val second = File(root, "second.mp3").apply { writeBytes(byteArrayOf(3, 4)) }
            val secondTrack =
                track(8, "second-key").copy(path = second.path, size = second.length())
            app.library.state.value = LibraryState(tracks = listOf(firstTrack, secondTrack))

            app.changeAutomixEnabled(false)
            app.requestMixAnalysis(firstTrack.id)
            assertEquals(expected, awaitMix(app, firstTrack.id))
            assertEquals(1, calls.get())

            app.changeAutomixEnabled(true)
            app.requestMixAnalysis(secondTrack.id)
            assertEquals(expected, awaitMix(app, secondTrack.id))
            assertEquals(2, calls.get())
        }
    }

    @Test
    fun unavailableStoreIsHandledSafely() {
        val calls = AtomicInteger()
        val databaseOpened = CountDownLatch(1)
        withApp(
            failDatabase = true,
            databaseOpened = databaseOpened,
            mixAnalyzer = {
                calls.incrementAndGet()
                analysis(128.0)
            },
        ) { app, root, _ ->
            val cached = File(root, "no-store.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            val track = track(7, "no-store-key").copy(path = cached.path, size = cached.length())
            app.library.state.value = LibraryState(tracks = listOf(track))

            app.requestMixAnalysis(track.id)
            assertTrue(databaseOpened.await(5, TimeUnit.SECONDS))
            delay(100)
            assertEquals(0, calls.get())
            assertNull(app.cachedMixAnalysis(track.id))
        }
    }

    private suspend fun awaitMix(
        app: SpotygramApp,
        trackId: String,
    ): TrackMixAnalysis =
        withTimeout(5_000) {
            var analysis = app.cachedMixAnalysis(trackId)
            while (analysis == null) {
                delay(10)
                analysis = app.cachedMixAnalysis(trackId)
            }
            analysis
        }

    private suspend fun awaitSettled(app: SpotygramApp, trackId: String) {
        withTimeout(5_000) {
            while (!app.mixAnalysisSettled(trackId)) delay(10)
        }
    }

    private fun assertMixEquals(expected: TrackMixAnalysis, actual: TrackMixAnalysis?) {
        assertNotNull(actual)
        val found = actual!!
        assertEquals(expected.bpm, found.bpm, 1e-9)
        assertEquals(expected.beatPeriodMs, found.beatPeriodMs, 1e-6)
        assertEquals(expected.firstBeatMs, found.firstBeatMs)
        assertEquals(expected.firstDownbeatMs, found.firstDownbeatMs)
        assertEquals(expected.firstAudibleMs, found.firstAudibleMs)
        assertEquals(expected.phraseBeats, found.phraseBeats)
        assertEquals(expected.confidence, found.confidence, 0f)
        assertEquals(expected.energy, found.energy, 0f)
        assertEquals(expected.durationMs, found.durationMs)
        assertEquals(expected.analysisVersion, found.analysisVersion)
    }

    private fun analysis(bpm: Double) =
        TrackMixAnalysis(
            bpm = bpm,
            beatPeriodMs = 60_000.0 / bpm,
            firstBeatMs = 120L,
            firstDownbeatMs = 589L,
            firstAudibleMs = 80L,
            phraseBeats = 16,
            confidence = 0.82f,
            energy = 0.71f,
            durationMs = 180_000L,
            analysisVersion = MIX_ANALYSIS_VERSION,
        )

    private fun track(fileId: Int, fileKey: String) =
        Track(
            id = "track-$fileKey",
            chatId = 0,
            messageId = 0,
            fileId = fileId,
            title = "Track $fileKey",
            artist = "Artist",
            duration = 180,
            size = 1,
            source = "Local",
            date = 0,
            path = "",
            fileKey = fileKey,
        )

    private fun withApp(
        supported: Boolean = true,
        failDatabase: Boolean = false,
        databaseOpened: CountDownLatch? = null,
        mixAnalyzer: (File) -> TrackMixAnalysis?,
        block: suspend (SpotygramApp, File, OnDemandMixPlatform) -> Unit,
    ) = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-ondemand").toFile()
        val platform =
            OnDemandMixPlatform(
                root,
                mixAnalyzer = if (supported) mixAnalyzer else null,
                failDatabase = failDatabase,
                databaseOpened = databaseOpened,
            )
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        app.telegram = Telegram(platform, app.scope) {}
        try {
            block(app, root, platform)
        } finally {
            app.library.close()
            app.scope.cancel()
            root.deleteRecursively()
        }
    }
}

private class OnDemandMixPlatform(
    override val filesDir: File,
    private val mixAnalyzer: ((File) -> TrackMixAnalysis?)? = null,
    private val failDatabase: Boolean = false,
    private val databaseOpened: CountDownLatch? = null,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "mix-test"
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
    private val preferences = mutableMapOf<String, OnDemandMixPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { OnDemandMixPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        databaseOpened?.countDown()
        if (failDatabase) error("database unavailable")
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old =
                db.rawQuery("PRAGMA user_version", null).use {
                    it.moveToFirst()
                    it.getInt(0)
                }
            db.transaction {
                if (old == 0) create(this) else if (old < version) upgrade(this, old, version)
                execSQL("PRAGMA user_version=$version")
            }
            opened(db)
            return db
        } catch (error: Throwable) {
            db.close()
            throw error
        }
    }

    override fun databaseKey() = "unused"
    override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
    override fun metadata(path: String, name: String) = AudioMetadata(0)
    override val supportsMixAnalysis: Boolean get() = mixAnalyzer != null
    override fun analyzeMixAnalysis(file: File): TrackMixAnalysis? = mixAnalyzer?.invoke(file)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class OnDemandMixPreferences : Preferences {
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
