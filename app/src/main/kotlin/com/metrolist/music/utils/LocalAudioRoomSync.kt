/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import androidx.room.withTransaction
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

object LocalAudioRoomSync {

    private const val TAG = "LocalAudioRoomSync"
    const val LOCAL_ID_PREFIX = "local_audio_"

    fun generateLocalId(mediaStoreId: Long): String = "$LOCAL_ID_PREFIX$mediaStoreId"

    /**
     * Maps a [LocalAudioItem] to a [SongEntity] while preserving existing user state.
     */
    fun mapToSongEntity(item: LocalAudioItem, existingSong: SongEntity?): SongEntity {
        val localId = generateLocalId(item.mediaStoreId)

        val dateModifiedTime = if (item.dateModified > 0) {
            try {
                LocalDateTime.ofInstant(
                    Instant.ofEpochSecond(item.dateModified),
                    ZoneId.systemDefault()
                )
            } catch (_: Exception) {
                existingSong?.dateModified ?: LocalDateTime.now()
            }
        } else {
            existingSong?.dateModified
        }

        return SongEntity(
            id = localId,
            title = item.title,
            duration = (item.durationMs / 1000).toInt(),
            thumbnailUrl = existingSong?.thumbnailUrl,
            albumId = existingSong?.albumId,
            albumName = item.album,
            explicit = existingSong?.explicit ?: false,
            year = existingSong?.year,
            date = existingSong?.date,
            dateModified = dateModifiedTime,
            liked = existingSong?.liked ?: false,
            likedDate = existingSong?.likedDate,
            totalPlayTime = existingSong?.totalPlayTime ?: 0L,
            inLibrary = existingSong?.inLibrary ?: LocalDateTime.now(),
            dateDownload = existingSong?.dateDownload,
            isLocal = true,
            libraryAddToken = existingSong?.libraryAddToken,
            libraryRemoveToken = existingSong?.libraryRemoveToken,
            lyricsOffset = existingSong?.lyricsOffset ?: 0,
            romanizeLyrics = existingSong?.romanizeLyrics ?: true,
            isDownloaded = existingSong?.isDownloaded ?: false,
            isUploaded = existingSong?.isUploaded ?: false,
            isVideo = false,
            isEpisode = false,
            playbackPosition = existingSong?.playbackPosition,
            uploadEntityId = existingSong?.uploadEntityId,
            isCached = false
        )
    }

    /**
     * Encodes verified lossless codec and genuine source bit depth into [FormatEntity.codecs]
     * without inventing bit depth or mislabeling unconfirmed WAV containers as lossless PCM.
     */
    fun buildStoredCodec(item: LocalAudioItem): String {
        val bits = item.bitsPerSample?.takeIf { it > 0 }
        val normalizedFormat = item.formatName?.trim()?.uppercase(Locale.US)

        if (item.isLossless) {
            return when (normalizedFormat) {
                "WAV" -> if (bits != null) "pcm_s${bits}le" else "pcm"
                "FLAC" -> if (bits != null) "flac$bits" else "flac"
                "ALAC" -> if (bits != null) "alac$bits" else "alac"
                else -> item.formatName ?: item.mimeType
            }
        }

        return item.formatName ?: item.mimeType
    }

    /**
     * Maps a [LocalAudioItem] to a [FormatEntity].
     */
    fun mapToFormatEntity(item: LocalAudioItem): FormatEntity {
        val localId = generateLocalId(item.mediaStoreId)
        val codecName = buildStoredCodec(item)

        return FormatEntity(
            id = localId,
            itag = 0,
            mimeType = item.mimeType,
            codecs = codecName,
            bitrate = item.bitrate?.takeIf { it > 0 } ?: 0,
            sampleRate = item.sampleRate,
            contentLength = item.sizeBytes,
            loudnessDb = null,
            perceptualLoudnessDb = null,
            playbackUrl = item.contentUriString
        )
    }

    /**
     * Synchronizes scanned [LocalAudioItem] entries into the Room database.
     * Transaction batching is applied per chunk to prevent long SQLite locks on large libraries.
     */
    suspend fun syncLocalAudioWithRoom(
        database: MusicDatabase,
        scannedItems: List<LocalAudioItem>,
        batchSize: Int = 100
    ) = withContext(Dispatchers.IO) {
        if (scannedItems.isEmpty()) {
            Timber.tag(TAG).d("Sync skipped: empty scanned items list")
            return@withContext
        }

        // Batch database writes inside Room withTransaction {} to avoid long database locks
        scannedItems.chunked(batchSize).forEach { batch ->
            database.withTransaction {
                batch.forEach { item ->
                    val localId = generateLocalId(item.mediaStoreId)
                    val existingSong = database.songEntity(localId)

                    val songEntity = mapToSongEntity(item, existingSong)
                    val formatEntity = mapToFormatEntity(item)

                    database.upsert(songEntity)
                    database.upsert(formatEntity)
                }
            }
        }

        Timber.tag(TAG).d("Synchronized ${scannedItems.size} local audio items with Room DB")
    }
}
