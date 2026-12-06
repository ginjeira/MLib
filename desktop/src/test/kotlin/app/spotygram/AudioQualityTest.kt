package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioQualityTest {
    @Test
    fun presetKeysRoundTrip() {
        assertEquals(
            EqualizerPreset.entries.size,
            EqualizerPreset.entries.map { it.key }.distinct().size,
        )
        EqualizerPreset.entries.forEach { preset ->
            assertEquals(preset, equalizerPreset(preset.key))
            assertEquals(preset, equalizerPreset("  ${preset.key.uppercase()}  "))
        }
    }

    @Test
    fun unknownPresetFallsBackToOff() {
        assertEquals(EqualizerPreset.OFF, equalizerPreset(""))
        assertEquals(EqualizerPreset.OFF, equalizerPreset("   "))
        assertEquals(EqualizerPreset.OFF, equalizerPreset("loudness"))
        assertEquals(EqualizerPreset.OFF.key, equalizerPreset("nope").key)
    }

    @Test
    fun offHasNoBands() {
        assertTrue(EqualizerPreset.OFF.bands().isEmpty())
    }

    @Test
    fun curvesHaveEightSortedUniqueBands() {
        EqualizerPreset.entries.filter { it != EqualizerPreset.OFF }.forEach { preset ->
            val bands = preset.bands()
            assertEquals("${preset.key} band count", 8, bands.size)
            assertEquals("${preset.key} sorted by hz", bands.sortedBy { it.hz }, bands)
            assertEquals(
                "${preset.key} duplicate hz",
                bands.size,
                bands.map { it.hz }.distinct().size,
            )
        }
    }

    @Test
    fun gainsStayInsideTwelveDecibels() {
        EqualizerPreset.entries.forEach { preset ->
            preset.bands().forEach { band ->
                assertTrue(
                    "${preset.key} ${band.hz}Hz outside ±12 dB: ${band.gainDb}",
                    band.gainDb in -12f..12f,
                )
            }
        }
    }

    @Test
    fun flatCurveIsSilent() {
        assertTrue(EqualizerPreset.FLAT.bands().all { it.gainDb == 0f })
    }
}
