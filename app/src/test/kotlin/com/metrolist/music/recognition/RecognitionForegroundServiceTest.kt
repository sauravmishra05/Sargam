package com.metrolist.music.recognition

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.R
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class RecognitionForegroundServiceTest {
    private lateinit var application: Application

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        MusicRecognitionService.resetDefaultsForTest()
    }

    @After
    fun tearDown() {
        MusicRecognitionService.resetDefaultsForTest()
    }

    @Test
    fun `enters foreground with notification when record audio permission is granted`() {
        Shadows.shadowOf(application).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        MusicRecognitionService.audioRecorder = { awaitCancellation() }

        val controller = createServiceControllerWithTestResources()
        val service = controller.get()
        controller.create().startCommand(0, 1)

        val shadowService = Shadows.shadowOf(service)
        assertNotNull(shadowService.lastForegroundNotification)
        assertFalse(shadowService.isStoppedBySelf)

        controller.destroy()
        assertTrue(shadowService.isForegroundStopped)
    }

    @Test
    fun `permission denied enters foreground before detaching and stopping self`() {
        Shadows.shadowOf(application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val controller = createServiceControllerWithTestResources()
        val service = controller.get()
        controller.create().startCommand(0, 1)

        val shadowService = Shadows.shadowOf(service)
        assertNotNull(
            "Expected startForeground to be called before stopSelf when RECORD_AUDIO is denied",
            shadowService.lastForegroundNotification,
        )
        assertTrue(shadowService.isForegroundStopped)
        assertFalse(shadowService.notificationShouldRemoved)
        assertTrue(shadowService.isStoppedBySelf)

        controller.destroy()
    }

    @Test
    fun `permission denied with POST_NOTIFICATIONS denied removes foreground notification safely`() {
        Shadows.shadowOf(application).denyPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
        )

        val controller = createServiceControllerWithTestResources()
        val service = controller.get()
        controller.create().startCommand(0, 1)

        val shadowService = Shadows.shadowOf(service)
        assertTrue(shadowService.isForegroundStopped)
        assertTrue(shadowService.notificationShouldRemoved)
        assertTrue(shadowService.isStoppedBySelf)

        controller.destroy()
    }

    private fun createServiceControllerWithTestResources(): ServiceController<RecognitionForegroundService> {
        val controller = Robolectric.buildService(RecognitionForegroundService::class.java)
        val service = controller.get()
        val wrappedBase = wrapResourcesContext(service.baseContext)
        ReflectionHelpers.setField(service, "mBase", wrappedBase)
        return controller
    }

    @Suppress("DEPRECATION")
    private fun wrapResourcesContext(base: Context): Context {
        val stringMap =
            mapOf(
                R.string.recognize_music to "Recognize Music",
                R.string.recognition_notification_channel_name to "Music Recognition",
                R.string.recognition_notification_channel_desc to "Notifications for music recognition",
                R.string.recognition_notification_listening to "Listening for music...",
                R.string.widget_recognizer_error_permission to "Microphone permission required",
            )
        val baseResources = base.resources
        val testResources =
            object : Resources(baseResources.assets, baseResources.displayMetrics, baseResources.configuration) {
                override fun getString(id: Int): String =
                    stringMap[id] ?: runCatching { baseResources.getString(id) }.getOrElse { "string_$id" }

                override fun getString(
                    id: Int,
                    vararg formatArgs: Any?,
                ): String =
                    stringMap[id]
                        ?: runCatching { baseResources.getString(id, *formatArgs) }.getOrElse { "string_$id" }

                override fun getText(id: Int): CharSequence = getString(id)

                override fun getText(
                    id: Int,
                    def: CharSequence?,
                ): CharSequence =
                    stringMap[id] ?: runCatching { baseResources.getText(id, def) }.getOrNull() ?: def ?: "string_$id"
            }

        return object : ContextWrapper(base) {
            override fun getResources(): Resources = testResources
        }
    }
}
