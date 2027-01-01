/**
 * Music Recognition Feature
 *
 * This feature is based on the original MusicRecognizer project by Aleksey Saenko.
 * Original project: https://github.com/aleksey-saenko/MusicRecognizer
 *
 * Special thanks to Aleksey Saenko for the music recognition implementation.
 */

package com.metrolist.music.recognition

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.metrolist.shazamkit.Shazam
import com.metrolist.shazamkit.models.RecognitionResult
import com.metrolist.shazamkit.models.RecognitionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/**
 * Service for recognizing music using audio fingerprinting.
 * Records audio from the microphone, generates a Shazam-compatible fingerprint,
 * and sends it to the Shazam API for recognition.
 */
object MusicRecognitionService {

    const val OWNER_SCREEN = "screen"
    const val OWNER_WIDGET = "widget"
    const val OWNER_FOREGROUND_SERVICE = "foreground_service"
    private const val DEFAULT_OWNER = "default"

    // Recording parameters
    private const val RECORDING_SAMPLE_RATE = 44100
    private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
    private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    // Recording duration: 12 seconds for better recognition accuracy
    private const val RECORDING_DURATION_MS = 12000L
    private const val TAG = "MusicRecognitionService"

    private val _recognitionStatus = MutableStateFlow<RecognitionStatus>(RecognitionStatus.Ready)
    val recognitionStatus: StateFlow<RecognitionStatus> = _recognitionStatus.asStateFlow()

    /**
     * Set to true by the widget service after it has already persisted the result to the
     * database, so that [RecognitionScreen] skips the duplicate insert.
     * Reset to false by [reset] / [cancel].
     */
    @Volatile
    var resultSavedExternally: Boolean = false

    private val recognitionMutex = Mutex()
    private val sessionGeneration = AtomicLong(0L)

    @Volatile
    private var activeRecognitionJob: Job? = null

    @Volatile
    private var activeOwnerId: String? = null

    // Test hooks for deterministic JVM/Robolectric verification without hardware AudioRecord.
    internal var permissionChecker: (Context) -> Boolean = { ctx ->
        ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    internal var audioRecorder: suspend () -> RecordedAudioResult = { recordAudioFromMic() }

    internal var fingerprintGenerator: (ByteArray) -> String = { pcmData ->
        VibraSignature.fromI16(pcmData)
    }

    internal var shazamRecognizer: suspend (String, Long) -> Result<RecognitionResult> = { sig, durationMs ->
        Shazam.recognize(sig, durationMs)
    }

    fun hasRecordPermission(context: Context): Boolean = permissionChecker(context)

    fun isRecognizing(): Boolean = activeRecognitionJob?.isActive == true

    /**
     * Cancels any active recognition owned by [ownerId] (or any owner when [ownerId] is null),
     * invalidates its generation so late network responses are ignored, and resets state to Ready.
     */
    fun cancel(ownerId: String? = null) {
        val currentOwner = activeOwnerId
        if (ownerId != null && currentOwner != null && currentOwner != ownerId) {
            Timber.tag(TAG).d("Ignoring cancel from owner=%s; active owner=%s", ownerId, currentOwner)
            return
        }
        Timber.tag(TAG).d("Cancelling active recognition (owner=%s)", ownerId ?: "any")
        sessionGeneration.incrementAndGet()
        activeRecognitionJob?.cancel()
        activeRecognitionJob = null
        activeOwnerId = null
        resultSavedExternally = false
        _recognitionStatus.value = RecognitionStatus.Ready
    }

    /**
     * Start the music recognition process.
     * Enforces single active recording/recognition session and suppresses late responses
     * if cancelled or superseded before completion.
     */
    suspend fun recognize(
        context: Context,
        ownerId: String = DEFAULT_OWNER,
    ): RecognitionStatus = withContext(Dispatchers.IO) {
        if (!hasRecordPermission(context)) {
            Timber.tag(TAG).w("Microphone permission not granted, aborting recognition")
            val errorStatus = RecognitionStatus.Error("Microphone permission not granted")
            if (!recognitionMutex.isLocked) {
                _recognitionStatus.value = errorStatus
            }
            return@withContext errorStatus
        }

        if (!recognitionMutex.tryLock()) {
            Timber.tag(TAG).w("Recognition already in progress (owner=%s), rejecting duplicate request from %s", activeOwnerId, ownerId)
            return@withContext RecognitionStatus.Error("Music recognition is already in progress")
        }

        val myGeneration = sessionGeneration.incrementAndGet()
        activeOwnerId = ownerId
        activeRecognitionJob = currentCoroutineContext()[Job]
        resultSavedExternally = false

        try {
            if (sessionGeneration.get() != myGeneration) {
                return@withContext RecognitionStatus.Ready
            }
            _recognitionStatus.value = RecognitionStatus.Listening
            Timber.tag(TAG).d("Starting music recognition (owner=%s, gen=%d)", ownerId, myGeneration)

            // Step 1: Record audio
            val (audioData, recordedSampleRate) = audioRecorder()
            currentCoroutineContext().ensureActive()
            if (sessionGeneration.get() != myGeneration) {
                return@withContext RecognitionStatus.Ready
            }
            Timber.tag(TAG).d("Audio recorded: %d bytes at %dHz", audioData.size, recordedSampleRate)

            if (audioData.isEmpty()) {
                val errorStatus = RecognitionStatus.Error("No audio captured from microphone")
                if (sessionGeneration.get() == myGeneration) {
                    _recognitionStatus.value = errorStatus
                }
                return@withContext errorStatus
            }

            _recognitionStatus.value = RecognitionStatus.Processing

            // Step 2: Convert to mono if needed and resample to 16kHz
            val resampledAudio = if (recordedSampleRate == VibraSignature.REQUIRED_SAMPLE_RATE) {
                DecodedAudio(
                    data = audioData,
                    channelCount = 1,
                    sampleRate = recordedSampleRate,
                    pcmEncoding = AUDIO_FORMAT,
                )
            } else {
                Timber.tag(TAG).d("Resampling audio from %dHz to %dHz", recordedSampleRate, VibraSignature.REQUIRED_SAMPLE_RATE)
                val decodedAudio = DecodedAudio(
                    data = audioData,
                    channelCount = 1,
                    sampleRate = recordedSampleRate,
                    pcmEncoding = AUDIO_FORMAT,
                )
                AudioResampler.resample(
                    decodedAudio,
                    VibraSignature.REQUIRED_SAMPLE_RATE,
                ).getOrElse { error ->
                    Timber.tag(TAG).e(error, "Audio resampling failed")
                    val errorStatus = RecognitionStatus.Error("Failed to resample audio: ${error.message}")
                    if (sessionGeneration.get() == myGeneration) {
                        _recognitionStatus.value = errorStatus
                    }
                    return@withContext errorStatus
                }
            }
            Timber.tag(TAG).d("Resampled audio: %d bytes, %d channels, %dHz", resampledAudio.data.size, resampledAudio.channelCount, resampledAudio.sampleRate)

            // Verify format
            require(
                resampledAudio.channelCount == 1 &&
                    resampledAudio.sampleRate == VibraSignature.REQUIRED_SAMPLE_RATE &&
                    resampledAudio.pcmEncoding == AudioFormat.ENCODING_PCM_16BIT &&
                    ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN &&
                    resampledAudio.data.isNotEmpty() &&
                    resampledAudio.data.size % 2 == 0,
            ) { "Invalid audio format for fingerprint generation" }

            // Step 3: Generate fingerprint
            val signature = try {
                fingerprintGenerator(resampledAudio.data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Fingerprint generation failed")
                val errorStatus = RecognitionStatus.Error("Failed to generate fingerprint: ${e.message}")
                if (sessionGeneration.get() == myGeneration) {
                    _recognitionStatus.value = errorStatus
                }
                return@withContext errorStatus
            }

            currentCoroutineContext().ensureActive()
            if (sessionGeneration.get() != myGeneration) {
                return@withContext RecognitionStatus.Ready
            }

            // Step 4: Send to Shazam API
            val sampleDurationMs = (resampledAudio.data.size / 2) * 1000L / VibraSignature.REQUIRED_SAMPLE_RATE
            Timber.tag(TAG).d("Fingerprint generated, sampleDurationMs=%d", sampleDurationMs)

            val result = shazamRecognizer(signature, sampleDurationMs)

            // Late response guard: if cancelled/reset/superseded while awaiting network, do not mutate status.
            if (sessionGeneration.get() != myGeneration || !currentCoroutineContext().isActive) {
                Timber.tag(TAG).d("Discarding stale recognition result for generation=%d", myGeneration)
                return@withContext RecognitionStatus.Ready
            }

            val finalStatus = result.fold(
                onSuccess = { recognitionResult ->
                    Timber.tag(TAG).i("Recognition successful: '%s' by %s", recognitionResult.title, recognitionResult.artist)
                    RecognitionStatus.Success(recognitionResult)
                },
                onFailure = { error ->
                    val message = error.message ?: "Unknown error"
                    Timber.tag(TAG).w(error, "Recognition API returned failure: %s", message)
                    if (message.contains("No match", ignoreCase = true)) {
                        RecognitionStatus.NoMatch("No matches found. Try again with clearer audio.")
                    } else {
                        RecognitionStatus.Error(message)
                    }
                },
            )
            if (sessionGeneration.get() == myGeneration) {
                _recognitionStatus.value = finalStatus
            }
            finalStatus
        } catch (e: CancellationException) {
            Timber.tag(TAG).d("Recognition cancelled (gen=%d)", myGeneration)
            if (sessionGeneration.get() == myGeneration) {
                _recognitionStatus.value = RecognitionStatus.Ready
            }
            throw e
        } catch (e: SecurityException) {
            Timber.tag(TAG).w(e, "Microphone access denied by OS")
            val errorStatus = RecognitionStatus.Error("Microphone permission denied or restricted by Android")
            if (sessionGeneration.get() == myGeneration) {
                _recognitionStatus.value = errorStatus
            }
            errorStatus
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Recognition failed with exception")
            val errorStatus = RecognitionStatus.Error(e.message ?: "Recognition failed")
            if (sessionGeneration.get() == myGeneration) {
                _recognitionStatus.value = errorStatus
            }
            errorStatus
        } finally {
            if (activeOwnerId == ownerId) {
                activeOwnerId = null
            }
            if (activeRecognitionJob === currentCoroutineContext()[Job]) {
                activeRecognitionJob = null
            }
            recognitionMutex.unlock()
        }
    }

    internal data class RecordedAudioResult(
        val data: ByteArray,
        val sampleRate: Int,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as RecordedAudioResult
            return data.contentEquals(other.data) && sampleRate == other.sampleRate
        }

        override fun hashCode(): Int {
            var result = data.contentHashCode()
            result = 31 * result + sampleRate
            return result
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun recordAudioFromMic(): RecordedAudioResult = withContext(Dispatchers.IO) {
        val sampleRatesToTry = intArrayOf(VibraSignature.REQUIRED_SAMPLE_RATE, RECORDING_SAMPLE_RATE, 48000)
        var audioRecord: AudioRecord? = null
        var selectedSampleRate = VibraSignature.REQUIRED_SAMPLE_RATE
        var bufferSize = -1
        var securityException: SecurityException? = null

        for (rate in sampleRatesToTry) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
            )
            if (minBuf > 0) {
                try {
                    val record = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        rate,
                        CHANNEL_CONFIG,
                        AUDIO_FORMAT,
                        minBuf,
                    )
                    if (record.state == AudioRecord.STATE_INITIALIZED) {
                        audioRecord = record
                        selectedSampleRate = rate
                        bufferSize = minBuf
                        break
                    } else {
                        record.release()
                    }
                } catch (se: SecurityException) {
                    securityException = se
                    break
                } catch (e: Exception) {
                    Timber.tag(TAG).w(e, "Failed to initialize AudioRecord at %dHz", rate)
                }
            }
        }

        securityException?.let { throw it }

        val record = audioRecord ?: throw IllegalStateException("Unable to initialize AudioRecord at any supported sample rate")
        Timber.tag(TAG).d("Recording audio: sampleRate=%d, bufferSize=%d, durationMs=%d", selectedSampleRate, bufferSize, RECORDING_DURATION_MS)

        val outputStream = ByteArrayOutputStream()
        val buffer = ByteArray(bufferSize)
        val startTime = System.currentTimeMillis()

        try {
            record.startRecording()
            Timber.tag(TAG).d("AudioRecord started, recording for %dms", RECORDING_DURATION_MS)

            while (System.currentTimeMillis() - startTime < RECORDING_DURATION_MS && isActive) {
                val bytesRead = record.read(buffer, 0, bufferSize)
                if (bytesRead > 0) {
                    outputStream.write(buffer, 0, bytesRead)
                } else if (bytesRead < 0) {
                    Timber.tag(TAG).w("AudioRecord.read returned error code %d", bytesRead)
                    break
                }
            }
        } finally {
            runCatching { record.stop() }
                .onFailure { Timber.tag(TAG).w(it, "Error stopping AudioRecord") }
            runCatching { record.release() }
                .onFailure { Timber.tag(TAG).w(it, "Error releasing AudioRecord") }
        }

        val totalBytes = outputStream.size()
        Timber.tag(TAG).d("Audio recording complete: %d bytes collected at %dHz", totalBytes, selectedSampleRate)
        RecordedAudioResult(outputStream.toByteArray(), selectedSampleRate)
    }

    fun reset(ownerId: String? = null) {
        val currentOwner = activeOwnerId
        if (ownerId != null && currentOwner != null && currentOwner != ownerId) {
            Timber.tag(TAG).d("Ignoring reset from owner=%s; active owner=%s", ownerId, currentOwner)
            return
        }
        Timber.tag(TAG).d("Recognition state reset")
        if (activeRecognitionJob?.isActive == true) {
            cancel(ownerId)
        } else {
            sessionGeneration.incrementAndGet()
            _recognitionStatus.value = RecognitionStatus.Ready
            resultSavedExternally = false
        }
    }

    internal fun resetDefaultsForTest() {
        cancel()
        permissionChecker = { ctx ->
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        }
        audioRecorder = { recordAudioFromMic() }
        fingerprintGenerator = { pcmData -> VibraSignature.fromI16(pcmData) }
        shazamRecognizer = { sig, durationMs -> Shazam.recognize(sig, durationMs) }
    }
}
