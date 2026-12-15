package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrossfadeMetadataTest {
    @Test
    fun existingCrossfadeMappingsAreUnchanged() {
        assertEquals(CrossfadeMetadataMode.NONE, crossfadeMetadataMode(active = false))
        assertEquals(CrossfadeMetadataMode.CROSSFADE, crossfadeMetadataMode(active = true))
        assertNull(CrossfadeMetadataMode.NONE.labelRes())
        assertNull(CrossfadeMetadataMode.NONE.badgeRes())
        assertEquals(R.string.crossfade_metadata_crossfade, CrossfadeMetadataMode.CROSSFADE.labelRes())
        assertEquals(R.string.crossfade_badge_xf, CrossfadeMetadataMode.CROSSFADE.badgeRes())
    }

    @Test
    fun mixMetadataUsesDedicatedStrings() {
        val mode = transitionMetadataMode(active = true, kind = CrossfadeTransitionKind.MIX)
        assertEquals(CrossfadeMetadataMode.MIX, mode)
        assertEquals(R.string.crossfade_metadata_mix, mode.labelRes())
        assertEquals(R.string.crossfade_badge_mix, mode.badgeRes())
        assertEquals(
            CrossfadeMetadataMode.NONE,
            transitionMetadataMode(active = false, kind = CrossfadeTransitionKind.MIX),
        )
        assertEquals(
            CrossfadeMetadataMode.CROSSFADE,
            transitionMetadataMode(active = true, kind = CrossfadeTransitionKind.CROSSFADE),
        )
    }
}
