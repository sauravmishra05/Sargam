/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.cast.CastMediaControlIntent
import com.metrolist.music.cast.CastOptionsProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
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
class CastConnectionHandlerRegressionTest {
    private lateinit var context: Context
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `isSupportedCastStreamUrl accepts only HTTP and HTTPS URLs`() {
        assertTrue(isSupportedCastStreamUrl("https://cdn.example.com/track.m4a"))
        assertTrue(isSupportedCastStreamUrl("http://192.168.1.10:8080/stream"))

        assertFalse(isSupportedCastStreamUrl(null))
        assertFalse(isSupportedCastStreamUrl(""))
        assertFalse(isSupportedCastStreamUrl("content://media/external/audio/media/99"))
        assertFalse(isSupportedCastStreamUrl("file:///storage/emulated/0/Music/song.flac"))
    }

    @Test
    fun `CastOptionsProvider configures default media receiver and notification actions`() {
        val provider = CastOptionsProvider()
        val options = provider.getCastOptions(context)

        assertEquals(
            CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID,
            options.receiverApplicationId,
        )
        assertTrue(options.stopReceiverApplicationWhenEndingSession)
        assertNotNull(options.castMediaOptions)
        assertNull(provider.getAdditionalSessionProviders(context))
    }

    @Test
    fun `CastConnectionHandler safely handles missing Play Services and idempotent release`() {
        val handler = CastConnectionHandler(
            context = context,
            scope = scope,
            musicService = MusicService(),
        )

        assertFalse(handler.isCasting.value)
        assertFalse(handler.isConnecting.value)
        assertFalse(handler.castIsBuffering.value)
        assertFalse(handler.castIsPlaying.value)
        assertNull(handler.connectionError.value)
        assertEquals(1.0f, handler.castVolume.value)

        // Robolectric lacks Google Play Services Cast module; initialize must fail safely without throwing
        assertFalse(handler.initialize())
        assertTrue(handler.getAvailableRoutes().isEmpty())

        // Disconnect and error clear must be safe no-ops when idle
        handler.disconnect()
        handler.clearConnectionError()
        assertFalse(handler.isConnecting.value)
        assertNull(handler.connectionError.value)

        // Repeated release calls must be safe no-ops
        handler.release()
        handler.release()
    }

    @Test
    fun `resolveCastErrorMessage formats generic and coded Cast errors`() {
        assertEquals(
            "Failed to connect to the Cast device.",
            resolveCastErrorMessage(0),
        )
        assertEquals(
            "Failed to connect to the Cast device (error 2401).",
            resolveCastErrorMessage(2401),
        )
    }
}
