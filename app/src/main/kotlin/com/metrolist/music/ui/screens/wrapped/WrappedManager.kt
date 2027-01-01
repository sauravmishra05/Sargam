/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.wrapped

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.AccountInfo
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.PlaylistEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.time.Clock
import java.time.LocalDateTime
import java.util.UUID

sealed class PlaylistCreationState {
    object Idle : PlaylistCreationState()
    object Creating : PlaylistCreationState()
    object Success : PlaylistCreationState()
}

class WrappedManager(
    private val databaseDao: DatabaseDao,
    private val context: Context,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val accountInfoProvider: suspend () -> AccountInfo? = { YouTube.accountInfo().getOrNull() },
) {
    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val prepareMutex = Mutex()

    private val _state = MutableStateFlow(
        WrappedConstants.resolveWrappedYear(clock).let { initialYear ->
            WrappedState(
                year = initialYear,
                dateRangeText = WrappedConstants.formatDateRange(initialYear),
            )
        }
    )
    val state = _state.asStateFlow()

    fun createPlaylist(imageResName: String) {
        if (_state.value.playlistCreationState != PlaylistCreationState.Idle) return

        val targetYear = _state.value.year
        _state.update { it.copy(playlistCreationState = PlaylistCreationState.Creating) }
        scope.launch {
            try {
                val created = withContext(ioDispatcher) {
                    val (fromTimestamp, toTimestamp) = WrappedConstants.yearDateRange(targetYear)
                    val allSongs = databaseDao.mostPlayedSongsStats(fromTimestamp, toTimeStamp = toTimestamp, limit = -1).first()
                    if (allSongs.isEmpty()) {
                        return@withContext false
                    }

                    val playlistId = UUID.randomUUID().toString()
                    var thumbnailUrl: String? = null
                    val drawableId = context.resources.getIdentifier(imageResName, "drawable", context.packageName)
                    if (drawableId != 0) {
                        val bitmap = BitmapFactory.decodeResource(context.resources, drawableId)
                        if (bitmap != null) {
                            val file = File(context.cacheDir, "$playlistId.png")
                            FileOutputStream(file).use {
                                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            thumbnailUrl = file.toURI().toString()
                        }
                    }

                    val newPlaylist = PlaylistEntity(
                        id = playlistId,
                        name = WrappedConstants.playlistName(targetYear),
                        thumbnailUrl = thumbnailUrl,
                        bookmarkedAt = LocalDateTime.now(clock),
                        isEditable = true
                    )
                    databaseDao.insert(newPlaylist)

                    val createdPlaylist = databaseDao.playlist(playlistId).first()
                    if (createdPlaylist != null) {
                        val songIds = allSongs.map { it.id to null }
                        databaseDao.addSongsToPlaylist(createdPlaylist, songIds)
                        true
                    } else {
                        Timber.tag("WrappedManager")
                            .e("Failed to retrieve created playlist with id: $playlistId")
                        false
                    }
                }
                _state.update {
                    it.copy(
                        playlistCreationState = if (created) PlaylistCreationState.Success else PlaylistCreationState.Idle
                    )
                }
            } catch (e: Exception) {
                Timber.tag("WrappedManager").e(e, "Error saving wrapped playlist")
                _state.update { it.copy(playlistCreationState = PlaylistCreationState.Idle) }
            }
        }
    }

    private suspend fun generatePlaylistMap(year: Int) {
        val topSongs = _state.value.topSongs
        val topArtists = _state.value.topArtists
        if (topSongs.isEmpty()) {
            Timber.tag("WrappedManager").w("Cannot generate playlist map, top songs list is empty.")
            _state.update { it.copy(trackMap = emptyMap()) }
            return
        }

        withContext(ioDispatcher) {
            val playlistMap = mutableMapOf<WrappedScreenType, String>()

            // Intro Part: Random song from ranks 6-30 when available, otherwise fallback safely
            val introSongPool = topSongs.drop(5)
            val introSong = introSongPool.randomOrNull()?.id ?: topSongs.last().id
            playlistMap[WrappedScreenType.Welcome] = introSong
            playlistMap[WrappedScreenType.MinutesTease] = introSong
            playlistMap[WrappedScreenType.MinutesReveal] = introSong

            // Music Part: Top 1 song
            val topSong = topSongs.first()
            playlistMap[WrappedScreenType.TotalSongs] = topSong.id
            playlistMap[WrappedScreenType.TopSongReveal] = topSong.id
            playlistMap[WrappedScreenType.Top5Songs] = topSong.id

            // Album Part: Random song from top album
            val topAlbum = _state.value.topAlbum
            val albumSong = topAlbum?.let { album ->
                val albumSongs = databaseDao.albumSongs(album.id).first()
                albumSongs.randomOrNull()?.id
            } ?: topSong.id // Fallback to top song if no album songs
            playlistMap[WrappedScreenType.TotalAlbums] = albumSong
            playlistMap[WrappedScreenType.TopAlbumReveal] = albumSong
            playlistMap[WrappedScreenType.Top5Albums] = albumSong

            // Artist Part: Top artist's song ordered by actual play time descending
            val topArtist = topArtists.firstOrNull()
            val (fromTimestamp, toTimestamp) = WrappedConstants.yearDateRange(year)

            val artistSong = topArtist?.let { artist ->
                val artistTopSongs = databaseDao.mostPlayedSongsByArtist(
                    artistId = artist.id,
                    fromTimeStamp = fromTimestamp,
                    toTimeStamp = toTimestamp
                ).first()
                if (artistTopSongs.isNotEmpty()) {
                    val artistTopSong = artistTopSongs.first()
                    if (artistTopSong.id == topSong.id) {
                        artistTopSongs.getOrNull(1)?.id
                            ?: artistTopSongs.filter { it.id != topSong.id }.randomOrNull()?.id
                            ?: artistTopSong.id
                    } else {
                        artistTopSong.id
                    }
                } else {
                    // Data anomaly: Fallback to the user's top song.
                    topSong.id
                }
            } ?: topSong.id // Fallback if no top artist.
            playlistMap[WrappedScreenType.TotalArtists] = artistSong
            playlistMap[WrappedScreenType.TopArtistReveal] = artistSong
            playlistMap[WrappedScreenType.Top5Artists] = artistSong

            // End Part: Safely pick from ranks 3-5 when available, otherwise fallback safely
            val endSongPool = topSongs.drop(2).take(3)
            val endSong = endSongPool.randomOrNull()?.id
                ?: topSongs.getOrNull(2)?.id
                ?: topSongs.last().id
            playlistMap[WrappedScreenType.Playlist] = endSong
            playlistMap[WrappedScreenType.Conclusion] = "2-p9DM2Xvsc"

            Timber.tag("WrappedManager").d("Generated Playlist Map: $playlistMap")
            _state.update { it.copy(trackMap = playlistMap) }
        }
    }

    suspend fun prepare(
        year: Int = WrappedConstants.resolveWrappedYear(clock),
        forceRefresh: Boolean = false,
    ) {
        prepareMutex.withLock {
            val currentState = _state.value
            if (currentState.isDataReady && currentState.year == year && !forceRefresh) return

            Timber.tag("WrappedManager").d("Starting Wrapped data preparation for year %d", year)
            val (fromTimestamp, toTimestamp) = WrappedConstants.yearDateRange(year)

            withContext(ioDispatcher) {
                val accountInfoDeferred = async { runCatching { accountInfoProvider() }.getOrNull() }
                val topSongsDeferred = async { databaseDao.mostPlayedSongsStats(fromTimestamp, toTimeStamp = toTimestamp, limit = 30).first() }
                val topArtistsDeferred = async { databaseDao.mostPlayedArtists(fromTimestamp, toTimeStamp = toTimestamp, limit = 5).first() }
                val topAlbumsDeferred = async { databaseDao.mostPlayedAlbums(fromTimestamp, toTimeStamp = toTimestamp, limit = 5).first() }
                val uniqueSongCountDeferred = async { databaseDao.getUniqueSongCountInRange(fromTimestamp, toTimestamp).first() }
                val uniqueArtistCountDeferred = async { databaseDao.getUniqueArtistCountInRange(fromTimestamp, toTimestamp).first() }
                val uniqueAlbumCountDeferred = async { databaseDao.getUniqueAlbumCountInRange(fromTimestamp, toTimestamp).first() }
                val totalPlayTimeMsDeferred = async { databaseDao.getTotalPlayTimeInRange(fromTimestamp, toTimestamp).first() ?: 0L }

                val accountInfo = accountInfoDeferred.await()
                val topSongsResult = topSongsDeferred.await()
                val topArtistsResult = topArtistsDeferred.await()
                val topAlbumsResult = topAlbumsDeferred.await()
                val uniqueSongCount = uniqueSongCountDeferred.await()
                val uniqueArtistCount = uniqueArtistCountDeferred.await()
                val totalAlbums = uniqueAlbumCountDeferred.await()
                val totalPlayTimeMs = totalPlayTimeMsDeferred.await().coerceAtLeast(0L)

                _state.update {
                    it.copy(
                        year = year,
                        dateRangeText = WrappedConstants.formatDateRange(year),
                        accountInfo = accountInfo,
                        topSongs = topSongsResult,
                        topArtists = topArtistsResult,
                        top5Albums = topAlbumsResult,
                        topAlbum = topAlbumsResult.firstOrNull(),
                        uniqueSongCount = uniqueSongCount,
                        uniqueArtistCount = uniqueArtistCount,
                        totalAlbums = totalAlbums,
                        totalMinutes = totalPlayTimeMs / 60_000L,
                        playlistCreationState = if (it.year != year) PlaylistCreationState.Idle else it.playlistCreationState,
                    )
                }
            }

            generatePlaylistMap(year)
            _state.update { it.copy(isDataReady = true) }
            Timber.tag("WrappedManager").d("Wrapped data preparation finished for year %d", year)
        }
    }

    fun dispose() {
        scope.coroutineContext.cancelChildren()
    }
}
