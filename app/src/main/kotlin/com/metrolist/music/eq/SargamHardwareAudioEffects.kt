package com.metrolist.music.eq

import android.media.audiofx.BassBoost
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import timber.log.Timber

/**
 * Controller for Android hardware AudioSession effects (BassBoost, Virtualizer, LoudnessEnhancer)
 * Handles hardware DSP capabilities and catches unsupported operation exceptions gracefully.
 */
class SargamHardwareAudioEffects {

    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var currentSessionId: Int = -1

    companion object {
        private const val TAG = "SargamHardwareAudioFX"
    }

    /**
     * Attach hardware audio effects to the active ExoPlayer audio session ID
     */
    @Synchronized
    fun attachToAudioSession(sessionId: Int): Boolean {
        if (sessionId <= 0) return false
        if (currentSessionId == sessionId && isAttached()) return true

        release()
        currentSessionId = sessionId

        var success = false

        // Try initializing BassBoost
        try {
            bassBoost = BassBoost(0, sessionId).apply {
                enabled = false
            }
            success = true
            Timber.tag(TAG).d("Hardware BassBoost initialized for session $sessionId")
        } catch (e: Exception) {
            Timber.tag(TAG).w("Hardware BassBoost unsupported on session $sessionId: ${e.message}")
            bassBoost = null
        }

        // Try initializing Virtualizer
        try {
            virtualizer = Virtualizer(0, sessionId).apply {
                enabled = false
            }
            success = true
            Timber.tag(TAG).d("Hardware Virtualizer initialized for session $sessionId")
        } catch (e: Exception) {
            Timber.tag(TAG).w("Hardware Virtualizer unsupported on session $sessionId: ${e.message}")
            virtualizer = null
        }

        // Try initializing LoudnessEnhancer
        try {
            loudnessEnhancer = LoudnessEnhancer(sessionId).apply {
                enabled = false
            }
            success = true
            Timber.tag(TAG).d("Hardware LoudnessEnhancer initialized for session $sessionId")
        } catch (e: Exception) {
            Timber.tag(TAG).w("Hardware LoudnessEnhancer unsupported on session $sessionId: ${e.message}")
            loudnessEnhancer = null
        }

        return success
    }

    fun isAttached(): Boolean {
        return bassBoost != null || virtualizer != null || loudnessEnhancer != null
    }

    /**
     * Apply bass boost strength (0 to 1000 millibels / level)
     */
    @Synchronized
    fun setBassBoostStrength(strength: Short, enabled: Boolean) {
        val bb = bassBoost ?: return
        val shouldEnable = enabled && strength > 0
        try {
            if (!shouldEnable) {
                try {
                    bb.enabled = false
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Failed to disable BassBoost: ${e.message}")
                }
                try {
                    if (bb.strengthSupported) {
                        bb.setStrength(0)
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Failed to reset BassBoost strength: ${e.message}")
                }
            } else {
                if (bb.strengthSupported) {
                    bb.setStrength(strength.coerceIn(0, 1000))
                }
                bb.enabled = true
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e("Failed to set BassBoost strength: ${e.message}")
            try {
                bb.enabled = false
            } catch (_: Exception) {}
        }
    }

    /**
     * Apply virtualizer strength (0 to 1000)
     */
    @Synchronized
    fun setVirtualizerStrength(strength: Short, enabled: Boolean) {
        val virt = virtualizer ?: return
        val shouldEnable = enabled && strength > 0
        try {
            if (!shouldEnable) {
                try {
                    virt.enabled = false
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Failed to disable Virtualizer: ${e.message}")
                }
                try {
                    if (virt.strengthSupported) {
                        virt.setStrength(0)
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Failed to reset Virtualizer strength: ${e.message}")
                }
            } else {
                if (virt.strengthSupported) {
                    virt.setStrength(strength.coerceIn(0, 1000))
                }
                virt.enabled = true
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e("Failed to set Virtualizer strength: ${e.message}")
            try {
                virt.enabled = false
            } catch (_: Exception) {}
        }
    }

    /**
     * Apply loudness enhancer target gain in mB (millibels, e.g. 200mB = +2dB)
     */
    @Synchronized
    fun setLoudnessEnhancerGain(targetGainMb: Int, enabled: Boolean) {
        val le = loudnessEnhancer ?: return
        val shouldEnable = enabled && targetGainMb > 0
        try {
            if (!shouldEnable) {
                try {
                    le.enabled = false
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Failed to disable LoudnessEnhancer: ${e.message}")
                }
                try {
                    le.setTargetGain(0)
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Failed to reset LoudnessEnhancer gain: ${e.message}")
                }
            } else {
                le.setTargetGain(targetGainMb.coerceIn(0, 1000))
                le.enabled = true
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e("Failed to set LoudnessEnhancer gain: ${e.message}")
            try {
                le.enabled = false
            } catch (_: Exception) {}
        }
    }

    /**
     * Disable all hardware audio effects unconditionally
     */
    @Synchronized
    fun disableAll() {
        setBassBoostStrength(0, false)
        setVirtualizerStrength(0, false)
        setLoudnessEnhancerGain(0, false)
    }

    /**
     * Release hardware effect resources safely
     */
    @Synchronized
    fun release() {
        disableAll()

        try {
            bassBoost?.release()
        } catch (e: Exception) {
            Timber.tag(TAG).w("Error releasing BassBoost: ${e.message}")
        } finally {
            bassBoost = null
        }

        try {
            virtualizer?.release()
        } catch (e: Exception) {
            Timber.tag(TAG).w("Error releasing Virtualizer: ${e.message}")
        } finally {
            virtualizer = null
        }

        try {
            loudnessEnhancer?.release()
        } catch (e: Exception) {
            Timber.tag(TAG).w("Error releasing LoudnessEnhancer: ${e.message}")
        } finally {
            loudnessEnhancer = null
        }

        currentSessionId = -1
    }
}
