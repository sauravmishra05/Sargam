/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music

import android.content.Intent
import androidx.navigation.NavController
import com.metrolist.music.ui.screens.Screens
import com.metrolist.music.ui.screens.settings.NavigationTab

internal object LauncherShortcutHandler {
    const val ACTION_LIKED_SONGS = "com.metrolist.music.action.LIKED_SONGS"
    private const val LIKED_SONGS_ROUTE = "auto_playlist/liked"

    fun resolveShortcutTab(intent: Intent?): NavigationTab? {
        val action = intent?.action ?: return null
        return when (action) {
            MainActivity.ACTION_SEARCH -> NavigationTab.SEARCH
            MainActivity.ACTION_LIBRARY -> NavigationTab.LIBRARY
            else -> null
        }
    }

    fun resolveScreen(tab: NavigationTab): Screens =
        when (tab) {
            NavigationTab.HOME -> Screens.Home
            NavigationTab.SEARCH -> Screens.Search
            NavigationTab.LIBRARY -> Screens.Library
        }

    fun resolveStartDestination(
        shortcutTab: NavigationTab?,
        defaultOpenTab: NavigationTab,
    ): Screens = resolveScreen(shortcutTab ?: defaultOpenTab)

    /**
     * Resolves and consumes a launcher shortcut [Intent] (if present) and navigates
     * on [navController] to the intended destination without duplicating entries.
     *
     * Returns true when [intent] carried a valid launcher shortcut action.
     */
    fun handleShortcutIntent(
        intent: Intent?,
        navController: NavController,
        onBeforeNavigate: () -> Unit = {},
    ): Boolean {
        if (intent?.action == ACTION_LIKED_SONGS) {
            intent.action = null
            onBeforeNavigate()
            if (navController.currentDestination?.route == LIKED_SONGS_ROUTE) {
                return true
            }
            navController.navigate(LIKED_SONGS_ROUTE) {
                launchSingleTop = true
            }
            return true
        }

        val targetTab = resolveShortcutTab(intent) ?: return false
        // Consume the action immediately so recomposition, configuration changes,
        // or repeated deliveries of the same Intent instance do not re-trigger navigation.
        intent?.action = null

        val targetScreen = resolveScreen(targetTab)
        onBeforeNavigate()

        if (navController.currentDestination?.route == targetScreen.route) {
            return true
        }

        navController.navigate(targetScreen.route) {
            popUpTo(navController.graph.startDestinationId) {
                inclusive = false
            }
            launchSingleTop = true
        }
        return true
    }
}
