/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import android.net.ConnectivityManager
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.metrolist.innertube.strategy.ContentHints
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.constants.SmartPrefetchEnabledKey
import com.metrolist.music.utils.YTPlayerUtils
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Monitors active playback position and pre-fetches/buffers the next song's audio stream
 * in advance to guarantee zero-delay, gapless playback transitions.
 */
@Singleton
class SmartStreamPrefetcher internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val timeProvider: () -> Long,
    private val playbackFetcher: suspend (
        context: Context,
        mediaId: String,
        audioQuality: AudioQuality,
        contentHints: ContentHints,
    ) -> Result<YTPlayerUtils.PlaybackData>,
    private val enabledChecker: suspend (Context) -> Boolean,
    private val qualityReader: suspend (Context) -> AudioQuality,
) {

    @Inject
    constructor() : this(
        ioDispatcher = Dispatchers.IO,
        timeProvider = System::currentTimeMillis,
        playbackFetcher = { context, mediaId, audioQuality, contentHints ->
            val connectivityManager =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (connectivityManager == null) {
                Result.failure(IllegalStateException("ConnectivityManager unavailable"))
            } else {
                YTPlayerUtils.playerResponseForPlayback(
                    videoId = mediaId,
                    audioQuality = audioQuality,
                    connectivityManager = connectivityManager,
                    contentHints = contentHints,
                )
            }
        },
        enabledChecker = { context ->
            context.dataStore.data
                .map { it[SmartPrefetchEnabledKey] ?: true }
                .firstOrNull() ?: true
        },
        qualityReader = { context ->
            val rawQuality = context.dataStore.data
                .map { it[AudioQualityKey] }
                .firstOrNull()
            parseAudioQuality(rawQuality)
        },
    )

    companion object {
        private const val TAG = "SmartStreamPrefetcher"
        internal const val PREFETCH_THRESHOLD_PERCENT = 0.75f
        internal const val PREFETCH_THRESHOLD_REMAINING_MS = 25_000L
        internal const val FAILED_RETRY_COOLDOWN_MS = 15_000L
        private const val LOCAL_MEDIA_PREFIX = "local_audio_"

        internal fun parseAudioQuality(rawQuality: String?): AudioQuality =
            when (rawQuality) {
                "VERY_HIGH" -> AudioQuality.HIGH
                null -> AudioQuality.AUTO
                else -> AudioQuality.entries.find { it.name == rawQuality } ?: AudioQuality.AUTO
            }

        internal fun shouldTriggerPrefetch(
            isPlaying: Boolean,
            durationMs: Long,
            positionMs: Long,
            nextMediaId: String?,
            lastPrefetchedMediaId: String?,
            inFlightMediaId: String?,
            lastFailedAtMs: Long?,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean {
            if (!isPlaying) return false
            if (durationMs <= 0L || positionMs <= 0L) return false
            if (nextMediaId.isNullOrBlank()) return false
            if (nextMediaId.startsWith(LOCAL_MEDIA_PREFIX)) return false
            if (nextMediaId == lastPrefetchedMediaId || nextMediaId == inFlightMediaId) return false
            if (lastFailedAtMs != null && (nowMs - lastFailedAtMs) in 0 until FAILED_RETRY_COOLDOWN_MS) {
                return false
            }

            val progress = positionMs.toFloat() / durationMs.toFloat()
            val remainingMs = durationMs - positionMs
            return progress >= PREFETCH_THRESHOLD_PERCENT || remainingMs <= PREFETCH_THRESHOLD_REMAINING_MS
        }
    }

    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val stateLock = Any()
    private var prefetchJob: Job? = null
    private var lastPrefetchedMediaId: String? = null
    private var inFlightMediaId: String? = null
    private val failedAttempts = ConcurrentHashMap<String, Long>()

    /**
     * Check current playback progress and pre-fetch next item if threshold reached.
     */
    fun checkAndPrefetchNextItem(
        context: Context,
        player: Player?,
        skipIfCached: suspend (String) -> Boolean = { false },
        contentHintsLookup: suspend (String) -> ContentHints = { ContentHints() },
        onBeforeFetch: (String) -> Long = { 0L },
        onPrefetchResolved: suspend (String, YTPlayerUtils.PlaybackData, Long) -> Unit = { _, _, _ -> },
    ) {
        if (player == null || !player.isPlaying) return

        val duration = player.duration
        val position = player.currentPosition
        if (duration == C.TIME_UNSET || duration <= 0L || position <= 0L) return

        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET || nextIndex < 0 || nextIndex >= player.mediaItemCount) return

        val nextMediaItem = player.getMediaItemAt(nextIndex)
        val nextMediaId = nextMediaItem.mediaId
        val nowMs = timeProvider()

        val shouldTrigger = synchronized(stateLock) {
            shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = duration,
                positionMs = position,
                nextMediaId = nextMediaId,
                lastPrefetchedMediaId = lastPrefetchedMediaId,
                inFlightMediaId = inFlightMediaId,
                lastFailedAtMs = failedAttempts[nextMediaId],
                nowMs = nowMs,
            )
        }

        if (shouldTrigger) {
            triggerPrefetch(
                context = context,
                nextMediaItem = nextMediaItem,
                skipIfCached = skipIfCached,
                contentHintsLookup = contentHintsLookup,
                onBeforeFetch = onBeforeFetch,
                onPrefetchResolved = onPrefetchResolved,
            )
        }
    }

    private fun triggerPrefetch(
        context: Context,
        nextMediaItem: MediaItem,
        skipIfCached: suspend (String) -> Boolean,
        contentHintsLookup: suspend (String) -> ContentHints,
        onBeforeFetch: (String) -> Long,
        onPrefetchResolved: suspend (String, YTPlayerUtils.PlaybackData, Long) -> Unit,
    ) {
        val mediaId = nextMediaItem.mediaId
        synchronized(stateLock) {
            if (inFlightMediaId == mediaId || lastPrefetchedMediaId == mediaId) return
            inFlightMediaId = mediaId
            prefetchJob?.cancel()
            prefetchJob = scope.launch {
                try {
                    if (!enabledChecker(context)) {
                        return@launch
                    }

                    if (skipIfCached(mediaId)) {
                        synchronized(stateLock) {
                            lastPrefetchedMediaId = mediaId
                        }
                        Timber.tag(TAG).d("Next track already cached, skipping network pre-fetch: %s", mediaId)
                        return@launch
                    }

                    val audioQuality = qualityReader(context)
                    val contentHints = runCatching { contentHintsLookup(mediaId) }.getOrDefault(ContentHints())
                    val expectedGeneration = onBeforeFetch(mediaId)

                    Timber.tag(TAG).d("Pre-fetching stream for next track in queue: %s", mediaId)

                    val playResult = playbackFetcher(context, mediaId, audioQuality, contentHints)

                    playResult.onSuccess { playbackData ->
                        failedAttempts.remove(mediaId)
                        synchronized(stateLock) {
                            lastPrefetchedMediaId = mediaId
                        }
                        onPrefetchResolved(mediaId, playbackData, expectedGeneration)
                        Timber.tag(TAG).i("Successfully pre-fetched next track stream URL: %s", mediaId)
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        failedAttempts[mediaId] = timeProvider()
                        Timber.tag(TAG).w(error, "Failed to pre-fetch stream for next track: %s", mediaId)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    failedAttempts[mediaId] = timeProvider()
                    Timber.tag(TAG).w(t, "Unexpected error while pre-fetching track: %s", mediaId)
                } finally {
                    synchronized(stateLock) {
                        if (inFlightMediaId == mediaId) {
                            inFlightMediaId = null
                        }
                    }
                }
            }
        }
    }

    fun invalidate(mediaId: String) {
        failedAttempts.remove(mediaId)
        synchronized(stateLock) {
            if (lastPrefetchedMediaId == mediaId) {
                lastPrefetchedMediaId = null
            }
            if (inFlightMediaId == mediaId) {
                prefetchJob?.cancel()
                prefetchJob = null
                inFlightMediaId = null
            }
        }
    }

    fun reset() {
        failedAttempts.clear()
        synchronized(stateLock) {
            prefetchJob?.cancel()
            prefetchJob = null
            lastPrefetchedMediaId = null
            inFlightMediaId = null
        }
    }
}
