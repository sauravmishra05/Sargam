/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SearchSuggestions
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.models.YTItem
import com.metrolist.innertube.models.filterExplicit
import com.metrolist.innertube.models.filterVideoSongs
import com.metrolist.innertube.utils.YouTubeUrlParser
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SearchHistory
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getSuspend
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class OnlineSearchSuggestionViewModel internal constructor(
    @ApplicationContext val context: Context,
    database: MusicDatabase,
    private val fetchSearchSuggestions: suspend (String) -> Result<SearchSuggestions>,
    private val fetchUrlItem: suspend (YouTubeUrlParser.ParsedUrl) -> YTItem?,
    private val hideExplicitProvider: suspend () -> Boolean,
    private val hideVideoSongsProvider: suspend () -> Boolean,
) : ViewModel() {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        database: MusicDatabase,
    ) : this(
        context = context,
        database = database,
        fetchSearchSuggestions = { q -> YouTube.searchSuggestions(q) },
        fetchUrlItem = ::fetchParsedUrlItem,
        hideExplicitProvider = { context.dataStore.getSuspend(HideExplicitKey, false) },
        hideVideoSongsProvider = { context.dataStore.getSuspend(HideVideoSongsKey, false) },
    )

    val query = MutableStateFlow("")
    private val _viewState = MutableStateFlow(SearchSuggestionViewState())
    val viewState = _viewState.asStateFlow()

    init {
        viewModelScope.launch {
            query
                .flatMapLatest { query ->
                    if (query.isEmpty()) {
                        database.searchHistory().map { history ->
                            SearchSuggestionViewState(
                                history = history,
                            )
                        }
                    } else {
                        // Check if query is a YouTube URL
                        val parsedUrl = YouTubeUrlParser.parse(query)
                        if (parsedUrl != null) {
                            // Fetch content from YouTube URL
                            val parsedItem = fetchUrlItem(parsedUrl)
                            database
                                .searchHistory(query)
                                .map { it.take(3) }
                                .map { history ->
                                    SearchSuggestionViewState(
                                        history = history,
                                        suggestions = emptyList(),
                                        items = parsedItem?.let { listOf(it) } ?: emptyList(),
                                        parsedUrlItem = parsedItem,
                                        isUrlQuery = true,
                                    )
                                }
                        } else {
                            val result = fetchSearchSuggestions(query).getOrNull()
                            val hideExplicit = hideExplicitProvider()
                            val hideVideoSongs = hideVideoSongsProvider()

                            database
                                .searchHistory(query)
                                .map { it.take(3) }
                                .map { history ->
                                    SearchSuggestionViewState(
                                        history = history,
                                        suggestions =
                                            result
                                                ?.queries
                                                ?.filter { it.isNotBlank() }
                                                ?.distinct()
                                                ?.filter { suggestionQuery ->
                                                    history.none { it.query == suggestionQuery }
                                                }.orEmpty(),
                                        items =
                                            result
                                                ?.recommendedItems
                                                ?.distinctBy { it.id }
                                                ?.filterExplicit(hideExplicit)
                                                ?.filterVideoSongs(hideVideoSongs)
                                                .orEmpty(),
                                    )
                                }
                        }
                    }
                }.collect {
                    _viewState.value = it
                }
        }
    }

    private companion object {
        suspend fun fetchParsedUrlItem(parsedUrl: YouTubeUrlParser.ParsedUrl): YTItem? =
            when (parsedUrl) {
                is YouTubeUrlParser.ParsedUrl.Video -> {
                    // Use next() to get the song details from a video ID
                    YouTube
                        .next(WatchEndpoint(videoId = parsedUrl.id))
                        .getOrNull()
                        ?.items
                        ?.firstOrNull()
                }

                is YouTubeUrlParser.ParsedUrl.Playlist -> {
                    // Fetch playlist details
                    YouTube
                        .playlist(parsedUrl.id)
                        .getOrNull()
                        ?.playlist
                }

                is YouTubeUrlParser.ParsedUrl.Album -> {
                    // For albums, we need to get the browseId from the playlist
                    // First, try to get the album page
                    val albumResult = YouTube.album("MPREb_${parsedUrl.id}")
                    if (albumResult.isSuccess) {
                        albumResult.getOrNull()?.album
                    } else {
                        // If that fails, treat it as a playlist
                        YouTube
                            .playlist(parsedUrl.id)
                            .getOrNull()
                            ?.playlist
                    }
                }

                is YouTubeUrlParser.ParsedUrl.Artist -> {
                    // Fetch artist details
                    if (parsedUrl.id.startsWith("MPRE")) {
                        // It's a browse ID
                        YouTube
                            .artist(parsedUrl.id)
                            .getOrNull()
                            ?.artist
                    } else {
                        // It's a channel ID, we need to find the browse ID
                        // For now, try using the channel ID as browse ID
                        YouTube
                            .artist(parsedUrl.id)
                            .getOrNull()
                            ?.artist
                    }
                }
            }
    }
}

data class SearchSuggestionViewState(
    val history: List<SearchHistory> = emptyList(),
    val suggestions: List<String> = emptyList(),
    val items: List<YTItem> = emptyList(),
    val parsedUrlItem: YTItem? = null,
    val isUrlQuery: Boolean = false,
)
