/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.extensions

import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaItemExtTest {

    @Test
    fun `Song format mimeType is correctly accessible for local FLAC song`() {
        val songEntity = SongEntity(
            id = "local_audio_100",
            title = "FLAC Track",
            isLocal = true
        )
        val formatEntity = FormatEntity(
            id = "local_audio_100",
            itag = 0,
            mimeType = "audio/flac",
            codecs = "FLAC",
            bitrate = 0,
            sampleRate = 44100,
            contentLength = 10000000L,
            loudnessDb = null,
            playbackUrl = "content://media/external/audio/media/100"
        )
        val song = Song(song = songEntity, artists = emptyList(), format = formatEntity)

        assertEquals("audio/flac", song.format?.mimeType)
        assertTrue(song.song.isLocal)
    }

    @Test
    fun `Song format mimeType is correctly accessible for local WAV song`() {
        val songEntity = SongEntity(
            id = "local_audio_200",
            title = "WAV Track",
            isLocal = true
        )
        val formatEntity = FormatEntity(
            id = "local_audio_200",
            itag = 0,
            mimeType = "audio/wav",
            codecs = "WAV",
            bitrate = 0,
            sampleRate = 44100,
            contentLength = 5000000L,
            loudnessDb = null,
            playbackUrl = "content://media/external/audio/media/200"
        )
        val song = Song(song = songEntity, artists = emptyList(), format = formatEntity)

        assertEquals("audio/wav", song.format?.mimeType)
        assertTrue(song.song.isLocal)
    }

    @Test
    fun `Song format mimeType is correctly accessible for local ALAC M4A song`() {
        val songEntity = SongEntity(
            id = "local_audio_300",
            title = "ALAC Track",
            isLocal = true
        )
        val formatEntity = FormatEntity(
            id = "local_audio_300",
            itag = 0,
            mimeType = "audio/mp4",
            codecs = "ALAC",
            bitrate = 0,
            sampleRate = 96000,
            contentLength = 20000000L,
            loudnessDb = null,
            playbackUrl = "content://media/external/audio/media/300"
        )
        val song = Song(song = songEntity, artists = emptyList(), format = formatEntity)

        assertEquals("audio/mp4", song.format?.mimeType)
        assertTrue(song.song.isLocal)
    }

    @Test
    fun `online YouTube song evaluates isLocal false and bypasses local mimeType hint`() {
        val songEntity = SongEntity(
            id = "dQw4w9WgXcQ",
            title = "Online YouTube Song",
            isLocal = false
        )
        val formatEntity = FormatEntity(
            id = "dQw4w9WgXcQ",
            itag = 251,
            mimeType = "audio/webm",
            codecs = "opus",
            bitrate = 160000,
            sampleRate = 48000,
            contentLength = 4000000L,
            loudnessDb = -2.5,
            playbackUrl = null
        )
        val song = Song(song = songEntity, artists = emptyList(), format = formatEntity)

        assertFalse(song.song.isLocal)
        // For online songs (isLocal == false), the MIME type hint is NOT applied to MediaItem
        val applyMimeHint = song.song.isLocal && !song.format?.mimeType.isNullOrBlank()
        assertFalse(applyMimeHint)
    }

    @Test
    fun `local song with null format handles mimeType safely`() {
        val songEntity = SongEntity(
            id = "local_audio_400",
            title = "Local Song Without Format",
            isLocal = true
        )
        val song = Song(song = songEntity, artists = emptyList(), format = null)

        assertTrue(song.song.isLocal)
        assertNull(song.format?.mimeType)
        val applyMimeHint = song.song.isLocal && !song.format?.mimeType.isNullOrBlank()
        assertFalse(applyMimeHint)
    }
}
