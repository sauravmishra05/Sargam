/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.filterExplicit
import com.metrolist.innertube.pages.ExplorePage
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.toUserFriendlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ExploreViewModel internal constructor(
    val context: Context,
    val database: MusicDatabase,
    private val exploreLoader: suspend () -> Result<ExplorePage>,
    private val artistPlayOrderProvider: suspend () -> Pair<Map<Int, String>, Map<Int, String>> = { emptyMap<Int, String>() to emptyMap() },
    private val hideExplicitProvider: suspend () -> Boolean = { false },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    autoLoad: Boolean = false,
) : ViewModel() {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        database: MusicDatabase,
    ) : this(
        context = context,
        database = database,
        exploreLoader = { YouTube.explore() },
        artistPlayOrderProvider = { loadArtistPlayOrder(database) },
        hideExplicitProvider = { context.dataStore.get(HideExplicitKey, false) },
        ioDispatcher = Dispatchers.IO,
        autoLoad = true,
    )

    val explorePage = MutableStateFlow<ExplorePage?>(null)

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private var loadJob: Job? = null

    init {
        if (autoLoad) {
            loadExplore()
        }
    }

    fun retry() {
        loadExplore()
    }

    fun loadExplore() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch(ioDispatcher) {
            _isLoading.value = true
            _error.value = null
            try {
                exploreLoader()
                    .onSuccess { page ->
                        val (artists, favouriteArtists) = runCatching { artistPlayOrderProvider() }
                            .getOrDefault(emptyMap<Int, String>() to emptyMap())
                        val hideExplicit = runCatching { hideExplicitProvider() }.getOrDefault(false)
                        explorePage.value = sanitizeExplorePage(
                            page = page,
                            artists = artists,
                            favouriteArtists = favouriteArtists,
                            hideExplicit = hideExplicit,
                        )
                    }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                        reportException(throwable)
                        _error.value = throwable.toUserFriendlyMessage(context)
                    }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                reportException(t)
                _error.value = t.toUserFriendlyMessage(context)
            } finally {
                _isLoading.value = false
            }
        }
    }

    companion object {
        private suspend fun loadArtistPlayOrder(
            database: MusicDatabase,
        ): Pair<Map<Int, String>, Map<Int, String>> {
            val artists = mutableMapOf<Int, String>()
            val favouriteArtists = mutableMapOf<Int, String>()
            database.allArtistsByPlayTime().first().let { list ->
                var favIndex = 0
                for ((artistsIndex, artist) in list.withIndex()) {
                    artists[artistsIndex] = artist.id
                    if (artist.artist.bookmarkedAt != null) {
                        favouriteArtists[favIndex] = artist.id
                        favIndex++
                    }
                }
            }
            return artists to favouriteArtists
        }

        internal fun sanitizeExplorePage(
            page: ExplorePage,
            artists: Map<Int, String> = emptyMap(),
            favouriteArtists: Map<Int, String> = emptyMap(),
            hideExplicit: Boolean = false,
        ): ExplorePage {
            val deduplicatedAlbums = page.newReleaseAlbums
                .distinctBy { it.id }
                .sortedBy { album ->
                    val artistIds = album.artists.orEmpty().mapNotNull { it.id }
                    artistIds.firstNotNullOfOrNull { artistId ->
                        if (artistId in favouriteArtists.values) {
                            favouriteArtists.entries.firstOrNull { it.value == artistId }?.key
                        } else {
                            artists.entries.firstOrNull { it.value == artistId }?.key
                        }
                    } ?: Int.MAX_VALUE
                }
                .filterExplicit(hideExplicit)

            val deduplicatedMoods = page.moodAndGenres
                .distinctBy { "${it.title}_${it.endpoint.browseId}_${it.endpoint.params}" }

            return page.copy(
                newReleaseAlbums = deduplicatedAlbums,
                moodAndGenres = deduplicatedMoods,
            )
        }
    }
}
