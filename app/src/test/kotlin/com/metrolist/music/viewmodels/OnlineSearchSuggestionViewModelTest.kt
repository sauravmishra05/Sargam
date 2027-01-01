package com.metrolist.music.viewmodels

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SearchSuggestions
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.YTItem
import com.metrolist.innertube.utils.YouTubeUrlParser
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SearchHistory
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OnlineSearchSuggestionViewModelTest {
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

    private suspend fun awaitState(
        viewModel: OnlineSearchSuggestionViewModel,
        timeoutMs: Long = 5_000L,
        predicate: (SearchSuggestionViewState) -> Boolean,
    ): SearchSuggestionViewState =
        withTimeout(timeoutMs.milliseconds) {
            while (true) {
                ShadowLooper.idleMainLooper()
                val current = viewModel.viewState.value
                if (predicate(current)) {
                    return@withTimeout current
                }
                delay(10.milliseconds)
            }
            @Suppress("UNREACHABLE_CODE")
            viewModel.viewState.value
        }

    private fun song() = SongItem(
        id = "dQw4w9WgXcQ",
        title = "Parsed Track",
        artists = listOf(Artist(name = "Artist 1", id = "artist_1")),
        thumbnail = "https://example.com/dQw4w9WgXcQ.jpg",
    )

    private fun createViewModel(
        fetchSearchSuggestions: suspend (String) -> Result<SearchSuggestions> = {
            Result.success(SearchSuggestions(emptyList(), emptyList()))
        },
        fetchUrlItem: suspend (YouTubeUrlParser.ParsedUrl) -> YTItem? = { null },
        hideExplicitProvider: suspend () -> Boolean = { false },
        hideVideoSongsProvider: suspend () -> Boolean = { false },
    ) = OnlineSearchSuggestionViewModel(
        context = application,
        database = database,
        fetchSearchSuggestions = fetchSearchSuggestions,
        fetchUrlItem = fetchUrlItem,
        hideExplicitProvider = hideExplicitProvider,
        hideVideoSongsProvider = hideVideoSongsProvider,
    )

    @Test
    fun `duplicate suggestions are deduplicated in original order`() =
        runBlocking {
            val vm =
                createViewModel(
                    fetchSearchSuggestions = {
                        Result.success(
                            SearchSuggestions(
                                queries = listOf("lofi beats", "chillhop", "lofi beats", "ambient", "chillhop"),
                                recommendedItems = emptyList(),
                            ),
                        )
                    },
                )

            vm.query.value = "lofi"
            val state = awaitState(vm) { it.suggestions.isNotEmpty() }

            assertEquals(listOf("lofi beats", "chillhop", "ambient"), state.suggestions)
            assertEquals(state.suggestions.size, state.suggestions.map { "suggestion_$it" }.toSet().size)
        }

    @Test
    fun `blank suggestions are excluded without mutating non-blank text`() =
        runBlocking {
            val vm =
                createViewModel(
                    fetchSearchSuggestions = {
                        Result.success(
                            SearchSuggestions(
                                queries = listOf("", "   ", "\t\n", "  keep spacing  ", "", "Normal"),
                                recommendedItems = emptyList(),
                            ),
                        )
                    },
                )

            vm.query.value = "test"
            val state = awaitState(vm) { it.suggestions.isNotEmpty() }

            assertEquals(listOf("  keep spacing  ", "Normal"), state.suggestions)
        }

    @Test
    fun `empty API result produces empty suggestions safely`() =
        runBlocking {
            val fetchCalls = AtomicInteger(0)
            database.withTransaction { insert(SearchHistory(query = "seed")) }
            val vm =
                createViewModel(
                    fetchSearchSuggestions = {
                        fetchCalls.incrementAndGet()
                        Result.success(SearchSuggestions(emptyList(), emptyList()))
                    },
                )

            awaitState(vm, timeoutMs = 15_000L) { it.history.any { h -> h.query == "seed" } }

            vm.query.value = "no-matches"
            val state = awaitState(vm, timeoutMs = 10_000L) { fetchCalls.get() == 1 && it.history.isEmpty() }

            assertTrue(state.suggestions.isEmpty())
            assertTrue(state.items.isEmpty())
            assertFalse(state.isUrlQuery)
            assertNull(state.parsedUrlItem)
        }

    @Test
    fun `API failure produces safe empty suggestions`() =
        runBlocking {
            val fetchCalls = AtomicInteger(0)
            database.withTransaction { insert(SearchHistory(query = "existing")) }
            val vm =
                createViewModel(
                    fetchSearchSuggestions = {
                        fetchCalls.incrementAndGet()
                        Result.failure(IOException("Network unavailable"))
                    },
                )

            awaitState(vm, timeoutMs = 15_000L) { it.history.any { h -> h.query == "existing" } }

            vm.query.value = "broken"
            val state = awaitState(vm, timeoutMs = 10_000L) { fetchCalls.get() == 1 && it.history.isEmpty() }

            assertTrue(state.suggestions.isEmpty())
            assertTrue(state.items.isEmpty())
            assertFalse(state.isUrlQuery)
            assertNull(state.parsedUrlItem)
        }

    @Test
    fun `search history overlap filtering remains correct with duplicates`() =
        runBlocking {
            database.withTransaction {
                insert(SearchHistory(query = "lofi beats"))
                insert(SearchHistory(query = "lofi jazz"))
            }

            val vm =
                createViewModel(
                    fetchSearchSuggestions = {
                        Result.success(
                            SearchSuggestions(
                                queries = listOf("lofi beats", "lofi chill", "lofi jazz", "lofi chill", "lofi mix"),
                                recommendedItems = emptyList(),
                            ),
                        )
                    },
                )

            vm.query.value = "lofi"
            val state = awaitState(vm) { it.suggestions.isNotEmpty() }

            assertEquals(
                listOf("lofi beats", "lofi jazz"),
                state.history.map { it.query }.toSet().let { set ->
                    listOf("lofi beats", "lofi jazz").filter { it in set }
                },
            )
            assertEquals(listOf("lofi chill", "lofi mix"), state.suggestions)
        }

    @Test
    fun `URL query with successful parsed item produces correct URL state`() =
        runBlocking {
            val parsedSong = song()
            val vm =
                createViewModel(
                    fetchUrlItem = { parsed ->
                        assertTrue(parsed is YouTubeUrlParser.ParsedUrl.Video)
                        assertEquals("dQw4w9WgXcQ", parsed.id)
                        parsedSong
                    },
                )

            vm.query.value = "https://music.youtube.com/watch?v=dQw4w9WgXcQ"
            val state = awaitState(vm) { it.isUrlQuery }

            assertTrue(state.isUrlQuery)
            assertEquals(parsedSong, state.parsedUrlItem)
            assertEquals(listOf(parsedSong), state.items)
            assertTrue(state.suggestions.isEmpty())
        }

    @Test
    fun `failed URL fetch does not crash and produces null parsedUrlItem`() =
        runBlocking {
            val vm =
                createViewModel(
                    fetchUrlItem = { null },
                )

            vm.query.value = "https://music.youtube.com/watch?v=abcdefghijk"
            val state = awaitState(vm) { it.isUrlQuery }

            assertTrue(state.isUrlQuery)
            assertNull(state.parsedUrlItem)
            assertTrue(state.items.isEmpty())
            assertTrue(state.suggestions.isEmpty())
        }

    @Test
    fun `switching from URL query to normal and empty query resets URL state`() =
        runBlocking {
            val parsedSong = song()
            val vm =
                createViewModel(
                    fetchSearchSuggestions = {
                        Result.success(SearchSuggestions(listOf("normal suggestion"), emptyList()))
                    },
                    fetchUrlItem = { parsedSong },
                )

            vm.query.value = "https://music.youtube.com/watch?v=dQw4w9WgXcQ"
            val urlState = awaitState(vm) { it.isUrlQuery && it.parsedUrlItem != null }
            assertEquals(parsedSong, urlState.parsedUrlItem)

            vm.query.value = "normal"
            val normalState = awaitState(vm) { !it.isUrlQuery && it.suggestions == listOf("normal suggestion") }
            assertFalse(normalState.isUrlQuery)
            assertNull(normalState.parsedUrlItem)
            assertTrue(normalState.items.isEmpty())

            vm.query.value = "https://music.youtube.com/watch?v=dQw4w9WgXcQ"
            awaitState(vm) { it.isUrlQuery && it.parsedUrlItem != null }

            database.withTransaction { insert(SearchHistory(query = "saved")) }
            vm.query.value = ""
            val emptyState = awaitState(vm) { !it.isUrlQuery && it.history.any { h -> h.query == "saved" } }
            assertFalse(emptyState.isUrlQuery)
            assertNull(emptyState.parsedUrlItem)
            assertTrue(emptyState.suggestions.isEmpty())
            assertTrue(emptyState.items.isEmpty())
        }
}
