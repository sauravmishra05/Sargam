/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFocusStateTrackerTest {

    @Test
    fun `delayed focus followed by manual pause prevents auto resume when focus is granted`() {
        val tracker = AudioFocusStateTracker()

        val granted = tracker.onFocusRequestResult(
            result = AudioFocusStateTracker.FocusRequestOutcome.DELAYED,
            playerPlayWhenReady = true,
        )
        assertFalse(granted)
        assertFalse(tracker.hasAudioFocus)
        assertTrue(tracker.wasPlayingBeforeAudioFocusLoss)

        // System-initiated pause from enforcing DELAYED must NOT clear resume intent
        var cancelDuringSystemPause = true
        tracker.runSystemAudioFocusPause {
            cancelDuringSystemPause = tracker.onUserPauseRequested()
        }
        assertFalse(cancelDuringSystemPause)
        assertTrue(tracker.wasPlayingBeforeAudioFocusLoss)

        // User manually pauses while still waiting for delayed focus (hasAudioFocus == false)
        val shouldCancel = tracker.onUserPauseRequested()
        assertTrue(shouldCancel)
        assertFalse(tracker.wasPlayingBeforeAudioFocusLoss)

        // Focus is later granted -> must NOT resume
        val shouldSchedule = tracker.onFocusGain()
        assertFalse(shouldSchedule)
        assertTrue(tracker.hasAudioFocus)
        assertFalse(
            tracker.shouldResumeAfterDelay(
                playerReady = true,
                isPlayerPlaying = false,
                isCasting = false,
            ),
        )
    }

    @Test
    fun `delayed focus without manual pause resumes when focus is granted`() {
        val tracker = AudioFocusStateTracker()

        val granted = tracker.onFocusRequestResult(
            result = AudioFocusStateTracker.FocusRequestOutcome.DELAYED,
            playerPlayWhenReady = true,
        )
        assertFalse(granted)
        tracker.runSystemAudioFocusPause {
            assertFalse(tracker.onUserPauseRequested())
        }

        assertTrue(tracker.onFocusGain())
        tracker.markResumeJobStarted()
        assertTrue(tracker.reentrantFocusGain)
        assertTrue(
            tracker.shouldResumeAfterDelay(
                playerReady = true,
                isPlayerPlaying = false,
                isCasting = false,
            ),
        )
        tracker.markResumeJobFinished()
        assertFalse(tracker.reentrantFocusGain)
        assertFalse(tracker.wasPlayingBeforeAudioFocusLoss)
    }

    @Test
    fun `transient focus loss resumes normally on gain and ducking preserves focus`() {
        val tracker = AudioFocusStateTracker()
        assertTrue(
            tracker.onFocusRequestResult(
                result = AudioFocusStateTracker.FocusRequestOutcome.GRANTED,
                playerPlayWhenReady = true,
            ),
        )

        // Ducking preserves hasAudioFocus and lowers multiplier
        tracker.onFocusLossTransientCanDuck()
        assertTrue(tracker.hasAudioFocus)
        assertEquals(AudioFocusStateTracker.DUCK_VOLUME_MULTIPLIER, tracker.audioFocusVolumeMultiplier, 0.0001f)

        // Transient loss pauses and remembers playing state
        val shouldPause = tracker.onFocusLossTransient(playerReady = true, isPlayerPlaying = true)
        assertTrue(shouldPause)
        assertFalse(tracker.hasAudioFocus)
        assertEquals(1f, tracker.audioFocusVolumeMultiplier, 0.0001f)
        tracker.runSystemAudioFocusPause {
            assertFalse(tracker.onUserPauseRequested())
        }
        assertTrue(tracker.wasPlayingBeforeAudioFocusLoss)

        // Focus regained -> resumes
        assertTrue(tracker.onFocusGain())
        assertTrue(
            tracker.shouldResumeAfterDelay(
                playerReady = true,
                isPlayerPlaying = false,
                isCasting = false,
            ),
        )
    }

    @Test
    fun `manual pause while delayed resume job is pending cancels and invalidates resume`() {
        val tracker = AudioFocusStateTracker()
        tracker.onFocusLossTransient(playerReady = true, isPlayerPlaying = true)
        assertTrue(tracker.onFocusGain())
        tracker.markResumeJobStarted()
        assertTrue(tracker.reentrantFocusGain)

        // User pauses during the 300ms delayed resume window
        assertTrue(tracker.onUserPauseRequested())
        assertFalse(tracker.reentrantFocusGain)
        assertFalse(tracker.wasPlayingBeforeAudioFocusLoss)
        assertFalse(
            tracker.shouldResumeAfterDelay(
                playerReady = true,
                isPlayerPlaying = false,
                isCasting = false,
            ),
        )
    }

    @Test
    fun `cast playback never triggers local resume after audio focus gain`() {
        val tracker = AudioFocusStateTracker()
        tracker.onFocusRequestResult(
            result = AudioFocusStateTracker.FocusRequestOutcome.DELAYED,
            playerPlayWhenReady = true,
        )
        assertTrue(tracker.onFocusGain())
        assertFalse(
            tracker.shouldResumeAfterDelay(
                playerReady = true,
                isPlayerPlaying = false,
                isCasting = true,
            ),
        )
        assertFalse(tracker.wasPlayingBeforeAudioFocusLoss)
    }

    @Test
    fun `failed focus request clears focus without setting delayed resume intent`() {
        val tracker = AudioFocusStateTracker()
        val granted = tracker.onFocusRequestResult(
            result = AudioFocusStateTracker.FocusRequestOutcome.FAILED,
            playerPlayWhenReady = true,
        )
        assertFalse(granted)
        assertFalse(tracker.hasAudioFocus)
        assertFalse(tracker.wasPlayingBeforeAudioFocusLoss)
    }
}
