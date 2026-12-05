package com.metrolist.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow

@UnstableApi
@Suppress("DEPRECATION")
class VolumeNormalizationAudioProcessor : AudioProcessor {

    private val dspLock = Any()

    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 0
    private var isActive = false
    private var hasProcessedAudio = false

    @Volatile
    var enabled = false
        set(value) {
            synchronized(dspLock) {
                if (field != value) {
                    field = value
                    updateRampLocked()
                    Timber.tag(TAG).d("Normalization processor enabled: $value")
                }
            }
        }

    @Volatile
    var diagnosticsEnabled: Boolean = false

    private var buffer: ByteBuffer = EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = EMPTY_BUFFER
    private var inputEnded = false

    private data class GainState(val targetGainMb: Int, val linearGain: Double)

    @Volatile
    private var currentGain: GainState = GainState(0, 1.0)
    private var appliedLinearGain: Double = 1.0
    private var rampStepPerFrame: Double = 0.0

    companion object {
        private const val TAG = "VolumeNormalizationProcessor"
        private const val SMOOTH_TRANSITION_SEC = 0.025
        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    }

    fun setTargetGain(gainMb: Int) {
        synchronized(dspLock) {
            if (currentGain.targetGainMb != gainMb) {
                val linearGain = 10.0.pow(gainMb / 2000.0)
                currentGain = GainState(gainMb, linearGain)
                updateRampLocked()
                Timber.tag(TAG).d("Target gain set to $gainMb mB (Linear multiplier: $linearGain)")
            }
        }
    }

    fun currentAppliedGain(): Double = synchronized(dspLock) { appliedLinearGain }

    fun isRamping(): Boolean = synchronized(dspLock) {
        abs(appliedLinearGain - targetLinearGainLocked()) > 1e-6
    }

    private fun targetLinearGainLocked(): Double =
        if (enabled) currentGain.linearGain else 1.0

    private fun updateRampLocked() {
        val target = targetLinearGainLocked()
        if (!hasProcessedAudio || sampleRate <= 0) {
            appliedLinearGain = target
            rampStepPerFrame = 0.0
        } else {
            val totalRampFrames = (sampleRate * SMOOTH_TRANSITION_SEC).coerceAtLeast(1.0)
            rampStepPerFrame = abs(target - appliedLinearGain) / totalRampFrames
        }
    }

    private fun stepGainTowardTarget(target: Double): Double {
        if (rampStepPerFrame <= 0.0 || abs(appliedLinearGain - target) <= rampStepPerFrame) {
            appliedLinearGain = target
        } else if (appliedLinearGain < target) {
            appliedLinearGain = (appliedLinearGain + rampStepPerFrame).coerceAtMost(target)
        } else {
            appliedLinearGain = (appliedLinearGain - rampStepPerFrame).coerceAtLeast(target)
        }
        return appliedLinearGain
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat = synchronized(dspLock) {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding

        bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT -> 4
            C.ENCODING_PCM_FLOAT -> 4
            else -> {
                isActive = false
                return@synchronized AudioProcessor.AudioFormat.NOT_SET
            }
        }

        if (sampleRate <= 0 || channelCount <= 0) {
            isActive = false
            return@synchronized AudioProcessor.AudioFormat.NOT_SET
        }

        hasProcessedAudio = false
        appliedLinearGain = targetLinearGainLocked()
        rampStepPerFrame = 0.0

        Timber.tag(TAG).d("Configured: sampleRate=$sampleRate, channels=$channelCount, encoding=$encoding")

        isActive = true
        return@synchronized AudioProcessor.AudioFormat(sampleRate, channelCount, encoding)
    }

    override fun isActive(): Boolean = isActive

    private var diagSampleCount = 0
    private var diagInSumSq = 0.0
    private var diagOutSumSq = 0.0
    private var diagInPeak = 0.0
    private var diagOutPeak = 0.0

    override fun queueInput(inputBuffer: ByteBuffer) = synchronized(dspLock) {
        val gain = currentGain
        val targetLinear = if (enabled) gain.linearGain else 1.0
        val runDiagnostics = diagnosticsEnabled

        val inputSize = inputBuffer.remaining()
        if (inputSize == 0 || bytesPerSample <= 0 || channelCount <= 0) return@synchronized

        val frameBytes = bytesPerSample * channelCount
        val frameCount = inputSize / frameBytes
        val processableBytes = frameCount * frameBytes
        if (processableBytes == 0) return@synchronized

        val out = replaceOutputBuffer(processableBytes)
        hasProcessedAudio = true

        val isBypass = (!enabled || gain.targetGainMb == 0) && abs(appliedLinearGain - 1.0) <= 1e-6
        if (isBypass && !runDiagnostics) {
            appliedLinearGain = 1.0
            val oldLimit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + processableBytes)
            out.put(inputBuffer)
            inputBuffer.limit(oldLimit)
            out.flip()
            return@synchronized
        }

        val applyGain = enabled && gain.targetGainMb != 0 || abs(appliedLinearGain - 1.0) > 1e-6

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                repeat(frameCount) {
                    val frameGain = if (applyGain) stepGainTowardTarget(targetLinear) else 1.0
                    repeat(channelCount) {
                        val sample = inputBuffer.getShort()
                        val processed = if (applyGain && frameGain != 1.0) {
                            (sample * frameGain)
                                .coerceIn(-32768.0, 32767.0)
                                .toInt()
                                .toShort()
                        } else {
                            sample
                        }
                        out.putShort(processed)

                        if (runDiagnostics) {
                            val inNorm = sample.toDouble() / 32768.0
                            val outNorm = processed.toDouble() / 32768.0
                            diagInSumSq += inNorm * inNorm
                            diagOutSumSq += outNorm * outNorm
                            if (abs(inNorm) > diagInPeak) diagInPeak = abs(inNorm)
                            if (abs(outNorm) > diagOutPeak) diagOutPeak = abs(outNorm)
                            diagSampleCount++
                        }
                    }
                }
            }

            C.ENCODING_PCM_24BIT -> {
                repeat(frameCount) {
                    val frameGain = if (applyGain) stepGainTowardTarget(targetLinear) else 1.0
                    repeat(channelCount) {
                        val b0 = inputBuffer.get().toInt() and 0xFF
                        val b1 = inputBuffer.get().toInt() and 0xFF
                        val b2 = inputBuffer.get().toInt()
                        val sample = (b2 shl 16) or (b1 shl 8) or b0

                        val processed = if (applyGain && frameGain != 1.0) {
                            (sample * frameGain)
                                .coerceIn(-8388608.0, 8388607.0)
                                .toInt()
                        } else {
                            sample
                        }

                        out.put((processed and 0xFF).toByte())
                        out.put(((processed shr 8) and 0xFF).toByte())
                        out.put(((processed shr 16) and 0xFF).toByte())

                        if (runDiagnostics) {
                            val inNorm = sample.toDouble() / 8388608.0
                            val outNorm = processed.toDouble() / 8388608.0
                            diagInSumSq += inNorm * inNorm
                            diagOutSumSq += outNorm * outNorm
                            if (abs(inNorm) > diagInPeak) diagInPeak = abs(inNorm)
                            if (abs(outNorm) > diagOutPeak) diagOutPeak = abs(outNorm)
                            diagSampleCount++
                        }
                    }
                }
            }

            C.ENCODING_PCM_32BIT -> {
                repeat(frameCount) {
                    val frameGain = if (applyGain) stepGainTowardTarget(targetLinear) else 1.0
                    repeat(channelCount) {
                        val sample = inputBuffer.getInt()
                        val processed = if (applyGain && frameGain != 1.0) {
                            (sample * frameGain)
                                .coerceIn(-2147483648.0, 2147483647.0)
                                .toLong()
                                .toInt()
                        } else {
                            sample
                        }
                        out.putInt(processed)

                        if (runDiagnostics) {
                            val inNorm = sample.toDouble() / 2147483648.0
                            val outNorm = processed.toDouble() / 2147483648.0
                            diagInSumSq += inNorm * inNorm
                            diagOutSumSq += outNorm * outNorm
                            if (abs(inNorm) > diagInPeak) diagInPeak = abs(inNorm)
                            if (abs(outNorm) > diagOutPeak) diagOutPeak = abs(outNorm)
                            diagSampleCount++
                        }
                    }
                }
            }

            C.ENCODING_PCM_FLOAT -> {
                val frameGainFloatSupport = applyGain
                repeat(frameCount) {
                    val frameGain = if (frameGainFloatSupport) stepGainTowardTarget(targetLinear).toFloat() else 1.0f
                    repeat(channelCount) {
                        val sample = inputBuffer.getFloat()
                        val processed = if (frameGainFloatSupport && (frameGain != 1.0f || sample.isNaN() || sample.isInfinite())) {
                            val scaled = sample * frameGain
                            if (scaled.isNaN() || scaled.isInfinite()) {
                                0.0f
                            } else {
                                scaled.coerceIn(-1.0f, 1.0f)
                            }
                        } else {
                            sample
                        }
                        out.putFloat(processed)

                        if (runDiagnostics) {
                            val inRaw = sample.toDouble()
                            val inNorm = if (inRaw.isNaN() || inRaw.isInfinite()) 0.0 else inRaw.coerceIn(-1.0, 1.0)
                            val outRaw = processed.toDouble()
                            val outNorm = if (outRaw.isNaN() || outRaw.isInfinite()) 0.0 else outRaw.coerceIn(-1.0, 1.0)
                            diagInSumSq += inNorm * inNorm
                            diagOutSumSq += outNorm * outNorm
                            if (abs(inNorm) > diagInPeak) diagInPeak = abs(inNorm)
                            if (abs(outNorm) > diagOutPeak) diagOutPeak = abs(outNorm)
                            diagSampleCount++
                        }
                    }
                }
            }
        }

        if (runDiagnostics) {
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
                    "VolumeNormalizationProcessor: encoding=$encoding, ch=$channelCount, rate=$sampleRate | " +
                    "inRms=%.2f dBFS, outRms=%.2f dBFS | inPeak=%.2f dBFS, outPeak=%.2f dBFS | " +
                    "diff=%.2f dB | gainMb=${gain.targetGainMb} mB, linearGain=%.4f, enabled=$enabled",
                    inRmsDbfs, outRmsDbfs, inPeakDbfs, outPeakDbfs, diffDb, gain.linearGain
                )

                diagSampleCount = 0
                diagInSumSq = 0.0
                diagOutSumSq = 0.0
                diagInPeak = 0.0
                diagOutPeak = 0.0
            }
        }

        out.flip()
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer = synchronized(dspLock) {
        val buffer = outputBuffer
        outputBuffer = EMPTY_BUFFER
        return@synchronized buffer
    }

    override fun isEnded(): Boolean = synchronized(dspLock) {
        inputEnded && outputBuffer === EMPTY_BUFFER
    }

    private fun resetDiagnostics() {
        diagSampleCount = 0
        diagInSumSq = 0.0
        diagOutSumSq = 0.0
        diagInPeak = 0.0
        diagOutPeak = 0.0
    }

    @Deprecated("Deprecated in AudioProcessor")
    override fun flush() = synchronized(dspLock) {
        outputBuffer = EMPTY_BUFFER
        buffer.clear()
        inputEnded = false
        hasProcessedAudio = false
        appliedLinearGain = targetLinearGainLocked()
        rampStepPerFrame = 0.0
        resetDiagnostics()
    }

    @Deprecated("Deprecated in AudioProcessor")
    override fun reset() = synchronized(dspLock) {
        flush()
        buffer = EMPTY_BUFFER
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        bytesPerSample = 0
        isActive = false
        resetDiagnostics()
        // DO NOT reset enabled or currentGain, as they are controlled by the service
    }

    private fun replaceOutputBuffer(size: Int): ByteBuffer {
        if (buffer.capacity() < size) {
            buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        } else {
            buffer.clear()
        }
        outputBuffer = buffer
        return outputBuffer
    }
}
