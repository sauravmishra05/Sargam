/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.MyTopFilter
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Song
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDateTime
import javax.inject.Inject

sealed interface TopPlaylistUiState {
    data object Loading : TopPlaylistUiState

    data class Success(val songs: List<Song>) : TopPlaylistUiState

    data class Error(val throwable: Throwable, val message: String?) : TopPlaylistUiState
}

internal fun resolveTopPlaylistLimit(rawTop: Any?): Int {
    val parsed =
        when (rawTop) {
            is Number -> rawTop.toInt()
            is String -> rawTop.trim().toIntOrNull()
            else -> null
        }
    return parsed?.takeIf { it > 0 } ?: TopPlaylistViewModel.DEFAULT_TOP_LIMIT
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun buildTopPlaylistUiStateFlow(
    topPeriod: Flow<MyTopFilter>,
    hideVideoSongsFlow: Flow<Boolean>,
    retryTrigger: Flow<Int>,
    mostPlayedSongsProvider: (fromTimeStamp: LocalDateTime, limit: Int, toTimeStamp: LocalDateTime) -> Flow<List<Song>>,
    topLimit: Int,
): Flow<TopPlaylistUiState> =
    combine(
        topPeriod,
        hideVideoSongsFlow.distinctUntilChanged(),
        retryTrigger,
    ) { period, hideVideoSongs, _ -> period to hideVideoSongs }
        .flatMapLatest { (period, hideVideoSongs) ->
            val now = LocalDateTime.now()
            mostPlayedSongsProvider(
                period.toLocalDateTime(),
                topLimit,
                now,
            ).map<List<Song>, TopPlaylistUiState> { songs ->
                val filteredSongs =
                    if (hideVideoSongs) songs.filter { !it.song.isVideo } else songs
                TopPlaylistUiState.Success(filteredSongs)
            }.onStart {
                emit(TopPlaylistUiState.Loading)
            }.catch { error ->
                if (error is CancellationException) throw error
                reportException(error)
                emit(TopPlaylistUiState.Error(error, error.localizedMessage))
            }
        }

@HiltViewModel
class TopPlaylistViewModel
@Inject
constructor(
    @ApplicationContext context: Context,
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val topLimit: Int = resolveTopPlaylistLimit(savedStateHandle.get<Any?>("top"))
    val top: String = topLimit.toString()

    val topPeriod = MutableStateFlow(MyTopFilter.ALL_TIME)
    private val retryTrigger = MutableStateFlow(0)

    val uiState: StateFlow<TopPlaylistUiState> =
        buildTopPlaylistUiStateFlow(
            topPeriod = topPeriod,
            hideVideoSongsFlow =
                context.dataStore.data
                    .catch { error ->
                        if (error is CancellationException) throw error
                        reportException(error)
                        emit(emptyPreferences())
                    }.map { it[HideVideoSongsKey] ?: false },
            retryTrigger = retryTrigger,
            mostPlayedSongsProvider = { fromTimeStamp, limit, toTimeStamp ->
                database.mostPlayedSongs(
                    fromTimeStamp = fromTimeStamp,
                    limit = limit,
                    offset = 0,
                    toTimeStamp = toTimeStamp,
                )
            },
            topLimit = topLimit,
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TopPlaylistUiState.Loading)

    val topSongs: StateFlow<List<Song>> =
        uiState
            .map { state -> (state as? TopPlaylistUiState.Success)?.songs ?: emptyList() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun retry() {
        retryTrigger.value += 1
    }

    companion object {
        const val DEFAULT_TOP_LIMIT = 50
    }
}
