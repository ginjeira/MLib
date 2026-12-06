package app.spotygram

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopUpdaterTest {
    @Test
    fun newerVersionsReplaceTheInstallation() {
        assertTrue(isStrictlyNewer("0.1.43", "0.1.42"))
        assertTrue(isStrictlyNewer("0.2.0", "0.1.99"))
        assertTrue(isStrictlyNewer("1.0.0", "0.99.99"))
        assertTrue(isStrictlyNewer("0.1.10", "0.1.9"))
    }

    @Test
    fun equalAndOlderVersionsAreRejected() {
        assertFalse(isStrictlyNewer("0.1.42", "0.1.42"))
        assertFalse(isStrictlyNewer("0.1.41", "0.1.42"))
        assertFalse(isStrictlyNewer("0.0.99", "0.1.0"))
        assertTrue(isStrictlyNewer("0.10.0", "0.9.0"))
    }

    @Test
    fun malformedVersionsAreRejected() {
        assertFalse(isStrictlyNewer("", "0.1.42"))
        assertFalse(isStrictlyNewer("1.2", "0.1.42"))
        assertFalse(isStrictlyNewer("v1.2.3", "0.1.42"))
        assertFalse(isStrictlyNewer("1.2.3.4", "0.1.42"))
        assertFalse(isStrictlyNewer("1.2.3", "not-a-version"))
    }
}
