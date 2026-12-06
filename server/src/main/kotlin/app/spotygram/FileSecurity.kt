package app.spotygram

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/**
 * Best-effort POSIX hardening for server state. On hosts without POSIX modes
 * (Windows) permissions are left to the platform ACL; creation still succeeds.
 */
internal object FileSecurity {
    private val posix: Boolean =
        FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
    private val directoryPermissions = PosixFilePermissions.fromString("rwx------")
    private val filePermissions = PosixFilePermissions.fromString("rw-------")

    val isPosix: Boolean get() = posix

    fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("MLib server storage could not be created: ${directory.absolutePath}")
        }
        setMode(directory, directoryPermissions)
    }

    fun setPrivateFile(file: File) = setMode(file, filePermissions)

    fun setMode(file: File, permissions: Set<PosixFilePermission>) {
        if (!posix || !file.exists()) return
        runCatching { Files.setPosixFilePermissions(file.toPath(), permissions) }
    }

    fun mode(file: File): Set<PosixFilePermission>? =
        if (!posix || !file.isFile) null
        else runCatching { Files.getPosixFilePermissions(file.toPath()) }.getOrNull()

    private fun attribute(permissions: Set<PosixFilePermission>): Array<FileAttribute<*>> =
        if (posix) arrayOf(PosixFilePermissions.asFileAttribute(permissions)) else emptyArray()

    private fun createTemp(parent: File, name: String, permissions: Set<PosixFilePermission>): Path =
        Files.createTempFile(parent.toPath(), "$name.", ".tmp", *attribute(permissions))

    /**
     * Writes [bytes] through a same-directory temporary file, fsyncs it and
     * renames it over [file]. Existing restrictive permissions are preserved.
     */
    fun writeAtomically(file: File, bytes: ByteArray) {
        val parent = file.parentFile ?: throw IOException("No parent directory for ${file.path}")
        ensureDirectory(parent)
        val existing = if (posix) mode(file) else null
        val permissions =
            existing?.intersect(filePermissions)?.takeIf { it.isNotEmpty() } ?: filePermissions
        val temp = createTemp(parent, file.name, filePermissions)
        try {
            writeAndSync(temp, bytes)
            moveReplacing(temp, file.toPath())
            setMode(file, permissions)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /**
     * Creates [file] only if it does not exist yet (atomic claim) and fills it
     * with [bytes]. `Files.createFile` is the `CREATE_NEW`/`O_EXCL` primitive:
     * exactly one concurrent writer can claim the final name.
     */
    fun createExclusive(file: File, bytes: ByteArray): Boolean {
        val parent = file.parentFile ?: throw IOException("No parent directory for ${file.path}")
        ensureDirectory(parent)
        val temp = createTemp(parent, file.name, filePermissions)
        var claimed = false
        try {
            writeAndSync(temp, bytes)
            try {
                Files.createFile(file.toPath(), *attribute(filePermissions))
                claimed = true
            } catch (_: FileAlreadyExistsException) {
                return false
            }
            moveReplacing(temp, file.toPath())
            setMode(file, filePermissions)
            return true
        } catch (error: Throwable) {
            if (claimed) runCatching { Files.deleteIfExists(file.toPath()) }
            throw error
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun writeAndSync(path: Path, bytes: ByteArray) {
        FileChannel.open(path, StandardOpenOption.WRITE).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
    }

    private fun moveReplacing(source: Path, target: Path) {
        try {
            Files.move(
                source,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Flushes directory metadata when the host supports it; best effort. */
    fun syncDirectory(directory: File) {
        runCatching {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        }
    }
}
