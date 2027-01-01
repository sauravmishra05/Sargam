package com.metrolist.music

import android.content.Context
import android.content.Intent
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.ui.screens.Screens
import com.metrolist.music.ui.screens.settings.NavigationTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class LauncherShortcutHandlerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun createTestNavController(startDestination: String): NavHostController {
        val navController = NavHostController(context)
        val composeNavigator = ComposeNavigator()
        navController.navigatorProvider.addNavigator(composeNavigator)

        val routes = listOf(
            Screens.Home.route,
            Screens.Search.route,
            Screens.Library.route,
            Screens.ListenTogether.route,
            "settings",
            "settings/appearance",
            "album/123",
            "local_playlist/1",
            "search/jazz",
            "auto_playlist/liked",
        )

        navController.graph =
            navController.createGraph(startDestination = startDestination) {
                routes.forEach { route ->
                    addDestination(
                        ComposeNavigator.Destination(composeNavigator) {}.apply {
                            this.route = route
                        },
                    )
                }
            }
        return navController
    }

    private fun NavHostController.backStackRoutes(): List<String> =
        currentBackStack.value
            .filter { it.destination !is NavGraph }
            .mapNotNull { it.destination.route }

    @Test
    fun `search shortcut from closed app resolves directly to Search screen`() {
        val searchIntent = Intent(MainActivity.ACTION_SEARCH)

        val shortcutTab = LauncherShortcutHandler.resolveShortcutTab(searchIntent)
        assertEquals(NavigationTab.SEARCH, shortcutTab)

        val startScreen =
            LauncherShortcutHandler.resolveStartDestination(
                shortcutTab = shortcutTab,
                defaultOpenTab = NavigationTab.HOME,
            )
        assertEquals(Screens.Search, startScreen)

        val navController = createTestNavController(startDestination = startScreen.route)
        assertEquals(Screens.Search.route, navController.currentDestination?.route)

        var collapsedPlayer = false
        val handled =
            LauncherShortcutHandler.handleShortcutIntent(searchIntent, navController) {
                collapsedPlayer = true
            }

        assertTrue(handled)
        assertTrue(collapsedPlayer)
        assertNull(searchIntent.action)
        assertEquals(listOf(Screens.Search.route), navController.backStackRoutes())
    }

    @Test
    fun `library shortcut from closed app resolves directly to Library screen`() {
        val libraryIntent = Intent(MainActivity.ACTION_LIBRARY)

        val shortcutTab = LauncherShortcutHandler.resolveShortcutTab(libraryIntent)
        assertEquals(NavigationTab.LIBRARY, shortcutTab)

        val startScreen =
            LauncherShortcutHandler.resolveStartDestination(
                shortcutTab = shortcutTab,
                defaultOpenTab = NavigationTab.HOME,
            )
        assertEquals(Screens.Library, startScreen)

        val navController = createTestNavController(startDestination = startScreen.route)
        assertEquals(Screens.Library.route, navController.currentDestination?.route)

        val handled = LauncherShortcutHandler.handleShortcutIntent(libraryIntent, navController)

        assertTrue(handled)
        assertNull(libraryIntent.action)
        assertEquals(listOf(Screens.Library.route), navController.backStackRoutes())
    }

    @Test
    fun `search shortcut when app is already running navigates to Search screen`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)
        val searchIntent = Intent(MainActivity.ACTION_SEARCH)

        var collapsedPlayer = false
        val handled =
            LauncherShortcutHandler.handleShortcutIntent(searchIntent, navController) {
                collapsedPlayer = true
            }

        assertTrue(handled)
        assertTrue(collapsedPlayer)
        assertNull(searchIntent.action)
        assertEquals(Screens.Search.route, navController.currentDestination?.route)
        assertEquals(listOf(Screens.Home.route, Screens.Search.route), navController.backStackRoutes())
    }

    @Test
    fun `library shortcut when app is already running navigates to Library screen`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)
        val libraryIntent = Intent(MainActivity.ACTION_LIBRARY)

        var collapsedPlayer = false
        val handled =
            LauncherShortcutHandler.handleShortcutIntent(libraryIntent, navController) {
                collapsedPlayer = true
            }

        assertTrue(handled)
        assertTrue(collapsedPlayer)
        assertNull(libraryIntent.action)
        assertEquals(Screens.Library.route, navController.currentDestination?.route)
        assertEquals(listOf(Screens.Home.route, Screens.Library.route), navController.backStackRoutes())
    }

    @Test
    fun `shortcut received while another screen is open clears detail screens and opens shortcut destination`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)
        navController.navigate("settings")
        navController.navigate("settings/appearance")
        assertEquals(
            listOf(Screens.Home.route, "settings", "settings/appearance"),
            navController.backStackRoutes(),
        )

        val searchIntent = Intent(MainActivity.ACTION_SEARCH)
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(searchIntent, navController))
        assertEquals(Screens.Search.route, navController.currentDestination?.route)
        assertEquals(listOf(Screens.Home.route, Screens.Search.route), navController.backStackRoutes())

        navController.navigate("search/jazz")
        assertEquals(
            listOf(Screens.Home.route, Screens.Search.route, "search/jazz"),
            navController.backStackRoutes(),
        )

        val libraryIntent = Intent(MainActivity.ACTION_LIBRARY)
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(libraryIntent, navController))
        assertEquals(Screens.Library.route, navController.currentDestination?.route)
        assertEquals(listOf(Screens.Home.route, Screens.Library.route), navController.backStackRoutes())
    }

    @Test
    fun `search shortcut while viewing search results returns to search input screen`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)
        navController.navigate(Screens.Search.route)
        navController.navigate("search/jazz")
        assertEquals("search/jazz", navController.currentDestination?.route)

        val searchIntent = Intent(MainActivity.ACTION_SEARCH)
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(searchIntent, navController))
        assertEquals(Screens.Search.route, navController.currentDestination?.route)
        assertEquals(listOf(Screens.Home.route, Screens.Search.route), navController.backStackRoutes())
    }

    @Test
    fun `repeated shortcut intents do not duplicate navigation entries`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)

        val firstSearch = Intent(MainActivity.ACTION_SEARCH)
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(firstSearch, navController))
        assertEquals(listOf(Screens.Home.route, Screens.Search.route), navController.backStackRoutes())

        // Re-delivering the same consumed Intent instance is a no-op
        assertFalse(LauncherShortcutHandler.handleShortcutIntent(firstSearch, navController))
        assertEquals(listOf(Screens.Home.route, Screens.Search.route), navController.backStackRoutes())

        // Delivering a fresh Search shortcut while already on Search does not push a duplicate
        val secondSearch = Intent(MainActivity.ACTION_SEARCH)
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(secondSearch, navController))
        assertNull(secondSearch.action)
        assertEquals(listOf(Screens.Home.route, Screens.Search.route), navController.backStackRoutes())

        // Same deduplication for Library shortcut
        val firstLibrary = Intent(MainActivity.ACTION_LIBRARY)
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(firstLibrary, navController))
        val secondLibrary = Intent(MainActivity.ACTION_LIBRARY)
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(secondLibrary, navController))
        assertEquals(listOf(Screens.Home.route, Screens.Library.route), navController.backStackRoutes())
    }

    @Test
    fun `null and invalid or unrelated intents are ignored safely without mutating them`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)
        var beforeNavigateCalled = false

        val invalidIntents =
            listOf(
                null,
                Intent(),
                Intent(""),
                Intent("com.metrolist.music.action.UNKNOWN_SHORTCUT"),
                Intent(Intent.ACTION_MAIN),
                Intent(Intent.ACTION_VIEW),
                Intent(MainActivity.ACTION_RECOGNITION),
            )

        invalidIntents.forEach { intent ->
            val originalAction = intent?.action
            assertNull(LauncherShortcutHandler.resolveShortcutTab(intent))
            assertFalse(
                LauncherShortcutHandler.handleShortcutIntent(intent, navController) {
                    beforeNavigateCalled = true
                },
            )
            assertEquals(originalAction, intent?.action)
        }

        assertFalse(beforeNavigateCalled)
        assertEquals(Screens.Home.route, navController.currentDestination?.route)
        assertEquals(listOf(Screens.Home.route), navController.backStackRoutes())
        assertEquals(
            Screens.Home,
            LauncherShortcutHandler.resolveStartDestination(null, NavigationTab.HOME),
        )
        assertEquals(
            Screens.Library,
            LauncherShortcutHandler.resolveStartDestination(null, NavigationTab.LIBRARY),
        )
    }

    @Test
    fun `back navigation after warm and cold shortcut launches preserves expected back stack`() {
        // Warm launch: Home -> Album -> Search shortcut -> Search result -> Back -> Search -> Back -> Home
        val warmNav = createTestNavController(startDestination = Screens.Home.route)
        warmNav.navigate("album/123")
        assertTrue(LauncherShortcutHandler.handleShortcutIntent(Intent(MainActivity.ACTION_SEARCH), warmNav))
        warmNav.navigate("search/jazz")
        assertEquals("search/jazz", warmNav.currentDestination?.route)

        assertTrue(warmNav.popBackStack())
        assertEquals(Screens.Search.route, warmNav.currentDestination?.route)

        assertTrue(warmNav.popBackStack())
        assertEquals(Screens.Home.route, warmNav.currentDestination?.route)
        assertFalse(warmNav.popBackStack())

        // Cold launch from Search shortcut: Search -> Search result -> Back -> Search
        val coldSearchStart =
            LauncherShortcutHandler.resolveStartDestination(
                LauncherShortcutHandler.resolveShortcutTab(Intent(MainActivity.ACTION_SEARCH)),
                NavigationTab.HOME,
            )
        val coldSearchNav = createTestNavController(startDestination = coldSearchStart.route)
        coldSearchNav.navigate("search/jazz")
        assertTrue(coldSearchNav.popBackStack())
        assertEquals(Screens.Search.route, coldSearchNav.currentDestination?.route)
        assertFalse(coldSearchNav.popBackStack())

        // Cold launch from Library shortcut: Library -> Local Playlist -> Back -> Library
        val coldLibraryStart =
            LauncherShortcutHandler.resolveStartDestination(
                LauncherShortcutHandler.resolveShortcutTab(Intent(MainActivity.ACTION_LIBRARY)),
                NavigationTab.HOME,
            )
        val coldLibraryNav = createTestNavController(startDestination = coldLibraryStart.route)
        coldLibraryNav.navigate("local_playlist/1")
        assertTrue(coldLibraryNav.popBackStack())
        assertEquals(Screens.Library.route, coldLibraryNav.currentDestination?.route)
        assertFalse(coldLibraryNav.popBackStack())
    }

    @Test
    fun `shortcuts xml and manifest aliases declare correct actions and metadata`() {
        val projectRoot =
            listOf(java.io.File("."), java.io.File("app"))
                .firstOrNull { java.io.File(it, "src/main/AndroidManifest.xml").exists() }
                ?: error("Could not locate app module root from ${java.io.File(".").absolutePath}")

        val dbFactory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val androidNs = "http://schemas.android.com/apk/res/android"

        // Verify AndroidManifest.xml declares shortcuts metadata on MainActivity and both launcher aliases
        val manifestDoc = dbFactory.newDocumentBuilder().parse(java.io.File(projectRoot, "src/main/AndroidManifest.xml"))

        fun findElementByName(tag: String, androidName: String): org.w3c.dom.Element? {
            val nodes = manifestDoc.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? org.w3c.dom.Element ?: continue
                if (el.getAttributeNS(androidNs, "name") == androidName) return el
            }
            return null
        }

        fun hasShortcutsMetaData(el: org.w3c.dom.Element): Boolean {
            val metaNodes = el.getElementsByTagName("meta-data")
            for (i in 0 until metaNodes.length) {
                val meta = metaNodes.item(i) as? org.w3c.dom.Element ?: continue
                if (meta.getAttributeNS(androidNs, "name") == "android.app.shortcuts" &&
                    meta.getAttributeNS(androidNs, "resource") == "@xml/shortcuts"
                ) {
                    return true
                }
            }
            return false
        }

        val mainActivity = findElementByName("activity", ".MainActivity")!!
        val mainAlias = findElementByName("activity-alias", ".MainActivityAlias")!!
        val staticAlias = findElementByName("activity-alias", ".MainActivityStatic")!!

        assertTrue(hasShortcutsMetaData(mainActivity))
        assertTrue(hasShortcutsMetaData(mainAlias))
        assertTrue(hasShortcutsMetaData(staticAlias))

        // Verify MainActivity intent-filters include SEARCH and LIBRARY actions
        val manifestActions = mutableSetOf<String>()
        val actionNodes = mainActivity.getElementsByTagName("action")
        for (i in 0 until actionNodes.length) {
            val actionEl = actionNodes.item(i) as? org.w3c.dom.Element ?: continue
            manifestActions.add(actionEl.getAttributeNS(androidNs, "name"))
        }
        assertTrue(MainActivity.ACTION_SEARCH in manifestActions)
        assertTrue(MainActivity.ACTION_LIBRARY in manifestActions)

        // Verify both main and debug shortcuts.xml files
        listOf(
            "src/main/res/xml/shortcuts.xml" to "com.metrolist.music",
            "src/debug/res/xml/shortcuts.xml" to "com.metrolist.music.debug",
        ).forEach { (relativePath, expectedPackage) ->
            val shortcutsDoc = dbFactory.newDocumentBuilder().parse(java.io.File(projectRoot, relativePath))
            val shortcutNodes = shortcutsDoc.getElementsByTagName("shortcut")
            val parsedShortcuts = mutableMapOf<String, Triple<String, String, String>>()
            for (i in 0 until shortcutNodes.length) {
                val shortcutEl = shortcutNodes.item(i) as? org.w3c.dom.Element ?: continue
                val id = shortcutEl.getAttributeNS(androidNs, "shortcutId")
                val intentEl = shortcutEl.getElementsByTagName("intent").item(0) as org.w3c.dom.Element
                parsedShortcuts[id] = Triple(
                    intentEl.getAttributeNS(androidNs, "action"),
                    intentEl.getAttributeNS(androidNs, "targetClass"),
                    intentEl.getAttributeNS(androidNs, "targetPackage"),
                )
            }

            assertEquals(
                Triple(MainActivity.ACTION_SEARCH, "com.metrolist.music.MainActivity", expectedPackage),
                parsedShortcuts["search"],
            )
            assertEquals(
                Triple(MainActivity.ACTION_LIBRARY, "com.metrolist.music.MainActivity", expectedPackage),
                parsedShortcuts["library"],
            )
            assertEquals(
                Triple(LauncherShortcutHandler.ACTION_LIKED_SONGS, "com.metrolist.music.MainActivity", expectedPackage),
                parsedShortcuts["liked_songs"],
            )
            assertEquals(
                Triple(MainActivity.ACTION_RECOGNITION, "com.metrolist.music.MainActivity", expectedPackage),
                parsedShortcuts["recognize"],
            )
        }
    }

    @Test
    fun `liked songs shortcut navigates to auto_playlist liked and consumes intent`() {
        val navController = createTestNavController(Screens.Home.route)
        var beforeCalled = false
        val intent = Intent(LauncherShortcutHandler.ACTION_LIKED_SONGS)

        assertTrue(
            LauncherShortcutHandler.handleShortcutIntent(intent, navController) {
                beforeCalled = true
            },
        )
        assertTrue(beforeCalled)
        assertNull(intent.action)
        assertEquals("auto_playlist/liked", navController.currentDestination?.route)
        assertFalse(LauncherShortcutHandler.handleShortcutIntent(intent, navController))
    }
}
