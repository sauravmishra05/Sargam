/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure decision, duration-clamping, readiness, and equal-power volume curve helpers
 * for Smart Crossfade transitions in [MusicService].
 */
object SmartCrossfadeHelper {

    internal const val MIN_TRACK_DURATION_FOR_CROSSFADE_MS = 4_000L
    internal const val MIN_EFFECTIVE_CROSSFADE_MS = 1_000L
    internal const val PRE_PREPARE_LEAD_MS = 5_000L
    internal const val PRE_PREPARE_RELEASE_HYSTERESIS_MS = 10_000L
    internal const val VOLUME_UPDATE_INTERVAL_MS = 35L

    data class CrossfadePlan(
        val effectiveDurationMs: Long,
        val triggerPositionMs: Long,
        val preparePositionMs: Long,
        val targetIndex: Int,
        val targetMediaId: String,
    )

    /**
     * Computes an effective crossfade duration that respects [requestedDurationMs] while
     * safely clamping or disabling crossfade on very short current or incoming tracks so
     * neither song is swallowed or cut off prematurely.
     */
    fun computeEffectiveDurationMs(
        requestedDurationMs: Long,
        currentDurationMs: Long,
        nextDurationMs: Long? = null,
    ): Long {
        if (requestedDurationMs <= 0L) return 0L
        if (currentDurationMs == C.TIME_UNSET || currentDurationMs < MIN_TRACK_DURATION_FOR_CROSSFADE_MS) {
            return 0L
        }
        if (nextDurationMs != null && nextDurationMs != C.TIME_UNSET && nextDurationMs > 0L &&
            nextDurationMs < MIN_TRACK_DURATION_FOR_CROSSFADE_MS
        ) {
            return 0L
        }

        val limitingDurationMs =
            if (nextDurationMs != null && nextDurationMs != C.TIME_UNSET && nextDurationMs > 0L) {
                minOf(currentDurationMs, nextDurationMs)
            } else {
                currentDurationMs
            }

        val maxSafeFadeMs = limitingDurationMs / 2L
        val effective = minOf(requestedDurationMs, maxSafeFadeMs)
        return if (effective >= MIN_EFFECTIVE_CROSSFADE_MS) effective else 0L
    }

    /**
     * Builds a complete [CrossfadePlan] for the current queue state, or returns `null` when
     * crossfade must not run (disabled, gapless album transition, no next item, or short track).
     */
    fun computeCrossfadePlan(
        crossfadeEnabled: Boolean,
        requestedDurationMs: Long,
        crossfadeGapless: Boolean,
        isNextItemGapless: Boolean,
        currentDurationMs: Long,
        nextDurationMs: Long?,
        currentMediaItemIndex: Int,
        nextMediaItemIndex: Int,
        nextMediaId: String?,
        repeatMode: Int,
    ): CrossfadePlan? {
        if (!crossfadeEnabled) return null
        if (repeatMode != Player.REPEAT_MODE_ONE && crossfadeGapless && isNextItemGapless) {
            return null
        }

        val targetIndex =
            if (repeatMode == Player.REPEAT_MODE_ONE) {
                currentMediaItemIndex
            } else {
                nextMediaItemIndex
            }
        if (targetIndex == C.INDEX_UNSET || targetIndex < 0) return null
        if (nextMediaId.isNullOrBlank()) return null

        val effectiveDurationMs =
            computeEffectiveDurationMs(
                requestedDurationMs = requestedDurationMs,
                currentDurationMs = currentDurationMs,
                nextDurationMs = nextDurationMs,
            )
        if (effectiveDurationMs <= 0L) return null

        val triggerPositionMs = (currentDurationMs - effectiveDurationMs).coerceAtLeast(0L)
        val preparePositionMs = (triggerPositionMs - PRE_PREPARE_LEAD_MS).coerceAtLeast(0L)

        return CrossfadePlan(
            effectiveDurationMs = effectiveDurationMs,
            triggerPositionMs = triggerPositionMs,
            preparePositionMs = preparePositionMs,
            targetIndex = targetIndex,
            targetMediaId = nextMediaId,
        )
    }

    /**
     * Verifies that the secondary player has finished preparing the exact expected item.
     */
    fun isSecondaryPlayerReady(
        playbackState: Int,
        secondaryMediaId: String?,
        expectedMediaId: String?,
    ): Boolean =
        playbackState == Player.STATE_READY &&
            !expectedMediaId.isNullOrBlank() &&
            secondaryMediaId == expectedMediaId

    /**
     * Checks whether the current track is actively playing and still has at least
     * [minRemainingMs] left to perform a meaningful crossfade without cutting off.
     */
    fun canStartCrossfadeNow(
        isPlaying: Boolean,
        currentPositionMs: Long,
        currentDurationMs: Long,
        minRemainingMs: Long = MIN_EFFECTIVE_CROSSFADE_MS,
    ): Boolean {
        if (!isPlaying) return false
        if (currentDurationMs == C.TIME_UNSET || currentDurationMs <= 0L) return false
        if (currentPositionMs < 0L) return false
        return (currentDurationMs - currentPositionMs) >= minRemainingMs
    }

    /**
     * Equal-power (sine/cosine) crossfade gains `(fadeIn, fadeOut)` for normalized
     * progress `p in [0f, 1f]`, preventing perceived mid-transition volume dips.
     */
    fun equalPowerGains(progress: Float): Pair<Float, Float> {
        val clamped = progress.coerceIn(0f, 1f)
        val angle = clamped * (PI / 2.0)
        return sin(angle).toFloat() to cos(angle).toFloat()
    }

    /**
     * Extracts a shuffle index array anchored at [startIndex] that preserves the existing
     * shuffled playback sequence from [timeline] without regenerating random order.
     */
    fun extractPreservedShuffleOrder(
        timeline: Timeline,
        startIndex: Int,
    ): IntArray? {
        val windowCount = timeline.windowCount
        if (windowCount <= 0 || startIndex !in 0 until windowCount) return null

        val visited = BooleanArray(windowCount)
        val forward = ArrayList<Int>(windowCount)
        var idx = startIndex
        while (idx != C.INDEX_UNSET && idx in 0 until windowCount && !visited[idx]) {
            visited[idx] = true
            forward.add(idx)
            idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, true)
        }

        val backward = ArrayList<Int>()
        var prevIdx = timeline.getPreviousWindowIndex(startIndex, Player.REPEAT_MODE_OFF, true)
        while (prevIdx != C.INDEX_UNSET && prevIdx in 0 until windowCount && !visited[prevIdx]) {
            visited[prevIdx] = true
            backward.add(prevIdx)
            prevIdx = timeline.getPreviousWindowIndex(prevIdx, Player.REPEAT_MODE_OFF, true)
        }

        val combined = ArrayList<Int>(windowCount)
        for (i in backward.size - 1 downTo 0) {
            combined.add(backward[i])
        }
        combined.addAll(forward)
        for (i in 0 until windowCount) {
            if (!visited[i]) {
                combined.add(i)
            }
        }
        return combined.toIntArray()
    }
}
