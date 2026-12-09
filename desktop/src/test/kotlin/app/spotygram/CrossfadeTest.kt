package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeTest {
    @Test
    fun zeroAndNegativeDisableTheFeature() {
        assertEquals(0, allowedCrossfadeSeconds(0))
        assertEquals(0, allowedCrossfadeSeconds(-1))
        assertEquals(0, allowedCrossfadeSeconds(Int.MIN_VALUE))
    }

    @Test
    fun allowedValuesPassThrough() {
        ALLOWED_CROSSFADE_SECONDS.forEach { seconds ->
            assertEquals(seconds, allowedCrossfadeSeconds(seconds))
        }
        assertEquals(0, allowedCrossfadeSeconds(0))
    }

    @Test
    fun invalidValuesNormaliseToNearestAllowedDuration() {
        assertEquals(2, allowedCrossfadeSeconds(1))
        assertEquals(2, allowedCrossfadeSeconds(3))
        assertEquals(4, allowedCrossfadeSeconds(5))
        assertEquals(6, allowedCrossfadeSeconds(7))
        assertEquals(8, allowedCrossfadeSeconds(9))
        assertEquals(8, allowedCrossfadeSeconds(10))
        assertEquals(12, allowedCrossfadeSeconds(11))
        assertEquals(60, allowedCrossfadeSeconds(999))
    }

    @Test
    fun boundaryValuesAroundExtendedDurations() {
        assertEquals(12, allowedCrossfadeSeconds(13))
        assertEquals(15, allowedCrossfadeSeconds(14))
        assertEquals(15, allowedCrossfadeSeconds(15))
        assertEquals(15, allowedCrossfadeSeconds(16))
        assertEquals(15, allowedCrossfadeSeconds(17))
        assertEquals(20, allowedCrossfadeSeconds(18))
        assertEquals(20, allowedCrossfadeSeconds(19))
        assertEquals(20, allowedCrossfadeSeconds(20))
        assertEquals(20, allowedCrossfadeSeconds(25))
        assertEquals(30, allowedCrossfadeSeconds(26))
        assertEquals(30, allowedCrossfadeSeconds(37))
        assertEquals(45, allowedCrossfadeSeconds(38))
        assertEquals(45, allowedCrossfadeSeconds(45))
        assertEquals(60, allowedCrossfadeSeconds(53))
        assertEquals(60, allowedCrossfadeSeconds(60))
        assertEquals(60, allowedCrossfadeSeconds(61))
        assertEquals(60, allowedCrossfadeSeconds(Int.MAX_VALUE))
    }

    @Test
    fun normalisationIsIdempotent() {
        (-5..70).forEach { value ->
            val once = allowedCrossfadeSeconds(value)
            assertEquals(once, allowedCrossfadeSeconds(once))
        }
    }

    @Test
    fun delayUsesRemainingTimeAndSpeed() {
        assertEquals(58_000L, crossfadeDelayMs(60_000L, 0L, 1f, 2_000L))
        assertEquals(28_000L, crossfadeDelayMs(60_000L, 30_000L, 1f, 2_000L))
        assertEquals(28_000L, crossfadeDelayMs(60_000L, 0L, 2f, 2_000L))
        assertEquals(58_000L, crossfadeDelayMs(60_000L, 0L, 0f, 2_000L))
        assertTrue(crossfadeDelayMs(60_000L, 59_500L, 1f, 2_000L) < 0L)
        assertTrue(crossfadeDelayMs(60_000L, 120_000L, 1f, 2_000L) < 0L)
    }
}
