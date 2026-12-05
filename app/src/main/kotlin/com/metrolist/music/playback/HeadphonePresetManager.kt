/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import com.metrolist.music.constants.AutoEqEnabledKey
import com.metrolist.music.constants.AutoHeadphonePresetKey
import com.metrolist.music.eq.SargamAudioEngine
import com.metrolist.music.eq.SargamSoundMode
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Monitors headphone and Bluetooth audio connection events, automatically switching
 * Sargam Audio Engine sound modes based on user preferences when Advanced AutoEQ is disabled.
 */
@Singleton
class HeadphonePresetManager @Inject constructor(
    private val sargamAudioEngine: SargamAudioEngine
) {

    companion object {
        private const val TAG = "HeadphonePresetManager"
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var isRegistered = false

    private val headphoneReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AudioManager.ACTION_HEADSET_PLUG -> {
                    val state = intent.getIntExtra("state", -1)
                    if (state == 1) {
                        Timber.tag(TAG).d("Wired headset connected")
                        onHeadphonesConnected(context)
                    }
                }
                "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED" -> {
                    val state = intent.getIntExtra("android.bluetooth.profile.extra.STATE", -1)
                    if (state == 2 /* STATE_CONNECTED */) {
                        Timber.tag(TAG).d("Bluetooth audio device connected")
                        onHeadphonesConnected(context)
                    }
                }
            }
        }
    }

    fun register(context: Context) {
        if (isRegistered) return
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction("android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED")
        }
        context.registerReceiver(headphoneReceiver, filter)
        isRegistered = true
        Timber.tag(TAG).d("Headphone preset manager registered")
    }

    fun unregister(context: Context) {
        if (!isRegistered) return
        try {
            context.unregisterReceiver(headphoneReceiver)
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Error unregistering headphone receiver")
        }
        isRegistered = false
    }

    private fun onHeadphonesConnected(context: Context) {
        scope.launch {
            val prefs = context.dataStore.data.firstOrNull() ?: return@launch
            if (prefs[AutoEqEnabledKey] == true) {
                Timber.tag(TAG).d("Skipping legacy Auto Headphone Preset because Advanced AutoEQ is enabled")
                return@launch
            }

            val configuredPreset = prefs[AutoHeadphonePresetKey]

            if (!configuredPreset.isNullOrBlank() && configuredPreset != "DISABLED") {
                try {
                    val soundMode = SargamSoundMode.valueOf(configuredPreset)
                    sargamAudioEngine.setSoundMode(soundMode)
                    Timber.tag(TAG).i("Auto-switched Sargam Sound Mode to %s on headphone connect", soundMode.displayName)
                } catch (e: Exception) {
                    Timber.tag(TAG).w(e, "Unknown headphone preset: %s", configuredPreset)
                }
            }
        }
    }
}
