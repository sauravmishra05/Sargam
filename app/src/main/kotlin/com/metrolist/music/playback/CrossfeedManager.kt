/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.annotation.OptIn
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.constants.CrossfeedMode
import com.metrolist.music.constants.CrossfeedModeKey
import com.metrolist.music.playback.audio.CrossfeedAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates [CrossfeedAudioProcessor] instances across ExoPlayer instances
 * and resolves persisted [CrossfeedMode] settings cleanly.
 */
@Singleton
@OptIn(UnstableApi::class)
class CrossfeedManager @Inject constructor() {

    companion object {
        private const val TAG = "CrossfeedManager"
    }

    private val processors = CopyOnWriteArrayList<CrossfeedAudioProcessor>()

    private val _mode = MutableStateFlow(CrossfeedMode.OFF)
    val mode: StateFlow<CrossfeedMode> = _mode.asStateFlow()

    @Volatile
    private var directBypassEnabled: Boolean = false

    fun addAudioProcessor(processor: CrossfeedAudioProcessor) {
        if (!processors.contains(processor)) {
            processors.add(processor)
        }
        val effectiveMode = if (directBypassEnabled) CrossfeedMode.OFF else _mode.value
        processor.setMode(effectiveMode, smoothTransition = false)
        Timber.tag(TAG).d("Added CrossfeedAudioProcessor (total=%d, mode=%s, bypass=%s)", processors.size, effectiveMode, directBypassEnabled)
    }

    fun removeAudioProcessor(processor: CrossfeedAudioProcessor) {
        processor.setMode(CrossfeedMode.OFF, smoothTransition = false)
        processors.remove(processor)
        Timber.tag(TAG).d("Removed CrossfeedAudioProcessor (total=%d)", processors.size)
    }

    fun setMode(mode: CrossfeedMode) {
        val effectiveMode = if (directBypassEnabled) CrossfeedMode.OFF else mode
        if ((_mode.value == mode) && processors.all { it.mode == effectiveMode }) return
        _mode.value = mode
        processors.forEach { it.mode = effectiveMode }
        Timber.tag(TAG).d("CrossfeedManager mode updated: %s (effective=%s)", mode, effectiveMode)
    }

    fun setDirectBypass(bypass: Boolean) {
        if (directBypassEnabled == bypass) return
        directBypassEnabled = bypass
        val effectiveMode = if (bypass) CrossfeedMode.OFF else _mode.value
        processors.forEach { it.mode = effectiveMode }
        Timber.tag(TAG).d("CrossfeedManager direct bypass=%s (effective=%s)", bypass, effectiveMode)
    }

    fun resolveModeFromPreferences(prefs: Preferences): CrossfeedMode {
        val stored = prefs[CrossfeedModeKey] ?: return CrossfeedMode.OFF
        return CrossfeedMode.entries.find { it.name == stored } ?: CrossfeedMode.OFF
    }

    fun release() {
        processors.forEach { it.setMode(CrossfeedMode.OFF, smoothTransition = false) }
        processors.clear()
    }
}
