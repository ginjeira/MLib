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
