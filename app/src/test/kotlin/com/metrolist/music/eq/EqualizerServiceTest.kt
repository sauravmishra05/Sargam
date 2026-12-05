package com.metrolist.music.eq

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class EqualizerServiceTest {

    private fun testProfile(
        id: String,
        name: String,
        gainDb: Double = 4.0,
    ) = SavedEQProfile(
        id = id,
        name = name,
        deviceModel = "Test Device",
        bands = listOf(
            ParametricEQBand(
                frequency = 1000.0,
                gain = gainDb,
                q = 1.0,
                filterType = FilterType.PK,
                enabled = true,
            ),
        ),
        preamp = -2.0,
        isCustom = true,
        isActive = true,
    )

    @Test
    fun `setDirectBypass disables processors without discarding profile or stereo width and restores cleanly`() {
        val service = EqualizerService()
        val processor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        service.addAudioProcessor(processor)
        service.setStereoWidth(1.3)
        service.applyProfile(testProfile("base", "Base EQ"))

        assertTrue(processor.isEnabled())
        assertEquals(1.3, processor.stereoWidth, 0.001)

        // Enable direct bypass
        service.setDirectBypass(true, smoothTransition = false)
        assertTrue(service.isDirectBypassed())
        assertFalse(processor.isEnabled())
        assertEquals(1.0, processor.stereoWidth, 0.001)

        // Stereo width or profile updates during bypass must NOT leak onto processors
        service.setStereoWidth(1.45)
        assertEquals(1.0, processor.stereoWidth, 0.001)
        assertFalse(processor.isEnabled())

        val updatedProfile = testProfile("updated", "Updated EQ", gainDb = 6.0)
        service.applyProfile(updatedProfile)
        assertFalse(processor.isEnabled())
        assertEquals(1.0, processor.stereoWidth, 0.001)

        // Newly attached processor during bypass must also remain disabled
        val secondaryProcessor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        service.addAudioProcessor(secondaryProcessor)
        assertFalse(secondaryProcessor.isEnabled())
        assertEquals(1.0, secondaryProcessor.stereoWidth, 0.001)

        // Disabling bypass restores latest profile and stereo width on both processors
        service.setDirectBypass(false, smoothTransition = false)
        assertFalse(service.isDirectBypassed())
        assertTrue(processor.isEnabled())
        assertTrue(secondaryProcessor.isEnabled())
        assertEquals(1.45, processor.stereoWidth, 0.001)
        assertEquals(1.45, secondaryProcessor.stereoWidth, 0.001)
    }

    @Test
    fun `setDirectBypass disables AutoEQ override cleanly and restores AutoEQ before base profile`() {
        val service = EqualizerService()
        val processor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT))
        }
        service.addAudioProcessor(processor)
        service.setStereoWidth(1.25)
        service.applyProfile(testProfile("base", "Base EQ"))

        val autoEqProfile = testProfile("autoeq", "AutoEQ Profile", gainDb = -3.0)
        service.setAutoEqOverride(autoEqProfile, stereoWidth = 1.1, smoothTransition = false)
        assertTrue(service.hasAutoEqOverride())
        assertTrue(processor.isEnabled())
        assertEquals(1.1, processor.stereoWidth, 0.001)

        // Bypass disables AutoEQ
        service.setDirectBypass(true, smoothTransition = false)
        assertFalse(processor.isEnabled())
        assertEquals(1.0, processor.stereoWidth, 0.001)

        // Disabling base EQ while AutoEQ + bypass are active preserves pending disable without leaking
        service.disable()
        assertFalse(processor.isEnabled())

        // Unbypassing restores AutoEQ override first
        service.setDirectBypass(false, smoothTransition = false)
        assertTrue(processor.isEnabled())
        assertEquals(1.1, processor.stereoWidth, 0.001)

        // Clearing AutoEQ after pending disable falls back to disabled state cleanly
        service.setAutoEqOverride(null, smoothTransition = false)
        assertFalse(processor.isEnabled())
    }

    @Test
    fun `reconfiguring processor during direct bypass fade keeps saved profiles intact for restoration`() {
        val service = EqualizerService()
        val processor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        service.addAudioProcessor(processor)
        service.applyProfile(testProfile("base", "Base EQ", gainDb = 3.5))

        // Feed audio so smooth bypass transition engages
        val buf = java.nio.ByteBuffer.allocateDirect(512 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        repeat(512) {
            buf.putShort(2000)
            buf.putShort(2000)
        }
        buf.flip()
        processor.queueInput(buf)
        processor.output

        // Enable direct bypass with smooth fade, then reconfigure mid-fade
        service.setDirectBypass(true, smoothTransition = true)
        assertTrue(processor.isTransitioning())

        processor.configure(AudioProcessor.AudioFormat(96000, 2, C.ENCODING_PCM_24BIT))
        assertFalse(processor.isEnabled())
        assertFalse(processor.isTransitioning())

        // Disabling direct bypass restores the saved base profile cleanly
        service.setDirectBypass(false, smoothTransition = false)
        assertTrue(processor.isEnabled())
    }
}
