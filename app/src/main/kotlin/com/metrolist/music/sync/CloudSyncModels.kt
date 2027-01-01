/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import kotlinx.serialization.Serializable

enum class SyncTrigger {
    STARTUP,
    SIGN_IN,
    MANUAL,
    REALTIME_REMOTE,
    LOCAL_CHANGE,
    SCHEDULED_BACKGROUND,
}

enum class CloudSyncFailureType {
    NOT_SIGNED_IN,
    NETWORK_OFFLINE,
    AUTH_EXPIRED,
    PERMISSION_DENIED,
    QUOTA_EXCEEDED,
    TRANSIENT_SERVER,
    UNKNOWN,
    ;

    val isRetryable: Boolean
        get() = when (this) {
            NETWORK_OFFLINE,
            QUOTA_EXCEEDED,
            TRANSIENT_SERVER,
            -> true

            NOT_SIGNED_IN,
            AUTH_EXPIRED,
            PERMISSION_DENIED,
            UNKNOWN,
            -> false
        }
}

class CloudSyncException(
    val failureType: CloudSyncFailureType,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

sealed class CloudSyncStatus {
    data object NotConnected : CloudSyncStatus()

    data class Ready(
        val lastSyncedAt: Long?,
    ) : CloudSyncStatus()

    data class Syncing(
        val lastSyncedAt: Long?,
        val trigger: SyncTrigger,
    ) : CloudSyncStatus()

    data class Synced(
        val lastSyncedAt: Long,
    ) : CloudSyncStatus()

    data class Error(
        val message: String,
        val failureType: CloudSyncFailureType,
        val lastSyncedAt: Long?,
        val isRetryScheduled: Boolean = false,
    ) : CloudSyncStatus()

    val isSyncing: Boolean
        get() = this is Syncing

    val lastSuccessfulSyncAt: Long?
        get() = when (this) {
            NotConnected -> null
            is Ready -> lastSyncedAt
            is Syncing -> lastSyncedAt
            is Synced -> lastSyncedAt
            is Error -> lastSyncedAt
        }
}

data class CloudSyncResult(
    val success: Boolean,
    val syncedAt: Long? = null,
    val pushedLikedSongs: Int = 0,
    val pulledLikedSongs: Int = 0,
    val pushedPlaylists: Int = 0,
    val pulledPlaylists: Int = 0,
    val pushedPreferences: Int = 0,
    val pulledPreferences: Int = 0,
    val pushedHistoryEvents: Int = 0,
    val pulledHistoryEvents: Int = 0,
    val pushedPlayCounts: Int = 0,
    val pulledPlayCounts: Int = 0,
    val pushedDownloadsMetadata: Int = 0,
    val pulledDownloadsMetadata: Int = 0,
    val failureType: CloudSyncFailureType? = null,
    val errorMessage: String? = null,
)

@Serializable
enum class PreferenceValueType {
    BOOLEAN,
    INT,
    FLOAT,
    STRING,
}

@Serializable
data class SyncPreferenceValue(
    val type: PreferenceValueType,
    val value: String,
)

data class RemoteArtistRef(
    val id: String? = null,
    val name: String,
)

data class RemoteLikedSong(
    val songId: String,
    val title: String,
    val artists: List<RemoteArtistRef> = emptyList(),
    val albumId: String? = null,
    val albumName: String? = null,
    val duration: Int = -1,
    val thumbnailUrl: String? = null,
    val explicit: Boolean = false,
    val liked: Boolean = true,
    val likedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
)

data class RemotePlaylistSong(
    val songId: String,
    val position: Int,
    val setVideoId: String? = null,
    val title: String = "",
    val artists: List<RemoteArtistRef> = emptyList(),
    val albumId: String? = null,
    val albumName: String? = null,
    val duration: Int = -1,
    val thumbnailUrl: String? = null,
    val explicit: Boolean = false,
)

data class RemotePlaylist(
    val playlistId: String,
    val name: String,
    val browseId: String? = null,
    val thumbnailUrl: String? = null,
    val isEditable: Boolean = true,
    val isLocal: Boolean = false,
    val isAutoSync: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
    val songs: List<RemotePlaylistSong> = emptyList(),
)

data class RemotePreferenceEntry(
    val key: String,
    val type: PreferenceValueType,
    val value: String,
    val updatedAt: Long,
)

data class RemoteListenHistoryEvent(
    val eventId: String,
    val songId: String,
    val timestamp: Long,
    val playTime: Long,
    val title: String = "",
    val artists: List<RemoteArtistRef> = emptyList(),
    val albumId: String? = null,
    val albumName: String? = null,
    val duration: Int = -1,
    val thumbnailUrl: String? = null,
    val explicit: Boolean = false,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
)

data class RemotePlayCount(
    val entryId: String,
    val songId: String,
    val year: Int,
    val month: Int,
    val count: Int,
    val updatedAt: Long = 0L,
)

data class RemoteDownloadMetadata(
    val songId: String,
    val title: String = "",
    val artists: List<RemoteArtistRef> = emptyList(),
    val albumId: String? = null,
    val albumName: String? = null,
    val duration: Int = -1,
    val thumbnailUrl: String? = null,
    val downloadedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
)

data class RemoteUserSnapshot(
    val likedSongs: Map<String, RemoteLikedSong> = emptyMap(),
    val playlists: Map<String, RemotePlaylist> = emptyMap(),
    val preferences: Map<String, RemotePreferenceEntry> = emptyMap(),
    val listenHistory: Map<String, RemoteListenHistoryEvent> = emptyMap(),
    val playCounts: Map<String, RemotePlayCount> = emptyMap(),
    val downloadsMetadata: Map<String, RemoteDownloadMetadata> = emptyMap(),
)
