package com.metrolist.music.ui.screens.equalizer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.SargamAudioEngine
import com.metrolist.music.eq.SargamSoundMode
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.eq.data.ParametricEQParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.InputStream
import javax.inject.Inject

/**
 * ViewModel for EQ Screen
 * Manages Sargam Audio Engine sound modes, custom 10-band sliders, and AutoEQ profiles
 */
@HiltViewModel
class EQViewModel @Inject constructor(
    val sargamAudioEngine: SargamAudioEngine,
    private val eqProfileRepository: EQProfileRepository,
    private val equalizerService: EqualizerService
) : ViewModel() {

    private val _state = MutableStateFlow(EQState())
    val state: StateFlow<EQState> = _state.asStateFlow()

    init {
        observeAudioEngine()
        loadProfiles()
    }

    private fun observeAudioEngine() {
        viewModelScope.launch {
            combine(
                sargamAudioEngine.engineEnabled,
                sargamAudioEngine.currentMode,
                sargamAudioEngine.customBands,
                sargamAudioEngine.stereoWidth,
                sargamAudioEngine.hardwareAttached
            ) { enabled, mode, customBands, stereoWidth, hwAttached ->
                EQState(
                    engineEnabled = enabled,
                    currentMode = mode,
                    activeBands = sargamAudioEngine.createActiveBands(),
                    customBandGains = customBands.toList(),
                    stereoWidth = stereoWidth,
                    isHardwareAttached = hwAttached,
                    profiles = _state.value.profiles,
                    activeProfileId = _state.value.activeProfileId,
                    importStatus = _state.value.importStatus,
                    error = _state.value.error
                )
            }.collect { updatedState ->
                _state.value = updatedState
            }
        }
    }

    private fun loadProfiles() {
        viewModelScope.launch {
            eqProfileRepository.profiles.collect { _ ->
                val sortedProfiles = eqProfileRepository.getSortedProfiles()
                _state.update { it.copy(profiles = sortedProfiles) }
            }
        }

        viewModelScope.launch {
            eqProfileRepository.activeProfile.collect { activeProfile ->
                _state.update { it.copy(activeProfileId = activeProfile?.id) }
            }
        }
    }

    fun setEngineEnabled(enabled: Boolean) {
        sargamAudioEngine.setEngineEnabled(enabled)
    }

    fun setSoundMode(mode: SargamSoundMode) {
        sargamAudioEngine.setSoundMode(mode)
    }

    fun setCustomBandGain(bandIndex: Int, gainDb: Float) {
        sargamAudioEngine.setCustomBandGain(bandIndex, gainDb)
    }

    fun setStereoWidth(width: Double) {
        sargamAudioEngine.setStereoWidth(width)
    }

    fun selectProfile(profileId: String?) {
        viewModelScope.launch {
            if (profileId == null) {
                sargamAudioEngine.setEngineEnabled(false)
                equalizerService.disable()
                eqProfileRepository.setActiveProfile(null)
            } else {
                val profile = _state.value.profiles.find { it.id == profileId }
                if (profile != null) {
                    sargamAudioEngine.setEngineEnabled(true)
                    val result = equalizerService.applyProfile(profile)
                    result.onSuccess {
                        eqProfileRepository.setActiveProfile(profileId)
                    }.onFailure { e ->
                        _state.update { it.copy(error = e.message ?: "Unknown error") }
                    }
                }
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch {
            eqProfileRepository.deleteProfile(profileId)
        }
    }

    fun importCustomProfile(
        fileName: String,
        inputStream: InputStream,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val content = inputStream.bufferedReader().use { it.readText() }
                inputStream.close()

                val parametricEQ = ParametricEQParser.parseText(content)
                val validationErrors = ParametricEQParser.validate(parametricEQ)
                if (validationErrors.isNotEmpty()) {
                    onError(Exception("Invalid EQ file: ${validationErrors.first()}"))
                    return@launch
                }

                val profileName = fileName.removeSuffix(".txt")
                eqProfileRepository.importCustomProfile(profileName, parametricEQ)

                _state.update { it.copy(importStatus = "Successfully imported $profileName") }
                onSuccess()
            } catch (e: Exception) {
                onError(Exception("Failed to import EQ profile: ${e.message}"))
            }
        }
    }
}
