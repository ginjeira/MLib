package app.spotygram

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrueCrossfadeTest {
    private fun assertGain(expected: Float, actual: Float) {
        assertTrue("gain $actual should be near $expected", abs(expected - actual) < 0.01f)
    }

    @Test
    fun preloadsOnlyInsideTheFadeWindow() {
        assertFalse(shouldPreloadNext(remainingMediaMs = 10_000, speed = 1f, fadeMs = 3_000, marginMs = 1_500))
        assertTrue(shouldPreloadNext(remainingMediaMs = 4_000, speed = 1f, fadeMs = 3_000, marginMs = 1_500))
        assertTrue(shouldPreloadNext(remainingMediaMs = 3_000, speed = 1f, fadeMs = 3_000, marginMs = 1_500))
        assertFalse(shouldPreloadNext(remainingMediaMs = 4_000, speed = 1f, fadeMs = 0, marginMs = 1_500))
    }

    @Test
    fun preloadUsesPlaybackSpeed() {
        // 6 s of media at 2x is 3 s of wall time, inside a 3 s fade + 1.5 s margin.
        assertTrue(shouldPreloadNext(remainingMediaMs = 6_000, speed = 2f, fadeMs = 3_000, marginMs = 1_500))
        assertFalse(shouldPreloadNext(remainingMediaMs = 12_000, speed = 2f, fadeMs = 3_000, marginMs = 1_500))
    }

    @Test
    fun missingNextNeverStartsACrossfade() {
        val machine = TrueCrossfadeMachine()
        assertFalse(machine.begin(0, 1_000, Player.REPEAT_MODE_OFF, hasNext = false, incomingReady = true))
        assertEquals(CrossfadePhase.IDLE, machine.phase)
        assertEquals(CrossfadePhase.IDLE, machine.tick(500).phase)
    }

    @Test
    fun incomingEngineMustBeReady() {
        val machine = TrueCrossfadeMachine()
        assertFalse(machine.begin(0, 1_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = false))
        assertEquals(CrossfadePhase.PREROLL, machine.phase)
        assertTrue(machine.begin(0, 1_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = true))
        assertEquals(CrossfadePhase.CROSSFADING, machine.phase)
    }

    @Test
    fun repeatOneDisablesOverlap() {
        val machine = TrueCrossfadeMachine()
        assertFalse(machine.begin(0, 1_000, Player.REPEAT_MODE_ONE, hasNext = true, incomingReady = true))
        assertFalse(machine.phase == CrossfadePhase.CROSSFADING)
    }

    @Test
    fun equalPowerRampReachesHandoffExactlyOnce() {
        val machine = TrueCrossfadeMachine()
        assertTrue(machine.begin(1_000, 1_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = true))

        val start = machine.tick(1_000)
        assertEquals(CrossfadePhase.CROSSFADING, start.phase)
        assertGain(1f, start.gains.outgoing)
        assertGain(0f, start.gains.incoming)

        val middle = machine.tick(1_500)
        assertEquals(CrossfadePhase.CROSSFADING, middle.phase)
        assertGain(0.7071f, middle.gains.outgoing)
        assertGain(0.7071f, middle.gains.incoming)

        val end = machine.tick(2_000)
        assertEquals(CrossfadePhase.HANDOFF, end.phase)
        assertTrue(end.handoff)
        assertGain(0f, end.gains.outgoing)
        assertGain(1f, end.gains.incoming)

        val again = machine.tick(2_500)
        assertEquals(CrossfadePhase.HANDOFF, again.phase)
        assertGain(1f, again.gains.incoming)

        machine.completeHandoff()
        assertEquals(CrossfadePhase.IDLE, machine.phase)
    }

    @Test
    fun cancellationRestoresTheOutgoingEngine() {
        val machine = TrueCrossfadeMachine()
        assertTrue(machine.begin(0, 2_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = true))
        machine.tick(1_000)
        machine.cancel()
        assertEquals(CrossfadePhase.CANCELLED, machine.phase)
        val tick = machine.tick(1_500)
        assertEquals(CrossfadePhase.CANCELLED, tick.phase)
        assertGain(1f, tick.gains.outgoing)
        assertGain(0f, tick.gains.incoming)
        machine.reset()
        assertEquals(CrossfadePhase.IDLE, machine.phase)
    }

    @Test
    fun cancellationDuringHandoffCollapsesToIdle() {
        val machine = TrueCrossfadeMachine()
        assertTrue(machine.begin(1_000, 1_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = true))
        val handoff = machine.tick(2_000)
        assertEquals(CrossfadePhase.HANDOFF, handoff.phase)
        assertGain(0f, handoff.gains.outgoing)
        assertGain(1f, handoff.gains.incoming)

        machine.cancel()
        assertEquals(CrossfadePhase.IDLE, machine.phase)
        assertEquals(0L, machine.fadeMs)
        val after = machine.tick(2_500)
        assertEquals(CrossfadePhase.IDLE, after.phase)
        assertGain(1f, after.gains.outgoing)
        assertGain(0f, after.gains.incoming)
    }

    @Test
    fun shortTracksNeverFadeLongerThanTheTimeLeft() {
        assertEquals(500, trueCrossfadeFadeMs(3_000, 2_500, 6_000, 1f))
        assertEquals(0, trueCrossfadeFadeMs(3_000, 3_000, 6_000, 1f))
        assertEquals(6_000, trueCrossfadeFadeMs(30_000, 1_000, 6_000, 1f))
        assertEquals(0, trueCrossfadeFadeMs(30_000, 1_000, 0, 1f))
    }

    @Test
    fun speedShortensTheAvailableFadeWindow() {
        assertEquals(5_000, trueCrossfadeFadeMs(10_000, 0, 6_000, 2f))
        assertEquals(10_000 / 4, trueCrossfadeFadeMs(10_000, 0, 12_000, 4f))
        assertEquals(6_000, trueCrossfadeFadeMs(60_000, 0, 6_000, 2f))
    }

    @Test
    fun zeroAndInvalidSpeedFallBackToUnity() {
        assertEquals(3_000, trueCrossfadeFadeMs(10_000, 0, 3_000, 0f))
        assertEquals(3_000, trueCrossfadeFadeMs(10_000, 0, 3_000, Float.NaN))
    }

    @Test
    fun prerolledPhaseIsObservableBeforeTheFade() {
        val machine = TrueCrossfadeMachine()
        machine.markPrerolled()
        assertEquals(CrossfadePhase.PREROLL, machine.phase)
        val tick = machine.tick(0)
        assertEquals(CrossfadePhase.PREROLL, tick.phase)
        assertGain(1f, tick.gains.outgoing)
    }
}
