/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import javax.inject.Inject
import javax.inject.Singleton

private const val LISTEN_TOGETHER_UNAVAILABLE_MESSAGE =
    "Listen Together is not available in this build."

@Singleton
class UnavailableListenTogetherDatabaseUrlProvider @Inject constructor() : ListenTogetherDatabaseUrlProvider {
    override fun getFirebaseOptionsDatabaseUrl(): String? = null
}

internal object PlatformListenTogetherBackendFactory {
    fun create(): ListenTogetherRealtimeBackend = UnavailableListenTogetherRealtimeBackend()
}

internal class UnavailableListenTogetherRealtimeBackend : ListenTogetherRealtimeBackend {
    private fun unavailableFailure(): BackendFailure.NotConfigured =
        BackendFailure.NotConfigured(LISTEN_TOGETHER_UNAVAILABLE_MESSAGE)

    override fun connect(
        databaseUrl: String,
        observer: RtdbConnectionObserver,
    ): BackendHandle {
        observer.onConnectedChanged(false)
        observer.onError(unavailableFailure())
        return BackendHandle {}
    }

    override suspend fun createRoom(
        databaseUrl: String,
        uid: String,
        username: String,
        autoApproveJoins: Boolean,
        autoApproveSuggestions: Boolean,
        ttlMs: Long,
    ): Result<RtdbRoomSnapshot> = Result.failure(unavailableFailure())

    override suspend fun requestJoinRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        username: String,
        estimatedServerNowMs: Long,
    ): Result<RtdbJoinAttemptResult> = Result.failure(unavailableFailure())

    override fun observePendingJoin(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        observer: RtdbPendingJoinObserver,
    ): BackendHandle {
        observer.onUnavailable(unavailableFailure())
        return BackendHandle {}
    }

    override suspend fun cancelJoinRequest(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override fun observeRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        isHost: Boolean,
        observer: RtdbRoomObserver,
    ): BackendHandle {
        observer.onCancelled(unavailableFailure())
        return BackendHandle {}
    }

    override suspend fun reconnectToRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        estimatedServerNowMs: Long,
    ): Result<RtdbRoomSnapshot> = Result.failure(unavailableFailure())

    override suspend fun fetchRoomSnapshot(
        databaseUrl: String,
        roomCode: String,
    ): Result<RtdbRoomSnapshot> = Result.failure(unavailableFailure())

    override suspend fun leaveRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        isHost: Boolean,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun cleanupExpiredRoom(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun approveJoin(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        username: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun rejectJoin(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        reason: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun kickUser(
        databaseUrl: String,
        roomCode: String,
        targetUserId: String,
        reason: String,
        blockUser: Boolean,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun transferHost(
        databaseUrl: String,
        roomCode: String,
        currentHostId: String,
        newHostId: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun writePlaybackState(
        databaseUrl: String,
        roomCode: String,
        playback: RtdbPlaybackState,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun writeBufferReady(
        databaseUrl: String,
        roomCode: String,
        uid: String,
        trackId: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun writeBufferComplete(
        databaseUrl: String,
        roomCode: String,
        trackId: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun clearBuffering(
        databaseUrl: String,
        roomCode: String,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun submitSuggestion(
        databaseUrl: String,
        roomCode: String,
        suggestion: RtdbSuggestion,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun updateSuggestionStatus(
        databaseUrl: String,
        roomCode: String,
        suggestionId: String,
        status: String,
        reason: String?,
    ): Result<Unit> = Result.failure(unavailableFailure())

    override suspend fun clearKickedMarker(
        databaseUrl: String,
        roomCode: String,
        uid: String,
    ): Result<Unit> = Result.failure(unavailableFailure())
}
