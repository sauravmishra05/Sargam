/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.pages.AlbumPage
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

internal fun SongEntity.hasLocalAlbumReference(): Boolean =
    isLocal || isDownloaded || dateDownload != null || liked

private suspend fun hasProtectedLocalSongReference(
    database: MusicDatabase,
    albumId: String,
): Boolean =
    database.albumSongs(albumId).first().any { it.song.hasLocalAlbumReference() } ||
        database.downloadedSongsBlocking().any { it.song.albumId == albumId } ||
        database.likedSongEntitiesByNameAsc().any { it.albumId == albumId } ||
        database.allSongs().first().any {
            it.song.albumId == albumId && it.song.hasLocalAlbumReference()
        }

/**
 * Deletes [album] after a remote NOT_FOUND error only when the album is neither marked local
 * nor still referenced by local, downloaded, or liked songs. Every check is repeated inside
 * the Room transaction immediately before deletion to prevent TOCTOU races.
 */
internal suspend fun deleteAlbumIfSafeOnNotFound(
    database: MusicDatabase,
    album: AlbumEntity,
    beforeTransaction: suspend () -> Unit = {},
): Boolean {
    if (album.isLocal) return false

    return withContext(Dispatchers.IO) {
        val currentAlbum = database.albumEntity(album.id) ?: return@withContext false
        if (currentAlbum.isLocal) return@withContext false
        if (hasProtectedLocalSongReference(database, album.id)) return@withContext false

        beforeTransaction()

        var deleted = false
        database.withTransaction {
            val latestAlbum = albumEntity(album.id) ?: return@withTransaction
            if (latestAlbum.isLocal) return@withTransaction
            if (hasProtectedLocalSongReference(this, album.id)) {
                return@withTransaction
            }
            delete(latestAlbum)
            deleted = true
        }
        deleted
    }
}

@HiltViewModel
class AlbumViewModel internal constructor(
    database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
    private val fetchAlbum: suspend (String) -> Result<AlbumPage>,
) : ViewModel() {
    @Inject
    constructor(
        database: MusicDatabase,
        savedStateHandle: SavedStateHandle,
    ) : this(
        database = database,
        savedStateHandle = savedStateHandle,
        fetchAlbum = { id -> YouTube.album(id) },
    )

    val albumId = savedStateHandle.get<String>("albumId").orEmpty()
    val playlistId = MutableStateFlow("")
    val albumWithSongs: StateFlow<com.metrolist.music.db.entities.AlbumWithSongs?> =
        if (albumId.isBlank()) {
            MutableStateFlow<com.metrolist.music.db.entities.AlbumWithSongs?>(null).asStateFlow()
        } else {
            database
                .albumWithSongs(albumId)
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)
        }
    var otherVersions = MutableStateFlow<List<AlbumItem>>(emptyList())

    init {
        if (albumId.isNotBlank()) {
            viewModelScope.launch {
                val album = database.album(albumId).first()
                fetchAlbum(albumId)
                    .onSuccess {
                        playlistId.value = it.album.playlistId
                        otherVersions.value = it.otherVersions
                        database.transaction {
                            if (album == null) {
                                insert(it)
                            } else {
                                update(album.album, it, album.artists)
                            }
                        }
                    }.onFailure {
                        reportException(it)
                        if (it.message?.contains("NOT_FOUND") == true) {
                            val currentAlbum =
                                withContext(Dispatchers.IO) {
                                    database.albumEntity(albumId) ?: album?.album
                                }
                            if (currentAlbum != null) {
                                deleteAlbumIfSafeOnNotFound(database, currentAlbum)
                            }
                        }
                    }
            }
        }
    }
}
