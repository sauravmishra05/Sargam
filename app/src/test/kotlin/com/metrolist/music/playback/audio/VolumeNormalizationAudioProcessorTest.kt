package com.metrolist.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VolumeNormalizationAudioProcessorTest {

    @Test
    fun `configure supports 16-bit, 24-bit, 32-bit and Float PCM`() {
        val processor = VolumeNormalizationAudioProcessor()

        val format16 = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        val out16 = processor.configure(format16)
        assertTrue(processor.isActive)
        assertEquals(44100, out16.sampleRate)

        val format24 = AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT)
        val out24 = processor.configure(format24)
        assertTrue(processor.isActive)
        assertEquals(C.ENCODING_PCM_24BIT, out24.encoding)

        val format32 = AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_32BIT)
        val out32 = processor.configure(format32)
        assertTrue(processor.isActive)
        assertEquals(C.ENCODING_PCM_32BIT, out32.encoding)

        val formatFloat = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_FLOAT)
        val outFloat = processor.configure(formatFloat)
        assertTrue(processor.isActive)
        assertEquals(C.ENCODING_PCM_FLOAT, outFloat.encoding)
    }

    @Test
    fun `disabled normalization passes 16, 24, 32 bit and float audio unchanged`() {
        // 16-bit passthrough check
        val proc16 = VolumeNormalizationAudioProcessor()
        proc16.enabled = false
        proc16.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        val bytes16 = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val buf16 = ByteBuffer.wrap(bytes16).order(ByteOrder.LITTLE_ENDIAN)
        proc16.queueInput(buf16)
        val out16Buf = proc16.output
        val out16Bytes = ByteArray(out16Buf.remaining())
        out16Buf.get(out16Bytes)
        assertEquals(bytes16.size, out16Bytes.size)
        for (i in bytes16.indices) assertEquals(bytes16[i], out16Bytes[i])

        // 24-bit passthrough check
        val proc24 = VolumeNormalizationAudioProcessor()
        proc24.enabled = false
        proc24.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_24BIT))
        val bytes24 = byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x9A.toByte(), 0x1B)
        val buf24 = ByteBuffer.wrap(bytes24).order(ByteOrder.LITTLE_ENDIAN)
        proc24.queueInput(buf24)
        val out24Buf = proc24.output
        val out24Bytes = ByteArray(out24Buf.remaining())
        out24Buf.get(out24Bytes)
        assertEquals(bytes24.size, out24Bytes.size)
        for (i in bytes24.indices) assertEquals(bytes24[i], out24Bytes[i])

        // 32-bit passthrough check
        val proc32 = VolumeNormalizationAudioProcessor()
        proc32.enabled = false
        proc32.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_32BIT))
        val bytes32 = byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x00, 0x11, 0x22, 0x33)
        val buf32 = ByteBuffer.wrap(bytes32).order(ByteOrder.LITTLE_ENDIAN)
        proc32.queueInput(buf32)
        val out32Buf = proc32.output
        val out32Bytes = ByteArray(out32Buf.remaining())
        out32Buf.get(out32Bytes)
        assertEquals(bytes32.size, out32Bytes.size)
        for (i in bytes32.indices) assertEquals(bytes32[i], out32Bytes[i])

        // Float PCM passthrough check
        val procFloat = VolumeNormalizationAudioProcessor()
        procFloat.enabled = false
        procFloat.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_FLOAT))
        val bytesFloat = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        bytesFloat.putFloat(0.5f)
        bytesFloat.putFloat(-0.25f)
        bytesFloat.flip()
        procFloat.queueInput(bytesFloat)
        val outFloatBuf = procFloat.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, outFloatBuf.remaining())
        assertEquals(0.5f, outFloatBuf.getFloat(), 0.00001f)
        assertEquals(-0.25f, outFloatBuf.getFloat(), 0.00001f)
    }

    @Test
    fun `disabled normalization preserves Float NaN and Infinity bit patterns byte-for-byte`() {
        val procFloat = VolumeNormalizationAudioProcessor()
        procFloat.enabled = false
        procFloat.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_FLOAT))

        val inputBuffer = ByteBuffer.allocateDirect(12).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.putFloat(Float.NaN)
        inputBuffer.putFloat(Float.POSITIVE_INFINITY)
        inputBuffer.putFloat(Float.NEGATIVE_INFINITY)
        inputBuffer.flip()

        val inputBytes = ByteArray(12)
        inputBuffer.get(inputBytes)
        inputBuffer.flip()

        procFloat.queueInput(inputBuffer)
        val output = procFloat.output

        val outputBytes = ByteArray(output.remaining())
        output.get(outputBytes)

        assertEquals(12, outputBytes.size)
        for (i in inputBytes.indices) {
            assertEquals("Byte $i must match exactly", inputBytes[i], outputBytes[i])
        }
    }

    @Test
    fun `16-bit PCM gain scaling and clipping calculates numerical outputs correctly`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        processor.enabled = true
        processor.setTargetGain(602) // ~2.0x linear gain

        val inputBuffer = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.putShort(10000.toShort())
        inputBuffer.putShort((-10000).toShort())
        inputBuffer.putShort(20000.toShort()) // 20000 * ~2.0 = ~40000 -> should clip to 32767
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(6, output.remaining())
        val posOut = output.getShort()
        val negOut = output.getShort()
        val clippedOut = output.getShort()

        // 10000 * 10^(602/2000) = 10000 * 1.99986 = 19998
        assertEquals(19998.toShort(), posOut)
        assertEquals((-19998).toShort(), negOut)
        assertEquals(32767.toShort(), clippedOut)
    }

    @Test
    fun `24-bit gain scaling correctly processes positive and negative endpoints`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_24BIT))
        processor.enabled = true
        // Set gain to -6.02 dB (approx 0.5x linear multiplier)
        processor.setTargetGain(-602)

        val inputBuffer = ByteBuffer.allocateDirect(6).order(ByteOrder.LITTLE_ENDIAN)
        // Max positive 24-bit sample (8388607)
        inputBuffer.put(0xFF.toByte())
        inputBuffer.put(0xFF.toByte())
        inputBuffer.put(0x7F.toByte())
        // Min negative 24-bit sample (-8388608)
        inputBuffer.put(0x00.toByte())
        inputBuffer.put(0x00.toByte())
        inputBuffer.put(0x80.toByte())
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(6, output.remaining())

        val b0 = output.get().toInt() and 0xFF
        val b1 = output.get().toInt() and 0xFF
        val b2 = output.get().toInt()
        val posResult = (b2 shl 16) or (b1 shl 8) or b0

        val nb0 = output.get().toInt() and 0xFF
        val nb1 = output.get().toInt() and 0xFF
        val nb2 = output.get().toInt()
        val negResult = (nb2 shl 16) or (nb1 shl 8) or nb0

        // Positive 8388607 * ~0.50003 = ~4194553
        assertTrue(posResult in 4190000..4200000)
        // Negative -8388608 * ~0.50003 = ~-4194554
        assertTrue(negResult in -4200000..-4190000)
    }

    @Test
    fun `32-bit integer PCM gain scaling processes numerical positive and negative values correctly`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_32BIT))
        processor.enabled = true
        // Set gain to -6.02 dB (approx 0.5x linear multiplier)
        processor.setTargetGain(-602)

        val inputBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.putInt(1000000000)
        inputBuffer.putInt(-1000000000)
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(8, output.remaining())

        val posResult = output.getInt()
        val negResult = output.getInt()

        // 1000000000 * ~0.50003 = ~500030000
        assertTrue(posResult in 499000000..501000000)
        assertTrue(negResult in -501000000..-499000000)
    }

    @Test
    fun `Float PCM gain scaling NaN and Infinity values safely coerce to zero`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_FLOAT))
        processor.enabled = true
        processor.setTargetGain(602)

        val inputBuffer = ByteBuffer.allocateDirect(12).order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.putFloat(Float.NaN)
        inputBuffer.putFloat(Float.POSITIVE_INFINITY)
        inputBuffer.putFloat(Float.NEGATIVE_INFINITY)
        inputBuffer.flip()

        processor.queueInput(inputBuffer)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(12, output.remaining())
        assertEquals(0.0f, output.getFloat(), 0.0f)
        assertEquals(0.0f, output.getFloat(), 0.0f)
        assertEquals(0.0f, output.getFloat(), 0.0f)
    }

    @Test
    fun `consecutive buffer processing with trailing incomplete frame preserves full sample sequence`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_24BIT))
        processor.enabled = true
        processor.setTargetGain(0) // 1.0x gain passthrough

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

        // Exactly 3 bytes (1 frame) processed from Buffer 1
        assertEquals(3, out1.remaining())
        assertEquals(0x11.toByte(), out1.get())
        assertEquals(0x22.toByte(), out1.get())
        assertEquals(0x33.toByte(), out1.get())

        // Remaining 2 bytes (0x44, 0x55) stay in buf1. position() = 3, remaining() = 2
        assertEquals(2, buf1.remaining())

        // Buffer 2: Prepend remaining 2 bytes from buf1 + 1 new byte (0x66) to form second complete frame (0x44, 0x55, 0x66)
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
    fun `reconfiguration flush and reset lifecycle safely handles encoding changes`() {
        val processor = VolumeNormalizationAudioProcessor()

        // 16-bit config
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        assertTrue(processor.isActive)

        @Suppress("DEPRECATION")
        processor.flush()
        assertTrue(processor.isActive)

        // Reconfigure to 24-bit
        processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT))
        assertTrue(processor.isActive)

        processor.reset()
        assertFalse(processor.isActive)
    }

    @Test
    fun `gain change during active playback ramps smoothly without step discontinuities`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.enabled = true
        processor.setTargetGain(-602) // ~0.5x linear gain

        // Track A tail buffer (establishes active flowing audio)
        val framesA = 128
        val bufA = ByteBuffer.allocateDirect(framesA * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(framesA) {
            bufA.putShort(20000)
            bufA.putShort(20000)
        }
        bufA.flip()
        processor.queueInput(bufA)
        val outA = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(framesA * 4, outA.remaining())
        // Initial setup before first queueInput applies directly without ramping
        assertEquals(10000, outA.getShort().toInt())

        // Simulate Track B transition updating target gain live from -6 dB (0.5x) to +3 dB (~1.41x)
        processor.setTargetGain(300)
        assertTrue(processor.isRamping())

        // Feed 1500 frames (~34ms at 44.1kHz, > 25ms ramp window) of constant amplitude 10000
        val framesB = 1500
        val bufB = ByteBuffer.allocateDirect(framesB * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(framesB) {
            bufB.putShort(10000)
            bufB.putShort(10000)
        }
        bufB.flip()
        processor.queueInput(bufB)
        val outB = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(framesB * 4, outB.remaining())

        val leftSamples = ShortArray(framesB)
        val rightSamples = ShortArray(framesB)
        for (i in 0 until framesB) {
            leftSamples[i] = outB.getShort()
            rightSamples[i] = outB.getShort()
            assertEquals("Stereo channels must receive identical ramp gain at frame $i", leftSamples[i], rightSamples[i])
        }

        // First frame should start near previous ~0.5x (~5000), NOT jump immediately to ~14125
        assertTrue("First sample should ramp smoothly from previous gain (was ${leftSamples[0]})", leftSamples[0] in 4950..5200)
        // Monotonic non-decreasing progression across the ramp
        for (i in 1 until framesB) {
            assertTrue("Gain ramp must be monotonic at frame $i: ${leftSamples[i - 1]} -> ${leftSamples[i]}", leftSamples[i] >= leftSamples[i - 1])
        }
        // End of 34ms buffer should have settled at target ~14125
        assertFalse(processor.isRamping())
        assertEquals(1.4125, processor.currentAppliedGain(), 0.005)
        assertTrue("Final sample should reach +3 dB gain (~14125, was ${leftSamples.last()})", leftSamples.last() in 14050..14200)
    }

    @Test
    fun `disabling normalization mid-stream ramps gain smoothly back to unity before bypass`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        processor.enabled = true
        processor.setTargetGain(-602) // ~0.5x

        val warmup = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
        repeat(8) { warmup.putShort(10000) }
        warmup.flip()
        processor.queueInput(warmup)
        processor.output // consume

        // Disable while active audio is streaming
        processor.enabled = false
        assertTrue(processor.isRamping())

        val frames = 1500
        val input = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { input.putShort(10000) }
        input.flip()
        processor.queueInput(input)
        val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        val first = out.getShort().toInt()
        var last = first
        repeat(frames - 1) { last = out.getShort().toInt() }

        assertTrue("First sample after disable must start near 0.5x (~5000, was $first)", first in 4950..5200)
        assertEquals(10000, last)
        assertFalse(processor.isRamping())
        assertEquals(1.0, processor.currentAppliedGain(), 1e-6)
    }
}
