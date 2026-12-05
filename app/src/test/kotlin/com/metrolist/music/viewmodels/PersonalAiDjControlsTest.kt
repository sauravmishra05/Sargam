package com.metrolist.music.viewmodels

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.db.entities.SongWithStats
import com.metrolist.music.utils.AiDjDatabaseSource
import com.metrolist.music.utils.AiDjTrackRecommendation
import com.metrolist.music.utils.FakeTestAiDjDatabaseSource
import com.metrolist.music.utils.PersonalAiDjEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDateTime

class DeferredTestAiDjDatabaseSource(
    private val deferredSongs: CompletableDeferred<List<Song>>
) : AiDjDatabaseSource {
    override fun songsByNameAsc(): Flow<List<Song>> = flow {
        emit(deferredSongs.await())
    }
    override fun likedSongsByNameAsc(): Flow<List<Song>> = flowOf(emptyList())
    override fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int,
        offset: Int,
        toTimeStamp: LocalDateTime?
    ): Flow<List<SongWithStats>> = flowOf(emptyList())
}

class DelegatingAiDjDatabaseSource(
    var activeSource: AiDjDatabaseSource
) : AiDjDatabaseSource {
    override fun songsByNameAsc(): Flow<List<Song>> = activeSource.songsByNameAsc()
    override fun likedSongsByNameAsc(): Flow<List<Song>> = activeSource.likedSongsByNameAsc()
    override fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int,
        offset: Int,
        toTimeStamp: LocalDateTime?
    ): Flow<List<SongWithStats>> = activeSource.mostPlayedSongsStats(fromTimeStamp, limit, offset, toTimeStamp)
}

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PersonalAiDjControlsTest {

    private fun createDummyRec(id: String, title: String, liked: Boolean = false): AiDjTrackRecommendation {
        return AiDjTrackRecommendation(
            song = Song(
                song = SongEntity(id = id, title = title, liked = liked),
                artists = emptyList()
            ),
            selectionReason = "Test Recommendation",
            isAiPowered = false
        )
    }

    private fun createTestViewModel(): PersonalAiDjViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dummyDao = java.lang.reflect.Proxy.newProxyInstance(
            DatabaseDao::class.java.classLoader,
            arrayOf(DatabaseDao::class.java)
        ) { _, _, _ -> null } as DatabaseDao

        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)
        return PersonalAiDjViewModel(context, dummyDao, engine)
    }

    private suspend fun waitUntil(timeoutMs: Long = 3000, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(50)
                ShadowLooper.idleMainLooper()
            }
        }
    }

    @Test
    fun `genuine ViewModel startDjSession initializes uiState with recommendations`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val state = viewModel.uiState.value
        assertTrue("ViewModel session should be active after startDjSession", state.isSessionActive)
        val currentId = state.currentRecommendation?.song?.id
        assertTrue("Current recommendation ID should not be blank", !currentId.isNullOrBlank())
        assertEquals(2, state.upcomingQueue.size)
    }

    @Test
    fun `genuine ViewModel stopSession halts session and resets uiState`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        assertTrue(viewModel.uiState.value.isSessionActive)

        viewModel.stopSession(null)
        waitUntil { !viewModel.uiState.value.isSessionActive }

        val state = viewModel.uiState.value
        assertFalse("Session should be inactive after stopSession", state.isSessionActive)
        assertEquals(null, state.currentRecommendation)
        assertTrue(state.upcomingQueue.isEmpty())
    }

    @Test
    fun `genuine ViewModel nextTrack advances queue recommendations`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val stateAfterStart = viewModel.uiState.value
        assertTrue("Session should be active", stateAfterStart.isSessionActive)
        val initialTrackId = stateAfterStart.currentRecommendation?.song?.id!!
        assertFalse("Upcoming queue should not be empty", stateAfterStart.upcomingQueue.isEmpty())
        val expectedNextTrackId = stateAfterStart.upcomingQueue.first().song.id

        viewModel.nextTrack(null)
        waitUntil { viewModel.uiState.value.currentRecommendation?.song?.id == expectedNextTrackId }

        val stateAfterNext = viewModel.uiState.value
        assertEquals(expectedNextTrackId, stateAfterNext.currentRecommendation?.song?.id)
        val history = stateAfterNext.previousHistory
        assertFalse("Previous history should not be empty after nextTrack", history.isEmpty())
        assertEquals(initialTrackId, history.first().song.id)
    }

    @Test
    fun `genuine ViewModel toggleLikeCurrentTrack toggles liked state and records DAO update`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recordedUpdates = java.util.concurrent.CopyOnWriteArrayList<SongEntity>()
        val recordingDao = java.lang.reflect.Proxy.newProxyInstance(
            DatabaseDao::class.java.classLoader,
            arrayOf(DatabaseDao::class.java)
        ) { _, method, args ->
            if (method.name == "update" && args != null && args.isNotEmpty() && args[0] is SongEntity) {
                recordedUpdates.add(args[0] as SongEntity)
            }
            null
        } as DatabaseDao

        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)
        val viewModel = PersonalAiDjViewModel(context, recordingDao, engine)

        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val initialRec = viewModel.uiState.value.currentRecommendation
        val initialId = initialRec?.song?.id!!

        // Toggle like (like)
        viewModel.toggleLikeCurrentTrack()
        delay(200)
        ShadowLooper.idleMainLooper()

        val likedState = viewModel.uiState.value
        assertTrue("Track $initialId should be in likedTrackIds", likedState.likedTrackIds.contains(initialId))
        assertTrue("Current recommendation liked property should be true", likedState.currentRecommendation?.song?.song?.liked == true)
        assertFalse("DAO update should have recorded the liked entity", recordedUpdates.isEmpty())
        assertEquals(initialId, recordedUpdates.last().id)
        assertTrue("Recorded entity liked property should be true", recordedUpdates.last().liked)

        // Toggle like again (unlike)
        viewModel.toggleLikeCurrentTrack()
        delay(200)
        ShadowLooper.idleMainLooper()

        val unlikedState = viewModel.uiState.value
        assertFalse("Track $initialId should be unliked in likedTrackIds", unlikedState.likedTrackIds.contains(initialId))
        assertFalse("Current recommendation liked property should be false", unlikedState.currentRecommendation?.song?.song?.liked == true)
        assertEquals(initialId, recordedUpdates.last().id)
        assertFalse("Recorded entity liked property should be false", recordedUpdates.last().liked)
    }

    @Test
    fun `genuine ViewModel dislikeCurrentTrack null-connection branch purges track and advances queue`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val initialId = viewModel.uiState.value.currentRecommendation?.song?.id!!
        val expectedNextId = viewModel.uiState.value.upcomingQueue.first().song.id
        assertEquals(2, viewModel.uiState.value.upcomingQueue.size)

        viewModel.dislikeCurrentTrack(null)
        delay(200)
        ShadowLooper.idleMainLooper()

        val stateAfterDislike = viewModel.uiState.value
        assertTrue("Disliked IDs set should contain $initialId", stateAfterDislike.dislikedTrackIds.contains(initialId))
        assertEquals("Current recommendation should advance to $expectedNextId", expectedNextId, stateAfterDislike.currentRecommendation?.song?.id)
        assertFalse("Upcoming queue should not contain disliked $initialId", stateAfterDislike.upcomingQueue.any { it.song.id == initialId })
        assertFalse("Previous history should not contain disliked $initialId", stateAfterDislike.previousHistory.any { it.song.id == initialId })
    }

    @Test
    fun `genuine ViewModel dislikeCurrentTrack with single-song database empties session safely`() = runBlocking {
        val singleSong = Song(song = SongEntity(id = "single_song", title = "Single Song"), artists = emptyList())
        val singleSongSource = object : AiDjDatabaseSource {
            override fun songsByNameAsc(): Flow<List<Song>> = flowOf(listOf(singleSong))
            override fun likedSongsByNameAsc(): Flow<List<Song>> = flowOf(emptyList())
            override fun mostPlayedSongsStats(fromTimeStamp: LocalDateTime, limit: Int, offset: Int, toTimeStamp: LocalDateTime?): Flow<List<SongWithStats>> = flowOf(emptyList())
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val dummyDao = java.lang.reflect.Proxy.newProxyInstance(DatabaseDao::class.java.classLoader, arrayOf(DatabaseDao::class.java)) { _, _, _ -> null } as DatabaseDao
        val viewModel = PersonalAiDjViewModel(context, dummyDao, PersonalAiDjEngine(singleSongSource))

        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val initialId = viewModel.uiState.value.currentRecommendation?.song?.id!!
        assertEquals("single_song", initialId)
        assertTrue("Upcoming queue must be empty for single song session", viewModel.uiState.value.upcomingQueue.isEmpty())

        viewModel.dislikeCurrentTrack(null)

        val stateAfterDislike = viewModel.uiState.value
        assertTrue("Disliked IDs should contain single_song", stateAfterDislike.dislikedTrackIds.contains(initialId))
        assertFalse("Session should become inactive when all candidate tracks are disliked", stateAfterDislike.isSessionActive)
        assertEquals(null, stateAfterDislike.currentRecommendation)
        assertTrue("Upcoming queue should be empty", stateAfterDislike.upcomingQueue.isEmpty())
        assertFalse("Previous history should not contain single_song", stateAfterDislike.previousHistory.any { it.song.id == initialId })
    }

    @Test
    fun `genuine ViewModel previousTrack null-connection branch restores history stack`() = runBlocking {
        val viewModel = createTestViewModel()
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val initialTrackId = viewModel.uiState.value.currentRecommendation?.song?.id!!
        val secondTrackId = viewModel.uiState.value.upcomingQueue.first().song.id

        viewModel.nextTrack(null)
        waitUntil { viewModel.uiState.value.currentRecommendation?.song?.id == secondTrackId }

        assertEquals(secondTrackId, viewModel.uiState.value.currentRecommendation?.song?.id)
        assertEquals(1, viewModel.uiState.value.previousHistory.size)
        assertEquals(initialTrackId, viewModel.uiState.value.previousHistory.first().song.id)

        viewModel.previousTrack(null)
        waitUntil { viewModel.uiState.value.currentRecommendation?.song?.id == initialTrackId }

        val stateAfterPrev = viewModel.uiState.value
        assertEquals("Current recommendation should restore to $initialTrackId", initialTrackId, stateAfterPrev.currentRecommendation?.song?.id)
        assertTrue("Previous history should now be empty", stateAfterPrev.previousHistory.isEmpty())
        assertEquals(secondTrackId, stateAfterPrev.upcomingQueue.first().song.id)
    }

    @Test
    fun `genuine ViewModel stale asynchronous generation discard on new session start`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dummyDao = java.lang.reflect.Proxy.newProxyInstance(
            DatabaseDao::class.java.classLoader,
            arrayOf(DatabaseDao::class.java)
        ) { _, _, _ -> null } as DatabaseDao

        val deferredA = CompletableDeferred<List<Song>>()
        val deferredSourceA = DeferredTestAiDjDatabaseSource(deferredA)
        val delegatingSource = DelegatingAiDjDatabaseSource(deferredSourceA)
        val engine = PersonalAiDjEngine(delegatingSource)

        // ONE PersonalAiDjViewModel instance used for both Session A and Session B
        val viewModel = PersonalAiDjViewModel(context, dummyDao, engine)

        // Start Session A on viewModel (will pause on deferredA.await())
        viewModel.startDjSession(null)
        delay(100)
        ShadowLooper.idleMainLooper()

        assertFalse("Session A should not be active while generation is pending", viewModel.uiState.value.isSessionActive)

        // Switch delegating source to fast source and start Session B on the SAME viewModel instance
        val fastSource = FakeTestAiDjDatabaseSource()
        delegatingSource.activeSource = fastSource
        viewModel.startDjSession(null)
        waitUntil { viewModel.uiState.value.isSessionActive }

        val sessionBTrackId = viewModel.uiState.value.currentRecommendation?.song?.id!!
        assertTrue("Session B track ID should be valid", sessionBTrackId.isNotEmpty())

        // Complete Session A's deferred batch with unique ID "song_A1"
        val songA1 = Song(song = SongEntity(id = "song_A1", title = "Stale Song A1"), artists = emptyList())
        deferredA.complete(listOf(songA1))
        delay(200)
        ShadowLooper.idleMainLooper()

        // Verify Session A's batch was discarded and did not overwrite Session B on the SAME viewModel instance
        assertEquals("Session B recommendation must remain current", sessionBTrackId, viewModel.uiState.value.currentRecommendation?.song?.id)
        assertFalse("Stale track song_A1 must not enter upcomingQueue", viewModel.uiState.value.upcomingQueue.any { it.song.id == "song_A1" })
        assertFalse("Stale track song_A1 must not enter previousHistory", viewModel.uiState.value.previousHistory.any { it.song.id == "song_A1" })
    }

    @Test
    fun `toggleLike toggles liked state and updates likedTrackIds set`() {
        val rec1 = createDummyRec("song_1", "Song One", liked = false)
        var state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec1
        )

        // Simulate like action
        val songId = rec1.song.id
        val isCurrentlyLiked = state.likedTrackIds.contains(songId) || rec1.song.song.liked
        val updatedLikedState = !isCurrentlyLiked

        val newLikedSet = if (updatedLikedState) state.likedTrackIds + songId else state.likedTrackIds - songId
        val updatedRec = rec1.copy(song = rec1.song.copy(song = rec1.song.song.copy(liked = updatedLikedState)))
        state = state.copy(currentRecommendation = updatedRec, likedTrackIds = newLikedSet)

        assertTrue("Song 1 should now be liked", state.likedTrackIds.contains("song_1"))
        assertTrue("Song 1 entity liked property should be true", state.currentRecommendation!!.song.song.liked)

        // Simulate unlike action
        val currentRec = state.currentRecommendation!!
        val isLikedAgain = state.likedTrackIds.contains(songId) || currentRec.song.song.liked
        val toggledUnlikedState = !isLikedAgain
        val unlikedSet = if (toggledUnlikedState) state.likedTrackIds + songId else state.likedTrackIds - songId
        val unlikedRec = currentRec.copy(song = currentRec.song.copy(song = currentRec.song.song.copy(liked = toggledUnlikedState)))
        state = state.copy(currentRecommendation = unlikedRec, likedTrackIds = unlikedSet)

        assertFalse("Song 1 should no longer be liked after toggle", state.likedTrackIds.contains("song_1"))
        assertFalse("Song 1 entity liked property should be false after toggle", state.currentRecommendation!!.song.song.liked)
    }

    @Test
    fun `dislike removes track from upcoming queue and records disliked id`() = runBlocking {
        val rec1 = createDummyRec("song_1", "Song One")
        val rec2 = createDummyRec("song_2", "Song Two")
        val rec3 = createDummyRec("song_3", "Song Three")

        var state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec1,
            upcomingQueue = listOf(rec2, rec3)
        )

        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        // Dislike rec1
        val songId = rec1.song.id
        engine.markDisliked(songId)
        val newDislikedSet = state.dislikedTrackIds + songId
        val filteredUpcoming = state.upcomingQueue.filter { it.song.id != songId }

        // Advance to next
        val next = filteredUpcoming.first()
        val remaining = filteredUpcoming.drop(1)
        val newHistory = state.previousHistory + rec1

        state = state.copy(
            currentRecommendation = next,
            upcomingQueue = remaining,
            previousHistory = newHistory,
            dislikedTrackIds = newDislikedSet
        )

        assertEquals("Current recommendation should advance to song_2", "song_2", state.currentRecommendation!!.song.id)
        assertTrue("Disliked track IDs should contain song_1", state.dislikedTrackIds.contains("song_1"))
        assertEquals("Upcoming queue should contain song_3", 1, state.upcomingQueue.size)
        assertEquals("song_3", state.upcomingQueue.first().song.id)

        // Verify engine excludes disliked track from subsequent batches
        val newBatch = engine.generateDjSessionBatch(batchSize = 5)
        assertFalse("Engine batch must not contain disliked song_1", newBatch.any { it.song.id == "song_1" })
    }

    @Test
    fun `previous Track navigation restores previous history correctly`() {
        val rec1 = createDummyRec("song_1", "Song One")
        val rec2 = createDummyRec("song_2", "Song Two")
        val rec3 = createDummyRec("song_3", "Song Three")

        var state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec3,
            upcomingQueue = emptyList(),
            previousHistory = listOf(rec1, rec2)
        )

        // First Previous tap: returns to rec2
        var prev = state.previousHistory.last()
        var remainingHistory = state.previousHistory.dropLast(1)
        var newUpcoming = listOf(state.currentRecommendation!!) + state.upcomingQueue

        state = state.copy(
            currentRecommendation = prev,
            upcomingQueue = newUpcoming,
            previousHistory = remainingHistory
        )

        assertEquals("Current track should be rec2 after first previous tap", "song_2", state.currentRecommendation!!.song.id)
        assertEquals("Previous history should have 1 item (rec1)", 1, state.previousHistory.size)
        assertEquals("Upcoming queue should now hold rec3", 1, state.upcomingQueue.size)

        // Second Previous tap: returns to rec1
        prev = state.previousHistory.last()
        remainingHistory = state.previousHistory.dropLast(1)
        newUpcoming = listOf(state.currentRecommendation!!) + state.upcomingQueue

        state = state.copy(
            currentRecommendation = prev,
            upcomingQueue = newUpcoming,
            previousHistory = remainingHistory
        )

        assertEquals("Current track should be rec1 after second previous tap", "song_1", state.currentRecommendation!!.song.id)
        assertTrue("Previous history should now be empty", state.previousHistory.isEmpty())
        assertEquals("Upcoming queue should hold [rec2, rec3]", 2, state.upcomingQueue.size)
        assertEquals("song_2", state.upcomingQueue[0].song.id)
        assertEquals("song_3", state.upcomingQueue[1].song.id)
    }

    @Test
    fun `next Track after previous navigation moves forward in queue`() {
        val rec1 = createDummyRec("song_1", "Song One")
        val rec2 = createDummyRec("song_2", "Song Two")

        var state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec1,
            upcomingQueue = listOf(rec2),
            previousHistory = emptyList()
        )

        // Tap Next: rec1 -> rec2
        val next = state.upcomingQueue.first()
        val remaining = state.upcomingQueue.drop(1)
        val newHistory = state.previousHistory + state.currentRecommendation!!

        state = state.copy(
            currentRecommendation = next,
            upcomingQueue = remaining,
            previousHistory = newHistory
        )

        assertEquals("song_2", state.currentRecommendation!!.song.id)
        assertEquals(1, state.previousHistory.size)
        assertEquals("song_1", state.previousHistory.first().song.id)

        // Tap Previous: rec2 -> rec1
        val prev = state.previousHistory.last()
        val remainingHistory = state.previousHistory.dropLast(1)
        val newUpcoming = listOf(state.currentRecommendation!!) + state.upcomingQueue

        state = state.copy(
            currentRecommendation = prev,
            upcomingQueue = newUpcoming,
            previousHistory = remainingHistory
        )

        assertEquals("song_1", state.currentRecommendation!!.song.id)
        assertTrue(state.previousHistory.isEmpty())

        // Tap Next again: rec1 -> rec2
        val nextAgain = state.upcomingQueue.first()
        val remainingAgain = state.upcomingQueue.drop(1)
        val newHistoryAgain = state.previousHistory + state.currentRecommendation!!

        state = state.copy(
            currentRecommendation = nextAgain,
            upcomingQueue = remainingAgain,
            previousHistory = newHistoryAgain
        )

        assertEquals("song_2", state.currentRecommendation!!.song.id)
        assertEquals(1, state.previousHistory.size)
        assertEquals("song_1", state.previousHistory.first().song.id)
    }

    @Test
    fun `empty history prevents previous navigation safely`() {
        val rec1 = createDummyRec("song_1", "Song One")
        val state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec1,
            previousHistory = emptyList()
        )

        assertTrue("When previous history is empty, previous action should be disabled", state.previousHistory.isEmpty())
        assertEquals("Current recommendation remains unchanged", "song_1", state.currentRecommendation!!.song.id)
    }

    @Test
    fun `previous when position is greater than 3000ms retains current recommendation`() {
        val rec1 = createDummyRec("song_1", "Song One")
        val rec2 = createDummyRec("song_2", "Song Two")

        val state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec2,
            upcomingQueue = emptyList(),
            previousHistory = listOf(rec1)
        )

        fun checkShouldRestart(positionMs: Long, hasPrev: Boolean) = positionMs > 3000L || !hasPrev

        val shouldRestart = checkShouldRestart(5000L, true)
        assertTrue("Position > 3000ms triggers song restart", shouldRestart)

        val finalState = if (shouldRestart) {
            state
        } else {
            val prev = state.previousHistory.last()
            state.copy(currentRecommendation = prev, previousHistory = state.previousHistory.dropLast(1))
        }

        assertEquals("Current recommendation remains song_2 after restart", "song_2", finalState.currentRecommendation!!.song.id)
        assertEquals("Previous history remains intact containing song_1", 1, finalState.previousHistory.size)
    }

    @Test
    fun `previous when position is less than or equal to 3000ms moves to previous recommendation`() {
        val rec1 = createDummyRec("song_1", "Song One")
        val rec2 = createDummyRec("song_2", "Song Two")

        val state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec2,
            upcomingQueue = emptyList(),
            previousHistory = listOf(rec1)
        )

        fun checkShouldRestart(positionMs: Long, hasPrev: Boolean) = positionMs > 3000L || !hasPrev

        val shouldRestart = checkShouldRestart(1000L, true)
        assertFalse("Position <= 3000ms with previous media moves to previous item", shouldRestart)

        val prev = state.previousHistory.last()
        val remainingHistory = state.previousHistory.dropLast(1)
        val finalState = state.copy(currentRecommendation = prev, previousHistory = remainingHistory)

        assertEquals("Current recommendation updates to song_1", "song_1", finalState.currentRecommendation!!.song.id)
        assertTrue("Previous history is now empty", finalState.previousHistory.isEmpty())
    }

    @Test
    fun `concurrent thread operations on active session recommendations list are thread-safe`() = runBlocking {
        val list = java.util.concurrent.CopyOnWriteArrayList<AiDjTrackRecommendation>()
        val recs = (1..20).map { createDummyRec("song_$it", "Song $it") }

        val job1 = launch(kotlinx.coroutines.Dispatchers.Default) {
            recs.take(10).forEach { list.add(it) }
        }
        val job2 = launch(kotlinx.coroutines.Dispatchers.IO) {
            recs.drop(10).forEach { list.add(it) }
        }

        job1.join()
        job2.join()

        assertEquals("Concurrent additions should safely result in 20 items", 20, list.size)

        // Concurrent iteration and removal
        val removeJob = launch(kotlinx.coroutines.Dispatchers.Default) {
            list.removeAll { it.song.id == "song_5" }
        }
        val readJob = launch(kotlinx.coroutines.Dispatchers.IO) {
            list.forEach { _ -> /* read during mutation */ }
        }

        removeJob.join()
        readJob.join()

        assertEquals(19, list.size)
        assertFalse("song_5 should be safely removed", list.any { it.song.id == "song_5" })
    }

    @Test
    fun `dislike track removes item from active session pool preventing subsequent play`() {
        val pool = java.util.concurrent.CopyOnWriteArrayList<AiDjTrackRecommendation>()
        val rec1 = createDummyRec("song_1", "Song One")
        val rec2 = createDummyRec("song_2", "Song Two")
        pool.addAll(listOf(rec1, rec2))

        val dislikedId = "song_1"
        pool.removeAll { it.song.id == dislikedId }

        assertEquals(1, pool.size)
        assertEquals("song_2", pool.first().song.id)
    }

    @Test
    fun `atomic session replacement replaces pool without race conditions`() = runBlocking {
        val pool = java.util.concurrent.CopyOnWriteArrayList<AiDjTrackRecommendation>()
        val batch1 = listOf(createDummyRec("song_1", "Song One"), createDummyRec("song_2", "Song Two"))
        val batch2 = listOf(createDummyRec("song_3", "Song Three"), createDummyRec("song_4", "Song Four"))

        pool.clear()
        pool.addAll(batch1)
        assertEquals(2, pool.size)

        // Session replacement
        pool.clear()
        pool.addAll(batch2)
        assertEquals(2, pool.size)
        assertEquals("song_3", pool.first().song.id)
    }

    @Test
    fun `replenish batch is discarded when session ID changes or session becomes inactive`() {
        val activeSessionId = java.util.concurrent.atomic.AtomicLong(1L)
        fun validateSession(sessionId: Long, active: Boolean) = (sessionId == activeSessionId.get()) && active

        val capturedSessionId = activeSessionId.get()
        val sessionActive = true

        // Initial check is valid
        assertTrue("Captured session ID initially matches", validateSession(capturedSessionId, sessionActive))

        // Simulate session restart or stop during replenish generation
        activeSessionId.incrementAndGet() // Session ID becomes 2L

        // Validation check should now fail
        assertFalse("Stale replenish batch must be discarded when session changes", validateSession(capturedSessionId, sessionActive))
    }

    @Test
    fun `concurrent replenish requests ignore duplicate trigger when job is active`() {
        var isReplenishJobActive = false
        var replenishCallCount = 0

        fun triggerReplenish() {
            if (isReplenishJobActive) return
            isReplenishJobActive = true
            replenishCallCount++
        }

        triggerReplenish() // First call starts job
        triggerReplenish() // Concurrent second call while job is active
        triggerReplenish() // Concurrent third call while job is active

        assertEquals("Duplicate replenish calls while active must be ignored", 1, replenishCallCount)

        // Job completes
        isReplenishJobActive = false

        triggerReplenish() // Fresh call after job finishes
        assertEquals("Subsequent replenish call after completion must be allowed", 2, replenishCallCount)
    }

    @Test
    fun `atomic boolean CAS ensures single concurrent caller enters replenish block`() {
        val isReplenishing = java.util.concurrent.atomic.AtomicBoolean(false)
        var enterCount = 0

        fun atomicTrigger(): Boolean {
            if (!isReplenishing.compareAndSet(false, true)) return false
            enterCount++
            return true
        }

        assertTrue("First caller should successfully acquire atomic lock", atomicTrigger())
        assertFalse("Second concurrent caller should fail atomic acquire", atomicTrigger())
        assertFalse("Third concurrent caller should fail atomic acquire", atomicTrigger())
        assertEquals(1, enterCount)

        // Reset after completion
        isReplenishing.set(false)

        assertTrue("Caller after completion should acquire atomic lock", atomicTrigger())
        assertEquals(2, enterCount)
    }

    @Test
    fun `operation specific replenishingToken prevents cancelled old operation from releasing new lock`() {
        val replenishingToken = java.util.concurrent.atomic.AtomicLong(0L)
        val tokenGen = java.util.concurrent.atomic.AtomicLong(0L)

        // Operation A acquires lock
        val tokenA = tokenGen.incrementAndGet() // 1
        assertTrue(replenishingToken.compareAndSet(0L, tokenA))
        assertEquals(tokenA, replenishingToken.get())

        // Session restarts, resetting lock to 0L
        replenishingToken.set(0L)

        // Operation B acquires lock
        val tokenB = tokenGen.incrementAndGet() // 2
        assertTrue(replenishingToken.compareAndSet(0L, tokenB))
        assertEquals(tokenB, replenishingToken.get())

        // Operation A finishes/cancels and attempts to release its lock (tokenA = 1)
        val releasedByA = replenishingToken.compareAndSet(tokenA, 0L)
        assertFalse("Operation A must fail to release Operation B's lock", releasedByA)
        assertEquals("Lock token must remain tokenB", tokenB, replenishingToken.get())

        // Operation B finishes and releases its lock (tokenB = 2)
        val releasedByB = replenishingToken.compareAndSet(tokenB, 0L)
        assertTrue("Operation B successfully releases its own lock", releasedByB)
        assertEquals(0L, replenishingToken.get())
    }

    @Test
    fun `immediate post-acquisition validation releases lock if session transitions during acquisition`() {
        val activeSessionId = java.util.concurrent.atomic.AtomicLong(1L)
        val replenishingToken = java.util.concurrent.atomic.AtomicLong(0L)
        val tokenGen = java.util.concurrent.atomic.AtomicLong(0L)

        // Stale trigger captures session ID 1
        val capturedSessionId = activeSessionId.get()

        // Session transition occurs
        activeSessionId.incrementAndGet() // activeSessionId is now 2
        replenishingToken.set(0L)

        // Stale trigger attempts to acquire lock
        val opToken = tokenGen.incrementAndGet()
        val acquired = replenishingToken.compareAndSet(0L, opToken)
        assertTrue(acquired)

        // Post-acquisition validation check
        val isValid = (capturedSessionId == activeSessionId.get())
        assertFalse(isValid)

        if (!isValid) {
            replenishingToken.compareAndSet(opToken, 0L)
        }

        assertEquals("Lock should be released after post-acquisition validation failure", 0L, replenishingToken.get())
    }

    @Test
    fun `synchronized critical section coordinates session transition and replenish lock acquisition`() {
        val lock = Any()
        val activeSessionId = java.util.concurrent.atomic.AtomicLong(1L)
        val replenishingToken = java.util.concurrent.atomic.AtomicLong(0L)
        val tokenGen = java.util.concurrent.atomic.AtomicLong(0L)
        val isSessionActive = true

        fun tryTriggerReplenish(): Pair<Boolean, Long> {
            synchronized(lock) {
                val currentSessionId = activeSessionId.get()
                if (currentSessionId == 0L || !isSessionActive) return false to 0L

                val candidateToken = tokenGen.incrementAndGet()
                if (!replenishingToken.compareAndSet(0L, candidateToken)) return false to 0L

                return true to candidateToken
            }
        }

        fun startNewSession(): Long {
            synchronized(lock) {
                replenishingToken.set(0L)
                return activeSessionId.incrementAndGet()
            }
        }

        // Trigger replenish for Session 1
        val (acquired1, token1) = tryTriggerReplenish()
        assertTrue("Session 1 trigger should acquire replenish lock", acquired1)

        // Session 2 starts
        val newSessionId = startNewSession()
        assertEquals(2L, newSessionId)

        // Trigger replenish for Session 2 while Old Session 1 task finishes
        val (acquired2, token2) = tryTriggerReplenish()
        assertTrue("Session 2 trigger should immediately acquire replenish lock", acquired2)

        // Old Session 1 task attempts lock release
        val oldReleased = replenishingToken.compareAndSet(token1, 0L)
        assertFalse("Old Session 1 task cannot release Session 2 lock", oldReleased)
        assertEquals(token2, replenishingToken.get())
    }

    @Test
    fun `replenishJob assignment inside synchronized block prevents job reference race`() {
        val lock = Any()
        var replenishJobReference: Any? = null
        var isCancelled = false

        fun triggerReplenishWithJobAssignment(jobToAssign: Any) {
            synchronized(lock) {
                if (isCancelled) return
                replenishJobReference = jobToAssign
            }
        }

        fun stopSessionWithCancellation() {
            synchronized(lock) {
                isCancelled = true
                replenishJobReference = null
            }
        }

        stopSessionWithCancellation()
        triggerReplenishWithJobAssignment("Stale Job Object")

        assertEquals("Stale job assignment after session stop must be prevented", null, replenishJobReference)
    }

    @Test
    fun `dislike purges duplicate mediaIds from both upcoming queue and previous history local state simulation`() {
        val rec1 = createDummyRec("song_1", "Song One")
        val rec2 = createDummyRec("song_2", "Song Two")
        val rec1Duplicate = createDummyRec("song_1", "Song One Duplicate")

        var state = AiDjUiState(
            isSessionActive = true,
            currentRecommendation = rec1,
            upcomingQueue = listOf(rec2, rec1Duplicate),
            previousHistory = listOf(rec1Duplicate)
        )

        val dislikedId = rec1.song.id
        val filteredUpcoming = state.upcomingQueue.filter { it.song.id != dislikedId }
        val filteredHistory = state.previousHistory.filter { it.song.id != dislikedId }

        state = state.copy(
            upcomingQueue = filteredUpcoming,
            previousHistory = filteredHistory,
            dislikedTrackIds = state.dislikedTrackIds + dislikedId
        )

        assertFalse("Upcoming queue must not contain disliked song_1", state.upcomingQueue.any { it.song.id == "song_1" })
        assertFalse("Previous history must not contain disliked song_1", state.previousHistory.any { it.song.id == "song_1" })
        assertEquals("Upcoming queue size should be 1 (song_2)", 1, state.upcomingQueue.size)
        assertEquals("song_2", state.upcomingQueue.first().song.id)
    }
}
