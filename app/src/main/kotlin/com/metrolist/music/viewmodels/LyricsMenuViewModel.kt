/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.lyrics.LyricsResult
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@HiltViewModel
class LyricsMenuViewModel internal constructor(
    private val lyricsHelper: LyricsHelper,
    val database: MusicDatabase,
    private val networkConnectivity: NetworkConnectivityObserver,
    private val ioDispatcher: CoroutineDispatcher,
    private val fetchAllLyrics: suspend (
        mediaId: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
        callback: (LyricsResult) -> Unit,
    ) -> Unit,
) : ViewModel() {
    @Inject
    constructor(
        lyricsHelper: LyricsHelper,
        database: MusicDatabase,
        networkConnectivity: NetworkConnectivityObserver,
    ) : this(
        lyricsHelper = lyricsHelper,
        database = database,
        networkConnectivity = networkConnectivity,
        ioDispatcher = Dispatchers.IO,
        fetchAllLyrics = { mediaId, title, artist, duration, album, callback ->
            lyricsHelper.getAllLyrics(mediaId, title, artist, duration, album, callback)
        },
    )

    private var job: Job? = null
    private var refetchJob: Job? = null
    private val searchRequestId = AtomicLong(0L)
    val results = MutableStateFlow(emptyList<LyricsResult>())
    val isLoading = MutableStateFlow(false)

    private val _isNetworkAvailable = MutableStateFlow(false)
    val isNetworkAvailable: StateFlow<Boolean> = _isNetworkAvailable.asStateFlow()

    private val _currentSong = mutableStateOf<Song?>(null)
    val currentSong: State<Song?> = _currentSong

    init {
        viewModelScope.launch {
            networkConnectivity.networkStatus.collect { isConnected ->
                _isNetworkAvailable.value = isConnected
            }
        }

        _isNetworkAvailable.value = try {
            networkConnectivity.isCurrentlyConnected()
        } catch (e: Exception) {
            true // Assume connected as fallback
        }
    }

    fun setCurrentSong(song: Song) {
        _currentSong.value = song
    }

    fun search(
        mediaId: String,
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
    ) {
        val requestId = searchRequestId.incrementAndGet()
        job?.cancel()
        results.value = emptyList()
        isLoading.value = true
        job =
            viewModelScope.launch(ioDispatcher) {
                try {
                    fetchAllLyrics(mediaId, title, artist, duration, album) { result ->
                        if (searchRequestId.get() == requestId) {
                            results.update {
                                it + result
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportException(e)
                } finally {
                    if (searchRequestId.get() == requestId) {
                        isLoading.value = false
                        job = null
                    }
                }
            }
    }

    fun cancelSearch() {
        searchRequestId.incrementAndGet()
        job?.cancel()
        job = null
        isLoading.value = false
    }

    override fun onCleared() {
        cancelSearch()
    }

    fun refetchLyrics(
        mediaMetadata: MediaMetadata,
        lyricsEntity: LyricsEntity?,
    ) {
        refetchJob?.cancel()
        refetchJob =
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (lyricsEntity != null) {
                        database.query {
                            delete(lyricsEntity)
                        }
                    }
                    val lyricsWithProvider = lyricsHelper.getLyrics(mediaMetadata)
                    database.query {
                        upsert(
                            LyricsEntity(
                                mediaMetadata.id,
                                lyricsWithProvider.lyrics,
                                lyricsWithProvider.provider,
                            ),
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportException(e)
                }
            }
    }
}
