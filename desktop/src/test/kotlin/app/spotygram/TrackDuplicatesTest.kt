package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackDuplicatesTest {
    private fun track(
        id: String,
        title: String = "Song",
        artist: String = "Artist",
        duration: Int = 180,
        size: Long = 1_000,
        path: String = "",
        fileKey: String = "",
        available: Boolean = true,
        temporary: Boolean = false,
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = title,
        artist = artist,
        duration = duration,
        size = size,
        source = "Source",
        date = 1,
        path = path,
        fileKey = fileKey,
        available = available,
        temporary = temporary,
    )

    @Test
    fun strongGroupsMatchNormalizedTitleArtistDurationAndSize() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("a", title = "Song", artist = "Artist"),
                    track("b", title = " song ", artist = " artist "),
                    track("c", title = "Song", artist = "Other"),
                )
            )

        assertEquals(listOf(setOf("a", "b")), duplicates.duplicateGroups().map { it.map { t -> t.id }.toSet() })
        assertEquals(1, duplicates.groupCount())
    }

    @Test
    fun strongGroupsMatchSameFileKeyAndPath() {
        val byFileKey =
            TrackDuplicates(
                listOf(
                    track("a", title = "One", size = 10, fileKey = "file-key"),
                    track("b", title = "Two", size = 20, fileKey = "file-key"),
                )
            )
        val byPath =
            TrackDuplicates(
                listOf(
                    track("c", title = "Three", path = "/music/c.mp3"),
                    track("d", title = "Four", path = "/music/c.mp3"),
                )
            )

        assertEquals(1, byFileKey.groupCount())
        assertEquals(1, byPath.groupCount())
    }

    @Test
    fun strongGroupsDoNotMatchDifferentSize() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("a", size = 1_000),
                    track("b", size = 2_000),
                )
            )

        assertEquals(0, duplicates.groupCount())
    }

    @Test
    fun possibleGroupsMatchSameTitleArtistWithDifferentDurationOrSize() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("a", duration = 180, size = 1_000),
                    track("b", duration = 200, size = 2_000),
                )
            )

        assertEquals(1, duplicates.possibleGroupCount())
        assertEquals(setOf("a", "b"), duplicates.possibleGroups().single().map { it.id }.toSet())
    }

    @Test
    fun possibleGroupsRejectDifferentArtist() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("a", artist = "Artist One"),
                    track("b", artist = "Artist Two"),
                )
            )

        assertEquals(0, duplicates.possibleGroupCount())
    }

    @Test
    fun possibleGroupNeverSplitsAStrongGroup() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("a"),
                    track("b"),
                    track("c", size = 2_000),
                )
            )

        assertEquals(1, duplicates.duplicateGroups().size)
        val possible = duplicates.possibleGroups().single()
        assertEquals(setOf("a", "b", "c"), possible.map { it.id }.toSet())
    }

    @Test
    fun strongGroupsAreNotRepeatedAsPossibleGroups() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("a"),
                    track("b"),
                )
            )

        assertEquals(1, duplicates.duplicateGroups().size)
        assertEquals(0, duplicates.possibleGroupCount())
    }

    @Test
    fun viewAndKeyRemainStrongOnly() {
        val duplicates =
            TrackDuplicates(
                listOf(
                    track("a"),
                    track("b"),
                    track("c", size = 2_000),
                )
            )

        assertEquals(duplicates.key("a"), duplicates.key("b"))
        assertNotEquals(duplicates.key("a"), duplicates.key("c"))
        val view = duplicates.view(duplicates.aliases("a") + duplicates.aliases("c"))
        assertEquals(2, view.size)
        assertTrue(view.any { it.id == "c" })
    }
}
