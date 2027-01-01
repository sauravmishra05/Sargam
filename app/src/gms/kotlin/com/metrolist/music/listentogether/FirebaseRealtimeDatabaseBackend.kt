/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseException
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object PlatformListenTogetherBackendFactory {
    fun create(): ListenTogetherRealtimeBackend = FirebaseRealtimeDatabaseBackend()
}

@Singleton
class FirebaseOptionsDatabaseUrlProvider @Inject constructor() : ListenTogetherDatabaseUrlProvider {
    override fun getFirebaseOptionsDatabaseUrl(): String? =
        runCatching {
            FirebaseApp.getInstance().options.databaseUrl?.takeIf { it.isNotBlank() }
        }.getOrNull()
}

@Singleton
internal class FirebaseRealtimeDatabaseBackend internal constructor(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ListenTogetherRealtimeBackend {
    @Inject
    constructor() : this(Dispatchers.IO)
    companion object {
        private const val ROOMS_PATH = "rooms"
        private const val META_NODE = "meta"
        private const val USERS_NODE = "users"
        private const val PLAYBACK_NODE = "playback"
        private const val JOIN_REQUESTS_NODE = "joinRequests"
        private const val BUFFERING_NODE = "buffering"
        private const val BUFFER_SIGNAL_NODE = "bufferSignal"
        private const val SUGGESTIONS_NODE = "suggestions"
        private const val BLOCKED_NODE = "blocked"
        private const val KICKED_NODE = "kicked"

        private const val ROOM_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val ROOM_CODE_LENGTH = 8
        private const val MAX_CREATE_RETRIES = 5
    }

    private val random = SecureRandom()

    private fun database(databaseUrl: String): FirebaseDatabase =
        FirebaseDatabase.getInstance(databaseUrl).apply {
            goOnline()
        }

    private fun roomRef(
        db: FirebaseDatabase,
        roomCode: String,
    ): DatabaseReference = db.getReference(ROOMS_PATH).child(roomCode)

    private fun generateRoomCode(): String =
        buildString(ROOM_CODE_LENGTH) {
            repeat(ROOM_CODE_LENGTH) {
                append(ROOM_CODE_ALPHABET[random.nextInt(ROOM_CODE_ALPHABET.length)])
            }
        }

    override fun connect(
        databaseUrl: String,
        observer: RtdbConnectionObserver,
    ): BackendHandle {
        val db =
            try {
                database(databaseUrl)
            } catch (e: Exception) {
                observer.onError(mapException(e))
                return BackendHandle {}
            }

        val connectedRef = db.getReference(".info/connected")
        val offsetRef = db.getReference(".info/serverTimeOffset")

        val connectedListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    observer.onConnectedChanged(snapshot.getValue(Boolean::class.java) == true)
                }

                override fun onCancelled(error: DatabaseError) {
                    observer.onError(mapDatabaseError(error))
                }
            }

        val offsetListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val offset = (snapshot.value as? Number)?.toLong() ?: 0L
                    observer.onServerTimeOffsetChanged(offset)
                }

                override fun onCancelled(error: DatabaseError) {
                    observer.onError(mapDatabaseError(error))
                }
            }

        connectedRef.addValueEventListener(connectedListener)
        offsetRef.addValueEventListener(offsetListener)

        return BackendHandle {
            runCatching { connectedRef.removeEventListener(connectedListener) }
            runCatching { offsetRef.removeEventListener(offsetListener) }
        }
    }

    override suspend fun createRoom(
        databaseUrl: String,
        uid: String,
        username: String,
        autoApproveJoins: Boolean,
        autoApproveSuggestions: Boolean,
        ttlMs: Long,
    ): Result<RtdbRoomSnapshot> =
        runCatching {
            val db = database(databaseUrl)
            var lastError: Exception? = null

            repeat(MAX_CREATE_RETRIES) {
                val roomCode = generateRoomCode()
                val room = roomRef(db, roomCode)
                val existingMeta = room.child(META_NODE).get().awaitResult()
                if (existingMeta.exists()) {
                    return@repeat
                }

                val approxNow = System.currentTimeMillis()
                val boundedTtl = ttlMs.coerceIn(60_000L, 24 * 60 * 60 * 1000L)
                val metaMap =
                    mapOf(
                        "hostId" to uid,
                        "createdAt" to ServerValue.TIMESTAMP,
                        "expiresAt" to (approxNow + boundedTtl),
                        "lastActiveAt" to ServerValue.TIMESTAMP,
                        "isClosed" to false,
                        "autoApproveJoins" to autoApproveJoins,
                        "autoApproveSuggestions" to autoApproveSuggestions,
                    )

                try {
                    room.child(META_NODE).setValue(metaMap).awaitResult()
                } catch (e: Exception) {
                    lastError = e
                    val mapped = mapException(e)
                    if (mapped is BackendFailure.PermissionDenied) {
                        // Likely a code collision or unauthenticated; retry unless auth issue
                        return@repeat
                    }
                    throw mapped
                }

                val userMap =
                    mapOf(
                        "userId" to uid,
                        "username" to username,
                        "isHost" to true,
                        "isConnected" to true,
                        "joinedAt" to ServerValue.TIMESTAMP,
                        "lastSeen" to ServerValue.TIMESTAMP,
                    )

                val initialPlayback =
                    RtdbPlaybackState(
                        action = PlaybackActions.PAUSE,
                        position = 0L,
                        isPlaying = false,
                        volume = 1f,
                        revision = 0L,
                        updatedBy = uid,
                    )

                try {
                    room.child(USERS_NODE).child(uid).setValue(userMap).awaitResult()
                    room.child(PLAYBACK_NODE).setValue(playbackToMap(initialPlayback)).awaitResult()
                } catch (e: Exception) {
                    runCatching { room.child(META_NODE).removeValue().awaitResult() }
                    throw mapException(e)
                }

                registerDisconnectHook(room.child(USERS_NODE).child(uid))
                return@runCatching fetchSnapshotInternal(room, roomCode)
            }

            throw mapException(lastError ?: IllegalStateException("Failed to create unique room"))
        }.recoverCatching { throw mapException(it) }

    override suspend fun requestJoinRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        username: String,
        estimatedServerNowMs: Long,
    ): Result<RtdbJoinAttemptResult> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)

            val metaSnapshot =
                try {
                    room.child(META_NODE).get().awaitResult()
                } catch (e: Exception) {
                    val mapped = mapException(e)
                    if (mapped is BackendFailure.PermissionDenied) {
                        val blockedSnap = runCatching { room.child(BLOCKED_NODE).child(uid).get().awaitResult() }.getOrNull()
                        if (blockedSnap?.exists() == true) {
                            throw BackendFailure.Rejected("You are blocked from this room")
                        }
                        throw BackendFailure.RoomNotFound("Room does not exist or has expired")
                    }
                    throw mapped
                }

            val meta = parseMeta(metaSnapshot)
                ?: throw BackendFailure.RoomNotFound("Room does not exist")

            if (meta.isClosed) {
                throw BackendFailure.RoomClosed("Room is closed")
            }
            if (meta.expiresAt in 1..estimatedServerNowMs) {
                throw BackendFailure.RoomExpired("Room has expired")
            }

            val blockedSnap = runCatching { room.child(BLOCKED_NODE).child(uid).get().awaitResult() }.getOrNull()
            if (blockedSnap?.exists() == true) {
                throw BackendFailure.Rejected("You are blocked from this room")
            }

            // If user is already an active participant (e.g. fast rejoin), restore directly.
            val existingSelf = runCatching { room.child(USERS_NODE).child(uid).get().awaitResult() }.getOrNull()
            if (existingSelf?.exists() == true) {
                room
                    .child(USERS_NODE)
                    .child(uid)
                    .updateChildren(
                        mapOf(
                            "isConnected" to true,
                            "lastSeen" to ServerValue.TIMESTAMP,
                        ),
                    ).awaitResult()
                registerDisconnectHook(room.child(USERS_NODE).child(uid))
                return@runCatching RtdbJoinAttemptResult.Approved(fetchSnapshotInternal(room, roomCode))
            }

            if (meta.autoApproveJoins) {
                val userMap =
                    mapOf(
                        "userId" to uid,
                        "username" to username,
                        "isHost" to false,
                        "isConnected" to true,
                        "joinedAt" to ServerValue.TIMESTAMP,
                        "lastSeen" to ServerValue.TIMESTAMP,
                    )
                room.child(USERS_NODE).child(uid).setValue(userMap).awaitResult()
                registerDisconnectHook(room.child(USERS_NODE).child(uid))
                return@runCatching RtdbJoinAttemptResult.Approved(fetchSnapshotInternal(room, roomCode))
            }

            val requestMap =
                mapOf(
                    "userId" to uid,
                    "username" to username,
                    "status" to "pending",
                    "requestedAt" to ServerValue.TIMESTAMP,
                )
            room.child(JOIN_REQUESTS_NODE).child(uid).setValue(requestMap).awaitResult()
            RtdbJoinAttemptResult.PendingApproval
        }.recoverCatching { throw mapException(it) }

    override fun observePendingJoin(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        observer: RtdbPendingJoinObserver,
    ): BackendHandle {
        val db = database(databaseUrl)
        val room = roomRef(db, roomCode)
        val userRef = room.child(USERS_NODE).child(uid)
        val requestRef = room.child(JOIN_REQUESTS_NODE).child(uid)
        val metaRef = room.child(META_NODE)
        val resolved = AtomicBoolean(false)
        val closed = AtomicBoolean(false)
        val pendingJob = SupervisorJob()
        val pendingScope = CoroutineScope(ioDispatcher + pendingJob)

        val userListenerRef = AtomicReference<ValueEventListener?>(null)
        val requestListenerRef = AtomicReference<ValueEventListener?>(null)
        val metaListenerRef = AtomicReference<ValueEventListener?>(null)

        fun detachListeners() {
            userListenerRef.getAndSet(null)?.let { listener ->
                runCatching { userRef.removeEventListener(listener) }
            }
            requestListenerRef.getAndSet(null)?.let { listener ->
                runCatching { requestRef.removeEventListener(listener) }
            }
            metaListenerRef.getAndSet(null)?.let { listener ->
                runCatching { metaRef.removeEventListener(listener) }
            }
        }

        val userListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (!snapshot.exists() || !resolved.compareAndSet(false, true)) return
                    detachListeners()
                    registerDisconnectHook(userRef)
                    pendingScope.launch {
                        try {
                            val roomSnapshot = fetchSnapshotInternal(room, roomCode)
                            if (!closed.get()) {
                                observer.onApproved(roomSnapshot)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!closed.get()) {
                                observer.onUnavailable(mapException(e))
                            }
                        }
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    if (resolved.compareAndSet(false, true)) {
                        detachListeners()
                        observer.onUnavailable(mapDatabaseError(error))
                    }
                }
            }

        val requestListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (!snapshot.exists() || resolved.get()) return
                    val status = snapshot.child("status").getValue(String::class.java)
                    if (status == "rejected" && resolved.compareAndSet(false, true)) {
                        detachListeners()
                        val reason = snapshot.child("reason").getValue(String::class.java) ?: "Rejected by host"
                        runCatching { requestRef.removeValue() }
                        observer.onRejected(reason)
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    if (resolved.compareAndSet(false, true)) {
                        detachListeners()
                        observer.onUnavailable(mapDatabaseError(error))
                    }
                }
            }

        val metaListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (resolved.get()) return
                    val meta = parseMeta(snapshot)
                    if (meta == null) {
                        if (resolved.compareAndSet(false, true)) {
                            detachListeners()
                            observer.onUnavailable(BackendFailure.RoomClosed("Room no longer exists"))
                        }
                    } else if (meta.isClosed) {
                        if (resolved.compareAndSet(false, true)) {
                            detachListeners()
                            observer.onUnavailable(BackendFailure.RoomClosed("Room closed"))
                        }
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    if (resolved.compareAndSet(false, true)) {
                        detachListeners()
                        observer.onUnavailable(mapDatabaseError(error))
                    }
                }
            }

        userListenerRef.set(userListener)
        requestListenerRef.set(requestListener)
        metaListenerRef.set(metaListener)

        userRef.addValueEventListener(userListener)
        requestRef.addValueEventListener(requestListener)
        metaRef.addValueEventListener(metaListener)

        return BackendHandle {
            closed.set(true)
            resolved.set(true)
            pendingJob.cancel()
            detachListeners()
        }
    }

    override suspend fun cancelJoinRequest(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            roomRef(db, roomCode).child(JOIN_REQUESTS_NODE).child(uid).removeValue().awaitResult()
            Unit
        }

    override fun observeRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        isHost: Boolean,
        observer: RtdbRoomObserver,
    ): BackendHandle {
        val db = database(databaseUrl)
        val room = roomRef(db, roomCode)
        val metaRef = room.child(META_NODE)
        val usersRef = room.child(USERS_NODE)
        val playbackRef = room.child(PLAYBACK_NODE)
        val bufferingRef = room.child(BUFFERING_NODE)
        val bufferSignalRef = room.child(BUFFER_SIGNAL_NODE)
        val suggestionsRef = room.child(SUGGESTIONS_NODE)
        val kickedRef = room.child(KICKED_NODE).child(uid)
        val joinRequestsRef = room.child(JOIN_REQUESTS_NODE)
        val selfUserRef = usersRef.child(uid)

        registerDisconnectHook(selfUserRef)
        runCatching {
            selfUserRef.updateChildren(
                mapOf(
                    "isConnected" to true,
                    "lastSeen" to ServerValue.TIMESTAMP,
                ),
            )
        }

        val metaListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    observer.onRoomMetaChanged(parseMeta(snapshot))
                }

                override fun onCancelled(error: DatabaseError) {
                    observer.onCancelled(mapDatabaseError(error))
                }
            }

        val usersListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    observer.onUsersChanged(parseUsers(snapshot))
                }

                override fun onCancelled(error: DatabaseError) {
                    observer.onCancelled(mapDatabaseError(error))
                }
            }

        val playbackListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    observer.onPlaybackChanged(parsePlayback(snapshot))
                }

                override fun onCancelled(error: DatabaseError) {
                    observer.onCancelled(mapDatabaseError(error))
                }
            }

        val bufferingListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val entries =
                        snapshot.children.mapNotNull { child ->
                            val userId = child.key ?: return@mapNotNull null
                            val trackId = child.child("trackId").getValue(String::class.java) ?: return@mapNotNull null
                            val readyAt = (child.child("readyAt").value as? Number)?.toLong() ?: 0L
                            RtdbBufferingEntry(userId, trackId, readyAt)
                        }
                    observer.onBufferingChanged(entries)
                }

                override fun onCancelled(error: DatabaseError) = Unit
            }

        val bufferSignalListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val trackId = snapshot.child("trackId").getValue(String::class.java)
                    val completedAt = (snapshot.child("completedAt").value as? Number)?.toLong() ?: 0L
                    if (!trackId.isNullOrBlank()) {
                        observer.onBufferSignalChanged(RtdbBufferSignal(trackId, completedAt))
                    } else {
                        observer.onBufferSignalChanged(null)
                    }
                }

                override fun onCancelled(error: DatabaseError) = Unit
            }

        val suggestionsListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val items = snapshot.children.mapNotNull(::parseSuggestion)
                    observer.onSuggestionsChanged(items)
                }

                override fun onCancelled(error: DatabaseError) = Unit
            }

        val kickedListener =
            object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (!snapshot.exists()) return
                    val reason = snapshot.child("reason").getValue(String::class.java) ?: "Removed by host"
                    val kickedAt = (snapshot.child("kickedAt").value as? Number)?.toLong() ?: 0L
                    observer.onKicked(RtdbKickedEntry(reason, kickedAt))
                }

                override fun onCancelled(error: DatabaseError) = Unit
            }

        var joinRequestsListener: ValueEventListener? = null
        if (isHost) {
            val listener =
                object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        val requests =
                            snapshot.children.mapNotNull { child ->
                                val userId = child.child("userId").getValue(String::class.java) ?: child.key ?: return@mapNotNull null
                                val username = child.child("username").getValue(String::class.java) ?: return@mapNotNull null
                                val status = child.child("status").getValue(String::class.java) ?: "pending"
                                val reason = child.child("reason").getValue(String::class.java)
                                val requestedAt = (child.child("requestedAt").value as? Number)?.toLong() ?: 0L
                                RtdbJoinRequest(userId, username, status, reason, requestedAt)
                            }
                        observer.onJoinRequestsChanged(requests)
                    }

                    override fun onCancelled(error: DatabaseError) = Unit
                }
            joinRequestsListener = listener
            joinRequestsRef.addValueEventListener(listener)
        }

        metaRef.addValueEventListener(metaListener)
        usersRef.addValueEventListener(usersListener)
        playbackRef.addValueEventListener(playbackListener)
        bufferingRef.addValueEventListener(bufferingListener)
        bufferSignalRef.addValueEventListener(bufferSignalListener)
        suggestionsRef.addValueEventListener(suggestionsListener)
        kickedRef.addValueEventListener(kickedListener)

        return BackendHandle {
            runCatching { metaRef.removeEventListener(metaListener) }
            runCatching { usersRef.removeEventListener(usersListener) }
            runCatching { playbackRef.removeEventListener(playbackListener) }
            runCatching { bufferingRef.removeEventListener(bufferingListener) }
            runCatching { bufferSignalRef.removeEventListener(bufferSignalListener) }
            runCatching { suggestionsRef.removeEventListener(suggestionsListener) }
            runCatching { kickedRef.removeEventListener(kickedListener) }
            joinRequestsListener?.let { listener ->
                runCatching { joinRequestsRef.removeEventListener(listener) }
            }
        }
    }

    override suspend fun reconnectToRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        estimatedServerNowMs: Long,
    ): Result<RtdbRoomSnapshot> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)
            val metaSnap = room.child(META_NODE).get().awaitResult()
            val meta = parseMeta(metaSnap) ?: throw BackendFailure.RoomNotFound("Room no longer exists")
            if (meta.isClosed) {
                throw BackendFailure.RoomClosed("Room closed")
            }
            if (meta.expiresAt in 1..estimatedServerNowMs) {
                throw BackendFailure.RoomExpired("Room expired")
            }

            val kickedSnap = runCatching { room.child(KICKED_NODE).child(uid).get().awaitResult() }.getOrNull()
            if (kickedSnap?.exists() == true) {
                val reason = kickedSnap.child("reason").getValue(String::class.java) ?: "Removed by host"
                throw BackendFailure.Rejected(reason)
            }

            val userSnap = room.child(USERS_NODE).child(uid).get().awaitResult()
            if (!userSnap.exists()) {
                throw BackendFailure.RoomNotFound("Session is no longer active in this room")
            }

            room
                .child(USERS_NODE)
                .child(uid)
                .updateChildren(
                    mapOf(
                        "isConnected" to true,
                        "lastSeen" to ServerValue.TIMESTAMP,
                    ),
                ).awaitResult()
            registerDisconnectHook(room.child(USERS_NODE).child(uid))
            fetchSnapshotInternal(room, roomCode)
        }.recoverCatching { throw mapException(it) }

    override suspend fun fetchRoomSnapshot(
        databaseUrl: String,
        roomCode: String,
    ): Result<RtdbRoomSnapshot> =
        runCatching {
            val db = database(databaseUrl)
            fetchSnapshotInternal(roomRef(db, roomCode), roomCode)
        }.recoverCatching { throw mapException(it) }

    override suspend fun leaveRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        isHost: Boolean,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)
            runCatching { room.child(USERS_NODE).child(uid).onDisconnect().cancel().awaitResult() }
            if (isHost) {
                closeAndDeleteRoomInternal(room)
            } else {
                runCatching { room.child(BUFFERING_NODE).child(uid).removeValue().awaitResult() }
                room.child(USERS_NODE).child(uid).removeValue().awaitResult()
            }
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun cleanupExpiredRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)
            val meta = parseMeta(room.child(META_NODE).get().awaitResult()) ?: return@runCatching
            if (meta.hostId == uid) {
                runCatching { room.child(USERS_NODE).child(uid).onDisconnect().cancel().awaitResult() }
                closeAndDeleteRoomInternal(room)
            }
        }

    private suspend fun closeAndDeleteRoomInternal(room: DatabaseReference) {
        runCatching {
            room
                .child(META_NODE)
                .updateChildren(
                    mapOf(
                        "isClosed" to true,
                        "lastActiveAt" to ServerValue.TIMESTAMP,
                    ),
                ).awaitResult()
        }
        runCatching { room.child(PLAYBACK_NODE).removeValue().awaitResult() }
        runCatching { room.child(BUFFERING_NODE).removeValue().awaitResult() }
        runCatching { room.child(BUFFER_SIGNAL_NODE).removeValue().awaitResult() }
        runCatching { room.child(JOIN_REQUESTS_NODE).removeValue().awaitResult() }
        runCatching { room.child(SUGGESTIONS_NODE).removeValue().awaitResult() }
        runCatching { room.child(KICKED_NODE).removeValue().awaitResult() }
        runCatching { room.child(BLOCKED_NODE).removeValue().awaitResult() }
        runCatching { room.child(USERS_NODE).removeValue().awaitResult() }
        runCatching { room.child(META_NODE).removeValue().awaitResult() }
    }

    override suspend fun approveJoin(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        username: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)
            val userMap =
                mapOf(
                    "userId" to targetUserId,
                    "username" to username,
                    "isHost" to false,
                    "isConnected" to true,
                    "joinedAt" to ServerValue.TIMESTAMP,
                    "lastSeen" to ServerValue.TIMESTAMP,
                )
            room.child(USERS_NODE).child(targetUserId).setValue(userMap).awaitResult()
            room.child(JOIN_REQUESTS_NODE).child(targetUserId).removeValue().awaitResult()
            room.child(META_NODE).child("lastActiveAt").setValue(ServerValue.TIMESTAMP).awaitResult()
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun rejectJoin(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        reason: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val reqRef = roomRef(db, roomCode).child(JOIN_REQUESTS_NODE).child(targetUserId)
            val snap = reqRef.get().awaitResult()
            if (snap.exists()) {
                reqRef
                    .updateChildren(
                        mapOf(
                            "status" to "rejected",
                            "reason" to reason,
                        ),
                    ).awaitResult()
            }
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun kickUser(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        reason: String,
        blockUser: Boolean,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)
            if (blockUser) {
                room
                    .child(BLOCKED_NODE)
                    .child(targetUserId)
                    .setValue(
                        mapOf(
                            "userId" to targetUserId,
                            "blockedAt" to ServerValue.TIMESTAMP,
                        ),
                    ).awaitResult()
            }
            room
                .child(KICKED_NODE)
                .child(targetUserId)
                .setValue(
                    mapOf(
                        "reason" to reason,
                        "kickedAt" to ServerValue.TIMESTAMP,
                    ),
                ).awaitResult()
            runCatching { room.child(USERS_NODE).child(targetUserId).removeValue().awaitResult() }
            runCatching { room.child(BUFFERING_NODE).child(targetUserId).removeValue().awaitResult() }
            runCatching { room.child(JOIN_REQUESTS_NODE).child(targetUserId).removeValue().awaitResult() }
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun transferHost(
        databaseUrl: String,
        roomCode: String,
        currentHostId: String,
        newHostId: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)
            // Update user roles first while currentHostId is still meta/hostId per database.rules.json
            room.child(USERS_NODE).child(currentHostId).child("isHost").setValue(false).awaitResult()
            room.child(USERS_NODE).child(newHostId).child("isHost").setValue(true).awaitResult()
            room
                .child(META_NODE)
                .updateChildren(
                    mapOf(
                        "hostId" to newHostId,
                        "lastActiveAt" to ServerValue.TIMESTAMP,
                    ),
                ).awaitResult()
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun writePlaybackState(
        databaseUrl: String,
        roomCode: String,
        playback: RtdbPlaybackState,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val room = roomRef(db, roomCode)
            room.child(PLAYBACK_NODE).setValue(playbackToMap(playback)).awaitResult()
            runCatching { room.child(META_NODE).child("lastActiveAt").setValue(ServerValue.TIMESTAMP).awaitResult() }
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun writeBufferReady(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        trackId: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            roomRef(db, roomCode)
                .child(BUFFERING_NODE)
                .child(uid)
                .setValue(
                    mapOf(
                        "trackId" to trackId,
                        "readyAt" to ServerValue.TIMESTAMP,
                    ),
                ).awaitResult()
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun writeBufferComplete(
        databaseUrl: String,
        roomCode: String,
        trackId: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            roomRef(db, roomCode)
                .child(BUFFER_SIGNAL_NODE)
                .setValue(
                    mapOf(
                        "trackId" to trackId,
                        "completedAt" to ServerValue.TIMESTAMP,
                    ),
                ).awaitResult()
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun clearBuffering(
        databaseUrl: String,
        roomCode: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            roomRef(db, roomCode).child(BUFFERING_NODE).removeValue().awaitResult()
            Unit
        }

    override suspend fun submitSuggestion(
        databaseUrl: String,
        roomCode: String,
        suggestion: RtdbSuggestion,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val map =
                mapOf(
                    "suggestionId" to suggestion.suggestionId,
                    "fromUserId" to suggestion.fromUserId,
                    "fromUsername" to suggestion.fromUsername,
                    "trackInfo" to trackInfoToMap(suggestion.trackInfo),
                    "status" to suggestion.status,
                    "createdAt" to ServerValue.TIMESTAMP,
                )
            roomRef(db, roomCode).child(SUGGESTIONS_NODE).child(suggestion.suggestionId).setValue(map).awaitResult()
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun updateSuggestionStatus(
        databaseUrl: String,
        roomCode: String,
        suggestionId: String,
        status: String,
        reason: String?,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            val updates =
                buildMap<String, Any> {
                    put("status", status)
                    if (!reason.isNullOrBlank()) put("reason", reason)
                }
            roomRef(db, roomCode).child(SUGGESTIONS_NODE).child(suggestionId).updateChildren(updates).awaitResult()
            Unit
        }.recoverCatching { throw mapException(it) }

    override suspend fun clearKickedMarker(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit> =
        runCatching {
            val db = database(databaseUrl)
            roomRef(db, roomCode).child(KICKED_NODE).child(uid).removeValue().awaitResult()
            Unit
        }

    private fun registerDisconnectHook(userRef: DatabaseReference) {
        runCatching {
            userRef
                .onDisconnect()
                .updateChildren(
                    mapOf(
                        "isConnected" to false,
                        "lastSeen" to ServerValue.TIMESTAMP,
                    ),
                )
        }
    }

    private suspend fun fetchSnapshotInternal(
        room: DatabaseReference,
        roomCode: String,
    ): RtdbRoomSnapshot {
        val metaSnap = room.child(META_NODE).get().awaitResult()
        val meta = parseMeta(metaSnap) ?: throw BackendFailure.RoomNotFound("Room not found")
        val usersSnap = room.child(USERS_NODE).get().awaitResult()
        val playbackSnap = room.child(PLAYBACK_NODE).get().awaitResult()
        return RtdbRoomSnapshot(
            roomCode = roomCode,
            meta = meta,
            users = parseUsers(usersSnap),
            playback = parsePlayback(playbackSnap),
        )
    }

    private fun parseMeta(snapshot: DataSnapshot): RtdbRoomMeta? {
        if (!snapshot.exists()) return null
        val hostId = snapshot.child("hostId").getValue(String::class.java) ?: return null
        val createdAt = (snapshot.child("createdAt").value as? Number)?.toLong() ?: 0L
        val expiresAt = (snapshot.child("expiresAt").value as? Number)?.toLong() ?: 0L
        val lastActiveAt = (snapshot.child("lastActiveAt").value as? Number)?.toLong() ?: 0L
        val isClosed = snapshot.child("isClosed").getValue(Boolean::class.java) ?: false
        val autoApproveJoins = snapshot.child("autoApproveJoins").getValue(Boolean::class.java) ?: false
        val autoApproveSuggestions = snapshot.child("autoApproveSuggestions").getValue(Boolean::class.java) ?: false
        return RtdbRoomMeta(
            hostId = hostId,
            createdAt = createdAt,
            expiresAt = expiresAt,
            lastActiveAt = lastActiveAt,
            isClosed = isClosed,
            autoApproveJoins = autoApproveJoins,
            autoApproveSuggestions = autoApproveSuggestions,
        )
    }

    private fun parseUsers(snapshot: DataSnapshot): List<RtdbRoomUser> =
        snapshot.children.mapNotNull { child ->
            val userId = child.child("userId").getValue(String::class.java) ?: child.key ?: return@mapNotNull null
            val username = child.child("username").getValue(String::class.java) ?: return@mapNotNull null
            val isHost = child.child("isHost").getValue(Boolean::class.java) ?: false
            val isConnected = child.child("isConnected").getValue(Boolean::class.java) ?: true
            val joinedAt = (child.child("joinedAt").value as? Number)?.toLong() ?: 0L
            val lastSeen = (child.child("lastSeen").value as? Number)?.toLong() ?: 0L
            RtdbRoomUser(userId, username, isHost, isConnected, joinedAt, lastSeen)
        }

    private fun parsePlayback(snapshot: DataSnapshot): RtdbPlaybackState? {
        if (!snapshot.exists()) return null
        val action = snapshot.child("action").getValue(String::class.java) ?: return null
        val trackId = snapshot.child("trackId").getValue(String::class.java)
        val trackInfo = parseTrackInfo(snapshot.child("trackInfo"))
        val position = (snapshot.child("position").value as? Number)?.toLong() ?: 0L
        val isPlaying = snapshot.child("isPlaying").getValue(Boolean::class.java) ?: false
        val queue = snapshot.child("queue").children.mapNotNull(::parseTrackInfo)
        val queueTitle = snapshot.child("queueTitle").getValue(String::class.java)
        val volume = ((snapshot.child("volume").value as? Number)?.toFloat() ?: 1f).coerceIn(0f, 1f)
        val serverTime = (snapshot.child("serverTime").value as? Number)?.toLong() ?: 0L
        val revision = (snapshot.child("revision").value as? Number)?.toLong() ?: 0L
        val updatedBy = snapshot.child("updatedBy").getValue(String::class.java) ?: ""
        return RtdbPlaybackState(
            action = action,
            trackId = trackId,
            trackInfo = trackInfo,
            position = position,
            isPlaying = isPlaying,
            queue = queue,
            queueTitle = queueTitle,
            volume = volume,
            serverTime = serverTime,
            revision = revision,
            updatedBy = updatedBy,
        )
    }

    private fun parseSuggestion(snapshot: DataSnapshot): RtdbSuggestion? {
        if (!snapshot.exists()) return null
        val suggestionId = snapshot.child("suggestionId").getValue(String::class.java) ?: snapshot.key ?: return null
        val fromUserId = snapshot.child("fromUserId").getValue(String::class.java) ?: return null
        val fromUsername = snapshot.child("fromUsername").getValue(String::class.java) ?: return null
        val trackInfo = parseTrackInfo(snapshot.child("trackInfo")) ?: return null
        val status = snapshot.child("status").getValue(String::class.java) ?: "pending"
        val reason = snapshot.child("reason").getValue(String::class.java)
        val createdAt = (snapshot.child("createdAt").value as? Number)?.toLong() ?: 0L
        return RtdbSuggestion(suggestionId, fromUserId, fromUsername, trackInfo, status, reason, createdAt)
    }

    private fun parseTrackInfo(snapshot: DataSnapshot): TrackInfo? {
        if (!snapshot.exists()) return null
        val id = snapshot.child("id").getValue(String::class.java) ?: return null
        val title = snapshot.child("title").getValue(String::class.java) ?: return null
        val artist = snapshot.child("artist").getValue(String::class.java) ?: ""
        val album = snapshot.child("album").getValue(String::class.java)
        val duration = (snapshot.child("duration").value as? Number)?.toLong() ?: 0L
        val thumbnail = snapshot.child("thumbnail").getValue(String::class.java)
        val suggestedBy = snapshot.child("suggestedBy").getValue(String::class.java)
        return TrackInfo(
            id = id,
            title = title,
            artist = artist,
            album = album,
            duration = duration,
            thumbnail = thumbnail,
            suggestedBy = suggestedBy,
        )
    }

    private fun playbackToMap(playback: RtdbPlaybackState): Map<String, Any?> =
        buildMap {
            put("action", playback.action)
            if (playback.trackId != null) put("trackId", playback.trackId)
            if (playback.trackInfo != null) put("trackInfo", trackInfoToMap(playback.trackInfo))
            put("position", playback.position.coerceAtLeast(0L))
            put("isPlaying", playback.isPlaying)
            if (playback.queue.isNotEmpty()) {
                put("queue", playback.queue.map(::trackInfoToMap))
            }
            if (playback.queueTitle != null) put("queueTitle", playback.queueTitle)
            put("volume", playback.volume.coerceIn(0f, 1f))
            put("serverTime", ServerValue.TIMESTAMP)
            put("revision", playback.revision)
            put("updatedBy", playback.updatedBy)
        }

    private fun trackInfoToMap(track: TrackInfo): Map<String, Any?> =
        buildMap {
            put("id", track.id)
            put("title", track.title)
            put("artist", track.artist)
            if (track.album != null) put("album", track.album)
            put("duration", track.duration.coerceAtLeast(0L))
            if (track.thumbnail != null) put("thumbnail", track.thumbnail)
            if (track.suggestedBy != null) put("suggestedBy", track.suggestedBy)
        }

    private fun mapDatabaseError(error: DatabaseError): BackendFailure =
        when (error.code) {
            DatabaseError.PERMISSION_DENIED -> BackendFailure.PermissionDenied("Permission denied by database security rules")
            DatabaseError.NETWORK_ERROR,
            DatabaseError.DISCONNECTED,
            DatabaseError.UNAVAILABLE,
            -> BackendFailure.NetworkError(error.message.ifBlank { "Database connection unavailable" })
            else -> BackendFailure.NetworkError(error.message.ifBlank { "Realtime Database error (${error.code})" })
        }

    private fun mapException(throwable: Throwable): BackendFailure =
        when (throwable) {
            is BackendFailure -> throwable
            is DatabaseException -> {
                val msg = throwable.message.orEmpty()
                if (msg.contains("permission", ignoreCase = true)) {
                    BackendFailure.PermissionDenied("Permission denied by database security rules")
                } else {
                    BackendFailure.NetworkError(msg.ifBlank { "Database error" })
                }
            }
            else -> BackendFailure.NetworkError(throwable.message?.takeIf { it.isNotBlank() } ?: "Realtime Database request failed")
        }

    private suspend fun <T> Task<T>.awaitResult(): T =
        suspendCancellableCoroutine { cont ->
            addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    @Suppress("UNCHECKED_CAST")
                    cont.resume(task.result as T)
                } else {
                    cont.resumeWithException(task.exception ?: IllegalStateException("Firebase task failed"))
                }
            }
        }
}
