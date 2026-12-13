package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioBufferTest {
    @Test
    fun defaultIsThirtySeconds() {
        assertEquals(30, DEFAULT_RADIO_BUFFER_SECONDS)
        assertEquals(30, allowedRadioBufferSeconds(DEFAULT_RADIO_BUFFER_SECONDS))
        assertTrue(RADIO_BUFFER_SECONDS.contains(DEFAULT_RADIO_BUFFER_SECONDS))
    }

    @Test
    fun allowedValuesPassThrough() {
        RADIO_BUFFER_SECONDS.forEach { seconds ->
            assertEquals(seconds, allowedRadioBufferSeconds(seconds))
        }
        assertEquals(listOf(15, 30, 45, 60, 90, 120), RADIO_BUFFER_SECONDS)
    }

    @Test
    fun invalidValuesNormaliseToNearestAllowedDuration() {
        assertEquals(15, allowedRadioBufferSeconds(1))
        assertEquals(15, allowedRadioBufferSeconds(14))
        assertEquals(15, allowedRadioBufferSeconds(20))
        assertEquals(15, allowedRadioBufferSeconds(22))
        assertEquals(30, allowedRadioBufferSeconds(23))
        assertEquals(30, allowedRadioBufferSeconds(37))
        assertEquals(45, allowedRadioBufferSeconds(38))
        assertEquals(45, allowedRadioBufferSeconds(52))
        assertEquals(60, allowedRadioBufferSeconds(53))
        assertEquals(60, allowedRadioBufferSeconds(70))
        assertEquals(90, allowedRadioBufferSeconds(80))
        assertEquals(90, allowedRadioBufferSeconds(100))
        assertEquals(120, allowedRadioBufferSeconds(110))
        assertEquals(120, allowedRadioBufferSeconds(130))
    }

    @Test
    fun tiesResolveToTheShorterDuration() {
        assertEquals(60, allowedRadioBufferSeconds(75))
        assertEquals(90, allowedRadioBufferSeconds(105))
        repeat(5) {
            assertEquals(60, allowedRadioBufferSeconds(75))
            assertEquals(90, allowedRadioBufferSeconds(105))
        }
    }

    @Test
    fun negativeValuesClampToTheShortestDuration() {
        assertEquals(15, allowedRadioBufferSeconds(-1))
        assertEquals(15, allowedRadioBufferSeconds(-10_000))
        assertEquals(15, allowedRadioBufferSeconds(Int.MIN_VALUE))
    }

    @Test
    fun hugeValuesClampToTheLongestDuration() {
        assertEquals(120, allowedRadioBufferSeconds(1_000_000))
        assertEquals(120, allowedRadioBufferSeconds(Int.MAX_VALUE))
    }

    @Test
    fun normalisationIsIdempotent() {
        (-10..140).forEach { value ->
            val once = allowedRadioBufferSeconds(value)
            assertEquals(once, allowedRadioBufferSeconds(once))
        }
    }

    @Test
    fun retryCountScalesWithTheAllowedBuffer() {
        assertEquals(15, radioRetryCount(15))
        assertEquals(18, radioRetryCount(30))
        assertEquals(21, radioRetryCount(45))
        assertEquals(24, radioRetryCount(60))
        assertEquals(30, radioRetryCount(90))
        assertEquals(36, radioRetryCount(120))
    }

    @Test
    fun retryCountNormalisesAndStaysWithinBudget() {
        assertEquals(15, radioRetryCount(0))
        assertEquals(15, radioRetryCount(-1))
        assertEquals(15, radioRetryCount(22))
        assertEquals(18, radioRetryCount(23))
        assertEquals(36, radioRetryCount(Int.MAX_VALUE))
        (-1000..1000).forEach { value ->
            assertTrue(radioRetryCount(value) in 12..36)
        }
    }

    @Test
    fun permanentStatusesAre4xxExceptTimeoutEarlyAndRateLimit() {
        listOf(400, 401, 403, 404, 410, 451, 499).forEach { code ->
            assertTrue("status $code should be permanent", isPermanentRadioHttpStatus(code))
        }
        listOf(408, 425, 429).forEach { code ->
            assertFalse("status $code should be retried", isPermanentRadioHttpStatus(code))
        }
    }

    @Test
    fun non4xxStatusesAreNotPermanent() {
        listOf(-1, 0, 200, 204, 301, 302, 399, 500, 502, 503, 504).forEach { code ->
            assertFalse("status $code should not be permanent", isPermanentRadioHttpStatus(code))
        }
    }
}
