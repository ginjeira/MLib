package app.spotygram

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

const val MIX_ANALYSIS_VERSION = 2
const val MIX_ANALYSIS_MIN_BPM = 60.0
const val MIX_ANALYSIS_MAX_BPM = 200.0
const val MIX_ANALYSIS_MIN_CONFIDENCE = 0.35f
const val MIX_ANALYSIS_MIN_DURATION_MS = 8_000L
const val MIX_ANALYSIS_PHRASE_BEATS = 16
const val MIX_ANALYSIS_BEATS_PER_BAR = 4

/** Upper bound for retained multi-band envelopes (20 minutes at 5 ms resolution). */
const val MIX_ANALYSIS_MAX_ENVELOPE_MS = 20 * 60 * 1_000L

private const val MIX_HOP_MS_TARGET = 5.0
private const val MIX_WINDOW_MS_TARGET = 10.0
private const val MIX_ACTIVITY_FLOOR_ENERGY = 1e-7
private const val MIX_FIRST_AUDIBLE_RELATIVE = 1e-4
private const val MIX_COMPRESSION_GAMMA = 30.0
private const val MIX_LOW_WEIGHT = 1.0
private const val MIX_MID_WEIGHT = 0.45
private const val MIX_HIGH_WEIGHT = 0.15
private const val MIX_FULL_WEIGHT = 0.35
private const val MIX_MAX_LAG_HARMONICS = 3
private const val MIX_SUBHARMONIC_PENALTY = 0.30
private const val MIX_TEMPO_PRIOR_WEIGHT = 0.035
private const val MIX_TEMPO_PRIOR_CENTER_BPM = 120.0
private const val MIX_DECIMATED_HOP_MS = 10.0
private const val MIX_BEAT_PHASE_STEP_MS = 0.5
private const val MIX_PEAK_LOCAL_RADIUS_MS = 200.0
private const val MIX_PEAK_MIN_STRENGTH_RELATIVE = 0.025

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

private class MixBiquad(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

private fun mixLowPass(sampleRate: Int, cutoffHz: Double): MixBiquad {
    val fc = cutoffHz.coerceIn(1.0, sampleRate * 0.45)
    val w0 = 2.0 * Math.PI * fc / sampleRate
    val cosW = cos(w0)
    val alpha = sin(w0) / (2.0 * 0.7071067811865476)
    val a0 = 1.0 + alpha
    val b0 = ((1.0 - cosW) * 0.5) / a0
    val b1 = (1.0 - cosW) / a0
    val b2 = b0
    val a1 = (-2.0 * cosW) / a0
    val a2 = (1.0 - alpha) / a0
    return MixBiquad(b0, b1, b2, a1, a2)
}

private fun mixHighPass(sampleRate: Int, cutoffHz: Double): MixBiquad {
    val fc = cutoffHz.coerceIn(1.0, sampleRate * 0.45)
    val w0 = 2.0 * Math.PI * fc / sampleRate
    val cosW = cos(w0)
    val alpha = sin(w0) / (2.0 * 0.7071067811865476)
    val a0 = 1.0 + alpha
    val b0 = ((1.0 + cosW) * 0.5) / a0
    val b1 = -(1.0 + cosW) / a0
    val b2 = b0
    val a1 = (-2.0 * cosW) / a0
    val a2 = (1.0 - alpha) / a0
    return MixBiquad(b0, b1, b2, a1, a2)
}

/**
 * Pure streaming beat/mix analyzer.
 *
 * Accepts interleaved float PCM chunks with the same frame convention as
 * [EnvelopeMeter]. Each channel is band-filtered independently and band/full energy is the
 * average per-channel power (`sum(channel^2) / channels`), so anti-correlated stereo does
 * not cancel to silence and mono, stereo and 6-channel layouts share the same energy
 * convention. Non-finite samples are treated as zero.
 *
 * Full-track (bounded to [MIX_ANALYSIS_MAX_ENVELOPE_MS]) multi-band onset envelopes are
 * retained at a 5 ms hop using Hann-centered windows: low kick (30-150 Hz), mid
 * (150-2000 Hz), high (>2 kHz) and full-band. Full PCM is never buffered. Periodicity is
 * estimated from full-track band-weighted onset autocorrelation with harmonic/octave
 * handling, then period and phase are refined by weighted least squares over detected
 * onset peaks across the whole active track. [finish] is deterministic and returns null
 * for invalid, short, silent, noisy or low-confidence input.
 */
class MixAnalyzer(val sampleRate: Int, val channels: Int) {
    private val valid = sampleRate > 0 && channels > 0
    private val hopFrames: Int =
        if (valid) round(sampleRate * MIX_HOP_MS_TARGET / 1_000.0).toInt().coerceAtLeast(1) else 1
    private val hopMs: Double =
        if (valid) hopFrames.toDouble() * 1_000.0 / sampleRate.toDouble() else MIX_HOP_MS_TARGET
    private val windowFrames: Int =
        if (valid) {
            max(hopFrames, round(sampleRate * MIX_WINDOW_MS_TARGET / 1_000.0).toInt())
        } else {
            1
        }
    private val halfWindowFrames: Int = windowFrames / 2
    private val maxEnvelopeWindows: Int =
        if (valid) {
            ceil(MIX_ANALYSIS_MAX_ENVELOPE_MS.toDouble() / hopMs).toInt().coerceAtLeast(16) + 2
        } else {
            0
        }

    private val initialEnvelopeCapacity: Int =
        if (valid) minOf(maxEnvelopeWindows, 512).coerceAtLeast(16) else 0
    private var lowEnergy = DoubleArray(initialEnvelopeCapacity)
    private var midEnergy = DoubleArray(initialEnvelopeCapacity)
    private var highEnergy = DoubleArray(initialEnvelopeCapacity)
    private var fullEnergy = DoubleArray(initialEnvelopeCapacity)
    private var timeMsArray = DoubleArray(initialEnvelopeCapacity)
    private var envelopeCount = 0
    private var envelopeFull = false

    private val lowHighPass: Array<MixBiquad> =
        if (valid) Array(channels) { mixHighPass(sampleRate, 30.0) } else emptyArray()
    private val lowLowPass: Array<MixBiquad> =
        if (valid) Array(channels) { mixLowPass(sampleRate, 150.0) } else emptyArray()
    private val midHighPass: Array<MixBiquad> =
        if (valid) Array(channels) { mixHighPass(sampleRate, 150.0) } else emptyArray()
    private val midLowPass: Array<MixBiquad> =
        if (valid) Array(channels) { mixLowPass(sampleRate, 2_000.0) } else emptyArray()
    private val highHighPass: Array<MixBiquad> =
        if (valid) Array(channels) { mixHighPass(sampleRate, 2_000.0) } else emptyArray()

    private val lowRing = DoubleArray(windowFrames)
    private val midRing = DoubleArray(windowFrames)
    private val highRing = DoubleArray(windowFrames)
    private val fullRing = DoubleArray(windowFrames)
    private val hann = DoubleArray(windowFrames)
    private var hannSum = 0.0
    private var ringPosition = 0
    private var nextEmitFrame = halfWindowFrames
    private var lastEmittedFrame = Long.MIN_VALUE

    private var framesSeen = 0L
    private var rawEnergySum = 0.0
    private var finished = false
    private var cached: TrackMixAnalysis? = null

    init {
        if (valid) {
            if (windowFrames == 1) {
                hann[0] = 1.0
            } else {
                val denominator = (windowFrames - 1).toDouble()
                for (index in 0 until windowFrames) {
                    hann[index] = 0.5 - 0.5 * cos(2.0 * Math.PI * index / denominator)
                }
            }
            var sum = 0.0
            for (value in hann) sum += value
            hannSum = if (sum > 0.0) sum else 1.0
        }
    }

    fun accept(samples: FloatArray, frames: Int) {
        if (finished || !valid) return
        if (frames <= 0) return
        val channelCount = channels
        val availableFrames = samples.size / channelCount
        val count = min(frames, availableFrames)
        if (count <= 0) return
        val inverseChannels = 1.0 / channelCount.toDouble()
        var frame = 0
        while (frame < count) {
            val base = frame * channelCount
            var channelEnergy = 0.0
            var lowPower = 0.0
            var midPower = 0.0
            var highPower = 0.0
            val filtering = !envelopeFull
            var channel = 0
            while (channel < channelCount) {
                val raw = samples[base + channel]
                val value = if (raw.isFinite()) raw.toDouble() else 0.0
                val power = value * value
                channelEnergy += power
                if (filtering) {
                    val low =
                        lowLowPass[channel].process(lowHighPass[channel].process(value))
                    val mid =
                        midLowPass[channel].process(midHighPass[channel].process(value))
                    val high = highHighPass[channel].process(value)
                    lowPower += low * low
                    midPower += mid * mid
                    highPower += high * high
                }
                channel++
            }
            rawEnergySum += channelEnergy * inverseChannels
            framesSeen++
            if (filtering) {
                val position = ringPosition
                lowRing[position] = lowPower * inverseChannels
                midRing[position] = midPower * inverseChannels
                highRing[position] = highPower * inverseChannels
                fullRing[position] = channelEnergy * inverseChannels
                ringPosition++
                if (ringPosition >= windowFrames) ringPosition = 0
                while (framesSeen >= nextEmitFrame) {
                    emitWindow(framesSeen)
                    lastEmittedFrame = framesSeen
                    if (envelopeFull) break
                    nextEmitFrame += hopFrames
                }
            }
            frame++
        }
    }

    fun finish(): TrackMixAnalysis? {
        if (finished) return cached
        finished = true
        if (!valid) return null
        if (!envelopeFull && framesSeen > lastEmittedFrame && framesSeen >= halfWindowFrames) {
            emitWindow(framesSeen)
            lastEmittedFrame = framesSeen
        }
        cached =
            try {
                analyze()
            } catch (_: Exception) {
                null
            }
        return cached
    }

    private fun ensureEnvelopeCapacity(required: Int) {
        if (lowEnergy.size >= required) return
        var capacity = lowEnergy.size.coerceAtLeast(16)
        while (capacity < required && capacity < maxEnvelopeWindows) {
            capacity = minOf(maxEnvelopeWindows, capacity * 2)
        }
        if (capacity < required) capacity = required
        lowEnergy = lowEnergy.copyOf(capacity)
        midEnergy = midEnergy.copyOf(capacity)
        highEnergy = highEnergy.copyOf(capacity)
        fullEnergy = fullEnergy.copyOf(capacity)
        timeMsArray = timeMsArray.copyOf(capacity)
    }

    private fun emitWindow(centerEndFrame: Long) {
        if (envelopeFull) return
        ensureEnvelopeCapacity(envelopeCount + 1)
        val centerMs =
            (centerEndFrame - halfWindowFrames).toDouble() * 1_000.0 / sampleRate.toDouble()
        val start = ringPosition
        var lowSum = 0.0
        var midSum = 0.0
        var highSum = 0.0
        var fullSum = 0.0
        var index = start
        var weightIndex = 0
        while (weightIndex < windowFrames) {
            val weight = hann[weightIndex]
            lowSum += lowRing[index] * weight
            midSum += midRing[index] * weight
            highSum += highRing[index] * weight
            fullSum += fullRing[index] * weight
            index++
            if (index >= windowFrames) index = 0
            weightIndex++
        }
        val inverse = 1.0 / hannSum
        lowEnergy[envelopeCount] = sanitizeEnergy(lowSum * inverse)
        midEnergy[envelopeCount] = sanitizeEnergy(midSum * inverse)
        highEnergy[envelopeCount] = sanitizeEnergy(highSum * inverse)
        fullEnergy[envelopeCount] = sanitizeEnergy(fullSum * inverse)
        timeMsArray[envelopeCount] = if (centerMs >= 0.0) centerMs else 0.0
        envelopeCount++
        if (envelopeCount >= maxEnvelopeWindows - 1) envelopeFull = true
    }

    private fun sanitizeEnergy(value: Double): Double =
        if (value.isFinite() && value > 0.0) value else 0.0

    private data class OnsetPeak(val timeMs: Double, val strength: Double)

    private fun analyze(): TrackMixAnalysis? {
        val durationMs = framesToMs(framesSeen)
        if (durationMs < MIX_ANALYSIS_MIN_DURATION_MS) return null
        val n = envelopeCount
        if (n < 16) return null
        if (!rawEnergySum.isFinite() || framesSeen <= 0L) return null

        var maxFullRms = 0.0
        var maxLowRms = 0.0
        var maxMidRms = 0.0
        var maxHighRms = 0.0
        var peakFullEnergy = 0.0
        for (index in 0 until n) {
            val energy = fullEnergy[index]
            if (energy > peakFullEnergy) peakFullEnergy = energy
            val amplitude = sqrt(energy)
            if (amplitude > maxFullRms) maxFullRms = amplitude
            val lowAmplitude = sqrt(lowEnergy[index])
            if (lowAmplitude > maxLowRms) maxLowRms = lowAmplitude
            val midAmplitude = sqrt(midEnergy[index])
            if (midAmplitude > maxMidRms) maxMidRms = midAmplitude
            val highAmplitude = sqrt(highEnergy[index])
            if (highAmplitude > maxHighRms) maxHighRms = highAmplitude
        }
        if (!maxFullRms.isFinite() || peakFullEnergy <= MIX_ACTIVITY_FLOOR_ENERGY) return null
        val fullReference = maxFullRms
        if (fullReference <= 0.0) return null

        val audibleThreshold =
            max(MIX_ACTIVITY_FLOOR_ENERGY, peakFullEnergy * MIX_FIRST_AUDIBLE_RELATIVE)
        var activeStartIndex = -1
        var activeEndIndex = -1
        for (index in 0 until n) {
            if (fullEnergy[index] >= audibleThreshold) {
                if (activeStartIndex < 0) activeStartIndex = index
                activeEndIndex = index
            }
        }
        if (activeStartIndex < 0 || activeEndIndex < activeStartIndex) return null
        val activeStartMs = timeMsArray[activeStartIndex]
        val activeEndMs = timeMsArray[activeEndIndex]
        if (activeEndMs - activeStartMs < 1_000.0) return null

        val onset = DoubleArray(n)
        var previousLow = 0.0
        var previousMid = 0.0
        var previousHigh = 0.0
        var previousFull = 0.0
        var totalOnsetEnergy = 0.0
        val scale = MIX_COMPRESSION_GAMMA / fullReference
        for (index in 0 until n) {
            val low = ln(1.0 + sqrt(lowEnergy[index]) * scale)
            val mid = ln(1.0 + sqrt(midEnergy[index]) * scale)
            val high = ln(1.0 + sqrt(highEnergy[index]) * scale)
            val full = ln(1.0 + sqrt(fullEnergy[index]) * scale)
            val lowFlux = max(0.0, low - previousLow)
            val midFlux = max(0.0, mid - previousMid)
            val highFlux = max(0.0, high - previousHigh)
            val fullFlux = max(0.0, full - previousFull)
            val combined =
                MIX_LOW_WEIGHT * lowFlux +
                    MIX_MID_WEIGHT * midFlux +
                    MIX_HIGH_WEIGHT * highFlux +
                    MIX_FULL_WEIGHT * fullFlux
            onset[index] = combined
            if (index in activeStartIndex..activeEndIndex) {
                totalOnsetEnergy += combined * combined
            }
            previousLow = low
            previousMid = mid
            previousHigh = high
            previousFull = full
        }
        if (!totalOnsetEnergy.isFinite() || totalOnsetEnergy <= 1e-12) return null

        var globalMaxOnset = 0.0
        for (index in activeStartIndex..activeEndIndex) {
            if (onset[index] > globalMaxOnset) globalMaxOnset = onset[index]
        }
        if (!globalMaxOnset.isFinite() || globalMaxOnset <= 1e-12) return null

        val peaks = pickOnsetPeaks(onset, activeStartIndex, activeEndIndex, globalMaxOnset)
        if (peaks.isEmpty()) return null

        val decimation = max(1, round(MIX_DECIMATED_HOP_MS / hopMs).toInt())
        val decimatedHopMs = hopMs * decimation.toDouble()
        val activeLengthFrames = activeEndIndex - activeStartIndex + 1
        val decimatedLength = max(1, activeLengthFrames / decimation)
        val decimated = DoubleArray(decimatedLength)
        for (index in 0 until decimatedLength) {
            val frameStart = activeStartIndex + index * decimation
            var maximum = 0.0
            var offset = 0
            while (offset < decimation) {
                val frame = frameStart + offset
                if (frame <= activeEndIndex && onset[frame] > maximum) maximum = onset[frame]
                offset++
            }
            decimated[index] = maximum
        }
        var decimatedMean = 0.0
        for (value in decimated) decimatedMean += value
        decimatedMean /= decimatedLength.toDouble()
        val correlationSignal = DoubleArray(decimatedLength) { decimated[it] - decimatedMean }
        val prefixSq = DoubleArray(decimatedLength + 1)
        for (index in 0 until decimatedLength) {
            prefixSq[index + 1] =
                prefixSq[index] + correlationSignal[index] * correlationSignal[index]
        }
        val maxBeatPeriodDecimated = (60_000.0 / MIX_ANALYSIS_MIN_BPM) / decimatedHopMs
        val rawMaxLag = ceil(maxBeatPeriodDecimated * MIX_MAX_LAG_HARMONICS + 2.0).toInt()
        val maxLag = min(rawMaxLag, decimatedLength - 4)
        if (maxLag < 4) return null
        val rInt = DoubleArray(maxLag + 1)
        rInt[0] = 1.0
        for (lag in 1..maxLag) {
            val count = decimatedLength - lag
            var product = 0.0
            var index = 0
            while (index < count) {
                product += correlationSignal[index] * correlationSignal[index + lag]
                index++
            }
            val left = prefixSq[count]
            val right = prefixSq[decimatedLength] - prefixSq[lag]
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
            if (lag >= decimatedLength - 2) return 0.0
            val low = floor(lag).toInt()
            val fraction = lag - low
            val count =
                if (fraction > 1e-12) decimatedLength - low - 1 else decimatedLength - low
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

        val minHarmonicLag = (300.0 / decimatedHopMs).coerceAtLeast(2.0)

        fun harmonicAutocorrelation(
            bpm: Double,
            fractional: Boolean,
        ): Double {
            if (!bpm.isFinite() || bpm <= 0.0) return -1.0
            val periodFrames = 60_000.0 / (bpm * decimatedHopMs)
            var weightedSum = 0.0
            var weightSum = 0.0
            for (harmonic in 1..MIX_MAX_LAG_HARMONICS) {
                val lag = periodFrames * harmonic
                if (lag < maxLag && lag < decimatedLength - 2) {
                    val weight = 1.0 / harmonic.toDouble()
                    val value =
                        if (fractional) rFractional(lag) else rIntInterpolated(lag)
                    weightedSum += weight * value
                    weightSum += weight
                }
            }
            if (weightSum <= 0.0) return -1.0
            var score = weightedSum / weightSum
            val half = periodFrames * 0.5
            if (half >= minHarmonicLag && half < maxLag && half < decimatedLength - 2) {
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
        val coarseSteps = ((MIX_ANALYSIS_MAX_BPM - MIX_ANALYSIS_MIN_BPM) / 0.5).toInt()
        for (step in 0..coarseSteps) {
            val bpm = MIX_ANALYSIS_MIN_BPM + step * 0.5
            val score = harmonicAutocorrelation(bpm, fractional = false)
            if (score > bestScore + 1e-12) {
                bestScore = score
                bestBpm = bpm
            }
        }
        if (!bestBpm.isFinite()) return null

        fun refineBpm(center: Double, radius: Double, step: Double): Double {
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

        val stageOne = refineBpm(bestBpm, 1.0, 0.05)
        val refinedCoarseBpm =
            refineBpm(stageOne, 0.1, 0.005).coerceIn(
                MIX_ANALYSIS_MIN_BPM,
                MIX_ANALYSIS_MAX_BPM,
            )
        if (!refinedCoarseBpm.isFinite()) return null
        var periodMs = 60_000.0 / refinedCoarseBpm
        if (!periodMs.isFinite() || periodMs <= 0.0) return null

        fun onsetAt(timeMs: Double): Double {
            val raw = (timeMs - timeMsArray[0]) / hopMs
            if (raw < 0.0) return 0.0
            val low = floor(raw).toInt()
            if (low >= n - 1) return if (low == n - 1) onset[n - 1] else 0.0
            val fraction = raw - low
            return onset[low] * (1.0 - fraction) + onset[low + 1] * fraction
        }

        val phaseSteps = ceil(periodMs / MIX_BEAT_PHASE_STEP_MS).toInt().coerceAtLeast(1)
        var bestPhaseMs = 0.0
        var bestPhaseScore = -Double.MAX_VALUE
        for (step in 0 until phaseSteps) {
            val phase = step * periodMs / phaseSteps.toDouble()
            val firstBeat =
                ceil((activeStartMs - phase) / periodMs).toLong()
            var position = phase + firstBeat * periodMs
            var sum = 0.0
            var beats = 0
            while (position <= activeEndMs) {
                sum += onsetAt(position)
                beats++
                position += periodMs
            }
            if (beats <= 0) continue
            val score = sum / beats.toDouble()
            if (score > bestPhaseScore + 1e-12) {
                bestPhaseScore = score
                bestPhaseMs = phase
            }
        }

        var phaseMs = bestPhaseMs
        var fitRmsMs = Double.MAX_VALUE
        var assignedPeakCount = 0
        repeat(5) {
            val tolerance = min(0.18 * periodMs, 80.0)
            var sumW = 0.0
            var sumWK = 0.0
            var sumWT = 0.0
            var sumWKK = 0.0
            var sumWKT = 0.0
            var used = 0
            for (peak in peaks) {
                val beatNumber = round((peak.timeMs - phaseMs) / periodMs)
                val predicted = phaseMs + beatNumber * periodMs
                val residual = peak.timeMs - predicted
                val absolute = abs(residual)
                if (absolute > tolerance) continue
                val weight =
                    peak.strength *
                        if (absolute <= tolerance * 0.5) {
                            1.0
                        } else {
                            (tolerance * 0.5) / absolute
                        }
                sumW += weight
                sumWK += weight * beatNumber
                sumWT += weight * peak.timeMs
                sumWKK += weight * beatNumber * beatNumber
                sumWKT += weight * beatNumber * peak.timeMs
                used++
            }
            assignedPeakCount = used
            if (used < 4) return@repeat
            val denominator = sumW * sumWKK - sumWK * sumWK
            if (!denominator.isFinite() || denominator <= 1e-12) return@repeat
            val newPeriod = (sumW * sumWKT - sumWK * sumWT) / denominator
            val newPhase = (sumWT - newPeriod * sumWK) / sumW
            if (!newPeriod.isFinite() || newPeriod <= 0.0 || !newPhase.isFinite()) return@repeat
            val newBpm = 60_000.0 / newPeriod
            if (newBpm < MIX_ANALYSIS_MIN_BPM || newBpm > MIX_ANALYSIS_MAX_BPM) return@repeat
            periodMs = newPeriod
            phaseMs = newPhase - floor(newPhase / newPeriod) * newPeriod
            var weightedResiduals = 0.0
            var residualWeight = 0.0
            for (peak in peaks) {
                val beatNumber = round((peak.timeMs - phaseMs) / periodMs)
                val residual = peak.timeMs - (phaseMs + beatNumber * periodMs)
                if (abs(residual) <= tolerance) {
                    weightedResiduals += peak.strength * residual * residual
                    residualWeight += peak.strength
                }
            }
            fitRmsMs =
                if (residualWeight > 0.0) sqrt(weightedResiduals / residualWeight) else Double.MAX_VALUE
        }
        val finalPhaseMod = phaseMs - floor(phaseMs / periodMs) * periodMs
        phaseMs = finalPhaseMod.coerceIn(0.0, periodMs)

        val alignmentRadiusMs = min(0.15 * periodMs, 45.0)
        var capturedEnergy = 0.0
        var activeOnsetEnergy = 0.0
        for (index in activeStartIndex..activeEndIndex) {
            val value = onset[index]
            val energy = value * value
            activeOnsetEnergy += energy
            val time = timeMsArray[index]
            var wrapped = (time - phaseMs) % periodMs
            if (wrapped < 0.0) wrapped += periodMs
            val distance = min(wrapped, periodMs - wrapped)
            if (distance <= alignmentRadiusMs) capturedEnergy += energy
        }
        val capturedFraction =
            if (activeOnsetEnergy > 0.0) {
                (capturedEnergy / activeOnsetEnergy).coerceIn(0.0, 1.0)
            } else {
                0.0
            }

        val beatTimes = ArrayList<Double>()
        val beatNumbers = ArrayList<Long>()
        var beatNumber = ceil((activeStartMs - phaseMs - 50.0) / periodMs).toLong()
        var beatTime = phaseMs + beatNumber * periodMs
        while (beatTime <= activeEndMs + 20.0) {
            if (beatTime >= activeStartMs - 50.0) {
                beatTimes.add(beatTime)
                beatNumbers.add(beatNumber)
            }
            beatNumber++
            beatTime += periodMs
        }
        if (beatTimes.size < 4) return null
        val beatCount = beatTimes.size

        val onsetThreshold = globalMaxOnset * 0.15
        var alignedBeatCount = 0
        for (time in beatTimes) {
            var maximum = 0.0
            val halfWindowMs = alignmentRadiusMs
            val first = ceil((time - halfWindowMs - timeMsArray[0]) / hopMs).toInt()
            val last = floor((time + halfWindowMs - timeMsArray[0]) / hopMs).toInt()
            var index = first.coerceAtLeast(0)
            val end = last.coerceAtMost(n - 1)
            while (index <= end) {
                if (onset[index] > maximum) maximum = onset[index]
                index++
            }
            if (maximum >= onsetThreshold) alignedBeatCount++
        }
        val beatCoverage = alignedBeatCount / beatCount.toDouble()

        fun bandAmplitude(energy: DoubleArray, fromMs: Double, toMs: Double): Double {
            val first = ceil((fromMs - timeMsArray[0]) / hopMs).toInt().coerceAtLeast(0)
            val last = floor((toMs - timeMsArray[0]) / hopMs).toInt().coerceAtMost(n - 1)
            if (last < first) return 0.0
            var sum = 0.0
            var count = 0
            var index = first
            while (index <= last) {
                sum += sqrt(energy[index])
                count++
                index++
            }
            return if (count > 0) sum / count.toDouble() else 0.0
        }

        val lowNorm = if (maxLowRms > 0.0) maxLowRms else 1.0
        val midNorm = if (maxMidRms > 0.0) maxMidRms else 1.0
        val highNorm = if (maxHighRms > 0.0) maxHighRms else 1.0
        val lowVectors = DoubleArray(beatCount)
        val midVectors = DoubleArray(beatCount)
        val highVectors = DoubleArray(beatCount)
        val lowAccents = DoubleArray(beatCount)
        val midAccents = DoubleArray(beatCount)
        val highAccents = DoubleArray(beatCount)
        val onsetAccents = DoubleArray(beatCount)
        for (index in 0 until beatCount) {
            val time = beatTimes[index]
            val lowAfter = bandAmplitude(lowEnergy, time - 2.0, time + 35.0) / lowNorm
            val lowBefore = bandAmplitude(lowEnergy, time - 80.0, time - 15.0) / lowNorm
            val midAfter = bandAmplitude(midEnergy, time - 2.0, time + 35.0) / midNorm
            val midBefore = bandAmplitude(midEnergy, time - 80.0, time - 15.0) / midNorm
            val highAfter = bandAmplitude(highEnergy, time - 2.0, time + 35.0) / highNorm
            val highBefore = bandAmplitude(highEnergy, time - 80.0, time - 15.0) / highNorm
            lowVectors[index] = lowAfter
            midVectors[index] = midAfter
            highVectors[index] = highAfter
            lowAccents[index] = max(0.0, lowAfter - 0.5 * lowBefore)
            midAccents[index] = max(0.0, midAfter - 0.5 * midBefore)
            highAccents[index] = max(0.0, highAfter - 0.5 * highBefore)
            var localOnset = 0.0
            var offsetMs = -12.0
            while (offsetMs <= 12.0) {
                val value = onsetAt(time + offsetMs)
                if (value > localOnset) localOnset = value
                offsetMs += 1.0
            }
            onsetAccents[index] = (localOnset / globalMaxOnset).coerceIn(0.0, 1.0)
        }
        val accentSums = DoubleArray(MIX_ANALYSIS_BEATS_PER_BAR)
        val accentCounts = IntArray(MIX_ANALYSIS_BEATS_PER_BAR)
        for (index in 0 until beatCount) {
            val novelty =
                if (index > 0) {
                    (
                        abs(lowVectors[index] - lowVectors[index - 1]) +
                            abs(midVectors[index] - midVectors[index - 1]) +
                            abs(highVectors[index] - highVectors[index - 1])
                        ) / 3.0
                } else {
                    0.0
                }
            val accent =
                1.0 * lowAccents[index] +
                    0.45 * midAccents[index] +
                    0.15 * highAccents[index] +
                    0.55 * onsetAccents[index] +
                    0.25 * novelty
            val group =
                (((beatNumbers[index] % MIX_ANALYSIS_BEATS_PER_BAR).toInt() +
                    MIX_ANALYSIS_BEATS_PER_BAR) %
                    MIX_ANALYSIS_BEATS_PER_BAR)
            accentSums[group] += accent
            accentCounts[group]++
        }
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

        val periodDecimated = periodMs / decimatedHopMs
        var weightedSum = 0.0
        var weightSum = 0.0
        for (harmonic in 1..MIX_MAX_LAG_HARMONICS) {
            val lag = periodDecimated * harmonic
            if (lag < maxLag && lag < decimatedLength - 2) {
                val weight = 1.0 / harmonic.toDouble()
                weightedSum += weight * rFractional(lag).coerceAtLeast(0.0)
                weightSum += weight
            }
        }
        val periodicity =
            if (weightSum > 0.0) (weightedSum / weightSum).coerceIn(0.0, 1.0) else 0.0
        val alignment = (capturedFraction * beatCoverage.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        val fitTolerance = min(0.18 * periodMs, 80.0)
        val fitQuality =
            if (fitRmsMs.isFinite()) {
                (1.0 - fitRmsMs / max(fitTolerance, 1.0)).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
        val confidence = (0.50 * periodicity + 0.35 * alignment + 0.15 * fitQuality).coerceIn(0.0, 1.0)
        if (!confidence.isFinite() || confidence < MIX_ANALYSIS_MIN_CONFIDENCE.toDouble()) {
            return null
        }

        val beatPeriodRounded = round(periodMs).toLong().coerceAtLeast(1L)
        var firstBeatMs = round(phaseMs).toLong().coerceAtLeast(0L)
        if (firstBeatMs >= beatPeriodRounded) firstBeatMs %= beatPeriodRounded
        val barPeriodRounded =
            (beatPeriodRounded * MIX_ANALYSIS_BEATS_PER_BAR.toLong()).coerceAtLeast(1L)
        var firstDownbeatMs =
            round(phaseMs + downbeatPhase * periodMs).toLong().coerceAtLeast(0L)
        if (firstDownbeatMs >= barPeriodRounded) firstDownbeatMs %= barPeriodRounded

        val firstAudibleMs =
            round(timeMsArray[activeStartIndex]).toLong().coerceIn(0L, durationMs)

        val averageMeanSquare = rawEnergySum / framesSeen.toDouble()
        val dbfs =
            if (averageMeanSquare.isFinite() && averageMeanSquare > 0.0) {
                10.0 * log10(averageMeanSquare)
            } else {
                -120.0
            }
        val energy = ((dbfs + 60.0) / 60.0).coerceIn(0.0, 1.0).toFloat()

        return TrackMixAnalysis(
            bpm = 60_000.0 / periodMs,
            beatPeriodMs = periodMs,
            firstBeatMs = firstBeatMs,
            firstDownbeatMs = firstDownbeatMs,
            firstAudibleMs = firstAudibleMs,
            phraseBeats = MIX_ANALYSIS_PHRASE_BEATS,
            confidence = confidence.toFloat().coerceIn(0f, 1f),
            energy = if (energy.isFinite()) energy.coerceIn(0f, 1f) else 0f,
            durationMs = durationMs,
            analysisVersion = MIX_ANALYSIS_VERSION,
        )
    }

    private fun pickOnsetPeaks(
        onset: DoubleArray,
        activeStart: Int,
        activeEnd: Int,
        globalMax: Double,
    ): List<OnsetPeak> {
        val count = onset.size
        val prefix = DoubleArray(count + 1)
        for (index in 0 until count) prefix[index + 1] = prefix[index] + onset[index]
        val localRadius = max(2, round(MIX_PEAK_LOCAL_RADIUS_MS / hopMs).toInt())
        val minStrength = globalMax * MIX_PEAK_MIN_STRENGTH_RELATIVE
        val result = ArrayList<OnsetPeak>()
        var index = activeStart
        while (index <= activeEnd) {
            val value = onset[index]
            if (value >= minStrength && value > 0.0) {
                var isLocalMax = true
                var offset = -2
                while (offset <= 2 && isLocalMax) {
                    if (offset != 0) {
                        val neighbor = index + offset
                        if (neighbor in activeStart..activeEnd) {
                            val other = onset[neighbor]
                            if (other > value || (other == value && offset < 0)) {
                                isLocalMax = false
                            }
                        }
                    }
                    offset++
                }
                if (isLocalMax) {
                    val left = max(activeStart, index - localRadius)
                    val right = min(activeEnd, index + localRadius)
                    val windowCount = right - left + 1
                    val localMean = (prefix[right + 1] - prefix[left]) / windowCount.toDouble()
                    val threshold = max(minStrength, localMean * 1.5)
                    if (value >= threshold) {
                        val previous = if (index > activeStart) onset[index - 1] else 0.0
                        val next = if (index < activeEnd) onset[index + 1] else 0.0
                        val denominator = previous - 2.0 * value + next
                        val delta =
                            if (denominator < -1e-12) {
                                (0.5 * (previous - next) / denominator).coerceIn(-0.5, 0.5)
                            } else {
                                0.0
                            }
                        val localHop =
                            if (index > 0 && index + 1 < count) {
                                val previousTime = timeMsArray[index - 1]
                                val nextTime = timeMsArray[index + 1]
                                ((nextTime - previousTime) * 0.5)
                                    .coerceIn(hopMs * 0.5, hopMs * 2.0)
                            } else {
                                hopMs
                            }
                        result.add(OnsetPeak(timeMsArray[index] + delta * localHop, value))
                    }
                }
            }
            index++
        }
        return result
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
