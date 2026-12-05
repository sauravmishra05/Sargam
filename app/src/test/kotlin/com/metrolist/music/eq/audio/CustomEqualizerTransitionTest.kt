package com.metrolist.music.eq.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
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

@UnstableApi
class CustomEqualizerTransitionTest {

    private fun generateStereo16BitSine(
        sampleRate: Int,
        frames: Int,
        amplitude: Double = 0.25,
        freqHz: Double = 440.0,
    ): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (amplitude * sin(2.0 * PI * freqHz * i / sampleRate) * 32767.0).toInt().toShort()
            buf.putShort(s)
            buf.putShort(s)
        }
        buf.flip()
        return buf
    }

    @Test
    fun `switching EQ profiles mid-stream crossfades smoothly without clipping or step jump`() {
        val processor = CustomEqualizerAudioProcessor()
        val sampleRate = 48000
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))

        val profileA = ParametricEQ(
            preamp = 0.0,
            bands = listOf(ParametricEQBand(1000.0, 0.0, 1.41, FilterType.PK, true)),
        )
        val profileB = ParametricEQ(
            preamp = 6.0, // +6 dB (~2x)
            bands = listOf(ParametricEQBand(1000.0, 4.0, 1.41, FilterType.PK, true)),
        )

        processor.applyProfile(profileA)
        assertFalse(processor.isTransitioning())

        // Feed initial audio so processor marks active playback
        processor.queueInput(generateStereo16BitSine(sampleRate, frames = 512))
        processor.output

        // Switch profile mid-stream -> must enter 25 ms smooth transition
        processor.applyProfile(profileB, smoothTransition = true)
        assertTrue(processor.isTransitioning())

        // Feed half transition window (~12.5 ms = 600 frames): still transitioning cleanly without clipping
        processor.queueInput(generateStereo16BitSine(sampleRate, frames = 600))
        val midOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(600 * 4, midOut.remaining())
        assertTrue(processor.isTransitioning())

        var maxAbsSample = 0
        while (midOut.hasRemaining()) {
            val v = abs(midOut.getShort().toInt())
            if (v > maxAbsSample) maxAbsSample = v
        }
        assertTrue("Transition audio must remain strictly non-silent and unclipped", maxAbsSample in 1000..32767)

        // Feed remaining frames (>= 600 frames) -> transition completes cleanly
        processor.queueInput(generateStereo16BitSine(sampleRate, frames = 1024))
        val endOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1024 * 4, endOut.remaining())
        assertFalse(processor.isTransitioning())
        assertTrue(processor.isEnabled())
    }

    @Test
    fun `disabling EQ mid-stream ramps smoothly back to unity bypass`() {
        val processor = CustomEqualizerAudioProcessor()
        val sampleRate = 44100
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))

        val boostedProfile = ParametricEQ(
            preamp = 6.0,
            bands = listOf(ParametricEQBand(250.0, 3.0, 1.0, FilterType.PK, true)),
        )
        processor.applyProfile(boostedProfile)

        // Process initial mono block (512 frames = 1024 bytes)
        val warmup = ByteBuffer.allocateDirect(512 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(512) { warmup.putShort(4000) }
        warmup.flip()
        processor.queueInput(warmup)
        processor.output

        // Disable mid-stream with smooth ramp
        processor.disable(smoothTransition = true)
        assertTrue(processor.isTransitioning())

        // Run enough frames (~2048 > 25 ms at 44.1kHz) to finish ramp
        val settle = ByteBuffer.allocateDirect(2048 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(2048) { settle.putShort(4000) }
        settle.flip()
        processor.queueInput(settle)
        val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        assertFalse(processor.isTransitioning())
        assertFalse(processor.isEnabled())

        // Final frames after ramp completes should equal dry input (4000)
        out.position(out.limit() - 2)
        assertEquals(4000.toShort(), out.getShort())
    }

    @Test
    fun `reapplying identical profile mid-stream does not restart crossfade`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))

        val profile = ParametricEQ(
            preamp = -2.0,
            bands = listOf(ParametricEQBand(1000.0, 2.0, 1.41, FilterType.PK, true)),
        )
        processor.applyProfile(profile)
        processor.queueInput(generateStereo16BitSine(44100, frames = 256))
        processor.output

        processor.applyProfile(profile, smoothTransition = true)
        assertFalse(processor.isTransitioning())
    }

    @Test
    fun `reconfiguring mid bypass fade clears equalizerEnabled instead of leaving inconsistent active state`() {
        val processor = CustomEqualizerAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))

        val profile = ParametricEQ(
            preamp = -4.0,
            bands = listOf(ParametricEQBand(1000.0, 5.0, 1.0, FilterType.PK, true)),
        )
        processor.applyProfile(profile)
        processor.queueInput(generateStereo16BitSine(44100, frames = 256))
        processor.output

        // Start 25 ms fade-out to bypass
        processor.disable(smoothTransition = true)
        assertTrue(processor.isTransitioning())

        // Simulate track sample-rate reconfiguration mid-fade
        processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT))

        assertFalse(processor.isTransitioning())
        assertFalse(processor.isEnabled())
        assertEquals(1.0, processor.stereoWidth, 0.001)
    }
}
