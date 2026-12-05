/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.metrolist.music.auth.PhoneAuthRepository
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

sealed class SyncState {
    object Idle : SyncState()
    object Syncing : SyncState()
    object Success : SyncState()
    data class Error(val message: String) : SyncState()
}

@Singleton
class CloudSyncManager @Inject constructor(
    private val database: MusicDatabase,
    private val phoneAuthRepository: PhoneAuthRepository,
) {
    private val firestore: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private var likedSongsListener: ListenerRegistration? = null
    private var playlistsListener: ListenerRegistration? = null

    fun startRealtimeSync(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            phoneAuthRepository.currentUser.collect { user ->
                if (user != null) {
                    val uid = user.uid
                    Timber.tag("CloudSync").i("User logged in ($uid), starting realtime Firestore listeners")
                    setupFirestoreListeners(uid, scope)
                } else {
                    Timber.tag("CloudSync").i("User signed out, detaching Firestore listeners")
                    stopRealtimeSync()
                }
            }
        }
    }

    private fun setupFirestoreListeners(uid: String, scope: CoroutineScope) {
        stopRealtimeSync()

        try {
            // Listen to Remote Liked Songs
            likedSongsListener = firestore.collection("users")
                .document(uid)
                .collection("liked_songs")
                .addSnapshotListener { snapshot, e ->
                    if (e != null) {
                        Timber.tag("CloudSync").w(e, "Error listening to remote liked songs")
                        return@addSnapshotListener
                    }

                    if (snapshot != null && !snapshot.isEmpty) {
                        scope.launch(Dispatchers.IO) {
                            for (doc in snapshot.documents) {
                                val songId = doc.id
                                val isLiked = doc.getBoolean("liked") ?: true

                                runCatching {
                                    val localSong = database.song(songId).first()
                                    if (localSong != null) {
                                        if (localSong.song.liked != isLiked) {
                                            database.query {
                                                update(localSong.song.copy(liked = isLiked))
                                            }
                                            Timber.tag("CloudSync").d("Updated local liked state for $songId to $isLiked")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

            // Listen to Remote Playlists
            playlistsListener = firestore.collection("users")
                .document(uid)
                .collection("playlists")
                .addSnapshotListener { snapshot, e ->
                    if (e != null) {
                        Timber.tag("CloudSync").w(e, "Error listening to remote playlists")
                        return@addSnapshotListener
                    }

                    if (snapshot != null && !snapshot.isEmpty) {
                        scope.launch(Dispatchers.IO) {
                            for (doc in snapshot.documents) {
                                val playlistId = doc.id
                                val name = doc.getString("name") ?: continue

                                runCatching {
                                    val existingPlaylist = database.playlist(playlistId).first()
                                    if (existingPlaylist == null) {
                                        database.query {
                                            insert(PlaylistEntity(id = playlistId, name = name))
                                        }
                                        Timber.tag("CloudSync").d("Synced remote playlist '$name' ($playlistId) to local DB")
                                    }
                                }
                            }
                        }
                    }
                }
        } catch (e: Exception) {
            Timber.tag("CloudSync").e(e, "Failed to setup Firestore listeners")
        }
    }

    suspend fun syncLocalToCloud() {
        val uid = phoneAuthRepository.userId ?: run {
            Timber.tag("CloudSync").w("Cannot sync to cloud: User not logged in")
            return
        }

        _syncState.value = SyncState.Syncing

        withContext(Dispatchers.IO) {
            try {
                // Sync Liked Songs
                val likedSongs = database.likedSongsByCreateDateAsc().first()
                for (song in likedSongs) {
                    val data = hashMapOf(
                        "songId" to song.id,
                        "title" to song.song.title,
                        "liked" to true,
                        "syncedAt" to System.currentTimeMillis()
                    )
                    firestore.collection("users")
                        .document(uid)
                        .collection("liked_songs")
                        .document(song.id)
                        .set(data)
                }

                // Sync Playlists
                val playlists = database.playlistsByNameAsc().first()
                for (playlist in playlists) {
                    val data = hashMapOf(
                        "playlistId" to playlist.id,
                        "name" to playlist.playlist.name,
                        "syncedAt" to System.currentTimeMillis()
                    )
                    firestore.collection("users")
                        .document(uid)
                        .collection("playlists")
                        .document(playlist.id)
                        .set(data)
                }

                _syncState.value = SyncState.Success
                Timber.tag("CloudSync").i("Successfully pushed local data to Firestore for user $uid")
            } catch (e: Exception) {
                Timber.tag("CloudSync").e(e, "Error pushing local data to cloud")
                _syncState.value = SyncState.Error(e.localizedMessage ?: "Sync failed")
            }
        }
    }

    fun stopRealtimeSync() {
        likedSongsListener?.remove()
        likedSongsListener = null
        playlistsListener?.remove()
        playlistsListener = null
        _syncState.value = SyncState.Idle
    }
}
