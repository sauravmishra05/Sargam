/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.constants.AutoEqSelectionMode
import com.metrolist.music.eq.AutoEQManager
import com.metrolist.music.eq.AutoEqUiState
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.eq.data.SavedEQProfile
import com.metrolist.music.utils.dataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AutoEqSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val autoEQManager: AutoEQManager,
    eqProfileRepository: EQProfileRepository,
) : ViewModel() {

    val state: StateFlow<AutoEqUiState> = autoEQManager.state
    val savedProfiles: StateFlow<List<SavedEQProfile>> = eqProfileRepository.profiles

    init {
        viewModelScope.launch {
            val prefs = context.dataStore.data.first()
            autoEQManager.initialize(context, prefs)

            context.dataStore.data
                .map { AutoEQManager.configFromPreferences(it) }
                .distinctUntilChanged()
                .collect { config ->
                    autoEQManager.updateConfig(config)
                }
        }
    }

    fun refreshDevices() {
        autoEQManager.refreshConnectedDevices(context)
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch {
            autoEQManager.setEnabled(context, enabled)
        }
    }

    fun setSelectionMode(mode: AutoEqSelectionMode) {
        viewModelScope.launch {
            autoEQManager.setSelectionMode(context, mode)
        }
    }

    fun setManualOverride(profileRefId: String, switchToManual: Boolean = true) {
        viewModelScope.launch {
            autoEQManager.setManualOverride(context, profileRefId, switchToManual)
        }
    }

    fun setDeviceBinding(deviceKey: String, profileRefId: String?) {
        viewModelScope.launch {
            autoEQManager.setDeviceBinding(context, deviceKey, profileRefId)
        }
    }

    fun resetToDefault() {
        viewModelScope.launch {
            autoEQManager.resetToDefault(context)
        }
    }
}
