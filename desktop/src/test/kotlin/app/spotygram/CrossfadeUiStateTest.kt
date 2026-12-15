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
    fun effectiveModeIsDurationOnly() {
        assertEquals(CrossfadeMode.OFF, effectiveCrossfadeMode(0, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.OFF, effectiveCrossfadeMode(-4, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.CROSSFADE, effectiveCrossfadeMode(4, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.OFF, effectiveCrossfadeMode(4, supportsTrueCrossfade = false))
        // Normalises to an allowed duration before deciding.
        assertEquals(CrossfadeMode.CROSSFADE, effectiveCrossfadeMode(3, supportsTrueCrossfade = true))
        assertEquals(CrossfadeMode.OFF, effectiveCrossfadeMode(3, supportsTrueCrossfade = false))
    }

    @Test
    fun displayModeFollowsThePublishedSnapshot() {
        val overlap = CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING, progress = 0.5f)
        assertEquals(CrossfadeMode.CROSSFADE, overlap.displayMode())
        assertEquals(CrossfadeBadge.XF, overlap.badge())
        assertTrue(overlap.copy(phase = CrossfadePhase.PREROLL).visible)
        assertFalse(overlap.copy(active = false).visible)
        assertEquals(CrossfadeMode.OFF, overlap.copy(active = false).displayMode())
    }

    @Test
    fun compactDurationUsesLiveOverlapThenConfiguredValue() {
        val live = CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING, fadeMs = 4_000)
        assertEquals(4, crossfadeDisplaySeconds(live, configuredSeconds = 8))
        assertEquals(8, crossfadeDisplaySeconds(CrossfadeUiState.IDLE, configuredSeconds = 8))
        assertEquals(0, crossfadeDisplaySeconds(CrossfadeUiState.IDLE, configuredSeconds = 0))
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
    fun mixKindPreservesCrossfadeDefaultsAndMapsMixLabels() {
        assertEquals(CrossfadeTransitionKind.CROSSFADE, CrossfadeUiState.IDLE.kind)
        assertEquals(CrossfadeMode.CROSSFADE, CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING).displayMode())
        val mix =
            CrossfadeUiState(
                active = true,
                phase = CrossfadePhase.CROSSFADING,
                progress = 0.5f,
                kind = CrossfadeTransitionKind.MIX,
            )
        assertEquals(CrossfadeMode.MIX, mix.displayMode())
        assertEquals(CrossfadeBadge.MIX, mix.badge())
        assertEquals(R.string.mix_summary, mix.summaryRes())
        assertEquals(R.string.mix_accessibility, mix.accessibilityRes())
        assertEquals(R.string.crossfade_mode_mix, crossfadeModeLabel(CrossfadeMode.MIX))
        assertEquals(R.string.crossfade_badge_mix, crossfadeBadgeLabel(CrossfadeBadge.MIX))
        assertEquals(CrossfadeMode.OFF, mix.copy(active = false).displayMode())
        assertEquals(CrossfadeBadge.NONE, mix.copy(active = false).badge())
        assertEquals(R.string.crossfade_summary, mix.copy(active = false).summaryRes())

        val crossfade = CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING)
        assertEquals(R.string.crossfade_summary, crossfade.summaryRes())
        assertEquals(R.string.crossfade_accessibility, crossfade.accessibilityRes())
    }

    @Test
    fun metadataModeMappingSelectsMixOnlyForMixKind() {
        assertEquals(CrossfadeMetadataMode.NONE, transitionMetadataMode(active = false, CrossfadeTransitionKind.MIX))
        assertEquals(CrossfadeMetadataMode.CROSSFADE, transitionMetadataMode(active = true, CrossfadeTransitionKind.CROSSFADE))
        assertEquals(CrossfadeMetadataMode.MIX, transitionMetadataMode(active = true, CrossfadeTransitionKind.MIX))
        assertEquals(CrossfadeMetadataMode.MIX, metadataMode(active = true, CrossfadeTransitionKind.MIX))
        assertEquals(CrossfadeMetadataMode.MIX, crossfadeMetadataMode(active = true, CrossfadeTransitionKind.MIX))
        assertEquals(CrossfadeMetadataMode.CROSSFADE, crossfadeMetadataMode(active = true, CrossfadeTransitionKind.CROSSFADE))
    }

    @Test
    fun metadataModeOnlyDescribesATrueOverlap() {
        assertEquals(CrossfadeMetadataMode.NONE, crossfadeMetadataMode(active = false))
        assertEquals(CrossfadeMetadataMode.CROSSFADE, crossfadeMetadataMode(active = true))
        assertNull(CrossfadeMetadataMode.NONE.labelRes())
        assertNull(CrossfadeMetadataMode.NONE.badgeRes())
        assertEquals(R.string.crossfade_metadata_crossfade, CrossfadeMetadataMode.CROSSFADE.labelRes())
        assertEquals(R.string.crossfade_badge_xf, CrossfadeMetadataMode.CROSSFADE.badgeRes())
    }

    @Test
    fun labelsSelectModeAndBadgeResources() {
        assertEquals(R.string.crossfade_off, crossfadeModeLabel(CrossfadeMode.OFF))
        assertEquals(R.string.crossfade_mode_crossfade, crossfadeModeLabel(CrossfadeMode.CROSSFADE))
        assertEquals(R.string.crossfade_badge_xf, crossfadeBadgeLabel(CrossfadeBadge.XF))
        assertEquals(R.string.crossfade_off, crossfadeBadgeLabel(CrossfadeBadge.NONE))
    }
}
