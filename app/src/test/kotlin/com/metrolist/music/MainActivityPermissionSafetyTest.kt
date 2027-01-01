package com.metrolist.music

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MainActivityPermissionSafetyTest {

    @Test
    fun `api below 33 never requests notification permission`() {
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.S_V2,
                isPermissionGranted = false,
                hasAlreadyPrompted = false,
            ),
        )
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.O,
                isPermissionGranted = false,
                hasAlreadyPrompted = false,
            ),
        )
    }

    @Test
    fun `api 33 plus requests notification permission only once when ungranted`() {
        assertTrue(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = false,
                hasAlreadyPrompted = false,
            ),
        )
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = false,
                hasAlreadyPrompted = true,
            ),
        )
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                isPermissionGranted = false,
                hasAlreadyPrompted = true,
            ),
        )
    }

    @Test
    fun `already granted notification permission never requests`() {
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = true,
                hasAlreadyPrompted = false,
            ),
        )
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                isPermissionGranted = true,
                hasAlreadyPrompted = true,
            ),
        )
    }

    @Test
    fun `persisted prompt flag survives recreation and prevents repeats`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(NOTIFICATION_PERMISSION_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION).commit()

        val initialPrompted = prefs.getBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, false)
        assertTrue(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = false,
                hasAlreadyPrompted = initialPrompted,
            ),
        )

        // Simulate setting flag before launching permission request
        prefs.edit().putBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, true).commit()

        // Simulate Activity recreation / cold launch reading persisted SharedPreferences again
        val reloadedPrefs = context.getSharedPreferences(NOTIFICATION_PERMISSION_PREFS_NAME, Context.MODE_PRIVATE)
        val afterRestartPrompted = reloadedPrefs.getBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, false)
        assertTrue(afterRestartPrompted)
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = false,
                hasAlreadyPrompted = afterRestartPrompted,
            ),
        )
    }

    @Test
    fun `permanent denial does not re-request and exposes settings redirect condition`() {
        assertFalse(
            shouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                isPermissionGranted = false,
                hasAlreadyPrompted = true,
            ),
        )
        assertTrue(
            shouldShowNotificationSettingsRedirect(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                isPermissionGranted = false,
                hasAlreadyPrompted = true,
                shouldShowRationale = false,
            ),
        )
        assertFalse(
            shouldShowNotificationSettingsRedirect(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                isPermissionGranted = false,
                hasAlreadyPrompted = true,
                shouldShowRationale = true,
            ),
        )
        assertFalse(
            shouldShowNotificationSettingsRedirect(
                sdkInt = Build.VERSION_CODES.S_V2,
                isPermissionGranted = false,
                hasAlreadyPrompted = true,
                shouldShowRationale = false,
            ),
        )
    }

    @Test
    fun `classifyPermissionResult handles granted denied and empty safely`() {
        assertEquals(
            PermissionResultOutcome.Granted,
            classifyPermissionResult(intArrayOf(PackageManager.PERMISSION_GRANTED)),
        )
        assertEquals(
            PermissionResultOutcome.Denied,
            classifyPermissionResult(intArrayOf(PackageManager.PERMISSION_DENIED)),
        )
        assertEquals(
            PermissionResultOutcome.Empty,
            classifyPermissionResult(intArrayOf()),
        )
    }

    @Test
    fun `notification and audio request codes remain distinct`() {
        assertEquals(1000, NOTIFICATION_PERMISSION_REQUEST_CODE)
        assertEquals(1001, AUDIO_PERMISSION_REQUEST_CODE)
        assertNotEquals(NOTIFICATION_PERMISSION_REQUEST_CODE, AUDIO_PERMISSION_REQUEST_CODE)
    }

    @Test
    fun `onStart no longer invokes requestIgnoreBatteryOptimizationIfNeeded`() {
        // Guard against accidental regression in MainActivity.onStart()
        val mainActivityFile = java.io.File("src/main/kotlin/com/metrolist/music/MainActivity.kt")
        val content = mainActivityFile.readText()
        val onStartStart = content.indexOf("override fun onStart()")
        assertTrue("onStart() must exist in MainActivity.kt", onStartStart >= 0)
        val onStartSnippet = content.substring(onStartStart, minOf(content.length, onStartStart + 600))
        assertFalse(
            "onStart() must not invoke requestIgnoreBatteryOptimizationIfNeeded()",
            onStartSnippet.contains("requestIgnoreBatteryOptimizationIfNeeded()"),
        )
        assertFalse(
            "onStart() must not automatically invoke openAppNotificationSettings()",
            onStartSnippet.contains("openAppNotificationSettings()"),
        )
        assertTrue(
            "onStart() should invoke requestNotificationPermissionIfNeeded()",
            onStartSnippet.contains("requestNotificationPermissionIfNeeded()"),
        )
    }

    @Test
    fun `permission request is not launched when commit fails`() {
        var persistAttempted = false
        val canLaunch =
            persistAndShouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = false,
                hasAlreadyPrompted = false,
                persistPrompted = {
                    persistAttempted = true
                    false
                },
            )

        assertTrue("Persistence should be attempted before launch", persistAttempted)
        assertFalse("Request must not launch when commit() returns false", canLaunch)
    }

    @Test
    fun `flag is persisted synchronously before request launch and blocks repeat requests`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(NOTIFICATION_PERMISSION_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION).commit()

        val events = mutableListOf<String>()
        val firstCanLaunch =
            persistAndShouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = false,
                hasAlreadyPrompted = prefs.getBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, false),
                persistPrompted = {
                    val committed = prefs.edit().putBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, true).commit()
                    if (committed) events.add("persisted")
                    committed
                },
            )
        if (firstCanLaunch) events.add("launched")

        assertTrue(firstCanLaunch)
        assertEquals(listOf("persisted", "launched"), events)
        assertTrue(prefs.getBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, false))

        var secondPersistCalled = false
        val secondCanLaunch =
            persistAndShouldRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isPermissionGranted = false,
                hasAlreadyPrompted = prefs.getBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, false),
                persistPrompted = {
                    secondPersistCalled = true
                    true
                },
            )
        assertFalse("Repeat request must remain blocked after persistence", secondCanLaunch)
        assertFalse("Already-prompted state must skip redundant commit", secondPersistCalled)
    }
}
