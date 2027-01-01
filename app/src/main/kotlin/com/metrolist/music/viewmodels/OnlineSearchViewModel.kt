/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.YTItem
import com.metrolist.innertube.models.filterExplicit
import com.metrolist.innertube.models.filterVideoSongs
import com.metrolist.innertube.models.filterYoutubeShorts
import com.metrolist.innertube.pages.SearchResult
import com.metrolist.innertube.pages.SearchSummaryPage
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HideYoutubeShortsKey
import com.metrolist.music.models.ItemsPage
import com.metrolist.music.utils.SearchRoutes
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getSuspend
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.toUserFriendlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class SearchContentFilters(
    val hideExplicit: Boolean = false,
    val hideVideoSongs: Boolean = false,
    val hideYoutubeShorts: Boolean = false,
)

@HiltViewModel
class OnlineSearchViewModel internal constructor(
    val context: Context,
    savedStateHandle: SavedStateHandle,
    private val fetchSummary: suspend (String) -> Result<SearchSummaryPage>,
    private val fetchFiltered: suspend (String, YouTube.SearchFilter) -> Result<SearchResult>,
    private val fetchContinuation: suspend (String) -> Result<SearchResult>,
    private val resolveArtistIds: suspend (List<YTItem>) -> List<YTItem>,
    private val contentFiltersProvider: suspend () -> SearchContentFilters,
    private val errorMessageMapper: (Throwable) -> String,
) : ViewModel() {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        savedStateHandle: SavedStateHandle,
    ) : this(
        context = context,
        savedStateHandle = savedStateHandle,
        fetchSummary = { q -> YouTube.searchSummary(q) },
        fetchFiltered = { q, f -> YouTube.search(q, f) },
        fetchContinuation = { token -> YouTube.searchContinuation(token) },
        resolveArtistIds = { items -> YouTube.resolveArtistIds(items) },
        contentFiltersProvider = {
            SearchContentFilters(
                hideExplicit = context.dataStore.getSuspend(HideExplicitKey, false),
                hideVideoSongs = context.dataStore.getSuspend(HideVideoSongsKey, false),
                hideYoutubeShorts = context.dataStore.getSuspend(HideYoutubeShortsKey, false),
            )
        },
        errorMessageMapper = { it.toUserFriendlyMessage(context) },
    )

    val query = SearchRoutes.decodeQuery(savedStateHandle.get<String>("query").orEmpty())
    val filter = MutableStateFlow<YouTube.SearchFilter?>(null)
    var summaryPage by mutableStateOf<SearchSummaryPage?>(null)
    var isError by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    var isLoading by mutableStateOf(true)
    var isLoadingMore by mutableStateOf(false)
    var isPaginationError by mutableStateOf(false)
    var paginationErrorMessage by mutableStateOf<String?>(null)
    val viewStateMap = mutableStateMapOf<String, ItemsPage?>()

    private var searchJob: Job? = null
    private var loadMoreJob: Job? = null
    private var searchRequestId = 0L
    private var loadMoreRequestId = 0L

    fun retry() {
        val currentFilter = filter.value
        if (isLoading && searchJob?.isActive == true) return

        if (currentFilter == null) {
            summaryPage = null
        } else {
            viewStateMap.remove(currentFilter.value)
            if (currentFilter == YouTube.SearchFilter.FILTER_EPISODE && summaryPage == null) {
                summaryPage = null
            }
        }
        startSearchForFilter(currentFilter, forceReload = true)
    }

    private fun startSearchForFilter(
        selectedFilter: YouTube.SearchFilter?,
        forceReload: Boolean = false,
    ) {
        searchJob?.cancel()
        cancelPagination()

        val requestId = ++searchRequestId
        isError = false
        errorMessage = null

        val hasCachedResult =
            if (selectedFilter == null) {
                summaryPage != null
            } else {
                viewStateMap[selectedFilter.value] != null
            }
        if (!forceReload && hasCachedResult) {
            isLoading = false
            return
        }

        isLoading = true
        searchJob = viewModelScope.launch {
            try {
                when (selectedFilter) {
                    null -> loadSummaryPage(requestId, selectedFilter)
                    YouTube.SearchFilter.FILTER_EPISODE -> loadEpisodeFilter(requestId, selectedFilter)
                    else -> loadFilteredPage(requestId, selectedFilter)
                }
            } finally {
                if (requestId == searchRequestId) {
                    isLoading = false
                }
            }
        }
    }

    private suspend fun loadSummaryPage(
        requestId: Long,
        activeFilter: YouTube.SearchFilter?,
    ) {
        if (summaryPage != null) {
            return
        }
        if (query.isBlank()) {
            if (requestId == searchRequestId && filter.value == activeFilter) {
                summaryPage = SearchSummaryPage(emptyList())
                isError = false
                errorMessage = null
            }
            return
        }
        try {
            val page = fetchSummary(query).getOrThrow()
            val resolvedSummaries = page.summaries.map { summary ->
                summary.copy(items = resolveArtistIds(summary.items))
            }
            val resolvedPage = page.copy(summaries = resolvedSummaries)
            val filters = contentFiltersProvider()
            if (requestId != searchRequestId || filter.value != activeFilter) return
            summaryPage =
                resolvedPage
                    .filterExplicit(filters.hideExplicit)
                    .filterVideoSongs(filters.hideVideoSongs)
                    .filterYoutubeShorts(filters.hideYoutubeShorts)
            isError = false
            errorMessage = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            reportException(e)
            if (requestId != searchRequestId || filter.value != activeFilter) return
            summaryPage = null
            isError = true
            errorMessage = errorMessageMapper(e)
        }
    }

    private suspend fun loadEpisodeFilter(
        requestId: Long,
        episodeFilter: YouTube.SearchFilter,
    ) {
        // The FILTER_EPISODE API returns episodes in a format that differs from the
        // summary search: playlistItemData is absent and the subtitle structure is
        // different, making reliable isEpisode detection fail for many items.
        // Reuse the "Episodes" section from the summary page instead — it is already
        // parsed correctly by fromMusicResponsiveListItemRenderer and guaranteed to
        // show the same results as the episodes section in the "All" filter.
        if (viewStateMap[episodeFilter.value] != null) return

        loadSummaryPage(requestId, episodeFilter)
        if (requestId != searchRequestId || filter.value != episodeFilter) return

        summaryPage?.let { page ->
            val episodes = page.summaries
                .firstOrNull { it.title == "Episodes" }
                ?.items
                .orEmpty()
            viewStateMap[episodeFilter.value] = ItemsPage(episodes, null)
            isError = false
            errorMessage = null
        }
    }

    private suspend fun loadFilteredPage(
        requestId: Long,
        selectedFilter: YouTube.SearchFilter,
    ) {
        if (query.isBlank()) {
            if (requestId == searchRequestId && filter.value == selectedFilter) {
                viewStateMap[selectedFilter.value] = ItemsPage(emptyList(), null)
                isError = false
                errorMessage = null
            }
            return
        }
        try {
            val result = fetchFiltered(query, selectedFilter).getOrThrow()
            val resolvedItems = resolveArtistIds(result.items)
            val filters = contentFiltersProvider()
            if (requestId != searchRequestId || filter.value != selectedFilter) return
            viewStateMap[selectedFilter.value] =
                ItemsPage(
                    resolvedItems
                        .distinctBy { it.id }
                        .filterExplicit(filters.hideExplicit)
                        .filterVideoSongs(filters.hideVideoSongs)
                        .filterYoutubeShorts(filters.hideYoutubeShorts),
                    result.continuation,
                )
            isError = false
            errorMessage = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            reportException(e)
            if (requestId != searchRequestId || filter.value != selectedFilter) return
            viewStateMap.remove(selectedFilter.value)
            isError = true
            errorMessage = errorMessageMapper(e)
        }
    }

    private fun cancelPagination() {
        loadMoreJob?.cancel()
        loadMoreJob = null
        loadMoreRequestId++
        isLoadingMore = false
        isPaginationError = false
        paginationErrorMessage = null
    }

    init {
        viewModelScope.launch {
            filter.collect { selectedFilter ->
                startSearchForFilter(selectedFilter)
            }
        }
    }

    fun loadMore() {
        requestLoadMore(isRetry = false)
    }

    fun retryLoadMore() {
        requestLoadMore(isRetry = true)
    }

    private fun requestLoadMore(isRetry: Boolean) {
        val currentFilter = filter.value
        val filterValue = currentFilter?.value ?: return
        if (isLoading || isError || searchJob?.isActive == true) return
        if (isLoadingMore || loadMoreJob?.isActive == true) return
        if (!isRetry && isPaginationError) return

        val viewState = viewStateMap[filterValue] ?: return
        val continuation = viewState.continuation ?: return

        val expectedSearchRequestId = searchRequestId
        val requestId = ++loadMoreRequestId
        isLoadingMore = true
        isPaginationError = false
        paginationErrorMessage = null

        loadMoreJob = viewModelScope.launch {
            try {
                val searchResult = fetchContinuation(continuation).getOrThrow()
                val resolvedItems = resolveArtistIds(searchResult.items)
                val filters = contentFiltersProvider()
                if (requestId != loadMoreRequestId ||
                    expectedSearchRequestId != searchRequestId ||
                    filter.value != currentFilter
                ) {
                    return@launch
                }
                val latestState = viewStateMap[filterValue] ?: return@launch
                val newItems = resolvedItems
                    .filterExplicit(filters.hideExplicit)
                    .filterVideoSongs(filters.hideVideoSongs)
                    .filterYoutubeShorts(filters.hideYoutubeShorts)
                viewStateMap[filterValue] = ItemsPage(
                    (latestState.items + newItems).distinctBy { it.id },
                    searchResult.continuation,
                )
                isPaginationError = false
                paginationErrorMessage = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                reportException(e)
                if (requestId != loadMoreRequestId ||
                    expectedSearchRequestId != searchRequestId ||
                    filter.value != currentFilter
                ) {
                    return@launch
                }
                // Keep viewStateMap[filterValue] and its continuation token intact for retry.
                isPaginationError = true
                paginationErrorMessage = errorMessageMapper(e)
            } finally {
                if (requestId == loadMoreRequestId) {
                    isLoadingMore = false
                    loadMoreJob = null
                }
            }
        }
    }
}
