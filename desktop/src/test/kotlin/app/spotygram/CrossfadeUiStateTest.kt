package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeUiStateTest {
    @Test
    fun idleStateHasNoSurfaceOrBadge() {
        val state = CrossfadeUiState.IDLE
        assertFalse(state.active)
        assertFalse(state.visible)
        assertEquals(CrossfadeMode.OFF, state.displayMode())
        assertEquals(CrossfadeBadge.NONE, state.badge())
        assertEquals(0, crossfadeCountdownSeconds(state))
    }

    @Test
    fun effectiveModeDistinguishesFadeCrossfadeAndFallback() {
        assertEquals(CrossfadeMode.OFF, effectiveCrossfadeMode(0, trueCrossfade = true, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.OFF, effectiveCrossfadeMode(-4, trueCrossfade = false, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.FADE, effectiveCrossfadeMode(4, trueCrossfade = false, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.FADE, effectiveCrossfadeMode(4, trueCrossfade = false, supportsTrueCrossfade = false))
        assertEquals(CrossfadeMode.CROSSFADE, effectiveCrossfadeMode(4, trueCrossfade = true, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.FALLBACK, effectiveCrossfadeMode(4, trueCrossfade = true, supportsTrueCrossfade = false))
        // Normalises to an allowed duration before deciding.
        assertEquals(CrossfadeMode.FADE, effectiveCrossfadeMode(3, trueCrossfade = false, supportsTrueCrossfade = false))
    }

    @Test
    fun displayModeFollowsThePublishedSnapshot() {
        val simple = CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING, progress = 0.5f)
        assertEquals(CrossfadeMode.FADE, simple.displayMode())
        assertEquals(CrossfadeBadge.FADE, simple.badge())

        val overlap = simple.copy(trueCrossfade = true, fallback = false)
        assertEquals(CrossfadeMode.CROSSFADE, overlap.displayMode())
        assertEquals(CrossfadeBadge.XF, overlap.badge())

        val fallback = simple.copy(trueCrossfade = true, fallback = true)
        assertEquals(CrossfadeMode.FALLBACK, fallback.displayMode())
        assertEquals(CrossfadeBadge.FADE, fallback.badge())

        assertFalse(simple.copy(active = false).visible)
        assertTrue(overlap.copy(phase = CrossfadePhase.PREROLL).visible)
    }

    @Test
    fun progressAndGainsAreClampedAndSafe() {
        assertEquals(0f, clampCrossfadeProgress(-1f), 0f)
        assertEquals(1f, clampCrossfadeProgress(2f), 0f)
        assertEquals(0f, clampCrossfadeProgress(Float.NaN), 0f)
        assertEquals(0f, clampCrossfadeGain(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, clampCrossfadeGain(Float.NaN), 0f)

        val state =
            CrossfadeUiState(
                active = true,
                progress = 3f,
                outgoingGain = -2f,
                incomingGain = 7f,
            )
        assertEquals(1f, state.safeProgress, 0f)
        assertEquals(0f, state.safeOutgoingGain, 0f)
        assertEquals(1f, state.safeIncomingGain, 0f)
    }

    @Test
    fun simpleFadeNeverOverlapsTheEngines() {
        val start = simpleFadeGains(0f, incoming = false)
        assertEquals(1f, start.outgoing, 0f)
        assertEquals(0f, start.incoming, 0f)

        val endOut = simpleFadeGains(1f, incoming = false)
        assertEquals(0f, endOut.outgoing, 0f)
        assertEquals(0f, endOut.incoming, 0f)

        val startIn = simpleFadeGains(0f, incoming = true)
        assertEquals(0f, startIn.outgoing, 0f)
        assertEquals(0f, startIn.incoming, 0f)

        val endIn = simpleFadeGains(1f, incoming = true)
        assertEquals(0f, endIn.outgoing, 0f)
        assertEquals(1f, endIn.incoming, 0f)
    }

    @Test
    fun clockDerivedProgressAndCountdownAreHonest() {
        val state =
            CrossfadeUiState(
                active = true,
                phase = CrossfadePhase.CROSSFADING,
                progress = 0.1f,
                fadeMs = 4_000,
                startedAtMs = 1_000,
            )
        assertEquals(0.5f, crossfadeProgressAt(state, 3_000), 0.0001f)
        assertEquals(0.1f, crossfadeProgressAt(state, 500), 0.0001f)
        assertEquals(1f, crossfadeProgressAt(state, 9_000), 0.0001f)
        assertEquals(2_000L, crossfadeRemainingMs(state, 3_000))
        assertEquals(2, crossfadeCountdownSeconds(state, 3_000))
        assertEquals(0, crossfadeCountdownSeconds(state.copy(phase = CrossfadePhase.HANDOFF), 3_000))
        assertEquals(0, crossfadeCountdownSeconds(state.copy(fadeMs = 0), 3_000))
        assertEquals(3_000L, crossfadeRemainingMs(state.copy(startedAtMs = 0, progress = 0.25f)))
        assertEquals(50, crossfadePercent(state.copy(progress = 0.5f)))
    }

    @Test
    fun metadataModeFollowsTheActualTransition() {
        assertEquals(CrossfadeMetadataMode.NONE, crossfadeMetadataMode(active = false, fallback = false))
        assertEquals(CrossfadeMetadataMode.NONE, crossfadeMetadataMode(active = false, fallback = true))
        assertEquals(CrossfadeMetadataMode.CROSSFADE, crossfadeMetadataMode(active = true, fallback = false))
        assertEquals(CrossfadeMetadataMode.FADE, crossfadeMetadataMode(active = true, fallback = true))
        assertNull(CrossfadeMetadataMode.NONE.labelRes())
        assertNull(CrossfadeMetadataMode.NONE.badgeRes())
        assertEquals(R.string.crossfade_metadata_crossfade, CrossfadeMetadataMode.CROSSFADE.labelRes())
        assertEquals(R.string.crossfade_metadata_fade, CrossfadeMetadataMode.FADE.labelRes())
        assertEquals(R.string.crossfade_badge_xf, CrossfadeMetadataMode.CROSSFADE.badgeRes())
        assertEquals(R.string.crossfade_badge_fade, CrossfadeMetadataMode.FADE.badgeRes())
    }

    @Test
    fun labelsSelectModeAndBadgeResources() {
        assertEquals(R.string.crossfade_off, crossfadeModeLabel(CrossfadeMode.OFF))
        assertEquals(R.string.crossfade_mode_fade, crossfadeModeLabel(CrossfadeMode.FADE))
        assertEquals(R.string.crossfade_mode_crossfade, crossfadeModeLabel(CrossfadeMode.CROSSFADE))
        assertEquals(R.string.crossfade_mode_fallback, crossfadeModeLabel(CrossfadeMode.FALLBACK))
        assertEquals(R.string.crossfade_badge_xf, crossfadeBadgeLabel(CrossfadeBadge.XF))
        assertEquals(R.string.crossfade_badge_fade, crossfadeBadgeLabel(CrossfadeBadge.FADE))
    }
}
