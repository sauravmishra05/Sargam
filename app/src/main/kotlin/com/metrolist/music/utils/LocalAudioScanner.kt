/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.Locale

data class LocalAudioItem(
    val mediaStoreId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mimeType: String,
    val dateModified: Long,
    val contentUriString: String,
    val sampleRate: Int? = null,
    val bitsPerSample: Int? = null,
    val formatName: String? = null,
    val isLossless: Boolean = false,
    val bitrate: Int? = null,
    val channels: Int? = null,
) {
    val contentUri: Uri
        get() = contentUriString.toUri()
}

object LocalAudioScanner {

    private const val TAG = "LocalAudioScanner"

    /**
     * Checks whether the appropriate audio storage permission is granted.
     */
    fun hasAudioPermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Returns true for AIFF/AIF/AIFC containers which Media3 ExoPlayer cannot extract/play.
     */
    fun isUnsupportedAiffFormat(mimeType: String?, displayName: String? = null): Boolean {
        val lowerMime = mimeType?.lowercase(Locale.US).orEmpty()
        val lowerName = displayName?.lowercase(Locale.US).orEmpty()
        return lowerMime.contains("aiff") ||
            lowerMime.contains("aif") ||
            lowerName.endsWith(".aiff") ||
            lowerName.endsWith(".aif") ||
            lowerName.endsWith(".aifc")
    }

    /**
     * Returns true when the local file format is supported for playback in Local Songs.
     */
    fun isSupportedAudioFormat(mimeType: String?, displayName: String? = null): Boolean =
        !isUnsupportedAiffFormat(mimeType, displayName)

    /**
     * Evaluates whether a MIME type or file display name extension is a potential lossless format
     * requiring binary header parsing (FLAC, WAV, ALAC/M4A).
     * Note: AIFF/AIFC is excluded because Media3 does not include an AIFF extractor.
     */
    fun isPotentialLosslessFormat(mimeType: String?, displayName: String? = null): Boolean {
        if (isUnsupportedAiffFormat(mimeType, displayName)) {
            return false
        }

        val lowerMime = mimeType?.lowercase(Locale.US).orEmpty()
        val lowerName = displayName?.lowercase(Locale.US).orEmpty()

        // Known lossy MIME types that should not be parsed as lossless headers
        if (lowerMime.contains("mpeg") || lowerMime.contains("mp3") ||
            lowerMime.contains("aac") || lowerMime.contains("opus") ||
            lowerMime.contains("ogg") || lowerMime.contains("vorbis")) {
            return false
        }

        // Explicit lossless MIME types or file extensions (.flac, .wav, .m4a)
        return lowerMime.contains("flac") || lowerMime.contains("wav") ||
                lowerMime.contains("alac") || lowerMime.contains("m4a") ||
                lowerMime.contains("mp4") || lowerName.endsWith(".flac") ||
                lowerName.endsWith(".wav") || lowerName.endsWith(".m4a") ||
                lowerMime.isBlank() || lowerMime == "application/octet-stream"
    }

    /**
     * Safely queries MediaStore.Audio.Media.EXTERNAL_CONTENT_URI on Dispatchers.IO
     * and returns structured [LocalAudioItem] records.
     */
    suspend fun scanLocalAudio(
        context: Context,
        parseLosslessHeaders: Boolean = true
    ): List<LocalAudioItem> = withContext(Dispatchers.IO) {
        if (!hasAudioPermission(context)) {
            Timber.tag(TAG).w("Scan aborted: audio permission not granted")
            return@withContext emptyList()
        }

        val items = mutableListOf<LocalAudioItem>()
        val baseProjection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_MODIFIED,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            baseProjection.add(MediaStore.Audio.Media.BITRATE)
        }
        val projection = baseProjection.toTypedArray()

        val pendingCondition = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            " AND (${MediaStore.Audio.Media.IS_PENDING} == 0 OR ${MediaStore.Audio.Media.IS_PENDING} IS NULL)"
        } else ""

        // COALESCE handles NULL flag values safely without excluding valid user music files
        val selection = "(COALESCE(${MediaStore.Audio.Media.IS_NOTIFICATION}, 0) == 0) AND " +
                "(COALESCE(${MediaStore.Audio.Media.IS_RINGTONE}, 0) == 0) AND " +
                "(COALESCE(${MediaStore.Audio.Media.IS_ALARM}, 0) == 0) AND " +
                "${MediaStore.Audio.Media.DURATION} >= 1000" + pendingCondition

        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val displayNameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                val bitrateCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.BITRATE)
                } else -1

                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()

                    val id = cursor.getLong(idCol)
                    val rawTitle = cursor.getString(titleCol)
                    val rawDisplayName = cursor.getString(displayNameCol)
                    val rawArtist = cursor.getString(artistCol)
                    val rawAlbum = cursor.getString(albumCol)
                    val duration = cursor.getLong(durationCol)
                    val size = cursor.getLong(sizeCol)
                    val rawMimeType = cursor.getString(mimeCol)
                    val dateModified = cursor.getLong(dateCol)
                    val rawBitrate = if (bitrateCol >= 0) cursor.getInt(bitrateCol).takeIf { it > 0 } else null

                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

                    val displayName = if (!rawDisplayName.isNullOrBlank()) rawDisplayName else ""
                    if (!isSupportedAudioFormat(rawMimeType, displayName)) {
                        Timber.tag(TAG).d("Skipping unsupported AIFF local file id=$id name=$displayName mime=$rawMimeType")
                        continue
                    }
                    val title = if (!rawTitle.isNullOrBlank()) rawTitle else if (displayName.isNotBlank()) displayName.substringBeforeLast('.') else "Track #$id"
                    val artist = if (!rawArtist.isNullOrBlank() && rawArtist != "<unknown>") rawArtist else "Unknown Artist"
                    val album = if (!rawAlbum.isNullOrBlank() && rawAlbum != "<unknown>") rawAlbum else "Unknown Album"

                    var sampleRate: Int? = null
                    var bitsPerSample: Int? = null
                    var formatName: String? = null
                    var isLossless = false
                    var channels: Int? = null

                    if (parseLosslessHeaders && isPotentialLosslessFormat(rawMimeType, displayName)) {
                        val parsed = try {
                            AudioContainerHeaderParser.parseUriHeader(context, contentUri)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            null
                        }
                        if (parsed != null) {
                            sampleRate = parsed.sampleRate
                            bitsPerSample = parsed.bitsPerSample
                            formatName = parsed.formatName
                            isLossless = parsed.isLossless
                            channels = parsed.channels
                        }
                    }

                    val computedPcmBitrate = if (
                        rawBitrate == null &&
                        isLossless &&
                        formatName.equals("WAV", ignoreCase = true) &&
                        sampleRate != null &&
                        bitsPerSample != null &&
                        channels != null
                    ) {
                        val bps = sampleRate.toLong() * bitsPerSample.toLong() * channels.toLong()
                        bps.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
                    } else null

                    val finalMimeType = rawMimeType ?: when {
                        isLossless && !formatName.isNullOrBlank() -> "audio/${formatName.lowercase(Locale.US)}"
                        displayName.endsWith(".flac", ignoreCase = true) -> "audio/flac"
                        displayName.endsWith(".wav", ignoreCase = true) -> "audio/wav"
                        displayName.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
                        displayName.endsWith(".aiff", ignoreCase = true) ||
                            displayName.endsWith(".aif", ignoreCase = true) ||
                            displayName.endsWith(".aifc", ignoreCase = true) -> "audio/aiff"
                        else -> "audio/mpeg"
                    }

                    items.add(
                        LocalAudioItem(
                            mediaStoreId = id,
                            title = title,
                            artist = artist,
                            album = album,
                            durationMs = duration,
                            sizeBytes = size,
                            mimeType = finalMimeType,
                            dateModified = dateModified,
                            contentUriString = contentUri.toString(),
                            sampleRate = sampleRate,
                            bitsPerSample = bitsPerSample,
                            formatName = formatName,
                            isLossless = isLossless,
                            bitrate = rawBitrate ?: computedPcmBitrate,
                            channels = channels,
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            Timber.tag(TAG).e(e, "SecurityException while scanning local audio")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.tag(TAG).e(e, "Exception while scanning local audio")
        }

        Timber.tag(TAG).d("Local audio scan completed: found ${items.size} tracks")
        return@withContext items
    }
}
