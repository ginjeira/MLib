package app.spotygram

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.round

const val ENVELOPE_ANALYSIS_VERSION = 1
const val ENVELOPE_WINDOW_MS = 50
const val ENVELOPE_SILENCE_THRESHOLD_DBFS = -50.0
const val ENVELOPE_BOUNDARY_WINDOW_LIMIT = 600
const val ENVELOPE_TAIL_FADE_CAP_MS = 10_000L

private const val ENVELOPE_EPSILON = 1e-12
private const val ENVELOPE_DEFAULT_BODY_DBFS = -120.0
private const val ENVELOPE_HEAD_ATTACK_DROP_DB = 6.0
private const val ENVELOPE_TAIL_FADE_DROP_DB = 6.0
private const val ADAPTIVE_CROSSFADE_MIN_MS = 1_000L
private const val ADAPTIVE_CROSSFADE_INCOMING_PAD_MS = 500L
private const val ADAPTIVE_CROSSFADE_LOUDNESS_DELTA = 8.0
private const val ADAPTIVE_CROSSFADE_LOUDNESS_BOOST = 1.10

data class TrackEnvelopeSummary(
    val headSilenceMs: Long = 0L,
    val headAttackMs: Long = 0L,
    val tailSilenceMs: Long = 0L,
    val tailFadeMs: Long = 0L,
    val bodyRmsDbfs: Double = ENVELOPE_DEFAULT_BODY_DBFS,
    val durationMs: Long = 0L,
    val analysisVersion: Int = ENVELOPE_ANALYSIS_VERSION,
)

data class AdaptiveCrossfadeDecision(val fadeMs: Long, val adaptive: Boolean)

private data class EnvelopeWindow(val dbfs: Double, val frames: Int)

class EnvelopeMeter(val sampleRate: Int, val channels: Int) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(channels > 0) { "channels must be positive" }
    }

    private val windowFrames: Int =
        (((sampleRate.toLong() * ENVELOPE_WINDOW_MS) / 1_000L).toInt()).coerceAtLeast(1)
    private val headWindows = ArrayList<EnvelopeWindow>()
    private val tailWindows = ArrayDeque<EnvelopeWindow>()

    private var currentFrames = 0
    private var currentEnergy = 0.0
    private var framesSeen = 0L
    private var totalWindows = 0L
    private var totalWindowEnergy = 0.0
    private var activeWindowEnergy = 0.0
    private var activeWindowCount = 0L
    private var finished = false
    private var cached: TrackEnvelopeSummary? = null

    fun accept(samples: FloatArray, frames: Int) {
        check(!finished) { "EnvelopeMeter.accept() called after finish()" }
        require(frames >= 0) { "frames must be non-negative" }
        require(samples.size.toLong() >= frames.toLong() * channels.toLong()) {
            "samples array too short: need ${frames.toLong() * channels.toLong()}, have ${samples.size}"
        }
        val channelCount = channels
        var frame = 0
        while (frame < frames) {
            val base = frame * channelCount
            var energy = 0.0
            var channel = 0
            while (channel < channelCount) {
                val raw = samples[base + channel]
                val value = if (raw.isFinite()) raw.toDouble() else 0.0
                energy += value * value
                channel++
            }
            currentEnergy += energy / channelCount
            currentFrames++
            framesSeen++
            if (currentFrames >= windowFrames) finalizeWindow()
            frame++
        }
    }

    fun finish(): TrackEnvelopeSummary {
        cached?.let { return it }
        finished = true
        if (currentFrames > 0) finalizeWindow()

        val durationMs = framesToMs(framesSeen)
        val bodyMeanSquare =
            when {
                activeWindowCount > 0L -> activeWindowEnergy / activeWindowCount.toDouble()
                totalWindows > 0L -> totalWindowEnergy / totalWindows.toDouble()
                else -> 0.0
            }
        val bodyRmsDbfs = meanSquareToDbfs(bodyMeanSquare)

        val headSilenceMs =
            if (activeWindowCount == 0L) {
                durationMs
            } else {
                var silentFrames = 0L
                for (window in headWindows) {
                    if (window.dbfs <= ENVELOPE_SILENCE_THRESHOLD_DBFS) {
                        silentFrames += window.frames
                    } else {
                        break
                    }
                }
                framesToMs(silentFrames).coerceIn(0L, durationMs)
            }

        var headAttackMs = 0L
        if (activeWindowCount > 0L) {
            val attackThreshold = bodyRmsDbfs - ENVELOPE_HEAD_ATTACK_DROP_DB
            var firstActiveIndex = -1
            for (index in headWindows.indices) {
                if (headWindows[index].dbfs > ENVELOPE_SILENCE_THRESHOLD_DBFS) {
                    firstActiveIndex = index
                    break
                }
            }
            if (firstActiveIndex >= 0 && headWindows[firstActiveIndex].dbfs < attackThreshold) {
                var attackFrames = 0L
                var index = firstActiveIndex
                while (index < headWindows.size) {
                    val window = headWindows[index]
                    if (window.dbfs >= attackThreshold) break
                    attackFrames += window.frames
                    index++
                }
                headAttackMs = framesToMs(attackFrames)
            }
            val maxAttack = (durationMs - headSilenceMs).coerceAtLeast(0L)
            headAttackMs = headAttackMs.coerceIn(0L, maxAttack)
        }

        val tailSequence = tailWindows.toList()
        var trailingSilentCount = 0
        val tailSilenceMs =
            if (activeWindowCount == 0L) {
                durationMs
            } else {
                var silentFrames = 0L
                for (index in tailSequence.indices.reversed()) {
                    val window = tailSequence[index]
                    if (window.dbfs <= ENVELOPE_SILENCE_THRESHOLD_DBFS) {
                        silentFrames += window.frames
                        trailingSilentCount++
                    } else {
                        break
                    }
                }
                framesToMs(silentFrames).coerceIn(0L, durationMs)
            }

        var tailFadeMs = 0L
        if (activeWindowCount > 0L) {
            val fadeThreshold = bodyRmsDbfs - ENVELOPE_TAIL_FADE_DROP_DB
            var index = tailSequence.size - 1 - trailingSilentCount
            var fadeFrames = 0L
            while (index >= 0) {
                val window = tailSequence[index]
                if (
                    window.dbfs > ENVELOPE_SILENCE_THRESHOLD_DBFS &&
                        window.dbfs < fadeThreshold
                ) {
                    fadeFrames += window.frames
                    index--
                } else {
                    break
                }
            }
            val maxFade = (durationMs - tailSilenceMs).coerceAtLeast(0L)
            tailFadeMs =
                framesToMs(fadeFrames)
                    .coerceAtMost(ENVELOPE_TAIL_FADE_CAP_MS)
                    .coerceAtMost(maxFade)
        }

        val result =
            TrackEnvelopeSummary(
                headSilenceMs = headSilenceMs,
                headAttackMs = headAttackMs,
                tailSilenceMs = tailSilenceMs,
                tailFadeMs = tailFadeMs,
                bodyRmsDbfs = bodyRmsDbfs,
                durationMs = durationMs,
                analysisVersion = ENVELOPE_ANALYSIS_VERSION,
            )
        cached = result
        return result
    }

    private fun finalizeWindow() {
        val frames = currentFrames
        if (frames <= 0) return
        val meanSquare =
            (currentEnergy / frames.toDouble()).let {
                if (it.isFinite() && it > 0.0) it else 0.0
            }
        val dbfs = meanSquareToDbfs(meanSquare)
        val window = EnvelopeWindow(dbfs, frames)
        if (headWindows.size < ENVELOPE_BOUNDARY_WINDOW_LIMIT) headWindows.add(window)
        tailWindows.addLast(window)
        while (tailWindows.size > ENVELOPE_BOUNDARY_WINDOW_LIMIT) tailWindows.removeFirst()
        totalWindows++
        totalWindowEnergy += meanSquare
        if (dbfs > ENVELOPE_SILENCE_THRESHOLD_DBFS) {
            activeWindowEnergy += meanSquare
            activeWindowCount++
        }
        currentFrames = 0
        currentEnergy = 0.0
    }

    private fun framesToMs(frames: Long): Long {
        if (frames <= 0L) return 0L
        val rate = sampleRate.toLong()
        val wholeSeconds = frames / rate
        if (wholeSeconds > Long.MAX_VALUE / 1_000L) return Long.MAX_VALUE
        val remainder = frames % rate
        return wholeSeconds * 1_000L + (remainder * 1_000L) / rate
    }

    private fun meanSquareToDbfs(meanSquare: Double): Double {
        val safe = if (meanSquare.isFinite() && meanSquare > 0.0) meanSquare else 0.0
        if (safe <= 0.0) return ENVELOPE_DEFAULT_BODY_DBFS
        val dbfs = 10.0 * log10(safe + ENVELOPE_EPSILON)
        return if (dbfs.isFinite()) dbfs.coerceAtLeast(ENVELOPE_DEFAULT_BODY_DBFS) else 0.0
    }
}

fun adaptiveCrossfadeFadeMs(
    configuredFadeMs: Long,
    outgoing: TrackEnvelopeSummary? = null,
    incoming: TrackEnvelopeSummary? = null,
    outgoingLufs: Float? = null,
    incomingLufs: Float? = null,
): AdaptiveCrossfadeDecision {
    if (configuredFadeMs <= 0L) return AdaptiveCrossfadeDecision(0L, false)
    val base = configuredFadeMs
    if (outgoing == null && incoming == null) {
        return AdaptiveCrossfadeDecision(base, false)
    }
    val minimum = base.coerceAtMost(ADAPTIVE_CROSSFADE_MIN_MS).coerceAtLeast(1L)
    var target = base.toDouble()

    if (outgoing != null) {
        val tailSilence = outgoing.tailSilenceMs.coerceIn(0L, base)
        val tailFade = outgoing.tailFadeMs.coerceIn(0L, base)
        val halfFade = tailFade / 2L
        val cue = if (tailSilence > base - halfFade) base else tailSilence + halfFade
        target = (base - cue).coerceAtLeast(0L).toDouble()
    }

    if (incoming != null) {
        val headSilence = incoming.headSilenceMs.coerceIn(0L, base)
        val floor =
            if (headSilence >= base - ADAPTIVE_CROSSFADE_INCOMING_PAD_MS) {
                base
            } else {
                (headSilence + ADAPTIVE_CROSSFADE_INCOMING_PAD_MS).coerceAtMost(base)
            }
        if (target < floor.toDouble()) target = floor.toDouble()
    }

    val outLufs = outgoingLufs?.takeIf { it.isFinite() }?.toDouble()
    val inLufs = incomingLufs?.takeIf { it.isFinite() }?.toDouble()
    if (
        outLufs != null &&
            inLufs != null &&
            abs(outLufs - inLufs) >= ADAPTIVE_CROSSFADE_LOUDNESS_DELTA
    ) {
        target = (target * ADAPTIVE_CROSSFADE_LOUDNESS_BOOST).coerceAtMost(base.toDouble())
    }

    val clamped = target.coerceIn(minimum.toDouble(), base.toDouble())
    val quantizedSteps = round(clamped / CROSSFADE_STEP_MS.toDouble())
    val quantizedDouble = quantizedSteps * CROSSFADE_STEP_MS.toDouble()
    val quantized = if (quantizedDouble.isFinite()) quantizedDouble.toLong() else base
    val fadeMs = quantized.coerceIn(minimum, base)
    return AdaptiveCrossfadeDecision(fadeMs, true)
}
