/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.EventWithSong
import com.metrolist.music.db.entities.PlayCountEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSong
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.di.CloudSyncDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CloudSyncManager internal constructor(
    private val database: MusicDatabase,
    private val authProvider: CloudSyncAuthProvider,
    private val remoteDataSource: CloudSyncRemoteDataSource,
    private val metadataStore: CloudSyncMetadataStore,
    private val scheduler: CloudSyncScheduler,
    private val dataStore: DataStore<Preferences>,
    private val clock: () -> Long,
) {
    @Inject
    constructor(
        database: MusicDatabase,
        authProvider: CloudSyncAuthProvider,
        remoteDataSource: CloudSyncRemoteDataSource,
        metadataStore: CloudSyncMetadataStore,
        scheduler: CloudSyncScheduler,
        @CloudSyncDataStore dataStore: DataStore<Preferences>,
    ) : this(
        database = database,
        authProvider = authProvider,
        remoteDataSource = remoteDataSource,
        metadataStore = metadataStore,
        scheduler = scheduler,
        dataStore = dataStore,
        clock = { System.currentTimeMillis() },
    )

    private val _syncStatus = MutableStateFlow<CloudSyncStatus>(CloudSyncStatus.NotConnected)
    val syncStatus: StateFlow<CloudSyncStatus> = _syncStatus.asStateFlow()

    private val started = AtomicBoolean(false)
    private val suppressLocalObserverDepth = AtomicInteger(0)

    private val coordinatorMutex = Mutex()
    private val syncExecutionMutex = Mutex()
    private var activeSyncDeferred: CompletableDeferred<CloudSyncResult>? = null
    private var followUpSyncTrigger: SyncTrigger? = null

    private var lifecycleScope: CoroutineScope? = null
    private var authCollectionJob: Job? = null
    private var localObserverJob: Job? = null
    private var debounceSyncJob: Job? = null
    private var listenerHandle: CloudSyncListenerHandle? = null

    private fun isValidCloudUid(uid: String?): Boolean =
        !uid.isNullOrBlank() &&
            !uid.startsWith(com.metrolist.music.auth.UserSessionDataManager.LOCAL_GUEST_WORKSPACE_PREFIX)

    fun start(scope: CoroutineScope) {
        if (!remoteDataSource.isAvailable) {
            scheduler.cancelAll()
            _syncStatus.value = CloudSyncStatus.NotConnected
            return
        }
        if (!started.compareAndSet(false, true)) return
        lifecycleScope = scope
        authCollectionJob = scope.launch(Dispatchers.IO) {
            authProvider.currentUid
                .distinctUntilChanged()
                .collect { uid ->
                    if (isValidCloudUid(uid)) {
                        onUserSignedIn(uid!!, scope)
                    } else {
                        onUserSignedOut()
                    }
                }
        }
    }

    private suspend fun onUserSignedIn(uid: String, scope: CoroutineScope) {
        if (!remoteDataSource.isAvailable || !isValidCloudUid(uid)) {
            onUserSignedOut()
            return
        }
        stopSessionWatchers(resetStatusToNotConnected = false)
        val accountState = metadataStore.getAccountState(uid)
        _syncStatus.value = CloudSyncStatus.Ready(lastSyncedAt = accountState.lastSuccessfulSyncAt)

        scheduler.schedulePeriodicSync()

        listenerHandle = runCatching {
            remoteDataSource.observeUserChanges(
                uid = uid,
                onRemoteChanged = { scheduleDebouncedSync(SyncTrigger.REALTIME_REMOTE) },
                onError = { error -> handleRealtimeListenerError(uid, error) },
            )
        }.onFailure { error ->
            Timber.tag(TAG).e(error, "Failed to attach Firestore realtime listeners")
        }.getOrNull()

        startLocalChangeObserver(scope)

        // Trigger initial real bidirectional sync; syncStatus stays Ready until sync completes.
        scope.launch(Dispatchers.IO) {
            syncNow(SyncTrigger.SIGN_IN)
        }
    }

    private fun onUserSignedOut() {
        Timber.tag(TAG).i("Cloud sync user signed out; detaching listeners while preserving local library")
        stopSessionWatchers(resetStatusToNotConnected = true)
        scheduler.cancelAll()
    }

    private fun stopSessionWatchers(resetStatusToNotConnected: Boolean) {
        listenerHandle?.remove()
        listenerHandle = null
        localObserverJob?.cancel()
        localObserverJob = null
        debounceSyncJob?.cancel()
        debounceSyncJob = null
        if (resetStatusToNotConnected) {
            _syncStatus.value = CloudSyncStatus.NotConnected
        }
    }

    private fun startLocalChangeObserver(scope: CoroutineScope) {
        localObserverJob?.cancel()
        localObserverJob = scope.launch(Dispatchers.IO) {
            merge(
                database.likedSongsByCreateDateAsc().drop(1),
                database.playlistsByNameAsc().drop(1),
                database.events().drop(1),
                database.allPlayCountsFlow().drop(1),
                database.downloadedSongsByCreateDateAsc().drop(1),
                dataStore.data.drop(1),
            ).collect {
                if (suppressLocalObserverDepth.get() == 0 && authProvider.currentUidValue != null) {
                    scheduleDebouncedSync(SyncTrigger.LOCAL_CHANGE)
                }
            }
        }
    }

    private fun scheduleDebouncedSync(trigger: SyncTrigger) {
        if (!remoteDataSource.isAvailable) return
        val scope = lifecycleScope ?: return
        debounceSyncJob?.cancel()
        debounceSyncJob = scope.launch(Dispatchers.IO) {
            delay(LOCAL_CHANGE_DEBOUNCE_MS)
            if (remoteDataSource.isAvailable && authProvider.currentUidValue != null) {
                syncNow(trigger)
            }
        }
    }

    fun notifyLocalChange() {
        if (!remoteDataSource.isAvailable) return
        if (authProvider.currentUidValue != null) {
            scheduleDebouncedSync(SyncTrigger.LOCAL_CHANGE)
        }
    }

    private fun handleRealtimeListenerError(uid: String, error: CloudSyncException) {
        Timber.tag(TAG).w(error, "Realtime listener error (${error.failureType})")
        if (!remoteDataSource.isAvailable || authProvider.currentUidValue != uid) return
        val scope = lifecycleScope ?: return
        scope.launch(Dispatchers.IO) {
            val lastSynced = metadataStore.getAccountState(uid).lastSuccessfulSyncAt
            if (error.failureType.isRetryable) {
                scheduler.scheduleRetrySync()
            }
            if (!syncExecutionMutex.isLocked) {
                _syncStatus.value = CloudSyncStatus.Error(
                    message = formatFailureMessage(error.failureType, error.message),
                    failureType = error.failureType,
                    lastSyncedAt = lastSynced,
                    isRetryScheduled = error.failureType.isRetryable,
                )
            }
        }
    }

    /**
     * Executes a single-flight bidirectional sync between Room/DataStore and Firestore.
     * Concurrent invocations coalesce onto the running sync job so duplicate simultaneous
     * network syncs are prevented.
     */
    suspend fun syncNow(trigger: SyncTrigger = SyncTrigger.MANUAL): CloudSyncResult {
        if (!remoteDataSource.isAvailable) {
            scheduler.cancelAll()
            val message = "Cloud Sync is not available in this build."
            _syncStatus.value = CloudSyncStatus.Error(
                message = message,
                failureType = CloudSyncFailureType.UNKNOWN,
                lastSyncedAt = null,
                isRetryScheduled = false,
            )
            return CloudSyncResult(
                success = false,
                failureType = CloudSyncFailureType.UNKNOWN,
                errorMessage = message,
            )
        }
        val uid = authProvider.currentUidValue
        if (!isValidCloudUid(uid)) {
            scheduler.cancelAll()
            _syncStatus.value = CloudSyncStatus.NotConnected
            return CloudSyncResult(
                success = false,
                failureType = CloudSyncFailureType.NOT_SIGNED_IN,
                errorMessage = "Sign in to sync across devices",
            )
        }
        val validUid = uid!!

        val existingDeferred = coordinatorMutex.withLock {
            val active = activeSyncDeferred
            if (active != null) {
                if (trigger == SyncTrigger.LOCAL_CHANGE || trigger == SyncTrigger.REALTIME_REMOTE) {
                    followUpSyncTrigger = trigger
                }
                active
            } else {
                CompletableDeferred<CloudSyncResult>().also { created ->
                    activeSyncDeferred = created
                }.let { null }
            }
        }

        if (existingDeferred != null) {
            return existingDeferred.await()
        }

        val deferred = coordinatorMutex.withLock { activeSyncDeferred!! }
        return try {
            val result = withContext(Dispatchers.IO) {
                syncExecutionMutex.withLock {
                    executeSyncLocked(uid = validUid, trigger = trigger)
                }
            }
            deferred.complete(result)

            val followUp = coordinatorMutex.withLock {
                activeSyncDeferred = null
                followUpSyncTrigger.also { followUpSyncTrigger = null }
            }
            if (followUp != null && authProvider.currentUidValue == validUid) {
                syncNow(followUp)
            } else {
                result
            }
        } catch (t: Throwable) {
            coordinatorMutex.withLock {
                if (activeSyncDeferred === deferred) {
                    activeSyncDeferred = null
                    followUpSyncTrigger = null
                }
            }
            if (t is CancellationException) {
                deferred.cancel(t)
                throw t
            }
            val result = CloudSyncResult(
                success = false,
                failureType = CloudSyncFailureType.UNKNOWN,
                errorMessage = t.localizedMessage ?: "Cloud sync failed",
            )
            deferred.complete(result)
            result
        }
    }

    private suspend fun executeSyncLocked(uid: String, trigger: SyncTrigger): CloudSyncResult {
        val previousState = metadataStore.getAccountState(uid)
        val previousLastSyncedAt = previousState.lastSuccessfulSyncAt
        _syncStatus.value = CloudSyncStatus.Syncing(
            lastSyncedAt = previousLastSyncedAt,
            trigger = trigger,
        )

        val now = clock()
        var pushedLiked = 0
        var pulledLiked = 0
        var pushedPlaylists = 0
        var pulledPlaylists = 0
        var pushedPrefs = 0
        var pulledPrefs = 0

        try {
            // 1. Snapshot current local Room + DataStore state (excluding device-local audio files and sensitive keys)
            val localLikedEntities = database.likedSongEntitiesByNameAsc().filterNot { it.isLocal }
            val localLikedSongsFull = if (localLikedEntities.isEmpty()) {
                emptyMap()
            } else {
                database.getSongsByIds(localLikedEntities.map { it.id }).associateBy { it.id }
            }

            val localPlaylists = database.playlistEntitiesByNameAsc()
                .filter { !isVirtualSystemPlaylist(it.id) }
            val localPlaylistSongsMap = linkedMapOf<String, List<PlaylistSong>>()
            val localPlaylistHashes = linkedMapOf<String, String>()
            for (playlist in localPlaylists) {
                val syncableSongs = database.playlistSongsBlocking(playlist.id)
                    .filterNot { it.song.song.isLocal }
                    .sortedWith(compareBy({ it.map.position }, { it.map.id }))
                localPlaylistSongsMap[playlist.id] = syncableSongs
                localPlaylistHashes[playlist.id] = computeLocalPlaylistHash(playlist, syncableSongs)
            }

            val currentPrefsSnapshot = CloudSyncPreferencesCodec.readSyncablePreferences(dataStore.data.first())

            val localHistoryEvents = database.recentEventsBlocking(MAX_SYNCED_HISTORY_EVENTS)
                .filterNot { it.song.song.isLocal }
            val localPlayCounts = database.allPlayCountsBlocking()
            val localDownloadedSongs = database.downloadedSongsBlocking().filterNot { it.song.isLocal }

            // 2. Isolate previous account items on account switch so foreign cloud data is never leaked
            val baseState = metadataStore.prepareForAccountSwitch(
                newUid = uid,
                currentLocalLikedIds = localLikedEntities.map { it.id }.toSet(),
                currentLocalPlaylistHashes = localPlaylistHashes,
            )
            val foreignLiked = baseState.foreignLikedSongIds.toMutableSet()
            val foreignPlaylists = baseState.foreignPlaylistHashes.toMutableMap()

            // 3. Detect local edits and local deletions relative to last synced state
            val workingLiked = baseState.likedSongs.toMutableMap()
            val currentLikedById = localLikedEntities.associateBy { it.id }

            for ((songId, entity) in currentLikedById) {
                val prev = workingLiked[songId]
                if (songId in foreignLiked && prev == null) {
                    continue
                }
                val likedAtMillis = entity.likedDate?.toEpochMillis() ?: now
                if (prev == null) {
                    workingLiked[songId] = LocalLikedSongState(
                        liked = true,
                        likedAt = likedAtMillis,
                        updatedAt = maxOf(likedAtMillis, now),
                        deleted = false,
                        syncedToRemote = false,
                    )
                } else if (prev.deleted || !prev.liked) {
                    workingLiked[songId] = LocalLikedSongState(
                        liked = true,
                        likedAt = likedAtMillis,
                        updatedAt = maxOf(now, prev.updatedAt + 1),
                        deleted = false,
                        syncedToRemote = false,
                    )
                }
            }
            for ((songId, prev) in baseState.likedSongs) {
                if (!prev.deleted && prev.liked && songId !in currentLikedById) {
                    workingLiked[songId] = prev.copy(
                        liked = false,
                        updatedAt = maxOf(now, prev.updatedAt + 1),
                        deleted = true,
                        syncedToRemote = false,
                    )
                }
            }

            val workingPlaylists = baseState.playlists.toMutableMap()
            val currentPlaylistsById = localPlaylists.associateBy { it.id }

            for ((playlistId, playlist) in currentPlaylistsById) {
                val currentHash = localPlaylistHashes.getValue(playlistId)
                val foreignHash = foreignPlaylists[playlistId]
                val prev = workingPlaylists[playlistId]
                if (foreignHash != null && foreignHash == currentHash && prev == null) {
                    continue
                }
                if (foreignHash != null && foreignHash != currentHash) {
                    foreignPlaylists.remove(playlistId)
                }
                val entityTs = playlist.lastUpdateTime?.toEpochMillis()
                    ?: playlist.createdAt?.toEpochMillis()
                    ?: now
                if (prev == null) {
                    workingPlaylists[playlistId] = LocalPlaylistState(
                        contentHash = currentHash,
                        updatedAt = maxOf(entityTs, now),
                        deleted = false,
                        deletedAt = null,
                        syncedToRemote = false,
                    )
                } else if (prev.deleted) {
                    workingPlaylists[playlistId] = LocalPlaylistState(
                        contentHash = currentHash,
                        updatedAt = maxOf(now, prev.updatedAt + 1),
                        deleted = false,
                        deletedAt = null,
                        syncedToRemote = false,
                    )
                } else if (prev.contentHash != currentHash) {
                    workingPlaylists[playlistId] = LocalPlaylistState(
                        contentHash = currentHash,
                        updatedAt = maxOf(now, prev.updatedAt + 1, entityTs),
                        deleted = false,
                        deletedAt = null,
                        syncedToRemote = false,
                    )
                }
            }
            for ((playlistId, prev) in baseState.playlists) {
                if (!prev.deleted && playlistId !in currentPlaylistsById) {
                    val ts = maxOf(now, prev.updatedAt + 1)
                    workingPlaylists[playlistId] = prev.copy(
                        updatedAt = ts,
                        deleted = true,
                        deletedAt = ts,
                        syncedToRemote = false,
                    )
                }
            }

            val workingPrefs = baseState.preferences.toMutableMap()
            for ((key, currentValue) in currentPrefsSnapshot) {
                val prev = workingPrefs[key]
                if (prev == null) {
                    workingPrefs[key] = LocalPreferenceState(
                        type = currentValue.type,
                        value = currentValue.value,
                        updatedAt = now,
                        syncedToRemote = false,
                    )
                } else if (prev.type != currentValue.type || prev.value != currentValue.value) {
                    workingPrefs[key] = LocalPreferenceState(
                        type = currentValue.type,
                        value = currentValue.value,
                        updatedAt = maxOf(now, prev.updatedAt + 1),
                        syncedToRemote = false,
                    )
                }
            }

            val workingHistory = baseState.listenHistory.toMutableMap()
            val currentHistoryById = linkedMapOf<String, EventWithSong>()
            for (eventWithSong in localHistoryEvents) {
                val tsMillis = eventWithSong.event.timestamp.toEpochMillis()
                val eventId = "${eventWithSong.event.songId}_$tsMillis"
                currentHistoryById[eventId] = eventWithSong
                val prev = workingHistory[eventId]
                if (prev == null) {
                    workingHistory[eventId] = LocalListenHistoryState(
                        songId = eventWithSong.event.songId,
                        timestamp = tsMillis,
                        playTime = eventWithSong.event.playTime,
                        updatedAt = maxOf(tsMillis, now),
                        deleted = false,
                        syncedToRemote = false,
                    )
                } else if (prev.deleted || prev.playTime != eventWithSong.event.playTime) {
                    workingHistory[eventId] = prev.copy(
                        playTime = eventWithSong.event.playTime,
                        updatedAt = maxOf(now, prev.updatedAt + 1),
                        deleted = false,
                        syncedToRemote = false,
                    )
                }
            }
            val oldestWindowTimestamp = localHistoryEvents.minOfOrNull { it.event.timestamp.toEpochMillis() }
            for ((eventId, prev) in baseState.listenHistory) {
                val missingFromWindow = eventId !in currentHistoryById
                val clearedOrRemovedInsideWindow =
                    localHistoryEvents.isEmpty() ||
                        (oldestWindowTimestamp != null && prev.timestamp >= oldestWindowTimestamp)
                if (!prev.deleted && missingFromWindow && clearedOrRemovedInsideWindow) {
                    workingHistory[eventId] = prev.copy(
                        updatedAt = maxOf(now, prev.updatedAt + 1),
                        deleted = true,
                        syncedToRemote = false,
                    )
                }
            }

            val workingPlayCounts = baseState.playCounts.toMutableMap()
            val currentPlayCountsById = linkedMapOf<String, PlayCountEntity>()
            for (pc in localPlayCounts) {
                val entryId = "${pc.song}_${pc.year}_${pc.month}"
                currentPlayCountsById[entryId] = pc
                val prev = workingPlayCounts[entryId]
                if (prev == null || pc.count > prev.count) {
                    workingPlayCounts[entryId] = LocalPlayCountState(
                        songId = pc.song,
                        year = pc.year,
                        month = pc.month,
                        count = pc.count,
                        updatedAt = maxOf(now, (prev?.updatedAt ?: 0L) + 1),
                        syncedToRemote = false,
                    )
                }
            }

            val workingDownloads = baseState.downloadsMetadata.toMutableMap()
            val currentDownloadsById = localDownloadedSongs.associateBy { it.id }
            for ((songId, song) in currentDownloadsById) {
                val downloadedAt = song.song.dateDownload?.toEpochMillis() ?: now
                val prev = workingDownloads[songId]
                if (prev == null || prev.deleted) {
                    workingDownloads[songId] = LocalDownloadMetadataState(
                        downloadedAt = downloadedAt,
                        updatedAt = maxOf(downloadedAt, now, (prev?.updatedAt ?: 0L) + 1),
                        deleted = false,
                        syncedToRemote = false,
                    )
                }
            }
            for ((songId, prev) in baseState.downloadsMetadata) {
                if (!prev.deleted && songId !in currentDownloadsById) {
                    workingDownloads[songId] = prev.copy(
                        updatedAt = maxOf(now, prev.updatedAt + 1),
                        deleted = true,
                        syncedToRemote = false,
                    )
                }
            }

            // 4. Fetch remote snapshot (revalidate session first)
            if (authProvider.currentUidValue != uid || !isValidCloudUid(uid)) {
                throw CloudSyncException(
                    CloudSyncFailureType.AUTH_EXPIRED,
                    "Signed-in account changed before sync",
                )
            }
            val remoteSnapshot = remoteDataSource.fetchUserSnapshot(uid)

            // Verify account didn't change mid-network call
            if (authProvider.currentUidValue != uid) {
                throw CloudSyncException(
                    CloudSyncFailureType.AUTH_EXPIRED,
                    "Signed-in account changed during sync",
                )
            }

            // 5. Reconcile conflicts
            val outgoingLikedSongs = mutableListOf<RemoteLikedSong>()
            val incomingLikedToApply = mutableListOf<RemoteLikedSong>()

            val allLikedSongIds = workingLiked.keys + remoteSnapshot.likedSongs.keys
            for (songId in allLikedSongIds) {
                val local = workingLiked[songId]
                val remote = remoteSnapshot.likedSongs[songId]

                when {
                    local != null && remote == null -> {
                        if (!local.deleted && local.liked) {
                            val song = localLikedSongsFull[songId]
                            val entity = currentLikedById[songId]
                            if (song != null || entity != null) {
                                outgoingLikedSongs += buildRemoteLikedSong(
                                    songId = songId,
                                    entity = song?.song ?: entity!!,
                                    artists = song?.orderedArtists.orEmpty(),
                                    liked = true,
                                    likedAt = local.likedAt,
                                    updatedAt = local.updatedAt,
                                    deleted = false,
                                )
                            }
                        } else {
                            workingLiked[songId] = local.copy(syncedToRemote = true)
                        }
                    }

                    local == null && remote != null -> {
                        foreignLiked.remove(songId)
                        if (!remote.deleted && remote.liked) {
                            incomingLikedToApply += remote
                            workingLiked[songId] = LocalLikedSongState(
                                liked = true,
                                likedAt = remote.likedAt,
                                updatedAt = remote.updatedAt,
                                deleted = false,
                                syncedToRemote = true,
                            )
                        } else {
                            workingLiked[songId] = LocalLikedSongState(
                                liked = false,
                                likedAt = remote.likedAt,
                                updatedAt = remote.updatedAt,
                                deleted = true,
                                syncedToRemote = true,
                            )
                        }
                    }

                    local != null && remote != null -> {
                        val sameState = local.deleted == remote.deleted && local.liked == remote.liked
                        if (sameState) {
                            workingLiked[songId] = local.copy(
                                updatedAt = maxOf(local.updatedAt, remote.updatedAt),
                                syncedToRemote = true,
                            )
                        } else {
                            val localWins = compareLikedConflict(local, remote) > 0
                            if (localWins) {
                                val song = localLikedSongsFull[songId]
                                val entity = currentLikedById[songId]
                                outgoingLikedSongs += if (!local.deleted && local.liked && (song != null || entity != null)) {
                                    buildRemoteLikedSong(
                                        songId = songId,
                                        entity = song?.song ?: entity!!,
                                        artists = song?.orderedArtists.orEmpty(),
                                        liked = true,
                                        likedAt = local.likedAt,
                                        updatedAt = local.updatedAt,
                                        deleted = false,
                                    )
                                } else {
                                    RemoteLikedSong(
                                        songId = songId,
                                        title = remote.title,
                                        artists = remote.artists,
                                        albumId = remote.albumId,
                                        albumName = remote.albumName,
                                        duration = remote.duration,
                                        thumbnailUrl = remote.thumbnailUrl,
                                        explicit = remote.explicit,
                                        liked = false,
                                        likedAt = local.likedAt,
                                        updatedAt = local.updatedAt,
                                        deleted = true,
                                    )
                                }
                            } else {
                                incomingLikedToApply += remote
                                workingLiked[songId] = LocalLikedSongState(
                                    liked = !remote.deleted && remote.liked,
                                    likedAt = remote.likedAt,
                                    updatedAt = remote.updatedAt,
                                    deleted = remote.deleted || !remote.liked,
                                    syncedToRemote = true,
                                )
                            }
                        }
                    }
                }
            }

            val outgoingPlaylists = mutableListOf<RemotePlaylist>()
            val incomingPlaylistsToApply = mutableListOf<RemotePlaylist>()
            val allPlaylistIds = workingPlaylists.keys + remoteSnapshot.playlists.keys

            for (playlistId in allPlaylistIds) {
                if (isVirtualSystemPlaylist(playlistId)) continue
                val local = workingPlaylists[playlistId]
                val remote = remoteSnapshot.playlists[playlistId]

                when {
                    local != null && remote == null -> {
                        if (!local.deleted) {
                            val entity = currentPlaylistsById[playlistId]
                            if (entity != null) {
                                val songs = localPlaylistSongsMap[playlistId].orEmpty()
                                outgoingPlaylists += buildRemotePlaylist(
                                    entity = entity,
                                    songs = songs,
                                    updatedAt = local.updatedAt,
                                )
                            }
                        } else {
                            workingPlaylists[playlistId] = local.copy(syncedToRemote = true)
                        }
                    }

                    local == null && remote != null -> {
                        foreignPlaylists.remove(playlistId)
                        if (!remote.deleted) {
                            incomingPlaylistsToApply += remote
                            workingPlaylists[playlistId] = LocalPlaylistState(
                                contentHash = computeRemotePlaylistHash(remote),
                                updatedAt = remote.updatedAt,
                                deleted = false,
                                deletedAt = null,
                                syncedToRemote = true,
                            )
                        } else {
                            workingPlaylists[playlistId] = LocalPlaylistState(
                                contentHash = "",
                                updatedAt = remote.updatedAt,
                                deleted = true,
                                deletedAt = remote.deletedAt ?: remote.updatedAt,
                                syncedToRemote = true,
                            )
                        }
                    }

                    local != null && remote != null -> {
                        val remoteHash = computeRemotePlaylistHash(remote)
                        val identical =
                            local.deleted == remote.deleted &&
                                (local.deleted || local.contentHash == remoteHash)
                        if (identical) {
                            workingPlaylists[playlistId] = local.copy(
                                updatedAt = maxOf(local.updatedAt, remote.updatedAt),
                                syncedToRemote = true,
                            )
                        } else {
                            val localWins = comparePlaylistConflict(local, remote, remoteHash) > 0
                            if (localWins) {
                                if (local.deleted) {
                                    outgoingPlaylists += RemotePlaylist(
                                        playlistId = playlistId,
                                        name = remote.name,
                                        updatedAt = local.updatedAt,
                                        deleted = true,
                                        deletedAt = local.deletedAt ?: local.updatedAt,
                                        songs = emptyList(),
                                    )
                                } else {
                                    val entity = currentPlaylistsById[playlistId]
                                    if (entity != null) {
                                        outgoingPlaylists += buildRemotePlaylist(
                                            entity = entity,
                                            songs = localPlaylistSongsMap[playlistId].orEmpty(),
                                            updatedAt = local.updatedAt,
                                        )
                                    }
                                }
                            } else {
                                incomingPlaylistsToApply += remote
                                workingPlaylists[playlistId] = LocalPlaylistState(
                                    contentHash = if (remote.deleted) "" else remoteHash,
                                    updatedAt = remote.updatedAt,
                                    deleted = remote.deleted,
                                    deletedAt = if (remote.deleted) (remote.deletedAt ?: remote.updatedAt) else null,
                                    syncedToRemote = true,
                                )
                            }
                        }
                    }
                }
            }

            val outgoingPreferences = mutableListOf<RemotePreferenceEntry>()
            val incomingPreferencesToApply = linkedMapOf<String, SyncPreferenceValue>()
            val allPrefKeys = (workingPrefs.keys + remoteSnapshot.preferences.keys)
                .filter { CloudSyncPreferencesCodec.isSyncableKeyName(it) }

            for (key in allPrefKeys) {
                val local = workingPrefs[key]
                val remote = remoteSnapshot.preferences[key]
                when {
                    local != null && remote == null -> {
                        outgoingPreferences += RemotePreferenceEntry(
                            key = key,
                            type = local.type,
                            value = local.value,
                            updatedAt = local.updatedAt,
                        )
                    }

                    local == null && remote != null -> {
                        incomingPreferencesToApply[key] = SyncPreferenceValue(remote.type, remote.value)
                        workingPrefs[key] = LocalPreferenceState(
                            type = remote.type,
                            value = remote.value,
                            updatedAt = remote.updatedAt,
                            syncedToRemote = true,
                        )
                    }

                    local != null && remote != null -> {
                        if (local.type == remote.type && local.value == remote.value) {
                            workingPrefs[key] = local.copy(
                                updatedAt = maxOf(local.updatedAt, remote.updatedAt),
                                syncedToRemote = true,
                            )
                        } else {
                            val localWins = comparePreferenceConflict(local, remote) > 0
                            if (localWins) {
                                outgoingPreferences += RemotePreferenceEntry(
                                    key = key,
                                    type = local.type,
                                    value = local.value,
                                    updatedAt = local.updatedAt,
                                )
                            } else {
                                incomingPreferencesToApply[key] = SyncPreferenceValue(remote.type, remote.value)
                                workingPrefs[key] = LocalPreferenceState(
                                    type = remote.type,
                                    value = remote.value,
                                    updatedAt = remote.updatedAt,
                                    syncedToRemote = true,
                                )
                            }
                        }
                    }
                }
            }

            val outgoingHistory = mutableListOf<RemoteListenHistoryEvent>()
            val incomingHistoryToApply = mutableListOf<RemoteListenHistoryEvent>()
            val allHistoryIds = workingHistory.keys + remoteSnapshot.listenHistory.keys
            for (eventId in allHistoryIds) {
                val local = workingHistory[eventId]
                val remote = remoteSnapshot.listenHistory[eventId]
                when {
                    local != null && remote == null -> {
                        if (!local.deleted) {
                            val eventWithSong = currentHistoryById[eventId]
                            if (eventWithSong != null) {
                                outgoingHistory += buildRemoteListenHistoryEvent(eventId, eventWithSong, local.updatedAt)
                            }
                        } else {
                            workingHistory[eventId] = local.copy(syncedToRemote = true)
                        }
                    }

                    local == null && remote != null -> {
                        if (!remote.deleted && remote.songId.isNotBlank()) {
                            incomingHistoryToApply += remote
                            workingHistory[eventId] = LocalListenHistoryState(
                                songId = remote.songId,
                                timestamp = remote.timestamp,
                                playTime = remote.playTime,
                                updatedAt = remote.updatedAt,
                                deleted = false,
                                syncedToRemote = true,
                            )
                        } else {
                            workingHistory[eventId] = LocalListenHistoryState(
                                songId = remote.songId,
                                timestamp = remote.timestamp,
                                playTime = remote.playTime,
                                updatedAt = remote.updatedAt,
                                deleted = true,
                                syncedToRemote = true,
                            )
                        }
                    }

                    local != null && remote != null -> {
                        val sameState = local.deleted == remote.deleted && local.playTime == remote.playTime
                        if (sameState) {
                            workingHistory[eventId] = local.copy(
                                updatedAt = maxOf(local.updatedAt, remote.updatedAt),
                                syncedToRemote = true,
                            )
                        } else {
                            val localWins = compareHistoryConflict(local, remote) > 0
                            if (localWins) {
                                val eventWithSong = currentHistoryById[eventId]
                                outgoingHistory += if (!local.deleted && eventWithSong != null) {
                                    buildRemoteListenHistoryEvent(eventId, eventWithSong, local.updatedAt)
                                } else {
                                    remote.copy(updatedAt = local.updatedAt, deleted = true)
                                }
                            } else {
                                incomingHistoryToApply += remote
                                workingHistory[eventId] = LocalListenHistoryState(
                                    songId = remote.songId,
                                    timestamp = remote.timestamp,
                                    playTime = remote.playTime,
                                    updatedAt = remote.updatedAt,
                                    deleted = remote.deleted,
                                    syncedToRemote = true,
                                )
                            }
                        }
                    }
                }
            }

            val outgoingPlayCounts = mutableListOf<RemotePlayCount>()
            val incomingPlayCountsToApply = mutableListOf<RemotePlayCount>()
            val allPlayCountIds = workingPlayCounts.keys + remoteSnapshot.playCounts.keys
            for (entryId in allPlayCountIds) {
                val local = workingPlayCounts[entryId]
                val remote = remoteSnapshot.playCounts[entryId]
                when {
                    local != null && remote == null -> {
                        if (local.count > 0) {
                            outgoingPlayCounts += RemotePlayCount(
                                entryId = entryId,
                                songId = local.songId,
                                year = local.year,
                                month = local.month,
                                count = local.count,
                                updatedAt = local.updatedAt,
                            )
                        }
                    }

                    local == null && remote != null -> {
                        if (remote.count > 0 && remote.songId.isNotBlank()) {
                            incomingPlayCountsToApply += remote
                            workingPlayCounts[entryId] = LocalPlayCountState(
                                songId = remote.songId,
                                year = remote.year,
                                month = remote.month,
                                count = remote.count,
                                updatedAt = remote.updatedAt,
                                syncedToRemote = true,
                            )
                        }
                    }

                    local != null && remote != null -> {
                        when {
                            local.count > remote.count -> {
                                outgoingPlayCounts += RemotePlayCount(
                                    entryId = entryId,
                                    songId = local.songId,
                                    year = local.year,
                                    month = local.month,
                                    count = local.count,
                                    updatedAt = maxOf(local.updatedAt, remote.updatedAt + 1),
                                )
                            }

                            remote.count > local.count -> {
                                incomingPlayCountsToApply += remote
                                workingPlayCounts[entryId] = local.copy(
                                    count = remote.count,
                                    updatedAt = maxOf(local.updatedAt, remote.updatedAt),
                                    syncedToRemote = true,
                                )
                            }

                            else -> {
                                workingPlayCounts[entryId] = local.copy(
                                    updatedAt = maxOf(local.updatedAt, remote.updatedAt),
                                    syncedToRemote = true,
                                )
                            }
                        }
                    }
                }
            }

            val outgoingDownloadsMetadata = mutableListOf<RemoteDownloadMetadata>()
            val incomingDownloadsMetadataToApply = mutableListOf<RemoteDownloadMetadata>()
            val allDownloadIds = workingDownloads.keys + remoteSnapshot.downloadsMetadata.keys
            for (songId in allDownloadIds) {
                val local = workingDownloads[songId]
                val remote = remoteSnapshot.downloadsMetadata[songId]
                when {
                    local != null && remote == null -> {
                        if (!local.deleted) {
                            val song = currentDownloadsById[songId]
                            if (song != null) {
                                outgoingDownloadsMetadata += buildRemoteDownloadMetadata(song, local)
                            }
                        } else {
                            workingDownloads[songId] = local.copy(syncedToRemote = true)
                        }
                    }

                    local == null && remote != null -> {
                        if (!remote.deleted) {
                            incomingDownloadsMetadataToApply += remote
                        }
                        workingDownloads[songId] = LocalDownloadMetadataState(
                            downloadedAt = remote.downloadedAt,
                            updatedAt = remote.updatedAt,
                            deleted = remote.deleted,
                            syncedToRemote = true,
                        )
                    }

                    local != null && remote != null -> {
                        if (local.deleted == remote.deleted) {
                            workingDownloads[songId] = local.copy(
                                updatedAt = maxOf(local.updatedAt, remote.updatedAt),
                                syncedToRemote = true,
                            )
                        } else {
                            val localWins = compareDownloadConflict(local, remote) > 0
                            if (localWins) {
                                val song = currentDownloadsById[songId]
                                outgoingDownloadsMetadata += if (!local.deleted && song != null) {
                                    buildRemoteDownloadMetadata(song, local)
                                } else {
                                    remote.copy(updatedAt = local.updatedAt, deleted = true)
                                }
                            } else {
                                if (!remote.deleted) {
                                    incomingDownloadsMetadataToApply += remote
                                }
                                workingDownloads[songId] = LocalDownloadMetadataState(
                                    downloadedAt = remote.downloadedAt,
                                    updatedAt = remote.updatedAt,
                                    deleted = remote.deleted,
                                    syncedToRemote = true,
                                )
                            }
                        }
                    }
                }
            }

            // 6. Apply incoming changes locally inside suppressed observer block so we do not bounce back
            withSuppressedLocalObserver {
                if (incomingLikedToApply.isNotEmpty() ||
                    incomingPlaylistsToApply.isNotEmpty() ||
                    incomingHistoryToApply.isNotEmpty() ||
                    incomingPlayCountsToApply.isNotEmpty() ||
                    incomingDownloadsMetadataToApply.isNotEmpty()
                ) {
                    database.withTransaction {
                        applyIncomingLikedSongs(incomingLikedToApply)
                        applyIncomingPlaylists(incomingPlaylistsToApply)
                        applyIncomingListenHistory(incomingHistoryToApply)
                        applyIncomingPlayCounts(incomingPlayCountsToApply)
                        applyIncomingDownloadsMetadata(incomingDownloadsMetadataToApply)
                    }
                }
                if (incomingPreferencesToApply.isNotEmpty()) {
                    CloudSyncPreferencesCodec.applySyncedPreferences(dataStore, incomingPreferencesToApply)
                }
            }

            pulledLiked = incomingLikedToApply.size
            pulledPlaylists = incomingPlaylistsToApply.size
            pulledPrefs = incomingPreferencesToApply.size

            // 7. Push outgoing mutations and await completion BEFORE marking sync as successful
            if (outgoingLikedSongs.isNotEmpty() ||
                outgoingPlaylists.isNotEmpty() ||
                outgoingPreferences.isNotEmpty() ||
                outgoingHistory.isNotEmpty() ||
                outgoingPlayCounts.isNotEmpty() ||
                outgoingDownloadsMetadata.isNotEmpty()
            ) {
                if (authProvider.currentUidValue != uid || !isValidCloudUid(uid)) {
                    throw CloudSyncException(
                        CloudSyncFailureType.AUTH_EXPIRED,
                        "Signed-in account changed before uploading changes",
                    )
                }
                remoteDataSource.applyMutations(
                    uid = uid,
                    likedSongs = outgoingLikedSongs,
                    playlists = outgoingPlaylists,
                    preferences = outgoingPreferences,
                    listenHistory = outgoingHistory,
                    playCounts = outgoingPlayCounts,
                    downloadsMetadata = outgoingDownloadsMetadata,
                )
            }

            pushedLiked = outgoingLikedSongs.size
            pushedPlaylists = outgoingPlaylists.size
            pushedPrefs = outgoingPreferences.size

            // Mark outgoing items syncedToRemote = true
            outgoingLikedSongs.forEach { pushed ->
                workingLiked[pushed.songId] = LocalLikedSongState(
                    liked = pushed.liked && !pushed.deleted,
                    likedAt = pushed.likedAt,
                    updatedAt = pushed.updatedAt,
                    deleted = pushed.deleted,
                    syncedToRemote = true,
                )
            }
            outgoingPlaylists.forEach { pushed ->
                workingPlaylists[pushed.playlistId] = LocalPlaylistState(
                    contentHash = if (pushed.deleted) "" else computeRemotePlaylistHash(pushed),
                    updatedAt = pushed.updatedAt,
                    deleted = pushed.deleted,
                    deletedAt = pushed.deletedAt,
                    syncedToRemote = true,
                )
            }
            outgoingPreferences.forEach { pushed ->
                workingPrefs[pushed.key] = LocalPreferenceState(
                    type = pushed.type,
                    value = pushed.value,
                    updatedAt = pushed.updatedAt,
                    syncedToRemote = true,
                )
            }
            outgoingHistory.forEach { pushed ->
                workingHistory[pushed.eventId] = LocalListenHistoryState(
                    songId = pushed.songId,
                    timestamp = pushed.timestamp,
                    playTime = pushed.playTime,
                    updatedAt = pushed.updatedAt,
                    deleted = pushed.deleted,
                    syncedToRemote = true,
                )
            }
            outgoingPlayCounts.forEach { pushed ->
                workingPlayCounts[pushed.entryId] = LocalPlayCountState(
                    songId = pushed.songId,
                    year = pushed.year,
                    month = pushed.month,
                    count = pushed.count,
                    updatedAt = pushed.updatedAt,
                    syncedToRemote = true,
                )
            }
            outgoingDownloadsMetadata.forEach { pushed ->
                workingDownloads[pushed.songId] = LocalDownloadMetadataState(
                    downloadedAt = pushed.downloadedAt,
                    updatedAt = pushed.updatedAt,
                    deleted = pushed.deleted,
                    syncedToRemote = true,
                )
            }

            val boundedHistory = workingHistory.entries
                .sortedByDescending { it.value.timestamp }
                .take(MAX_SYNCED_HISTORY_EVENTS * 2)
                .associate { it.key to it.value }

            val completedAt = clock()
            metadataStore.updateAccountState(uid) {
                AccountSyncState(
                    lastSuccessfulSyncAt = completedAt,
                    lastError = null,
                    likedSongs = workingLiked,
                    playlists = workingPlaylists,
                    preferences = workingPrefs,
                    listenHistory = boundedHistory,
                    playCounts = workingPlayCounts,
                    downloadsMetadata = workingDownloads,
                    foreignLikedSongIds = foreignLiked,
                    foreignPlaylistHashes = foreignPlaylists,
                )
            }

            if (authProvider.currentUidValue == uid) {
                _syncStatus.value = CloudSyncStatus.Synced(lastSyncedAt = completedAt)
            } else {
                _syncStatus.value = CloudSyncStatus.NotConnected
            }

            return CloudSyncResult(
                success = true,
                syncedAt = completedAt,
                pushedLikedSongs = pushedLiked,
                pulledLikedSongs = pulledLiked,
                pushedPlaylists = pushedPlaylists,
                pulledPlaylists = pulledPlaylists,
                pushedPreferences = pushedPrefs,
                pulledPreferences = pulledPrefs,
                pushedHistoryEvents = outgoingHistory.size,
                pulledHistoryEvents = incomingHistoryToApply.size,
                pushedPlayCounts = outgoingPlayCounts.size,
                pulledPlayCounts = incomingPlayCountsToApply.size,
                pushedDownloadsMetadata = outgoingDownloadsMetadata.size,
                pulledDownloadsMetadata = incomingDownloadsMetadataToApply.size,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val syncException = e as? CloudSyncException ?: CloudSyncException(
                failureType = CloudSyncFailureType.UNKNOWN,
                message = e.localizedMessage ?: "Cloud sync failed",
                cause = e,
            )
            val displayMessage = formatFailureMessage(syncException.failureType, syncException.message)
            Timber.tag(TAG).e(syncException, "Cloud sync failed (${syncException.failureType}): $displayMessage")

            runCatching {
                metadataStore.updateAccountState(uid, markAsLastAccount = false) { state ->
                    state.copy(lastError = displayMessage)
                }
            }

            if (syncException.failureType.isRetryable && authProvider.currentUidValue == uid) {
                scheduler.scheduleRetrySync()
            }

            if (authProvider.currentUidValue == uid) {
                _syncStatus.value = CloudSyncStatus.Error(
                    message = displayMessage,
                    failureType = syncException.failureType,
                    lastSyncedAt = previousLastSyncedAt,
                    isRetryScheduled = syncException.failureType.isRetryable,
                )
            } else {
                _syncStatus.value = CloudSyncStatus.NotConnected
            }

            return CloudSyncResult(
                success = false,
                syncedAt = previousLastSyncedAt,
                failureType = syncException.failureType,
                errorMessage = displayMessage,
            )
        }
    }

    private suspend inline fun withSuppressedLocalObserver(block: () -> Unit) {
        suppressLocalObserverDepth.incrementAndGet()
        try {
            block()
        } finally {
            suppressLocalObserverDepth.decrementAndGet()
        }
    }

    private suspend fun applyIncomingLikedSongs(items: List<RemoteLikedSong>) {
        for (remote in items) {
            val existing = database.songEntity(remote.songId)
            val shouldBeLiked = remote.liked && !remote.deleted
            if (shouldBeLiked) {
                val likedDate = epochMillisToLocalDateTime(remote.likedAt.takeIf { it > 0L } ?: remote.updatedAt)
                if (existing == null) {
                    ensureSongAndArtistsExist(
                        songId = remote.songId,
                        title = remote.title.ifBlank { DEFAULT_SONG_TITLE },
                        duration = remote.duration,
                        thumbnailUrl = remote.thumbnailUrl,
                        albumId = remote.albumId,
                        albumName = remote.albumName,
                        explicit = remote.explicit,
                        artists = remote.artists,
                        liked = true,
                        likedDate = likedDate,
                        inLibrary = likedDate,
                    )
                } else {
                    database.update(
                        existing.copy(
                            liked = true,
                            likedDate = existing.likedDate ?: likedDate,
                            inLibrary = existing.inLibrary ?: likedDate,
                            title = existing.title.ifBlank { remote.title.ifBlank { DEFAULT_SONG_TITLE } },
                            thumbnailUrl = existing.thumbnailUrl ?: remote.thumbnailUrl,
                            albumId = existing.albumId ?: remote.albumId,
                            albumName = existing.albumName ?: remote.albumName,
                            duration = if (existing.duration > 0) existing.duration else remote.duration,
                        ),
                    )
                    if (database.songArtistMap(remote.songId).isEmpty() && remote.artists.isNotEmpty()) {
                        insertArtistsForSong(remote.songId, remote.artists)
                    }
                }
            } else if (existing != null && existing.liked) {
                database.update(
                    existing.copy(
                        liked = false,
                        likedDate = null,
                    ),
                )
            }
        }
    }

    private suspend fun applyIncomingPlaylists(items: List<RemotePlaylist>) {
        for (remote in items) {
            val existing = database.playlistEntitiesByNameAsc().firstOrNull { it.id == remote.playlistId }
            if (remote.deleted) {
                if (existing != null) {
                    database.clearPlaylist(remote.playlistId)
                    database.delete(existing)
                }
                continue
            }

            val createdDateTime = epochMillisToLocalDateTime(remote.createdAt.takeIf { it > 0L } ?: remote.updatedAt)
            val updatedDateTime = epochMillisToLocalDateTime(remote.updatedAt)

            if (existing == null) {
                database.insert(
                    PlaylistEntity(
                        id = remote.playlistId,
                        name = remote.name.ifBlank { DEFAULT_PLAYLIST_NAME },
                        browseId = remote.browseId,
                        createdAt = createdDateTime,
                        lastUpdateTime = updatedDateTime,
                        isEditable = remote.isEditable,
                        bookmarkedAt = createdDateTime,
                        remoteSongCount = remote.songs.size,
                        thumbnailUrl = remote.thumbnailUrl,
                        isLocal = remote.isLocal,
                        isAutoSync = remote.isAutoSync,
                    ),
                )
            } else {
                database.update(
                    existing.copy(
                        name = remote.name.ifBlank { existing.name },
                        browseId = remote.browseId ?: existing.browseId,
                        lastUpdateTime = updatedDateTime,
                        isEditable = remote.isEditable,
                        bookmarkedAt = existing.bookmarkedAt ?: createdDateTime,
                        remoteSongCount = remote.songs.size,
                        thumbnailUrl = remote.thumbnailUrl ?: existing.thumbnailUrl,
                        isLocal = remote.isLocal,
                        isAutoSync = remote.isAutoSync,
                    ),
                )
            }

            // Ensure every referenced SongEntity exists BEFORE inserting PlaylistSongMap rows
            // so Room foreign-key constraints on songId never fail.
            val orderedRemoteSongs = remote.songs.sortedBy { it.position }
            for (songEntry in orderedRemoteSongs) {
                val existingSong = database.songEntity(songEntry.songId)
                if (existingSong == null) {
                    ensureSongAndArtistsExist(
                        songId = songEntry.songId,
                        title = songEntry.title.ifBlank { DEFAULT_SONG_TITLE },
                        duration = songEntry.duration,
                        thumbnailUrl = songEntry.thumbnailUrl,
                        albumId = songEntry.albumId,
                        albumName = songEntry.albumName,
                        explicit = songEntry.explicit,
                        artists = songEntry.artists,
                        liked = false,
                        likedDate = null,
                        inLibrary = null,
                    )
                } else if (database.songArtistMap(songEntry.songId).isEmpty() && songEntry.artists.isNotEmpty()) {
                    insertArtistsForSong(songEntry.songId, songEntry.artists)
                }
            }

            // Preserve any device-local audio files in this playlist since local audio files are not uploaded.
            val preservedLocalSongs = database.playlistSongsBlocking(remote.playlistId)
                .filter { it.song.song.isLocal }
                .sortedWith(compareBy({ it.map.position }, { it.map.id }))

            database.clearPlaylist(remote.playlistId)

            var pos = 0
            for (songEntry in orderedRemoteSongs) {
                database.insert(
                    PlaylistSongMap(
                        playlistId = remote.playlistId,
                        songId = songEntry.songId,
                        position = pos++,
                        setVideoId = songEntry.setVideoId,
                    ),
                )
            }
            for (localEntry in preservedLocalSongs) {
                database.insert(
                    PlaylistSongMap(
                        playlistId = remote.playlistId,
                        songId = localEntry.song.id,
                        position = pos++,
                        setVideoId = localEntry.map.setVideoId,
                    ),
                )
            }
        }
    }

    private fun ensureSongAndArtistsExist(
        songId: String,
        title: String,
        duration: Int,
        thumbnailUrl: String?,
        albumId: String?,
        albumName: String?,
        explicit: Boolean,
        artists: List<RemoteArtistRef>,
        liked: Boolean,
        likedDate: LocalDateTime?,
        inLibrary: LocalDateTime?,
    ) {
        database.insert(
            SongEntity(
                id = songId,
                title = title,
                duration = duration,
                thumbnailUrl = thumbnailUrl,
                albumId = albumId,
                albumName = albumName,
                explicit = explicit,
                liked = liked,
                likedDate = likedDate,
                inLibrary = inLibrary,
                isLocal = false,
            ),
        )
        insertArtistsForSong(songId, artists)
    }

    private fun insertArtistsForSong(songId: String, artists: List<RemoteArtistRef>) {
        artists.forEachIndexed { index, artist ->
            val artistId = artist.id?.takeIf { it.isNotBlank() }
                ?: database.artistByName(artist.name)?.id
                ?: ArtistEntity.generateArtistId()
            database.insert(
                ArtistEntity(
                    id = artistId,
                    name = artist.name,
                    channelId = artist.id?.takeIf { it.isNotBlank() },
                ),
            )
            database.insert(
                SongArtistMap(
                    songId = songId,
                    artistId = artistId,
                    position = index,
                ),
            )
        }
    }

    private fun buildRemoteLikedSong(
        songId: String,
        entity: SongEntity,
        artists: List<ArtistEntity>,
        liked: Boolean,
        likedAt: Long,
        updatedAt: Long,
        deleted: Boolean,
    ): RemoteLikedSong = RemoteLikedSong(
        songId = songId,
        title = entity.title,
        artists = artists.map { RemoteArtistRef(id = it.channelId ?: it.id, name = it.name) },
        albumId = entity.albumId,
        albumName = entity.albumName,
        duration = entity.duration,
        thumbnailUrl = sanitizeHttpUrl(entity.thumbnailUrl),
        explicit = entity.explicit,
        liked = liked && !deleted,
        likedAt = likedAt,
        updatedAt = updatedAt,
        deleted = deleted,
    )

    private fun buildRemotePlaylist(
        entity: PlaylistEntity,
        songs: List<PlaylistSong>,
        updatedAt: Long,
    ): RemotePlaylist {
        val orderedSongs = songs.mapIndexed { idx, ps ->
            val song = ps.song
            RemotePlaylistSong(
                songId = song.id,
                position = idx,
                setVideoId = ps.map.setVideoId,
                title = song.song.title,
                artists = song.orderedArtists.map { RemoteArtistRef(id = it.channelId ?: it.id, name = it.name) },
                albumId = song.song.albumId,
                albumName = song.song.albumName,
                duration = song.song.duration,
                thumbnailUrl = sanitizeHttpUrl(song.song.thumbnailUrl),
                explicit = song.song.explicit,
            )
        }
        return RemotePlaylist(
            playlistId = entity.id,
            name = entity.name,
            browseId = entity.browseId,
            thumbnailUrl = sanitizeHttpUrl(entity.thumbnailUrl),
            isEditable = entity.isEditable,
            isLocal = entity.isLocal,
            isAutoSync = entity.isAutoSync,
            createdAt = entity.createdAt?.toEpochMillis() ?: updatedAt,
            updatedAt = updatedAt,
            deleted = false,
            deletedAt = null,
            songs = orderedSongs,
        )
    }

    private suspend fun applyIncomingListenHistory(items: List<RemoteListenHistoryEvent>) {
        if (items.isEmpty()) return
        val existingEvents = database.recentEventsBlocking(MAX_SYNCED_HISTORY_EVENTS * 2)
        val existingByKey = existingEvents.associateBy { "${it.event.songId}_${it.event.timestamp.toEpochMillis()}" }

        for (remote in items) {
            val key = "${remote.songId}_${remote.timestamp}"
            val existingEvent = existingByKey[key]?.event
            if (remote.deleted) {
                if (existingEvent != null) {
                    database.delete(existingEvent)
                }
                continue
            }
            val existingSong = database.songEntity(remote.songId)
            if (existingSong == null) {
                ensureSongAndArtistsExist(
                    songId = remote.songId,
                    title = remote.title.ifBlank { DEFAULT_SONG_TITLE },
                    duration = remote.duration,
                    thumbnailUrl = remote.thumbnailUrl,
                    albumId = remote.albumId,
                    albumName = remote.albumName,
                    explicit = remote.explicit,
                    artists = remote.artists,
                    liked = false,
                    likedDate = null,
                    inLibrary = null,
                )
            } else if (database.songArtistMap(remote.songId).isEmpty() && remote.artists.isNotEmpty()) {
                insertArtistsForSong(remote.songId, remote.artists)
            }
            if (existingEvent == null) {
                database.insert(
                    Event(
                        songId = remote.songId,
                        timestamp = epochMillisToLocalDateTime(remote.timestamp),
                        playTime = remote.playTime,
                    ),
                )
            }
        }
    }

    private suspend fun applyIncomingPlayCounts(items: List<RemotePlayCount>) {
        for (remote in items) {
            if (database.songEntity(remote.songId) == null) {
                ensureSongAndArtistsExist(
                    songId = remote.songId,
                    title = DEFAULT_SONG_TITLE,
                    duration = -1,
                    thumbnailUrl = null,
                    albumId = null,
                    albumName = null,
                    explicit = false,
                    artists = emptyList(),
                    liked = false,
                    likedDate = null,
                    inLibrary = null,
                )
            }
            val localCount = database.getPlayCountByMonthSnapshot(remote.songId, remote.year, remote.month) ?: 0
            if (remote.count > localCount) {
                database.upsert(
                    PlayCountEntity(
                        song = remote.songId,
                        year = remote.year,
                        month = remote.month,
                        count = remote.count,
                    ),
                )
            }
        }
    }

    private suspend fun applyIncomingDownloadsMetadata(items: List<RemoteDownloadMetadata>) {
        for (remote in items) {
            if (remote.deleted) continue
            val existing = database.songEntity(remote.songId)
            if (existing == null) {
                ensureSongAndArtistsExist(
                    songId = remote.songId,
                    title = remote.title.ifBlank { DEFAULT_SONG_TITLE },
                    duration = remote.duration,
                    thumbnailUrl = remote.thumbnailUrl,
                    albumId = remote.albumId,
                    albumName = remote.albumName,
                    explicit = false,
                    artists = remote.artists,
                    liked = false,
                    likedDate = null,
                    inLibrary = null,
                )
            } else if (database.songArtistMap(remote.songId).isEmpty() && remote.artists.isNotEmpty()) {
                insertArtistsForSong(remote.songId, remote.artists)
            }
        }
    }

    private fun buildRemoteListenHistoryEvent(
        eventId: String,
        eventWithSong: EventWithSong,
        updatedAt: Long,
    ): RemoteListenHistoryEvent {
        val song = eventWithSong.song
        return RemoteListenHistoryEvent(
            eventId = eventId,
            songId = eventWithSong.event.songId,
            timestamp = eventWithSong.event.timestamp.toEpochMillis(),
            playTime = eventWithSong.event.playTime,
            title = song.song.title,
            artists = song.orderedArtists.map { RemoteArtistRef(id = it.channelId ?: it.id, name = it.name) },
            albumId = song.song.albumId,
            albumName = song.song.albumName,
            duration = song.song.duration,
            thumbnailUrl = sanitizeHttpUrl(song.song.thumbnailUrl),
            explicit = song.song.explicit,
            updatedAt = updatedAt,
            deleted = false,
        )
    }

    private fun buildRemoteDownloadMetadata(
        song: Song,
        state: LocalDownloadMetadataState,
    ): RemoteDownloadMetadata = RemoteDownloadMetadata(
        songId = song.id,
        title = song.song.title,
        artists = song.orderedArtists.map { RemoteArtistRef(id = it.channelId ?: it.id, name = it.name) },
        albumId = song.song.albumId,
        albumName = song.song.albumName,
        duration = song.song.duration,
        thumbnailUrl = sanitizeHttpUrl(song.song.thumbnailUrl),
        downloadedAt = state.downloadedAt,
        updatedAt = state.updatedAt,
        deleted = state.deleted,
    )

    private fun compareHistoryConflict(
        local: LocalListenHistoryState,
        remote: RemoteListenHistoryEvent,
    ): Int {
        val tsCmp = local.updatedAt.compareTo(remote.updatedAt)
        if (tsCmp != 0) return tsCmp
        return (!local.deleted).compareTo(!remote.deleted)
    }

    private fun compareDownloadConflict(
        local: LocalDownloadMetadataState,
        remote: RemoteDownloadMetadata,
    ): Int {
        val tsCmp = local.updatedAt.compareTo(remote.updatedAt)
        if (tsCmp != 0) return tsCmp
        return (!local.deleted).compareTo(!remote.deleted)
    }

    private fun compareLikedConflict(local: LocalLikedSongState, remote: RemoteLikedSong): Int {
        val tsCmp = local.updatedAt.compareTo(remote.updatedAt)
        if (tsCmp != 0) return tsCmp
        val localActive = !local.deleted && local.liked
        val remoteActive = !remote.deleted && remote.liked
        return localActive.compareTo(remoteActive)
    }

    private fun comparePlaylistConflict(
        local: LocalPlaylistState,
        remote: RemotePlaylist,
        remoteHash: String,
    ): Int {
        val tsCmp = local.updatedAt.compareTo(remote.updatedAt)
        if (tsCmp != 0) return tsCmp
        val activeCmp = (!local.deleted).compareTo(!remote.deleted)
        if (activeCmp != 0) return activeCmp
        return local.contentHash.compareTo(remoteHash)
    }

    private fun comparePreferenceConflict(
        local: LocalPreferenceState,
        remote: RemotePreferenceEntry,
    ): Int {
        val tsCmp = local.updatedAt.compareTo(remote.updatedAt)
        if (tsCmp != 0) return tsCmp
        return local.value.compareTo(remote.value)
    }

    private fun computeLocalPlaylistHash(
        playlist: PlaylistEntity,
        songs: List<PlaylistSong>,
    ): String = computeCanonicalPlaylistHash(
        id = playlist.id,
        name = playlist.name,
        browseId = playlist.browseId,
        thumbnailUrl = sanitizeHttpUrl(playlist.thumbnailUrl),
        isEditable = playlist.isEditable,
        isLocal = playlist.isLocal,
        isAutoSync = playlist.isAutoSync,
        songRefs = songs.mapIndexed { index, entry ->
            Triple(entry.song.id, index, entry.map.setVideoId)
        },
    )

    private fun computeRemotePlaylistHash(playlist: RemotePlaylist): String = computeCanonicalPlaylistHash(
        id = playlist.playlistId,
        name = playlist.name,
        browseId = playlist.browseId,
        thumbnailUrl = sanitizeHttpUrl(playlist.thumbnailUrl),
        isEditable = playlist.isEditable,
        isLocal = playlist.isLocal,
        isAutoSync = playlist.isAutoSync,
        songRefs = playlist.songs
            .sortedBy { it.position }
            .mapIndexed { index, entry ->
                Triple(entry.songId, index, entry.setVideoId)
            },
    )

    private fun computeCanonicalPlaylistHash(
        id: String,
        name: String,
        browseId: String?,
        thumbnailUrl: String?,
        isEditable: Boolean,
        isLocal: Boolean,
        isAutoSync: Boolean,
        songRefs: List<Triple<String, Int, String?>>,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val canonical = buildString {
            append(id).append('|')
            append(name).append('|')
            append(browseId.orEmpty()).append('|')
            append(thumbnailUrl.orEmpty()).append('|')
            append(isEditable).append('|')
            append(isLocal).append('|')
            append(isAutoSync).append('|')
            songRefs.forEach { (songId, pos, setVideoId) ->
                append(songId).append(':').append(pos).append(':').append(setVideoId.orEmpty()).append(';')
            }
        }
        return digest.digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeHttpUrl(url: String?): String? {
        val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            trimmed
        } else {
            null
        }
    }

    private fun isVirtualSystemPlaylist(playlistId: String): Boolean =
        playlistId == PlaylistEntity.LIKED_PLAYLIST_ID ||
            playlistId == PlaylistEntity.DOWNLOADED_PLAYLIST_ID ||
            playlistId == PlaylistEntity.WEEKLY_MOST_PLAYLIST_ID ||
            playlistId == PlaylistEntity.MONTHLY_MOST_PLAYLIST_ID

    private fun LocalDateTime.toEpochMillis(): Long =
        atZone(ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun epochMillisToLocalDateTime(millis: Long): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis.coerceAtLeast(0L)), ZoneOffset.UTC)

    private fun formatFailureMessage(type: CloudSyncFailureType, rawMessage: String): String =
        formatCloudSyncFailureMessage(type, rawMessage)

    fun stopRealtimeSync() {
        stopSessionWatchers(resetStatusToNotConnected = authProvider.currentUidValue == null)
    }

    companion object {
        private const val TAG = "CloudSync"
        private const val LOCAL_CHANGE_DEBOUNCE_MS = 2_000L
        private const val MAX_SYNCED_HISTORY_EVENTS = 250
        private const val DEFAULT_SONG_TITLE = "Unknown Track"
        private const val DEFAULT_PLAYLIST_NAME = "Untitled Playlist"
    }
}

internal fun formatCloudSyncFailureMessage(type: CloudSyncFailureType, rawMessage: String): String {
    val cleaned = rawMessage.trim().replace(Regex("\\s+"), " ")
    return when (type) {
        CloudSyncFailureType.NOT_SIGNED_IN -> "Not connected"
        CloudSyncFailureType.NETWORK_OFFLINE -> {
            val lower = cleaned.lowercase()
            when {
                lower.contains("client is offline") ->
                    "Cloud server unreachable (Firestore offline). Will retry automatically."
                lower.contains("unable to resolve host") || lower.contains("unknownhost") ->
                    "Cannot reach cloud server (DNS failed). Will retry automatically."
                lower.contains("unavailable:") || lower == "unavailable" || lower.contains("firestore") ->
                    "Cloud server unavailable (${cleaned.take(80)}). Will retry automatically."
                else -> "No internet connection. Will retry automatically."
            }
        }
        CloudSyncFailureType.AUTH_EXPIRED -> "Session expired. Please sign in again."
        CloudSyncFailureType.PERMISSION_DENIED -> {
            val lower = cleaned.lowercase()
            if (lower.contains("permission denied on the service") || lower.contains("service")) {
                "Cloud Firestore API is disabled or restricted in Firebase/GCP console."
            } else {
                "Permission denied by server security rules."
            }
        }
        CloudSyncFailureType.QUOTA_EXCEEDED -> "Sync quota temporarily exceeded. Will retry later."
        CloudSyncFailureType.TRANSIENT_SERVER -> {
            val lower = cleaned.lowercase()
            if (lower.contains("deadline_exceeded") || lower.contains("timed out") || lower.contains("timeout")) {
                "Cloud sync timed out. Will retry automatically."
            } else {
                "Server temporarily unavailable. Will retry."
            }
        }
        CloudSyncFailureType.UNKNOWN -> cleaned.ifBlank { "Sync failed" }
    }
}
