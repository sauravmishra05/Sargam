/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.filterYoutubeShorts
import com.metrolist.innertube.pages.BrowseResult
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HideYoutubeShortsKey
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getSuspend
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.toUserFriendlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class YouTubeBrowseViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val browseId = savedStateHandle.get<String>("browseId").orEmpty()
    private val params = sanitizeParams(savedStateHandle.get<String>("params"))

    val result = MutableStateFlow<BrowseResult?>(null)

    private val _isLoading = MutableStateFlow(true)
    val isLoading = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    init {
        loadBrowse()
    }

    fun retry() {
        loadBrowse()
    }

    fun loadBrowse() {
        if (browseId.isBlank()) {
            _isLoading.value = false
            _error.value = "Invalid browse destination"
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                val hideExplicit = context.dataStore.getSuspend(HideExplicitKey, false)
                val hideVideoSongs = context.dataStore.getSuspend(HideVideoSongsKey, false)
                val hideYoutubeShorts = context.dataStore.getSuspend(HideYoutubeShortsKey, false)
                YouTube
                    .browse(browseId, params)
                    .onSuccess { browseResult ->
                        val filtered = browseResult
                            .filterExplicit(hideExplicit)
                            .filterVideoSongs(hideVideoSongs)
                            .filterYoutubeShorts(hideYoutubeShorts)
                        result.value = filtered.copy(
                            items = filtered.items.map { section ->
                                section.copy(items = section.items.distinctBy { it.id })
                            },
                        )
                    }.onFailure {
                        if (it is CancellationException) throw it
                        reportException(it)
                        _error.value = it.toUserFriendlyMessage(context)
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
        internal fun sanitizeParams(params: String?): String? =
            params?.takeIf { it.isNotBlank() && it != "null" }
    }
}
