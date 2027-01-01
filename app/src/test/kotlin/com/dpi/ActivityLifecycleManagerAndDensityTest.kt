package com.dpi

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ActivityLifecycleManagerAndDensityTest {

    private class CountingApplication : Application() {
        var registerCount = 0
        private val callbacksList = mutableListOf<ActivityLifecycleCallbacks>()

        override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
            registerCount++
            callbacksList.add(callback)
        }

        fun dispatchResumed(activity: Activity) {
            callbacksList.toList().forEach { it.onActivityResumed(activity) }
        }

        fun dispatchPaused(activity: Activity) {
            callbacksList.toList().forEach { it.onActivityPaused(activity) }
        }

        fun dispatchDestroyed(activity: Activity) {
            callbacksList.toList().forEach { it.onActivityDestroyed(activity) }
        }
    }

    private class TestLifecycleManager(
        override val enableActivityTimer: Boolean,
        override val activityTimerDelayMillis: Int = 3000,
    ) : ActivityLifecycleManager() {
        var initCalls = 0
        val timerEvents = mutableListOf<Activity>()

        override fun onInit(application: Application): Boolean {
            initCalls++
            return true
        }

        override fun onActivityTimer(activity: Activity) {
            timerEvents.add(activity)
        }
    }

    private class FailingInitLifecycleManager : ActivityLifecycleManager() {
        var shouldFailInit = true

        override fun onInit(application: Application): Boolean = !shouldFailInit
    }

    private fun createActivity(): Activity = Robolectric.buildActivity(Activity::class.java).create().get()

    @Test
    fun `initialize registers callbacks via public Application without reflection`() {
        val app = CountingApplication()
        val manager = TestLifecycleManager(enableActivityTimer = false)

        assertTrue(manager.initialize(app))
        assertEquals(1, app.registerCount)
        assertEquals(1, manager.initCalls)
    }

    @Test
    fun `default timer is disabled and never posts runnable`() {
        val app = CountingApplication()
        val manager = TestLifecycleManager(enableActivityTimer = false)
        val activity = createActivity()

        assertTrue(manager.initialize(app))
        app.dispatchResumed(activity)
        ShadowLooper.idleMainLooper()
        ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS)

        assertTrue("Timer should not fire when disabled", manager.timerEvents.isEmpty())
    }

    @Test
    fun `timer starts on resume when enabled and stops when last activity pauses`() {
        val app = CountingApplication()
        val manager = TestLifecycleManager(enableActivityTimer = true, activityTimerDelayMillis = 3000)
        val activity = createActivity()

        assertTrue(manager.initialize(app))
        app.dispatchResumed(activity)
        ShadowLooper.idleMainLooper()
        assertEquals(1, manager.timerEvents.size)

        ShadowLooper.idleMainLooper(3000, TimeUnit.MILLISECONDS)
        assertEquals(2, manager.timerEvents.size)

        app.dispatchPaused(activity)
        ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS)
        assertEquals("Timer must stop after last activity pauses", 2, manager.timerEvents.size)
    }

    @Test
    fun `timer stops after destruction without preceding pause`() {
        val app = CountingApplication()
        val manager = TestLifecycleManager(enableActivityTimer = true, activityTimerDelayMillis = 3000)
        val activity = createActivity()

        assertTrue(manager.initialize(app))
        app.dispatchResumed(activity)
        ShadowLooper.idleMainLooper()
        assertEquals(1, manager.timerEvents.size)

        app.dispatchDestroyed(activity)
        ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS)
        assertEquals("Timer must stop when activity is destroyed without pause", 1, manager.timerEvents.size)
    }

    @Test
    fun `timer restarts cleanly after subsequent resume`() {
        val app = CountingApplication()
        val manager = TestLifecycleManager(enableActivityTimer = true, activityTimerDelayMillis = 3000)
        val activity = createActivity()

        assertTrue(manager.initialize(app))
        app.dispatchResumed(activity)
        ShadowLooper.idleMainLooper()
        assertEquals(1, manager.timerEvents.size)

        app.dispatchPaused(activity)
        ShadowLooper.idleMainLooper(6000, TimeUnit.MILLISECONDS)
        assertEquals(1, manager.timerEvents.size)

        app.dispatchResumed(activity)
        ShadowLooper.idleMainLooper()
        assertEquals(2, manager.timerEvents.size)

        ShadowLooper.idleMainLooper(3000, TimeUnit.MILLISECONDS)
        assertEquals(3, manager.timerEvents.size)
    }

    @Test
    fun `multiple resumes do not create duplicate timer chains`() {
        val app = CountingApplication()
        val manager = TestLifecycleManager(enableActivityTimer = true, activityTimerDelayMillis = 3000)
        val activityA = createActivity()
        val activityB = createActivity()

        assertTrue(manager.initialize(app))
        app.dispatchResumed(activityA)
        ShadowLooper.idleMainLooper()
        assertEquals(1, manager.timerEvents.size)

        app.dispatchResumed(activityB)
        ShadowLooper.idleMainLooper()
        // One immediate tick for the active set (A and B)
        assertEquals(3, manager.timerEvents.size)

        // Exactly one scheduled tick after 3000 ms for the two active activities (no duplicate chains)
        ShadowLooper.idleMainLooper(3000, TimeUnit.MILLISECONDS)
        assertEquals(5, manager.timerEvents.size)

        // Pausing only A keeps timer active for B only
        app.dispatchPaused(activityA)
        ShadowLooper.idleMainLooper(3000, TimeUnit.MILLISECONDS)
        assertEquals(6, manager.timerEvents.size)

        app.dispatchPaused(activityB)
        ShadowLooper.idleMainLooper(9000, TimeUnit.MILLISECONDS)
        assertEquals(6, manager.timerEvents.size)
    }

    @Test
    fun `repeated initialize does not register duplicate callbacks and recovers after failure`() {
        val app = CountingApplication()
        val manager = TestLifecycleManager(enableActivityTimer = false)

        assertTrue(manager.initialize(app))
        assertTrue(manager.initialize(app))
        assertEquals(1, app.registerCount)
        assertEquals(1, manager.initCalls)

        val failingManager = FailingInitLifecycleManager()
        assertFalse(failingManager.initialize(app))
        assertEquals(1, app.registerCount)

        failingManager.shouldFailInit = false
        assertTrue(failingManager.initialize(app))
        assertEquals(2, app.registerCount)
    }

    @Test
    fun `density scale 1_0 is a no-op`() {
        val app = CountingApplication()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val originalDpi = context.resources.configuration.densityDpi

        val config = DensityConfiguration(1.0f)
        config.applyDensityScaling(context, app)

        assertEquals(0, app.registerCount)
        assertEquals(0, config.originalDensityDpi)
        assertEquals(originalDpi, context.resources.configuration.densityDpi)
    }

    @Test
    fun `zero negative NaN and infinite density scales are rejected`() {
        val app = CountingApplication()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val originalDpi = context.resources.configuration.densityDpi

        listOf(
            0f,
            -0f,
            -0.75f,
            0.0001f,
            1000f,
            Float.MAX_VALUE,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
        ).forEach { invalidScale ->
            val config = DensityConfiguration(invalidScale)
            config.applyDensityScaling(context, app)
            assertEquals("Scale $invalidScale must not register callbacks", 0, app.registerCount)
            assertEquals("Scale $invalidScale must not capture originalDensityDpi", 0, config.originalDensityDpi)
            assertEquals("Scale $invalidScale must not modify densityDpi", originalDpi, context.resources.configuration.densityDpi)
        }
    }

    @Test
    fun `all supported density options work and preserve expected scaled dpi`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val originalDpi = context.resources.configuration.densityDpi
        val supportedScales = listOf(1.0f, 0.85f, 0.75f, 0.65f, 0.55f)

        supportedScales.forEach { scale ->
            val app = CountingApplication()
            val config = DensityConfiguration(scale)
            try {
                config.applyDensityScaling(context, app)
                if (scale == 1.0f) {
                    assertEquals(0, app.registerCount)
                    assertEquals(originalDpi, context.resources.configuration.densityDpi)
                } else {
                    val expectedDpi = (originalDpi * scale).roundToInt()
                    assertEquals("Scale $scale should register callbacks once", 1, app.registerCount)
                    assertEquals("Scale $scale should capture original DPI", originalDpi, config.originalDensityDpi)
                    assertEquals("Scale $scale should apply expected DPI", expectedDpi, context.resources.configuration.densityDpi)
                }
            } finally {
                val restoreConfig = android.content.res.Configuration(context.resources.configuration)
                restoreConfig.densityDpi = originalDpi
                @Suppress("DEPRECATION")
                context.resources.updateConfiguration(restoreConfig, context.resources.displayMetrics)
            }
        }
    }

    @Test
    fun `null application does not partially apply density scaling`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val originalDpi = context.resources.configuration.densityDpi
        val config = DensityConfiguration(0.75f)

        config.applyDensityScaling(context, application = null)

        assertEquals(0, config.originalDensityDpi)
        assertEquals(originalDpi, context.resources.configuration.densityDpi)
    }

    @Test
    fun `failed lifecycle registration does not apply density and recovers on retry`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val originalDpi = context.resources.configuration.densityDpi
        val expectedDpi = (originalDpi * 0.75f).roundToInt()

        var shouldThrow = true
        val flakyApp = object : Application() {
            var registerCount = 0

            override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
                if (shouldThrow) {
                    throw SecurityException("Simulated registration failure")
                }
                registerCount++
            }
        }

        val config = DensityConfiguration(0.75f)
        try {
            config.applyDensityScaling(context, flakyApp)
            assertEquals("Failed registration must not leave originalDensityDpi set", 0, config.originalDensityDpi)
            assertEquals("Failed registration must not partially scale app density", originalDpi, context.resources.configuration.densityDpi)

            shouldThrow = false
            config.applyDensityScaling(context, flakyApp)
            assertEquals("Retry after registration exception should succeed", 1, flakyApp.registerCount)
            assertEquals(originalDpi, config.originalDensityDpi)
            assertEquals(expectedDpi, context.resources.configuration.densityDpi)
        } finally {
            val restoreConfig = android.content.res.Configuration(context.resources.configuration)
            restoreConfig.densityDpi = originalDpi
            @Suppress("DEPRECATION")
            context.resources.updateConfiguration(restoreConfig, context.resources.displayMetrics)
        }
    }

    @Test
    fun `valid 0_75f density scale applies and captures original density before lifecycle callbacks`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val originalDpi = context.resources.configuration.densityDpi
        val expectedDpi = (originalDpi * 0.75f).roundToInt()

        var capturedOriginalDuringRegister = 0
        val densityConfig = DensityConfiguration(0.75f)
        val app = object : Application() {
            var registerCount = 0
            var registeredCallback: ActivityLifecycleCallbacks? = null

            override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
                registerCount++
                registeredCallback = callback
                capturedOriginalDuringRegister = densityConfig.originalDensityDpi
            }
        }

        densityConfig.applyDensityScaling(context, app)

        try {
            assertEquals(1, app.registerCount)
            assertEquals(originalDpi, capturedOriginalDuringRegister)
            assertEquals(originalDpi, densityConfig.originalDensityDpi)
            assertEquals(expectedDpi, context.resources.configuration.densityDpi)

            val activity = createActivity()
            app.registeredCallback?.onActivityCreated(activity, Bundle())
            assertEquals(expectedDpi, activity.resources.configuration.densityDpi)

            // Verify no timer runs for DensityConfiguration
            app.registeredCallback?.onActivityResumed(activity)
            ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS)
            assertEquals(expectedDpi, activity.resources.configuration.densityDpi)
        } finally {
            // Restore context resources density so subsequent Robolectric tests aren't affected
            val restoreConfig = android.content.res.Configuration(context.resources.configuration)
            restoreConfig.densityDpi = originalDpi
            @Suppress("DEPRECATION")
            context.resources.updateConfiguration(restoreConfig, context.resources.displayMetrics)
        }
    }

    @Test
    fun `computeScaledDensityDpi allows legitimate low-dpi scaling and rejects invalid or extreme inputs`() {
        assertEquals(66, DensityConfiguration.computeScaledDensityDpi(originalDpi = 120, scale = 0.55f))
        assertEquals(78, DensityConfiguration.computeScaledDensityDpi(originalDpi = 120, scale = 0.65f))
        assertEquals(88, DensityConfiguration.computeScaledDensityDpi(originalDpi = 160, scale = 0.55f))

        // Invalid original DPI values
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 0, scale = 0.75f))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = -160, scale = 0.75f))

        // Extreme / invalid scale values and overflow beyond MAX_DENSITY_DPI
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 420, scale = 0f))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 420, scale = -0.5f))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 420, scale = 0.0001f))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 420, scale = 1000f))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 420, scale = Float.MAX_VALUE))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 420, scale = Float.NaN))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 420, scale = Float.POSITIVE_INFINITY))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 640, scale = 4.0f))
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = Int.MAX_VALUE, scale = 4.0f))

        // Valid tiny positive rounding to 0 is rejected
        assertNull(DensityConfiguration.computeScaledDensityDpi(originalDpi = 1, scale = 0.25f))
        assertEquals(1, DensityConfiguration.computeScaledDensityDpi(originalDpi = 2, scale = 0.5f))
    }
}
