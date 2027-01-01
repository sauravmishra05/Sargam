package com.metrolist.music.listentogether

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.MediaMetadata.Artist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ListenTogetherTest {
    private class FakeAuthProvider(
        initialUid: String? = "user-host-1",
    ) : ListenTogetherAuthProvider {
        val uidFlow = MutableStateFlow(initialUid)
        override val currentUserId: StateFlow<String?> = uidFlow.asStateFlow()

        fun setUid(uid: String?) {
            uidFlow.value = uid
        }
    }

    private class FakeDatabaseUrlProvider(
        var firebaseOptionsUrl: String? = null,
    ) : ListenTogetherDatabaseUrlProvider {
        override fun getFirebaseOptionsDatabaseUrl(): String? = firebaseOptionsUrl
    }

    private class FakeSessionStore(
        initialServerUrl: String = "https://sargam-a77e6-default-rtdb.firebaseio.com",
        initialSession: PersistedListenTogetherSession? = null,
    ) : ListenTogetherSessionStore {
        private val serverUrlFlow = MutableStateFlow(initialServerUrl)
        var persistedSession: PersistedListenTogetherSession? = initialSession
        var blockedUsernames: Set<String> = emptySet()
        var autoApproveJoins = true
        var autoApproveSuggestions = false

        override suspend fun getServerUrl(): String = serverUrlFlow.value

        override suspend fun setServerUrl(url: String) {
            serverUrlFlow.value = url
        }

        override fun observeServerUrl(): Flow<String> = serverUrlFlow

        override suspend fun loadSession(): PersistedListenTogetherSession? = persistedSession

        override suspend fun saveSession(session: PersistedListenTogetherSession) {
            persistedSession = session
        }

        override suspend fun clearSession() {
            persistedSession = null
        }

        override suspend fun getBlockedUsernames(): Set<String> = blockedUsernames

        override suspend fun saveBlockedUsernames(usernames: Set<String>) {
            blockedUsernames = usernames
        }

        override suspend fun isAutoApproveJoins(): Boolean = autoApproveJoins

        override suspend fun isAutoApproveSuggestions(): Boolean = autoApproveSuggestions
    }

    private class FakePlatformBridge(
        initialNetworkConnected: Boolean = true,
    ) : ListenTogetherPlatformBridge {
        override val userAgent: String = "SargamTest/1.0"
        private val networkFlow = MutableStateFlow(initialNetworkConnected)
        override val networkStatus: Flow<Boolean> = networkFlow
        var inForeground = true
        var wakeLockAcquires = 0
        var wakeLockReleases = 0
        val joinNotifications = CopyOnWriteArrayList<JoinRequestPayload>()
        val suggestionNotifications = CopyOnWriteArrayList<SuggestionReceivedPayload>()

        fun setNetworkConnected(connected: Boolean) {
            networkFlow.value = connected
        }

        override fun isNetworkCurrentlyConnected(): Boolean = networkFlow.value

        override fun isAppInForeground(): Boolean = inForeground

        override fun registerLifecycleObserver(onForegroundChanged: (Boolean) -> Unit) = Unit

        override fun ensureNotificationChannel() = Unit

        override fun acquireWakeLock() {
            wakeLockAcquires++
        }

        override fun releaseWakeLock() {
            wakeLockReleases++
        }

        override fun showJoinRequestNotification(payload: JoinRequestPayload) {
            joinNotifications.add(payload)
        }

        override fun cancelJoinRequestNotification(userId: String) {
            joinNotifications.removeAll { it.userId == userId }
        }

        override fun showSuggestionNotification(payload: SuggestionReceivedPayload) {
            suggestionNotifications.add(payload)
        }

        override fun cancelSuggestionNotification(suggestionId: String) {
            suggestionNotifications.removeAll { it.suggestionId == suggestionId }
        }

        override fun showRoomCreatedMessage(roomCode: String) = Unit

        override fun showSuggestionSentMessage() = Unit
    }

    private class FakePlayerAdapter : ListenTogetherPlayerAdapter {
        override var shouldBlockPlaybackChanges: (() -> Boolean)? = null
        override var allowInternalSync: Boolean = false
        override var onRestartSong: (() -> Unit)? = null
        override var queueTitle: String? = null

        val upcomingFlow = MutableStateFlow<List<TrackInfo>>(emptyList())
        override val upcomingTracksFlow: Flow<List<TrackInfo>> = upcomingFlow

        private val _volume = MutableStateFlow(1f)
        override val playerVolumeFlow: StateFlow<Float> = _volume.asStateFlow()

        private val _muted = MutableStateFlow(false)
        override val isMutedFlow: StateFlow<Boolean> = _muted.asStateFlow()

        override var playWhenReady: Boolean = false
        override var isPlaying: Boolean = false
        override var playbackState: Int = Player.STATE_READY
        override var currentPosition: Long = 0L
        override var currentTrackId: String? = null
        override var currentMetadata: MediaMetadata? = null
        override var currentMediaItemIndex: Int = 0
        val mediaItems = mutableListOf<TrackInfo>()
        override val mediaItemCount: Int
            get() = mediaItems.size

        override var shuffleModeEnabled: Boolean = false
        override var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT

        val listeners = CopyOnWriteArrayList<Player.Listener>()
        var playCalls = 0
        var pauseCalls = 0
        val seekPositions = mutableListOf<Long>()

        override fun currentUpcomingTracks(): List<TrackInfo> = upcomingFlow.value

        override fun getMediaItemTrackIdAt(index: Int): String? = mediaItems.getOrNull(index)?.id

        override fun setPlayerVolume(volume: Float) {
            _volume.value = volume
        }

        override fun setMuted(muted: Boolean) {
            _muted.value = muted
        }

        override fun addListener(listener: Player.Listener) {
            listeners.add(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners.remove(listener)
        }

        override fun play() {
            playCalls++
            playWhenReady = true
            isPlaying = true
            listeners.forEach { it.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        }

        override fun pause() {
            pauseCalls++
            playWhenReady = false
            isPlaying = false
            listeners.forEach { it.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        }

        override fun seekTo(positionMs: Long) {
            val oldPos = currentPosition
            currentPosition = positionMs
            seekPositions.add(positionMs)
            val oldInfo = Player.PositionInfo(null, currentMediaItemIndex, null, null, currentMediaItemIndex, oldPos, oldPos, -1, -1)
            val newInfo = Player.PositionInfo(null, currentMediaItemIndex, null, null, currentMediaItemIndex, positionMs, positionMs, -1, -1)
            listeners.forEach { it.onPositionDiscontinuity(oldInfo, newInfo, Player.DISCONTINUITY_REASON_SEEK) }
        }

        override fun seekToNext() = Unit

        override fun seekToPrevious() = Unit

        override fun playTrackById(
            trackId: String,
            preloadItem: MediaMetadata?,
        ) {
            currentTrackId = trackId
            currentMetadata = preloadItem
        }

        override fun setMediaItems(
            tracks: List<TrackInfo>,
            startIndex: Int,
            startPositionMs: Long,
        ) {
            mediaItems.clear()
            mediaItems.addAll(tracks)
            currentMediaItemIndex = startIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
            currentTrackId = tracks.getOrNull(currentMediaItemIndex)?.id
            currentPosition = startPositionMs
        }

        override fun clearMediaItems() {
            mediaItems.clear()
            currentTrackId = null
            currentMetadata = null
        }

        override fun replaceUpcomingMediaItems(
            afterIndex: Int,
            upcomingTracks: List<TrackInfo>,
        ) {
            val head = if (afterIndex in mediaItems.indices) mediaItems.subList(0, afterIndex + 1).toList() else emptyList()
            mediaItems.clear()
            mediaItems.addAll(head)
            mediaItems.addAll(upcomingTracks)
        }

        override fun playNextTrack(track: MediaMetadata) {
            mediaItems.add((currentMediaItemIndex + 1).coerceAtMost(mediaItems.size), track.toListenTogetherTrackInfo(", "))
        }

        override fun addTrackToQueue(track: MediaMetadata) {
            mediaItems.add(track.toListenTogetherTrackInfo(", "))
        }

        override fun removeMediaItemAt(index: Int) {
            if (index in mediaItems.indices) {
                mediaItems.removeAt(index)
            }
        }

        override fun removeMediaItemsRange(
            fromIndex: Int,
            toIndex: Int,
        ) {
            for (i in (toIndex - 1) downTo fromIndex) {
                if (i in mediaItems.indices) mediaItems.removeAt(i)
            }
        }

        fun simulateHostSeek(positionMs: Long) {
            val oldPos = currentPosition
            currentPosition = positionMs
            val oldInfo = Player.PositionInfo(null, currentMediaItemIndex, null, null, currentMediaItemIndex, oldPos, oldPos, -1, -1)
            val newInfo = Player.PositionInfo(null, currentMediaItemIndex, null, null, currentMediaItemIndex, positionMs, positionMs, -1, -1)
            listeners.forEach { it.onPositionDiscontinuity(oldInfo, newInfo, Player.DISCONTINUITY_REASON_SEEK) }
        }

        fun simulateHostTrackTransition(metadata: MediaMetadata) {
            currentMetadata = metadata
            currentTrackId = metadata.id
            val item = MediaItem.Builder().setMediaId(metadata.id).build()
            listeners.forEach { it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) }
        }

        fun simulatePlaybackParametersChange(params: PlaybackParameters) {
            playbackParameters = params
            listeners.forEach { it.onPlaybackParametersChanged(params) }
        }
    }

    private data class InMemoryRoom(
        val code: String,
        var meta: RtdbRoomMeta,
        val users: MutableMap<String, RtdbRoomUser> = linkedMapOf(),
        var playback: RtdbPlaybackState? = null,
        val joinRequests: MutableMap<String, RtdbJoinRequest> = linkedMapOf(),
        val buffering: MutableMap<String, RtdbBufferingEntry> = linkedMapOf(),
        var bufferSignal: RtdbBufferSignal? = null,
        val suggestions: MutableMap<String, RtdbSuggestion> = linkedMapOf(),
        val blocked: MutableSet<String> = mutableSetOf(),
        val kicked: MutableMap<String, RtdbKickedEntry> = linkedMapOf(),
    ) {
        fun snapshot(): RtdbRoomSnapshot =
            RtdbRoomSnapshot(
                roomCode = code,
                meta = meta,
                users = users.values.toList(),
                playback = playback,
            )
    }

    private class FakeRealtimeDatabaseBackend(
        private val wallMs: AtomicLong = AtomicLong(1_700_000_000_000L),
        var actingUidProvider: () -> String? = { null },
    ) : ListenTogetherRealtimeBackend {
        data class ActiveRoomSubscription(
            val roomCode: String,
            val uid: String,
            var isHost: Boolean,
            val observer: RtdbRoomObserver,
        )

        data class ActivePendingSubscription(
            val roomCode: String,
            val uid: String,
            val observer: RtdbPendingJoinObserver,
        )

        val rooms = linkedMapOf<String, InMemoryRoom>()
        val connectionObservers = CopyOnWriteArrayList<RtdbConnectionObserver>()
        val roomSubscriptions = CopyOnWriteArrayList<ActiveRoomSubscription>()
        val pendingSubscriptions = CopyOnWriteArrayList<ActivePendingSubscription>()

        var autoConnectOnSubscribe = false
        var failNextConnectWith: BackendFailure? = null
        var nextServerTimeOffsetMs = 0L
        var generatedCodesQueue: ArrayDeque<String> = ArrayDeque()
        var connectCalls = AtomicInteger(0)
        var playbackWrites = CopyOnWriteArrayList<RtdbPlaybackState>()

        private val codeCounter = AtomicInteger(1)

        private fun nextCode(): String {
            if (generatedCodesQueue.isNotEmpty()) {
                return generatedCodesQueue.removeFirst()
            }
            val n = codeCounter.getAndIncrement()
            return "ROOM" + n.toString().padStart(4, '0')
        }

        private fun requireActorOrDefault(expectedUid: String? = null): String? = actingUidProvider() ?: expectedUid

        override fun connect(
            databaseUrl: String,
            observer: RtdbConnectionObserver,
        ): BackendHandle {
            connectCalls.incrementAndGet()
            connectionObservers.add(observer)
            val err = failNextConnectWith
            if (err != null) {
                failNextConnectWith = null
                observer.onError(err)
            } else if (autoConnectOnSubscribe) {
                observer.onServerTimeOffsetChanged(nextServerTimeOffsetMs)
                observer.onConnectedChanged(true)
            }
            return BackendHandle {
                // Keep observer in connectionObservers so tests can deliver stale callbacks to old indices.
            }
        }

        fun simulateConnected(
            connected: Boolean,
            index: Int = connectionObservers.lastIndex,
        ) {
            val observer = connectionObservers.getOrNull(index) ?: return
            if (connected) {
                observer.onServerTimeOffsetChanged(nextServerTimeOffsetMs)
            }
            observer.onConnectedChanged(connected)
        }

        fun simulateConnectionError(
            failure: BackendFailure,
            index: Int = connectionObservers.lastIndex,
        ) {
            connectionObservers.getOrNull(index)?.onError(failure)
        }

        override suspend fun createRoom(
            databaseUrl: String,
            uid: String,
            username: String,
            autoApproveJoins: Boolean,
            autoApproveSuggestions: Boolean,
            ttlMs: Long,
        ): Result<RtdbRoomSnapshot> {
            val actor = requireActorOrDefault(uid)
            if (actor.isNullOrBlank()) return Result.failure(BackendFailure.AuthRequired())
            var candidate = nextCode()
            var attempts = 0
            while (rooms.containsKey(candidate) && attempts < 5) {
                candidate = nextCode()
                attempts++
            }
            if (rooms.containsKey(candidate)) {
                return Result.failure(BackendFailure.NetworkError("Failed to allocate unique room code"))
            }
            val now = wallMs.get()
            val meta =
                RtdbRoomMeta(
                    hostId = uid,
                    createdAt = now,
                    expiresAt = now + ttlMs,
                    lastActiveAt = now,
                    isClosed = false,
                    autoApproveJoins = autoApproveJoins,
                    autoApproveSuggestions = autoApproveSuggestions,
                )
            val hostUser =
                RtdbRoomUser(
                    userId = uid,
                    username = username,
                    isHost = true,
                    isConnected = true,
                    joinedAt = now,
                    lastSeen = now,
                )
            val room = InMemoryRoom(code = candidate, meta = meta)
            room.users[uid] = hostUser
            rooms[candidate] = room
            return Result.success(room.snapshot())
        }

        override suspend fun requestJoinRoom(
            databaseUrl: String,
            roomCode: String,
            uid: String,
            username: String,
            estimatedServerNowMs: Long,
        ): Result<RtdbJoinAttemptResult> {
            val actor = requireActorOrDefault(uid)
            if (actor.isNullOrBlank()) return Result.failure(BackendFailure.AuthRequired())
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            if (room.meta.isClosed) return Result.failure(BackendFailure.RoomClosed())
            val now = wallMs.get()
            if (room.meta.expiresAt in 1..maxOf(now, estimatedServerNowMs)) {
                return Result.failure(BackendFailure.RoomExpired())
            }
            if (uid in room.blocked) {
                return Result.failure(BackendFailure.Rejected("You are blocked from this room"))
            }
            if (room.meta.autoApproveJoins || room.users.containsKey(uid)) {
                val existing = room.users[uid]
                room.users[uid] =
                    RtdbRoomUser(
                        userId = uid,
                        username = username,
                        isHost = room.meta.hostId == uid,
                        isConnected = true,
                        joinedAt = existing?.joinedAt ?: now,
                        lastSeen = now,
                    )
                room.kicked.remove(uid)
                notifyUsersChanged(roomCode)
                return Result.success(RtdbJoinAttemptResult.Approved(room.snapshot()))
            }
            val req =
                RtdbJoinRequest(
                    userId = uid,
                    username = username,
                    status = "pending",
                    requestedAt = now,
                )
            room.joinRequests[uid] = req
            notifyJoinRequestsChanged(roomCode)
            return Result.success(RtdbJoinAttemptResult.PendingApproval)
        }

        override fun observePendingJoin(
            databaseUrl: String,
            roomCode: String,
            uid: String,
            observer: RtdbPendingJoinObserver,
        ): BackendHandle {
            val sub = ActivePendingSubscription(roomCode, uid, observer)
            pendingSubscriptions.add(sub)
            return BackendHandle { pendingSubscriptions.remove(sub) }
        }

        override suspend fun cancelJoinRequest(
            databaseUrl: String,
            roomCode: String,
            uid: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.success(Unit)
            if (room.joinRequests.remove(uid) != null) {
                notifyJoinRequestsChanged(roomCode)
            }
            return Result.success(Unit)
        }

        override fun observeRoom(
            databaseUrl: String,
            roomCode: String,
            uid: String,
            isHost: Boolean,
            observer: RtdbRoomObserver,
        ): BackendHandle {
            val sub = ActiveRoomSubscription(roomCode, uid, isHost, observer)
            roomSubscriptions.add(sub)
            val room = rooms[roomCode]
            if (room != null) {
                if (room.meta.hostId != uid && !room.users.containsKey(uid)) {
                    observer.onCancelled(BackendFailure.PermissionDenied())
                } else {
                    observer.onRoomMetaChanged(room.meta)
                    observer.onUsersChanged(room.users.values.toList())
                    observer.onPlaybackChanged(room.playback)
                    if (isHost) {
                        observer.onJoinRequestsChanged(room.joinRequests.values.toList())
                        observer.onBufferingChanged(room.buffering.values.toList())
                    }
                    observer.onSuggestionsChanged(room.suggestions.values.toList())
                }
            }
            return BackendHandle { roomSubscriptions.remove(sub) }
        }

        override suspend fun reconnectToRoom(
            databaseUrl: String,
            roomCode: String,
            uid: String,
            estimatedServerNowMs: Long,
        ): Result<RtdbRoomSnapshot> {
            val actor = requireActorOrDefault(uid)
            if (actor.isNullOrBlank()) return Result.failure(BackendFailure.AuthRequired())
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            if (room.meta.isClosed) return Result.failure(BackendFailure.RoomClosed())
            val now = wallMs.get()
            if (room.meta.expiresAt in 1..maxOf(now, estimatedServerNowMs)) {
                return Result.failure(BackendFailure.RoomExpired())
            }
            if (uid in room.blocked) {
                return Result.failure(BackendFailure.Rejected("You are blocked from this room"))
            }
            val kicked = room.kicked[uid]
            if (kicked != null) {
                return Result.failure(BackendFailure.Rejected(kicked.reason))
            }
            val user = room.users[uid] ?: return Result.failure(BackendFailure.RoomNotFound("Session is no longer active"))
            room.users[uid] = user.copy(isConnected = true, isHost = room.meta.hostId == uid, lastSeen = now)
            notifyUsersChanged(roomCode)
            return Result.success(room.snapshot())
        }

        override suspend fun fetchRoomSnapshot(
            databaseUrl: String,
            roomCode: String,
        ): Result<RtdbRoomSnapshot> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            return Result.success(room.snapshot())
        }

        override suspend fun leaveRoom(
            databaseUrl: String,
            roomCode: String,
            uid: String,
            isHost: Boolean,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.success(Unit)
            if (room.meta.hostId == uid) {
                room.meta = room.meta.copy(isClosed = true, lastActiveAt = wallMs.get())
                notifyMetaChanged(roomCode)
            } else {
                room.users.remove(uid)
                room.buffering.remove(uid)
                notifyUsersChanged(roomCode)
            }
            return Result.success(Unit)
        }

        override suspend fun cleanupExpiredRoom(
            databaseUrl: String,
            roomCode: String,
            uid: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.success(Unit)
            if (room.meta.hostId != uid) return Result.failure(BackendFailure.PermissionDenied())
            rooms.remove(roomCode)
            return Result.success(Unit)
        }

        override suspend fun approveJoin(
            databaseUrl: String,
            roomCode: String,
            targetUserId: String,
            username: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            val actor = actingUidProvider()
            if (actor != null && actor != room.meta.hostId) {
                return Result.failure(BackendFailure.PermissionDenied("Only host can approve join requests"))
            }
            val now = wallMs.get()
            room.users[targetUserId] =
                RtdbRoomUser(
                    userId = targetUserId,
                    username = username,
                    isHost = false,
                    isConnected = true,
                    joinedAt = now,
                    lastSeen = now,
                )
            room.joinRequests.remove(targetUserId)
            notifyUsersChanged(roomCode)
            notifyJoinRequestsChanged(roomCode)
            pendingSubscriptions
                .filter { it.roomCode == roomCode && it.uid == targetUserId }
                .forEach { it.observer.onApproved(room.snapshot()) }
            return Result.success(Unit)
        }

        override suspend fun rejectJoin(
            databaseUrl: String,
            roomCode: String,
            targetUserId: String,
            reason: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            val actor = actingUidProvider()
            if (actor != null && actor != room.meta.hostId) {
                return Result.failure(BackendFailure.PermissionDenied("Only host can reject join requests"))
            }
            val existing = room.joinRequests[targetUserId]
            if (existing != null) {
                room.joinRequests[targetUserId] = existing.copy(status = "rejected", reason = reason)
            }
            notifyJoinRequestsChanged(roomCode)
            pendingSubscriptions
                .filter { it.roomCode == roomCode && it.uid == targetUserId }
                .forEach { it.observer.onRejected(reason) }
            return Result.success(Unit)
        }

        override suspend fun kickUser(
            databaseUrl: String,
            roomCode: String,
            targetUserId: String,
            reason: String,
            blockUser: Boolean,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            val actor = actingUidProvider()
            if (actor != null && actor != room.meta.hostId) {
                return Result.failure(BackendFailure.PermissionDenied("Only host can kick users"))
            }
            val kickedEntry = RtdbKickedEntry(reason = reason, kickedAt = wallMs.get())
            room.kicked[targetUserId] = kickedEntry
            room.users.remove(targetUserId)
            room.buffering.remove(targetUserId)
            if (blockUser) room.blocked.add(targetUserId)
            notifyUsersChanged(roomCode)
            roomSubscriptions
                .filter { it.roomCode == roomCode && it.uid == targetUserId }
                .forEach { it.observer.onKicked(kickedEntry) }
            return Result.success(Unit)
        }

        override suspend fun transferHost(
            databaseUrl: String,
            roomCode: String,
            currentHostId: String,
            newHostId: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            if (room.meta.hostId != currentHostId) {
                return Result.failure(BackendFailure.PermissionDenied("Only host can transfer ownership"))
            }
            val oldHost = room.users[currentHostId]
            val newHost = room.users[newHostId] ?: return Result.failure(BackendFailure.RoomNotFound("Target user not in room"))
            if (oldHost != null) room.users[currentHostId] = oldHost.copy(isHost = false)
            room.users[newHostId] = newHost.copy(isHost = true)
            room.meta = room.meta.copy(hostId = newHostId, lastActiveAt = wallMs.get())
            notifyUsersChanged(roomCode)
            notifyMetaChanged(roomCode)
            return Result.success(Unit)
        }

        override suspend fun writePlaybackState(
            databaseUrl: String,
            roomCode: String,
            playback: RtdbPlaybackState,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            if (room.meta.hostId != playback.updatedBy) {
                return Result.failure(BackendFailure.PermissionDenied("Only host can update playback state"))
            }
            if (room.meta.isClosed) {
                return Result.failure(BackendFailure.RoomClosed())
            }
            val existingRev = room.playback?.revision ?: -1L
            if (playback.revision < existingRev) {
                return Result.failure(BackendFailure.PermissionDenied("Stale revision rejected"))
            }
            val committed = playback.copy(serverTime = wallMs.get())
            room.playback = committed
            playbackWrites.add(committed)
            roomSubscriptions
                .filter { it.roomCode == roomCode }
                .forEach { it.observer.onPlaybackChanged(committed) }
            return Result.success(Unit)
        }

        override suspend fun writeBufferReady(
            databaseUrl: String,
            roomCode: String,
            uid: String,
            trackId: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            if (!room.users.containsKey(uid)) {
                return Result.failure(BackendFailure.PermissionDenied("Not a room member"))
            }
            room.buffering[uid] = RtdbBufferingEntry(userId = uid, trackId = trackId, readyAt = wallMs.get())
            notifyBufferingChanged(roomCode)
            return Result.success(Unit)
        }

        override suspend fun writeBufferComplete(
            databaseUrl: String,
            roomCode: String,
            trackId: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            val signal = RtdbBufferSignal(trackId = trackId, completedAt = wallMs.get())
            room.bufferSignal = signal
            room.buffering.clear()
            roomSubscriptions
                .filter { it.roomCode == roomCode }
                .forEach { it.observer.onBufferSignalChanged(signal) }
            return Result.success(Unit)
        }

        override suspend fun clearBuffering(
            databaseUrl: String,
            roomCode: String,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.success(Unit)
            room.buffering.clear()
            notifyBufferingChanged(roomCode)
            return Result.success(Unit)
        }

        override suspend fun submitSuggestion(
            databaseUrl: String,
            roomCode: String,
            suggestion: RtdbSuggestion,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            if (!room.users.containsKey(suggestion.fromUserId) || suggestion.fromUserId in room.blocked) {
                return Result.failure(BackendFailure.PermissionDenied("Not allowed to suggest"))
            }
            val id = suggestion.suggestionId.ifBlank { UUID.randomUUID().toString() }
            room.suggestions[id] = suggestion.copy(suggestionId = id, createdAt = wallMs.get())
            notifySuggestionsChanged(roomCode)
            return Result.success(Unit)
        }

        override suspend fun updateSuggestionStatus(
            databaseUrl: String,
            roomCode: String,
            suggestionId: String,
            status: String,
            reason: String?,
        ): Result<Unit> {
            val room = rooms[roomCode] ?: return Result.failure(BackendFailure.RoomNotFound())
            val existing = room.suggestions[suggestionId] ?: return Result.failure(BackendFailure.RoomNotFound())
            room.suggestions[suggestionId] = existing.copy(status = status, reason = reason)
            notifySuggestionsChanged(roomCode)
            return Result.success(Unit)
        }

        override suspend fun clearKickedMarker(
            databaseUrl: String,
            roomCode: String,
            uid: String,
        ): Result<Unit> {
            rooms[roomCode]?.kicked?.remove(uid)
            return Result.success(Unit)
        }

        fun simulateUserPresence(
            roomCode: String,
            uid: String,
            isConnected: Boolean,
        ) {
            val room = rooms[roomCode] ?: return
            val existing = room.users[uid] ?: return
            room.users[uid] = existing.copy(isConnected = isConnected, lastSeen = wallMs.get())
            notifyUsersChanged(roomCode)
        }

        fun simulateExternalHostPlayback(
            roomCode: String,
            playback: RtdbPlaybackState,
        ) {
            val room = rooms[roomCode] ?: return
            room.playback = playback
            roomSubscriptions
                .filter { it.roomCode == roomCode }
                .forEach { it.observer.onPlaybackChanged(playback) }
        }

        fun simulateHostClosed(roomCode: String) {
            val room = rooms[roomCode] ?: return
            room.meta = room.meta.copy(isClosed = true, lastActiveAt = wallMs.get())
            notifyMetaChanged(roomCode)
        }

        private fun notifyMetaChanged(roomCode: String) {
            val room = rooms[roomCode]
            roomSubscriptions
                .filter { it.roomCode == roomCode }
                .forEach { it.observer.onRoomMetaChanged(room?.meta) }
        }

        private fun notifyUsersChanged(roomCode: String) {
            val users = rooms[roomCode]?.users?.values?.toList().orEmpty()
            roomSubscriptions
                .filter { it.roomCode == roomCode }
                .forEach { it.observer.onUsersChanged(users) }
        }

        private fun notifyJoinRequestsChanged(roomCode: String) {
            val requests = rooms[roomCode]?.joinRequests?.values?.toList().orEmpty()
            roomSubscriptions
                .filter { it.roomCode == roomCode && it.isHost }
                .forEach { it.observer.onJoinRequestsChanged(requests) }
        }

        private fun notifyBufferingChanged(roomCode: String) {
            val entries = rooms[roomCode]?.buffering?.values?.toList().orEmpty()
            roomSubscriptions
                .filter { it.roomCode == roomCode && it.isHost }
                .forEach { it.observer.onBufferingChanged(entries) }
        }

        private fun notifySuggestionsChanged(roomCode: String) {
            val suggestions = rooms[roomCode]?.suggestions?.values?.toList().orEmpty()
            roomSubscriptions
                .filter { it.roomCode == roomCode }
                .forEach { it.observer.onSuggestionsChanged(suggestions) }
        }
    }

    private fun createClient(
        sessionStore: FakeSessionStore = FakeSessionStore(),
        backend: FakeRealtimeDatabaseBackend = FakeRealtimeDatabaseBackend(),
        authProvider: FakeAuthProvider = FakeAuthProvider("host-1"),
        databaseUrlProvider: FakeDatabaseUrlProvider = FakeDatabaseUrlProvider(),
        bridge: FakePlatformBridge = FakePlatformBridge(),
        elapsedMs: AtomicLong = AtomicLong(1_000L),
        wallMs: AtomicLong = AtomicLong(1_700_000_000_000L),
        allowInsecureDev: Boolean = false,
        connectTimeoutMs: Long = 500L,
        actionTimeoutMs: Long = 500L,
        joinApprovalTimeoutMs: Long = 500L,
        bufferWaitTimeoutMs: Long = 500L,
        initialReconnectDelayMs: Long = 20L,
        maxReconnectDelayMs: Long = 50L,
        maxReconnectAttempts: Int = 3,
        roomTtlMs: Long = 12 * 60 * 60 * 1000L,
        initialServerUrl: String? = "https://sargam-a77e6-default-rtdb.firebaseio.com",
    ): ListenTogetherClient =
        ListenTogetherClient(
            sessionStore = sessionStore,
            backend = backend,
            authProvider = authProvider,
            databaseUrlProvider = databaseUrlProvider,
            platformBridge = bridge,
            ioDispatcher = Dispatchers.Unconfined,
            elapsedRealtime = { elapsedMs.get() },
            wallClockMs = { wallMs.get() },
            allowInsecureDev = allowInsecureDev,
            connectTimeoutMs = connectTimeoutMs,
            actionTimeoutMs = actionTimeoutMs,
            joinApprovalTimeoutMs = joinApprovalTimeoutMs,
            bufferWaitTimeoutMs = bufferWaitTimeoutMs,
            initialReconnectDelayMs = initialReconnectDelayMs,
            maxReconnectDelayMs = maxReconnectDelayMs,
            maxReconnectAttempts = maxReconnectAttempts,
            roomTtlMs = roomTtlMs,
            initialServerUrl = initialServerUrl,
            observeServerUrlChanges = true,
        )

    private fun createManager(
        client: ListenTogetherClient,
        syncFeedbackWindowMs: Long = 0L,
        elapsedMs: AtomicLong = AtomicLong(1_000L),
    ): ListenTogetherManager =
        ListenTogetherManager(
            client = client,
            context = null,
            mainDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
            elapsedRealtime = { elapsedMs.get() },
            syncFeedbackWindowMs = syncFeedbackWindowMs,
            observePreferencesOnInit = false,
        )

    private fun track(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist",
        durationMs: Long = 180_000L,
    ): TrackInfo =
        TrackInfo(
            id = id,
            title = title,
            artist = artist,
            duration = durationMs,
        )

    private fun waitUntil(
        timeoutMs: Long = 2_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Condition was not satisfied within ${timeoutMs}ms")
            }
            Thread.sleep(10)
        }
    }

    // 1. Firebase RTDB Endpoint Configuration & Legacy Migration

    @Test
    fun `endpoint validation accepts firebase RTDB hosts, auto-detects google-services url, and rejects legacy ws`() {
        assertEquals("", ListenTogetherServers.defaultServerUrl)
        assertTrue(ListenTogetherServers.productionServers.isEmpty())
        assertTrue(ListenTogetherServers.availableServers(includeDevelopment = false).isEmpty())
        assertTrue(ListenTogetherServers.availableServers(includeDevelopment = true).all { it.isDevelopment })
        assertTrue(ListenTogetherServers.isLegacyUnavailableDefault("wss://walker-talks-information-needed.trycloudflare.com/ws"))
        assertTrue(ListenTogetherServers.isLegacyUnavailableDefault("wss://metroserver.meowery.eu/ws"))

        // Auto-detect from google-services.json when no user override is set
        val resolvedFromGoogleServices =
            ListenTogetherServers.resolveDatabaseEndpoint(
                configuredOverrideUrl = "",
                firebaseOptionsDatabaseUrl = "https://sargam-a77e6-default-rtdb.firebasedatabase.app/",
                allowInsecureDev = false,
            )
        assertTrue(resolvedFromGoogleServices is EndpointValidation.Valid)
        assertEquals(
            "https://sargam-a77e6-default-rtdb.firebasedatabase.app",
            (resolvedFromGoogleServices as EndpointValidation.Valid).normalizedUrl,
        )

        // Legacy trycloudflare override is ignored so google-services.json or NotConfigured takes over
        val legacyIgnored =
            ListenTogetherServers.resolveDatabaseEndpoint(
                configuredOverrideUrl = "wss://walker-talks-information-needed.trycloudflare.com/ws",
                firebaseOptionsDatabaseUrl = null,
                allowInsecureDev = false,
            )
        assertEquals(EndpointValidation.NotConfigured, legacyIgnored)

        // Reject arbitrary non-Firebase hosts and ws://
        val invalidHost = ListenTogetherServers.validateEndpoint("https://example.com/rtdb", allowInsecureDev = false)
        assertTrue(invalidHost is EndpointValidation.Invalid)
        assertEquals(EndpointErrorCode.UNSUPPORTED_HOST, (invalidHost as EndpointValidation.Invalid).errorCode)

        val wsScheme = ListenTogetherServers.validateEndpoint("wss://sargam-a77e6-default-rtdb.firebaseio.com", allowInsecureDev = false)
        assertTrue(wsScheme is EndpointValidation.Invalid)
        assertEquals(EndpointErrorCode.UNSUPPORTED_SCHEME, (wsScheme as EndpointValidation.Invalid).errorCode)

        // Local emulator http:// allowed only in debug builds
        val localInRelease = ListenTogetherServers.validateEndpoint("http://10.0.2.2:9000/?ns=sargam-a77e6", allowInsecureDev = false)
        assertTrue(localInRelease is EndpointValidation.Invalid)
        val localInDebug = ListenTogetherServers.validateEndpoint("http://10.0.2.2:9000/?ns=sargam-a77e6", allowInsecureDev = true)
        assertTrue(localInDebug is EndpointValidation.Valid)
        assertTrue((localInDebug as EndpointValidation.Valid).isLocalDevelopment)
    }

    @Test
    fun `legacy trycloudflare url is cleared and surfaced as NOT_CONFIGURED`() =
        runBlocking {
            val store = FakeSessionStore(initialServerUrl = "wss://walker-talks-information-needed.trycloudflare.com/ws")
            val backend = FakeRealtimeDatabaseBackend()
            val client = createClient(sessionStore = store, backend = backend, initialServerUrl = null)
            val events = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job = launch(Dispatchers.Unconfined) { client.events.collect { events.add(it) } }

            waitUntil { client.connectionState.value == ConnectionState.NOT_CONFIGURED }
            assertEquals("", store.getServerUrl())
            assertEquals("Firebase Realtime Database is not configured", client.connectionError.value)
            client.createRoom("Alice")
            assertEquals(0, backend.connectCalls.get())
            assertEquals(ConnectionState.NOT_CONFIGURED, client.connectionState.value)
            assertEquals("Firebase Realtime Database is not configured", client.connectionError.value)
            assertTrue(events.any { it is ListenTogetherEvent.NotConfigured })
            assertTrue(events.any { it is ListenTogetherEvent.ConnectionError && it.error.contains("not configured", ignoreCase = true) })

            events.clear()
            client.connect()
            assertEquals(0, backend.connectCalls.get())
            assertEquals(ConnectionState.NOT_CONFIGURED, client.connectionState.value)
            assertTrue(events.any { it is ListenTogetherEvent.NotConfigured })
            assertTrue(events.any { it is ListenTogetherEvent.ConnectionError && it.error.contains("not configured", ignoreCase = true) })
            job.cancel()
        }

    // 2. Authentication Requirement & Sign-Out Teardown

    @Test
    fun `signed out user receives auth_required and cannot open connection or create room`() =
        runBlocking {
            val backend = FakeRealtimeDatabaseBackend()
            val authProvider = FakeAuthProvider(initialUid = null)
            val client = createClient(backend = backend, authProvider = authProvider)
            val events = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job = launch(Dispatchers.Unconfined) { client.events.collect { events.add(it) } }

            assertFalse(client.isAuthenticated.value)
            client.createRoom("Alice")

            assertEquals(0, backend.connectCalls.get())
            assertTrue(events.any { it is ListenTogetherEvent.ServerError && it.code == "auth_required" })
            assertTrue(events.any { it is ListenTogetherEvent.ConnectionError })
            assertEquals(ConnectionState.ERROR, client.connectionState.value)

            authProvider.setUid("user-signed-in")
            waitUntil { client.isAuthenticated.value }
            job.cancel()
        }

    // 3. Connection Timeout, Handshake & Failure

    @Test
    fun `connection handshake timeout transitions to ERROR and emits ConnectionError`() =
        runBlocking {
            val backend = FakeRealtimeDatabaseBackend()
            val client = createClient(backend = backend, connectTimeoutMs = 40L)
            val events = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job = launch(Dispatchers.Unconfined) { client.events.collect { events.add(it) } }

            client.createRoom("Alice")
            assertEquals(1, backend.connectCalls.get())

            waitUntil { client.connectionState.value == ConnectionState.ERROR }
            assertTrue(client.connectionError.value?.contains("timed out", ignoreCase = true) == true)
            assertTrue(client.statusNotice.value is ListenTogetherNotice.ConnectionFailed)
            assertTrue(events.any { it is ListenTogetherEvent.ConnectionError })
            job.cancel()
        }

    @Test
    fun `initial connection failure surfaces ERROR immediately without stalling on retries`() {
        val backend = FakeRealtimeDatabaseBackend()
        val client = createClient(backend = backend, maxReconnectAttempts = 5)

        client.joinRoom("ABCD2345", "Bob")
        backend.simulateConnectionError(BackendFailure.NetworkError("Database unreachable"))

        assertEquals(ConnectionState.ERROR, client.connectionState.value)
        assertEquals("Database unreachable", client.connectionError.value)
        assertTrue(client.statusNotice.value is ListenTogetherNotice.ConnectionFailed)
        assertNull(client.reconnectProgress.value)
        assertEquals(1, backend.connectCalls.get())
    }

    // 4. Room Creation & Collision Retry

    @Test
    fun `room creation allocates unique 8-char code and retries on collision`() {
        val wallMs = AtomicLong(1_700_000_000_000L)
        val backend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
        backend.autoConnectOnSubscribe = true
        backend.rooms["TAKEN123"] =
            InMemoryRoom(
                code = "TAKEN123",
                meta = RtdbRoomMeta("other", 1L, 9_999_999_999_999L, 1L, false, true, false),
            )
        backend.generatedCodesQueue.addLast("TAKEN123")
        backend.generatedCodesQueue.addLast("FRESH789")

        val client = createClient(backend = backend, wallMs = wallMs)
        client.createRoom("Alice")

        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        assertTrue(client.isInRoom)
        assertTrue(client.isHost)
        assertEquals("FRESH789", client.roomState.value?.roomCode)
        assertEquals(8, client.roomState.value?.roomCode?.length)
    }

    // 5. Joining: Manual Approval, Rejection, Invalid Code & Blocked Users

    @Test
    fun `manual approval flow, join rejection, and invalid room code work cleanly`() =
        runBlocking {
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
            sharedBackend.autoConnectOnSubscribe = true

            val hostStore = FakeSessionStore().apply { autoApproveJoins = false }
            val hostClient =
                createClient(
                    sessionStore = hostStore,
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("host-1"),
                    wallMs = wallMs,
                )
            hostClient.createRoom("Alice")
            val code = hostClient.roomState.value!!.roomCode

            val guestClient =
                createClient(
                    sessionStore = FakeSessionStore(),
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("guest-1"),
                    wallMs = wallMs,
                )
            val guestEvents = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job = launch(Dispatchers.Unconfined) { guestClient.events.collect { guestEvents.add(it) } }

            // Invalid room code rejected before touching backend
            guestClient.joinRoom("1", "Bob")
            assertTrue(guestEvents.any { it is ListenTogetherEvent.JoinRejected })

            // Valid room enters pending approval; host approves
            guestEvents.clear()
            guestClient.joinRoom(code, "Bob")
            waitUntil { hostClient.pendingJoinRequests.value.any { it.userId == "guest-1" } }
            assertFalse(guestClient.isInRoom)

            hostClient.approveJoin("guest-1")
            waitUntil { guestClient.isInRoom }
            assertEquals(RoomRole.GUEST, guestClient.role.value)
            assertTrue(guestEvents.any { it is ListenTogetherEvent.JoinApproved })

            // Third user rejected by host
            val guest2Client =
                createClient(
                    sessionStore = FakeSessionStore(),
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("guest-2"),
                    wallMs = wallMs,
                )
            val g2Events = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job2 = launch(Dispatchers.Unconfined) { guest2Client.events.collect { g2Events.add(it) } }
            guest2Client.joinRoom(code, "Eve")
            waitUntil { hostClient.pendingJoinRequests.value.any { it.userId == "guest-2" } }
            hostClient.rejectJoin("guest-2", "Room full")
            waitUntil { g2Events.any { it is ListenTogetherEvent.JoinRejected && it.reason == "Room full" } }
            assertFalse(guest2Client.isInRoom)

            job.cancel()
            job2.cancel()
        }

    @Test
    fun `pending join approval fetches permitted room snapshot while keeping moderation data isolated and preserving auto-approve and reconnect`() =
        runBlocking {
            val wallMs = AtomicLong(1_700_000_000_000L)
            val currentActor = java.util.concurrent.atomic.AtomicReference<String?>(null)
            val sharedBackend =
                FakeRealtimeDatabaseBackend(
                    wallMs = wallMs,
                    actingUidProvider = { currentActor.get() },
                )
            sharedBackend.autoConnectOnSubscribe = true

            val hostStore = FakeSessionStore().apply { autoApproveJoins = false }
            val hostClient =
                createClient(
                    sessionStore = hostStore,
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("host-1"),
                    wallMs = wallMs,
                )
            currentActor.set("host-1")
            hostClient.createRoom("Alice")
            val code = hostClient.roomState.value!!.roomCode

            // Seed host playback and private moderation state (blocked user, kicked user, another pending join request)
            val activeTrack = TrackInfo(id = "trk-1", title = "Song One", artist = "Artist One", duration = 200_000L)
            hostClient.sendPlaybackAction(PlaybackActions.CHANGE_TRACK, trackInfo = activeTrack)
            hostClient.sendPlaybackAction(PlaybackActions.PLAY, position = 12_500L)

            val blockedGuest =
                createClient(
                    sessionStore = FakeSessionStore(),
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("blocked-u"),
                    wallMs = wallMs,
                )
            currentActor.set("blocked-u")
            blockedGuest.joinRoom(code, "BlockedUser")
            waitUntil { hostClient.pendingJoinRequests.value.any { it.userId == "blocked-u" } }
            currentActor.set("host-1")
            hostClient.approveJoin("blocked-u")
            hostClient.blockUser("BlockedUser")
            hostClient.kickUser("blocked-u", "Blocked")

            val otherPending =
                createClient(
                    sessionStore = FakeSessionStore(),
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("pending-other"),
                    wallMs = wallMs,
                )
            currentActor.set("pending-other")
            otherPending.joinRoom(code, "OtherPending")
            waitUntil { hostClient.pendingJoinRequests.value.any { it.userId == "pending-other" } }

            // Manual approval guest joins and waits via observePendingJoin
            val guestStore = FakeSessionStore()
            val guestClient =
                createClient(
                    sessionStore = guestStore,
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("guest-manual"),
                    wallMs = wallMs,
                )
            val guestEvents = CopyOnWriteArrayList<ListenTogetherEvent>()
            val guestJob = launch(Dispatchers.Unconfined) { guestClient.events.collect { guestEvents.add(it) } }
            currentActor.set("guest-manual")
            guestClient.joinRoom(code, "ManualGuest")
            waitUntil { hostClient.pendingJoinRequests.value.any { it.userId == "guest-manual" } }
            assertFalse(guestClient.isInRoom)

            // Host approves manual join -> guest receives permitted snapshot (meta, users, playback)
            currentActor.set("host-1")
            hostClient.approveJoin("guest-manual")
            waitUntil { guestClient.isInRoom }
            assertEquals(RoomRole.GUEST, guestClient.role.value)
            val approvedEvent = guestEvents.filterIsInstance<ListenTogetherEvent.JoinApproved>().lastOrNull()
            assertNotNull(approvedEvent)
            assertEquals(code, approvedEvent!!.roomCode)
            assertEquals("trk-1", approvedEvent.state.currentTrack?.id)
            assertTrue(approvedEvent.state.users.any { it.userId == "host-1" && it.isHost })
            assertTrue(approvedEvent.state.users.any { it.userId == "guest-manual" && !it.isHost })

            // Guest must NOT receive host-only moderation data (other joinRequests, blocked, kicked)
            assertTrue(guestClient.pendingJoinRequests.value.isEmpty())
            currentActor.set("guest-manual")
            assertTrue(sharedBackend.rejectJoin("https://sargam-a77e6-default-rtdb.asia-southeast1.firebasedatabase.app", code, "pending-other", "Spoof").isFailure)
            assertTrue(sharedBackend.approveJoin("https://sargam-a77e6-default-rtdb.asia-southeast1.firebasedatabase.app", code, "pending-other", "OtherPending").isFailure)
            assertTrue(sharedBackend.kickUser("https://sargam-a77e6-default-rtdb.asia-southeast1.firebasedatabase.app", code, "host-1", "Takeover", true).isFailure)

            // Reconnect preserves session for manually approved guest
            val persisted = guestStore.persistedSession
            assertNotNull(persisted)
            val reconnectingClient =
                createClient(
                    sessionStore = guestStore,
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("guest-manual"),
                    wallMs = wallMs,
                )
            val reconnectEvents = CopyOnWriteArrayList<ListenTogetherEvent>()
            val reconnectJob = launch(Dispatchers.Unconfined) { reconnectingClient.events.collect { reconnectEvents.add(it) } }
            reconnectingClient.connect()
            waitUntil { reconnectEvents.any { it is ListenTogetherEvent.Reconnected } }
            assertTrue(reconnectingClient.isInRoom)
            assertEquals("trk-1", reconnectingClient.roomState.value?.currentTrack?.id)

            // Auto-approval room flow also continues to work
            val autoHostStore = FakeSessionStore().apply { autoApproveJoins = true }
            val autoHost =
                createClient(
                    sessionStore = autoHostStore,
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("host-auto"),
                    wallMs = wallMs,
                )
            currentActor.set("host-auto")
            autoHost.createRoom("AutoHost")
            val autoCode = autoHost.roomState.value!!.roomCode

            val autoGuest =
                createClient(
                    sessionStore = FakeSessionStore(),
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("guest-auto"),
                    wallMs = wallMs,
                )
            currentActor.set("guest-auto")
            autoGuest.joinRoom(autoCode, "AutoGuest")
            waitUntil { autoGuest.isInRoom }
            assertEquals(RoomRole.GUEST, autoGuest.role.value)

            guestJob.cancel()
            reconnectJob.cancel()
        }

    // 6. Unauthorized Guest/Non-Member Writes Blocked

    @Test
    fun `unauthorized playback and moderation writes by non-host are rejected`() =
        runBlocking {
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
            sharedBackend.autoConnectOnSubscribe = true

            val hostClient =
                createClient(
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("host-1"),
                    wallMs = wallMs,
                )
            hostClient.createRoom("Alice")
            val code = hostClient.roomState.value!!.roomCode

            val guestClient =
                createClient(
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("guest-1"),
                    wallMs = wallMs,
                )
            guestClient.joinRoom(code, "Bob")
            assertTrue(guestClient.isInRoom)

            // Client-side guard prevents guest from writing playback/moderation
            val writesBefore = sharedBackend.playbackWrites.size
            guestClient.sendPlaybackAction(PlaybackActions.PLAY, trackId = "t1", position = 1000L)
            assertEquals(writesBefore, sharedBackend.playbackWrites.size)

            // Direct backend tamper attempt from guest UID is rejected by backend/rules contract
            sharedBackend.actingUidProvider = { "guest-1" }
            val playbackResult =
                sharedBackend.writePlaybackState(
                    "https://sargam-a77e6-default-rtdb.firebaseio.com",
                    code,
                    RtdbPlaybackState(action = PlaybackActions.PLAY, isPlaying = true, updatedBy = "guest-1", revision = 99L),
                )
            assertTrue(playbackResult.isFailure)
            assertTrue(playbackResult.exceptionOrNull() is BackendFailure.PermissionDenied)

            val kickResult =
                sharedBackend.kickUser(
                    "https://sargam-a77e6-default-rtdb.firebaseio.com",
                    code,
                    "host-1",
                    "Hijack",
                    blockUser = false,
                )
            assertTrue(kickResult.isFailure)
            assertTrue(kickResult.exceptionOrNull() is BackendFailure.PermissionDenied)
        }

    // 7. Reconnect with Bounded Backoff & Network Loss Recovery

    @Test
    fun `active session reconnects with bounded backoff and restores room on RECONNECTED`() {
        val wallMs = AtomicLong(1_700_000_000_000L)
        val backend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
        val client =
            createClient(
                backend = backend,
                wallMs = wallMs,
                initialReconnectDelayMs = 20L,
                maxReconnectDelayMs = 40L,
                maxReconnectAttempts = 3,
            )

        client.createRoom("Alice")
        backend.simulateConnected(true, 0)
        assertTrue(client.isInRoom)
        assertTrue(client.isHost)

        // Connection drops while in active room -> RECONNECTING
        backend.simulateConnected(false, 0)
        assertEquals(ConnectionState.RECONNECTING, client.connectionState.value)
        assertEquals(1 to 3, client.reconnectProgress.value)

        waitUntil { backend.connectCalls.get() == 2 }
        backend.simulateConnected(true, backend.connectionObservers.lastIndex)

        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        assertNull(client.reconnectProgress.value)
        assertTrue(client.isHost)
        assertTrue(client.isInRoom)
    }

    @Test
    fun `network loss pauses reconnects and network restoration triggers reconnect`() {
        val backend = FakeRealtimeDatabaseBackend()
        val bridge = FakePlatformBridge(initialNetworkConnected = true)
        val client = createClient(backend = backend, bridge = bridge)

        client.createRoom("Alice")
        backend.simulateConnected(true, 0)
        assertTrue(client.isInRoom)

        bridge.setNetworkConnected(false)
        backend.simulateConnected(false, 0)
        assertEquals(ConnectionState.DISCONNECTED, client.connectionState.value)
        assertEquals("No internet connection", client.connectionError.value)
        assertEquals(1, backend.connectCalls.get())

        bridge.setNetworkConnected(true)
        waitUntil { backend.connectCalls.get() == 2 }
        backend.simulateConnected(true, backend.connectionObservers.lastIndex)
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        assertTrue(client.isInRoom)
    }

    // 8. Host Transfer

    @Test
    fun `host transfer updates guest to host and broadcasts current playback state`() {
        val wallMs = AtomicLong(1_700_000_000_000L)
        val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
        sharedBackend.autoConnectOnSubscribe = true

        val hostClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("host-1"),
                wallMs = wallMs,
            )
        hostClient.createRoom("Alice")
        val code = hostClient.roomState.value!!.roomCode

        val guestClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("guest-1"),
                wallMs = wallMs,
            )
        val guestManager = createManager(guestClient)
        val guestAdapter = FakePlayerAdapter()
        guestManager.initialize()
        guestManager.setPlayerAdapter(guestAdapter)

        guestClient.joinRoom(code, "Bob")
        assertEquals(RoomRole.GUEST, guestClient.role.value)
        assertTrue(guestAdapter.shouldBlockPlaybackChanges?.invoke() == true)

        guestAdapter.playWhenReady = true
        guestAdapter.currentTrackId = "track-42"
        guestAdapter.currentMetadata =
            MediaMetadata(
                id = "track-42",
                title = "Current Song",
                artists = listOf(Artist(id = "a1", name = "Artist")),
                duration = 200,
            )
        guestAdapter.currentPosition = 12_500L
        val writesBefore = sharedBackend.playbackWrites.size

        hostClient.transferHost("guest-1")
        waitUntil { guestClient.role.value == RoomRole.HOST && hostClient.role.value == RoomRole.GUEST }

        assertTrue(guestAdapter.shouldBlockPlaybackChanges?.invoke() == false)
        val newActions = sharedBackend.playbackWrites.drop(writesBefore).map { it.action }
        assertTrue(newActions.contains(PlaybackActions.CHANGE_TRACK))
        assertTrue(newActions.contains(PlaybackActions.PLAY))
        guestManager.leaveRoom()
    }

    // 9. Participant Presence Lifecycle

    @Test
    fun `participant lifecycle events update roomState users accurately`() {
        val wallMs = AtomicLong(1_700_000_000_000L)
        val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
        sharedBackend.autoConnectOnSubscribe = true

        val hostClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("host-1"),
                wallMs = wallMs,
            )
        hostClient.createRoom("Alice")
        val code = hostClient.roomState.value!!.roomCode

        val guestClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("u2"),
                wallMs = wallMs,
            )
        guestClient.joinRoom(code, "Bob")
        assertEquals(2, hostClient.roomState.value?.users?.size)

        sharedBackend.simulateUserPresence(code, "u2", isConnected = false)
        assertFalse(hostClient.roomState.value?.users?.first { it.userId == "u2" }?.isConnected ?: true)

        sharedBackend.simulateUserPresence(code, "u2", isConnected = true)
        assertTrue(hostClient.roomState.value?.users?.first { it.userId == "u2" }?.isConnected ?: false)

        guestClient.leaveRoom()
        assertEquals(listOf("host-1"), hostClient.roomState.value?.users?.map { it.userId })
    }

    // 10. Duplicate Connection & Stale Connection Handle Prevention

    @Test
    fun `duplicate connect calls and stale connection observer callbacks are ignored`() {
        val backend = FakeRealtimeDatabaseBackend()
        val client = createClient(backend = backend)

        client.connect()
        client.connect()
        assertEquals(1, backend.connectCalls.get())

        backend.simulateConnected(true, 0)
        client.connect()
        assertEquals(1, backend.connectCalls.get())

        client.forceReconnect()
        waitUntil { backend.connectCalls.get() == 2 }
        backend.simulateConnected(true, backend.connectionObservers.lastIndex)
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)

        // Old observer fires error/disconnect; active connection #1 remains connected
        backend.simulateConnectionError(BackendFailure.NetworkError("Stale connection failure"), 0)
        backend.simulateConnected(false, 0)
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        assertNull(client.connectionError.value)
    }

    // 11. Late Joiner Sync, Buffer Coordination & Speed Lock

    @Test
    fun `guest late join syncs playback volume and locks speed to 1x preserving pitch until leave`() {
        val wallMs = AtomicLong(2_000L)
        val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
        sharedBackend.autoConnectOnSubscribe = true

        val hostClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("host-1"),
                wallMs = wallMs,
            )
        hostClient.createRoom("Alice")
        val code = hostClient.roomState.value!!.roomCode
        val room = sharedBackend.rooms[code]!!
        room.playback =
            RtdbPlaybackState(
                action = PlaybackActions.PLAY,
                trackId = "t1",
                trackInfo = track("t1", "Track One"),
                position = 42_000L,
                isPlaying = true,
                volume = 0.55f,
                serverTime = 2_000L,
                revision = 3L,
                updatedBy = "host-1",
            )

        val guestClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("guest-1"),
                wallMs = wallMs,
            )
        val guestManager = createManager(guestClient)
        val adapter = FakePlayerAdapter()
        adapter.playbackParameters = PlaybackParameters(1.5f, 1.15f)
        guestManager.initialize()
        guestManager.setPlayerAdapter(adapter)

        guestClient.joinRoom(code, "GuestUser")

        assertEquals(1.0f, adapter.playbackParameters.speed, 0.001f)
        assertEquals(1.15f, adapter.playbackParameters.pitch, 0.001f)
        assertEquals(0.55f, adapter.playerVolumeFlow.value, 0.001f)
        assertEquals("t1", adapter.currentTrackId)
        assertTrue(room.buffering.containsKey("guest-1"))

        // Manual speed change while in room is clamped back to 1.0f
        adapter.simulatePlaybackParametersChange(PlaybackParameters(1.75f, 1.15f))
        assertEquals(1.0f, adapter.playbackParameters.speed, 0.001f)
        assertEquals(1.15f, adapter.playbackParameters.pitch, 0.001f)

        // Buffer completion triggers playback seek & play
        runBlocking { sharedBackend.writeBufferComplete("https://sargam-a77e6-default-rtdb.firebaseio.com", code, "t1") }
        assertTrue(adapter.playWhenReady)
        assertEquals(42_000L, adapter.currentPosition)

        // Leaving room restores original 1.5x speed
        guestManager.leaveRoom()
        assertEquals(1.5f, adapter.playbackParameters.speed, 0.001f)
        assertEquals(1.15f, adapter.playbackParameters.pitch, 0.001f)
    }

    // 12. Host Seek, Track Changes, Guest Queue Clear & Suggestions

    @Test
    fun `host seek and track change sync to RTDB and guest queue clear plus suggestion approval work`() {
        val wallMs = AtomicLong(1_700_000_000_000L)
        val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
        sharedBackend.autoConnectOnSubscribe = true

        val hostClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("host-1"),
                wallMs = wallMs,
            )
        val hostManager = createManager(hostClient)
        val hostAdapter = FakePlayerAdapter()
        hostManager.initialize()
        hostManager.setPlayerAdapter(hostAdapter)
        hostClient.createRoom("HostUser")
        val code = hostClient.roomState.value!!.roomCode

        hostAdapter.playWhenReady = true
        val track2 =
            MediaMetadata(
                id = "t2",
                title = "Track Two",
                artists = listOf(Artist(id = "a2", name = "Artist Two")),
                duration = 210,
            )
        hostAdapter.simulateHostTrackTransition(track2)
        hostAdapter.simulateHostSeek(15_000L)

        assertTrue(sharedBackend.playbackWrites.any { it.action == PlaybackActions.CHANGE_TRACK && it.trackInfo?.id == "t2" })
        assertTrue(sharedBackend.playbackWrites.any { it.action == PlaybackActions.PLAY && it.trackId == "t2" })
        assertTrue(sharedBackend.playbackWrites.any { it.action == PlaybackActions.SEEK && it.position == 15_000L })

        // Guest joins and suggests a track
        val guestClient =
            createClient(
                backend = sharedBackend,
                authProvider = FakeAuthProvider("g1"),
                wallMs = wallMs,
            )
        val guestManager = createManager(guestClient)
        val guestAdapter = FakePlayerAdapter()
        guestManager.initialize()
        guestManager.setPlayerAdapter(guestAdapter)
        guestClient.joinRoom(code, "Guest")

        guestClient.suggestTrack(track("suggested-1", "Suggested Song"))
        waitUntil { hostClient.pendingSuggestions.value.isNotEmpty() }
        val suggestionId = hostClient.pendingSuggestions.value.first().suggestionId
        hostClient.approveSuggestion(suggestionId)
        assertTrue(guestClient.roomState.value?.queue?.any { it.id == "suggested-1" } == true)

        // Host clears queue -> guest removes upcoming items while preserving current track
        val beforeClearCount = guestAdapter.mediaItemCount
        assertTrue(beforeClearCount >= 2)
        hostClient.sendPlaybackAction(PlaybackActions.QUEUE_CLEAR, queue = emptyList())
        assertTrue(guestClient.roomState.value?.queue?.isEmpty() == true)
        assertEquals(listOf("t2"), guestAdapter.mediaItems.map { it.id })

        guestManager.leaveRoom()
        hostManager.leaveRoom()
    }

    // 13. Feedback-Loop & Duplicate Event Prevention

    @Test
    fun `host echo and stale revisions are ignored and guest sync never rebroadcasts playback writes`() {
        val wallMs = AtomicLong(1_700_000_000_000L)
        val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
        sharedBackend.autoConnectOnSubscribe = true

        val hostClient = createClient(backend = sharedBackend, authProvider = FakeAuthProvider("host-1"), wallMs = wallMs)
        val hostManager = createManager(hostClient)
        val hostAdapter = FakePlayerAdapter()
        hostManager.initialize()
        hostManager.setPlayerAdapter(hostAdapter)
        hostClient.createRoom("Host")
        val code = hostClient.roomState.value!!.roomCode

        // Host sends PLAY; RTDB echoes same snapshot back to host with updatedBy="host-1"
        val writesBeforeEcho = sharedBackend.playbackWrites.size
        hostClient.sendPlaybackAction(PlaybackActions.PLAY, trackId = "t1", position = 1000L)
        assertEquals(writesBeforeEcho + 1, sharedBackend.playbackWrites.size)

        // Guest joins and receives SYNC -> must not rebroadcast playback writes, and duplicate/stale revision is ignored
        val guestClient = createClient(backend = sharedBackend, authProvider = FakeAuthProvider("g1"), wallMs = wallMs)
        val guestManager = createManager(guestClient)
        val guestAdapter = FakePlayerAdapter()
        guestManager.initialize()
        guestManager.setPlayerAdapter(guestAdapter)
        guestClient.joinRoom(code, "Guest")

        val writesBeforeGuestSync = sharedBackend.playbackWrites.size
        sharedBackend.simulateExternalHostPlayback(
            code,
            RtdbPlaybackState(
                action = PlaybackActions.PLAY,
                trackId = "t1",
                trackInfo = track("t1"),
                position = 5_000L,
                isPlaying = true,
                serverTime = wallMs.get(),
                revision = 5L,
                updatedBy = "host-1",
            ),
        )
        assertTrue(guestAdapter.playWhenReady)
        assertEquals(5_000L, guestAdapter.currentPosition)
        assertEquals(writesBeforeGuestSync, sharedBackend.playbackWrites.size)

        // Duplicate / older revision (5L and 4L) must be ignored and must not overwrite position 5_000L
        guestAdapter.currentPosition = 9_999L
        sharedBackend.simulateExternalHostPlayback(
            code,
            RtdbPlaybackState(
                action = PlaybackActions.SEEK,
                trackId = "t1",
                position = 1_234L,
                isPlaying = true,
                serverTime = wallMs.get(),
                revision = 5L,
                updatedBy = "host-1",
            ),
        )
        assertNotEquals(1_234L, guestAdapter.currentPosition)

        guestManager.leaveRoom()
        hostManager.leaveRoom()
    }

    // 14. Room Expiry & Session Cleanup on Kick / Room Closed

    @Test
    fun `expired room rejects join and reconnect and kick cleans up state`() =
        runBlocking {
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
            sharedBackend.autoConnectOnSubscribe = true

            val hostClient =
                createClient(
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("host-1"),
                    wallMs = wallMs,
                    roomTtlMs = 60_000L,
                )
            hostClient.createRoom("Alice")
            val code = hostClient.roomState.value!!.roomCode

            val guestStore = FakeSessionStore()
            val guestBridge = FakePlatformBridge()
            val guestClient =
                createClient(
                    sessionStore = guestStore,
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("g1"),
                    bridge = guestBridge,
                    wallMs = wallMs,
                )
            val guestManager = createManager(guestClient)
            val guestAdapter = FakePlayerAdapter()
            guestAdapter.setMuted(true)
            guestManager.initialize()
            guestManager.setPlayerAdapter(guestAdapter)
            guestClient.joinRoom(code, "Guest")
            assertNotNull(guestStore.persistedSession)

            // Host kicks guest -> cleanup
            hostClient.kickUser("g1", "Removed by host")
            assertFalse(guestClient.isInRoom)
            assertNull(guestStore.persistedSession)
            assertTrue(guestAdapter.listeners.isEmpty())
            assertTrue(guestAdapter.isMutedFlow.value)
            assertTrue(guestClient.statusNotice.value is ListenTogetherNotice.Kicked)
            assertTrue(guestBridge.wakeLockReleases > 0)

            // Advance wall clock past TTL -> new join is rejected due to expiry
            wallMs.addAndGet(120_000L)
            val lateGuest =
                createClient(
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("g2"),
                    wallMs = wallMs,
                )
            val lateEvents = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job = launch(Dispatchers.Unconfined) { lateGuest.events.collect { lateEvents.add(it) } }
            lateGuest.joinRoom(code, "LateGuest")
            assertFalse(lateGuest.isInRoom)
            assertTrue(lateEvents.any { it is ListenTogetherEvent.JoinRejected })
            job.cancel()

            // Host closing room notifies active guests cleanly
            val wallMs2 = AtomicLong(1_700_000_000_000L)
            val backend2 = FakeRealtimeDatabaseBackend(wallMs = wallMs2).apply { autoConnectOnSubscribe = true }
            val h2 = createClient(backend = backend2, authProvider = FakeAuthProvider("h2"), wallMs = wallMs2)
            h2.createRoom("Host2")
            val code2 = h2.roomState.value!!.roomCode
            val g2 = createClient(backend = backend2, authProvider = FakeAuthProvider("g2"), wallMs = wallMs2)
            val g2Events = CopyOnWriteArrayList<ListenTogetherEvent>()
            val g2Job = launch(Dispatchers.Unconfined) { g2.events.collect { g2Events.add(it) } }
            g2.joinRoom(code2, "Guest2")
            assertTrue(g2.isInRoom)

            backend2.simulateHostClosed(code2)
            assertFalse(g2.isInRoom)
            assertTrue(g2.statusNotice.value is ListenTogetherNotice.RoomClosed)
            assertTrue(g2Events.any { it is ListenTogetherEvent.RoomClosed })
            g2Job.cancel()
        }

    // 15. Authentication Expiry & Sensitive Log Redaction

    @Test
    fun `authentication expiry clears room and logs never expose secrets or room codes`() =
        runBlocking {
            val secretRoomCode = "SECRET99"
            val privateUsername = "PrivateUserAlice"

            val wallMs = AtomicLong(1_700_000_000_000L)
            val store = FakeSessionStore()
            val backend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
            backend.autoConnectOnSubscribe = true
            backend.generatedCodesQueue.addLast(secretRoomCode)

            val client =
                createClient(
                    sessionStore = store,
                    backend = backend,
                    authProvider = FakeAuthProvider("uid-secret-1"),
                    wallMs = wallMs,
                )
            val manager = createManager(client)
            val adapter = FakePlayerAdapter()
            adapter.playbackParameters = PlaybackParameters(1.4f, 1.0f)
            manager.initialize()
            manager.setPlayerAdapter(adapter)

            val events = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job = launch(Dispatchers.Unconfined) { client.events.collect { events.add(it) } }

            client.createRoom(privateUsername)
            assertEquals(1.0f, adapter.playbackParameters.speed, 0.001f)
            assertNotNull(store.persistedSession)

            manager.onAuthenticationExpired("Account signed out")

            assertFalse(client.isInRoom)
            assertNull(store.persistedSession)
            assertEquals(1.4f, adapter.playbackParameters.speed, 0.001f)
            assertTrue(client.statusNotice.value is ListenTogetherNotice.SessionExpired)
            assertTrue(events.any { it is ListenTogetherEvent.SessionExpired })

            val allLogsText =
                client.logs.value.joinToString("\n") { entry ->
                    "${entry.message} ${entry.details.orEmpty()}"
                }
            assertFalse(allLogsText.contains(secretRoomCode))
            assertFalse(allLogsText.contains("rtdb:"))
            assertFalse(allLogsText.contains(privateUsername))
            assertFalse(allLogsText.contains("uid-secret-1"))
            job.cancel()
        }

    @Test
    fun `invited room code enforces authentication and manual host approval before joining`() =
        runBlocking {
            val wallMs = AtomicLong(1_700_000_000_000L)
            val sharedBackend = FakeRealtimeDatabaseBackend(wallMs = wallMs)
            sharedBackend.autoConnectOnSubscribe = true

            val hostStore = FakeSessionStore().apply { autoApproveJoins = false }
            val hostClient =
                createClient(
                    sessionStore = hostStore,
                    backend = sharedBackend,
                    authProvider = FakeAuthProvider("host-invite-1"),
                    wallMs = wallMs,
                )
            hostClient.createRoom("HostAlice")
            val invitedCode = hostClient.roomState.value!!.roomCode

            val guestAuth = FakeAuthProvider(initialUid = null)
            val guestClient =
                createClient(
                    sessionStore = FakeSessionStore(),
                    backend = sharedBackend,
                    authProvider = guestAuth,
                    wallMs = wallMs,
                )
            val guestEvents = CopyOnWriteArrayList<ListenTogetherEvent>()
            val job = launch(Dispatchers.Unconfined) { guestClient.events.collect { guestEvents.add(it) } }

            // Unauthenticated user cannot join even with a valid invited room code
            assertFalse(guestClient.isAuthenticated.value)
            guestClient.joinRoom(invitedCode, "GuestBob")
            assertFalse(guestClient.isInRoom)
            assertTrue(guestEvents.any { it is ListenTogetherEvent.ServerError && it.code == "auth_required" })
            assertTrue(hostClient.pendingJoinRequests.value.isEmpty())

            // After signing in and explicitly requesting join, host manual approval is still required
            guestEvents.clear()
            guestAuth.setUid("guest-invite-1")
            waitUntil { guestClient.isAuthenticated.value }

            guestClient.joinRoom(invitedCode, "GuestBob")
            waitUntil { hostClient.pendingJoinRequests.value.any { it.userId == "guest-invite-1" } }
            assertFalse(guestClient.isInRoom)
            assertEquals(RoomRole.NONE, guestClient.role.value)

            hostClient.approveJoin("guest-invite-1")
            waitUntil { guestClient.isInRoom }
            assertEquals(RoomRole.GUEST, guestClient.role.value)
            assertTrue(guestEvents.any { it is ListenTogetherEvent.JoinApproved })
            job.cancel()
        }
}
