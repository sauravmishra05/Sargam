package com.metrolist.music.eq


import android.annotation.SuppressLint
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.eq.audio.CustomEqualizerAudioProcessor
import com.metrolist.music.eq.data.ParametricEQ
import com.metrolist.music.eq.data.SavedEQProfile
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Service for managing custom EQ using ExoPlayer's AudioProcessor
 * Supports 10+ band Parametric EQ format (APO)
 */
@Singleton
class EqualizerService @Inject constructor() {

    @SuppressLint("UnsafeOptInUsageError")
    private val audioProcessors = CopyOnWriteArrayList<CustomEqualizerAudioProcessor>()
    private var pendingProfile: SavedEQProfile? = null
    private var pendingStereoWidth: Double = 1.0
    private var shouldDisable: Boolean = false

    // Separate AutoEQ override slot so manual EQ / Sound Mode presets are preserved intact
    private var autoEqOverrideProfile: SavedEQProfile? = null
    private var autoEqOverrideStereoWidth: Double = 1.0
    @Volatile
    private var directBypassEnabled: Boolean = false

    companion object {
        private const val TAG = "EqualizerService"
    }

    /**
     * Add an audio processor instance
     * This should be called when ExoPlayer is initialized
     */
    @OptIn(UnstableApi::class)
    fun addAudioProcessor(processor: CustomEqualizerAudioProcessor) {
        if (!audioProcessors.contains(processor)) {
            audioProcessors.add(processor)
        }
        Timber.tag(TAG).d("Audio processor added. Total: ${audioProcessors.size}")

        if (directBypassEnabled) {
            processor.stereoWidth = 1.0
            processor.disable(smoothTransition = false)
            return
        }

        val overrideProfile = autoEqOverrideProfile
        if (overrideProfile != null) {
            applyProfileToProcessor(
                processor = processor,
                profile = overrideProfile,
                stereoWidth = autoEqOverrideStereoWidth,
                smoothTransition = false,
            )
            return
        }

        processor.stereoWidth = pendingStereoWidth
        // Apply pending profile if one was set before processor was available
        if (shouldDisable) {
            processor.disable(smoothTransition = false)
        } else if (pendingProfile != null) {
            applyProfileToProcessor(
                processor = processor,
                profile = pendingProfile!!,
                stereoWidth = pendingStereoWidth,
                smoothTransition = false,
            )
        }
    }

    /**
     * Remove an audio processor instance
     */
    @OptIn(UnstableApi::class)
    fun removeAudioProcessor(processor: CustomEqualizerAudioProcessor) {
        try {
            processor.disable(smoothTransition = false)
        } catch (e: Exception) {
            Timber.tag(TAG).w("Error disabling removed audio processor: ${e.message}")
        }
        audioProcessors.remove(processor)
    }

    /**
     * Apply a base EQ profile (manual bands, Sound Mode, or repository selection).
     * Stored safely even while an AutoEQ override is active so it can be restored seamlessly.
     */
    @OptIn(UnstableApi::class)
    fun applyProfile(profile: SavedEQProfile): Result<Unit> {
        pendingProfile = profile
        shouldDisable = false

        if (directBypassEnabled) {
            Timber.tag(TAG).d("Stored base profile '%s' while direct DSP bypass is active", profile.name)
            return Result.success(Unit)
        }

        if (autoEqOverrideProfile != null) {
            Timber.tag(TAG).d("Stored base profile '%s' while AutoEQ override is active", profile.name)
            return Result.success(Unit)
        }

        if (audioProcessors.isEmpty()) {
            Timber.tag(TAG)
                .w("No audio processors set yet. Storing profile as pending: ${profile.name}")
            return Result.success(Unit)
        }

        var success = true
        var lastError: Exception? = null

        audioProcessors.forEach { processor ->
            try {
                applyProfileToProcessor(
                    processor = processor,
                    profile = profile,
                    stereoWidth = pendingStereoWidth,
                )
            } catch (e: Exception) {
                success = false
                lastError = e
            }
        }

        return if (success) Result.success(Unit) else Result.failure(lastError ?: Exception("Unknown error"))
    }

    /**
     * Apply or clear an AutoEQ profile override without mutating the user's saved manual/preset EQ.
     */
    @OptIn(UnstableApi::class)
    fun setAutoEqOverride(
        profile: SavedEQProfile?,
        stereoWidth: Double = 1.0,
        smoothTransition: Boolean = true,
    ): Result<Unit> {
        autoEqOverrideProfile = profile
        autoEqOverrideStereoWidth = stereoWidth

        if (audioProcessors.isEmpty() || directBypassEnabled) {
            return Result.success(Unit)
        }

        var success = true
        var lastError: Exception? = null

        audioProcessors.forEach { processor ->
            try {
                if (profile != null) {
                    applyProfileToProcessor(
                        processor = processor,
                        profile = profile,
                        stereoWidth = stereoWidth,
                        smoothTransition = smoothTransition,
                    )
                } else {
                    val base = pendingProfile
                    if (!shouldDisable && base != null) {
                        applyProfileToProcessor(
                            processor = processor,
                            profile = base,
                            stereoWidth = pendingStereoWidth,
                            smoothTransition = smoothTransition,
                        )
                    } else {
                        processor.disable(smoothTransition = smoothTransition)
                    }
                }
            } catch (e: Exception) {
                success = false
                lastError = e
            }
        }

        return if (success) Result.success(Unit) else Result.failure(lastError ?: Exception("Unknown error"))
    }

    /**
     * Temporarily bypasses all EQ/AutoEQ software processing without discarding saved profiles.
     */
    @OptIn(UnstableApi::class)
    fun setDirectBypass(bypass: Boolean, smoothTransition: Boolean = true) {
        if (directBypassEnabled == bypass) return
        directBypassEnabled = bypass
        audioProcessors.forEach { processor ->
            if (bypass) {
                processor.disable(smoothTransition = smoothTransition)
            } else {
                val overrideProfile = autoEqOverrideProfile
                if (overrideProfile != null) {
                    applyProfileToProcessor(
                        processor = processor,
                        profile = overrideProfile,
                        stereoWidth = autoEqOverrideStereoWidth,
                        smoothTransition = smoothTransition,
                    )
                } else {
                    val base = pendingProfile
                    if (!shouldDisable && base != null) {
                        applyProfileToProcessor(
                            processor = processor,
                            profile = base,
                            stereoWidth = pendingStereoWidth,
                            smoothTransition = smoothTransition,
                        )
                    } else {
                        processor.disable(smoothTransition = smoothTransition)
                    }
                }
            }
        }
    }

    fun isDirectBypassed(): Boolean = directBypassEnabled

    fun hasAutoEqOverride(): Boolean = autoEqOverrideProfile != null

    @OptIn(UnstableApi::class)
    private fun applyProfileToProcessor(
        processor: CustomEqualizerAudioProcessor,
        profile: SavedEQProfile,
        stereoWidth: Double,
        smoothTransition: Boolean? = null,
    ) {
        val parametricEQ = ParametricEQ(
            preamp = profile.preamp,
            bands = profile.bands,
        )
        if (smoothTransition != null) {
            processor.applyProfile(parametricEQ, smoothTransition = smoothTransition, targetStereoWidth = stereoWidth)
        } else {
            processor.applyProfile(parametricEQ, targetStereoWidth = stereoWidth)
        }
    }

    /**
     * Apply stereo width multiplier (1.0 = normal, > 1.0 = widened)
     */
    @OptIn(UnstableApi::class)
    fun setStereoWidth(width: Double) {
        pendingStereoWidth = width
        if (directBypassEnabled || autoEqOverrideProfile != null) {
            return
        }
        audioProcessors.forEach { processor ->
            processor.stereoWidth = width
        }
    }

    /**
     * Disable the base equalizer (flat response)
     * If audio processor is not set, stores pending disable request
     */
    @OptIn(UnstableApi::class)
    fun disable() {
        shouldDisable = true
        pendingProfile = null

        if (directBypassEnabled || autoEqOverrideProfile != null) {
            return
        }

        audioProcessors.forEach { processor ->
            try {
                processor.disable()
            } catch (e: Exception) {
                Timber.tag(TAG).e("Failed to disable equalizer: ${e.message}")
            }
        }
        Timber.tag(TAG).d("Equalizer disabled on all processors")
    }

    /**
     * Check if audio processor is set
     */
    fun isInitialized(): Boolean {
        return audioProcessors.isNotEmpty()
    }

    /**
     * Check if equalizer is enabled
     */
    @OptIn(UnstableApi::class)
    fun isEnabled(): Boolean {
        return audioProcessors.any { it.isEnabled() }
    }

    /**
     * Get information about the current EQ capabilities
     */
    fun getEqualizerInfo(): EqualizerInfo {
        return EqualizerInfo(
            supportsUnlimitedBands = true,
            maxBands = Int.MAX_VALUE,
            description = "Custom ExoPlayer AudioProcessor with biquad filters"
        )
    }

    /**
     * Release resources (not needed for AudioProcessor, but kept for API compatibility)
     */
    fun release() {
        // AudioProcessor is managed by ExoPlayer, we just clear our reference
        audioProcessors.clear()
        Timber.tag(TAG).d("Audio processor references cleared")
    }
}

/**
 * Information about equalizer capabilities
 */
data class EqualizerInfo(
    val supportsUnlimitedBands: Boolean,
    val maxBands: Int,
    val description: String
)
