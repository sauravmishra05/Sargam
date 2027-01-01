package com.metrolist.music.playback

import com.metrolist.music.ui.menu.resolvePitchSemitones
import com.metrolist.music.ui.player.resolveDoubleTapSeekTarget
import com.metrolist.music.ui.player.resolveRemainingSleepTimeMs
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerControlsSafetyTest {
    @Test
    fun `resolveDoubleTapSeekTarget clamps backward seek to zero`() {
        assertEquals(
            0L,
            resolveDoubleTapSeekTarget(currentPosition = 2_000L, duration = 60_000L, skipAmount = 5_000L, isLeftSide = true),
        )
        assertEquals(
            10_000L,
            resolveDoubleTapSeekTarget(currentPosition = 15_000L, duration = 60_000L, skipAmount = 5_000L, isLeftSide = true),
        )
    }

    @Test
    fun `resolveDoubleTapSeekTarget clamps forward seek safely for valid and unset duration`() {
        assertEquals(
            60_000L,
            resolveDoubleTapSeekTarget(currentPosition = 58_000L, duration = 60_000L, skipAmount = 5_000L, isLeftSide = false),
        )
        // C.TIME_UNSET or non-positive duration must not throw from an empty coercion range.
        assertEquals(
            15_000L,
            resolveDoubleTapSeekTarget(currentPosition = 10_000L, duration = Long.MIN_VALUE + 1L, skipAmount = 5_000L, isLeftSide = false),
        )
        assertEquals(
            15_000L,
            resolveDoubleTapSeekTarget(currentPosition = 10_000L, duration = 0L, skipAmount = 5_000L, isLeftSide = false),
        )
    }

    @Test
    fun `resolveRemainingSleepTimeMs handles unavailable player and negative deltas safely`() {
        assertEquals(0L, resolveRemainingSleepTimeMs(durationMs = null, positionMs = null))
        assertEquals(0L, resolveRemainingSleepTimeMs(durationMs = 10_000L, positionMs = null))
        assertEquals(0L, resolveRemainingSleepTimeMs(durationMs = null, positionMs = 5_000L))
        assertEquals(0L, resolveRemainingSleepTimeMs(durationMs = 5_000L, positionMs = 8_000L))
        assertEquals(0L, resolveRemainingSleepTimeMs(durationMs = Long.MIN_VALUE + 1L, positionMs = 5_000L))
        assertEquals(20_000L, resolveRemainingSleepTimeMs(durationMs = 50_000L, positionMs = 30_000L))
    }

    @Test
    fun `resolvePitchSemitones handles null and invalid pitch safely`() {
        assertEquals(0, resolvePitchSemitones(null))
        assertEquals(0, resolvePitchSemitones(0f))
        assertEquals(0, resolvePitchSemitones(-1f))
        assertEquals(0, resolvePitchSemitones(Float.NaN))
        assertEquals(0, resolvePitchSemitones(1.0f))
        assertEquals(12, resolvePitchSemitones(2.0f))
        assertEquals(-12, resolvePitchSemitones(0.5f))
    }
}
