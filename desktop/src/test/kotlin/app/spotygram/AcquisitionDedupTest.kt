package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Test

class AcquisitionDedupTest {
    @Test
    fun destinationOnlyIndexesJustTheDestination() {
        assertEquals(
            setOf(1L),
            AcquisitionDedup.dedupRefreshSourceIds(
                destinationId = 1L,
                sourceIds = listOf(1L, 2L, 3L),
                completeIds = listOf(2L, 3L),
                destinationOnly = true,
            ),
        )
    }

    @Test
    fun crossSourceIndexesDestinationAndCompleteSources() {
        assertEquals(
            setOf(1L, 2L),
            AcquisitionDedup.dedupRefreshSourceIds(
                destinationId = 1L,
                sourceIds = listOf(1L, 2L, 3L),
                completeIds = listOf(2L),
                destinationOnly = false,
            ),
        )
    }

    @Test
    fun missingDestinationIndexesNothing() {
        assertEquals(
            emptySet<Long>(),
            AcquisitionDedup.dedupRefreshSourceIds(
                destinationId = 9L,
                sourceIds = listOf(1L, 2L),
                completeIds = listOf(2L),
                destinationOnly = false,
            ),
        )
    }
}
