/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages smart sleep timer countdown, track-end sleep triggers, and smooth volume fade-outs.
 */
@Singleton
class SleepTimerManager @Inject constructor() {

    companion object {
        private const val TAG = "SleepTimerManager"
        private const val FADE_OUT_DURATION_MS = 4000L
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var timerJob: Job? = null

    private val _remainingTimeMillis = MutableStateFlow<Long?>(null)
    val remainingTimeMillis: StateFlow<Long?> = _remainingTimeMillis.asStateFlow()

    private val _finishCurrentSongFirst = MutableStateFlow(false)
    val finishCurrentSongFirst: StateFlow<Boolean> = _finishCurrentSongFirst.asStateFlow()

    private var isTimerExpiredWaitingSongEnd = false

    /**
     * Start sleep timer with specified duration in minutes.
     *
     * @param durationMinutes Duration in minutes (e.g. 15, 30, 45, 60). Pass 0 for "End of current song".
     * @param finishSongFirst If true, waits until active song finishes before pausing.
     * @param player Active ExoPlayer instance for volume control / pausing.
     */
    fun startTimer(
        durationMinutes: Int,
        finishSongFirst: Boolean,
        player: Player?
    ) {
        cancelTimer()
        _finishCurrentSongFirst.value = finishSongFirst
        isTimerExpiredWaitingSongEnd = false

        if (durationMinutes <= 0) {
            // "End of current track" mode
            _finishCurrentSongFirst.value = true
            isTimerExpiredWaitingSongEnd = true
            _remainingTimeMillis.value = 0L
            Timber.tag(TAG).d("Sleep timer set to pause at end of current song")
            return
        }

        val totalMillis = durationMinutes * 60 * 1000L
        _remainingTimeMillis.value = totalMillis
        Timber.tag(TAG).d("Starting sleep timer for %d minutes (%d ms)", durationMinutes, totalMillis)

        timerJob = scope.launch {
            val startTime = System.currentTimeMillis()
            while (isActive) {
                val elapsed = System.currentTimeMillis() - startTime
                val remaining = totalMillis - elapsed

                if (remaining <= 0) {
                    _remainingTimeMillis.value = 0L
                    handleTimerExpiration(player)
                    break
                }

                _remainingTimeMillis.value = remaining
                delay(1000L)
            }
        }
    }

    /**
     * Cancel active sleep timer and restore player volume.
     */
    fun cancelTimer(player: Player? = null) {
        timerJob?.cancel()
        timerJob = null
        _remainingTimeMillis.value = null
        _finishCurrentSongFirst.value = false
        isTimerExpiredWaitingSongEnd = false
        player?.volume = 1.0f
        Timber.tag(TAG).d("Sleep timer cancelled")
    }

    /**
     * Called by MusicService on track end / media item transition.
     */
    fun onTrackEnded(player: Player?) {
        if (isTimerExpiredWaitingSongEnd || (_remainingTimeMillis.value == 0L && _finishCurrentSongFirst.value)) {
            Timber.tag(TAG).d("Current track ended while sleep timer pending; pausing playback")
            executePause(player)
        }
    }

    private fun handleTimerExpiration(player: Player?) {
        if (_finishCurrentSongFirst.value) {
            Timber.tag(TAG).d("Sleep timer countdown reached 0; waiting for current track to end")
            isTimerExpiredWaitingSongEnd = true
        } else {
            Timber.tag(TAG).d("Sleep timer expired; fading out volume and pausing")
            fadeOutAndPause(player)
        }
    }

    private fun fadeOutAndPause(player: Player?) {
        if (player == null || !player.isPlaying) {
            executePause(player)
            return
        }

        scope.launch {
            val initialVolume = player.volume
            val steps = 20
            val stepDelay = FADE_OUT_DURATION_MS / steps

            for (i in steps downTo 0) {
                if (!isActive) break
                val factor = i.toFloat() / steps
                player.volume = initialVolume * factor
                delay(stepDelay)
            }

            executePause(player)
            player.volume = initialVolume
        }
    }

    private fun executePause(player: Player?) {
        player?.pause()
        cancelTimer(player)
    }
}
