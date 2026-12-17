package app.spotygram

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ServerPlatformTest {
    @Test
    fun profileSchemaIsCreatedOnceAndSurvivesReopen() {
        val directory = File.createTempFile("mlib-server-test", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            System.setProperty("mlib.server.data", directory.absolutePath)
            val config = ServerConfig()
            val platform = ServerPlatform.forProfile(config, 1)
            val name = "test.db"
            val first =
                platform.openDatabase(
                    name,
                    1,
                    create = { db ->
                        db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY)")
                        db.execSQL("CREATE TABLE sources(id INTEGER PRIMARY KEY)")
                        db.execSQL("CREATE TABLE playlists(id INTEGER PRIMARY KEY)")
                        db.execSQL("CREATE TABLE downloads(track TEXT PRIMARY KEY)")
                        db.execSQL("CREATE TABLE albums(id TEXT PRIMARY KEY)")
                    },
                    upgrade = { _, _, _ -> },
                    opened = {},
                )
            assertTrue(File(config.profileRoot(1), name).isFile)
            assertTrue(hasColumn(first, "tracks", "profile_id"))
            assertTrue(hasColumn(first, "sources", "profile_id"))
            assertTrue(hasColumn(first, "playlists", "profile_id"))
            assertTrue(hasColumn(first, "downloads", "profile_id"))
            assertTrue(hasColumn(first, "albums", "profile_id"))
            // Auth tables belong to the global server.db, never the profile library.
            assertFalse(tableExists(first, "server_accounts"))
            assertFalse(tableExists(first, "server_sessions"))
            first.close()

            val second =
                platform.openDatabase(
                    name,
                    1,
                    create = { error("must not recreate") },
                    upgrade = { _, _, _ -> error("must not upgrade") },
                    opened = {},
                )
            assertTrue(hasColumn(second, "tracks", "profile_id"))
            second.close()
        } finally {
            System.clearProperty("mlib.server.data")
        }
    }

    private fun count(db: SqlDatabase, table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            it.moveToFirst()
            it.getInt(0)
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

    private fun indexNames(db: SqlDatabase, table: String): Set<String> =
        db.rawQuery("PRAGMA index_list($table)", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(1))
            }
        }

    private fun temporaryDirectory(): File =
        Files.createTempDirectory("mlib-platform-test").toFile().apply { deleteOnExit() }

    @Test
    fun profileIndexUsesDistinctNameEvenWithLegacyCollision() {
        val directory = temporaryDirectory()
        System.setProperty("mlib.server.data", directory.absolutePath)
        try {
            val file = File(directory, "legacy.db")
            val raw = ServerDatabase(file)
            try {
                raw.execSQL(
                    "CREATE TABLE tracks(id TEXT PRIMARY KEY, profile_id INTEGER NOT NULL DEFAULT 1)"
                )
                raw.execSQL(
                    "CREATE TABLE sources(id INTEGER PRIMARY KEY, profile_id INTEGER NOT NULL DEFAULT 1)"
                )
                raw.execSQL(
                    "CREATE TABLE playlists(id INTEGER PRIMARY KEY, profile_id INTEGER NOT NULL DEFAULT 1)"
                )
                raw.execSQL(
                    "CREATE TABLE downloads(track TEXT PRIMARY KEY, profile_id INTEGER NOT NULL DEFAULT 1)"
                )
                raw.execSQL(
                    "CREATE TABLE albums(id TEXT PRIMARY KEY, profile_id INTEGER NOT NULL DEFAULT 1)"
                )
                raw.execSQL("CREATE INDEX tracks_profile ON tracks(profile_id)")
                raw.execSQL("PRAGMA user_version=1")
            } finally {
                raw.close()
            }
            val platform = ServerPlatform(ServerConfig())
            val db =
                platform.openDatabase(
                    "legacy.db",
                    1,
                    create = { error("must not recreate") },
                    upgrade = { _, _, _ -> error("must not upgrade") },
                    opened = {},
                )
            try {
                val indexes = indexNames(db, "tracks")
                assertTrue(indexes.contains("tracks_profile"))
                assertTrue(indexes.contains("idx_tracks_profile_id"))
                for (table in listOf("sources", "playlists", "downloads", "albums")) {
                    assertTrue(indexNames(db, table).contains("idx_${table}_profile_id"))
                }
            } finally {
                db.close()
            }
        } finally {
            System.clearProperty("mlib.server.data")
        }
    }

    @Test
    fun syncKeyWriteIsPrivateAndMalformedKeyFailsClosed() {
        val directory = temporaryDirectory()
        System.setProperty("mlib.server.data", directory.absolutePath)
        try {
            val platform = ServerPlatform(ServerConfig())
            val key = ByteArray(32) { it.toByte() }
            platform.storeSyncEncryptionKey(key)
            val file = File(directory, "sync.key")
            assertTrue(file.isFile)
            assertArrayEquals(key, platform.syncEncryptionKey())
            if (FileSecurity.isPosix) {
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(file.toPath()),
                )
            }
            file.writeText("not-base64!")
            assertThrows(IllegalStateException::class.java) { platform.syncEncryptionKey() }
        } finally {
            System.clearProperty("mlib.server.data")
        }
    }

    @Test
    fun preferenceWritesKeepPrivatePermissions() {
        assumeTrue(FileSecurity.isPosix)
        val directory = temporaryDirectory()
        System.setProperty("mlib.server.data", directory.absolutePath)
        try {
            val platform = ServerPlatform(ServerConfig())
            val preferences = platform.preferences("settings")
            assertTrue(preferences.edit().putString("theme", "dark").commit())
            val file = File(directory, "preferences/settings.json")
            assertTrue(file.isFile)
            assertEquals(
                PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(file.toPath()),
            )
            assertEquals("dark", platform.preferences("settings").getString("theme", null))
        } finally {
            System.clearProperty("mlib.server.data")
        }
    }
}
