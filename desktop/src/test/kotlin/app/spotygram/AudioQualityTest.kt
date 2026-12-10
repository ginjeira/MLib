package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        EqualizerPreset.entries
            .filter { it != EqualizerPreset.OFF && it != EqualizerPreset.CUSTOM }
            .forEach { preset ->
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

    @Test
    fun resolveOffIsDisabledAndEmpty() {
        val curve = resolveEqualizerCurve(EqualizerPreset.OFF)
        assertFalse(curve.enabled)
        assertTrue(curve.bands.isEmpty())
        assertEquals(0f, curve.preampDb)
    }

    @Test
    fun resolveBuiltInsMatchPresetBands() {
        EqualizerPreset.entries
            .filter { it != EqualizerPreset.OFF && it != EqualizerPreset.CUSTOM }
            .forEach { preset ->
                val curve = resolveEqualizerCurve(preset)
                assertTrue("${preset.key} enabled", curve.enabled)
                assertEquals("${preset.key} bands", preset.bands(), curve.bands)
                assertEquals("${preset.key} preamp", 0f, curve.preampDb)
            }
        val flat = resolveEqualizerCurve(EqualizerPreset.FLAT)
        assertEquals(8, flat.bands.size)
        assertTrue(flat.bands.all { it.gainDb == 0f })
    }

    @Test
    fun resolveCustomUsesFrequenciesAndClamps() {
        val custom =
            CustomEqualizer(
                gainsDb = listOf(0f, 3f, -20f, 13f, 2f, -2f, 7f, -7f),
                preampDb = -3f,
            )
        val curve = resolveEqualizerCurve(EqualizerPreset.CUSTOM, custom)
        assertTrue(curve.enabled)
        assertEquals(EQ_FREQUENCIES, curve.bands.map { it.hz })
        assertEquals(
            listOf(0f, 3f, -12f, 12f, 2f, -2f, 7f, -7f),
            curve.bands.map { it.gainDb },
        )
        assertEquals(-3f, curve.preampDb)
    }

    @Test
    fun resolveCustomWithoutCustomIsFlat() {
        val curve = resolveEqualizerCurve(EqualizerPreset.CUSTOM)
        assertTrue(curve.enabled)
        assertEquals(EQ_FREQUENCIES, curve.bands.map { it.hz })
        assertTrue(curve.bands.all { it.gainDb == 0f })
        assertEquals(0f, curve.preampDb)
    }

    @Test
    fun customNormalizedClampsAndPads() {
        val normalized =
            CustomEqualizer(gainsDb = listOf(20f, -20f), preampDb = 6f).normalized()
        assertEquals(EQ_FREQUENCIES.size, normalized.gainsDb.size)
        assertEquals(EQ_MAX_GAIN_DB, normalized.gainsDb[0])
        assertEquals(EQ_MIN_GAIN_DB, normalized.gainsDb[1])
        assertEquals(0f, normalized.gainsDb[2])
        assertEquals(0f, normalized.preampDb)

        val negative = CustomEqualizer(preampDb = -30f).normalized()
        assertEquals(-12f, negative.preampDb)
    }

    @Test
    fun encodeGainsRoundTrips() {
        val custom = CustomEqualizer(listOf(0f, 3f, -1.5f, 12f, -12f, 1f, 2f, 4f), -3f)
        val encoded = custom.encodeGains()
        assertEquals("0.0,3.0,-1.5,12.0,-12.0,1.0,2.0,4.0", encoded)
        val decoded = decodeCustomEqualizer(encoded, -3f)
        assertEquals(custom.normalized(), decoded)
    }

    @Test
    fun decodeRejectsWrongLengthAndGarbage() {
        assertEquals(
            List(EQ_FREQUENCIES.size) { 0f },
            decodeCustomEqualizer("1,2,3", -1f).gainsDb,
        )
        assertEquals(
            List(EQ_FREQUENCIES.size) { 0f },
            decodeCustomEqualizer("garbage,1,2,3,4,5,6,7", -1f).gainsDb,
        )
        assertEquals(
            List(EQ_FREQUENCIES.size) { 0f },
            decodeCustomEqualizer(null, -1f).gainsDb,
        )
        assertEquals(-1f, decodeCustomEqualizer(null, -1f).preampDb)
    }

    @Test
    fun decodeClampsValuesAndPreamp() {
        val decoded =
            decodeCustomEqualizer("20,-20,0,0,0,0,0,0", 9f)
        assertEquals(EQ_MAX_GAIN_DB, decoded.gainsDb[0])
        assertEquals(EQ_MIN_GAIN_DB, decoded.gainsDb[1])
        assertEquals(0f, decoded.preampDb)

        assertEquals(-12f, decodeCustomEqualizer(null, -40f).preampDb)
    }

    @Test
    fun nearestEqBandUsesFirstMinimum() {
        val bands = resolveEqualizerCurve(EqualizerPreset.FLAT).bands
        assertEquals(120, nearestEqBand(100, bands)?.hz)
        assertEquals(8000, nearestEqBand(7000, bands)?.hz)
        assertEquals(1000, nearestEqBand(1000, bands)?.hz)
        assertNull(nearestEqBand(100, emptyList()))
    }

    @Test
    fun equalizerLevelsUsesNearestBandAndPreamp() {
        val custom =
            CustomEqualizer(
                gainsDb = listOf(0f, 3f, 0f, 0f, 0f, 0f, 0f, -3f),
                preampDb = -0.25f,
            )
        val curve = resolveEqualizerCurve(EqualizerPreset.CUSTOM, custom)
        val levels = equalizerLevels(listOf(100, 7000), curve, -1200, 1200)
        assertEquals(listOf(275, -325), levels)
    }

    @Test
    fun equalizerLevelsClampsToDeviceRange() {
        val custom = CustomEqualizer(gainsDb = List(EQ_FREQUENCIES.size) { 12f })
        val curve = resolveEqualizerCurve(EqualizerPreset.CUSTOM, custom)
        assertEquals(listOf(100, 100), equalizerLevels(listOf(60, 8000), curve, -100, 100))
    }

    @Test
    fun equalizerLevelsNullWhenOffEmptyOrNoDeviceBands() {
        val flat = resolveEqualizerCurve(EqualizerPreset.FLAT)
        assertNull(equalizerLevels(listOf(60), EqualizerCurve.OFF, -100, 100))
        assertNull(
            equalizerLevels(listOf(60), EqualizerCurve(enabled = true, bands = emptyList()), -100, 100)
        )
        assertNull(equalizerLevels(emptyList(), flat, -100, 100))
    }

    @Test
    fun nearestEqBandBreaksTiesByFirstBand() {
        val bands = listOf(EqBand(60, 0f), EqBand(120, 0f))
        assertEquals(60, nearestEqBand(90, bands)?.hz)
    }

    @Test
    fun equalizerLevelsMapsFiveBandDeviceCentres() {
        val custom = CustomEqualizer(gainsDb = listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f))
        val curve = resolveEqualizerCurve(EqualizerPreset.CUSTOM, custom)
        val centers = listOf(60, 240, 1111, 4321, 9000)
        assertEquals(listOf(100, 300, 500, 700, 800), equalizerLevels(centers, curve, -1200, 1200))
    }

    @Test
    fun equalizerLevelsMapsTenBandDeviceCentres() {
        val custom = CustomEqualizer(gainsDb = listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f))
        val curve = resolveEqualizerCurve(EqualizerPreset.CUSTOM, custom)
        val centers = listOf(50, 100, 240, 480, 1000, 2000, 4000, 8000, 12000, 16000)
        assertEquals(
            listOf(100, 200, 300, 400, 500, 600, 700, 800, 800, 800),
            equalizerLevels(centers, curve, -1200, 1200),
        )
    }

    @Test
    fun normalizedSanitizesNonFiniteGainsAndPreamp() {
        val normalized =
            CustomEqualizer(
                gainsDb =
                    listOf(
                        Float.NaN,
                        Float.POSITIVE_INFINITY,
                        1e40f,
                        Float.NEGATIVE_INFINITY,
                        -1e40f,
                        0f,
                        5f,
                        -5f,
                    ),
                preampDb = Float.NaN,
            ).normalized()
        assertTrue(normalized.gainsDb.all { it.isFinite() })
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f, 0f, 5f, -5f), normalized.gainsDb)
        assertEquals(0f, normalized.preampDb)

        assertEquals(0f, CustomEqualizer(preampDb = Float.POSITIVE_INFINITY).normalized().preampDb)
        assertEquals(0f, CustomEqualizer(preampDb = Float.NEGATIVE_INFINITY).normalized().preampDb)
        assertEquals(0f, CustomEqualizer(preampDb = 1e40f).normalized().preampDb)
    }

    @Test
    fun decodeSanitizesNonFiniteValues() {
        val decoded =
            decodeCustomEqualizer("NaN,Infinity,-Infinity,1e40,0,0,0,0", Float.NaN)
        assertEquals(List(EQ_FREQUENCIES.size) { 0f }, decoded.gainsDb)
        assertEquals(0f, decoded.preampDb)

        assertEquals(0f, decodeCustomEqualizer(null, Float.POSITIVE_INFINITY).preampDb)
        assertEquals(0f, decodeCustomEqualizer(null, 1e40f).preampDb)
    }
}
