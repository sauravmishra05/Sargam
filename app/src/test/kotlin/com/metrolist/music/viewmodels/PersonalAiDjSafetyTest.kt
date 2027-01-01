package com.metrolist.music.viewmodels

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.utils.FakeTestAiDjDatabaseSource
import com.metrolist.music.utils.PersonalAiDjEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PersonalAiDjSafetyTest {

    private fun createTestViewModel(): PersonalAiDjViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dummyDao = Proxy.newProxyInstance(
            DatabaseDao::class.java.classLoader,
            arrayOf(DatabaseDao::class.java),
        ) { _, _, _ -> null } as DatabaseDao

        val engine = PersonalAiDjEngine(FakeTestAiDjDatabaseSource())
        return PersonalAiDjViewModel(context, dummyDao, engine)
    }

    private suspend fun waitUntil(timeoutMs: Long = 3000L, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(25)
                ShadowLooper.idleMainLooper()
            }
        }
    }

    @Test
    fun `isSessionStillActive matches only the captured active session id`() {
        assertTrue(isSessionStillActive(capturedSessionId = 0L, currentSessionId = 0L))
        assertTrue(isSessionStillActive(capturedSessionId = 4L, currentSessionId = 4L))
        assertFalse(isSessionStillActive(capturedSessionId = 4L, currentSessionId = 5L))
        assertFalse(isSessionStillActive(capturedSessionId = 0L, currentSessionId = 1L))
    }

    @Test
    fun `shouldRestartCurrentTrackOnPrevious preserves threshold and missing-previous semantics`() {
        assertTrue(shouldRestartCurrentTrackOnPrevious(currentPositionMs = 3001L, hasPreviousMediaItem = true))
        assertFalse(shouldRestartCurrentTrackOnPrevious(currentPositionMs = 3000L, hasPreviousMediaItem = true))
        assertFalse(shouldRestartCurrentTrackOnPrevious(currentPositionMs = 500L, hasPreviousMediaItem = true))
        assertTrue(shouldRestartCurrentTrackOnPrevious(currentPositionMs = 0L, hasPreviousMediaItem = false))
    }

    @Test
    fun `shouldClearQueueOnDislike rejects empty partial grown and stale-shrunk queues`() {
        assertFalse(shouldClearQueueOnDislike(matchingCount = 0, scannedQueueCount = 0, currentQueueCount = 0))
        assertFalse(shouldClearQueueOnDislike(matchingCount = 1, scannedQueueCount = 0, currentQueueCount = 1))
        assertFalse(shouldClearQueueOnDislike(matchingCount = 1, scannedQueueCount = 1, currentQueueCount = 0))
        assertFalse(shouldClearQueueOnDislike(matchingCount = 1, scannedQueueCount = 2, currentQueueCount = 2))
        // Queue shrunk after scan: 1 matched out of 2 scanned should NOT clear a queue of 1 remaining item
        assertFalse(shouldClearQueueOnDislike(matchingCount = 1, scannedQueueCount = 2, currentQueueCount = 1))
        // Queue grew after scan: 2 matched out of 2 scanned should NOT clear a queue that now has 3 items
        assertFalse(shouldClearQueueOnDislike(matchingCount = 2, scannedQueueCount = 2, currentQueueCount = 3))
        // All items matched and counts are positive and consistent
        assertTrue(shouldClearQueueOnDislike(matchingCount = 2, scannedQueueCount = 2, currentQueueCount = 2))
    }

    @Test
    fun `resolveValidDescendingRemovalIndices deduplicates filters bounds and sorts descending`() {
        assertEquals(
            listOf(4, 2, 0),
            resolveValidDescendingRemovalIndices(listOf(0, 2, 2, -1, 4, 5, 99), currentMediaItemCount = 5),
        )
        assertEquals(
            listOf(1, 0),
            resolveValidDescendingRemovalIndices(listOf(0, 1, 2, 3), currentMediaItemCount = 2),
        )
        assertEquals(
            emptyList<Int>(),
            resolveValidDescendingRemovalIndices(listOf(0, 1), currentMediaItemCount = 0),
        )
        assertEquals(
            emptyList<Int>(),
            resolveValidDescendingRemovalIndices(listOf(0, 1), currentMediaItemCount = -3),
        )
    }

    @Test
    fun `observePlayerConnection null cancels active job and clears references`() {
        val viewModel = createTestViewModel()
        val jobField = PersonalAiDjViewModel::class.java.getDeclaredField("observingJob").apply {
            isAccessible = true
        }
        val connectionField = PersonalAiDjViewModel::class.java.getDeclaredField("observedConnection").apply {
            isAccessible = true
        }

        val activeJob = Job()
        jobField.set(viewModel, activeJob)

        viewModel.observePlayerConnection(null)

        assertTrue("Active observingJob should be cancelled", activeJob.isCancelled)
        assertNull("observingJob reference should be cleared", jobField.get(viewModel))
        assertNull("observedConnection reference should be cleared", connectionField.get(viewModel))

        // Repeated null call remains a safe no-op
        viewModel.observePlayerConnection(null)
        assertNull(jobField.get(viewModel))
        assertNull(connectionField.get(viewModel))
    }

    @Test
    fun `stale nextTrack does not repopulate stopped session`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        viewModel.nextTrack(null)
        viewModel.stopSession(null)
        delay(200)
        ShadowLooper.idleMainLooper()

        val state = viewModel.uiState.value
        assertFalse("Stopped session must remain inactive", state.isSessionActive)
        assertNull("Stopped session must not have current recommendation", state.currentRecommendation)
        assertTrue("Stopped session must keep empty upcoming queue", state.upcomingQueue.isEmpty())
        assertTrue("Stopped session must keep empty history", state.previousHistory.isEmpty())
    }

    @Test
    fun `stale previousTrack does not restore history into stopped session`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        viewModel.nextTrack(null)
        waitUntil { viewModel.uiState.value.previousHistory.isNotEmpty() }

        viewModel.previousTrack(null)
        viewModel.stopSession(null)
        delay(200)
        ShadowLooper.idleMainLooper()

        val state = viewModel.uiState.value
        assertFalse("Stopped session must remain inactive", state.isSessionActive)
        assertNull("Stopped session must not have current recommendation", state.currentRecommendation)
        assertTrue("Stopped session must keep empty upcoming queue", state.upcomingQueue.isEmpty())
        assertTrue("Stopped session must keep empty history", state.previousHistory.isEmpty())
    }

    @Test
    fun `dislikeCurrentTrack safely returns when no current recommendation exists`() {
        val viewModel = createTestViewModel()
        val before = viewModel.uiState.value
        viewModel.dislikeCurrentTrack(null)
        assertEquals(before, viewModel.uiState.value)
    }

    @Test
    fun `markDislikedIfSessionActive prevents stale session from marking song disliked`() {
        val recordedDislikes = mutableListOf<String>()

        val staleMarked =
            markDislikedIfSessionActive(
                capturedSessionId = 1L,
                currentSessionId = 2L,
                songId = "stale-song",
                markDisliked = { recordedDislikes.add(it) },
            )

        assertFalse("Stale session must not mark song as disliked", staleMarked)
        assertTrue("Engine dislike callback must not run for stale session", recordedDislikes.isEmpty())

        val activeMarked =
            markDislikedIfSessionActive(
                capturedSessionId = 2L,
                currentSessionId = 2L,
                songId = "active-song",
                markDisliked = { recordedDislikes.add(it) },
            )

        assertTrue("Active session should mark song as disliked", activeMarked)
        assertEquals(listOf("active-song"), recordedDislikes)
    }

    @Test
    fun `dislikeCurrentTrack marks engine disliked for active session and ignores stopped session`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val activeSongId = viewModel.uiState.value.currentRecommendation!!.song.id
        val dislikedField = PersonalAiDjEngine::class.java.getDeclaredField("sessionDislikedSongIds").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val engineDisliked = dislikedField.get(viewModel.djEngine) as Set<String>

        viewModel.dislikeCurrentTrack(null)
        assertTrue("Active dislike must still record song in engine", activeSongId in engineDisliked)

        val sizeAfterActiveDislike = engineDisliked.size
        viewModel.stopSession(null)
        viewModel.dislikeCurrentTrack(null)
        assertEquals(
            "Stopped session dislike must not add new entries to engine",
            sizeAfterActiveDislike,
            engineDisliked.size,
        )
    }
}
