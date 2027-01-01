/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.pages.ChartsPage
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.toUserFriendlyMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChartsViewModel @Inject constructor() : ViewModel() {
    private var chartsLoader: suspend (String?) -> Result<ChartsPage> = { continuation ->
        YouTube.getChartsPage(continuation)
    }

    internal constructor(
        chartsLoader: suspend (String?) -> Result<ChartsPage>,
    ) : this() {
        this.chartsLoader = chartsLoader
    }

    private val _chartsPage = MutableStateFlow<ChartsPage?>(null)
    val chartsPage = _chartsPage.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore = _isLoadingMore.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _loadMoreError = MutableStateFlow<String?>(null)
    val loadMoreError = _loadMoreError.asStateFlow()

    fun loadCharts(forceRefresh: Boolean = false) {
        if (_isLoading.value) return
        if (!forceRefresh && _chartsPage.value != null) return

        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            _loadMoreError.value = null

            try {
                chartsLoader(null)
                    .onSuccess { page ->
                        _chartsPage.value = page.copy(
                            sections = mergeChartSections(emptyList(), page.sections),
                        )
                    }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        reportException(e)
                        _error.value = e.toUserFriendlyMessage()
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

    fun retry() {
        loadCharts(forceRefresh = true)
    }

    fun loadMore() {
        if (_isLoading.value || _isLoadingMore.value) return
        val currentPage = _chartsPage.value ?: return
        val continuation = currentPage.continuation?.takeIf { it.isNotBlank() } ?: return

        viewModelScope.launch {
            _isLoadingMore.value = true
            _loadMoreError.value = null
            try {
                chartsLoader(continuation)
                    .onSuccess { newPage ->
                        val nextContinuation = newPage.continuation?.takeIf {
                            it.isNotBlank() && it != continuation
                        }
                        _chartsPage.value = currentPage.copy(
                            sections = mergeChartSections(currentPage.sections, newPage.sections),
                            continuation = nextContinuation,
                        )
                    }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        reportException(e)
                        _loadMoreError.value = e.toUserFriendlyMessage()
                    }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                reportException(t)
                _loadMoreError.value = t.toUserFriendlyMessage()
            } finally {
                _isLoadingMore.value = false
            }
        }
    }

    companion object {
        /**
         * Merge chart sections stably by normalized section key while removing duplicate items by ID
         * within each section and discarding empty sections.
         */
        internal fun mergeChartSections(
            existing: List<ChartsPage.ChartSection>,
            incoming: List<ChartsPage.ChartSection>,
        ): List<ChartsPage.ChartSection> {
            val merged = LinkedHashMap<String, ChartsPage.ChartSection>()

            fun appendSection(section: ChartsPage.ChartSection) {
                val cleanItems = section.items.distinctBy { "${it::class.simpleName}_${it.id}" }
                if (cleanItems.isEmpty()) return
                val key = "${section.chartType.name}:${section.title.trim().lowercase()}"
                val prev = merged[key]
                if (prev == null) {
                    merged[key] = section.copy(items = cleanItems)
                } else {
                    val combined = (prev.items + cleanItems).distinctBy { "${it::class.simpleName}_${it.id}" }
                    merged[key] = prev.copy(items = combined)
                }
            }

            existing.forEach(::appendSection)
            incoming.forEach(::appendSection)
            return merged.values.toList()
        }
    }
}
