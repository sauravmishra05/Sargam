package com.metrolist.music.eq.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.eq.data.ParametricEQ
import com.metrolist.music.eq.data.ParametricEQBand
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * Custom audio processor for ExoPlayer that applies parametric EQ using biquad filters
 * Uses ParametricEQ format from AutoEQ project
 */
@UnstableApi
@Suppress("DEPRECATION")
class CustomEqualizerAudioProcessor : AudioProcessor {

    private val dspLock = Any()

    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var isActive = false
    private var equalizerEnabled = false
    private var hasProcessedAudio = false

    @Volatile
    var diagnosticsEnabled: Boolean = false

    private var buffer: ByteBuffer = EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = EMPTY_BUFFER
    private var inputEnded = false

    private var filters: List<BiquadFilter> = emptyList()
    private var preampGain: Double = 1.0  // Linear preamp gain multiplier
    var stereoWidth: Double = 1.0         // Stereo width factor (1.0 = normal, >1.0 = wider soundstage)
    private var pendingProfile: ParametricEQ? = null
    private var currentProfile: ParametricEQ? = null

    // Smooth crossfade transition state to eliminate clicks/pops when switching EQ profiles live
    private var prevFilters: List<BiquadFilter> = emptyList()
    private var prevPreampGain: Double = 1.0
    private var prevStereoWidth: Double = 1.0
    private var prevWasActive: Boolean = false
    private var transitioningToBypass: Boolean = false
    private var fadeTotalFrames: Int = 0
    private var fadeProcessedFrames: Int = 0
    private var fadeRemainingFrames: Int = 0

    companion object {
        private const val TAG = "CustomEqualizerAudioProcessor"
        private const val TRANSITION_DURATION_SEC = 0.025
        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    }

    /**
     * Apply an EQ profile, smoothly crossfading when audio is actively flowing.
     */
    @JvmOverloads
    fun applyProfile(
        parametricEQ: ParametricEQ,
        smoothTransition: Boolean = hasProcessedAudio,
        targetStereoWidth: Double = this.stereoWidth,
    ) = synchronized(dspLock) {
        if (equalizerEnabled &&
            !transitioningToBypass &&
            currentProfile == parametricEQ &&
            stereoWidth == targetStereoWidth &&
            sampleRate > 0
        ) {
            // Identical profile already active; avoid disturbing continuous filter state
            return@synchronized
        }

        val hadActiveChain = equalizerEnabled && !transitioningToBypass
        val oldFilters = filters
        val oldPreamp = preampGain
        val oldStereo = stereoWidth

        currentProfile = parametricEQ
        stereoWidth = targetStereoWidth

        if (sampleRate == 0) {
            // Audio processor not configured yet, store as pending
            Timber.tag(TAG)
                .d("Audio processor not configured yet. Storing profile as pending with ${parametricEQ.bands.size} bands")
            pendingProfile = parametricEQ
            return@synchronized
        }

        // Convert preamp from dB to linear gain
        preampGain = 10.0.pow(parametricEQ.preamp / 20.0)

        createFilters(parametricEQ.bands)
        equalizerEnabled = true
        transitioningToBypass = false

        if (smoothTransition && hasProcessedAudio && sampleRate > 0) {
            prevFilters = if (hadActiveChain) oldFilters else emptyList()
            prevPreampGain = if (hadActiveChain) oldPreamp else 1.0
            prevStereoWidth = if (hadActiveChain) oldStereo else 1.0
            prevWasActive = hadActiveChain
            fadeTotalFrames = (sampleRate * TRANSITION_DURATION_SEC).toInt().coerceIn(64, 4096)
            fadeProcessedFrames = 0
            fadeRemainingFrames = fadeTotalFrames
        } else {
            clearTransitionState()
            filters.forEach { it.reset() }
        }

        Timber.tag(TAG)
            .d("Applied EQ profile with ${filters.size} bands, ${parametricEQ.preamp} dB preamp, smooth=$smoothTransition")
    }

    /**
     * Disable the equalizer, optionally ramping smoothly back to unity bypass during playback.
     */
    @JvmOverloads
    fun disable(smoothTransition: Boolean = hasProcessedAudio) = synchronized(dspLock) {
        val hadActiveEffect = equalizerEnabled && (filters.isNotEmpty() || preampGain != 1.0 || stereoWidth != 1.0)
        pendingProfile = null
        currentProfile = null

        if (smoothTransition && hasProcessedAudio && sampleRate > 0 && hadActiveEffect) {
            prevFilters = filters
            prevPreampGain = preampGain
            prevStereoWidth = stereoWidth
            prevWasActive = true
            filters = emptyList()
            preampGain = 1.0
            stereoWidth = 1.0
            equalizerEnabled = true
            transitioningToBypass = true
            fadeTotalFrames = (sampleRate * TRANSITION_DURATION_SEC).toInt().coerceIn(64, 4096)
            fadeProcessedFrames = 0
            fadeRemainingFrames = fadeTotalFrames
            Timber.tag(TAG).d("Equalizer smoothly transitioning to bypass")
            return@synchronized
        }

        equalizerEnabled = false
        filters.forEach { it.reset() }
        filters = emptyList()
        preampGain = 1.0
        stereoWidth = 1.0
        clearTransitionState()
        Timber.tag(TAG).d("Equalizer disabled")
    }

    /**
     * Check if equalizer is enabled
     */
    fun isEnabled(): Boolean = synchronized(dspLock) { equalizerEnabled && !transitioningToBypass }

    fun isTransitioning(): Boolean = synchronized(dspLock) { fadeRemainingFrames > 0 }

    private fun clearTransitionState() {
        prevFilters.forEach { it.reset() }
        prevFilters = emptyList()
        prevPreampGain = 1.0
        prevStereoWidth = 1.0
        prevWasActive = false
        transitioningToBypass = false
        fadeTotalFrames = 0
        fadeProcessedFrames = 0
        fadeRemainingFrames = 0
    }

    /**
     * Create biquad filters from ParametricEQ bands
     * Only creates filters for enabled bands below Nyquist frequency
     * Supports PK (peaking), LSC (low-shelf), and HSC (high-shelf) filter types
     */
    private fun createFilters(bands: List<ParametricEQBand>) {
        if (sampleRate == 0) {
            Timber.tag(TAG).w("Cannot create filters: sample rate not set")
            return
        }

        // Filter out disabled bands and frequencies above Nyquist limit
        filters = bands
            .filter { it.enabled && it.frequency < sampleRate / 2.0 }
            .map { band ->
                BiquadFilter(
                    sampleRate = sampleRate,
                    frequency = band.frequency,
                    gain = band.gain,
                    q = band.q,
                    filterType = band.filterType
                )
            }

        Timber.tag(TAG)
            .d("Created ${filters.size} biquad filters from ${bands.size} bands (PK/LSC/HSC)")
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat = synchronized(dspLock) {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        val wasTransitioningToBypass = transitioningToBypass
        clearTransitionState()
        hasProcessedAudio = false

        Timber.tag(TAG)
            .d("Configured: sampleRate=$sampleRate, channels=$channelCount, encoding=$encoding")

        if (wasTransitioningToBypass) {
            equalizerEnabled = false
            filters.forEach { it.reset() }
            filters = emptyList()
            preampGain = 1.0
            stereoWidth = 1.0
        } else {
            // Apply pending or active profile on configure
            val profileToApply = pendingProfile ?: currentProfile
            if (profileToApply != null && (pendingProfile != null || equalizerEnabled)) {
                preampGain = 10.0.pow(profileToApply.preamp / 20.0)
                createFilters(profileToApply.bands)
                equalizerEnabled = true
                pendingProfile = null
                Timber.tag(TAG)
                    .d("Applied profile on configure with ${filters.size} bands, sampleRate=$sampleRate and ${profileToApply.preamp} dB preamp")
            }
        }

        // Support 16-bit, packed 24-bit, 32-bit PCM, and 32-bit float stereo/mono
        val isSupportedEncoding = encoding == C.ENCODING_PCM_16BIT ||
            encoding == C.ENCODING_PCM_24BIT ||
            encoding == C.ENCODING_PCM_32BIT ||
            encoding == C.ENCODING_PCM_FLOAT
        if (!isSupportedEncoding || channelCount !in 1..2) {
            isActive = false
            return@synchronized AudioProcessor.AudioFormat.NOT_SET
        }

        isActive = true
        return@synchronized inputAudioFormat
    }

    override fun isActive(): Boolean = isActive

    private fun replaceOutputBuffer(size: Int): ByteBuffer {
        if (buffer.capacity() < size) {
            buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        } else {
            buffer.clear()
        }
        outputBuffer = buffer
        return outputBuffer
    }

    override fun queueInput(inputBuffer: ByteBuffer) = synchronized(dspLock) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return@synchronized

        val inTransition = fadeRemainingFrames > 0
        val hasFilters = equalizerEnabled && filters.isNotEmpty()
        val hasEffect = inTransition || hasFilters || stereoWidth != 1.0 || preampGain != 1.0
        val runDiagnostics = diagnosticsEnabled

        val out = replaceOutputBuffer(remaining)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        if (!hasEffect && !runDiagnostics) {
            out.put(inputBuffer)
            out.flip()
            return@synchronized
        }

        if (!hasEffect) {
            accumulateBypassDiagnostics(inputBuffer)
            out.put(inputBuffer)
            out.flip()
            logEqDiagnostics()
            return@synchronized
        }

        hasProcessedAudio = true

        // Process audio samples
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                processAudioBuffer16Bit(inputBuffer, out)
            }
            C.ENCODING_PCM_24BIT -> {
                processAudioBuffer24Bit(inputBuffer, out)
            }
            C.ENCODING_PCM_32BIT -> {
                processAudioBuffer32Bit(inputBuffer, out)
            }
            C.ENCODING_PCM_FLOAT -> {
                processAudioBufferFloat(inputBuffer, out)
            }
            else -> {
                out.put(inputBuffer)
            }
        }

        out.flip()
    }

    /**
     * Soft saturation limiter to prevent digital clipping without step discontinuity or audible distortion.
     * Below 0.95: 100% linear and transparent.
     * Above 0.95: smooth C1 continuous knee approaching 1.0.
     */
    private fun softLimit(sample: Double): Double {
        if (sample.isNaN() || sample.isInfinite()) return 0.0
        val absSample = kotlin.math.abs(sample)
        return if (absSample <= 0.95) {
            sample
        } else {
            val sign = if (sample > 0) 1.0 else -1.0
            val over = absSample - 0.95
            sign * (0.95 + 0.05 * kotlin.math.tanh(over / 0.05))
        }
    }

    private var diagSampleCount = 0
    private var diagInSumSq = 0.0
    private var diagOutSumSq = 0.0
    private var diagInPeak = 0.0
    private var diagOutPeak = 0.0

    private fun resetDiagnostics() {
        diagSampleCount = 0
        diagInSumSq = 0.0
        diagOutSumSq = 0.0
        diagInPeak = 0.0
        diagOutPeak = 0.0
    }

    private fun accumulateBypassDiagnostics(input: ByteBuffer) {
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 2
        }
        val sampleCount = input.remaining() / bytesPerSample
        if (sampleCount == 0) return

        val originalPosition = input.position()
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                repeat(sampleCount) {
                    val sample = input.getShort().toDouble() / 32768.0
                    diagInSumSq += sample * sample
                    diagOutSumSq += sample * sample
                    val absVal = kotlin.math.abs(sample)
                    if (absVal > diagInPeak) diagInPeak = absVal
                    if (absVal > diagOutPeak) diagOutPeak = absVal
                    diagSampleCount++
                }
            }
            C.ENCODING_PCM_24BIT -> {
                repeat(sampleCount) {
                    val b0 = input.get().toInt() and 0xFF
                    val b1 = input.get().toInt() and 0xFF
                    val b2 = input.get().toInt()
                    val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                    val sample = sample24.toDouble() / 8388608.0
                    diagInSumSq += sample * sample
                    diagOutSumSq += sample * sample
                    val absVal = kotlin.math.abs(sample)
                    if (absVal > diagInPeak) diagInPeak = absVal
                    if (absVal > diagOutPeak) diagOutPeak = absVal
                    diagSampleCount++
                }
            }
            C.ENCODING_PCM_32BIT -> {
                repeat(sampleCount) {
                    val sample = input.getInt().toDouble() / 2147483648.0
                    diagInSumSq += sample * sample
                    diagOutSumSq += sample * sample
                    val absVal = kotlin.math.abs(sample)
                    if (absVal > diagInPeak) diagInPeak = absVal
                    if (absVal > diagOutPeak) diagOutPeak = absVal
                    diagSampleCount++
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                repeat(sampleCount) {
                    val raw = input.getFloat().toDouble()
                    val sample = if (raw.isNaN() || raw.isInfinite()) 0.0 else raw
                    diagInSumSq += sample * sample
                    diagOutSumSq += sample * sample
                    val absVal = kotlin.math.abs(sample)
                    if (absVal > diagInPeak) diagInPeak = absVal
                    if (absVal > diagOutPeak) diagOutPeak = absVal
                    diagSampleCount++
                }
            }
        }
        input.position(originalPosition)
    }

    private fun logEqDiagnostics() {
        val targetInterval = if (sampleRate > 0 && channelCount > 0) sampleRate * channelCount else 44100
        if (diagSampleCount >= targetInterval) {
            val inRms = kotlin.math.sqrt(diagInSumSq / diagSampleCount)
            val outRms = kotlin.math.sqrt(diagOutSumSq / diagSampleCount)

            val inRmsDbfs = if (inRms > 1e-6) 20.0 * kotlin.math.log10(inRms) else -120.0
            val outRmsDbfs = if (outRms > 1e-6) 20.0 * kotlin.math.log10(outRms) else -120.0
            val inPeakDbfs = if (diagInPeak > 1e-6) 20.0 * kotlin.math.log10(diagInPeak) else -120.0
            val outPeakDbfs = if (diagOutPeak > 1e-6) 20.0 * kotlin.math.log10(diagOutPeak) else -120.0

            val diffDb = outRmsDbfs - inRmsDbfs

            Timber.tag("SARGAM_AUDIO_DIAG").d(
                "CustomEqualizerProcessor: eqEnabled=$equalizerEnabled, preampGain=%.4f | " +
                "inRms=%.2f dBFS, outRms=%.2f dBFS | inPeak=%.2f dBFS, outPeak=%.2f dBFS | " +
                "diff=%.2f dB",
                preampGain, inRmsDbfs, outRmsDbfs, inPeakDbfs, outPeakDbfs, diffDb
            )

            diagSampleCount = 0
            diagInSumSq = 0.0
            diagOutSumSq = 0.0
            diagInPeak = 0.0
            diagOutPeak = 0.0
        }
    }

    /**
     * Process a single mono normalized sample through active EQ chain and any active transition crossfade.
     */
    private fun processNormalizedMonoFrame(sample: Double): Double {
        val activeFilters = if (equalizerEnabled && !transitioningToBypass) filters else emptyList()
        var newProcessed = sample
        for (filter in activeFilters) {
            newProcessed = filter.processLeft(newProcessed)
        }
        if (!transitioningToBypass) {
            newProcessed *= preampGain
        }

        if (fadeRemainingFrames <= 0) {
            return newProcessed
        }

        var oldProcessed = sample
        if (prevWasActive) {
            for (filter in prevFilters) {
                oldProcessed = filter.processLeft(oldProcessed)
            }
            oldProcessed *= prevPreampGain
        }

        val alpha = ((fadeProcessedFrames + 1).toDouble() / fadeTotalFrames.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        advanceTransitionFrame()
        return (1.0 - alpha) * oldProcessed + alpha * newProcessed
    }

    /**
     * Process a stereo normalized frame through active EQ chain and any active transition crossfade.
     */
    private fun processNormalizedStereoFrame(
        leftSample: Double,
        rightSample: Double,
    ): Pair<Double, Double> {
        val activeFilters = if (equalizerEnabled && !transitioningToBypass) filters else emptyList()
        var newL = leftSample
        var newR = rightSample
        for (filter in activeFilters) {
            newL = filter.processLeft(newL)
            newR = filter.processRight(newR)
        }
        if (!transitioningToBypass) {
            if (stereoWidth != 1.0) {
                val mid = (newL + newR) * 0.5
                val side = (newL - newR) * 0.5 * stereoWidth
                newL = mid + side
                newR = mid - side
            }
            newL *= preampGain
            newR *= preampGain
        }

        if (fadeRemainingFrames <= 0) {
            return newL to newR
        }

        var oldL = leftSample
        var oldR = rightSample
        if (prevWasActive) {
            for (filter in prevFilters) {
                oldL = filter.processLeft(oldL)
                oldR = filter.processRight(oldR)
            }
            if (prevStereoWidth != 1.0) {
                val mid = (oldL + oldR) * 0.5
                val side = (oldL - oldR) * 0.5 * prevStereoWidth
                oldL = mid + side
                oldR = mid - side
            }
            oldL *= prevPreampGain
            oldR *= prevPreampGain
        }

        val alpha = ((fadeProcessedFrames + 1).toDouble() / fadeTotalFrames.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        advanceTransitionFrame()
        val blendedL = (1.0 - alpha) * oldL + alpha * newL
        val blendedR = (1.0 - alpha) * oldR + alpha * newR
        return blendedL to blendedR
    }

    private fun advanceTransitionFrame() {
        fadeProcessedFrames++
        fadeRemainingFrames--
        if (fadeRemainingFrames <= 0) {
            val finishToBypass = transitioningToBypass
            clearTransitionState()
            if (finishToBypass) {
                equalizerEnabled = false
            }
        }
    }

    /**
     * Process 16-bit PCM audio through all biquad filters
     */
    private fun processAudioBuffer16Bit(input: ByteBuffer, output: ByteBuffer) {
        val sampleCount = input.remaining() / 2 // 2 bytes per 16-bit sample
        val runDiagnostics = diagnosticsEnabled

        repeat(sampleCount / channelCount) {
            when (channelCount) {
                1 -> {
                    // Mono 16-bit
                    val sample = input.getShort().toDouble() / 32768.0 // Normalize to [-1, 1]
                    val processed = processNormalizedMonoFrame(sample)

                    // Soft saturation limiter to prevent harsh digital square-wave clipping
                    val limited = softLimit(processed)

                    // Clamp and convert back to 16-bit
                    val outputSample = (limited * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort()
                    output.putShort(outputSample)

                    if (runDiagnostics) {
                        val outNorm = outputSample.toDouble() / 32768.0
                        diagInSumSq += sample * sample
                        diagOutSumSq += outNorm * outNorm
                        if (kotlin.math.abs(sample) > diagInPeak) diagInPeak = kotlin.math.abs(sample)
                        if (kotlin.math.abs(outNorm) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNorm)
                        diagSampleCount++
                    }
                }
                2 -> {
                    // Stereo 16-bit
                    val leftSample = input.getShort().toDouble() / 32768.0
                    val rightSample = input.getShort().toDouble() / 32768.0

                    val (processedLeft, processedRight) = processNormalizedStereoFrame(leftSample, rightSample)

                    // Soft saturation limiter to prevent harsh digital square-wave clipping
                    val limitedLeft = softLimit(processedLeft)
                    val limitedRight = softLimit(processedRight)

                    // Clamp and convert back to 16-bit
                    val outputLeft = (limitedLeft * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort()
                    val outputRight = (limitedRight * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort()

                    output.putShort(outputLeft)
                    output.putShort(outputRight)

                    if (runDiagnostics) {
                        val outNormL = outputLeft.toDouble() / 32768.0
                        val outNormR = outputRight.toDouble() / 32768.0

                        diagInSumSq += leftSample * leftSample + rightSample * rightSample
                        diagOutSumSq += outNormL * outNormL + outNormR * outNormR
                        if (kotlin.math.abs(leftSample) > diagInPeak) diagInPeak = kotlin.math.abs(leftSample)
                        if (kotlin.math.abs(rightSample) > diagInPeak) diagInPeak = kotlin.math.abs(rightSample)
                        if (kotlin.math.abs(outNormL) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNormL)
                        if (kotlin.math.abs(outNormR) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNormR)
                        diagSampleCount += 2
                    }
                }
                else -> {
                    repeat(channelCount) {
                        output.putShort(input.getShort())
                    }
                }
            }
        }
        if (runDiagnostics) {
            logEqDiagnostics()
        }
    }

    /**
     * Process packed 24-bit signed little-endian PCM audio through all biquad filters
     */
    private fun processAudioBuffer24Bit(input: ByteBuffer, output: ByteBuffer) {
        val sampleCount = input.remaining() / 3 // 3 bytes per 24-bit sample
        val runDiagnostics = diagnosticsEnabled

        repeat(sampleCount / channelCount) {
            when (channelCount) {
                1 -> {
                    // Mono 24-bit signed PCM
                    val b0 = input.get().toInt() and 0xFF
                    val b1 = input.get().toInt() and 0xFF
                    val b2 = input.get().toInt() // signed byte sign-extends to 32-bit int
                    val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                    val normalized = sample24.toDouble() / 8388608.0

                    val processed = processNormalizedMonoFrame(normalized)
                    val limited = softLimit(processed)
                    val outputSample = (limited * 8388608.0).coerceIn(-8388608.0, 8388607.0).toInt()

                    output.put((outputSample and 0xFF).toByte())
                    output.put(((outputSample shr 8) and 0xFF).toByte())
                    output.put(((outputSample shr 16) and 0xFF).toByte())

                    if (runDiagnostics) {
                        val outNorm = outputSample.toDouble() / 8388608.0
                        diagInSumSq += normalized * normalized
                        diagOutSumSq += outNorm * outNorm
                        if (kotlin.math.abs(normalized) > diagInPeak) diagInPeak = kotlin.math.abs(normalized)
                        if (kotlin.math.abs(outNorm) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNorm)
                        diagSampleCount++
                    }
                }
                2 -> {
                    // Stereo 24-bit signed PCM
                    val b0L = input.get().toInt() and 0xFF
                    val b1L = input.get().toInt() and 0xFF
                    val b2L = input.get().toInt()
                    val sample24L = (b2L shl 16) or (b1L shl 8) or b0L
                    val normalizedL = sample24L.toDouble() / 8388608.0

                    val b0R = input.get().toInt() and 0xFF
                    val b1R = input.get().toInt() and 0xFF
                    val b2R = input.get().toInt()
                    val sample24R = (b2R shl 16) or (b1R shl 8) or b0R
                    val normalizedR = sample24R.toDouble() / 8388608.0

                    val (processedLeft, processedRight) = processNormalizedStereoFrame(normalizedL, normalizedR)

                    val limitedLeft = softLimit(processedLeft)
                    val limitedRight = softLimit(processedRight)

                    val outputLeft = (limitedLeft * 8388608.0).coerceIn(-8388608.0, 8388607.0).toInt()
                    val outputRight = (limitedRight * 8388608.0).coerceIn(-8388608.0, 8388607.0).toInt()

                    output.put((outputLeft and 0xFF).toByte())
                    output.put(((outputLeft shr 8) and 0xFF).toByte())
                    output.put(((outputLeft shr 16) and 0xFF).toByte())

                    output.put((outputRight and 0xFF).toByte())
                    output.put(((outputRight shr 8) and 0xFF).toByte())
                    output.put(((outputRight shr 16) and 0xFF).toByte())

                    if (runDiagnostics) {
                        val outNormL = outputLeft.toDouble() / 8388608.0
                        val outNormR = outputRight.toDouble() / 8388608.0

                        diagInSumSq += normalizedL * normalizedL + normalizedR * normalizedR
                        diagOutSumSq += outNormL * outNormL + outNormR * outNormR
                        if (kotlin.math.abs(normalizedL) > diagInPeak) diagInPeak = kotlin.math.abs(normalizedL)
                        if (kotlin.math.abs(normalizedR) > diagInPeak) diagInPeak = kotlin.math.abs(normalizedR)
                        if (kotlin.math.abs(outNormL) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNormL)
                        if (kotlin.math.abs(outNormR) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNormR)
                        diagSampleCount += 2
                    }
                }
                else -> {
                    repeat(channelCount * 3) {
                        output.put(input.get())
                    }
                }
            }
        }
        if (runDiagnostics) {
            logEqDiagnostics()
        }
    }

    /**
     * Process 32-bit signed little-endian PCM audio through all biquad filters
     */
    private fun processAudioBuffer32Bit(input: ByteBuffer, output: ByteBuffer) {
        val sampleCount = input.remaining() / 4
        val runDiagnostics = diagnosticsEnabled

        repeat(sampleCount / channelCount) {
            when (channelCount) {
                1 -> {
                    val sample = input.getInt().toDouble() / 2147483648.0
                    val limited = softLimit(processNormalizedMonoFrame(sample))
                    val outInt = (limited * 2147483648.0).coerceIn(-2147483648.0, 2147483647.0).toLong().toInt()
                    output.putInt(outInt)

                    if (runDiagnostics) {
                        val outNorm = outInt.toDouble() / 2147483648.0
                        diagInSumSq += sample * sample
                        diagOutSumSq += outNorm * outNorm
                        if (kotlin.math.abs(sample) > diagInPeak) diagInPeak = kotlin.math.abs(sample)
                        if (kotlin.math.abs(outNorm) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNorm)
                        diagSampleCount++
                    }
                }
                2 -> {
                    val leftSample = input.getInt().toDouble() / 2147483648.0
                    val rightSample = input.getInt().toDouble() / 2147483648.0
                    val (processedLeft, processedRight) = processNormalizedStereoFrame(leftSample, rightSample)
                    val outLeft = (softLimit(processedLeft) * 2147483648.0).coerceIn(-2147483648.0, 2147483647.0).toLong().toInt()
                    val outRight = (softLimit(processedRight) * 2147483648.0).coerceIn(-2147483648.0, 2147483647.0).toLong().toInt()
                    output.putInt(outLeft)
                    output.putInt(outRight)

                    if (runDiagnostics) {
                        val outNormL = outLeft.toDouble() / 2147483648.0
                        val outNormR = outRight.toDouble() / 2147483648.0
                        diagInSumSq += leftSample * leftSample + rightSample * rightSample
                        diagOutSumSq += outNormL * outNormL + outNormR * outNormR
                        if (kotlin.math.abs(leftSample) > diagInPeak) diagInPeak = kotlin.math.abs(leftSample)
                        if (kotlin.math.abs(rightSample) > diagInPeak) diagInPeak = kotlin.math.abs(rightSample)
                        if (kotlin.math.abs(outNormL) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNormL)
                        if (kotlin.math.abs(outNormR) > diagOutPeak) diagOutPeak = kotlin.math.abs(outNormR)
                        diagSampleCount += 2
                    }
                }
                else -> {
                    repeat(channelCount) {
                        output.putInt(input.getInt())
                    }
                }
            }
        }
        if (runDiagnostics) {
            logEqDiagnostics()
        }
    }

    /**
     * Process 32-bit IEEE float little-endian PCM audio through all biquad filters
     */
    private fun processAudioBufferFloat(input: ByteBuffer, output: ByteBuffer) {
        val sampleCount = input.remaining() / 4
        val runDiagnostics = diagnosticsEnabled

        repeat(sampleCount / channelCount) {
            when (channelCount) {
                1 -> {
                    val raw = input.getFloat().toDouble()
                    val sample = if (raw.isNaN() || raw.isInfinite()) 0.0 else raw
                    val limited = softLimit(processNormalizedMonoFrame(sample)).coerceIn(-1.0, 1.0)
                    output.putFloat(limited.toFloat())

                    if (runDiagnostics) {
                        diagInSumSq += sample * sample
                        diagOutSumSq += limited * limited
                        if (kotlin.math.abs(sample) > diagInPeak) diagInPeak = kotlin.math.abs(sample)
                        if (kotlin.math.abs(limited) > diagOutPeak) diagOutPeak = kotlin.math.abs(limited)
                        diagSampleCount++
                    }
                }
                2 -> {
                    val rawL = input.getFloat().toDouble()
                    val rawR = input.getFloat().toDouble()
                    val leftSample = if (rawL.isNaN() || rawL.isInfinite()) 0.0 else rawL
                    val rightSample = if (rawR.isNaN() || rawR.isInfinite()) 0.0 else rawR
                    val (processedLeft, processedRight) = processNormalizedStereoFrame(leftSample, rightSample)
                    val limitedLeft = softLimit(processedLeft).coerceIn(-1.0, 1.0)
                    val limitedRight = softLimit(processedRight).coerceIn(-1.0, 1.0)
                    output.putFloat(limitedLeft.toFloat())
                    output.putFloat(limitedRight.toFloat())

                    if (runDiagnostics) {
                        diagInSumSq += leftSample * leftSample + rightSample * rightSample
                        diagOutSumSq += limitedLeft * limitedLeft + limitedRight * limitedRight
                        if (kotlin.math.abs(leftSample) > diagInPeak) diagInPeak = kotlin.math.abs(leftSample)
                        if (kotlin.math.abs(rightSample) > diagInPeak) diagInPeak = kotlin.math.abs(rightSample)
                        if (kotlin.math.abs(limitedLeft) > diagOutPeak) diagOutPeak = kotlin.math.abs(limitedLeft)
                        if (kotlin.math.abs(limitedRight) > diagOutPeak) diagOutPeak = kotlin.math.abs(limitedRight)
                        diagSampleCount += 2
                    }
                }
                else -> {
                    repeat(channelCount) {
                        output.putFloat(input.getFloat())
                    }
                }
            }
        }
        if (runDiagnostics) {
            logEqDiagnostics()
        }
    }

    override fun getOutput(): ByteBuffer {
        // Return output buffer ready for reading (already flipped in queueInput)
        val buffer = outputBuffer
        outputBuffer = EMPTY_BUFFER
        return buffer
    }

    override fun isEnded(): Boolean {
        return inputEnded && outputBuffer.remaining() == 0
    }

    @Deprecated("Deprecated in Java")
    override fun flush() = synchronized(dspLock) {
        outputBuffer = EMPTY_BUFFER
        buffer.clear()
        inputEnded = false
        hasProcessedAudio = false
        clearTransitionState()
        resetDiagnostics()

        // Reset filter states
        filters.forEach { it.reset() }
    }

    override fun reset() = synchronized(dspLock) {
        @Suppress("DEPRECATION")
        flush()
        buffer = EMPTY_BUFFER
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        isActive = false
        filters.forEach { it.reset() }
        resetDiagnostics()
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }
}
