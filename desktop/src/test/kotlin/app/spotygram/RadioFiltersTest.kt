package app.spotygram

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioFiltersTest {
    @Test
    fun radioSearchActiveCoversAllQueryAndFilterCombinations() {
        val filters = RadioFilters(tag = "jazz")

        assertFalse(radioSearchActive("", RadioFilters()))
        assertTrue(radioSearchActive("", filters))
        assertTrue(radioSearchActive("jazz", RadioFilters()))
        assertTrue(radioSearchActive("jazz", filters))
    }
}
