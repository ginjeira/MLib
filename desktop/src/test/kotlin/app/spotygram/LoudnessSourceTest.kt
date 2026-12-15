package app.spotygram

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoudnessSourceTest {
    @Test
    fun validLocalPathWins() {
        withRoot { root ->
            val local = File(root, "local.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(3, 4, 5)) }
            val track = track(path = local.path, fileId = 7)

            assertEquals(
                local,
                loudnessSourceFile(track, mapOf(7 to completeState(7, cached))),
            )
        }
    }

    @Test
    fun missingLocalPathFallsBackToCompleteCache() {
        withRoot { root ->
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(3, 4, 5)) }
            val track = track(path = File(root, "missing.mp3").path, fileId = 7)

            assertEquals(
                cached,
                loudnessSourceFile(track, mapOf(7 to completeState(7, cached))),
            )
        }
    }

    @Test
    fun partialCacheFileIsRejected() {
        withRoot { root ->
            val growing = File(root, "growing.mp3").apply { writeBytes(byteArrayOf(1)) }
            val track = track(path = "", fileId = 7)
            val partial =
                completeState(7, growing).copy(
                    size = 100,
                    downloaded = 1,
                    complete = false,
                    active = true,
                )

            assertNull(loudnessSourceFile(track, mapOf(7 to partial)))
        }
    }

    @Test
    fun zeroByteLocalPathFallsBackToCompleteCache() {
        withRoot { root ->
            val empty = File(root, "empty.mp3").apply { writeBytes(byteArrayOf()) }
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(3, 4, 5)) }
            val track = track(path = empty.path, fileId = 7)

            assertEquals(
                cached,
                loudnessSourceFile(track, mapOf(7 to completeState(7, cached))),
            )
        }
    }

    @Test
    fun partialStateForSameLocalPathRejectsGrowingFile() {
        withRoot { root ->
            val growing = File(root, "growing.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            val track = track(path = growing.path, fileId = 7)
            val partial =
                FileState(
                    id = 7,
                    path = growing.path,
                    size = 100,
                    downloaded = 2,
                    offset = 0,
                    prefix = 0,
                    complete = false,
                    active = true,
                )

            assertNull(loudnessSourceFile(track, mapOf(7 to partial)))
        }
    }

    @Test
    fun completeStateWithStaleSizeMismatchIsRejected() {
        withRoot { root ->
            val cached = File(root, "cache.mp3").apply { writeBytes(byteArrayOf(3, 4, 5)) }
            val track = track(path = "", fileId = 7)
            val stale = completeState(7, cached).copy(size = cached.length() + 5)
            assertNull(loudnessSourceFile(track, mapOf(7 to stale)))

            val empty = File(root, "empty-cache.mp3").apply { writeBytes(byteArrayOf()) }
            val emptyState = completeState(7, empty)
            assertNull(loudnessSourceFile(track, mapOf(7 to emptyState)))
        }
    }

    @Test
    fun noLocalOrCacheFileReturnsNull() {
        withRoot { root ->
            val track = track(path = File(root, "absent.mp3").path, fileId = 7)

            assertNull(loudnessSourceFile(track, emptyMap()))
        }
    }

    private fun completeState(id: Int, file: File) =
        FileState(
            id = id,
            path = file.path,
            size = file.length(),
            downloaded = file.length(),
            offset = 0,
            prefix = 0,
            complete = true,
            active = false,
        )

    private fun track(path: String, fileId: Int) =
        Track(
            id = "track-$fileId",
            chatId = 0,
            messageId = 0,
            fileId = fileId,
            title = "Track $fileId",
            artist = "Artist",
            duration = 180,
            size = 1,
            source = "Local",
            date = 0,
            path = path,
            fileKey = "key-$fileId",
        )

    private fun withRoot(block: (File) -> Unit) {
        val root = Files.createTempDirectory("mlib-loudness-source").toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }
}
