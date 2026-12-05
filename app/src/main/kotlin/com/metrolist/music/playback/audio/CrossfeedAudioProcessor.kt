/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.music.constants.CrossfeedMode
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Binaural headphone Crossfeed [AudioProcessor] using an interaural time delay (ITD)
 * and head-shadow low-pass filter to create natural speaker-like stereo imaging without
 * dulling high frequencies, adding buffer latency, or clipping.
 */
@UnstableApi
@Suppress("DEPRECATION")
class CrossfeedAudioProcessor : AudioProcessor {

    private val dspLock = Any()

    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 0
    private var isActive = false
    private var hasProcessedAudio = false

    private var buffer: ByteBuffer = EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = EMPTY_BUFFER
    private var inputEnded = false

    @Volatile
    private var targetMode: CrossfeedMode = CrossfeedMode.OFF

    private var targetMix: Double = 0.0
    private var currentMix: Double = 0.0
    private var mixStepPerFrame: Double = 0.0

    private var delayFrames: Int = 1
    private var alphaLp: Double = 0.9
    private var writeIndex: Int = 0
    private val delayLineL = DoubleArray(MAX_DELAY_FRAMES)
    private val delayLineR = DoubleArray(MAX_DELAY_FRAMES)

    // Low-pass filter states for contralateral cross-feed and ipsilateral tonal balance
    private var lpCrossL: Double = 0.0
    private var lpCrossR: Double = 0.0
    private var lpDirectL: Double = 0.0
    private var lpDirectR: Double = 0.0

    var mode: CrossfeedMode
        get() = targetMode
        set(value) {
            setMode(value, smoothTransition = hasProcessedAudio)
        }

    companion object {
        private const val TAG = "CrossfeedAudioProcessor"
        private const val MAX_DELAY_FRAMES = 128
        private const val SMOOTH_TRANSITION_SEC = 0.025
        private const val SOFT_LIMIT_KNEE = 0.95
        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    }

    fun setMode(newMode: CrossfeedMode, smoothTransition: Boolean = hasProcessedAudio) = synchronized(dspLock) {
        val params = paramsForMode(newMode)
        val prevMode = targetMode
        targetMode = newMode
        targetMix = params.mix

        if (sampleRate > 0) {
            updateFilterCoefficients(params)
        }

        if (!smoothTransition || (sampleRate <= 0) || !hasProcessedAudio) {
            currentMix = targetMix
            if (targetMix == 0.0) {
                resetDspState()
            }
        } else {
            val totalRampFrames = (sampleRate * SMOOTH_TRANSITION_SEC).coerceAtLeast(1.0)
            mixStepPerFrame = 1.0 / totalRampFrames
        }

        if (prevMode != newMode) {
            Timber.tag(TAG).d("Crossfeed mode set to %s (smooth=%s)", newMode, smoothTransition)
        }
    }

    fun currentAppliedMix(): Double = synchronized(dspLock) { currentMix }

    fun isTransitioning(): Boolean = synchronized(dspLock) { abs(currentMix - targetMix) > 1e-6 }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat = synchronized(dspLock) {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        hasProcessedAudio = false
        resetDspState()

        bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT -> 4
            C.ENCODING_PCM_FLOAT -> 4
            else -> {
                isActive = false
                bytesPerSample = 0
                return@synchronized AudioProcessor.AudioFormat.NOT_SET
            }
        }

        // Crossfeed only applies to valid stereo PCM streams; mono & surround safely bypass
        if (channelCount != 2 || sampleRate <= 0) {
            isActive = false
            return@synchronized AudioProcessor.AudioFormat.NOT_SET
        }

        val params = paramsForMode(targetMode)
        targetMix = params.mix
        currentMix = targetMix
        updateFilterCoefficients(params)
        mixStepPerFrame = 1.0 / (sampleRate * SMOOTH_TRANSITION_SEC).coerceAtLeast(1.0)

        isActive = true
        Timber.tag(TAG).d("Configured stereo crossfeed: rate=%d, encoding=%d, mode=%s", sampleRate, encoding, targetMode)
        return@synchronized inputAudioFormat
    }

    override fun isActive(): Boolean = isActive

    override fun queueInput(inputBuffer: ByteBuffer) = synchronized(dspLock) {
        val inputSize = inputBuffer.remaining()
        if (inputSize == 0) return@synchronized

        // Transparent pass-through if inactive / non-stereo
        if (!isActive || channelCount != 2 || bytesPerSample <= 0 || sampleRate <= 0) {
            val out = replaceOutputBuffer(inputSize)
            out.put(inputBuffer)
            out.flip()
            return@synchronized
        }

        val frameBytes = bytesPerSample * 2
        val totalFrames = inputSize / frameBytes
        val processableBytes = totalFrames * frameBytes
        if (processableBytes == 0) return@synchronized

        val out = replaceOutputBuffer(processableBytes)

        hasProcessedAudio = true

        // True bit-for-bit bypass when OFF and fade-out has completed
        if (targetMode == CrossfeedMode.OFF && currentMix <= 1e-6) {
            currentMix = 0.0
            val oldLimit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + processableBytes)
            out.put(inputBuffer)
            inputBuffer.limit(oldLimit)
            out.flip()
            return@synchronized
        }

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        when (encoding) {
            C.ENCODING_PCM_16BIT -> processStereo16(inputBuffer, out, totalFrames)
            C.ENCODING_PCM_24BIT -> processStereo24(inputBuffer, out, totalFrames)
            C.ENCODING_PCM_32BIT -> processStereo32(inputBuffer, out, totalFrames)
            C.ENCODING_PCM_FLOAT -> processStereoFloat(inputBuffer, out, totalFrames)
            else -> {
                val oldLimit = inputBuffer.limit()
                inputBuffer.limit(inputBuffer.position() + processableBytes)
                out.put(inputBuffer)
                inputBuffer.limit(oldLimit)
            }
        }

        if (targetMode == CrossfeedMode.OFF && currentMix <= 1e-6) {
            currentMix = 0.0
            resetDspState()
        }

        out.flip()
    }

    private fun processStereoFrame(left: Double, right: Double): Pair<Double, Double> {
        val mix = stepMix()
        if (mix <= 1e-7) {
            return left to right
        }

        delayLineL[writeIndex] = left
        delayLineR[writeIndex] = right

        val readIndex = (writeIndex - delayFrames + MAX_DELAY_FRAMES) % MAX_DELAY_FRAMES
        val delayedL = delayLineL[readIndex]
        val delayedR = delayLineR[readIndex]
        writeIndex = (writeIndex + 1) % MAX_DELAY_FRAMES

        val oneMinusAlpha = 1.0 - alphaLp
        lpCrossL = oneMinusAlpha * delayedL + alphaLp * lpCrossL
        lpCrossR = oneMinusAlpha * delayedR + alphaLp * lpCrossR
        lpDirectL = oneMinusAlpha * left + alphaLp * lpDirectL
        lpDirectR = oneMinusAlpha * right + alphaLp * lpDirectR

        val outL = softLimit(left + mix * (lpCrossR - lpDirectL))
        val outR = softLimit(right + mix * (lpCrossL - lpDirectR))
        return outL to outR
    }

    private fun stepMix(): Double {
        currentMix = if (abs(currentMix - targetMix) <= mixStepPerFrame) {
            targetMix
        } else if (currentMix < targetMix) {
            (currentMix + mixStepPerFrame).coerceAtMost(targetMix)
        } else {
            (currentMix - mixStepPerFrame).coerceAtLeast(targetMix)
        }
        return currentMix
    }

    private fun processStereo16(input: ByteBuffer, output: ByteBuffer, frames: Int) {
        repeat(frames) {
            val l = input.getShort().toDouble() / 32768.0
            val r = input.getShort().toDouble() / 32768.0
            val (outL, outR) = processStereoFrame(l, r)
            output.putShort((outL * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
            output.putShort((outR * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
        }
    }

    private fun processStereo24(input: ByteBuffer, output: ByteBuffer, frames: Int) {
        repeat(frames) {
            val l = readSample24(input)
            val r = readSample24(input)
            val (outL, outR) = processStereoFrame(l, r)
            writeSample24(output, outL)
            writeSample24(output, outR)
        }
    }

    private fun readSample24(input: ByteBuffer): Double {
        val b0 = input.get().toInt() and 0xFF
        val b1 = input.get().toInt() and 0xFF
        val b2 = input.get().toInt()
        val raw = (b2 shl 16) or (b1 shl 8) or b0
        return raw.toDouble() / 8388608.0
    }

    private fun writeSample24(output: ByteBuffer, normalized: Double) {
        val intSample = (normalized * 8388608.0).coerceIn(-8388608.0, 8388607.0).toInt()
        output.put((intSample and 0xFF).toByte())
        output.put(((intSample shr 8) and 0xFF).toByte())
        output.put(((intSample shr 16) and 0xFF).toByte())
    }

    private fun processStereo32(input: ByteBuffer, output: ByteBuffer, frames: Int) {
        repeat(frames) {
            val l = input.getInt().toDouble() / 2147483648.0
            val r = input.getInt().toDouble() / 2147483648.0
            val (outL, outR) = processStereoFrame(l, r)
            output.putInt((outL * 2147483648.0).coerceIn(-2147483648.0, 2147483647.0).toLong().toInt())
            output.putInt((outR * 2147483648.0).coerceIn(-2147483648.0, 2147483647.0).toLong().toInt())
        }
    }

    private fun processStereoFloat(input: ByteBuffer, output: ByteBuffer, frames: Int) {
        repeat(frames) {
            val rawL = input.getFloat().toDouble()
            val rawR = input.getFloat().toDouble()
            val safeL = if (rawL.isNaN() || rawL.isInfinite()) 0.0 else rawL
            val safeR = if (rawR.isNaN() || rawR.isInfinite()) 0.0 else rawR
            val (outL, outR) = processStereoFrame(safeL, safeR)
            output.putFloat(outL.toFloat())
            output.putFloat(outR.toFloat())
        }
    }

    private fun softLimit(sample: Double): Double {
        if (sample.isNaN() || sample.isInfinite()) return 0.0
        val absSample = abs(sample)
        return if (absSample <= SOFT_LIMIT_KNEE) {
            sample
        } else {
            val sign = if (sample >= 0.0) 1.0 else -1.0
            val over = absSample - SOFT_LIMIT_KNEE
            val headroom = 1.0 - SOFT_LIMIT_KNEE
            sign * (SOFT_LIMIT_KNEE + headroom * tanh(over / headroom))
        }
    }

    private data class ModeParams(
        val mix: Double,
        val delayUs: Double,
        val cutoffHz: Double,
    )

    private fun paramsForMode(mode: CrossfeedMode): ModeParams = when (mode) {
        CrossfeedMode.OFF -> ModeParams(mix = 0.0, delayUs = 260.0, cutoffHz = 700.0)
        CrossfeedMode.LOW -> ModeParams(mix = 0.18, delayUs = 220.0, cutoffHz = 750.0)
        CrossfeedMode.MEDIUM -> ModeParams(mix = 0.28, delayUs = 260.0, cutoffHz = 700.0)
        CrossfeedMode.HIGH -> ModeParams(mix = 0.40, delayUs = 300.0, cutoffHz = 650.0)
    }

    private fun updateFilterCoefficients(params: ModeParams) {
        if (sampleRate <= 0) return
        delayFrames = (sampleRate * params.delayUs / 1_000_000.0)
            .roundToInt()
            .coerceIn(1, MAX_DELAY_FRAMES - 1)
        alphaLp = exp(-2.0 * PI * params.cutoffHz / sampleRate.toDouble()).coerceIn(0.0, 0.9999)
    }

    private fun resetDspState() {
        delayLineL.fill(0.0)
        delayLineR.fill(0.0)
        writeIndex = 0
        lpCrossL = 0.0
        lpCrossR = 0.0
        lpDirectL = 0.0
        lpDirectR = 0.0
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val output = outputBuffer
        outputBuffer = EMPTY_BUFFER
        return output
    }

    override fun isEnded(): Boolean = inputEnded && outputBuffer === EMPTY_BUFFER

    @Deprecated("Deprecated in AudioProcessor")
    override fun flush() = synchronized(dspLock) {
        outputBuffer = EMPTY_BUFFER
        buffer.clear()
        inputEnded = false
        resetDspState()
        currentMix = targetMix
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
        hasProcessedAudio = false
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
