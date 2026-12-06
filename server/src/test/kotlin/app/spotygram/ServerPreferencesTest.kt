package app.spotygram

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ServerPreferencesTest {
    private fun temporaryDirectory(): File =
        Files.createTempDirectory("mlib-prefs-test").toFile().apply { deleteOnExit() }

    @Test
    fun supersededSnapshotReportsSuccessWhenNewerStateIsPersisted() {
        val file = File(temporaryDirectory(), "preferences/settings.json")
        val preferences = ServerPreferences(file)
        val (oldTicket, oldSnapshot) = preferences.snapshotForTest(mapOf("theme" to "dark"))
        val (newTicket, newSnapshot) = preferences.snapshotForTest(mapOf("theme" to "light"))

        assertTrue(preferences.persistForTest(newTicket, newSnapshot))
        // The older editor is superseded, but its change is safe: the newer
        // snapshot (which includes the latest value) is already on disk.
        assertTrue(preferences.persistForTest(oldTicket, oldSnapshot))
        assertEquals("light", ServerPreferences(file).getString("theme", null))
    }

    @Test
    fun staleSnapshotPersistsTheNewestValuesRatherThanOverwritingThem() {
        val file = File(temporaryDirectory(), "preferences/settings.json")
        val preferences = ServerPreferences(file)
        val (oldTicket, oldSnapshot) = preferences.snapshotForTest(mapOf("theme" to "dark"))
        val (newTicket, newSnapshot) = preferences.snapshotForTest(mapOf("theme" to "light"))

        // The newer snapshot is still only in memory when the stale ticket is
        // persisted; the stale write must carry the latest values.
        assertTrue(preferences.persistForTest(oldTicket, oldSnapshot))
        assertEquals("light", ServerPreferences(file).getString("theme", null))
        assertTrue(preferences.persistForTest(newTicket, newSnapshot))
        assertEquals("light", ServerPreferences(file).getString("theme", null))
    }

    @Test
    fun existingPreferencesFileIsTightenedOnRead() {
        assumeTrue(FileSecurity.isPosix)
        val directory = File(temporaryDirectory(), "preferences").apply { mkdirs() }
        val file = File(directory, "settings.json")
        file.writeText("""{"theme":"dark"}""")
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-r--r--"))

        ServerPreferences(file)
        assertEquals(
            PosixFilePermissions.fromString("rw-------"),
            Files.getPosixFilePermissions(file.toPath()),
        )
    }
}
