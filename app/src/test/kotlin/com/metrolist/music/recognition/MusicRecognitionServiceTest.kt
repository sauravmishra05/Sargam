package com.metrolist.music.recognition

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.metrolist.shazamkit.models.RecognitionResult
import com.metrolist.shazamkit.models.RecognitionStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MusicRecognitionServiceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MusicRecognitionService.resetDefaultsForTest()
    }

    @After
    fun tearDown() {
        MusicRecognitionService.resetDefaultsForTest()
    }

    @Test
    fun `recognize returns Error cleanly when microphone permission is missing`() = runBlocking {
        var recorderCalled = false
        MusicRecognitionService.permissionChecker = { false }
        MusicRecognitionService.audioRecorder = {
            recorderCalled = true
            MusicRecognitionService.RecordedAudioResult(ByteArray(32), VibraSignature.REQUIRED_SAMPLE_RATE)
        }

        val status = MusicRecognitionService.recognize(context, MusicRecognitionService.OWNER_SCREEN)

        assertFalse(recorderCalled)
        assertTrue(status is RecognitionStatus.Error)
        assertTrue(MusicRecognitionService.recognitionStatus.value is RecognitionStatus.Error)
    }

    @Test
    fun `recognize handles SecurityException from microphone recorder without crashing`() = runBlocking {
        MusicRecognitionService.permissionChecker = { true }
        MusicRecognitionService.audioRecorder = { throw SecurityException("Microphone restricted by app-op") }

        val status = MusicRecognitionService.recognize(context, MusicRecognitionService.OWNER_WIDGET)

        assertTrue(status is RecognitionStatus.Error)
        assertEquals(status, MusicRecognitionService.recognitionStatus.value)
        assertFalse(MusicRecognitionService.isRecognizing())
    }

    @Test
    fun `concurrent recognize rejects duplicate request without starting second recording`() = runBlocking {
        val recorderStarts = AtomicInteger(0)
        val recordingStarted = CompletableDeferred<Unit>()
        val releaseRecording = CompletableDeferred<Unit>()

        MusicRecognitionService.permissionChecker = { true }
        MusicRecognitionService.audioRecorder = {
            recorderStarts.incrementAndGet()
            recordingStarted.complete(Unit)
            releaseRecording.await()
            MusicRecognitionService.RecordedAudioResult(ByteArray(64), VibraSignature.REQUIRED_SAMPLE_RATE)
        }
        MusicRecognitionService.fingerprintGenerator = { "sig-concurrent" }
        MusicRecognitionService.shazamRecognizer = { _, _ -> Result.success(sampleResult("Concurrent Song")) }

        val firstJob = async(Dispatchers.Default) {
            MusicRecognitionService.recognize(context, MusicRecognitionService.OWNER_WIDGET)
        }
        withTimeout(2_000L) { recordingStarted.await() }

        val duplicateResult = MusicRecognitionService.recognize(context, MusicRecognitionService.OWNER_SCREEN)
        assertTrue(duplicateResult is RecognitionStatus.Error)
        assertEquals(1, recorderStarts.get())

        releaseRecording.complete(Unit)
        val firstResult = withTimeout(2_000L) { firstJob.await() }
        assertTrue(firstResult is RecognitionStatus.Success)
        assertEquals("Concurrent Song", (firstResult as RecognitionStatus.Success).result.title)
    }

    @Test
    fun `cancel ignores mismatched owner and suppresses late network response for matching owner`() = runBlocking {
        val networkEntered = CompletableDeferred<Unit>()
        val releaseNetwork = CompletableDeferred<Unit>()

        MusicRecognitionService.permissionChecker = { true }
        MusicRecognitionService.audioRecorder = {
            MusicRecognitionService.RecordedAudioResult(ByteArray(64), VibraSignature.REQUIRED_SAMPLE_RATE)
        }
        MusicRecognitionService.fingerprintGenerator = { "sig-late" }
        MusicRecognitionService.shazamRecognizer = { _, _ ->
            networkEntered.complete(Unit)
            try {
                releaseNetwork.await()
            } catch (_: Throwable) {
                // Simulate an un-cancellable callback completing late
            }
            Result.success(sampleResult("Late Result Should Be Dropped"))
        }

        val widgetJob = async(Dispatchers.Default) {
            MusicRecognitionService.recognize(context, MusicRecognitionService.OWNER_WIDGET)
        }
        withTimeout(2_000L) { networkEntered.await() }

        // Screen dispose must NOT cancel a widget-owned recognition session
        MusicRecognitionService.cancel(MusicRecognitionService.OWNER_SCREEN)
        assertTrue(MusicRecognitionService.isRecognizing())

        // Widget stop/destroy DOES cancel the widget-owned session
        MusicRecognitionService.cancel(MusicRecognitionService.OWNER_WIDGET)
        assertEquals(RecognitionStatus.Ready, MusicRecognitionService.recognitionStatus.value)

        releaseNetwork.complete(Unit)
        runCatching { widgetJob.await() }
        delay(50L)

        // Late completion must not overwrite Ready with Success
        assertEquals(RecognitionStatus.Ready, MusicRecognitionService.recognitionStatus.value)
        assertFalse(MusicRecognitionService.isRecognizing())
    }

    private fun sampleResult(title: String) = RecognitionResult(
        trackId = "track-1",
        title = title,
        artist = "Test Artist",
        album = null,
        coverArtUrl = null,
        coverArtHqUrl = null,
        genre = null,
        releaseDate = null,
        label = null,
        lyrics = null,
        shazamUrl = null,
        appleMusicUrl = null,
        spotifyUrl = null,
        isrc = null,
        youtubeVideoId = null,
    )
}
