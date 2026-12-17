package app.spotygram

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixTransitionTest {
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
        durationMs = durationMs,
        analysisVersion = analysisVersion,
    )

    private fun compatiblePlan(
        outgoingDurationMs: Long = 180_000L,
        configuredFadeMs: Long = 8_000L,
    ): MixTransitionPlan {
        val plan =
            planMixTransition(
                outgoing = analysis(bpm = 120.0),
                incoming = analysis(bpm = 124.0, firstDownbeatMs = 1_000L, firstAudibleMs = 400L),
                outgoingDurationMs = outgoingDurationMs,
                configuredFadeMs = configuredFadeMs,
            )
        assertNotNull(plan)
        return plan!!
    }

    @Test
    fun compatiblePairProducesBeatMatchedPhraseAlignedPlan() {
        val outgoing = analysis(bpm = 120.0)
        val incoming = analysis(bpm = 124.0, firstDownbeatMs = 1_000L, firstAudibleMs = 400L)
        val plan =
            planMixTransition(
                outgoing = outgoing,
                incoming = incoming,
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
            )
        assertNotNull(plan)
        val result = plan!!
        assertEquals(120.0 / 124.0, result.incomingTempoRatio, 1e-9)
        assertEquals(16, result.beats)
        assertEquals(8_000L, result.fadeDurationMs)
        assertEquals(0.8f, result.confidence, 0f)
        assertEquals(120.0, result.outgoingBpm, 1e-9)
        assertEquals(124.0, result.incomingBpm, 1e-9)
        assertTrue(result.phraseAligned)
        assertTrue(result.outgoingStartMs >= 0L)
        assertTrue(result.outgoingStartMs + result.fadeDurationMs <= 180_000L)
        assertEquals(168_000L, result.outgoingStartMs)
        assertEquals(1_000L, result.incomingStartMs)
        assertTrue(result.incomingStartMs >= incoming.firstAudibleMs)
        assertTrue(result.incomingStartMs + result.fadeDurationMs <= incoming.durationMs)
    }

    @Test
    fun phraseStartAlignsToLatestPhraseBoundaryBeforeTrackEnd() {
        val plan =
            planMixTransition(
                outgoing = analysis(bpm = 120.0, firstDownbeatMs = 500L),
                incoming = analysis(bpm = 120.0, firstDownbeatMs = 500L),
                outgoingDurationMs = 100_000L,
                configuredFadeMs = 8_000L,
            )!!
        // Phrase boundaries are 500, 8500, 16500, ... latest whose end fits 100000 is 88500.
        assertEquals(88_500L, plan.outgoingStartMs)
        assertTrue(plan.phraseAligned)
        assertEquals(500L, plan.incomingStartMs)
    }

    @Test
    fun shortTrackFallsBackToLatestBarBoundary() {
        val plan =
            planMixTransition(
                outgoing = analysis(bpm = 120.0),
                incoming = analysis(bpm = 120.0),
                outgoingDurationMs = 10_000L,
                configuredFadeMs = 4_000L,
            )!!
        assertEquals(4_000L, plan.fadeDurationMs)
        assertEquals(6_000L, plan.outgoingStartMs)
        assertFalse(plan.phraseAligned)
        assertTrue(plan.outgoingStartMs + plan.fadeDurationMs <= 10_000L)
    }

    @Test
    fun fadeBeatsChooseNearestOfEightSixteenAndThirtyTwoWithSixteenTieBreak() {
        val at4s =
            planMixTransition(
                analysis(bpm = 120.0),
                analysis(bpm = 120.0),
                180_000L,
                4_000L,
            )!!
        assertEquals(8, at4s.beats)
        assertEquals(4_000L, at4s.fadeDurationMs)

        val at8s =
            planMixTransition(
                analysis(bpm = 120.0),
                analysis(bpm = 120.0),
                180_000L,
                8_000L,
            )!!
        assertEquals(16, at8s.beats)
        assertEquals(8_000L, at8s.fadeDurationMs)

        // At 120 BPM (500 ms/beat), 12 s is exactly tied between 16 and 32 beats.
        val at12s =
            planMixTransition(
                analysis(bpm = 120.0),
                analysis(bpm = 120.0),
                180_000L,
                12_000L,
            )!!
        assertEquals(16, at12s.beats)
        assertEquals(8_000L, at12s.fadeDurationMs)

        val at16s =
            planMixTransition(
                analysis(bpm = 120.0),
                analysis(bpm = 120.0),
                180_000L,
                16_000L,
            )!!
        assertEquals(32, at16s.beats)
        assertEquals(16_000L, at16s.fadeDurationMs)
    }

    @Test
    fun incompatibleTempoBeyondConfiguredToleranceReturnsNull() {
        val outgoing = analysis(bpm = 120.0)
        val incoming = analysis(bpm = 128.0)
        assertNull(
            planMixTransition(
                outgoing = outgoing,
                incoming = incoming,
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 6,
            ),
        )
        assertNotNull(
            planMixTransition(
                outgoing = outgoing,
                incoming = incoming,
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 8,
            ),
        )
        assertNull(
            planMixTransition(
                outgoing = analysis(bpm = 106.0),
                incoming = analysis(bpm = 100.0),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 5,
            ),
        )
        val boundary =
            planMixTransition(
                outgoing = analysis(bpm = 106.0),
                incoming = analysis(bpm = 100.0),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 6,
            )
        assertNotNull(boundary)
        assertEquals(1.06, boundary!!.incomingTempoRatio, 1e-9)
    }

    @Test
    fun rejectsLowConfidenceInvalidVersionsAndMissingOrInvalidAnalyses() {
        val valid = analysis()
        assertNull(planMixTransition(null, valid, 180_000L, 8_000L))
        assertNull(planMixTransition(valid, null, 180_000L, 8_000L))
        assertNull(
            planMixTransition(
                valid.copy(confidence = 0.3f),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid,
                valid.copy(confidence = 0.3f),
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid,
                valid,
                180_000L,
                8_000L,
                minConfidence = 0.9f,
            ),
        )
        assertNull(
            planMixTransition(
                valid.copy(analysisVersion = MIX_ANALYSIS_VERSION - 1),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid,
                valid.copy(analysisVersion = 99),
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid.copy(bpm = Double.NaN),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid.copy(bpm = 0.0, beatPeriodMs = 0.0),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid.copy(beatPeriodMs = Double.POSITIVE_INFINITY),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid.copy(beatPeriodMs = -500.0),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid.copy(beatPeriodMs = 5_000.0),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                valid.copy(confidence = Float.NaN),
                valid,
                180_000L,
                8_000L,
            ),
        )
        assertNull(planMixTransition(valid, valid, 0L, 8_000L))
        assertNull(planMixTransition(valid, valid, 180_000L, 0L))
        assertNull(planMixTransition(valid, valid, 180_000L, -1L))
    }

    @Test
    fun rejectsInvalidPlaybackSpeedsWithoutThrowing() {
        val valid = analysis()
        for (speed in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 100f)) {
            assertNull(
                planMixTransition(
                    valid,
                    valid,
                    180_000L,
                    8_000L,
                    userSpeed = speed,
                ),
            )
        }
        assertNotNull(
            planMixTransition(valid, valid, 180_000L, 8_000L, userSpeed = 2f),
        )
    }

    @Test
    fun incomingStartsAtFirstPhraseBoundaryAfterFirstAudible() {
        val incoming =
            analysis(
                bpm = 120.0,
                firstDownbeatMs = 1_000L,
                firstAudibleMs = 2_000L,
            )
        val plan =
            planMixTransition(
                outgoing = analysis(bpm = 120.0),
                incoming = incoming,
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
            )!!
        // Phrase boundaries for this incoming are 1000, 9000, 17000, ...
        assertEquals(9_000L, plan.incomingStartMs)
        assertTrue(plan.incomingStartMs >= incoming.firstAudibleMs)
        assertTrue(plan.phraseAligned)
    }

    @Test
    fun incomingFallsBackToDownbeatBoundaryWhenPhraseDoesNotFitTail() {
        val incoming =
            analysis(
                bpm = 120.0,
                firstDownbeatMs = 1_000L,
                firstAudibleMs = 5_000L,
                durationMs = 12_000L,
            )
        val plan =
            planMixTransition(
                outgoing = analysis(bpm = 120.0),
                incoming = incoming,
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 4_000L,
            )!!
        // Next phrase boundary is 9000, but the tail only allows up to 8000; downbeats hit 5000.
        assertEquals(5_000L, plan.incomingStartMs)
        assertEquals(4_000L, plan.fadeDurationMs)
        assertFalse(plan.phraseAligned)
        assertTrue(plan.incomingStartMs + plan.fadeDurationMs <= incoming.durationMs)
    }

    @Test
    fun incomingTailReserveScalesWithTempoRatio() {
        // Outgoing 128 -> incoming 120: ratio > 1, fade 7500 ms media needs 8000 ms tail.
        val outgoingFast = analysis(bpm = 128.0)
        val slowIncoming = analysis(bpm = 120.0, firstDownbeatMs = 1_000L, firstAudibleMs = 1_000L)
        val accepted =
            planMixTransition(
                outgoing = outgoingFast,
                incoming = slowIncoming.copy(durationMs = 9_000L),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 8,
            )
        assertNotNull(accepted)
        assertEquals(7_500L, accepted!!.fadeDurationMs)
        assertEquals(128.0 / 120.0, accepted.incomingTempoRatio, 1e-9)
        assertEquals(
            8_000L,
            mixTransitionIncomingFadeMs(
                accepted.fadeDurationMs,
                accepted.incomingTempoRatio,
            ),
        )
        assertEquals(1_000L, accepted.incomingStartMs)
        assertNull(
            planMixTransition(
                outgoing = outgoingFast,
                incoming = slowIncoming.copy(durationMs = 8_999L),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 8,
            ),
        )
        assertNull(
            planMixTransition(
                outgoing = outgoingFast,
                incoming = slowIncoming.copy(durationMs = 8_500L),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 8,
            ),
        )

        // Outgoing 120 -> incoming 128: ratio < 1, fade 8000 ms media needs ceil(7500) ms tail.
        val outgoingSlow = analysis(bpm = 120.0)
        val fastIncoming =
            analysis(bpm = 128.0, firstDownbeatMs = 1_000L, firstAudibleMs = 1_000L)
        val acceptedFast =
            planMixTransition(
                outgoing = outgoingSlow,
                incoming = fastIncoming.copy(durationMs = 8_500L),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 8,
            )
        assertNotNull(acceptedFast)
        assertEquals(8_000L, acceptedFast!!.fadeDurationMs)
        assertEquals(120.0 / 128.0, acceptedFast.incomingTempoRatio, 1e-9)
        assertEquals(
            7_500L,
            mixTransitionIncomingFadeMs(
                acceptedFast.fadeDurationMs,
                acceptedFast.incomingTempoRatio,
            ),
        )
        assertEquals(1_000L, acceptedFast.incomingStartMs)
        assertNull(
            planMixTransition(
                outgoing = outgoingSlow,
                incoming = fastIncoming.copy(durationMs = 8_499L),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 8_000L,
                maxTempoPercent = 8,
            ),
        )
        assertEquals(0L, mixTransitionIncomingFadeMs(0L, 1.0))
        assertEquals(0L, mixTransitionIncomingFadeMs(8_000L, Double.NaN))
        assertEquals(0L, mixTransitionIncomingFadeMs(8_000L, 0.0))
    }

    @Test
    fun wallFadeScalesByOutgoingSpeedAndCapsToRemainingWallTime() {
        assertEquals(8_000L, mixTransitionWallFadeMs(8_000L, 1f, 180_000L, 0L))
        assertEquals(16_000L, mixTransitionWallFadeMs(8_000L, 0.5f, 180_000L, 0L))
        assertEquals(4_000L, mixTransitionWallFadeMs(8_000L, 2f, 180_000L, 0L))
        assertEquals(3_000L, mixTransitionWallFadeMs(8_000L, 1f, 20_000L, 17_000L))
        assertEquals(1_500L, mixTransitionWallFadeMs(8_000L, 2f, 20_000L, 17_000L))
        assertEquals(6_000L, mixTransitionWallFadeMs(8_000L, 0.5f, 20_000L, 17_000L))
        assertEquals(0L, mixTransitionWallFadeMs(0L, 1f, 20_000L, 0L))
        assertEquals(0L, mixTransitionWallFadeMs(8_000L, 1f, 20_000L, -1L))
        assertEquals(0L, mixTransitionWallFadeMs(8_000L, 1f, 20_000L, 20_000L))
    }

    @Test
    fun shortTrackOrInsufficientIncomingTailReturnsNull() {
        assertNull(
            planMixTransition(
                outgoing = analysis(bpm = 120.0),
                incoming = analysis(bpm = 120.0),
                outgoingDurationMs = 3_000L,
                configuredFadeMs = 8_000L,
            ),
        )
        assertNull(
            planMixTransition(
                outgoing = analysis(bpm = 120.0),
                incoming =
                    analysis(
                        bpm = 120.0,
                        firstAudibleMs = 3_000L,
                        durationMs = 6_000L,
                    ),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 4_000L,
            ),
        )
        assertNull(
            planMixTransition(
                outgoing = analysis(bpm = 120.0, durationMs = 0L),
                incoming = analysis(bpm = 120.0),
                outgoingDurationMs = 180_000L,
                configuredFadeMs = 4_000L,
            ),
        )
    }

    @Test
    fun phraseBeatsAreSanitizedToFourEightSixteenOrDefaultSixteen() {
        // Beat period 500 ms: phraseBeats=4 => 2000 ms; 8 => 4000 ms; 16 => 8000 ms.
        val four =
            planMixTransition(
                analysis(bpm = 120.0, phraseBeats = 4),
                analysis(bpm = 120.0),
                10_000L,
                4_000L,
            )!!
        assertEquals(6_000L, four.outgoingStartMs)
        assertTrue(four.phraseAligned)

        val eight =
            planMixTransition(
                analysis(bpm = 120.0, phraseBeats = 8),
                analysis(bpm = 120.0),
                14_000L,
                4_000L,
            )!!
        assertEquals(8_000L, eight.outgoingStartMs)
        assertTrue(eight.phraseAligned)

        val sanitized =
            planMixTransition(
                analysis(bpm = 120.0, phraseBeats = 32),
                analysis(bpm = 120.0),
                24_000L,
                4_000L,
            )!!
        // 32 is sanitized to 16 beats (8000 ms); latest boundary whose end fits is 16000.
        assertEquals(16_000L, sanitized.outgoingStartMs)
        assertTrue(sanitized.phraseAligned)
    }

    @Test
    fun startDelayConvertsMediaDeltaToWallTimeAndHandlesTolerance() {
        val plan = compatiblePlan().copy(outgoingStartMs = 6_000L)
        assertEquals(6_000L, mixTransitionStartDelayMs(plan, 0L, 1f))
        assertEquals(3_000L, mixTransitionStartDelayMs(plan, 0L, 2f))
        assertEquals(1_500L, mixTransitionStartDelayMs(plan, 3_000L, 2f))
        assertEquals(100L, mixTransitionStartDelayMs(plan, 5_900L, 1f))
        assertEquals(0L, mixTransitionStartDelayMs(plan, 6_000L, 1f))
        assertEquals(0L, mixTransitionStartDelayMs(plan, 6_100L, 1f, toleranceMs = 100L))
        assertNull(mixTransitionStartDelayMs(plan, 6_101L, 1f, toleranceMs = 100L))
        assertNull(mixTransitionStartDelayMs(plan, 6_500L, 1f))
        // Default late tolerance is tight (12 ms) instead of 100 ms, while early positions
        // still return the remaining residual wall delay (rounded up, never early).
        assertEquals(
            0L,
            mixTransitionStartDelayMs(plan, 6_000L + MIX_TRANSITION_START_TOLERANCE_MS, 1f),
        )
        assertNull(
            mixTransitionStartDelayMs(plan, 6_001L + MIX_TRANSITION_START_TOLERANCE_MS, 1f),
        )
        assertEquals(1L, mixTransitionStartDelayMs(plan, 5_999L, 1f))
        assertEquals(77L, mixTransitionStartDelayMs(plan, 5_900L, 1.3f))
    }

    @Test
    fun startDelayGuardsInvalidArgumentsAndPlans() {
        val plan = compatiblePlan()
        assertNull(mixTransitionStartDelayMs(plan, -1L, 1f))
        assertNull(mixTransitionStartDelayMs(plan, 0L, 0f))
        assertNull(mixTransitionStartDelayMs(plan, 0L, -2f))
        assertNull(mixTransitionStartDelayMs(plan, 0L, Float.NaN))
        assertNull(mixTransitionStartDelayMs(plan, 0L, Float.POSITIVE_INFINITY))
        assertNull(mixTransitionStartDelayMs(plan, 0L, 1f, toleranceMs = -1L))
        assertNull(mixTransitionStartDelayMs(plan.copy(fadeDurationMs = 0L), 0L, 1f))
        assertNull(mixTransitionStartDelayMs(plan.copy(outgoingStartMs = -1L), 0L, 1f))
        assertNull(mixTransitionStartDelayMs(plan.copy(incomingStartMs = -1L), 0L, 1f))
        assertNull(mixTransitionStartDelayMs(plan.copy(beats = 0), 0L, 1f))
        assertNull(
            mixTransitionStartDelayMs(plan.copy(incomingTempoRatio = Double.NaN), 0L, 1f),
        )
        assertNull(
            mixTransitionStartDelayMs(plan.copy(incomingTempoRatio = 0.0), 0L, 1f),
        )
        assertNull(mixTransitionStartDelayMs(plan.copy(confidence = Float.NaN), 0L, 1f))
    }

    @Test
    fun trueMixPositionAndTailToleranceShareOneSafeBoundary() {
        assertEquals(90L, MIX_TRANSITION_POSITION_TOLERANCE_MS)
        assertTrue(mixTransitionPositionWithinTolerance(90L))
        assertTrue(mixTransitionPositionWithinTolerance(-90L))
        assertFalse(mixTransitionPositionWithinTolerance(91L))
        assertFalse(mixTransitionPositionWithinTolerance(-91L))
        assertTrue(mixTransitionTailFits(remainingMs = 3_910L, fadeMs = 4_000L))
        assertFalse(mixTransitionTailFits(remainingMs = 3_909L, fadeMs = 4_000L))
        assertFalse(mixTransitionTailFits(remainingMs = 0L, fadeMs = 4_000L))
    }

    @Test
    fun plannerOutputNeverContainsNaNOrInfinity() {
        for (bpm in listOf(80.0, 120.0, 124.0, 140.0)) {
            for (fadeMs in listOf(2_000L, 4_000L, 8_000L, 12_000L, 20_000L, 30_000L)) {
                val plan =
                    planMixTransition(
                        analysis(bpm = 120.0),
                        analysis(bpm = bpm, firstDownbeatMs = 333L, firstAudibleMs = 120L),
                        180_000L,
                        fadeMs,
                    )
                if (plan != null) {
                    assertTrue(plan.incomingTempoRatio.isFinite())
                    assertTrue(plan.confidence.isFinite())
                    assertTrue(plan.outgoingStartMs >= 0L)
                    assertTrue(plan.incomingStartMs >= 0L)
                    assertTrue(plan.fadeDurationMs > 0L)
                    assertTrue(plan.beats in setOf(8, 16, 32))
                    assertTrue(abs(plan.incomingTempoRatio - 120.0 / bpm) < 1e-9)
                }
            }
        }
    }
}
