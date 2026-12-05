package com.metrolist.music.ui.utils

import com.metrolist.innertube.models.MediaInfo
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.utils.AudioContainerHeaderParser
import com.metrolist.music.utils.AudioDeviceHelper
import com.metrolist.music.utils.AudioOutputDeviceInfo
import com.metrolist.music.utils.AudioQualityCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowMediaInfoTest {

    @Test
    fun `local tracks are detected and render without YouTube MediaInfo`() {
        val localFormat = FormatEntity(
            id = "local_audio_101",
            itag = 0,
            mimeType = "audio/flac",
            codecs = "flac24",
            bitrate = 0,
            sampleRate = 96000,
            contentLength = 42_000_000L,
            loudnessDb = null,
            playbackUrl = "content://media/external/audio/media/101",
        )
        val localSong = Song(
            song = SongEntity(
                id = "local_audio_101",
                title = "Lossless Master",
                duration = 240,
                albumName = "Studio Masters",
                isLocal = true,
            ),
            artists = emptyList(),
            format = localFormat,
        )

        val isLocal = isLocalMediaTrack(
            videoId = "local_audio_101",
            song = localSong,
            format = localFormat,
        )
        assertTrue(isLocal)
        assertTrue(shouldShowMediaInfoContent(isLocalTrack = isLocal, youTubeInfo = null))

        val parsedHeader = AudioContainerHeaderParser.ParsedHeaderMetadata(
            formatName = "FLAC",
            sampleRate = 96000,
            bitsPerSample = 24,
            channels = 2,
            isLossless = true,
        )
        val quality = resolveEffectiveQualityInfo(
            trackId = "local_audio_101",
            format = localFormat,
            parsedHeader = parsedHeader,
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, quality.category)

        val rows = buildLocalMediaInfoRows(
            format = localFormat,
            parsedHeader = parsedHeader,
            qualityInfo = quality,
            mimeTypeLabel = "MIME type",
            codecsLabel = "Codecs",
            sampleRateLabel = "Sample rate",
            bitrateLabel = "Bitrate",
            volumeLabel = "Volume",
            fileSizeLabel = "File size",
            volumePercent = 100,
            formattedFileSize = "42 MB",
            notApplicableLabel = "N/A",
        )

        val rowMap = rows.associate { it.label to it.value }
        assertEquals("Hi-Res Lossless", rowMap["Audio Quality"])
        assertEquals("FLAC", rowMap["Container / Format"])
        assertEquals("96000 Hz", rowMap["Sample rate"])
        assertEquals("24-bit", rowMap["Source Bit Depth"])
        assertEquals("2 (Stereo)", rowMap["Channels"])
        assertFalse(rowMap.containsKey("Bitrate")) // 0 Kbps omitted for local files
    }

    @Test
    fun `streaming MediaInfo behavior remains unchanged and still waits for YouTube info`() {
        val streamFormat = FormatEntity(
            id = "dQw4w9WgXcQ",
            itag = 251,
            mimeType = "audio/webm",
            codecs = "opus",
            bitrate = 160000,
            sampleRate = 48000,
            contentLength = 3_500_000L,
            loudnessDb = -5.0,
            playbackUrl = "https://example.com/playback",
        )
        val streamSong = Song(
            song = SongEntity(
                id = "dQw4w9WgXcQ",
                title = "Streaming Track",
                duration = 212,
                isLocal = false,
            ),
            artists = emptyList(),
            format = streamFormat,
        )

        val isLocal = isLocalMediaTrack(
            videoId = "dQw4w9WgXcQ",
            song = streamSong,
            format = streamFormat,
        )
        assertFalse(isLocal)
        assertFalse(shouldShowMediaInfoContent(isLocalTrack = false, youTubeInfo = null))

        val ytInfo = MediaInfo(
            videoId = "dQw4w9WgXcQ",
            title = "Streaming Track",
            author = "Artist",
            viewCount = 1000,
            like = 100,
            dislike = 0,
            description = "Desc",
        )
        assertTrue(shouldShowMediaInfoContent(isLocalTrack = false, youTubeInfo = ytInfo))
    }

    @Test
    fun `local MediaInfo upgrades WAV classification when parsed header confirms lossless PCM`() {
        val legacyWavFormat = FormatEntity(
            id = "local_audio_303",
            itag = 0,
            mimeType = "audio/wav",
            codecs = "WAV",
            bitrate = 0,
            sampleRate = 48000,
            contentLength = 12_000_000L,
            loudnessDb = null,
            playbackUrl = "content://media/external/audio/media/303",
        )
        val parsedWavHeader = AudioContainerHeaderParser.ParsedHeaderMetadata(
            formatName = "WAV",
            sampleRate = 48000,
            bitsPerSample = 24,
            channels = 2,
            isLossless = true,
        )

        val quality = resolveEffectiveQualityInfo(
            trackId = "local_audio_303",
            format = legacyWavFormat,
            parsedHeader = parsedWavHeader,
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, quality.category)
        assertTrue(quality.isLosslessSource)
    }

    @Test
    fun `local MediaInfo handles missing or unsupported header metadata without inventing values`() {
        val unknownLocalFormat = FormatEntity(
            id = "local_audio_202",
            itag = 0,
            mimeType = "audio/ogg",
            codecs = "audio/ogg",
            bitrate = 0,
            sampleRate = null,
            contentLength = 1_200_000L,
            loudnessDb = null,
            playbackUrl = "content://media/external/audio/media/202",
        )

        val quality = resolveEffectiveQualityInfo(
            trackId = "local_audio_202",
            format = unknownLocalFormat,
            parsedHeader = null,
        )
        assertEquals(AudioQualityCategory.UNKNOWN, quality.category)

        val rows = buildLocalMediaInfoRows(
            format = unknownLocalFormat,
            parsedHeader = null,
            qualityInfo = quality,
            mimeTypeLabel = "MIME type",
            codecsLabel = "Codecs",
            sampleRateLabel = "Sample rate",
            bitrateLabel = "Bitrate",
            volumeLabel = "Volume",
            fileSizeLabel = "File size",
            volumePercent = null,
            formattedFileSize = "1.2 MB",
            notApplicableLabel = "N/A",
        )

        val rowMap = rows.associate { it.label to it.value }
        assertEquals("N/A", rowMap["Sample rate"])
        assertFalse(rowMap.containsKey("Source Bit Depth"))
        assertFalse(rowMap.containsKey("Channels"))
        assertNull(formatChannelCountLabel(null))
        assertNull(formatChannelCountLabel(0))
        assertEquals("1 (Mono)", formatChannelCountLabel(1))
        assertEquals("6 ch", formatChannelCountLabel(6))
    }

    @Test
    fun `formatOutputDeviceDescription formats confirmed device vs unavailable cleanly`() {
        val unavailable = AudioDeviceHelper.unavailableOutputDeviceInfo()
        assertEquals("Output route unavailable", formatOutputDeviceDescription(unavailable))

        val confirmedUsb = AudioOutputDeviceInfo(
            deviceName = "FiiO KA3",
            deviceTypeLabel = "USB DAC / Audio Device",
            isUsbDac = true,
            isBluetooth = false,
            isRouteConfirmed = true,
            supportedSampleRatesLabel = "48.0 kHz, 96.0 kHz",
            supportedChannelCountsLabel = "2 ch",
        )
        assertEquals("FiiO KA3 (USB DAC / Audio Device)", formatOutputDeviceDescription(confirmedUsb))

        val sameLabel = AudioOutputDeviceInfo(
            deviceName = "Built-in Speaker",
            deviceTypeLabel = "Built-in Speaker",
            isUsbDac = false,
            isBluetooth = false,
            isRouteConfirmed = true,
            supportedSampleRatesLabel = "48.0 kHz",
            supportedChannelCountsLabel = "2 ch",
        )
        assertEquals("Built-in Speaker", formatOutputDeviceDescription(sameLabel))
    }
}
