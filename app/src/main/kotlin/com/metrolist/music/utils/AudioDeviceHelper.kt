/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

data class AudioOutputDeviceInfo(
    val deviceName: String,
    val deviceTypeLabel: String,
    val isUsbDac: Boolean,
    val isBluetooth: Boolean,
    val isRouteConfirmed: Boolean,
    val supportedSampleRatesLabel: String,
    val supportedChannelCountsLabel: String,
)

object AudioDeviceHelper {

    fun formatSampleRates(sampleRates: IntArray?): String {
        if (sampleRates == null || sampleRates.isEmpty()) {
            return "Not reported by device"
        }
        return sampleRates.sorted().joinToString(", ") { "${it / 1000.0} kHz" }
    }

    fun formatChannelCounts(channelCounts: IntArray?): String {
        if (channelCounts == null || channelCounts.isEmpty()) {
            return "Not reported by device"
        }
        return channelCounts.sorted().joinToString(", ") { "$it ch" }
    }

    fun getDeviceTypeLabel(type: Int): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (type == AudioDeviceInfo.TYPE_BLE_HEADSET) return "Bluetooth LE Audio Headset"
            if (type == AudioDeviceInfo.TYPE_BLE_SPEAKER) return "Bluetooth LE Audio Speaker"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == AudioDeviceInfo.TYPE_HEARING_AID) {
            return "Hearing Aid"
        }
        return when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in Speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Built-in Earpiece"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Audio (A2DP)"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth Audio (SCO)"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB DAC / Audio Device"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB Accessory"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI Output"
            AudioDeviceInfo.TYPE_LINE_ANALOG -> "Analog Line Out"
            else -> "Audio Output"
        }
    }

    internal fun unavailableOutputDeviceInfo(): AudioOutputDeviceInfo =
        AudioOutputDeviceInfo(
            deviceName = "Output route unavailable",
            deviceTypeLabel = "Output route unavailable",
            isUsbDac = false,
            isBluetooth = false,
            isRouteConfirmed = false,
            supportedSampleRatesLabel = "Not reported by device",
            supportedChannelCountsLabel = "Not reported by device",
        )

    internal fun selectActiveOutputDevice(
        devices: Array<AudioDeviceInfo>,
        confirmedActiveDevice: AudioDeviceInfo?,
    ): Pair<AudioDeviceInfo?, Boolean> {
        if (confirmedActiveDevice != null) {
            return confirmedActiveDevice to true
        }
        if (devices.size == 1) {
            return devices[0] to true
        }
        return null to false
    }

    fun getActiveOutputDeviceInfo(
        context: Context,
        confirmedActiveDevice: AudioDeviceInfo? = null,
    ): AudioOutputDeviceInfo? {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        if (devices.isEmpty() && confirmedActiveDevice == null) {
            return unavailableOutputDeviceInfo()
        }

        // Only report a route when AudioTrack confirmed it, or when there is a single unambiguous output device.
        val (activeDevice, isConfirmed) = selectActiveOutputDevice(devices, confirmedActiveDevice)

        if (activeDevice == null) {
            return unavailableOutputDeviceInfo()
        }

        val type = activeDevice.type
        val isUsb = type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY

        val isBt = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == AudioDeviceInfo.TYPE_HEARING_AID)

        val typeLabel = getDeviceTypeLabel(type)
        val name = runCatching { activeDevice.productName?.toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: typeLabel
        val sampleRates = runCatching { activeDevice.sampleRates }.getOrNull()
        val channelCounts = runCatching { activeDevice.channelCounts }.getOrNull()

        return AudioOutputDeviceInfo(
            deviceName = name,
            deviceTypeLabel = typeLabel,
            isUsbDac = isUsb,
            isBluetooth = isBt,
            isRouteConfirmed = isConfirmed,
            supportedSampleRatesLabel = formatSampleRates(sampleRates),
            supportedChannelCountsLabel = formatChannelCounts(channelCounts),
        )
    }
}
