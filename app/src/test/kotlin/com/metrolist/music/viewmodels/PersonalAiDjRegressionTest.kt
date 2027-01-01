package com.metrolist.music.viewmodels

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.api.OpenRouterErrorType
import com.metrolist.music.api.OpenRouterException
import com.metrolist.music.api.OpenRouterService
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.utils.AiDjDatabaseSource
import com.metrolist.music.utils.AiDjIssueType
import com.metrolist.music.utils.EmptyTestAiDjDatabaseSource
import com.metrolist.music.utils.FakeTestAiDjDatabaseSource
import com.metrolist.music.utils.PersonalAiDjEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PersonalAiDjRegressionTest {

    @After
    fun tearDown() {
        OpenRouterService.customClient = null
    }

    private fun createDummyDao(): DatabaseDao =
        java.lang.reflect.Proxy.newProxyInstance(
            DatabaseDao::class.java.classLoader,
            arrayOf(DatabaseDao::class.java),
        ) { _, _, _ -> null } as DatabaseDao

    private fun createViewModel(
        source: AiDjDatabaseSource = FakeTestAiDjDatabaseSource(),
        isOnline: () -> Boolean = { true },
        apiKey: String = "sk-or-test-key-12345",
    ): Pair<PersonalAiDjViewModel, PersonalAiDjEngine> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = PersonalAiDjEngine(source)
        val viewModel =
            PersonalAiDjViewModel(
                context = context,
                database = createDummyDao(),
                engine = engine,
                isNetworkConnectedProvider = isOnline,
                openRouterConfigProvider = {
                    OpenRouterConfig(apiKey = apiKey)
                },
            )
        return viewModel to engine
    }

    private suspend fun waitUntil(
        timeoutMs: Long = 3_000,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(25.milliseconds)
                ShadowLooper.idleMainLooper()
            }
        }
    }

    @Test
    fun `successful AI DJ recommendations populate state with single batch call and no duplicates`() = runBlocking {
        val (viewModel, engine) = createViewModel()
        val aiCalls = AtomicInteger(0)

        engine.aiCommentaryFetcher = { tracks, _, _, _ ->
            aiCalls.incrementAndGet()
            Result.success(
                tracks.associate { it.id to "Tailored AI intro for ${it.title}" } +
                    ("hallucinated_id" to "Should be filtered out"),
            )
        }

        viewModel.startOrRegenerateSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        val state = viewModel.uiState.value
        assertEquals("Only 1 batch AI request should be issued", 1, aiCalls.get())
        assertTrue(state.isSessionActive)
        assertFalse(state.isLoading)
        assertTrue(state.isAiPowered)
        assertNull(state.errorMessage)
        assertNull(state.errorType)
        assertFalse(state.isEmptyLibrary)

        val allIds = listOfNotNull(state.currentRecommendation?.song?.id) + state.upcomingQueue.map { it.song.id }
        assertEquals(3, allIds.size)
        assertEquals(allIds.distinct().size, allIds.size)
        assertFalse(allIds.contains("hallucinated_id"))
    }

    @Test
    fun `empty library stops loading safely sets empty state and makes zero AI requests`() = runBlocking {
        val (viewModel, engine) = createViewModel(source = EmptyTestAiDjDatabaseSource())
        val aiCalls = AtomicInteger(0)

        engine.aiCommentaryFetcher = { _, _, _, _ ->
            aiCalls.incrementAndGet()
            Result.success(emptyMap())
        }

        viewModel.startOrRegenerateSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.errorType != null }

        val state = viewModel.uiState.value
        assertEquals(0, aiCalls.get())
        assertFalse(state.isSessionActive)
        assertFalse(state.isLoading)
        assertTrue(state.isEmptyLibrary)
        assertEquals(AiDjIssueType.EMPTY_LIBRARY, state.errorType)
        assertTrue(!state.errorMessage.isNullOrBlank())
        assertNull(state.currentRecommendation)
    }

    @Test
    fun `network unavailable avoids HTTP calls and falls back cleanly with offline error message`() = runBlocking {
        val onlineFlag = AtomicBoolean(false)
        val (viewModel, engine) = createViewModel(isOnline = { onlineFlag.get() })
        val aiCalls = AtomicInteger(0)

        engine.aiCommentaryFetcher = { _, _, _, _ ->
            aiCalls.incrementAndGet()
            Result.success(emptyMap())
        }

        viewModel.startOrRegenerateSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        val state = viewModel.uiState.value
        assertEquals("Offline mode must skip AI HTTP requests", 0, aiCalls.get())
        assertTrue("Local Smart DJ fallback must remain playable offline", state.isSessionActive)
        assertFalse(state.isAiPowered)
        assertEquals(AiDjIssueType.OFFLINE, state.errorType)
        assertTrue(!state.errorMessage.isNullOrBlank())
    }

    @Test
    fun `request timeout clears loading surfaces timeout error and keeps local recommendations playable`() = runBlocking {
        val (viewModel, engine) = createViewModel()
        engine.aiCommentaryFetcher = { _, _, _, _ ->
            Result.failure(
                OpenRouterException(
                    errorType = OpenRouterErrorType.TIMEOUT,
                    message = "AI request timed out",
                ),
            )
        }

        viewModel.startOrRegenerateSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.isSessionActive)
        assertFalse(state.isAiPowered)
        assertEquals(AiDjIssueType.TIMEOUT, state.errorType)
        assertTrue(!state.errorMessage.isNullOrBlank())
    }

    @Test
    fun `HTTP 429 rate limit surfaces meaningful message and triggers cooldown`() = runBlocking {
        val (viewModel, engine) = createViewModel()
        val nowMs = AtomicInteger(1_000)
        engine.timeProvider = { nowMs.get().toLong() }

        val aiCalls = AtomicInteger(0)
        engine.aiCommentaryFetcher = { _, _, _, _ ->
            aiCalls.incrementAndGet()
            Result.failure(
                OpenRouterException(
                    errorType = OpenRouterErrorType.RATE_LIMITED,
                    httpCode = 429,
                    retryAfterSeconds = 60L,
                    message = "Rate limit exceeded",
                ),
            )
        }

        viewModel.startOrRegenerateSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        val state = viewModel.uiState.value
        assertEquals(1, aiCalls.get())
        assertEquals(AiDjIssueType.RATE_LIMITED, state.errorType)
        assertTrue(state.errorMessage.orEmpty().contains("429") || state.errorMessage.orEmpty().contains("rate", ignoreCase = true))
        assertFalse(state.errorMessage.orEmpty().contains("sk-or-test-key"))

        // Non-forced background batch during cooldown skips hitting the rate-limited endpoint again
        val secondResult =
            engine.generateDjSessionResult(
                batchSize = 2,
                openRouterApiKey = "sk-or-test-key-12345",
                forceAiRetry = false,
            )
        assertEquals("Cooldown must avoid repeated 429 requests", 1, aiCalls.get())
        assertEquals(AiDjIssueType.RATE_LIMITED, secondResult.issueType)
    }

    @Test
    fun `invalid AI response falls back safely without fabricated songs and reports invalid response error`() = runBlocking {
        val (viewModel, engine) = createViewModel()
        engine.aiCommentaryFetcher = { _, _, _, _ ->
            Result.failure(
                OpenRouterException(
                    errorType = OpenRouterErrorType.INVALID_RESPONSE,
                    message = "Malformed JSON",
                ),
            )
        }

        viewModel.startOrRegenerateSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.isSessionActive)
        assertFalse(state.isAiPowered)
        assertEquals(AiDjIssueType.INVALID_AI_RESPONSE, state.errorType)
        assertTrue(!state.errorMessage.isNullOrBlank())
    }

    @Test
    fun `cancellation on user cancel and screen exit stops loading and discards pending work`() = runBlocking {
        val deferredSongs = CompletableDeferred<List<Song>>()
        val (viewModel, _) = createViewModel(source = DeferredTestAiDjDatabaseSource(deferredSongs))

        // 1. User cancels while loading
        viewModel.startOrRegenerateSession(null)
        waitUntil { viewModel.uiState.value.isLoading }

        viewModel.cancelOngoingOperations()
        assertFalse("Loading must stop immediately on cancel", viewModel.uiState.value.isLoading)
        assertFalse("Session must not become active when cancelled before ready", viewModel.uiState.value.isSessionActive)

        // Complete late after cancel -> must be ignored
        deferredSongs.complete(listOf(Song(song = SongEntity(id = "late_song", title = "Late Song"), artists = emptyList())))
        delay(100.milliseconds)
        ShadowLooper.idleMainLooper()
        assertFalse(viewModel.uiState.value.isSessionActive)
        assertNull(viewModel.uiState.value.currentRecommendation)

        // 2. Screen exit cancels in-flight request
        val deferredOnExit = CompletableDeferred<List<Song>>()
        val (exitViewModel, _) = createViewModel(source = DeferredTestAiDjDatabaseSource(deferredOnExit))
        exitViewModel.startOrRegenerateSession(null)
        waitUntil { exitViewModel.uiState.value.isLoading }

        exitViewModel.onScreenExit()
        assertFalse("onScreenExit must cancel ongoing loading", exitViewModel.uiState.value.isLoading)

        deferredOnExit.complete(listOf(Song(song = SongEntity(id = "exit_late", title = "Exit Late"), artists = emptyList())))
        delay(100.milliseconds)
        ShadowLooper.idleMainLooper()
        assertFalse(exitViewModel.uiState.value.isSessionActive)
    }

    @Test
    fun `duplicate request prevention ignores rapid repeated start and retry calls while loading`() = runBlocking {
        val deferredSongs = CompletableDeferred<List<Song>>()
        val (viewModel, engine) = createViewModel(source = DeferredTestAiDjDatabaseSource(deferredSongs))
        val aiCalls = AtomicInteger(0)

        engine.aiCommentaryFetcher = { tracks, _, _, _ ->
            aiCalls.incrementAndGet()
            Result.success(tracks.associate { it.id to "Unique AI pick" })
        }

        // Trigger initial start, then spam duplicate startOrRegenerateSession, retry, and nextTrack while loading
        viewModel.startOrRegenerateSession(null)
        waitUntil { viewModel.uiState.value.isLoading }

        viewModel.startOrRegenerateSession(null)
        viewModel.startOrRegenerateSession(null)
        viewModel.retry(null)
        viewModel.nextTrack(null)

        deferredSongs.complete(FakeTestAiDjDatabaseSource().let { listOf(it.song1, it.song2, it.song3) })
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        assertEquals("Only ONE generation & AI call must execute despite duplicate triggers", 1, aiCalls.get())
    }

    @Test
    fun `stale response prevention discards slower earlier request when newer session succeeds`() = runBlocking {
        val gateA = CompletableDeferred<Unit>()
        val delegating = DelegatingAiDjDatabaseSource(FakeTestAiDjDatabaseSource())
        val (viewModel, engine) = createViewModel(source = delegating)

        val requestIndex = AtomicInteger(0)
        engine.aiCommentaryFetcher = { tracks, _, _, _ ->
            val idx = requestIndex.incrementAndGet()
            if (idx == 1) {
                gateA.await()
                Result.success(tracks.associate { it.id to "Stale Response A" })
            } else {
                Result.success(tracks.associate { it.id to "Fresh Response B" })
            }
        }

        // Start Session A (pauses inside AI call on gateA)
        viewModel.startDjSession(null)
        delay(80.milliseconds)

        // Start Session B (supersedes Session A and finishes first)
        viewModel.startDjSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        val freshReason = viewModel.uiState.value.currentRecommendation?.selectionReason.orEmpty()
        assertTrue("Expected Fresh Response B, got: $freshReason", freshReason.contains("Fresh Response B"))

        // Release Session A late -> must not overwrite Session B
        gateA.complete(Unit)
        delay(120.milliseconds)
        ShadowLooper.idleMainLooper()

        val afterLateReason = viewModel.uiState.value.currentRecommendation?.selectionReason.orEmpty()
        assertTrue("Stale response A must never overwrite Session B", afterLateReason.contains("Fresh Response B"))
    }

    @Test
    fun `retry recovers from earlier failure clears error state and enables AI recommendations`() = runBlocking {
        val (viewModel, engine) = createViewModel()
        val attempt = AtomicInteger(0)

        engine.aiCommentaryFetcher = { tracks, _, _, _ ->
            if (attempt.incrementAndGet() == 1) {
                Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.RATE_LIMITED,
                        httpCode = 429,
                        retryAfterSeconds = 60L,
                        message = "Rate limit exceeded",
                    ),
                )
            } else {
                Result.success(tracks.associate { it.id to "Recovered AI mix note" })
            }
        }

        viewModel.startOrRegenerateSession(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isSessionActive }

        assertEquals(AiDjIssueType.RATE_LIMITED, viewModel.uiState.value.errorType)
        assertFalse(viewModel.uiState.value.isAiPowered)

        // User taps Retry -> bypasses cooldown and succeeds
        viewModel.retry(null)
        waitUntil { !viewModel.uiState.value.isLoading && viewModel.uiState.value.isAiPowered }

        val retriedState = viewModel.uiState.value
        assertEquals(2, attempt.get())
        assertTrue(retriedState.isAiPowered)
        assertNull("Error message must clear after successful retry", retriedState.errorMessage)
        assertNull("Error type must clear after successful retry", retriedState.errorType)
    }
}
