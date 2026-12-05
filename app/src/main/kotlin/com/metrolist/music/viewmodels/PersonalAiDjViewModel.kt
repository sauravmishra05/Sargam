/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.OpenRouterBaseUrlKey
import com.metrolist.music.constants.OpenRouterDefaultBaseUrl
import com.metrolist.music.constants.OpenRouterDefaultModel
import com.metrolist.music.constants.OpenRouterModelKey
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.utils.AiDjTrackRecommendation
import com.metrolist.music.utils.PersonalAiDjEngine
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

data class AiDjUiState(
    val isSessionActive: Boolean = false,
    val currentRecommendation: AiDjTrackRecommendation? = null,
    val upcomingQueue: List<AiDjTrackRecommendation> = emptyList(),
    val previousHistory: List<AiDjTrackRecommendation> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val dislikedTrackIds: Set<String> = emptySet(),
    val isAiPowered: Boolean = false,
)

@HiltViewModel
class PersonalAiDjViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val database: DatabaseDao,
) : ViewModel() {

    internal var djEngine: PersonalAiDjEngine = PersonalAiDjEngine(database)
        private set

    internal constructor(
        context: Context,
        database: DatabaseDao,
        engine: PersonalAiDjEngine,
    ) : this(context, database) {
        this.djEngine = engine
    }

    private val _uiState = MutableStateFlow(AiDjUiState())
    val uiState: StateFlow<AiDjUiState> = _uiState.asStateFlow()

    private val activeSessionRecommendations = CopyOnWriteArrayList<AiDjTrackRecommendation>()
    private var observingJob: Job? = null
    private var sessionJob: Job? = null
    private var replenishJob: Job? = null

    private val sessionLock = Any()
    private val activeSessionId = AtomicLong(0L)
    private val replenishingToken = AtomicLong(0L)
    private val replenishTokenGenerator = AtomicLong(0L)

    fun observePlayerConnection(playerConnection: PlayerConnection?) {
        if (playerConnection == null) return
        observingJob?.cancel()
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

            _uiState.value = _uiState.value.copy(
                isSessionActive = true,
                currentRecommendation = current,
                previousHistory = previousHistory,
                upcomingQueue = upcomingQueue,
                isAiPowered = current.isAiPowered
            )
        }
    }

    fun startDjSession(playerConnection: PlayerConnection?) {
        sessionJob?.cancel()
        replenishJob?.cancel()

        val sessionId: Long
        synchronized(sessionLock) {
            replenishingToken.set(0L)
            sessionId = activeSessionId.incrementAndGet()
        }

        sessionJob = viewModelScope.launch(Dispatchers.IO) {
            djEngine.resetSession()

            val openRouterApiKey = context.dataStore.get(OpenRouterApiKey) ?: ""
            val openRouterBaseUrl = context.dataStore.get(OpenRouterBaseUrlKey) ?: OpenRouterDefaultBaseUrl
            val openRouterModel = context.dataStore.get(OpenRouterModelKey) ?: OpenRouterDefaultModel

            val batch = djEngine.generateDjSessionBatch(
                batchSize = 10,
                openRouterApiKey = openRouterApiKey.ifBlank { null },
                openRouterBaseUrl = openRouterBaseUrl,
                openRouterModel = openRouterModel
            )

            if (sessionId != activeSessionId.get()) return@launch

            if (batch.isEmpty()) {
                withContext(Dispatchers.Main) {
                    if (sessionId != activeSessionId.get()) return@withContext

                    activeSessionRecommendations.clear()
                    _uiState.value = _uiState.value.copy(
                        isSessionActive = false,
                        currentRecommendation = null,
                        upcomingQueue = emptyList(),
                        previousHistory = emptyList()
                    )
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                if (sessionId != activeSessionId.get()) return@withContext

                activeSessionRecommendations.clear()
                activeSessionRecommendations.addAll(batch)

                val current = batch.first()
                val upcoming = batch.drop(1)

                _uiState.value = _uiState.value.copy(
                    isSessionActive = true,
                    currentRecommendation = current,
                    upcomingQueue = upcoming,
                    previousHistory = emptyList(),
                    isAiPowered = current.isAiPowered
                )

                // Safely dispatch playback operations to Main thread to prevent ExoPlayer thread violations
                playerConnection?.let { pc ->
                    val mediaItems = batch.map { it.song.toMediaItem() }
                    val queue = ListQueue(title = "Personal AI DJ Session", items = mediaItems)
                    pc.playQueue(queue)
                }
            }
        }
    }

    fun nextTrack(playerConnection: PlayerConnection?) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _uiState.value
            val current = state.currentRecommendation
            val upcoming = state.upcomingQueue

            if (playerConnection == null) {
                if (upcoming.isNotEmpty()) {
                    val next = upcoming.first()
                    val remaining = upcoming.drop(1)
                    val newHistory = if (current != null) state.previousHistory + current else state.previousHistory

                    _uiState.value = state.copy(
                        currentRecommendation = next,
                        upcomingQueue = remaining,
                        previousHistory = newHistory,
                        isAiPowered = next.isAiPowered
                    )
                } else {
                    startDjSession(null)
                }
                return@launch
            }

            if (upcoming.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    playerConnection.seekToNext()
                }

                if (upcoming.size < 3) {
                    triggerReplenishQueue(playerConnection)
                }
            } else {
                startDjSession(playerConnection)
            }
        }
    }

    fun previousTrack(playerConnection: PlayerConnection?) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _uiState.value
            val history = state.previousHistory

            if (playerConnection == null) {
                if (history.isNotEmpty()) {
                    val prev = history.last()
                    val remainingHistory = history.dropLast(1)
                    val current = state.currentRecommendation
                    val newUpcoming = if (current != null) listOf(current) + state.upcomingQueue else state.upcomingQueue

                    _uiState.value = state.copy(
                        currentRecommendation = prev,
                        upcomingQueue = newUpcoming,
                        previousHistory = remainingHistory,
                        isAiPowered = prev.isAiPowered
                    )
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                val player = playerConnection.player
                val currentPos = player.currentPosition
                val hasPreviousMedia = player.hasPreviousMediaItem()

                if (currentPos > 3000 || !hasPreviousMedia) {
                    // ExoPlayer will restart the current track without changing media items.
                    // Keep UI recommendation synchronized with current playing track.
                    playerConnection.seekToPrevious()
                } else {
                    // ExoPlayer will seek to the previous media item.
                    if (history.isNotEmpty()) {
                        val prev = history.last()
                        val remainingHistory = history.dropLast(1)
                        val current = state.currentRecommendation
                        val newUpcoming = if (current != null) listOf(current) + state.upcomingQueue else state.upcomingQueue

                        _uiState.value = state.copy(
                            currentRecommendation = prev,
                            upcomingQueue = newUpcoming,
                            previousHistory = remainingHistory,
                            isAiPowered = prev.isAiPowered
                        )

                        playerConnection.seekToPrevious()
                    }
                }
            }
        }
    }

    fun dislikeCurrentTrack(playerConnection: PlayerConnection?) {
        val state = _uiState.value
        val current = state.currentRecommendation ?: return
        val songId = current.song.id

        djEngine.markDisliked(songId)
        val newDislikedSet = state.dislikedTrackIds + songId

        // Purge disliked song from active session recommendations, upcoming queue, and previous history
        activeSessionRecommendations.removeAll { it.song.id == songId }
        val filteredUpcoming = state.upcomingQueue.filter { it.song.id != songId }
        val filteredHistory = state.previousHistory.filter { it.song.id != songId }

        if (playerConnection == null) {
            if (filteredUpcoming.isNotEmpty()) {
                val next = filteredUpcoming.first()
                val remaining = filteredUpcoming.drop(1)
                _uiState.value = state.copy(
                    dislikedTrackIds = newDislikedSet,
                    currentRecommendation = next,
                    upcomingQueue = remaining,
                    previousHistory = filteredHistory,
                    isAiPowered = next.isAiPowered
                )
            } else {
                _uiState.value = state.copy(
                    isSessionActive = false,
                    dislikedTrackIds = newDislikedSet,
                    currentRecommendation = null,
                    upcomingQueue = emptyList(),
                    previousHistory = filteredHistory
                )
            }
            return
        }

        _uiState.value = state.copy(
            dislikedTrackIds = newDislikedSet,
            upcomingQueue = filteredUpcoming,
            previousHistory = filteredHistory
        )

        viewModelScope.launch(Dispatchers.Main) {
            val player = playerConnection.player
            val count = player.mediaItemCount

            val matchingIndices = mutableListOf<Int>()
            for (i in 0 until count) {
                if (player.getMediaItemAt(i).mediaId == songId) {
                    matchingIndices.add(i)
                }
            }

            if (matchingIndices.isNotEmpty()) {
                if (matchingIndices.size >= count) {
                    activeSessionRecommendations.clear()
                    val currentState = _uiState.value
                    _uiState.value = currentState.copy(
                        isSessionActive = false,
                        dislikedTrackIds = currentState.dislikedTrackIds + songId,
                        currentRecommendation = null,
                        upcomingQueue = emptyList(),
                        previousHistory = currentState.previousHistory.filter { it.song.id != songId }
                    )
                    player.pause()
                    player.clearMediaItems()
                } else {
                    // Remove all duplicate instances in descending index order
                    matchingIndices.sortedDescending().forEach { idx ->
                        player.removeMediaItem(idx)
                    }
                }
            } else {
                nextTrack(playerConnection)
            }
        }
    }

    fun toggleLikeCurrentTrack() {
        val state = _uiState.value
        val current = state.currentRecommendation ?: return
        val songId = current.song.id

        val isCurrentlyLiked = state.likedTrackIds.contains(songId) || current.song.song.liked
        val updatedLikedState = !isCurrentlyLiked

        val newLikedSet = if (updatedLikedState) {
            state.likedTrackIds + songId
        } else {
            state.likedTrackIds - songId
        }

        val updatedSong = current.song.copy(
            song = current.song.song.copy(liked = updatedLikedState)
        )
        val updatedRec = current.copy(song = updatedSong)

        // Update in active session recommendations list
        val poolIndex = activeSessionRecommendations.indexOfFirst { it.song.id == songId }
        if (poolIndex != -1) {
            activeSessionRecommendations[poolIndex] = updatedRec
        }

        _uiState.value = state.copy(
            currentRecommendation = updatedRec,
            likedTrackIds = newLikedSet
        )

        viewModelScope.launch(Dispatchers.IO) {
            val updatedSongEntity = current.song.song.localToggleLike()
            database.update(updatedSongEntity)
        }
    }

    fun regenerateSession(playerConnection: PlayerConnection?) {
        startDjSession(playerConnection)
    }

    fun stopSession(playerConnection: PlayerConnection?) {
        sessionJob?.cancel()
        replenishJob?.cancel()

        synchronized(sessionLock) {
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
        }

        replenishJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                if (capturedSessionId != activeSessionId.get() || !_uiState.value.isSessionActive) return@launch

                val openRouterApiKey = context.dataStore.get(OpenRouterApiKey) ?: ""
                val openRouterBaseUrl = context.dataStore.get(OpenRouterBaseUrlKey) ?: OpenRouterDefaultBaseUrl
                val openRouterModel = context.dataStore.get(OpenRouterModelKey) ?: OpenRouterDefaultModel

                val extraBatch = djEngine.generateDjSessionBatch(
                    batchSize = 5,
                    openRouterApiKey = openRouterApiKey.ifBlank { null },
                    openRouterBaseUrl = openRouterBaseUrl,
                    openRouterModel = openRouterModel
                )

                if (capturedSessionId != activeSessionId.get() || !_uiState.value.isSessionActive || extraBatch.isEmpty()) return@launch

                withContext(Dispatchers.Main) {
                    if (capturedSessionId != activeSessionId.get() || !_uiState.value.isSessionActive) return@withContext

                    activeSessionRecommendations.addAll(extraBatch)

                    val state = _uiState.value
                    _uiState.value = state.copy(
                        upcomingQueue = state.upcomingQueue + extraBatch
                    )

                    if (playerConnection != null) {
                        val mediaItems = extraBatch.map { it.song.toMediaItem() }
                        playerConnection.addToQueue(mediaItems)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                // Operation-specific release: ONLY release replenishingToken if it is STILL opToken!
                // An old cancelled operation cannot release a new operation's lock!
                replenishingToken.compareAndSet(opToken, 0L)
            }
        }
    }
}
