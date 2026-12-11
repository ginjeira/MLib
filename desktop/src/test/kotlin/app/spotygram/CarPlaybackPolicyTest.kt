package app.spotygram

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlaybackPolicyTest {
    private fun shouldResume(
        enabled: Boolean = true,
        carActive: Boolean = true,
        isPlaying: Boolean = false,
        hasQueue: Boolean = true,
        restoring: Boolean = false,
    ) = shouldAutoResumeOnCarConnection(enabled, carActive, isPlaying, hasQueue, restoring)

    @Test
    fun resumesWhenEnabledOnCarWithRestoredQueuePaused() {
        assertTrue(shouldResume())
    }

    @Test
    fun disabledSettingNeverResumes() {
        assertFalse(shouldResume(enabled = false))
    }

    @Test
    fun noCarControllerNeverResumes() {
        assertFalse(shouldResume(carActive = false))
    }

    @Test
    fun alreadyPlayingIsNotInterrupted() {
        assertFalse(shouldResume(isPlaying = true))
    }

    @Test
    fun emptyQueueDoesNotStartPlayback() {
        assertFalse(shouldResume(hasQueue = false))
    }

    @Test
    fun restoreInProgressDoesNotResumeYet() {
        assertFalse(shouldResume(restoring = true))
    }

    @Test
    fun allConditionsMustHold() {
        assertFalse(
            shouldResume(
                enabled = false,
                carActive = false,
                isPlaying = true,
                hasQueue = false,
                restoring = true,
            )
        )
    }
}
