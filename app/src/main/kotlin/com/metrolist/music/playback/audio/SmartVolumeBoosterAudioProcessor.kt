/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Adaptive Media3 [AudioProcessor] that gently boosts quiet audio toward a target RMS loudness
 * while protecting loud tracks, noise floors, and transient peaks from pumping or clipping.
 */
@UnstableApi
@Suppress("DEPRECATION")
class SmartVolumeBoosterAudioProcessor : AudioProcessor {

    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 0
    private var isActive = false

    @Volatile
    var enabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) {
                    currentGain = 1.0
                }
                Timber.tag(TAG).d("SmartVolumeBoosterAudioProcessor enabled=$value")
            }
        }

    @Volatile
    var maxBoostDb: Float = 8.0f
        set(value) {
            field = value.coerceIn(0f, SAFE_MAX_BOOST_DB.toFloat())
        }

    @Volatile
    var targetRmsDbfs: Float = -14.0f
        set(value) {
            field = value.coerceIn(-24f, -6f)
        }

    private var buffer: ByteBuffer = EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = EMPTY_BUFFER
    private var inputEnded = false

    @Volatile
    private var currentGain: Double = 1.0

    companion object {
        private const val TAG = "SmartVolumeBoosterProc"
        const val SAFE_MAX_BOOST_DB = 12.0
        private const val NOISE_GATE_RMS = 0.0017782794 // -55 dBFS
        private const val NOISE_GATE_FULL_RMS = 0.0056234133 // -45 dBFS
        private const val SOFT_LIMIT_KNEE = 0.90
        private const val PEAK_HEADROOM_CEILING = 0.96
        private const val EMERGENCY_HEADROOM_CEILING = 1.25
        private const val ATTACK_TIME_SEC = 0.025
        private const val RELEASE_TIME_SEC = 0.600
        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    }

    fun currentAppliedGain(): Double = currentGain

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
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
                return AudioProcessor.AudioFormat.NOT_SET
            }
        }

        if (sampleRate <= 0 || channelCount <= 0) {
            isActive = false
            return AudioProcessor.AudioFormat.NOT_SET
        }

        isActive = true
        return inputAudioFormat
    }

    override fun isActive(): Boolean = isActive

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inputSize = inputBuffer.remaining()
        if (inputSize == 0 || bytesPerSample == 0 || channelCount <= 0 || sampleRate <= 0) return

        val frameBytes = bytesPerSample * channelCount
        val totalFrames = inputSize / frameBytes
        val processableBytes = totalFrames * frameBytes
        if (processableBytes == 0) return

        val out = replaceOutputBuffer(processableBytes)
        val activeBoostDb = maxBoostDb.toDouble().coerceIn(0.0, SAFE_MAX_BOOST_DB)

        if (!enabled || activeBoostDb <= 0.0) {
            currentGain = 1.0
            val oldLimit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + processableBytes)
            out.put(inputBuffer)
            inputBuffer.limit(oldLimit)
            out.flip()
            return
        }

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        val maxLinearGain = 10.0.pow(activeBoostDb / 20.0)
        val blockFrames = (sampleRate / 100).coerceIn(32, 1024)
        val targetDbfs = targetRmsDbfs.toDouble()

        var frameOffset = 0
        while (frameOffset < totalFrames) {
            val chunkFrames = min(blockFrames, totalFrames - frameOffset)
            val chunkSamples = chunkFrames * channelCount
            val chunkStartPos = inputBuffer.position()

            // Pass 1: Read-only RMS and peak analysis for lookahead headroom protection
            var sumSq = 0.0
            var blockPeak = 0.0
            for (s in 0 until chunkSamples) {
                val norm = readNormalizedAt(inputBuffer, chunkStartPos + s * bytesPerSample)
                val absNorm = abs(norm)
                sumSq += norm * norm
                if (absNorm > blockPeak) blockPeak = absNorm
            }

            val blockRms = sqrt(sumSq / chunkSamples)
            val rawBoostDb = if (blockRms <= NOISE_GATE_RMS) {
                0.0
            } else {
                val rmsDbfs = 20.0 * log10(blockRms)
                val neededDb = (targetDbfs - rmsDbfs).coerceIn(0.0, activeBoostDb)
                val gateFactor = if (blockRms >= NOISE_GATE_FULL_RMS) {
                    1.0
                } else {
                    ((blockRms - NOISE_GATE_RMS) / (NOISE_GATE_FULL_RMS - NOISE_GATE_RMS)).coerceIn(0.0, 1.0)
                }
                neededDb * gateFactor
            }

            val rmsTargetLinear = 10.0.pow(rawBoostDb / 20.0)
            val peakHeadroomCap = if (blockPeak > 1e-6) {
                (PEAK_HEADROOM_CEILING / blockPeak).coerceAtLeast(1.0)
            } else {
                maxLinearGain
            }
            val desiredGain = min(rmsTargetLinear, peakHeadroomCap).coerceIn(1.0, maxLinearGain)

            val startGain = currentGain
            val dtSec = chunkFrames.toDouble() / sampleRate.toDouble()
            val timeConstant = if (desiredGain < startGain) ATTACK_TIME_SEC else RELEASE_TIME_SEC
            val alpha = 1.0 - exp(-dtSec / timeConstant)
            var endGain = startGain + alpha * (desiredGain - startGain)
            if (blockPeak > 1e-6 && endGain * blockPeak > EMERGENCY_HEADROOM_CEILING) {
                endGain = min(endGain, (EMERGENCY_HEADROOM_CEILING / blockPeak).coerceAtLeast(1.0))
            }
            endGain = endGain.coerceIn(1.0, maxLinearGain)

            val gainStep = (endGain - startGain) / chunkFrames.toDouble()

            // Pass 2: Per-frame interpolated gain + soft-knee limiting
            for (f in 0 until chunkFrames) {
                val frameGain = startGain + gainStep * (f + 1)
                repeat(channelCount) {
                    writeBoostedSample(inputBuffer, out, frameGain)
                }
            }

            currentGain = endGain
            frameOffset += chunkFrames
        }

        out.flip()
    }

    private fun readNormalizedAt(buf: ByteBuffer, byteIndex: Int): Double =
        when (encoding) {
            C.ENCODING_PCM_16BIT -> buf.getShort(byteIndex).toDouble() / 32768.0
            C.ENCODING_PCM_24BIT -> {
                val b0 = buf.get(byteIndex).toInt() and 0xFF
                val b1 = buf.get(byteIndex + 1).toInt() and 0xFF
                val b2 = buf.get(byteIndex + 2).toInt()
                val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                sample24.toDouble() / 8388608.0
            }
            C.ENCODING_PCM_32BIT -> buf.getInt(byteIndex).toDouble() / 2147483648.0
            C.ENCODING_PCM_FLOAT -> {
                val f = buf.getFloat(byteIndex).toDouble()
                if (f.isNaN() || f.isInfinite()) 0.0 else f
            }
            else -> 0.0
        }

    private fun writeBoostedSample(input: ByteBuffer, output: ByteBuffer, gain: Double) {
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                val sample = input.getShort().toDouble() / 32768.0
                val limited = softLimit(sample * gain)
                val outShort = (limited * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort()
                output.putShort(outShort)
            }
            C.ENCODING_PCM_24BIT -> {
                val b0 = input.get().toInt() and 0xFF
                val b1 = input.get().toInt() and 0xFF
                val b2 = input.get().toInt()
                val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                val normalized = sample24.toDouble() / 8388608.0
                val limited = softLimit(normalized * gain)
                val outSample = (limited * 8388608.0).coerceIn(-8388608.0, 8388607.0).toInt()
                output.put((outSample and 0xFF).toByte())
                output.put(((outSample shr 8) and 0xFF).toByte())
                output.put(((outSample shr 16) and 0xFF).toByte())
            }
            C.ENCODING_PCM_32BIT -> {
                val sample = input.getInt().toDouble() / 2147483648.0
                val limited = softLimit(sample * gain)
                val outInt = (limited * 2147483648.0).coerceIn(-2147483648.0, 2147483647.0).toLong().toInt()
                output.putInt(outInt)
            }
            C.ENCODING_PCM_FLOAT -> {
                val raw = input.getFloat().toDouble()
                val outFloat = if (raw.isNaN() || raw.isInfinite()) {
                    0.0f
                } else {
                    softLimit(raw * gain).coerceIn(-1.0, 1.0).toFloat()
                }
                output.putFloat(outFloat)
            }
        }
    }

    /**
     * C1-continuous soft-knee limiter.
     * Linear and transparent below [SOFT_LIMIT_KNEE]; smoothly saturates toward +-1.0 above it.
     */
    private fun softLimit(sample: Double): Double {
        if (sample.isNaN() || sample.isInfinite()) return 0.0
        val absSample = abs(sample)
        return if (absSample <= SOFT_LIMIT_KNEE) {
            sample
        } else {
            val sign = if (sample > 0.0) 1.0 else -1.0
            val range = 1.0 - SOFT_LIMIT_KNEE
            val over = absSample - SOFT_LIMIT_KNEE
            sign * (SOFT_LIMIT_KNEE + range * tanh(over / range))
        }
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val out = outputBuffer
        outputBuffer = EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean = inputEnded && outputBuffer === EMPTY_BUFFER

    @Deprecated("Deprecated in AudioProcessor")
    override fun flush() {
        outputBuffer = EMPTY_BUFFER
        buffer.clear()
        inputEnded = false
        currentGain = 1.0
    }

    @Deprecated("Deprecated in AudioProcessor")
    override fun reset() {
        flush()
        buffer = EMPTY_BUFFER
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        bytesPerSample = 0
        isActive = false
        // Preserve enabled, maxBoostDb, and targetRmsDbfs controlled by SmartVolumeBooster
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
