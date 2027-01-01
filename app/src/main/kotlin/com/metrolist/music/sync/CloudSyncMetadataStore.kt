/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class LocalLikedSongState(
    val liked: Boolean,
    val likedAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val syncedToRemote: Boolean = false,
)

@Serializable
data class LocalPlaylistState(
    val contentHash: String,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val deletedAt: Long? = null,
    val syncedToRemote: Boolean = false,
)

@Serializable
data class LocalPreferenceState(
    val type: PreferenceValueType,
    val value: String,
    val updatedAt: Long,
    val syncedToRemote: Boolean = false,
)

@Serializable
data class LocalListenHistoryState(
    val songId: String,
    val timestamp: Long,
    val playTime: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val syncedToRemote: Boolean = false,
)

@Serializable
data class LocalPlayCountState(
    val songId: String,
    val year: Int,
    val month: Int,
    val count: Int,
    val updatedAt: Long,
    val syncedToRemote: Boolean = false,
)

@Serializable
data class LocalDownloadMetadataState(
    val downloadedAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val syncedToRemote: Boolean = false,
)

@Serializable
data class AccountSyncState(
    val lastSuccessfulSyncAt: Long? = null,
    val lastError: String? = null,
    val likedSongs: Map<String, LocalLikedSongState> = emptyMap(),
    val playlists: Map<String, LocalPlaylistState> = emptyMap(),
    val preferences: Map<String, LocalPreferenceState> = emptyMap(),
    val listenHistory: Map<String, LocalListenHistoryState> = emptyMap(),
    val playCounts: Map<String, LocalPlayCountState> = emptyMap(),
    val downloadsMetadata: Map<String, LocalDownloadMetadataState> = emptyMap(),
    val foreignLikedSongIds: Set<String> = emptySet(),
    val foreignPlaylistHashes: Map<String, String> = emptyMap(),
)

@Serializable
data class CloudSyncPersistedState(
    val lastAccountUid: String? = null,
    val accounts: Map<String, AccountSyncState> = emptyMap(),
)

/**
 * Atomic on-disk metadata store for Cloud Sync timestamps, soft-delete tombstones,
 * last successful sync time, and per-account isolation markers.
 *
 * Stored separately from Room so the database schema remains untouched, and excluded
 * from Android backup rules.
 */
@Singleton
class CloudSyncMetadataStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cachedDirPath: String? = null

    @Volatile
    private var cachedState: CloudSyncPersistedState? = null

    private fun stateFile(): File = File(context.filesDir, STATE_FILE_NAME)

    private fun tempFile(): File = File(context.filesDir, TEMP_FILE_NAME)

    suspend fun readState(): CloudSyncPersistedState = mutex.withLock {
        loadLocked()
    }

    suspend fun getAccountState(uid: String): AccountSyncState = mutex.withLock {
        val state = loadLocked()
        state.accounts[uid] ?: AccountSyncState()
    }

    suspend fun updateAccountState(
        uid: String,
        markAsLastAccount: Boolean = true,
        transform: (AccountSyncState) -> AccountSyncState,
    ): AccountSyncState = mutex.withLock {
        val current = loadLocked()
        val existingAccount = current.accounts[uid] ?: AccountSyncState()
        val updatedAccount = transform(existingAccount)
        val next = current.copy(
            lastAccountUid = if (markAsLastAccount) uid else current.lastAccountUid,
            accounts = current.accounts + (uid to updatedAccount),
        )
        saveLocked(next)
        updatedAccount
    }

    suspend fun prepareForAccountSwitch(
        newUid: String,
        currentLocalLikedIds: Set<String>,
        currentLocalPlaylistHashes: Map<String, String>,
    ): AccountSyncState = mutex.withLock {
        val current = loadLocked()
        val previousUid = current.lastAccountUid
        val existingForNewUid = current.accounts[newUid] ?: AccountSyncState()

        if (previousUid == null || previousUid == newUid) {
            if (current.lastAccountUid != newUid || newUid !in current.accounts) {
                val updated = current.copy(
                    lastAccountUid = newUid,
                    accounts = current.accounts + (newUid to existingForNewUid),
                )
                saveLocked(updated)
            }
            return@withLock existingForNewUid
        }

        // Switching from a different Firebase user: mark items that came from the previous
        // account's cloud as foreign so they remain intact locally without being pushed to newUid.
        val previousState = current.accounts[previousUid]
        val foreignLiked = buildSet {
            addAll(existingForNewUid.foreignLikedSongIds)
            if (previousState != null) {
                previousState.likedSongs.forEach { (songId, item) ->
                    if (!item.deleted && item.liked && songId in currentLocalLikedIds && songId !in existingForNewUid.likedSongs) {
                        add(songId)
                    }
                }
            }
        }
        val foreignPlaylists = buildMap {
            putAll(existingForNewUid.foreignPlaylistHashes)
            if (previousState != null) {
                previousState.playlists.forEach { (playlistId, item) ->
                    val currentHash = currentLocalPlaylistHashes[playlistId]
                    if (!item.deleted && currentHash != null && playlistId !in existingForNewUid.playlists) {
                        put(playlistId, currentHash)
                    }
                }
            }
        }

        val updatedNewAccount = existingForNewUid.copy(
            foreignLikedSongIds = foreignLiked,
            foreignPlaylistHashes = foreignPlaylists,
        )
        val next = current.copy(
            lastAccountUid = newUid,
            accounts = current.accounts + (newUid to updatedNewAccount),
        )
        saveLocked(next)
        updatedNewAccount
    }

    private suspend fun loadLocked(): CloudSyncPersistedState = withContext(Dispatchers.IO) {
        val dirPath = context.filesDir.absolutePath
        cachedState?.let { state ->
            if (cachedDirPath == dirPath) return@withContext state
        }

        val file = stateFile()
        val loaded = if (file.exists()) {
            try {
                json.decodeFromString(CloudSyncPersistedState.serializer(), file.readText())
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Failed to parse cloud sync metadata, resetting metadata cache")
                CloudSyncPersistedState()
            }
        } else {
            CloudSyncPersistedState()
        }
        cachedDirPath = dirPath
        cachedState = loaded
        loaded
    }

    private suspend fun saveLocked(state: CloudSyncPersistedState) = withContext(Dispatchers.IO) {
        val dirPath = context.filesDir.absolutePath
        context.filesDir.mkdirs()
        val tmp = tempFile()
        val target = stateFile()
        tmp.writeText(json.encodeToString(CloudSyncPersistedState.serializer(), state))
        if (target.exists() && !target.delete()) {
            Timber.tag(TAG).w("Could not delete previous cloud sync state file before rename")
        }
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
        cachedDirPath = dirPath
        cachedState = state
    }

    companion object {
        private const val TAG = "CloudSyncMeta"
        const val STATE_FILE_NAME = "cloud_sync_state.json"
        const val TEMP_FILE_NAME = "cloud_sync_state.json.tmp"
    }
}
