/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

interface CloudSyncListenerHandle {
    fun remove()
}

interface CloudSyncRemoteDataSource {
    val isAvailable: Boolean
        get() = true

    suspend fun fetchUserSnapshot(uid: String): RemoteUserSnapshot

    suspend fun applyMutations(
        uid: String,
        likedSongs: List<RemoteLikedSong> = emptyList(),
        playlists: List<RemotePlaylist> = emptyList(),
        preferences: List<RemotePreferenceEntry> = emptyList(),
        listenHistory: List<RemoteListenHistoryEvent> = emptyList(),
        playCounts: List<RemotePlayCount> = emptyList(),
        downloadsMetadata: List<RemoteDownloadMetadata> = emptyList(),
    )

    fun observeUserChanges(
        uid: String,
        onRemoteChanged: () -> Unit,
        onError: (CloudSyncException) -> Unit,
    ): CloudSyncListenerHandle
}
