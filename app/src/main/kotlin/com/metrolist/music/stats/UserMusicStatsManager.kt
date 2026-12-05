/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.stats

import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Event
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks user listening duration and song play events to power user statistics and analytics.
 */
@Singleton
class UserMusicStatsManager @Inject constructor(
    private val database: MusicDatabase
) {

    companion object {
        private const val TAG = "UserMusicStatsManager"
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * Record a play event with listen time in seconds.
     */
    fun recordPlayEvent(songId: String, durationSeconds: Long) {
        if (songId.isBlank() || durationSeconds < 5) return

        scope.launch {
            try {
                database.query {
                    insert(
                        Event(
                            songId = songId,
                            timestamp = LocalDateTime.now(),
                            playTime = durationSeconds * 1000L
                        )
                    )
                }
                Timber.tag(TAG).d("Recorded listening event for song %s: %ds", songId, durationSeconds)
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Failed to record listening event for song %s", songId)
            }
        }
    }
}
