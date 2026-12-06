package app.spotygram

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ServerConfigSecurityTest {
    private val properties =
        listOf(
            "mlib.server.data",
            "mlib.server.host",
            "mlib.server.port",
            "mlib.tdlib.key",
            "mlib.stream.token",
            "mlib.media.roots",
            "mlib.download.timeout.seconds",
            "mlib.streams.max",
            "mlib.http.threads",
        )

    @After
    fun clearProperties() {
        properties.forEach(System::clearProperty)
    }

    private fun useDataDir(directory: File) {
        System.setProperty("mlib.server.data", directory.absolutePath)
    }

    private fun temporaryDirectory(): File =
        Files.createTempDirectory("mlib-config-test").toFile().apply { deleteOnExit() }

    @Test
    fun defaultHostIsLoopback() {
        assumeTrue(System.getenv("MLIB_SERVER_HOST").isNullOrBlank())
        useDataDir(temporaryDirectory())
        System.clearProperty("mlib.server.host")
        assertEquals("127.0.0.1", ServerConfig().host)
    }

    @Test
    fun generatedStreamTokenIsPersistedOnceAndReused() {
        val directory = temporaryDirectory()
        useDataDir(directory)
        val first = ServerConfig()
        val token = first.streamToken
        assertTrue(token.isNotBlank())
        assertEquals(43, token.length)
        assertTrue(token.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertTrue(first.generatedStreamToken)
        val file = File(directory, "stream-token")
        assertTrue(file.isFile)
        assertEquals(token, file.readText().trim())
        if (FileSecurity.isPosix) {
            assertEquals(
                PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(file.toPath()),
            )
        }

        val second = ServerConfig()
        assertEquals(token, second.streamToken)
        assertFalse(second.generatedStreamToken)
    }

    @Test
    fun databaseKeyCreationIsPrivateStableAndFailsClosedWhenCorrupt() {
        val directory = temporaryDirectory()
        useDataDir(directory)
        val config = ServerConfig()
        val key = config.databaseKey()
        val file = File(directory, "tdlib.key")
        assertTrue(file.isFile)
        assertEquals(key, file.readText().trim())
        assertEquals(key, config.databaseKey())
        if (FileSecurity.isPosix) {
            assertEquals(
                PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(file.toPath()),
            )
        }

        file.writeText("this is not a base64 32-byte key")
        val reopened = ServerConfig()
        assertThrows(IllegalStateException::class.java) { reopened.databaseKey() }
    }

    @Test
    fun concurrentDatabaseKeyCreationConvergesOnOneKey() {
        val directory = temporaryDirectory()
        useDataDir(directory)
        val keys = ConcurrentHashMap.newKeySet<String>()
        val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        val executor = Executors.newFixedThreadPool(8)
        try {
            repeat(8) {
                executor.execute {
                    try {
                        start.await()
                        keys += ServerConfig().databaseKey()
                    } catch (error: Throwable) {
                        failures += error
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(30, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
        assertTrue("database-key workers failed: $failures", failures.isEmpty())
        assertEquals(1, keys.size)
        assertEquals(File(directory, "tdlib.key").readText().trim(), keys.single())
    }

    @Test
    fun databaseKeySystemPropertyTakesPrecedenceAndIsValidated() {
        val directory = temporaryDirectory()
        useDataDir(directory)
        val propertyKey = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        System.setProperty("mlib.tdlib.key", propertyKey)
        val config = ServerConfig()
        assertEquals(propertyKey, config.databaseKey())
        assertFalse(File(directory, "tdlib.key").exists())

        System.setProperty("mlib.tdlib.key", "not-a-valid-32-byte-key")
        assertThrows(IllegalStateException::class.java) { ServerConfig().databaseKey() }
        assertFalse(File(directory, "tdlib.key").exists())
    }

    @Test
    fun dataDirectoryIsTightenedTo0700() {
        assumeTrue(FileSecurity.isPosix)
        val directory = temporaryDirectory()
        Files.setPosixFilePermissions(
            directory.toPath(),
            PosixFilePermissions.fromString("rwxr-xr-x"),
        )
        useDataDir(directory)
        ServerConfig()
        assertEquals(
            PosixFilePermissions.fromString("rwx------"),
            Files.getPosixFilePermissions(directory.toPath()),
        )
    }

    @Test
    fun mediaPathsAreConfinedToConfiguredRoots() {
        val directory = temporaryDirectory()
        useDataDir(directory)
        val config = ServerConfig()
        val inside = File(directory, "media/song.mp3")
        inside.parentFile.mkdirs()
        inside.writeBytes(byteArrayOf(1, 2, 3))
        val outsideDirectory = temporaryDirectory()
        val outside = File(outsideDirectory, "outside.mp3").apply { writeBytes(byteArrayOf(9)) }

        assertNotNull(MediaPaths.confined(config, inside.absolutePath))
        assertNull(MediaPaths.confined(config, outside.absolutePath))
        assertNull(MediaPaths.confined(config, File(directory, "../escape.mp3").path))
        assertNull(MediaPaths.confined(config, ""))
    }

    @Test
    fun configuredMediaRootWidensTheAllowlist() {
        val directory = temporaryDirectory()
        val media = temporaryDirectory()
        useDataDir(directory)
        System.setProperty("mlib.media.roots", media.absolutePath)
        val config = ServerConfig()
        val file = File(media, "extra.flac").apply { writeBytes(byteArrayOf(4, 5)) }
        assertNotNull(MediaPaths.confined(config, file.absolutePath))
    }
}
