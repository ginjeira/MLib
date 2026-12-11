package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Test

class LoudnessModeMigrationTest {
    @Test
    fun storedReplayGainMigratesToMeasuredWhenSupported() {
        assertEquals(
            LoudnessMode.MEASURED,
            migrateLoudnessMode(LoudnessMode.REPLAYGAIN, normalizeVolume = true, measuredSupported = true),
        )
    }

    @Test
    fun storedReplayGainStaysReplayGainWhenUnsupported() {
        assertEquals(
            LoudnessMode.REPLAYGAIN,
            migrateLoudnessMode(LoudnessMode.REPLAYGAIN, normalizeVolume = true, measuredSupported = false),
        )
    }

    @Test
    fun storedOffAndMeasuredArePreserved() {
        assertEquals(
            LoudnessMode.OFF,
            migrateLoudnessMode(LoudnessMode.OFF, normalizeVolume = true, measuredSupported = true),
        )
        assertEquals(
            LoudnessMode.MEASURED,
            migrateLoudnessMode(LoudnessMode.MEASURED, normalizeVolume = false, measuredSupported = false),
        )
    }

    @Test
    fun missingModeWithNormalizationUsesMeasuredWhenSupported() {
        assertEquals(
            LoudnessMode.MEASURED,
            migrateLoudnessMode(null, normalizeVolume = true, measuredSupported = true),
        )
    }

    @Test
    fun missingModeWithNormalizationUsesReplayGainWhenUnsupported() {
        assertEquals(
            LoudnessMode.REPLAYGAIN,
            migrateLoudnessMode(null, normalizeVolume = true, measuredSupported = false),
        )
    }

    @Test
    fun freshAndroidInstallDefaultsOn() {
        assertEquals(
            true,
            defaultLoudnessEnabled(
                hasStoredMode = false,
                hasLegacyChoice = false,
                measuredSupported = true,
            ),
        )
    }

    @Test
    fun freshAndroidInstallResolvesToMeasured() {
        assertEquals(
            LoudnessMode.MEASURED,
            migrateLoudnessMode(
                stored = null,
                normalizeVolume =
                    defaultLoudnessEnabled(
                        hasStoredMode = false,
                        hasLegacyChoice = false,
                        measuredSupported = true,
                    ),
                measuredSupported = true,
            ),
        )
    }

    @Test
    fun explicitModeDoesNotDefaultOn() {
        assertEquals(
            false,
            defaultLoudnessEnabled(
                hasStoredMode = true,
                hasLegacyChoice = false,
                measuredSupported = true,
            ),
        )
    }

    @Test
    fun explicitLegacyChoiceDoesNotDefaultOn() {
        assertEquals(
            false,
            defaultLoudnessEnabled(
                hasStoredMode = false,
                hasLegacyChoice = true,
                measuredSupported = true,
            ),
        )
    }

    @Test
    fun desktopOrNoMeasuredDoesNotDefaultOn() {
        assertEquals(
            false,
            defaultLoudnessEnabled(
                hasStoredMode = false,
                hasLegacyChoice = false,
                measuredSupported = false,
            ),
        )
    }

    @Test
    fun missingModeWithoutNormalizationIsOff() {
        assertEquals(
            LoudnessMode.OFF,
            migrateLoudnessMode(null, normalizeVolume = false, measuredSupported = true),
        )
    }
}
