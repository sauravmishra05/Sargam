/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.db.entities.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class LocalAudioRoomSyncTest {

    @Test
    fun `generateLocalId correctly formats local audio ID`() {
        assertEquals("local_audio_12345", LocalAudioRoomSync.generateLocalId(12345L))
        assertEquals("local_audio_0", LocalAudioRoomSync.generateLocalId(0L))
    }

    @Test
    fun `mapToSongEntity sets isLocal true and populates inLibrary for new song`() {
        val item = LocalAudioItem(
            mediaStoreId = 100L,
            title = "Symphony No 5",
            artist = "Beethoven",
            album = "Classics",
            durationMs = 300000L,
            sizeBytes = 15000000L,
            mimeType = "audio/flac",
            dateModified = 1700000000L,
            contentUriString = "content://media/external/audio/media/100"
        )

        val song = LocalAudioRoomSync.mapToSongEntity(item, existingSong = null)

        assertEquals("local_audio_100", song.id)
        assertEquals("Symphony No 5", song.title)
        assertEquals(300, song.duration)
        assertEquals("Classics", song.albumName)
        assertTrue(song.isLocal)
        assertNotNull(song.inLibrary)
        assertFalse(song.liked)
        assertEquals(0L, song.totalPlayTime)
    }

    @Test
    fun `mapToSongEntity preserves existing user state fields during rescan`() {
        val item = LocalAudioItem(
            mediaStoreId = 200L,
            title = "Rescanned Song",
            artist = "Artist",
            album = "Album",
            durationMs = 200000L,
            sizeBytes = 10000000L,
            mimeType = "audio/flac",
            dateModified = 1700000000L,
            contentUriString = "content://media/external/audio/media/200"
        )

        val originalInLibrary = LocalDateTime.of(2025, 5, 10, 14, 30)
        val originalLikedDate = LocalDateTime.of(2025, 6, 1, 10, 0)

        val existingSong = SongEntity(
            id = "local_audio_200",
            title = "Old Title",
            duration = 190,
            liked = true,
            likedDate = originalLikedDate,
            inLibrary = originalInLibrary,
            totalPlayTime = 450000L,
            playbackPosition = 12000L,
            lyricsOffset = 150,
            romanizeLyrics = false,
            isLocal = true
        )

        val updatedSong = LocalAudioRoomSync.mapToSongEntity(item, existingSong = existingSong)

        // Metadata updated from scanner
        assertEquals("Rescanned Song", updatedSong.title)
        assertEquals(200, updatedSong.duration)

        // User state fields strictly preserved from existing database record
        assertTrue(updatedSong.liked)
        assertEquals(originalLikedDate, updatedSong.likedDate)
        assertEquals(originalInLibrary, updatedSong.inLibrary)
        assertEquals(450000L, updatedSong.totalPlayTime)
        assertEquals(12000L, updatedSong.playbackPosition)
        assertEquals(150, updatedSong.lyricsOffset)
        assertFalse(updatedSong.romanizeLyrics)
    }

    @Test
    fun `mapToFormatEntity correctly maps content URI and format metadata`() {
        val item = LocalAudioItem(
            mediaStoreId = 300L,
            title = "ALAC Track",
            artist = "Artist",
            album = "Album",
            durationMs = 210000L,
            sizeBytes = 22000000L,
            mimeType = "audio/mp4",
            dateModified = 1700000000L,
            contentUriString = "content://media/external/audio/media/300",
            sampleRate = 96000,
            bitsPerSample = 24,
            formatName = "ALAC",
            isLossless = true
        )

        val format = LocalAudioRoomSync.mapToFormatEntity(item)

        assertEquals("local_audio_300", format.id)
        @Suppress("DEPRECATION")
        assertEquals("content://media/external/audio/media/300", format.playbackUrl)
        assertEquals("audio/mp4", format.mimeType)
        assertEquals("alac24", format.codecs)
        assertEquals(Integer.valueOf(96000), format.sampleRate)
        assertEquals(22000000L, format.contentLength)
        assertEquals(0, format.itag)
        assertNull(format.loudnessDb)
    }

    @Test
    fun `mapToFormatEntity preserves lossless PCM WAV FLAC ALAC bit depth and never mislabels unconfirmed WAV`() {
        val flac24Item = LocalAudioItem(
            mediaStoreId = 400L, title = "FLAC 24", artist = "A", album = "B",
            durationMs = 100000L, sizeBytes = 5000000L, mimeType = "audio/flac",
            dateModified = 1000L, contentUriString = "content://400",
            sampleRate = 96000, bitsPerSample = 24, formatName = "FLAC", isLossless = true
        )
        val wav16Item = LocalAudioItem(
            mediaStoreId = 500L, title = "WAV 16", artist = "A", album = "B",
            durationMs = 100000L, sizeBytes = 5000000L, mimeType = "audio/wav",
            dateModified = 1000L, contentUriString = "content://500",
            sampleRate = 44100, bitsPerSample = 16, formatName = "WAV", isLossless = true
        )
        val wav24Item = LocalAudioItem(
            mediaStoreId = 501L, title = "WAV 24", artist = "A", album = "B",
            durationMs = 100000L, sizeBytes = 9000000L, mimeType = "audio/wav",
            dateModified = 1000L, contentUriString = "content://501",
            sampleRate = 48000, bitsPerSample = 24, formatName = "WAV", isLossless = true
        )
        val unconfirmedWavItem = LocalAudioItem(
            mediaStoreId = 502L, title = "Compressed WAV", artist = "A", album = "B",
            durationMs = 100000L, sizeBytes = 1000000L, mimeType = "audio/wav",
            dateModified = 1000L, contentUriString = "content://502",
            formatName = "WAV", isLossless = false
        )
        val flacMissingDepthItem = LocalAudioItem(
            mediaStoreId = 503L, title = "FLAC No Depth", artist = "A", album = "B",
            durationMs = 100000L, sizeBytes = 4000000L, mimeType = "audio/flac",
            dateModified = 1000L, contentUriString = "content://503",
            sampleRate = 44100, bitsPerSample = null, formatName = "FLAC", isLossless = true
        )
        val lossyItem = LocalAudioItem(
            mediaStoreId = 600L, title = "MP3", artist = "A", album = "B",
            durationMs = 100000L, sizeBytes = 2000000L, mimeType = "audio/mpeg",
            dateModified = 1000L, contentUriString = "content://600", formatName = null
        )

        val flacFormat = LocalAudioRoomSync.mapToFormatEntity(flac24Item)
        val wav16Format = LocalAudioRoomSync.mapToFormatEntity(wav16Item)
        val wav24Format = LocalAudioRoomSync.mapToFormatEntity(wav24Item)
        val unconfirmedWavFormat = LocalAudioRoomSync.mapToFormatEntity(unconfirmedWavItem)
        val flacNoDepthFormat = LocalAudioRoomSync.mapToFormatEntity(flacMissingDepthItem)
        val lossyFormat = LocalAudioRoomSync.mapToFormatEntity(lossyItem)

        assertEquals("flac24", flacFormat.codecs)
        assertEquals("pcm_s16le", wav16Format.codecs)
        assertEquals("pcm_s24le", wav24Format.codecs)
        assertEquals("WAV", unconfirmedWavFormat.codecs)
        assertEquals("flac", flacNoDepthFormat.codecs)
        assertEquals("audio/mpeg", lossyFormat.codecs)

        // End-to-end check with AudioQualityHelper
        val wav16Quality = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = wav16Format.id,
            formatMimeType = wav16Format.mimeType,
            formatCodec = wav16Format.codecs,
            formatBitrate = wav16Format.bitrate,
            formatSampleRate = wav16Format.sampleRate,
            formatEntityId = wav16Format.id,
        )
        assertEquals(AudioQualityCategory.LOSSLESS, wav16Quality.category)
        assertTrue(wav16Quality.sourceFormatLabel.contains("16-bit"))

        val wav24Quality = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = wav24Format.id,
            formatMimeType = wav24Format.mimeType,
            formatCodec = wav24Format.codecs,
            formatBitrate = wav24Format.bitrate,
            formatSampleRate = wav24Format.sampleRate,
            formatEntityId = wav24Format.id,
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, wav24Quality.category)
        assertTrue(wav24Quality.sourceFormatLabel.contains("24-bit"))

        val unconfirmedWavQuality = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = unconfirmedWavFormat.id,
            formatMimeType = unconfirmedWavFormat.mimeType,
            formatCodec = unconfirmedWavFormat.codecs,
            formatBitrate = unconfirmedWavFormat.bitrate,
            formatSampleRate = unconfirmedWavFormat.sampleRate,
            formatEntityId = unconfirmedWavFormat.id,
        )
        assertEquals(AudioQualityCategory.UNKNOWN, unconfirmedWavQuality.category)
        assertFalse(unconfirmedWavQuality.isLosslessSource)

        val flacNoDepthQuality = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = flacNoDepthFormat.id,
            formatMimeType = flacNoDepthFormat.mimeType,
            formatCodec = flacNoDepthFormat.codecs,
            formatBitrate = flacNoDepthFormat.bitrate,
            formatSampleRate = flacNoDepthFormat.sampleRate,
            formatEntityId = flacNoDepthFormat.id,
        )
        assertEquals(AudioQualityCategory.LOSSLESS, flacNoDepthQuality.category)
        assertFalse(flacNoDepthQuality.sourceFormatLabel.contains("-bit"))
    }

    @Test
    fun `repeated mapping produces identical results without duplicates`() {
        val item = LocalAudioItem(
            mediaStoreId = 700L, title = "Repeat", artist = "A", album = "B",
            durationMs = 100000L, sizeBytes = 5000000L, mimeType = "audio/flac",
            dateModified = 1000L, contentUriString = "content://700"
        )

        val song1 = LocalAudioRoomSync.mapToSongEntity(item, existingSong = null)
        val song2 = LocalAudioRoomSync.mapToSongEntity(item, existingSong = song1)

        val format1 = LocalAudioRoomSync.mapToFormatEntity(item)
        val format2 = LocalAudioRoomSync.mapToFormatEntity(item)

        assertEquals(song1.id, song2.id)
        assertEquals(format1.id, format2.id)
        assertEquals(format1, format2)
    }
}
