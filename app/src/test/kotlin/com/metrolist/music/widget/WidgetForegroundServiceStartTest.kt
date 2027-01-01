package com.metrolist.music.widget

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.playback.MusicService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class WidgetForegroundServiceStartTest {
    private lateinit var application: Application
    private lateinit var trackingContext: ServiceStartTrackingContext

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        trackingContext = ServiceStartTrackingContext(application)
        setMusicServiceRunning(false)
        application.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        setMusicServiceRunning(false)
        application.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `MusicWidgetReceiver uses startForegroundService for playback button actions`() {
        val actions =
            listOf(
                MusicWidgetReceiver.ACTION_PLAY_PAUSE,
                MusicWidgetReceiver.ACTION_LIKE,
                MusicWidgetReceiver.ACTION_NEXT,
                MusicWidgetReceiver.ACTION_PREVIOUS,
            )

        val receiver = MusicWidgetReceiver()
        actions.forEach { action ->
            trackingContext.clear()
            receiver.onReceive(trackingContext, Intent(action))

            assertEquals(
                "Expected foreground service launch for $action",
                1,
                trackingContext.foregroundServiceIntents.size,
            )
            assertTrue(
                "Did not expect background startService for $action",
                trackingContext.backgroundServiceIntents.isEmpty(),
            )
            val launched = trackingContext.foregroundServiceIntents.single()
            assertEquals(MusicService::class.java.name, launched.component?.className)
            assertEquals(action, launched.action)
        }
    }

    @Test
    fun `TurntableWidgetReceiver uses startForegroundService for playback actions and maps intent action`() {
        val actionMapping =
            mapOf(
                TurntableWidgetReceiver.ACTION_TURNTABLE_PLAY_PAUSE to MusicWidgetReceiver.ACTION_PLAY_PAUSE,
                TurntableWidgetReceiver.ACTION_TURNTABLE_NEXT to MusicWidgetReceiver.ACTION_NEXT,
                TurntableWidgetReceiver.ACTION_TURNTABLE_PREVIOUS to MusicWidgetReceiver.ACTION_PREVIOUS,
            )

        val receiver = TurntableWidgetReceiver()
        actionMapping.forEach { (turntableAction, expectedServiceAction) ->
            trackingContext.clear()
            receiver.onReceive(trackingContext, Intent(turntableAction))

            assertEquals(
                "Expected foreground service launch for $turntableAction",
                1,
                trackingContext.foregroundServiceIntents.size,
            )
            assertTrue(
                "Did not expect background startService for $turntableAction",
                trackingContext.backgroundServiceIntents.isEmpty(),
            )
            val launched = trackingContext.foregroundServiceIntents.single()
            assertEquals(MusicService::class.java.name, launched.component?.className)
            assertEquals(expectedServiceAction, launched.action)
        }
    }

    @Test
    fun `TurntableWidgetReceiver triggerRefresh keeps background startService when MusicService is running`() {
        val receiver = TurntableWidgetReceiver()
        val method =
            TurntableWidgetReceiver::class.java.getDeclaredMethod(
                "triggerRefresh",
                Context::class.java,
            )
        method.isAccessible = true

        setMusicServiceRunning(true)
        trackingContext.clear()
        method.invoke(receiver, trackingContext)

        assertTrue(trackingContext.foregroundServiceIntents.isEmpty())
        assertEquals(1, trackingContext.backgroundServiceIntents.size)
        assertEquals(
            TurntableWidgetReceiver.ACTION_UPDATE_TURNTABLE_WIDGET,
            trackingContext.backgroundServiceIntents.single().action,
        )
    }

    @Test
    fun `PlaylistWidgetReceiver uses startForegroundService for ACTION_PLAY_TARGET`() {
        val receiver = PlaylistWidgetReceiver()
        val intent =
            Intent(PlaylistWidgetReceiver.ACTION_PLAY_TARGET).apply {
                putExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE, PlaylistWidgetReceiver.TARGET_TYPE_ONLINE)
                putExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID, "playlist-42")
                putExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TITLE, "Focus Mix")
            }

        receiver.onReceive(trackingContext, intent)

        assertEquals(1, trackingContext.foregroundServiceIntents.size)
        assertTrue(trackingContext.backgroundServiceIntents.isEmpty())
        val launched = trackingContext.foregroundServiceIntents.single()
        assertEquals(MusicService::class.java.name, launched.component?.className)
        assertEquals(PlaylistWidgetReceiver.ACTION_PLAY_TARGET, launched.action)
        assertEquals("playlist-42", launched.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID))
    }

    @Test
    fun `MusicRecognizerWidgetReceiver uses startForegroundService to start and startService to stop`() {
        val prefs =
            application.getSharedPreferences(
                MusicRecognizerWidgetService.PREFS_NAME,
                Context.MODE_PRIVATE,
            )
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val receiver = MusicRecognizerWidgetReceiver()

        // Idle -> Start recognition uses foreground service
        prefs.edit().putInt(MusicRecognizerWidgetService.PREF_STATE, MusicRecognizerWidgetService.STATE_IDLE).commit()
        trackingContext.clear()
        receiver.onReceive(trackingContext, Intent(MusicRecognizerWidgetReceiver.ACTION_START_RECOGNITION))

        assertEquals(1, trackingContext.foregroundServiceIntents.size)
        assertTrue(trackingContext.backgroundServiceIntents.isEmpty())
        val startIntent = trackingContext.foregroundServiceIntents.single()
        assertEquals(MusicRecognizerWidgetService::class.java.name, startIntent.component?.className)
        assertEquals(MusicRecognizerWidgetService.ACTION_START_RECOGNITION, startIntent.action)

        // Listening -> Stop recognition stays on startService because service stops itself without startForeground
        prefs.edit().putInt(MusicRecognizerWidgetService.PREF_STATE, MusicRecognizerWidgetService.STATE_LISTENING).commit()
        trackingContext.clear()
        receiver.onReceive(trackingContext, Intent(MusicRecognizerWidgetReceiver.ACTION_START_RECOGNITION))

        assertTrue(trackingContext.foregroundServiceIntents.isEmpty())
        assertEquals(1, trackingContext.backgroundServiceIntents.size)
        val stopIntent = trackingContext.backgroundServiceIntents.single()
        assertEquals(MusicRecognizerWidgetService::class.java.name, stopIntent.component?.className)
        assertEquals(MusicRecognizerWidgetService.ACTION_STOP_RECOGNITION, stopIntent.action)
    }

    @Test
    fun `AndroidManifest registers all TurntableWidgetReceiver actions without duplicates or obsolete like action`() {
        val manifestFile =
            listOf(
                File("app/src/main/AndroidManifest.xml"),
                File("src/main/AndroidManifest.xml"),
            ).firstOrNull { it.isFile }
        assertNotNull("Expected AndroidManifest.xml in working directory", manifestFile)

        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val receivers = document.getElementsByTagName("receiver")
        var turntableElement: Element? = null
        for (i in 0 until receivers.length) {
            val element = receivers.item(i) as? Element ?: continue
            if (element.getAttribute("android:name") == ".widget.TurntableWidgetReceiver") {
                turntableElement = element
                break
            }
        }
        assertNotNull("Expected .widget.TurntableWidgetReceiver in AndroidManifest.xml", turntableElement)

        val declaredActions = mutableListOf<String>()
        val actions = turntableElement!!.getElementsByTagName("action")
        for (i in 0 until actions.length) {
            val actionEl = actions.item(i) as? Element ?: continue
            declaredActions += actionEl.getAttribute("android:name")
        }

        val expectedActions =
            listOf(
                "android.appwidget.action.APPWIDGET_UPDATE",
                TurntableWidgetReceiver.ACTION_TURNTABLE_PLAY_PAUSE,
                TurntableWidgetReceiver.ACTION_TURNTABLE_NEXT,
                TurntableWidgetReceiver.ACTION_TURNTABLE_PREVIOUS,
                TurntableWidgetReceiver.ACTION_UPDATE_TURNTABLE_WIDGET,
            )

        assertEquals(
            "Duplicate actions found in TurntableWidgetReceiver manifest filter: $declaredActions",
            declaredActions.size,
            declaredActions.distinct().size,
        )
        expectedActions.forEach { expected ->
            assertTrue(
                "Missing action $expected in TurntableWidgetReceiver manifest filter: $declaredActions",
                declaredActions.contains(expected),
            )
        }
        assertTrue(
            "Obsolete TURNTABLE_LIKE action should not be registered",
            !declaredActions.contains("com.metrolist.music.widget.TURNTABLE_LIKE"),
        )
    }

    private fun setMusicServiceRunning(running: Boolean) {
        val field = MusicService::class.java.getDeclaredField("isRunning")
        field.isAccessible = true
        field.setBoolean(null, running)
    }

    private class ServiceStartTrackingContext(
        base: Application,
    ) : ContextWrapper(base) {
        val foregroundServiceIntents = mutableListOf<Intent>()
        val backgroundServiceIntents = mutableListOf<Intent>()

        override fun startForegroundService(service: Intent): ComponentName? {
            foregroundServiceIntents += service
            return service.component
        }

        override fun startService(service: Intent): ComponentName? {
            backgroundServiceIntents += service
            return service.component
        }

        fun clear() {
            foregroundServiceIntents.clear()
            backgroundServiceIntents.clear()
        }
    }
}
