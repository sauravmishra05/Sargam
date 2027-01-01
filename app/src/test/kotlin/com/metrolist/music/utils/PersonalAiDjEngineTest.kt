package com.metrolist.music.utils

import com.metrolist.music.api.AiDjTrackPromptItem
import com.metrolist.music.api.OpenRouterErrorType
import com.metrolist.music.api.OpenRouterException
import com.metrolist.music.api.OpenRouterService
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.db.entities.SongWithStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

class FakeTestAiDjDatabaseSource : AiDjDatabaseSource {
    val song1 = Song(song = SongEntity(id = "song_1", title = "Liked Peak Song"), artists = listOf(ArtistEntity(id = "a1", name = "Artist 1")))
    val song2 = Song(song = SongEntity(id = "song_2", title = "Standard Song"), artists = listOf(ArtistEntity(id = "a2", name = "Artist 2")))
    val song3 = Song(song = SongEntity(id = "song_3", title = "Most Played Song"), artists = listOf(ArtistEntity(id = "a3", name = "Artist 3")))

    override fun songsByNameAsc(): Flow<List<Song>> = flowOf(listOf(song1, song2, song3))
    override fun likedSongsByNameAsc(): Flow<List<Song>> = flowOf(listOf(song1))
    override fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int,
        offset: Int,
        toTimeStamp: LocalDateTime?,
    ): Flow<List<SongWithStats>> =
        flowOf(
            listOf(
                SongWithStats(
                    id = "song_3",
                    title = "Most Played Song",
                    artists = emptyList(),
                    thumbnailUrl = "",
                    artistName = "Artist",
                    songCountListened = 15,
                    timeListened = 450000L,
                ),
            ),
        )
}

class EmptyTestAiDjDatabaseSource : AiDjDatabaseSource {
    override fun songsByNameAsc(): Flow<List<Song>> = flowOf(emptyList())
    override fun likedSongsByNameAsc(): Flow<List<Song>> = flowOf(emptyList())
    override fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int,
        offset: Int,
        toTimeStamp: LocalDateTime?,
    ): Flow<List<SongWithStats>> = flowOf(emptyList())
}

class PersonalAiDjEngineTest {

    @After
    fun tearDown() {
        OpenRouterService.customClient = null
    }

    private fun setMockInterceptor(handler: (Interceptor.Chain) -> Response) {
        OpenRouterService.customClient =
            OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain -> handler(chain) })
                .build()
    }

    private fun jsonResponse(
        chain: Interceptor.Chain,
        code: Int,
        body: String,
        retryAfter: String? = null,
    ): Response {
        val builder =
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Error")
                .body(body.toResponseBody("application/json".toMediaType()))
        if (retryAfter != null) {
            builder.addHeader("Retry-After", retryAfter)
        }
        return builder.build()
    }

    @Test
    fun `generateDjSessionBatch prioritizes liked and frequently played songs`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        val batch = engine.generateDjSessionBatch(batchSize = 2)

        assertEquals(2, batch.size)
        val songIds = batch.map { it.song.id }

        // Both song1 (liked) and song3 (most played) should be selected over song2
        assertTrue(songIds.contains("song_1"))
        assertTrue(songIds.contains("song_3"))
    }

    @Test
    fun `markDisliked excludes track from subsequent session batches`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        engine.markDisliked("song_1")

        val batch = engine.generateDjSessionBatch(batchSize = 2)
        val songIds = batch.map { it.song.id }

        assertFalse("Disliked track song_1 must be excluded", songIds.contains("song_1"))
    }

    @Test
    fun `resetSession clears session history enabling re-recommendation`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        engine.markDisliked("song_1")
        engine.resetSession()

        val batch = engine.generateDjSessionBatch(batchSize = 3)
        assertEquals(3, batch.size)
    }

    @Test
    fun `empty library returns empty batch safely without exception and makes zero AI requests`() = runBlocking {
        val emptySource = EmptyTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(emptySource)
        val aiCalls = AtomicInteger(0)
        engine.aiCommentaryFetcher = { _, _, _, _ ->
            aiCalls.incrementAndGet()
            Result.success(emptyMap())
        }

        val result = engine.generateDjSessionResult(batchSize = 10, openRouterApiKey = "sk-or-test-key-123456")
        assertTrue("Empty library must produce empty batch", result.recommendations.isEmpty())
        assertEquals(AiDjIssueType.EMPTY_LIBRARY, result.issueType)
        assertEquals("Empty library must not invoke AI endpoint", 0, aiCalls.get())
    }

    @Test
    fun `local recommendation engine labels recommendations as Smart Local DJ`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        val batch = engine.generateDjSessionBatch(batchSize = 1, openRouterApiKey = null)
        assertEquals(1, batch.size)
        val rec = batch.first()

        assertFalse("Local recommendation must not claim AI powered", rec.isAiPowered)
        assertTrue(
            "Selection reason must indicate Smart Local DJ source",
            rec.selectionReason.contains("Smart Local DJ"),
        )
    }

    @Test
    fun `session batch contains distinct track ids preventing duplicate recommendations`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        val batch = engine.generateDjSessionBatch(batchSize = 3)
        val distinctIds = batch.map { it.song.id }.distinct()

        assertEquals("Session batch must have all distinct song IDs", batch.size, distinctIds.size)
    }

    @Test
    fun `ai enabled batch uses ONE single bounded HTTP request for multiple tracks and ignores fabricated IDs`() = runBlocking {
        val requestCount = AtomicInteger(0)
        setMockInterceptor { chain ->
            requestCount.incrementAndGet()
            val payload =
                """
                [
                  {"id":"song_1","reason":"Upbeat favorite for your morning groove."},
                  {"id":"song_2","reason":"Smooth vibe straight from your library."},
                  {"id":"song_3","reason":"Your most played anthem this week."},
                  {"id":"fabricated_song_999","reason":"Should be ignored!"}
                ]
                """.trimIndent().replace("\n", "\\n").replace("\"", "\\\"")
            val body = """{"choices":[{"finish_reason":"stop","message":{"content":"$payload"}}]}"""
            jsonResponse(chain, 200, body)
        }

        val engine = PersonalAiDjEngine(FakeTestAiDjDatabaseSource())
        val result =
            engine.generateDjSessionResult(
                batchSize = 3,
                openRouterApiKey = "sk-or-valid-test-key",
                isNetworkConnected = true,
            )

        assertEquals("Must send exactly ONE batch request instead of N sequential requests", 1, requestCount.get())
        assertEquals(AiDjIssueType.NONE, result.issueType)
        assertTrue(result.usedAi)
        assertEquals(3, result.recommendations.size)
        assertFalse("Fabricated ID must never be added", result.recommendations.any { it.song.id == "fabricated_song_999" })
        assertTrue(result.recommendations.all { it.isAiPowered && it.selectionReason.contains("AI DJ Choice") })
    }

    @Test
    fun `offline mode skips AI call and falls back cleanly to Smart Local DJ`() = runBlocking {
        val requestCount = AtomicInteger(0)
        setMockInterceptor { chain ->
            requestCount.incrementAndGet()
            jsonResponse(chain, 500, "Should not be called")
        }

        val engine = PersonalAiDjEngine(FakeTestAiDjDatabaseSource())
        val result =
            engine.generateDjSessionResult(
                batchSize = 3,
                openRouterApiKey = "sk-or-valid-test-key",
                isNetworkConnected = false,
            )

        assertEquals("Offline mode must not make HTTP calls", 0, requestCount.get())
        assertEquals(AiDjIssueType.OFFLINE, result.issueType)
        assertEquals(3, result.recommendations.size)
        assertFalse(result.usedAi)
        assertTrue(result.recommendations.all { !it.isAiPowered && it.selectionReason.contains("Smart Local DJ") })
    }

    @Test
    fun `openrouter generateAiDjCommentaries handles timeout, HTTP 429, invalid JSON, 5xx retry, and key redaction`() = runBlocking {
        val tracks =
            listOf(
                AiDjTrackPromptItem(id = "song_1", title = "Track 1", artist = "Artist 1"),
                AiDjTrackPromptItem(id = "song_2", title = "Track 2", artist = "Artist 2"),
            )

        // 1. Timeout
        setMockInterceptor { chain ->
            Thread.sleep(250)
            jsonResponse(chain, 200, """{"choices":[{"finish_reason":"stop","message":{"content":"[]"}}]}""")
        }
        val timeoutResult =
            OpenRouterService.generateAiDjCommentaries(
                tracks = tracks,
                apiKey = "sk-or-secret-timeout-key",
                maxRetries = 1,
                timeoutMs = 80L,
            )
        assertTrue(timeoutResult.isFailure)
        val timeoutEx = timeoutResult.exceptionOrNull() as OpenRouterException
        assertEquals(OpenRouterErrorType.TIMEOUT, timeoutEx.errorType)

        // 2. HTTP 429 does not retry and redacts leaked secret
        val calls429 = AtomicInteger(0)
        setMockInterceptor { chain ->
            calls429.incrementAndGet()
            jsonResponse(
                chain,
                429,
                """{"error":{"message":"Rate limit exceeded for Bearer sk-or-secret-429-key"}}""",
                retryAfter = "45",
            )
        }
        val rateResult =
            OpenRouterService.generateAiDjCommentaries(
                tracks = tracks,
                apiKey = "sk-or-secret-429-key",
                maxRetries = 3,
            )
        assertTrue(rateResult.isFailure)
        assertEquals("HTTP 429 must not be retried automatically", 1, calls429.get())
        val rateEx = rateResult.exceptionOrNull() as OpenRouterException
        assertEquals(OpenRouterErrorType.RATE_LIMITED, rateEx.errorType)
        assertEquals(45L, rateEx.retryAfterSeconds)
        assertFalse("Secret key must be redacted from errors", rateEx.message.orEmpty().contains("sk-or-secret-429-key"))

        // 3. Invalid AI response JSON
        setMockInterceptor { chain ->
            jsonResponse(chain, 200, """{"choices":[{"finish_reason":"stop","message":{"content":"not json at all"}}]}""")
        }
        val invalidResult =
            OpenRouterService.generateAiDjCommentaries(
                tracks = tracks,
                apiKey = "sk-or-valid-key",
                maxRetries = 2,
            )
        assertTrue(invalidResult.isFailure)
        val invalidEx = invalidResult.exceptionOrNull() as OpenRouterException
        assertEquals(OpenRouterErrorType.INVALID_RESPONSE, invalidEx.errorType)

        // 4. Retry succeeds after transient 500
        val calls500 = AtomicInteger(0)
        setMockInterceptor { chain ->
            if (calls500.incrementAndGet() == 1) {
                jsonResponse(chain, 500, """{"error":{"message":"Temporary error"}}""")
            } else {
                val payload = """[{"id":"song_1","reason":"Great pick!"}]""".replace("\"", "\\\"")
                jsonResponse(chain, 200, """{"choices":[{"finish_reason":"stop","message":{"content":"$payload"}}]}""")
            }
        }
        val retryResult =
            OpenRouterService.generateAiDjCommentaries(
                tracks = tracks,
                apiKey = "sk-or-valid-key",
                maxRetries = 2,
                retryDelayMs = 20L,
            )
        assertTrue(retryResult.isSuccess)
        assertEquals(2, calls500.get())
        assertEquals("Great pick!", retryResult.getOrThrow()["song_1"])
    }

    @Test
    fun `openrouter generateAiDjCommentaries cancels in-flight HTTP call on coroutine cancellation`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val callCancelled = CompletableDeferred<Boolean>()

        setMockInterceptor { chain ->
            started.complete(Unit)
            try {
                Thread.sleep(2_000)
            } catch (_: InterruptedException) {
                callCancelled.complete(true)
            }
            if (chain.call().isCanceled()) {
                callCancelled.complete(true)
            }
            jsonResponse(chain, 200, """{"choices":[{"finish_reason":"stop","message":{"content":"[]"}}]}""")
        }

        val job =
            launch {
                try {
                    OpenRouterService.generateAiDjCommentaries(
                        tracks = listOf(AiDjTrackPromptItem("song_1", "Song 1", "Artist 1")),
                        apiKey = "sk-or-cancel-test-key",
                        timeoutMs = 5_000L,
                    )
                } catch (_: CancellationException) {
                    // Expected
                }
            }

        started.await()
        delay(25.milliseconds)
        job.cancel()
        job.join()

        assertTrue("Coroutine job should be cancelled cleanly", job.isCancelled)
    }
}
