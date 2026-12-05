package com.metrolist.music.eq.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQ
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.AudioQualityCategory
import com.metrolist.music.utils.AudioQualityHelper
import com.metrolist.music.utils.DecodedPcmMetadata
import com.metrolist.music.utils.SourceAudioMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CustomEqualizerAudioProcessorTest {

    @Test
    fun `configure accepts 16-bit and 24-bit PCM stereo and mono`() {
        val processor = CustomEqualizerAudioProcessor()

        val format16BitStereo = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        val output16Bit = processor.configure(format16BitStereo)
        assertTrue(processor.isActive)
        assertEquals(44100, output16Bit.sampleRate)
        assertEquals(2, output16Bit.channelCount)

        val format24BitStereo = AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT)
        val output24Bit = processor.configure(format24BitStereo)
        assertTrue(processor.isActive)
        assertEquals(48000, output24Bit.sampleRate)
        assertEquals(C.ENCODING_PCM_24BIT, output24Bit.encoding)

        val formatUnsupported = AudioProcessor.AudioFormat(44100, 6, C.ENCODING_PCM_16BIT)
        val outputUnsupported = processor.configure(formatUnsupported)
        assertFalse(processor.isActive)
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, outputUnsupported)
    }

    @Test
    fun `disabled equalizer passes through 24-bit audio unchanged`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_24BIT))
        processor.disable()

        // 24-bit stereo sample buffer (2 samples = 12 bytes)
        val inputBytes = byteArrayOf(
            0x12, 0x34, 0x56, // L sample 1
            0x78, 0x9A.toByte(), 0x1B, // R sample 1
            0xAA.toByte(), 0xBB.toByte(), 0x7F, // L sample 2 (positive max)
            0x00, 0x00, 0x80.toByte() // R sample 2 (negative min)
        )
        val inputBuffer = ByteBuffer.wrap(inputBytes).order(ByteOrder.LITTLE_ENDIAN)

        processor.queueInput(inputBuffer)
        val outputBuffer = processor.output

        val outputBytes = ByteArray(outputBuffer.remaining())
        outputBuffer.get(outputBytes)

        assertEquals(inputBytes.size, outputBytes.size)
        for (i in inputBytes.indices) {
            assertEquals(inputBytes[i], outputBytes[i])
        }
    }

    @Test
    fun `24-bit stereo processing calculates independent left and right numerical outputs with 3-byte packing`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_24BIT))

        val eq = ParametricEQ(
            preamp = 3.0, // +3 dB preamp (~1.4125x gain)
            bands = listOf(
                ParametricEQBand(
                    frequency = 1000.0,
                    gain = 3.0,
                    q = 1.0,
                    filterType = FilterType.PK,
                    enabled = true
                )
            )
        )
        processor.applyProfile(eq)

        // Stereo 24-bit frame: Left = +2000000 (0x1E8480), Right = -2000000 (-0x1E8480 -> 0xE17B80)
        val inputBuffer = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN)
        // L: +2000000 = 0x80, 0x84, 0x1E
        inputBuffer.put(0x80.toByte())
        inputBuffer.put(0x84.toByte())
        inputBuffer.put(0x1E.toByte())
        // R: -2000000 = 0x80, 0x7B, 0xE1
        inputBuffer.put(0x80.toByte())
        inputBuffer.put(0x7B.toByte())
        inputBuffer.put(0xE1.toByte())
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(6, output.remaining())

        val b0L = output.get().toInt() and 0xFF
        val b1L = output.get().toInt() and 0xFF
        val b2L = output.get().toInt()
        val outSampleL = (b2L shl 16) or (b1L shl 8) or b0L

        val b0R = output.get().toInt() and 0xFF
        val b1R = output.get().toInt() and 0xFF
        val b2R = output.get().toInt()
        val outSampleR = (b2R shl 16) or (b1R shl 8) or b0R

        // Verify independent processing of positive L and negative R channels
        assertTrue("Expected positive left output", outSampleL > 2000000)
        assertTrue("Expected negative right output", outSampleR < -2000000)
    }

    @Test
    fun `24-bit partial frames at buffer boundary are safely ignored until full frame is available`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_24BIT))

        val eq = ParametricEQ(
            preamp = 0.0,
            bands = listOf(
                ParametricEQBand(
                    frequency = 1000.0,
                    gain = 0.0,
                    q = 1.0,
                    filterType = FilterType.PK,
                    enabled = true
                )
            )
        )
        processor.applyProfile(eq)

        // 4 bytes = 1 full 3-byte 24-bit sample + 1 incomplete trailing byte
        val inputBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.put(0x12.toByte())
        inputBuffer.put(0x34.toByte())
        inputBuffer.put(0x56.toByte())
        inputBuffer.put(0x78.toByte()) // Incomplete second sample byte
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        // Exactly 3 bytes (1 full 24-bit frame) should be emitted
        assertEquals(3, output.remaining())
        assertEquals(0x12.toByte(), output.get())
        assertEquals(0x34.toByte(), output.get())
        assertEquals(0x56.toByte(), output.get())
    }

    @Test
    fun `consecutive buffer processing with trailing incomplete 24-bit frame preserves full sample sequence`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_24BIT))

        val eq = ParametricEQ(
            preamp = 0.0,
            bands = listOf(
                ParametricEQBand(
                    frequency = 1000.0,
                    gain = 0.0,
                    q = 1.0,
                    filterType = FilterType.PK,
                    enabled = true
                )
            )
        )
        processor.applyProfile(eq)

        // Buffer 1: 5 bytes = 1 full 3-byte frame (0x11, 0x22, 0x33) + 2 trailing bytes (0x44, 0x55)
        val buf1 = ByteBuffer.allocateDirect(5).order(ByteOrder.LITTLE_ENDIAN)
        buf1.put(0x11.toByte())
        buf1.put(0x22.toByte())
        buf1.put(0x33.toByte())
        buf1.put(0x44.toByte())
        buf1.put(0x55.toByte())
        buf1.flip()

        processor.queueInput(buf1)
        val out1 = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(3, out1.remaining())
        assertEquals(0x11.toByte(), out1.get())
        assertEquals(0x22.toByte(), out1.get())
        assertEquals(0x33.toByte(), out1.get())

        assertEquals(2, buf1.remaining()) // 2 trailing bytes remain in buf1

        // Buffer 2: Combine unconsumed 2 bytes from buf1 + 1 new byte (0x66) to form second frame
        val buf2 = ByteBuffer.allocateDirect(3).order(ByteOrder.LITTLE_ENDIAN)
        buf2.put(buf1) // Copies remaining 0x44, 0x55
        buf2.put(0x66.toByte())
        buf2.flip()

        processor.queueInput(buf2)
        val out2 = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(3, out2.remaining())
        assertEquals(0x44.toByte(), out2.get())
        assertEquals(0x55.toByte(), out2.get())
        assertEquals(0x66.toByte(), out2.get())
    }

    @Test
    fun `flush and reset clear audio processor state cleanly`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))

        val eq = ParametricEQ(preamp = 6.0, bands = emptyList())
        processor.applyProfile(eq)

        val inputBuffer = ByteBuffer.allocateDirect(2).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.putShort(1000.toShort())
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        @Suppress("DEPRECATION")
        processor.flush()

        assertEquals(0, processor.output.remaining())

        processor.reset()
        assertFalse(processor.isActive)
    }

    @Test
    fun `24-bit signed minimum and maximum endpoints process accurately without overflow`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_24BIT))

        val eq = ParametricEQ(preamp = 0.0, bands = emptyList())
        processor.applyProfile(eq)

        // Min negative (-8388608) and Max positive (8388607)
        val inputBuffer = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN)
        // -8388608 -> 0x800000
        inputBuffer.put(0x00.toByte())
        inputBuffer.put(0x00.toByte())
        inputBuffer.put(0x80.toByte())
        // +8388607 -> 0x7FFFFF
        inputBuffer.put(0xFF.toByte())
        inputBuffer.put(0xFF.toByte())
        inputBuffer.put(0x7F.toByte())
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(6, output.remaining())

        val neg0 = output.get().toInt() and 0xFF
        val neg1 = output.get().toInt() and 0xFF
        val neg2 = output.get().toInt()
        val negSample = (neg2 shl 16) or (neg1 shl 8) or neg0

        val pos0 = output.get().toInt() and 0xFF
        val pos1 = output.get().toInt() and 0xFF
        val pos2 = output.get().toInt()
        val posSample = (pos2 shl 16) or (pos1 shl 8) or pos0

        assertEquals(-8388608, negSample)
        assertEquals(8388607, posSample)
    }

    @Test
    fun `16-bit PCM regression produces expected filtered short values matching mathematical biquad baseline`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))

        val eq = ParametricEQ(
            preamp = 6.0, // +6 dB preamp (~1.995262x gain)
            bands = emptyList()
        )
        processor.applyProfile(eq)

        // Test positive sample (+10000) and negative sample (-10000)
        val inputBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.putShort(10000.toShort())
        inputBuffer.putShort((-10000).toShort())
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(4, output.remaining())
        val posSample = output.getShort()
        val negSample = output.getShort()

        // Exact gain equation: 10000 * 10^(6/20) = 19952.62 -> 19952
        assertEquals(19952.toShort(), posSample)
        assertEquals((-19952).toShort(), negSample)
    }

    @Test
    fun `soft limiter prevents digital clipping when boosted beyond 0dBFS`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))

        val eq = ParametricEQ(
            preamp = 12.0, // +12 dB preamp (~3.98x gain)
            bands = emptyList()
        )
        processor.applyProfile(eq)

        val inputBuffer = ByteBuffer.allocateDirect(2).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.putShort(20000.toShort())
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        val outSample = output.getShort().toInt()

        // Soft limit curve prevents harsh digital wrapping or integer overflow
        assertTrue(outSample in 31000..32767)
    }

    @Test
    fun `configure accepts 32-bit PCM and 32-bit float stereo and mono`() {
        val processor = CustomEqualizerAudioProcessor()

        val format32BitStereo = AudioProcessor.AudioFormat(96000, 2, C.ENCODING_PCM_32BIT)
        val out32 = processor.configure(format32BitStereo)
        assertTrue(processor.isActive)
        assertEquals(C.ENCODING_PCM_32BIT, out32.encoding)

        val formatFloatMono = AudioProcessor.AudioFormat(48000, 1, C.ENCODING_PCM_FLOAT)
        val outFloat = processor.configure(formatFloatMono)
        assertTrue(processor.isActive)
        assertEquals(C.ENCODING_PCM_FLOAT, outFloat.encoding)
    }

    @Test
    fun `32-bit PCM EQ processes gain accurately and passes through unchanged when disabled`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(48000, 1, C.ENCODING_PCM_32BIT))

        // Disabled passthrough preserves exact 32-bit sample bytes
        processor.disable(smoothTransition = false)
        val sampleInt = 100_000_000
        val passthroughIn = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        passthroughIn.putInt(sampleInt)
        passthroughIn.flip()
        processor.queueInput(passthroughIn)
        val passthroughOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, passthroughOut.remaining())
        assertEquals(sampleInt, passthroughOut.getInt())

        // Enabled +6 dB preamp doubles sample magnitude (~1.99526x)
        processor.applyProfile(ParametricEQ(preamp = 6.0, bands = emptyList()), smoothTransition = false)
        val eqIn = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        eqIn.putInt(sampleInt)
        eqIn.flip()
        processor.queueInput(eqIn)
        val eqOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, eqOut.remaining())
        val processedSample = eqOut.getInt()
        assertTrue("Expected ~2x boosted 32-bit PCM sample, got $processedSample", processedSample in 199_000_000..200_000_000)
    }

    @Test
    fun `32-bit float EQ processes gain accurately and passes through unchanged when disabled`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(48000, 1, C.ENCODING_PCM_FLOAT))

        // Disabled passthrough preserves exact float sample
        processor.disable(smoothTransition = false)
        val passthroughIn = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        passthroughIn.putFloat(0.25f)
        passthroughIn.flip()
        processor.queueInput(passthroughIn)
        val passthroughOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, passthroughOut.remaining())
        assertEquals(0.25f, passthroughOut.getFloat(), 0.0f)

        // Enabled +6 dB preamp boosts 0.25f -> ~0.4988f
        processor.applyProfile(ParametricEQ(preamp = 6.0, bands = emptyList()), smoothTransition = false)
        val eqIn = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        eqIn.putFloat(0.25f)
        eqIn.flip()
        processor.queueInput(eqIn)
        val eqOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, eqOut.remaining())
        assertEquals(0.4988f, eqOut.getFloat(), 0.01f)
    }

    @Test
    fun `left and right biquad channel state histories operate completely independently`() {
        // Test A: Impulse on Left, Zero on Right -> Right output remains strictly 0.0
        val filterA = BiquadFilter(44100, 1000.0, 6.0, 1.41, FilterType.PK)
        val outA1 = filterA.processStereo(1.0, 0.0)
        val outA2 = filterA.processStereo(0.0, 0.0)

        assertEquals("Right channel output on frame 1 must be strictly 0.0", 0.0, outA1.second, 0.0)
        assertEquals("Right channel output on frame 2 must remain 0.0", 0.0, outA2.second, 0.0)
        assertTrue("Left channel history must affect frame 2 left output", outA2.first != 0.0)

        // Test B: Impulse on Right, Zero on Left -> Left output remains strictly 0.0
        val filterB = BiquadFilter(44100, 1000.0, 6.0, 1.41, FilterType.PK)
        val outB1 = filterB.processStereo(0.0, 1.0)
        val outB2 = filterB.processStereo(0.0, 0.0)

        assertEquals("Left channel output on frame 1 must be strictly 0.0", 0.0, outB1.first, 0.0)
        assertEquals("Left channel output on frame 2 must remain 0.0", 0.0, outB2.first, 0.0)
        assertTrue("Right channel history must affect frame 2 right output", outB2.second != 0.0)
    }

    @Test
    fun `biquad processLeft and processRight produce exact same result as processStereo over 10000 samples`() {
        val filter1 = BiquadFilter(44100, 1000.0, 6.0, 1.41, FilterType.PK)
        val filter2 = BiquadFilter(44100, 1000.0, 6.0, 1.41, FilterType.PK)

        for (i in 0 until 10000) {
            val inL = (i % 100) / 100.0 - 0.5
            val inR = ((i + 33) % 100) / 100.0 - 0.5

            val (pairL, pairR) = filter1.processStereo(inL, inR)
            val directL = filter2.processLeft(inL)
            val directR = filter2.processRight(inR)

            assertEquals(pairL, directL, 0.000000001)
            assertEquals(pairR, directR, 0.000000001)
        }
    }

    @Test
    fun `classifySourceAudioForTrack prevents stale quality display during track transitions`() {
        val trackAId = "song_A"
        val trackBMetadata = MediaMetadata(id = "song_B", title = "Track B", artists = emptyList(), duration = 180)

        val formatTrackA = FormatEntity(
            id = trackAId,
            itag = 140,
            mimeType = "audio/flac",
            codecs = "flac",
            bitrate = 1411000,
            sampleRate = 44100,
            contentLength = 1000000,
            loudnessDb = null,
            playbackUrl = null
        )

        val formatTrackB = FormatEntity(
            id = "song_B",
            itag = 140,
            mimeType = "audio/flac",
            codecs = "flac",
            bitrate = 1411000,
            sampleRate = 44100,
            contentLength = 1000000,
            loudnessDb = null,
            playbackUrl = null
        )

        // 1. Track A format + Track B metadata -> mismatch -> UNKNOWN
        val mismatchInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = trackBMetadata.id,
            formatMimeType = formatTrackA.mimeType,
            formatCodec = formatTrackA.codecs,
            formatBitrate = formatTrackA.bitrate,
            formatSampleRate = formatTrackA.sampleRate,
            formatEntityId = formatTrackA.id
        )
        assertEquals(AudioQualityCategory.UNKNOWN, mismatchInfo.category)

        // 2. Null format + Track B metadata -> UNKNOWN
        val nullFormatInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = trackBMetadata.id,
            formatMimeType = null,
            formatCodec = null,
            formatBitrate = null,
            formatSampleRate = null,
            formatEntityId = null
        )
        assertEquals(AudioQualityCategory.UNKNOWN, nullFormatInfo.category)

        // 3. Track B format + Track B metadata -> match -> LOSSLESS
        val matchInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = trackBMetadata.id,
            formatMimeType = formatTrackB.mimeType,
            formatCodec = formatTrackB.codecs,
            formatBitrate = formatTrackB.bitrate,
            formatSampleRate = formatTrackB.sampleRate,
            formatEntityId = formatTrackB.id
        )
        assertEquals(AudioQualityCategory.LOSSLESS, matchInfo.category)
        assertTrue(matchInfo.isLosslessSource)

        // 4. Track C 24-bit WAV format -> match -> HI_RES_LOSSLESS with 24-bit label
        val match24BitWavInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "song_C",
            formatMimeType = "audio/wav",
            formatCodec = "pcm_s24le",
            formatBitrate = 2116000,
            formatSampleRate = 44100,
            formatEntityId = "song_C"
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, match24BitWavInfo.category)
        assertTrue(match24BitWavInfo.sourceFormatLabel.contains("24-bit"))

        // 5. Track D 24-bit FLAC format -> match -> HI_RES_LOSSLESS with 24-bit label
        val match24BitFlacInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "song_D",
            formatMimeType = "audio/flac",
            formatCodec = "flac24",
            formatBitrate = 2304000,
            formatSampleRate = 96000,
            formatEntityId = "song_D"
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, match24BitFlacInfo.category)
        assertTrue(match24BitFlacInfo.sourceFormatLabel.contains("24-bit"))

        // 6. Track E 24-bit ALAC format -> match -> HI_RES_LOSSLESS with 24-bit label
        val match24BitAlacInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "song_E",
            formatMimeType = "audio/alac",
            formatCodec = "alac24",
            formatBitrate = 4608000,
            formatSampleRate = 192000,
            formatEntityId = "song_E"
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, match24BitAlacInfo.category)
        assertTrue(match24BitAlacInfo.sourceFormatLabel.contains("ALAC"))
        assertTrue(match24BitAlacInfo.sourceFormatLabel.contains("24-bit"))

        // 7. Malformed / unsupported metadata -> UNKNOWN
        val malformedInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "song_F",
            formatMimeType = "invalid/mime",
            formatCodec = "unknown_codec_xyz",
            formatBitrate = -1,
            formatSampleRate = 0,
            formatEntityId = "song_F"
        )
        assertEquals(AudioQualityCategory.UNKNOWN, malformedInfo.category)
    }

    @Test
    fun `AudioQualityHelper enforces strict WAV MP3 Hi-Res and codec classification rules`() {
        // 1. WAV without codec and 16-bit metadata -> UNKNOWN
        val wav16NoCodec = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/wav", bitsPerSample = 16)
        )
        assertFalse(wav16NoCodec.isLosslessSource)
        assertEquals(AudioQualityCategory.UNKNOWN, wav16NoCodec.category)

        // 2. WAV without codec and 24-bit metadata -> UNKNOWN
        val wav24NoCodec = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/wav", bitsPerSample = 24)
        )
        assertFalse(wav24NoCodec.isLosslessSource)
        assertEquals(AudioQualityCategory.UNKNOWN, wav24NoCodec.category)

        // 3. WAV with pcm_s16le -> LOSSLESS
        val wavPcm16 = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/wav", codec = "pcm_s16le", bitrate = 1411000, sampleRate = 44100, bitsPerSample = 16)
        )
        assertTrue(wavPcm16.isLosslessSource)
        assertEquals(AudioQualityCategory.LOSSLESS, wavPcm16.category)

        // 4. WAV with pcm_s24le -> HI_RES_LOSSLESS (since 24-bit)
        val wavPcm24 = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/wav", codec = "pcm_s24le", bitrate = 2116000, sampleRate = 44100, bitsPerSample = 24)
        )
        assertTrue(wavPcm24.isLosslessSource)
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, wavPcm24.category)

        // 5. WAV with ADPCM -> UNKNOWN / not lossless
        val wavAdpcm = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/wav", codec = "adpcm_ms")
        )
        assertFalse(wavAdpcm.isLosslessSource)
        assertEquals(AudioQualityCategory.UNKNOWN, wavAdpcm.category)

        // 6. WAV with GSM/G711 -> UNKNOWN / not lossless
        val wavGsm = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/wav", codec = "gsm")
        )
        assertFalse(wavGsm.isLosslessSource)
        assertEquals(AudioQualityCategory.UNKNOWN, wavGsm.category)

        // 7. FLAC 16-bit/44.1kHz -> LOSSLESS, FLAC 24-bit/96kHz -> HI_RES_LOSSLESS
        val flacStd = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/flac", bitrate = 1411000, sampleRate = 44100, bitsPerSample = 16)
        )
        assertTrue(flacStd.isLosslessSource)
        assertEquals(AudioQualityCategory.LOSSLESS, flacStd.category)

        val flacHiRes = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/flac", bitrate = 2304000, sampleRate = 96000, bitsPerSample = 24)
        )
        assertTrue(flacHiRes.isLosslessSource)
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, flacHiRes.category)

        // ALAC 24-bit/192kHz -> HI_RES_LOSSLESS
        val alacHiRes = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/alac", bitrate = 4608000, sampleRate = 192000, bitsPerSample = 24)
        )
        assertTrue(alacHiRes.isLosslessSource)
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, alacHiRes.category)

        // Falsely renamed file (MIME audio/flac, but codec opus) -> HIGH_QUALITY (never LOSSLESS)
        val fakeFlac = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/flac", codec = "opus", bitrate = 160000)
        )
        assertFalse(fakeFlac.isLosslessSource)
        assertEquals(AudioQualityCategory.HIGH_QUALITY, fakeFlac.category)

        // MP3 at 320 kbps -> HIGH_QUALITY, MP3 at 128 kbps -> STANDARD
        val mp3Hq = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/mpeg", codec = "mp3", bitrate = 320000)
        )
        assertFalse(mp3Hq.isLosslessSource)
        assertEquals(AudioQualityCategory.HIGH_QUALITY, mp3Hq.category)

        val mp3Std = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/mpeg", codec = "mp3", bitrate = 128000)
        )
        assertFalse(mp3Std.isLosslessSource)
        assertEquals(AudioQualityCategory.STANDARD, mp3Std.category)

        // OPUS -> HIGH_QUALITY (never LOSSLESS)
        val opus = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/opus", bitrate = 160000, sampleRate = 48000, bitsPerSample = 16)
        )
        assertFalse(opus.isLosslessSource)
        assertEquals(AudioQualityCategory.HIGH_QUALITY, opus.category)

        // AAC -> HIGH_QUALITY (never LOSSLESS)
        val aac = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/aac", bitrate = 256000, sampleRate = 44100, bitsPerSample = 16)
        )
        assertFalse(aac.isLosslessSource)
        assertEquals(AudioQualityCategory.HIGH_QUALITY, aac.category)

        // 8. Unknown MIME with extremely high bitrate -> UNKNOWN
        val unknownHighBitrate = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/x-custom-unknown", bitrate = 10000000)
        )
        assertFalse(unknownHighBitrate.isLosslessSource)
        assertEquals(AudioQualityCategory.UNKNOWN, unknownHighBitrate.category)

        // Missing metadata produces UNKNOWN
        val missingMetadata = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata()
        )
        assertFalse(missingMetadata.isLosslessSource)
        assertEquals(AudioQualityCategory.UNKNOWN, missingMetadata.category)

        // Decoded 24-bit PCM with unknown source bit depth -> UNKNOWN source bit depth
        val decoded24BitUnknownSource = AudioQualityHelper.classifySourceAudio(
            source = SourceAudioMetadata(mimeType = "audio/opus", bitrate = 160000), // source is Opus (no source bit depth)
            decoded = DecodedPcmMetadata(pcmEncoding = C.ENCODING_PCM_24BIT, decodedBitsPerSample = 24, decodedSampleRate = 48000)
        )
        assertFalse(decoded24BitUnknownSource.isLosslessSource)
        assertFalse("Decoded PCM bit depth must not inject source bit depth label", decoded24BitUnknownSource.sourceFormatLabel.contains("24-bit"))
    }
}
