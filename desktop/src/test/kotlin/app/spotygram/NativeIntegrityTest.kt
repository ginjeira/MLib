package app.spotygram

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

class NativeIntegrityTest {
    private fun root(): File = Files.createTempDirectory("mlib-native-integrity").toFile()

    private fun library(root: File, name: String = "libtdjson.so", bytes: ByteArray = byteArrayOf(1, 2, 3)): File {
        val file = File(root, name).apply { writeBytes(bytes) }
        File(root, "$name.sha256").writeText(SignedBundle.sha256(file) + "\n")
        return file
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("Integrity verification should have failed")
        } catch (_: Throwable) {
            // Expected: native loading must fail closed.
        }
    }

    @Test
    fun matchingSidecarIsAccepted() {
        val root = root()
        try {
            val file = library(root)
            NativeIntegrity.verify(file, root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingSidecarFailsClosed() {
        val root = root()
        try {
            val file = File(root, "libmpv.so").apply { writeBytes(byteArrayOf(4, 5)) }
            expectFailure { NativeIntegrity.verify(file, root) }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mismatchedHashFailsClosed() {
        val root = root()
        try {
            val file = library(root)
            File(root, "libtdjson.so.sha256").writeText("0".repeat(64))
            expectFailure { NativeIntegrity.verify(file, root) }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun libraryOutsideTheNativeDirectoryFailsClosed() {
        val root = root()
        val outside = root()
        try {
            val file = library(outside)
            expectFailure { NativeIntegrity.verify(file, root) }
        } finally {
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun symlinkEscapingTheNativeDirectoryFailsClosed() {
        val root = root()
        val outside = root()
        try {
            val target = library(outside)
            val link = File(root, "libmpv.so")
            Files.createSymbolicLink(link.toPath(), target.toPath())
            expectFailure { NativeIntegrity.verify(link, root) }
        } finally {
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun aliasSymlinkInsideTheNativeDirectoryIsAccepted() {
        assumeTrue(DesktopTarget.os != "windows")
        val root = root()
        try {
            val target = library(root, "libmpv.so.2")
            val alias = File(root, "libmpv.so")
            Files.createSymbolicLink(alias.toPath(), target.toPath())
            File(root, "libmpv.so.sha256").writeText(SignedBundle.sha256(target) + "\n")
            NativeIntegrity.verify(alias, root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun groupOrWorldWritableLibraryFailsClosed() {
        assumeTrue(DesktopTarget.os != "windows")
        val root = root()
        try {
            val file = library(root)
            Files.setPosixFilePermissions(
                file.toPath(),
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.GROUP_WRITE,
                    PosixFilePermission.OTHERS_READ,
                ),
            )
            expectFailure { NativeIntegrity.verify(file, root) }
        } finally {
            root.deleteRecursively()
        }
    }
}
