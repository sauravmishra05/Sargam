/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

/**
 * Pure state machine tracking audio focus ownership and automatic resume intent.
 *
 * Extracted from [MusicService] so delayed-focus, transient-loss, manual-pause,
 * ducking, and Cast edge cases can be verified deterministically on the JVM.
 */
internal class AudioFocusStateTracker {
    var hasAudioFocus: Boolean = false
        private set

    var wasPlayingBeforeAudioFocusLoss: Boolean = false
        private set

    var reentrantFocusGain: Boolean = false
        private set

    var audioFocusVolumeMultiplier: Float = 1f
        private set

    private var suppressingUserPauseForAudioFocus: Boolean = false

    fun onFocusRequestResult(
        result: FocusRequestOutcome,
        playerPlayWhenReady: Boolean,
    ): Boolean = when (result) {
        FocusRequestOutcome.GRANTED -> {
            hasAudioFocus = true
            true
        }
        FocusRequestOutcome.DELAYED -> {
            hasAudioFocus = false
            if (playerPlayWhenReady) {
                wasPlayingBeforeAudioFocusLoss = true
            }
            false
        }
        FocusRequestOutcome.FAILED -> {
            hasAudioFocus = false
            false
        }
    }

    fun onFocusGain(): Boolean {
        hasAudioFocus = true
        audioFocusVolumeMultiplier = 1f
        return shouldScheduleResume()
    }

    fun shouldScheduleResume(): Boolean =
        wasPlayingBeforeAudioFocusLoss && !reentrantFocusGain

    fun markResumeJobStarted() {
        reentrantFocusGain = true
    }

    fun markResumeJobFinished() {
        reentrantFocusGain = false
    }

    fun shouldResumeAfterDelay(
        playerReady: Boolean,
        isPlayerPlaying: Boolean,
        isCasting: Boolean,
    ): Boolean {
        if (!hasAudioFocus || !wasPlayingBeforeAudioFocusLoss || !playerReady || isPlayerPlaying) {
            return false
        }
        wasPlayingBeforeAudioFocusLoss = false
        return !isCasting
    }

    fun onFocusLossPermanent(
        playerReady: Boolean,
        isPlayerPlaying: Boolean,
    ): Boolean {
        reentrantFocusGain = false
        hasAudioFocus = false
        audioFocusVolumeMultiplier = 1f
        return if (playerReady) {
            wasPlayingBeforeAudioFocusLoss = isPlayerPlaying
            isPlayerPlaying
        } else {
            wasPlayingBeforeAudioFocusLoss = false
            false
        }
    }

    fun onFocusLossTransient(
        playerReady: Boolean,
        isPlayerPlaying: Boolean,
    ): Boolean {
        reentrantFocusGain = false
        hasAudioFocus = false
        audioFocusVolumeMultiplier = 1f
        return if (playerReady) {
            wasPlayingBeforeAudioFocusLoss = isPlayerPlaying
            isPlayerPlaying
        } else {
            false
        }
    }

    fun onFocusLossTransientCanDuck() {
        // Focus is only attenuated while ducking, not lost; do not clear resume intent.
        audioFocusVolumeMultiplier = DUCK_VOLUME_MULTIPLIER
    }

    fun onFocusGainTransientMayDuck() {
        hasAudioFocus = true
        audioFocusVolumeMultiplier = 1f
    }

    fun onFocusAbandoned() {
        hasAudioFocus = false
    }

    /**
     * Executes an internal system-initiated pause caused by audio focus loss/delay
     * so ExoPlayer's synchronous `onPlayWhenReadyChanged` callback does not treat it
     * as a user-initiated pause.
     */
    inline fun runSystemAudioFocusPause(block: () -> Unit) {
        suppressingUserPauseForAudioFocus = true
        try {
            block()
        } finally {
            suppressingUserPauseForAudioFocus = false
        }
    }

    /**
     * Handles a `PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST` pause.
     * Returns `true` when any pending automatic focus-resume job should be cancelled.
     */
    fun onUserPauseRequested(): Boolean {
        if (suppressingUserPauseForAudioFocus) {
            return false
        }
        wasPlayingBeforeAudioFocusLoss = false
        reentrantFocusGain = false
        return true
    }

    fun onManualPauseWhileHoldingFocus(): Boolean {
        if (suppressingUserPauseForAudioFocus || !hasAudioFocus) {
            return false
        }
        wasPlayingBeforeAudioFocusLoss = false
        reentrantFocusGain = false
        return true
    }

    fun onDestroyed() {
        reentrantFocusGain = false
        wasPlayingBeforeAudioFocusLoss = false
        suppressingUserPauseForAudioFocus = false
    }

    enum class FocusRequestOutcome {
        GRANTED,
        DELAYED,
        FAILED,
    }

    companion object {
        const val DUCK_VOLUME_MULTIPLIER = 0.2f
    }
}
