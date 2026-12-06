package app.spotygram

import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SignedBundleTest {
    private val version = "1.0.0"
    private val target = "linux-x64"
    private val rootName = "Spotygram"

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    private fun signature(bytes: ByteArray, key: PrivateKey): ByteArray =
        Signature.getInstance("Ed25519").run {
            initSign(key)
            update(bytes)
            sign()
        }

    private fun bundle(
        directory: File,
        privateKey: PrivateKey,
        payload: String = "verified payload",
        extraEntries: List<Pair<String, ByteArray>> = emptyList(),
    ): File {
        val archive = File(directory, "bundle.zip")
        val manifest =
            JSONObject()
                .put("format", 1)
                .put("application", "app.spotygram")
                .put("version", version)
                .put("target", target)
                .put("root", rootName)
                .put(
                    "files",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "hello.txt")
                            .put("sha256", hash(payload.toByteArray()))
                            .put("executable", false),
                    ),
                )
        val bytes = manifest.toString().toByteArray(Charsets.UTF_8)
        val signature = signature(bytes, privateKey)
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("$rootName/hello.txt"))
            zip.write(payload.toByteArray())
            zip.closeEntry()
            extraEntries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry(SignedBundle.MANIFEST))
            zip.write(bytes)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(SignedBundle.SIGNATURE))
            zip.write(signature)
            zip.closeEntry()
        }
        return archive
    }

    private fun hash(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @Test
    fun validSignedBundlePassesTheRealVerificationPath() {
        val root = Files.createTempDirectory("mlib-signed-bundle-valid").toFile()
        try {
            val keys = keyPair()
            val archive = bundle(root, keys.private)
            val destination = File(root, "destination")
            val extracted = SignedBundle.extract(archive, destination, version, target, keys.public)
            assertEquals(rootName, extracted.name)
            assertEquals("verified payload", File(extracted, "hello.txt").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun badSignatureIsRejectedAndDestinationIsRemoved() {
        val root = Files.createTempDirectory("mlib-signed-bundle-bad-signature").toFile()
        try {
            val keys = keyPair()
            val archive = bundle(root, keys.private)
            val destination = File(root, "destination")
            try {
                SignedBundle.extract(archive, destination, version, target, keyPair().public)
                fail("A bundle signed by a different key must be rejected")
            } catch (_: Throwable) {
                // Expected: the real Ed25519 verification fails.
            }
            assertFalse(destination.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingUpdateKeyFailsClosedAtTheKeyCheck() {
        val root = Files.createTempDirectory("mlib-signed-bundle-key").toFile()
        try {
            val keys = keyPair()
            val archive = bundle(root, keys.private)
            val destination = File(root, "destination")
            try {
                SignedBundle.extract(archive, destination, version, target)
                fail("A missing MLib update key must fail closed")
            } catch (error: Throwable) {
                assertTrue(
                    error.message.orEmpty().contains("no MLib update signing key", ignoreCase = true),
                )
            }
            assertFalse(destination.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun zipTraversalIsRejectedBeforeSignatureVerification() {
        val root = Files.createTempDirectory("mlib-signed-bundle").toFile()
        try {
            val archive = File(root, "bundle.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("../escape.txt"))
                zip.write("must not escape".toByteArray())
                zip.closeEntry()
            }
            val destination = File(root, "destination")

            var failed = false
            try {
                SignedBundle.extract(archive, destination, version, target)
            } catch (_: Throwable) {
                failed = true
            }

            assertTrue(failed)
            assertFalse(File(root, "escape.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
