package com.metrolist.music.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerConnectionSafetyTest {
    @Test
    fun `resolvePlayerOrNull returns null when readiness is false`() {
        var providerInvoked = false
        val result =
            resolvePlayerOrNull(isPlayerReady = false) {
                providerInvoked = true
                "player"
            }

        assertNull(result)
        assertFalse(providerInvoked)
    }

    @Test
    fun `resolvePlayerOrNull returns null when service player is uninitialized`() {
        val result =
            resolvePlayerOrNull<String>(isPlayerReady = true) {
                throw UninitializedPropertyAccessException("lateinit property player has not been initialized")
            }

        assertNull(result)
    }

    @Test
    fun `resolvePlayerOrNull returns null when service player lookup throws NullPointerException`() {
        val result =
            resolvePlayerOrNull<String>(isPlayerReady = true) {
                throw NullPointerException("player reference missing")
            }

        assertNull(result)
    }

    @Test
    fun `resolvePlayerOrNull returns player when ready and initialized`() {
        val expected = Any()
        val result = resolvePlayerOrNull(isPlayerReady = true) { expected }

        assertSame(expected, result)
    }

    @Test(expected = IllegalStateException::class)
    fun `resolvePlayerSafe still throws IllegalStateException when readiness is false`() {
        resolvePlayerSafe(isPlayerReady = false) { "player" }
    }

    @Test(expected = IllegalStateException::class)
    fun `resolvePlayerSafe wraps UninitializedPropertyAccessException in IllegalStateException`() {
        resolvePlayerSafe<String>(isPlayerReady = true) {
            throw UninitializedPropertyAccessException("lateinit property player has not been initialized")
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `resolvePlayerOrNull does not swallow unrelated programming errors`() {
        resolvePlayerOrNull<String>(isPlayerReady = true) {
            throw IllegalArgumentException("unexpected bug")
        }
    }

    @Test
    fun `isValidTimelineWindowIndex rejects empty timelines and out-of-range indices`() {
        assertFalse(isValidTimelineWindowIndex(timelineIsEmpty = true, windowCount = 0, currentMediaItemIndex = 0))
        assertFalse(isValidTimelineWindowIndex(timelineIsEmpty = true, windowCount = 3, currentMediaItemIndex = 0))
        assertFalse(isValidTimelineWindowIndex(timelineIsEmpty = false, windowCount = 0, currentMediaItemIndex = 0))
        assertFalse(isValidTimelineWindowIndex(timelineIsEmpty = false, windowCount = 3, currentMediaItemIndex = -1))
        assertFalse(isValidTimelineWindowIndex(timelineIsEmpty = false, windowCount = 3, currentMediaItemIndex = 3))
    }

    @Test
    fun `isValidTimelineWindowIndex accepts valid in-bounds indices`() {
        assertTrue(isValidTimelineWindowIndex(timelineIsEmpty = false, windowCount = 3, currentMediaItemIndex = 0))
        assertTrue(isValidTimelineWindowIndex(timelineIsEmpty = false, windowCount = 3, currentMediaItemIndex = 2))
    }
}
