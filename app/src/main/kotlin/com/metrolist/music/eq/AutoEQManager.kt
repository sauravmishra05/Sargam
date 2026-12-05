/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.eq

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.metrolist.music.constants.AutoEqDeviceBindingsKey
import com.metrolist.music.constants.AutoEqEnabledKey
import com.metrolist.music.constants.AutoEqHeadphoneModelKey
import com.metrolist.music.constants.AutoEqManualProfileIdKey
import com.metrolist.music.constants.AutoEqSelectionMode
import com.metrolist.music.constants.AutoEqSelectionModeKey
import com.metrolist.music.eq.data.EQProfileRepository
import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
import com.metrolist.music.utils.AudioDeviceHelper
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

data class AutoEQModel(
    val name: String,
    val brand: String,
    val bandGains: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as AutoEQModel
        return name == other.name && brand == other.brand && bandGains.contentEquals(other.bandGains)
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + brand.hashCode()
        result = 31 * result + bandGains.contentHashCode()
        return result
    }
}

enum class AudioOutputCategory(val priority: Int) {
    USB(5),
    BLUETOOTH(4),
    WIRED(3),
    OTHER(2),
    SPEAKER(1),
    UNAVAILABLE(0),
}

data class DetectedAudioDevice(
    val deviceKey: String,
    val name: String,
    val typeLabel: String,
    val category: AudioOutputCategory,
    val isRouteReliable: Boolean,
    val rawType: Int,
)

enum class AutoEqCalibrationStatus {
    DISABLED,
    CALIBRATED_VERIFIED,
    USER_IMPORTED,
    USER_DEVICE_BOUND,
    MANUAL_OVERRIDE,
    NO_VERIFIED_PROFILE,
    UNSUPPORTED_DEVICE,
}

data class AutoEqConfig(
    val enabled: Boolean = false,
    val selectionMode: AutoEqSelectionMode = AutoEqSelectionMode.AUTOMATIC,
    val manualProfileId: String = "",
    val deviceBindings: Map<String, String> = emptyMap(),
)

data class AutoEqResolution(
    val status: AutoEqCalibrationStatus,
    val overrideProfile: SavedEQProfile?,
    val stereoWidth: Double = 1.0,
    val activeProfileRefId: String? = null,
)

data class AutoEqUiState(
    val enabled: Boolean = false,
    val selectionMode: AutoEqSelectionMode = AutoEqSelectionMode.AUTOMATIC,
    val manualProfileId: String = "",
    val detectedDevice: DetectedAudioDevice? = null,
    val activeProfileName: String? = null,
    val activeProfileSource: String? = null,
    val activeProfileRefId: String? = null,
    val calibrationStatus: AutoEqCalibrationStatus = AutoEqCalibrationStatus.DISABLED,
    val deviceBindings: Map<String, String> = emptyMap(),
    val isOverridingEq: Boolean = false,
)

/**
 * Coordinates automatic audio output device detection, verified AutoEQ profile matching,
 * manual overrides, and safe glitch-free transitions via [EqualizerService].
 */
@Singleton
class AutoEQManager @Inject constructor(
    private val sargamAudioEngine: SargamAudioEngine,
    private val equalizerService: EqualizerService,
    private val eqProfileRepository: EQProfileRepository,
) {

    companion object {
        private const val TAG = "AutoEQManager"
        const val PROFILE_REF_FLAT = "flat"
        const val PROFILE_REF_SAVED_PREFIX = "saved:"
        const val PROFILE_REF_MODE_PREFIX = "mode:"

        private val json = Json { ignoreUnknownKeys = true }

        private val GENERIC_DEVICE_NAMES = setOf(
            "speaker",
            "builtin speaker",
            "built in speaker",
            "phone speaker",
            "earpiece",
            "headset",
            "headphones",
            "wired headset",
            "wired headphones",
            "bluetooth",
            "bluetooth audio",
            "bt audio",
            "usb audio",
            "usb headset",
            "usb dac",
            "audio output",
            "android",
            "device",
            "phone",
            "hands free",
            "handsfree",
            "output route unavailable",
        )

        val POPULAR_MODELS = listOf(
            AutoEQModel("Sony WH-1000XM4", "Sony", floatArrayOf(-1.0f, -0.5f, 0.0f, 1.0f, 1.5f, 2.0f, 1.5f, 1.0f, 0.5f, 0.0f)),
            AutoEQModel("Boat BassHeads 100", "Boat", floatArrayOf(2.5f, 2.0f, 1.0f, 0.0f, -1.0f, 0.5f, 1.5f, 2.5f, 2.0f, 1.0f)),
            AutoEQModel("Apple AirPods Pro", "Apple", floatArrayOf(0.5f, 0.0f, 0.0f, 0.5f, 1.0f, 1.5f, 2.0f, 1.5f, 1.0f, 0.5f)),
            AutoEQModel("JBL Tune 510BT", "JBL", floatArrayOf(3.0f, 2.5f, 1.5f, 0.0f, -0.5f, 1.0f, 2.0f, 3.0f, 2.0f, 1.0f)),
            AutoEQModel("Realme Buds Wireless", "Realme", floatArrayOf(2.0f, 1.5f, 1.0f, 0.0f, 0.5f, 1.5f, 2.0f, 2.5f, 1.5f, 0.5f)),
            AutoEQModel("Sennheiser HD 560S", "Sennheiser", floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.5f, 1.0f, 0.5f, 0.0f, 0.0f)),
        )

        fun normalizeDeviceName(rawName: String): String {
            return rawName
                .lowercase()
                .replace(Regex("""\([^)]*\)"""), " ")
                .replace(Regex("""^(le[-_ ]+)"""), "")
                .replace(Regex("""\b(hands[- ]?free|ag audio|avrcp|a2dp|stereo|mono|audio)\b"""), " ")
                .replace(Regex("""[^a-z0-9]+"""), " ")
                .trim()
        }

        fun isGenericDeviceName(normalizedName: String): Boolean {
            return normalizedName.isBlank() ||
                normalizedName in GENERIC_DEVICE_NAMES ||
                normalizedName.length < 3
        }

        fun buildDeviceKey(category: AudioOutputCategory, name: String): String {
            return when (category) {
                AudioOutputCategory.SPEAKER -> "speaker:builtin"
                AudioOutputCategory.UNAVAILABLE -> "unavailable"
                AudioOutputCategory.WIRED -> {
                    val norm = normalizeDeviceName(name)
                    if (isGenericDeviceName(norm)) "wired:generic" else "wired:$norm"
                }
                else -> "${category.name.lowercase()}:${normalizeDeviceName(name).ifBlank { "generic" }}"
            }
        }

        fun selectPrimaryOutputDevice(devices: List<DetectedAudioDevice>): DetectedAudioDevice {
            if (devices.isEmpty()) {
                return DetectedAudioDevice(
                    deviceKey = "unavailable",
                    name = "Output route unavailable",
                    typeLabel = "Output route unavailable",
                    category = AudioOutputCategory.UNAVAILABLE,
                    isRouteReliable = false,
                    rawType = AudioDeviceInfo.TYPE_UNKNOWN,
                )
            }
            return devices.maxWith(
                compareBy<DetectedAudioDevice> { it.category.priority }
                    .thenBy {
                        // Prefer A2DP / BLE headset over SCO voice link when both are present
                        when {
                            it.rawType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 3
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                it.rawType == AudioDeviceInfo.TYPE_BLE_HEADSET -> 2
                            it.rawType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 0
                            else -> 1
                        }
                    }
                    .thenBy { if (it.isRouteReliable) 1 else 0 },
            )
        }

        fun decodeDeviceBindings(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return try {
                json.decodeFromString<Map<String, String>>(raw)
            } catch (_: Exception) {
                emptyMap()
            }
        }

        fun encodeDeviceBindings(bindings: Map<String, String>): String {
            if (bindings.isEmpty()) return ""
            return json.encodeToString(bindings)
        }

        fun configFromPreferences(prefs: Preferences): AutoEqConfig {
            val enabled = prefs[AutoEqEnabledKey] ?: false
            val modeName = prefs[AutoEqSelectionModeKey]
            val mode = AutoEqSelectionMode.entries.find { it.name == modeName } ?: AutoEqSelectionMode.AUTOMATIC
            val manualId = prefs[AutoEqManualProfileIdKey] ?: ""
            val bindings = decodeDeviceBindings(prefs[AutoEqDeviceBindingsKey])
            return AutoEqConfig(
                enabled = enabled,
                selectionMode = mode,
                manualProfileId = manualId,
                deviceBindings = bindings,
            )
        }
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val stateLock = Any()
    private var profilesObserverJob: Job? = null

    private var currentConfig = AutoEqConfig()
    private var currentDevice: DetectedAudioDevice? = null

    private val _state = MutableStateFlow(AutoEqUiState())
    val state: StateFlow<AutoEqUiState> = _state.asStateFlow()

    fun initialize(context: Context, prefs: Preferences) {
        synchronized(stateLock) {
            currentConfig = configFromPreferences(prefs)
            currentDevice = detectActiveOutputDevice(context)
        }
        if (profilesObserverJob == null) {
            profilesObserverJob = scope.launch {
                eqProfileRepository.profiles.collect {
                    evaluateAndApply(smoothTransition = false)
                }
            }
        }
        evaluateAndApply(smoothTransition = false)
    }

    fun updateConfig(prefs: Preferences) {
        val nextConfig = configFromPreferences(prefs)
        val changed = synchronized(stateLock) {
            val diff = nextConfig != currentConfig
            currentConfig = nextConfig
            diff
        }
        if (changed) {
            evaluateAndApply(smoothTransition = true)
        }
    }

    fun updateConfig(config: AutoEqConfig, smoothTransition: Boolean = true) {
        synchronized(stateLock) {
            currentConfig = config
        }
        evaluateAndApply(smoothTransition = smoothTransition)
    }

    fun refreshConnectedDevices(context: Context) {
        val detected = detectActiveOutputDevice(context)
        updateDetectedDevice(detected, smoothTransition = true)
    }

    fun updateDetectedDevice(device: DetectedAudioDevice, smoothTransition: Boolean = true) {
        val changed = synchronized(stateLock) {
            val diff = currentDevice != device
            currentDevice = device
            diff
        }
        if (changed || _state.value.detectedDevice == null) {
            evaluateAndApply(smoothTransition = smoothTransition)
        }
    }

    fun detectActiveOutputDevice(context: Context): DetectedAudioDevice {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return selectPrimaryOutputDevice(emptyList())
        val rawDevices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val candidates = rawDevices.map { deviceInfo ->
            val rawType = deviceInfo.type
            val category = classifyDeviceCategory(rawType)
            val typeLabel = AudioDeviceHelper.getDeviceTypeLabel(rawType)
            val productName = deviceInfo.productName?.toString()?.trim().orEmpty()
            val displayName = when {
                category == AudioOutputCategory.SPEAKER -> "Built-in Speaker"
                productName.isNotBlank() -> productName
                else -> typeLabel
            }
            val normalized = normalizeDeviceName(displayName)
            val reliable = (category == AudioOutputCategory.BLUETOOTH || category == AudioOutputCategory.USB) &&
                rawType != AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
                !isGenericDeviceName(normalized)

            DetectedAudioDevice(
                deviceKey = buildDeviceKey(category, displayName),
                name = displayName,
                typeLabel = typeLabel,
                category = category,
                isRouteReliable = reliable,
                rawType = rawType,
            )
        }
        return selectPrimaryOutputDevice(candidates)
    }

    private fun classifyDeviceCategory(type: Int): AudioOutputCategory {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) {
            return AudioOutputCategory.BLUETOOTH
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == AudioDeviceInfo.TYPE_HEARING_AID) {
            return AudioOutputCategory.BLUETOOTH
        }
        return when (type) {
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioOutputCategory.USB

            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> AudioOutputCategory.BLUETOOTH

            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_LINE_ANALOG -> AudioOutputCategory.WIRED

            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioOutputCategory.SPEAKER

            else -> AudioOutputCategory.OTHER
        }
    }

    fun isReliableAutoEqProfile(profile: SavedEQProfile): Boolean {
        return profile.bands.any { it.enabled } && (profile.source != "unknown" || profile.isCustom)
    }

    fun findBestMatchingProfile(
        device: DetectedAudioDevice,
        profiles: List<SavedEQProfile>,
    ): SavedEQProfile? {
        if (!device.isRouteReliable) return null
        val normDevice = normalizeDeviceName(device.name)
        if (isGenericDeviceName(normDevice)) return null

        val deviceTokens = normDevice.split(' ').filter { it.isNotEmpty() }
        var bestProfile: SavedEQProfile? = null
        var bestScore = Int.MIN_VALUE

        for (profile in profiles) {
            if (!isReliableAutoEqProfile(profile)) continue

            val candidates = listOf(profile.deviceModel, profile.name)
                .map(::normalizeDeviceName)
                .filter { !isGenericDeviceName(it) }
                .distinct()

            var matchScore = Int.MIN_VALUE
            for (normModel in candidates) {
                val modelTokens = normModel.split(' ').filter { it.isNotEmpty() }
                val score = when {
                    normModel == normDevice -> 1000
                    containsWholeTokens(modelTokens, deviceTokens) &&
                        (deviceTokens.size >= 2 || (normDevice.length >= 5 && normDevice.any { it.isDigit() })) -> 600
                    containsWholeTokens(deviceTokens, modelTokens) &&
                        (modelTokens.size >= 2 || (normModel.length >= 5 && normModel.any { it.isDigit() })) -> 550
                    else -> Int.MIN_VALUE
                }
                if (score > matchScore) {
                    matchScore = score
                }
            }

            if (matchScore == Int.MIN_VALUE) continue

            val provenanceBonus = when {
                profile.source.equals("oratory1990", ignoreCase = true) -> 40
                profile.source.equals("crinacle", ignoreCase = true) -> 30
                profile.source != "unknown" && profile.source.isNotBlank() -> 20
                else -> 10
            }
            val totalScore = matchScore + provenanceBonus
            if (totalScore > bestScore) {
                bestScore = totalScore
                bestProfile = profile
            }
        }

        return bestProfile
    }

    private fun containsWholeTokens(haystack: List<String>, needle: List<String>): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        for (start in 0..(haystack.size - needle.size)) {
            var allMatch = true
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) return true
        }
        return false
    }

    fun resolveProfileByReference(
        refId: String,
        availableProfiles: List<SavedEQProfile>,
    ): Pair<SavedEQProfile, Double>? {
        if (refId.isBlank()) return null

        if (refId == PROFILE_REF_FLAT) {
            return SavedEQProfile(
                id = PROFILE_REF_FLAT,
                name = "Flat / Bypass (0 dB)",
                deviceModel = "Reference Flat",
                bands = emptyList(),
                preamp = 0.0,
                source = "reference",
                rig = "flat",
                isCustom = false,
                isActive = true,
            ) to 1.0
        }

        if (refId.startsWith(PROFILE_REF_SAVED_PREFIX)) {
            val savedId = refId.removePrefix(PROFILE_REF_SAVED_PREFIX)
            val saved = availableProfiles.find { it.id == savedId } ?: return null
            return saved to 1.0
        }

        if (refId.startsWith(PROFILE_REF_MODE_PREFIX)) {
            val modeName = refId.removePrefix(PROFILE_REF_MODE_PREFIX)
            val mode = SargamSoundMode.entries.find { it.name == modeName } ?: return null
            val gains = if (mode == SargamSoundMode.CUSTOM) {
                sargamAudioEngine.customBands.value
            } else {
                mode.bandGains
            }
            val bands = SargamAudioEngine.CENTER_FREQUENCIES.mapIndexed { idx, freq ->
                ParametricEQBand(
                    frequency = freq.toDouble(),
                    gain = gains.getOrElse(idx) { 0f }.toDouble(),
                    q = 1.41,
                    filterType = when (idx) {
                        0 -> FilterType.LSC
                        9 -> FilterType.HSC
                        else -> FilterType.PK
                    },
                    enabled = true,
                )
            }
            val preamp = if (mode == SargamSoundMode.CUSTOM) {
                val maxGain = gains.maxOrNull() ?: 0f
                if (maxGain > 0f) -maxGain.toDouble() * 0.5 else 0.0
            } else {
                mode.defaultPreamp
            }
            return SavedEQProfile(
                id = refId,
                name = mode.displayName,
                deviceModel = "Sargam Preset",
                bands = bands,
                preamp = preamp,
                source = "preset",
                rig = "Sargam",
                isCustom = false,
                isActive = true,
            ) to mode.defaultStereoWidth
        }

        // Backward-compatible direct saved ID fallback
        val directSaved = availableProfiles.find { it.id == refId } ?: return null
        return directSaved to 1.0
    }

    fun resolveDecision(
        device: DetectedAudioDevice?,
        config: AutoEqConfig,
        availableProfiles: List<SavedEQProfile>,
    ): AutoEqResolution {
        if (!config.enabled) {
            return AutoEqResolution(
                status = AutoEqCalibrationStatus.DISABLED,
                overrideProfile = null,
            )
        }

        if (config.selectionMode == AutoEqSelectionMode.MANUAL) {
            val manualRef = config.manualProfileId
            val resolved = resolveProfileByReference(manualRef, availableProfiles)
            return if (resolved != null) {
                AutoEqResolution(
                    status = AutoEqCalibrationStatus.MANUAL_OVERRIDE,
                    overrideProfile = resolved.first,
                    stereoWidth = resolved.second,
                    activeProfileRefId = manualRef,
                )
            } else {
                AutoEqResolution(
                    status = AutoEqCalibrationStatus.MANUAL_OVERRIDE,
                    overrideProfile = null,
                    activeProfileRefId = null,
                )
            }
        }

        if (device == null || device.category == AudioOutputCategory.UNAVAILABLE) {
            return AutoEqResolution(
                status = AutoEqCalibrationStatus.UNSUPPORTED_DEVICE,
                overrideProfile = null,
            )
        }

        // Check explicit user per-device binding first (works for Bluetooth, USB, or user-assigned wired)
        val boundRef = config.deviceBindings[device.deviceKey]
        if (!boundRef.isNullOrBlank()) {
            val resolvedBound = resolveProfileByReference(boundRef, availableProfiles)
            if (resolvedBound != null) {
                return AutoEqResolution(
                    status = AutoEqCalibrationStatus.USER_DEVICE_BOUND,
                    overrideProfile = resolvedBound.first,
                    stereoWidth = resolvedBound.second,
                    activeProfileRefId = boundRef,
                )
            }
        }

        if (!device.isRouteReliable) {
            return AutoEqResolution(
                status = AutoEqCalibrationStatus.UNSUPPORTED_DEVICE,
                overrideProfile = null,
            )
        }

        val matched = findBestMatchingProfile(device, availableProfiles)
        if (matched != null) {
            val status = if (matched.source != "unknown" && matched.source.isNotBlank()) {
                AutoEqCalibrationStatus.CALIBRATED_VERIFIED
            } else {
                AutoEqCalibrationStatus.USER_IMPORTED
            }
            return AutoEqResolution(
                status = status,
                overrideProfile = matched,
                stereoWidth = 1.0,
                activeProfileRefId = "$PROFILE_REF_SAVED_PREFIX${matched.id}",
            )
        }

        return AutoEqResolution(
            status = AutoEqCalibrationStatus.NO_VERIFIED_PROFILE,
            overrideProfile = null,
        )
    }

    private fun evaluateAndApply(smoothTransition: Boolean) {
        val (configSnapshot, deviceSnapshot) = synchronized(stateLock) {
            currentConfig to currentDevice
        }
        val availableProfiles = eqProfileRepository.getAllProfiles()
        val resolution = resolveDecision(deviceSnapshot, configSnapshot, availableProfiles)

        equalizerService.setAutoEqOverride(
            profile = resolution.overrideProfile,
            stereoWidth = resolution.stereoWidth,
            smoothTransition = smoothTransition,
        )
        sargamAudioEngine.applyHardwareEffects()

        _state.value = AutoEqUiState(
            enabled = configSnapshot.enabled,
            selectionMode = configSnapshot.selectionMode,
            manualProfileId = configSnapshot.manualProfileId,
            detectedDevice = deviceSnapshot,
            activeProfileName = resolution.overrideProfile?.name,
            activeProfileSource = resolution.overrideProfile?.source?.takeIf {
                it != "unknown" && it != "preset" && it != "reference"
            },
            activeProfileRefId = resolution.activeProfileRefId,
            calibrationStatus = resolution.status,
            deviceBindings = configSnapshot.deviceBindings,
            isOverridingEq = resolution.overrideProfile != null,
        )

        Timber.tag(TAG).d(
            "AutoEQ evaluated: enabled=%s mode=%s device=%s(%s) status=%s profile=%s",
            configSnapshot.enabled,
            configSnapshot.selectionMode,
            deviceSnapshot?.name,
            deviceSnapshot?.category,
            resolution.status,
            resolution.overrideProfile?.name,
        )
    }

    suspend fun setEnabled(context: Context, enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[AutoEqEnabledKey] = enabled
        }
    }

    suspend fun setSelectionMode(context: Context, mode: AutoEqSelectionMode) {
        context.dataStore.edit { prefs ->
            prefs[AutoEqSelectionModeKey] = mode.name
        }
    }

    suspend fun setManualOverride(context: Context, profileRefId: String, switchToManual: Boolean = true) {
        context.dataStore.edit { prefs ->
            prefs[AutoEqManualProfileIdKey] = profileRefId
            if (switchToManual && profileRefId.isNotBlank()) {
                prefs[AutoEqSelectionModeKey] = AutoEqSelectionMode.MANUAL.name
            }
        }
    }

    suspend fun setDeviceBinding(context: Context, deviceKey: String, profileRefId: String?) {
        context.dataStore.edit { prefs ->
            val current = decodeDeviceBindings(prefs[AutoEqDeviceBindingsKey]).toMutableMap()
            if (profileRefId.isNullOrBlank()) {
                current.remove(deviceKey)
            } else {
                current[deviceKey] = profileRefId
            }
            val encoded = encodeDeviceBindings(current)
            if (encoded.isBlank()) {
                prefs.remove(AutoEqDeviceBindingsKey)
            } else {
                prefs[AutoEqDeviceBindingsKey] = encoded
            }
        }
    }

    suspend fun resetToDefault(context: Context) {
        context.dataStore.edit { prefs ->
            prefs[AutoEqEnabledKey] = false
            prefs[AutoEqSelectionModeKey] = AutoEqSelectionMode.AUTOMATIC.name
            prefs.remove(AutoEqManualProfileIdKey)
            prefs.remove(AutoEqDeviceBindingsKey)
            prefs.remove(AutoEqHeadphoneModelKey)
        }
    }

    fun release() {
        equalizerService.setAutoEqOverride(null, smoothTransition = false)
        sargamAudioEngine.applyHardwareEffects()
    }

    /**
     * Search built-in list matching query string (preserved for compatibility).
     */
    fun searchHeadphones(query: String): List<AutoEQModel> {
        if (query.isBlank()) return POPULAR_MODELS
        val trimmed = query.trim().lowercase()
        return POPULAR_MODELS.filter {
            it.name.lowercase().contains(trimmed) || it.brand.lowercase().contains(trimmed)
        }
    }

    /**
     * Apply built-in model profile directly (preserved for compatibility).
     */
    fun applyModelProfile(model: AutoEQModel) {
        model.bandGains.forEachIndexed { index, gain ->
            sargamAudioEngine.setCustomBandGain(index, gain)
        }
        sargamAudioEngine.setSoundMode(SargamSoundMode.CUSTOM)
        Timber.tag(TAG).i("Applied AutoEQ profile for %s", model.name)
    }
}
