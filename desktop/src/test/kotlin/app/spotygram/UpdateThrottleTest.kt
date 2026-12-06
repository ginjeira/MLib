package app.spotygram

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateThrottleTest {
    private val now = 1_000_000_000_000L

    @Test
    fun automaticCheckRunsWhenNoPreviousAttemptExists() {
        assertTrue(updateCheckGate(false, true, now, 0, 0, 0).allowed)
    }

    @Test
    fun automaticCheckIsThrottledFor24HoursAfterSuccess() {
        val lastSuccess = now - 23L * 60 * 60 * 1000
        assertFalse(updateCheckGate(false, true, now, lastSuccess, 0, 0).allowed)
        assertTrue(
            updateCheckGate(
                false,
                true,
                now,
                now - UPDATE_SUCCESS_INTERVAL_MILLIS,
                0,
                0,
            ).allowed,
        )
    }

    @Test
    fun manualCheckBypassesTheDailySuccessThrottle() {
        val lastSuccess = now - 60_000
        assertTrue(updateCheckGate(true, true, now, lastSuccess, 0, 0).allowed)
    }

    @Test
    fun automaticCheckBacksOffAfterFailureButManualCheckDoesNot() {
        val lastFailure = now - 5 * 60 * 1000
        assertFalse(updateCheckGate(false, true, now, 0, lastFailure, 0).allowed)
        assertTrue(updateCheckGate(false, true, now, 0, now - UPDATE_FAILURE_BACKOFF_MILLIS, 0).allowed)
        assertTrue(updateCheckGate(true, true, now, 0, lastFailure, 0).allowed)
    }

    @Test
    fun retryAfterIsRespectedEvenForManualChecks() {
        val retryAfter = now + 60_000
        val automatic = updateCheckGate(false, true, now, 0, 0, retryAfter)
        assertFalse(automatic.allowed)
        assertFalse(automatic.rateLimited)
        val manual = updateCheckGate(true, true, now, 0, 0, retryAfter)
        assertFalse(manual.allowed)
        assertTrue(manual.rateLimited)
    }

    @Test
    fun disabledAutomaticChecksDoNotRunUnlessManual() {
        assertFalse(updateCheckGate(false, false, now, 0, 0, 0).allowed)
        assertTrue(updateCheckGate(true, false, now, 0, 0, 0).allowed)
    }
}
