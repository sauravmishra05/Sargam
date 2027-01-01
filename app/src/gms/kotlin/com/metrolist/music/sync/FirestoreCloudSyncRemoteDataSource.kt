/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.WriteBatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirestoreCloudSyncRemoteDataSource @Inject constructor() : CloudSyncRemoteDataSource {
    override val isAvailable: Boolean = true

    private val firestore: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }

    override suspend fun fetchUserSnapshot(uid: String): RemoteUserSnapshot {
        return try {
            executeWithNetworkRecovery {
                val userDoc = firestore.collection(COLLECTION_USERS).document(uid)
                coroutineScope {
                    val likedDeferred = async {
                        userDoc.collection(COLLECTION_LIKED_SONGS).get().await()
                    }
                    val playlistsDeferred = async {
                        val playlistsSnapshot = userDoc.collection(COLLECTION_PLAYLISTS).get().await()
                        playlistsSnapshot.documents.map { doc ->
                            val data = doc.data ?: emptyMap()
                            val chunkCount = (data[FIELD_SONG_CHUNK_COUNT] as? Number)?.toInt() ?: 0
                            val chunkSongs = if (chunkCount > 0) {
                                val chunksSnapshot = doc.reference
                                    .collection(COLLECTION_CHUNKS)
                                    .orderBy(FIELD_CHUNK_INDEX)
                                    .get()
                                    .await()
                                chunksSnapshot.documents.flatMap { chunkDoc ->
                                    parsePlaylistSongs(chunkDoc.data?.get(FIELD_SONGS))
                                }
                            } else {
                                emptyList()
                            }
                            parsePlaylist(doc.id, data, chunkSongs)
                        }
                    }
                    val prefsDeferred = async {
                        userDoc.collection(COLLECTION_PREFERENCES)
                            .document(DOC_APP_SETTINGS)
                            .get()
                            .await()
                    }
                    val historyDeferred = async {
                        userDoc.collection(COLLECTION_LISTEN_HISTORY).get().await()
                    }
                    val playCountsDeferred = async {
                        userDoc.collection(COLLECTION_PLAY_COUNTS).get().await()
                    }
                    val downloadsDeferred = async {
                        userDoc.collection(COLLECTION_DOWNLOADS_METADATA).get().await()
                    }

                    val likedSongs = linkedMapOf<String, RemoteLikedSong>()
                    for (doc in likedDeferred.await().documents) {
                        val parsed = parseLikedSong(doc.id, doc.data ?: emptyMap())
                        likedSongs[parsed.songId] = parsed
                    }

                    val playlists = linkedMapOf<String, RemotePlaylist>()
                    for (parsed in playlistsDeferred.await()) {
                        playlists[parsed.playlistId] = parsed
                    }

                    val preferences = parsePreferences(prefsDeferred.await().data)

                    val listenHistory = linkedMapOf<String, RemoteListenHistoryEvent>()
                    for (doc in historyDeferred.await().documents) {
                        val parsed = parseListenHistoryEvent(doc.id, doc.data ?: emptyMap())
                        listenHistory[parsed.eventId] = parsed
                    }

                    val playCounts = linkedMapOf<String, RemotePlayCount>()
                    for (doc in playCountsDeferred.await().documents) {
                        val parsed = parsePlayCount(doc.id, doc.data ?: emptyMap())
                        if (parsed != null) {
                            playCounts[parsed.entryId] = parsed
                        }
                    }

                    val downloadsMetadata = linkedMapOf<String, RemoteDownloadMetadata>()
                    for (doc in downloadsDeferred.await().documents) {
                        val parsed = parseDownloadMetadata(doc.id, doc.data ?: emptyMap())
                        downloadsMetadata[parsed.songId] = parsed
                    }

                    RemoteUserSnapshot(
                        likedSongs = likedSongs,
                        playlists = playlists,
                        preferences = preferences,
                        listenHistory = listenHistory,
                        playCounts = playCounts,
                        downloadsMetadata = downloadsMetadata,
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: CloudSyncException) {
            throw e
        } catch (e: Exception) {
            throw mapException(e)
        }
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
        if (likedSongs.isEmpty() &&
            playlists.isEmpty() &&
            preferences.isEmpty() &&
            listenHistory.isEmpty() &&
            playCounts.isEmpty() &&
            downloadsMetadata.isEmpty()
        ) {
            return
        }

        try {
            val userDoc = firestore.collection(COLLECTION_USERS).document(uid)
            val operations = mutableListOf<(WriteBatch) -> Unit>()

            for (song in likedSongs) {
                val ref = userDoc.collection(COLLECTION_LIKED_SONGS).document(song.songId)
                val payload = serializeLikedSong(song)
                operations += { batch -> batch.set(ref, payload) }
            }

            for (playlist in playlists) {
                val playlistRef = userDoc.collection(COLLECTION_PLAYLISTS).document(playlist.playlistId)
                val chunksRef = playlistRef.collection(COLLECTION_CHUNKS)
                val previousChunkDocs = runCatching { chunksRef.get().await().documents }.getOrNull().orEmpty()

                if (playlist.deleted || playlist.songs.size <= INLINE_SONG_LIMIT) {
                    val payload = serializePlaylist(playlist, inlineSongs = !playlist.deleted, chunkCount = 0)
                    operations += { batch -> batch.set(playlistRef, payload) }
                    for (staleChunk in previousChunkDocs) {
                        operations += { batch -> batch.delete(staleChunk.reference) }
                    }
                } else {
                    val chunks = playlist.songs.chunked(CHUNK_SIZE)
                    val payload = serializePlaylist(playlist, inlineSongs = false, chunkCount = chunks.size)
                    operations += { batch -> batch.set(playlistRef, payload) }
                    chunks.forEachIndexed { chunkIndex, chunkSongs ->
                        val chunkRef = chunksRef.document(chunkIndex.toString())
                        val chunkPayload = hashMapOf<String, Any?>(
                            FIELD_CHUNK_INDEX to chunkIndex,
                            FIELD_SONGS to chunkSongs.map(::serializePlaylistSong),
                        )
                        operations += { batch -> batch.set(chunkRef, chunkPayload) }
                    }
                    for (staleChunk in previousChunkDocs) {
                        val idx = staleChunk.id.toIntOrNull()
                        if (idx == null || idx >= chunks.size) {
                            operations += { batch -> batch.delete(staleChunk.reference) }
                        }
                    }
                }
            }

            if (preferences.isNotEmpty()) {
                val prefsRef = userDoc.collection(COLLECTION_PREFERENCES).document(DOC_APP_SETTINGS)
                val entriesMap = hashMapOf<String, Any?>()
                preferences.forEach { entry ->
                    if (!CloudSyncPreferencesCodec.isSyncableKeyName(entry.key)) return@forEach
                    entriesMap[entry.key] = hashMapOf<String, Any?>(
                        FIELD_TYPE to entry.type.name,
                        FIELD_VALUE to entry.value,
                        FIELD_UPDATED_AT to entry.updatedAt,
                    )
                }
                if (entriesMap.isNotEmpty()) {
                    val payload = hashMapOf<String, Any?>(
                        FIELD_ENTRIES to entriesMap,
                        FIELD_UPDATED_AT to (preferences.maxOfOrNull { it.updatedAt } ?: System.currentTimeMillis()),
                    )
                    operations += { batch -> batch.set(prefsRef, payload, SetOptions.merge()) }
                }
            }

            for (event in listenHistory) {
                val ref = userDoc.collection(COLLECTION_LISTEN_HISTORY).document(event.eventId)
                val payload = serializeListenHistoryEvent(event)
                operations += { batch -> batch.set(ref, payload) }
            }

            for (playCount in playCounts) {
                val ref = userDoc.collection(COLLECTION_PLAY_COUNTS).document(playCount.entryId)
                val payload = serializePlayCount(playCount)
                operations += { batch -> batch.set(ref, payload) }
            }

            for (downloadMeta in downloadsMetadata) {
                val ref = userDoc.collection(COLLECTION_DOWNLOADS_METADATA).document(downloadMeta.songId)
                val payload = serializeDownloadMetadata(downloadMeta)
                operations += { batch -> batch.set(ref, payload) }
            }

            // Firestore limits a single WriteBatch to 500 operations.
            for (chunk in operations.chunked(MAX_BATCH_OPERATIONS)) {
                executeWithNetworkRecovery {
                    val batch = firestore.batch()
                    chunk.forEach { op -> op(batch) }
                    batch.commit().await()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: CloudSyncException) {
            throw e
        } catch (e: Exception) {
            throw mapException(e)
        }
    }

    override fun observeUserChanges(
        uid: String,
        onRemoteChanged: () -> Unit,
        onError: (CloudSyncException) -> Unit,
    ): CloudSyncListenerHandle {
        val userDoc = firestore.collection(COLLECTION_USERS).document(uid)
        val registrations = mutableListOf<ListenerRegistration>()

        fun registerCollectionListener(collection: String) {
            val reg = userDoc.collection(collection).addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(mapException(error))
                    return@addSnapshotListener
                }
                if (snapshot != null && !snapshot.metadata.hasPendingWrites()) {
                    onRemoteChanged()
                }
            }
            registrations += reg
        }

        registerCollectionListener(COLLECTION_LIKED_SONGS)
        registerCollectionListener(COLLECTION_PLAYLISTS)
        registerCollectionListener(COLLECTION_LISTEN_HISTORY)
        registerCollectionListener(COLLECTION_PLAY_COUNTS)
        registerCollectionListener(COLLECTION_DOWNLOADS_METADATA)
        registrations += userDoc.collection(COLLECTION_PREFERENCES)
            .document(DOC_APP_SETTINGS)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(mapException(error))
                    return@addSnapshotListener
                }
                if (snapshot != null && snapshot.exists() && !snapshot.metadata.hasPendingWrites()) {
                    onRemoteChanged()
                }
            }

        return object : CloudSyncListenerHandle {
            override fun remove() {
                registrations.forEach { reg ->
                    runCatching { reg.remove() }
                        .onFailure { Timber.tag(TAG).w(it, "Error removing Firestore listener") }
                }
                registrations.clear()
            }
        }
    }

    private fun serializeLikedSong(song: RemoteLikedSong): Map<String, Any?> = hashMapOf(
        FIELD_SONG_ID to song.songId,
        FIELD_TITLE to song.title,
        FIELD_ARTISTS to song.artists.map { artist ->
            hashMapOf<String, Any?>(
                FIELD_ARTIST_ID to artist.id,
                FIELD_ARTIST_NAME to artist.name,
            )
        },
        FIELD_ALBUM_ID to song.albumId,
        FIELD_ALBUM_NAME to song.albumName,
        FIELD_DURATION to song.duration,
        FIELD_THUMBNAIL_URL to sanitizeRemoteThumbnail(song.thumbnailUrl),
        FIELD_EXPLICIT to song.explicit,
        FIELD_LIKED to song.liked,
        FIELD_LIKED_AT to song.likedAt,
        FIELD_UPDATED_AT to song.updatedAt,
        FIELD_DELETED to song.deleted,
    )

    private fun serializePlaylist(
        playlist: RemotePlaylist,
        inlineSongs: Boolean,
        chunkCount: Int,
    ): Map<String, Any?> = hashMapOf(
        FIELD_PLAYLIST_ID to playlist.playlistId,
        FIELD_NAME to playlist.name,
        FIELD_BROWSE_ID to playlist.browseId,
        FIELD_THUMBNAIL_URL to sanitizeRemoteThumbnail(playlist.thumbnailUrl),
        FIELD_IS_EDITABLE to playlist.isEditable,
        FIELD_IS_LOCAL to playlist.isLocal,
        FIELD_IS_AUTO_SYNC to playlist.isAutoSync,
        FIELD_CREATED_AT to playlist.createdAt,
        FIELD_UPDATED_AT to playlist.updatedAt,
        FIELD_DELETED to playlist.deleted,
        FIELD_DELETED_AT to playlist.deletedAt,
        FIELD_SONG_CHUNK_COUNT to chunkCount,
        FIELD_SONGS to if (inlineSongs) playlist.songs.map(::serializePlaylistSong) else emptyList<Any>(),
    )

    private fun serializePlaylistSong(song: RemotePlaylistSong): Map<String, Any?> = hashMapOf(
        FIELD_SONG_ID to song.songId,
        FIELD_POSITION to song.position,
        FIELD_SET_VIDEO_ID to song.setVideoId,
        FIELD_TITLE to song.title,
        FIELD_ARTISTS to song.artists.map { artist ->
            hashMapOf<String, Any?>(
                FIELD_ARTIST_ID to artist.id,
                FIELD_ARTIST_NAME to artist.name,
            )
        },
        FIELD_ALBUM_ID to song.albumId,
        FIELD_ALBUM_NAME to song.albumName,
        FIELD_DURATION to song.duration,
        FIELD_THUMBNAIL_URL to sanitizeRemoteThumbnail(song.thumbnailUrl),
        FIELD_EXPLICIT to song.explicit,
    )

    private fun parseLikedSong(docId: String, data: Map<String, Any?>): RemoteLikedSong {
        val liked = data[FIELD_LIKED] as? Boolean ?: true
        val deleted = (data[FIELD_DELETED] as? Boolean) ?: !liked
        val updatedAt = (data[FIELD_UPDATED_AT] as? Number)?.toLong()
            ?: (data[FIELD_SYNCED_AT_LEGACY] as? Number)?.toLong()
            ?: 0L
        val likedAt = (data[FIELD_LIKED_AT] as? Number)?.toLong() ?: updatedAt
        return RemoteLikedSong(
            songId = (data[FIELD_SONG_ID] as? String)?.takeIf { it.isNotBlank() } ?: docId,
            title = (data[FIELD_TITLE] as? String).orEmpty(),
            artists = parseArtists(data[FIELD_ARTISTS]),
            albumId = data[FIELD_ALBUM_ID] as? String,
            albumName = data[FIELD_ALBUM_NAME] as? String,
            duration = (data[FIELD_DURATION] as? Number)?.toInt() ?: -1,
            thumbnailUrl = sanitizeRemoteThumbnail(data[FIELD_THUMBNAIL_URL] as? String),
            explicit = data[FIELD_EXPLICIT] as? Boolean ?: false,
            liked = liked && !deleted,
            likedAt = likedAt,
            updatedAt = updatedAt,
            deleted = deleted,
        )
    }

    private fun serializeListenHistoryEvent(event: RemoteListenHistoryEvent): Map<String, Any?> = hashMapOf(
        FIELD_EVENT_ID to event.eventId,
        FIELD_SONG_ID to event.songId,
        FIELD_TIMESTAMP to event.timestamp,
        FIELD_PLAY_TIME to event.playTime,
        FIELD_TITLE to event.title,
        FIELD_ARTISTS to event.artists.map { artist ->
            hashMapOf<String, Any?>(
                FIELD_ARTIST_ID to artist.id,
                FIELD_ARTIST_NAME to artist.name,
            )
        },
        FIELD_ALBUM_ID to event.albumId,
        FIELD_ALBUM_NAME to event.albumName,
        FIELD_DURATION to event.duration,
        FIELD_THUMBNAIL_URL to sanitizeRemoteThumbnail(event.thumbnailUrl),
        FIELD_EXPLICIT to event.explicit,
        FIELD_UPDATED_AT to event.updatedAt,
        FIELD_DELETED to event.deleted,
    )

    private fun serializePlayCount(playCount: RemotePlayCount): Map<String, Any?> = hashMapOf(
        FIELD_ENTRY_ID to playCount.entryId,
        FIELD_SONG_ID to playCount.songId,
        FIELD_YEAR to playCount.year,
        FIELD_MONTH to playCount.month,
        FIELD_COUNT to playCount.count,
        FIELD_UPDATED_AT to playCount.updatedAt,
    )

    private fun serializeDownloadMetadata(meta: RemoteDownloadMetadata): Map<String, Any?> = hashMapOf(
        FIELD_SONG_ID to meta.songId,
        FIELD_TITLE to meta.title,
        FIELD_ARTISTS to meta.artists.map { artist ->
            hashMapOf<String, Any?>(
                FIELD_ARTIST_ID to artist.id,
                FIELD_ARTIST_NAME to artist.name,
            )
        },
        FIELD_ALBUM_ID to meta.albumId,
        FIELD_ALBUM_NAME to meta.albumName,
        FIELD_DURATION to meta.duration,
        FIELD_THUMBNAIL_URL to sanitizeRemoteThumbnail(meta.thumbnailUrl),
        FIELD_DOWNLOADED_AT to meta.downloadedAt,
        FIELD_UPDATED_AT to meta.updatedAt,
        FIELD_DELETED to meta.deleted,
    )

    private fun parseListenHistoryEvent(docId: String, data: Map<String, Any?>): RemoteListenHistoryEvent =
        RemoteListenHistoryEvent(
            eventId = (data[FIELD_EVENT_ID] as? String)?.takeIf { it.isNotBlank() } ?: docId,
            songId = (data[FIELD_SONG_ID] as? String).orEmpty(),
            timestamp = (data[FIELD_TIMESTAMP] as? Number)?.toLong() ?: 0L,
            playTime = (data[FIELD_PLAY_TIME] as? Number)?.toLong() ?: 0L,
            title = (data[FIELD_TITLE] as? String).orEmpty(),
            artists = parseArtists(data[FIELD_ARTISTS]),
            albumId = data[FIELD_ALBUM_ID] as? String,
            albumName = data[FIELD_ALBUM_NAME] as? String,
            duration = (data[FIELD_DURATION] as? Number)?.toInt() ?: -1,
            thumbnailUrl = sanitizeRemoteThumbnail(data[FIELD_THUMBNAIL_URL] as? String),
            explicit = data[FIELD_EXPLICIT] as? Boolean ?: false,
            updatedAt = (data[FIELD_UPDATED_AT] as? Number)?.toLong() ?: 0L,
            deleted = data[FIELD_DELETED] as? Boolean ?: false,
        )

    private fun parsePlayCount(docId: String, data: Map<String, Any?>): RemotePlayCount? {
        val songId = (data[FIELD_SONG_ID] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val year = (data[FIELD_YEAR] as? Number)?.toInt() ?: return null
        val month = (data[FIELD_MONTH] as? Number)?.toInt() ?: return null
        val count = (data[FIELD_COUNT] as? Number)?.toInt() ?: 0
        return RemotePlayCount(
            entryId = (data[FIELD_ENTRY_ID] as? String)?.takeIf { it.isNotBlank() } ?: docId,
            songId = songId,
            year = year,
            month = month,
            count = count.coerceAtLeast(0),
            updatedAt = (data[FIELD_UPDATED_AT] as? Number)?.toLong() ?: 0L,
        )
    }

    private fun parseDownloadMetadata(docId: String, data: Map<String, Any?>): RemoteDownloadMetadata {
        val updatedAt = (data[FIELD_UPDATED_AT] as? Number)?.toLong() ?: 0L
        return RemoteDownloadMetadata(
            songId = (data[FIELD_SONG_ID] as? String)?.takeIf { it.isNotBlank() } ?: docId,
            title = (data[FIELD_TITLE] as? String).orEmpty(),
            artists = parseArtists(data[FIELD_ARTISTS]),
            albumId = data[FIELD_ALBUM_ID] as? String,
            albumName = data[FIELD_ALBUM_NAME] as? String,
            duration = (data[FIELD_DURATION] as? Number)?.toInt() ?: -1,
            thumbnailUrl = sanitizeRemoteThumbnail(data[FIELD_THUMBNAIL_URL] as? String),
            downloadedAt = (data[FIELD_DOWNLOADED_AT] as? Number)?.toLong() ?: updatedAt,
            updatedAt = updatedAt,
            deleted = data[FIELD_DELETED] as? Boolean ?: false,
        )
    }

    private fun parsePlaylist(
        docId: String,
        data: Map<String, Any?>,
        chunkSongs: List<RemotePlaylistSong>,
    ): RemotePlaylist {
        val updatedAt = (data[FIELD_UPDATED_AT] as? Number)?.toLong()
            ?: (data[FIELD_SYNCED_AT_LEGACY] as? Number)?.toLong()
            ?: 0L
        val createdAt = (data[FIELD_CREATED_AT] as? Number)?.toLong() ?: updatedAt
        val songs = if (chunkSongs.isNotEmpty()) {
            chunkSongs
        } else {
            parsePlaylistSongs(data[FIELD_SONGS])
        }.sortedBy { it.position }
            .mapIndexed { index, entry -> entry.copy(position = index) }

        return RemotePlaylist(
            playlistId = (data[FIELD_PLAYLIST_ID] as? String)?.takeIf { it.isNotBlank() } ?: docId,
            name = (data[FIELD_NAME] as? String).orEmpty().ifBlank { "Untitled Playlist" },
            browseId = data[FIELD_BROWSE_ID] as? String,
            thumbnailUrl = sanitizeRemoteThumbnail(data[FIELD_THUMBNAIL_URL] as? String),
            isEditable = data[FIELD_IS_EDITABLE] as? Boolean ?: true,
            isLocal = data[FIELD_IS_LOCAL] as? Boolean ?: false,
            isAutoSync = data[FIELD_IS_AUTO_SYNC] as? Boolean ?: false,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deleted = data[FIELD_DELETED] as? Boolean ?: false,
            deletedAt = (data[FIELD_DELETED_AT] as? Number)?.toLong(),
            songs = songs,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun parsePlaylistSongs(raw: Any?): List<RemotePlaylistSong> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapIndexedNotNull { idx, item ->
            val map = item as? Map<String, Any?> ?: return@mapIndexedNotNull null
            val songId = (map[FIELD_SONG_ID] as? String)?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            RemotePlaylistSong(
                songId = songId,
                position = (map[FIELD_POSITION] as? Number)?.toInt() ?: idx,
                setVideoId = map[FIELD_SET_VIDEO_ID] as? String,
                title = (map[FIELD_TITLE] as? String).orEmpty(),
                artists = parseArtists(map[FIELD_ARTISTS]),
                albumId = map[FIELD_ALBUM_ID] as? String,
                albumName = map[FIELD_ALBUM_NAME] as? String,
                duration = (map[FIELD_DURATION] as? Number)?.toInt() ?: -1,
                thumbnailUrl = sanitizeRemoteThumbnail(map[FIELD_THUMBNAIL_URL] as? String),
                explicit = map[FIELD_EXPLICIT] as? Boolean ?: false,
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseArtists(raw: Any?): List<RemoteArtistRef> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            val map = item as? Map<String, Any?> ?: return@mapNotNull null
            val name = (map[FIELD_ARTIST_NAME] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RemoteArtistRef(
                id = (map[FIELD_ARTIST_ID] as? String)?.takeIf { it.isNotBlank() },
                name = name,
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parsePreferences(data: Map<String, Any?>?): Map<String, RemotePreferenceEntry> {
        if (data == null) return emptyMap()
        val entriesRaw = data[FIELD_ENTRIES] as? Map<String, Any?> ?: return emptyMap()
        val result = linkedMapOf<String, RemotePreferenceEntry>()
        entriesRaw.forEach { (key, rawEntry) ->
            if (!CloudSyncPreferencesCodec.isSyncableKeyName(key)) return@forEach
            val entryMap = rawEntry as? Map<String, Any?> ?: return@forEach
            val typeStr = entryMap[FIELD_TYPE] as? String ?: return@forEach
            val type = runCatching { PreferenceValueType.valueOf(typeStr) }.getOrNull() ?: return@forEach
            val value = entryMap[FIELD_VALUE] as? String ?: return@forEach
            val updatedAt = (entryMap[FIELD_UPDATED_AT] as? Number)?.toLong() ?: 0L
            result[key] = RemotePreferenceEntry(
                key = key,
                type = type,
                value = value,
                updatedAt = updatedAt,
            )
        }
        return result
    }

    private fun sanitizeRemoteThumbnail(url: String?): String? {
        val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            trimmed
        } else {
            null
        }
    }

    private suspend fun <T> executeWithNetworkRecovery(block: suspend () -> T): T {
        return try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: FirebaseFirestoreException) {
            if (e.code != FirebaseFirestoreException.Code.UNAVAILABLE) {
                throw e
            }
            Timber.tag(TAG).w(e, "Firestore UNAVAILABLE; attempting enableNetwork() before single retry")
            runCatching {
                withTimeoutOrNull(ENABLE_NETWORK_TIMEOUT_MS) {
                    firestore.enableNetwork().await()
                }
            }.onFailure { err ->
                Timber.tag(TAG).w(err, "firestore.enableNetwork() failed")
            }
            block()
        }
    }

    internal fun mapException(e: Exception): CloudSyncException {
        if (e is CloudSyncException) return e
        if (e is IOException) {
            Timber.tag(TAG).w(e, "Cloud sync IO error: %s", e.localizedMessage)
            return CloudSyncException(
                failureType = CloudSyncFailureType.NETWORK_OFFLINE,
                message = e.localizedMessage ?: "Network unavailable",
                cause = e,
            )
        }
        if (e is FirebaseFirestoreException) {
            val detail = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.code.name
            Timber.tag(TAG).e(e, "Firestore sync error code=%s detail=%s", e.code, detail)
            val type = when (e.code) {
                FirebaseFirestoreException.Code.UNAVAILABLE -> CloudSyncFailureType.NETWORK_OFFLINE
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> CloudSyncFailureType.TRANSIENT_SERVER
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> CloudSyncFailureType.AUTH_EXPIRED
                FirebaseFirestoreException.Code.PERMISSION_DENIED -> CloudSyncFailureType.PERMISSION_DENIED
                FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> CloudSyncFailureType.QUOTA_EXCEEDED
                FirebaseFirestoreException.Code.ABORTED,
                FirebaseFirestoreException.Code.INTERNAL,
                -> CloudSyncFailureType.TRANSIENT_SERVER

                else -> CloudSyncFailureType.UNKNOWN
            }
            val formattedMessage = if (detail.contains(e.code.name, ignoreCase = true)) {
                detail
            } else {
                "${e.code.name}: $detail"
            }
            return CloudSyncException(
                failureType = type,
                message = formattedMessage,
                cause = e,
            )
        }
        val cause = e.cause
        if (cause is Exception && cause !== e) {
            return mapException(cause)
        }
        return CloudSyncException(
            failureType = CloudSyncFailureType.UNKNOWN,
            message = e.localizedMessage ?: "Cloud sync error",
            cause = e,
        )
    }

    companion object {
        private const val TAG = "CloudSyncRemote"
        private const val ENABLE_NETWORK_TIMEOUT_MS = 3_000L

        private const val COLLECTION_USERS = "users"
        private const val COLLECTION_LIKED_SONGS = "liked_songs"
        private const val COLLECTION_PLAYLISTS = "playlists"
        private const val COLLECTION_PREFERENCES = "preferences"
        private const val COLLECTION_LISTEN_HISTORY = "listen_history"
        private const val COLLECTION_PLAY_COUNTS = "play_counts"
        private const val COLLECTION_DOWNLOADS_METADATA = "downloads_metadata"
        private const val COLLECTION_CHUNKS = "chunks"
        private const val DOC_APP_SETTINGS = "app_settings"

        private const val MAX_BATCH_OPERATIONS = 450
        private const val INLINE_SONG_LIMIT = 1200
        private const val CHUNK_SIZE = 1000

        private const val FIELD_SONG_ID = "songId"
        private const val FIELD_EVENT_ID = "eventId"
        private const val FIELD_TIMESTAMP = "timestamp"
        private const val FIELD_PLAY_TIME = "playTime"
        private const val FIELD_ENTRY_ID = "entryId"
        private const val FIELD_YEAR = "year"
        private const val FIELD_MONTH = "month"
        private const val FIELD_COUNT = "count"
        private const val FIELD_DOWNLOADED_AT = "downloadedAt"
        private const val FIELD_TITLE = "title"
        private const val FIELD_ARTISTS = "artists"
        private const val FIELD_ARTIST_ID = "id"
        private const val FIELD_ARTIST_NAME = "name"
        private const val FIELD_ALBUM_ID = "albumId"
        private const val FIELD_ALBUM_NAME = "albumName"
        private const val FIELD_DURATION = "duration"
        private const val FIELD_THUMBNAIL_URL = "thumbnailUrl"
        private const val FIELD_EXPLICIT = "explicit"
        private const val FIELD_LIKED = "liked"
        private const val FIELD_LIKED_AT = "likedAt"
        private const val FIELD_UPDATED_AT = "updatedAt"
        private const val FIELD_DELETED = "deleted"
        private const val FIELD_DELETED_AT = "deletedAt"
        private const val FIELD_SYNCED_AT_LEGACY = "syncedAt"

        private const val FIELD_PLAYLIST_ID = "playlistId"
        private const val FIELD_NAME = "name"
        private const val FIELD_BROWSE_ID = "browseId"
        private const val FIELD_IS_EDITABLE = "isEditable"
        private const val FIELD_IS_LOCAL = "isLocal"
        private const val FIELD_IS_AUTO_SYNC = "isAutoSync"
        private const val FIELD_CREATED_AT = "createdAt"
        private const val FIELD_SONGS = "songs"
        private const val FIELD_POSITION = "position"
        private const val FIELD_SET_VIDEO_ID = "setVideoId"
        private const val FIELD_SONG_CHUNK_COUNT = "songChunkCount"
        private const val FIELD_CHUNK_INDEX = "chunkIndex"

        private const val FIELD_ENTRIES = "entries"
        private const val FIELD_TYPE = "type"
        private const val FIELD_VALUE = "value"
    }
}
