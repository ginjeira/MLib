package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRuntimeManagerTest {
    private val property = "mlib.server.data"
    private val previous = System.getProperty(property)

    @After
    fun restore() {
        if (previous == null) System.clearProperty(property)
        else System.setProperty(property, previous)
    }

    private fun config(directory: File): ServerConfig {
        System.setProperty(property, directory.absolutePath)
        return ServerConfig()
    }

    private fun tempDir(): File =
        Files.createTempDirectory("mlib-runtime-manager").toFile().also { it.deleteOnExit() }

    private class FakeRuntime(
        override val profileId: Long,
        val events: MutableList<String>,
    ) : OnboardingRuntime {
        override suspend fun open() {
            events += "open$profileId"
        }

        override suspend fun close() {
            events += "close$profileId"
        }

        override fun telegramAuthState(): AuthState? = null
        override suspend fun startTelegram(): TelegramActionResult = TelegramActionResult()
        override suspend fun ensureTelegramReady(): TelegramActionResult = TelegramActionResult()
        override suspend fun submitTelegram(
            value: String,
            expected: AuthState,
            input: TelegramInput,
        ): TelegramActionResult = TelegramActionResult()
        override suspend fun resendTelegramCode(): TelegramActionResult = TelegramActionResult()
        override suspend fun requestQrTelegram(): TelegramActionResult = TelegramActionResult()
        override suspend fun cancelQrToPhone(): TelegramActionResult = TelegramActionResult()
        override suspend fun logoutTelegram(): TelegramActionResult = TelegramActionResult()
        override suspend fun telegramAccount(): TelegramAccount? = null
        override suspend fun checkBot(username: String): BotCheckResult = BotCheckResult("not_started")
        override suspend fun startBot(username: String): BotStartResult = BotStartResult("start_requested")
        override suspend fun listChats(query: String): List<ChatInfo> = emptyList()
        override suspend fun inspectChat(chatId: Long): ChatInfo? = null
        override suspend fun applySources(selected: List<ChatInfo>, deselected: List<Long>) {}
        override suspend fun indexSources(
            progress: (processed: Int, total: Int, currentTitle: String?) -> Unit,
        ) {}
    }

    @Test
    fun managerIsLazyAndSwitchesByClosingPreviousRuntimeFirst() {
        val directory = tempDir()
        val config = config(directory)
        val events = CopyOnWriteArrayList<String>()
        val runtimes = mutableMapOf<Long, FakeRuntime>()
        val manager =
            ProfileRuntimeManager(
                config,
                runtimeFactory = { profileId, platform ->
                    events += "create$profileId:${platform.filesDir.relativeTo(config.dataDir).path}"
                    FakeRuntime(profileId, events).also { runtimes[profileId] = it }
                },
            )
        val marker = File(config.profileRoot(1), "persisted.flag").apply {
            parentFile.mkdirs()
            writeText("stay")
        }
        try {
            assertNull(manager.peekRuntime(1))
            assertTrue(events.isEmpty())
            assertTrue(manager.cloudSyncRestoreSupported)
            assertEquals(emptySet<Long>(), manager.cachedProfileIds())

            val first = kotlinx.coroutines.runBlocking {
                manager.withRuntime(1) { runtime ->
                    assertSame(runtimes[1], runtime)
                    "used"
                }
            }
            assertEquals("used", first)
            assertSame(runtimes[1], manager.peekRuntime(1))
            assertEquals(
                listOf("create1:profiles/1", "open1"),
                events.toList(),
            )
            assertTrue(File(config.profileRoot(1), "cache").isDirectory)

            kotlinx.coroutines.runBlocking {
                manager.withRuntime(1) { assertSame(runtimes[1], it) }
            }
            assertEquals(listOf("create1:profiles/1", "open1"), events.toList())

            kotlinx.coroutines.runBlocking {
                manager.withRuntime(2) { runtime ->
                    assertSame(runtimes[2], runtime)
                    assertNull(manager.peekRuntime(1))
                    assertSame(runtimes[2], manager.peekRuntime(2))
                }
            }
            assertEquals(
                listOf(
                    "create1:profiles/1",
                    "open1",
                    "close1",
                    "create2:profiles/2",
                    "open2",
                ),
                events.toList(),
            )
            assertTrue(File(config.profileRoot(2), "cache").isDirectory)

            val oldRuntime1 = runtimes[1]!!
            kotlinx.coroutines.runBlocking { manager.withRuntime(1) {} }
            assertEquals(
                listOf(
                    "create1:profiles/1",
                    "open1",
                    "close1",
                    "create2:profiles/2",
                    "open2",
                    "close2",
                    "create1:profiles/1",
                    "open1",
                ),
                events.toList(),
            )
            assertNotSame(oldRuntime1, runtimes[1])
        } finally {
            kotlinx.coroutines.runBlocking { manager.close() }
        }
        assertTrue(marker.isFile)
        assertEquals("stay", marker.readText())
    }

    @Test
    fun concurrentLeasesSameProfileDoNotBlockOnGlobalLock() = runBlocking {
        val directory = tempDir()
        val config = config(directory)
        val events = CopyOnWriteArrayList<String>()
        val manager =
            ProfileRuntimeManager(
                config,
                runtimeFactory = { profileId, _ -> FakeRuntime(profileId, events) },
            )
        try {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val slow = async {
                manager.withRuntimeLease(1) {
                    entered.complete(Unit)
                    release.await()
                    "slow"
                }
            }
            withTimeout(5_000) { entered.await() }
            val fast = withTimeout(2_000) { manager.withRuntimeLease(1) { "fast" } }
            assertEquals("fast", fast)
            assertEquals(1, events.count { it == "open1" })
            release.complete(Unit)
            assertEquals("slow", withTimeout(2_000) { slow.await() })
        } finally {
            manager.close()
        }
    }

    @Test
    fun profileSwitchWaitsForActiveLeaseToDrain() = runBlocking {
        val directory = tempDir()
        val config = config(directory)
        val events = CopyOnWriteArrayList<String>()
        val manager =
            ProfileRuntimeManager(
                config,
                runtimeFactory = { profileId, _ -> FakeRuntime(profileId, events) },
            )
        try {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val lease = async {
                manager.withRuntimeLease(1) {
                    entered.complete(Unit)
                    release.await()
                    "lease"
                }
            }
            withTimeout(5_000) { entered.await() }
            val switchEntered = CompletableDeferred<Unit>()
            val switch =
                async {
                    manager.withRuntime(2) {
                        switchEntered.complete(Unit)
                        "switch"
                    }
                }
            delay(200)
            assertFalse(switchEntered.isCompleted)
            assertEquals(listOf("open1"), events.toList())
            release.complete(Unit)
            assertEquals("lease", withTimeout(2_000) { lease.await() })
            assertEquals("switch", withTimeout(5_000) { switch.await() })
            assertTrue(switchEntered.isCompleted)
            assertEquals(listOf("open1", "close1", "open2"), events.toList())
        } finally {
            manager.close()
        }
    }

    @Test
    fun leaseExceptionReleasesLeaseAndAllowsSwitchAndClose() = runBlocking {
        val directory = tempDir()
        val config = config(directory)
        val events = CopyOnWriteArrayList<String>()
        val manager =
            ProfileRuntimeManager(
                config,
                runtimeFactory = { profileId, _ -> FakeRuntime(profileId, events) },
            )
        try {
            val failure =
                runCatching {
                    manager.withRuntimeLease(1) { throw IllegalStateException("boom") }
                }
            assertTrue(failure.isFailure)
            assertEquals("same", withTimeout(2_000) { manager.withRuntimeLease(1) { "same" } })
            assertEquals(1, events.count { it == "open1" })
            withTimeout(5_000) { manager.withRuntimeLease(2) { } }
            assertEquals(listOf("open1", "close1", "open2"), events.toList())
        } finally {
            manager.close()
        }
    }

    @Test
    fun closeWaitsForActiveLeaseDrain() = runBlocking {
        val directory = tempDir()
        val config = config(directory)
        val events = CopyOnWriteArrayList<String>()
        val manager =
            ProfileRuntimeManager(
                config,
                runtimeFactory = { profileId, _ -> FakeRuntime(profileId, events) },
            )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val lease = async {
            manager.withRuntimeLease(1) {
                entered.complete(Unit)
                release.await()
            }
        }
        withTimeout(5_000) { entered.await() }
        val closing = async { manager.close() }
        delay(200)
        assertFalse(events.contains("close1"))
        release.complete(Unit)
        withTimeout(2_000) { lease.await() }
        withTimeout(5_000) { closing.await() }
        assertEquals(listOf("open1", "close1"), events.toList())
        assertNull(manager.peekRuntime(1))
    }

    @Test
    fun managerCloseReleasesActiveRuntimeAndCaches() {
        val directory = tempDir()
        val config = config(directory)
        val events = CopyOnWriteArrayList<String>()
        val manager =
            ProfileRuntimeManager(
                config,
                runtimeFactory = { profileId, _ -> FakeRuntime(profileId, events) },
            )
        kotlinx.coroutines.runBlocking {
            manager.withRuntime(3) {}
            assertEquals(listOf("open3"), events.toList())
            manager.close()
            assertEquals(listOf("open3", "close3"), events.toList())
            assertNull(manager.peekRuntime(3))
        }
    }

    @Test
    fun profilePlatformDirectoriesKeysAndPreferencesAreIsolated() {
        val directory = tempDir()
        val config = config(directory)
        System.clearProperty("mlib.tdlib.key")
        val first = ServerPlatform.forProfile(config, 1)
        val second = ServerPlatform.forProfile(config, 2)
        try {
            assertEquals(config.profileRoot(1).canonicalFile, first.filesDir.canonicalFile)
            assertEquals(config.profileCacheDir(1).canonicalFile, first.cacheDir.canonicalFile)
            assertEquals(config.profileRoot(2).canonicalFile, second.filesDir.canonicalFile)
            assertTrue(first.cacheDir.isDirectory)

            assertEquals("profiles/1", first.filesDir.relativeTo(config.dataDir).path)
            assertEquals("profiles/2", second.filesDir.relativeTo(config.dataDir).path)
            val key1 = first.databaseKey()
            val key2 = second.databaseKey()
            assertTrue(File(config.profileRoot(1), "tdlib.key").isFile)
            assertTrue(File(config.profileRoot(2), "tdlib.key").isFile)
            assertFalse(File(config.dataDir, "tdlib.key").exists())
            assertTrue(key1 != key2)

            first.preferences("settings").edit().putString("theme", "dark").commit()
            second.preferences("settings").edit().putString("theme", "light").commit()
            assertEquals(
                "dark",
                ServerPreferences(File(config.profileRoot(1), "preferences/settings.json"))
                    .getString("theme", null),
            )
            assertEquals(
                "light",
                ServerPreferences(File(config.profileRoot(2), "preferences/settings.json"))
                    .getString("theme", null),
            )
            assertFalse(File(config.dataDir, "preferences/settings.json").exists())

            val syncKey1 = ByteArray(32) { 1 }
            val syncKey2 = ByteArray(32) { 2 }
            first.storeSyncEncryptionKey(syncKey1)
            second.storeSyncEncryptionKey(syncKey2)
            assertTrue(File(config.profileRoot(1), "sync.key").isFile)
            assertTrue(File(config.profileRoot(2), "sync.key").isFile)
            assertTrue(syncKey1.contentEquals(first.syncEncryptionKey()))
            assertTrue(syncKey2.contentEquals(second.syncEncryptionKey()))
            assertFalse(File(config.dataDir, "sync.key").exists())

            val db =
                first.openDatabase(
                    "library.db",
                    1,
                    create = { db ->
                        db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY)")
                        db.execSQL("CREATE TABLE sources(id INTEGER PRIMARY KEY)")
                        db.execSQL("CREATE TABLE playlists(id INTEGER PRIMARY KEY)")
                        db.execSQL("CREATE TABLE downloads(track TEXT PRIMARY KEY)")
                        db.execSQL("CREATE TABLE albums(id TEXT PRIMARY KEY)")
                        db.execSQL("INSERT INTO tracks(id) VALUES('p1')")
                    },
                    upgrade = { _, _, _ -> },
                    opened = {},
                )
            assertEquals(1, db.rawQuery("SELECT COUNT(*) FROM tracks", null).use { it.moveToFirst(); it.getInt(0) })
            assertTrue(hasColumn(db, "tracks", "profile_id"))
            db.close()
            assertTrue(File(config.profileRoot(1), "library.db").isFile)
            assertFalse(File(config.profileRoot(2), "library.db").exists())
            assertFalse(File(config.dataDir, "library.db").exists())
            // No auth schema in profile DB.
            val check = ServerDatabase(File(config.profileRoot(1), "library.db"))
            try {
                assertFalse(tableExists(check, "server_accounts"))
                assertFalse(tableExists(check, "server_sessions"))
            } finally {
                check.close()
            }
        } finally {
            System.clearProperty("mlib.tdlib.key")
        }
    }

    @Test
    fun clientReleaseHooksAreIdempotentAndReleaseRouterState() {
        val client = ServerTdClient()
        client.close()
        client.close()
        assertFalse(TdRouter.closeClient(424242))
        TdRouter.closeAll()
    }

    @Test
    fun legacyLibraryFallbackMovesIntoProfileOneAndKeepsLegacyCopyStable() {
        val directory = tempDir()
        val config = config(directory)
        val legacy = File(directory, "library.db")
        ServerDatabase(legacy).use { db ->
            db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY)")
            db.execSQL("INSERT INTO tracks(id) VALUES('legacy')")
        }
        ServerDataMigrator.migrate(config)
        val migrated = File(config.profileRoot(1), "library.db")
        assertTrue(migrated.isFile)
        val profileDb = ServerDatabase(migrated)
        try {
            profileDb.rawQuery("SELECT id FROM tracks", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("legacy", it.getString(0))
            }
        } finally {
            profileDb.close()
        }
        // Second run is idempotent and does not overwrite the profile copy.
        ServerDatabase(migrated).use { db -> db.execSQL("INSERT INTO tracks(id) VALUES('new')") }
        ServerDataMigrator.migrate(config)
        ServerDatabase(migrated).use { db ->
            val rows =
                db.rawQuery("SELECT id FROM tracks ORDER BY id", null).use {
                    buildList { while (it.moveToNext()) add(it.getString(0)) }
                }
            assertEquals(listOf("legacy", "new"), rows)
        }
        assertTrue(legacy.isFile)
    }

    private fun hasColumn(db: SqlDatabase, table: String, column: String): Boolean =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            while (cursor.moveToNext()) if (cursor.getString(1) == column) return true
            false
        }

    private fun tableExists(db: SqlDatabase, table: String): Boolean =
        db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
            arrayOf(table),
        ).use { it.moveToFirst() }
}
