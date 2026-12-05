package com.metrolist.music.eq

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Sargam Sound Modes supported by Sargam Audio Engine
 */
enum class SargamSoundMode(
    val displayName: String,
    val description: String,
    val bandGains: FloatArray,
    val defaultPreamp: Double,
    val defaultStereoWidth: Double
) {
    SARGAM_IMMERSIVE(
        displayName = "Sargam Immersive",
        description = "Wider 3D soundstage with crystal highs and dynamic bass",
        bandGains = floatArrayOf(2.5f, 2.0f, 1.0f, 0.0f, 0.0f, 0.5f, 1.5f, 2.0f, 2.5f, 3.0f),
        defaultPreamp = -1.5,
        defaultStereoWidth = 1.35
    ),
    DEEP_BASS(
        displayName = "Deep Bass",
        description = "Controlled low-frequency enhancement for deep impact",
        bandGains = floatArrayOf(6.0f, 5.0f, 3.0f, 1.0f, -1.0f, -0.5f, 0.0f, 1.0f, 1.5f, 1.0f),
        defaultPreamp = -3.0,
        defaultStereoWidth = 1.0
    ),
    CRYSTAL_VOCALS(
        displayName = "Crystal Vocals",
        description = "Emphasized vocal presence and acoustic clarity",
        bandGains = floatArrayOf(-2.0f, -1.5f, -0.5f, 1.0f, 2.5f, 4.0f, 3.5f, 2.0f, 1.0f, 0.0f),
        defaultPreamp = -2.0,
        defaultStereoWidth = 1.05
    ),
    STUDIO_SOUND(
        displayName = "Studio Sound",
        description = "Balanced, natural and flat reference frequency response",
        bandGains = floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
        defaultPreamp = 0.0,
        defaultStereoWidth = 1.0
    ),
    ROCK(
        displayName = "Rock",
        description = "Energetic V-shaped profile with punchy bass and guitars",
        bandGains = floatArrayOf(4.0f, 3.0f, 1.5f, -1.0f, -1.5f, 0.0f, 2.0f, 3.5f, 4.0f, 3.5f),
        defaultPreamp = -2.5,
        defaultStereoWidth = 1.1
    ),
    EDM(
        displayName = "EDM",
        description = "Sub-bass punch and sparkling synth treble",
        bandGains = floatArrayOf(5.5f, 4.5f, 2.5f, 0.0f, -1.0f, 1.0f, 2.5f, 4.0f, 4.5f, 3.5f),
        defaultPreamp = -3.0,
        defaultStereoWidth = 1.2
    ),
    BOLLYWOOD(
        displayName = "Bollywood",
        description = "Rich orchestral instrumentation and melodic vocal pop",
        bandGains = floatArrayOf(2.0f, 2.5f, 2.0f, 1.0f, 1.5f, 3.0f, 3.5f, 2.5f, 2.0f, 1.5f),
        defaultPreamp = -2.0,
        defaultStereoWidth = 1.15
    ),
    BHOJPURI(
        displayName = "Bhojpuri",
        description = "Dynamic rhythm, punchy bass and bright folk percussion",
        bandGains = floatArrayOf(3.5f, 4.0f, 3.0f, 0.5f, 1.0f, 2.5f, 3.5f, 4.0f, 3.0f, 2.0f),
        defaultPreamp = -2.5,
        defaultStereoWidth = 1.15
    ),
    PUNJABI(
        displayName = "Punjabi",
        description = "Heavy dhol/kick bass response with prominent vocals",
        bandGains = floatArrayOf(5.0f, 4.5f, 2.5f, 0.5f, 1.0f, 2.0f, 3.0f, 3.5f, 3.0f, 2.0f),
        defaultPreamp = -2.5,
        defaultStereoWidth = 1.2
    ),
    HARYANVI(
        displayName = "Haryanvi",
        description = "Snappy rhythm, tight bass and crisp vocal bite",
        bandGains = floatArrayOf(4.0f, 3.5f, 2.0f, 0.0f, 1.0f, 2.5f, 3.0f, 3.5f, 2.5f, 1.5f),
        defaultPreamp = -2.0,
        defaultStereoWidth = 1.1
    ),
    CUSTOM(
        displayName = "Custom",
        description = "User-adjustable 10-band equalizer settings",
        bandGains = floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
        defaultPreamp = 0.0,
        defaultStereoWidth = 1.0
    );

    companion object {
        fun fromName(name: String?): SargamSoundMode {
            return entries.find { it.name == name } ?: SARGAM_IMMERSIVE
        }
    }
}

/**
 * Central Sargam Audio Engine Manager
 */
@Singleton
class SargamAudioEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val equalizerService: EqualizerService
) {
    companion object {
        private const val TAG = "SargamAudioEngine"
        private const val PREFS_NAME = "sargam_audio_engine"

        private const val KEY_ENABLED = "engine_enabled"
        private const val KEY_MODE = "sound_mode"
        private const val KEY_CUSTOM_BANDS = "custom_bands"
        private const val KEY_CUSTOM_STEREO_WIDTH = "custom_stereo_width"
        private const val KEY_CUSTOM_PREAMP = "custom_preamp"

        val CENTER_FREQUENCIES = floatArrayOf(
            31.0f, 62.0f, 125.0f, 250.0f, 500.0f,
            1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f
        )
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val hardwareEffects = SargamHardwareAudioEffects()

    private val _engineEnabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val engineEnabled: StateFlow<Boolean> = _engineEnabled.asStateFlow()

    private val _currentMode = MutableStateFlow(
        SargamSoundMode.fromName(prefs.getString(KEY_MODE, SargamSoundMode.SARGAM_IMMERSIVE.name))
    )
    val currentMode: StateFlow<SargamSoundMode> = _currentMode.asStateFlow()

    private val _customBands = MutableStateFlow(loadCustomBands())
    val customBands: StateFlow<FloatArray> = _customBands.asStateFlow()

    private val _stereoWidth = MutableStateFlow(prefs.getFloat(KEY_CUSTOM_STEREO_WIDTH, 1.0f).toDouble())
    val stereoWidth: StateFlow<Double> = _stereoWidth.asStateFlow()

    private val _hardwareAttached = MutableStateFlow(false)
    val hardwareAttached: StateFlow<Boolean> = _hardwareAttached.asStateFlow()

    init {
        // Apply persisted settings on startup
        applyCurrentState()
    }

    private fun loadCustomBands(): FloatArray {
        val defaultBands = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        val savedStr = prefs.getString(KEY_CUSTOM_BANDS, null) ?: return defaultBands
        return try {
            val parts = savedStr.split(",").map { it.trim().toFloat() }
            if (parts.size == 10) parts.toFloatArray() else defaultBands
        } catch (e: Exception) {
            defaultBands
        }
    }

    /**
     * Master toggle for Sargam Audio Engine
     */
    fun setEngineEnabled(enabled: Boolean) {
        _engineEnabled.value = enabled
        prefs.edit { putBoolean(KEY_ENABLED, enabled) }
        applyCurrentState()
    }

    /**
     * Select sound mode
     */
    fun setSoundMode(mode: SargamSoundMode) {
        _currentMode.value = mode
        prefs.edit { putString(KEY_MODE, mode.name) }
        applyCurrentState()
    }

    /**
     * Update custom 10-band gain at specific band index
     */
    fun setCustomBandGain(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0..9) return
        val current = _customBands.value.copyOf()
        current[bandIndex] = gainDb.coerceIn(-12.0f, 12.0f)
        _customBands.value = current

        val bandsStr = current.joinToString(",")
        prefs.edit { putString(KEY_CUSTOM_BANDS, bandsStr) }

        if (_currentMode.value == SargamSoundMode.CUSTOM) {
            applyCurrentState()
        }
    }

    /**
     * Update stereo width factor (1.0 = normal, 1.5 = maximum wideness)
     */
    fun setStereoWidth(width: Double) {
        val clampedWidth = width.coerceIn(1.0, 1.5)
        _stereoWidth.value = clampedWidth
        prefs.edit { putFloat(KEY_CUSTOM_STEREO_WIDTH, clampedWidth.toFloat()) }
        applyCurrentState()
    }

    /**
     * Called when ExoPlayer audio session is opened in MusicService
     */
    fun onAudioSessionOpened(sessionId: Int) {
        if (sessionId <= 0) return
        val attached = hardwareEffects.attachToAudioSession(sessionId)
        _hardwareAttached.value = attached
        applyHardwareEffects()
    }

    /**
     * Called when ExoPlayer audio session is closed in MusicService
     */
    fun onAudioSessionClosed() {
        hardwareEffects.release()
        _hardwareAttached.value = false
    }

    /**
     * Get current active band gains array for display/EQ graph (returns defensive copy)
     */
    fun getActiveBandGains(): FloatArray {
        val gains = if (_currentMode.value == SargamSoundMode.CUSTOM) {
            _customBands.value
        } else {
            _currentMode.value.bandGains
        }
        return gains.copyOf()
    }

    /**
     * Get active preamp gain in dB
     */
    fun getActivePreamp(): Double {
        if (!_engineEnabled.value) return 0.0
        val mode = _currentMode.value
        return if (mode == SargamSoundMode.CUSTOM) {
            // Auto calculate safe negative preamp to prevent clipping when boosting bands
            val maxGain = getActiveBandGains().maxOrNull() ?: 0f
            if (maxGain > 0f) -maxGain.toDouble() * 0.5 else 0.0
        } else {
            mode.defaultPreamp
        }
    }

    /**
     * Get active stereo width factor
     */
    fun getActiveStereoWidth(): Double {
        if (!_engineEnabled.value) return 1.0
        val mode = _currentMode.value
        return if (mode == SargamSoundMode.CUSTOM) {
            _stereoWidth.value
        } else {
            mode.defaultStereoWidth
        }
    }

    /**
     * Create profile bands for ParametricEQ and Frequency Response Graph
     */
    fun createActiveBands(): List<ParametricEQBand> {
        val gains = getActiveBandGains()
        return CENTER_FREQUENCIES.mapIndexed { index, freq ->
            ParametricEQBand(
                frequency = freq.toDouble(),
                gain = gains[index].toDouble(),
                q = 1.41,
                filterType = when (index) {
                    0 -> FilterType.LSC
                    9 -> FilterType.HSC
                    else -> FilterType.PK
                },
                enabled = _engineEnabled.value
            )
        }
    }

    /**
     * Apply active Sargam Audio Engine settings to software processors & hardware effects
     */
    fun applyCurrentState() {
        if (!_engineEnabled.value) {
            equalizerService.setStereoWidth(1.0)
            equalizerService.disable()
            applyHardwareEffects()
            return
        }

        val profile = SavedEQProfile(
            id = "sargam_engine_active",
            name = _currentMode.value.displayName,
            deviceModel = "Sargam Audio Engine",
            bands = createActiveBands(),
            preamp = getActivePreamp(),
            isCustom = false,
            isActive = true
        )

        equalizerService.setStereoWidth(getActiveStereoWidth())
        equalizerService.applyProfile(profile)
        applyHardwareEffects()
    }

    fun applyHardwareEffects() {
        if (!_engineEnabled.value || equalizerService.hasAutoEqOverride() || equalizerService.isDirectBypassed()) {
            hardwareEffects.disableAll()
            return
        }

        when (_currentMode.value) {
            SargamSoundMode.DEEP_BASS -> {
                hardwareEffects.setBassBoostStrength(500, true)
                hardwareEffects.setVirtualizerStrength(0, false)
            }
            SargamSoundMode.SARGAM_IMMERSIVE -> {
                hardwareEffects.setBassBoostStrength(250, true)
                hardwareEffects.setVirtualizerStrength(500, true)
            }
            SargamSoundMode.EDM, SargamSoundMode.PUNJABI -> {
                hardwareEffects.setBassBoostStrength(400, true)
                hardwareEffects.setVirtualizerStrength(200, true)
            }
            else -> {
                hardwareEffects.disableAll()
            }
        }
    }
}
