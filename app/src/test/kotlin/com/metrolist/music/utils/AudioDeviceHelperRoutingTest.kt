/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AudioDeviceHelperRoutingTest {

    private lateinit var context: Context
    private lateinit var audioManager: AudioManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    @Test
    fun `multiple output devices without confirmed route return unavailable instead of guessing`() {
        val speaker = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            .build()
        val usbDac = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_USB_DEVICE)
            .build()

        Shadows.shadowOf(audioManager).setOutputDevices(listOf(speaker, usbDac))

        val info = AudioDeviceHelper.getActiveOutputDeviceInfo(context, confirmedActiveDevice = null)
        assertNotNull(info)
        assertFalse(info!!.isRouteConfirmed)
        assertEquals("Output route unavailable", info.deviceName)
        assertEquals("Output route unavailable", info.deviceTypeLabel)
        assertEquals("Not reported by device", info.supportedSampleRatesLabel)
        assertEquals("Not reported by device", info.supportedChannelCountsLabel)
    }

    @Test
    fun `confirmed routed device overrides multiple available outputs accurately`() {
        val speaker = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            .build()
        val bt = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            .build()
        val usbDac = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_USB_DEVICE)
            .build()

        Shadows.shadowOf(audioManager).setOutputDevices(listOf(speaker, bt, usbDac))

        val btInfo = AudioDeviceHelper.getActiveOutputDeviceInfo(context, confirmedActiveDevice = bt)!!
        assertTrue(btInfo.isRouteConfirmed)
        assertTrue(btInfo.isBluetooth)
        assertFalse(btInfo.isUsbDac)
        assertEquals("Bluetooth Audio (A2DP)", btInfo.deviceTypeLabel)

        val usbInfo = AudioDeviceHelper.getActiveOutputDeviceInfo(context, confirmedActiveDevice = usbDac)!!
        assertTrue(usbInfo.isRouteConfirmed)
        assertTrue(usbInfo.isUsbDac)
        assertFalse(usbInfo.isBluetooth)
        assertEquals("USB DAC / Audio Device", usbInfo.deviceTypeLabel)
    }

    @Test
    fun `single output device without confirmed route is reported deterministically`() {
        val wired = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            .build()

        Shadows.shadowOf(audioManager).setOutputDevices(listOf(wired))

        val info = AudioDeviceHelper.getActiveOutputDeviceInfo(context, confirmedActiveDevice = null)!!
        assertTrue(info.isRouteConfirmed)
        assertEquals("Wired Headphones", info.deviceTypeLabel)
    }

    @Test
    fun `zero output devices return unavailable`() {
        Shadows.shadowOf(audioManager).setOutputDevices(emptyList())

        val info = AudioDeviceHelper.getActiveOutputDeviceInfo(context, confirmedActiveDevice = null)!!
        assertFalse(info.isRouteConfirmed)
        assertEquals("Output route unavailable", info.deviceName)
    }
}
