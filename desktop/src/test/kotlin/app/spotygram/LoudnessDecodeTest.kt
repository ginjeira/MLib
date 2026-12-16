package app.spotygram

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessDecodeTest {
    @Test
    fun pcmDecoderSupportsAllIntegerAndFloatEncodings() {
        assertEquals(
            -0.5f,
            decodeMono(LoudnessPcmEncoding.PCM_8_BIT, byteArrayOf(64)),
            0.01f,
        )
        assertEquals(
            -0.5f,
            decodeMono(LoudnessPcmEncoding.PCM_16_BIT, le16(-16384)),
            0.001f,
        )
        assertEquals(
            -0.5f,
            decodeMono(LoudnessPcmEncoding.PCM_24_BIT_PACKED, le24(-4194304)),
            0.001f,
        )
        assertEquals(
            -0.5f,
            decodeMono(LoudnessPcmEncoding.PCM_32_BIT, le32(Int.MIN_VALUE / 2)),
            0.001f,
        )
        assertEquals(
            -0.25f,
            decodeMono(LoudnessPcmEncoding.PCM_FLOAT, le32((-0.25f).toRawBits())),
            0.0001f,
        )
    }

    @Test
    fun pcmDecoderCarriesPartialFramesAcrossBuffers() {
        val remapper = LoudnessChannelRemapper(2)
        val decoder = LoudnessPcmDecoder(LoudnessPcmEncoding.PCM_16_BIT, remapper)
        val bytes = ByteArrayOutputStreamCompat()
        // Three stereo frames at 16-bit: (0.5,-0.5), (0.25,-0.25), (0.0,1.0).
        for ((left, right) in listOf(0.5f to -0.5f, 0.25f to -0.25f, 0f to 1f)) {
            bytes.write(le16((left * 32767).toInt()))
            bytes.write(le16((right * 32767).toInt()))
        }
        val all = bytes.toByteArray()
        val output = ArrayList<Float>()
        val sink: (FloatArray, Int) -> Unit = { samples, frames ->
            for (i in 0 until frames * 2) output += samples[i]
        }
        // Deliberately split through the middle of a sample/frame.
        assertTrue(decoder.feed(ByteBuffer.wrap(all, 0, 7), sink))
        assertEquals(3, decoder.residualBytes)
        assertTrue(decoder.feed(ByteBuffer.wrap(all, 7, all.size - 7), sink))
        assertEquals(0, decoder.residualBytes)
        assertEquals(6, output.size)
        assertEquals(0.5f, output[0], 0.001f)
        assertEquals(-0.5f, output[1], 0.001f)
        assertEquals(0.25f, output[2], 0.001f)
        assertEquals(-0.25f, output[3], 0.001f)
        assertEquals(0f, output[4], 0.001f)
        assertEquals(1f, output[5], 0.001f)
    }

    @Test
    fun channelRemapperKeepsStereoAndFivePointOneExact() {
        val stereo = LoudnessChannelRemapper(2)
        assertTrue(stereo.isIdentity)
        val stereoOut = FloatArray(2)
        stereo.remap(floatArrayOf(0.5f, -0.25f), 1, stereoOut)
        assertEquals(0.5f, stereoOut[0], 0f)
        assertEquals(-0.25f, stereoOut[1], 0f)

        val surround = LoudnessChannelRemapper(6)
        assertTrue(surround.isIdentity)
        assertEquals(6, surround.outputChannels)
        val surroundOut = FloatArray(6)
        surround.remap(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f), 1, surroundOut)
        assertEquals(listOf(1f, 2f, 3f, 4f, 5f, 6f), surroundOut.toList())
    }

    @Test
    fun channelRemapperCanonicalizesThreeFourSevenAndEightChannels() {
        val three = LoudnessChannelRemapper(3)
        assertEquals(6, three.outputChannels)
        val threeOut = FloatArray(6)
        three.remap(floatArrayOf(0.1f, 0.2f, 0.3f), 1, threeOut)
        assertEquals(0.1f, threeOut[0], 0.001f)
        assertEquals(0.2f, threeOut[1], 0.001f)
        assertEquals(0.3f, threeOut[2], 0.001f)
        assertEquals(0f, threeOut[3], 0f)

        val four = LoudnessChannelRemapper(4)
        assertEquals(6, four.outputChannels)
        val fourOut = FloatArray(6)
        four.remap(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), 1, fourOut)
        assertEquals(0.1f, fourOut[0], 0.001f)
        assertEquals(0.2f, fourOut[1], 0.001f)
        assertEquals(0.3f, fourOut[4], 0.001f)
        assertEquals(0.4f, fourOut[5], 0.001f)

        for (channels in listOf(7, 8)) {
            val remapper = LoudnessChannelRemapper(channels)
            assertEquals(6, remapper.outputChannels)
            val input = FloatArray(channels) { 0.25f }
            val out = FloatArray(6)
            remapper.remap(input, 1, out)
            assertTrue(out.all { it.isFinite() })
            assertTrue(out.all { kotlin.math.abs(it) <= 0.5f })
            assertTrue(out.any { kotlin.math.abs(it) > 0.1f })
        }

        val nine = LoudnessChannelRemapper(9)
        assertEquals(2, nine.outputChannels)
        val nineOut = FloatArray(2)
        nine.remap(FloatArray(9) { 0.25f }, 1, nineOut)
        assertTrue(nineOut.all { it.isFinite() })
    }

    @Test
    fun wavHeaderParses24BitAndFloatFormats() {
        val root = Files.createTempDirectory("mlib-wav-header").toFile()
        try {
            val pcm24 =
                wavFile(
                    root,
                    "pcm24.wav",
                    format = 1,
                    channels = 2,
                    sampleRate = 96_000,
                    bits = 24,
                )
            val parsed24 = parseWavPcmHeader(pcm24)
            assertNotNull(parsed24)
            assertEquals(LoudnessPcmEncoding.PCM_24_BIT_PACKED, parsed24!!.encoding)
            assertEquals(2, parsed24.channels)
            assertEquals(96_000, parsed24.sampleRate)

            val float =
                wavFile(
                    root,
                    "float.wav",
                    format = 3,
                    channels = 1,
                    sampleRate = 48_000,
                    bits = 32,
                )
            val parsedFloat = parseWavPcmHeader(float)
            assertEquals(LoudnessPcmEncoding.PCM_FLOAT, parsedFloat!!.encoding)

            val broken = File(root, "broken.wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            assertNull(parseWavPcmHeader(broken))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pcmSinkFeedsCanonicalMetersAtNinetySixKilohertzWithSplitBytes() {
        val rate = 96_000
        val frames = rate
        val samples = FloatArray(frames) { index ->
            (0.5 * sin(2.0 * PI * 1_000.0 * index / rate)).toFloat()
        }
        val raw = ByteArray(frames * 4)
        val view = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) view.putFloat(sample)
        val sink = LoudnessPcmSink(rate, LoudnessPcmEncoding.PCM_FLOAT, 1, 0, withMix = false)
        val buffer = ByteBuffer.wrap(raw)
        // Split at non-frame-aligned byte boundaries.
        val first = 17
        assertTrue(sink.feed(ByteBuffer.wrap(raw, 0, first).slice()))
        assertTrue(sink.feed(ByteBuffer.wrap(raw, first, raw.size - first).slice()))
        val result = sink.finish()

        val direct = LoudnessMeter(rate, 1)
        direct.accept(samples, frames)
        val expected = direct.finish()
        assertEquals(expected.lufs, result.lufs, 0.001)
        assertEquals(expected.truePeakDbtp, result.truePeakDbtp, 0.001)
        assertEquals(expected.samplePeakDbfs, result.samplePeakDbfs, 0.001)
        assertTrue(result.lufs.isFinite())
    }

    @Test
    fun wavExtensibleChannelMaskMapsToAndroidChannelOutBits() {
        assertEquals(0, wavChannelMaskToAndroid(0))
        // WAV 5.1: FL|FR|FC|LFE|BL|BR = 0x3F -> Android 0xFC.
        assertEquals(0xFC, wavChannelMaskToAndroid(0x3F))
        // WAV front center bit 0x4 -> Android front center 0x10.
        assertEquals(LoudnessChannelMask.FRONT_CENTER, wavChannelMaskToAndroid(0x4))
        // WAV side left 0x200 -> Android side left 0x800.
        assertEquals(LoudnessChannelMask.SIDE_LEFT, wavChannelMaskToAndroid(0x200))

        val root = Files.createTempDirectory("mlib-wav-extensible").toFile()
        try {
            val extensible = wavFileExtensible(root, "ext.wav", channels = 6, mask = 0x3F)
            val parsed = parseWavPcmHeader(extensible)
            assertNotNull(parsed)
            assertEquals(LoudnessChannelMask.FRONT_LEFT or
                LoudnessChannelMask.FRONT_RIGHT or
                LoudnessChannelMask.FRONT_CENTER or
                LoudnessChannelMask.LOW_FREQUENCY or
                LoudnessChannelMask.BACK_LEFT or
                LoudnessChannelMask.BACK_RIGHT, parsed!!.channelMask)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mediaExtractorContainerFailureClassification() {
        assertTrue(isUnsupportedContainerFailure("Failed to instantiate extractor."))
        assertTrue(isUnsupportedContainerFailure("unsupported format"))
        assertTrue(isUnsupportedContainerFailure("Malformed file"))
        assertFalse(isUnsupportedContainerFailure("Permission denied"))
        assertFalse(isUnsupportedContainerFailure("No such file or directory"))
        assertFalse(isUnsupportedContainerFailure(null))
    }

    @Test
    fun nonSupportedEncodingIsRejectedByDecoder() {
        val remapper = LoudnessChannelRemapper(1)
        val decoder = LoudnessPcmDecoder(999, remapper)
        assertFalse(decoder.supported)
        assertFalse(decoder.feed(ByteBuffer.wrap(byteArrayOf(1, 2, 3))) { _, _ -> })
    }

    @Test
    fun pcmTimelineTrimmerSkipsLeadingAndDropsTrailingFramesAcrossChunks() {
        val channels = 2
        val totalFrames = 10
        val input = FloatArray(totalFrames * channels)
        for (frame in 0 until totalFrames) {
            input[frame * channels] = (frame + 1).toFloat()
            input[frame * channels + 1] = -(frame + 1).toFloat()
        }
        val trimmer = PcmTimelineTrimmer(channels, trimStartFrames = 2L, trimEndFrames = 3L)
        val output = ArrayList<Float>()
        val chunkSizes = intArrayOf(1, 4, 2, 3)
        var frameOffset = 0
        var chunkIndex = 0
        while (frameOffset < totalFrames) {
            val count = chunkSizes[chunkIndex % chunkSizes.size].coerceAtMost(totalFrames - frameOffset)
            val chunk = FloatArray(count * channels)
            System.arraycopy(input, frameOffset * channels, chunk, 0, chunk.size)
            trimmer.accept(chunk, count) { samples, frames ->
                for (index in 0 until frames * channels) output.add(samples[index])
            }
            frameOffset += count
            chunkIndex++
        }
        trimmer.finish()
        trimmer.finish()
        // Frames 2..6 (1-based values 3..7) survive: 10 - 2 leading - 3 trailing = 5.
        assertEquals(5 * channels, output.size)
        for (position in 0 until 5) {
            val expected = (position + 3).toFloat()
            assertEquals(expected, output[position * channels], 0f)
            assertEquals(-expected, output[position * channels + 1], 0f)
        }
    }

    @Test
    fun decodeTimelineTrimResolverHonorsFormatContainerAndPresentationWithoutDoubleTrim() {
        val container = ContainerEncoderTrim(200L, 100L, 48_000, "test")
        val formatWin =
            resolveDecodeTimelineTrim(
                sampleRate = 48_000,
                mime = "audio/mpeg",
                formatEncoderDelay = 100L,
                formatEncoderPadding = 50L,
                containerTrim = container,
            )
        assertEquals(100L, formatWin.trimStartFrames)
        assertEquals(50L, formatWin.trimEndFrames)
        assertEquals("format", formatWin.source)

        val containerWin =
            resolveDecodeTimelineTrim(
                sampleRate = 48_000,
                mime = "audio/mpeg",
                containerTrim = container,
            )
        assertEquals(200L, containerWin.trimStartFrames)
        assertEquals(100L, containerWin.trimEndFrames)
        assertEquals("container:test", containerWin.source)

        val scaled =
            resolveDecodeTimelineTrim(
                sampleRate = 24_000,
                mime = "audio/mpeg",
                containerTrim = container,
            )
        assertEquals(100L, scaled.trimStartFrames)
        assertEquals(50L, scaled.trimEndFrames)

        val presentationDedup =
            resolveDecodeTimelineTrim(
                sampleRate = 48_000,
                mime = "audio/mpeg",
                formatEncoderDelay = 100L,
                formatEncoderPadding = 50L,
                containerTrim = container,
                presentationTrimFrames = 250L,
            )
        assertEquals(250L, presentationDedup.trimStartFrames)
        assertEquals(50L, presentationDedup.trimEndFrames)

        val presentationOnly =
            resolveDecodeTimelineTrim(
                sampleRate = 48_000,
                presentationTrimFrames = 240L,
            )
        assertEquals(240L, presentationOnly.trimStartFrames)
        assertEquals(0L, presentationOnly.trimEndFrames)
        assertTrue(presentationOnly.source.startsWith("none"))

        val bounded =
            resolveDecodeTimelineTrim(
                sampleRate = 48_000,
                formatEncoderDelay = 10_000_000L,
                formatEncoderPadding = 10_000_000L,
            )
        assertEquals(96_000L, bounded.trimStartFrames)
        assertEquals(96_000L, bounded.trimEndFrames)

        assertEquals(2_400L, presentationStartTrimFrames(-50_000L, 48_000))
        assertEquals(1L, presentationStartTrimFrames(-1L, 48_000))
        assertEquals(0L, presentationStartTrimFrames(50_000L, 48_000))
        assertEquals(0L, presentationStartTrimFrames(null, 48_000))
    }

    @Test
    fun parsesLameMp3AndOpusAndItunesEncoderTrimMetadata() {
        val root = Files.createTempDirectory("mlib-decode-trim").toFile()
        try {
            val id3 = byteArrayOf(
                'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, 0, 5,
            ) + ByteArray(5)
            val frame = ByteArray(4 + 32 + 8 + 24)
            frame[0] = 0xFF.toByte()
            frame[1] = 0xFB.toByte()
            frame[2] = 0x90.toByte()
            frame[3] = 0x00
            "Xing".toByteArray(Charsets.ISO_8859_1).copyInto(frame, 36)
            "LAME3.100".toByteArray(Charsets.ISO_8859_1).copyInto(frame, 44)
            val delay = 0x840
            val padding = 0x1C0
            frame[65] = (delay shr 4).toByte()
            frame[66] = (((delay and 0x0F) shl 4) or (padding shr 8)).toByte()
            frame[67] = (padding and 0xFF).toByte()
            val mp3 = File(root, "tagged.mp3").apply { writeBytes(id3 + frame) }
            val mp3Trim = parseMp3EncoderTrim(mp3)
            assertNotNull(mp3Trim)
            assertEquals(2_112L, mp3Trim!!.startFrames)
            assertEquals(448L, mp3Trim.endFrames)
            assertEquals(44_100, mp3Trim.referenceSampleRate)
            assertEquals("mp3-lame", mp3Trim.source)

            val oggHeader = ByteArray(27)
            "OggS".toByteArray(Charsets.ISO_8859_1).copyInto(oggHeader, 0)
            oggHeader[26] = 1
            val opusPayload = ByteArray(19)
            "OpusHead".toByteArray(Charsets.ISO_8859_1).copyInto(opusPayload, 0)
            opusPayload[8] = 1
            opusPayload[9] = 2
            opusPayload[10] = (312 and 0xFF).toByte()
            opusPayload[11] = ((312 shr 8) and 0xFF).toByte()
            opusPayload[12] = 0x80.toByte()
            opusPayload[13] = 0xBB.toByte()
            val opus =
                File(root, "tagged.opus").apply {
                    writeBytes(oggHeader + byteArrayOf(19) + opusPayload)
                }
            val opusTrim = parseOpusPreSkipTrim(opus)
            assertNotNull(opusTrim)
            assertEquals(312L, opusTrim!!.startFrames)
            assertEquals(0L, opusTrim.endFrames)
            assertEquals(48_000, opusTrim.referenceSampleRate)
            assertEquals("opus-preskip", opusTrim.source)

            val mp4 =
                File(root, "tagged.m4a").apply {
                    writeBytes(
                        "junk".toByteArray() +
                            "iTunSMPB".toByteArray(Charsets.ISO_8859_1) +
                            byteArrayOf(0) +
                            " 00000000 00000840 000001C0 0000000000010000"
                                .toByteArray(Charsets.ISO_8859_1)
                    )
                }
            val mp4Trim = parseMp4EncoderTrim(mp4)
            assertNotNull(mp4Trim)
            assertEquals(2_112L, mp4Trim!!.startFrames)
            assertEquals(448L, mp4Trim.endFrames)
            assertEquals("mp4-itunsmpb", mp4Trim.source)

            assertEquals(
                "mp3-lame",
                parseContainerEncoderTrim(mp3, "audio/mpeg")?.source,
            )
            assertNull(parseContainerEncoderTrim(File(root, "missing.mp3"), "audio/mpeg"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pcmSinkTrimsLeadingAndTrailingSamplesBeforeMetering() {
        val rate = 48_000
        val lead = 1_000
        val body = 2_000
        val trail = 500
        val total = lead + body + trail
        val all = FloatArray(total)
        val bodySamples = FloatArray(body)
        for (frame in 0 until total) {
            val value =
                when {
                    frame < lead -> 0.9f
                    frame < lead + body -> {
                        val sample =
                            (0.3 * sin(2.0 * PI * 440.0 * (frame - lead) / rate)).toFloat()
                        bodySamples[frame - lead] = sample
                        sample
                    }
                    else -> -0.8f
                }
            all[frame] = value
        }
        val direct = LoudnessMeter(rate, 1)
        direct.accept(bodySamples, body)
        val expected = direct.finish()

        val raw = ByteArray(total * 4)
        val view = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in all) view.putFloat(sample)
        val sink =
            LoudnessPcmSink(
                sampleRate = rate,
                encoding = LoudnessPcmEncoding.PCM_FLOAT,
                sourceChannels = 1,
                channelMask = 0,
                withMix = false,
                trimStartFrames = lead.toLong(),
                trimEndFrames = trail.toLong(),
            )
        val cuts = intArrayOf(1_003, 4_001, 2_017)
        var offset = 0
        var cutIndex = 0
        while (offset < raw.size) {
            val length = cuts[cutIndex % cuts.size].coerceAtMost(raw.size - offset)
            assertTrue(sink.feed(ByteBuffer.wrap(raw, offset, length).slice()))
            offset += length
            cutIndex++
        }
        val result = sink.finish()
        assertEquals(expected.lufs, result.lufs, 1e-6)
        assertEquals(expected.truePeakDbtp, result.truePeakDbtp, 1e-6)
        assertEquals(expected.samplePeakDbfs, result.samplePeakDbfs, 1e-6)
        assertEquals(41L, result.envelope?.durationMs)
        assertEquals(body.toLong(), sink.framesAccepted)
    }


    @Test
    fun mp4ItunesTrimScalesForDoubleRateHeAacAndAvoidsDoubleTrim() {
        val root = Files.createTempDirectory("mlib-decode-trim-heaac").toFile()
        try {
            val itunesSuffix =
                "iTunSMPB".toByteArray(Charsets.ISO_8859_1) +
                    byteArrayOf(0) +
                    " 00000000 00000840 000001C0 0000000000010000"
                        .toByteArray(Charsets.ISO_8859_1)
            fun mp4Box(type: String, payload: ByteArray): ByteArray {
                val size = 8 + payload.size
                val out = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
                out.putInt(size)
                out.put(type.toByteArray(Charsets.ISO_8859_1))
                out.put(payload)
                return out.array()
            }
            val mdhd = ByteArray(24)
            ByteBuffer.wrap(mdhd).order(ByteOrder.BIG_ENDIAN).putInt(12, 22_050)
            val hdlr = ByteArray(24)
            "soun".toByteArray(Charsets.ISO_8859_1).copyInto(hdlr, 8)
            val mdia = mp4Box("mdia", mp4Box("mdhd", mdhd) + mp4Box("hdlr", hdlr))
            val trak = mp4Box("trak", mdia)
            val moov = mp4Box("moov", trak)
            val mp4 =
                File(root, "heaac.m4a").apply {
                    writeBytes(
                        mp4Box("ftyp", "M4A ".toByteArray(Charsets.ISO_8859_1)) +
                            moov +
                            itunesSuffix
                    )
                }
            val parsed = parseMp4EncoderTrim(mp4)
            assertNotNull(parsed)
            assertEquals(2_112L, parsed!!.startFrames)
            assertEquals(448L, parsed.endFrames)
            assertEquals(22_050, parsed.referenceSampleRate)
            assertEquals("mp4-itunsmpb", parsed.source)

            val bare =
                File(root, "bare.m4a").apply {
                    writeBytes(
                        "junk".toByteArray() +
                            itunesSuffix
                    )
                }
            val fallbackRate = parseMp4EncoderTrim(bare, referenceSampleRate = 24_000)
            assertNotNull(fallbackRate)
            assertEquals(24_000, fallbackRate!!.referenceSampleRate)

            val scaled =
                resolveDecodeTimelineTrim(
                    sampleRate = 44_100,
                    mime = "audio/mp4",
                    containerTrim = parsed,
                )
            assertEquals(4_224L, scaled.trimStartFrames)
            assertEquals(896L, scaled.trimEndFrames)
            assertEquals("container:mp4-itunsmpb", scaled.source)

            val formatWins =
                resolveDecodeTimelineTrim(
                    sampleRate = 44_100,
                    mime = "audio/mp4",
                    formatEncoderDelay = 1_050L,
                    formatEncoderPadding = 220L,
                    containerTrim = parsed,
                    presentationTrimFrames = 500L,
                )
            assertEquals(1_050L, formatWins.trimStartFrames)
            assertEquals(220L, formatWins.trimEndFrames)
            assertEquals("format", formatWins.source)

            val presentationMax =
                resolveDecodeTimelineTrim(
                    sampleRate = 44_100,
                    mime = "audio/mp4",
                    formatEncoderDelay = 1_050L,
                    formatEncoderPadding = 220L,
                    containerTrim = parsed,
                    presentationTrimFrames = 4_224L,
                )
            assertEquals(4_224L, presentationMax.trimStartFrames)
            assertEquals(220L, presentationMax.trimEndFrames)

            val presentationDedup =
                resolveDecodeTimelineTrim(
                    sampleRate = 44_100,
                    mime = "audio/mp4",
                    containerTrim = parsed,
                    presentationTrimFrames = 4_224L,
                )
            assertEquals(4_224L, presentationDedup.trimStartFrames)
            assertEquals(896L, presentationDedup.trimEndFrames)

            val guarded =
                resolveDecodeTimelineTrim(
                    sampleRate = 44_100,
                    mime = "audio/mp4",
                    containerTrim = ContainerEncoderTrim(2_112L, 448L, 0, "mp4-itunsmpb"),
                )
            assertEquals(2_112L, guarded.trimStartFrames)
            assertEquals(448L, guarded.trimEndFrames)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mp4ItunesTrimUsesHeAacCoreRateFromAudioSpecificConfig() {
        val root = Files.createTempDirectory("mlib-decode-trim-asc").toFile()
        try {
            fun box(type: String, payload: ByteArray): ByteArray {
                val out = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
                out.putInt(8 + payload.size)
                out.put(type.toByteArray(Charsets.ISO_8859_1))
                out.put(payload)
                return out.array()
            }
            val asc = byteArrayOf(0x2B, 0x92.toByte(), 0x08, 0x00)
            val specific = byteArrayOf(0x05, asc.size.toByte()) + asc
            val decoderConfig =
                byteArrayOf(0x04, (13 + specific.size).toByte()) +
                    ByteArray(13) +
                    specific
            val esDescriptor =
                byteArrayOf(0x03, (3 + decoderConfig.size).toByte(), 0, 0, 0) +
                    decoderConfig
            val esds = box("esds", ByteArray(4) + esDescriptor)
            val audioEntryFields = ByteBuffer.allocate(28).order(ByteOrder.BIG_ENDIAN)
            audioEntryFields.put(ByteArray(8))
            audioEntryFields.putShort(0)
            audioEntryFields.putShort(2)
            audioEntryFields.putShort(16)
            audioEntryFields.putShort(0)
            audioEntryFields.putShort(0)
            audioEntryFields.putInt(44_100 shl 16)
            val mp4a = box("mp4a", audioEntryFields.array() + esds)
            val stsdPayload =
                ByteBuffer.allocate(8 + mp4a.size).order(ByteOrder.BIG_ENDIAN)
                    .putInt(0)
                    .putInt(1)
                    .put(mp4a)
                    .array()
            val stbl = box("stbl", box("stsd", stsdPayload))
            val mdhd = ByteArray(24)
            ByteBuffer.wrap(mdhd).order(ByteOrder.BIG_ENDIAN).putInt(12, 44_100)
            val hdlr = ByteArray(24)
            "soun".toByteArray(Charsets.ISO_8859_1).copyInto(hdlr, 8)
            val mdia =
                box(
                    "mdia",
                    box("mdhd", mdhd) + box("hdlr", hdlr) + box("minf", stbl),
                )
            val file =
                File(root, "heaac-asc.m4a").apply {
                    writeBytes(
                        box("ftyp", "M4A ".toByteArray(Charsets.ISO_8859_1)) +
                            box("moov", box("trak", mdia)) +
                            "iTunSMPB".toByteArray(Charsets.ISO_8859_1) +
                            byteArrayOf(0) +
                            " 00000000 00000840 000001C0 0000000000010000"
                                .toByteArray(Charsets.ISO_8859_1)
                    )
                }
            val parsed = parseMp4EncoderTrim(file)
            assertNotNull(parsed)
            assertEquals(22_050, parsed!!.referenceSampleRate)
            assertEquals(22_050, parseContainerEncoderTrim(file, "audio/mp4")!!.referenceSampleRate)
            val scaled = resolveDecodeTimelineTrim(44_100, "audio/mp4", containerTrim = parsed)
            assertEquals(4_224L, scaled.trimStartFrames)
            assertEquals(896L, scaled.trimEndFrames)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun parsesMp3XingTagWhenFrameHasCrc() {
        val root = Files.createTempDirectory("mlib-decode-mp3-crc").toFile()
        try {
            val frame = ByteArray(4 + 2 + 32 + 8 + 24)
            frame[0] = 0xFF.toByte()
            frame[1] = 0xFA.toByte()
            frame[2] = 0x90.toByte()
            frame[3] = 0x00
            "Xing".toByteArray(Charsets.ISO_8859_1).copyInto(frame, 38)
            "LAME3.100".toByteArray(Charsets.ISO_8859_1).copyInto(frame, 46)
            val delay = 0x840
            val padding = 0x1C0
            frame[67] = (delay shr 4).toByte()
            frame[68] = (((delay and 0x0F) shl 4) or (padding shr 8)).toByte()
            frame[69] = (padding and 0xFF).toByte()
            val mp3 = File(root, "crc.mp3").apply { writeBytes(frame) }
            val trim = parseMp3EncoderTrim(mp3)
            assertNotNull(trim)
            assertEquals(2_112L, trim!!.startFrames)
            assertEquals(448L, trim.endFrames)
            assertEquals(44_100, trim.referenceSampleRate)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun decodeMono(encoding: Int, bytes: ByteArray): Float {
        val decoder = LoudnessPcmDecoder(encoding, LoudnessChannelRemapper(1))
        var value = Float.NaN
        assertTrue(decoder.feed(ByteBuffer.wrap(bytes)) { samples, frames ->
            if (frames > 0) value = samples[0]
        })
        return value
    }

    private fun le16(value: Int): ByteArray =
        byteArrayOf((value and 0xff).toByte(), ((value shr 8) and 0xff).toByte())

    private fun le24(value: Int): ByteArray =
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
        )

    private fun le32(value: Int): ByteArray =
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 24) and 0xff).toByte(),
        )

    private fun wavFile(
        root: File,
        name: String,
        format: Int,
        channels: Int,
        sampleRate: Int,
        bits: Int,
    ): File {
        val fmt = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        fmt.putShort(format.toShort())
        fmt.putShort(channels.toShort())
        fmt.putInt(sampleRate)
        fmt.putInt(sampleRate * channels * bits / 8)
        fmt.putShort((channels * bits / 8).toShort())
        fmt.putShort(bits.toShort())
        val data = byteArrayOf(0, 0, 0, 0)
        val bodySize = 4 + (8 + fmt.capacity()) + (8 + data.size)
        val out = ByteBuffer.allocate(8 + bodySize).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.ISO_8859_1))
        out.putInt(bodySize)
        out.put("WAVE".toByteArray(Charsets.ISO_8859_1))
        out.put("fmt ".toByteArray(Charsets.ISO_8859_1))
        out.putInt(fmt.capacity())
        out.put(fmt.array())
        out.put("data".toByteArray(Charsets.ISO_8859_1))
        out.putInt(data.size)
        out.put(data)
        return File(root, name).apply { writeBytes(out.array()) }
    }

    private fun wavFileExtensible(
        root: File,
        name: String,
        channels: Int,
        mask: Int,
    ): File {
        // WAVE_FORMAT_EXTENSIBLE fmt chunk is 40 bytes; subformat at 24 is PCM GUID first 2 bytes.
        val fmt = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        fmt.putShort(0xFFFE.toShort())
        fmt.putShort(channels.toShort())
        fmt.putInt(48_000)
        fmt.putInt(48_000 * channels * 2)
        fmt.putShort((channels * 2).toShort())
        fmt.putShort(16)
        fmt.putShort(22) // cbSize
        fmt.putShort(16) // validBitsPerSample
        fmt.putInt(mask)
        fmt.putShort(1) // subformat PCM
        fmt.put(ByteArray(14))
        val data = byteArrayOf(0, 0, 0, 0)
        val bodySize = 4 + (8 + fmt.capacity()) + (8 + data.size)
        val out = ByteBuffer.allocate(8 + bodySize).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.ISO_8859_1))
        out.putInt(bodySize)
        out.put("WAVE".toByteArray(Charsets.ISO_8859_1))
        out.put("fmt ".toByteArray(Charsets.ISO_8859_1))
        out.putInt(fmt.capacity())
        out.put(fmt.array())
        out.put("data".toByteArray(Charsets.ISO_8859_1))
        out.putInt(data.size)
        out.put(data)
        return File(root, name).apply { writeBytes(out.array()) }
    }

    private class ByteArrayOutputStreamCompat {
        private val out = java.io.ByteArrayOutputStream()
        fun write(bytes: ByteArray) = out.write(bytes)
        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
