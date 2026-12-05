/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class PersonalAiDjInstrumentationTestSkeleton {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun verifyInstrumentationEnvironmentAndHiltInitialization() {
        hiltRule.inject()
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotNull("Application context should be accessible in instrumentation test", context)
        assertTrue(
            "Package name should match base application id",
            context.packageName.startsWith("com.metrolist.music")
        )
    }
}
