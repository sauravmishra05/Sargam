/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import com.metrolist.music.ui.component.LyricsListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsPlaybackSyncTest {

    private fun sampleLines(): List<LyricsEntry> = listOf(
        LyricsEntry(time = 1_000L, text = "First line"),
        LyricsEntry(time = 4_000L, text = "Second line"),
        LyricsEntry(time = 8_000L, text = "Third line"),
        LyricsEntry(time = 14_000L, text = "Fourth line"),
    )

    @Test
    fun `shouldRunFrameUpdates gates loop on pause, hidden lyrics, background lifecycle, and synced state`() {
        assertTrue(
            LyricsPlaybackSync.shouldRunFrameUpdates(
                showLyrics = true,
                isAppInForeground = true,
                isSynced = true,
                hasLines = true,
                isPlaying = true,
            ),
        )

        assertFalse(
            LyricsPlaybackSync.shouldRunFrameUpdates(
                showLyrics = true,
                isAppInForeground = true,
                isSynced = true,
                hasLines = true,
                isPlaying = false,
            ),
        )

        assertFalse(
            LyricsPlaybackSync.shouldRunFrameUpdates(
                showLyrics = false,
                isAppInForeground = true,
                isSynced = true,
                hasLines = true,
                isPlaying = true,
            ),
        )

        assertFalse(
            LyricsPlaybackSync.shouldRunFrameUpdates(
                showLyrics = true,
                isAppInForeground = false,
                isSynced = true,
                hasLines = true,
                isPlaying = true,
            ),
        )

        assertFalse(
            LyricsPlaybackSync.shouldRunFrameUpdates(
                showLyrics = true,
                isAppInForeground = true,
                isSynced = false,
                hasLines = true,
                isPlaying = true,
            ),
        )

        assertFalse(
            LyricsPlaybackSync.shouldRunFrameUpdates(
                showLyrics = true,
                isAppInForeground = true,
                isSynced = true,
                hasLines = false,
                isPlaying = true,
            ),
        )
    }

    @Test
    fun `computeNextLineDelayMs adapts to next lyric boundary and playback speed without 8ms polling`() {
        val lines = sampleLines()

        // Far from the next line (4000ms vs 1100ms threshold): clamped to maxDelayMs (250ms)
        assertEquals(
            250L,
            LyricsPlaybackSync.computeNextLineDelayMs(
                lines = lines,
                effectivePositionMs = 1_000L,
                playbackSpeed = 1f,
            ),
        )

        // Close to line boundary (4000ms - (3800ms + 100ms) = 100ms)
        assertEquals(
            100L,
            LyricsPlaybackSync.computeNextLineDelayMs(
                lines = lines,
                effectivePositionMs = 3_800L,
                playbackSpeed = 1f,
            ),
        )

        // Scaled at 2x speed
        assertEquals(
            50L,
            LyricsPlaybackSync.computeNextLineDelayMs(
                lines = lines,
                effectivePositionMs = 3_800L,
                playbackSpeed = 2f,
            ),
        )

        // Very close to boundary enforces minDelayMs (16ms)
        assertEquals(
            16L,
            LyricsPlaybackSync.computeNextLineDelayMs(
                lines = lines,
                effectivePositionMs = 3_895L,
                playbackSpeed = 1f,
            ),
        )

        // Past last line / empty lines defaults to maxDelayMs
        assertEquals(
            250L,
            LyricsPlaybackSync.computeNextLineDelayMs(
                lines = lines,
                effectivePositionMs = 20_000L,
            ),
        )
        assertEquals(
            250L,
            LyricsPlaybackSync.computeNextLineDelayMs(
                lines = emptyList(),
                effectivePositionMs = 1_000L,
            ),
        )
    }

    @Test
    fun `computeInterpolatedPosition advances only while playing`() {
        assertEquals(
            2_500L,
            LyricsPlaybackSync.computeInterpolatedPosition(
                lastPlayerPositionMs = 2_500L,
                elapsedWallMs = 400L,
                isPlaying = false,
                playbackSpeed = 1f,
            ),
        )
        assertEquals(
            2_900L,
            LyricsPlaybackSync.computeInterpolatedPosition(
                lastPlayerPositionMs = 2_500L,
                elapsedWallMs = 400L,
                isPlaying = true,
                playbackSpeed = 1f,
            ),
        )
        assertEquals(
            3_100L,
            LyricsPlaybackSync.computeInterpolatedPosition(
                lastPlayerPositionMs = 2_500L,
                elapsedWallMs = 400L,
                isPlaying = true,
                playbackSpeed = 1.5f,
            ),
        )
    }

    @Test
    fun `computeExperimentalSync preserves set references within same line and handles rapid forward and backward seeks`() {
        val lines = sampleLines()
        val merged = lines.mapIndexed { index, entry -> LyricsListItem.Line(index, entry) }

        val state1 = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 1_200L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = ExperimentalLyricsSyncState(),
        )
        assertEquals(setOf(0), state1.activeLineIndices)
        assertEquals(0, state1.scrollTargetIndex)

        // Small forward step within the same line preserves exact Set instances (no needless recomposition churn)
        val state2 = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 1_400L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = state1,
        )
        assertSame(state1.activeLineIndices, state2.activeLineIndices)
        assertSame(state1.bgVisibleIndices, state2.bgVisibleIndices)
        assertEquals(0, state2.scrollTargetIndex)

        // Rapid forward seek to line 3
        val seekForward = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 14_200L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = true,
            isAutoScrollEnabled = true,
            previousState = state2,
        )
        assertEquals(setOf(3), seekForward.activeLineIndices)
        assertEquals(3, seekForward.scrollTargetIndex)

        // Rapid backward seek to line 0 (even if isSeeking flag wasn't raised manually)
        val seekBackward = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 1_100L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = seekForward,
        )
        assertEquals(setOf(0), seekBackward.activeLineIndices)
        assertEquals(0, seekBackward.scrollTargetIndex)
        assertEquals(0, seekBackward.lastMainMaxSeen)

        // Normal progression resumes forward after backward seek
        val resumeForward = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 4_200L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = seekBackward,
        )
        assertEquals(setOf(1), resumeForward.activeLineIndices)
        assertEquals(1, resumeForward.scrollTargetIndex)
    }

    @Test
    fun `computeExperimentalSync resets cleanly for track switches and evaluates indicator and background vocals`() {
        val linesWithBgAndGap = listOf(
            LyricsEntry(time = 1_000L, text = "Main line"),
            LyricsEntry(time = 3_000L, text = "(ooh)", isBackground = true),
            LyricsEntry(time = 10_000L, text = "After instrumental gap"),
        )
        val merged = listOf(
            LyricsListItem.Line(0, linesWithBgAndGap[0]),
            LyricsListItem.Line(1, linesWithBgAndGap[1]),
            LyricsListItem.Indicator(
                afterLineIndex = 1,
                gapMs = 7_000L,
                gapStartMs = 3_500L,
                gapEndMs = 10_000L,
                nextAgent = null,
            ),
            LyricsListItem.Line(2, linesWithBgAndGap[2]),
        )

        // Track 1 state at later line -> Track 2 fresh reset
        val trackSwitchState = LyricsPlaybackSync.computeExperimentalSync(
            lines = linesWithBgAndGap,
            mergedLyricsList = merged,
            positionMs = 2_000L,
            lyricsOffsetMs = 0L,
            hasWordTimings = true,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = ExperimentalLyricsSyncState(),
        )
        assertEquals(setOf(0), trackSwitchState.activeLineIndices)
        assertEquals(setOf(1), trackSwitchState.bgVisibleIndices)
        assertTrue(trackSwitchState.activeIndicatorAfterLineIndices.isEmpty())

        // Inside instrumental gap: indicator becomes visible until 650ms before gapEndMs
        val inGapState = LyricsPlaybackSync.computeExperimentalSync(
            lines = linesWithBgAndGap,
            mergedLyricsList = merged,
            positionMs = 6_000L,
            lyricsOffsetMs = 0L,
            hasWordTimings = true,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = trackSwitchState,
        )
        assertEquals(setOf(1), inGapState.activeIndicatorAfterLineIndices)

        // When auto-scroll is disabled, indicator stays hidden
        assertTrue(
            LyricsPlaybackSync.computeVisibleIndicatorAfterLineIndices(
                mergedLyricsList = merged,
                positionMs = 6_000L,
                isAutoScrollEnabled = false,
            ).isEmpty(),
        )
    }

    @Test
    fun `computeExperimentalSync skips blank lines so scroll target never snaps back to line zero`() {
        val lines = listOf(
            LyricsEntry.HEAD_LYRICS_ENTRY,
            LyricsEntry(10_000L, "First verse line"),
            LyricsEntry(55_000L, "   "),
            LyricsEntry(60_000L, "Chorus at one minute"),
        )
        val merged = listOf(
            LyricsListItem.Line(1, lines[1]),
            LyricsListItem.Line(3, lines[3]),
        )

        val atVerse = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 12_000L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = ExperimentalLyricsSyncState(),
        )
        assertEquals(1, atVerse.scrollTargetIndex)

        // At blank break line (56s), scrollTargetIndex stays on the last real visible line (1), never blank line (2)
        val atBlank = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 56_000L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = atVerse,
        )
        assertEquals(1, atBlank.scrollTargetIndex)

        // At 1:00 (60s), scrollTargetIndex advances directly to chorus (3)
        val atOneMinute = LyricsPlaybackSync.computeExperimentalSync(
            lines = lines,
            mergedLyricsList = merged,
            positionMs = 60_000L,
            lyricsOffsetMs = 0L,
            hasWordTimings = false,
            isSeeking = false,
            isAutoScrollEnabled = true,
            previousState = atBlank,
        )
        assertEquals(3, atOneMinute.scrollTargetIndex)
    }

    @Test
    fun `parseLyrics handles single-digit minutes, deciseconds, and timestamp-only LRC lines`() {
        val lrc = """
            [0:12.34] Line with single-digit minute
            [00:15] Line without millis
            [01:00.5] Line with deciseconds
            [01:02.250] Line with millis
        """.trimIndent()

        val parsed = LyricsUtils.parseLyrics(lrc)
        assertEquals(4, parsed.size)
        assertEquals(12_340L, parsed[0].time)
        assertEquals(15_000L, parsed[1].time)
        assertEquals(60_500L, parsed[2].time)
        assertEquals(62_250L, parsed[3].time)
    }

    @Test
    fun `computeUnsyncedPaceLineIndex maps playback progress cleanly across track duration`() {
        assertEquals(0, LyricsPlaybackSync.computeUnsyncedPaceLineIndex(lineCount = 10, positionMs = 0L, durationMs = 180_000L))
        assertEquals(4, LyricsPlaybackSync.computeUnsyncedPaceLineIndex(lineCount = 10, positionMs = 90_000L, durationMs = 180_000L))
        assertEquals(9, LyricsPlaybackSync.computeUnsyncedPaceLineIndex(lineCount = 10, positionMs = 180_000L, durationMs = 180_000L))
        assertEquals(9, LyricsPlaybackSync.computeUnsyncedPaceLineIndex(lineCount = 10, positionMs = 250_000L, durationMs = 180_000L))
        assertEquals(0, LyricsPlaybackSync.computeUnsyncedPaceLineIndex(lineCount = 10, positionMs = 50_000L, durationMs = 0L))
        assertEquals(0, LyricsPlaybackSync.computeUnsyncedPaceLineIndex(lineCount = 1, positionMs = 50_000L, durationMs = 180_000L))
    }
}
