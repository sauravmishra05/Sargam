package com.metrolist.music.eq

import android.content.Context
import android.media.AudioDeviceInfo
import androidx.datastore.preferences.core.edit
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.AutoEqSelectionMode
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AutoEQManagerTest {

    private lateinit var context: Context
    private lateinit var equalizerService: EqualizerService
    private lateinit var sargamAudioEngine: SargamAudioEngine
    private lateinit var eqProfileRepository: EQProfileRepository
    private lateinit var autoEQManager: AutoEQManager
    private lateinit var processor: CustomEqualizerAudioProcessor

    private val sonyOratoryProfile = SavedEQProfile(
        id = "sony_xm4_oratory",
        name = "Sony WH-1000XM4",
        deviceModel = "Sony WH-1000XM4",
        bands = listOf(
            ParametricEQBand(105.0, -4.5, 0.7, FilterType.LSC, true),
            ParametricEQBand(3000.0, 2.8, 1.4, FilterType.PK, true),
        ),
        preamp = -3.0,
        source = "oratory1990",
        rig = "HMS II.3",
        isCustom = true,
    )

    private val sonyCrinacleProfile = SavedEQProfile(
        id = "sony_xm4_crinacle",
        name = "Sony WH-1000XM4",
        deviceModel = "Sony WH-1000XM4",
        bands = listOf(
            ParametricEQBand(120.0, -3.2, 0.8, FilterType.PK, true),
        ),
        preamp = -2.0,
        source = "crinacle",
        rig = "GRAS 43AG-7",
        isCustom = true,
    )

    private val sennheiserProfile = SavedEQProfile(
        id = "sennheiser_hd560s",
        name = "Sennheiser HD 560S",
        deviceModel = "Sennheiser HD 560S",
        bands = listOf(
            ParametricEQBand(60.0, 3.5, 0.7, FilterType.LSC, true),
            ParametricEQBand(4500.0, -2.5, 2.0, FilterType.PK, true),
        ),
        preamp = -3.5,
        source = "oratory1990",
        rig = "HMS II.3",
        isCustom = true,
    )

    @Before
    fun setup() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("sargam_audio_engine", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("nanosonic_eq_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.dataStore.edit { it.clear() }

        equalizerService = EqualizerService()
        processor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        equalizerService.addAudioProcessor(processor)

        sargamAudioEngine = SargamAudioEngine(context, equalizerService)
        eqProfileRepository = EQProfileRepository(context)
        eqProfileRepository.saveProfiles(listOf(sonyCrinacleProfile, sonyOratoryProfile, sennheiserProfile))

        autoEQManager = AutoEQManager(sargamAudioEngine, equalizerService, eqProfileRepository)
    }

    @After
    fun tearDown() {
        autoEQManager.release()
    }

    @Test
    fun `device detection prioritizes USB then Bluetooth A2DP over SCO then Wired then Speaker`() {
        val speaker = DetectedAudioDevice(
            deviceKey = "speaker:builtin",
            name = "Built-in Speaker",
            typeLabel = "Built-in Speaker",
            category = AudioOutputCategory.SPEAKER,
            isRouteReliable = false,
            rawType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        val wired = DetectedAudioDevice(
            deviceKey = "wired:generic",
            name = "Wired Headphones",
            typeLabel = "Wired Headphones",
            category = AudioOutputCategory.WIRED,
            isRouteReliable = false,
            rawType = AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )
        val btSco = DetectedAudioDevice(
            deviceKey = "bluetooth:wh 1000xm4",
            name = "WH-1000XM4",
            typeLabel = "Audio Output",
            category = AudioOutputCategory.BLUETOOTH,
            isRouteReliable = false,
            rawType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )
        val btA2dp = DetectedAudioDevice(
            deviceKey = "bluetooth:wh 1000xm4",
            name = "WH-1000XM4",
            typeLabel = "Bluetooth Audio (A2DP)",
            category = AudioOutputCategory.BLUETOOTH,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
        val usbDac = DetectedAudioDevice(
            deviceKey = "usb:sennheiser hd 560s",
            name = "Sennheiser HD 560S",
            typeLabel = "USB DAC / Audio Device",
            category = AudioOutputCategory.USB,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_USB_DEVICE,
        )

        assertEquals(speaker, AutoEQManager.selectPrimaryOutputDevice(listOf(speaker)))
        assertEquals(wired, AutoEQManager.selectPrimaryOutputDevice(listOf(speaker, wired)))
        assertEquals(btA2dp, AutoEQManager.selectPrimaryOutputDevice(listOf(speaker, wired, btSco, btA2dp)))
        assertEquals(usbDac, AutoEQManager.selectPrimaryOutputDevice(listOf(speaker, wired, btA2dp, usbDac)))
        assertEquals(AudioOutputCategory.UNAVAILABLE, AutoEQManager.selectPrimaryOutputDevice(emptyList()).category)
    }

    @Test
    fun `profile selection matches verified headphone measurements accurately and ignores generic names`() {
        val btXm4 = DetectedAudioDevice(
            deviceKey = "bluetooth:wh 1000xm4",
            name = "LE-WH-1000XM4 (Stereo)",
            typeLabel = "Bluetooth Audio (A2DP)",
            category = AudioOutputCategory.BLUETOOTH,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )

        val matched = autoEQManager.findBestMatchingProfile(btXm4, eqProfileRepository.getAllProfiles())
        assertNotNull(matched)
        assertEquals("sony_xm4_oratory", matched!!.id)

        // Brand-only ambiguous name must not false-match
        val brandOnly = btXm4.copy(name = "Sony", deviceKey = "bluetooth:sony")
        assertNull(autoEQManager.findBestMatchingProfile(brandOnly, eqProfileRepository.getAllProfiles()))

        // Generic Bluetooth name must not match
        val genericBt = btXm4.copy(name = "Bluetooth Audio", deviceKey = "bluetooth:bluetooth audio")
        assertNull(autoEQManager.findBestMatchingProfile(genericBt, eqProfileRepository.getAllProfiles()))
    }

    @Test
    fun `automatic profile switching preserves manual EQ bands and presets`() {
        sargamAudioEngine.setEngineEnabled(true)
        sargamAudioEngine.setSoundMode(SargamSoundMode.CUSTOM)
        sargamAudioEngine.setCustomBandGain(0, 5.5f)
        sargamAudioEngine.setCustomBandGain(5, -3.0f)
        val expectedManualBands = sargamAudioEngine.customBands.value.copyOf()

        val xm4 = DetectedAudioDevice(
            deviceKey = "bluetooth:wh 1000xm4",
            name = "WH-1000XM4",
            typeLabel = "Bluetooth Audio (A2DP)",
            category = AudioOutputCategory.BLUETOOTH,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
        val hd560s = DetectedAudioDevice(
            deviceKey = "usb:sennheiser hd 560s",
            name = "Sennheiser HD 560S",
            typeLabel = "USB DAC / Audio Device",
            category = AudioOutputCategory.USB,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_USB_DEVICE,
        )

        autoEQManager.updateConfig(AutoEqConfig(enabled = true, selectionMode = AutoEqSelectionMode.AUTOMATIC), smoothTransition = false)
        autoEQManager.updateDetectedDevice(xm4, smoothTransition = false)

        assertEquals(AutoEqCalibrationStatus.CALIBRATED_VERIFIED, autoEQManager.state.value.calibrationStatus)
        assertEquals("Sony WH-1000XM4", autoEQManager.state.value.activeProfileName)
        assertTrue(equalizerService.hasAutoEqOverride())

        autoEQManager.updateDetectedDevice(hd560s, smoothTransition = false)
        assertEquals(AutoEqCalibrationStatus.CALIBRATED_VERIFIED, autoEQManager.state.value.calibrationStatus)
        assertEquals("Sennheiser HD 560S", autoEQManager.state.value.activeProfileName)

        // Manual sliders and CUSTOM mode must remain completely intact
        assertEquals(SargamSoundMode.CUSTOM, sargamAudioEngine.currentMode.value)
        assertArrayEquals(expectedManualBands, sargamAudioEngine.customBands.value, 0.001f)
    }

    @Test
    fun `bluetooth disconnection reverts cleanly to preserved manual EQ without inventing profile`() {
        sargamAudioEngine.setEngineEnabled(true)
        sargamAudioEngine.setSoundMode(SargamSoundMode.CRYSTAL_VOCALS)

        val xm4 = DetectedAudioDevice(
            deviceKey = "bluetooth:wh 1000xm4",
            name = "WH-1000XM4",
            typeLabel = "Bluetooth Audio (A2DP)",
            category = AudioOutputCategory.BLUETOOTH,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
        val speaker = DetectedAudioDevice(
            deviceKey = "speaker:builtin",
            name = "Built-in Speaker",
            typeLabel = "Built-in Speaker",
            category = AudioOutputCategory.SPEAKER,
            isRouteReliable = false,
            rawType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )

        autoEQManager.updateConfig(AutoEqConfig(enabled = true), smoothTransition = false)
        autoEQManager.updateDetectedDevice(xm4, smoothTransition = false)
        assertTrue(autoEQManager.state.value.isOverridingEq)
        assertEquals("Sony WH-1000XM4", autoEQManager.state.value.activeProfileName)

        // Simulate Bluetooth disconnect -> fallback to Built-in Speaker
        autoEQManager.updateDetectedDevice(speaker, smoothTransition = false)
        assertFalse(autoEQManager.state.value.isOverridingEq)
        assertNull(autoEQManager.state.value.activeProfileName)
        assertEquals(AutoEqCalibrationStatus.UNSUPPORTED_DEVICE, autoEQManager.state.value.calibrationStatus)
        assertFalse(equalizerService.hasAutoEqOverride())
        assertTrue(equalizerService.isEnabled())
        assertEquals(SargamSoundMode.CRYSTAL_VOCALS, sargamAudioEngine.currentMode.value)

        // Reconnect Bluetooth -> re-applies Sony WH-1000XM4 automatically
        autoEQManager.updateDetectedDevice(xm4, smoothTransition = false)
        assertTrue(autoEQManager.state.value.isOverridingEq)
        assertEquals("Sony WH-1000XM4", autoEQManager.state.value.activeProfileName)
    }

    @Test
    fun `manual override and per-device binding take precedence and revert on return to automatic`() {
        val xm4 = DetectedAudioDevice(
            deviceKey = "bluetooth:wh 1000xm4",
            name = "WH-1000XM4",
            typeLabel = "Bluetooth Audio (A2DP)",
            category = AudioOutputCategory.BLUETOOTH,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
        val wired = DetectedAudioDevice(
            deviceKey = "wired:generic",
            name = "Wired Headphones",
            typeLabel = "Wired Headphones",
            category = AudioOutputCategory.WIRED,
            isRouteReliable = false,
            rawType = AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )

        autoEQManager.updateDetectedDevice(xm4, smoothTransition = false)
        autoEQManager.updateConfig(
            AutoEqConfig(
                enabled = true,
                selectionMode = AutoEqSelectionMode.MANUAL,
                manualProfileId = "${AutoEQManager.PROFILE_REF_MODE_PREFIX}${SargamSoundMode.DEEP_BASS.name}",
            ),
            smoothTransition = false,
        )
        assertEquals(AutoEqCalibrationStatus.MANUAL_OVERRIDE, autoEQManager.state.value.calibrationStatus)
        assertEquals(SargamSoundMode.DEEP_BASS.displayName, autoEQManager.state.value.activeProfileName)

        // Switch to Flat bypass in Manual mode
        autoEQManager.updateConfig(
            AutoEqConfig(
                enabled = true,
                selectionMode = AutoEqSelectionMode.MANUAL,
                manualProfileId = AutoEQManager.PROFILE_REF_FLAT,
            ),
            smoothTransition = false,
        )
        assertEquals("Flat / Bypass (0 dB)", autoEQManager.state.value.activeProfileName)

        // Return to Automatic with a per-device binding on generic wired jack
        autoEQManager.updateDetectedDevice(wired, smoothTransition = false)
        autoEQManager.updateConfig(
            AutoEqConfig(
                enabled = true,
                selectionMode = AutoEqSelectionMode.AUTOMATIC,
                deviceBindings = mapOf("wired:generic" to "${AutoEQManager.PROFILE_REF_SAVED_PREFIX}${sennheiserProfile.id}"),
            ),
            smoothTransition = false,
        )
        assertEquals(AutoEqCalibrationStatus.USER_DEVICE_BOUND, autoEQManager.state.value.calibrationStatus)
        assertEquals("Sennheiser HD 560S", autoEQManager.state.value.activeProfileName)
    }

    @Test
    fun `unsupported or unverified devices never get unverified EQ profiles applied`() {
        val unknownBt = DetectedAudioDevice(
            deviceKey = "bluetooth:unknown xyz buds",
            name = "Unknown XYZ Buds",
            typeLabel = "Bluetooth Audio (A2DP)",
            category = AudioOutputCategory.BLUETOOTH,
            isRouteReliable = true,
            rawType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
        val genericWired = DetectedAudioDevice(
            deviceKey = "wired:generic",
            name = "Wired Headphones",
            typeLabel = "Wired Headphones",
            category = AudioOutputCategory.WIRED,
            isRouteReliable = false,
            rawType = AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )

        autoEQManager.updateConfig(AutoEqConfig(enabled = true, selectionMode = AutoEqSelectionMode.AUTOMATIC), smoothTransition = false)

        autoEQManager.updateDetectedDevice(unknownBt, smoothTransition = false)
        assertEquals(AutoEqCalibrationStatus.NO_VERIFIED_PROFILE, autoEQManager.state.value.calibrationStatus)
        assertFalse(autoEQManager.state.value.isOverridingEq)
        assertNull(autoEQManager.state.value.activeProfileName)

        autoEQManager.updateDetectedDevice(genericWired, smoothTransition = false)
        assertEquals(AutoEqCalibrationStatus.UNSUPPORTED_DEVICE, autoEQManager.state.value.calibrationStatus)
        assertFalse(autoEQManager.state.value.isOverridingEq)
        assertNull(autoEQManager.state.value.activeProfileName)
    }

    @Test
    fun `preferences persist across DataStore updates and resetToDefault clears all overrides`() = runBlocking {
        autoEQManager.setEnabled(context, true)
        autoEQManager.setManualOverride(context, "${AutoEQManager.PROFILE_REF_SAVED_PREFIX}${sonyOratoryProfile.id}", switchToManual = true)
        autoEQManager.setDeviceBinding(context, "bluetooth:wh 1000xm4", "${AutoEQManager.PROFILE_REF_SAVED_PREFIX}${sonyOratoryProfile.id}")

        val persisted = AutoEQManager.configFromPreferences(context.dataStore.data.first())
        assertTrue(persisted.enabled)
        assertEquals(AutoEqSelectionMode.MANUAL, persisted.selectionMode)
        assertEquals("${AutoEQManager.PROFILE_REF_SAVED_PREFIX}${sonyOratoryProfile.id}", persisted.manualProfileId)
        assertEquals(
            "${AutoEQManager.PROFILE_REF_SAVED_PREFIX}${sonyOratoryProfile.id}",
            persisted.deviceBindings["bluetooth:wh 1000xm4"],
        )

        autoEQManager.updateConfig(persisted, smoothTransition = false)
        assertTrue(autoEQManager.state.value.isOverridingEq)

        autoEQManager.resetToDefault(context)
        val resetPrefs = AutoEQManager.configFromPreferences(context.dataStore.data.first())
        assertFalse(resetPrefs.enabled)
        assertEquals(AutoEqSelectionMode.AUTOMATIC, resetPrefs.selectionMode)
        assertEquals("", resetPrefs.manualProfileId)
        assertTrue(resetPrefs.deviceBindings.isEmpty())

        autoEQManager.updateConfig(resetPrefs, smoothTransition = false)
        assertEquals(AutoEqCalibrationStatus.DISABLED, autoEQManager.state.value.calibrationStatus)
        assertFalse(autoEQManager.state.value.isOverridingEq)
    }
}
