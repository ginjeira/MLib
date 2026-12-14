package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RadioQueueTest {
    @Test
    fun multiItemRequestIsPreservedEvenWhenSelectedIsFavorite() {
        val supplied = listOf("c", "a", "b")
        val favorites = listOf("a", "b", "c", "d")
        val recents = listOf("d", "c")

        val result = radioQueueUuids("a", supplied, favorites, recents)

        assertEquals(listOf("c", "a", "b"), result)
        assertSame(supplied, result)
    }

    @Test
    fun favoriteSelectionAtMiddleKeepsFullFavoritesOrder() {
        val favorites = listOf("first", "middle", "last")

        val result =
            radioQueueUuids(
                selectedUuid = "middle",
                suppliedUuids = listOf("middle"),
                favoriteUuids = favorites,
                recentUuids = listOf("other"),
            )

        assertEquals(listOf("first", "middle", "last"), result)
        assertSame(favorites, result)
    }

    @Test
    fun favoriteSelectionAtFirstKeepsFullFavoritesOrder() {
        val favorites = listOf("first", "middle", "last")

        val result =
            radioQueueUuids(
                selectedUuid = "first",
                suppliedUuids = listOf("first"),
                favoriteUuids = favorites,
                recentUuids = emptyList(),
            )

        assertEquals(listOf("first", "middle", "last"), result)
    }

    @Test
    fun favoriteSelectionAtLastKeepsFullFavoritesOrder() {
        val favorites = listOf("first", "middle", "last")

        val result =
            radioQueueUuids(
                selectedUuid = "last",
                suppliedUuids = listOf("last"),
                favoriteUuids = favorites,
                recentUuids = emptyList(),
            )

        assertEquals(listOf("first", "middle", "last"), result)
    }

    @Test
    fun favoritesWinOverRecents() {
        val favorites = listOf("fav-1", "fav-2")
        val recents = listOf("recent-1", "fav-2")

        val result =
            radioQueueUuids(
                selectedUuid = "fav-2",
                suppliedUuids = listOf("fav-2"),
                favoriteUuids = favorites,
                recentUuids = recents,
            )

        assertEquals(favorites, result)
        assertSame(favorites, result)
    }

    @Test
    fun recentFallbackWhenNotFavorite() {
        val recents = listOf("r1", "r2", "r3")

        val result =
            radioQueueUuids(
                selectedUuid = "r2",
                suppliedUuids = listOf("r2"),
                favoriteUuids = listOf("f1", "f2"),
                recentUuids = recents,
            )

        assertEquals(listOf("r1", "r2", "r3"), result)
        assertSame(recents, result)
    }

    @Test
    fun singleFallbackWhenInNeitherList() {
        val supplied = listOf("solo")

        val result =
            radioQueueUuids(
                selectedUuid = "solo",
                suppliedUuids = supplied,
                favoriteUuids = listOf("f1", "f2"),
                recentUuids = listOf("r1", "r2"),
            )

        assertEquals(listOf("solo"), result)
        assertSame(supplied, result)
    }

    @Test
    fun emptyAndBlankInputsAreSafe() {
        val supplied = listOf("selected")

        assertEquals(
            supplied,
            radioQueueUuids("", supplied, emptyList(), emptyList()),
        )
        assertEquals(
            supplied,
            radioQueueUuids("   ", supplied, listOf(""), listOf("")),
        )
        assertEquals(
            emptyList<String>(),
            radioQueueUuids("", emptyList(), emptyList(), emptyList()),
        )
        assertEquals(
            listOf("f1", "f2"),
            radioQueueUuids("f2", emptyList(), listOf("f1", "f2"), emptyList()),
        )
    }
}
