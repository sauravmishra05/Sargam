/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.constants.ListenTogetherSyncVolumeKey
import com.metrolist.music.extensions.currentMetadata
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.MediaMetadata.Album
import com.metrolist.music.models.MediaMetadata.Artist
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getArtistSeparator
import com.metrolist.music.utils.joinToArtistString
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

internal fun canonicalPlaybackQueue(
    currentTrack: TrackInfo,
    upcomingQueue: List<TrackInfo>,
): List<TrackInfo> =
    buildList {
        add(currentTrack)
        upcomingQueue
            .asSequence()
            .filter { it.id != currentTrack.id }
            .distinctBy { it.id }
            .forEach(::add)
    }

internal fun <T> upcomingQueueItems(
    queue: List<T>,
    currentIndex: Int,
): List<T> = if (currentIndex in queue.indices) queue.drop(currentIndex + 1) else emptyList()

internal fun isValidQueueIndex(
    index: Int,
    mediaItemCount: Int,
): Boolean = index in 0 until mediaItemCount

internal fun isValidQueueRemovalRange(
    fromIndex: Int,
    toIndex: Int,
    mediaItemCount: Int,
): Boolean = fromIndex >= 0 && fromIndex < toIndex && toIndex <= mediaItemCount

internal fun resolveUpcomingQueueStartIndex(
    currentMediaItemIndex: Int,
    mediaItemCount: Int,
): Int? {
    if (currentMediaItemIndex < 0 || mediaItemCount <= 0) return null
    val startIndex = currentMediaItemIndex + 1
    return startIndex.takeIf { it < mediaItemCount }
}

internal fun resolveUpcomingInsertIndex(
    afterIndex: Int,
    mediaItemCount: Int,
): Int? {
    if (afterIndex < 0 || mediaItemCount <= 0) return null
    val insertIndex = afterIndex + 1
    return insertIndex.takeIf { it <= mediaItemCount }
}

internal fun resolveSafeSetMediaItemsStart(
    itemCount: Int,
    requestedStartIndex: Int,
    requestedPositionMs: Long,
): Pair<Int, Long>? {
    if (itemCount <= 0) return null
    val safeIndex = requestedStartIndex.coerceIn(0, itemCount - 1)
    val safePositionMs = requestedPositionMs.coerceAtLeast(0L)
    return safeIndex to safePositionMs
}

internal fun runHeartbeatSafely(action: () -> Unit): Boolean =
    try {
        action()
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: UninitializedPropertyAccessException) {
        false
    }

internal fun TrackInfo.toListenTogetherMediaMetadata(): MediaMetadata =
    MediaMetadata(
        id = id,
        title = title,
        artists = listOf(Artist(id = "", name = artist)),
        album = if (album != null) Album(id = "", title = album) else null,
        duration = (duration / 1000).toInt(),
        thumbnailUrl = thumbnail,
        suggestedBy = suggestedBy,
    )

internal fun MediaMetadata.toListenTogetherTrackInfo(artistSeparator: String): TrackInfo {
    val durationMs = if (duration > 0) duration.toLong() * 1000 else 180000L
    return TrackInfo(
        id = id,
        title = title,
        artist = artists.joinToArtistString(artistSeparator) { it.name },
        album = album?.title,
        duration = durationMs,
        thumbnail = thumbnailUrl,
        suggestedBy = suggestedBy,
    )
}

internal interface ListenTogetherPlayerAdapter {
    var shouldBlockPlaybackChanges: (() -> Boolean)?
    var allowInternalSync: Boolean
    var onRestartSong: (() -> Unit)?
    var queueTitle: String?
    val upcomingTracksFlow: Flow<List<TrackInfo>>
    val playerVolumeFlow: StateFlow<Float>
    val isMutedFlow: StateFlow<Boolean>
    val isPlayerAvailable: Boolean
        get() = true
    val playWhenReady: Boolean
    val isPlaying: Boolean
    val playbackState: Int
    val currentPosition: Long
    val currentTrackId: String?
    val currentMetadata: MediaMetadata?
    val currentMediaItemIndex: Int
    val mediaItemCount: Int
    var shuffleModeEnabled: Boolean
    var playbackParameters: PlaybackParameters

    fun currentUpcomingTracks(): List<TrackInfo>

    fun getMediaItemTrackIdAt(index: Int): String?

    fun setPlayerVolume(volume: Float)

    fun setMuted(muted: Boolean)

    fun addListener(listener: Player.Listener)

    fun removeListener(listener: Player.Listener)

    fun play()

    fun pause()

    fun seekTo(positionMs: Long)

    fun seekToNext()

    fun seekToPrevious()

    fun playTrackById(
        trackId: String,
        preloadItem: MediaMetadata?,
    )

    fun setMediaItems(
        tracks: List<TrackInfo>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
    )

    fun clearMediaItems()

    fun replaceUpcomingMediaItems(
        afterIndex: Int,
        upcomingTracks: List<TrackInfo>,
    )

    fun playNextTrack(track: MediaMetadata)

    fun addTrackToQueue(track: MediaMetadata)

    fun removeMediaItemAt(index: Int)

    fun removeMediaItemsRange(
        fromIndex: Int,
        toIndex: Int,
    )
}

private class PlayerConnectionAdapter(
    val connection: PlayerConnection,
    private val artistSeparatorProvider: () -> String,
) : ListenTogetherPlayerAdapter {
    override var shouldBlockPlaybackChanges: (() -> Boolean)?
        get() = connection.shouldBlockPlaybackChanges
        set(value) {
            connection.shouldBlockPlaybackChanges = value
        }

    override var allowInternalSync: Boolean
        get() = connection.allowInternalSync
        set(value) {
            connection.allowInternalSync = value
        }

    override var onRestartSong: (() -> Unit)?
        get() = connection.onRestartSong
        set(value) {
            connection.onRestartSong = value
        }

    override var queueTitle: String?
        get() = connection.queueTitle.value
        set(value) {
            connection.service.queueTitle = value
        }

    override val upcomingTracksFlow: Flow<List<TrackInfo>> =
        combine(connection.queueWindows, connection.currentWindowIndex) { windows, currentIndex ->
            upcomingQueueItems(windows, currentIndex).map { window ->
                window.mediaItem.metadata?.toListenTogetherTrackInfo(artistSeparatorProvider())
                    ?: TrackInfo("unknown", "Unknown", "Unknown", "", 0, "")
            }
        }

    override val playerVolumeFlow: StateFlow<Float>
        get() = connection.service.playerVolume

    override val isMutedFlow: StateFlow<Boolean>
        get() = connection.isMuted

    override val isPlayerAvailable: Boolean
        get() = connection.getPlayerOrNull() != null

    override val playWhenReady: Boolean
        get() = connection.getPlayerOrNull()?.playWhenReady ?: false

    override val isPlaying: Boolean
        get() = connection.getPlayerOrNull()?.isPlaying ?: false

    override val playbackState: Int
        get() = connection.getPlayerOrNull()?.playbackState ?: Player.STATE_IDLE

    override val currentPosition: Long
        get() = connection.getPlayerOrNull()?.currentPosition ?: 0L

    override val currentTrackId: String?
        get() = connection.getPlayerOrNull()?.currentMediaItem?.mediaId

    override val currentMetadata: MediaMetadata?
        get() = connection.getPlayerOrNull()?.currentMetadata

    override val currentMediaItemIndex: Int
        get() = connection.getPlayerOrNull()?.currentMediaItemIndex ?: -1

    override val mediaItemCount: Int
        get() = connection.getPlayerOrNull()?.mediaItemCount ?: 0

    override var shuffleModeEnabled: Boolean
        get() = connection.getPlayerOrNull()?.shuffleModeEnabled ?: false
        set(value) {
            connection.getPlayerOrNull()?.shuffleModeEnabled = value
        }

    override var playbackParameters: PlaybackParameters
        get() = connection.getPlayerOrNull()?.playbackParameters ?: PlaybackParameters.DEFAULT
        set(value) {
            connection.getPlayerOrNull()?.playbackParameters = value
        }

    override fun currentUpcomingTracks(): List<TrackInfo> =
        upcomingQueueItems(connection.queueWindows.value, connection.currentWindowIndex.value)
            .map { window ->
                window.mediaItem.metadata?.toListenTogetherTrackInfo(artistSeparatorProvider())
                    ?: TrackInfo("unknown", "Unknown", "Unknown", "", 0, "")
            }

    override fun getMediaItemTrackIdAt(index: Int): String? {
        val player = connection.getPlayerOrNull() ?: return null
        return if (isValidQueueIndex(index, player.mediaItemCount)) {
            player.getMediaItemAt(index).mediaId
        } else {
            null
        }
    }

    override fun setPlayerVolume(volume: Float) {
        connection.service.playerVolume.value = volume
    }

    override fun setMuted(muted: Boolean) {
        connection.setMuted(muted)
    }

    override fun addListener(listener: Player.Listener) {
        connection.getPlayerOrNull()?.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        connection.getPlayerOrNull()?.removeListener(listener)
    }

    override fun play() {
        connection.play()
    }

    override fun pause() {
        connection.pause()
    }

    override fun seekTo(positionMs: Long) {
        connection.seekTo(positionMs)
    }

    override fun seekToNext() {
        connection.seekToNext()
    }

    override fun seekToPrevious() {
        connection.seekToPrevious()
    }

    override fun playTrackById(
        trackId: String,
        preloadItem: MediaMetadata?,
    ) {
        connection.playQueue(
            YouTubeQueue(
                endpoint = WatchEndpoint(videoId = trackId),
                preloadItem = preloadItem,
            ),
        )
    }

    override fun setMediaItems(
        tracks: List<TrackInfo>,
        startIndex: Int,
        startPositionMs: Long,
    ) {
        val player = connection.getPlayerOrNull() ?: return
        val mediaItems = tracks.map { it.toListenTogetherMediaMetadata().toMediaItem() }
        val (safeIndex, safePositionMs) =
            resolveSafeSetMediaItemsStart(mediaItems.size, startIndex, startPositionMs) ?: return
        player.setMediaItems(mediaItems, safeIndex, safePositionMs)
    }

    override fun clearMediaItems() {
        connection.getPlayerOrNull()?.clearMediaItems()
    }

    override fun replaceUpcomingMediaItems(
        afterIndex: Int,
        upcomingTracks: List<TrackInfo>,
    ) {
        val player = connection.getPlayerOrNull() ?: return
        val insertIndex = resolveUpcomingInsertIndex(afterIndex, player.mediaItemCount) ?: return
        val mediaItems = upcomingTracks.map { it.toListenTogetherMediaMetadata().toMediaItem() }
        player.shuffleModeEnabled = false
        if (player.mediaItemCount > insertIndex) {
            player.removeMediaItems(insertIndex, player.mediaItemCount)
        }
        if (mediaItems.isNotEmpty()) {
            player.addMediaItems(insertIndex, mediaItems)
        }
    }

    override fun playNextTrack(track: MediaMetadata) {
        connection.playNext(track.toMediaItem())
    }

    override fun addTrackToQueue(track: MediaMetadata) {
        connection.addToQueue(track.toMediaItem())
    }

    override fun removeMediaItemAt(index: Int) {
        val player = connection.getPlayerOrNull() ?: return
        if (!isValidQueueIndex(index, player.mediaItemCount)) return
        player.removeMediaItem(index)
    }

    override fun removeMediaItemsRange(
        fromIndex: Int,
        toIndex: Int,
    ) {
        val player = connection.getPlayerOrNull() ?: return
        if (!isValidQueueRemovalRange(fromIndex, toIndex, player.mediaItemCount)) return
        player.removeMediaItems(fromIndex, toIndex)
    }
}

/**
 * Manager that bridges the Listen Together WebSocket client with the music player.
 * Handles syncing playback actions between connected users.
 */
@Singleton
class ListenTogetherManager internal constructor(
    private val client: ListenTogetherClient,
    private val context: Context?,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtime: () -> Long = { SystemClock.elapsedRealtime() },
    private val syncFeedbackWindowMs: Long = 200L,
    observePreferencesOnInit: Boolean = false,
    private val artistSeparatorProvider: () -> String = { ", " },
    private val trackResolver: suspend (String) -> Result<List<MediaMetadata>> = { trackId ->
        YouTube.queue(listOf(trackId)).map { items -> items.map { it.toMediaMetadata() } }
    },
) {
    @Inject
    constructor(
        client: ListenTogetherClient,
        @ApplicationContext context: Context,
    ) : this(
        client = client,
        context = context,
        mainDispatcher = Dispatchers.Main,
        ioDispatcher = Dispatchers.IO,
        elapsedRealtime = { SystemClock.elapsedRealtime() },
        syncFeedbackWindowMs = 200L,
        observePreferencesOnInit = true,
        artistSeparatorProvider = { getArtistSeparator(context) },
    )

    companion object {
        private const val TAG = "ListenTogetherManager"

        private const val SOFT_SYNC_THRESHOLD_MS = 50L
        private const val HARD_SYNC_THRESHOLD_MS = 750L
        private const val DRIFT_CORRECTION_SPEED = 0.02f
        private const val DRIFT_CHECK_INTERVAL_MS = 250L
    }

    private val scope = CoroutineScope(mainDispatcher + SupervisorJob())

    init {
        if (observePreferencesOnInit) {
            observePreferences()
        }
    }

    private var playerAdapter: ListenTogetherPlayerAdapter? = null
    private var eventCollectorJob: Job? = null
    private var roleCollectorJob: Job? = null
    private var queueObserverJob: Job? = null
    private var volumeObserverJob: Job? = null
    private var playerReadinessObserverJob: Job? = null
    private var playerListenerRegistered = false

    private val syncHostVolumeEnabled = MutableStateFlow(true)
    private var lastSyncedVolume: Float? = null
    private var previousMuteState: Boolean? = null
    private var savedPreRoomSpeed: Float? = null

    private var lastRole: RoomRole = RoomRole.NONE

    @Volatile
    private var isLocalHostSession = false

    // Reference-counted suppression depth to prevent feedback loops across overlapping syncs
    private val syncSuppressionDepth = AtomicInteger(0)
    private val syncGeneration = AtomicInteger(0)

    internal val isSyncing: Boolean
        get() = syncSuppressionDepth.get() > 0

    // Track the last state we synced to avoid duplicate events
    private var lastSyncedIsPlaying: Boolean? = null
    private var lastSyncedTrackId: String? = null

    // Track last sync action time for debouncing
    private var lastSyncActionTime: Long = 0L

    // Track ID being buffered
    private var bufferingTrackId: String? = null

    // Track active sync job to cancel it if a better update arrives
    private var activeSyncJob: Job? = null
    private var driftCorrectionJob: Job? = null
    private var driftBasePlaybackParameters: PlaybackParameters? = null
    private var driftAppliedPlaybackParameters: PlaybackParameters? = null
    private var driftCorrectedAdapter: ListenTogetherPlayerAdapter? = null
    private var driftCorrectionGeneration = 0
    private var lastAppliedRevision = 0L
    private var queueSyncGeneration = 0
    private var queueMutationJob: Job? = null
    private var applyNextHostSnapshot = false

    // Generation ID for track changes - incremented on each new track change
    private var currentTrackGeneration: Int = 0

    // Pending sync to apply after buffering completes for guest
    private var pendingSyncState: SyncStatePayload? = null

    // Track if a buffer-complete arrived before the pending sync was ready
    private var bufferCompleteReceivedForTrack: String? = null

    // Expose client state
    val connectionState = client.connectionState
    val connectionError = client.connectionError
    val statusNotice = client.statusNotice
    val reconnectProgress = client.reconnectProgress
    val roomState = client.roomState
    val role = client.role
    val userId = client.userId
    val isAuthenticated = client.isAuthenticated
    val pendingJoinRequests = client.pendingJoinRequests
    val bufferingUsers = client.bufferingUsers
    val logs = client.logs
    val events = client.events
    val blockedUsernames = client.blockedUsernames
    val pendingSuggestions = client.pendingSuggestions

    val isInRoom: Boolean get() = client.isInRoom
    val isHost: Boolean get() = client.isHost
    val hasPersistedSession: Boolean get() = client.hasPersistedSession

    private fun acquireSyncSuppression(): Int {
        syncSuppressionDepth.incrementAndGet()
        return syncGeneration.get()
    }

    private fun releaseSyncSuppressionLater(generation: Int) {
        if (syncFeedbackWindowMs <= 0L) {
            releaseSyncSuppressionNow(generation)
            return
        }
        scope.launch(mainDispatcher) {
            delay(syncFeedbackWindowMs)
            releaseSyncSuppressionNow(generation)
        }
    }

    private fun releaseSyncSuppressionNow(generation: Int) {
        if (syncGeneration.get() == generation) {
            syncSuppressionDepth.updateAndGet { current -> if (current > 0) current - 1 else 0 }
        }
    }

    private fun resetSyncSuppression() {
        syncGeneration.incrementAndGet()
        syncSuppressionDepth.set(0)
    }

    private fun normalizePlaybackSpeedForRoom(adapter: ListenTogetherPlayerAdapter) {
        val current = adapter.playbackParameters
        if (driftAppliedPlaybackParameters == current) return
        if (abs(current.speed - 1.0f) > 0.001f) {
            if (savedPreRoomSpeed == null) {
                savedPreRoomSpeed = current.speed
            }
            adapter.playbackParameters = current.withSpeed(1.0f)
        }
    }

    private fun restorePreRoomPlaybackSpeed() {
        val saved = savedPreRoomSpeed ?: return
        savedPreRoomSpeed = null
        val adapter = playerAdapter ?: return
        val current = adapter.playbackParameters
        if (abs(current.speed - saved) > 0.001f) {
            adapter.playbackParameters = current.withSpeed(saved)
        }
    }

    internal val playerListener: Player.Listener =
        object : Player.Listener {
            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: Int,
            ) {
                try {
                    if (isSyncing || !isHost || !isInRoom) return

                    val adapter = playerAdapter ?: return
                    if (adapter.allowInternalSync) return

                    Timber.tag(TAG).d("Play state changed: $playWhenReady (reason: $reason)")

                    val currentTrackId = adapter.currentTrackId
                    if (currentTrackId != null && currentTrackId != lastSyncedTrackId) {
                        Timber.tag(TAG).d("[SYNC] Sending track change before play state")
                        adapter.currentMetadata?.let { metadata ->
                            sendTrackChangeInternal(metadata)
                            lastSyncedTrackId = currentTrackId
                            lastSyncedIsPlaying = false
                        }
                        if (playWhenReady) {
                            Timber.tag(TAG).d("[SYNC] Host is playing, sending PLAY after track change")
                            lastSyncedIsPlaying = true
                            client.sendPlaybackAction(
                                PlaybackActions.PLAY,
                                trackId = currentTrackId,
                                position = adapter.currentPosition,
                            )
                        }
                        return
                    }

                    sendPlayState(playWhenReady, adapter)
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error in onPlayWhenReadyChanged")
                }
            }

            private fun sendPlayState(
                playWhenReady: Boolean,
                adapter: ListenTogetherPlayerAdapter,
            ) {
                try {
                    val position = adapter.currentPosition
                    val currentTrackId = adapter.currentTrackId

                    if (playWhenReady) {
                        Timber.tag(TAG).d("Host sending PLAY at position $position")
                        client.sendPlaybackAction(PlaybackActions.PLAY, trackId = currentTrackId, position = position)
                        lastSyncedIsPlaying = true
                    } else if (!playWhenReady && (lastSyncedIsPlaying == true)) {
                        Timber.tag(TAG).d("Host sending PAUSE at position $position")
                        client.sendPlaybackAction(PlaybackActions.PAUSE, trackId = currentTrackId, position = position)
                        lastSyncedIsPlaying = false
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error in sendPlayState")
                }
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                try {
                    if (isSyncing || !isHost || !isInRoom) return
                    val adapter = playerAdapter ?: return
                    if (adapter.allowInternalSync) return

                    val trackId = mediaItem?.mediaId ?: adapter.currentTrackId ?: return
                    if (trackId == lastSyncedTrackId) return

                    adapter.currentMetadata?.let { metadata ->
                        lastSyncedTrackId = trackId
                        lastSyncedIsPlaying = false

                        Timber.tag(TAG).d("Host sending track change: ${metadata.title}")
                        sendTrackChangeInternal(metadata)

                        if (adapter.playWhenReady) {
                            Timber.tag(TAG).d("Host is playing during track change, sending PLAY")
                            lastSyncedIsPlaying = true
                            client.sendPlaybackAction(
                                PlaybackActions.PLAY,
                                trackId = trackId,
                                position = adapter.currentPosition,
                            )
                        }
                    } ?: Timber.tag(TAG).w("onMediaItemTransition: metadata not ready; lastSyncedTrackId unchanged")
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error in onMediaItemTransition")
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                try {
                    if (isSyncing || !isHost || !isInRoom) return
                    val adapter = playerAdapter ?: return
                    if (adapter.allowInternalSync) return

                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        val trackId = adapter.currentTrackId
                        Timber.tag(TAG).d("Host sending SEEK to ${newPosition.positionMs}")
                        client.sendPlaybackAction(PlaybackActions.SEEK, trackId = trackId, position = newPosition.positionMs)
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error in onPositionDiscontinuity")
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                try {
                    if (!isInRoom || isSyncing) return
                    val adapter = playerAdapter ?: return
                    if (adapter.allowInternalSync) return
                    if (driftAppliedPlaybackParameters == playbackParameters) return
                    if (abs(playbackParameters.speed - 1.0f) > 0.001f) {
                        if (savedPreRoomSpeed == null) {
                            savedPreRoomSpeed = playbackParameters.speed
                        }
                        Timber.tag(TAG).d("Normalizing playback speed to 1.0x during Listen Together session")
                        adapter.playbackParameters = playbackParameters.withSpeed(1.0f)
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error in onPlaybackParametersChanged")
                }
            }
        }

    /**
     * Set the player connection for playback sync.
     * Should be called when PlayerConnection is available.
     */
    fun setPlayerConnection(connection: PlayerConnection?) {
        val adapter =
            connection?.let {
                PlayerConnectionAdapter(it, artistSeparatorProvider)
            }
        setPlayerAdapter(adapter)
    }

    internal fun setPlayerAdapter(adapter: ListenTogetherPlayerAdapter?) {
        Timber.tag(TAG).d("setPlayerAdapter: ${adapter != null}, isInRoom: $isInRoom")

        try {
            val oldAdapter = playerAdapter
            if (playerListenerRegistered && oldAdapter != null) {
                try {
                    oldAdapter.removeListener(playerListener)
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error removing old player listener")
                }
                playerListenerRegistered = false
            }
            oldAdapter?.shouldBlockPlaybackChanges = null
            oldAdapter?.onRestartSong = null

            cancelDriftCorrection()
            invalidatePendingQueueMutations()
            playerReadinessObserverJob?.cancel()
            playerReadinessObserverJob = null

            playerAdapter = adapter

            adapter?.shouldBlockPlaybackChanges = {
                isInRoom && !isHost
            }

            if (adapter != null && isInRoom) {
                normalizePlaybackSpeedForRoom(adapter)
                if (adapter.isPlayerAvailable) {
                    try {
                        adapter.addListener(playerListener)
                        playerListenerRegistered = true
                        Timber.tag(TAG).d("Added player listener for room sync")
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Failed to add player listener")
                        playerListenerRegistered = false
                    }
                } else if (adapter is PlayerConnectionAdapter) {
                    playerListenerRegistered = false
                    playerReadinessObserverJob =
                        scope.launch(mainDispatcher) {
                            adapter.connection.service.isPlayerReady.collect { ready ->
                                if (!ready) return@collect
                                if (playerAdapter !== adapter || !isInRoom || playerListenerRegistered) {
                                    playerReadinessObserverJob?.cancel()
                                    playerReadinessObserverJob = null
                                    return@collect
                                }
                                if (adapter.isPlayerAvailable) {
                                    try {
                                        adapter.addListener(playerListener)
                                        playerListenerRegistered = true
                                        Timber.tag(TAG).d("Added player listener after player became ready")
                                    } catch (e: Exception) {
                                        Timber.tag(TAG).e(e, "Failed to add player listener after readiness")
                                        playerListenerRegistered = false
                                    } finally {
                                        playerReadinessObserverJob?.cancel()
                                        playerReadinessObserverJob = null
                                    }
                                }
                            }
                        }
                }

                adapter.onRestartSong = {
                    try {
                        if (isHost && !isSyncing) {
                            val trackId = adapter.currentTrackId
                            Timber.tag(TAG).d("Host Restart Song triggered")
                            client.sendPlaybackAction(PlaybackActions.SEEK, trackId = trackId, position = 1L)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onRestartSong")
                    }
                }
            }

            if (adapter != null && isInRoom && isHost) {
                startQueueSyncObservation()
                startHeartbeat()
                startVolumeSyncObservation()
            } else {
                stopQueueSyncObservation()
                stopHeartbeat()
                stopVolumeSyncObservation()
            }

            if (adapter != null && oldAdapter !== adapter && isInRoom && (!isHost || oldAdapter != null)) {
                applyNextHostSnapshot = isHost
                client.requestSync()
            }
            updateGuestMuteState()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in setPlayerAdapter")
        }
    }

    private fun observePreferences() {
        val appContext = context ?: return
        scope.launch {
            appContext.dataStore.data
                .map { it[ListenTogetherSyncVolumeKey] ?: true }
                .distinctUntilChanged()
                .collect { enabled ->
                    syncHostVolumeEnabled.value = enabled
                }
        }
    }

    /**
     * Initialize event collection. Should be called once at app start.
     */
    fun initialize() {
        Timber.tag(TAG).d("Initializing ListenTogetherManager")
        eventCollectorJob?.cancel()
        eventCollectorJob =
            scope.launch {
                client.events.collect { event ->
                    try {
                        handleEvent(event)
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error handling Listen Together event")
                    }
                }
            }

        roleCollectorJob?.cancel()
        roleCollectorJob =
            scope.launch {
                role.collect { newRole ->
                    try {
                        val previousRole = lastRole
                        lastRole = newRole

                        val wasHost = previousRole == RoomRole.HOST
                        if (newRole == RoomRole.HOST && !wasHost) {
                            val adapter = playerAdapter
                            if (adapter != null) {
                                Timber.tag(TAG).d("Role changed to HOST, starting sync services")
                                startQueueSyncObservation()
                                startHeartbeat()
                                startVolumeSyncObservation()
                                if (!playerListenerRegistered) {
                                    try {
                                        adapter.addListener(playerListener)
                                        playerListenerRegistered = true
                                    } catch (e: Exception) {
                                        Timber.tag(TAG).e(e, "Failed to add player listener on role change")
                                    }
                                }
                            }
                        } else if (newRole != RoomRole.HOST && wasHost) {
                            Timber.tag(TAG).d("Role changed from HOST, stopping sync services")
                            stopQueueSyncObservation()
                            stopHeartbeat()
                            stopVolumeSyncObservation()
                        }
                        updateGuestMuteState()
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in role change handler")
                    }
                }
            }
    }

    private fun handleEvent(event: ListenTogetherEvent) {
        when (event) {
            is ListenTogetherEvent.Connected -> {
                Timber.tag(TAG).d("Connected to Listen Together server")
            }

            is ListenTogetherEvent.RoomCreated -> {
                Timber.tag(TAG).d("Room created")
                isLocalHostSession = true
                lastAppliedRevision = 0L
                try {
                    val adapter = playerAdapter
                    if (adapter != null) {
                        normalizePlaybackSpeedForRoom(adapter)
                        if (!playerListenerRegistered) {
                            try {
                                adapter.addListener(playerListener)
                                playerListenerRegistered = true
                                Timber.tag(TAG).d("Added player listener as host")
                            } catch (e: Exception) {
                                Timber.tag(TAG).e(e, "Failed to add player listener on room create")
                            }
                        }
                    }

                    lastSyncedIsPlaying = adapter?.playWhenReady
                    lastSyncedTrackId = adapter?.currentTrackId

                    adapter?.currentMetadata?.let { metadata ->
                        Timber.tag(TAG).d("Room created with existing track: ${metadata.title}")
                        sendTrackChangeInternal(metadata)
                        if (adapter.playWhenReady) {
                            lastSyncedIsPlaying = true
                            Timber.tag(TAG).d("Host already playing on room create, sending PLAY")
                            client.sendPlaybackAction(
                                PlaybackActions.PLAY,
                                trackId = metadata.id,
                                position = adapter.currentPosition,
                            )
                        }
                    }
                    startQueueSyncObservation()
                    startHeartbeat()
                    startVolumeSyncObservation()
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error handling RoomCreated event")
                }
            }

            is ListenTogetherEvent.JoinApproved -> {
                Timber.tag(TAG).d("Join approved for room")
                isLocalHostSession = false
                saveMuteStateOnJoin()
                playerAdapter?.let { adapter ->
                    normalizePlaybackSpeedForRoom(adapter)
                    if (!playerListenerRegistered) {
                        runCatching {
                            adapter.addListener(playerListener)
                            playerListenerRegistered = true
                        }
                    }
                }
                lastAppliedRevision = event.state.revision
                applyPlaybackState(
                    currentTrack = event.state.currentTrack,
                    isPlaying = event.state.isPlaying,
                    position = event.state.position,
                    queue = event.state.queue,
                    effectiveAtServerTime = event.state.lastUpdate,
                )
                applyHostVolumeIfNeeded(event.state.volume)
                updateGuestMuteState()
            }

            is ListenTogetherEvent.PlaybackSync -> {
                Timber.tag(TAG).d("PlaybackSync received: ${event.action.action}")
                val actionType = event.action.action
                val isQueueOp =
                    actionType == PlaybackActions.QUEUE_ADD ||
                        actionType == PlaybackActions.QUEUE_REMOVE ||
                        actionType == PlaybackActions.QUEUE_CLEAR
                if (!isHost || isQueueOp) {
                    handlePlaybackSync(event.action)
                }
            }

            is ListenTogetherEvent.UserJoined -> {
                Timber.tag(TAG).d("[SYNC] Participant joined room")
            }

            is ListenTogetherEvent.BufferWait -> {
                Timber.tag(TAG).d("BufferWait: waiting for ${event.waitingFor.size} users")
            }

            is ListenTogetherEvent.BufferComplete -> {
                Timber.tag(TAG).d("BufferComplete for track: ${event.trackId}")
                if (!isHost && bufferingTrackId == event.trackId) {
                    bufferCompleteReceivedForTrack = event.trackId
                    applyPendingSyncIfReady()
                }
            }

            is ListenTogetherEvent.SyncStateReceived -> {
                Timber.tag(TAG).d(
                    "SyncStateReceived: playing=${event.state.isPlaying}, pos=${event.state.position}, track=${event.state.currentTrack?.id}",
                )
                if (!isHost || applyNextHostSnapshot) {
                    val forceFullState = applyNextHostSnapshot
                    applyNextHostSnapshot = false
                    handleSyncState(event.state, forceFullState)
                }
            }

            is ListenTogetherEvent.Kicked -> {
                Timber.tag(TAG).d("Removed from room: ${event.reason}")
                cleanup()
            }

            is ListenTogetherEvent.SessionExpired -> {
                Timber.tag(TAG).w("Listen Together session expired: ${event.reason}")
                cleanup()
            }

            is ListenTogetherEvent.RoomClosed -> {
                Timber.tag(TAG).w("Listen Together room closed: ${event.reason}")
                cleanup()
            }

            is ListenTogetherEvent.NotConfigured -> {
                Timber.tag(TAG).w("Listen Together server is not configured")
                cleanup()
            }

            is ListenTogetherEvent.Disconnected -> {
                Timber.tag(TAG).d("Disconnected from server")
            }

            is ListenTogetherEvent.Reconnecting -> {
                Timber.tag(TAG).d("Reconnecting: attempt ${event.attempt}/${event.maxAttempts}")
            }

            is ListenTogetherEvent.Reconnected -> {
                Timber.tag(TAG).d("Reconnected to room, isHost=${event.isHost}")
                isLocalHostSession = event.isHost
                try {
                    val adapter = playerAdapter
                    if (adapter != null) {
                        normalizePlaybackSpeedForRoom(adapter)
                        if (!playerListenerRegistered) {
                            try {
                                adapter.addListener(playerListener)
                                playerListenerRegistered = true
                                Timber.tag(TAG).d("Re-added player listener after reconnect")
                            } catch (e: Exception) {
                                Timber.tag(TAG).e(e, "Failed to re-add player listener after reconnect")
                            }
                        }
                    }

                    if (event.isHost) {
                        lastSyncedIsPlaying = adapter?.playWhenReady
                        lastSyncedTrackId = adapter?.currentTrackId

                        val currentMetadata = adapter?.currentMetadata
                        if (currentMetadata != null) {
                            val serverTrackId = event.state.currentTrack?.id
                            if (serverTrackId != currentMetadata.id) {
                                Timber.tag(TAG).d("Reconnected as host, syncing current track")
                                sendTrackChangeInternal(currentMetadata)
                            }
                            if (adapter.playWhenReady) {
                                val pos = adapter.currentPosition
                                val trackId = adapter.currentTrackId
                                Timber.tag(TAG).d("Reconnected host is playing, sending PLAY at $pos")
                                client.sendPlaybackAction(PlaybackActions.PLAY, trackId = trackId, position = pos)
                            }
                        }
                        startQueueSyncObservation()
                        startHeartbeat()
                        startVolumeSyncObservation()
                    } else {
                        Timber.tag(TAG).d("Reconnected as guest, syncing to host state")
                        lastAppliedRevision = event.state.revision
                        applyPlaybackState(
                            currentTrack = event.state.currentTrack,
                            isPlaying = event.state.isPlaying,
                            position = event.state.position,
                            queue = event.state.queue,
                            effectiveAtServerTime = event.state.lastUpdate,
                            bypassBuffer = true,
                        )
                        applyHostVolumeIfNeeded(event.state.volume)
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error handling Reconnected event")
                }
            }

            is ListenTogetherEvent.UserReconnected -> {
                Timber.tag(TAG).d("Participant reconnected")
            }

            is ListenTogetherEvent.UserDisconnected -> {
                Timber.tag(TAG).d("Participant temporarily disconnected")
            }

            is ListenTogetherEvent.HostChanged -> {
                val wasHost = isLocalHostSession
                val nowIsHost = event.newHostId == userId.value
                isLocalHostSession = nowIsHost
                Timber.tag(TAG).d("Host changed: wasHost=$wasHost, nowIsHost=$nowIsHost")

                if (wasHost && !nowIsHost) {
                    Timber.tag(TAG).d("Local user lost host role")
                    stopQueueSyncObservation()
                    stopHeartbeat()
                    stopVolumeSyncObservation()
                    saveMuteStateOnJoin()
                    updateGuestMuteState()
                } else if (!wasHost && nowIsHost) {
                    Timber.tag(TAG).d("Local user gained host role")
                    updateGuestMuteState()

                    val adapter = playerAdapter
                    if (adapter != null && !playerListenerRegistered) {
                        try {
                            adapter.addListener(playerListener)
                            playerListenerRegistered = true
                            Timber.tag(TAG).d("Added player listener as new host")
                        } catch (e: Exception) {
                            Timber.tag(TAG).e(e, "Failed to add player listener on host transfer")
                        }
                    }

                    startQueueSyncObservation()
                    startHeartbeat()
                    startVolumeSyncObservation()

                    lastSyncedIsPlaying = adapter?.playWhenReady
                    lastSyncedTrackId = adapter?.currentTrackId
                    val metadata = adapter?.currentMetadata
                    if (metadata != null) {
                        Timber.tag(TAG).d("New host sending current track: ${metadata.title}")
                        sendTrackChangeInternal(metadata)
                        if (adapter.playWhenReady) {
                            Timber.tag(TAG).d("New host is playing, sending PLAY")
                            client.sendPlaybackAction(
                                PlaybackActions.PLAY,
                                trackId = metadata.id,
                                position = adapter.currentPosition,
                            )
                        }
                    }
                }
            }

            is ListenTogetherEvent.ConnectionError -> {
                Timber.tag(TAG).e("Connection error: ${event.error}")
                cleanup()
            }

            else -> Unit
        }
    }

    private fun cleanup() {
        if (lastRole == RoomRole.GUEST) {
            restoreGuestMuteState()
        }
        cancelDriftCorrection()
        restorePreRoomPlaybackSpeed()
        playerReadinessObserverJob?.cancel()
        playerReadinessObserverJob = null
        if (playerListenerRegistered) {
            playerAdapter?.removeListener(playerListener)
            playerListenerRegistered = false
        }
        stopQueueSyncObservation()
        stopHeartbeat()
        stopVolumeSyncObservation()
        activeSyncJob?.cancel()
        activeSyncJob = null
        lastSyncedIsPlaying = null
        lastSyncedTrackId = null
        bufferingTrackId = null
        pendingSyncState = null
        bufferCompleteReceivedForTrack = null
        isLocalHostSession = false
        lastRole = RoomRole.NONE
        lastSyncActionTime = 0L
        lastAppliedRevision = 0L
        applyNextHostSnapshot = false
        resetSyncSuppression()
        invalidatePendingQueueMutations()
        ++currentTrackGeneration
    }

    private fun updateGuestMuteState() {
        playerAdapter ?: return
        if (!isInRoom || isHost) {
            restoreGuestMuteState()
        }
    }

    private fun saveMuteStateOnJoin() {
        val adapter = playerAdapter ?: return
        if (previousMuteState == null) {
            previousMuteState = adapter.isMutedFlow.value
            Timber.tag(TAG).d("Saved mute state on join: $previousMuteState")
        }
    }

    private fun restoreGuestMuteState() {
        val adapter = playerAdapter ?: return
        val savedState = previousMuteState ?: return

        Timber.tag(TAG).d("Restoring mute state on leave: $savedState")
        adapter.setMuted(savedState)
        previousMuteState = null
    }

    private fun applyHostVolumeIfNeeded(volume: Float?) {
        if (!syncHostVolumeEnabled.value || isHost || !isInRoom) return
        val adapter = playerAdapter ?: return
        val target = volume?.takeIf { !it.isNaN() && !it.isInfinite() }?.coerceIn(0f, 1f) ?: return
        adapter.setPlayerVolume(target)
    }

    private fun cancelDriftCorrection() {
        driftCorrectionGeneration++
        driftCorrectionJob?.cancel()
        driftCorrectionJob = null
        restoreDriftCorrectionSpeed()
    }

    private fun restoreDriftCorrectionSpeed() {
        val adapter = driftCorrectedAdapter
        val parameters = driftBasePlaybackParameters
        val appliedParameters = driftAppliedPlaybackParameters
        if (adapter != null && parameters != null && appliedParameters != null && adapter.playbackParameters == appliedParameters) {
            adapter.playbackParameters = parameters
        }
        driftBasePlaybackParameters = null
        driftAppliedPlaybackParameters = null
        driftCorrectedAdapter = null
    }

    private fun invalidatePendingQueueMutations() {
        queueSyncGeneration++
        queueMutationJob?.cancel()
        queueMutationJob = null
    }

    private fun enqueueQueueMutation(
        generation: Int,
        mutation: suspend () -> Unit,
    ) {
        val previous = queueMutationJob
        queueMutationJob =
            scope.launch(mainDispatcher) {
                previous?.join()
                if (generation != queueSyncGeneration) return@launch
                mutation()
            }
    }

    private fun applyCanonicalUpcomingQueue(
        adapter: ListenTogetherPlayerAdapter,
        queue: List<TrackInfo>,
        queueTitle: String?,
    ) {
        invalidatePendingQueueMutations()
        if (playerAdapter !== adapter) return

        val state = roomState.value
        val currentTrack = state?.currentTrack
        if (currentTrack != null && adapter.currentTrackId != currentTrack.id) {
            applyPlaybackState(
                currentTrack = currentTrack,
                isPlaying = state.isPlaying,
                position = state.position,
                queue = queue,
                queueTitle = queueTitle,
                effectiveAtServerTime = state.lastUpdate,
                bypassBuffer = true,
            )
            return
        }

        val currentIndex = adapter.currentMediaItemIndex
        if (currentIndex < 0) return
        val upcoming =
            currentTrack
                ?.let { canonicalPlaybackQueue(it, queue).drop(1) }
                .orEmpty()

        val suppressionGen = acquireSyncSuppression()
        adapter.allowInternalSync = true
        try {
            adapter.replaceUpcomingMediaItems(currentIndex, upcoming)
            if (queueTitle != null) {
                adapter.queueTitle = queueTitle
            }
        } finally {
            adapter.allowInternalSync = false
            releaseSyncSuppressionLater(suppressionGen)
        }
    }

    private fun startDriftCorrection(
        adapter: ListenTogetherPlayerAdapter,
        trackId: String?,
        position: Long,
        effectiveAtServerTime: Long?,
    ) {
        cancelDriftCorrection()
        if (!adapter.playWhenReady || effectiveAtServerTime == null || client.serverTimeNow() == null) return

        val baseParameters = adapter.playbackParameters
        driftBasePlaybackParameters = baseParameters
        driftCorrectedAdapter = adapter
        val generation = driftCorrectionGeneration
        driftCorrectionJob =
            scope.launch(mainDispatcher) {
                while (
                    generation == driftCorrectionGeneration &&
                    playerAdapter === adapter &&
                    !isHost &&
                    adapter.playWhenReady &&
                    (trackId == null || adapter.currentTrackId == trackId)
                ) {
                    val target = client.positionAtServerTime(position, effectiveAtServerTime, isPlaying = true)
                    val drift = target - adapter.currentPosition
                    val absoluteDrift = abs(drift)
                    if (absoluteDrift <= SOFT_SYNC_THRESHOLD_MS) break
                    if (absoluteDrift >= HARD_SYNC_THRESHOLD_MS) {
                        val suppressionGen = acquireSyncSuppression()
                        adapter.allowInternalSync = true
                        try {
                            adapter.seekTo(target)
                        } finally {
                            adapter.allowInternalSync = false
                            releaseSyncSuppressionLater(suppressionGen)
                        }
                        break
                    }

                    val appliedParameters = driftAppliedPlaybackParameters
                    if (appliedParameters != null && adapter.playbackParameters != appliedParameters) break
                    val multiplier = if (drift > 0L) 1f + DRIFT_CORRECTION_SPEED else 1f - DRIFT_CORRECTION_SPEED
                    val correctedParameters = baseParameters.withSpeed(baseParameters.speed * multiplier)
                    driftAppliedPlaybackParameters = correctedParameters
                    adapter.playbackParameters = correctedParameters
                    delay(DRIFT_CHECK_INTERVAL_MS)
                }

                if (generation == driftCorrectionGeneration) {
                    restoreDriftCorrectionSpeed()
                    driftCorrectionJob = null
                }
            }
    }

    private fun applyPendingSyncIfReady() {
        val pending = pendingSyncState ?: return
        val pendingTrackId = pending.currentTrack?.id ?: bufferingTrackId ?: return
        val completeForTrack = bufferCompleteReceivedForTrack

        if (completeForTrack != pendingTrackId) return

        val adapter = playerAdapter ?: return

        Timber.tag(TAG).d("Applying pending sync: track=$pendingTrackId, pos=${pending.position}, play=${pending.isPlaying}")
        val suppressionGen = acquireSyncSuppression()
        adapter.allowInternalSync = true

        try {
            val targetPos =
                client.positionAtServerTime(
                    pending.position,
                    pending.lastUpdate.takeIf { it > 0L },
                    pending.isPlaying,
                )
            val posDiff = abs(adapter.currentPosition - targetPos)
            val willPlay = pending.isPlaying

            if (posDiff > SOFT_SYNC_THRESHOLD_MS) {
                Timber.tag(TAG).d("Applying pending sync: seeking ${adapter.currentPosition} -> $targetPos")
                adapter.seekTo(targetPos)
            }

            if (willPlay && !adapter.playWhenReady) {
                Timber.tag(TAG).d("Applying pending sync: starting playback")
                adapter.play()
            } else if (!willPlay && adapter.playWhenReady) {
                Timber.tag(TAG).d("Applying pending sync: pausing playback")
                adapter.pause()
            }

            if (willPlay) {
                startDriftCorrection(adapter, pendingTrackId, pending.position, pending.lastUpdate.takeIf { it > 0L })
            } else {
                cancelDriftCorrection()
            }
        } finally {
            adapter.allowInternalSync = false
            releaseSyncSuppressionLater(suppressionGen)
        }

        bufferingTrackId = null
        pendingSyncState = null
        bufferCompleteReceivedForTrack = null
    }

    private fun guestNeedsTrackReconcile(
        actionTrackId: String?,
        localMediaId: String?,
    ): Boolean {
        val expected = actionTrackId?.takeIf { it.isNotEmpty() } ?: return false
        return localMediaId == null || localMediaId != expected
    }

    private fun reconcileGuestToHostTrack(
        expectedTrackId: String,
        wantPlaying: Boolean,
        positionMs: Long,
    ) {
        val snapshot = roomState.value
        val serverTrack = snapshot?.currentTrack
        val queue = snapshot?.queue?.takeIf { it.isNotEmpty() }
        if (serverTrack?.id == expectedTrackId) {
            Timber.tag(TAG).w("Guest: wrong local track — reloading ${serverTrack.title} from room state")
            applyPlaybackState(
                currentTrack = serverTrack,
                isPlaying = wantPlaying,
                position = positionMs,
                queue = queue,
                bypassBuffer = true,
            )
        } else {
            Timber.tag(TAG).w("Guest: track mismatch (expected=$expectedTrackId, room=${serverTrack?.id}) — requesting sync")
            client.requestSync()
        }
    }

    private fun handlePlaybackSync(action: PlaybackActionPayload) {
        if (action.revision > 0L && action.revision < lastAppliedRevision) {
            Timber.tag(TAG).d("Ignoring stale playback revision ${action.revision} < $lastAppliedRevision")
            return
        }
        lastAppliedRevision = maxOf(lastAppliedRevision, action.revision)
        val adapter = playerAdapter
        if (adapter == null) {
            Timber.tag(TAG).w("Cannot sync playback - no player adapter")
            return
        }

        Timber.tag(TAG).d("Handling playback sync: ${action.action}, position: ${action.position}")

        val suppressionGen = acquireSyncSuppression()
        adapter.allowInternalSync = true

        try {
            when (action.action) {
                PlaybackActions.PLAY -> {
                    val basePos = action.position ?: 0L
                    val now = elapsedRealtime()
                    val adjustedPos = client.positionAtServerTime(basePos, action.serverTime, isPlaying = true)

                    val playTarget = action.trackId?.takeIf { it.isNotEmpty() }
                    if (bufferingTrackId != null &&
                        playTarget != null &&
                        playTarget != bufferingTrackId
                    ) {
                        Timber.tag(TAG).w("Guest: PLAY targets $playTarget while buffering $bufferingTrackId — switching")
                        pendingSyncState = null
                        bufferCompleteReceivedForTrack = null
                        bufferingTrackId = null
                        reconcileGuestToHostTrack(playTarget, wantPlaying = true, positionMs = adjustedPos)
                        lastSyncActionTime = now
                        return
                    }

                    if (bufferingTrackId != null) {
                        pendingSyncState =
                            (
                                pendingSyncState ?: SyncStatePayload(
                                    currentTrack = roomState.value?.currentTrack,
                                    isPlaying = true,
                                    position = basePos,
                                    lastUpdate = action.serverTime ?: 0L,
                                    revision = action.revision,
                                )
                            ).copy(
                                isPlaying = true,
                                position = basePos,
                                lastUpdate = action.serverTime ?: 0L,
                                revision = action.revision,
                            )
                        applyPendingSyncIfReady()
                        return
                    }

                    if (guestNeedsTrackReconcile(playTarget, adapter.currentTrackId)) {
                        reconcileGuestToHostTrack(playTarget!!, wantPlaying = true, positionMs = adjustedPos)
                        lastSyncActionTime = now
                        return
                    }

                    val posDiff = abs(adapter.currentPosition - adjustedPos)
                    val alreadyPlaying = adapter.playWhenReady
                    if (alreadyPlaying) {
                        if (posDiff >= HARD_SYNC_THRESHOLD_MS) {
                            Timber.tag(TAG).d("Guest: hard sync ${adapter.currentPosition} -> $adjustedPos (diff ${posDiff}ms)")
                            adapter.seekTo(adjustedPos)
                        }
                    } else {
                        if (posDiff > SOFT_SYNC_THRESHOLD_MS) {
                            adapter.seekTo(adjustedPos)
                        }
                        adapter.play()
                    }
                    if (posDiff > SOFT_SYNC_THRESHOLD_MS && posDiff < HARD_SYNC_THRESHOLD_MS) {
                        startDriftCorrection(adapter, playTarget, basePos, action.serverTime)
                    } else {
                        cancelDriftCorrection()
                    }
                    lastSyncActionTime = now
                }

                PlaybackActions.PAUSE -> {
                    val pos = action.position ?: 0L
                    val now = elapsedRealtime()
                    cancelDriftCorrection()

                    val pauseTarget = action.trackId?.takeIf { it.isNotEmpty() }
                    if (bufferingTrackId != null &&
                        pauseTarget != null &&
                        pauseTarget != bufferingTrackId
                    ) {
                        pendingSyncState = null
                        bufferCompleteReceivedForTrack = null
                        bufferingTrackId = null
                        reconcileGuestToHostTrack(pauseTarget, wantPlaying = false, positionMs = pos)
                        lastSyncActionTime = now
                        return
                    }

                    if (bufferingTrackId != null) {
                        pendingSyncState =
                            (
                                pendingSyncState ?: SyncStatePayload(
                                    currentTrack = roomState.value?.currentTrack,
                                    isPlaying = false,
                                    position = pos,
                                    lastUpdate = action.serverTime ?: 0L,
                                    revision = action.revision,
                                )
                            ).copy(
                                isPlaying = false,
                                position = pos,
                                lastUpdate = action.serverTime ?: 0L,
                                revision = action.revision,
                            )
                        applyPendingSyncIfReady()
                        return
                    }

                    if (guestNeedsTrackReconcile(pauseTarget, adapter.currentTrackId)) {
                        reconcileGuestToHostTrack(pauseTarget!!, wantPlaying = false, positionMs = pos)
                        lastSyncActionTime = now
                        return
                    }

                    val posDiff = abs(adapter.currentPosition - pos)
                    if (adapter.playWhenReady) {
                        Timber.tag(TAG).d("Guest: Pausing playback")
                        adapter.pause()
                    }

                    if (posDiff > SOFT_SYNC_THRESHOLD_MS) {
                        Timber.tag(TAG).d("Guest: PAUSE seeking ${adapter.currentPosition} -> $pos")
                        adapter.seekTo(pos)
                    }
                    lastSyncActionTime = now
                }

                PlaybackActions.SEEK -> {
                    val pos = action.position ?: 0L
                    val now = elapsedRealtime()
                    val playing = roomState.value?.isPlaying == true
                    val adjustedPos = client.positionAtServerTime(pos, action.serverTime, playing)

                    val seekTarget = action.trackId?.takeIf { it.isNotEmpty() }
                    if (bufferingTrackId != null && (seekTarget == null || seekTarget == bufferingTrackId)) {
                        pendingSyncState =
                            (
                                pendingSyncState ?: SyncStatePayload(
                                    currentTrack = roomState.value?.currentTrack,
                                    isPlaying = playing,
                                    position = pos,
                                    lastUpdate = action.serverTime ?: 0L,
                                    revision = action.revision,
                                )
                            ).copy(
                                position = pos,
                                lastUpdate = action.serverTime ?: 0L,
                                revision = action.revision,
                            )
                        return
                    }
                    if (guestNeedsTrackReconcile(seekTarget, adapter.currentTrackId)) {
                        if (seekTarget != null) {
                            reconcileGuestToHostTrack(
                                seekTarget,
                                wantPlaying = adapter.playWhenReady,
                                positionMs = adjustedPos,
                            )
                        } else {
                            client.requestSync()
                        }
                        lastSyncActionTime = now
                        return
                    }

                    cancelDriftCorrection()
                    if (abs(adapter.currentPosition - adjustedPos) > SOFT_SYNC_THRESHOLD_MS) {
                        adapter.seekTo(adjustedPos)
                    }
                    if (playing) {
                        startDriftCorrection(adapter, seekTarget, pos, action.serverTime)
                    }
                    lastSyncActionTime = now
                }

                PlaybackActions.CHANGE_TRACK -> {
                    cancelDriftCorrection()
                    action.trackInfo?.let { track ->
                        Timber.tag(TAG).d("Guest: CHANGE_TRACK to ${track.title}, queue size=${action.queue?.size}")
                        lastSyncActionTime = 0L

                        if (action.revision > 0L || !action.queue.isNullOrEmpty()) {
                            applyPlaybackState(
                                currentTrack = track,
                                isPlaying = false,
                                position = 0,
                                queue = action.queue.orEmpty(),
                                queueTitle = action.queueTitle,
                            )
                        } else {
                            bufferingTrackId = track.id
                            syncToTrack(track, false, 0)
                        }
                    }
                }

                PlaybackActions.SKIP_NEXT -> {
                    Timber.tag(TAG).d("Guest: SKIP_NEXT")
                    adapter.seekToNext()
                }

                PlaybackActions.SKIP_PREV -> {
                    Timber.tag(TAG).d("Guest: SKIP_PREV")
                    adapter.seekToPrevious()
                }

                PlaybackActions.QUEUE_ADD -> {
                    val track = action.trackInfo
                    if (action.revision > 0L) {
                        applyCanonicalUpcomingQueue(adapter, action.queue.orEmpty(), action.queueTitle)
                    } else if (track == null) {
                        Timber.tag(TAG).w("QUEUE_ADD missing trackInfo")
                    } else {
                        Timber.tag(TAG).d("Guest: QUEUE_ADD ${track.title}, insertNext=${action.insertNext == true}")
                        val actionQueueGeneration = queueSyncGeneration
                        enqueueQueueMutation(actionQueueGeneration) {
                            val result = withContext(ioDispatcher) { trackResolver(track.id) }
                            if (queueSyncGeneration != actionQueueGeneration || playerAdapter !== adapter) {
                                return@enqueueQueueMutation
                            }
                            result.onSuccess { list ->
                                val itemMetadata =
                                    list.firstOrNull()?.copy(
                                        suggestedBy = track.suggestedBy,
                                    )
                                if (itemMetadata != null) {
                                    val addSuppression = acquireSyncSuppression()
                                    adapter.allowInternalSync = true
                                    try {
                                        if (action.insertNext == true) {
                                            adapter.playNextTrack(itemMetadata)
                                        } else {
                                            adapter.addTrackToQueue(itemMetadata)
                                        }
                                    } finally {
                                        adapter.allowInternalSync = false
                                        releaseSyncSuppressionLater(addSuppression)
                                    }
                                } else {
                                    Timber.tag(TAG).w("QUEUE_ADD failed to resolve media item for ${track.id}")
                                }
                            }.onFailure {
                                Timber.tag(TAG).e(it, "QUEUE_ADD metadata fetch failed")
                            }
                        }
                    }
                }

                PlaybackActions.QUEUE_REMOVE -> {
                    val removeId = action.trackId
                    if (action.revision > 0L) {
                        applyCanonicalUpcomingQueue(adapter, action.queue.orEmpty(), action.queueTitle)
                    } else if (removeId.isNullOrEmpty()) {
                        Timber.tag(TAG).w("QUEUE_REMOVE missing trackId")
                    } else {
                        val actionQueueGeneration = queueSyncGeneration
                        enqueueQueueMutation(actionQueueGeneration) {
                            if (playerAdapter !== adapter) return@enqueueQueueMutation
                            val total = adapter.mediaItemCount
                            val startIndex = resolveUpcomingQueueStartIndex(adapter.currentMediaItemIndex, total)
                                ?: return@enqueueQueueMutation
                            var removeIndex = -1
                            for (i in startIndex until total) {
                                val id = adapter.getMediaItemTrackIdAt(i)
                                if (id == removeId) {
                                    removeIndex = i
                                    break
                                }
                            }
                            if (isValidQueueIndex(removeIndex, adapter.mediaItemCount)) {
                                Timber.tag(TAG).d("Guest: QUEUE_REMOVE index=$removeIndex")
                                val removeSuppression = acquireSyncSuppression()
                                adapter.allowInternalSync = true
                                try {
                                    adapter.removeMediaItemAt(removeIndex)
                                } finally {
                                    adapter.allowInternalSync = false
                                    releaseSyncSuppressionLater(removeSuppression)
                                }
                            } else {
                                Timber.tag(TAG).w("QUEUE_REMOVE id not found in queue: $removeId")
                            }
                        }
                    }
                }

                PlaybackActions.QUEUE_CLEAR -> {
                    if (action.revision > 0L) {
                        applyCanonicalUpcomingQueue(adapter, action.queue.orEmpty(), action.queueTitle)
                    } else {
                        val actionQueueGeneration = queueSyncGeneration
                        enqueueQueueMutation(actionQueueGeneration) {
                            if (playerAdapter !== adapter) return@enqueueQueueMutation
                            val count = adapter.mediaItemCount
                            val startIndex = resolveUpcomingQueueStartIndex(adapter.currentMediaItemIndex, count)
                                ?: return@enqueueQueueMutation
                            val itemsAfter = count - startIndex
                            if (isValidQueueRemovalRange(startIndex, count, count)) {
                                Timber.tag(TAG).d("Guest: QUEUE_CLEAR removing $itemsAfter items after current")
                                val clearSuppression = acquireSyncSuppression()
                                adapter.allowInternalSync = true
                                try {
                                    adapter.removeMediaItemsRange(startIndex, count)
                                } finally {
                                    adapter.allowInternalSync = false
                                    releaseSyncSuppressionLater(clearSuppression)
                                }
                            }
                        }
                    }
                }

                PlaybackActions.SET_VOLUME -> {
                    applyHostVolumeIfNeeded(action.volume)
                }

                PlaybackActions.SYNC_QUEUE -> {
                    invalidatePendingQueueMutations()
                    val queue = action.queue
                    val queueTitle = action.queueTitle
                    if (queue != null) {
                        Timber.tag(TAG).d("Guest: SYNC_QUEUE size=${queue.size}")
                        if (action.revision > 0L) {
                            applyCanonicalUpcomingQueue(adapter, queue, queueTitle)
                            return
                        }
                        activeSyncJob?.cancel()

                        if (playerAdapter !== adapter) return

                        val currentId = adapter.currentTrackId
                        val newIndex = if (currentId != null) queue.indexOfFirst { it.id == currentId } else -1
                        val currentPos = adapter.currentPosition.coerceAtLeast(0L)
                        val wasPlaying = adapter.playWhenReady

                        if (newIndex != -1) {
                            adapter.setMediaItems(queue, newIndex, currentPos)
                        } else {
                            val hostCurrentId = roomState.value?.currentTrack?.id
                            val hostIdx = if (hostCurrentId != null) queue.indexOfFirst { it.id == hostCurrentId } else -1
                            val hostPos = roomState.value?.position?.coerceAtLeast(0L) ?: 0L
                            if (hostIdx >= 0) {
                                adapter.setMediaItems(queue, hostIdx, hostPos)
                            } else {
                                adapter.setMediaItems(queue, 0, 0L)
                            }
                        }

                        if (wasPlaying && !adapter.playWhenReady) {
                            adapter.play()
                        }

                        runCatching { adapter.queueTitle = queueTitle }
                            .onFailure { Timber.tag(TAG).e(it, "Failed to set queue title during SYNC_QUEUE") }
                    }
                }
            }
        } finally {
            adapter.allowInternalSync = false
            releaseSyncSuppressionLater(suppressionGen)
        }
    }

    private fun handleSyncState(
        state: SyncStatePayload,
        forceFullState: Boolean = false,
    ) {
        if (state.revision > 0L && state.revision < lastAppliedRevision) {
            Timber.tag(TAG).d("Ignoring stale sync revision ${state.revision} < $lastAppliedRevision")
            return
        }
        lastAppliedRevision = maxOf(lastAppliedRevision, state.revision)
        Timber.tag(TAG).d("handleSyncState: playing=${state.isPlaying}, pos=${state.position}, track=${state.currentTrack?.id}")
        if (!forceFullState && state.currentTrack != null && bufferingTrackId == state.currentTrack.id) {
            pendingSyncState = state
            applyPendingSyncIfReady()
            applyHostVolumeIfNeeded(state.volume)
            return
        }
        val localTrackId = playerAdapter?.currentTrackId
        if (!forceFullState && state.currentTrack != null && localTrackId == state.currentTrack.id && bufferingTrackId == null) {
            handlePlaybackSync(
                PlaybackActionPayload(
                    action = if (state.isPlaying) PlaybackActions.PLAY else PlaybackActions.PAUSE,
                    trackId = state.currentTrack.id,
                    position = state.position,
                    serverTime = state.lastUpdate,
                    revision = state.revision,
                ),
            )
            applyHostVolumeIfNeeded(state.volume)
            return
        }
        applyPlaybackState(
            currentTrack = state.currentTrack,
            isPlaying = state.isPlaying,
            position = state.position,
            queue = state.queue,
            effectiveAtServerTime = state.lastUpdate,
            bypassBuffer = true,
        )
        applyHostVolumeIfNeeded(state.volume)
    }

    private fun applyPlaybackState(
        currentTrack: TrackInfo?,
        isPlaying: Boolean,
        position: Long,
        queue: List<TrackInfo>?,
        queueTitle: String? = null,
        effectiveAtServerTime: Long? = null,
        bypassBuffer: Boolean = false,
    ) {
        invalidatePendingQueueMutations()
        val adapter = playerAdapter
        if (adapter == null) {
            Timber.tag(TAG).w("Cannot apply playback state - no player")
            return
        }
        cancelDriftCorrection()
        val initialPosition = client.positionAtServerTime(position, effectiveAtServerTime, isPlaying)

        Timber.tag(TAG).d(
            "Applying playback state: track=${currentTrack?.id}, pos=$position, queue=${queue?.size}, bypassBuffer=$bypassBuffer",
        )

        activeSyncJob?.cancel()

        if (currentTrack == null) {
            Timber.tag(TAG).d("No track in state, pausing")
            val generation = ++currentTrackGeneration
            scope.launch(mainDispatcher) {
                if (currentTrackGeneration != generation) return@launch
                if (playerAdapter !== adapter) return@launch

                val suppressionGen = acquireSyncSuppression()
                adapter.allowInternalSync = true
                try {
                    adapter.shuffleModeEnabled = false
                    if (!queue.isNullOrEmpty()) {
                        adapter.setMediaItems(queue)
                    } else {
                        adapter.clearMediaItems()
                    }
                    adapter.pause()
                    runCatching { adapter.queueTitle = queueTitle }
                } finally {
                    adapter.allowInternalSync = false
                    releaseSyncSuppressionLater(suppressionGen)
                }
            }
            return
        }

        bufferingTrackId = currentTrack.id
        val generation = ++currentTrackGeneration

        scope.launch(mainDispatcher) {
            if (currentTrackGeneration != generation) return@launch
            if (playerAdapter !== adapter) return@launch

            val suppressionGen = acquireSyncSuppression()
            adapter.allowInternalSync = true

            try {
                adapter.shuffleModeEnabled = false
                if (currentTrackGeneration != generation) return@launch

                val canonical = canonicalPlaybackQueue(currentTrack, queue.orEmpty())
                adapter.setMediaItems(canonical, 0, initialPosition)
                adapter.seekTo(initialPosition)

                runCatching { adapter.queueTitle = queueTitle ?: "Listen Together" }

                if (bypassBuffer) {
                    var attempts = 0
                    while (adapter.playbackState != Player.STATE_READY && attempts < 100 && currentTrackGeneration == generation) {
                        delay(50)
                        attempts++
                    }
                    if (currentTrackGeneration != generation || playerAdapter !== adapter) return@launch
                    if (adapter.playbackState == Player.STATE_READY) {
                        val readyPosition = client.positionAtServerTime(position, effectiveAtServerTime, isPlaying)
                        adapter.seekTo(readyPosition)
                        if (isPlaying) {
                            adapter.play()
                            startDriftCorrection(adapter, currentTrack.id, position, effectiveAtServerTime)
                        } else {
                            adapter.pause()
                        }
                    } else {
                        Timber.tag(TAG).w("Player not ready after 5s timeout during bypass sync")
                    }

                    pendingSyncState = null
                    bufferingTrackId = null
                    bufferCompleteReceivedForTrack = null
                } else {
                    adapter.pause()
                    pendingSyncState =
                        SyncStatePayload(
                            currentTrack = currentTrack,
                            isPlaying = isPlaying,
                            position = position,
                            lastUpdate = effectiveAtServerTime ?: 0L,
                        )
                    applyPendingSyncIfReady()
                    client.sendBufferReady(currentTrack.id)
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error applying playback state")
            } finally {
                adapter.allowInternalSync = false
                releaseSyncSuppressionLater(suppressionGen)
            }
        }
    }

    private fun syncToTrack(
        track: TrackInfo,
        shouldPlay: Boolean,
        position: Long,
    ) {
        Timber.tag(TAG).d("syncToTrack: ${track.title}, play: $shouldPlay, pos: $position")

        bufferingTrackId = track.id
        val generation = currentTrackGeneration

        activeSyncJob?.cancel()
        activeSyncJob =
            scope.launch(ioDispatcher) {
                try {
                    if (currentTrackGeneration != generation) return@launch

                    trackResolver(track.id)
                        .onSuccess { resolved ->
                            launch(mainDispatcher) {
                                if (currentTrackGeneration != generation) return@launch
                                val adapter = playerAdapter ?: return@launch

                                val suppressionGen = acquireSyncSuppression()
                                adapter.allowInternalSync = true
                                try {
                                    adapter.playTrackById(
                                        track.id,
                                        resolved.firstOrNull(),
                                    )
                                    runCatching { adapter.queueTitle = "Listen Together" }

                                    var waitCount = 0
                                    while (waitCount < 40 && currentTrackGeneration == generation) {
                                        if (adapter.playbackState == Player.STATE_READY) break
                                        delay(50)
                                        waitCount++
                                    }

                                    if (currentTrackGeneration != generation || playerAdapter !== adapter) return@launch

                                    adapter.pause()
                                    pendingSyncState =
                                        SyncStatePayload(
                                            currentTrack = track,
                                            isPlaying = shouldPlay,
                                            position = position,
                                            lastUpdate = 0L,
                                        )

                                    applyPendingSyncIfReady()
                                    client.sendBufferReady(track.id)
                                } finally {
                                    adapter.allowInternalSync = false
                                    releaseSyncSuppressionLater(suppressionGen)
                                }
                            }
                        }.onFailure { e ->
                            Timber.tag(TAG).e(e, "Failed to load track ${track.id}")
                        }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error syncing to track")
                }
            }
    }

    // Public API

    fun connect() {
        Timber.tag(TAG).d("Connecting to Listen Together server")
        client.connect()
    }

    fun disconnect() {
        Timber.tag(TAG).d("Disconnecting from Listen Together server")
        cleanup()
        client.disconnect()
    }

    fun onAuthenticationExpired(reason: String = "Account signed out") {
        Timber.tag(TAG).w("Authentication invalidated for Listen Together")
        cleanup()
        client.onAuthenticationExpired(reason)
    }

    fun refreshServerConfiguration() {
        client.refreshServerConfiguration()
    }

    fun clearStatusNotice() {
        client.clearStatusNotice()
    }

    fun cancelPendingRoomAction() {
        client.cancelPendingRoomAction()
    }

    fun createRoom(username: String) {
        Timber.tag(TAG).d("Requesting room creation")
        client.createRoom(username)
    }

    fun joinRoom(
        roomCode: String,
        username: String,
    ) {
        Timber.tag(TAG).d("Requesting to join room")
        client.joinRoom(roomCode, username)
    }

    fun leaveRoom() {
        Timber.tag(TAG).d("Leaving Listen Together room")
        cleanup()
        client.leaveRoom()
    }

    fun approveJoin(userId: String) = client.approveJoin(userId)

    fun rejectJoin(
        userId: String,
        reason: String? = null,
    ) = client.rejectJoin(userId, reason)

    fun kickUser(
        userId: String,
        reason: String? = null,
    ) = client.kickUser(userId, reason)

    fun blockUser(username: String) = client.blockUser(username)

    fun unblockUser(username: String) = client.unblockUser(username)

    fun getBlockedUsernames(): Set<String> = blockedUsernames.value

    fun transferHost(newHostId: String) = client.transferHost(newHostId)

    fun sendTrackChange(metadata: MediaMetadata) {
        if (!isHost || isSyncing) return
        sendTrackChangeInternal(metadata)
    }

    private fun sendTrackChangeInternal(metadata: MediaMetadata) {
        if (!isHost) return

        val trackInfo = metadata.toListenTogetherTrackInfo(artistSeparatorProvider())
        Timber.tag(TAG).d("Sending track change: ${trackInfo.title}, duration: ${trackInfo.duration}")

        val currentQueue =
            try {
                playerAdapter?.currentUpcomingTracks()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to get current queue")
                null
            }
        val currentTitle =
            try {
                playerAdapter?.queueTitle
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to get current title")
                null
            }

        client.sendPlaybackAction(
            PlaybackActions.CHANGE_TRACK,
            queueTitle = currentTitle,
            trackInfo = trackInfo,
            queue = currentQueue,
        )
    }

    private fun startQueueSyncObservation() {
        if (queueObserverJob?.isActive == true) return

        Timber.tag(TAG).d("Starting queue sync observation")
        queueObserverJob =
            scope.launch(mainDispatcher) {
                playerAdapter
                    ?.upcomingTracksFlow
                    ?.distinctUntilChanged()
                    ?.collectLatest { tracks ->
                        if (!isHost || !isInRoom || isSyncing) return@collectLatest

                        delay(500)
                        if (!isHost || !isInRoom || isSyncing) return@collectLatest

                        Timber.tag(TAG).d("Sending SYNC_QUEUE with ${tracks.size} items")
                        val queueTitle =
                            try {
                                playerAdapter?.queueTitle
                            } catch (e: Exception) {
                                Timber.tag(TAG).e(e, "Failed to get queue title")
                                null
                            }
                        client.sendPlaybackAction(
                            PlaybackActions.SYNC_QUEUE,
                            queueTitle = queueTitle,
                            queue = tracks,
                        )
                    }
            }
    }

    private fun startVolumeSyncObservation() {
        if (volumeObserverJob?.isActive == true) return

        Timber.tag(TAG).d("Starting volume sync observation")
        volumeObserverJob =
            scope.launch(mainDispatcher) {
                playerAdapter
                    ?.playerVolumeFlow
                    ?.collectLatest { volume ->
                        if (!isHost || !isInRoom || !syncHostVolumeEnabled.value) return@collectLatest

                        val normalized = volume.coerceIn(0f, 1f)
                        val last = lastSyncedVolume
                        if (last != null && abs(last - normalized) < 0.01f) return@collectLatest

                        lastSyncedVolume = normalized
                        client.sendPlaybackAction(PlaybackActions.SET_VOLUME, volume = normalized)
                    }
            }
    }

    private fun stopVolumeSyncObservation() {
        volumeObserverJob?.cancel()
        volumeObserverJob = null
        lastSyncedVolume = null
    }

    private fun stopQueueSyncObservation() {
        queueObserverJob?.cancel()
        queueObserverJob = null
    }

    fun requestSync() {
        if (!isInRoom || isHost) {
            Timber.tag(TAG).d("requestSync: not applicable (isInRoom=$isInRoom, isHost=$isHost)")
            return
        }
        Timber.tag(TAG).d("Requesting sync from server")
        client.requestSync()
    }

    fun clearLogs() = client.clearLogs()

    fun suggestTrack(track: TrackInfo) = client.suggestTrack(track)

    fun approveSuggestion(suggestionId: String) {
        if (!isHost) return
        client.approveSuggestion(suggestionId)
    }

    fun rejectSuggestion(
        suggestionId: String,
        reason: String? = null,
    ) = client.rejectSuggestion(suggestionId, reason)

    fun forceReconnect() {
        Timber.tag(TAG).d("Forcing reconnection")
        client.forceReconnect()
    }

    fun getPersistedRoomCode(): String? = client.getPersistedRoomCode()

    fun getSessionAge(): Long = client.getSessionAge()

    private var heartbeatJob: Job? = null

    private fun startHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob =
            scope.launch(mainDispatcher) {
                while (heartbeatJob?.isActive == true && isInRoom && isHost) {
                    delay(4000L)
                    playerAdapter?.let { adapter ->
                        val sent =
                            runHeartbeatSafely {
                                if (adapter.isPlayerAvailable && adapter.playWhenReady && adapter.playbackState == Player.STATE_READY) {
                                    val pos = adapter.currentPosition.coerceAtLeast(0L)
                                    val beatTrackId = adapter.currentTrackId
                                    Timber.tag(TAG).d("Host heartbeat: sending PLAY at pos $pos")
                                    client.sendPlaybackAction(
                                        PlaybackActions.PLAY,
                                        trackId = beatTrackId,
                                        position = pos,
                                    )
                                }
                            }
                        if (!sent) {
                            Timber.tag(TAG).w("Skipping host heartbeat: player unavailable")
                        }
                    }
                }
            }
        Timber.tag(TAG).d("Host heartbeat started (4s interval)")
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        Timber.tag(TAG).d("Host heartbeat stopped")
    }
}
