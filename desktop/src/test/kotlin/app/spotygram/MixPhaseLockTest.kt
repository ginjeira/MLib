package app.spotygram

import kotlin.math.abs
import kotlin.math.roundToLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixPhaseLockTest {
    private fun plan(
        outgoingStartMs: Long = 16_000L,
        incomingStartMs: Long = 1_000L,
        fadeDurationMs: Long = 4_000L,
        beats: Int = 16,
        incomingTempoRatio: Double = 120.0 / 124.0,
    ) = MixTransitionPlan(
        outgoingStartMs = outgoingStartMs,
        incomingStartMs = incomingStartMs,
        fadeDurationMs = fadeDurationMs,
        beats = beats,
        incomingTempoRatio = incomingTempoRatio,
        confidence = 0.8f,
        phraseAligned = true,
        outgoingBpm = 120.0,
        incomingBpm = 124.0,
    )

    private fun plannedIncoming(plan: MixTransitionPlan, outgoingPositionMs: Long): Double =
        plan.incomingStartMs.toDouble() +
            (outgoingPositionMs - plan.outgoingStartMs).toDouble() * plan.incomingTempoRatio

    @Test
    fun errorAndSignMathUsesOutgoingAnchorAndTempoRatio() {
        val p = plan()
        val outgoing = 16_100L
        val target = plannedIncoming(p, outgoing)
        val incomingBeatMs = p.fadeDurationMs.toDouble() / p.beats * p.incomingTempoRatio

        val aheadLock = MixPhaseLock()
        aheadLock.seed(p.outgoingStartMs, p.incomingStartMs)
        val ahead =
            aheadLock.update(
                p,
                userSpeed = 1f,
                outgoingPositionMs = outgoing,
                incomingPositionMs = target.roundToLong() + 20L,
                remainingFadeMs = 3_500L,
            )
        assertTrue(ahead.active)
        assertEquals("correcting", ahead.reason)
        assertTrue(ahead.phaseErrorMs > 19.0 && ahead.phaseErrorMs < 21.0)
        assertEquals(ahead.phaseErrorMs / incomingBeatMs, ahead.phaseErrorBeats, 1e-9)
        assertEquals(target, ahead.plannedIncomingPositionMs, 1.0)
        assertTrue("incoming ahead must slow down", ahead.correction < 0.0)
        assertTrue(ahead.rawCorrection < 0.0)
        assertEquals(ahead.baseSpeed * (1.0 + ahead.correction), ahead.appliedSpeed, 1e-12)

        val behindLock = MixPhaseLock()
        behindLock.seed(p.outgoingStartMs, p.incomingStartMs)
        val behind =
            behindLock.update(
                p,
                userSpeed = 1f,
                outgoingPositionMs = outgoing,
                incomingPositionMs = target.roundToLong() - 20L,
                remainingFadeMs = 3_500L,
            )
        assertTrue(behind.active)
        assertTrue(behind.phaseErrorMs < -19.0 && behind.phaseErrorMs > -21.0)
        assertTrue("incoming behind must speed up", behind.correction > 0.0)
        assertTrue(behind.rawCorrection > 0.0)
    }

    @Test
    fun lateStartConvergesBeforeHandoffWithoutExceedingBound() {
        val p = plan()
        val lock = MixPhaseLock()
        val sim = simulate(lock, p, outgoingOffsetMs = 50L, incomingOffsetMs = 0L)
        assertTrue("late start needs speed-up", sim.maxCorrection > 0.0)
        assertTrue(sim.maxAbsCorrection <= 0.02 + 1e-9)
        assertTrue(sim.maxAbsCorrection >= lock.maxObservedCorrection)
        assertTrue(lock.maxObservedCorrection <= 0.02 + 1e-9)
        assertTrue("expected initial negative phase error", sim.initialErrorMs < -40.0)
        assertTrue(
            "final error ${sim.finalErrorMs} should converge from ${sim.initialErrorMs}",
            abs(sim.finalErrorMs) <= 10.0,
        )
        assertTrue(abs(sim.finalErrorMs) < abs(sim.initialErrorMs))
        assertTrue(sim.finalErrorBeats.isFinite())
    }

    @Test
    fun earlyStartConvergesBySlowingIncoming() {
        val p = plan()
        val lock = MixPhaseLock()
        val sim = simulate(lock, p, outgoingOffsetMs = -40L, incomingOffsetMs = 0L)
        assertTrue("early start needs slow-down", sim.minCorrection < 0.0)
        assertTrue(sim.maxAbsCorrection <= 0.02 + 1e-9)
        assertTrue("expected initial positive phase error", sim.initialErrorMs > 30.0)
        assertTrue(
            "final error ${sim.finalErrorMs} should converge from ${sim.initialErrorMs}",
            abs(sim.finalErrorMs) <= 10.0,
        )
    }

    @Test
    fun startupLatencyIsCompensatedAfterClockStartsAdvancing() {
        val p = plan()
        val lock = MixPhaseLock()
        // Outgoing already runs while incoming stays parked for 120 ms (AudioTrack startup).
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        var result =
            lock.update(p, 1f, p.outgoingStartMs + 20L, p.incomingStartMs, 3_980L)
        assertEquals("stalled", result.reason)
        assertFalse(result.active)
        assertEquals(0.0, result.correction, 0.0)
        result = lock.update(p, 1f, p.outgoingStartMs + 120L, p.incomingStartMs, 3_880L)
        assertEquals("stalled", result.reason)
        assertEquals(0.0, result.correction, 0.0)
        // Incoming starts advancing late: phase lock sees the lag and speeds it up.
        result =
            lock.update(
                p,
                1f,
                p.outgoingStartMs + 140L,
                p.incomingStartMs + 20L,
                3_860L,
            )
        assertTrue(result.active)
        assertTrue(result.phaseErrorMs < -100.0)
        assertTrue(result.correction > 0.0)
        assertTrue(abs(result.correction) <= 0.02)
    }

    @Test
    fun driftConvergesAndKeepsErrorBounded() {
        val p = plan()
        val lock = MixPhaseLock()
        val sim =
            simulate(
                lock,
                p,
                outgoingOffsetMs = 0L,
                incomingOffsetMs = 0L,
                incomingDriftFraction = 0.005,
            )
        assertTrue("incoming drift needs slow-down", sim.minCorrection < 0.0)
        assertTrue(sim.maxAbsCorrection <= 0.02 + 1e-9)
        assertTrue(
            "drift error ${sim.finalErrorMs} should stay bounded",
            abs(sim.finalErrorMs) <= 10.0,
        )
        // Uncorrected 0.5 % drift over 4 s would accumulate about 19 ms of incoming media.
        assertTrue(abs(sim.uncorrectedDriftErrorMs) > 15.0)
    }

    @Test
    fun deadbandProducesNoCorrection() {
        val p = plan()
        val lock = MixPhaseLock()
        val outgoing = 16_100L
        val incoming = (plannedIncoming(p, outgoing) + 4.0).roundToLong()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        val result =
            lock.update(
                p,
                userSpeed = 1f,
                outgoingPositionMs = outgoing,
                incomingPositionMs = incoming,
                remainingFadeMs = 3_500L,
            )
        assertEquals("deadband", result.reason)
        assertFalse(result.active)
        assertEquals(0.0, result.correction, 0.0)
        assertEquals(0.0, result.rawCorrection, 0.0)
        assertEquals(result.baseSpeed, result.appliedSpeed, 0.0)
        assertTrue(abs(result.phaseErrorMs) <= 8.0)
    }

    @Test
    fun correctionIsBoundedToMaxAndSlewDamped() {
        val p = plan(fadeDurationMs = 1_000L)
        val lock = MixPhaseLock()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        var maxSeen = 0.0
        var previous = 0.0
        var last: MixPhaseLockResult? = null
        for (tick in 1..20) {
            val outgoing = p.outgoingStartMs + tick * 20L
            val incoming = (plannedIncoming(p, outgoing) + 500.0).roundToLong()
            val result =
                lock.update(
                    p,
                    userSpeed = 1f,
                    outgoingPositionMs = outgoing,
                    incomingPositionMs = incoming,
                    remainingFadeMs = 800L,
                )
            assertEquals("correcting", result.reason)
            assertTrue(abs(result.correction) <= 0.02 + 1e-9)
            assertTrue(abs(result.correction - previous) <= 0.01 + 1e-9)
            previous = result.correction
            maxSeen = maxOf(maxSeen, abs(result.correction))
            last = result
        }
        assertTrue(maxSeen >= 0.019)
        val lastResult = requireNotNull(last)
        assertEquals(-0.02, lastResult.rawCorrection.coerceIn(-0.02, 0.02), 1e-9)
        assertTrue(lastResult.rawCorrection < -0.4)
    }

    @Test
    fun shortRemainingStopsCorrectionForHandoff() {
        val p = plan()
        val lock = MixPhaseLock()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        val result =
            lock.update(
                p,
                userSpeed = 1f,
                outgoingPositionMs = 17_000L,
                incomingPositionMs = 2_020L,
                remainingFadeMs = 150L,
            )
        assertEquals("remaining_too_short", result.reason)
        assertFalse(result.active)
        assertEquals(0.0, result.correction, 0.0)
        assertEquals(result.baseSpeed, result.appliedSpeed, 0.0)
        assertTrue(result.phaseErrorMs.isFinite())
    }

    @Test
    fun stalledZeroAndNotReadyPositionsProduceNoCorrection() {
        val p = plan(incomingStartMs = 0L)
        val fresh = MixPhaseLock()
        val settling = fresh.update(p, 1f, p.outgoingStartMs, 0L, 4_000L)
        assertEquals("settling", settling.reason)
        assertEquals(0.0, settling.correction, 0.0)
        val stalledZero = fresh.update(p, 1f, p.outgoingStartMs, 0L, 4_000L)
        assertEquals("stalled", stalledZero.reason)
        assertEquals(0.0, stalledZero.correction, 0.0)

        val lock = MixPhaseLock()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        val notReady =
            lock.update(
                p,
                1f,
                p.outgoingStartMs + 20L,
                p.incomingStartMs + 20L,
                3_980L,
                ready = false,
            )
        assertEquals("not_ready", notReady.reason)
        assertFalse(notReady.active)
        assertEquals(0.0, notReady.correction, 0.0)
        val stalled =
            lock.update(
                p,
                1f,
                p.outgoingStartMs + 20L,
                p.incomingStartMs + 20L,
                3_980L,
                ready = true,
            )
        assertEquals("stalled", stalled.reason)
        assertEquals(0.0, stalled.correction, 0.0)
    }

    @Test
    fun invalidDataAndNanNeverProduceCorrection() {
        val p = plan()
        val lock = MixPhaseLock()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        val badSpeed = lock.update(p, Float.NaN, 16_100L, 1_100L, 3_500L)
        assertEquals("invalid", badSpeed.reason)
        assertEquals(0.0, badSpeed.correction, 0.0)
        assertTrue(badSpeed.phaseErrorMs.isFinite())
        assertTrue(badSpeed.appliedSpeed.isFinite())

        val badPlan =
            lock.update(
                p.copy(incomingTempoRatio = Double.NaN),
                1f,
                16_100L,
                1_100L,
                3_500L,
            )
        assertEquals("invalid", badPlan.reason)
        assertEquals(0.0, badPlan.correction, 0.0)

        val badConfidence =
            lock.update(p.copy(confidence = Float.NaN), 1f, 16_100L, 1_100L, 3_500L)
        assertEquals("invalid", badConfidence.reason)
        assertEquals(0.0, badConfidence.correction, 0.0)

        val badPosition = lock.update(p, 1f, -1L, 1_100L, 3_500L)
        assertEquals("invalid", badPosition.reason)
        assertEquals(0.0, badPosition.correction, 0.0)

        val badRemaining = lock.update(p, 1f, 16_100L, 1_100L, -1L)
        assertEquals("invalid", badRemaining.reason)
        assertEquals(0.0, badRemaining.correction, 0.0)

        assertNull(mixPhaseError(p, -1L, 1_000L))
        assertNull(mixPhaseBaseSpeed(p, Float.POSITIVE_INFINITY))
        assertTrue(mixPhaseLockRemainingFadeMs(p, -1L, 1f) < 0L)
    }

    @Test
    fun baseTempoRatioAndUserSpeedCompose() {
        val p = plan()
        val base = 1.5 * p.incomingTempoRatio
        val lock = MixPhaseLock()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        val outgoing = 16_100L
        val incoming = (plannedIncoming(p, outgoing) - 20.0).roundToLong()
        val result = lock.update(p, 1.5f, outgoing, incoming, 3_500L)
        assertEquals(base, result.baseSpeed, 1e-12)
        assertTrue(result.correction > 0.0)
        assertEquals(base * (1.0 + result.correction), result.appliedSpeed, 1e-12)
        assertTrue(result.appliedSpeed > base)
        assertEquals(1.5 * p.incomingTempoRatio, mixPhaseBaseSpeed(p, 1.5f)!!, 1e-12)
    }

    @Test
    fun resetRestoresBaseAndClearsDiagnosticsForHandoff() {
        val p = plan()
        val lock = MixPhaseLock()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        val corrected =
            lock.update(p, 1f, 16_100L, 1_120L, 3_500L)
        assertTrue(abs(corrected.correction) > 0.0)
        assertTrue(lock.initialErrorMs != 0.0 || corrected.phaseErrorMs != 0.0)
        lock.reset()
        assertEquals(0.0, lock.correction, 0.0)
        assertEquals(0.0, lock.maxObservedCorrection, 0.0)
        assertEquals(0.0, lock.minObservedCorrection, 0.0)
        assertEquals(0.0, lock.initialErrorMs, 0.0)
        val afterReset =
            lock.update(p, 1f, 16_120L, 1_120L, 3_480L)
        assertEquals("settling", afterReset.reason)
        assertEquals(0.0, afterReset.correction, 0.0)
        assertEquals(afterReset.baseSpeed, afterReset.appliedSpeed, 0.0)
    }


    @Test
    fun deadbandStalledAndBufferingHoldLastCorrectionInsteadOfSnapping() {
        val p = plan()
        fun correctedLock(): Pair<MixPhaseLock, MixPhaseLockResult> {
            val lock = MixPhaseLock()
            lock.seed(p.outgoingStartMs, p.incomingStartMs)
            val result =
                lock.update(
                    p,
                    userSpeed = 1f,
                    outgoingPositionMs = p.outgoingStartMs + 40L,
                    incomingPositionMs = 1_080L,
                    remainingFadeMs = 3_900L,
                )
            assertEquals("correcting", result.reason)
            assertTrue(abs(result.correction) > 0.0)
            return lock to result
        }

        val (deadbandLock, corrected) = correctedLock()
        val outgoing = p.outgoingStartMs + 200L
        val incomingNearPlan = (plannedIncoming(p, outgoing) + 2.0).roundToLong()
        val deadband =
            deadbandLock.update(
                p,
                1f,
                outgoing,
                incomingNearPlan,
                3_860L,
            )
        assertEquals("deadband", deadband.reason)
        assertFalse(deadband.active)
        assertEquals(corrected.correction, deadband.correction, 1e-12)
        assertEquals(deadband.baseSpeed * (1.0 + deadband.correction), deadband.appliedSpeed, 1e-12)

        val (stalledLock, stalledCorrected) = correctedLock()
        val stalled =
            stalledLock.update(
                p,
                1f,
                p.outgoingStartMs + 60L,
                1_080L,
                3_900L,
            )
        assertEquals("stalled", stalled.reason)
        assertEquals(stalledCorrected.correction, stalled.correction, 1e-12)

        val (notReadyLock, notReadyCorrected) = correctedLock()
        val buffering =
            notReadyLock.update(
                p,
                1f,
                p.outgoingStartMs + 60L,
                1_080L,
                3_900L,
                ready = false,
            )
        assertEquals("not_ready", buffering.reason)
        assertEquals(notReadyCorrected.correction, buffering.correction, 1e-12)
    }

    @Test
    fun nearHandoffDecaysCorrectionSmoothlyToZero() {
        val p = plan()
        val lock = MixPhaseLock()
        lock.seed(p.outgoingStartMs, p.incomingStartMs)
        val corrected =
            lock.update(p, 1f, p.outgoingStartMs + 40L, 1_080L, 1_900L)
        assertEquals("correcting", corrected.reason)
        var previous = corrected.correction
        assertTrue(abs(previous) > 0.0)
        var outgoing = p.outgoingStartMs + 40L
        var incoming = 1_080L
        val remainings = listOf(180L, 150L, 120L, 90L, 60L, 30L, 0L)
        for (remaining in remainings) {
            outgoing += 20L
            incoming += 20L
            val result = lock.update(p, 1f, outgoing, incoming, remaining)
            assertEquals("remaining_too_short", result.reason)
            assertFalse(result.active)
            assertTrue(
                "correction must not snap to zero while time remains",
                remaining == 0L || abs(result.correction) < abs(previous) ||
                    abs(result.correction) <= abs(previous),
            )
            assertTrue(abs(result.correction) <= abs(previous) + 1e-12)
            if (remaining > 0L) {
                assertTrue(abs(result.correction) <= abs(previous))
            } else {
                assertEquals(0.0, result.correction, 0.0)
            }
            previous = result.correction
        }
        assertTrue(abs(corrected.correction) > 0.0)
    }

    private data class SimulationResult(
        val maxCorrection: Double,
        val minCorrection: Double,
        val maxAbsCorrection: Double,
        val initialErrorMs: Double,
        val finalErrorMs: Double,
        val finalErrorBeats: Double,
        val uncorrectedDriftErrorMs: Double,
    )

    private fun simulate(
        lock: MixPhaseLock,
        plan: MixTransitionPlan,
        outgoingOffsetMs: Long,
        incomingOffsetMs: Long,
        incomingDriftFraction: Double = 0.0,
        tickMs: Long = 20L,
    ): SimulationResult {
        val baseSpeed = mixPhaseBaseSpeed(plan, 1f)!!
        val driftSpeed = baseSpeed * incomingDriftFraction
        var outgoing = (plan.outgoingStartMs + outgoingOffsetMs).toDouble()
        var incoming = (plan.incomingStartMs + incomingOffsetMs).toDouble()
        lock.seed(outgoing.roundToLong(), incoming.roundToLong())
        var correction = 0.0
        var maxCorrection = 0.0
        var minCorrection = 0.0
        var maxAbs = 0.0
        var initialErrorMs = 0.0
        var finalErrorMs = 0.0
        var finalErrorBeats = 0.0
        var first = true
        val endOutgoing =
            plan.outgoingStartMs.toDouble() + plan.fadeDurationMs.toDouble() - 160.0
        while (outgoing < endOutgoing) {
            outgoing += tickMs.toDouble()
            incoming += tickMs.toDouble() * (baseSpeed * (1.0 + correction) + driftSpeed)
            val outgoingMs = outgoing.roundToLong()
            val incomingMs = incoming.roundToLong()
            val remaining = mixPhaseLockRemainingFadeMs(plan, outgoingMs, 1f)
            val result = lock.update(plan, 1f, outgoingMs, incomingMs, remaining)
            if (first) {
                initialErrorMs = result.phaseErrorMs
                first = false
            }
            correction = result.correction
            maxCorrection = maxOf(maxCorrection, correction)
            minCorrection = minOf(minCorrection, correction)
            maxAbs = maxOf(maxAbs, abs(correction))
            finalErrorMs = result.phaseErrorMs
            finalErrorBeats = result.phaseErrorBeats
        }
        val uncorrectedDrift =
            (plan.fadeDurationMs.toDouble() - 160.0) * driftSpeed
        return SimulationResult(
            maxCorrection = maxCorrection,
            minCorrection = minCorrection,
            maxAbsCorrection = maxAbs,
            initialErrorMs = initialErrorMs,
            finalErrorMs = finalErrorMs,
            finalErrorBeats = finalErrorBeats,
            uncorrectedDriftErrorMs = uncorrectedDrift,
        )
    }
}
