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
    fun mixCurveHasExactEndpointsAndClampsInvalidProgress() {
        val start = mixGains(0f)
        assertEquals(1f, start.outgoing, 0.0001f)
        assertEquals(0f, start.incoming, 0.0001f)
        val end = mixGains(1f)
        assertEquals(0f, end.outgoing, 0.0001f)
        assertEquals(1f, end.incoming, 0.0001f)
        assertEquals(start, mixGains(-1f))
        assertEquals(start, mixGains(Float.NaN))
        assertEquals(start, mixGains(Float.NEGATIVE_INFINITY))
        assertEquals(end, mixGains(2f))
        // Non-finite progress follows equalPowerGains' convention and remains safe.
        assertEquals(start, mixGains(Float.POSITIVE_INFINITY))
    }

    @Test
    fun mixCurveHoldsMidpointPlateauWithoutVolumeDip() {
        val mid = mixGains(0.5f)
        assertTrue("outgoing plateau ${mid.outgoing}", mid.outgoing >= 0.8f)
        assertTrue("incoming plateau ${mid.incoming}", mid.incoming >= 0.8f)
        assertTrue("headroom trim ${mid.outgoing}", mid.outgoing < 1f)
        assertTrue("headroom trim ${mid.incoming}", mid.incoming < 1f)
        // Far above the equal-power 0.707 midpoint, so there is no perceived dip.
        assertTrue(mid.outgoing > 0.7071f && mid.incoming > 0.7071f)
        assertGain(mixGains(0.4f).outgoing, mid.outgoing)
        assertGain(mixGains(0.6f).incoming, mid.incoming)
    }

    @Test
    fun mixCurveIsContinuousMonotonicAndFreeOfJumps() {
        var previous = mixGains(0f)
        for (step in 1..1000) {
            val g = mixGains(step / 1000f)
            assertTrue(g.outgoing.isFinite() && g.incoming.isFinite())
            assertTrue(g.outgoing in 0f..1f && g.incoming in 0f..1f)
            assertTrue("outgoing must not rise", g.outgoing <= previous.outgoing + 0.0001f)
            assertTrue("incoming must not fall", g.incoming >= previous.incoming - 0.0001f)
            assertTrue("outgoing jump", abs(g.outgoing - previous.outgoing) < 0.02f)
            assertTrue("incoming jump", abs(g.incoming - previous.incoming) < 0.02f)
            previous = g
        }
    }

    @Test
    fun mixCurveReachesNearFullIncomingEarlyAndKeepsOutgoingLate() {
        val early = mixGains(0.35f)
        assertGain(0.85f, early.incoming)
        val late = mixGains(0.64f)
        assertGain(0.85f, late.outgoing)
        assertTrue(mixGains(0.2f).incoming > 0.5f)
        assertTrue(mixGains(0.8f).outgoing > 0.2f)
    }

    @Test
    fun mixMachineUsesStoredCurveAndHandsOffOnce() {
        val machine = TrueCrossfadeMachine()
        assertTrue(
            machine.begin(
                1_000,
                1_000,
                Player.REPEAT_MODE_OFF,
                hasNext = true,
                incomingReady = true,
                curve = CrossfadeCurve.MIX,
            )
        )
        assertEquals(CrossfadeCurve.MIX, machine.curve)
        val middle = machine.tick(1_500)
        assertGain(0.85f, middle.gains.outgoing)
        assertGain(0.85f, middle.gains.incoming)
        val handoff = machine.tick(2_000)
        assertEquals(CrossfadePhase.HANDOFF, handoff.phase)
        assertTrue(handoff.handoff)
        assertEquals(0f, handoff.gains.outgoing, 0.0001f)
        assertEquals(1f, handoff.gains.incoming, 0.0001f)
        assertTrue(machine.tick(2_500).handoff)
        machine.completeHandoff()
        assertEquals(CrossfadePhase.IDLE, machine.phase)
        assertEquals(CrossfadeCurve.EQUAL_POWER, machine.curve)
    }

    @Test
    fun consecutiveEqualPowerAndMixTransitionsDoNotLeakCurve() {
        val machine = TrueCrossfadeMachine()
        assertTrue(machine.begin(0, 1_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = true))
        val equalMid = machine.tick(500)
        assertGain(0.7071f, equalMid.gains.outgoing)
        assertGain(0.7071f, equalMid.gains.incoming)
        machine.tick(1_000)
        machine.completeHandoff()

        assertTrue(
            machine.begin(
                2_000,
                1_000,
                Player.REPEAT_MODE_OFF,
                hasNext = true,
                incomingReady = true,
                curve = CrossfadeCurve.MIX,
            )
        )
        val mixMid = machine.tick(2_500)
        assertGain(0.85f, mixMid.gains.outgoing)
        assertGain(0.85f, mixMid.gains.incoming)
        machine.tick(3_000)
        machine.completeHandoff()

        assertTrue(machine.begin(4_000, 1_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = true))
        assertEquals(CrossfadeCurve.EQUAL_POWER, machine.curve)
        val equalAgain = machine.tick(4_500)
        assertGain(0.7071f, equalAgain.gains.outgoing)
        assertGain(0.7071f, equalAgain.gains.incoming)
    }

    @Test
    fun mixCurveResetsOnCancelResetAndPreroll() {
        val machine = TrueCrossfadeMachine()
        assertTrue(
            machine.begin(
                0,
                2_000,
                Player.REPEAT_MODE_OFF,
                hasNext = true,
                incomingReady = true,
                curve = CrossfadeCurve.MIX,
            )
        )
        machine.cancel()
        assertEquals(CrossfadeCurve.EQUAL_POWER, machine.curve)
        assertTrue(
            machine.begin(
                0,
                2_000,
                Player.REPEAT_MODE_OFF,
                hasNext = true,
                incomingReady = true,
                curve = CrossfadeCurve.MIX,
            )
        )
        machine.reset()
        assertEquals(CrossfadeCurve.EQUAL_POWER, machine.curve)
        assertFalse(
            machine.begin(
                0,
                2_000,
                Player.REPEAT_MODE_OFF,
                hasNext = true,
                incomingReady = false,
                curve = CrossfadeCurve.MIX,
            )
        )
        assertEquals(CrossfadePhase.PREROLL, machine.phase)
        assertEquals(CrossfadeCurve.EQUAL_POWER, machine.curve)
        assertTrue(machine.begin(0, 1_000, Player.REPEAT_MODE_OFF, hasNext = true, incomingReady = true))
        assertEquals(CrossfadeCurve.EQUAL_POWER, machine.curve)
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
