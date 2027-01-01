package com.metrolist.music.viewmodels

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.EpisodeItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.YTItem
import com.metrolist.innertube.pages.SearchResult
import com.metrolist.innertube.pages.SearchSummary
import com.metrolist.innertube.pages.SearchSummaryPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OnlineSearchViewModelTest {
    private lateinit var application: Application

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
    }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs.milliseconds) {
            while (!predicate()) {
                ShadowLooper.idleMainLooper()
                delay(10.milliseconds)
            }
            ShadowLooper.idleMainLooper()
        }
    }

    private fun drainMainLooper() {
        repeat(5) {
            ShadowLooper.idleMainLooper()
        }
    }

    private fun song(
        id: String,
        title: String = "Song $id",
    ) = SongItem(
        id = id,
        title = title,
        artists = listOf(Artist(name = "Artist $id", id = "artist_$id")),
        thumbnail = "https://example.com/$id.jpg",
    )

    private fun episode(
        id: String,
        title: String = "Episode $id",
    ) = EpisodeItem(
        id = id,
        title = title,
        author = Artist(name = "Host $id", id = "host_$id"),
        thumbnail = "https://example.com/ep_$id.jpg",
    )

    private fun createViewModel(
        query: String = "test query",
        fetchSummary: suspend (String) -> Result<SearchSummaryPage> = {
            Result.success(SearchSummaryPage(emptyList()))
        },
        fetchFiltered: suspend (String, YouTube.SearchFilter) -> Result<SearchResult> = { _, _ ->
            Result.success(SearchResult(emptyList(), null))
        },
        fetchContinuation: suspend (String) -> Result<SearchResult> = {
            Result.success(SearchResult(emptyList(), null))
        },
        resolveArtistIds: suspend (List<YTItem>) -> List<YTItem> = { it },
        contentFiltersProvider: suspend () -> SearchContentFilters = { SearchContentFilters() },
        errorMessageMapper: (Throwable) -> String = { it.message ?: "Unknown error" },
    ) = OnlineSearchViewModel(
        context = application,
        savedStateHandle = SavedStateHandle(mapOf("query" to query)),
        fetchSummary = fetchSummary,
        fetchFiltered = fetchFiltered,
        fetchContinuation = fetchContinuation,
        resolveArtistIds = resolveArtistIds,
        contentFiltersProvider = contentFiltersProvider,
        errorMessageMapper = errorMessageMapper,
    )

    @Test
    fun `retry works on non-summary filter without changing filter value`() =
        runBlocking {
            val calls = AtomicInteger(0)
            val vm =
                createViewModel(
                    fetchFiltered = { _, filter ->
                        assertEquals(YouTube.SearchFilter.FILTER_SONG, filter)
                        val attempt = calls.incrementAndGet()
                        Result.success(SearchResult(listOf(song("s$attempt")), continuation = null))
                    },
                )
            awaitCondition { !vm.isLoading && vm.summaryPage != null }

            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.singleOrNull()?.id == "s1" }

            vm.retry()
            assertEquals(YouTube.SearchFilter.FILTER_SONG, vm.filter.value)
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.singleOrNull()?.id == "s2" }

            assertEquals(2, calls.get())
            assertFalse(vm.isError)
            assertNull(vm.errorMessage)
        }

    @Test
    fun `retry works after filtered search API failure`() =
        runBlocking {
            val calls = AtomicInteger(0)
            val vm =
                createViewModel(
                    fetchFiltered = { _, _ ->
                        val attempt = calls.incrementAndGet()
                        if (attempt == 1) {
                            Result.failure(IOException("Filtered search failed"))
                        } else {
                            Result.success(SearchResult(listOf(song("recovered")), continuation = "next-token"))
                        }
                    },
                )
            awaitCondition { !vm.isLoading && vm.summaryPage != null }

            vm.filter.value = YouTube.SearchFilter.FILTER_ALBUM
            awaitCondition { !vm.isLoading && vm.isError }
            assertEquals("Filtered search failed", vm.errorMessage)
            assertNull(vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value])

            vm.retry()
            awaitCondition { !vm.isLoading && !vm.isError && vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value] != null }

            assertEquals(2, calls.get())
            assertEquals(listOf("recovered"), vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value]?.items?.map { it.id })
            assertEquals("next-token", vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value]?.continuation)
            assertNull(vm.errorMessage)
        }

    @Test
    fun `switching filters clears stale error state for fresh and cached filters`() =
        runBlocking {
            val vm =
                createViewModel(
                    fetchSummary = {
                        Result.success(SearchSummaryPage(listOf(SearchSummary("Top", listOf(song("summary1"))))))
                    },
                    fetchFiltered = { _, filter ->
                        when (filter) {
                            YouTube.SearchFilter.FILTER_SONG -> Result.failure(IOException("Songs unavailable"))
                            YouTube.SearchFilter.FILTER_ARTIST -> Result.success(SearchResult(listOf(song("artist1")), null))
                            else -> Result.success(SearchResult(emptyList(), null))
                        }
                    },
                )
            awaitCondition { !vm.isLoading && vm.summaryPage != null }

            // Switch to failing filter.
            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vm.isLoading && vm.isError }
            assertEquals("Songs unavailable", vm.errorMessage)

            // Switch back to cached summary filter: stale error must clear immediately.
            vm.filter.value = null
            awaitCondition { !vm.isLoading }
            assertFalse(vm.isError)
            assertNull(vm.errorMessage)
            assertEquals(listOf("summary1"), vm.summaryPage?.summaries?.single()?.items?.map { it.id })

            // Switch back to failing filter, then to a fresh successful filter.
            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vm.isLoading && vm.isError }

            vm.filter.value = YouTube.SearchFilter.FILTER_ARTIST
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_ARTIST.value] != null }
            assertFalse(vm.isError)
            assertNull(vm.errorMessage)
            assertEquals(listOf("artist1"), vm.viewStateMap[YouTube.SearchFilter.FILTER_ARTIST.value]?.items?.map { it.id })
        }

    @Test
    fun `filtered search failure sets error state and clears loading for API, resolver, and filter exceptions`() =
        runBlocking {
            // 1) API failure
            val vmApi =
                createViewModel(
                    fetchFiltered = { _, _ -> Result.failure(IOException("API boom")) },
                )
            awaitCondition { !vmApi.isLoading }
            vmApi.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vmApi.isLoading && vmApi.isError }
            assertEquals("API boom", vmApi.errorMessage)
            assertNull(vmApi.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value])

            // 2) resolveArtistIds failure
            val vmResolve =
                createViewModel(
                    fetchFiltered = { _, _ -> Result.success(SearchResult(listOf(song("1")), "c1")) },
                    resolveArtistIds = { throw IllegalStateException("Resolver failed") },
                )
            awaitCondition { !vmResolve.isLoading }
            vmResolve.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vmResolve.isLoading && vmResolve.isError }
            assertEquals("Resolver failed", vmResolve.errorMessage)
            assertNull(vmResolve.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value])

            // 3) contentFiltersProvider failure
            val vmFilters =
                createViewModel(
                    fetchFiltered = { _, _ -> Result.success(SearchResult(listOf(song("1")), "c1")) },
                    contentFiltersProvider = { throw IllegalStateException("DataStore failed") },
                )
            awaitCondition { !vmFilters.isLoading }
            vmFilters.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vmFilters.isLoading && vmFilters.isError }
            assertEquals("DataStore failed", vmFilters.errorMessage)
            assertNull(vmFilters.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value])
        }

    @Test
    fun `pagination failure preserves continuation token and plain loadMore does not auto-retry`() =
        runBlocking {
            val continuationCalls = AtomicInteger(0)
            val vm =
                createViewModel(
                    fetchFiltered = { _, _ ->
                        Result.success(SearchResult(listOf(song("p1")), continuation = "token-page-2"))
                    },
                    fetchContinuation = { token ->
                        assertEquals("token-page-2", token)
                        continuationCalls.incrementAndGet()
                        Result.failure(IOException("Page 2 failed"))
                    },
                )
            awaitCondition { !vm.isLoading }
            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value] != null }

            vm.loadMore()
            awaitCondition { !vm.isLoadingMore && vm.isPaginationError }

            assertEquals(1, continuationCalls.get())
            assertEquals("Page 2 failed", vm.paginationErrorMessage)
            assertEquals(listOf("p1"), vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.map { it.id })
            assertEquals("token-page-2", vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.continuation)
            assertFalse(vm.isError)

            // Repeated plain loadMore calls must not spam the failed continuation token.
            vm.loadMore()
            vm.loadMore()
            drainMainLooper()
            assertEquals(1, continuationCalls.get())
            assertTrue(vm.isPaginationError)
        }

    @Test
    fun `retryLoadMore reuses preserved continuation token and appends deduplicated next page`() =
        runBlocking {
            val seenTokens = mutableListOf<String>()
            val vm =
                createViewModel(
                    fetchFiltered = { _, _ ->
                        Result.success(SearchResult(listOf(song("s1"), song("s2")), continuation = "tok-2"))
                    },
                    fetchContinuation = { token ->
                        seenTokens += token
                        if (seenTokens.size == 1) {
                            Result.failure(IOException("Temporary timeout"))
                        } else {
                            Result.success(
                                SearchResult(
                                    items = listOf(song("s2"), song("s3")),
                                    continuation = "tok-3",
                                ),
                            )
                        }
                    },
                )
            awaitCondition { !vm.isLoading }
            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value] != null }

            vm.loadMore()
            awaitCondition { !vm.isLoadingMore && vm.isPaginationError }
            assertEquals(listOf("tok-2"), seenTokens)

            vm.retryLoadMore()
            awaitCondition {
                !vm.isLoadingMore &&
                    !vm.isPaginationError &&
                    vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.size == 3
            }

            assertEquals(listOf("tok-2", "tok-2"), seenTokens)
            assertNull(vm.paginationErrorMessage)
            assertEquals(listOf("s1", "s2", "s3"), vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.map { it.id })
            assertEquals("tok-3", vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.continuation)
        }

    @Test
    fun `rapid repeated loadMore calls launch only one continuation request`() =
        runBlocking {
            val calls = AtomicInteger(0)
            val gate = CompletableDeferred<Result<SearchResult>>()
            val vm =
                createViewModel(
                    fetchFiltered = { _, _ ->
                        Result.success(SearchResult(listOf(song("s1")), continuation = "tok-2"))
                    },
                    fetchContinuation = {
                        calls.incrementAndGet()
                        gate.await()
                    },
                )
            awaitCondition { !vm.isLoading }
            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value] != null }

            vm.loadMore()
            vm.loadMore()
            vm.loadMore()
            awaitCondition { vm.isLoadingMore && calls.get() == 1 }

            // Even calling retryLoadMore while already in-flight must not duplicate.
            vm.retryLoadMore()
            drainMainLooper()
            assertEquals(1, calls.get())

            gate.complete(Result.success(SearchResult(listOf(song("s2")), continuation = null)))
            awaitCondition { !vm.isLoadingMore && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.size == 2 }
            assertEquals(1, calls.get())
        }

    @Test
    fun `stale filter and continuation responses cannot overwrite newer search state`() =
        runBlocking {
            val songGate = CompletableDeferred<Result<SearchResult>>()
            val continuationGate = CompletableDeferred<Result<SearchResult>>()
            val albumCalls = AtomicInteger(0)

            val vm =
                createViewModel(
                    fetchFiltered = { _, filter ->
                        when (filter) {
                            YouTube.SearchFilter.FILTER_SONG -> songGate.await()
                            YouTube.SearchFilter.FILTER_ALBUM -> {
                                val attempt = albumCalls.incrementAndGet()
                                Result.success(SearchResult(listOf(song("album-$attempt")), continuation = "album-tok-$attempt"))
                            }
                            else -> Result.success(SearchResult(emptyList(), null))
                        }
                    },
                    fetchContinuation = { continuationGate.await() },
                )
            awaitCondition { !vm.isLoading }

            // Start slow FILTER_SONG request, then switch to FILTER_ALBUM before it finishes.
            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            drainMainLooper()
            vm.filter.value = YouTube.SearchFilter.FILTER_ALBUM
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value]?.items?.map { it.id } == listOf("album-1") }

            // Now complete the stale FILTER_SONG request; it must not write error or items.
            songGate.complete(Result.failure(IOException("Stale song failure")))
            drainMainLooper()
            assertFalse(vm.isError)
            assertNull(vm.errorMessage)
            assertNull(vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value])
            assertEquals(listOf("album-1"), vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value]?.items?.map { it.id })

            // Start slow continuation on FILTER_ALBUM, then retry FILTER_ALBUM before it returns.
            vm.loadMore()
            awaitCondition { vm.isLoadingMore }
            vm.retry()
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value]?.items?.map { it.id } == listOf("album-2") }

            // Stale continuation finishes later; it must not append or set pagination error.
            continuationGate.complete(Result.success(SearchResult(listOf(song("stale-page-item")), continuation = "stale-tok")))
            drainMainLooper()
            assertFalse(vm.isPaginationError)
            assertFalse(vm.isLoadingMore)
            assertEquals(listOf("album-2"), vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value]?.items?.map { it.id })
            assertEquals("album-tok-2", vm.viewStateMap[YouTube.SearchFilter.FILTER_ALBUM.value]?.continuation)
        }

    @Test
    fun `successful multi-page pagination and empty results work properly`() =
        runBlocking {
            val vm =
                createViewModel(
                    fetchFiltered = { _, filter ->
                        when (filter) {
                            YouTube.SearchFilter.FILTER_SONG ->
                                Result.success(SearchResult(listOf(song("1"), song("2")), continuation = "tok-2"))
                            YouTube.SearchFilter.FILTER_ARTIST ->
                                Result.success(SearchResult(emptyList(), continuation = null))
                            else -> Result.success(SearchResult(emptyList(), null))
                        }
                    },
                    fetchContinuation = { token ->
                        when (token) {
                            "tok-2" -> Result.success(SearchResult(listOf(song("3")), continuation = "tok-3"))
                            "tok-3" -> Result.success(SearchResult(listOf(song("2"), song("4")), continuation = null))
                            else -> Result.failure(IllegalArgumentException("Unexpected token: $token"))
                        }
                    },
                )
            awaitCondition { !vm.isLoading }

            // Multi-page pagination terminating with continuation == null.
            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value] != null }

            vm.loadMore()
            awaitCondition { !vm.isLoadingMore && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.size == 3 }
            assertEquals("tok-3", vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.continuation)

            vm.loadMore()
            awaitCondition { !vm.isLoadingMore && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.size == 4 }
            assertEquals(listOf("1", "2", "3", "4"), vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.map { it.id })
            assertNull(vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.continuation)
            assertFalse(vm.isPaginationError)

            // Empty results.
            vm.filter.value = YouTube.SearchFilter.FILTER_ARTIST
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_ARTIST.value] != null }
            val emptyPage = vm.viewStateMap[YouTube.SearchFilter.FILTER_ARTIST.value]
            assertNotNull(emptyPage)
            assertTrue(emptyPage!!.items.isEmpty())
            assertNull(emptyPage.continuation)
            assertFalse(vm.isError)
        }

    @Test
    fun `episode filter reuses summary episodes section and summary retry and blank query work`() =
        runBlocking {
            val summaryCalls = AtomicInteger(0)
            val vm =
                createViewModel(
                    fetchSummary = {
                        val attempt = summaryCalls.incrementAndGet()
                        if (attempt == 1) {
                            Result.failure(IOException("Summary failed"))
                        } else {
                            Result.success(
                                SearchSummaryPage(
                                    listOf(
                                        SearchSummary("Top result", listOf(song("top-1"))),
                                        SearchSummary("Episodes", listOf(episode("ep-1"), episode("ep-2"))),
                                    ),
                                ),
                            )
                        }
                    },
                    fetchFiltered = { _, filter ->
                        throw AssertionError("FILTER_EPISODE must reuse summary page instead of calling fetchFiltered($filter)")
                    },
                )

            // Initial summary failure.
            awaitCondition { !vm.isLoading && vm.isError }
            assertEquals("Summary failed", vm.errorMessage)
            assertNull(vm.summaryPage)

            // Switch to FILTER_EPISODE while summary is null: should fetch summary and extract Episodes.
            vm.filter.value = YouTube.SearchFilter.FILTER_EPISODE
            awaitCondition { !vm.isLoading && !vm.isError && vm.viewStateMap[YouTube.SearchFilter.FILTER_EPISODE.value] != null }
            assertEquals(2, summaryCalls.get())
            assertEquals(listOf("ep-1", "ep-2"), vm.viewStateMap[YouTube.SearchFilter.FILTER_EPISODE.value]?.items?.map { it.id })
            assertNull(vm.viewStateMap[YouTube.SearchFilter.FILTER_EPISODE.value]?.continuation)

            // Switching to summary (null) reuses the fetched summaryPage without refetching.
            vm.filter.value = null
            awaitCondition { !vm.isLoading }
            assertEquals(2, summaryCalls.get())
            assertEquals(2, vm.summaryPage?.summaries?.size)

            // Retry on summary clears and refetches summary.
            vm.retry()
            awaitCondition { !vm.isLoading && summaryCalls.get() == 3 }
            assertFalse(vm.isError)
            assertEquals(2, vm.summaryPage?.summaries?.size)

            // Blank query yields empty summary without invoking fetchSummary.
            val blankSummaryCalls = AtomicInteger(0)
            val blankVm =
                createViewModel(
                    query = "   ",
                    fetchSummary = {
                        blankSummaryCalls.incrementAndGet()
                        Result.success(SearchSummaryPage(emptyList()))
                    },
                )
            awaitCondition { !blankVm.isLoading && blankVm.summaryPage != null }
            assertEquals(0, blankSummaryCalls.get())
            assertTrue(blankVm.summaryPage!!.summaries.isEmpty())
            assertFalse(blankVm.isError)
        }

    @Test
    fun `episode filter surfaces error when summary fetch fails`() =
        runBlocking {
            val vm =
                createViewModel(
                    fetchSummary = { Result.failure(IOException("Episodes summary boom")) },
                )
            awaitCondition { !vm.isLoading && vm.isError }

            vm.filter.value = YouTube.SearchFilter.FILTER_EPISODE
            awaitCondition { !vm.isLoading && vm.isError }
            assertEquals("Episodes summary boom", vm.errorMessage)
            assertNull(vm.viewStateMap[YouTube.SearchFilter.FILTER_EPISODE.value])
        }

    @Test
    fun `retry ignores duplicate call while already loading`() =
        runBlocking {
            val calls = AtomicInteger(0)
            val gate = CompletableDeferred<Result<SearchResult>>()
            val vm =
                createViewModel(
                    fetchFiltered = { _, _ ->
                        calls.incrementAndGet()
                        gate.await()
                    },
                )
            awaitCondition { !vm.isLoading }

            vm.filter.value = YouTube.SearchFilter.FILTER_SONG
            awaitCondition { vm.isLoading && calls.get() == 1 }

            vm.retry()
            drainMainLooper()
            assertEquals(1, calls.get())

            gate.complete(Result.success(SearchResult(listOf(song("ok")), null)))
            awaitCondition { !vm.isLoading && vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value]?.items?.map { it.id } == listOf("ok") }
        }
}
