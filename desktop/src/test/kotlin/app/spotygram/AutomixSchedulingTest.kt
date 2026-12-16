package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixSchedulingTest {
    private fun analysis(
        bpm: Double = 120.0,
        beatPeriodMs: Double = 60_000.0 / bpm,
        firstBeatMs: Long = 0L,
        firstDownbeatMs: Long = 0L,
        firstAudibleMs: Long = 0L,
        phraseBeats: Int = 16,
        confidence: Float = 0.8f,
        durationMs: Long = 180_000L,
        analysisVersion: Int = MIX_ANALYSIS_VERSION,
    ) = TrackMixAnalysis(
        bpm = bpm,
        beatPeriodMs = beatPeriodMs,
        firstBeatMs = firstBeatMs,
        firstDownbeatMs = firstDownbeatMs,
        firstAudibleMs = firstAudibleMs,
        phraseBeats = phraseBeats,
        confidence = confidence,
        energy = 0.5f,
        durationMs = durationMs,
        analysisVersion = analysisVersion,
    )

    private fun compatiblePair(): Pair<TrackMixAnalysis, TrackMixAnalysis> =
        analysis(bpm = 120.0) to
            analysis(bpm = 124.0, firstDownbeatMs = 1_000L, firstAudibleMs = 400L)

    @Test
    fun automixDisabledIsExactlyTheExistingAdaptiveDecision() {
        val (outgoingMix, incomingMix) = compatiblePair()
        val outgoingEnvelope = TrackEnvelopeSummary(tailSilenceMs = 4_000L, tailFadeMs = 2_000L)
        val incomingEnvelope =
            TrackEnvelopeSummary(headSilenceMs = 1_500L, headAttackMs = 500L)
        val configuredFadeMs = 12_000L
        val adaptive =
            adaptiveCrossfadeFadeMs(configuredFadeMs, outgoingEnvelope, incomingEnvelope)
        val expectedDelay =
            crossfadeStartDelayMs(180_000L, 120_000L, 1.5f, adaptive.fadeMs)
        var prepared = false
        val target =
            resolveCrossfadeTransition(
                configuredFadeMs = configuredFadeMs,
                durationMs = 180_000L,
                positionMs = 120_000L,
                speed = 1.5f,
                mixActive = false,
                maxTempoPercent = DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
                outgoingEnvelope = outgoingEnvelope,
                incomingEnvelope = incomingEnvelope,
                prepareTrueMix = {
                    prepared = true
                    true
                },
            )
        assertFalse(prepared)
        assertNull(target.plan)
        assertFalse(target.trueMix)
        assertEquals(CrossfadeTransitionKind.CROSSFADE, target.kind)
        assertEquals(adaptive.fadeMs, target.fadeMs)
        assertEquals(adaptive.adaptive, target.adaptive)
        assertEquals(expectedDelay, target.delayMs)
        assertNull(target.automixFallbackReason)
        assertNull(target.outgoingBpm)
        assertNull(target.incomingBpm)
    }

    @Test
    fun validAutomixPlanSelectsTrueMixWithBeatDelay() {
        val (outgoingMix, incomingMix) = compatiblePair()
        var preparedPlan: MixTransitionPlan? = null
        val target =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 0L,
                speed = 1f,
                mixActive = true,
                maxTempoPercent = DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
                prepareTrueMix = {
                    preparedPlan = it
                    true
                },
            )
        assertTrue(target.trueMix)
        assertEquals(CrossfadeTransitionKind.MIX, target.kind)
        val plan = target.plan
        assertNotNull(plan)
        plan!!
        assertEquals(plan, preparedPlan)
        assertEquals(120.0 / 124.0, plan.incomingTempoRatio, 1e-9)
        assertEquals(16, plan.beats)
        assertEquals(8_000L, plan.fadeDurationMs)
        assertEquals(8_000L, target.fadeMs)
        assertEquals(168_000L, plan.outgoingStartMs)
        assertEquals(1_000L, plan.incomingStartMs)
        assertEquals(168_000L, target.delayMs)
        assertFalse(target.adaptive)
        assertEquals(120.0, target.outgoingBpm!!, 1e-9)
        assertEquals(124.0, target.incomingBpm!!, 1e-9)
        assertNull(target.automixFallbackReason)
    }

    @Test
    fun userSpeedScalesBothTrueMixAndAdaptiveDelays() {
        val (outgoingMix, incomingMix) = compatiblePair()
        val mixTarget =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 0L,
                speed = 2f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
            )
        assertTrue(mixTarget.trueMix)
        assertEquals(CrossfadeTransitionKind.MIX, mixTarget.kind)
        assertEquals(84_000L, mixTarget.delayMs)

        val adaptive = adaptiveCrossfadeFadeMs(8_000L)
        val adaptiveTarget =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 100_000L,
                speed = 2f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = analysis(bpm = 170.0),
            )
        assertNull(adaptiveTarget.plan)
        assertEquals(CrossfadeTransitionKind.MIX, adaptiveTarget.kind)
        assertEquals("plan_rejected", adaptiveTarget.automixFallbackReason)
        assertEquals(adaptive.fadeMs, adaptiveTarget.fadeMs)
        assertEquals(32_000L, adaptiveTarget.delayMs)
    }

    @Test
    fun tempoToleranceRejectsAndAcceptsAtBoundary() {
        val outgoing = analysis(bpm = 120.0)
        val incoming = analysis(bpm = 128.0)
        val rejected =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 0L,
                speed = 1f,
                mixActive = true,
                maxTempoPercent = 6,
                outgoingMix = outgoing,
                incomingMix = incoming,
            )
        assertNull(rejected.plan)
        assertEquals(CrossfadeTransitionKind.MIX, rejected.kind)
        assertEquals("plan_rejected", rejected.automixFallbackReason)
        assertEquals(8_000L, rejected.fadeMs)
        assertEquals(172_000L, rejected.delayMs)

        val accepted =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 0L,
                speed = 1f,
                mixActive = true,
                maxTempoPercent = 8,
                outgoingMix = outgoing,
                incomingMix = incoming,
            )
        assertTrue(accepted.trueMix)
        assertEquals(CrossfadeTransitionKind.MIX, accepted.kind)
        assertEquals(120.0 / 128.0, accepted.plan!!.incomingTempoRatio, 1e-9)
    }

    @Test
    fun missingLowConfidenceAndInvalidAnalysesFallBackToAdaptiveEnvelopes() {
        val valid = analysis(bpm = 120.0)
        val outgoingEnvelope = TrackEnvelopeSummary(tailSilenceMs = 2_000L)
        val incomingEnvelope = TrackEnvelopeSummary(headSilenceMs = 1_000L)
        val adaptive =
            adaptiveCrossfadeFadeMs(12_000L, outgoingEnvelope, incomingEnvelope)
        val expectedDelay =
            crossfadeStartDelayMs(180_000L, 100_000L, 1f, adaptive.fadeMs)

        val missing =
            resolveCrossfadeTransition(
                configuredFadeMs = 12_000L,
                durationMs = 180_000L,
                positionMs = 100_000L,
                speed = 1f,
                mixActive = true,
                outgoingMix = valid,
                incomingMix = null,
                outgoingEnvelope = outgoingEnvelope,
                incomingEnvelope = incomingEnvelope,
            )
        assertNull(missing.plan)
        assertEquals(CrossfadeTransitionKind.MIX, missing.kind)
        assertEquals("analysis_missing", missing.automixFallbackReason)
        assertEquals(adaptive.fadeMs, missing.fadeMs)
        assertEquals(expectedDelay, missing.delayMs)
        assertTrue(missing.adaptive)

        val lowConfidence =
            resolveCrossfadeTransition(
                configuredFadeMs = 12_000L,
                durationMs = 180_000L,
                positionMs = 100_000L,
                speed = 1f,
                mixActive = true,
                outgoingMix = valid,
                incomingMix = valid.copy(confidence = 0.2f),
                outgoingEnvelope = outgoingEnvelope,
                incomingEnvelope = incomingEnvelope,
            )
        assertNull(lowConfidence.plan)
        assertEquals(CrossfadeTransitionKind.MIX, lowConfidence.kind)
        assertEquals("plan_rejected", lowConfidence.automixFallbackReason)
        assertEquals(adaptive.fadeMs, lowConfidence.fadeMs)

        val invalidVersion =
            resolveCrossfadeTransition(
                configuredFadeMs = 12_000L,
                durationMs = 180_000L,
                positionMs = 100_000L,
                speed = 1f,
                mixActive = true,
                outgoingMix = valid,
                incomingMix = valid.copy(analysisVersion = MIX_ANALYSIS_VERSION + 1),
            )
        assertNull(invalidVersion.plan)
        assertEquals(CrossfadeTransitionKind.MIX, invalidVersion.kind)
        assertEquals("plan_rejected", invalidVersion.automixFallbackReason)
    }

    @Test
    fun missedTrueMixFallsBackToAdaptiveWithoutSeekingBackwards() {
        val (outgoingMix, incomingMix) = compatiblePair()
        val adaptive = adaptiveCrossfadeFadeMs(8_000L)
        val target =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 168_200L,
                speed = 1f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
            )
        assertNull(target.plan)
        assertEquals(CrossfadeTransitionKind.MIX, target.kind)
        assertEquals("missed", target.automixFallbackReason)
        assertEquals(adaptive.fadeMs, target.fadeMs)
        assertEquals(
            crossfadeStartDelayMs(180_000L, 168_200L, 1f, adaptive.fadeMs),
            target.delayMs,
        )
        assertTrue(target.delayMs >= 0L)
    }

    @Test
    fun positionInsideTrueMixToleranceStartsImmediately() {
        val (outgoingMix, incomingMix) = compatiblePair()
        val target =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 168_000L + MIX_TRANSITION_START_TOLERANCE_MS,
                speed = 1f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
            )
        assertTrue(target.trueMix)
        assertEquals(CrossfadeTransitionKind.MIX, target.kind)
        assertEquals(0L, target.delayMs)
        val missed =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 168_001L + MIX_TRANSITION_START_TOLERANCE_MS,
                speed = 1f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
            )
        assertNull(missed.plan)
        assertEquals(CrossfadeTransitionKind.MIX, missed.kind)
        assertEquals("missed", missed.automixFallbackReason)
        // Early positions still wait the exact remaining residual.
        val early =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 167_950L,
                speed = 1f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
            )
        assertTrue(early.trueMix)
        assertEquals(50L, early.delayMs)
    }

    @Test
    fun prepareFailureFallsBackToAdaptiveAndInvalidPlansNeverPrepare() {
        val (outgoingMix, incomingMix) = compatiblePair()
        var calls = 0
        val failed =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 0L,
                speed = 1f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = incomingMix,
                prepareTrueMix = {
                    calls++
                    false
                },
            )
        assertEquals(1, calls)
        assertNull(failed.plan)
        assertEquals(CrossfadeTransitionKind.MIX, failed.kind)
        assertEquals("prepare_failed", failed.automixFallbackReason)
        assertEquals(8_000L, failed.fadeMs)
        assertEquals(172_000L, failed.delayMs)
        assertFalse(failed.adaptive)

        val invalid =
            resolveCrossfadeTransition(
                configuredFadeMs = 8_000L,
                durationMs = 180_000L,
                positionMs = 0L,
                speed = 1f,
                mixActive = true,
                outgoingMix = outgoingMix,
                incomingMix = analysis(bpm = 170.0),
                prepareTrueMix = {
                    calls++
                    true
                },
            )
        assertNull(invalid.plan)
        assertEquals(CrossfadeTransitionKind.MIX, invalid.kind)
        assertEquals(1, calls)
        assertEquals("plan_rejected", invalid.automixFallbackReason)
    }
}
