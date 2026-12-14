package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeSchedulingTest {
    @Test
    fun startDelayWaitsUntilTheFadeWindow() {
        assertEquals(85_000L, crossfadeStartDelayMs(200_000L, 100_000L, 1f, 15_000L))
    }

    @Test
    fun positionInsideTheFadeWindowStartsImmediately() {
        assertEquals(0L, crossfadeStartDelayMs(200_000L, 190_000L, 1f, 15_000L))
    }

    @Test
    fun positionExactlyAtTheFadeBoundaryStartsImmediately() {
        assertEquals(0L, crossfadeStartDelayMs(200_000L, 185_000L, 1f, 15_000L))
    }

    @Test
    fun shortTrackStillGetsAShortenedFade() {
        assertEquals(0L, crossfadeStartDelayMs(10_000L, 0L, 1f, 15_000L))
    }

    @Test
    fun endedTrackHasNothingToFade() {
        assertEquals(-1L, crossfadeStartDelayMs(200_000L, 200_000L, 1f, 15_000L))
    }

    @Test
    fun speedConvertsRemainingMediaTimeToWallTime() {
        assertEquals(35_000L, crossfadeStartDelayMs(200_000L, 100_000L, 2f, 15_000L))
    }

    @Test
    fun disabledFadeAndUnknownDurationAreNotFadeable() {
        assertEquals(-1L, crossfadeStartDelayMs(200_000L, 100_000L, 1f, 0L))
        assertEquals(-1L, crossfadeStartDelayMs(0L, 0L, 1f, 15_000L))
    }

    @Test
    fun adaptiveSummaryThatShortensFadeDelaysStartUntilTheNewWindow() {
        val configuredFadeMs = 12_000L
        val outgoing = TrackEnvelopeSummary(tailSilenceMs = 6_000L)
        val fixedFade = adaptiveCrossfadeFadeMs(configuredFadeMs).fadeMs
        val adaptiveFade = adaptiveCrossfadeFadeMs(configuredFadeMs, outgoing = outgoing).fadeMs
        assertEquals(12_000L, fixedFade)
        assertEquals(6_000L, adaptiveFade)

        // At the fixed fallback start the adaptive window still wants to wait.
        val fallbackDelay = crossfadeStartDelayMs(120_000L, 100_000L, 1f, fixedFade)
        assertEquals(8_000L, fallbackDelay)
        val afterFallback = crossfadeStartDelayMs(
            120_000L,
            100_000L + fallbackDelay,
            1f,
            adaptiveFade,
        )
        assertEquals(6_000L, afterFallback)
        assertTrue(afterFallback > 50L)
        // Waiting that extra delay lands on the shortened fade window and starts now.
        assertEquals(
            0L,
            crossfadeStartDelayMs(
                120_000L,
                100_000L + fallbackDelay + afterFallback,
                1f,
                adaptiveFade,
            ),
        )
    }

    @Test
    fun shortenedFadeInsideOldWindowStillWaitsRatherThanEndingEarly() {
        val fixedDelay = crossfadeStartDelayMs(120_000L, 110_000L, 1f, 12_000L)
        assertEquals(0L, fixedDelay)
        val adaptiveDelay = crossfadeStartDelayMs(120_000L, 110_000L, 1f, 6_000L)
        assertEquals(4_000L, adaptiveDelay)
        assertTrue(adaptiveDelay > 0L)
        // The desired start never extends past the track end.
        assertTrue(adaptiveDelay < 120_000L - 110_000L)
    }

    @Test
    fun machineIsNotOverdueWithinItsExpectedDuration() {
        assertFalse(crossfadeMachineOverdue(nowMs = 1_000L, startedAtMs = 0L, fadeMs = 1_000L))
    }

    @Test
    fun machineIsNotOverdueDuringSchedulerJank() {
        assertFalse(crossfadeMachineOverdue(nowMs = 1_500L, startedAtMs = 0L, fadeMs = 1_000L))
    }

    @Test
    fun machineIsOverdueAfterTheStepAllowance() {
        assertTrue(crossfadeMachineOverdue(nowMs = 2_100L, startedAtMs = 0L, fadeMs = 1_000L))
    }

    @Test
    fun machineWithoutAFadeIsNeverOverdue() {
        assertFalse(crossfadeMachineOverdue(nowMs = 10_000L, startedAtMs = 0L, fadeMs = 0L))
    }

    @Test
    fun preloadIsNeededForADifferentOrMissingTarget() {
        val other = NextGainTarget("other", null, ready = true)
        assertTrue(shouldPreloadNextGain("next", other, lookupInFlight = false))
        assertTrue(shouldPreloadNextGain("next", NextGainTarget.NONE, lookupInFlight = false))
        assertTrue(shouldPreloadNextGain("next", NextGainTarget.NONE, lookupInFlight = true))
    }

    @Test
    fun readyTargetForTheSameItemIsNotPreloadedAgain() {
        val ready = NextGainTarget("next", null, ready = true)
        assertFalse(shouldPreloadNextGain("next", ready, lookupInFlight = false))
        assertFalse(shouldPreloadNextGain("next", ready, lookupInFlight = true))
    }

    @Test
    fun unresolvedTargetWithAnInFlightLookupIsNotRetried() {
        val pending = NextGainTarget("next", null, ready = false)
        assertFalse(shouldPreloadNextGain("next", pending, lookupInFlight = true))
    }

    @Test
    fun unresolvedTargetWithoutALookupIsRetried() {
        val pending = NextGainTarget("next", null, ready = false)
        assertTrue(shouldPreloadNextGain("next", pending, lookupInFlight = false))
    }

    @Test
    fun noNextItemNeverPreloads() {
        val pending = NextGainTarget("next", null, ready = false)
        assertFalse(shouldPreloadNextGain(null, pending, lookupInFlight = false))
        assertFalse(shouldPreloadNextGain(null, NextGainTarget.NONE, lookupInFlight = false))
    }
}
