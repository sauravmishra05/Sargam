package com.metrolist.music.widget

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Resources
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.R
import com.metrolist.music.recognition.MusicRecognitionService
import com.metrolist.music.recognition.VibraSignature
import com.metrolist.shazamkit.models.RecognitionResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = MusicRecognizerWidgetServiceTest.WidgetTestApplication::class)
class MusicRecognizerWidgetServiceTest {

    class WidgetTestApplication : Application() {
        private val stringMap = mapOf(
            R.string.widget_recognizer_channel_name to "Music recognizer",
            R.string.widget_recognizer_channel_desc to "Notifications for music recognition widget",
            R.string.widget_recognizer_listening to "Listening...",
            R.string.widget_recognizer_notification_text to "Listening for music",
            R.string.widget_recognizer_processing to "Processing...",
            R.string.widget_recognizer_error to "Recognition error",
            R.string.widget_recognizer_error_generic to "Could not recognize song",
            R.string.widget_recognizer_error_permission to "Microphone permission required",
            R.string.widget_recognizer_error_background to "Cannot start microphone in background. Tap to open app.",
            R.string.widget_recognizer_error_busy to "Music recognition already active",
            R.string.widget_recognizer_tap_to_search to "Tap to recognize music",
            R.string.widget_recognizer_no_match to "No match found",
            R.string.widget_recognizer_unknown_song to "Unknown song",
            R.string.widget_recognizer_unknown_artist to "Unknown artist",
        )

        @Suppress("DEPRECATION")
        private val testResources by lazy {
            val base = super.getResources()
            object : Resources(base.assets, base.displayMetrics, base.configuration) {
                override fun getString(id: Int): String =
                    stringMap[id] ?: runCatching { super.getString(id) }.getOrElse { "string_$id" }

                override fun getString(id: Int, vararg formatArgs: Any?): String =
                    stringMap[id]?.let { String.format(it, *formatArgs) }
                        ?: runCatching { super.getString(id, *formatArgs) }.getOrElse { "string_$id" }

                override fun getText(id: Int): CharSequence = getString(id)

                override fun getText(id: Int, def: CharSequence?): CharSequence =
                    stringMap[id] ?: runCatching { super.getText(id, def) }.getOrNull() ?: def ?: "string_$id"
            }
        }

        override fun getResources(): Resources = testResources
    }

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        MusicRecognitionService.resetDefaultsForTest()
        context.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        MusicRecognitionService.resetDefaultsForTest()
    }

    @Test
    fun `start command without RECORD_AUDIO sets permission error without starting foreground`() {
        MusicRecognitionService.permissionChecker = { false }

        val controller = Robolectric.buildService(MusicRecognizerWidgetService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(context, MusicRecognizerWidgetService::class.java).apply {
                action = MusicRecognizerWidgetService.ACTION_START_RECOGNITION
            },
            0,
            1,
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val shadowService = Shadows.shadowOf(service)
        assertNull(shadowService.lastForegroundNotification)
        assertTrue(shadowService.isStoppedBySelf)

        val prefs = context.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(MusicRecognizerWidgetService.STATE_ERROR, prefs.getInt(MusicRecognizerWidgetService.PREF_STATE, -1))
        assertEquals(
            context.getString(R.string.widget_recognizer_error_permission),
            prefs.getString(MusicRecognizerWidgetService.PREF_ERROR_MESSAGE, null),
        )
    }

    @Test
    fun `duplicate start while active does not start second recognition and stop command resets cleanly`(): Unit = runBlocking {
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
        MusicRecognitionService.fingerprintGenerator = { "widget-sig" }
        MusicRecognitionService.shazamRecognizer = { _, _ -> Result.failure(Exception("No match found")) }

        val controller = Robolectric.buildService(MusicRecognizerWidgetService::class.java).create()
        val service = controller.get()

        val startIntent = Intent(context, MusicRecognizerWidgetService::class.java).apply {
            action = MusicRecognizerWidgetService.ACTION_START_RECOGNITION
        }
        service.onStartCommand(startIntent, 0, 1)

        // Wait for async worker to enter recording
        var waited = 0
        while (!recordingStarted.isCompleted && waited < 40) {
            delay(25L)
            waited++
        }
        assertTrue("Recording did not start in time", recordingStarted.isCompleted)

        val shadowService = Shadows.shadowOf(service)
        assertNotNull(shadowService.lastForegroundNotification)

        // Send duplicate START command while already listening
        service.onStartCommand(startIntent, 0, 2)
        delay(50L)
        assertEquals(1, recorderStarts.get())

        // Send STOP command
        service.onStartCommand(
            Intent(context, MusicRecognizerWidgetService::class.java).apply {
                action = MusicRecognizerWidgetService.ACTION_STOP_RECOGNITION
            },
            0,
            3,
        )
        releaseRecording.complete(Unit)
        delay(50L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val prefs = context.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(MusicRecognizerWidgetService.STATE_IDLE, prefs.getInt(MusicRecognizerWidgetService.PREF_STATE, -1))
        assertTrue(shadowService.isStoppedBySelf)

        controller.destroy()
    }

    @Test
    fun `no match transitions widget state cleanly and onDestroy cleans up active session`(): Unit = runBlocking {
        val recordingStarted = CompletableDeferred<Unit>()
        val releaseRecording = CompletableDeferred<Unit>()

        MusicRecognitionService.permissionChecker = { true }
        MusicRecognitionService.audioRecorder = {
            recordingStarted.complete(Unit)
            releaseRecording.await()
            MusicRecognitionService.RecordedAudioResult(ByteArray(64), VibraSignature.REQUIRED_SAMPLE_RATE)
        }
        MusicRecognitionService.fingerprintGenerator = { "widget-destroy-sig" }
        MusicRecognitionService.shazamRecognizer = { _, _ ->
            Result.success(
                RecognitionResult(
                    trackId = "late",
                    title = "Late Song",
                    artist = "Artist",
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
                ),
            )
        }

        val controller = Robolectric.buildService(MusicRecognizerWidgetService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(context, MusicRecognizerWidgetService::class.java).apply {
                action = MusicRecognizerWidgetService.ACTION_START_RECOGNITION
            },
            0,
            1,
        )

        var waited = 0
        while (!recordingStarted.isCompleted && waited < 40) {
            delay(25L)
            waited++
        }
        assertTrue(recordingStarted.isCompleted)

        // Destroy service mid-recognition
        controller.destroy()
        releaseRecording.complete(Unit)
        delay(50L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val prefs = context.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(MusicRecognizerWidgetService.STATE_IDLE, prefs.getInt(MusicRecognizerWidgetService.PREF_STATE, -1))
    }

    @Test
    fun `no match completes recognition and sets STATE_NO_MATCH cleanly`(): Unit = runBlocking {
        MusicRecognitionService.permissionChecker = { true }
        MusicRecognitionService.audioRecorder = {
            MusicRecognitionService.RecordedAudioResult(ByteArray(64), VibraSignature.REQUIRED_SAMPLE_RATE)
        }
        MusicRecognitionService.fingerprintGenerator = { "widget-nomatch-sig" }
        MusicRecognitionService.shazamRecognizer = { _, _ -> Result.failure(Exception("No match found")) }

        val controller = Robolectric.buildService(MusicRecognizerWidgetService::class.java).create()
        val service = controller.get()
        service.onStartCommand(
            Intent(context, MusicRecognizerWidgetService::class.java).apply {
                action = MusicRecognizerWidgetService.ACTION_START_RECOGNITION
            },
            0,
            1,
        )

        val prefs = context.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
        var waited = 0
        while (prefs.getInt(MusicRecognizerWidgetService.PREF_STATE, -1) != MusicRecognizerWidgetService.STATE_NO_MATCH && waited < 80) {
            delay(25L)
            waited++
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(MusicRecognizerWidgetService.STATE_NO_MATCH, prefs.getInt(MusicRecognizerWidgetService.PREF_STATE, -1))
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }

    @Test
    fun `widget receiver handles permission denial and background FGS restriction cleanly`() {
        val receiver = MusicRecognizerWidgetReceiver()
        MusicRecognitionService.permissionChecker = { false }

        receiver.onReceive(
            context,
            Intent(MusicRecognizerWidgetReceiver.ACTION_START_RECOGNITION),
        )
        val launchedIntent = Shadows.shadowOf(context).nextStartedActivity
        assertNotNull(launchedIntent)

        // Grant permission but simulate background FGS denial via SecurityException
        MusicRecognitionService.permissionChecker = { true }
        val securityBlockingContext = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent?): android.content.ComponentName? {
                throw SecurityException("Not allowed to start microphone FGS")
            }
        }
        receiver.onReceive(
            securityBlockingContext,
            Intent(MusicRecognizerWidgetReceiver.ACTION_START_RECOGNITION),
        )
        val prefs = context.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(MusicRecognizerWidgetService.STATE_ERROR, prefs.getInt(MusicRecognizerWidgetService.PREF_STATE, -1))
        assertEquals(
            context.getString(R.string.widget_recognizer_error_permission),
            prefs.getString(MusicRecognizerWidgetService.PREF_ERROR_MESSAGE, null),
        )

        // Reset and simulate IllegalStateException background restriction
        prefs.edit().putInt(MusicRecognizerWidgetService.PREF_STATE, MusicRecognizerWidgetService.STATE_IDLE).commit()
        val backgroundBlockingContext = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent?): android.content.ComponentName? {
                throw IllegalStateException("Background start not allowed")
            }
        }
        receiver.onReceive(
            backgroundBlockingContext,
            Intent(MusicRecognizerWidgetReceiver.ACTION_START_RECOGNITION),
        )
        assertEquals(MusicRecognizerWidgetService.STATE_ERROR, prefs.getInt(MusicRecognizerWidgetService.PREF_STATE, -1))
        assertEquals(
            context.getString(R.string.widget_recognizer_error_background),
            prefs.getString(MusicRecognizerWidgetService.PREF_ERROR_MESSAGE, null),
        )
    }
}
