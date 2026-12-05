package com.metrolist.music.utils

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDeviceHelperTest {

    @Test
    fun `formatSampleRates formats array or returns Not reported by device`() {
        val emptyRates = AudioDeviceHelper.formatSampleRates(intArrayOf())
        assertEquals("Not reported by device", emptyRates)

        val nullRates = AudioDeviceHelper.formatSampleRates(null)
        assertEquals("Not reported by device", nullRates)

        val validRates = AudioDeviceHelper.formatSampleRates(intArrayOf(48000, 44100, 96000))
        assertEquals("44.1 kHz, 48.0 kHz, 96.0 kHz", validRates)
    }

    @Test
    fun `formatChannelCounts formats array or returns Not reported by device`() {
        val emptyChannels = AudioDeviceHelper.formatChannelCounts(intArrayOf())
        assertEquals("Not reported by device", emptyChannels)

        val validChannels = AudioDeviceHelper.formatChannelCounts(intArrayOf(2, 1, 6))
        assertEquals("1 ch, 2 ch, 6 ch", validChannels)
    }

    @Test
    fun `getDeviceTypeLabel maps device types accurately`() {
        assertEquals("Built-in Speaker", AudioDeviceHelper.getDeviceTypeLabel(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals("Built-in Earpiece", AudioDeviceHelper.getDeviceTypeLabel(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertEquals("Wired Headphones", AudioDeviceHelper.getDeviceTypeLabel(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals("Bluetooth Audio (A2DP)", AudioDeviceHelper.getDeviceTypeLabel(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals("Bluetooth Audio (SCO)", AudioDeviceHelper.getDeviceTypeLabel(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals("USB DAC / Audio Device", AudioDeviceHelper.getDeviceTypeLabel(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertEquals("Audio Output", AudioDeviceHelper.getDeviceTypeLabel(9999)) // Unknown device type
    }
}
