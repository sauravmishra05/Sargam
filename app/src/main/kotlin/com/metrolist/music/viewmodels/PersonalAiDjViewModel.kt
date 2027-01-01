/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.lastfm.LastFM
import com.metrolist.music.R
import com.metrolist.music.constants.LastFMUseSendLikes
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.OpenRouterBaseUrlKey
import com.metrolist.music.constants.OpenRouterDefaultBaseUrl
import com.metrolist.music.constants.OpenRouterDefaultModel
import com.metrolist.music.constants.OpenRouterModelKey
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.utils.AiDjIssueType
import com.metrolist.music.utils.AiDjTrackRecommendation
import com.metrolist.music.utils.PersonalAiDjEngine
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.toUserFriendlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

data class OpenRouterConfig(
    val apiKey: String = "",
    val baseUrl: String = OpenRouterDefaultBaseUrl,
    val model: String = OpenRouterDefaultModel,
)

data class AiDjUiState(
    val isSessionActive: Boolean = false,
    val isLoading: Boolean = false,
    val isReplenishing: Boolean = false,
    val currentRecommendation: AiDjTrackRecommendation? = null,
    val upcomingQueue: List<AiDjTrackRecommendation> = emptyList(),
    val previousHistory: List<AiDjTrackRecommendation> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    val isAiPowered: Boolean = false,
    val errorMessage: String? = null,
    val errorType: AiDjIssueType? = null,
    val isEmptyLibrary: Boolean = false,
)

@HiltViewModel
class PersonalAiDjViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val database: DatabaseDao,
) : ViewModel() {

    internal var djEngine: PersonalAiDjEngine = PersonalAiDjEngine(database)
        private set

    private var isNetworkConnectedProvider: () -> Boolean = { isDeviceOnline(context) }
    private var openRouterConfigProvider: suspend () -> OpenRouterConfig = { readOpenRouterConfig(context) }

    internal constructor(
        context: Context,
        database: DatabaseDao,
        engine: PersonalAiDjEngine,
        isNetworkConnectedProvider: () -> Boolean = { isDeviceOnline(context) },
        openRouterConfigProvider: suspend () -> OpenRouterConfig = { readOpenRouterConfig(context) },
    ) : this(context, database) {
        this.djEngine = engine
        this.isNetworkConnectedProvider = isNetworkConnectedProvider
        this.openRouterConfigProvider = openRouterConfigProvider
    }

    private val _uiState = MutableStateFlow(AiDjUiState())
    val uiState: StateFlow<AiDjUiState> = _uiState.asStateFlow()

    private val activeSessionRecommendations = CopyOnWriteArrayList<AiDjTrackRecommendation>()
    private var observedConnection: PlayerConnection? = null
    private var observingJob: Job? = null
    private var sessionJob: Job? = null
    private var replenishJob: Job? = null

    private val sessionLock = Any()
    private val activeSessionId = AtomicLong(0L)
    private val replenishingToken = AtomicLong(0L)
    private val replenishTokenGenerator = AtomicLong(0L)

    fun observePlayerConnection(playerConnection: PlayerConnection?) {
        if (playerConnection == null) {
            observingJob?.cancel()
            observingJob = null
            observedConnection = null
            return
        }
        if (observedConnection === playerConnection && observingJob?.isActive == true) return
        observingJob?.cancel()
        observedConnection = playerConnection
        observingJob = viewModelScope.launch(Dispatchers.Main) {
            playerConnection.mediaMetadata.collect { metadata ->
                val songId = metadata?.id ?: return@collect
                syncWithPlayingSongId(songId)
            }
        }
    }

    private fun syncWithPlayingSongId(songId: String) {
        val pool = activeSessionRecommendations
        if (pool.isEmpty() || !_uiState.value.isSessionActive) return

        val targetIndex = pool.indexOfFirst { it.song.id == songId }
        if (targetIndex != -1) {
            val current = pool[targetIndex]
            val previousHistory = pool.subList(0, targetIndex).toList()
            val upcomingQueue = pool.subList(targetIndex + 1, pool.size).toList()

            _uiState.update {
                it.copy(
                    isSessionActive = true,
                    currentRecommendation = current,
                    previousHistory = previousHistory,
                    upcomingQueue = upcomingQueue,
                    isAiPowered = current.isAiPowered,
                )
            }
        }
    }

    fun startOrRegenerateSession(playerConnection: PlayerConnection?) {
        if (_uiState.value.isLoading) return
        startDjSession(playerConnection = playerConnection, forceAiRetry = false)
    }

    fun retry(playerConnection: PlayerConnection?) {
        if (_uiState.value.isLoading) return
        startDjSession(playerConnection = playerConnection, forceAiRetry = true)
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null, errorType = null) }
    }

    fun cancelOngoingOperations() {
        synchronized(sessionLock) {
            sessionJob?.cancel()
            replenishJob?.cancel()
            sessionJob = null
            replenishJob = null
            replenishingToken.set(0L)
            activeSessionId.incrementAndGet()
        }
        _uiState.update {
            it.copy(
                isLoading = false,
                isReplenishing = false,
            )
        }
    }

    fun onScreenExit() {
        if (_uiState.value.isLoading || _uiState.value.isReplenishing) {
            cancelOngoingOperations()
        }
    }

    @JvmOverloads
    fun startDjSession(
        playerConnection: PlayerConnection?,
        forceAiRetry: Boolean = false,
    ) {
        val sessionId: Long
        synchronized(sessionLock) {
            sessionJob?.cancel()
            replenishJob?.cancel()
            replenishingToken.set(0L)
            sessionId = activeSessionId.incrementAndGet()
        }

        _uiState.update {
            it.copy(
                isLoading = true,
                isReplenishing = false,
                errorMessage = null,
                errorType = null,
                isEmptyLibrary = false,
            )
        }

        val launchedJob =
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    djEngine.resetSession()

                    val config = openRouterConfigProvider()
                    val online = isNetworkConnectedProvider()

                    val result =
                        djEngine.generateDjSessionResult(
                            batchSize = DEFAULT_BATCH_SIZE,
                            openRouterApiKey = config.apiKey.ifBlank { null },
                            openRouterBaseUrl = config.baseUrl,
                            openRouterModel = config.model,
                            isNetworkConnected = online,
                            forceAiRetry = forceAiRetry,
                        )

                    if (sessionId != activeSessionId.get()) return@launch

                    val batch = result.recommendations.distinctBy { it.song.id }
                    val resolvedError = resolveIssueMessage(result.issueType)

                    if (batch.isEmpty()) {
                        val isLibraryEmpty =
                            result.issueType == AiDjIssueType.EMPTY_LIBRARY ||
                                result.issueType == AiDjIssueType.NONE
                        val emptyError =
                            resolvedError ?: safeGetString(R.string.ai_dj_error_empty_library)

                        withContext(Dispatchers.Main) {
                            if (sessionId != activeSessionId.get()) return@withContext

                            activeSessionRecommendations.clear()
                            _uiState.update {
                                it.copy(
                                    isSessionActive = false,
                                    isLoading = false,
                                    isReplenishing = false,
                                    currentRecommendation = null,
                                    upcomingQueue = emptyList(),
                                    previousHistory = emptyList(),
                                    isAiPowered = false,
                                    errorMessage = emptyError,
                                    errorType =
                                        result.issueType.takeIf { issue -> issue != AiDjIssueType.NONE }
                                            ?: AiDjIssueType.EMPTY_LIBRARY,
                                    isEmptyLibrary = isLibraryEmpty,
                                )
                            }
                        }
                        return@launch
                    }

                    withContext(Dispatchers.Main) {
                        if (sessionId != activeSessionId.get()) return@withContext

                        activeSessionRecommendations.clear()
                        activeSessionRecommendations.addAll(batch)

                        val current = batch.first()
                        val upcoming = batch.drop(1)

                        _uiState.update {
                            it.copy(
                                isSessionActive = true,
                                isLoading = false,
                                isReplenishing = false,
                                currentRecommendation = current,
                                upcomingQueue = upcoming,
                                previousHistory = emptyList(),
                                isAiPowered = current.isAiPowered,
                                errorMessage = resolvedError,
                                errorType = result.issueType.takeIf { issue -> issue != AiDjIssueType.NONE },
                                isEmptyLibrary = false,
                            )
                        }

                        // Safely dispatch playback operations to Main thread to prevent ExoPlayer thread violations
                        playerConnection?.let { pc ->
                            val mediaItems = batch.map { it.song.toMediaItem() }
                            val queue = ListQueue(title = "Personal AI DJ Session", items = mediaItems)
                            pc.playQueue(queue)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (sessionId != activeSessionId.get()) return@launch
                    val message = e.toUserFriendlyMessage(context)
                    withContext(Dispatchers.Main) {
                        if (sessionId != activeSessionId.get()) return@withContext
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isReplenishing = false,
                                errorMessage = message,
                                errorType = AiDjIssueType.NETWORK_ERROR,
                            )
                        }
                    }
                } finally {
                    if (sessionId == activeSessionId.get()) {
                        _uiState.update { state ->
                            if (state.isLoading) state.copy(isLoading = false) else state
                        }
                    }
                }
            }

        synchronized(sessionLock) {
            if (sessionId == activeSessionId.get()) {
                sessionJob = launchedJob
            } else {
                launchedJob.cancel()
            }
        }
    }

    fun nextTrack(playerConnection: PlayerConnection?) {
        val capturedSessionId = activeSessionId.get()
        viewModelScope.launch(Dispatchers.IO) {
            if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch

            val state = _uiState.value
            val upcoming = state.upcomingQueue

            if (playerConnection == null) {
                if (upcoming.isNotEmpty()) {
                    synchronized(sessionLock) {
                        if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
                        val latestState = _uiState.value
                        val latestUpcoming = latestState.upcomingQueue
                        if (latestUpcoming.isEmpty()) return@launch
                        val next = latestUpcoming.first()
                        val remaining = latestUpcoming.drop(1)
                        val latestCurrent = latestState.currentRecommendation
                        val newHistory = if (latestCurrent != null) latestState.previousHistory + latestCurrent else latestState.previousHistory

                        _uiState.update {
                            it.copy(
                                currentRecommendation = next,
                                upcomingQueue = remaining,
                                previousHistory = newHistory,
                                isAiPowered = next.isAiPowered,
                            )
                        }
                    }
                } else if (!state.isLoading) {
                    if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
                    startDjSession(null)
                }
                return@launch
            }

            if (upcoming.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@withContext
                    playerConnection.seekToNext()
                }

                if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
                if (upcoming.size < 3) {
                    triggerReplenishQueue(playerConnection)
                }
            } else if (!state.isLoading) {
                if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
                startDjSession(playerConnection)
            }
        }
    }

    fun previousTrack(playerConnection: PlayerConnection?) {
        val capturedSessionId = activeSessionId.get()
        viewModelScope.launch(Dispatchers.IO) {
            if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch

            val state = _uiState.value
            val history = state.previousHistory

            if (playerConnection == null) {
                if (history.isNotEmpty()) {
                    synchronized(sessionLock) {
                        if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
                        val latestState = _uiState.value
                        val latestHistory = latestState.previousHistory
                        if (latestHistory.isEmpty()) return@launch
                        val prev = latestHistory.last()
                        val remainingHistory = latestHistory.dropLast(1)
                        val current = latestState.currentRecommendation
                        val newUpcoming = if (current != null) listOf(current) + latestState.upcomingQueue else latestState.upcomingQueue

                        _uiState.update {
                            it.copy(
                                currentRecommendation = prev,
                                upcomingQueue = newUpcoming,
                                previousHistory = remainingHistory,
                                isAiPowered = prev.isAiPowered,
                            )
                        }
                    }
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@withContext
                val player = playerConnection.getPlayerOrNull() ?: return@withContext
                val currentPos = player.currentPosition
                val hasPreviousMedia = player.hasPreviousMediaItem()

                if (shouldRestartCurrentTrackOnPrevious(currentPos, hasPreviousMedia)) {
                    // ExoPlayer will restart the current track without changing media items.
                    // Keep UI recommendation synchronized with current playing track.
                    if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@withContext
                    playerConnection.seekToPrevious()
                } else {
                    // ExoPlayer will seek to the previous media item.
                    val didUpdateState = synchronized(sessionLock) {
                        if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@synchronized false
                        val latestState = _uiState.value
                        val latestHistory = latestState.previousHistory
                        if (latestHistory.isEmpty()) return@synchronized false
                        val prev = latestHistory.last()
                        val remainingHistory = latestHistory.dropLast(1)
                        val current = latestState.currentRecommendation
                        val newUpcoming = if (current != null) listOf(current) + latestState.upcomingQueue else latestState.upcomingQueue

                        _uiState.update {
                            it.copy(
                                currentRecommendation = prev,
                                upcomingQueue = newUpcoming,
                                previousHistory = remainingHistory,
                                isAiPowered = prev.isAiPowered,
                            )
                        }
                        true
                    }

                    if (didUpdateState && isSessionStillActive(capturedSessionId, activeSessionId.get())) {
                        playerConnection.seekToPrevious()
                    }
                }
            }
        }
    }

    fun dislikeCurrentTrack(playerConnection: PlayerConnection?) {
        val capturedSessionId = activeSessionId.get()
        val songId =
            synchronized(sessionLock) {
                if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return
                val state = _uiState.value
                val current = state.currentRecommendation ?: return
                val targetSongId = current.song.id
                val newDislikedSet = state.dislikedTrackIds + targetSongId

                // Purge disliked song from active session recommendations, upcoming queue, and previous history
                activeSessionRecommendations.removeAll { it.song.id == targetSongId }
                val filteredUpcoming = state.upcomingQueue.filter { it.song.id != targetSongId }
                val filteredHistory = state.previousHistory.filter { it.song.id != targetSongId }

                if (playerConnection == null) {
                    if (filteredUpcoming.isNotEmpty()) {
                        val next = filteredUpcoming.first()
                        val remaining = filteredUpcoming.drop(1)
                        _uiState.update {
                            it.copy(
                                dislikedTrackIds = newDislikedSet,
                                currentRecommendation = next,
                                upcomingQueue = remaining,
                                previousHistory = filteredHistory,
                                isAiPowered = next.isAiPowered,
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isSessionActive = false,
                                dislikedTrackIds = newDislikedSet,
                                currentRecommendation = null,
                                upcomingQueue = emptyList(),
                                previousHistory = filteredHistory,
                            )
                        }
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            dislikedTrackIds = newDislikedSet,
                            upcomingQueue = filteredUpcoming,
                            previousHistory = filteredHistory,
                        )
                    }
                }

                targetSongId
            }

        // Revalidate session ownership outside sessionLock to avoid nested locking with djEngine
        if (
            !markDislikedIfSessionActive(
                capturedSessionId = capturedSessionId,
                currentSessionId = activeSessionId.get(),
                songId = songId,
                markDisliked = djEngine::markDisliked,
            )
        ) {
            return
        }

        val activeConnection = playerConnection ?: return

        viewModelScope.launch(Dispatchers.Main) {
            if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
            val player = activeConnection.getPlayerOrNull() ?: return@launch
            val count = player.mediaItemCount
            if (count <= 0) return@launch

            val matchingIndices = mutableListOf<Int>()
            for (i in 0 until count) {
                if (player.getMediaItemAt(i).mediaId == songId) {
                    matchingIndices.add(i)
                }
            }

            if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch

            if (matchingIndices.isNotEmpty()) {
                val currentCount = player.mediaItemCount
                val validMatches =
                    resolveValidDescendingRemovalIndices(matchingIndices, currentCount)
                        .filter { player.getMediaItemAt(it).mediaId == songId }
                if (validMatches.isEmpty()) return@launch

                if (shouldClearQueueOnDislike(validMatches.size, count, currentCount)) {
                    val didClearState = synchronized(sessionLock) {
                        if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@synchronized false
                        activeSessionRecommendations.clear()
                        _uiState.update { currentState ->
                            currentState.copy(
                                isSessionActive = false,
                                dislikedTrackIds = currentState.dislikedTrackIds + songId,
                                currentRecommendation = null,
                                upcomingQueue = emptyList(),
                                previousHistory = currentState.previousHistory.filter { it.song.id != songId },
                            )
                        }
                        true
                    }
                    if (!didClearState || !isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
                    activeConnection.pause()
                    player.clearMediaItems()
                } else {
                    // Remove all duplicate instances in descending index order, revalidating bounds before each removal
                    for (idx in validMatches) {
                        if (!isSessionStillActive(capturedSessionId, activeSessionId.get())) return@launch
                        if (idx in 0 until player.mediaItemCount && player.getMediaItemAt(idx).mediaId == songId) {
                            player.removeMediaItem(idx)
                        }
                    }
                }
            } else {
                if (isSessionStillActive(capturedSessionId, activeSessionId.get())) {
                    nextTrack(activeConnection)
                }
            }
        }
    }

    fun toggleLikeCurrentTrack() {
        val state = _uiState.value
        val current = state.currentRecommendation ?: return
        val songId = current.song.id

        val isCurrentlyLiked = state.likedTrackIds.contains(songId) || current.song.song.liked
        val updatedLikedState = !isCurrentlyLiked

        val newLikedSet =
            if (updatedLikedState) {
                state.likedTrackIds + songId
            } else {
                state.likedTrackIds - songId
            }

        val updatedSong =
            current.song.copy(
                song = current.song.song.copy(liked = updatedLikedState),
            )
        val updatedRec = current.copy(song = updatedSong)

        // Update in active session recommendations list
        val poolIndex = activeSessionRecommendations.indexOfFirst { it.song.id == songId }
        if (poolIndex != -1) {
            activeSessionRecommendations[poolIndex] = updatedRec
        }

        _uiState.update {
            it.copy(
                currentRecommendation = updatedRec,
                likedTrackIds = newLikedSet,
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val updatedSongEntity = current.song.song.localToggleLike()
            database.update(updatedSongEntity)
            if (
                runCatching { context.dataStore.get(LastFMUseSendLikes, false) }.getOrDefault(false) &&
                LastFM.isInitialized() &&
                !LastFM.sessionKey.isNullOrBlank()
            ) {
                val artist = current.song.artists.joinToString { it.name }.trim()
                val track = current.song.song.title.trim()
                if (artist.isNotEmpty() && track.isNotEmpty()) {
                    LastFM.setLoveStatus(artist = artist, track = track, love = updatedLikedState)
                }
            }
        }
    }

    fun regenerateSession(playerConnection: PlayerConnection?) {
        startOrRegenerateSession(playerConnection)
    }

    fun stopSession(playerConnection: PlayerConnection?) {
        synchronized(sessionLock) {
            sessionJob?.cancel()
            replenishJob?.cancel()
            sessionJob = null
            replenishJob = null
            replenishingToken.set(0L)
            activeSessionId.incrementAndGet()
            activeSessionRecommendations.clear()
            _uiState.value = AiDjUiState()
        }

        if (playerConnection != null) {
            viewModelScope.launch(Dispatchers.Main) {
                playerConnection.pause()
            }
        }
    }

    private fun triggerReplenishQueue(playerConnection: PlayerConnection?) {
        val capturedSessionId: Long
        val opToken: Long

        synchronized(sessionLock) {
            capturedSessionId = activeSessionId.get()
            if (capturedSessionId == 0L || !_uiState.value.isSessionActive) return

            val candidateToken = replenishTokenGenerator.incrementAndGet()
            if (!replenishingToken.compareAndSet(0L, candidateToken)) return

            opToken = candidateToken
            _uiState.update { it.copy(isReplenishing = true) }

            replenishJob =
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        if (capturedSessionId != activeSessionId.get() || !_uiState.value.isSessionActive) return@launch

                        val config = openRouterConfigProvider()
                        val online = isNetworkConnectedProvider()
                        val existingIds = activeSessionRecommendations.mapTo(hashSetOf()) { it.song.id }

                        val result =
                            djEngine.generateDjSessionResult(
                                batchSize = REPLENISH_BATCH_SIZE,
                                openRouterApiKey = config.apiKey.ifBlank { null },
                                openRouterBaseUrl = config.baseUrl,
                                openRouterModel = config.model,
                                excludeSongIds = existingIds,
                                isNetworkConnected = online,
                                forceAiRetry = false,
                            )

                        if (capturedSessionId != activeSessionId.get() || !_uiState.value.isSessionActive) return@launch

                        val currentPoolIds = activeSessionRecommendations.mapTo(hashSetOf()) { it.song.id }
                        val dislikedIds = _uiState.value.dislikedTrackIds
                        val dedupedExtraBatch =
                            result.recommendations
                                .distinctBy { it.song.id }
                                .filter { it.song.id !in currentPoolIds && it.song.id !in dislikedIds }

                        if (dedupedExtraBatch.isEmpty()) return@launch

                        val resolvedIssue = resolveIssueMessage(result.issueType)

                        withContext(Dispatchers.Main) {
                            if (capturedSessionId != activeSessionId.get() || !_uiState.value.isSessionActive) return@withContext

                            activeSessionRecommendations.addAll(dedupedExtraBatch)

                            _uiState.update { state ->
                                state.copy(
                                    upcomingQueue = state.upcomingQueue + dedupedExtraBatch,
                                    errorMessage = resolvedIssue ?: state.errorMessage,
                                    errorType =
                                        result.issueType.takeIf { it != AiDjIssueType.NONE }
                                            ?: state.errorType,
                                )
                            }

                            if (playerConnection != null) {
                                val mediaItems = dedupedExtraBatch.map { it.song.toMediaItem() }
                                playerConnection.addToQueue(mediaItems)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Replenish errors never crash active playback
                    } finally {
                        replenishingToken.compareAndSet(opToken, 0L)
                        if (capturedSessionId == activeSessionId.get()) {
                            _uiState.update { it.copy(isReplenishing = false) }
                        }
                    }
                }
        }
    }

    private fun resolveIssueMessage(issueType: AiDjIssueType): String? =
        when (issueType) {
            AiDjIssueType.NONE -> null
            AiDjIssueType.EMPTY_LIBRARY ->
                safeGetString(
                    R.string.ai_dj_error_empty_library,
                    "Your music library is empty. Add or play songs first so Personal AI DJ can build a mix.",
                )
            AiDjIssueType.ALL_DISLIKED ->
                safeGetString(
                    R.string.ai_dj_error_all_disliked,
                    "All available tracks were skipped or disliked in this session. Tap Retry to reset your mix.",
                )
            AiDjIssueType.OFFLINE ->
                safeGetString(
                    R.string.ai_dj_error_offline,
                    "You appear to be offline. Playing Smart Local DJ recommendations from your library.",
                )
            AiDjIssueType.TIMEOUT ->
                safeGetString(
                    R.string.ai_dj_error_timeout,
                    "AI request timed out. Playing Smart Local DJ recommendations from your library.",
                )
            AiDjIssueType.RATE_LIMITED ->
                safeGetString(
                    R.string.ai_dj_error_rate_limited,
                    "AI rate limit reached (HTTP 429). Playing Smart Local DJ recommendations. Please retry shortly.",
                )
            AiDjIssueType.AUTH_ERROR ->
                safeGetString(
                    R.string.ai_dj_error_auth,
                    "AI API key was rejected. Check AI Settings or continue with Smart Local DJ.",
                )
            AiDjIssueType.INVALID_AI_RESPONSE ->
                safeGetString(
                    R.string.ai_dj_error_invalid_response,
                    "Received an unexpected AI response. Playing Smart Local DJ recommendations.",
                )
            AiDjIssueType.NETWORK_ERROR ->
                safeGetString(
                    R.string.ai_dj_error_network,
                    "Could not reach the AI service. Playing Smart Local DJ recommendations.",
                )
        }

    private fun safeGetString(
        resId: Int,
        fallback: String = "",
    ): String =
        try {
            context.getString(resId).ifBlank { fallback }
        } catch (_: Exception) {
            fallback
        }

    override fun onCleared() {
        observingJob?.cancel()
        cancelOngoingOperations()
    }

    companion object {
        private const val DEFAULT_BATCH_SIZE = 10
        private const val REPLENISH_BATCH_SIZE = 5

        private fun isDeviceOnline(context: Context): Boolean =
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm == null) {
                    true
                } else {
                    val active = cm.activeNetwork
                    val caps = cm.getNetworkCapabilities(active)
                    caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                }
            } catch (_: Exception) {
                true
            }

        private fun readOpenRouterConfig(context: Context): OpenRouterConfig =
            try {
                val apiKey = context.dataStore.get(OpenRouterApiKey).orEmpty()
                val baseUrl = context.dataStore.get(OpenRouterBaseUrlKey) ?: OpenRouterDefaultBaseUrl
                val model = context.dataStore.get(OpenRouterModelKey) ?: OpenRouterDefaultModel
                OpenRouterConfig(
                    apiKey = apiKey,
                    baseUrl = baseUrl,
                    model = model,
                )
            } catch (_: Exception) {
                OpenRouterConfig()
            }
    }
}

internal fun isSessionStillActive(
    capturedSessionId: Long,
    currentSessionId: Long,
): Boolean = capturedSessionId == currentSessionId

internal inline fun markDislikedIfSessionActive(
    capturedSessionId: Long,
    currentSessionId: Long,
    songId: String,
    markDisliked: (String) -> Unit,
): Boolean {
    if (!isSessionStillActive(capturedSessionId, currentSessionId)) return false
    markDisliked(songId)
    return true
}

internal fun shouldRestartCurrentTrackOnPrevious(
    currentPositionMs: Long,
    hasPreviousMediaItem: Boolean,
): Boolean = currentPositionMs > 3000L || !hasPreviousMediaItem

internal fun shouldClearQueueOnDislike(
    matchingCount: Int,
    scannedQueueCount: Int,
    currentQueueCount: Int,
): Boolean =
    matchingCount > 0 &&
        scannedQueueCount > 0 &&
        currentQueueCount > 0 &&
        matchingCount >= scannedQueueCount &&
        matchingCount >= currentQueueCount

internal fun resolveValidDescendingRemovalIndices(
    matchingIndices: List<Int>,
    currentMediaItemCount: Int,
): List<Int> {
    if (currentMediaItemCount <= 0) return emptyList()
    return matchingIndices
        .asSequence()
        .filter { it in 0 until currentMediaItemCount }
        .distinct()
        .sortedDescending()
        .toList()
}
