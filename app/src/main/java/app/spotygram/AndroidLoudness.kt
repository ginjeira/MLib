package app.spotygram

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Android PCM decoder used by [Platform.analyzeLoudness].
 *
 * The analyzer is synchronous and streams decoded samples into [LoudnessMeter]; it never
 * buffers a whole file. Only the BS.1770 layout supported by the shared meter is accepted:
 * 44100/48000 Hz with 1, 2 or 6 channels. Anything else is rejected with a null result
 * rather than being silently measured at the wrong rate or layout.
 *
 * Compressed tracks are decoded with [MediaCodec]. Extractor tracks that are already
 * `audio/raw` (WAV/raw PCM) are fed directly without a codec. Hosts should call [analyze]
 * from a worker thread and may interrupt that thread to cancel a long analysis.
 */
object AndroidLoudnessAnalyzer {
    private const val TAG = "MLibLoudness"

    /** Codec timeout in microseconds; short enough to observe thread interruption promptly. */
    private const val TIMEOUT_US = 10_000L

    /** Frames per [LoudnessMeter.accept] call. */
    private const val CHUNK_FRAMES = 4096

    /** Reusable staging buffer for raw extractor samples (not the whole file). */
    private const val RAW_BUFFER_BYTES = 256 * 1024

    /**
     * Number of consecutive empty output polls tolerated after the input reached EOS.
     * At [TIMEOUT_US] each this is a generous 50 s guard against a wedged decoder.
     */
    private const val MAX_IDLE_AFTER_EOS = 5000

    // Values mirror MediaFormat.ENCODING_PCM_*; the 24-bit and 32-bit constants were
    // added after minSdk 26, so they are spelled out to keep the reference API-neutral.
    private const val PCM_16_BIT = 2
    private const val PCM_FLOAT = 4
    private const val PCM_24_BIT_PACKED = 21
    private const val PCM_32_BIT = 22

    /**
     * Decodes [file] and returns its measured loudness, or null when there is no audio
     * track, the layout is unsupported, the codec fails, or the calling thread was
     * interrupted. Never throws for a malformed or undecodable file.
     */
    fun analyze(file: File, withMix: Boolean = false): LoudnessAnalysis? {
        if (Thread.currentThread().isInterrupted) return null
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = firstAudioTrack(extractor)
            if (trackIndex < 0) {
                Log.w(TAG, "No audio track in ${file.name}")
                return null
            }
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            if (
                !format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ||
                    !format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
            ) {
                Log.w(TAG, "Missing audio layout in ${file.name}")
                return null
            }
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (!supportsLayout(sampleRate, channels)) {
                Log.w(TAG, "Unsupported layout ${sampleRate}Hz/${channels}ch in ${file.name}")
                return null
            }
            val encoding =
                if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                else PCM_16_BIT
            extractor.selectTrack(trackIndex)
            return if (mime == MediaFormat.MIMETYPE_AUDIO_RAW)
                decodeRaw(extractor, sampleRate, channels, encoding, file, withMix)
            else
                decodeCompressed(
                    extractor,
                    format,
                    mime,
                    sampleRate,
                    channels,
                    encoding,
                    file,
                    withMix,
                )
        } catch (e: Exception) {
            Log.w(TAG, "Loudness analysis failed for ${file.name}", e)
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun firstAudioTrack(extractor: MediaExtractor): Int {
        var index = 0
        while (index < extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return index
            index++
        }
        return -1
    }

    private fun supportsLayout(sampleRate: Int, channels: Int): Boolean =
        (sampleRate == 44_100 || sampleRate == 48_000) &&
            (channels == 1 || channels == 2 || channels == 6)

    private fun supportsEncoding(encoding: Int): Boolean =
        encoding == PCM_16_BIT ||
            encoding == PCM_24_BIT_PACKED ||
            encoding == PCM_32_BIT ||
            encoding == PCM_FLOAT

    /** WAV/PCM tracks already hold interleaved samples; no decoder is involved. */
    private fun decodeRaw(
        extractor: MediaExtractor,
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        file: File,
        withMix: Boolean,
    ): LoudnessAnalysis? {
        if (!supportsEncoding(encoding)) {
            Log.w(TAG, "Unsupported raw PCM encoding $encoding in ${file.name}")
            return null
        }
        val meter = LoudnessMeter(sampleRate, channels)
        val envelopeMeter = EnvelopeMeter(sampleRate, channels)
        val mixAnalyzer = if (withMix) MixAnalyzer(sampleRate, channels) else null
        val chunk = FloatArray(CHUNK_FRAMES * channels)
        val buffer = ByteBuffer.allocateDirect(RAW_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted) {
                    Log.w(TAG, "Raw analysis interrupted for ${file.name}")
                    return null
                }
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (size == 0) {
                    extractor.advance()
                    continue
                }
                buffer.position(0)
                buffer.limit(size)
                if (!feed(meter, envelopeMeter, mixAnalyzer, buffer, encoding, channels, chunk)) {
                    Log.w(TAG, "Unsupported raw PCM encoding $encoding in ${file.name}")
                    return null
                }
                extractor.advance()
            }
            return meter.finish().copy(
                envelope = envelopeMeter.finish(),
                mix = mixAnalyzer?.finish(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Raw decode failed for ${file.name}", e)
            return null
        }
    }

    private fun decodeCompressed(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        sampleRate: Int,
        channels: Int,
        initialEncoding: Int,
        file: File,
        withMix: Boolean,
    ): LoudnessAnalysis? {
        val meter = LoudnessMeter(sampleRate, channels)
        val envelopeMeter = EnvelopeMeter(sampleRate, channels)
        val mixAnalyzer = if (withMix) MixAnalyzer(sampleRate, channels) else null
        val chunk = FloatArray(CHUNK_FRAMES * channels)
        val bufferInfo = MediaCodec.BufferInfo()
        val decoder = MediaCodec.createDecoderByType(mime)
        // Compressed extractor formats may omit or mislabel the decoded PCM encoding;
        // the output-format callback below is authoritative when it arrives.
        var encoding = if (supportsEncoding(initialEncoding)) initialEncoding else PCM_16_BIT
        var inputDone = false
        var outputDone = false
        var idleAfterEos = 0
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            while (!outputDone) {
                if (Thread.currentThread().isInterrupted) {
                    Log.w(TAG, "Analysis interrupted for ${file.name}")
                    return null
                }
                if (!inputDone) inputDone = feedInput(extractor, decoder)
                val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val output = decoder.outputFormat
                    encoding =
                        if (output.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        else encoding
                    val outputRate =
                        if (output.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                            output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        else sampleRate
                    val outputChannels =
                        if (output.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                            output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        else channels
                    if (
                        outputRate != sampleRate ||
                            outputChannels != channels ||
                            !supportsEncoding(encoding)
                    ) {
                        Log.w(
                            TAG,
                            "Unsupported decoder output ${outputRate}Hz/" +
                                "${outputChannels}ch/pcm=$encoding in ${file.name}",
                        )
                        return null
                    }
                } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone && ++idleAfterEos > MAX_IDLE_AFTER_EOS) {
                        Log.w(TAG, "Decoder stalled after EOS for ${file.name}")
                        return null
                    }
                } else if (outputIndex >= 0) {
                    idleAfterEos = 0
                    val fed =
                        drainOutput(
                            decoder,
                            outputIndex,
                            bufferInfo,
                            meter,
                            envelopeMeter,
                            mixAnalyzer,
                            encoding,
                            channels,
                            chunk,
                        )
                    decoder.releaseOutputBuffer(outputIndex, false)
                    if (!fed) {
                        Log.w(TAG, "Unsupported PCM encoding $encoding in ${file.name}")
                        return null
                    }
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                }
            }
            return meter.finish().copy(
                envelope = envelopeMeter.finish(),
                mix = mixAnalyzer?.finish(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Decode failed for ${file.name}", e)
            return null
        } finally {
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
        }
    }

    /** Queues one extractor sample (or EOS) and reports whether the input side finished. */
    private fun feedInput(extractor: MediaExtractor, decoder: MediaCodec): Boolean {
        val inputIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
        if (inputIndex < 0) return false
        val input = decoder.getInputBuffer(inputIndex)
        if (input == null) {
            decoder.queueInputBuffer(
                inputIndex,
                0,
                0,
                0L,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
            return true
        }
        val size = extractor.readSampleData(input, 0)
        if (size < 0) {
            decoder.queueInputBuffer(
                inputIndex,
                0,
                0,
                0L,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
            return true
        }
        decoder.queueInputBuffer(
            inputIndex,
            0,
            size,
            extractor.sampleTime.coerceAtLeast(0L),
            0,
        )
        extractor.advance()
        return false
    }

    private fun drainOutput(
        decoder: MediaCodec,
        outputIndex: Int,
        info: MediaCodec.BufferInfo,
        meter: LoudnessMeter,
        envelopeMeter: EnvelopeMeter,
        mixAnalyzer: MixAnalyzer?,
        encoding: Int,
        channels: Int,
        chunk: FloatArray,
    ): Boolean {
        if (info.size <= 0) return true
        val buffer = decoder.getOutputBuffer(outputIndex) ?: return true
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        return feed(meter, envelopeMeter, mixAnalyzer, buffer, encoding, channels, chunk)
    }

    /**
     * Converts one interleaved PCM buffer to floats in [-1, 1] and feeds the meter in
     * [CHUNK_FRAMES] batches. Reuses [chunk]; the loop allocates no per-frame objects.
     */
    private fun feed(
        meter: LoudnessMeter,
        envelopeMeter: EnvelopeMeter,
        mixAnalyzer: MixAnalyzer?,
        buffer: ByteBuffer,
        encoding: Int,
        channels: Int,
        chunk: FloatArray,
    ): Boolean {
        val sampleBytes =
            when (encoding) {
                PCM_16_BIT -> 2
                PCM_24_BIT_PACKED -> 3
                PCM_32_BIT -> 4
                PCM_FLOAT -> 4
                else -> return false
            }
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = sampleBytes * channels
        val end = buffer.limit()
        var offset = buffer.position()
        var chunkFrame = 0
        while (offset + frameBytes <= end) {
            var channel = 0
            while (channel < channels) {
                val sampleOffset = offset + channel * sampleBytes
                chunk[chunkFrame * channels + channel] =
                    when (encoding) {
                        PCM_16_BIT -> buffer.getShort(sampleOffset).toFloat() / 32768.0f
                        PCM_24_BIT_PACKED -> {
                            val low = buffer.get(sampleOffset).toInt() and 0xFF
                            val middle = buffer.get(sampleOffset + 1).toInt() and 0xFF
                            val high = buffer.get(sampleOffset + 2).toInt()
                            (low or (middle shl 8) or (high shl 16)).toFloat() / 8388608.0f
                        }
                        PCM_32_BIT -> buffer.getInt(sampleOffset).toFloat() / 2147483648.0f
                        else -> buffer.getFloat(sampleOffset)
                    }
                channel++
            }
            chunkFrame++
            offset += frameBytes
            if (chunkFrame == CHUNK_FRAMES) {
                meter.accept(chunk, chunkFrame)
                envelopeMeter.accept(chunk, chunkFrame)
                mixAnalyzer?.accept(chunk, chunkFrame)
                chunkFrame = 0
            }
        }
        if (chunkFrame > 0) {
            meter.accept(chunk, chunkFrame)
            envelopeMeter.accept(chunk, chunkFrame)
            mixAnalyzer?.accept(chunk, chunkFrame)
        }
        return true
    }
}
