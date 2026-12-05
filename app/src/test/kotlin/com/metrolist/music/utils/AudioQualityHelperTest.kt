package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioQualityHelperTest {

    @Test
    fun `PCM WAV 16-bit is classified as Lossless`() {
        val info = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_1",
            formatMimeType = "audio/wav",
            formatCodec = "pcm_s16le",
            formatBitrate = 0,
            formatSampleRate = 44100,
            formatEntityId = "local_audio_1",
        )

        assertEquals(AudioQualityCategory.LOSSLESS, info.category)
        assertTrue(info.isLosslessSource)
        assertEquals("WAV 16-bit 44.1 kHz", info.sourceFormatLabel)
    }

    @Test
    fun `PCM WAV 24-bit is classified as Hi-Res Lossless even at 44_1kHz`() {
        val info = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_2",
            formatMimeType = "audio/wav",
            formatCodec = "pcm_s24le",
            formatBitrate = 0,
            formatSampleRate = 44100,
            formatEntityId = "local_audio_2",
        )

        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, info.category)
        assertTrue(info.isLosslessSource)
        assertEquals("WAV 24-bit 44.1 kHz", info.sourceFormatLabel)
    }

    @Test
    fun `compressed WAV codecs ADPCM GSM G711 A-law and mu-law are not classified as lossless`() {
        val compressedCodecs = listOf("adpcm_ms", "ima_adpcm", "gsm", "g711", "g.711", "pcm_alaw", "pcm_mulaw", "pcm_ulaw", "u-law", "μ-law", "a-law")
        compressedCodecs.forEach { codec ->
            val info = AudioQualityHelper.classifySourceAudioForTrack(
                trackMediaId = "local_audio_wav",
                formatMimeType = "audio/wav",
                formatCodec = codec,
                formatBitrate = 0,
                formatSampleRate = 8000,
                formatEntityId = "local_audio_wav",
            )
            assertFalse("Codec $codec must not be lossless", info.isLosslessSource)
            assertEquals("Codec $codec must be UNKNOWN", AudioQualityCategory.UNKNOWN, info.category)
        }
    }

    @Test
    fun `FLAC 16-bit and 24-bit are classified accurately with DSP indicator`() {
        val flac16 = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_10",
            formatMimeType = "audio/flac",
            formatCodec = "flac16",
            formatBitrate = 0,
            formatSampleRate = 44100,
            formatEntityId = "local_audio_10",
            isEqActive = false,
            isNormalizationActive = false,
        )
        assertEquals(AudioQualityCategory.LOSSLESS, flac16.category)
        assertEquals("FLAC 16-bit 44.1 kHz", flac16.summaryBadgeText)

        val flac24WithDsp = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_11",
            formatMimeType = "audio/flac",
            formatCodec = "flac24",
            formatBitrate = 0,
            formatSampleRate = 96000,
            formatEntityId = "local_audio_11",
            isEqActive = true,
            isNormalizationActive = false,
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, flac24WithDsp.category)
        assertTrue(flac24WithDsp.isProcessingActive)
        assertEquals("FLAC 24-bit 96.0 kHz (DSP)", flac24WithDsp.summaryBadgeText)
    }

    @Test
    fun `ALAC 16-bit and 24-bit in MP4 container are classified as lossless and Hi-Res Lossless`() {
        val alac16 = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_20",
            formatMimeType = "audio/mp4",
            formatCodec = "alac16",
            formatBitrate = 0,
            formatSampleRate = 44100,
            formatEntityId = "local_audio_20",
        )
        assertEquals(AudioQualityCategory.LOSSLESS, alac16.category)
        assertTrue(alac16.isLosslessSource)
        assertEquals("ALAC 16-bit 44.1 kHz", alac16.sourceFormatLabel)

        val alac24 = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_21",
            formatMimeType = "audio/mp4",
            formatCodec = "alac24",
            formatBitrate = 0,
            formatSampleRate = 48000,
            formatEntityId = "local_audio_21",
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, alac24.category)
        assertTrue(alac24.isLosslessSource)
        assertEquals("ALAC 24-bit 48.0 kHz", alac24.sourceFormatLabel)
    }

    @Test
    fun `existing Opus AAC and MP3 lossy classifications remain unchanged`() {
        val opusHq = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "yt_1",
            formatMimeType = "audio/webm",
            formatCodec = "opus",
            formatBitrate = 160000,
            formatSampleRate = 48000,
            formatEntityId = "yt_1",
        )
        assertEquals(AudioQualityCategory.HIGH_QUALITY, opusHq.category)
        assertFalse(opusHq.isLosslessSource)
        assertEquals("Opus 160 kbps", opusHq.summaryBadgeText)

        val aacHq = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "yt_2",
            formatMimeType = "audio/mp4",
            formatCodec = "mp4a.40.2",
            formatBitrate = 256000,
            formatSampleRate = 44100,
            formatEntityId = "yt_2",
        )
        // mp4a codec in audio/mp4 mimeType: let's verify AAC classification via mimeType audio/mp4a
        val aacByMime = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "yt_2b",
            formatMimeType = "audio/mp4a",
            formatCodec = "mp4a.40.2",
            formatBitrate = 256000,
            formatSampleRate = 44100,
            formatEntityId = "yt_2b",
        )
        assertEquals(AudioQualityCategory.HIGH_QUALITY, aacByMime.category)
        assertFalse(aacByMime.isLosslessSource)
        assertFalse(aacHq.isLosslessSource)

        val mp3Std = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_30",
            formatMimeType = "audio/mpeg",
            formatCodec = "mp3",
            formatBitrate = 128000,
            formatSampleRate = 44100,
            formatEntityId = "local_audio_30",
        )
        assertEquals(AudioQualityCategory.STANDARD, mp3Std.category)
        assertFalse(mp3Std.isLosslessSource)
    }

    @Test
    fun `missing bit depth does not invent metadata`() {
        val flacNoBits = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_40",
            formatMimeType = "audio/flac",
            formatCodec = "flac",
            formatBitrate = 0,
            formatSampleRate = 44100,
            formatEntityId = "local_audio_40",
        )

        assertEquals(AudioQualityCategory.LOSSLESS, flacNoBits.category)
        assertFalse(flacNoBits.sourceFormatLabel.contains("-bit"))
        assertEquals("FLAC 44.1 kHz", flacNoBits.sourceFormatLabel)
    }

    @Test
    fun `AIFF container is not classified as playable lossless`() {
        val aiffInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_50",
            formatMimeType = "audio/aiff",
            formatCodec = "pcm_s16be",
            formatBitrate = 1_411_200,
            formatSampleRate = 44100,
            formatEntityId = "local_audio_50",
            bitsPerSample = 16,
        )

        assertEquals(AudioQualityCategory.UNKNOWN, aiffInfo.category)
        assertFalse(aiffInfo.isLosslessSource)
    }

    @Test
    fun `evaluateAudioPipeline never claims bit-perfect and distinguishes DSP vs bypass vs offload`() {
        val withDsp = AudioQualityHelper.evaluateAudioPipeline(
            directBypassEnabled = false,
            eqActive = true,
            replayGainActive = true,
            crossfeedActive = true,
            offloadEnabled = true,
        )
        assertTrue(withDsp.isAnyDspActive)
        assertFalse(withDsp.isOffloadActive)
        assertFalse(withDsp.isBitPerfectVerified)
        assertTrue(withDsp.summaryText.contains("EQ"))
        assertTrue(withDsp.summaryText.contains("ReplayGain"))
        assertTrue(withDsp.summaryText.contains("Crossfeed"))
        assertTrue(withDsp.summaryText.contains("not bit-perfect"))

        val withDirectBypass = AudioQualityHelper.evaluateAudioPipeline(
            directBypassEnabled = true,
            eqActive = true,
            autoEqActive = true,
            normalizationActive = true,
            replayGainActive = true,
            smartVolumeBoosterActive = true,
            crossfeedActive = true,
            skipSilenceActive = true,
            crossfadeActive = false,
            offloadEnabled = false,
        )
        assertFalse(withDirectBypass.isAnyDspActive)
        assertTrue(withDirectBypass.isDirectBypassEnabled)
        assertFalse(withDirectBypass.isBitPerfectVerified)
        assertTrue(withDirectBypass.summaryText.contains("App DSP bypassed"))
        assertTrue(withDirectBypass.summaryText.contains("bit-perfect not verified"))

        val bypassWithCrossfadeAndSpeed = AudioQualityHelper.evaluateAudioPipeline(
            directBypassEnabled = true,
            crossfadeActive = true,
            playbackSpeed = 1.25f,
            offloadEnabled = true,
        )
        assertTrue(bypassWithCrossfadeAndSpeed.isAnyDspActive)
        assertFalse(bypassWithCrossfadeAndSpeed.isOffloadActive)
        assertFalse(bypassWithCrossfadeAndSpeed.isBitPerfectVerified)
        assertTrue(bypassWithCrossfadeAndSpeed.activeDspNames.contains("Crossfade"))
        assertTrue(bypassWithCrossfadeAndSpeed.activeDspNames.contains("Speed/Pitch"))

        val bypassWithOffload = AudioQualityHelper.evaluateAudioPipeline(
            directBypassEnabled = true,
            offloadEnabled = true,
        )
        assertFalse(bypassWithOffload.isAnyDspActive)
        assertTrue(bypassWithOffload.isOffloadActive)
        assertFalse(bypassWithOffload.isBitPerfectVerified)
    }

    @Test
    fun `evaluateOffloadEligibility gates offload consistently for all DSP features and playback params`() {
        val cleanOffload = AudioQualityHelper.evaluateOffloadEligibility(offloadRequested = true)
        assertTrue(cleanOffload.isAllowed)
        assertTrue(cleanOffload.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.NONE, cleanOffload.blockReason)

        val eqBlocked = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            eqActive = true,
        )
        assertFalse(eqBlocked.isAllowed)
        assertFalse(eqBlocked.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.EQUALIZER, eqBlocked.blockReason)

        val normBlocked = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            normalizationActive = true,
        )
        assertFalse(normBlocked.isAllowed)
        assertFalse(normBlocked.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.NORMALIZATION, normBlocked.blockReason)

        val skipSilenceBlocked = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            skipSilenceActive = true,
        )
        assertFalse(skipSilenceBlocked.isAllowed)
        assertFalse(skipSilenceBlocked.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.SKIP_SILENCE, skipSilenceBlocked.blockReason)

        val speedBlocked = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            playbackSpeed = 1.25f,
        )
        assertFalse(speedBlocked.isAllowed)
        assertFalse(speedBlocked.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.SPEED_OR_PITCH, speedBlocked.blockReason)

        val pitchBlocked = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            playbackPitch = 0.85f,
        )
        assertFalse(pitchBlocked.isAllowed)
        assertFalse(pitchBlocked.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.SPEED_OR_PITCH, pitchBlocked.blockReason)

        val crossfadeBlocked = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            crossfadeEnabled = true,
        )
        assertFalse(crossfadeBlocked.isAllowed)
        assertEquals(OffloadBlockReason.CROSSFADE, crossfadeBlocked.blockReason)

        // Direct bypass overrides app DSP blockers, but NOT crossfade or speed/pitch
        val bypassAllowsOffloadOverAppDsp = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            directBypassEnabled = true,
            eqActive = true,
            autoEqActive = true,
            normalizationActive = true,
            replayGainActive = true,
            smartVolumeBoosterActive = true,
            crossfeedActive = true,
            skipSilenceActive = true,
        )
        assertTrue(bypassAllowsOffloadOverAppDsp.isAllowed)
        assertTrue(bypassAllowsOffloadOverAppDsp.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.NONE, bypassAllowsOffloadOverAppDsp.blockReason)

        val bypassStillBlockedBySpeed = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            directBypassEnabled = true,
            playbackSpeed = 1.1f,
        )
        assertFalse(bypassStillBlockedBySpeed.isAllowed)
        assertFalse(bypassStillBlockedBySpeed.effectiveOffloadEnabled)
        assertEquals(OffloadBlockReason.SPEED_OR_PITCH, bypassStillBlockedBySpeed.blockReason)

        val bypassStillBlockedByCrossfade = AudioQualityHelper.evaluateOffloadEligibility(
            offloadRequested = true,
            directBypassEnabled = true,
            crossfadeEnabled = true,
        )
        assertFalse(bypassStillBlockedByCrossfade.isAllowed)
        assertEquals(OffloadBlockReason.CROSSFADE, bypassStillBlockedByCrossfade.blockReason)

        // Pipeline status matches offload eligibility when EQ / Normalization / Skip Silence are active
        assertFalse(
            AudioQualityHelper.evaluateAudioPipeline(
                eqActive = true,
                offloadEnabled = true,
            ).isOffloadActive,
        )
        assertFalse(
            AudioQualityHelper.evaluateAudioPipeline(
                normalizationActive = true,
                offloadEnabled = true,
            ).isOffloadActive,
        )
        assertFalse(
            AudioQualityHelper.evaluateAudioPipeline(
                skipSilenceActive = true,
                offloadEnabled = true,
            ).isOffloadActive,
        )
    }
}
