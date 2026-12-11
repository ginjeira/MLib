package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LimiterConfigTest {
    @Test
    fun validCeilingBuildsSafeConfig() {
        val config = limiterConfig(-1f)!!
        assertEquals(-1f, config.limitDbtp, 0.0001f)
        assertEquals(-3f, config.thresholdDbtp, 0.0001f)
        assertTrue(config.attackSeconds in 0.001f..0.01f)
        assertTrue(config.releaseSeconds in 0.05f..0.2f)
        assertTrue(config.ratio in 10f..40f)
    }

    @Test
    fun invalidCeilingDoesNotAttach() {
        assertNull(limiterConfig(null))
        assertNull(limiterConfig(Float.NaN))
        assertNull(limiterConfig(Float.POSITIVE_INFINITY))
        assertNull(limiterConfig(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun ceilingIsClampedToSafeRange() {
        val loud = limiterConfig(6f)!!
        assertEquals(0f, loud.limitDbtp, 0.0001f)
        assertEquals(-2f, loud.thresholdDbtp, 0.0001f)

        val quiet = limiterConfig(-20f)!!
        assertEquals(-6f, quiet.limitDbtp, 0.0001f)
        assertEquals(-8f, quiet.thresholdDbtp, 0.0001f)
    }

    @Test
    fun boundariesArePreserved() {
        assertEquals(0f, limiterConfig(0f)!!.limitDbtp, 0.0001f)
        assertEquals(-6f, limiterConfig(-6f)!!.limitDbtp, 0.0001f)
    }

    @Test
    fun thresholdStaysBelowLimit() {
        for (ceiling in listOf(-6f, -3f, -1f, 0f, 5f, -20f)) {
            val config = limiterConfig(ceiling)!!
            assertTrue(config.thresholdDbtp < config.limitDbtp)
        }
    }
}
