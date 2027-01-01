/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.YTItem
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.toUserFriendlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BrowseViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val browseId: String? = savedStateHandle.get<String>("browseId")

    val items = MutableStateFlow<List<YTItem>?>(null)
    val title = MutableStateFlow<String?>("")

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
        val targetBrowseId = browseId?.takeIf { it.isNotBlank() }
        if (targetBrowseId == null) {
            _isLoading.value = false
            _error.value = "Invalid browse destination"
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                YouTube.browse(targetBrowseId, null)
                    .onSuccess { result ->
                        title.value = result.title
                        val allItems = result.items
                            .flatMap { it.items }
                            .distinctBy { it.id }
                        items.value = allItems
                    }.onFailure {
                        if (it is CancellationException) throw it
                        reportException(it)
                        _error.value = it.toUserFriendlyMessage()
                    }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                reportException(t)
                _error.value = t.toUserFriendlyMessage()
            } finally {
                _isLoading.value = false
            }
        }
    }
}
