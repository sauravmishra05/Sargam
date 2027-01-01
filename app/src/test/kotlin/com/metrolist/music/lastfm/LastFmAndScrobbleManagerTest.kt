package com.metrolist.music.lastfm

import com.metrolist.lastfm.LastFM
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.ScrobbleManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class LastFmAndScrobbleManagerTest {

    @Before
    fun setUp() {
        LastFM.initialize(apiKey = "test-api-key", secret = "test-api-secret")
        LastFM.sessionKey = "test-session-key"
    }

    @After
    fun tearDown() {
        LastFM.setHttpClientForTest(null)
        LastFM.sessionKey = null
        LastFM.initialize("", "")
    }

    private fun mockLastFmClient(
        handler: io.ktor.client.engine.mock.MockRequestHandleScope.(io.ktor.client.request.HttpRequestData) -> io.ktor.client.request.HttpResponseData,
    ): HttpClient {
        val engine = MockEngine(handler)
        return HttpClient(engine) {
            install(ContentNegotiation) {
                json(Json { isLenient = true; ignoreUnknownKeys = true })
            }
            defaultRequest { url("https://ws.audioscrobbler.com/2.0/") }
            expectSuccess = false
        }
    }

    private fun sampleMetadata(
        id: String = "song-1",
        title: String = "Test Track",
        artist: String = "Test Artist",
        durationSec: Int = 180,
    ): MediaMetadata = MediaMetadata(
        id = id,
        title = title,
        artists = listOf(MediaMetadata.Artist(id = "art-1", name = artist)),
        duration = durationSec,
    )

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(10)
            }
        }
    }

    @Test
    fun lastFm_getMobileSession_handlesSuccessInvalidCredentialsAndRateLimit() = runBlocking {
        LastFM.setHttpClientForTest(
            mockLastFmClient { request ->
                val bodyStr = when (val body = request.body) {
                    is io.ktor.http.content.OutgoingContent.ByteArrayContent -> body.bytes().decodeToString()
                    is TextContent -> body.text
                    else -> body.toString()
                }
                assertTrue(bodyStr.contains("method=auth.getMobileSession"))
                assertTrue(bodyStr.contains("api_sig="))
                assertEquals(1, Regex("format=json").findAll(bodyStr).count())
                respond(
                    content = """{"session":{"name":"alice","key":"sk_alice","subscriber":0}}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )
        val ok = LastFM.getMobileSession("alice", "pw")
        assertTrue(ok.isSuccess)
        assertEquals("alice", ok.getOrThrow().session.name)
        assertEquals("sk_alice", ok.getOrThrow().session.key)

        LastFM.setHttpClientForTest(
            mockLastFmClient {
                respond(
                    content = """{"error":4,"message":"Invalid authentication token supplied"}""",
                    status = HttpStatusCode.Unauthorized,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )
        val badCreds = LastFM.getMobileSession("alice", "wrong")
        assertTrue(badCreds.isFailure)
        val err4 = badCreds.exceptionOrNull() as LastFM.LastFmException
        assertEquals(4, err4.code)
        assertTrue(err4.isInvalidSession)

        LastFM.setHttpClientForTest(
            mockLastFmClient {
                respond(
                    content = """{"error":29,"message":"Rate limit exceeded"}""",
                    status = HttpStatusCode.TooManyRequests,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )
        val rateLimited = LastFM.getMobileSession("alice", "pw")
        val err29 = rateLimited.exceptionOrNull() as LastFM.LastFmException
        assertTrue(err29.isRateLimited)
        assertTrue(err29.isTransient)
    }

    @Test
    fun lastFm_scrobbleAndNowPlaying_requireInitializedCredentialsAndSession() = runBlocking {
        LastFM.sessionKey = null
        val noSession = LastFM.scrobble("Artist", "Track", 1_700_000_000L)
        assertTrue(noSession.isFailure)
        val sessionEx = noSession.exceptionOrNull() as LastFM.LastFmException
        assertEquals(9, sessionEx.code)
        assertTrue(sessionEx.isInvalidSession)

        LastFM.initialize("", "")
        LastFM.sessionKey = "sk"
        val noApi = LastFM.updateNowPlaying("Artist", "Track")
        assertTrue(noApi.isFailure)
        assertEquals(10, (noApi.exceptionOrNull() as LastFM.LastFmException).code)
    }

    @Test
    fun scrobbleManager_thresholdAndDuplicatePrevention() = runBlocking(Dispatchers.Unconfined) {
        val scrobbles = CopyOnWriteArrayList<ScrobbleManager.PendingScrobble>()
        val nowPlayingCalls = CopyOnWriteArrayList<ScrobbleManager.NowPlayingPayload>()
        val requestedDelays = CopyOnWriteArrayList<Long>()
        var timerGate = CompletableDeferred<Unit>()
        var currentNowMs = 1_700_000_000_000L

        val manager = ScrobbleManager(
            scope = this,
            minSongDuration = 30,
            scrobbleDelayPercent = 0.5f,
            scrobbleDelaySeconds = 180,
            isOnline = { true },
            nowMillisProvider = { currentNowMs },
            delayFn = { millis ->
                requestedDelays.add(millis)
                timerGate.await()
            },
            scrobbleSender = { entry ->
                scrobbles.add(entry)
                Result.success(Unit)
            },
            nowPlayingSender = { payload ->
                nowPlayingCalls.add(payload)
                Result.success(Unit)
            },
        )

        // Track shorter than minSongDuration (25s <= 30s) sends Now Playing but NEVER starts scrobble timer
        val shortTrack = sampleMetadata(id = "short", durationSec = 25)
        manager.onSongStart(shortTrack, duration = 25_000L)
        yield()
        assertEquals(1, nowPlayingCalls.size)
        assertTrue(requestedDelays.isEmpty())
        assertEquals(0, scrobbles.size)

        // Track with TIME_UNSET (Long.MIN_VALUE) falls back to metadata.duration (100s -> 50s delay)
        val validTrack = sampleMetadata(id = "long-1", durationSec = 100)
        manager.onSongStart(validTrack, duration = Long.MIN_VALUE)
        yield()
        assertEquals(2, nowPlayingCalls.size)
        assertEquals(listOf(50_000L), requestedDelays)
        assertEquals(0, scrobbles.size)

        // Complete the threshold delay -> scrobble fires once
        timerGate.complete(Unit)
        waitUntil { scrobbles.size == 1 }
        assertEquals("long-1", validTrack.id)
        assertEquals(1, scrobbles.size)

        // Repeated play/resume of same track must NOT duplicate scrobble
        timerGate = CompletableDeferred()
        manager.onPlayerStateChanged(isPlaying = false, metadata = validTrack)
        manager.onPlayerStateChanged(isPlaying = true, metadata = validTrack)
        yield()
        assertEquals(1, scrobbles.size)
        assertEquals(1, requestedDelays.size)
    }

    @Test
    fun scrobbleManager_offlineEnqueueAndRetryFlush_andInvalidSessionClearing() = runBlocking(Dispatchers.Unconfined) {
        var online = false
        var failWithTransient = false
        var failWithInvalidSession = false
        var invalidSessionCallbacks = 0
        val delivered = CopyOnWriteArrayList<ScrobbleManager.PendingScrobble>()

        val manager = ScrobbleManager(
            scope = this,
            minSongDuration = 30,
            scrobbleDelayPercent = 0.5f,
            scrobbleDelaySeconds = 10,
            isOnline = { online },
            nowMillisProvider = { 1_700_000_000_000L },
            delayFn = { /* complete immediately */ },
            onInvalidSession = { invalidSessionCallbacks++ },
            scrobbleSender = { entry ->
                when {
                    failWithInvalidSession -> Result.failure(LastFM.LastFmException(9, "Invalid session key"))
                    failWithTransient -> Result.failure(IOException("Network unavailable"))
                    else -> {
                        delivered.add(entry)
                        Result.success(Unit)
                    }
                }
            },
            nowPlayingSender = { Result.success(Unit) },
        )

        // Offline: scrobble fires immediately via delayFn and enqueues into pendingQueue
        val track1 = sampleMetadata(id = "offline-1", durationSec = 40)
        manager.onSongStart(track1, 40_000L)
        waitUntil { manager.pendingCount() == 1 }
        assertEquals(0, delivered.size)

        // Reconnect, but first transient failure retains queued scrobble
        online = true
        failWithTransient = true
        manager.flushPendingScrobblesSuspend()
        assertEquals(0, delivered.size)
        assertEquals(1, manager.pendingCount())

        // Subsequent flush succeeds and empties queue
        failWithTransient = false
        manager.flushPendingScrobblesSuspend()
        assertEquals(1, delivered.size)
        assertEquals(0, manager.pendingCount())

        // Invalid session clears LastFM.sessionKey and invokes callback
        LastFM.sessionKey = "stale-session"
        failWithInvalidSession = true
        val track2 = sampleMetadata(id = "invalid-sess-track", durationSec = 40)
        manager.onSongStart(track2, 40_000L)
        waitUntil { LastFM.sessionKey == null }
        assertNull(LastFM.sessionKey)
        assertEquals(1, invalidSessionCallbacks)
    }

    @Test
    fun scrobbleManager_pauseListenHistory_blocksNowPlayingAndScrobble() = runBlocking(Dispatchers.Unconfined) {
        val scrobbles = CopyOnWriteArrayList<ScrobbleManager.PendingScrobble>()
        val nowPlayings = CopyOnWriteArrayList<ScrobbleManager.NowPlayingPayload>()

        val manager = ScrobbleManager(
            scope = this,
            minSongDuration = 10,
            scrobbleDelayPercent = 0.5f,
            scrobbleDelaySeconds = 10,
            isOnline = { true },
            delayFn = { /* complete immediately */ },
            scrobbleSender = {
                scrobbles.add(it)
                Result.success(Unit)
            },
            nowPlayingSender = {
                nowPlayings.add(it)
                Result.success(Unit)
            },
        )

        manager.pauseListenHistory = true
        val track = sampleMetadata(id = "private-track", durationSec = 100)
        manager.onSongStart(track, 100_000L)
        yield()

        assertTrue(nowPlayings.isEmpty())
        assertTrue(scrobbles.isEmpty())
        assertEquals(0, manager.pendingCount())
        assertFalse(LastFM.sessionKey.isNullOrBlank())
    }
}
