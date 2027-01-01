package com.metrolist.music.playback

import com.metrolist.music.ui.menu.QueueRadioAction
import com.metrolist.music.ui.menu.resolveQueueRadioAction
import com.metrolist.music.ui.screens.settings.integrations.resolveSafePlaybackPositionMs
import com.metrolist.music.ui.utils.resolvePlayerVolumePercent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerUiSafetyTest {
    @Test
    fun `resolveQueueRadioAction returns NONE when player is unavailable`() {
        assertEquals(
            QueueRadioAction.NONE,
            resolveQueueRadioAction(isPlayerAvailable = false, targetMediaId = "track-1", currentMediaId = "track-1"),
        )
        assertEquals(
            QueueRadioAction.NONE,
            resolveQueueRadioAction(isPlayerAvailable = false, targetMediaId = "track-1", currentMediaId = null),
        )
    }

    @Test
    fun `resolveQueueRadioAction returns NONE when target media id is missing or blank`() {
        assertEquals(
            QueueRadioAction.NONE,
            resolveQueueRadioAction(isPlayerAvailable = true, targetMediaId = null, currentMediaId = "track-1"),
        )
        assertEquals(
            QueueRadioAction.NONE,
            resolveQueueRadioAction(isPlayerAvailable = true, targetMediaId = "   ", currentMediaId = "track-1"),
        )
    }

    @Test
    fun `resolveQueueRadioAction handles empty queue and missing current item safely`() {
        assertEquals(
            QueueRadioAction.PLAY_RADIO_QUEUE,
            resolveQueueRadioAction(isPlayerAvailable = true, targetMediaId = "track-1", currentMediaId = null),
        )
    }

    @Test
    fun `resolveQueueRadioAction starts seamless radio when target matches current media id`() {
        assertEquals(
            QueueRadioAction.START_SEAMLESS,
            resolveQueueRadioAction(isPlayerAvailable = true, targetMediaId = "track-1", currentMediaId = "track-1"),
        )
    }

    @Test
    fun `resolveQueueRadioAction plays radio queue when target differs from current media id`() {
        assertEquals(
            QueueRadioAction.PLAY_RADIO_QUEUE,
            resolveQueueRadioAction(isPlayerAvailable = true, targetMediaId = "track-2", currentMediaId = "track-1"),
        )
    }

    @Test
    fun `resolveSafePlaybackPositionMs falls back to zero when player position is unavailable`() {
        assertEquals(0L, resolveSafePlaybackPositionMs(null))
        assertEquals(0L, resolveSafePlaybackPositionMs(-1L))
        assertEquals(42_500L, resolveSafePlaybackPositionMs(42_500L))
    }

    @Test
    fun `resolvePlayerVolumePercent returns null when player is unavailable`() {
        assertNull(resolvePlayerVolumePercent(null))
        assertEquals(75, resolvePlayerVolumePercent(0.75f))
        assertEquals(100, resolvePlayerVolumePercent(1.2f))
        assertEquals(0, resolvePlayerVolumePercent(-0.1f))
    }
}
