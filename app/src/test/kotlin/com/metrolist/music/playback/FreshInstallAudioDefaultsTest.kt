package com.metrolist.music.playback

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.AudioNormalizationKey
import com.metrolist.music.constants.AutoEqEnabledKey
import com.metrolist.music.constants.CrossfadeEnabledKey
import com.metrolist.music.constants.CrossfeedMode
import com.metrolist.music.constants.CrossfeedModeKey
import com.metrolist.music.constants.DirectLosslessBypassDspKey
import com.metrolist.music.constants.LoudnessLevel
import com.metrolist.music.constants.ReplayGainMode
import com.metrolist.music.constants.ReplayGainModeKey
import com.metrolist.music.constants.SmartVolumeBoosterEnabledKey
import com.metrolist.music.constants.SmartVolumeBoosterLevelKey
import com.metrolist.music.constants.VolumeBoosterLevel
import com.metrolist.music.eq.AutoEQManager
import com.metrolist.music.eq.EqualizerService
import com.metrolist.music.eq.SargamAudioEngine
import com.metrolist.music.eq.SargamSoundMode
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.playback.audio.CrossfeedAudioProcessor
import com.metrolist.music.playback.audio.SmartVolumeBoosterAudioProcessor
import com.metrolist.music.playback.audio.VolumeNormalizationAudioProcessor
import com.metrolist.music.ui.screens.equalizer.EQState
import com.metrolist.music.utils.AudioQualityCategory
import com.metrolist.music.utils.AudioQualityHelper
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class FreshInstallAudioDefaultsTest {

    private lateinit var context: Context

    @Before
    fun setup() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        clearAllAudioPreferences()
    }

    @After
    fun tearDown() = runBlocking {
        clearAllAudioPreferences()
    }

    private suspend fun clearAllAudioPreferences() {
        context.getSharedPreferences("sargam_audio_engine", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("nanosonic_eq_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.dataStore.edit { it.clear() }
    }

    @Test
    fun `fresh install defaults all seven audio enhancements to OFF for original source sound`() = runBlocking {
        val prefs = context.dataStore.data.first()

        // 1. Equalizer (EQ) / SargamAudioEngine
        val equalizerService = EqualizerService()
        val eqProcessor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        equalizerService.addAudioProcessor(eqProcessor)
        val engine = SargamAudioEngine(context, equalizerService)

        assertFalse("Fresh install EQ engine must be OFF", engine.engineEnabled.value)
        assertFalse("Fresh install EQState must default to OFF", EQState().engineEnabled)
        assertFalse("Fresh install EqualizerService must not be enabled", equalizerService.isEnabled())
        assertFalse("Fresh install EQ AudioProcessor must be bypassed", eqProcessor.isEnabled())
        assertEquals(0.0, engine.getActivePreamp(), 1e-6)
        assertEquals(1.0, engine.getActiveStereoWidth(), 1e-6)
        assertTrue(engine.createActiveBands().none { it.enabled })

        // 2. AutoEQ
        val eqProfileRepository = EQProfileRepository(context)
        val autoEQManager = AutoEQManager(engine, equalizerService, eqProfileRepository)
        autoEQManager.initialize(context, prefs)
        assertFalse("Fresh install AutoEQ config must be OFF", AutoEQManager.configFromPreferences(prefs).enabled)
        assertFalse("Fresh install AutoEQ state must be OFF", autoEQManager.state.value.enabled)
        assertFalse("Fresh install AutoEQ must not override EQ", autoEQManager.state.value.isOverridingEq)
        autoEQManager.release()

        // 3. Smart Volume Booster
        val booster = SmartVolumeBooster()
        val boosterProcessor = SmartVolumeBoosterAudioProcessor()
        booster.addAudioProcessor(boosterProcessor)
        val (boosterEnabled, _) = booster.resolveConfigFromPreferences(prefs)
        booster.setConfig(boosterEnabled, VolumeBoosterLevel.BALANCED)
        assertFalse("Fresh install Smart Volume Booster must be OFF", boosterEnabled)
        assertFalse("Fresh install Smart Volume Booster processor must be OFF", boosterProcessor.enabled)

        // 4. Headphone Crossfeed
        val crossfeedManager = CrossfeedManager()
        val crossfeedProcessor = CrossfeedAudioProcessor()
        crossfeedManager.addAudioProcessor(crossfeedProcessor)
        val crossfeedMode = crossfeedManager.resolveModeFromPreferences(prefs)
        crossfeedManager.setMode(crossfeedMode)
        assertEquals("Fresh install Crossfeed must be OFF", CrossfeedMode.OFF, crossfeedMode)
        assertEquals("Fresh install Crossfeed processor must be OFF", CrossfeedMode.OFF, crossfeedProcessor.mode)

        // 5. ReplayGain
        val replayGainMode = prefs[ReplayGainModeKey].toEnum(ReplayGainMode.OFF)
        assertEquals("Fresh install ReplayGain must be OFF", ReplayGainMode.OFF, replayGainMode)

        // 6. Volume Normalization
        val volumeNormalizationEnabled = prefs[AudioNormalizationKey] ?: false
        assertFalse("Fresh install Volume Normalization must be OFF", volumeNormalizationEnabled)

        val normDecision = ReplayGainHelper.resolveEffectiveNormalization(
            replayGainMode = replayGainMode,
            replayGainMetadata = ReplayGainHelper.ReplayGainMetadata(trackGainDb = -6.0, trackPeak = 0.9),
            volumeNormalizationEnabled = volumeNormalizationEnabled,
            loudnessLevel = LoudnessLevel.BALANCED,
            formatPerceptualLoudnessDb = -10.0,
            formatLoudnessDb = -10.0,
            minVolumeNormGainMb = -1500,
            maxVolumeNormGainMb = 1500,
        )
        assertFalse("Fresh install normalization decision must stay disabled", normDecision.enabled)
        assertEquals(0, normDecision.gainMb)
        assertEquals(ReplayGainHelper.NormalizationSource.NONE, normDecision.source)

        // 7. Smart Crossfade
        val crossfadeEnabled = prefs[CrossfadeEnabledKey] ?: false
        assertFalse("Fresh install Smart Crossfade must be OFF", crossfadeEnabled)
        assertNull(
            SmartCrossfadeHelper.computeCrossfadePlan(
                crossfadeEnabled = crossfadeEnabled,
                requestedDurationMs = 5_000L,
                crossfadeGapless = true,
                isNextItemGapless = false,
                currentDurationMs = 180_000L,
                nextDurationMs = 180_000L,
                currentMediaItemIndex = 0,
                nextMediaItemIndex = 1,
                nextMediaId = "next_track",
                repeatMode = Player.REPEAT_MODE_OFF,
            ),
        )

        // Pipeline summary reflects pure unprocessed audio
        val pipelineStatus = AudioQualityHelper.evaluateAudioPipeline(
            directBypassEnabled = prefs[DirectLosslessBypassDspKey] ?: false,
            eqActive = engine.engineEnabled.value,
            autoEqActive = false,
            normalizationActive = volumeNormalizationEnabled,
            replayGainActive = replayGainMode != ReplayGainMode.OFF,
            smartVolumeBoosterActive = boosterEnabled,
            crossfeedActive = crossfeedMode != CrossfeedMode.OFF,
            skipSilenceActive = false,
            crossfadeActive = crossfadeEnabled,
        )
        assertFalse("No DSP should be active on fresh install", pipelineStatus.isAnyDspActive)
        assertTrue(pipelineStatus.activeDspNames.isEmpty())
    }

    @Test
    fun `existing users saved ON preferences are preserved untouched without reset or overwrite`() = runBlocking {
        // Simulate an existing user who previously saved ON settings across SharedPreferences and DataStore
        val eqPrefs = context.getSharedPreferences("sargam_audio_engine", Context.MODE_PRIVATE)
        eqPrefs.edit()
            .putBoolean("engine_enabled", true)
            .putString("sound_mode", SargamSoundMode.DEEP_BASS.name)
            .commit()

        context.dataStore.edit { prefs ->
            prefs[AutoEqEnabledKey] = true
            prefs[SmartVolumeBoosterEnabledKey] = true
            prefs[SmartVolumeBoosterLevelKey] = VolumeBoosterLevel.STRONG.name
            prefs[CrossfeedModeKey] = CrossfeedMode.HIGH.name
            prefs[ReplayGainModeKey] = ReplayGainMode.ALBUM.name
            prefs[AudioNormalizationKey] = true
            prefs[CrossfadeEnabledKey] = true
        }

        // Re-create services/managers as on app upgrade/launch
        val equalizerService = EqualizerService()
        val eqProcessor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        equalizerService.addAudioProcessor(eqProcessor)
        val engine = SargamAudioEngine(context, equalizerService)

        assertTrue("Existing user EQ ON setting must be preserved", engine.engineEnabled.value)
        assertEquals(SargamSoundMode.DEEP_BASS, engine.currentMode.value)
        assertTrue("Existing user EQ processor must remain active", eqProcessor.isEnabled())
        assertTrue(eqPrefs.getBoolean("engine_enabled", false))
        assertEquals(SargamSoundMode.DEEP_BASS.name, eqPrefs.getString("sound_mode", null))

        val loadedPrefs = context.dataStore.data.first()
        assertTrue("Existing user AutoEQ ON must remain ON", AutoEQManager.configFromPreferences(loadedPrefs).enabled)
        assertEquals(
            true to VolumeBoosterLevel.STRONG,
            SmartVolumeBooster().resolveConfigFromPreferences(loadedPrefs),
        )
        assertEquals(CrossfeedMode.HIGH, CrossfeedManager().resolveModeFromPreferences(loadedPrefs))
        assertEquals(ReplayGainMode.ALBUM, loadedPrefs[ReplayGainModeKey].toEnum(ReplayGainMode.OFF))
        assertTrue("Existing user Volume Normalization ON must remain ON", loadedPrefs[AudioNormalizationKey] ?: false)
        assertTrue("Existing user Crossfade ON must remain ON", loadedPrefs[CrossfadeEnabledKey] ?: false)
    }

    @Test
    fun `user can manually toggle enhancements ON and OFF and choices persist across restart`() = runBlocking {
        // Fresh start: all OFF
        val eqService1 = EqualizerService()
        val engine1 = SargamAudioEngine(context, eqService1)
        assertFalse(engine1.engineEnabled.value)

        // User manually enables EQ + custom mode and other features
        engine1.setEngineEnabled(true)
        engine1.setSoundMode(SargamSoundMode.ROCK)

        context.dataStore.edit { prefs ->
            prefs[AudioNormalizationKey] = true
            prefs[AutoEqEnabledKey] = true
            prefs[SmartVolumeBoosterEnabledKey] = true
            prefs[CrossfeedModeKey] = CrossfeedMode.LOW.name
            prefs[ReplayGainModeKey] = ReplayGainMode.TRACK.name
            prefs[CrossfadeEnabledKey] = true
        }

        // Simulate app restart with brand-new instances
        val eqService2 = EqualizerService()
        val processor2 = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        }
        eqService2.addAudioProcessor(processor2)
        val engine2 = SargamAudioEngine(context, eqService2)
        val restartedPrefs = context.dataStore.data.first()

        assertTrue(engine2.engineEnabled.value)
        assertEquals(SargamSoundMode.ROCK, engine2.currentMode.value)
        assertTrue(processor2.isEnabled())
        assertTrue(restartedPrefs[AudioNormalizationKey] ?: false)
        assertTrue(AutoEQManager.configFromPreferences(restartedPrefs).enabled)
        assertTrue(SmartVolumeBooster().resolveConfigFromPreferences(restartedPrefs).first)
        assertEquals(CrossfeedMode.LOW, CrossfeedManager().resolveModeFromPreferences(restartedPrefs))
        assertEquals(ReplayGainMode.TRACK, restartedPrefs[ReplayGainModeKey].toEnum(ReplayGainMode.OFF))
        assertTrue(restartedPrefs[CrossfadeEnabledKey] ?: false)

        // User manually disables EQ and Volume Normalization, then restarts again
        engine2.setEngineEnabled(false)
        context.dataStore.edit { prefs ->
            prefs[AudioNormalizationKey] = false
        }

        val eqService3 = EqualizerService()
        val engine3 = SargamAudioEngine(context, eqService3)
        val restartedPrefs2 = context.dataStore.data.first()

        assertFalse(engine3.engineEnabled.value)
        assertFalse(eqService3.isEnabled())
        assertFalse(restartedPrefs2[AudioNormalizationKey] ?: true)
    }

    @Test
    fun `lossless classification and direct lossless bypass remain preserved`() = runBlocking {
        val prefs = preferencesOf()
        val directBypassDefault = prefs[DirectLosslessBypassDspKey] ?: false
        assertFalse(directBypassDefault)

        // With fresh install defaults (all DSP OFF), lossless track badge has no "(DSP)" suffix
        val flacInfo = AudioQualityHelper.classifySourceAudioForTrack(
            trackMediaId = "local_audio_1",
            formatMimeType = "audio/flac",
            formatCodec = "flac24",
            formatBitrate = 0,
            formatSampleRate = 96000,
            formatEntityId = "local_audio_1",
            isEqActive = false,
            isNormalizationActive = false,
            isDspActive = false,
        )
        assertEquals(AudioQualityCategory.HI_RES_LOSSLESS, flacInfo.category)
        assertTrue(flacInfo.isLosslessSource)
        assertFalse(flacInfo.isProcessingActive)
        assertEquals("FLAC 24-bit 96.0 kHz", flacInfo.summaryBadgeText)

        // Direct Lossless DSP Bypass disables user-enabled DSP cleanly without discarding saved settings
        val eqService = EqualizerService()
        val eqProcessor = CustomEqualizerAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(96000, 2, C.ENCODING_PCM_24BIT))
        }
        eqService.addAudioProcessor(eqProcessor)
        val engine = SargamAudioEngine(context, eqService)
        engine.setEngineEnabled(true)
        assertTrue(eqProcessor.isEnabled())

        val crossfeedManager = CrossfeedManager()
        val crossfeedProcessor = CrossfeedAudioProcessor()
        crossfeedManager.addAudioProcessor(crossfeedProcessor)
        crossfeedManager.setMode(CrossfeedMode.MEDIUM)

        val booster = SmartVolumeBooster()
        val boosterProcessor = SmartVolumeBoosterAudioProcessor()
        booster.addAudioProcessor(boosterProcessor)
        booster.setConfig(enabled = true, level = VolumeBoosterLevel.BALANCED)

        val normProcessor = VolumeNormalizationAudioProcessor().apply {
            setTargetGain(-300)
            enabled = true
        }

        // Engage Direct Lossless Bypass
        eqService.setDirectBypass(true, smoothTransition = false)
        engine.applyHardwareEffects()
        crossfeedManager.setDirectBypass(true)
        booster.setDirectBypass(true)
        normProcessor.enabled = false

        assertFalse(eqProcessor.isEnabled())
        assertEquals(CrossfeedMode.OFF, crossfeedProcessor.mode)
        assertFalse(boosterProcessor.enabled)
        assertFalse(normProcessor.enabled)

        // Offload remains eligible when Direct Bypass is ON (and also when all DSPs are OFF on fresh install)
        assertTrue(
            AudioQualityHelper.evaluateOffloadEligibility(
                offloadRequested = true,
                directBypassEnabled = true,
                eqActive = true,
                normalizationActive = true,
                crossfeedActive = true,
                smartVolumeBoosterActive = true,
            ).effectiveOffloadEnabled,
        )
        assertTrue(
            AudioQualityHelper.evaluateOffloadEligibility(
                offloadRequested = true,
                directBypassEnabled = false,
                eqActive = false,
                normalizationActive = false,
                crossfeedActive = false,
                smartVolumeBoosterActive = false,
            ).effectiveOffloadEnabled,
        )
    }
}
