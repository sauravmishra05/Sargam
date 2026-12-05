package com.metrolist.music.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.models.response.PlayerResponse
import com.metrolist.innertube.strategy.ContentHints
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.utils.YTPlayerUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SmartStreamPrefetcherTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `shouldTriggerPrefetch triggers at 75 percent progress or within 25 seconds remaining`() {
        // 75% of 200s = 150s
        assertTrue(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 150_000L,
                nextMediaId = "next_track_1",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = null,
                nowMs = 10_000L,
            )
        )

        // 25s remaining on a very long 600s track (well under 75%)
        assertTrue(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 600_000L,
                positionMs = 576_000L,
                nextMediaId = "next_track_2",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = null,
                nowMs = 10_000L,
            )
        )

        // Short 20s track playing past start is already <= 25s remaining
        assertTrue(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 20_000L,
                positionMs = 1_000L,
                nextMediaId = "next_track_3",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = null,
                nowMs = 10_000L,
            )
        )

        // Too early on normal 200s track (50%, 100s remaining)
        assertFalse(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 100_000L,
                nextMediaId = "next_track_4",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = null,
                nowMs = 10_000L,
            )
        )
    }

    @Test
    fun `shouldTriggerPrefetch skips paused invalid local duplicate and cooldown tracks`() {
        assertFalse(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = false,
                durationMs = 200_000L,
                positionMs = 180_000L,
                nextMediaId = "next_1",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = null,
            )
        )
        assertFalse(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 0L,
                positionMs = 10_000L,
                nextMediaId = "next_1",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = null,
            )
        )
        assertFalse(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 180_000L,
                nextMediaId = "local_audio_42",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = null,
            )
        )
        assertFalse(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 180_000L,
                nextMediaId = "next_1",
                lastPrefetchedMediaId = "next_1",
                inFlightMediaId = null,
                lastFailedAtMs = null,
            )
        )
        assertFalse(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 180_000L,
                nextMediaId = "next_1",
                lastPrefetchedMediaId = null,
                inFlightMediaId = "next_1",
                lastFailedAtMs = null,
            )
        )
        // Within 15s failure cooldown
        assertFalse(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 180_000L,
                nextMediaId = "next_1",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = 10_000L,
                nowMs = 20_000L,
            )
        )
        // Past 15s failure cooldown -> allowed again
        assertTrue(
            SmartStreamPrefetcher.shouldTriggerPrefetch(
                isPlaying = true,
                durationMs = 200_000L,
                positionMs = 180_000L,
                nextMediaId = "next_1",
                lastPrefetchedMediaId = null,
                inFlightMediaId = null,
                lastFailedAtMs = 10_000L,
                nowMs = 25_000L,
            )
        )
    }

    @Test
    fun `parseAudioQuality maps VERY_HIGH and unknown values safely`() {
        assertEquals(AudioQuality.AUTO, SmartStreamPrefetcher.parseAudioQuality(null))
        assertEquals(AudioQuality.HIGH, SmartStreamPrefetcher.parseAudioQuality("VERY_HIGH"))
        assertEquals(AudioQuality.HIGH, SmartStreamPrefetcher.parseAudioQuality("HIGH"))
        assertEquals(AudioQuality.LOW, SmartStreamPrefetcher.parseAudioQuality("LOW"))
        assertEquals(AudioQuality.AUTO, SmartStreamPrefetcher.parseAudioQuality("UNKNOWN_VALUE"))
    }

    @Test
    fun `checkAndPrefetchNextItem resolves and caches next track stream URL`() {
        val cache = StreamUrlCache(currentTimeMillis = { 1_000L })
        val fetchCount = AtomicInteger(0)
        val prefetcher = SmartStreamPrefetcher(
            ioDispatcher = Dispatchers.Unconfined,
            timeProvider = { 1_000L },
            playbackFetcher = { _, mediaId, quality, hints ->
                fetchCount.incrementAndGet()
                assertEquals("track_2", mediaId)
                assertEquals(AudioQuality.HIGH, quality)
                assertEquals(true, hints.isExplicit)
                Result.success(fakePlaybackData("https://cdn.example.com/$mediaId"))
            },
            enabledChecker = { true },
            qualityReader = { AudioQuality.HIGH },
        )

        val player = createStubPlayer(
            durationMs = 200_000L,
            positionMs = 185_000L,
            items = listOf(
                MediaItem.Builder().setMediaId("track_1").build(),
                MediaItem.Builder().setMediaId("track_2").build(),
            ),
        )

        prefetcher.checkAndPrefetchNextItem(
            context = context,
            player = player,
            skipIfCached = { cache[it] != null },
            contentHintsLookup = { ContentHints(isExplicit = true) },
            onBeforeFetch = { cache.generation(it) },
            onPrefetchResolved = { mediaId, data, expectedGen ->
                cache.put(
                    mediaId = mediaId,
                    url = data.streamUrl,
                    requestHeaders = data.streamHeaders,
                    clientName = data.streamClient,
                    expiresInSeconds = data.streamExpiresInSeconds,
                    expectedGeneration = expectedGen,
                )
            },
        )

        assertEquals(1, fetchCount.get())
        val cached = cache["track_2"]
        assertNotNull(cached)
        assertEquals("https://cdn.example.com/track_2", cached?.url)
        assertEquals("ANDROID_VR", cached?.clientName)

        // Subsequent poll for the same next track must not trigger a duplicate network fetch
        prefetcher.checkAndPrefetchNextItem(
            context = context,
            player = player,
            skipIfCached = { cache[it] != null },
        )
        assertEquals(1, fetchCount.get())
    }

    @Test
    fun `invalidation mid-flight prevents stale prefetched URL from entering cache`() {
        val cache = StreamUrlCache(currentTimeMillis = { 1_000L })
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val fetchStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val callbackFinished = CountDownLatch(1)

        try {
            val prefetcher = SmartStreamPrefetcher(
                ioDispatcher = dispatcher,
                timeProvider = { 1_000L },
                playbackFetcher = { _, mediaId, _, _ ->
                    fetchStarted.countDown()
                    allowFinish.await(5, TimeUnit.SECONDS)
                    Result.success(fakePlaybackData("https://cdn.example.com/stale/$mediaId"))
                },
                enabledChecker = { true },
                qualityReader = { AudioQuality.AUTO },
            )

            val player = createStubPlayer(
                durationMs = 200_000L,
                positionMs = 190_000L,
                items = listOf(
                    MediaItem.Builder().setMediaId("track_1").build(),
                    MediaItem.Builder().setMediaId("track_2").build(),
                ),
            )

            prefetcher.checkAndPrefetchNextItem(
                context = context,
                player = player,
                onBeforeFetch = { cache.generation(it) },
                onPrefetchResolved = { mediaId, data, expectedGen ->
                    cache.put(
                        mediaId = mediaId,
                        url = data.streamUrl,
                        requestHeaders = data.streamHeaders,
                        clientName = data.streamClient,
                        expiresInSeconds = data.streamExpiresInSeconds,
                        expectedGeneration = expectedGen,
                    )
                    callbackFinished.countDown()
                },
            )

            assertTrue(fetchStarted.await(5, TimeUnit.SECONDS))
            // Quality change or cache eviction advances generation while fetch is in flight
            cache.invalidate("track_2")
            allowFinish.countDown()
            assertTrue(callbackFinished.await(5, TimeUnit.SECONDS))

            assertNull("Stale prefetched stream must be rejected by generation check", cache["track_2"])
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `disabled preference or cached item skips network fetch`() {
        val fetchCount = AtomicInteger(0)
        val disabledPrefetcher = SmartStreamPrefetcher(
            ioDispatcher = Dispatchers.Unconfined,
            timeProvider = { 1_000L },
            playbackFetcher = { _, mediaId, _, _ ->
                fetchCount.incrementAndGet()
                Result.success(fakePlaybackData("https://cdn.example.com/$mediaId"))
            },
            enabledChecker = { false },
            qualityReader = { AudioQuality.AUTO },
        )

        val player = createStubPlayer(
            durationMs = 120_000L,
            positionMs = 100_000L,
            items = listOf(
                MediaItem.Builder().setMediaId("track_1").build(),
                MediaItem.Builder().setMediaId("track_2").build(),
            ),
        )

        disabledPrefetcher.checkAndPrefetchNextItem(context = context, player = player)
        assertEquals(0, fetchCount.get())

        val cachedSkipPrefetcher = SmartStreamPrefetcher(
            ioDispatcher = Dispatchers.Unconfined,
            timeProvider = { 1_000L },
            playbackFetcher = { _, mediaId, _, _ ->
                fetchCount.incrementAndGet()
                Result.success(fakePlaybackData("https://cdn.example.com/$mediaId"))
            },
            enabledChecker = { true },
            qualityReader = { AudioQuality.AUTO },
        )

        cachedSkipPrefetcher.checkAndPrefetchNextItem(
            context = context,
            player = player,
            skipIfCached = { true },
        )
        assertEquals(0, fetchCount.get())
    }

    @Test
    fun `failure enforces cooldown and invalidate enables immediate retry`() {
        var nowMs = 10_000L
        val attemptCount = AtomicInteger(0)
        val prefetcher = SmartStreamPrefetcher(
            ioDispatcher = Dispatchers.Unconfined,
            timeProvider = { nowMs },
            playbackFetcher = { _, mediaId, _, _ ->
                val count = attemptCount.incrementAndGet()
                if (count == 1) {
                    Result.failure(IllegalStateException("Transient network error"))
                } else {
                    Result.success(fakePlaybackData("https://cdn.example.com/$mediaId"))
                }
            },
            enabledChecker = { true },
            qualityReader = { AudioQuality.AUTO },
        )

        val player = createStubPlayer(
            durationMs = 120_000L,
            positionMs = 110_000L,
            items = listOf(
                MediaItem.Builder().setMediaId("track_1").build(),
                MediaItem.Builder().setMediaId("track_2").build(),
            ),
        )

        // First attempt fails
        prefetcher.checkAndPrefetchNextItem(context = context, player = player)
        assertEquals(1, attemptCount.get())

        // Poll 3 seconds later -> blocked by 15s cooldown
        nowMs += 3_000L
        prefetcher.checkAndPrefetchNextItem(context = context, player = player)
        assertEquals(1, attemptCount.get())

        // Explicit invalidate clears cooldown immediately
        prefetcher.invalidate("track_2")
        prefetcher.checkAndPrefetchNextItem(context = context, player = player)
        assertEquals(2, attemptCount.get())
    }

    private fun fakePlaybackData(url: String): YTPlayerUtils.PlaybackData =
        YTPlayerUtils.PlaybackData(
            audioConfig = PlayerResponse.PlayerConfig.AudioConfig(
                loudnessDb = -4.5,
                perceptualLoudnessDb = -4.5,
            ),
            videoDetails = null,
            playbackTracking = null,
            format = PlayerResponse.StreamingData.Format(
                itag = 251,
                url = url,
                mimeType = "audio/webm; codecs=\"opus\"",
                bitrate = 160_000,
                width = null,
                height = null,
                contentLength = 4_200_000L,
                quality = "tiny",
                fps = null,
                qualityLabel = null,
                averageBitrate = 158_000,
                audioQuality = "AUDIO_QUALITY_MEDIUM",
                approxDurationMs = "200000",
                audioSampleRate = 48_000,
                audioChannels = 2,
                loudnessDb = -4.5,
                lastModified = null,
                signatureCipher = null,
                cipher = null,
                audioTrack = null,
            ),
            streamUrl = url,
            streamExpiresInSeconds = 3_600,
            streamClient = "ANDROID_VR",
            streamHeaders = mapOf("User-Agent" to "test"),
        )

    private fun createStubPlayer(
        durationMs: Long,
        positionMs: Long,
        items: List<MediaItem>,
    ): Player =
        Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "isPlaying" -> true
                "getDuration" -> durationMs
                "getCurrentPosition" -> positionMs
                "getNextMediaItemIndex" -> 1
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[(args!![0] as Int)]
                "getCurrentMediaItemIndex" -> 0
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getShuffleModeEnabled" -> false
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    Integer.TYPE -> C.INDEX_UNSET
                    java.lang.Long.TYPE -> C.TIME_UNSET
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as Player
}
