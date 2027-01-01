/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import javax.inject.Inject
import javax.inject.Singleton

private const val CLOUD_SYNC_UNAVAILABLE_MESSAGE =
    "Cloud Sync is not available in this build."

@Singleton
class UnavailableCloudSyncRemoteDataSource @Inject constructor() : CloudSyncRemoteDataSource {
    override val isAvailable: Boolean = false

    private fun unavailableException(): CloudSyncException =
        CloudSyncException(
            failureType = CloudSyncFailureType.UNKNOWN,
            message = CLOUD_SYNC_UNAVAILABLE_MESSAGE,
        )

    override suspend fun fetchUserSnapshot(uid: String): RemoteUserSnapshot {
        throw unavailableException()
    }

    override suspend fun applyMutations(
        uid: String,
        likedSongs: List<RemoteLikedSong>,
        playlists: List<RemotePlaylist>,
        preferences: List<RemotePreferenceEntry>,
        listenHistory: List<RemoteListenHistoryEvent>,
        playCounts: List<RemotePlayCount>,
        downloadsMetadata: List<RemoteDownloadMetadata>,
    ) {
        throw unavailableException()
    }

    override fun observeUserChanges(
        uid: String,
        onRemoteChanged: () -> Unit,
        onError: (CloudSyncException) -> Unit,
    ): CloudSyncListenerHandle {
        onError(unavailableException())
        return object : CloudSyncListenerHandle {
            override fun remove() = Unit
        }
    }
}
