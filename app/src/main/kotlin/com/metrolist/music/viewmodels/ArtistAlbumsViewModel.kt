/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Album
import com.metrolist.music.db.entities.Artist
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class ArtistAlbumsViewModel @Inject constructor(
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val artistId = savedStateHandle.get<String>("artistId").orEmpty()
    val artist: StateFlow<Artist?> =
        if (artistId.isBlank()) {
            MutableStateFlow<Artist?>(null).asStateFlow()
        } else {
            database.artist(artistId)
                .stateIn(viewModelScope, SharingStarted.Lazily, null)
        }

    val albums: StateFlow<List<Album>> =
        if (artistId.isBlank()) {
            MutableStateFlow<List<Album>>(emptyList()).asStateFlow()
        } else {
            database.artistAlbumsPreview(artistId)
                .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
        }
}
