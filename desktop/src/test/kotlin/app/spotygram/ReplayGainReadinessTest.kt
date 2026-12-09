package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayGainReadinessTest {
    @Test
    fun lookupDistinguishesNoTagsFromUnavailablePath() {
        assertTrue(ReplayGainLookup.Ready(null).resolved)
        assertFalse(ReplayGainLookup.NotReady.resolved)
        assertTrue(ReplayGainLookup.Ready(ReplayGainInfo(3f, 0.9f)).resolved)
    }

    @Test
    fun readyWithoutTagsIsAResolvedTarget() {
        val target = NextGainTarget("track", null, ready = true)
        assertTrue(target.resolved)
        assertTrue(target.matches("track"))
        assertFalse(target.matches("other"))
        assertTrue(crossfadeTargetResolved("track", target))
    }

    @Test
    fun unresolvedTargetNeverMatchesEvenWithTheSameId() {
        val target = NextGainTarget("track", null, ready = false)
        assertFalse(target.resolved)
        assertFalse(target.matches("track"))
        assertFalse(crossfadeTargetResolved("track", target))
    }

    @Test
    fun clearedTargetCannotAuthorizeAnOverlap() {
        val target = NextGainTarget.NONE.cleared()
        assertFalse(target.resolved)
        assertFalse(crossfadeTargetResolved(null, target))
        assertFalse(crossfadeTargetResolved("track", target))
    }

    @Test
    fun overlapGateRequiresTheExactNextId() {
        val target = NextGainTarget("next", ReplayGainInfo(-6f, 1f), ready = true)
        assertTrue(crossfadeTargetResolved("next", target))
        assertFalse(crossfadeTargetResolved("stale", target))
        assertFalse(crossfadeTargetResolved(null, target))
    }

    @Test
    fun handoffInvalidationDropsTheResolvedTarget() {
        val resolved = NextGainTarget("next", ReplayGainInfo(2f, 0.8f), ready = true)
        assertTrue(crossfadeTargetResolved("next", resolved))
        val afterHandoff = resolved.cleared()
        assertFalse(afterHandoff.resolved)
        assertFalse(crossfadeTargetResolved("next", afterHandoff))
    }

    @Test
    fun nextTargetCarriesTheResolvedPolicyDecision() {
        val policy = GainTarget(4f, -1f, GainSource.MEASURED, true)
        val target = NextGainTarget("next", null, ready = true, target = policy)
        assertEquals(policy, target.target)
        assertTrue(target.matches("next"))
        assertTrue(crossfadeTargetResolved("next", target))
        assertNull(NextGainTarget.NONE.target)
        assertNull(NextGainTarget.NONE.cleared().target)
    }

    @Test
    fun unresolvedTargetDropsThePolicyDecision() {
        val policy = GainTarget(-6f, -1f, GainSource.REPLAYGAIN, true)
        val unresolved = NextGainTarget("next", null, ready = false, target = policy)
        assertFalse(unresolved.resolved)
        assertFalse(crossfadeTargetResolved("next", unresolved))
    }
}
