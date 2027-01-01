/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.pages.MoodAndGenres
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.toUserFriendlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MoodAndGenresViewModel
@Inject
constructor() : ViewModel() {
    val moodAndGenres = MutableStateFlow<List<MoodAndGenres>?>(null)

    private val _isLoading = MutableStateFlow(true)
    val isLoading = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    init {
        loadMoodAndGenres()
    }

    fun retry() {
        loadMoodAndGenres()
    }

    fun loadMoodAndGenres() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                YouTube
                    .moodAndGenres()
                    .onSuccess { list ->
                        moodAndGenres.value = list.map { section ->
                            section.copy(
                                items = section.items.distinctBy {
                                    "${it.title}_${it.endpoint.browseId}_${it.endpoint.params}"
                                },
                            )
                        }.filter { it.items.isNotEmpty() }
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
