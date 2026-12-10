package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvEqualizerTest {
    @Test
    fun offAndEmptyProduceNoFilter() {
        assertEquals("", mpvEqualizerFilter(EqualizerCurve.OFF))
        assertEquals("", mpvEqualizerFilter(EqualizerCurve(enabled = true, bands = emptyList())))
    }

    @Test
    fun bassGraphIsExactAndStable() {
        val graph = mpvEqualizerFilter(resolveEqualizerCurve(EqualizerPreset.BASS))
        assertEquals(
            "lavfi=[" +
                "equalizer=f=60:t=q:w=1:g=10.0," +
                "equalizer=f=120:t=q:w=1:g=8.0," +
                "equalizer=f=250:t=q:w=1:g=5.0," +
                "equalizer=f=500:t=q:w=1:g=2.0," +
                "equalizer=f=1000:t=q:w=1:g=0.0," +
                "equalizer=f=2000:t=q:w=1:g=0.0," +
                "equalizer=f=4000:t=q:w=1:g=0.0," +
                "equalizer=f=8000:t=q:w=1:g=0.0]",
            graph,
        )
    }

    @Test
    fun preampAddsLeadingVolume() {
        val curve =
            EqualizerCurve(
                enabled = true,
                bands = listOf(EqBand(120, 1.5f), EqBand(60, -1f)),
                preampDb = -3f,
            )
        assertEquals(
            "lavfi=[volume=-3.0dB,equalizer=f=60:t=q:w=1:g=-1.0," +
                "equalizer=f=120:t=q:w=1:g=1.5]",
            mpvEqualizerFilter(curve),
        )
    }

    @Test
    fun bandsAreSortedByHz() {
        val curve =
            EqualizerCurve(
                enabled = true,
                bands = listOf(EqBand(8000, 1f), EqBand(60, 2f), EqBand(1000, 3f)),
            )
        val graph = mpvEqualizerFilter(curve)
        assertTrue(graph.indexOf("f=60") < graph.indexOf("f=1000"))
        assertTrue(graph.indexOf("f=1000") < graph.indexOf("f=8000"))
    }

    @Test
    fun zeroPreampHasNoVolumeNode() {
        val curve = EqualizerCurve(enabled = true, bands = listOf(EqBand(60, 1f)), preampDb = 0f)
        assertEquals("lavfi=[equalizer=f=60:t=q:w=1:g=1.0]", mpvEqualizerFilter(curve))
    }

    @Test
    fun disabledWithBandsProducesNoFilter() {
        val curve =
            EqualizerCurve(enabled = false, bands = listOf(EqBand(60, 1f)), preampDb = -3f)
        assertEquals("", mpvEqualizerFilter(curve))
    }

    @Test
    fun emptyBandsWithPreampProducesNoFilter() {
        val curve = EqualizerCurve(enabled = true, bands = emptyList(), preampDb = -3f)
        assertEquals("", mpvEqualizerFilter(curve))
    }
}
