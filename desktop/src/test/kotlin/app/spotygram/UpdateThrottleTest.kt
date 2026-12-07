package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateThrottleTest {
    private val now = 1_000_000_000_000L

    @Test
    fun periodicForegroundIntervalIsFifteenMinutes() {
        assertEquals(15L * 60 * 1000, UPDATE_PERIODIC_INTERVAL_MILLIS)
    }

    @Test
    fun automaticCheckRunsWhenNoPreviousAttemptExists() {
        val gate = updateCheckGate(false, true, now, 0, 0)
        assertTrue(gate.allowed)
    }

    @Test
    fun automaticCheckRunsEvenAfterARecentSuccess() {
        // The success window was removed: every foreground open must detect new releases even
        // when the previous check succeeded seconds ago.
        assertTrue(updateCheckGate(false, true, now, 0, 0).allowed)
    }

    @Test
    fun manualCheckBypassesTheFailureBackoff() {
        val lastFailure = now - 60_000
        val gate = updateCheckGate(true, true, now, lastFailure, 0)
        assertTrue(gate.allowed)
    }

    @Test
    fun automaticCheckBacksOffAfterFailureButManualCheckDoesNot() {
        val lastFailure = now - 5 * 60 * 1000
        assertFalse(updateCheckGate(false, true, now, lastFailure, 0).allowed)
        assertTrue(updateCheckGate(false, true, now, now - UPDATE_FAILURE_BACKOFF_MILLIS, 0).allowed)
        assertTrue(updateCheckGate(true, true, now, lastFailure, 0).allowed)
    }

    @Test
    fun retryAfterIsRespectedEvenForManualChecks() {
        val retryAfter = now + 60_000
        val automatic = updateCheckGate(false, true, now, 0, retryAfter)
        assertFalse(automatic.allowed)
        assertFalse(automatic.rateLimited)
        val manual = updateCheckGate(true, true, now, 0, retryAfter)
        assertFalse(manual.allowed)
        assertTrue(manual.rateLimited)
    }

    @Test
    fun disabledAutomaticChecksDoNotRunUnlessManual() {
        assertFalse(updateCheckGate(false, false, now, 0, 0).allowed)
        assertTrue(updateCheckGate(true, false, now, 0, 0).allowed)
    }

    @Test
    fun automaticUpdateNotifiesOnlyOncePerVersion() {
        assertTrue(shouldNotifyAutomaticUpdate(false, "0.1.50", "", ""))
        assertFalse(shouldNotifyAutomaticUpdate(false, "0.1.50", "", "0.1.50"))
        assertFalse(shouldNotifyAutomaticUpdate(false, "0.1.50", "0.1.50", ""))
        assertFalse(shouldNotifyAutomaticUpdate(false, "", "", ""))
        assertFalse(shouldNotifyAutomaticUpdate(true, "0.1.50", "", ""))
        assertTrue(shouldNotifyAutomaticUpdate(false, "0.1.51", "0.1.50", "0.1.50"))
    }

    @Test
    fun lastCheckedAgeNeverShowsForMissingTimestamp() {
        assertEquals(LastCheckedAge.Never, lastCheckedAge(0, now))
        assertEquals(LastCheckedAge.Never, lastCheckedAge(-1, now))
    }

    @Test
    fun lastCheckedAgeUsesMinutesAfterOneMinute() {
        assertEquals(LastCheckedAge.JustNow, lastCheckedAge(now - 59_000, now))
        assertEquals(LastCheckedAge.Minutes(1L), lastCheckedAge(now - 60_000, now))
        assertEquals(LastCheckedAge.Minutes(14L), lastCheckedAge(now - 14 * 60_000, now))
        assertEquals(LastCheckedAge.JustNow, lastCheckedAge(now + 1_000, now))
    }

    @Test
    fun lastCheckedAgeUsesHoursAndDays() {
        assertEquals(LastCheckedAge.Minutes(59L), lastCheckedAge(now - 59 * 60_000, now))
        assertEquals(LastCheckedAge.Hours(1L), lastCheckedAge(now - 60 * 60_000, now))
        assertEquals(LastCheckedAge.Hours(23L), lastCheckedAge(now - 23 * 3_600_000, now))
        assertEquals(LastCheckedAge.Days(1L), lastCheckedAge(now - 24 * 3_600_000, now))
    }
}
