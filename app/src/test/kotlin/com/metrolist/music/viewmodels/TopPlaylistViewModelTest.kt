package com.metrolist.music.viewmodels

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.MyTopFilter
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDateTime
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class TopPlaylistViewModelTest {
    private lateinit var application: Application
    private lateinit var database: MusicDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        val internalDb =
            Room.inMemoryDatabaseBuilder(
                application,
                InternalDatabase::class.java,
            ).allowMainThreadQueries().build()
        database = MusicDatabase(delegate = internalDb)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    @Test
    fun `resolveTopPlaylistLimit handles missing, malformed, and zero arguments safely`() {
        assertEquals(TopPlaylistViewModel.DEFAULT_TOP_LIMIT, resolveTopPlaylistLimit(null))
        assertEquals(TopPlaylistViewModel.DEFAULT_TOP_LIMIT, resolveTopPlaylistLimit(""))
        assertEquals(TopPlaylistViewModel.DEFAULT_TOP_LIMIT, resolveTopPlaylistLimit("not_a_number"))
        assertEquals(TopPlaylistViewModel.DEFAULT_TOP_LIMIT, resolveTopPlaylistLimit("0"))
        assertEquals(TopPlaylistViewModel.DEFAULT_TOP_LIMIT, resolveTopPlaylistLimit("-10"))
        assertEquals(25, resolveTopPlaylistLimit(" 25 "))
        assertEquals(100, resolveTopPlaylistLimit(100))
    }

    @Test
    fun `TopPlaylistViewModel survives missing and malformed nav args and queries top songs cleanly`() =
        runBlocking {
            val viewModelMissingArg =
                TopPlaylistViewModel(
                    context = application,
                    database = database,
                    savedStateHandle = SavedStateHandle(),
                )
            assertEquals("50", viewModelMissingArg.top)
            assertEquals(50, viewModelMissingArg.topLimit)
            assertEquals(TopPlaylistUiState.Loading, viewModelMissingArg.uiState.value)

            val viewModelBadArg =
                TopPlaylistViewModel(
                    context = application,
                    database = database,
                    savedStateHandle = SavedStateHandle(mapOf("top" to "abc")),
                )
            assertEquals("50", viewModelBadArg.top)
            assertEquals(50, viewModelBadArg.topLimit)

            database.withTransaction {
                insert(SongEntity(id = "top-song-1", title = "Top Track 1", duration = 200))
                insert(
                    Event(
                        songId = "top-song-1",
                        timestamp = LocalDateTime.now().minusMinutes(5),
                        playTime = 120_000L,
                    ),
                )
            }

            val directSongs =
                withContext(Dispatchers.IO) {
                    database.mostPlayedSongs(
                        fromTimeStamp = MyTopFilter.ALL_TIME.toLocalDateTime(),
                        limit = viewModelMissingArg.topLimit,
                        offset = 0,
                        toTimeStamp = LocalDateTime.now(),
                    ).first()
                }
            assertEquals(listOf("top-song-1"), directSongs.map { it.id })

            val seenStates = mutableListOf<TopPlaylistUiState>()
            val job =
                launch(Dispatchers.Default) {
                    viewModelMissingArg.uiState.collect { state ->
                        seenStates += state
                    }
                }
            try {
                withTimeout(3_000L.milliseconds) {
                    while (seenStates.none { it is TopPlaylistUiState.Success && it.songs.isNotEmpty() }) {
                        ShadowLooper.idleMainLooper()
                        delay(20.milliseconds)
                    }
                }
            } catch (t: TimeoutCancellationException) {
                throw AssertionError("seenStates=$seenStates", t)
            } finally {
                job.cancel()
            }
            val result = seenStates.last { it is TopPlaylistUiState.Success } as TopPlaylistUiState.Success
            assertEquals(listOf("top-song-1"), result.songs.map { it.id })
        }

    @Test
    fun `buildTopPlaylistUiStateFlow emits Loading, surfaces genuine errors, and recovers on retry`() =
        runBlocking {
            val topPeriod = MutableStateFlow(MyTopFilter.ALL_TIME)
            val hideVideos = MutableStateFlow(false)
            val retryTrigger = MutableStateFlow(0)
            var shouldFail = true

            val song = Song(song = SongEntity(id = "s1", title = "Song 1"), artists = emptyList())
            val videoSong =
                Song(
                    song = SongEntity(id = "v1", title = "Video 1", isVideo = true),
                    artists = emptyList(),
                )

            val uiFlow =
                buildTopPlaylistUiStateFlow(
                    topPeriod = topPeriod,
                    hideVideoSongsFlow = hideVideos,
                    retryTrigger = retryTrigger,
                    mostPlayedSongsProvider = { _, _, _ ->
                        flow {
                            if (shouldFail) {
                                throw IllegalStateException("Simulated query failure")
                            }
                            emit(listOf(song, videoSong))
                        }
                    },
                    topLimit = 20,
                )

            val states = mutableListOf<TopPlaylistUiState>()
            val collectorJob =
                launch(Dispatchers.Unconfined) {
                    uiFlow.collect { states += it }
                }

            assertTrue(states.any { it is TopPlaylistUiState.Loading })
            val errorState = states.last() as TopPlaylistUiState.Error
            assertEquals("Simulated query failure", errorState.message)

            shouldFail = false
            retryTrigger.value += 1
            val successState = states.last() as TopPlaylistUiState.Success
            assertEquals(listOf("s1", "v1"), successState.songs.map { it.id })

            hideVideos.value = true
            val filteredSuccess = states.last() as TopPlaylistUiState.Success
            assertEquals(listOf("s1"), filteredSuccess.songs.map { it.id })

            collectorJob.cancel()
            val emptyStates =
                buildTopPlaylistUiStateFlow(
                    topPeriod = flowOf(MyTopFilter.ALL_TIME),
                    hideVideoSongsFlow = flowOf(false),
                    retryTrigger = flowOf(0),
                    mostPlayedSongsProvider = { _, _, _ -> flowOf(emptyList()) },
                    topLimit = 50,
                ).toList()
            assertEquals(TopPlaylistUiState.Loading, emptyStates.first())
            assertEquals(TopPlaylistUiState.Success(emptyList()), emptyStates.last())
        }
}
