package com.metrolist.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.google.common.collect.ImmutableList
import com.metrolist.music.constants.CrossfeedMode
import com.metrolist.music.constants.LoudnessLevel
import com.metrolist.music.constants.ReplayGainMode
import com.metrolist.music.constants.VolumeBoosterLevel
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReplayGainTest {

    @Test
    fun `track gain metadata parses across VorbisComment, ID3 TXXX, MP4 InternalFrame, Mdta, R128, and RVA2`() {
        // VorbisComment (FLAC / Ogg)
        val vorbisMeta = Metadata(
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "-6.42 dB"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.951200"),
        )
        val fromVorbis = ReplayGainHelper.extractFromMetadata(vorbisMeta)
        assertNotNull(fromVorbis)
        assertEquals(-6.42, fromVorbis!!.trackGainDb!!, 1e-6)
        assertEquals(0.9512, fromVorbis.trackPeak!!, 1e-6)

        // ID3v2 TXXX (MP3)
        val id3Meta = Metadata(
            TextInformationFrame("TXXX", "replaygain_track_gain", ImmutableList.of("+2.75 dB")),
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_PEAK", ImmutableList.of("0.6800")),
        )
        val fromId3 = ReplayGainHelper.extractFromMetadata(id3Meta)
        assertNotNull(fromId3)
        assertEquals(2.75, fromId3!!.trackGainDb!!, 1e-6)
        assertEquals(0.68, fromId3.trackPeak!!, 1e-6)

        // MP4/M4A iTunes freeform ---- atom (InternalFrame)
        val mp4Meta = Metadata(
            InternalFrame("com.apple.iTunes", "replaygain_track_gain", "-4.15 dB"),
            InternalFrame("com.apple.iTunes", "replaygain_track_peak", "0.992100"),
        )
        val fromMp4 = ReplayGainHelper.extractFromMetadata(mp4Meta)
        assertNotNull(fromMp4)
        assertEquals(-4.15, fromMp4!!.trackGainDb!!, 1e-6)
        assertEquals(0.9921, fromMp4.trackPeak!!, 1e-6)

        // QuickTime mdta UTF-8 metadata entry
        val mdtaMeta = Metadata(
            MdtaMetadataEntry(
                "REPLAYGAIN_TRACK_GAIN",
                "-3.20 dB".toByteArray(Charsets.UTF_8),
                MdtaMetadataEntry.TYPE_INDICATOR_STRING,
            ),
        )
        val fromMdta = ReplayGainHelper.extractFromMetadata(mdtaMeta)
        assertNotNull(fromMdta)
        assertEquals(-3.20, fromMdta!!.trackGainDb!!, 1e-6)

        // Opus R128 Q7.8 (-2560 = -10.0 dB at -23 LUFS => -5.0 dB at -18 LUFS ReplayGain ref)
        val opusTracks = audioTracksWithMetadata(
            Metadata(VorbisComment("R128_TRACK_GAIN", "-2560")),
        )
        val fromOpus = ReplayGainHelper.extractFromTracks(opusTracks)
        assertNotNull(fromOpus)
        assertEquals(-5.0, fromOpus!!.trackGainDb!!, 1e-6)

        // ID3v2.4 RVA2 binary frame: identification="track\0", channelType=0x01 (master), adj=-1024 (-2.0 dB), peakBits=0
        val rva2Bytes = byteArrayOf(
            't'.code.toByte(), 'r'.code.toByte(), 'a'.code.toByte(), 'c'.code.toByte(), 'k'.code.toByte(), 0x00,
            0x01, 0xFC.toByte(), 0x00, 0x00,
        )
        val fromRva2 = ReplayGainHelper.extractFromMetadata(Metadata(BinaryFrame("RVA2", rva2Bytes)))
        assertNotNull(fromRva2)
        assertEquals(-2.0, fromRva2!!.trackGainDb!!, 1e-6)
    }

    @Test
    fun `album gain metadata parses and yields consistent gain across tracks from the same album`() {
        val track1 = ReplayGainHelper.extractFromTracks(
            audioTracksWithMetadata(
                Metadata(
                    VorbisComment("REPLAYGAIN_TRACK_GAIN", "-2.50 dB"),
                    VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.750000"),
                    VorbisComment("REPLAYGAIN_ALBUM_GAIN", "-5.80 dB"),
                    VorbisComment("REPLAYGAIN_ALBUM_PEAK", "0.985000"),
                ),
            ),
        )
        val track2 = ReplayGainHelper.extractFromTracks(
            audioTracksWithMetadata(
                Metadata(
                    VorbisComment("REPLAYGAIN_TRACK_GAIN", "-8.10 dB"),
                    VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.985000"),
                    VorbisComment("REPLAYGAIN_ALBUM_GAIN", "-5.80 dB"),
                    VorbisComment("REPLAYGAIN_ALBUM_PEAK", "0.985000"),
                ),
            ),
        )

        val d1 = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.ALBUM,
            replayGainMetadata = track1,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        val d2 = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.ALBUM,
            replayGainMetadata = track2,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )

        assertTrue(d1.enabled)
        assertEquals(ReplayGainHelper.NormalizationSource.REPLAYGAIN_ALBUM, d1.source)
        assertEquals(-580, d1.gainMb)
        assertEquals(d1.gainMb, d2.gainMb)
        assertEquals(d1.source, d2.source)
    }

    @Test
    fun `missing metadata uses normal playback and never invents gain values`() {
        val emptyFromTracks = ReplayGainHelper.extractFromTracks(Tracks.EMPTY)
        assertNull(emptyFromTracks)

        val noTagsDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = null,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertFalse(noTagsDecision.enabled)
        assertEquals(0, noTagsDecision.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.NONE, noTagsDecision.source)

        // Track mode with only album gain tag (no track gain tag) does not invent track gain
        val albumOnly = ReplayGainHelper.ReplayGainMetadata(albumGainDb = -4.0, albumPeak = 0.9)
        val missingTrackTagDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = albumOnly,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertFalse(missingTrackTagDecision.enabled)
        assertEquals(0, missingTrackTagDecision.gainMb)
    }

    @Test
    fun `invalid metadata is safely rejected without crashing or inventing values`() {
        assertNull(ReplayGainHelper.parseGainDb(null))
        assertNull(ReplayGainHelper.parseGainDb(""))
        assertNull(ReplayGainHelper.parseGainDb("NaN dB"))
        assertNull(ReplayGainHelper.parseGainDb("Infinity"))
        assertNull(ReplayGainHelper.parseGainDb("not a number"))
        assertNull(ReplayGainHelper.parseGainDb("+120.0 dB"))
        assertNull(ReplayGainHelper.parseGainDb("-95.0 dB"))

        assertNull(ReplayGainHelper.parsePeak(null))
        assertNull(ReplayGainHelper.parsePeak("0.0"))
        assertNull(ReplayGainHelper.parsePeak("-0.5"))
        assertNull(ReplayGainHelper.parsePeak("NaN"))
        assertNull(ReplayGainHelper.parsePeak("25.0"))

        assertNull(ReplayGainHelper.parseR128GainDb("invalid"))
        assertNull(ReplayGainHelper.parseRva2Frame(byteArrayOf(0x01, 0x02)))

        val parsed = ReplayGainHelper.parseFromTagMap(
            mapOf(
                "REPLAYGAIN_TRACK_GAIN" to "garbage",
                "REPLAYGAIN_TRACK_PEAK" to "-1.0",
            ),
        )
        assertNull(parsed)

        // Valid gain with invalid peak still applies gain safely (ignores invalid peak)
        val validGainInvalidPeak = ReplayGainHelper.parseFromTagMap(
            mapOf(
                "REPLAYGAIN_TRACK_GAIN" to "+3.0 dB",
                "REPLAYGAIN_TRACK_PEAK" to "0.0",
            ),
        )
        assertNotNull(validGainInvalidPeak)
        assertEquals(3.0, validGainInvalidPeak!!.trackGainDb!!, 1e-6)
        assertNull(validGainInvalidPeak.trackPeak)
    }

    @Test
    fun `peak protection prevents clipping for positive gains and over-full-scale peaks`() {
        // +6.0 dB gain with 0.70794578 (-3 dBFS) peak -> clamped to +3.0 dB (300 mB) so peak <= 1.0
        val rgPos = ReplayGainHelper.ReplayGainMetadata(trackGainDb = 6.0, trackPeak = 0.70794578)
        val limitedPos = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = rgPos,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertTrue(limitedPos.enabled)
        assertTrue(limitedPos.peakProtected)
        assertEquals(300, limitedPos.gainMb)
        assertTrue(0.70794578 * 10.0.pow(limitedPos.gainMb / 2000.0) <= 1.001)

        // Inter-sample peak > 1.0 (1.25) with +1.0 dB tag -> attenuated to ~ -1.94 dB (-194 mB)
        val rgOverPeak = ReplayGainHelper.ReplayGainMetadata(trackGainDb = 1.0, trackPeak = 1.25)
        val limitedOver = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = rgOverPeak,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertTrue(limitedOver.peakProtected)
        assertEquals(-194, limitedOver.gainMb)

        // Missing peak safely caps extreme positive boost at +6.0 dB (600 mB)
        val rgNoPeak = ReplayGainHelper.ReplayGainMetadata(trackGainDb = 10.0, trackPeak = null)
        val noPeakDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = rgNoPeak,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertFalse(noPeakDecision.peakProtected)
        assertEquals(600, noPeakDecision.gainMb)
    }

    @Test
    fun `positive and negative ReplayGain gains scale PCM accurately`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))

        // Negative ReplayGain (-6.02 dB -> ~0.5x)
        val negDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = ReplayGainHelper.ReplayGainMetadata(trackGainDb = -6.02, trackPeak = 0.99),
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertEquals(-602, negDecision.gainMb)
        processor.setTargetGain(negDecision.gainMb)
        processor.enabled = negDecision.enabled

        val inBufNeg = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4) { inBufNeg.putShort(20000) }
        inBufNeg.flip()
        processor.queueInput(inBufNeg)
        val outNeg = processor.output.order(ByteOrder.LITTLE_ENDIAN).getShort().toInt()
        assertTrue("Expected ~10000 after -6.02 dB gain, got $outNeg", outNeg in 9950..10050)

        // Positive ReplayGain (+3.5 dB with safe peak 0.4 -> unclipped)
        val posDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = ReplayGainHelper.ReplayGainMetadata(trackGainDb = 3.5, trackPeak = 0.4),
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertEquals(350, posDecision.gainMb)
        assertFalse(posDecision.peakProtected)

        val procPos = VolumeNormalizationAudioProcessor()
        procPos.configure(AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT))
        procPos.setTargetGain(posDecision.gainMb)
        procPos.enabled = true
        val inBufPos = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        inBufPos.putShort(10000)
        inBufPos.putShort((-10000).toShort())
        inBufPos.flip()
        procPos.queueInput(inBufPos)
        val outPos = procPos.output.order(ByteOrder.LITTLE_ENDIAN).getShort().toInt()
        // 10000 * 10^(3.5/20) = 14962
        assertTrue("Expected ~14962 after +3.5 dB gain, got $outPos", outPos in 14900..15050)
    }

    @Test
    fun `OFF mode is completely transparent and preserves existing Volume Normalization`() {
        val rg = ReplayGainHelper.ReplayGainMetadata(trackGainDb = -9.0, trackPeak = 0.99, albumGainDb = -8.0)

        // OFF mode + Volume Normalization disabled -> completely disabled
        val offPlain = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.OFF,
            replayGainMetadata = rg,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = -8.0,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertFalse(offPlain.enabled)
        assertEquals(0, offPlain.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.NONE, offPlain.source)

        // OFF mode + Volume Normalization enabled -> ignores ReplayGain and computes -14 - (-10) = -4 dB (-400 mB)
        val offWithVolNorm = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.OFF,
            replayGainMetadata = rg,
            volumeNormalizationEnabled = true,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = -10.0,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertTrue(offWithVolNorm.enabled)
        assertEquals(-400, offWithVolNorm.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.VOLUME_NORMALIZATION, offWithVolNorm.source)
    }

    @Test
    fun `TRACK and ALBUM modes select appropriate gains and ALBUM falls back safely to track gain`() {
        val both = ReplayGainHelper.ReplayGainMetadata(
            trackGainDb = -7.0,
            trackPeak = 0.95,
            albumGainDb = -4.2,
            albumPeak = 0.99,
        )
        val trackDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = both,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertEquals(-700, trackDecision.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.REPLAYGAIN_TRACK, trackDecision.source)

        val albumDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.ALBUM,
            replayGainMetadata = both,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertEquals(-420, albumDecision.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.REPLAYGAIN_ALBUM, albumDecision.source)

        // Album mode with single track carrying only REPLAYGAIN_TRACK_GAIN falls back cleanly
        val trackOnly = ReplayGainHelper.ReplayGainMetadata(trackGainDb = -3.4, trackPeak = 0.9)
        val albumFallback = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.ALBUM,
            replayGainMetadata = trackOnly,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertEquals(-340, albumFallback.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.REPLAYGAIN_TRACK, albumFallback.source)
    }

    @Test
    fun `Volume Normalization never double-normalizes when ReplayGain is active and acts as fallback when missing`() {
        val rg = ReplayGainHelper.ReplayGainMetadata(trackGainDb = -5.5, trackPeak = 0.92)

        // Both ReplayGain (TRACK) and Volume Normalization enabled, with both ReplayGain & loudnessDb present
        // Must apply ONLY ReplayGain (-550 mB), NOT stack -550 + (-600) = -1150 mB
        val replayGainWins = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = rg,
            volumeNormalizationEnabled = true,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = -8.0, // Volume Normalization alone would give -600 mB
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertTrue(replayGainWins.enabled)
        assertEquals(-550, replayGainWins.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.REPLAYGAIN_TRACK, replayGainWins.source)

        // When ReplayGain is enabled but metadata is absent (e.g. YouTube stream), fall back to Volume Normalization
        val fallbackToVolumeNorm = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = null,
            volumeNormalizationEnabled = true,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = -8.0,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        assertTrue(fallbackToVolumeNorm.enabled)
        assertEquals(-600, fallbackToVolumeNorm.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.VOLUME_NORMALIZATION, fallbackToVolumeNorm.source)
    }

    @Test
    fun `ReplayGain integrates cleanly with Smart Volume Booster, EQ, Crossfeed, and Silence Detector`() {
        val eqService = EqualizerService()
        val booster = SmartVolumeBooster()
        val crossfeedManager = CrossfeedManager()

        val rgDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = ReplayGainHelper.ReplayGainMetadata(trackGainDb = -6.0, trackPeak = 0.98),
            volumeNormalizationEnabled = true,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )

        val norm = VolumeNormalizationAudioProcessor().apply {
            setTargetGain(rgDecision.gainMb)
            enabled = rgDecision.enabled
        }
        val eq = CustomEqualizerAudioProcessor()
        val silence = SilenceDetectorAudioProcessor {}
        val crossfeed = CrossfeedAudioProcessor()
        val boosterProc = SmartVolumeBoosterAudioProcessor()

        eqService.addAudioProcessor(eq)
        eqService.applyProfile(
            SavedEQProfile(
                id = "test_eq",
                name = "Test",
                deviceModel = "Test",
                bands = listOf(ParametricEQBand(1000.0, 2.0, 1.41, FilterType.PK, true)),
                preamp = -1.0,
            ),
        )
        crossfeedManager.addAudioProcessor(crossfeed)
        crossfeedManager.setMode(CrossfeedMode.LOW)
        booster.addAudioProcessor(boosterProc)
        booster.setConfig(enabled = true, level = VolumeBoosterLevel.BALANCED)

        val pipeline = AudioProcessingPipeline(
            ImmutableList.of(norm, eq, silence, crossfeed, boosterProc),
        )
        val format = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        pipeline.configure(format)
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)

        pipeline.queueInput(sine16(440.0, amplitude = 0.6))
        val out = pipeline.output.order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(out.remaining() > 0)

        var maxAbs = 0
        while (out.hasRemaining()) {
            val s = abs(out.short.toInt())
            if (s > maxAbs) maxAbs = s
        }
        assertTrue("Expected audible non-clipped output, maxAbs=$maxAbs", maxAbs in 100..32767)

        pipeline.reset()
        eqService.removeAudioProcessor(eq)
        crossfeedManager.removeAudioProcessor(crossfeed)
        booster.removeAudioProcessor(boosterProc)
    }

    @Test
    fun `crossfade primary and secondary players maintain independent ReplayGain settings across swap`() {
        val primaryDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = ReplayGainHelper.ReplayGainMetadata(trackGainDb = -8.0, trackPeak = 0.99),
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        val secondaryDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = ReplayGainHelper.ReplayGainMetadata(trackGainDb = 2.5, trackPeak = 0.55),
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )

        val primaryNorm = VolumeNormalizationAudioProcessor().apply {
            setTargetGain(primaryDecision.gainMb)
            enabled = primaryDecision.enabled
        }
        val secondaryNorm = VolumeNormalizationAudioProcessor().apply {
            setTargetGain(secondaryDecision.gainMb)
            enabled = secondaryDecision.enabled
        }

        val format = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        val primaryPipeline = AudioProcessingPipeline(ImmutableList.of(primaryNorm))
        val secondaryPipeline = AudioProcessingPipeline(ImmutableList.of(secondaryNorm))
        primaryPipeline.configure(format)
        secondaryPipeline.configure(format)
        primaryPipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        secondaryPipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)

        primaryPipeline.queueInput(sine16(440.0, amplitude = 0.5))
        secondaryPipeline.queueInput(sine16(660.0, amplitude = 0.5))

        assertTrue(primaryPipeline.output.remaining() > 0)
        assertTrue(secondaryPipeline.output.remaining() > 0)
        assertEquals(10.0.pow(-800 / 2000.0), primaryNorm.currentAppliedGain(), 1e-4)
        assertEquals(10.0.pow(250 / 2000.0), secondaryNorm.currentAppliedGain(), 1e-4)

        // Outgoing primary released after fade; incoming secondary keeps its ReplayGain setting
        primaryPipeline.reset()
        assertTrue(secondaryNorm.enabled)
        assertEquals(10.0.pow(250 / 2000.0), secondaryNorm.currentAppliedGain(), 1e-4)
        secondaryPipeline.reset()
    }

    @Test
    fun `playback error invalidation and recovery cleanly resets and restores ReplayGain state`() {
        val processor = VolumeNormalizationAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.setTargetGain(-700)
        processor.enabled = true

        // Simulate error/cache invalidation where recovered stream has missing ReplayGain metadata
        val recoveryNoMetadata = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = null,
            volumeNormalizationEnabled = false,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = null,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        processor.setTargetGain(recoveryNoMetadata.gainMb)
        processor.enabled = recoveryNoMetadata.enabled
        assertFalse(processor.enabled)

        // Simulate reset + reconfiguration when stream recovers with valid ReplayGain tags
        @Suppress("DEPRECATION")
        processor.reset()
        processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT))
        val recoveredTags = ReplayGainHelper.extractFromTracks(
            audioTracksWithMetadata(
                Metadata(
                    VorbisComment("REPLAYGAIN_TRACK_GAIN", "-3.25 dB"),
                    VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.91"),
                ),
            ),
        )
        val recoveredDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = ReplayGainMode.TRACK,
            replayGainMetadata = recoveredTags,
            volumeNormalizationEnabled = true,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = -8.0,
            formatLoudnessDb = null,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 300,
        )
        processor.setTargetGain(recoveredDecision.gainMb)
        processor.enabled = recoveredDecision.enabled

        assertTrue(processor.enabled)
        assertEquals(-325, recoveredDecision.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.REPLAYGAIN_TRACK, recoveredDecision.source)
    }

    private fun audioTracksWithMetadata(metadata: Metadata): Tracks {
        val format = Format.Builder()
            .setSampleMimeType("audio/flac")
            .setChannelCount(2)
            .setSampleRate(44100)
            .setMetadata(metadata)
            .build()
        val group = TrackGroup("rg_group", format)
        val trackGroupInfo = Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
        return Tracks(ImmutableList.of(trackGroupInfo))
    }

    private fun sine16(freqHz: Double, amplitude: Double = 0.25): ByteBuffer {
        val frames = 512
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (amplitude * sin(2.0 * PI * freqHz * i / 44100.0) * 32767.0).toInt().toShort()
            buf.putShort(s)
            buf.putShort(s)
        }
        buf.flip()
        return buf
    }
}
