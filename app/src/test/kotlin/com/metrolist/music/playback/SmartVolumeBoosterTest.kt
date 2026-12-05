package com.metrolist.music.playback

import androidx.datastore.preferences.core.preferencesOf
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.constants.SmartVolumeBoosterEnabledKey
import com.metrolist.music.constants.SmartVolumeBoosterLevelKey
import com.metrolist.music.constants.VolumeBoosterGainKey
import com.metrolist.music.constants.VolumeBoosterLevel
import com.metrolist.music.playback.audio.SmartVolumeBoosterAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class SmartVolumeBoosterTest {

    @Test
    fun `setConfig updates enabled state boost level and attached processors`() {
        val booster = SmartVolumeBooster()
        val p1 = SmartVolumeBoosterAudioProcessor()
        val p2 = SmartVolumeBoosterAudioProcessor()

        booster.addAudioProcessor(p1)
        assertFalse(p1.enabled)

        booster.setConfig(enabled = true, level = VolumeBoosterLevel.STRONG)
        booster.addAudioProcessor(p2)

        assertTrue(booster.enabled.value)
        assertEquals(VolumeBoosterLevel.STRONG, booster.boostLevel.value)
        assertTrue(p1.enabled)
        assertTrue(p2.enabled)
        assertEquals(12.0f, p1.maxBoostDb, 0.001f)
        assertEquals(-12.0f, p2.targetRmsDbfs, 0.001f)
    }

    @Test
    fun `applyGainPercent maps 0 to disabled and caps maximum boost at 12 dB`() {
        val booster = SmartVolumeBooster()
        val processor = SmartVolumeBoosterAudioProcessor()
        booster.addAudioProcessor(processor)

        booster.applyGainPercent(50)
        assertTrue(booster.enabled.value)
        assertTrue(processor.enabled)
        assertEquals(6.0f, processor.maxBoostDb, 0.01f)

        booster.applyGainPercent(150) // out of bounds clamped to 100% -> 12 dB
        assertEquals(12.0f, processor.maxBoostDb, 0.01f)

        booster.applyGainPercent(0)
        assertFalse(booster.enabled.value)
        assertFalse(processor.enabled)
    }

    @Test
    fun `resolveConfigFromPreferences supports explicit prefs defaults and legacy migration`() {
        val booster = SmartVolumeBooster()

        val defaultResult = booster.resolveConfigFromPreferences(preferencesOf())
        assertEquals(false to VolumeBoosterLevel.BALANCED, defaultResult)

        val legacyMigrated = booster.resolveConfigFromPreferences(
            preferencesOf(VolumeBoosterGainKey to 80),
        )
        assertEquals(true to VolumeBoosterLevel.STRONG, legacyMigrated)

        val explicitDisabledOverridesLegacy = booster.resolveConfigFromPreferences(
            preferencesOf(
                SmartVolumeBoosterEnabledKey to false,
                SmartVolumeBoosterLevelKey to VolumeBoosterLevel.GENTLE.name,
                VolumeBoosterGainKey to 100,
            ),
        )
        assertEquals(false to VolumeBoosterLevel.GENTLE, explicitDisabledOverridesLegacy)
    }

    @Test
    fun `removeAudioProcessor disables processor and release clears coordinator`() {
        val booster = SmartVolumeBooster()
        val p1 = SmartVolumeBoosterAudioProcessor()
        val p2 = SmartVolumeBoosterAudioProcessor()

        booster.setConfig(enabled = true, level = VolumeBoosterLevel.GENTLE)
        booster.addAudioProcessor(p1)
        booster.addAudioProcessor(p2)

        booster.removeAudioProcessor(p1)
        assertFalse(p1.enabled)
        assertTrue(p2.enabled)

        booster.release()
        assertFalse(p2.enabled)
    }

    @Test
    fun `setDirectBypass disables processors without erasing config and restores on unbypass`() {
        val booster = SmartVolumeBooster()
        val p1 = SmartVolumeBoosterAudioProcessor()
        val p2 = SmartVolumeBoosterAudioProcessor()

        booster.addAudioProcessor(p1)
        booster.setConfig(enabled = true, level = VolumeBoosterLevel.STRONG)
        assertTrue(p1.enabled)

        booster.setDirectBypass(true)
        assertTrue(booster.enabled.value)
        assertEquals(VolumeBoosterLevel.STRONG, booster.boostLevel.value)
        assertFalse(p1.enabled)

        // Processor added while bypassed stays disabled
        booster.addAudioProcessor(p2)
        assertFalse(p2.enabled)

        // Config changes while bypassed are retained without enabling processors
        booster.setConfig(enabled = true, level = VolumeBoosterLevel.GENTLE)
        assertFalse(p1.enabled)
        assertFalse(p2.enabled)

        // Unbypassing restores latest config cleanly
        booster.setDirectBypass(false)
        assertTrue(p1.enabled)
        assertTrue(p2.enabled)
        assertEquals(VolumeBoosterLevel.GENTLE.maxBoostDb, p1.maxBoostDb, 0.001f)
        assertEquals(VolumeBoosterLevel.GENTLE.maxBoostDb, p2.maxBoostDb, 0.001f)
    }
}
