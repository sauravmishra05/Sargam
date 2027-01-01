/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import com.metrolist.music.lyrics.LyricsUtils.findActiveLineIndices
import com.metrolist.music.lyrics.LyricsUtils.findCurrentLineIndex
import com.metrolist.music.ui.component.LyricsListItem
import kotlin.math.abs

internal data class ExperimentalLyricsSyncState(
    val activeLineIndices: Set<Int> = emptySet(),
    val bgVisibleIndices: Set<Int> = emptySet(),
    val activeIndicatorAfterLineIndices: Set<Int> = emptySet(),
    val scrollTargetIndex: Int = -1,
    val lastMainMaxSeen: Int = -1,
    val previousScrollActiveIndices: Set<Int> = emptySet(),
    val lastEffectivePositionMs: Long = Long.MIN_VALUE,
)

internal object LyricsPlaybackSync {
    /**
     * Frame/timed playback loops should only run while lyrics are visible, the UI is in the
     * foreground, lyrics are synced, and playback is actively moving. When paused or hidden,
     * sync updates occur strictly on discrete events (seek, track switch, play/pause, resume).
     */
    fun shouldRunFrameUpdates(
        showLyrics: Boolean,
        isAppInForeground: Boolean,
        isSynced: Boolean,
        hasLines: Boolean,
        isPlaying: Boolean,
    ): Boolean = showLyrics && isAppInForeground && isSynced && hasLines && isPlaying

    /**
     * Computes the delay until the next synced line boundary when word-level timings are absent,
     * replacing tight polling loops while keeping line switches responsive across playback speeds.
     */
    fun computeNextLineDelayMs(
        lines: List<LyricsEntry>,
        effectivePositionMs: Long,
        playbackSpeed: Float = 1f,
        minDelayMs: Long = 16L,
        maxDelayMs: Long = 250L,
    ): Long {
        if (lines.isEmpty()) return maxDelayMs
        val targetThreshold = effectivePositionMs + 100L
        var low = 0
        var high = lines.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (lines[mid].time <= targetThreshold) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        if (low >= lines.size) return maxDelayMs
        val deltaMs = (lines[low].time - targetThreshold).coerceAtLeast(1L)
        val speed = playbackSpeed.coerceAtLeast(0.25f)
        return (deltaMs / speed).toLong().coerceIn(minDelayMs, maxDelayMs)
    }

    fun computeInterpolatedPosition(
        lastPlayerPositionMs: Long,
        elapsedWallMs: Long,
        isPlaying: Boolean,
        playbackSpeed: Float = 1f,
    ): Long {
        if (!isPlaying || elapsedWallMs <= 0L) return lastPlayerPositionMs
        val scaledElapsed = (elapsedWallMs * playbackSpeed.coerceAtLeast(0f)).toLong()
        return lastPlayerPositionMs + scaledElapsed
    }

    fun computeExperimentalSync(
        lines: List<LyricsEntry>,
        mergedLyricsList: List<LyricsListItem>,
        positionMs: Long,
        lyricsOffsetMs: Long,
        hasWordTimings: Boolean,
        isSeeking: Boolean,
        isAutoScrollEnabled: Boolean,
        previousState: ExperimentalLyricsSyncState,
    ): ExperimentalLyricsSyncState {
        if (lines.isEmpty()) {
            return ExperimentalLyricsSyncState()
        }

        val effectivePosition = positionMs + lyricsOffsetMs
        val isBackwardOrLargeJump =
            previousState.lastEffectivePositionMs != Long.MIN_VALUE &&
                (
                    effectivePosition < previousState.lastEffectivePositionMs - 250L ||
                        abs(effectivePosition - previousState.lastEffectivePositionMs) > 750L
                    )
        val treatAsSeek = isSeeking || isBackwardOrLargeJump

        val initialActiveIndices = findActiveLineIndices(lines, effectivePosition)
        val scrollActiveIndicesRaw =
            findActiveLineIndices(
                lines,
                effectivePosition + (if (hasWordTimings) 0L else 250L),
            )

        val scrollActiveIndices = expandBackgroundPairMainLines(lines, scrollActiveIndicesRaw)
        val newActiveIndices = expandBackgroundPairMainLines(lines, initialActiveIndices)
        val newBgVisibleIndices = computeVisibleBackgroundIndices(lines, newActiveIndices, effectivePosition)
        val newIndicatorIndices =
            computeVisibleIndicatorAfterLineIndices(
                mergedLyricsList = mergedLyricsList,
                positionMs = positionMs,
                isAutoScrollEnabled = isAutoScrollEnabled,
            )

        val safePreviousTarget =
            previousState.scrollTargetIndex.takeIf { it in lines.indices && lines[it].text.isNotBlank() } ?: -1

        val scrollMax =
            scrollActiveIndices
                .filter {
                    val entry = lines.getOrNull(it)
                    entry != null && !entry.isBackground && entry.text.isNotBlank()
                }
                .maxOrNull()
                ?: scrollActiveIndices
                    .filter { lines.getOrNull(it)?.text?.isNotBlank() == true }
                    .maxOrNull()
                ?: -1

        val isCurrentTargetStillActive = safePreviousTarget != -1 && safePreviousTarget in scrollActiveIndices
        val anyStillActive = scrollActiveIndices.any { lines.getOrNull(it)?.text?.isNotBlank() == true }

        val shouldScroll =
            when {
                treatAsSeek -> true
                safePreviousTarget == -1 && anyStillActive -> true
                !isCurrentTargetStillActive && anyStillActive && scrollMax > safePreviousTarget -> true
                !isCurrentTargetStillActive && !anyStillActive && previousState.previousScrollActiveIndices.isNotEmpty() -> true
                previousState.previousScrollActiveIndices.isEmpty() && anyStillActive && scrollMax > safePreviousTarget -> true
                else -> false
            }

        var nextScrollTargetIndex = safePreviousTarget
        var nextLastMainMaxSeen =
            if (isBackwardOrLargeJump || previousState.lastMainMaxSeen !in lines.indices) {
                scrollMax
            } else {
                previousState.lastMainMaxSeen
            }

        if (shouldScroll) {
            val targetToScroll =
                when {
                    treatAsSeek -> {
                        if (scrollMax != -1) {
                            scrollMax
                        } else {
                            val rawIdx =
                                findCurrentLineIndex(lines, effectivePosition + (if (hasWordTimings) 0L else 250L))
                                    .coerceAtLeast(0)
                            (rawIdx downTo 0).firstOrNull { lines.getOrNull(it)?.text?.isNotBlank() == true }
                                ?: (rawIdx until lines.size).firstOrNull { lines.getOrNull(it)?.text?.isNotBlank() == true }
                                ?: -1
                        }
                    }
                    !isCurrentTargetStillActive && anyStillActive -> scrollMax
                    !isCurrentTargetStillActive && !anyStillActive -> {
                        (nextLastMainMaxSeen + 1 until lines.size).firstOrNull {
                            val entry = lines.getOrNull(it)
                            entry != null && !entry.isBackground && entry.text.isNotBlank()
                        } ?: safePreviousTarget
                    }
                    else -> scrollMax
                }
            if (targetToScroll != -1 && (treatAsSeek || targetToScroll > safePreviousTarget)) {
                nextScrollTargetIndex = targetToScroll
            }
        }

        if (scrollMax > nextLastMainMaxSeen && scrollMax != -1) {
            nextLastMainMaxSeen = scrollMax
        }

        return ExperimentalLyricsSyncState(
            activeLineIndices = if (newActiveIndices == previousState.activeLineIndices) previousState.activeLineIndices else newActiveIndices,
            bgVisibleIndices = if (newBgVisibleIndices == previousState.bgVisibleIndices) previousState.bgVisibleIndices else newBgVisibleIndices,
            activeIndicatorAfterLineIndices =
                if (newIndicatorIndices == previousState.activeIndicatorAfterLineIndices) {
                    previousState.activeIndicatorAfterLineIndices
                } else {
                    newIndicatorIndices
                },
            scrollTargetIndex = nextScrollTargetIndex,
            lastMainMaxSeen = nextLastMainMaxSeen,
            previousScrollActiveIndices = scrollActiveIndices,
            lastEffectivePositionMs = effectivePosition,
        )
    }

    private fun expandBackgroundPairMainLines(
        lines: List<LyricsEntry>,
        indices: Set<Int>,
    ): Set<Int> {
        if (indices.isEmpty()) return emptySet()
        val expanded = indices.toMutableSet()
        for (i in indices) {
            if (lines.getOrNull(i)?.isBackground == true) {
                for (j in i - 1 downTo 0) {
                    if (lines.getOrNull(j)?.isBackground == false) {
                        expanded.add(j)
                        break
                    }
                }
            }
        }
        return expanded
    }

    fun computeVisibleBackgroundIndices(
        lines: List<LyricsEntry>,
        activeLineIndices: Set<Int>,
        effectivePositionMs: Long,
    ): Set<Int> {
        if (lines.isEmpty()) return emptySet()
        val visible = mutableSetOf<Int>()
        for (index in lines.indices) {
            val item = lines[index]
            if (!item.isBackground) continue
            val pairedMainLineIndex =
                (index - 1 downTo 0).firstOrNull { lines.getOrNull(it)?.isBackground == false } ?: -1
            val isInGapWithMain =
                if (pairedMainLineIndex != -1) {
                    val pairedMainLine = lines[pairedMainLineIndex]
                    effectivePositionMs >= pairedMainLine.time && effectivePositionMs <= item.time
                } else {
                    false
                }
            if (activeLineIndices.contains(pairedMainLineIndex) ||
                activeLineIndices.contains(index) ||
                isInGapWithMain
            ) {
                visible.add(index)
            }
        }
        return visible
    }

    fun computeVisibleIndicatorAfterLineIndices(
        mergedLyricsList: List<LyricsListItem>,
        positionMs: Long,
        isAutoScrollEnabled: Boolean,
    ): Set<Int> {
        if (!isAutoScrollEnabled || mergedLyricsList.isEmpty()) return emptySet()
        val visible = mutableSetOf<Int>()
        for (item in mergedLyricsList) {
            if (item is LyricsListItem.Indicator &&
                positionMs >= item.gapStartMs &&
                positionMs <= item.gapEndMs - 650L
            ) {
                visible.add(item.afterLineIndex)
            }
        }
        return visible
    }

    /**
     * Maps playback progress onto a line index for plain (unsynced) lyrics so they pace smoothly
     * with the track duration instead of remaining frozen at line 0.
     */
    fun computeUnsyncedPaceLineIndex(
        lineCount: Int,
        positionMs: Long,
        durationMs: Long,
    ): Int {
        if (lineCount <= 1 || durationMs <= 0L) return 0
        val progress = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        return (progress * (lineCount - 1)).toInt().coerceIn(0, lineCount - 1)
    }
}
