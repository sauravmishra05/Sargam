package com.metrolist.music.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import com.metrolist.music.constants.CrossfeedMode
import com.metrolist.music.constants.VolumeBoosterLevel
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.audio.CrossfeedAudioProcessor
import com.metrolist.music.playback.audio.SilenceDetectorAudioProcessor
import com.metrolist.music.playback.audio.SmartVolumeBoosterAudioProcessor
import com.metrolist.music.playback.audio.VolumeNormalizationAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class GaplessPlaybackTest {

    // -------------------------------------------------------------------------
    // 1. Crossfade & Gapless Album Transition Detection
    // -------------------------------------------------------------------------

    @Test
    fun `isGaplessAlbumTransition matches consecutive tracks with the same real album id`() {
        val track1 = mediaItem(
            id = "track_1",
            title = "Speak to Me",
            albumId = "MPRE_DSOTM",
            albumTitle = "The Dark Side of the Moon",
            artistName = "Pink Floyd",
        )
        val track2 = mediaItem(
            id = "track_2",
            title = "Breathe (In the Air)",
            albumId = "MPRE_DSOTM",
            albumTitle = "The Dark Side of the Moon",
            artistName = "Pink Floyd Featuring Guest",
        )

        assertTrue(GaplessPlaybackHelper.isGaplessAlbumTransition(track1, track2))
    }

    @Test
    fun `isGaplessAlbumTransition rejects null blank Unknown Album and distinct album ids with same title`() {
        val unknownAlbumA = mediaItem(id = "a1", title = "Song A", albumId = null, albumTitle = "Unknown Album")
        val unknownAlbumB = mediaItem(id = "a2", title = "Song B", albumId = null, albumTitle = "unknown album")
        val blankAlbumA = mediaItem(id = "b1", title = "Song C", albumId = "", albumTitle = "   ")
        val blankAlbumB = mediaItem(id = "b2", title = "Song D", albumId = "", albumTitle = "")
        val greatestHits1 = mediaItem(id = "g1", title = "Hit 1", albumId = "album_1", albumTitle = "Greatest Hits")
        val greatestHits2 = mediaItem(id = "g2", title = "Hit 2", albumId = "album_2", albumTitle = "Greatest Hits")

        assertFalse(GaplessPlaybackHelper.isGaplessAlbumTransition(null, unknownAlbumA))
        assertFalse(GaplessPlaybackHelper.isGaplessAlbumTransition(unknownAlbumA, null))
        assertFalse(GaplessPlaybackHelper.isGaplessAlbumTransition(unknownAlbumA, unknownAlbumB))
        assertFalse(GaplessPlaybackHelper.isGaplessAlbumTransition(blankAlbumA, blankAlbumB))
        assertFalse(GaplessPlaybackHelper.isGaplessAlbumTransition(greatestHits1, greatestHits2))
    }

    @Test
    fun `isGaplessAlbumTransition falls back to identical non-blank album titles when album ids are missing`() {
        val localTrack1 = MediaItem.Builder()
            .setMediaId("local_audio_1")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Track 01")
                    .setAlbumTitle("Abbey Road")
                    .build()
            )
            .build()
        val localTrack2 = MediaItem.Builder()
            .setMediaId("local_audio_2")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Track 02")
                    .setAlbumTitle("Abbey Road")
                    .build()
            )
            .build()

        assertTrue(GaplessPlaybackHelper.isGaplessAlbumTransition(localTrack1, localTrack2))
    }

    // -------------------------------------------------------------------------
    // 2. Full Media3 AudioProcessingPipeline & Format Transitions
    // -------------------------------------------------------------------------

    @Test
    fun `full processor chain handles consecutive track transitions with zero lost frames`() {
        val norm = VolumeNormalizationAudioProcessor().apply {
            enabled = true
            setTargetGain(-300) // -3 dB
        }
        val eq = CustomEqualizerAudioProcessor().apply {
            applyProfile(
                com.metrolist.music.eq.data.ParametricEQ(
                    preamp = -1.5,
                    bands = listOf(
                        ParametricEQBand(100.0, 2.0, 0.707, FilterType.LSC, true),
                        ParametricEQBand(1000.0, 1.0, 1.41, FilterType.PK, true),
                    ),
                ),
                smoothTransition = false,
            )
        }
        val silenceDetector = SilenceDetectorAudioProcessor {}
        val crossfeed = CrossfeedAudioProcessor().apply { setMode(CrossfeedMode.MEDIUM, smoothTransition = false) }
        val booster = SmartVolumeBoosterAudioProcessor().apply {
            enabled = true
            maxBoostDb = 6.0f
            targetRmsDbfs = -14.0f
        }

        val pipeline = AudioProcessingPipeline(ImmutableList.of(norm, eq, silenceDetector, crossfeed, booster))
        val format = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)

        assertEquals(format, pipeline.configure(format))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertTrue(pipeline.isOperational)

        val framesPerTrack = 2048
        val track1Bytes = feedAndDrain(pipeline, generatePcm16(2, framesPerTrack, 440.0), sendEndOfStream = true)
        assertTrue(pipeline.isEnded)
        assertEquals(framesPerTrack * 4, track1Bytes.size)
        assertHasNonZeroAudio16(track1Bytes)

        // Gapless transition into Track 2 with updated normalization gain
        norm.setTargetGain(200)
        assertEquals(format, pipeline.configure(format))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertFalse(pipeline.isEnded)

        val track2Bytes = feedAndDrain(pipeline, generatePcm16(2, framesPerTrack, 660.0), sendEndOfStream = true)
        assertTrue(pipeline.isEnded)
        assertEquals(framesPerTrack * 4, track2Bytes.size)
        assertHasNonZeroAudio16(track2Bytes)

        pipeline.reset()
    }

    @Test
    fun `full processor chain handles format changes across 16-bit stereo, 24-bit 48kHz, mono, and float PCM`() {
        val norm = VolumeNormalizationAudioProcessor().apply {
            enabled = true
            setTargetGain(-200)
        }
        val eq = CustomEqualizerAudioProcessor().apply {
            applyProfile(
                com.metrolist.music.eq.data.ParametricEQ(
                    preamp = 0.0,
                    bands = listOf(ParametricEQBand(1000.0, 2.5, 1.41, FilterType.PK, true)),
                ),
                smoothTransition = false,
            )
        }
        val silenceDetector = SilenceDetectorAudioProcessor {}
        val crossfeed = CrossfeedAudioProcessor().apply { setMode(CrossfeedMode.LOW, smoothTransition = false) }
        val booster = SmartVolumeBoosterAudioProcessor().apply { enabled = true }

        val pipeline = AudioProcessingPipeline(ImmutableList.of(norm, eq, silenceDetector, crossfeed, booster))

        // 1. 16-bit 44.1kHz stereo
        val f16Stereo = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        assertEquals(f16Stereo, pipeline.configure(f16Stereo))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val out16 = feedAndDrain(pipeline, generatePcm16(2, 1024, 440.0), sendEndOfStream = true)
        assertEquals(1024 * 4, out16.size)
        assertHasNonZeroAudio16(out16)

        // 2. 24-bit 48kHz stereo
        val f24Stereo = AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT)
        assertEquals(f24Stereo, pipeline.configure(f24Stereo))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val out24 = feedAndDrain(pipeline, generatePcm24(), sendEndOfStream = true)
        assertEquals(1024 * 6, out24.size)

        // 3. 16-bit 44.1kHz mono (Crossfeed disables cleanly; Norm/EQ/Booster stay active)
        val f16Mono = AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT)
        assertEquals(f16Mono, pipeline.configure(f16Mono))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertFalse(crossfeed.isActive)
        assertTrue(eq.isActive)
        val outMono = feedAndDrain(pipeline, generatePcm16(1, 1024, 330.0), sendEndOfStream = true)
        assertEquals(1024 * 2, outMono.size)
        assertHasNonZeroAudio16(outMono)

        // 4. 32-bit Float 48kHz stereo (SilenceDetector bypasses cleanly; Norm/EQ/Crossfeed/Booster process finite floats)
        val fFloatStereo = AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(fFloatStereo, pipeline.configure(fFloatStereo))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertTrue(eq.isActive)
        assertTrue(norm.isActive)
        assertTrue(crossfeed.isActive)
        assertTrue(booster.isActive)
        val outFloat = feedAndDrain(pipeline, generatePcmFloat(), sendEndOfStream = true)
        assertEquals(1024 * 8, outFloat.size)
        val floatView = ByteBuffer.wrap(outFloat).order(ByteOrder.LITTLE_ENDIAN)
        var maxFloat = 0f
        while (floatView.hasRemaining()) {
            val sample = floatView.getFloat()
            assertTrue("Output float sample must be finite", sample.isFinite())
            if (abs(sample) > maxFloat) maxFloat = abs(sample)
        }
        assertTrue("Float output must remain audible", maxFloat > 0.01f)

        pipeline.reset()
    }

    @Test
    fun `flush on track discontinuity resets silence detector without false skip across boundaries`() {
        val silenceTriggers = AtomicInteger(0)
        val silenceDetector = SilenceDetectorAudioProcessor(
            minSilenceDurationUs = 100_000L, // 100ms = 4410 frames @ 44.1kHz
            silenceThreshold = 256,
            onLongSilence = { silenceTriggers.incrementAndGet() },
        ).apply {
            instantModeEnabled = true
        }
        val pipeline = AudioProcessingPipeline(ImmutableList.of(silenceDetector))
        val format = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)

        pipeline.configure(format)
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // 70ms trailing silence at end of Track 1 (3087 frames < 4410 threshold)
        feedAndDrain(pipeline, generateSilentPcm16(frames = 3087), sendEndOfStream = true)
        assertEquals(0, silenceTriggers.get())

        // Flush on Track 2 discontinuity resets consecutive silence counter
        pipeline.configure(format)
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // 70ms leading silence at start of Track 2 (combined would be 140ms, but reset prevents false skip)
        feedAndDrain(pipeline, generateSilentPcm16(frames = 3087), sendEndOfStream = false)
        assertEquals(0, silenceTriggers.get())

        // Continuous silence reaching 100ms in Track 2 DOES trigger once
        feedAndDrain(pipeline, generateSilentPcm16(frames = 2000), sendEndOfStream = true)
        assertEquals(1, silenceTriggers.get())

        pipeline.reset()
    }

    // -------------------------------------------------------------------------
    // 3. Playback Error Recovery & Cache Invalidation
    // -------------------------------------------------------------------------

    @Test
    fun `cache and prefetcher invalidation on playback error enables fresh URL recovery`() {
        val cache = StreamUrlCache(currentTimeMillis = { 5_000L })
        val genBeforeFetch = cache.generation("song_err")
        cache.put(
            mediaId = "song_err",
            url = "https://expired.example.com/stream",
            requestHeaders = emptyMap(),
            clientName = "WEB_REMIX",
            expiresInSeconds = 3600,
            expectedGeneration = genBeforeFetch,
        )
        assertNotNull(cache["song_err"])

        // Simulated 403 / SourceError invalidates cached URL & prefetcher state
        cache.invalidate("song_err")
        assertNull(cache["song_err"])

        val freshGeneration = cache.generation("song_err")
        assertTrue(freshGeneration > genBeforeFetch)
        val storedFresh = cache.put(
            mediaId = "song_err",
            url = "https://fresh.example.com/stream",
            requestHeaders = emptyMap(),
            clientName = "ANDROID_VR",
            expiresInSeconds = 3600,
            expectedGeneration = freshGeneration,
        )
        assertTrue(storedFresh)
        assertEquals("https://fresh.example.com/stream", cache["song_err"]?.url)
    }

    // -------------------------------------------------------------------------
    // 4. Primary & Secondary Player Processor Lifecycle Compatibility
    // -------------------------------------------------------------------------

    @Test
    fun `equalizer, booster, and crossfeed coordinators manage primary and secondary players safely`() {
        val eqService = EqualizerService()
        val booster = SmartVolumeBooster()
        val crossfeedManager = CrossfeedManager()

        val primaryEq = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        val secondaryEq = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        val primaryBooster = SmartVolumeBoosterAudioProcessor()
        val secondaryBooster = SmartVolumeBoosterAudioProcessor()
        val primaryCrossfeed = CrossfeedAudioProcessor()
        val secondaryCrossfeed = CrossfeedAudioProcessor()

        // Attach primary player processors
        eqService.addAudioProcessor(primaryEq)
        booster.addAudioProcessor(primaryBooster)
        crossfeedManager.addAudioProcessor(primaryCrossfeed)

        val baseProfile = SavedEQProfile(
            id = "warm_profile",
            name = "Warm",
            deviceModel = "Test Headphones",
            bands = listOf(ParametricEQBand(120.0, 3.0, 0.8, FilterType.LSC, true)),
            preamp = -2.0,
        )
        eqService.applyProfile(baseProfile)
        booster.setConfig(enabled = true, level = VolumeBoosterLevel.BALANCED)
        crossfeedManager.setMode(CrossfeedMode.MEDIUM)

        // Attach secondary/crossfade player processors -> must receive current state immediately
        eqService.addAudioProcessor(secondaryEq)
        booster.addAudioProcessor(secondaryBooster)
        crossfeedManager.addAudioProcessor(secondaryCrossfeed)

        assertTrue(primaryEq.isEnabled())
        assertTrue(secondaryEq.isEnabled())
        assertTrue(primaryBooster.enabled)
        assertTrue(secondaryBooster.enabled)
        assertEquals(CrossfeedMode.MEDIUM, primaryCrossfeed.mode)
        assertEquals(CrossfeedMode.MEDIUM, secondaryCrossfeed.mode)

        // Detach secondary player processors cleanly -> primary remains untouched
        eqService.removeAudioProcessor(secondaryEq)
        booster.removeAudioProcessor(secondaryBooster)
        crossfeedManager.removeAudioProcessor(secondaryCrossfeed)

        assertFalse(secondaryEq.isEnabled())
        assertFalse(secondaryBooster.enabled)
        assertEquals(CrossfeedMode.OFF, secondaryCrossfeed.mode)

        assertTrue(primaryEq.isEnabled())
        assertTrue(primaryBooster.enabled)
        assertEquals(CrossfeedMode.MEDIUM, primaryCrossfeed.mode)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun mediaItem(
        id: String,
        title: String,
        albumId: String?,
        albumTitle: String?,
        artistName: String = "Artist",
    ): MediaItem =
        MediaMetadata(
            id = id,
            title = title,
            artists = listOf(MediaMetadata.Artist(id = "art_$id", name = artistName)),
            duration = 180,
            album = albumId?.let { MediaMetadata.Album(id = it, title = albumTitle.orEmpty()) },
        ).toMediaItem().let { item ->
            if (albumId == null && albumTitle != null) {
                item.buildUpon()
                    .setMediaMetadata(
                        item.mediaMetadata.buildUpon()
                            .setAlbumTitle(albumTitle)
                            .build()
                    )
                    .build()
            } else {
                item
            }
        }

    private fun feedAndDrain(
        pipeline: AudioProcessingPipeline,
        input: ByteBuffer,
        sendEndOfStream: Boolean,
    ): ByteArray {
        val collected = mutableListOf<Byte>()
        while (input.hasRemaining()) {
            pipeline.queueInput(input)
            drainAvailable(pipeline, collected)
        }
        if (sendEndOfStream) {
            pipeline.queueEndOfStream()
            while (!pipeline.isEnded) {
                if (!drainAvailable(pipeline, collected)) {
                    break
                }
            }
        }
        return collected.toByteArray()
    }

    private fun drainAvailable(
        pipeline: AudioProcessingPipeline,
        outBytes: MutableList<Byte>,
    ): Boolean {
        var readAny = false
        while (true) {
            val out = pipeline.output
            if (!out.hasRemaining()) break
            readAny = true
            while (out.hasRemaining()) {
                outBytes.add(out.get())
            }
        }
        return readAny
    }

    private fun generatePcm16(channels: Int, frames: Int, freqHz: Double): ByteBuffer {
        val sampleRate = 44100
        val buf = ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sample = (0.3 * sin(2.0 * PI * freqHz * i / sampleRate) * 32767.0).toInt().toShort()
            repeat(channels) { buf.putShort(sample) }
        }
        buf.flip()
        return buf
    }

    private fun generateSilentPcm16(frames: Int): ByteBuffer {
        val channels = 2
        val buf = ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames * channels) { buf.putShort(0) }
        buf.flip()
        return buf
    }

    private fun generatePcm24(): ByteBuffer {
        val sampleRate = 48000
        val channels = 2
        val frames = 1024
        val freqHz = 523.25
        val buf = ByteBuffer.allocateDirect(frames * channels * 3).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sample = (0.3 * sin(2.0 * PI * freqHz * i / sampleRate) * 8_388_607.0).toInt()
            repeat(channels) {
                buf.put((sample and 0xFF).toByte())
                buf.put(((sample ushr 8) and 0xFF).toByte())
                buf.put(((sample ushr 16) and 0xFF).toByte())
            }
        }
        buf.flip()
        return buf
    }

    private fun generatePcmFloat(): ByteBuffer {
        val sampleRate = 48000
        val channels = 2
        val frames = 1024
        val freqHz = 880.0
        val buf = ByteBuffer.allocateDirect(frames * channels * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sample = (0.3 * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
            repeat(channels) { buf.putFloat(sample) }
        }
        buf.flip()
        return buf
    }

    private fun assertHasNonZeroAudio16(bytes: ByteArray) {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var maxSample = 0
        while (buf.hasRemaining()) {
            val v = abs(buf.getShort().toInt())
            if (v > maxSample) maxSample = v
        }
        assertTrue("Processed 16-bit PCM must remain audible (peak=$maxSample)", maxSample > 500)
    }
}
