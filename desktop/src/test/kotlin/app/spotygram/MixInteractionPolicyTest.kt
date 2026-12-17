package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixInteractionPolicyTest {
    private fun eligible(
        isMusic: Boolean = true,
        isPlaying: Boolean = true,
        hasNext: Boolean = true,
        nextPlayable: Boolean = true,
        repeatOne: Boolean = false,
        supportsOverlap: Boolean = true,
        externalMode: Boolean = false,
        busyEditingOrRestoring: Boolean = false,
    ) = MixEligibility(
        isMusic = isMusic,
        isPlaying = isPlaying,
        hasNext = hasNext,
        nextPlayable = nextPlayable,
        repeatOne = repeatOne,
        supportsOverlap = supportsOverlap,
        externalMode = externalMode,
        busyEditingOrRestoring = busyEditingOrRestoring,
    )

    @Test
    fun manualFadeSecondsUsesConfiguredOrDefaultAndCapsAtTwelve() {
        assertEquals(8, manualMixFadeSeconds(0))
        assertEquals(2, manualMixFadeSeconds(2))
        assertEquals(8, manualMixFadeSeconds(8))
        assertEquals(12, manualMixFadeSeconds(12))
        assertEquals(12, manualMixFadeSeconds(15))
        assertEquals(12, manualMixFadeSeconds(30))
        assertEquals(12, manualMixFadeSeconds(60))
    }

    @Test
    fun manualFadeSecondsNormalizesNegativeAndNearbyValues() {
        assertEquals(8, manualMixFadeSeconds(-1))
        assertEquals(8, manualMixFadeSeconds(Int.MIN_VALUE))
        assertEquals(2, manualMixFadeSeconds(1))
        assertEquals(12, manualMixFadeSeconds(11))
        assertEquals(MANUAL_MIX_MAX_FADE_SECONDS, manualMixFadeSeconds(999))
    }

    @Test
    fun manualFadeMsUsesPolicyAndClampsToRemainingAndSpeed() {
        assertEquals(8_000L, manualMixFadeMs(0, 180_000L, 0L, 1f))
        assertEquals(2_000L, manualMixFadeMs(2, 180_000L, 0L, 1f))
        assertEquals(12_000L, manualMixFadeMs(15, 180_000L, 0L, 1f))
        assertEquals(12_000L, manualMixFadeMs(60, 180_000L, 0L, 1f))
        assertEquals(5_000L, manualMixFadeMs(8, 10_000L, 5_000L, 1f))
        assertEquals(2_500L, manualMixFadeMs(8, 10_000L, 0L, 4f))
        assertEquals(0L, manualMixFadeMs(8, 10_000L, 10_000L, 1f))
        assertEquals(0L, manualMixFadeMs(8, 10_000L, 12_000L, 1f))
        assertEquals(8_000L, manualMixFadeMs(8, 0L, 5_000L, 1f))
    }

    @Test
    fun quickFadeMsUsesManualFallbackAndTwelveSecondCap() {
        assertEquals(8_000L, quickMixFadeMs(0, 180_000L, 0L, 1f))
        assertEquals(8_000L, quickMixFadeMs(-5, 180_000L, 0L, 1f))
        assertEquals(2_000L, quickMixFadeMs(1, 180_000L, 0L, 1f))
        assertEquals(2_000L, quickMixFadeMs(2, 180_000L, 0L, 1f))
        assertEquals(2_000L, quickMixFadeMs(3, 180_000L, 0L, 1f))
        assertEquals(4_000L, quickMixFadeMs(4, 180_000L, 0L, 1f))
        assertEquals(8_000L, quickMixFadeMs(8, 180_000L, 0L, 1f))
        assertEquals(12_000L, quickMixFadeMs(30, 180_000L, 0L, 1f))
    }

    @Test
    fun quickFadeMsClampsToRemainingAndSpeed() {
        assertEquals(2_000L, quickMixFadeMs(4, 10_000L, 8_000L, 1f))
        assertEquals(3_000L, quickMixFadeMs(4, 6_000L, 0L, 2f))
        assertEquals(0L, quickMixFadeMs(4, 10_000L, 10_000L, 1f))
        assertEquals(8_000L, quickMixFadeMs(8, 0L, 1_000L, 1f))
    }

    @Test
    fun mixCurveSelectsMixOnlyForActiveMixQueue() {
        assertEquals(CrossfadeCurve.EQUAL_POWER, mixCurve(false))
        assertEquals(CrossfadeCurve.MIX, mixCurve(true))
    }

    @Test
    fun mixEligibilityRequiresEveryCondition() {
        assertTrue(isMixEligible(eligible()))
        assertFalse(isMixEligible(eligible(isMusic = false)))
        assertFalse(isMixEligible(eligible(isPlaying = false)))
        assertFalse(isMixEligible(eligible(hasNext = false)))
        assertFalse(isMixEligible(eligible(nextPlayable = false)))
        assertFalse(isMixEligible(eligible(repeatOne = true)))
        assertFalse(isMixEligible(eligible(supportsOverlap = false)))
        assertFalse(isMixEligible(eligible(externalMode = true)))
        assertFalse(isMixEligible(eligible(busyEditingOrRestoring = true)))
    }

    @Test
    fun cueEligibilityAllowsPausedMusicButRequiresOtherConditions() {
        assertTrue(isCueEligible(eligible(isPlaying = false)))
        assertTrue(isCueEligible(eligible()))
        assertFalse(isCueEligible(eligible(isMusic = false)))
        assertFalse(isCueEligible(eligible(hasNext = false)))
        assertFalse(isCueEligible(eligible(nextPlayable = false)))
        assertFalse(isCueEligible(eligible(repeatOne = true)))
        assertFalse(isCueEligible(eligible(supportsOverlap = false)))
        assertFalse(isCueEligible(eligible(externalMode = true)))
        assertFalse(isCueEligible(eligible(busyEditingOrRestoring = true)))
    }

    @Test
    fun nextTransportActionMatrix() {
        assertEquals(NextTransportAction.QUICK_MIX, nextTransportAction(0, true))
        assertEquals(NextTransportAction.QUICK_MIX, nextTransportAction(-2, true))
        assertEquals(NextTransportAction.QUICK_MIX, nextTransportAction(8, true))
        assertEquals(NextTransportAction.QUICK_MIX, nextTransportAction(2, true))
        assertEquals(NextTransportAction.NORMAL_SKIP, nextTransportAction(8, false))
        assertEquals(NextTransportAction.NORMAL_SKIP, nextTransportAction(0, false))
        assertTrue(nextQuickMixEnabled(8, true))
        assertTrue(nextQuickMixEnabled(0, true))
        assertFalse(nextQuickMixEnabled(8, false))
    }

    @Test
    fun nextWithMixFallbackUsesMixWhenHandledAndNormalNextWhenIneligible() {
        var mixCalls = 0
        var nextCalls = 0
        assertTrue(
            nextWithMixFallback(
                mixNext = {
                    mixCalls++
                    true
                },
                next = { nextCalls++ },
            )
        )
        assertEquals(1, mixCalls)
        assertEquals(0, nextCalls)

        assertFalse(
            nextWithMixFallback(
                mixNext = {
                    mixCalls++
                    false
                },
                next = { nextCalls++ },
            )
        )
        assertEquals(2, mixCalls)
        assertEquals(1, nextCalls)
    }

    @Test
    fun cueDerivationReportsUnavailableWhenIneligibleAndDropsMetadata() {
        val state =
            PlaybackCueState.derive(
                isMusic = false,
                hasNext = true,
                nextPlayable = true,
                repeatOne = false,
                supportsOverlap = true,
                externalMode = false,
                busyEditingOrRestoring = false,
                nextPrepared = true,
                gainReady = true,
                trueMixPlanAvailable = true,
                nextTrackId = "next-1",
                title = "Title",
                artist = "Artist",
                album = "Album",
                artwork = "https://art.example/art.jpg",
            )
        assertEquals(CueStatus.UNAVAILABLE, state.status)
        assertFalse(state.isReady)
        assertFalse(state.isAvailable)
        assertNull(state.nextTrackId)
        assertNull(state.title)
        assertNull(state.artist)
        assertNull(state.album)
        assertNull(state.artwork)
        assertFalse(state.trueMixPlanAvailable)
    }

    @Test
    fun cueDerivationUnavailableForEachIneligibility() {
        val ineligibleInputs =
            listOf(
                eligible().copy(hasNext = false),
                eligible().copy(nextPlayable = false),
                eligible().copy(repeatOne = true),
                eligible().copy(supportsOverlap = false),
                eligible().copy(externalMode = true),
                eligible().copy(busyEditingOrRestoring = true),
            )
        ineligibleInputs.forEach { input ->
            val state =
                PlaybackCueState.derive(
                    eligibility = input,
                    nextPrepared = true,
                    gainReady = true,
                    trueMixPlanAvailable = true,
                    nextTrackId = "next-1",
                    title = "Title",
                )
            assertEquals(CueStatus.UNAVAILABLE, state.status)
            assertNull(state.nextTrackId)
            assertNull(state.title)
            assertFalse(state.trueMixPlanAvailable)
        }
    }

    @Test
    fun cueDerivationIsPreparingUntilBothEngineAndGainAreReady() {
        val base =
            PlaybackCueState.derive(
                eligibility = eligible(isPlaying = false),
                nextPrepared = true,
                gainReady = false,
                trueMixPlanAvailable = true,
                nextTrackId = "next-1",
                title = "Title",
                artist = "Artist",
                album = "Album",
                artwork = "https://art.example/art.jpg",
            )
        assertEquals(CueStatus.PREPARING, base.status)
        assertFalse(base.isReady)
        assertTrue(base.isAvailable)
        assertEquals("next-1", base.nextTrackId)
        assertEquals("Title", base.title)
        assertEquals("Artist", base.artist)
        assertEquals("Album", base.album)
        assertEquals("https://art.example/art.jpg", base.artwork)
        assertTrue(base.trueMixPlanAvailable)

        val notPrepared =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = false,
                gainReady = true,
            )
        assertEquals(CueStatus.PREPARING, notPrepared.status)
        assertFalse(notPrepared.trueMixPlanAvailable)
    }

    @Test
    fun cueDerivationExposesFailedAndStalledDiagnostics() {
        val failed =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = false,
                gainReady = true,
                nextTrackId = "next-1",
                nextCueDiagnostics =
                    NextCueDiagnostics(
                        issue = NextCueIssue.RETRY_LIMIT,
                        reason = "retry_limit",
                        retryable = true,
                        attempt = 2,
                    ),
            )
        assertEquals(CueStatus.FAILED, failed.status)
        assertTrue(failed.isAvailable)
        assertTrue(failed.isFailed)
        assertTrue(failed.needsRetry)
        assertEquals("retry_limit", failed.reason)
        assertTrue(failed.retryable)
        assertEquals(2, failed.attempt)

        val stalled =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = false,
                gainReady = false,
                nextTrackId = "next-1",
                stalled = true,
                stalledReason = "timeout",
            )
        assertEquals(CueStatus.STALLED, stalled.status)
        assertTrue(stalled.isStalled)
        assertTrue(stalled.needsRetry)
        assertEquals("timeout", stalled.reason)
        assertTrue(stalled.retryable)

        val ready =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = true,
                gainReady = true,
                nextTrackId = "next-1",
                nextCueDiagnostics =
                    NextCueDiagnostics(NextCueIssue.ERROR, "error", true, 1),
            )
        assertEquals(CueStatus.READY, ready.status)
        assertNull(ready.reason)
        assertFalse(ready.retryable)
        assertFalse(ready.needsRetry)
    }

    @Test
    fun mixButtonPolicyShowsPendingFailedAndHiddenStates() {
        val hidden = mixButtonUiState(false, false, PlaybackInteractionState.Idle)
        assertEquals(MixButtonVisual.HIDDEN, hidden.visual)
        assertFalse(hidden.enabled)

        val mix = mixButtonUiState(true, false, PlaybackInteractionState.Idle)
        assertEquals(MixButtonVisual.MIX, mix.visual)
        assertEquals(R.string.mix_next_now, mix.labelRes)
        assertFalse(mix.showSpinner)
        assertTrue(mix.enabled)

        val pending =
            mixButtonUiState(
                true,
                false,
                PlaybackInteractionState.Pending(
                    PlaybackInteractionKind.MANUAL_MIX,
                    "a",
                    "b",
                    10_000L,
                ),
            )
        assertEquals(MixButtonVisual.PREPARING, pending.visual)
        assertEquals(R.string.mix_preparing, pending.labelRes)
        assertTrue(pending.showSpinner)
        assertTrue(pending.enabled)

        val failed =
            mixButtonUiState(
                false,
                false,
                PlaybackInteractionState.Failed(
                    PlaybackInteractionKind.QUICK_MIX_NEXT,
                    "a",
                    "b",
                    "error",
                ),
            )
        assertEquals(MixButtonVisual.FAILED, failed.visual)
        assertEquals(R.string.mix_failed, failed.labelRes)
        assertEquals(R.string.mix_failed_description, failed.descriptionRes)
        assertFalse(failed.showSpinner)
        assertTrue(failed.enabled)

        val finish =
            mixButtonUiState(
                true,
                true,
                PlaybackInteractionState.Running(
                    PlaybackInteractionKind.MANUAL_MIX,
                    "a",
                    "b",
                ),
            )
        assertEquals(MixButtonVisual.FINISH, finish.visual)
        assertEquals(R.string.mix_finish, finish.labelRes)
        assertTrue(finish.enabled)
    }

    @Test
    fun cueDerivationIsReadyWhenPreparedAndGainReady() {
        val state =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = true,
                gainReady = true,
                nextTrackId = "next-1",
                title = "Title",
                artist = "Artist",
                album = "Album",
                artwork = "https://art.example/art.jpg",
            )
        assertEquals(CueStatus.READY, state.status)
        assertTrue(state.isReady)
        assertTrue(state.isAvailable)
        assertEquals("next-1", state.nextTrackId)
        assertFalse(state.trueMixPlanAvailable)
    }

    @Test
    fun cueStateIsReadOnlyAndCarriesOnlyDisplayMetadata() {
        val defaults = PlaybackCueState()
        assertEquals(CueStatus.UNAVAILABLE, defaults.status)
        assertNull(defaults.nextTrackId)
        assertFalse(defaults.trueMixPlanAvailable)
    }

    @Test
    fun cueArtworkSanitizerDropsLocalAndDataUrisButKeepsSafeRemoteUrls() {
        assertNull(sanitizeCueArtwork(null))
        assertNull(sanitizeCueArtwork(""))
        assertNull(sanitizeCueArtwork("/tmp/secret/cover.jpg"))
        assertNull(sanitizeCueArtwork("C:\\Users\\me\\cover.jpg"))
        assertNull(sanitizeCueArtwork("file:///tmp/cover.jpg"))
        assertNull(sanitizeCueArtwork("content://media/external/images/1"))
        assertNull(sanitizeCueArtwork("data:image/png;base64,AAAA"))
        assertNull(sanitizeCueArtwork("https://art.example/" + "a".repeat(5_000)))
        assertEquals(
            "https://art.example/cover.jpg",
            sanitizeCueArtwork("  https://art.example/cover.jpg  "),
        )
        assertEquals(
            "http://art.example/cover.jpg",
            sanitizeCueArtwork("http://art.example/cover.jpg"),
        )
        assertNull(sanitizeCueArtwork("https://user:pass@art.example/cover.jpg"))
        assertNull(sanitizeCueArtwork("https://token@art.example/cover.jpg"))
        assertNull(sanitizeCueArtwork("https://@art.example/cover.jpg"))
        assertNull(sanitizeCueArtwork("https:///cover.jpg"))
        assertEquals(
            "https://art.example/cover.jpg",
            sanitizeCueArtwork("https://art.example/cover.jpg?token=secret"),
        )
        assertEquals(
            "https://art.example/cover.jpg",
            sanitizeCueArtwork("https://art.example/cover.jpg#fragment-token"),
        )
        assertEquals(
            "https://art.example/cover.jpg",
            sanitizeCueArtwork("https://art.example/cover.jpg?token=secret#fragment-token"),
        )
        val state =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = true,
                gainReady = true,
                nextTrackId = "next-1",
                artwork = "/tmp/secret/cover.jpg",
            )
        assertNull(state.artwork)
        val dataState =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = true,
                gainReady = true,
                artwork = "data:image/jpeg;base64,AAAA",
            )
        assertNull(dataState.artwork)
        val safeState =
            PlaybackCueState.derive(
                eligibility = eligible(),
                nextPrepared = true,
                gainReady = true,
                artwork = "https://art.example/cover.jpg",
            )
        assertEquals("https://art.example/cover.jpg", safeState.artwork)
    }
}
