/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LocalAudioScannerScanTest {

    private class FakeMediaStoreAudioProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.BITRATE,
            )
            val cursor = MatrixCursor(cols)
            fun row(
                id: Long,
                title: String,
                displayName: String,
                mimeType: String?,
            ) {
                val values = cols.map { col ->
                    when (col) {
                        MediaStore.Audio.Media._ID -> id
                        MediaStore.Audio.Media.TITLE -> title
                        MediaStore.Audio.Media.DISPLAY_NAME -> displayName
                        MediaStore.Audio.Media.ARTIST -> "Test Artist"
                        MediaStore.Audio.Media.ALBUM -> "Test Album"
                        MediaStore.Audio.Media.DURATION -> 180_000L
                        MediaStore.Audio.Media.SIZE -> 5_000_000L
                        MediaStore.Audio.Media.MIME_TYPE -> mimeType
                        MediaStore.Audio.Media.DATE_MODIFIED -> 1_700_000_000L
                        MediaStore.Audio.Media.BITRATE -> 320_000
                        else -> null
                    }
                }.toTypedArray<Any?>()
                cursor.addRow(values)
            }

            row(1L, "Valid FLAC", "song.flac", "audio/flac")
            row(2L, "Unsupported AIFF Mime", "track1.aiff", "audio/aiff")
            row(3L, "Unsupported AIF Ext", "track2.aif", "application/octet-stream")
            row(4L, "Unsupported AIFC NullMime", "track3.aifc", null)
            row(5L, "Valid WAV", "song.wav", "audio/wav")
            row(6L, "Valid MP3", "song.mp3", "audio/mpeg")
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    @Test
    fun `scanLocalAudio excludes AIFF AIF AIFC files while keeping FLAC WAV and MP3`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, FakeMediaStoreAudioProvider())

        val items = LocalAudioScanner.scanLocalAudio(app, parseLosslessHeaders = false)
        val titles = items.map { it.title }
        assertEquals(listOf("Valid FLAC", "Valid WAV", "Valid MP3"), titles)
        assertTrue(items.none { it.mimeType.contains("aif", ignoreCase = true) })
    }
}
