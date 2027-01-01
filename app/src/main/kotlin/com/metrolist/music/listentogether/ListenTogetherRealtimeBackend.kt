/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import com.metrolist.music.auth.GoogleAuthRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

interface ListenTogetherAuthProvider {
    val currentUserId: StateFlow<String?>

    fun isSignedIn(): Boolean = !currentUserId.value.isNullOrBlank()
}

@Singleton
class FirebaseListenTogetherAuthProvider @Inject constructor(
    googleAuthRepository: GoogleAuthRepository,
) : ListenTogetherAuthProvider {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override val currentUserId: StateFlow<String?> =
        googleAuthRepository.currentAccount
            .map { it?.uid }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = googleAuthRepository.userId,
            )
}

fun interface ListenTogetherDatabaseUrlProvider {
    fun getFirebaseOptionsDatabaseUrl(): String?
}


internal data class RtdbRoomMeta(
    val hostId: String,
    val createdAt: Long,
    val expiresAt: Long,
    val lastActiveAt: Long,
    val isClosed: Boolean,
    val autoApproveJoins: Boolean,
    val autoApproveSuggestions: Boolean,
)

internal data class RtdbPlaybackState(
    val action: String,
    val trackId: String? = null,
    val trackInfo: TrackInfo? = null,
    val position: Long = 0L,
    val isPlaying: Boolean = false,
    val queue: List<TrackInfo> = emptyList(),
    val queueTitle: String? = null,
    val volume: Float = 1f,
    val serverTime: Long = 0L,
    val revision: Long = 0L,
    val updatedBy: String = "",
)

internal data class RtdbRoomUser(
    val userId: String,
    val username: String,
    val isHost: Boolean,
    val isConnected: Boolean,
    val joinedAt: Long,
    val lastSeen: Long,
)

internal data class RtdbJoinRequest(
    val userId: String,
    val username: String,
    val status: String,
    val reason: String? = null,
    val requestedAt: Long = 0L,
)

internal data class RtdbSuggestion(
    val suggestionId: String,
    val fromUserId: String,
    val fromUsername: String,
    val trackInfo: TrackInfo,
    val status: String,
    val reason: String? = null,
    val createdAt: Long = 0L,
)

internal data class RtdbBufferingEntry(
    val userId: String,
    val trackId: String,
    val readyAt: Long,
)

internal data class RtdbBufferSignal(
    val trackId: String,
    val completedAt: Long,
)

internal data class RtdbKickedEntry(
    val reason: String,
    val kickedAt: Long,
)

internal data class RtdbRoomSnapshot(
    val roomCode: String,
    val meta: RtdbRoomMeta,
    val users: List<RtdbRoomUser>,
    val playback: RtdbPlaybackState?,
)

internal sealed interface RtdbJoinAttemptResult {
    data class Approved(
        val snapshot: RtdbRoomSnapshot,
    ) : RtdbJoinAttemptResult

    data object PendingApproval : RtdbJoinAttemptResult
}

internal sealed class BackendFailure(
    val code: String,
    override val message: String,
) : Exception(message) {
    class AuthRequired(
        message: String = "Sign in to Sargam to use Listen Together",
    ) : BackendFailure("auth_required", message)

    class NotConfigured(
        message: String = "Firebase Realtime Database is not configured",
    ) : BackendFailure("not_configured", message)

    class RoomNotFound(
        message: String = "Room not found or no longer exists",
    ) : BackendFailure("room_not_found", message)

    class RoomExpired(
        message: String = "Room has expired",
    ) : BackendFailure("room_expired", message)

    class RoomClosed(
        message: String = "Room closed",
    ) : BackendFailure("room_closed", message)

    class PermissionDenied(
        message: String = "Permission denied",
    ) : BackendFailure("permission_denied", message)

    class NetworkError(
        message: String = "Network error",
    ) : BackendFailure("network_error", message)

    class Rejected(
        message: String,
    ) : BackendFailure("rejected", message)
}

internal fun interface BackendHandle {
    fun close()
}

internal interface RtdbConnectionObserver {
    fun onConnectedChanged(connected: Boolean)

    fun onServerTimeOffsetChanged(offsetMs: Long)

    fun onError(failure: BackendFailure)
}

internal interface RtdbPendingJoinObserver {
    fun onApproved(snapshot: RtdbRoomSnapshot)

    fun onRejected(reason: String)

    fun onUnavailable(failure: BackendFailure)
}

internal interface RtdbRoomObserver {
    fun onRoomMetaChanged(meta: RtdbRoomMeta?)

    fun onUsersChanged(users: List<RtdbRoomUser>)

    fun onPlaybackChanged(playback: RtdbPlaybackState?)

    fun onJoinRequestsChanged(requests: List<RtdbJoinRequest>)

    fun onBufferingChanged(entries: List<RtdbBufferingEntry>)

    fun onBufferSignalChanged(signal: RtdbBufferSignal?)

    fun onSuggestionsChanged(suggestions: List<RtdbSuggestion>)

    fun onKicked(entry: RtdbKickedEntry)

    fun onCancelled(failure: BackendFailure)
}

internal interface ListenTogetherRealtimeBackend {
    fun connect(
        databaseUrl: String,
        observer: RtdbConnectionObserver,
    ): BackendHandle

    suspend fun createRoom(
        databaseUrl: String,
        uid: String,
        username: String,
        autoApproveJoins: Boolean,
        autoApproveSuggestions: Boolean,
        ttlMs: Long,
    ): Result<RtdbRoomSnapshot>

    suspend fun requestJoinRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        username: String,
        estimatedServerNowMs: Long,
    ): Result<RtdbJoinAttemptResult>

    fun observePendingJoin(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        observer: RtdbPendingJoinObserver,
    ): BackendHandle

    suspend fun cancelJoinRequest(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit>

    fun observeRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        isHost: Boolean,
        observer: RtdbRoomObserver,
    ): BackendHandle

    suspend fun reconnectToRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        estimatedServerNowMs: Long,
    ): Result<RtdbRoomSnapshot>

    suspend fun fetchRoomSnapshot(
        databaseUrl: String,
        roomCode: String,
    ): Result<RtdbRoomSnapshot>

    suspend fun leaveRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        isHost: Boolean,
    ): Result<Unit>

    suspend fun cleanupExpiredRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit>

    suspend fun approveJoin(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        username: String,
    ): Result<Unit>

    suspend fun rejectJoin(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        reason: String,
    ): Result<Unit>

    suspend fun kickUser(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        reason: String,
        blockUser: Boolean,
    ): Result<Unit>

    suspend fun transferHost(
        databaseUrl: String,
        roomCode: String,
        currentHostId: String,
        newHostId: String,
    ): Result<Unit>

    suspend fun writePlaybackState(
        databaseUrl: String,
        roomCode: String,
        playback: RtdbPlaybackState,
    ): Result<Unit>

    suspend fun writeBufferReady(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        trackId: String,
    ): Result<Unit>

    suspend fun writeBufferComplete(
        databaseUrl: String,
        roomCode: String,
        trackId: String,
    ): Result<Unit>

    suspend fun clearBuffering(
        databaseUrl: String,
        roomCode: String,
    ): Result<Unit>

    suspend fun submitSuggestion(
        databaseUrl: String,
        roomCode: String,
        suggestion: RtdbSuggestion,
    ): Result<Unit>

    suspend fun updateSuggestionStatus(
        databaseUrl: String,
        roomCode: String,
        suggestionId: String,
        status: String,
        reason: String?,
    ): Result<Unit>

    suspend fun clearKickedMarker(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit>
}

