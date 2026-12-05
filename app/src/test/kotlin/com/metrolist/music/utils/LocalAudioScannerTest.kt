/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAudioScannerTest {

    @Test
    fun `LocalAudioItem initializes default values correctly`() {
        val uriStr = "content://media/external/audio/media/100"
        val item = LocalAudioItem(
            mediaStoreId = 100L,
            title = "Test Song",
            artist = "Test Artist",
            album = "Test Album",
            durationMs = 180000L,
            sizeBytes = 5000000L,
            mimeType = "audio/flac",
            dateModified = 1700000000L,
            contentUriString = uriStr
        )

        assertEquals(100L, item.mediaStoreId)
        assertEquals("Test Song", item.title)
        assertEquals("Test Artist", item.artist)
        assertEquals("Test Album", item.album)
        assertEquals(180000L, item.durationMs)
        assertEquals(5000000L, item.sizeBytes)
        assertEquals("audio/flac", item.mimeType)
        assertEquals(1700000000L, item.dateModified)
        assertEquals(uriStr, item.contentUriString)
        assertNull(item.sampleRate)
        assertNull(item.bitsPerSample)
        assertNull(item.formatName)
        assertFalse(item.isLossless)
    }

    @Test
    fun `LocalAudioItem accepts lossless metadata when populated`() {
        val uriStr = "content://media/external/audio/media/200"
        val item = LocalAudioItem(
            mediaStoreId = 200L,
            title = "Hi-Res FLAC",
            artist = "Audiophile",
            album = "Master Tape",
            durationMs = 240000L,
            sizeBytes = 25000000L,
            mimeType = "audio/flac",
            dateModified = 1700000000L,
            contentUriString = uriStr,
            sampleRate = 96000,
            bitsPerSample = 24,
            formatName = "FLAC",
            isLossless = true
        )

        assertEquals(96000, item.sampleRate)
        assertEquals(24, item.bitsPerSample)
        assertEquals("FLAC", item.formatName)
        assertTrue(item.isLossless)
    }

    @Test
    fun `isPotentialLosslessFormat correctly identifies FLAC WAV ALAC M4A vs lossy formats`() {
        // True for potential lossless formats
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("audio/flac", "song.flac"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("audio/wav", "song.wav"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("audio/x-wav", "song.wav"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("audio/alac", "song.m4a"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("audio/x-m4a", "song.m4a"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("audio/mp4", "song.m4a"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat(null, "song.flac"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat(null, "song.wav"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat(null, "song.m4a"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("application/octet-stream", "unknown"))

        // False for known lossy formats
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/mpeg", "song.mp3"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/mp3", "song.mp3"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/aac", "song.aac"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/opus", "song.opus"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/ogg", "song.ogg"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/vorbis", "song.ogg"))
    }

    @Test
    fun `isPotentialLosslessFormat correctly detects filenames via DISPLAY_NAME parameter`() {
        // FLAC, WAV, M4A filename extensions via DISPLAY_NAME parameter
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("application/octet-stream", "track_01.flac"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("application/octet-stream", "recording_hd.wav"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("application/octet-stream", "master_audio.m4a"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat(null, "symphony.flac"))

        // Known lossy files bypass header parsing even with m4a extension if MIME is explicitly lossy AAC/MP3
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/aac", "voice.m4a"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/mpeg", "track.mp3"))
    }

    @Test
    fun `isPotentialLosslessFormat correctly handles NULL MIME types using DISPLAY_NAME extensions`() {
        // NULL MIME type + lossless extension -> returns true (triggers binary header parsing)
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat(null, "song.flac"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat(null, "song.wav"))
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat(null, "song.m4a"))

        // Known lossy MIME types -> returns false (bypasses header parsing)
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/mpeg", "song.mp3"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/aac", "song.aac"))

        // Unknown / octet-stream MIME type + unknown filename -> returns true
        assertTrue(LocalAudioScanner.isPotentialLosslessFormat("application/octet-stream", "unknown_file"))
    }

    @Test
    fun `isPotentialLosslessFormat excludes unsupported AIFF extensions and MIME types`() {
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/aiff", "track.aiff"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/x-aiff", "track.aif"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("audio/aif", "track.aifc"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat(null, "track.aiff"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat(null, "track.aif"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat(null, "track.aifc"))
        assertFalse(LocalAudioScanner.isPotentialLosslessFormat("application/octet-stream", "track.aiff"))
    }

    @Test
    fun `isSupportedAudioFormat excludes AIFF while preserving supported lossless and lossy formats`() {
        assertFalse(LocalAudioScanner.isSupportedAudioFormat("audio/aiff", "track.aiff"))
        assertFalse(LocalAudioScanner.isSupportedAudioFormat("audio/x-aiff", "track.aif"))
        assertFalse(LocalAudioScanner.isSupportedAudioFormat("audio/aif", "track.aifc"))
        assertFalse(LocalAudioScanner.isSupportedAudioFormat(null, "track.aiff"))
        assertFalse(LocalAudioScanner.isSupportedAudioFormat("application/octet-stream", "track.AIFC"))

        assertTrue(LocalAudioScanner.isSupportedAudioFormat("audio/flac", "track.flac"))
        assertTrue(LocalAudioScanner.isSupportedAudioFormat("audio/wav", "track.wav"))
        assertTrue(LocalAudioScanner.isSupportedAudioFormat("audio/mp4", "track.m4a"))
        assertTrue(LocalAudioScanner.isSupportedAudioFormat("audio/mpeg", "track.mp3"))
        assertTrue(LocalAudioScanner.isSupportedAudioFormat("audio/aac", "track.aac"))
        assertTrue(LocalAudioScanner.isSupportedAudioFormat("audio/opus", "track.opus"))
        assertTrue(LocalAudioScanner.isSupportedAudioFormat("audio/ogg", "track.ogg"))
    }
}
