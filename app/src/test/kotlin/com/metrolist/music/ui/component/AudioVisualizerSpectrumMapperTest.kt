package com.metrolist.music.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioVisualizerSpectrumMapperTest {

    @Test
    fun `silent fft produces all zero bands`() {
        val fft = ByteArray(1024)
        val bands = FloatArray(28)

        AudioVisualizerSpectrumMapper.mapFftToBands(
            fft = fft,
            samplingRateMilliHz = 44_100_000,
            outputBands = bands,
        )

        assertTrue(bands.all { it == 0f })
    }

    @Test
    fun `invalid or tiny fft clears output without throwing`() {
        val bands = FloatArray(28) { 0.5f }

        AudioVisualizerSpectrumMapper.mapFftToBands(
            fft = ByteArray(2),
            samplingRateMilliHz = 44_100_000,
            outputBands = bands,
        )

        assertTrue(bands.all { it == 0f })
    }

    @Test
    fun `low frequency energy concentrates in lower bands`() {
        val fft = ByteArray(1024)
        // At 44.1 kHz and 1024 capture size, bin width ~= 43.07 Hz.
        // Bin k=3 (~129 Hz) should excite low bands and leave high bands quiet.
        val lowBin = 3
        fft[lowBin * 2] = 100
        fft[lowBin * 2 + 1] = 0

        val bands = FloatArray(28)
        AudioVisualizerSpectrumMapper.mapFftToBands(
            fft = fft,
            samplingRateMilliHz = 44_100_000,
            outputBands = bands,
        )

        val lowMax = bands.take(8).maxOrNull() ?: 0f
        val highMax = bands.drop(16).maxOrNull() ?: 0f

        assertTrue("Expected lowMax ($lowMax) > 0.2f", lowMax > 0.2f)
        assertEquals(0f, highMax, 0.0001f)
    }

    @Test
    fun `high frequency energy concentrates in upper bands`() {
        val fft = ByteArray(1024)
        // Bin k=180 (~7.75 kHz) should excite upper bands cleanly.
        val highBin = 180
        fft[highBin * 2] = 90
        fft[highBin * 2 + 1] = 40

        val bands = FloatArray(28)
        AudioVisualizerSpectrumMapper.mapFftToBands(
            fft = fft,
            samplingRateMilliHz = 44_100_000,
            outputBands = bands,
        )

        val lowMax = bands.take(10).maxOrNull() ?: 0f
        val highMax = bands.drop(18).maxOrNull() ?: 0f

        assertTrue("Expected highMax ($highMax) > 0.2f", highMax > 0.2f)
        assertEquals(0f, lowMax, 0.0001f)
    }

    @Test
    fun `output bands are always finite and clamped between zero and one`() {
        val fft = ByteArray(1024) { Byte.MAX_VALUE }
        val bands = FloatArray(28)

        AudioVisualizerSpectrumMapper.mapFftToBands(
            fft = fft,
            samplingRateMilliHz = 0, // tests fallback sampling rate
            outputBands = bands,
        )

        assertTrue(bands.all { it.isFinite() && it in 0f..1f })
    }

    @Test
    fun `stepSmoothValue attacks faster than it decays and settles to zero`() {
        val dt = 1f / 60f
        val attacked = AudioVisualizerSpectrumMapper.stepSmoothValue(
            current = 0f,
            target = 1f,
            dtSeconds = dt,
        )
        val decayed = AudioVisualizerSpectrumMapper.stepSmoothValue(
            current = 1f,
            target = 0f,
            dtSeconds = dt,
        )

        val attackDelta = attacked
        val decayDelta = 1f - decayed
        assertTrue("Expected faster attack ($attackDelta) than decay ($decayDelta)", attackDelta > decayDelta)

        var value = 0.0025f
        repeat(10) {
            value = AudioVisualizerSpectrumMapper.stepSmoothValue(value, 0f, dt)
        }
        assertEquals(0f, value, 0.0001f)
    }
}
