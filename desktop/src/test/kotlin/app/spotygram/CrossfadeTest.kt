package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeTest {
    @Test
    fun zeroAndNegativeDisableTheFeature() {
        assertEquals(0, allowedCrossfadeSeconds(0))
        assertEquals(0, allowedCrossfadeSeconds(-1))
        assertEquals(0, allowedCrossfadeSeconds(Int.MIN_VALUE))
    }

    @Test
    fun allowedValuesPassThrough() {
        ALLOWED_CROSSFADE_SECONDS.forEach { seconds ->
            assertEquals(seconds, allowedCrossfadeSeconds(seconds))
        }
        assertEquals(0, allowedCrossfadeSeconds(0))
    }

    @Test
    fun invalidValuesNormaliseToNearestAllowedDuration() {
        assertEquals(2, allowedCrossfadeSeconds(1))
        assertEquals(2, allowedCrossfadeSeconds(3))
        assertEquals(4, allowedCrossfadeSeconds(5))
        assertEquals(6, allowedCrossfadeSeconds(7))
        assertEquals(8, allowedCrossfadeSeconds(9))
        assertEquals(8, allowedCrossfadeSeconds(10))
        assertEquals(12, allowedCrossfadeSeconds(11))
        assertEquals(12, allowedCrossfadeSeconds(999))
    }

    @Test
    fun normalisationIsIdempotent() {
        (-5..20).forEach { value ->
            val once = allowedCrossfadeSeconds(value)
            assertEquals(once, allowedCrossfadeSeconds(once))
        }
    }

    @Test
    fun fadeFactorHitsEndpointsAndClampsSteps() {
        assertEquals(1f, fadeFactor(0, 10, 1f, 0f), 0.0001f)
        assertEquals(0f, fadeFactor(10, 10, 1f, 0f), 0.0001f)
        assertEquals(1f, fadeFactor(-5, 10, 1f, 0f), 0.0001f)
        assertEquals(0f, fadeFactor(50, 10, 1f, 0f), 0.0001f)
        assertEquals(0.5f, fadeFactor(5, 10, 1f, 0f), 0.0001f)
        assertEquals(0.5f, fadeFactor(5, 10, 0f, 1f), 0.0001f)
    }

    @Test
    fun zeroStepsSnapsToTarget() {
        assertEquals(1f, fadeFactor(0, 0, 0f, 1f), 0.0001f)
        assertEquals(0f, fadeFactor(0, 0, 1f, 0f), 0.0001f)
    }

    @Test
    fun fadeOutIsMonotonicFromOneToZero() {
        val steps = 40
        var previous = 1f
        for (step in 0..steps) {
            val factor = fadeFactor(step, steps, 1f, 0f)
            assertTrue("fade-out went up at step $step", factor <= previous + 0.0001f)
            assertTrue(factor in 0f..1f)
            previous = factor
        }
        assertEquals(1f, fadeFactor(0, steps, 1f, 0f), 0.0001f)
        assertEquals(0f, fadeFactor(steps, steps, 1f, 0f), 0.0001f)
    }

    @Test
    fun fadeInIsMonotonicFromZeroToOne() {
        val steps = 40
        var previous = 0f
        for (step in 0..steps) {
            val factor = fadeFactor(step, steps, 0f, 1f)
            assertTrue("fade-in went down at step $step", factor >= previous - 0.0001f)
            assertTrue(factor in 0f..1f)
            previous = factor
        }
        assertEquals(0f, fadeFactor(0, steps, 0f, 1f), 0.0001f)
        assertEquals(1f, fadeFactor(steps, steps, 0f, 1f), 0.0001f)
    }

    @Test
    fun onlyAutomaticNonRepeatTransitionsFade() {
        val auto = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        assertTrue(shouldFadeTransition(4, Player.REPEAT_MODE_OFF, auto))
        assertTrue(shouldFadeTransition(4, Player.REPEAT_MODE_ALL, auto))
        assertFalse("repeat-one must not fade", shouldFadeTransition(4, Player.REPEAT_MODE_ONE, auto))
        assertFalse("disabled crossfade", shouldFadeTransition(0, Player.REPEAT_MODE_OFF, auto))
        assertFalse(
            "manual seek transition",
            shouldFadeTransition(4, Player.REPEAT_MODE_OFF, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK),
        )
        assertFalse(
            "repeat transition",
            shouldFadeTransition(4, Player.REPEAT_MODE_OFF, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT),
        )
    }

    @Test
    fun fadeOutDelayUsesRemainingTimeAndSpeed() {
        assertEquals(58_000L, fadeOutDelayMs(60_000L, 0L, 1f, 2_000L))
        assertEquals(28_000L, fadeOutDelayMs(60_000L, 30_000L, 1f, 2_000L))
        assertEquals(28_000L, fadeOutDelayMs(60_000L, 0L, 2f, 2_000L))
        assertEquals(58_000L, fadeOutDelayMs(60_000L, 0L, 0f, 2_000L))
        assertTrue(fadeOutDelayMs(60_000L, 59_500L, 1f, 2_000L) < 0L)
        assertTrue(fadeOutDelayMs(60_000L, 120_000L, 1f, 2_000L) < 0L)
    }
}
