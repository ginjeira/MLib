package app.spotygram

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTogglePolicyTest {
    @Test
    fun readyAndBufferingWithPlayWhenReadyPause() {
        assertTrue(shouldPauseOnToggle(true, Player.STATE_READY))
        assertTrue(shouldPauseOnToggle(true, Player.STATE_BUFFERING))
    }

    @Test
    fun suppressedPlayerPauses() {
        assertTrue(shouldPauseOnToggle(true, Player.STATE_READY))
        assertTrue(shouldPauseOnToggle(true, Player.STATE_BUFFERING))
        assertTrue(shouldPauseOnToggle(true, Player.STATE_IDLE))
    }

    @Test
    fun notPlayWhenReadyDoesNotPause() {
        assertFalse(shouldPauseOnToggle(false, Player.STATE_READY))
        assertFalse(shouldPauseOnToggle(false, Player.STATE_BUFFERING))
        assertFalse(shouldPauseOnToggle(false, Player.STATE_ENDED))
        assertFalse(shouldPauseOnToggle(false, Player.STATE_IDLE))
    }

    @Test
    fun endedStaysOnReplayBranch() {
        assertFalse(shouldPauseOnToggle(true, Player.STATE_ENDED))
        assertTrue(shouldPauseOnToggle(true, Player.STATE_IDLE))
    }
}
