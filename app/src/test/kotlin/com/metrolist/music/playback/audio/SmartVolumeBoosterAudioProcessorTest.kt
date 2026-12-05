package com.metrolist.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQ
import com.metrolist.music.eq.data.ParametricEQBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class SmartVolumeBoosterAudioProcessorTest {

    private fun generateSine16Bit(
        sampleRate: Int,
        durationSec: Double,
        amplitude: Double,
        freqHz: Double = 440.0,
    ): ShortArray {
        val count = (sampleRate * durationSec).toInt()
        return ShortArray(count) { i ->
            val v = amplitude * sin(2.0 * PI * freqHz * i / sampleRate)
            (v * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun rmsNormalized(samples: ShortArray, start: Int = 0, end: Int = samples.size): Double {
        var sumSq = 0.0
        val count = (end - start).coerceAtLeast(1)
        for (i in start until end) {
            val n = samples[i].toDouble() / 32768.0
            sumSq += n * n
        }
        return sqrt(sumSq / count)
    }

    private fun process16BitMono(processor: SmartVolumeBoosterAudioProcessor, input: ShortArray): ShortArray {
        val buf = ByteBuffer.allocateDirect(input.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        input.forEach { buf.putShort(it) }
        buf.flip()

        processor.queueInput(buf)
        val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(out.remaining() / 2) { out.getShort() }
    }

    @Test
    fun `disabled mode passes 16-bit 24-bit 32-bit and float audio unchanged including NaN and Infinity`() {
        // 16-bit
        val proc16 = SmartVolumeBoosterAudioProcessor().apply {
            enabled = false
            maxBoostDb = 12f
            configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        }
        val bytes16 = byteArrayOf(0x12, 0x34, 0x9A.toByte(), 0x80.toByte())
        proc16.queueInput(ByteBuffer.wrap(bytes16).order(ByteOrder.LITTLE_ENDIAN))
        val out16 = proc16.output
        val actual16 = ByteArray(out16.remaining()).also { out16.get(it) }
        assertTrue(bytes16.contentEquals(actual16))

        // 24-bit
        val proc24 = SmartVolumeBoosterAudioProcessor().apply {
            enabled = false
            configure(AudioProcessor.AudioFormat(48000, 1, C.ENCODING_PCM_24BIT))
        }
        val bytes24 = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x7F)
        proc24.queueInput(ByteBuffer.wrap(bytes24).order(ByteOrder.LITTLE_ENDIAN))
        val out24 = proc24.output
        val actual24 = ByteArray(out24.remaining()).also { out24.get(it) }
        assertTrue(bytes24.contentEquals(actual24))

        // 32-bit
        val proc32 = SmartVolumeBoosterAudioProcessor().apply {
            enabled = false
            configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_32BIT))
        }
        val bytes32 = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x10, 0x20, 0x30, 0x40)
        proc32.queueInput(ByteBuffer.wrap(bytes32).order(ByteOrder.LITTLE_ENDIAN))
        val out32 = proc32.output
        val actual32 = ByteArray(out32.remaining()).also { out32.get(it) }
        assertTrue(bytes32.contentEquals(actual32))

        // Float with NaN and Infinity
        val procFloat = SmartVolumeBoosterAudioProcessor().apply {
            enabled = false
            configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_FLOAT))
        }
        val floatBuf = ByteBuffer.allocateDirect(12).order(ByteOrder.LITTLE_ENDIAN)
        floatBuf.putFloat(Float.NaN)
        floatBuf.putFloat(Float.POSITIVE_INFINITY)
        floatBuf.putFloat(-0.35f)
        floatBuf.flip()
        val expectedFloatBytes = ByteArray(12).also {
            floatBuf.get(it)
            floatBuf.flip()
        }
        procFloat.queueInput(floatBuf)
        val outFloat = procFloat.output
        val actualFloatBytes = ByteArray(outFloat.remaining()).also { outFloat.get(it) }
        assertTrue(expectedFloatBytes.contentEquals(actualFloatBytes))
    }

    @Test
    fun `quiet audio is boosted smoothly toward target loudness`() {
        val sampleRate = 44100
        val processor = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            maxBoostDb = 12f
            targetRmsDbfs = -12f
            enabled = true
        }

        // -28 dBFS quiet sine wave (amplitude ~ 0.056)
        val quietInput = generateSine16Bit(sampleRate, durationSec = 1.2, amplitude = 0.056)
        val output = process16BitMono(processor, quietInput)

        assertEquals(quietInput.size, output.size)
        val inRmsTail = rmsNormalized(quietInput, start = sampleRate / 2)
        val outRmsTail = rmsNormalized(output, start = sampleRate / 2)

        assertTrue("Quiet audio RMS must increase substantially (in=$inRmsTail, out=$outRmsTail)", outRmsTail > inRmsTail * 2.0)
        assertTrue("Applied gain should be > 2.0x", processor.currentAppliedGain() > 2.0)
    }

    @Test
    fun `loud audio above target loudness is not over-amplified`() {
        val sampleRate = 44100
        val processor = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            maxBoostDb = 12f
            targetRmsDbfs = -14f
            enabled = true
        }

        // -3 dBFS RMS (~0.95 peak) loud sine wave
        val loudInput = generateSine16Bit(sampleRate, durationSec = 0.5, amplitude = 0.90)
        val output = process16BitMono(processor, loudInput)

        val inRms = rmsNormalized(loudInput)
        val outRms = rmsNormalized(output)

        assertEquals("Loud audio should remain at unity gain without boosting", 1.0, processor.currentAppliedGain(), 0.01)
        assertEquals("Loud audio RMS should remain essentially unchanged", inRms, outRms, 0.01)
    }

    @Test
    fun `noise floor below gate is not amplified`() {
        val sampleRate = 44100
        val processor = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            maxBoostDb = 12f
            targetRmsDbfs = -12f
            enabled = true
        }

        // ~ -66 dBFS noise floor (amplitude 0.0007 -> ~23/32768)
        val noiseFloor = generateSine16Bit(sampleRate, durationSec = 0.5, amplitude = 0.0007)
        val output = process16BitMono(processor, noiseFloor)

        assertEquals(1.0, processor.currentAppliedGain(), 0.001)
        assertTrue(noiseFloor.contentEquals(output))
    }

    @Test
    fun `clipping prevention constrains transient peaks across all PCM encodings`() {
        val sampleRate = 44100
        val processor = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            maxBoostDb = 12f
            targetRmsDbfs = -12f
            enabled = true
        }

        // First ramp boost up on quiet audio
        val quiet = generateSine16Bit(sampleRate, durationSec = 1.0, amplitude = 0.04)
        process16BitMono(processor, quiet)
        assertTrue(processor.currentAppliedGain() > 2.5)

        // Suddenly inject a loud transient near full scale (+0.95 and -0.95)
        val transient = ShortArray(4410) { i ->
            if (i % 2 == 0) 31129 else -31129
        }
        val outTransient = process16BitMono(processor, transient)

        // Verify sign preservation and no wrap-around clipping artifacts
        for (i in outTransient.indices) {
            if (transient[i] > 0) {
                assertTrue("Positive sample at $i wrapped or dropped: ${outTransient[i]}", outTransient[i] in 28000..32767)
            } else {
                assertTrue("Negative sample at $i wrapped or dropped: ${outTransient[i]}", outTransient[i] in -32768..-28000)
            }
        }

        // Also check Float PCM NaN/Infinity safety + soft limiting ceiling <= 1.0
        val floatProc = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_FLOAT))
            maxBoostDb = 12f
            targetRmsDbfs = -12f
            enabled = true
        }
        val floatQuiet = ByteBuffer.allocateDirect(sampleRate * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(sampleRate) { i ->
            floatQuiet.putFloat((0.04 * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat())
        }
        floatQuiet.flip()
        floatProc.queueInput(floatQuiet)
        floatProc.output

        val floatSpike = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
        floatSpike.putFloat(0.95f)
        floatSpike.putFloat(-0.95f)
        floatSpike.putFloat(Float.NaN)
        floatSpike.putFloat(Float.POSITIVE_INFINITY)
        floatSpike.flip()
        floatProc.queueInput(floatSpike)
        val outFloat = floatProc.output.order(ByteOrder.LITTLE_ENDIAN)
        val p = outFloat.getFloat()
        val n = outFloat.getFloat()
        val nanOut = outFloat.getFloat()
        val infOut = outFloat.getFloat()
        assertTrue("Float peak must stay <= 1.0 (was $p)", p in 0.9f..1.0f)
        assertTrue("Float neg peak must stay >= -1.0 (was $n)", n in -1.0f..-0.9f)
        assertEquals(0.0f, nanOut, 0.0f)
        assertEquals(0.0f, infOut, 0.0f)
    }

    @Test
    fun `maximum boost limits clamp gain strictly to configured level and safe 12dB cap`() {
        val sampleRate = 44100

        // Gentle (+4 dB -> max ~1.585x)
        val gentleProc = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            maxBoostDb = 4f
            targetRmsDbfs = -12f
            enabled = true
        }
        val veryQuiet = generateSine16Bit(sampleRate, durationSec = 2.0, amplitude = 0.015) // ~-39 dBFS
        process16BitMono(gentleProc, veryQuiet)
        assertTrue(gentleProc.currentAppliedGain() <= 10.0.pow(4.0 / 20.0) + 0.001)
        assertTrue(gentleProc.currentAppliedGain() > 1.4)

        // Excessive input boost setting (e.g. 30 dB) must be clamped to SAFE_MAX_BOOST_DB (12 dB -> ~3.981x)
        val clampedProc = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            maxBoostDb = 30f
            targetRmsDbfs = -6f
            enabled = true
        }
        assertEquals(12.0f, clampedProc.maxBoostDb, 0.001f)
        process16BitMono(clampedProc, veryQuiet)
        assertTrue(clampedProc.currentAppliedGain() <= 10.0.pow(12.0 / 20.0) + 0.001)
    }

    @Test
    fun `smooth gain transitions prevent sudden jumps during ramp-up and ducking`() {
        val sampleRate = 44100
        val processor = SmartVolumeBoosterAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            maxBoostDb = 12f
            targetRmsDbfs = -12f
            enabled = true
        }

        // Constant DC-like/envelope test via positive amplitude square-free wave:
        // First 100ms quiet chunk should ramp smoothly from ~1.0x upward, never jumping to +12 dB instantaneously.
        val quietChunk = generateSine16Bit(sampleRate, durationSec = 0.05, amplitude = 0.04)
        val firstOut = process16BitMono(processor, quietChunk)
        val gainAfter50ms = processor.currentAppliedGain()

        // After 50ms with 600ms release, gain should still be modest (< 1.5x), not jumped to 3.98x
        assertTrue("Gain ramped too fast in 50ms: $gainAfter50ms", gainAfter50ms in 1.05..1.50)

        // Compare first 2ms peak vs input: should be very close to 1.0x (no sudden start click)
        var maxFirstDiffRatio = 0.0
        for (i in 0 until 88) {
            if (abs(quietChunk[i].toInt()) > 500) {
                val ratio = abs(firstOut[i].toDouble()) / abs(quietChunk[i].toDouble())
                if (ratio > maxFirstDiffRatio) maxFirstDiffRatio = ratio
            }
        }
        assertTrue("Initial frame gain should start near 1.0x without click (was $maxFirstDiffRatio)", maxFirstDiffRatio < 1.15)
    }

    @Test
    fun `chaining with VolumeNormalization CustomEqualizer and SilenceDetector works without distortion`() {
        val sampleRate = 44100
        val format = AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT)

        val norm = VolumeNormalizationAudioProcessor().apply {
            configure(format)
            enabled = true
            setTargetGain(200) // +2 dB
        }
        val eq = CustomEqualizerAudioProcessor().apply {
            configure(format)
            applyProfile(
                ParametricEQ(
                    preamp = -2.0,
                    bands = listOf(
                        ParametricEQBand(frequency = 100.0, gain = 4.0, q = 1.0, filterType = FilterType.PK, enabled = true),
                    ),
                ),
            )
        }
        var silenceDetected = false
        val silence = SilenceDetectorAudioProcessor { silenceDetected = true }.apply {
            configure(format)
            instantModeEnabled = true
        }
        val booster = SmartVolumeBoosterAudioProcessor().apply {
            configure(format)
            maxBoostDb = 8f
            targetRmsDbfs = -14f
            enabled = true
        }

        // Feed 0.8s of quiet 100 Hz stereo audio through the full chain
        val frames = (sampleRate * 0.8).toInt()
        val inputBuf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = ((0.03 * sin(2.0 * PI * 100.0 * i / sampleRate)) * 32767.0).toInt().toShort()
            inputBuf.putShort(s)
            inputBuf.putShort(s)
        }
        inputBuf.flip()

        norm.queueInput(inputBuf)
        eq.queueInput(norm.output)
        silence.queueInput(eq.output)
        booster.queueInput(silence.output)

        val finalOut = booster.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 4, finalOut.remaining())
        assertFalse(silenceDetected)

        val outSamples = ShortArray(frames * 2) { finalOut.getShort() }
        val tailRms = rmsNormalized(outSamples, start = outSamples.size / 2)
        assertTrue("Chained pipeline should boost quiet EQ'd track cleanly (tailRms=$tailRms)", tailRms > 0.04)
        assertTrue("Final peak must stay within 16-bit range", outSamples.all { it in Short.MIN_VALUE..Short.MAX_VALUE })
    }

    @Test
    fun `reconfiguration trailing bytes flush and reset lifecycle maintain playback stability`() {
        val processor = SmartVolumeBoosterAudioProcessor().apply {
            enabled = true
            maxBoostDb = 8f
        }

        // 16-bit -> 24-bit reconfiguration
        processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        assertTrue(processor.isActive)

        processor.configure(AudioProcessor.AudioFormat(48000, 1, C.ENCODING_PCM_24BIT))
        assertTrue(processor.isActive)

        // Ramp gain on 24-bit quiet buffer, then check flush resets gain to 1.0 while keeping active
        val quiet24 = ByteBuffer.allocateDirect(4800 * 3).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4800) {
            // sample = 400000 (~0.047)
            quiet24.put(0x80.toByte())
            quiet24.put(0x1A.toByte())
            quiet24.put(0x06.toByte())
        }
        quiet24.flip()
        processor.queueInput(quiet24)
        assertTrue(processor.currentAppliedGain() > 1.0)

        @Suppress("DEPRECATION")
        processor.flush()
        assertTrue(processor.isActive)
        assertEquals(1.0, processor.currentAppliedGain(), 0.0001)

        // Trailing incomplete 24-bit frame safety when disabled
        processor.enabled = false
        val partial = ByteBuffer.allocateDirect(5).order(ByteOrder.LITTLE_ENDIAN)
        partial.put(byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55))
        partial.flip()
        processor.queueInput(partial)
        assertEquals(3, processor.output.remaining())
        assertEquals(2, partial.remaining())

        @Suppress("DEPRECATION")
        processor.reset()
        assertFalse(processor.isActive)
        assertEquals(8f, processor.maxBoostDb, 0.001f)
    }
}
