/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.stats

import android.content.Context
import android.database.SQLException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.metrolist.innertube.YouTube
import com.metrolist.music.constants.HistoryDuration
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Event
import com.metrolist.music.utils.YTPlayerUtils
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks user listening duration and song play events to power user statistics and analytics.
 *
 * Acts as the single recording path for local listen history and remote YouTube playback
 * registration, enforcing [PauseListenHistoryKey] privacy and per-session deduplication.
 */
@Singleton
class UserMusicStatsManager internal constructor(
    private val database: MusicDatabase,
    private val dataStore: DataStore<Preferences>,
    private val remotePlaybackRegistrar: RemotePlaybackRegistrar,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeProvider: () -> LocalDateTime = { LocalDateTime.now() },
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        database: MusicDatabase,
    ) : this(
        database = database,
        dataStore = context.dataStore,
        remotePlaybackRegistrar = defaultRemotePlaybackRegistrar(),
    )

    data class PlaybackSessionKey(
        val songId: String,
        val sessionStartRealtimeMs: Long,
        val windowIndex: Int,
        val windowSequenceNumber: Long?,
    )

    enum class PlaybackRecordOutcome {
        RECORDED,
        PAUSED,
        BELOW_THRESHOLD,
        DUPLICATE_SESSION,
        IGNORED_INVALID,
    }

    fun interface RemotePlaybackRegistrar {
        suspend fun registerPlayback(songId: String, cachedPlaybackUrl: String?): Result<Unit>
    }

    companion object {
        private const val TAG = "UserMusicStatsManager"
        private const val DEFAULT_HISTORY_DURATION_SECONDS = 30f
        private const val MIN_MANUAL_PLAY_EVENT_SECONDS = 5L
        private const val LOCAL_AUDIO_PREFIX = "local_audio_"
        private const val MAX_TRACKED_SESSIONS = 512

        private fun defaultRemotePlaybackRegistrar(): RemotePlaybackRegistrar =
            RemotePlaybackRegistrar { songId, cachedPlaybackUrl ->
                val playbackUrl =
                    cachedPlaybackUrl
                        ?: YTPlayerUtils
                            .playerResponseForMetadata(songId, null)
                            .getOrNull()
                            ?.playbackTracking
                            ?.videostatsPlaybackUrl
                            ?.baseUrl
                if (playbackUrl == null) {
                    Timber.tag(TAG).w(
                        "No playback tracking URL available for %s, skipping YouTube history registration",
                        songId,
                    )
                    Result.success(Unit)
                } else {
                    YouTube
                        .registerPlayback(null, playbackUrl)
                        .onFailure { reportException(it) }
                        .map { }
                }
            }
    }

    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val sessionLock = Any()
    private val processedSessions = LinkedHashSet<PlaybackSessionKey>()

    /**
     * Observes a media item transition without recording a synthetic play event.
     *
     * Actual listening duration is recorded once per qualifying session via [onPlaybackStatsReady].
     */
    fun onTrackTransition(
        previousSongId: String?,
        nextSongId: String?,
        reason: Int,
    ) {
        Timber.tag(TAG).v(
            "Track transition observed: previous=%s next=%s reason=%d",
            previousSongId,
            nextSongId,
            reason,
        )
    }

    /**
     * Records a completed playback session once when it satisfies the minimum duration threshold
     * and [PauseListenHistoryKey] is disabled.
     */
    fun onPlaybackStatsReady(
        sessionKey: PlaybackSessionKey,
        totalPlayTimeMs: Long,
        cachedPlaybackUrl: String? = null,
    ): Job? {
        if (sessionKey.songId.isBlank() || totalPlayTimeMs <= 0L) return null
        if (!claimSession(sessionKey)) {
            Timber.tag(TAG).d("Ignoring duplicate playback stats callback for %s", sessionKey.songId)
            return null
        }

        return scope.launch {
            recordClaimedPlaybackStats(
                sessionKey = sessionKey,
                totalPlayTimeMs = totalPlayTimeMs,
                cachedPlaybackUrl = cachedPlaybackUrl,
            )
        }
    }

    internal suspend fun processPlaybackStats(
        sessionKey: PlaybackSessionKey,
        totalPlayTimeMs: Long,
        cachedPlaybackUrl: String? = null,
    ): PlaybackRecordOutcome {
        if (sessionKey.songId.isBlank() || totalPlayTimeMs <= 0L) {
            return PlaybackRecordOutcome.IGNORED_INVALID
        }
        if (!claimSession(sessionKey)) {
            Timber.tag(TAG).d("Ignoring duplicate playback stats callback for %s", sessionKey.songId)
            return PlaybackRecordOutcome.DUPLICATE_SESSION
        }
        return recordClaimedPlaybackStats(
            sessionKey = sessionKey,
            totalPlayTimeMs = totalPlayTimeMs,
            cachedPlaybackUrl = cachedPlaybackUrl,
        )
    }

    /**
     * Record a play event with listen time in seconds, respecting [PauseListenHistoryKey].
     */
    fun recordPlayEvent(songId: String, durationSeconds: Long) {
        if (songId.isBlank() || durationSeconds < MIN_MANUAL_PLAY_EVENT_SECONDS) return

        scope.launch {
            recordPlayEventSuspending(songId, durationSeconds)
        }
    }

    internal suspend fun recordPlayEventSuspending(
        songId: String,
        durationSeconds: Long,
    ): Boolean {
        if (songId.isBlank() || durationSeconds < MIN_MANUAL_PLAY_EVENT_SECONDS) return false

        return withContext(ioDispatcher) {
            if (isListenHistoryPaused()) {
                Timber.tag(TAG).d("Listen history is paused; skipping play event for %s", songId)
                return@withContext false
            }

            try {
                database.insert(
                    Event(
                        songId = songId,
                        timestamp = timeProvider(),
                        playTime = durationSeconds * 1000L,
                    ),
                )
                Timber.tag(TAG).d("Recorded listening event for song %s: %ds", songId, durationSeconds)
                true
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Failed to record listening event for song %s", songId)
                false
            }
        }
    }

    private suspend fun recordClaimedPlaybackStats(
        sessionKey: PlaybackSessionKey,
        totalPlayTimeMs: Long,
        cachedPlaybackUrl: String?,
    ): PlaybackRecordOutcome =
        withContext(ioDispatcher) {
            val prefs =
                runCatching { dataStore.data.first() }
                    .onFailure { Timber.tag(TAG).w(it, "Failed to read DataStore preferences for history check") }
                    .getOrNull()
                    ?: return@withContext PlaybackRecordOutcome.PAUSED

            val historyDurationMs =
                ((prefs[HistoryDuration] ?: DEFAULT_HISTORY_DURATION_SECONDS) * 1000f)
                    .toLong()
                    .coerceAtLeast(0L)

            if (totalPlayTimeMs < historyDurationMs) {
                return@withContext PlaybackRecordOutcome.BELOW_THRESHOLD
            }

            if (prefs[PauseListenHistoryKey] == true) {
                Timber.tag(TAG).d(
                    "Listen history paused; skipping local event and remote registration for %s",
                    sessionKey.songId,
                )
                return@withContext PlaybackRecordOutcome.PAUSED
            }

            try {
                database.incrementTotalPlayTime(sessionKey.songId, totalPlayTimeMs)
                try {
                    database.insert(
                        Event(
                            songId = sessionKey.songId,
                            timestamp = timeProvider(),
                            playTime = totalPlayTimeMs,
                        ),
                    )
                } catch (_: SQLException) {
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Failed to persist local playback stats for %s", sessionKey.songId)
            }

            if (!isListenHistoryPaused() && !sessionKey.songId.startsWith(LOCAL_AUDIO_PREFIX)) {
                runCatching {
                    remotePlaybackRegistrar.registerPlayback(sessionKey.songId, cachedPlaybackUrl)
                }.onFailure {
                    Timber.tag(TAG).w(it, "Remote playback registration failed for %s", sessionKey.songId)
                }
            }

            PlaybackRecordOutcome.RECORDED
        }

    private suspend fun isListenHistoryPaused(): Boolean =
        runCatching { dataStore.data.first()[PauseListenHistoryKey] ?: false }
            .onFailure { Timber.tag(TAG).w(it, "Failed to read PauseListenHistoryKey; failing closed") }
            .getOrDefault(true)

    private fun claimSession(sessionKey: PlaybackSessionKey): Boolean {
        synchronized(sessionLock) {
            if (!processedSessions.add(sessionKey)) {
                return false
            }
            if (processedSessions.size > MAX_TRACKED_SESSIONS) {
                val eldest = processedSessions.firstOrNull()
                if (eldest != null) {
                    processedSessions.remove(eldest)
                }
            }
            return true
        }
    }
}
