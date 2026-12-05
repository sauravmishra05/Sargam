package com.metrolist.music.ui.screens.equalizer

import com.metrolist.music.eq.SargamSoundMode
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile

/**
 * UI State for EQ Screen
 */
data class EQState(
    val engineEnabled: Boolean = false,
    val currentMode: SargamSoundMode = SargamSoundMode.SARGAM_IMMERSIVE,
    val activeBands: List<ParametricEQBand> = emptyList(),
    val customBandGains: List<Float> = List(10) { 0f },
    val stereoWidth: Double = 1.0,
    val isHardwareAttached: Boolean = false,
    val profiles: List<SavedEQProfile> = emptyList(),
    val activeProfileId: String? = null,
    val importStatus: String? = null,
    val error: String? = null
)
