package com.metrolist.music.playback

import androidx.datastore.preferences.core.preferencesOf
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.constants.CrossfeedMode
import com.metrolist.music.constants.CrossfeedModeKey
import com.metrolist.music.playback.audio.CrossfeedAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Test

@UnstableApi
class CrossfeedManagerTest {

    @Test
    fun `setMode updates state flow and all attached processors`() {
        val manager = CrossfeedManager()
        val p1 = CrossfeedAudioProcessor()
        val p2 = CrossfeedAudioProcessor()

        manager.addAudioProcessor(p1)
        assertEquals(CrossfeedMode.OFF, p1.mode)

        manager.setMode(CrossfeedMode.HIGH)
        manager.addAudioProcessor(p2)

        assertEquals(CrossfeedMode.HIGH, manager.mode.value)
        assertEquals(CrossfeedMode.HIGH, p1.mode)
        assertEquals(CrossfeedMode.HIGH, p2.mode)

        // Re-adding an already registered processor stays idempotent
        manager.addAudioProcessor(p2)
        manager.setMode(CrossfeedMode.LOW)
        assertEquals(CrossfeedMode.LOW, p1.mode)
        assertEquals(CrossfeedMode.LOW, p2.mode)
    }

    @Test
    fun `removeAudioProcessor disables removed processor without affecting others`() {
        val manager = CrossfeedManager()
        val p1 = CrossfeedAudioProcessor()
        val p2 = CrossfeedAudioProcessor()

        manager.setMode(CrossfeedMode.MEDIUM)
        manager.addAudioProcessor(p1)
        manager.addAudioProcessor(p2)

        manager.removeAudioProcessor(p1)
        assertEquals(CrossfeedMode.OFF, p1.mode)
        assertEquals(CrossfeedMode.MEDIUM, p2.mode)

        manager.release()
        assertEquals(CrossfeedMode.OFF, p2.mode)
    }

    @Test
    fun `resolveModeFromPreferences parses valid modes and falls back to OFF`() {
        val manager = CrossfeedManager()

        assertEquals(CrossfeedMode.OFF, manager.resolveModeFromPreferences(preferencesOf()))
        assertEquals(
            CrossfeedMode.LOW,
            manager.resolveModeFromPreferences(preferencesOf(CrossfeedModeKey to CrossfeedMode.LOW.name)),
        )
        assertEquals(
            CrossfeedMode.MEDIUM,
            manager.resolveModeFromPreferences(preferencesOf(CrossfeedModeKey to CrossfeedMode.MEDIUM.name)),
        )
        assertEquals(
            CrossfeedMode.HIGH,
            manager.resolveModeFromPreferences(preferencesOf(CrossfeedModeKey to CrossfeedMode.HIGH.name)),
        )
        assertEquals(
            CrossfeedMode.OFF,
            manager.resolveModeFromPreferences(preferencesOf(CrossfeedModeKey to "INVALID_VALUE")),
        )
    }

    @Test
    fun `setDirectBypass disables processors without erasing saved mode and restores on unbypass`() {
        val manager = CrossfeedManager()
        val p1 = CrossfeedAudioProcessor()
        val p2 = CrossfeedAudioProcessor()
        manager.addAudioProcessor(p1)
        manager.setMode(CrossfeedMode.HIGH)

        manager.setDirectBypass(true)
        assertEquals(CrossfeedMode.HIGH, manager.mode.value)
        assertEquals(CrossfeedMode.OFF, p1.mode)

        // Processor added while bypassed starts OFF
        manager.addAudioProcessor(p2)
        assertEquals(CrossfeedMode.OFF, p2.mode)

        // Updating mode while bypassed updates preference state but keeps processors OFF
        manager.setMode(CrossfeedMode.MEDIUM)
        assertEquals(CrossfeedMode.MEDIUM, manager.mode.value)
        assertEquals(CrossfeedMode.OFF, p1.mode)
        assertEquals(CrossfeedMode.OFF, p2.mode)

        // Disabling bypass restores the latest saved mode on all processors
        manager.setDirectBypass(false)
        assertEquals(CrossfeedMode.MEDIUM, p1.mode)
        assertEquals(CrossfeedMode.MEDIUM, p2.mode)
    }
}
