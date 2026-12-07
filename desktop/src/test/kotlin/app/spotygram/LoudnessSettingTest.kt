package app.spotygram

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessSettingTest {
    @Test
    fun identicalTargetsDoNotTouchTheEnhancer() {
        val target = loudnessSetting(-7.23f, 0.987f, normalizationEnabled = true, preampDb = 0f)
        assertTrue(loudnessNeedsUpdate(null, target))
        assertFalse(
            loudnessNeedsUpdate(
                target,
                loudnessSetting(-7.23f, 0.987f, normalizationEnabled = true, preampDb = 0f),
            )
        )
    }

    @Test
    fun gainOrNormalizationChangesAreApplied() {
        val target = loudnessSetting(-7.23f, 0.987f, normalizationEnabled = true, preampDb = 0f)
        assertTrue(
            loudnessNeedsUpdate(
                target,
                loudnessSetting(-3f, 0.987f, normalizationEnabled = true, preampDb = 0f),
            )
        )
        assertTrue(
            loudnessNeedsUpdate(
                target,
                loudnessSetting(-7.23f, 0.987f, normalizationEnabled = false, preampDb = 0f),
            )
        )
        assertTrue(
            loudnessNeedsUpdate(
                target,
                loudnessSetting(-7.23f, 0.987f, normalizationEnabled = true, preampDb = 3f),
            )
        )
    }

    @Test
    fun disabledStateIsIdempotent() {
        val off = loudnessSetting(null, null, normalizationEnabled = true, preampDb = 0f)
        assertFalse(off.enabled)
        assertFalse(loudnessNeedsUpdate(off, loudnessSetting(null, null, true, 0f)))
        assertTrue(loudnessNeedsUpdate(off, loudnessSetting(-7f, null, true, 0f)))
    }
}
