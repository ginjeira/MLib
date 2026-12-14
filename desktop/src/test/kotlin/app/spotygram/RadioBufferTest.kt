package app.spotygram

import org.junit.Assert.assertEquals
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
    fun radioRetriesAreUnbounded() {
        assertEquals(Int.MAX_VALUE, RADIO_MINIMUM_RETRY_COUNT)
    }

    @Test
    fun radioLoadRetryDelayBacksOffAndCaps() {
        assertEquals(1_000L, radioLoadRetryDelayMs(1))
        assertEquals(2_000L, radioLoadRetryDelayMs(2))
        assertEquals(4_000L, radioLoadRetryDelayMs(3))
        assertEquals(5_000L, radioLoadRetryDelayMs(4))
        assertEquals(5_000L, radioLoadRetryDelayMs(5))
        assertEquals(5_000L, radioLoadRetryDelayMs(1_000))
        assertEquals(5_000L, radioLoadRetryDelayMs(Int.MAX_VALUE))
    }

    @Test
    fun radioLoadRetryDelayIsPositiveMonotonicAndBounded() {
        var previous = 0L
        (-10..1_000).forEach { attempt ->
            val delay = radioLoadRetryDelayMs(attempt)
            assertTrue("delay for $attempt must be > 0", delay > 0L)
            assertTrue("delay for $attempt must be <= 5000", delay <= 5_000L)
            assertTrue("delay must not decrease at $attempt", delay >= previous)
            previous = delay
        }
        assertEquals(1_000L, radioLoadRetryDelayMs(0))
        assertEquals(1_000L, radioLoadRetryDelayMs(-10))
        assertEquals(1_000L, radioLoadRetryDelayMs(Int.MIN_VALUE))
    }

    @Test
    fun radioReconnectDelayBacksOffAndCaps() {
        assertEquals(1_000L, radioReconnectDelayMs(1))
        assertEquals(2_000L, radioReconnectDelayMs(2))
        assertEquals(4_000L, radioReconnectDelayMs(3))
        assertEquals(8_000L, radioReconnectDelayMs(4))
        assertEquals(15_000L, radioReconnectDelayMs(5))
        assertEquals(15_000L, radioReconnectDelayMs(100))
        assertEquals(15_000L, radioReconnectDelayMs(Int.MAX_VALUE))
    }

    @Test
    fun radioReconnectDelayHandlesInvalidAttemptsAndStaysBounded() {
        assertEquals(1_000L, radioReconnectDelayMs(0))
        assertEquals(1_000L, radioReconnectDelayMs(-5))
        assertEquals(1_000L, radioReconnectDelayMs(Int.MIN_VALUE))
        var previous = 0L
        (-10..1_000).forEach { attempt ->
            val delay = radioReconnectDelayMs(attempt)
            assertTrue("delay for $attempt must be > 0", delay > 0L)
            assertTrue("delay for $attempt must be <= 15000", delay <= 15_000L)
            assertTrue("delay must not decrease at $attempt", delay >= previous)
            previous = delay
        }
    }
}
