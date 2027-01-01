/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import android.app.Application
import android.content.Context
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.utils.SearchRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class CarDriveModeScreenTest {

    @Test
    fun `resolveCarVoiceSearchRoute returns null for null or blank speech`() {
        assertNull(resolveCarVoiceSearchRoute(null))
        assertNull(resolveCarVoiceSearchRoute(""))
        assertNull(resolveCarVoiceSearchRoute("   \n\t  "))
    }

    @Test
    fun `resolveCarVoiceSearchRoute formats valid search route and round-trips through SearchRoutes`() {
        val route = resolveCarVoiceSearchRoute("  AC/DC Back in Black?  ")
        requireNotNull(route)
        assertEquals(SearchRoutes.resultRoute("AC/DC Back in Black?"), route)

        val context: Context = ApplicationProvider.getApplicationContext()
        val navController = NavHostController(context)
        val composeNavigator = ComposeNavigator()
        navController.navigatorProvider.addNavigator(composeNavigator)
        navController.graph = navController.createGraph(startDestination = "car_drive_mode") {
            addDestination(
                ComposeNavigator.Destination(composeNavigator) {}.apply {
                    this.route = "car_drive_mode"
                },
            )
            addDestination(
                ComposeNavigator.Destination(composeNavigator) {}.apply {
                    this.route = SearchRoutes.ROUTE
                },
            )
        }

        navController.navigate(route)
        assertEquals(SearchRoutes.ROUTE, navController.currentDestination?.route)

        val encodedArg = route.removePrefix("search/")
        assertEquals("AC/DC Back in Black?", SearchRoutes.decodeQuery(encodedArg))
    }
}
