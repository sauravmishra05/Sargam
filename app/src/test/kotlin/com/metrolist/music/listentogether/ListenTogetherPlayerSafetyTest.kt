package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherPlayerSafetyTest {
    @Test
    fun `isValidQueueIndex accepts only in-bounds non-negative indices`() {
        assertFalse(isValidQueueIndex(index = -1, mediaItemCount = 3))
        assertFalse(isValidQueueIndex(index = 0, mediaItemCount = 0))
        assertFalse(isValidQueueIndex(index = 3, mediaItemCount = 3))
        assertTrue(isValidQueueIndex(index = 0, mediaItemCount = 3))
        assertTrue(isValidQueueIndex(index = 2, mediaItemCount = 3))
    }

    @Test
    fun `isValidQueueRemovalRange rejects empty, negative, reversed and out-of-bounds ranges`() {
        assertFalse(isValidQueueRemovalRange(fromIndex = -1, toIndex = 2, mediaItemCount = 3))
        assertFalse(isValidQueueRemovalRange(fromIndex = 2, toIndex = 2, mediaItemCount = 3))
        assertFalse(isValidQueueRemovalRange(fromIndex = 3, toIndex = 1, mediaItemCount = 3))
        assertFalse(isValidQueueRemovalRange(fromIndex = 1, toIndex = 4, mediaItemCount = 3))
        assertFalse(isValidQueueRemovalRange(fromIndex = 0, toIndex = 0, mediaItemCount = 0))
        assertTrue(isValidQueueRemovalRange(fromIndex = 1, toIndex = 3, mediaItemCount = 3))
    }

    @Test
    fun `resolveUpcomingQueueStartIndex returns null for INDEX_UNSET and empty queues`() {
        // C.INDEX_UNSET (-1) must never map to index 0 and wipe the active track.
        assertNull(resolveUpcomingQueueStartIndex(currentMediaItemIndex = -1, mediaItemCount = 3))
        assertNull(resolveUpcomingQueueStartIndex(currentMediaItemIndex = 0, mediaItemCount = 0))
        assertNull(resolveUpcomingQueueStartIndex(currentMediaItemIndex = 2, mediaItemCount = 3))
        assertEquals(1, resolveUpcomingQueueStartIndex(currentMediaItemIndex = 0, mediaItemCount = 3))
        assertEquals(2, resolveUpcomingQueueStartIndex(currentMediaItemIndex = 1, mediaItemCount = 3))
    }

    @Test
    fun `resolveUpcomingInsertIndex guards negative and out-of-range afterIndex`() {
        assertNull(resolveUpcomingInsertIndex(afterIndex = -1, mediaItemCount = 3))
        assertNull(resolveUpcomingInsertIndex(afterIndex = 0, mediaItemCount = 0))
        assertNull(resolveUpcomingInsertIndex(afterIndex = 3, mediaItemCount = 3))
        assertEquals(1, resolveUpcomingInsertIndex(afterIndex = 0, mediaItemCount = 3))
        assertEquals(3, resolveUpcomingInsertIndex(afterIndex = 2, mediaItemCount = 3))
    }

    @Test
    fun `resolveSafeSetMediaItemsStart handles empty queues, bounds and negative positions`() {
        assertNull(resolveSafeSetMediaItemsStart(itemCount = 0, requestedStartIndex = 0, requestedPositionMs = 0L))
        assertEquals(0 to 0L, resolveSafeSetMediaItemsStart(itemCount = 3, requestedStartIndex = -1, requestedPositionMs = -500L))
        assertEquals(2 to 15_000L, resolveSafeSetMediaItemsStart(itemCount = 3, requestedStartIndex = 99, requestedPositionMs = 15_000L))
        assertEquals(1 to 0L, resolveSafeSetMediaItemsStart(itemCount = 3, requestedStartIndex = 1, requestedPositionMs = 0L))
    }

    @Test
    fun `runHeartbeatSafely handles unavailable player errors without swallowing unrelated bugs`() {
        assertTrue(runHeartbeatSafely { })
        assertFalse(runHeartbeatSafely { throw IllegalStateException("Player not ready") })
        assertFalse(runHeartbeatSafely { throw UninitializedPropertyAccessException("player uninitialized") })

        var propagated = false
        try {
            runHeartbeatSafely { throw IllegalArgumentException("programming error") }
        } catch (_: IllegalArgumentException) {
            propagated = true
        }
        assertTrue(propagated)
    }
}
