/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.lastfm.LastFM
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.IOException
import java.util.LinkedHashMap
import kotlin.math.min

class ScrobbleManager(
    private val scope: CoroutineScope,
    var minSongDuration: Int = 30,
    var scrobbleDelayPercent: Float = 0.5f,
    var scrobbleDelaySeconds: Int = 50,
    private val isOnline: () -> Boolean = { true },
    private val nowMillisProvider: () -> Long = { System.currentTimeMillis() },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val onInvalidSession: () -> Unit = {},
    private val scrobbleSender: suspend (PendingScrobble) -> Result<Unit> = { entry ->
        if (!LastFM.isInitialized() || LastFM.sessionKey.isNullOrBlank()) {
            Result.failure(LastFM.LastFmException(9, "Last.fm session is not configured"))
        } else {
            LastFM.scrobble(
                artist = entry.artist,
                track = entry.track,
                timestamp = entry.timestamp,
                album = entry.album,
                duration = entry.durationSec.takeIf { it > 0 },
            ).map { }
        }
    },
    private val nowPlayingSender: suspend (NowPlayingPayload) -> Result<Unit> = { entry ->
        if (!LastFM.isInitialized() || LastFM.sessionKey.isNullOrBlank()) {
            Result.failure(LastFM.LastFmException(9, "Last.fm session is not configured"))
        } else {
            LastFM.updateNowPlaying(
                artist = entry.artist,
                track = entry.track,
                album = entry.album,
                duration = entry.durationSec.takeIf { it > 0 },
            ).map { }
        }
    },
) {
    data class PendingScrobble(
        val artist: String,
        val track: String,
        val timestamp: Long,
        val album: String? = null,
        val durationSec: Int = 0,
        val attempts: Int = 0,
    ) {
        val dedupeKey: String
            get() = "$artist|$track|$timestamp"
    }

    data class NowPlayingPayload(
        val artist: String,
        val track: String,
        val album: String? = null,
        val durationSec: Int = 0,
    )

    private var scrobbleJob: Job? = null
    private var flushJob: Job? = null
    private var scrobbleRemainingMillis: Long = 0L
    private var scrobbleTimerStartedAt: Long = 0L
    private var songStartedAt: Long = 0L
    private var songStarted = false
    private var currentTrackId: String? = null
    private var hasScrobbledCurrentTrack = false

    private val queueMutex = Mutex()
    private val pendingQueue = LinkedHashMap<String, PendingScrobble>()

    @Volatile
    var useNowPlaying = true

    @Volatile
    var pauseListenHistory = false
        set(value) {
            field = value
            if (value) {
                stopScrobbleTimer()
                songStarted = false
                currentTrackId = null
                hasScrobbledCurrentTrack = false
            }
        }

    fun destroy() {
        scrobbleJob?.cancel()
        scrobbleJob = null
        flushJob?.cancel()
        flushJob = null
        scrobbleRemainingMillis = 0L
        scrobbleTimerStartedAt = 0L
        songStartedAt = 0L
        songStarted = false
        currentTrackId = null
        hasScrobbledCurrentTrack = false
    }

    fun pendingCount(): Int = pendingQueue.size

    fun onSongStart(metadata: MediaMetadata?, duration: Long? = null) {
        if (metadata == null || pauseListenHistory) return
        val resolvedDurationSec = resolveDurationSeconds(metadata, duration)
        if (songStarted && currentTrackId == metadata.id && songStartedAt > 0L) {
            if (!hasScrobbledCurrentTrack && scrobbleJob?.isActive != true && scrobbleRemainingMillis > 0L) {
                resumeScrobbleTimer(metadata, resolvedDurationSec)
            }
            return
        }

        songStartedAt = nowMillisProvider() / 1000L
        songStarted = true
        currentTrackId = metadata.id
        hasScrobbledCurrentTrack = false

        startScrobbleTimer(metadata, resolvedDurationSec)
        if (useNowPlaying) {
            updateNowPlaying(metadata, resolvedDurationSec)
        }
        if (isOnline()) {
            flushPendingScrobbles()
        }
    }

    fun onSongResume(metadata: MediaMetadata) {
        if (pauseListenHistory) return
        if (!songStarted || currentTrackId != metadata.id) {
            onSongStart(metadata)
            return
        }
        if (!hasScrobbledCurrentTrack) {
            resumeScrobbleTimer(metadata, resolveDurationSeconds(metadata, null))
        }
    }

    fun onSongPause() {
        pauseScrobbleTimer()
    }

    fun onSongStop() {
        stopScrobbleTimer()
        songStarted = false
        currentTrackId = null
        hasScrobbledCurrentTrack = false
    }

    fun onPlayerStateChanged(isPlaying: Boolean, metadata: MediaMetadata?, duration: Long? = null) {
        if (metadata == null || pauseListenHistory) return
        if (isPlaying) {
            if (!songStarted || currentTrackId != metadata.id) {
                onSongStart(metadata, duration)
            } else {
                onSongResume(metadata)
            }
        } else {
            onSongPause()
        }
    }

    fun flushPendingScrobbles() {
        if (pauseListenHistory || !isOnline()) return
        if (flushJob?.isActive == true) return
        flushJob = scope.launch {
            flushPendingScrobblesSuspend()
        }
    }

    internal suspend fun flushPendingScrobblesSuspend() {
        if (pauseListenHistory || !isOnline()) return
        val snapshot = queueMutex.withLock {
            pendingQueue.values.toList()
        }
        if (snapshot.isEmpty()) return

        for (entry in snapshot) {
            if (!isOnline() || pauseListenHistory) break
            val result = try {
                scrobbleSender(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            if (result.isSuccess) {
                queueMutex.withLock {
                    pendingQueue.remove(entry.dedupeKey)
                }
                continue
            }

            val error = result.exceptionOrNull()
            if (error is LastFM.LastFmException && error.isInvalidSession) {
                Timber.tag(TAG).w("Last.fm session invalidated during flush (code=%d)", error.code)
                LastFM.sessionKey = null
                onInvalidSession()
                break
            }

            if (isRetryableError(error)) {
                val nextAttempt = entry.attempts + 1
                queueMutex.withLock {
                    if (nextAttempt >= MAX_RETRY_ATTEMPTS) {
                        pendingQueue.remove(entry.dedupeKey)
                    } else {
                        pendingQueue[entry.dedupeKey] = entry.copy(attempts = nextAttempt)
                    }
                }
                if (error is LastFM.LastFmException && error.isRateLimited) {
                    Timber.tag(TAG).w("Last.fm rate limited while flushing queue; pausing retry")
                    break
                }
            } else {
                Timber.tag(TAG).w(error, "Dropping non-retryable queued scrobble")
                queueMutex.withLock {
                    pendingQueue.remove(entry.dedupeKey)
                }
            }
        }
    }

    private fun resolveDurationSeconds(metadata: MediaMetadata, durationMs: Long?): Int {
        val playerDurationSec = durationMs
            ?.takeIf { it > 0L && it < Long.MAX_VALUE / 2L }
            ?.div(1000L)
            ?.toInt()
        return playerDurationSec?.takeIf { it > 0 } ?: metadata.duration
    }

    private fun startScrobbleTimer(metadata: MediaMetadata, durationSec: Int) {
        scrobbleJob?.cancel()
        if (durationSec <= 0 || durationSec <= minSongDuration) {
            scrobbleRemainingMillis = 0L
            return
        }

        val threshold = (durationSec * 1000L * scrobbleDelayPercent).toLong()
        scrobbleRemainingMillis = min(threshold, scrobbleDelaySeconds * 1000L)

        if (scrobbleRemainingMillis <= 0L) {
            scrobbleSong(metadata, durationSec)
            return
        }
        scrobbleTimerStartedAt = nowMillisProvider()
        val trackIdSnapshot = metadata.id
        scrobbleJob = scope.launch {
            try {
                delayFn(scrobbleRemainingMillis)
                if (!pauseListenHistory && songStarted && currentTrackId == trackIdSnapshot) {
                    scrobbleRemainingMillis = 0L
                    scrobbleSongInternal(metadata, durationSec)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Scrobble timer failed")
            } finally {
                scrobbleJob = null
            }
        }
    }

    private fun pauseScrobbleTimer() {
        scrobbleJob?.cancel()
        scrobbleJob = null
        if (scrobbleTimerStartedAt != 0L) {
            val elapsed = (nowMillisProvider() - scrobbleTimerStartedAt).coerceAtLeast(0L)
            scrobbleRemainingMillis = (scrobbleRemainingMillis - elapsed).coerceAtLeast(0L)
            scrobbleTimerStartedAt = 0L
        }
    }

    private fun resumeScrobbleTimer(metadata: MediaMetadata, durationSec: Int) {
        if (hasScrobbledCurrentTrack || pauseListenHistory) return
        if (scrobbleRemainingMillis <= 0L) return
        scrobbleJob?.cancel()
        scrobbleTimerStartedAt = nowMillisProvider()
        val trackIdSnapshot = metadata.id
        scrobbleJob = scope.launch {
            try {
                delayFn(scrobbleRemainingMillis)
                if (!pauseListenHistory && songStarted && currentTrackId == trackIdSnapshot) {
                    scrobbleRemainingMillis = 0L
                    scrobbleSongInternal(metadata, durationSec)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Scrobble resume timer failed")
            } finally {
                scrobbleJob = null
            }
        }
    }

    private fun stopScrobbleTimer() {
        scrobbleJob?.cancel()
        scrobbleJob = null
        scrobbleRemainingMillis = 0L
        scrobbleTimerStartedAt = 0L
    }

    private fun scrobbleSong(metadata: MediaMetadata, durationSec: Int) {
        scope.launch {
            scrobbleSongInternal(metadata, durationSec)
        }
    }

    private suspend fun scrobbleSongInternal(metadata: MediaMetadata, durationSec: Int) {
        if (pauseListenHistory || hasScrobbledCurrentTrack) return
        val artist = metadata.artists.joinToString { it.name }.trim()
        val track = metadata.title.trim()
        if (artist.isEmpty() || track.isEmpty()) return

        hasScrobbledCurrentTrack = true
        val payload = PendingScrobble(
            artist = artist,
            track = track,
            timestamp = songStartedAt,
            album = metadata.album?.title,
            durationSec = durationSec,
        )

        if (!isOnline()) {
            enqueuePending(payload)
            return
        }

        val result = try {
            scrobbleSender(payload)
        } catch (e: CancellationException) {
            hasScrobbledCurrentTrack = false
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

        result.onFailure { error ->
            if (error is LastFM.LastFmException && error.isInvalidSession) {
                Timber.tag(TAG).w("Last.fm session invalid (code=%d), clearing session", error.code)
                LastFM.sessionKey = null
                onInvalidSession()
            } else if (isRetryableError(error)) {
                Timber.tag(TAG).w(error, "Scrobble failed transiently; queueing for retry")
                enqueuePending(payload)
            } else {
                Timber.tag(TAG).w(error, "Scrobble rejected permanently")
            }
        }
    }

    private suspend fun enqueuePending(payload: PendingScrobble) {
        queueMutex.withLock {
            if (payload.dedupeKey in pendingQueue) return@withLock
            while (pendingQueue.size >= MAX_PENDING_SCROBBLES) {
                val oldestKey = pendingQueue.keys.firstOrNull() ?: break
                pendingQueue.remove(oldestKey)
            }
            pendingQueue[payload.dedupeKey] = payload
        }
    }

    private fun updateNowPlaying(metadata: MediaMetadata, durationSec: Int) {
        if (pauseListenHistory || !isOnline()) return
        val artist = metadata.artists.joinToString { it.name }.trim()
        val track = metadata.title.trim()
        if (artist.isEmpty() || track.isEmpty()) return

        val payload = NowPlayingPayload(
            artist = artist,
            track = track,
            album = metadata.album?.title,
            durationSec = durationSec,
        )
        scope.launch {
            val result = try {
                nowPlayingSender(payload)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            result.onFailure { error ->
                if (error is LastFM.LastFmException && error.isInvalidSession) {
                    Timber.tag(TAG).w("Last.fm session invalid during nowPlaying (code=%d)", error.code)
                    LastFM.sessionKey = null
                    onInvalidSession()
                } else {
                    Timber.tag(TAG).w(error, "Failed to update now playing")
                }
            }
        }
    }

    private fun isRetryableError(error: Throwable?): Boolean =
        when (error) {
            null -> false
            is LastFM.LastFmException -> error.isTransient
            is IOException -> true
            else -> false
        }

    companion object {
        private const val TAG = "ScrobbleManager"
        private const val MAX_PENDING_SCROBBLES = 50
        private const val MAX_RETRY_ATTEMPTS = 5
    }
}
