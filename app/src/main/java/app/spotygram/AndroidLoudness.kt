package app.spotygram

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Android PCM decoder used by [Platform.analyzeLoudness] and
 * [Platform.analyzeLoudnessOutcome].
 *
 * Compressed tracks are decoded with [MediaCodec]. Extractor tracks that are already
 * `audio/raw` (WAV/raw PCM) are fed directly without a codec. Decoded rate/channels are
 * canonicalized before the shared meters: 1/2/6-channel layouts map directly (stereo and
 * 5.1 keep exact BS.1770 weights) while other channel counts are remapped/downmixed to 1,
 * 2 or 6 channels. Sample rates at or above [LOUDNESS_MIN_SAMPLE_RATE] are measured directly
 * by [LoudnessMeter]'s derived BS.1770 K-weighting; arbitrary PCM encodings (8/16/24/32-bit
 * integer and 32-bit float) are decoded with partial-frame bytes carried across buffers.
 * WAV headers are parsed when needed to infer 24-bit/float encoding when the platform omits
 * `KEY_PCM_ENCODING`.
 *
 * The outcome distinguishes permanent unsupported input/format/mime from retryable I/O,
 * interruption and codec errors. Hosts should call this from a worker thread and may
 * interrupt that thread to cancel a long analysis.
 */
object AndroidLoudnessAnalyzer {
    private const val TAG = "MLibLoudness"

    /** Codec timeout in microseconds; short enough to observe thread interruption promptly. */
    private const val TIMEOUT_US = 10_000L

    /** Reusable staging buffer for raw extractor samples (not the whole file). */
    private const val RAW_BUFFER_BYTES = 256 * 1024

    /**
     * Number of consecutive empty output polls tolerated after the input reached EOS.
     * At [TIMEOUT_US] each this is a generous 50 s guard against a wedged decoder.
     */
    private const val MAX_IDLE_AFTER_EOS = 5000

    /** Maximum output-format notifications tolerated after input EOS before declaring a stall. */
    private const val MAX_FORMAT_CHANGES = 16

    /**
     * Decodes [file] and returns its measured loudness, or null for both unsupported and
     * retryable failures. Prefer [analyzeOutcome] when retry policy matters. Never throws for
     * a malformed, unsupported or undecodable file.
     */
    fun analyze(file: File, withMix: Boolean = false): LoudnessAnalysis? =
        (analyzeOutcome(file, withMix) as? LoudnessAnalyzeOutcome.Success)?.analysis

    /** Decodes [file] and returns a structured success/unsupported/retryable outcome. */
    fun analyzeOutcome(file: File, withMix: Boolean = false): LoudnessAnalyzeOutcome {
        if (Thread.currentThread().isInterrupted) {
            return LoudnessAnalyzeOutcome.Retryable("analysis interrupted")
        }
        if (!file.isFile || file.length() <= 0L) {
            return LoudnessAnalyzeOutcome.Retryable("source file unavailable")
        }
        val extractor = MediaExtractor()
        try {
            try {
                extractor.setDataSource(file.absolutePath)
            } catch (e: IOException) {
                if (isUnsupportedContainerFailure(e.message)) {
                    Log.w(TAG, "Unsupported container in ${file.name}: ${e.message}")
                    return LoudnessAnalyzeOutcome.Unsupported(
                        "unsupported container: ${e.message.orEmpty()}".take(200)
                    )
                }
                Log.w(TAG, "Cannot open ${file.name}: ${e.message}")
                return LoudnessAnalyzeOutcome.Retryable("io: ${e.message.orEmpty()}")
            } catch (e: SecurityException) {
                Log.w(TAG, "Cannot read ${file.name}: ${e.message}")
                return LoudnessAnalyzeOutcome.Retryable("io: ${e.message.orEmpty()}")
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Unsupported container in ${file.name}: ${e.message}")
                return LoudnessAnalyzeOutcome.Unsupported(
                    "unsupported container: ${e.message.orEmpty()}".take(200)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open ${file.name}", e)
                return categorize(e)
            }
            val trackIndex = firstAudioTrack(extractor)
            if (trackIndex < 0) {
                Log.w(TAG, "No audio track in ${file.name}")
                return LoudnessAnalyzeOutcome.Unsupported("no audio track")
            }
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
            if (mime.isNullOrEmpty() || !mime.startsWith("audio/")) {
                return LoudnessAnalyzeOutcome.Unsupported("missing audio mime")
            }
            val isRaw = mime == MediaFormat.MIMETYPE_AUDIO_RAW
            val wav = if (isRaw) parseWavPcmHeader(file) else null
            val sampleRate =
                when {
                    format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ->
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    wav != null -> wav.sampleRate
                    else -> null
                }
            val channels =
                when {
                    format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ->
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    wav != null -> wav.channels
                    else -> null
                }
            if (sampleRate == null || channels == null) {
                Log.w(TAG, "Missing audio layout in ${file.name}")
                return LoudnessAnalyzeOutcome.Unsupported("missing audio layout")
            }
            if (sampleRate < LOUDNESS_MIN_SAMPLE_RATE) {
                Log.w(TAG, "Unsupported sample rate $sampleRate in ${file.name}")
                return LoudnessAnalyzeOutcome.Unsupported("unsupported sample rate $sampleRate")
            }
            if (channels <= 0) {
                return LoudnessAnalyzeOutcome.Unsupported("unsupported channel count $channels")
            }
            val channelMask =
                when {
                    format.containsKey(MediaFormat.KEY_CHANNEL_MASK) ->
                        format.getInteger(MediaFormat.KEY_CHANNEL_MASK)
                    wav != null -> wav.channelMask
                    else -> 0
                }
            val declaredEncoding =
                if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                else null
            val rawEncoding =
                when {
                    // A RIFF/WAVE header is authoritative for raw PCM width/format.
                    wav != null -> wav.encoding
                    declaredEncoding != null -> declaredEncoding
                    else -> LoudnessPcmEncoding.PCM_16_BIT
                }
            if (isRaw && !LoudnessPcmEncoding.isSupported(rawEncoding)) {
                Log.w(TAG, "Unsupported raw PCM encoding $rawEncoding in ${file.name}")
                return LoudnessAnalyzeOutcome.Unsupported("unsupported pcm encoding $rawEncoding")
            }
            // Compressed formats may omit or mislabel the decoded PCM encoding; the codec's
            // output-format callback is authoritative and will replace this default.
            val initialEncoding =
                if (LoudnessPcmEncoding.isSupported(declaredEncoding ?: 0))
                    declaredEncoding!!
                else LoudnessPcmEncoding.PCM_16_BIT
            extractor.selectTrack(trackIndex)
            return if (isRaw)
                decodeRaw(
                    extractor,
                    format,
                    sampleRate,
                    channels,
                    channelMask,
                    rawEncoding,
                    file,
                    withMix,
                )
            else
                decodeCompressed(
                    extractor,
                    format,
                    mime,
                    sampleRate,
                    channels,
                    channelMask,
                    initialEncoding,
                    runCatching { parseContainerEncoderTrim(file, mime, sampleRate) }.getOrNull(),
                    file,
                    withMix,
                )
        } catch (e: Exception) {
            Log.w(TAG, "Loudness analysis failed for ${file.name}", e)
            return categorize(e)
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

    private fun formatLong(format: MediaFormat?, key: String): Long? {
        if (format == null) return null
        return try {
            if (!format.containsKey(key)) return null
            format.getInteger(key).toLong().coerceAtLeast(0L)
        } catch (_: Throwable) {
            null
        }
    }

    private fun readFormatEncoderTrim(format: MediaFormat?): Pair<Long?, Long?> {
        if (format == null) return null to null
        val delay = formatLong(format, "encoder-delay")
        val padding = formatLong(format, "encoder-padding")
        return delay to padding
    }

    private fun unsupportedOutputReason(
        sampleRate: Int,
        channels: Int,
        encoding: Int,
    ): String? =
        when {
            !LoudnessPcmEncoding.isSupported(encoding) ->
                "unsupported decoder PCM encoding $encoding"
            sampleRate < LOUDNESS_MIN_SAMPLE_RATE ->
                "unsupported decoder sample rate $sampleRate"
            channels <= 0 -> "unsupported decoder channel count $channels"
            else -> null
        }

    /** WAV/PCM tracks already hold interleaved samples; no decoder is involved. */
    private fun decodeRaw(
        extractor: MediaExtractor,
        format: MediaFormat,
        sampleRate: Int,
        channels: Int,
        channelMask: Int,
        encoding: Int,
        file: File,
        withMix: Boolean,
    ): LoudnessAnalyzeOutcome {
        if (!LoudnessPcmEncoding.isSupported(encoding)) {
            return LoudnessAnalyzeOutcome.Unsupported("unsupported raw PCM encoding $encoding")
        }
        val rawFormatTrim = readFormatEncoderTrim(format)
        val trimPlan =
            resolveDecodeTimelineTrim(
                sampleRate = sampleRate,
                formatEncoderDelay = rawFormatTrim.first,
                formatEncoderPadding = rawFormatTrim.second,
            )
        val sink =
            try {
                LoudnessPcmSink(
                    sampleRate = sampleRate,
                    encoding = encoding,
                    sourceChannels = channels,
                    channelMask = channelMask,
                    withMix = withMix,
                    trimStartFrames = trimPlan.trimStartFrames,
                    trimEndFrames = trimPlan.trimEndFrames,
                )
            } catch (e: IllegalArgumentException) {
                return LoudnessAnalyzeOutcome.Unsupported(e.message ?: "unsupported layout")
            }
        val buffer = ByteBuffer.allocateDirect(RAW_BUFFER_BYTES)
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted) {
                    Log.w(TAG, "Raw analysis interrupted for ${file.name}")
                    return LoudnessAnalyzeOutcome.Retryable("analysis interrupted")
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
                if (!sink.feed(buffer)) {
                    return LoudnessAnalyzeOutcome.Unsupported(
                        "unsupported raw PCM encoding $encoding"
                    )
                }
                extractor.advance()
            }
            return LoudnessAnalyzeOutcome.Success(sink.finish())
        } catch (e: Exception) {
            Log.w(TAG, "Raw decode failed for ${file.name}", e)
            return categorize(e)
        }
    }

    private fun decodeCompressed(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        sampleRate: Int,
        channels: Int,
        channelMask: Int,
        initialEncoding: Int,
        containerTrim: ContainerEncoderTrim?,
        file: File,
        withMix: Boolean,
    ): LoudnessAnalyzeOutcome {
        val bufferInfo = MediaCodec.BufferInfo()
        val decoder =
            try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: IOException) {
                Log.w(TAG, "No decoder for $mime in ${file.name}: ${e.message}")
                return LoudnessAnalyzeOutcome.Unsupported("no decoder for $mime")
            } catch (e: IllegalArgumentException) {
                return LoudnessAnalyzeOutcome.Unsupported("no decoder for $mime")
            } catch (e: Exception) {
                Log.w(TAG, "Decoder creation failed for ${file.name}", e)
                return categorize(e)
            }
        var outputRate = sampleRate
        var outputChannels = channels
        var outputMask = channelMask
        var outputEncoding =
            if (LoudnessPcmEncoding.isSupported(initialEncoding))
                initialEncoding
            else LoudnessPcmEncoding.PCM_16_BIT
        val initialTrim = readFormatEncoderTrim(format)
        var encoderDelayFrames: Long? = initialTrim.first
        var encoderPaddingFrames: Long? = initialTrim.second
        var sink: LoudnessPcmSink? = null
        var inputDone = false
        var outputDone = false
        var idleAfterEos = 0
        var stalledPolls = 0
        var formatChangeGuard = 0
        try {
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Unsupported format $mime in ${file.name}: ${e.message}")
                return LoudnessAnalyzeOutcome.Unsupported(e.message ?: "unsupported codec format")
            } catch (e: Exception) {
                Log.w(TAG, "Decoder configure/start failed for ${file.name}", e)
                return categorize(e)
            }
            while (!outputDone) {
                if (Thread.currentThread().isInterrupted) {
                    Log.w(TAG, "Analysis interrupted for ${file.name}")
                    return LoudnessAnalyzeOutcome.Retryable("analysis interrupted")
                }
                if (!inputDone) inputDone = feedInput(extractor, decoder)
                val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (++formatChangeGuard > MAX_FORMAT_CHANGES) {
                        Log.w(TAG, "Decoder format change loop for ${file.name}")
                        return LoudnessAnalyzeOutcome.Unsupported("decoder format change stalled")
                    }
                    val output = decoder.outputFormat
                    val nextEncoding =
                        if (output.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        else outputEncoding
                    val nextRate =
                        if (output.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                            output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        else outputRate
                    val nextChannels =
                        if (output.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                            output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        else outputChannels
                    val nextMask =
                        if (output.containsKey(MediaFormat.KEY_CHANNEL_MASK))
                            output.getInteger(MediaFormat.KEY_CHANNEL_MASK)
                        else outputMask
                    val outputTrim = readFormatEncoderTrim(output)
                    if (outputTrim.first != null) encoderDelayFrames = outputTrim.first
                    if (outputTrim.second != null) encoderPaddingFrames = outputTrim.second
                    val reason = unsupportedOutputReason(nextRate, nextChannels, nextEncoding)
                    if (reason != null) {
                        Log.w(TAG, "$reason in ${file.name}")
                        return LoudnessAnalyzeOutcome.Unsupported(reason)
                    }
                    val changed =
                        nextEncoding != outputEncoding ||
                            nextRate != outputRate ||
                            nextChannels != outputChannels ||
                            nextMask != outputMask
                    if (changed) {
                        if (sink != null && sink.framesAccepted > 0L) {
                            // A segmented/chained stream can announce a new output layout
                            // after samples were already measured. Re-decoding always hits the
                            // same deterministic boundary, so do not keep retrying it as a
                            // transient stall: terminal-unsupported falls back cleanly.
                            val sameShape =
                                nextRate == outputRate &&
                                    nextChannels == outputChannels &&
                                    nextEncoding == outputEncoding
                            if (sameShape) {
                                // Only the channel mask/layout hint changed; keep the running
                                // meter and continue accepting samples.
                                outputMask = nextMask
                            } else {
                                Log.w(TAG, "Decoder output changed mid-stream for ${file.name}")
                                return LoudnessAnalyzeOutcome.Unsupported(
                                    "unsupported decoder output format change mid-stream"
                                )
                            }
                        } else {
                            // Authoritative decoder output (including HE-AAC doubled rates and
                            // reordered/downmixed channels): rebuild before any frames are fed.
                            sink = null
                            outputEncoding = nextEncoding
                            outputRate = nextRate
                            outputChannels = nextChannels
                            outputMask = nextMask
                        }
                    }
                } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone) {
                        if (++idleAfterEos > MAX_IDLE_AFTER_EOS) {
                            Log.w(TAG, "Decoder stalled after EOS for ${file.name}")
                            return LoudnessAnalyzeOutcome.Retryable("decoder stalled after EOS")
                        }
                    } else if (++stalledPolls > MAX_IDLE_AFTER_EOS) {
                        Log.w(TAG, "Decoder stalled before EOS for ${file.name}")
                        return LoudnessAnalyzeOutcome.Retryable("decoder stalled")
                    }
                } else if (outputIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    // Deprecated notification still emitted by some codecs between segments;
                    // ignore and continue draining instead of spinning.
                    if (inputDone && ++idleAfterEos > MAX_IDLE_AFTER_EOS) {
                        Log.w(TAG, "Decoder stalled after EOS for ${file.name}")
                        return LoudnessAnalyzeOutcome.Retryable("decoder stalled after EOS")
                    }
                } else if (outputIndex >= 0) {
                    stalledPolls = 0
                    if (bufferInfo.size > 0) idleAfterEos = 0 else if (inputDone) idleAfterEos++
                    if (inputDone && idleAfterEos > MAX_IDLE_AFTER_EOS) {
                        Log.w(TAG, "Decoder stalled after EOS for ${file.name}")
                        return LoudnessAnalyzeOutcome.Retryable("decoder stalled after EOS")
                    }
                    val activeSink =
                        if (bufferInfo.size > 0) {
                            val existing = sink
                            if (existing != null) {
                                existing
                            } else {
                                val reason =
                                    unsupportedOutputReason(
                                        outputRate,
                                        outputChannels,
                                        outputEncoding,
                                    )
                                if (reason != null) {
                                    Log.w(TAG, "$reason in ${file.name}")
                                    decoder.releaseOutputBuffer(outputIndex, false)
                                    return LoudnessAnalyzeOutcome.Unsupported(reason)
                                }
                                val presentationTrim =
                                    presentationStartTrimFrames(
                                        bufferInfo.presentationTimeUs,
                                        outputRate,
                                    )
                                val trimPlan =
                                    resolveDecodeTimelineTrim(
                                        sampleRate = outputRate,
                                        mime = mime,
                                        formatEncoderDelay = encoderDelayFrames,
                                        formatEncoderPadding = encoderPaddingFrames,
                                        containerTrim = containerTrim,
                                        presentationTrimFrames = presentationTrim,
                                    )
                                val created =
                                    try {
                                        LoudnessPcmSink(
                                            sampleRate = outputRate,
                                            encoding = outputEncoding,
                                            sourceChannels = outputChannels,
                                            channelMask = outputMask,
                                            withMix = withMix,
                                            trimStartFrames = trimPlan.trimStartFrames,
                                            trimEndFrames = trimPlan.trimEndFrames,
                                        )
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Meter setup failed for ${file.name}", e)
                                        decoder.releaseOutputBuffer(outputIndex, false)
                                        return categorize(e)
                                    }
                                sink = created
                                created
                            }
                        } else {
                            null
                        }
                    var fed = true
                    if (activeSink != null) {
                        val buffer = decoder.getOutputBuffer(outputIndex)
                        if (buffer == null) {
                            decoder.releaseOutputBuffer(outputIndex, false)
                            Log.w(TAG, "Decoder output buffer unavailable for ${file.name}")
                            return LoudnessAnalyzeOutcome.Retryable(
                                "decoder output buffer unavailable"
                            )
                        }
                        buffer.position(bufferInfo.offset)
                        buffer.limit(bufferInfo.offset + bufferInfo.size)
                        fed = activeSink.feed(buffer)
                    }
                    decoder.releaseOutputBuffer(outputIndex, false)
                    if (!fed) {
                        Log.w(TAG, "Unsupported decoder PCM encoding $outputEncoding in ${file.name}")
                        return LoudnessAnalyzeOutcome.Unsupported(
                            "unsupported decoder PCM encoding $outputEncoding"
                        )
                    }
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
            val finalSink =
                sink
                    ?: run {
                        val reason =
                            unsupportedOutputReason(outputRate, outputChannels, outputEncoding)
                        if (reason != null) {
                            return LoudnessAnalyzeOutcome.Unsupported(reason)
                        }
                        LoudnessPcmSink(
                            sampleRate = outputRate,
                            encoding = outputEncoding,
                            sourceChannels = outputChannels,
                            channelMask = outputMask,
                            withMix = withMix,
                        )
                    }
            return LoudnessAnalyzeOutcome.Success(finalSink.finish())
        } catch (e: Exception) {
            Log.w(TAG, "Decode failed for ${file.name}", e)
            return categorize(e)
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

    private fun categorize(e: Throwable): LoudnessAnalyzeOutcome {
        val message = (e.message?.takeIf(String::isNotBlank) ?: e::class.java.simpleName)
            .take(200)
        return when (e) {
            is InterruptedException -> {
                Thread.currentThread().interrupt()
                LoudnessAnalyzeOutcome.Retryable(message)
            }
            is MediaCodec.CodecException,
            is IllegalStateException,
            is IOException -> LoudnessAnalyzeOutcome.Retryable(message)
            is UnsupportedOperationException,
            is IllegalArgumentException -> LoudnessAnalyzeOutcome.Unsupported(message)
            else -> LoudnessAnalyzeOutcome.Retryable(message)
        }
    }
}
