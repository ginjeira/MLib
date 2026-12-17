package app.spotygram

import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Slice 0 baseline-failing regression tests for the P0 mix/crossfade defects in 0.2.6.
 *
 * These tests intentionally exercise the real CrossfadePlayer/SimpleBasePlayer wrapper and
 * fail against unmodified production behavior. They become green only when the deck ownership
 * and atomic commit remediation lands.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@androidx.annotation.OptIn(UnstableApi::class)
class CrossfadePlayerRegressionTest {
    private val fixtures = mutableListOf<Fixture>()

    @After
    fun tearDown() {
        fixtures.forEach { runCatching { it.player.release() } }
        fixtures.clear()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun p0_1_seekNextCommitsAtomicallyWithoutPrematurePlaylistChanged() {
        assertAtomicNextCommit { fixture -> fixture.player.seekToNextMediaItem() }
    }

    @Test
    fun p0_1_hardSkipToNextCommitsAtomicallyWithoutPrematureInvalidation() {
        assertAtomicNextCommit { fixture -> fixture.player.hardSkipToNext() }
    }

    private fun assertAtomicNextCommit(trigger: (Fixture) -> Unit) {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val recorder = fixture.recordPlayerEvents()
        recorder.clear()

        trigger(fixture)
        idle()

        val prematureWhileOutgoingActive =
            recorder.events.filter { event ->
                event.kind != "events" &&
                    event.engineAFocus &&
                    event.engineACurrentMediaId == "A" &&
                    event.playerMediaId == "B"
            }
        assertTrue(
            "P0-1: CrossfadePlayer emitted state/media callbacks for B while engine A was " +
                "still the focused outgoing engine: $prematureWhileOutgoingActive",
            prematureWhileOutgoingActive.isEmpty(),
        )

        val mediaTransitions =
            recorder.events.filter { it.kind == "mediaItemTransition" }
        assertEquals(
            "P0-1: hard Next must publish exactly one atomic SEEK transition for B, not an " +
                "earlier PLAYLIST_CHANGED invalidation",
            listOf("B:SEEK"),
            mediaTransitions.map { "${it.playerMediaId}:${transitionReasonName(it.reason)}" },
        )
        mediaTransitions.forEach { event ->
            assertTrue(
                "P0-1: when B becomes the logical media item, engine B must already own " +
                    "audio focus and engine A must be released from focus: $event",
                event.engineBFocus && !event.engineAFocus,
            )
            assertFalse(
                "P0-1: outgoing engine A must not remain playing at commit: $event",
                event.engineAPlayWhenReady,
            )
        }

        val discontinuityReasons =
            recorder.events
                .filter { it.kind == "positionDiscontinuity" }
                .map { it.reason }
        assertTrue(
            "P0-1: the committed item change must carry a SEEK discontinuity: $discontinuityReasons",
            discontinuityReasons.contains(Player.DISCONTINUITY_REASON_SEEK),
        )
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertEquals(
            "active deck keeps previous+current and appends the queued next for normal advance",
            listOf("A", "B", "C"),
            fixture.engineB.mediaIds,
        )
        assertTrue(fixture.engineB.handlesAudioFocus)
        assertTrue(fixture.engineB.playWhenReady)
        assertFalse(fixture.engineA.handlesAudioFocus)
        assertFalse(fixture.engineA.playWhenReady)
    }

    @Test
    fun p0_2_prepareDuringActiveOverlapDoesNotMuteIncomingOrArmOutgoing() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")

        assertTrue("overlap should start with preloaded B ready", fixture.player.beginCrossfade(2_000L))
        idle()
        assertTrue("incoming engine B should be playing the fade", fixture.engineB.playWhenReady)
        assertEquals(listOf("B"), fixture.engineB.mediaIds)
        assertEquals(listOf("A"), fixture.engineA.mediaIds)

        // Window/prepare maintenance while the overlap is active.
        fixture.player.prepare()
        idle()

        assertTrue(
            "P0-2: prepare/preloadNext during an active overlap cleared playWhenReady on the " +
                "incoming deck (dropout during the fade)",
            fixture.engineB.playWhenReady,
        )
        assertEquals(
            "P0-2: prepare/preloadNext during an active overlap appended the next item to the " +
                "still-outgoing engine A (normal advance armed during fade)",
            listOf("A"),
            fixture.engineA.mediaIds,
        )
        assertEquals(listOf("B"), fixture.engineB.mediaIds)
    }

    @Test
    fun p0_3_retryNextCuePreservesResolvedNextGainTarget() {
        val fixture = fixture()
        fixture.loadQueue("A", "B")

        fixture.player.setGainEnabled(true)
        idleFor(500)
        fixture.player.setNextTrackGain(-3.5f)
        idleFor(500)
        assertEquals(
            "test setup: resolved next target should be active on the inactive engine",
            -3.5f,
            fixture.gainB.gainDb,
            0.05f,
        )

        // A stalled preload (BUFFERING) triggers the user retry reload path.
        fixture.engineB.scriptPlaybackState(Player.STATE_BUFFERING)
        assertTrue("retryNextCue should arm the stalled next cue", fixture.player.retryNextCue())
        idleFor(1_000)

        assertEquals("B", fixture.engineB.currentMediaItem?.mediaId)
        assertEquals(
            "P0-3: retryNextCue/preload reload cleared the resolved next gain target to the " +
                "unknown-track fallback",
            -3.5f,
            fixture.gainB.gainDb,
            0.05f,
        )
    }

    @Test
    fun p0_1_publicCancelCrossfadeKeepsIdleUiNotificationAndNormalAdvance() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idle()
        assertEquals(CrossfadePhase.CROSSFADING, states.last().phase)
        assertEquals(listOf("A"), fixture.engineA.mediaIds)

        fixture.player.cancelCrossfade()
        idle()

        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertFalse(states.last().active)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertTrue(fixture.engineA.playWhenReady)
        assertTrue(fixture.engineA.handlesAudioFocus)
        assertEquals(listOf("A", "B"), fixture.engineA.mediaIds)
        assertFalse(fixture.engineB.playWhenReady)
    }

    @Test
    fun p0_2_prepareDuringPreparedTrueMixDoesNotTouchIncomingDeck() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val plan =
            MixTransitionPlan(
                outgoingStartMs = 0L,
                incomingStartMs = 0L,
                fadeDurationMs = 8_000L,
                beats = 16,
                incomingTempoRatio = 1.0,
                confidence = 0.9f,
                phraseAligned = true,
                outgoingBpm = 120.0,
                incomingBpm = 120.0,
            )
        assertTrue(fixture.player.prepareTrueMix(plan))
        idle()
        assertEquals(listOf("A", "B"), fixture.engineA.mediaIds)
        assertEquals(listOf("B"), fixture.engineB.mediaIds)
        assertFalse(fixture.engineB.playWhenReady)

        fixture.player.prepare()
        idle()

        assertEquals(listOf("A", "B"), fixture.engineA.mediaIds)
        assertEquals(listOf("B"), fixture.engineB.mediaIds)
        assertFalse(fixture.engineB.playWhenReady)
        assertEquals("B", fixture.engineB.currentMediaItem?.mediaId)
    }

    @Test
    fun p0_2_handoffStillPreloadsNextAfterCommit() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        assertTrue(fixture.player.beginCrossfade(1_000L))
        idleFor(1_100)

        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertTrue(fixture.engineB.playWhenReady)
        assertTrue(fixture.engineB.handlesAudioFocus)
        assertFalse(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineA.handlesAudioFocus)
        assertEquals(listOf("C"), fixture.engineA.mediaIds)
        assertEquals(listOf("B", "C"), fixture.engineB.mediaIds)
    }

    @Test
    fun p0_7_incomingErrorMidFadeAbortsToOutgoingWithoutHandoff() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)
        assertTrue(fixture.player.currentMediaItem?.mediaId == "A")
        assertTrue(fixture.engineB.playWhenReady)
        assertTrue(fixture.engineB.volume < 1f || fixture.engineA.volume < 1f)

        fixture.engineB.scriptError(
            PlaybackException(
                "incoming decode failure",
                null,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        )
        idle()

        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertFalse(states.last().active)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(0, fixture.player.currentMediaItemIndex)
        assertTrue(
            "P0-7: outgoing deck must be restored to full gain and playing after " +
                "incoming error mid-fade",
            fixture.engineA.playWhenReady,
        )
        assertEquals("outgoing full gain after abort", 1f, fixture.engineA.volume, 0.001f)
        assertTrue(fixture.engineA.handlesAudioFocus)
        assertFalse(
            "P0-7: incoming deck must be paused after aborting the overlap",
            fixture.engineB.playWhenReady,
        )
        assertEquals(0f, fixture.engineB.volume, 0.001f)
        assertEquals(listOf("A", "B"), fixture.engineA.mediaIds)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)

        idleFor(3_000)
        assertEquals(
            "P0-7: a failed incoming deck must never be handed off after the abort",
            "A",
            fixture.player.currentMediaItem?.mediaId,
        )
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertTrue(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
    }

    @Test
    fun p0_7_incomingBufferingMidFadeAbortsDeterministicallyWithoutSilence() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)
        assertTrue(fixture.engineB.playWhenReady)

        fixture.engineB.scriptPlaybackState(Player.STATE_BUFFERING)
        idle()

        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(0, fixture.player.currentMediaItemIndex)
        assertTrue(
            "P0-7: outgoing deck must keep playing at full gain while incoming buffers",
            fixture.engineA.playWhenReady,
        )
        assertEquals(1f, fixture.engineA.volume, 0.001f)
        assertFalse(fixture.engineB.playWhenReady)
        assertEquals(0f, fixture.engineB.volume, 0.001f)
        assertEquals(listOf("A", "B"), fixture.engineA.mediaIds)

        idleFor(3_000)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertTrue(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
    }

    @Test
    fun p0_7_outgoingBufferingMidFadeAbortsAndRestoresOutgoingFullGain() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)

        fixture.engineA.scriptPlaybackState(Player.STATE_BUFFERING)
        idle()

        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1f, fixture.engineA.volume, 0.001f)
        assertTrue(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)

        idleFor(3_000)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
    }

    @Test
    fun p0_7_focusLossMidFadeCancelsBothDecksSymmetricallyAndNeverHandsOff() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)
        assertTrue(fixture.engineB.playWhenReady)

        fixture.engineA.scriptFocusLoss(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        idle()

        assertFalse(
            "P0-7: focus loss clears the logical playing state",
            fixture.player.playWhenReady,
        )
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertFalse(
            "P0-7: outgoing deck stays paused after focus loss",
            fixture.engineA.playWhenReady,
        )
        assertFalse(
            "P0-7: incoming deck must also pause instead of continuing the fade",
            fixture.engineB.playWhenReady,
        )
        assertEquals(1f, fixture.engineA.volume, 0.001f)
        assertEquals(0f, fixture.engineB.volume, 0.001f)
        assertFalse(fixture.player.finishTransitionNow())

        idleFor(3_000)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertFalse(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
    }

    @Test
    fun p0_7_becomingNoisyMidFadePausesBothDecksAndNeverHandsOff() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)
        assertTrue(fixture.engineB.playWhenReady)

        fixture.engineA.scriptPlayWhenReadyChange(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
        )
        idle()

        assertFalse(fixture.player.playWhenReady)
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertFalse(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
        assertEquals(1f, fixture.engineA.volume, 0.001f)
        assertEquals(0f, fixture.engineB.volume, 0.001f)

        idleFor(3_000)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
        assertFalse(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
    }

    @Test
    fun p0_7_focusLossAfterHandoffDoesNotForcePlaybackOnNextLoad() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(1_000L))
        idleFor(1_100)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertTrue(fixture.engineB.playWhenReady)
        assertTrue(fixture.engineB.handlesAudioFocus)

        fixture.engineB.scriptPlayWhenReadyChange(
            false,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
        )
        idle()

        assertFalse(fixture.player.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
        fixture.player.hardSkipToNext()
        idle()
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertFalse(
            "P0-7: loading after losing focus/noisy must not force playback",
            fixture.engineA.playWhenReady,
        )
        assertFalse(fixture.engineB.playWhenReady)
        assertEquals(CrossfadePhase.IDLE, states.last().phase)
    }

    @Test
    fun p0_7_sessionParametersApplyToBothDecksAcrossLoadPreloadHandoffAndSeek() {
        val fixture = fixture()
        val params = PlaybackParameters(1.25f, 0.9f)
        val trackSelection =
            TrackSelectionParameters.Builder()
                .setPreferredAudioLanguage("pt")
                .build()
        val attributes =
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build()

        fixture.player.setPlaybackParameters(params)
        fixture.player.trackSelectionParameters = trackSelection
        fixture.player.setAudioAttributes(attributes, true)
        idle()

        fixture.loadQueue("A", "B", "C")
        assertSessionParameters(fixture, params, trackSelection, attributes)
        assertTrue(fixture.engineA.handlesAudioFocus)
        assertFalse(fixture.engineB.handlesAudioFocus)

        assertTrue(fixture.player.beginCrossfade(1_000L))
        idleFor(1_100)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertSessionParameters(fixture, params, trackSelection, attributes)
        assertTrue(fixture.engineB.handlesAudioFocus)
        assertFalse(fixture.engineA.handlesAudioFocus)

        val updatedParams = PlaybackParameters(0.8f, 1f)
        val updatedTrackSelection =
            TrackSelectionParameters.Builder()
                .setPreferredAudioLanguage("en")
                .build()
        fixture.player.setPlaybackParameters(updatedParams)
        fixture.player.trackSelectionParameters = updatedTrackSelection
        idle()
        assertSessionParameters(fixture, updatedParams, updatedTrackSelection, attributes)

        fixture.player.hardSkipToNext()
        idle()
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertSessionParameters(fixture, updatedParams, updatedTrackSelection, attributes)
    }

    @Test
    fun p0_7_sessionEffectsAndExternalBypassApplyToBothDecks() {
        val fixture = fixture()
        fixture.loadQueue("A", "B")
        val curve = EqualizerCurve(true, listOf(EqBand(1_000, 3f)), 0f)
        fixture.player.setEqualizerCurve(curve)
        assertEquals(curve, fixture.gainA.equalizerCurve)
        assertEquals(curve, fixture.gainB.equalizerCurve)

        val limiter = LimiterConfig(-1f, 0f, 0.005f, 0.1f, 20f)
        fixture.player.setNormalizationLimiter(limiter)
        assertTrue(fixture.gainA.limiterEnabled)
        assertTrue(fixture.gainB.limiterEnabled)
        assertEquals(-1f, fixture.gainA.ceilingDbtp, 0.01f)
        assertEquals(-1f, fixture.gainB.ceilingDbtp, 0.01f)

        fixture.player.setNormalizationBypass(true)
        assertFalse(fixture.gainA.limiterEnabled)
        assertFalse(fixture.gainB.limiterEnabled)
        assertEquals(0f, fixture.gainA.gainDb, 0.001f)
        assertEquals(0f, fixture.gainB.gainDb, 0.001f)

        fixture.player.setNormalizationBypass(false)
        assertTrue(fixture.gainA.limiterEnabled)
        assertTrue(fixture.gainB.limiterEnabled)
        assertEquals(-1f, fixture.gainA.ceilingDbtp, 0.01f)
        assertEquals(-1f, fixture.gainB.ceilingDbtp, 0.01f)

        val external =
            MediaItem.Builder()
                .setMediaId("R")
                .setUri("https://example.com/live.mp3")
                .build()
        fixture.player.setMediaItems(listOf(external), 0, C.TIME_UNSET)
        idle()
        assertFalse(fixture.gainA.limiterEnabled)
        assertFalse(fixture.gainB.limiterEnabled)
        assertEquals(0f, fixture.gainA.gainDb, 0.001f)
        assertEquals(0f, fixture.gainB.gainDb, 0.001f)

        fixture.loadQueue("A", "B")
        assertTrue(
            "P0-7: leaving external mode restores normalization on both decks",
            fixture.gainA.limiterEnabled,
        )
        assertTrue(fixture.gainB.limiterEnabled)
        assertEquals(-1f, fixture.gainA.ceilingDbtp, 0.01f)
        assertEquals(-1f, fixture.gainB.ceilingDbtp, 0.01f)
    }

    @Test
    fun p0_7_trueMixIncomingBufferingAbortsAndRestoresUserPlaybackParameters() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val userParams = PlaybackParameters(1f, 1f)
        fixture.player.setPlaybackParameters(userParams)
        idle()
        val plan =
            MixTransitionPlan(
                outgoingStartMs = 0L,
                incomingStartMs = 0L,
                fadeDurationMs = 2_000L,
                beats = 4,
                incomingTempoRatio = 1.2,
                confidence = 0.9f,
                phraseAligned = true,
                outgoingBpm = 120.0,
                incomingBpm = 100.0,
            )
        assertTrue(fixture.player.prepareTrueMix(plan))
        idle()
        assertTrue(fixture.player.beginTrueMix(plan))
        idleFor(500)
        assertTrue(
            "test setup: incoming true mix speed should differ from user speed",
            fixture.engineB.playbackParameters.speed != userParams.speed,
        )

        fixture.engineB.scriptPlaybackState(Player.STATE_BUFFERING)
        idle()

        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertTrue(fixture.engineA.playWhenReady)
        assertEquals(1f, fixture.engineA.volume, 0.001f)
        assertFalse(fixture.engineB.playWhenReady)
        assertEquals(0f, fixture.engineB.volume, 0.001f)
        assertEquals(
            "P0-7: abort must restore the user playback parameters on the incoming deck",
            userParams,
            fixture.engineB.playbackParameters,
        )
        assertEquals(userParams, fixture.engineA.playbackParameters)
        idleFor(3_000)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertFalse(fixture.engineB.playWhenReady)
    }

    @Test
    fun p0_4_repeatedNextAfterHardSkipAdvancesImmediatelyWithoutSlide() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")

        fixture.player.hardSkipToNext()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)

        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)

        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("D", fixture.player.currentMediaItem?.mediaId)
        assertEquals(3, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_4_repeatedNextAfterHandoffAdvancesWithoutRestartNoOpOrBackwards() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        assertTrue(fixture.player.beginCrossfade(1_000L))
        idleFor(1_100)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertTrue(fixture.player.isNextCuePrepared())

        fixture.player.seekToPreviousMediaItem()
        idle()
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(0, fixture.player.currentMediaItemIndex)

        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)

        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)

        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("D", fixture.player.currentMediaItem?.mediaId)
        assertEquals(3, fixture.player.currentMediaItemIndex)

        fixture.player.seekToPreviousMediaItem()
        idle()
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_4_adjacentDuplicateIdsAdvanceByOccurrenceAndKeepCueCoherent() {
        val fixture = fixture()
        fixture.loadQueue("A", "A", "B")
        assertEquals(listOf("A", "A"), fixture.engineA.mediaIds)

        fixture.engineA.scriptAutoAdvanceTo(1)
        idle()

        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals("B", fixture.engineA.mediaIds.last())
        assertTrue(fixture.player.isNextCuePrepared())
        assertEquals("B", fixture.engineB.currentMediaItem?.mediaId)

        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_4_singleTrackRepeatAllAdvancesAndLoopsWithoutStall() {
        val fixture = fixture()
        fixture.loadQueue("A", "A", "A", "A")

        fixture.engineA.scriptAutoAdvanceTo(1)
        idle()
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)

        fixture.engineA.scriptAutoAdvanceTo(1)
        idle()
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)

        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(3, fixture.player.currentMediaItemIndex)
        assertTrue(fixture.player.playbackState != Player.STATE_ENDED)
    }

    @Test
    fun p0_4_cueWindowAndCursorAreCoherentImmediatelyAfterCommit() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        assertEquals(4, fixture.player.mediaItemCount)

        fixture.player.hardSkipToNext()
        idle()

        assertEquals(4, fixture.player.mediaItemCount)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertEquals("C", fixture.engineA.currentMediaItem?.mediaId)
        assertEquals(
            "normal auto-advance is armed on the active deck after a hard skip",
            listOf("A", "B", "C"),
            fixture.engineB.mediaIds,
        )
        assertTrue(fixture.player.isNextCuePrepared())
    }

    @Test
    fun p0_4_duplicateOccurrenceMoveAndReplacePreserveExactCurrentIndex() {
        val moved = fixture()
        moved.loadQueue("A", "A", "B", "C")
        moved.player.moveMediaItems(0, 1, 1)
        idle()
        assertEquals("A", moved.player.currentMediaItem?.mediaId)
        assertEquals(
            "moving one duplicate occurrence must follow the occurrence, not the first mediaId",
            1,
            moved.player.currentMediaItemIndex,
        )

        val replaced = fixture()
        replaced.loadQueue("A", "B", "A", "C")
        replaced.player.seekToDefaultPosition(2)
        idle()
        assertEquals(2, replaced.player.currentMediaItemIndex)
        replaced.player.replaceMediaItems(1, 2, listOf(replaced.item("A")))
        idle()
        assertEquals("A", replaced.player.currentMediaItem?.mediaId)
        assertEquals(
            "replacing an earlier duplicate must not jump the current occurrence to index 0",
            2,
            replaced.player.currentMediaItemIndex,
        )
    }

    @Test
    fun p0_4_radioSessionPlayerForwardsNextAndDefaultPositionIndex() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        val radio =
            RadioSessionPlayer(
                player = fixture.player,
                nowPlaying = { RadioNowPlaying() },
                station = { null },
            )

        radio.seekToNextMediaItem()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)

        radio.seekToDefaultPosition(3)
        idle()
        assertEquals("D", fixture.player.currentMediaItem?.mediaId)
        assertEquals(3, fixture.player.currentMediaItemIndex)

        radio.seekToDefaultPosition(1)
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)

        radio.seekToPreviousMediaItem()
        idle()
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(0, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_5_atomicPreserveWindowKeepsActivePlaybackAndNextGainUntouched() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        fixture.player.setGainEnabled(true)
        idleFor(500)
        fixture.player.setNextTrackGain(-3.5f)
        idleFor(500)
        assertEquals(-3.5f, fixture.gainB.gainDb, 0.05f)

        val recorder = fixture.recordPlayerEvents()
        fixture.engineA.clearOperations()
        fixture.engineB.clearOperations()
        recorder.clear()

        val preserved =
            fixture.player.syncWindow(
                listOf(fixture.item("A"), fixture.item("B"), fixture.item("C"), fixture.item("E")),
                0,
                null,
            )
        idle()

        assertTrue(preserved)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(0, fixture.player.currentMediaItemIndex)
        assertEquals(1, recorder.events.count { it.kind == "timelineChanged" })
        assertTrue(
            "active deck must not be touched on same-current/same-next preserve: " +
                fixture.engineA.operations,
            fixture.engineA.operations.isEmpty(),
        )
        assertTrue(
            "inactive deck must not be touched when next is unchanged: " +
                fixture.engineB.operations,
            fixture.engineB.operations.isEmpty(),
        )
        assertTrue(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
        assertEquals(-3.5f, fixture.gainB.gainDb, 0.05f)
    }

    @Test
    fun p0_5_preserveWindowDuringActiveOverlapDoesNotResetOrFlapDecks() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)
        assertTrue(fixture.engineA.playWhenReady)
        assertTrue(fixture.engineB.playWhenReady)
        val outgoingVolume = fixture.engineA.volume
        val incomingVolume = fixture.engineB.volume

        fixture.engineA.clearOperations()
        fixture.engineB.clearOperations()

        assertTrue(
            fixture.player.syncWindow(
                listOf(fixture.item("A"), fixture.item("B"), fixture.item("C"), fixture.item("E")),
                0,
                null,
            )
        )
        idle()

        assertTrue(fixture.engineA.playWhenReady)
        assertTrue(fixture.engineB.playWhenReady)
        assertTrue("active deck must not be touched: ${fixture.engineA.operations}", fixture.engineA.operations.isEmpty())
        assertTrue("incoming deck must not be touched: ${fixture.engineB.operations}", fixture.engineB.operations.isEmpty())
        assertTrue(fixture.engineA.playWhenReadyWrites.isEmpty())
        assertTrue(fixture.engineB.playWhenReadyWrites.isEmpty())
        assertEquals(outgoingVolume, fixture.engineA.volume, 0.001f)
        assertEquals(incomingVolume, fixture.engineB.volume, 0.001f)
        assertEquals(CrossfadePhase.CROSSFADING, states.last().phase)

        idleFor(1_700)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertTrue(fixture.engineB.playWhenReady)
    }

    @Test
    fun p0_5_preserveWindowWithChangedNextOnlyReloadsInactiveDeck() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        fixture.engineA.clearOperations()
        fixture.engineB.clearOperations()

        assertTrue(
            fixture.player.syncWindow(
                listOf(fixture.item("A"), fixture.item("X"), fixture.item("Y"), fixture.item("Z")),
                0,
                null,
            )
        )
        idle()

        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(0, fixture.player.currentMediaItemIndex)
        assertTrue(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
        assertTrue(fixture.engineA.operations.none { it == "clear" })
        assertTrue(fixture.engineB.operations.none { it == "clear" })
        assertEquals("X", fixture.engineB.currentMediaItem?.mediaId)
    }

    private fun assertSessionParameters(
        fixture: Fixture,
        expectedParams: PlaybackParameters,
        expectedTrackSelection: TrackSelectionParameters,
        expectedAttributes: AudioAttributes,
    ) {
        assertEquals(expectedParams, fixture.engineA.playbackParameters)
        assertEquals(expectedParams, fixture.engineB.playbackParameters)
        assertEquals(expectedTrackSelection, fixture.engineA.trackSelectionParameters)
        assertEquals(expectedTrackSelection, fixture.engineB.trackSelectionParameters)
        assertEquals(expectedAttributes, fixture.engineA.audioAttributes)
        assertEquals(expectedAttributes, fixture.engineB.audioAttributes)
    }

    @Test
    fun p1_3_inactivePreloadErrorDiagnosticsClearWhenDeckBecomesReady() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        idle()
        assertNull(fixture.player.nextCueDiagnostics().issue)

        fixture.engineB.scriptError(
            PlaybackException(
                "inactive preload failure",
                null,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        )
        idle()
        val failed = fixture.player.nextCueDiagnostics()
        assertEquals(NextCueIssue.ERROR, failed.issue)
        assertEquals("error", failed.reason)
        assertTrue(failed.retryable)
        assertEquals(1, failed.attempt)

        fixture.engineB.scriptPlaybackState(Player.STATE_READY)
        idle()
        assertNull(fixture.player.nextCueDiagnostics().issue)
    }

    @Test
    fun p1_3_inactiveEndedDeckReportsDiagnosticsAndAutoRetryClearsOnReady() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        idle()
        assertNull(fixture.player.nextCueDiagnostics().issue)

        fixture.engineB.scriptPlaybackState(Player.STATE_ENDED)
        idle()
        val ended = fixture.player.nextCueDiagnostics()
        assertEquals(NextCueIssue.ENDED, ended.issue)
        assertEquals("ended", ended.reason)
        assertTrue(ended.retryable)
        assertEquals(1, ended.attempt)

        idleFor(500)
        assertNull(fixture.player.nextCueDiagnostics().issue)
        assertTrue(fixture.player.isNextCuePrepared())
    }

    @Test
    fun p1_3_preloadRetryLimitReportsDiagnosticsAndUserRetryResets() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        idle()
        fixture.engineB.scriptError(
            PlaybackException(
                "first preload failure",
                null,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        )
        idle()
        assertEquals(NextCueIssue.ERROR, fixture.player.nextCueDiagnostics().issue)

        fixture.engineB.prepareError =
            PlaybackException(
                "second preload failure",
                null,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        idleFor(500)
        val limited = fixture.player.nextCueDiagnostics()
        assertEquals(NextCueIssue.RETRY_LIMIT, limited.issue)
        assertEquals("retry_limit", limited.reason)
        assertTrue(limited.retryable)
        assertTrue(limited.attempt >= 2)

        assertTrue(fixture.player.retryNextCue())
        idle()
        assertNull(fixture.player.nextCueDiagnostics().issue)
        assertTrue(fixture.player.isNextCuePrepared())
    }

    @Test
    fun normalAutoAdvanceAdvancesTrack2PlusAfterHardSkipPauseAndWindowRebuild() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D", "E")

        fixture.player.hardSkipToNext()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertEquals(listOf("A", "B", "C"), fixture.engineB.mediaIds)

        // Crossfade 0/failed path has no overlap; pause/resume and window rebuild must keep
        // the appended next occurrence armed on the active (non-first) track deck.
        fixture.player.pause()
        idle()
        fixture.player.play()
        idle()
        assertEquals(listOf("A", "B", "C"), fixture.engineB.mediaIds)

        fixture.engineB.scriptTrackEnded()
        idle()
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)
        assertEquals(listOf("C", "D"), fixture.engineB.mediaIds)

        assertTrue(
            fixture.player.syncWindow(
                listOf(
                    fixture.item("A"),
                    fixture.item("B"),
                    fixture.item("C"),
                    fixture.item("D"),
                    fixture.item("E"),
                ),
                2,
                null,
            )
        )
        idle()
        assertEquals(listOf("C", "D"), fixture.engineB.mediaIds)

        fixture.engineB.scriptTrackEnded()
        idle()
        assertEquals("D", fixture.player.currentMediaItem?.mediaId)
        assertEquals(3, fixture.player.currentMediaItemIndex)
        assertEquals(listOf("D", "E"), fixture.engineB.mediaIds)
        assertEquals(Player.STATE_READY, fixture.engineB.playbackState)
    }

    @Test
    fun normalAutoAdvanceAfterCancelCrossfadeOnTrack2() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")

        fixture.player.hardSkipToNext()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idle()
        assertEquals(listOf("A", "B"), fixture.engineB.mediaIds)

        fixture.player.cancelCrossfade()
        idle()
        assertEquals(listOf("A", "B", "C"), fixture.engineB.mediaIds)

        fixture.engineB.scriptTrackEnded()
        idle()
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_2_radioSessionNextInvokesQuickMixHandlerAndHardSkipStillAdvances() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        var handlerCalls = 0
        fixture.player.nextCommandHandler = {
            handlerCalls++
            true
        }
        val radio =
            RadioSessionPlayer(
                player = fixture.player,
                nowPlaying = { RadioNowPlaying() },
                station = { null },
            )

        radio.seekToNextMediaItem()
        idle()
        assertEquals(1, handlerCalls)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        assertEquals(0, fixture.player.currentMediaItemIndex)

        radio.seekToNext()
        idle()
        assertEquals(2, handlerCalls)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)

        // A normal hard skip bypasses the quick-mix handler.
        fixture.player.hardSkipToNext()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)

        // A handler refusal falls through to normal hard Next.
        fixture.player.nextCommandHandler = {
            handlerCalls++
            false
        }
        radio.seekToNextMediaItem()
        idle()
        assertEquals(3, handlerCalls)
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_2_radioSessionNextAtWindowEndDoesNotRestartCurrent() {
        val fixture = fixture()
        fixture.loadQueue("A", "B")
        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        fixture.player.seekTo(12_345L)
        idle()
        var handlerCalls = 0
        fixture.player.nextCommandHandler = {
            handlerCalls++
            true
        }
        val recorder = fixture.recordPlayerEvents()
        recorder.clear()
        val radio =
            RadioSessionPlayer(
                player = fixture.player,
                nowPlaying = { RadioNowPlaying() },
                station = { null },
            )

        radio.seekToNextMediaItem()
        idle()
        radio.seekToNext()
        idle()

        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertEquals(12_345L, fixture.player.currentPosition)
        assertEquals(
            "logical-end Next must invoke the queue next policy",
            2,
            handlerCalls,
        )
        assertTrue(
            "Next at the logical end must not emit a restarting media transition: " +
                recorder.events,
            recorder.events.none { it.kind == "mediaItemTransition" },
        )

        // A declining queue policy also degrades to a safe no-op without restarting current.
        fixture.player.nextCommandHandler = {
            handlerCalls++
            false
        }
        radio.seekToNextMediaItem()
        idle()
        assertEquals(3, handlerCalls)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
        assertEquals(12_345L, fixture.player.currentPosition)
        assertTrue(
            recorder.events.none { it.kind == "mediaItemTransition" },
        )
    }

    @Test
    fun p0_2_radioSessionNextStartsMixAndSecondTapFinishesWithoutSeekCancellation() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }
        val seekDiscontinuities = mutableListOf<Int>()
        fixture.player.addListener(
            object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        seekDiscontinuities += reason
                        // PlaybackQueue cancels pending/active mixes on a user SEEK discontinuity.
                        fixture.player.cancelCrossfade()
                    }
                }
            }
        )
        var handlerCalls = 0
        fixture.player.nextCommandHandler = {
            handlerCalls++
            if (handlerCalls == 1) {
                fixture.player.beginMixCrossfade(2_000L)
            } else {
                fixture.player.finishTransitionNow()
            }
            true
        }
        val radio =
            RadioSessionPlayer(
                player = fixture.player,
                nowPlaying = { RadioNowPlaying() },
                station = { null },
            )

        radio.seekToNextMediaItem()
        idle()
        assertEquals(1, handlerCalls)
        assertTrue(
            "MediaSession/transport Next must consume the queue mix handler without emitting " +
                "a synthetic SEEK discontinuity that cancels it: $seekDiscontinuities",
            seekDiscontinuities.isEmpty(),
        )
        assertEquals(CrossfadePhase.CROSSFADING, states.last().phase)
        assertTrue(fixture.engineB.playWhenReady)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)

        // Second tap while active finishes the transition through the same handler policy.
        radio.seekToNextMediaItem()
        idle()
        assertEquals(2, handlerCalls)
        assertTrue(seekDiscontinuities.isEmpty())
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_2_androidPlayerNextUsesCompositeMixPolicyWithoutSeekCancellation() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        val seekDiscontinuities = mutableListOf<Int>()
        fixture.player.addListener(
            object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        seekDiscontinuities += reason
                        fixture.player.cancelCrossfade()
                    }
                }
            }
        )
        var handlerCalls = 0
        fixture.player.nextCommandHandler = {
            handlerCalls++
            fixture.player.beginMixCrossfade(2_000L)
            true
        }
        val androidPlayer = AndroidPlayer(fixture.player)

        androidPlayer.seekToNextMediaItem()
        idle()
        assertEquals(1, handlerCalls)
        assertTrue(seekDiscontinuities.isEmpty())
        assertTrue(fixture.engineB.playWhenReady)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
    }

    @Test
    fun p0_2_radioSessionNextOnExternalQueueSwitchesWithoutQueueMixHandler() {
        val fixture = fixture()
        val first =
            MediaItem.Builder()
                .setMediaId("R1")
                .setUri("https://example.com/one.mp3")
                .build()
        val second =
            MediaItem.Builder()
                .setMediaId("R2")
                .setUri("https://example.com/two.mp3")
                .build()
        fixture.player.setMediaItems(listOf(first, second), 0, C.TIME_UNSET)
        idle()
        assertTrue(fixture.player.isExternalMode())
        var handlerCalls = 0
        fixture.player.nextCommandHandler = {
            handlerCalls++
            true
        }
        val radio =
            RadioSessionPlayer(
                player = fixture.player,
                nowPlaying = { RadioNowPlaying() },
                station = { null },
            )

        radio.seekToNextMediaItem()
        idle()
        assertEquals("external radio Next must keep its normal queue switch", 0, handlerCalls)
        assertEquals("R2", fixture.player.currentMediaItem?.mediaId)
    }

    @Test
    fun p0_3_rapidNextFiftyTracksBeyondOldSixteenItemWindowAfterHardSkipAndHandoff() {
        val ids = (0 until 80).map { "T$it" }

        val hardSkip = fixture()
        hardSkip.loadQueue(*ids.toTypedArray())
        hardSkip.player.hardSkipToNext()
        idle()
        assertEquals("T1", hardSkip.player.currentMediaItem?.mediaId)
        for (step in 1..50) {
            hardSkip.player.seekToNextMediaItem()
            idle()
            assertEquals("T${step + 1}", hardSkip.player.currentMediaItem?.mediaId)
            assertEquals(step + 1, hardSkip.player.currentMediaItemIndex)
        }

        val handoff = fixture()
        handoff.loadQueue(*ids.toTypedArray())
        assertTrue(handoff.player.beginCrossfade(1_000L))
        idleFor(1_100)
        assertEquals("T1", handoff.player.currentMediaItem?.mediaId)
        for (step in 1..50) {
            handoff.player.seekToNextMediaItem()
            idle()
            assertEquals("T${step + 1}", handoff.player.currentMediaItem?.mediaId)
            assertEquals(step + 1, handoff.player.currentMediaItemIndex)
        }
    }

    @Test
    fun p0_3_nextBeyondBoundedLookaheadDegradesToSafeNoOpUntilWindowSlides() {
        val ids = (0 until 70).map { "T$it" }
        val fixture = fixture()
        fixture.loadQueue(*ids.take(64).toTypedArray())
        assertEquals(64, fixture.player.mediaItemCount)
        repeat(63) {
            fixture.player.seekToNextMediaItem()
            idle()
        }
        assertEquals("T63", fixture.player.currentMediaItem?.mediaId)
        assertEquals(63, fixture.player.currentMediaItemIndex)

        val recorder = fixture.recordPlayerEvents()
        recorder.clear()
        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("T63", fixture.player.currentMediaItem?.mediaId)
        assertEquals(63, fixture.player.currentMediaItemIndex)
        assertTrue(
            "Next beyond the practical bound must not restart the current item: " +
                recorder.events,
            recorder.events.none {
                it.kind == "mediaItemTransition" && it.playerMediaId == "T63"
            },
        )
        assertTrue(
            "Next beyond the practical bound must be a no-op until the slide: " +
                recorder.events,
            recorder.events.none { it.kind == "mediaItemTransition" },
        )

        assertTrue(
            fixture.player.syncWindow(
                ids.drop(63).map { fixture.item(it) },
                0,
                null,
            )
        )
        idle()
        fixture.player.seekToNextMediaItem()
        idle()
        assertEquals("T64", fixture.player.currentMediaItem?.mediaId)
        assertEquals(1, fixture.player.currentMediaItemIndex)
    }

    @Test
    fun p0_6_preparedTrueMixAllowsNextGainClearWhileActiveOverlapProtectsIt() {
        val plan =
            MixTransitionPlan(
                outgoingStartMs = 0L,
                incomingStartMs = 0L,
                fadeDurationMs = 8_000L,
                beats = 16,
                incomingTempoRatio = 1.0,
                confidence = 0.9f,
                phraseAligned = true,
                outgoingBpm = 120.0,
                incomingBpm = 120.0,
            )

        val prepared = fixture()
        prepared.loadQueue("A", "B", "C")
        prepared.player.setGainEnabled(true)
        idleFor(500)
        prepared.player.setNextTrackGain(-3.5f)
        idleFor(500)
        assertEquals(-3.5f, prepared.gainB.gainDb, 0.05f)
        assertTrue(prepared.player.prepareTrueMix(plan))
        idle()

        prepared.player.setNextTrackGain(null)
        idleFor(500)
        assertEquals(
            "prepared true mix must allow the queue's next-gain clear to reach the deck",
            normalizationFallbackGainDb(),
            prepared.gainB.gainDb,
            0.05f,
        )

        val overlap = fixture()
        overlap.loadQueue("A", "B", "C")
        overlap.player.setGainEnabled(true)
        idleFor(500)
        overlap.player.setNextTrackGain(-3.5f)
        idleFor(500)
        assertTrue(overlap.player.prepareTrueMix(plan))
        idle()
        assertTrue(overlap.player.beginTrueMix(plan))
        idleFor(100)
        overlap.player.setNextTrackGain(null)
        idleFor(500)
        assertEquals(
            "active overlap must keep the incoming target until handoff",
            -3.5f,
            overlap.gainB.gainDb,
            0.05f,
        )
    }

    @Test
    fun p0_6_preparedTrueMixAllowsNextReplayGainClear() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        fixture.player.setNormalization(true, 0f)
        idleFor(500)
        val plan =
            MixTransitionPlan(
                outgoingStartMs = 0L,
                incomingStartMs = 0L,
                fadeDurationMs = 8_000L,
                beats = 16,
                incomingTempoRatio = 1.0,
                confidence = 0.9f,
                phraseAligned = true,
                outgoingBpm = 120.0,
                incomingBpm = 120.0,
            )
        assertTrue(fixture.player.prepareTrueMix(plan))
        idle()
        fixture.player.setNextTrackReplayGain(-3.5f, -1f)
        idleFor(500)
        assertEquals(-3.5f, fixture.gainB.gainDb, 0.05f)

        fixture.player.setNextTrackReplayGain(null, null)
        idleFor(500)
        assertEquals(
            "prepared true mix must allow clearing a stale ReplayGain next target",
            normalizationFallbackGainDb(),
            fixture.gainB.gainDb,
            0.05f,
        )
    }

    @Test
    fun p0_7_incomingErrorMidFadeMarksCueDiagnosticsAndRetryClears() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)
        // The abort resets the incoming deck with pause + seekTo(0); its state change must not
        // erase the error trigger used for cue diagnostics.
        fixture.engineB.stateAfterNextSeek = Player.STATE_BUFFERING

        fixture.engineB.scriptError(
            PlaybackException(
                "incoming decode failure",
                null,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        )
        idle()

        val failed = fixture.player.nextCueDiagnostics()
        assertEquals(NextCueIssue.ERROR, failed.issue)
        assertEquals("error", failed.reason)
        assertTrue(failed.retryable)
        assertEquals(1, failed.attempt)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)

        idleFor(600)
        assertTrue(fixture.player.isNextCuePrepared())
        assertNull(fixture.player.nextCueDiagnostics().issue)
    }

    @Test
    fun p0_7_incomingEndedMidFadeMarksEndedDiagnosticsAndRetryClears() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)

        fixture.engineB.scriptPlaybackState(Player.STATE_ENDED)
        idle()

        val failed = fixture.player.nextCueDiagnostics()
        assertEquals(NextCueIssue.ENDED, failed.issue)
        assertEquals("ended", failed.reason)
        assertTrue(failed.retryable)
        assertEquals(1, failed.attempt)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)

        idleFor(600)
        assertTrue(fixture.player.isNextCuePrepared())
        assertNull(fixture.player.nextCueDiagnostics().issue)
    }

    @Test
    fun p0_7_incomingEndedMidFadeDiagnosticsSurviveAbortSeekStateChange() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C")
        assertTrue(fixture.player.beginCrossfade(2_000L))
        idleFor(500)
        // The abort resets the incoming deck with pause + seekTo(0); a real ExoPlayer reports
        // BUFFERING/READY from that seek, which must not erase the ENDED diagnostic trigger.
        fixture.engineB.stateAfterNextSeek = Player.STATE_BUFFERING
        fixture.engineB.scriptPlaybackState(Player.STATE_ENDED)
        idle()

        val failed = fixture.player.nextCueDiagnostics()
        assertEquals(NextCueIssue.ENDED, failed.issue)
        assertEquals("ended", failed.reason)
        assertTrue(failed.retryable)
        assertEquals(1, failed.attempt)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)

        idleFor(600)
        assertTrue(fixture.player.isNextCuePrepared())
        assertNull(fixture.player.nextCueDiagnostics().issue)
    }

    @Test
    fun regression_mixNowAfterHandoffOverridesPreparedTrueMixAndHandsOffAgain() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        val plan =
            MixTransitionPlan(
                outgoingStartMs = 40_000L,
                incomingStartMs = 0L,
                fadeDurationMs = 8_000L,
                beats = 16,
                incomingTempoRatio = 1.0,
                confidence = 0.9f,
                phraseAligned = true,
                outgoingBpm = 120.0,
                incomingBpm = 120.0,
            )

        assertTrue(fixture.player.beginMixCrossfade(1_000L))
        idleFor(1_100)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        assertEquals(listOf("C"), fixture.engineA.mediaIds)
        assertTrue(fixture.player.isNextCuePrepared())

        // SmartMix scheduler parks B->C on the inactive deck before the second Mix Now.
        assertTrue(fixture.player.prepareTrueMix(plan))
        idle()
        assertTrue(fixture.player.hasPreparedMix(plan))
        assertEquals(listOf("C"), fixture.engineA.mediaIds)
        assertEquals(Player.STATE_READY, fixture.engineA.playbackState)
        assertFalse(fixture.engineA.playWhenReady)
        assertTrue(fixture.player.isNextCuePrepared())

        assertTrue(
            "second Mix Now must clear the prepared true mix and start B->C",
            fixture.player.beginMixCrossfade(1_000L),
        )
        idleFor(500)
        assertTrue("B outgoing playing", fixture.engineB.playWhenReady)
        assertTrue("A incoming C playing", fixture.engineA.playWhenReady)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        idleFor(600)
        assertEquals("C", fixture.player.currentMediaItem?.mediaId)
        assertEquals(2, fixture.player.currentMediaItemIndex)
        assertTrue(fixture.engineA.handlesAudioFocus)
        assertFalse(fixture.engineB.handlesAudioFocus)
        assertTrue(fixture.engineA.playWhenReady)
        assertFalse(fixture.engineB.playWhenReady)
        assertEquals(listOf("C", "D"), fixture.engineA.mediaIds)
        assertEquals(listOf("D"), fixture.engineB.mediaIds)
        assertTrue(fixture.player.isNextCuePrepared())
        assertEquals("D", fixture.engineB.currentMediaItem?.mediaId)
        assertEquals(Player.STATE_READY, fixture.engineB.playbackState)
    }

    @Test
    fun regression_consecutiveMixHandoffCyclesKeepDecksParityGainAndCueReady() {
        val fixture = fixture()
        fixture.loadQueue("A", "B", "C", "D")
        val states = mutableListOf<CrossfadeUiState>()
        fixture.player.setUiStateListener { states.add(it) }

        assertTrue("first manual mix should start A->B", fixture.player.beginMixCrossfade(1_000L))
        idleFor(500)
        assertTrue("cycle1 mid-fade outgoing A must still play", fixture.engineA.playWhenReady)
        assertTrue("cycle1 mid-fade incoming B must play", fixture.engineB.playWhenReady)
        assertTrue("cycle1 outgoing A gain must be audible", fixture.engineA.volume > 0f)
        assertTrue("cycle1 incoming B gain must be audible", fixture.engineB.volume > 0f)
        assertEquals("A", fixture.player.currentMediaItem?.mediaId)
        idleFor(600)
        assertEquals("cycle1 handoff current", "B", fixture.player.currentMediaItem?.mediaId)
        assertEquals("cycle1 handoff index", 1, fixture.player.currentMediaItemIndex)
        assertTrue("cycle1 handoff B focus", fixture.engineB.handlesAudioFocus)
        assertFalse("cycle1 handoff A focus released", fixture.engineA.handlesAudioFocus)
        assertTrue("cycle1 handoff B playing", fixture.engineB.playWhenReady)
        assertFalse("cycle1 handoff A paused", fixture.engineA.playWhenReady)
        assertEquals("cycle1 handoff B deck", listOf("B", "C"), fixture.engineB.mediaIds)
        assertEquals("cycle1 handoff A preload", listOf("C"), fixture.engineA.mediaIds)
        assertEquals("cycle1 handoff A gain silent", 0f, fixture.engineA.volume, 0.001f)
        assertEquals("cycle1 handoff B gain full", 1f, fixture.engineB.volume, 0.001f)
        assertTrue("cycle1 cue C prepared after handoff", fixture.player.isNextCuePrepared())
        assertEquals("C", fixture.engineA.currentMediaItem?.mediaId)
        assertEquals(Player.STATE_READY, fixture.engineA.playbackState)
        val cycle1IdleState = states.last()

        assertTrue("second manual mix should start B->C", fixture.player.beginMixCrossfade(1_000L))
        idleFor(500)
        assertTrue("cycle2 mid-fade outgoing B must still play", fixture.engineB.playWhenReady)
        assertTrue("cycle2 mid-fade incoming A (C) must play", fixture.engineA.playWhenReady)
        assertTrue("cycle2 outgoing B gain must be audible", fixture.engineB.volume > 0f)
        assertTrue("cycle2 incoming A gain must be audible", fixture.engineA.volume > 0f)
        assertEquals("B", fixture.player.currentMediaItem?.mediaId)
        idleFor(600)
        assertEquals("cycle2 handoff current", "C", fixture.player.currentMediaItem?.mediaId)
        assertEquals("cycle2 handoff index", 2, fixture.player.currentMediaItemIndex)
        assertTrue("cycle2 handoff A focus", fixture.engineA.handlesAudioFocus)
        assertFalse("cycle2 handoff B focus released", fixture.engineB.handlesAudioFocus)
        assertTrue("cycle2 handoff A playing", fixture.engineA.playWhenReady)
        assertFalse("cycle2 handoff B paused", fixture.engineB.playWhenReady)
        assertEquals("cycle2 handoff A deck", listOf("C", "D"), fixture.engineA.mediaIds)
        assertEquals("cycle2 handoff B preload", listOf("D"), fixture.engineB.mediaIds)
        assertEquals("cycle2 handoff B gain silent", 0f, fixture.engineB.volume, 0.001f)
        assertEquals("cycle2 handoff A gain full", 1f, fixture.engineA.volume, 0.001f)
        assertTrue("cycle2 cue D prepared after handoff", fixture.player.isNextCuePrepared())
        assertEquals("D", fixture.engineB.currentMediaItem?.mediaId)
        assertEquals(Player.STATE_READY, fixture.engineB.playbackState)
        val cycle2IdleState = states.last()

        assertFalse("cycle1 idle snapshot must not be visible", cycle1IdleState.visible)
        assertEquals("cycle1 idle snapshot phase", CrossfadePhase.IDLE, cycle1IdleState.phase)
        assertFalse("cycle2 idle snapshot must not be visible", cycle2IdleState.visible)
        assertEquals("cycle2 idle snapshot phase", CrossfadePhase.IDLE, cycle2IdleState.phase)
        assertEquals(
            "A->B handoff must publish canonical CrossfadeUiState.IDLE; a metadata-bearing " +
                "idle snapshot is treated as an active transition by PlaybackQueue: " +
                cycle1IdleState,
            CrossfadeUiState.IDLE,
            cycle1IdleState,
        )
        assertEquals(
            "B->C handoff must publish canonical CrossfadeUiState.IDLE: $cycle2IdleState",
            CrossfadeUiState.IDLE,
            cycle2IdleState,
        )
    }

    private fun fixture(): Fixture = Fixture().also { fixtures.add(it) }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun idleFor(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun transitionReasonName(reason: Int?): String =
        when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "REPEAT"
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "AUTO"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "SEEK"
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "PLAYLIST_CHANGED"
            else -> "UNKNOWN($reason)"
        }

    private data class ObservedEvent(
        val kind: String,
        val playerMediaId: String?,
        val reason: Int?,
        val engineACurrentMediaId: String?,
        val engineBcurrentMediaId: String?,
        val engineAPlayWhenReady: Boolean,
        val engineBPlayWhenReady: Boolean,
        val engineAFocus: Boolean,
        val engineBFocus: Boolean,
    ) {
        override fun toString(): String =
            "$kind(media=$playerMediaId reason=$reason " +
                "engineA=$engineACurrentMediaId/$engineAPlayWhenReady/focus=$engineAFocus " +
                "engineB=$engineBcurrentMediaId/$engineBPlayWhenReady/focus=$engineBFocus)"
    }

    private class EventRecorder(
        private val fixture: Fixture,
    ) {
        val events = mutableListOf<ObservedEvent>()

        fun clear() = events.clear()

        fun record(kind: String, mediaId: String?, reason: Int?) {
            val player = fixture.player
            events +=
                ObservedEvent(
                    kind = kind,
                    playerMediaId = mediaId ?: player.currentMediaItem?.mediaId,
                    reason = reason,
                    engineACurrentMediaId = fixture.engineA.currentMediaItem?.mediaId,
                    engineBcurrentMediaId = fixture.engineB.currentMediaItem?.mediaId,
                    engineAPlayWhenReady = fixture.engineA.playWhenReady,
                    engineBPlayWhenReady = fixture.engineB.playWhenReady,
                    engineAFocus = fixture.engineA.handlesAudioFocus,
                    engineBFocus = fixture.engineB.handlesAudioFocus,
                )
        }
    }

    private class Fixture {
        val engineA =
            ScriptedExoPlayer(
                engineName = "A",
                initialAudioFocus = true,
                durationMs = 60_000L,
                sessionId = 1,
            )
        val engineB =
            ScriptedExoPlayer(
                engineName = "B",
                initialAudioFocus = false,
                durationMs = 60_000L,
                sessionId = 2,
            )
        val gainA = GainAudioProcessor()
        val gainB = GainAudioProcessor()
        val player =
            CrossfadePlayer(
                engineA = engineA,
                engineB = engineB,
                text =
                    CrossfadeText(
                        label = { outgoing, incoming -> "XF $outgoing -> $incoming" },
                        badge = { "XF" },
                    ),
                gainProcessorA = gainA,
                gainProcessorB = gainB,
            )

        fun item(id: String): MediaItem = mediaItem(id)

        fun loadQueue(vararg ids: String) {
            player.setMediaItems(ids.map(::mediaItem), 0, 0L)
            player.prepare()
            player.play()
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun recordPlayerEvents(): EventRecorder {
            val recorder = EventRecorder(this)
            player.addListener(
                object : Player.Listener {
                    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                        recorder.record("timelineChanged", null, reason)
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        recorder.record("mediaItemTransition", mediaItem?.mediaId, reason)
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) {
                        recorder.record("positionDiscontinuity", newPosition.mediaItem?.mediaId, reason)
                    }

                    override fun onEvents(player: Player, events: Player.Events) {
                        if (
                            events.containsAny(
                                Player.EVENT_TIMELINE_CHANGED,
                                Player.EVENT_MEDIA_ITEM_TRANSITION,
                                Player.EVENT_POSITION_DISCONTINUITY,
                            )
                        ) {
                            recorder.record("events", null, null)
                        }
                    }
                },
            )
            return recorder
        }

        private fun mediaItem(id: String): MediaItem =
            MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(id)
                        .setArtist("Artist $id")
                        .build(),
                )
                .build()
    }
}
