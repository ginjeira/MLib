package app.spotygram

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

const val MIX_ANALYSIS_VERSION = 1
const val MIX_ANALYSIS_MIN_BPM = 60.0
const val MIX_ANALYSIS_MAX_BPM = 200.0
const val MIX_ANALYSIS_MIN_CONFIDENCE = 0.35f
const val MIX_ANALYSIS_MIN_DURATION_MS = 8_000L
const val MIX_ANALYSIS_PHRASE_BEATS = 16
const val MIX_ANALYSIS_BEATS_PER_BAR = 4
const val MIX_ANALYSIS_MAX_ENVELOPE_MS = 60_000L

private const val MIX_HOP_MS_TARGET = 10.0
private const val MIX_ACTIVITY_FLOOR_ENERGY = 1e-7
private const val MIX_FIRST_AUDIBLE_RELATIVE = 1e-4
private const val MIX_MIN_ONSET_LAG_WINDOWS = 30.0
private const val MIX_MAX_LAG_HARMONICS = 3
private const val MIX_SUBHARMONIC_PENALTY = 0.35
private const val MIX_TEMPO_PRIOR_WEIGHT = 0.025
private const val MIX_TEMPO_PRIOR_CENTER_BPM = 120.0
private const val MIX_BEAT_PHASE_STEP_WINDOWS = 0.1
private const val MIX_ONSET_KERNEL_RADIUS_WINDOWS = 2.0
private const val MIX_ALIGNMENT_RADIUS_WINDOWS = 1.5

/**
 * Result of a local beat/mix analysis.
 *
 * [phraseBeats] defaults to 16 beats and the bar length is implicitly 4 beats
 * ([MIX_ANALYSIS_BEATS_PER_BAR]). [firstBeatMs] and [firstDownbeatMs] are non-negative
 * grid anchors: [firstBeatMs] lies in one beat period from track start and
 * [firstDownbeatMs] lies in one 4-beat bar period from track start.
 */
data class TrackMixAnalysis(
    val bpm: Double,
    val beatPeriodMs: Double,
    val firstBeatMs: Long,
    val firstDownbeatMs: Long,
    val firstAudibleMs: Long = 0L,
    val phraseBeats: Int = MIX_ANALYSIS_PHRASE_BEATS,
    val confidence: Float,
    val energy: Float = 0.5f,
    val durationMs: Long,
    val analysisVersion: Int = MIX_ANALYSIS_VERSION,
)

/**
 * Pure streaming beat/mix analyzer.
 *
 * Accepts interleaved float PCM chunks with the same frame convention as
 * [EnvelopeMeter]. Channels are downmixed as the average per-channel energy
 * (`sum(channel^2) / channels`), so mono, stereo and 6-channel layouts share the
 * same energy convention. Non-finite samples are treated as zero.
 *
 * Only a bounded ~10 ms energy envelope (up to [MIX_ANALYSIS_MAX_ENVELOPE_MS]) is
 * retained; full PCM is never buffered. [finish] is deterministic and returns null
 * for invalid, short, silent, noisy or low-confidence input. Invalid constructor
 * arguments and invalid [accept] calls are handled without throwing.
 */
class MixAnalyzer(val sampleRate: Int, val channels: Int) {
    private val valid = sampleRate > 0 && channels > 0
    private val hopFrames: Int =
        if (valid) (sampleRate / 100).coerceAtLeast(1) else 1
    private val hopMs: Double =
        if (valid) hopFrames.toDouble() * 1_000.0 / sampleRate.toDouble() else MIX_HOP_MS_TARGET
    private val maxEnvelopeWindows: Int =
        if (valid) {
            ceil(MIX_ANALYSIS_MAX_ENVELOPE_MS.toDouble() / hopMs).toInt().coerceAtLeast(16) + 2
        } else {
            0
        }
    private val envelope = DoubleArray(maxEnvelopeWindows)
    private var envelopeCount = 0

    private var windowEnergy = 0.0
    private var windowFrames = 0
    private var framesSeen = 0L
    private var totalWindows = 0L
    private var totalWindowEnergy = 0.0
    private var peakWindowEnergy = 0.0
    private var firstAbsoluteActivityWindow: Long? = null

    private var finished = false
    private var cached: TrackMixAnalysis? = null

    fun accept(samples: FloatArray, frames: Int) {
        if (finished || !valid) return
        if (frames <= 0) return
        val channelCount = channels
        val availableFrames = samples.size / channelCount
        val count = min(frames, availableFrames)
        if (count <= 0) return
        var frame = 0
        while (frame < count) {
            val base = frame * channelCount
            var energy = 0.0
            var channel = 0
            while (channel < channelCount) {
                val raw = samples[base + channel]
                val value = if (raw.isFinite()) raw.toDouble() else 0.0
                energy += value * value
                channel++
            }
            windowEnergy += energy / channelCount.toDouble()
            windowFrames++
            framesSeen++
            if (windowFrames >= hopFrames) finalizeWindow()
            frame++
        }
    }

    fun finish(): TrackMixAnalysis? {
        if (finished) return cached
        finished = true
        if (!valid) return null
        if (windowFrames > 0) finalizeWindow()
        cached =
            try {
                analyze()
            } catch (_: Exception) {
                null
            }
        return cached
    }

    private fun finalizeWindow() {
        val frames = windowFrames
        if (frames <= 0) return
        val meanSquare =
            (windowEnergy / frames.toDouble()).let {
                if (it.isFinite() && it > 0.0) it else 0.0
            }
        val windowIndex = totalWindows
        if (firstAbsoluteActivityWindow == null &&
            meanSquare >= MIX_ACTIVITY_FLOOR_ENERGY
        ) {
            firstAbsoluteActivityWindow = windowIndex
        }
        if (envelopeCount < envelope.size) {
            envelope[envelopeCount] = meanSquare
            envelopeCount++
        }
        totalWindows++
        totalWindowEnergy += meanSquare
        if (meanSquare > peakWindowEnergy) peakWindowEnergy = meanSquare
        windowFrames = 0
        windowEnergy = 0.0
    }

    private fun analyze(): TrackMixAnalysis? {
        val durationMs = framesToMs(framesSeen)
        if (durationMs < MIX_ANALYSIS_MIN_DURATION_MS) return null
        if (totalWindows <= 0L) return null
        if (!peakWindowEnergy.isFinite() || peakWindowEnergy <= MIX_ACTIVITY_FLOOR_ENERGY) return null
        val n = envelopeCount
        if (n < 16) return null

        val amplitude = DoubleArray(n)
        var maxAmplitude = 0.0
        for (index in 0 until n) {
            val energy = envelope[index].let { if (it.isFinite() && it > 0.0) it else 0.0 }
            val value = sqrt(energy)
            amplitude[index] = value
            if (value > maxAmplitude) maxAmplitude = value
        }
        if (maxAmplitude <= 0.0) return null

        val onset = DoubleArray(n)
        var previous = 0.0
        var totalOnsetEnergy = 0.0
        var onsetSum = 0.0
        for (index in 0 until n) {
            val delta = amplitude[index] - previous
            val value = if (delta > 0.0) delta else 0.0
            onset[index] = value
            onsetSum += value
            totalOnsetEnergy += value * value
            previous = amplitude[index]
        }
        if (!totalOnsetEnergy.isFinite() || totalOnsetEnergy <= 1e-12) return null
        val onsetMean = onsetSum / n.toDouble()
        val correlationSignal = DoubleArray(n) { onset[it] - onsetMean }

        val maxBeatPeriodWindows =
            (60_000.0 / MIX_ANALYSIS_MIN_BPM) / hopMs
        val rawMaxLag =
            ceil(maxBeatPeriodWindows * MIX_MAX_LAG_HARMONICS + 2.0).toInt()
        val maxLag = min(rawMaxLag, n - 4)
        if (maxLag < MIX_MIN_ONSET_LAG_WINDOWS.toInt()) return null

        val prefixSq = DoubleArray(n + 1)
        for (index in 0 until n) {
            prefixSq[index + 1] =
                prefixSq[index] +
                    correlationSignal[index] * correlationSignal[index]
        }
        val rInt = DoubleArray(maxLag + 1)
        rInt[0] = 1.0
        for (lag in 1..maxLag) {
            val count = n - lag
            var product = 0.0
            var index = 0
            while (index < count) {
                product += correlationSignal[index] * correlationSignal[index + lag]
                index++
            }
            val left = prefixSq[count]
            val right = prefixSq[n] - prefixSq[lag]
            val denominator = sqrt(left * right)
            rInt[lag] =
                if (denominator > 0.0 && product.isFinite()) {
                    (product / denominator).coerceIn(-1.0, 1.0)
                } else {
                    0.0
                }
        }

        fun rIntInterpolated(lag: Double): Double {
            if (!lag.isFinite()) return 0.0
            if (lag <= 0.0) return 1.0
            if (lag >= maxLag.toDouble()) {
                return if (lag == maxLag.toDouble()) rInt[maxLag] else 0.0
            }
            val low = floor(lag).toInt()
            val fraction = lag - low
            return rInt[low] * (1.0 - fraction) + rInt[low + 1] * fraction
        }

        fun rFractional(lag: Double): Double {
            if (!lag.isFinite() || lag <= 0.0) return 1.0
            if (lag >= n - 2) return 0.0
            val low = floor(lag).toInt()
            val fraction = lag - low
            val count = if (fraction > 1e-12) n - low - 1 else n - low
            if (count <= 4) return 0.0
            var product = 0.0
            var left = 0.0
            var right = 0.0
            var index = 0
            if (fraction <= 1e-12) {
                while (index < count) {
                    val a = correlationSignal[index]
                    val b = correlationSignal[index + low]
                    product += a * b
                    left += a * a
                    right += b * b
                    index++
                }
            } else {
                val inverse = 1.0 - fraction
                while (index < count) {
                    val a = correlationSignal[index]
                    val b =
                        correlationSignal[index + low] * inverse +
                            correlationSignal[index + low + 1] * fraction
                    product += a * b
                    left += a * a
                    right += b * b
                    index++
                }
            }
            val denominator = sqrt(left * right)
            return if (denominator > 0.0 && product.isFinite()) {
                (product / denominator).coerceIn(-1.0, 1.0)
            } else {
                0.0
            }
        }

        fun harmonicAutocorrelation(
            bpm: Double,
            fractional: Boolean,
        ): Double {
            if (!bpm.isFinite() || bpm <= 0.0) return -1.0
            val periodWindows = 60_000.0 / (bpm * hopMs)
            var weightedSum = 0.0
            var weightSum = 0.0
            for (harmonic in 1..MIX_MAX_LAG_HARMONICS) {
                val lag = periodWindows * harmonic
                if (lag < maxLag && lag < n - 2) {
                    val weight = 1.0 / (harmonic.toDouble() * harmonic.toDouble())
                    val value =
                        if (fractional) rFractional(lag) else rIntInterpolated(lag)
                    weightedSum += weight * value
                    weightSum += weight
                }
            }
            if (weightSum <= 0.0) return -1.0
            var score = weightedSum / weightSum
            val half = periodWindows * 0.5
            if (half >= MIX_MIN_ONSET_LAG_WINDOWS && half < maxLag && half < n - 2) {
                val halfValue =
                    if (fractional) rFractional(half) else rIntInterpolated(half)
                if (halfValue > 0.0) score -= MIX_SUBHARMONIC_PENALTY * halfValue
            }
            val ratio = bpm / MIX_TEMPO_PRIOR_CENTER_BPM
            if (ratio > 0.0) {
                val logRatio = ln(ratio) / ln(2.0)
                score += MIX_TEMPO_PRIOR_WEIGHT * exp(-0.5 * logRatio * logRatio)
            }
            return score
        }

        var bestBpm = MIX_ANALYSIS_MIN_BPM
        var bestScore = -Double.MAX_VALUE
        val coarseSteps =
            ((MIX_ANALYSIS_MAX_BPM - MIX_ANALYSIS_MIN_BPM) / 0.25).toInt()
        for (step in 0..coarseSteps) {
            val bpm = MIX_ANALYSIS_MIN_BPM + step * 0.25
            val score = harmonicAutocorrelation(bpm, fractional = false)
            if (score > bestScore + 1e-12) {
                bestScore = score
                bestBpm = bpm
            }
        }
        if (!bestBpm.isFinite()) return null

        fun refine(center: Double, radius: Double, step: Double): Double {
            var result = center
            var resultScore = harmonicAutocorrelation(center, fractional = true)
            val steps = round(radius / step).toInt()
            for (offset in -steps..steps) {
                val candidate =
                    (center + offset * step).coerceIn(
                        MIX_ANALYSIS_MIN_BPM,
                        MIX_ANALYSIS_MAX_BPM,
                    )
                val score = harmonicAutocorrelation(candidate, fractional = true)
                if (score > resultScore + 1e-12) {
                    resultScore = score
                    result = candidate
                }
            }
            return result
        }

        val stageOne = refine(bestBpm, 2.0, 0.05)
        val refinedBpm = refine(stageOne, 0.2, 0.01).coerceIn(
            MIX_ANALYSIS_MIN_BPM,
            MIX_ANALYSIS_MAX_BPM,
        )
        if (!refinedBpm.isFinite()) return null
        val periodMs = 60_000.0 / refinedBpm
        val periodWindows = periodMs / hopMs
        if (!periodMs.isFinite() || periodMs <= 0.0 || !periodWindows.isFinite() ||
            periodWindows <= 0.0
        ) {
            return null
        }

        fun localOnset(position: Double): Double {
            val center = floor(position).toInt()
            val first = center - 1
            val last = center + 2
            var sum = 0.0
            var index = first
            while (index <= last) {
                if (index in 0 until n) {
                    val distance = abs(index - position)
                    if (distance < MIX_ONSET_KERNEL_RADIUS_WINDOWS) {
                        val weight =
                            1.0 - distance / MIX_ONSET_KERNEL_RADIUS_WINDOWS
                        sum += onset[index] * weight
                    }
                }
                index++
            }
            return sum
        }

        fun localAmplitude(position: Double): Double {
            val center = floor(position).toInt()
            var maximum = 0.0
            var index = center - 1
            while (index <= center + 1) {
                if (index in 0 until n && amplitude[index] > maximum) {
                    maximum = amplitude[index]
                }
                index++
            }
            return maximum
        }

        val phaseSteps =
            ceil(periodWindows / MIX_BEAT_PHASE_STEP_WINDOWS).toInt().coerceAtLeast(1)
        var bestPhase = 0.0
        var bestPhaseScore = -Double.MAX_VALUE
        for (step in 0 until phaseSteps) {
            val phase = step * periodWindows / phaseSteps.toDouble()
            var sum = 0.0
            var beats = 0
            var position = phase
            while (position < n.toDouble()) {
                sum += localOnset(position)
                beats++
                position += periodWindows
            }
            if (beats <= 0) continue
            val score = sum / beats.toDouble()
            if (score > bestPhaseScore + 1e-12) {
                bestPhaseScore = score
                bestPhase = phase
            }
        }

        var beatCount = 0
        var maxBeatOnset = 0.0
        val accentSums = DoubleArray(MIX_ANALYSIS_BEATS_PER_BAR)
        val accentCounts = IntArray(MIX_ANALYSIS_BEATS_PER_BAR)
        var beatIndex = 0
        var beatPosition = bestPhase
        while (beatPosition < n.toDouble()) {
            val beatOnset = localOnset(beatPosition)
            if (beatOnset > maxBeatOnset) maxBeatOnset = beatOnset
            val accent = beatOnset + 0.5 * localAmplitude(beatPosition)
            val group = beatIndex % MIX_ANALYSIS_BEATS_PER_BAR
            accentSums[group] += accent
            accentCounts[group]++
            beatCount++
            beatIndex++
            beatPosition += periodWindows
        }
        if (beatCount < 4) return null
        var alignedBeatCount = 0
        if (maxBeatOnset > 0.0) {
            val beatThreshold = maxBeatOnset * 0.15
            beatPosition = bestPhase
            while (beatPosition < n.toDouble()) {
                if (localOnset(beatPosition) >= beatThreshold) alignedBeatCount++
                beatPosition += periodWindows
            }
        }
        val beatCoverage =
            if (beatCount > 0) alignedBeatCount / beatCount.toDouble() else 0.0

        var downbeatPhase = 0
        var bestAccent = -Double.MAX_VALUE
        for (group in 0 until MIX_ANALYSIS_BEATS_PER_BAR) {
            val count = accentCounts[group]
            val average = if (count > 0) accentSums[group] / count.toDouble() else 0.0
            if (average > bestAccent + 1e-12) {
                bestAccent = average
                downbeatPhase = group
            }
        }

        var weightedSum = 0.0
        var weightSum = 0.0
        for (harmonic in 1..MIX_MAX_LAG_HARMONICS) {
            val lag = periodWindows * harmonic
            if (lag < maxLag && lag < n - 2) {
                val weight = 1.0 / (harmonic.toDouble() * harmonic.toDouble())
                weightedSum += weight * rFractional(lag).coerceAtLeast(0.0)
                weightSum += weight
            }
        }
        val periodicity =
            if (weightSum > 0.0) (weightedSum / weightSum).coerceIn(0.0, 1.0) else 0.0

        val captured = BooleanArray(n)
        var position = bestPhase
        while (position < n.toDouble()) {
            val start =
                floor(position - MIX_ALIGNMENT_RADIUS_WINDOWS).toInt().coerceAtLeast(0)
            val end =
                ceil(position + MIX_ALIGNMENT_RADIUS_WINDOWS).toInt().coerceAtMost(n - 1)
            var index = start
            while (index <= end) {
                captured[index] = true
                index++
            }
            position += periodWindows
        }
        var capturedEnergy = 0.0
        var onsetEnergy = 0.0
        for (index in 0 until n) {
            val energy = onset[index] * onset[index]
            onsetEnergy += energy
            if (captured[index]) capturedEnergy += energy
        }
        val capturedFraction =
            if (onsetEnergy > 0.0) (capturedEnergy / onsetEnergy).coerceIn(0.0, 1.0) else 0.0
        val alignment = (capturedFraction * beatCoverage.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)

        val confidence = (0.65 * periodicity + 0.35 * alignment).coerceIn(0.0, 1.0)
        if (!confidence.isFinite() || confidence < MIX_ANALYSIS_MIN_CONFIDENCE.toDouble()) {
            return null
        }

        val beatPeriodRounded = round(periodMs).toLong().coerceAtLeast(1L)
        var firstBeatMs =
            round(bestPhase * hopMs).toLong().coerceAtLeast(0L)
        if (firstBeatMs >= beatPeriodRounded) firstBeatMs %= beatPeriodRounded
        val barPeriodRounded =
            (beatPeriodRounded * MIX_ANALYSIS_BEATS_PER_BAR.toLong()).coerceAtLeast(1L)
        var firstDownbeatMs =
            round((bestPhase + downbeatPhase * periodWindows) * hopMs).toLong().coerceAtLeast(0L)
        if (firstDownbeatMs >= barPeriodRounded) firstDownbeatMs %= barPeriodRounded

        val audibleThreshold =
            max(MIX_ACTIVITY_FLOOR_ENERGY, peakWindowEnergy * MIX_FIRST_AUDIBLE_RELATIVE)
        var firstAudibleMs: Long? = null
        for (index in 0 until n) {
            if (envelope[index] >= audibleThreshold) {
                firstAudibleMs = round(index * hopMs).toLong()
                break
            }
        }
        if (firstAudibleMs == null) {
            firstAudibleMs = firstAbsoluteActivityWindow?.let { round(it * hopMs).toLong() } ?: 0L
        }
        val safeFirstAudibleMs = firstAudibleMs.coerceIn(0L, durationMs)

        val averageMeanSquare =
            if (totalWindows > 0L) totalWindowEnergy / totalWindows.toDouble() else 0.0
        val dbfs =
            if (averageMeanSquare.isFinite() && averageMeanSquare > 0.0) {
                10.0 * log10(averageMeanSquare)
            } else {
                -120.0
            }
        val energy = ((dbfs + 60.0) / 60.0).coerceIn(0.0, 1.0).toFloat()

        return TrackMixAnalysis(
            bpm = refinedBpm,
            beatPeriodMs = periodMs,
            firstBeatMs = firstBeatMs,
            firstDownbeatMs = firstDownbeatMs,
            firstAudibleMs = safeFirstAudibleMs,
            phraseBeats = MIX_ANALYSIS_PHRASE_BEATS,
            confidence = confidence.toFloat().coerceIn(0f, 1f),
            energy = if (energy.isFinite()) energy.coerceIn(0f, 1f) else 0f,
            durationMs = durationMs,
            analysisVersion = MIX_ANALYSIS_VERSION,
        )
    }

    private fun framesToMs(frames: Long): Long {
        if (frames <= 0L || sampleRate <= 0) return 0L
        val rate = sampleRate.toLong()
        val wholeSeconds = frames / rate
        if (wholeSeconds > Long.MAX_VALUE / 1_000L) return Long.MAX_VALUE
        val remainder = frames % rate
        return wholeSeconds * 1_000L + (remainder * 1_000L) / rate
    }
}
