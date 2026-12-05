package com.metrolist.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.metrolist.music.constants.CrossfeedMode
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
import kotlin.math.sin
import kotlin.math.sqrt

class CrossfeedAudioProcessorTest {

    private fun processStereo16(
        processor: CrossfeedAudioProcessor,
        left: ShortArray,
        right: ShortArray,
    ): Pair<ShortArray, ShortArray> {
        require(left.size == right.size)
        val buf = ByteBuffer.allocateDirect(left.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in left.indices) {
            buf.putShort(left[i])
            buf.putShort(right[i])
        }
        buf.flip()
        processor.queueInput(buf)
        val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        val outFrames = out.remaining() / 4
        val outL = ShortArray(outFrames)
        val outR = ShortArray(outFrames)
        for (i in 0 until outFrames) {
            outL[i] = out.getShort()
            outR[i] = out.getShort()
        }
        return outL to outR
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

    private fun generateSine16(sampleRate: Int, frames: Int, amplitude: Double, freqHz: Double): ShortArray =
        ShortArray(frames) { i ->
            (amplitude * sin(2.0 * PI * freqHz * i / sampleRate) * 32767.0)
                .toInt()
                .coerceIn(-32768, 32767)
                .toShort()
        }

    @Test
    fun `off mode passes 16-bit 24-bit 32-bit and float audio bit-for-bit unchanged including NaN and Infinity`() {
        // 16-bit stereo
        val proc16 = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.OFF, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        val bytes16 = byteArrayOf(0x12, 0x34, 0x9A.toByte(), 0x80.toByte(), 0x7F, 0x00, 0x01, 0xFF.toByte())
        proc16.queueInput(ByteBuffer.wrap(bytes16).order(ByteOrder.LITTLE_ENDIAN))
        val out16 = proc16.output
        val actual16 = ByteArray(out16.remaining()).also { out16.get(it) }
        assertTrue(bytes16.contentEquals(actual16))

        // 24-bit stereo
        val proc24 = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.OFF, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT))
        }
        val bytes24 = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x7F, 0x01, 0x02, 0x03, 0xFE.toByte(), 0xED.toByte(), 0x80.toByte())
        proc24.queueInput(ByteBuffer.wrap(bytes24).order(ByteOrder.LITTLE_ENDIAN))
        val out24 = proc24.output
        val actual24 = ByteArray(out24.remaining()).also { out24.get(it) }
        assertTrue(bytes24.contentEquals(actual24))

        // 32-bit stereo
        val proc32 = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.OFF, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_32BIT))
        }
        val bytes32 = byteArrayOf(
            0x01, 0x02, 0x03, 0x04,
            0x10, 0x20, 0x30, 0x40,
            0x55, 0x66, 0x77, 0x7F,
            0x80.toByte(), 0x00, 0x00, 0x80.toByte(),
        )
        proc32.queueInput(ByteBuffer.wrap(bytes32).order(ByteOrder.LITTLE_ENDIAN))
        val out32 = proc32.output
        val actual32 = ByteArray(out32.remaining()).also { out32.get(it) }
        assertTrue(bytes32.contentEquals(actual32))

        // Float stereo with NaN and Infinity
        val procFloat = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.OFF, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT))
        }
        val floatBuf = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
        floatBuf.putFloat(Float.NaN)
        floatBuf.putFloat(Float.POSITIVE_INFINITY)
        floatBuf.putFloat(-0.35f)
        floatBuf.putFloat(0.75f)
        floatBuf.flip()
        val expectedFloatBytes = ByteArray(16).also {
            floatBuf.get(it)
            floatBuf.flip()
        }
        procFloat.queueInput(floatBuf)
        val outFloat = procFloat.output
        val actualFloatBytes = ByteArray(outFloat.remaining()).also { outFloat.get(it) }
        assertTrue(expectedFloatBytes.contentEquals(actualFloatBytes))
    }

    @Test
    fun `mono surround and unsupported formats return NOT_SET and pass through unchanged`() {
        val processor = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.HIGH, smoothTransition = false)
        }

        val monoResult = processor.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, monoResult)
        assertFalse(processor.isActive)

        val monoBytes = byteArrayOf(0x10, 0x20, 0x30, 0x40)
        processor.queueInput(ByteBuffer.wrap(monoBytes).order(ByteOrder.LITTLE_ENDIAN))
        val monoOut = processor.output
        val actualMono = ByteArray(monoOut.remaining()).also { monoOut.get(it) }
        assertTrue(monoBytes.contentEquals(actualMono))

        val surroundResult = processor.configure(AudioProcessor.AudioFormat(48000, 6, C.ENCODING_PCM_16BIT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, surroundResult)
        assertFalse(processor.isActive)

        val pcm8Result = processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_8BIT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, pcm8Result)
        assertFalse(processor.isActive)

        val invalidRateResult = processor.configure(AudioProcessor.AudioFormat(0, 2, C.ENCODING_PCM_16BIT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, invalidRateResult)
        assertFalse(processor.isActive)
    }

    @Test
    fun `active crossfeed feeds delayed low-passed left audio into right channel while keeping highs crisp`() {
        val sampleRate = 48000
        val frames = 2400

        // Low frequency signal on Left only, silence on Right
        val lowProc = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.MEDIUM, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        }
        val lowLeft = generateSine16(sampleRate, frames, amplitude = 0.6, freqHz = 200.0)
        val silentRight = ShortArray(frames)
        val (outLowL, outLowR) = processStereo16(lowProc, lowLeft, silentRight)

        val lowBleedRms = rmsNormalized(outLowR, start = frames / 2)
        val lowMainRms = rmsNormalized(outLowL, start = frames / 2)
        assertTrue("Expected audible low-frequency crossfeed bleed into right channel (was $lowBleedRms)", lowBleedRms > 0.08)
        assertTrue("Contralateral bleed should stay lower than primary channel", lowBleedRms < lowMainRms)

        // High frequency (8 kHz) signal on Left only, silence on Right -> head shadow should heavily attenuate bleed
        val highProc = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.MEDIUM, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        }
        val highLeft = generateSine16(sampleRate, frames, amplitude = 0.6, freqHz = 8000.0)
        val (outHighL, outHighR) = processStereo16(highProc, highLeft, silentRight)

        val highBleedRms = rmsNormalized(outHighR, start = frames / 2)
        val highMainRms = rmsNormalized(outHighL, start = frames / 2)
        assertTrue(
            "Head-shadow filter must attenuate 8 kHz crossfeed compared to 200 Hz (high=$highBleedRms, low=$lowBleedRms)",
            highBleedRms < lowBleedRms * 0.25,
        )
        assertTrue(
            "Ipsilateral 8 kHz content must remain largely preserved (in=${rmsNormalized(highLeft, frames / 2)}, out=$highMainRms)",
            highMainRms > rmsNormalized(highLeft, frames / 2) * 0.90,
        )
    }

    @Test
    fun `low medium and high modes produce monotonically increasing crossfeed bleed`() {
        val sampleRate = 44100
        val frames = 2205
        val left = generateSine16(sampleRate, frames, amplitude = 0.6, freqHz = 220.0)
        val right = ShortArray(frames)

        val bleedByMode = listOf(CrossfeedMode.LOW, CrossfeedMode.MEDIUM, CrossfeedMode.HIGH).map { mode ->
            val proc = CrossfeedAudioProcessor().apply {
                setMode(mode, smoothTransition = false)
                configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
            }
            val (_, outR) = processStereo16(proc, left, right)
            rmsNormalized(outR, start = frames / 2)
        }

        assertTrue("LOW bleed (${bleedByMode[0]}) should be > 0", bleedByMode[0] > 0.04)
        assertTrue("MEDIUM (${bleedByMode[1]}) should exceed LOW (${bleedByMode[0]})", bleedByMode[1] > bleedByMode[0] * 1.2)
        assertTrue("HIGH (${bleedByMode[2]}) should exceed MEDIUM (${bleedByMode[1]})", bleedByMode[2] > bleedByMode[1] * 1.2)
    }

    @Test
    fun `24-bit 32-bit and float stereo formats apply crossfeed and clamp peaks safely`() {
        val sampleRate = 48000
        val frames = 960

        // 24-bit stereo
        val proc24 = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.HIGH, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_24BIT))
        }
        val buf24 = ByteBuffer.allocateDirect(frames * 6).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val lSample = (0.6 * sin(2.0 * PI * 200.0 * i / sampleRate) * 8388607.0).toInt()
            buf24.put((lSample and 0xFF).toByte())
            buf24.put(((lSample shr 8) and 0xFF).toByte())
            buf24.put(((lSample shr 16) and 0xFF).toByte())
            buf24.put(0); buf24.put(0); buf24.put(0)
        }
        buf24.flip()
        proc24.queueInput(buf24)
        val out24 = proc24.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 6, out24.remaining())
        var maxRight24 = 0
        for (i in 0 until frames) {
            out24.get(); out24.get(); out24.get() // L
            val b0 = out24.get().toInt() and 0xFF
            val b1 = out24.get().toInt() and 0xFF
            val b2 = out24.get().toInt()
            val rSample = (b2 shl 16) or (b1 shl 8) or b0
            if (i >= frames / 2) maxRight24 = maxOf(maxRight24, abs(rSample))
        }
        assertTrue("24-bit right channel should receive crossfeed bleed", maxRight24 > 300_000)

        // 32-bit stereo
        val proc32 = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.HIGH, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_32BIT))
        }
        val buf32 = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val lSample = (0.6 * sin(2.0 * PI * 200.0 * i / sampleRate) * 2147483647.0).toLong().toInt()
            buf32.putInt(lSample)
            buf32.putInt(0)
        }
        buf32.flip()
        proc32.queueInput(buf32)
        val out32 = proc32.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 8, out32.remaining())
        var maxRight32 = 0L
        for (i in 0 until frames) {
            out32.getInt()
            val rSample = abs(out32.getInt().toLong())
            if (i >= frames / 2) maxRight32 = maxOf(maxRight32, rSample)
        }
        assertTrue("32-bit right channel should receive crossfeed bleed", maxRight32 > 100_000_000L)

        // Float stereo with NaN/Infinity resilience and peak bounding
        val procFloat = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.HIGH, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        }
        val bufFloat = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val l = if (i == 10) Float.NaN else (0.98 * sin(2.0 * PI * 180.0 * i / sampleRate)).toFloat()
            val r = if (i == 10) Float.NEGATIVE_INFINITY else (-0.98 * sin(2.0 * PI * 180.0 * i / sampleRate)).toFloat()
            bufFloat.putFloat(l)
            bufFloat.putFloat(r)
        }
        bufFloat.flip()
        procFloat.queueInput(bufFloat)
        val outFloat = procFloat.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 8, outFloat.remaining())
        while (outFloat.hasRemaining()) {
            val sample = outFloat.getFloat()
            assertFalse("Float output must never contain NaN", sample.isNaN())
            assertFalse("Float output must never contain Infinity", sample.isInfinite())
            assertTrue("Soft limiter must cap float output <= 1.0 (was $sample)", abs(sample) <= 1.0f)
        }
    }

    @Test
    fun `clipping prevention constrains full-scale additive stereo peaks`() {
        val sampleRate = 44100
        val frames = 2205
        // High-frequency full-scale on L + opposite-polarity low-frequency swell on R pushes additive output > 1.0
        val left = ShortArray(frames) { i ->
            (0.99 * sin(2.0 * PI * 6000.0 * i / sampleRate) * 32767.0).toInt().toShort()
        }
        val right = ShortArray(frames) { i ->
            val lowFreq = 0.95 * sin(2.0 * PI * 120.0 * i / sampleRate)
            (lowFreq * 32767.0).toInt().toShort()
        }

        val proc = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.HIGH, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        }
        val (outL, outR) = processStereo16(proc, left, right)

        for (i in outL.indices) {
            assertTrue(outL[i] in Short.MIN_VALUE..Short.MAX_VALUE)
            assertTrue(outR[i] in Short.MIN_VALUE..Short.MAX_VALUE)
            // When R low-frequency swell aligns with +0.99 peak on L, verify soft-limiting without wrap-around
            if (left[i] > 28000 && right[i] > 20000) {
                assertTrue("Unexpected wrap or drop on L at $i: ${outL[i]}", outL[i] in 28000..32767)
            }
            if (left[i] < -28000 && right[i] < -20000) {
                assertTrue("Unexpected wrap or drop on L at $i: ${outL[i]}", outL[i] in -32768..-28000)
            }
        }
    }

    @Test
    fun `live mode transitions ramp smoothly without discontinuities`() {
        val sampleRate = 44100
        val proc = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.OFF, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        }

        // Prime processor with audio while OFF
        val warmFrames = 441
        processStereo16(
            proc,
            generateSine16(sampleRate, warmFrames, 0.5, 220.0),
            ShortArray(warmFrames),
        )
        assertEquals(0.0, proc.currentAppliedMix(), 1e-6)

        // Enable HIGH live during playback -> should ramp smoothly instead of jumping instantaneously
        proc.mode = CrossfeedMode.HIGH
        assertTrue(proc.isTransitioning())

        val stepFrames = 128 // ~2.9 ms (within 25 ms ramp)
        val (_, midRampR) = processStereo16(
            proc,
            generateSine16(sampleRate, stepFrames, 0.5, 220.0),
            ShortArray(stepFrames),
        )
        val midMix = proc.currentAppliedMix()
        assertTrue("Mix should ramp gradually from 0 toward 0.40 (was $midMix)", midMix in 0.05..0.35)
        assertTrue("First output sample after enable should start near silence without a click (was ${midRampR[0]})", abs(midRampR[0].toInt()) < 400)

        // Process enough audio to finish ramp-in
        val settleFrames = 2205
        processStereo16(
            proc,
            generateSine16(sampleRate, settleFrames, 0.5, 220.0),
            ShortArray(settleFrames),
        )
        assertEquals(0.40, proc.currentAppliedMix(), 1e-5)
        assertFalse(proc.isTransitioning())

        // Switch back to OFF live -> smooth fade-out back to 0.0
        proc.mode = CrossfeedMode.OFF
        assertTrue(proc.isTransitioning())
        processStereo16(
            proc,
            generateSine16(sampleRate, settleFrames, 0.5, 220.0),
            ShortArray(settleFrames),
        )
        assertEquals(0.0, proc.currentAppliedMix(), 1e-6)
        assertFalse(proc.isTransitioning())
    }

    @Test
    fun `chaining with VolumeNormalization CustomEqualizer SilenceDetector and SmartVolumeBooster works cleanly`() {
        val sampleRate = 44100
        val format = AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT)

        val norm = VolumeNormalizationAudioProcessor().apply {
            configure(format)
            enabled = true
            setTargetGain(150)
        }
        val eq = CustomEqualizerAudioProcessor().apply {
            configure(format)
            applyProfile(
                ParametricEQ(
                    preamp = -1.5,
                    bands = listOf(
                        ParametricEQBand(frequency = 120.0, gain = 3.0, q = 1.0, filterType = FilterType.PK, enabled = true),
                    ),
                ),
            )
        }
        var silenceDetected = false
        val silence = SilenceDetectorAudioProcessor { silenceDetected = true }.apply {
            configure(format)
            instantModeEnabled = true
        }
        val crossfeed = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.MEDIUM, smoothTransition = false)
            configure(format)
        }
        val booster = SmartVolumeBoosterAudioProcessor().apply {
            configure(format)
            maxBoostDb = 8f
            targetRmsDbfs = -14f
            enabled = true
        }

        val frames = (sampleRate * 0.5).toInt()
        val inputBuf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val l = ((0.25 * sin(2.0 * PI * 220.0 * i / sampleRate)) * 32767.0).toInt().toShort()
            inputBuf.putShort(l)
            inputBuf.putShort(0)
        }
        inputBuf.flip()

        norm.queueInput(inputBuf)
        eq.queueInput(norm.output)
        silence.queueInput(eq.output)
        crossfeed.queueInput(silence.output)
        booster.queueInput(crossfeed.output)

        val finalOut = booster.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 4, finalOut.remaining())
        assertFalse(silenceDetected)

        val outR = ShortArray(frames)
        for (i in 0 until frames) {
            val l = finalOut.getShort()
            val r = finalOut.getShort()
            assertTrue(l in Short.MIN_VALUE..Short.MAX_VALUE)
            assertTrue(r in Short.MIN_VALUE..Short.MAX_VALUE)
            outR[i] = r
        }
        assertTrue("Crossfeed bleed should survive full audio processor chain", rmsNormalized(outR, start = frames / 2) > 0.03)
    }

    @Test
    fun `trailing bytes flush and reset lifecycle maintain playback stability`() {
        val proc = CrossfeedAudioProcessor().apply {
            setMode(CrossfeedMode.LOW, smoothTransition = false)
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        assertTrue(proc.isActive)

        // 1 complete stereo 16-bit frame (4 bytes) + 3 trailing incomplete bytes
        val partial = ByteBuffer.allocateDirect(7).order(ByteOrder.LITTLE_ENDIAN)
        partial.put(byteArrayOf(0x00, 0x10, 0x00, 0x20, 0x33, 0x44, 0x55))
        partial.flip()
        proc.queueInput(partial)
        assertEquals(4, proc.output.remaining())
        assertEquals(3, partial.remaining())

        @Suppress("DEPRECATION")
        proc.flush()
        assertTrue(proc.isActive)
        assertEquals(0.18, proc.currentAppliedMix(), 1e-6)

        @Suppress("DEPRECATION")
        proc.reset()
        assertFalse(proc.isActive)
        assertEquals(CrossfeedMode.LOW, proc.mode)
    }
}
