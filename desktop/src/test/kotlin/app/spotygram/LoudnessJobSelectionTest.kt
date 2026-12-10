package app.spotygram

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class LoudnessJobSelectionTest {
    @Test
    fun onlyExistingLocalFilesAreSelected() {
        val root = Files.createTempDirectory("mlib-loudness-select-local").toFile()
        try {
            val present = File(root, "present.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val tracks =
                listOf(
                    track("present", present.path),
                    track("no-path", ""),
                    track("missing", File(root, "missing.mp3").path),
                )

            assertEquals(
                listOf("present"),
                selectLoudnessCandidates(tracks, recordFor = { null }).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun fileKeyDeduplicatesPayloadsEvenWithDifferentPaths() {
        val root = Files.createTempDirectory("mlib-loudness-select-fk").toFile()
        try {
            val first = File(root, "first.mp3").apply { writeBytes(byteArrayOf(1)) }
            val second = File(root, "second.mp3").apply { writeBytes(byteArrayOf(2)) }
            val tracks =
                listOf(
                    track("first", first.path, fileKey = "telegram-key"),
                    track("second", second.path, fileKey = "telegram-key"),
                )

            assertEquals(
                listOf("first"),
                selectLoudnessCandidates(tracks, recordFor = { null }).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun canonicalPathDeduplicatesTracksWithoutFileKey() {
        val root = Files.createTempDirectory("mlib-loudness-select-path").toFile()
        try {
            val file = File(root, "audio.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            val relative = File(root, ".").path + File.separator + "." + File.separator + "audio.mp3"
            val tracks = listOf(track("first", file.path), track("second", relative))

            assertEquals(
                listOf("first"),
                selectLoudnessCandidates(tracks, recordFor = { null }).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun readyCurrentRecordWithUnchangedFileIsSkipped() {
        val root = Files.createTempDirectory("mlib-loudness-select-ready").toFile()
        try {
            val file = File(root, "ready.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val ready =
                LoudnessTrackRecord(
                    contentKey = "fk:ready-key",
                    fileKey = "ready-key",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    lufs = -14.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                )
            val track = track("ready", file.path, fileKey = "ready-key")

            assertEquals(
                emptyList<String>(),
                selectLoudnessCandidates(listOf(track), recordFor = { ready }).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun payloadKeyedRecordSkipsMtimeWhenSizeMatches() {
        val root = Files.createTempDirectory("mlib-loudness-select-fk-mtime").toFile()
        try {
            val file = File(root, "fk.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val track = track("fk", file.path, fileKey = "fk-key")

            val byFileKey =
                LoudnessTrackRecord(
                    contentKey = "fk:fk-key",
                    fileKey = "fk-key",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified() - 10_000,
                    lufs = -14.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                )
            assertEquals(
                emptyList<String>(),
                selectLoudnessCandidates(listOf(track), recordFor = { byFileKey }).map { it.id },
            )

            val byHash =
                LoudnessTrackRecord(
                    contentKey = "sha256:abc",
                    contentHash = "abc",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified() - 10_000,
                    lufs = -14.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                )
            assertEquals(
                emptyList<String>(),
                selectLoudnessCandidates(listOf(track), recordFor = { byHash }).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pathOnlyRecordStillRequiresMatchingMtime() {
        val root = Files.createTempDirectory("mlib-loudness-select-path-mtime").toFile()
        try {
            val file = File(root, "path.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val record =
                LoudnessTrackRecord(
                    contentKey = "path:${file.absolutePath}",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified() - 10_000,
                    lufs = -14.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                )
            val track = track("path", file.path)

            assertEquals(
                listOf("path"),
                selectLoudnessCandidates(listOf(track), recordFor = { record }).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stalePendingErrorAndMissingRecordsAreIncluded() {
        val root = Files.createTempDirectory("mlib-loudness-select-stale").toFile()
        try {
            val staleFile = File(root, "stale.mp3").apply { writeBytes(byteArrayOf(1)) }
            val changedFile = File(root, "changed.mp3").apply { writeBytes(byteArrayOf(2, 3)) }
            val pendingFile = File(root, "pending.mp3").apply { writeBytes(byteArrayOf(4)) }
            val errorFile = File(root, "error.mp3").apply { writeBytes(byteArrayOf(5)) }
            val missingFile = File(root, "new.mp3").apply { writeBytes(byteArrayOf(6)) }

            val records =
                mapOf(
                    "stale" to
                        LoudnessTrackRecord(
                            contentKey = "fk:stale",
                            fileKey = "stale",
                            sourceSize = staleFile.length(),
                            sourceMtime = staleFile.lastModified(),
                            status = LoudnessStatus.READY,
                            analysisVersion = LOUDNESS_ANALYSIS_VERSION - 1,
                        ),
                    "changed" to
                        LoudnessTrackRecord(
                            contentKey = "fk:changed",
                            fileKey = "changed",
                            sourceSize = changedFile.length() + 1,
                            sourceMtime = changedFile.lastModified() - 1_000,
                            status = LoudnessStatus.READY,
                            analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                        ),
                    "pending" to
                        LoudnessTrackRecord(
                            contentKey = "fk:pending",
                            fileKey = "pending",
                            status = LoudnessStatus.PENDING,
                        ),
                    "error" to
                        LoudnessTrackRecord(
                            contentKey = "fk:error",
                            fileKey = "error",
                            status = LoudnessStatus.ERROR,
                        ),
                )
            val tracks =
                listOf(
                    track("stale", staleFile.path, fileKey = "stale"),
                    track("changed", changedFile.path, fileKey = "changed"),
                    track("pending", pendingFile.path, fileKey = "pending"),
                    track("error", errorFile.path, fileKey = "error"),
                    track("missing", missingFile.path, fileKey = "missing"),
                )

            assertEquals(
                setOf("stale", "changed", "pending", "error", "missing"),
                selectLoudnessCandidates(tracks, recordFor = { records[it.id] }).map { it.id }.toSet(),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    private fun track(id: String, path: String, fileKey: String = "") =
        Track(
            id = id,
            chatId = 0,
            messageId = 0,
            fileId = 0,
            title = "Track $id",
            artist = "Artist",
            duration = 180,
            size = 1,
            source = "Local",
            date = 0,
            path = path,
            fileKey = fileKey,
        )
}
