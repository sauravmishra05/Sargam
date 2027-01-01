package com.metrolist.music.discord

import android.app.Activity
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class DiscordRpcManagerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val testKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        DiscordTokenStore.AesKeystore.setTestKey(testKey)
        DiscordTokenStore.init(context)
        DiscordRpcManager.logout()
    }

    @After
    fun tearDown() {
        DiscordRpcManager.logout()
        DiscordRpcManager.destroy()
        DiscordTokenStore.AesKeystore.setTestKey(null)
    }

    @Test
    fun logRedactor_redactsTokensSecretsQueryParamsAndUserIds() {
        val raw = """
            Authorization: Bearer super.secret.jwt_token_123
            {"access_token":"abc123","refresh_token":"def456","id":"123456789012345678"}
            https://example.com/cb?code=oauth_code_99&access_token=tok_77
        """.trimIndent()

        val redacted = DiscordLogRedactor.redact(raw)

        assertFalse(redacted.contains("super.secret.jwt_token_123"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("def456"))
        assertFalse(redacted.contains("123456789012345678"))
        assertFalse(redacted.contains("oauth_code_99"))
        assertFalse(redacted.contains("tok_77"))
        assertTrue(redacted.contains("Bearer [REDACTED]"))
        assertTrue(redacted.contains("\"access_token\":\"[REDACTED]\""))
        assertTrue(redacted.contains("\"refresh_token\":\"[REDACTED]\""))
        assertTrue(redacted.contains("\"id\":\"[REDACTED]\""))
    }

    @Test
    fun gatewayEvents_updateConnectionStatusReadyAndErrors() = runBlocking {
        DiscordRpcManager.init(context)
        DiscordRpcManager.setReadyForTest(ready = false, authorized = false, token = "tok-abc")

        DiscordRpcManager.handleGatewayEventForTest(
            GatewayEvent.Ready(sessionId = "sess-1", resumeGatewayUrl = null),
        )
        assertTrue(DiscordRpcManager.isReady())
        assertTrue(DiscordRpcManager.isAuthorized())
        assertEquals(DiscordRpcManager.Status.Connected, DiscordRpcManager.connectionStatus.value)
        assertNull(DiscordRpcManager.lastError.value)

        DiscordRpcManager.handleGatewayEventForTest(
            GatewayEvent.Disconnected(code = 4004, reason = "Authentication failed (max reconnect)", remote = true),
        )
        assertFalse(DiscordRpcManager.isReady())
        assertFalse(DiscordRpcManager.isAuthorized())
        assertEquals(DiscordRpcManager.Status.Disconnected, DiscordRpcManager.connectionStatus.value)
        assertEquals("discord_error_token_refresh_failed", DiscordRpcManager.lastError.value)

        DiscordRpcManager.handleGatewayEventForTest(
            GatewayEvent.Disconnected(code = 4001, reason = "Invalid scope max reconnect", remote = true),
        )
        assertEquals("discord_error_invalid_scope", DiscordRpcManager.lastError.value)
    }

    private fun activity(
        name: String? = "Sargam",
        state: String = "Artist Name",
        details: String? = "Track Title",
        startTimestamp: Long = 1_000L,
        endTimestamp: Long? = 180_000L,
        smallText: String? = null,
    ) = DiscordActivity(
        activityType = DiscordActivity.TYPE_LISTENING,
        name = name,
        state = state,
        details = details,
        startTimestamp = startTimestamp,
        endTimestamp = endTimestamp,
        largeImage = null,
        largeText = null,
        smallImage = null,
        smallText = smallText,
        button1Label = null,
        button1Url = null,
        button2Label = null,
        button2Url = null,
    )

    @Test
    fun setActivity_tracksSongPlayPauseSeekForceAndClear() {
        DiscordRpcManager.init(context)
        DiscordRpcManager.setReadyForTest(ready = true, authorized = true, token = "tok-xyz")

        val trackActivity = activity(
            name = "Sargam",
            details = "Track Title",
            state = "Artist Name",
            startTimestamp = 1_000L,
            endTimestamp = 180_000L,
        )

        DiscordRpcManager.setActivity(trackActivity, songId = "song-1", isPlaying = true)
        assertTrue(DiscordRpcManager.isShowingSong("song-1", isPlaying = true))
        assertFalse(DiscordRpcManager.isShowingSong("song-1", isPlaying = false))
        assertFalse(DiscordRpcManager.isShowingSong("song-2", isPlaying = true))

        // Pause updates tracked playback state
        DiscordRpcManager.setActivity(
            trackActivity.copy(startTimestamp = 0L, endTimestamp = null, smallText = "Paused"),
            songId = "song-1",
            isPlaying = false,
        )
        assertTrue(DiscordRpcManager.isShowingSong("song-1", isPlaying = false))

        // Seek (same song, same playing state) with force=true still updates cleanly
        DiscordRpcManager.setActivity(
            trackActivity.copy(startTimestamp = 50_000L, endTimestamp = 180_000L),
            songId = "song-1",
            isPlaying = false,
            force = true,
        )
        assertTrue(DiscordRpcManager.isShowingSong("song-1", isPlaying = false))

        DiscordRpcManager.clear()
        assertFalse(DiscordRpcManager.isShowingSong("song-1", isPlaying = false))
    }

    @Test
    fun disconnectAndLogout_clearSessionAndTokens() {
        DiscordRpcManager.init(context)
        DiscordTokenStore.storeFull("access-123", "refresh-456", 3600L)
        DiscordRpcManager.setReadyForTest(ready = true, authorized = true, token = "access-123")

        val trackActivity = activity(name = "Sargam", details = "Song", state = "Artist")
        DiscordRpcManager.setActivity(trackActivity, songId = "s1", isPlaying = true)
        assertTrue(DiscordRpcManager.isShowingSong("s1", isPlaying = true))

        DiscordRpcManager.disconnect()
        assertFalse(DiscordRpcManager.isReady())
        assertFalse(DiscordRpcManager.isAuthorized())
        assertEquals(DiscordRpcManager.Status.Disconnected, DiscordRpcManager.connectionStatus.value)
        assertFalse(DiscordRpcManager.isShowingSong("s1", isPlaying = true))

        DiscordRpcManager.logout()
        assertNull(DiscordRpcManager.getAccessToken())
        assertNull(DiscordRpcManager.accessTokenFlow.value)
        assertNull(DiscordRpcManager.currentUser.value)
        assertNull(DiscordTokenStore.retrieve())
    }

    @Test
    fun init_isIdempotent_andBlankReconnectIsIgnored() {
        DiscordRpcManager.init(context)
        DiscordRpcManager.init(context)
        assertTrue(DiscordRpcManager.isInitialized())

        DiscordRpcManager.reconnectWithToken("   ")
        assertEquals(DiscordRpcManager.Status.Disconnected, DiscordRpcManager.connectionStatus.value)

        // When not ready, setActivity does not claim to be showing the song
        DiscordRpcManager.setActivity(
            activity(name = "Sargam", details = "T", state = "A"),
            songId = "unready-song",
            isPlaying = true,
        )
        assertFalse(DiscordRpcManager.isShowingSong("unready-song", isPlaying = true))
    }

    @Test
    fun authorize_whenNotConfigured_reportsNotConfiguredGracefully() {
        DiscordRpcManager.init(context)
        if (DiscordRpcManager.isConfigured()) return

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        var callbackResult: Boolean? = null
        DiscordRpcManager.authorize(activity) { result ->
            callbackResult = result
        }
        // Pump main looper so completion callback runs
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertEquals("discord_error_not_configured", DiscordRpcManager.lastError.value)
        assertEquals(false, callbackResult)
    }
}
