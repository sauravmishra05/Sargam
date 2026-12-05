/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.annotation.OptIn
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.constants.SmartVolumeBoosterEnabledKey
import com.metrolist.music.constants.SmartVolumeBoosterLevelKey
import com.metrolist.music.constants.VolumeBoosterGainKey
import com.metrolist.music.constants.VolumeBoosterLevel
import com.metrolist.music.playback.audio.SmartVolumeBoosterAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates [SmartVolumeBoosterAudioProcessor] instances across ExoPlayer instances
 * to provide safe, adaptive volume boosting for quiet tracks without clipping or hardware conflicts.
 */
@Singleton
@OptIn(UnstableApi::class)
class SmartVolumeBooster @Inject constructor() {

    companion object {
        private const val TAG = "SmartVolumeBooster"
        private const val MAX_BOOST_DB = 12.0f
    }

    private val processors = CopyOnWriteArrayList<SmartVolumeBoosterAudioProcessor>()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _boostLevel = MutableStateFlow(VolumeBoosterLevel.BALANCED)
    val boostLevel: StateFlow<VolumeBoosterLevel> = _boostLevel.asStateFlow()

    private var customMaxBoostDb: Float? = null

    @Volatile
    private var directBypassEnabled: Boolean = false

    fun addAudioProcessor(processor: SmartVolumeBoosterAudioProcessor) {
        if (!processors.contains(processor)) {
            processors.add(processor)
        }
        applyToProcessor(processor)
        Timber.tag(TAG).d("Added SmartVolumeBoosterAudioProcessor (total=%d)", processors.size)
    }

    fun removeAudioProcessor(processor: SmartVolumeBoosterAudioProcessor) {
        processor.enabled = false
        processors.remove(processor)
        Timber.tag(TAG).d("Removed SmartVolumeBoosterAudioProcessor (total=%d)", processors.size)
    }

    fun setConfig(enabled: Boolean, level: VolumeBoosterLevel) {
        customMaxBoostDb = null
        _enabled.value = enabled
        _boostLevel.value = level
        processors.forEach(::applyToProcessor)
        Timber.tag(TAG).d("SmartVolumeBooster config updated: enabled=%s, level=%s", enabled, level)
    }

    fun setDirectBypass(bypass: Boolean) {
        if (directBypassEnabled == bypass) return
        directBypassEnabled = bypass
        processors.forEach(::applyToProcessor)
        Timber.tag(TAG).d("SmartVolumeBooster direct bypass=%s", bypass)
    }

    /**
     * Backward-compatible percentage control (0% = disabled, 1..100% = up to +12 dB adaptive boost).
     */
    fun applyGainPercent(gainPercent: Int) {
        val clamped = gainPercent.coerceIn(0, 100)
        if (clamped == 0) {
            customMaxBoostDb = null
            _enabled.value = false
            processors.forEach(::applyToProcessor)
            return
        }

        val mappedLevel = when {
            clamped <= 34 -> VolumeBoosterLevel.GENTLE
            clamped <= 67 -> VolumeBoosterLevel.BALANCED
            else -> VolumeBoosterLevel.STRONG
        }
        customMaxBoostDb = (clamped / 100f) * MAX_BOOST_DB
        _enabled.value = true
        _boostLevel.value = mappedLevel
        processors.forEach(::applyToProcessor)
    }

    fun resolveConfigFromPreferences(prefs: Preferences): Pair<Boolean, VolumeBoosterLevel> {
        val explicitEnabled = prefs[SmartVolumeBoosterEnabledKey]
        val legacyGain = prefs[VolumeBoosterGainKey] ?: 0
        val resolvedEnabled = explicitEnabled ?: (legacyGain > 0)

        val storedLevelName = prefs[SmartVolumeBoosterLevelKey]
        val resolvedLevel = if (storedLevelName != null) {
            VolumeBoosterLevel.entries.find { it.name == storedLevelName } ?: VolumeBoosterLevel.BALANCED
        } else if (explicitEnabled == null && legacyGain > 0) {
            when {
                legacyGain <= 34 -> VolumeBoosterLevel.GENTLE
                legacyGain <= 67 -> VolumeBoosterLevel.BALANCED
                else -> VolumeBoosterLevel.STRONG
            }
        } else {
            VolumeBoosterLevel.BALANCED
        }
        return resolvedEnabled to resolvedLevel
    }

    fun release() {
        processors.forEach { it.enabled = false }
        processors.clear()
    }

    private fun applyToProcessor(processor: SmartVolumeBoosterAudioProcessor) {
        val level = _boostLevel.value
        processor.maxBoostDb = (customMaxBoostDb ?: level.maxBoostDb).coerceIn(0f, MAX_BOOST_DB)
        processor.targetRmsDbfs = level.targetRmsDbfs
        processor.enabled = !directBypassEnabled && _enabled.value
    }
}
