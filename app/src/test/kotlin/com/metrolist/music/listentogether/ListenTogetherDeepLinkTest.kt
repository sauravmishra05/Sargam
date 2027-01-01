/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.ListenDeepLinkHandleOutcome
import com.metrolist.music.ListenDeepLinkParseResult
import com.metrolist.music.ListenTogetherDeepLinkHandler
import com.metrolist.music.ui.screens.Screens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ListenTogetherDeepLinkTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ListenTogetherDeepLinkHandler.resetForTest()
    }

    private fun createTestNavController(startDestination: String = Screens.Home.route): NavHostController {
        val navController = NavHostController(context)
        val composeNavigator = ComposeNavigator()
        navController.navigatorProvider.addNavigator(composeNavigator)

        val listenRoute =
            "${ListenTogetherDeepLinkHandler.ROUTE_PREFIX}?inviteCode={inviteCode}&invalidInvite={invalidInvite}"

        navController.graph =
            navController.createGraph(startDestination = startDestination) {
                listOf(
                    Screens.Home.route,
                    Screens.Search.route,
                    Screens.Library.route,
                    Screens.ListenTogether.route,
                    "album/123",
                    "settings",
                ).forEach { route ->
                    addDestination(
                        ComposeNavigator.Destination(composeNavigator) {}.apply {
                            this.route = route
                        },
                    )
                }

                addDestination(
                    ComposeNavigator.Destination(composeNavigator) {}.apply {
                        this.route = listenRoute
                        addArgument(
                            "inviteCode",
                            navArgument("inviteCode") {
                                type = NavType.StringType
                                nullable = true
                                defaultValue = null
                            }.argument,
                        )
                        addArgument(
                            "invalidInvite",
                            navArgument("invalidInvite") {
                                type = NavType.BoolType
                                defaultValue = false
                            }.argument,
                        )
                    },
                )
            }
        return navController
    }

    private fun NavHostController.backStackRoutes(): List<String> =
        currentBackStack.value
            .filter { it.destination !is NavGraph }
            .mapNotNull { it.destination.route }

    @Test
    fun `cold start valid sargam listen query deep link routes to Listen Together and supports back navigation`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)
        val intent = Intent(Intent.ACTION_VIEW, "sargam://listen?code=abcd1234".toUri())

        var collapsedPlayer = false
        val outcome =
            ListenTogetherDeepLinkHandler.handleIntent(
                intent = intent,
                navController = navController,
                nowMs = 1_000L,
            ) {
                collapsedPlayer = true
            }

        assertEquals(ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE, outcome)
        assertTrue(collapsedPlayer)
        assertNull(intent.data)

        val topEntry = navController.currentBackStackEntry
        assertNotNull(topEntry)
        assertTrue(topEntry!!.destination.route!!.startsWith(ListenTogetherDeepLinkHandler.ROUTE_PREFIX))
        assertEquals("ABCD1234", topEntry.arguments?.getString("inviteCode"))
        assertEquals(false, topEntry.arguments?.getBoolean("invalidInvite"))
        assertEquals(2, navController.backStackRoutes().size)

        // Back navigation returns cleanly to Home
        assertTrue(navController.popBackStack())
        assertEquals(Screens.Home.route, navController.currentDestination?.route)
        assertEquals(listOf(Screens.Home.route), navController.backStackRoutes())
    }

    @Test
    fun `warm start onNewIntent routes valid sargam path and room query links while preserving back stack`() {
        val navController = createTestNavController(startDestination = Screens.Home.route)
        navController.navigate("album/123")
        assertEquals(listOf(Screens.Home.route, "album/123"), navController.backStackRoutes())

        val pathIntent = Intent(Intent.ACTION_VIEW, "sargam://listen/ROOM99".toUri())
        val outcome1 =
            ListenTogetherDeepLinkHandler.handleIntent(
                intent = pathIntent,
                navController = navController,
                nowMs = 1_000L,
            )
        assertEquals(ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE, outcome1)
        assertEquals("ROOM99", navController.currentBackStackEntry?.arguments?.getString("inviteCode"))
        assertEquals(3, navController.backStackRoutes().size)

        // Back returns to album/123
        assertTrue(navController.popBackStack())
        assertEquals("album/123", navController.currentDestination?.route)

        // Room query parameter & https metrolist.cc links also work
        val roomIntent = Intent(Intent.ACTION_VIEW, "https://metrolist.cc/listen?room=xyz789".toUri())
        val outcome2 =
            ListenTogetherDeepLinkHandler.handleIntent(
                intent = roomIntent,
                navController = navController,
                nowMs = 5_000L,
            )
        assertEquals(ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE, outcome2)
        assertEquals("XYZ789", navController.currentBackStackEntry?.arguments?.getString("inviteCode"))
    }

    @Test
    fun `ACTION_SEND shared invite text extracts sargam listen link safely`() {
        val navController = createTestNavController()
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Join my Sargam Listen Together room!\nRoom Code: ABCD1234\nJoin Link: sargam://listen?code=ABCD1234",
                )
            }

        val outcome =
            ListenTogetherDeepLinkHandler.handleIntent(
                intent = shareIntent,
                navController = navController,
                nowMs = 1_000L,
            )

        assertEquals(ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE, outcome)
        assertEquals("ABCD1234", navController.currentBackStackEntry?.arguments?.getString("inviteCode"))
        assertNull(shareIntent.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun `missing and malformed room codes route to invalid invite state without exposing raw payload`() {
        val invalidUris =
            listOf(
                "sargam://listen",
                "sargam://listen/",
                "sargam://listen?code=",
                "sargam://listen?code=AB",
                "sargam://listen?code=ROOM_12",
                "sargam://listen?code=../admin",
                "sargam://listen/AAAA11?code=BBBB22",
            )

        invalidUris.forEachIndexed { index, raw ->
            ListenTogetherDeepLinkHandler.resetForTest()
            val navController = createTestNavController()
            val intent = Intent(Intent.ACTION_VIEW, raw.toUri())

            val outcome =
                ListenTogetherDeepLinkHandler.handleIntent(
                    intent = intent,
                    navController = navController,
                    nowMs = (index + 1) * 10_000L,
                )

            assertEquals("Failed for URI: $raw", ListenDeepLinkHandleOutcome.ROUTED_INVALID_INVITE, outcome)
            val args = navController.currentBackStackEntry?.arguments
            assertNull(args?.getString("inviteCode"))
            assertEquals(true, args?.getBoolean("invalidInvite"))
        }
    }

    @Test
    fun `untrusted URIs and non-view actions are ignored without navigating`() {
        val untrustedIntents =
            listOf(
                Intent(Intent.ACTION_VIEW, "sargam://evil?code=ABCD12".toUri()),
                Intent(Intent.ACTION_VIEW, "sargam://user@listen?code=ABCD12".toUri()),
                Intent(Intent.ACTION_VIEW, "sargam://listen:8080?code=ABCD12".toUri()),
                Intent(Intent.ACTION_VIEW, "sargam://listen/a/b".toUri()),
                Intent(Intent.ACTION_VIEW, "sargam://listen/../admin".toUri()),
                Intent(Intent.ACTION_VIEW, "http://metrolist.cc/listen?code=ABCD12".toUri()),
                Intent(Intent.ACTION_VIEW, "https://evil.example/listen?code=ABCD12".toUri()),
                Intent(Intent.ACTION_MAIN, "sargam://listen?code=ABCD12".toUri()),
            )

        untrustedIntents.forEach { intent ->
            val navController = createTestNavController()
            var collapsed = false
            val outcome =
                ListenTogetherDeepLinkHandler.handleIntent(
                    intent = intent,
                    navController = navController,
                    nowMs = 1_000L,
                ) {
                    collapsed = true
                }

            assertTrue(
                "Expected ignored or non-listen outcome for ${intent.action} ${intent.data}",
                outcome == ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE ||
                    outcome == ListenDeepLinkHandleOutcome.NOT_LISTEN_LINK,
            )
            assertFalse(collapsed)
            assertEquals(listOf(Screens.Home.route), navController.backStackRoutes())
        }
    }

    @Test
    fun `youtube deep links are passed through without consuming intent data`() {
        val navController = createTestNavController()
        val ytUri = "https://music.youtube.com/watch?v=dQw4w9WgXcQ".toUri()
        val ytIntent = Intent(Intent.ACTION_VIEW, ytUri)

        val outcome =
            ListenTogetherDeepLinkHandler.handleIntent(
                intent = ytIntent,
                navController = navController,
                nowMs = 1_000L,
            )

        assertEquals(ListenDeepLinkHandleOutcome.NOT_LISTEN_LINK, outcome)
        assertEquals(ytUri, ytIntent.data)
        assertEquals(listOf(Screens.Home.route), navController.backStackRoutes())
    }

    @Test
    fun `duplicate intent deliveries do not push duplicate back stack entries`() {
        val navController = createTestNavController()
        val firstIntent = Intent(Intent.ACTION_VIEW, "sargam://listen?code=ABCD12".toUri())

        assertEquals(
            ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE,
            ListenTogetherDeepLinkHandler.handleIntent(firstIntent, navController, nowMs = 1_000L),
        )
        assertEquals(2, navController.backStackRoutes().size)

        // Same Intent instance re-delivered (e.g. config change / recomposition)
        assertEquals(
            ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE,
            ListenTogetherDeepLinkHandler.handleIntent(firstIntent, navController, nowMs = 5_000L),
        )
        assertEquals(2, navController.backStackRoutes().size)

        // Fresh Intent with identical URI within dedup window or while still on Listen Together invite
        val duplicateIntent = Intent(Intent.ACTION_VIEW, "sargam://listen?code=ABCD12".toUri())
        assertEquals(
            ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE,
            ListenTogetherDeepLinkHandler.handleIntent(duplicateIntent, navController, nowMs = 1_500L),
        )
        assertEquals(2, navController.backStackRoutes().size)

        val stillOnScreenDuplicate = Intent(Intent.ACTION_VIEW, "sargam://listen?code=ABCD12".toUri())
        assertEquals(
            ListenDeepLinkHandleOutcome.IGNORED_UNTRUSTED_OR_DUPLICATE,
            ListenTogetherDeepLinkHandler.handleIntent(stillOnScreenDuplicate, navController, nowMs = 10_000L),
        )
        assertEquals(2, navController.backStackRoutes().size)

        // Different room code updates top destination single-top without duplicating back stack
        val otherRoomIntent = Intent(Intent.ACTION_VIEW, "sargam://listen?code=WXYZ99".toUri())
        assertEquals(
            ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE,
            ListenTogetherDeepLinkHandler.handleIntent(otherRoomIntent, navController, nowMs = 11_000L),
        )
        assertEquals("WXYZ99", navController.currentBackStackEntry?.arguments?.getString("inviteCode"))
        assertEquals(2, navController.backStackRoutes().size)

        // Backing out and re-opening after dedup window routes cleanly again
        assertTrue(navController.popBackStack())
        assertEquals(listOf(Screens.Home.route), navController.backStackRoutes())

        val reopenedIntent = Intent(Intent.ACTION_VIEW, "sargam://listen?code=WXYZ99".toUri())
        assertEquals(
            ListenDeepLinkHandleOutcome.ROUTED_VALID_INVITE,
            ListenTogetherDeepLinkHandler.handleIntent(reopenedIntent, navController, nowMs = 20_000L),
        )
        assertEquals(2, navController.backStackRoutes().size)
    }

    @Test
    fun `parseUri classifies valid missing malformed and untrusted URIs accurately`() {
        assertEquals(
            ListenDeepLinkParseResult.ValidInvite("ABCD12", "valid:ABCD12"),
            ListenTogetherDeepLinkHandler.parseUri("sargam://listen?code=abcd12".toUri()),
        )
        assertEquals(
            ListenDeepLinkParseResult.ValidInvite("ROOM42", "valid:ROOM42"),
            ListenTogetherDeepLinkHandler.parseUri("sargam://listen/room42".toUri()),
        )
        assertTrue(
            ListenTogetherDeepLinkHandler.parseUri("sargam://listen".toUri()) is ListenDeepLinkParseResult.MissingOrInvalidRoomCode,
        )
        assertTrue(
            ListenTogetherDeepLinkHandler.parseUri("sargam://listen?code=bad!".toUri()) is ListenDeepLinkParseResult.MissingOrInvalidRoomCode,
        )
        assertEquals(
            ListenDeepLinkParseResult.UntrustedOrMalformed,
            ListenTogetherDeepLinkHandler.parseUri("sargam://evil/listen".toUri()),
        )
        assertEquals(
            ListenDeepLinkParseResult.NotListenLink,
            ListenTogetherDeepLinkHandler.parseUri("https://youtube.com/watch?v=123".toUri()),
        )
    }
}
