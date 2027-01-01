/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.filterExplicit
import com.metrolist.innertube.models.filterVideoSongs
import com.metrolist.innertube.pages.HomePage
import com.metrolist.innertube.pages.PlaylistPage
import com.metrolist.innertube.pages.SearchResult
import com.metrolist.music.R
import com.metrolist.music.auth.UserSessionDataManager
import com.metrolist.music.constants.AndroidAutoSearchLocalLimitKey
import com.metrolist.music.constants.AndroidAutoSectionsOrderKey
import com.metrolist.music.constants.AndroidAutoYouTubePlaylistsKey
import com.metrolist.music.constants.AutoRadioQueueKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.MediaSessionConstants
import com.metrolist.music.constants.PersistentQueueKey
import com.metrolist.music.constants.SongSortType
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.extensions.toQueue
import com.metrolist.music.extensions.toggleRepeatMode
import com.metrolist.music.models.PersistQueue
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.ui.screens.settings.AndroidAutoSection
import com.metrolist.music.ui.screens.settings.deserializeSections
import com.metrolist.music.ui.screens.settings.serializeSections
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.getArtistSeparator
import com.metrolist.music.utils.joinToArtistString
import com.metrolist.music.utils.reportException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ObjectInputStream
import javax.inject.Inject

internal interface AndroidAutoYouTubeProvider {
    suspend fun home(continuation: String?): Result<HomePage>

    suspend fun playlist(playlistId: String): Result<PlaylistPage>

    suspend fun searchSongs(query: String): Result<SearchResult>

    suspend fun getRadioQueue(
        song: com.metrolist.music.models.MediaMetadata,
        hideExplicit: Boolean,
        hideVideoSongs: Boolean,
    ): Pair<Queue, Queue.Status?>
}

private object DefaultAndroidAutoYouTubeProvider : AndroidAutoYouTubeProvider {
    override suspend fun home(continuation: String?): Result<HomePage> = YouTube.home(continuation)

    override suspend fun playlist(playlistId: String): Result<PlaylistPage> = YouTube.playlist(playlistId)

    override suspend fun searchSongs(query: String): Result<SearchResult> =
        YouTube.search(query, YouTube.SearchFilter.FILTER_SONG)

    override suspend fun getRadioQueue(
        song: com.metrolist.music.models.MediaMetadata,
        hideExplicit: Boolean,
        hideVideoSongs: Boolean,
    ): Pair<Queue, Queue.Status?> {
        val radioQueue = YouTubeQueue.radio(song)
        val status = runCatching {
            withContext(Dispatchers.IO) {
                radioQueue
                    .getInitialStatus()
                    .filterExplicit(hideExplicit)
                    .filterVideoSongs(hideVideoSongs)
            }
        }.getOrNull()
        return radioQueue to status
    }
}

@OptIn(UnstableApi::class)
class MediaLibrarySessionCallback private constructor(
    val context: Context,
    val database: MusicDatabase,
    initialDownloadsProvider: () -> Map<String, Download>,
    @Suppress("unused") val downloadUtil: DownloadUtil? = null,
    private val isAuthenticatedProvider: () -> Boolean = { true },
) : MediaLibrarySession.Callback {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        database: MusicDatabase,
        downloadUtil: DownloadUtil,
        userSessionDataManager: UserSessionDataManager,
    ) : this(
        context = context,
        database = database,
        initialDownloadsProvider = { downloadUtil.downloads.value },
        downloadUtil = downloadUtil,
        isAuthenticatedProvider = { userSessionDataManager.hasActiveWorkspace },
    )

    internal constructor(
        context: Context,
        database: MusicDatabase,
        downloadsProvider: () -> Map<String, Download> = { emptyMap() },
        isAuthenticatedProvider: () -> Boolean = { true },
    ) : this(
        context = context,
        database = database,
        initialDownloadsProvider = downloadsProvider,
        downloadUtil = null,
        isAuthenticatedProvider = isAuthenticatedProvider,
    )

    private val callbackExceptionHandler = CoroutineExceptionHandler { _, t ->
        Timber.tag("MediaLibCallback").w(t, "Exception in session callback")
    }
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + callbackExceptionHandler)
    lateinit var service: MusicService
    var toggleLike: () -> Unit = {}
    var toggleStartRadio: () -> Unit = {}
    var toggleLibrary: () -> Unit = {}
    var addToTargetPlaylist: () -> Unit = {}

    internal var youtubeProvider: AndroidAutoYouTubeProvider = DefaultAndroidAutoYouTubeProvider
    internal var downloadsProvider: () -> Map<String, Download> = initialDownloadsProvider

    private data class CachedSearchResult(
        val items: List<MediaItem>,
        val timestampMs: Long,
    )

    private val searchCacheLock = Any()
    private val searchCache = object : LinkedHashMap<String, CachedSearchResult>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearchResult>?): Boolean =
            size > SEARCH_CACHE_MAX_ENTRIES
    }

    fun release() {
        scope.cancel()
        synchronized(searchCacheLock) {
            searchCache.clear()
        }
        toggleLike = {}
        toggleStartRadio = {}
        toggleLibrary = {}
        addToTargetPlaylist = {}
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val connectionResult = super.onConnect(session, controller)
        return MediaSession.ConnectionResult.accept(
            connectionResult.availableSessionCommands
                .buildUpon()
                .add(MediaSessionConstants.CommandToggleLike)
                .add(MediaSessionConstants.CommandToggleStartRadio)
                .add(MediaSessionConstants.CommandToggleLibrary)
                .add(MediaSessionConstants.CommandToggleShuffle)
                .add(MediaSessionConstants.CommandToggleRepeatMode)
                .add(MediaSessionConstants.CommandAddToTargetPlaylist)
                .build(),
            connectionResult.availablePlayerCommands
                .buildUpon()
                .add(Player.COMMAND_PLAY_PAUSE)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_BACK)
                .add(Player.COMMAND_SEEK_FORWARD)
                .add(Player.COMMAND_SET_REPEAT_MODE)
                .add(Player.COMMAND_SET_SHUFFLE_MODE)
                .add(Player.COMMAND_STOP)
                .build(),
        )
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val resultCode = when (customCommand.customAction) {
            MediaSessionConstants.ACTION_TOGGLE_LIKE -> {
                toggleLike()
                SessionResult.RESULT_SUCCESS
            }

            MediaSessionConstants.ACTION_TOGGLE_START_RADIO -> {
                toggleStartRadio()
                SessionResult.RESULT_SUCCESS
            }

            MediaSessionConstants.ACTION_TOGGLE_LIBRARY -> {
                toggleLibrary()
                SessionResult.RESULT_SUCCESS
            }

            MediaSessionConstants.ACTION_TOGGLE_SHUFFLE -> {
                session.player.shuffleModeEnabled = !session.player.shuffleModeEnabled
                SessionResult.RESULT_SUCCESS
            }

            MediaSessionConstants.ACTION_TOGGLE_REPEAT_MODE -> {
                session.player.toggleRepeatMode()
                SessionResult.RESULT_SUCCESS
            }

            MediaSessionConstants.ACTION_ADD_TO_TARGET_PLAYLIST -> {
                addToTargetPlaylist()
                SessionResult.RESULT_SUCCESS
            }

            else -> SessionError.ERROR_NOT_SUPPORTED
        }
        return Futures.immediateFuture(SessionResult(resultCode))
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> =
        scope.future(Dispatchers.IO) {
            if (!isAuthenticatedProvider()) {
                return@future MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
            }
            if (::service.isInitialized) {
                val activeResult = withContext(Dispatchers.Main) {
                    val count = service.player.mediaItemCount
                    if (count > 0) {
                        val activeItems = List(count) { index -> service.player.getMediaItemAt(index) }
                        val safeIndex = service.player.currentMediaItemIndex.coerceIn(0, activeItems.lastIndex)
                        val safePos = service.player.currentPosition.coerceAtLeast(0L)
                        if (isForPlayback) {
                            MediaItemsWithStartPosition(activeItems, safeIndex, safePos)
                        } else {
                            MediaItemsWithStartPosition(listOf(activeItems[safeIndex]), 0, safePos)
                        }
                    } else {
                        null
                    }
                }
                if (activeResult != null) return@future activeResult
            }

            if (context.dataStore.get(PersistentQueueKey, true)) {
                val queueFile = context.filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE)
                if (queueFile.exists()) {
                    val restored = runCatching {
                        queueFile.inputStream().use { fis ->
                            ObjectInputStream(fis).use { oos ->
                                oos.readObject() as PersistQueue
                            }
                        }
                    }.getOrNull()

                    if (restored != null && restored.items.isNotEmpty()) {
                        val mediaItems = restored.items
                            .filter { it.id.isNotBlank() }
                            .map { it.toMediaItem() }
                            .distinctBy { it.mediaId }
                        if (mediaItems.isNotEmpty()) {
                            val safeIndex = restored.mediaItemIndex.coerceIn(0, mediaItems.lastIndex)
                            val safePosition = restored.position.coerceAtLeast(0L)
                            if (isForPlayback && ::service.isInitialized) {
                                withContext(Dispatchers.Main) {
                                    service.adoptQueue(restored.toQueue(), restored.title, mediaItems.size)
                                }
                            }
                            return@future if (isForPlayback) {
                                MediaItemsWithStartPosition(mediaItems, safeIndex, safePosition)
                            } else {
                                MediaItemsWithStartPosition(listOf(mediaItems[safeIndex]), 0, safePosition)
                            }
                        }
                    }
                }
            }

            val fallbackSongs = database.likedSongs(SongSortType.CREATE_DATE, descending = true).first()
                .ifEmpty { database.songsByCreateDateAsc().first() }
                .distinctBy { it.id }

            if (fallbackSongs.isEmpty()) {
                return@future MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
            }

            val fallbackItems = fallbackSongs.map { it.toMediaItem() }
            if (isForPlayback && ::service.isInitialized) {
                withContext(Dispatchers.Main) {
                    service.adoptQueue(
                        ListQueue(
                            title = context.getString(R.string.app_name),
                            items = fallbackItems,
                        ),
                        title = context.getString(R.string.app_name),
                        initialQueueSize = fallbackItems.size,
                    )
                }
            }
            if (isForPlayback) {
                MediaItemsWithStartPosition(fallbackItems, 0, C.TIME_UNSET)
            } else {
                MediaItemsWithStartPosition(listOf(fallbackItems.first()), 0, C.TIME_UNSET)
            }
        }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val rootExtras = (params?.extras?.let(::Bundle) ?: Bundle()).apply {
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
        }
        val resultParams = LibraryParams.Builder()
            .setRecent(params?.isRecent == true)
            .setOffline(params?.isOffline == true)
            .setSuggested(params?.isSuggested == true)
            .setExtras(rootExtras)
            .build()

        return Futures.immediateFuture(
            LibraryResult.ofItem(
                buildRootMediaItem(),
                resultParams,
            ),
        )
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        scope.future(Dispatchers.IO) {
            if (!isAuthenticatedProvider() || parentId.isBlank()) {
                return@future LibraryResult.ofItemList(emptyList(), params)
            }
            try {
                val allChildren: List<MediaItem> = when (parentId) {
                    MusicService.ROOT -> buildRootChildren()

                    MusicService.SONG -> database.songsByCreateDateAsc().first()
                        .distinctBy { it.id }
                        .map { it.toBrowsableTreeSongItem(parentId) }

                    MusicService.ARTIST -> database.artistsByCreateDateAsc().first()
                        .distinctBy { it.id }
                        .map { artist ->
                            browsableMediaItem(
                                "${MusicService.ARTIST}/${artist.id}",
                                artist.artist.name,
                                context.resources.getQuantityString(
                                    R.plurals.n_song,
                                    artist.songCount,
                                    artist.songCount,
                                ),
                                artist.artist.thumbnailUrl?.toUri(),
                                MediaMetadata.MEDIA_TYPE_ARTIST,
                            )
                        }

                    MusicService.ALBUM -> database.albumsByCreateDateAsc().first()
                        .distinctBy { it.id }
                        .map { album ->
                            browsableMediaItem(
                                "${MusicService.ALBUM}/${album.id}",
                                album.album.title,
                                album.artists.joinToArtistString(getArtistSeparator(context)) { it.name },
                                album.album.thumbnailUrl?.toUri(),
                                MediaMetadata.MEDIA_TYPE_ALBUM,
                            )
                        }

                    MusicService.PLAYLIST -> buildPlaylistFolderChildren()

                    MusicService.YOUTUBE_PLAYLIST -> buildYouTubeMixesChildren()

                    else -> when {
                        parentId.startsWith("${MusicService.ARTIST}/") -> {
                            val artistId = parentId.removePrefix("${MusicService.ARTIST}/")
                            database.artistSongsByCreateDateAsc(artistId).first()
                                .distinctBy { it.id }
                                .map { it.toBrowsableTreeSongItem(parentId) }
                        }

                        parentId.startsWith("${MusicService.ALBUM}/") -> {
                            val albumId = parentId.removePrefix("${MusicService.ALBUM}/")
                            database.albumWithSongs(albumId).first()?.songs.orEmpty()
                                .distinctBy { it.id }
                                .map { it.toBrowsableTreeSongItem(parentId) }
                        }

                        parentId.startsWith("${MusicService.PLAYLIST}/") -> {
                            val playlistId = parentId.removePrefix("${MusicService.PLAYLIST}/")
                            val songs = loadLocalPlaylistSongs(playlistId).distinctBy { it.id }
                            if (songs.isEmpty()) {
                                emptyList()
                            } else {
                                listOf(shuffleActionItem(parentId)) +
                                    songs.map { it.toBrowsableTreeSongItem(parentId) }
                            }
                        }

                        parentId.startsWith("${MusicService.YOUTUBE_PLAYLIST}/") -> {
                            val playlistId = parentId.removePrefix("${MusicService.YOUTUBE_PLAYLIST}/")
                            val songs = loadYouTubePlaylistSongs(playlistId).distinctBy { it.id }
                            if (songs.isEmpty()) {
                                emptyList()
                            } else {
                                listOf(shuffleActionItem(parentId)) +
                                    songs.map { it.toBrowsableTreeSongItem(parentId) }
                            }
                        }

                        else -> emptyList()
                    }
                }
                LibraryResult.ofItemList(paginate(allChildren, page, pageSize), params)
            } catch (e: Exception) {
                reportException(e)
                LibraryResult.ofItemList(emptyList(), params)
            }
        }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        scope.future(Dispatchers.IO) {
            if (!isAuthenticatedProvider()) {
                return@future LibraryResult.ofError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED)
            }
            if (mediaId.isBlank()) {
                return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
            try {
                resolveLibraryItem(mediaId)?.let {
                    LibraryResult.ofItem(it, null)
                } ?: LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            } catch (e: Exception) {
                reportException(e)
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> {
        if (!isAuthenticatedProvider()) {
            session.notifySearchResultChanged(browser, query, 0, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) {
            return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
        }
        return scope.future(Dispatchers.IO) {
            try {
                val results = getOrBuildSearchItems(trimmedQuery, forceRefresh = true)
                session.notifySearchResultChanged(browser, query, results.size, params)
                LibraryResult.ofVoid()
            } catch (e: Exception) {
                reportException(e)
                session.notifySearchResultChanged(browser, query, 0, params)
                LibraryResult.ofVoid()
            }
        }
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        scope.future(Dispatchers.IO) {
            if (!isAuthenticatedProvider()) {
                return@future LibraryResult.ofItemList(emptyList(), params)
            }
            val trimmedQuery = query.trim()
            if (trimmedQuery.isEmpty()) {
                return@future LibraryResult.ofItemList(emptyList(), params)
            }
            try {
                val results = getOrBuildSearchItems(trimmedQuery, forceRefresh = false)
                LibraryResult.ofItemList(paginate(results, page, pageSize), params)
            } catch (e: Exception) {
                reportException(e)
                LibraryResult.ofItemList(emptyList(), params)
            }
        }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<List<MediaItem>> =
        scope.future(Dispatchers.IO) {
            if (!isAuthenticatedProvider() || mediaItems.isEmpty()) return@future emptyList()
            val resolved = mediaItems.mapNotNull { item ->
                if (item.localConfiguration != null) {
                    item
                } else {
                    resolvePlayableMediaItem(item.mediaId)
                }
            }.distinctBy { it.mediaId }
            resolved
        }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> =
        scope.future(Dispatchers.IO) {
            val emptyResult = MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
            if (!isAuthenticatedProvider()) return@future emptyResult
            val firstItem = mediaItems.firstOrNull() ?: return@future emptyResult

            val voiceQuery = firstItem.requestMetadata.searchQuery?.trim().orEmpty()
            val requestExtras = firstItem.requestMetadata.extras

            if (voiceQuery.isNotEmpty() || hasVoiceSearchExtras(requestExtras)) {
                return@future handleSearchPlayback(
                    rawQuery = voiceQuery,
                    selectedSongId = "",
                    isVoiceSearch = true,
                    extras = requestExtras,
                )
            }

            if (mediaItems.all { it.localConfiguration != null }) {
                return@future MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
            }

            val parsed = parseMediaId(firstItem.mediaId) ?: return@future emptyResult
            when (parsed.root) {
                MusicService.SONG -> {
                    val songId = parsed.itemId ?: return@future emptyResult
                    val allSongs = database.songsByCreateDateAsc().first().distinctBy { it.id }
                    if (allSongs.isEmpty()) return@future emptyResult
                    val index = allSongs.indexOfFirst { it.id == songId }
                    val queueItems = if (index != -1) {
                        allSongs.map { it.toMediaItem() }
                    } else {
                        val fallback = database.song(songId).first() ?: return@future emptyResult
                        listOf(fallback.toMediaItem())
                    }
                    val resolvedIndex = if (index != -1) index else 0
                    adoptListQueue(context.getString(R.string.songs), queueItems)
                    MediaItemsWithStartPosition(queueItems, resolvedIndex, startPositionMs)
                }

                MusicService.ARTIST -> {
                    val artistId = parsed.containerId ?: return@future emptyResult
                    val songId = parsed.itemId ?: return@future emptyResult
                    val songs = database.artistSongsByCreateDateAsc(artistId).first().distinctBy { it.id }
                    if (songs.isEmpty()) return@future emptyResult
                    val index = songs.indexOfFirst { it.id == songId }.let {
                        if (it != -1) it else 0
                    }
                    val queueItems = songs.map { it.toMediaItem() }
                    val artistName = database.artist(artistId).first()?.artist?.name
                        ?: context.getString(R.string.artists)
                    adoptListQueue(artistName, queueItems)
                    MediaItemsWithStartPosition(queueItems, index, startPositionMs)
                }

                MusicService.ALBUM -> {
                    val albumId = parsed.containerId ?: return@future emptyResult
                    val songId = parsed.itemId ?: return@future emptyResult
                    val albumWithSongs = database.albumWithSongs(albumId).first() ?: return@future emptyResult
                    val songs = albumWithSongs.songs.distinctBy { it.id }
                    if (songs.isEmpty()) return@future emptyResult
                    val index = songs.indexOfFirst { it.id == songId }.let {
                        if (it != -1) it else 0
                    }
                    val queueItems = songs.map { it.toMediaItem() }
                    adoptListQueue(albumWithSongs.album.title, queueItems)
                    MediaItemsWithStartPosition(queueItems, index, startPositionMs)
                }

                MusicService.PLAYLIST -> {
                    val playlistId = parsed.containerId ?: return@future emptyResult
                    val songId = parsed.itemId ?: return@future emptyResult
                    val songs = loadLocalPlaylistSongs(playlistId).distinctBy { it.id }
                    if (songs.isEmpty()) return@future emptyResult

                    val playlistTitle = resolveLocalPlaylistTitle(playlistId)
                    if (songId == MusicService.SHUFFLE_ACTION) {
                        val queueItems = songs.shuffled().map { it.toMediaItem() }
                        adoptListQueue(playlistTitle, queueItems)
                        MediaItemsWithStartPosition(queueItems, 0, C.TIME_UNSET)
                    } else {
                        val index = songs.indexOfFirst { it.id == songId }
                        val queueItems = if (index != -1) {
                            songs.map { it.toMediaItem() }
                        } else {
                            val fallback = database.song(songId).first()
                            if (fallback != null) {
                                listOf(fallback.toMediaItem())
                            } else {
                                songs.map { it.toMediaItem() }
                            }
                        }
                        val resolvedIndex = if (index != -1) index else 0
                        adoptListQueue(playlistTitle, queueItems)
                        MediaItemsWithStartPosition(queueItems, resolvedIndex, startPositionMs)
                    }
                }

                MusicService.YOUTUBE_PLAYLIST -> {
                    val playlistId = parsed.containerId ?: return@future emptyResult
                    val songId = parsed.itemId ?: return@future emptyResult

                    val playlistPage = try {
                        youtubeProvider.playlist(playlistId).getOrNull()
                    } catch (e: Exception) {
                        reportException(e)
                        null
                    }
                    val hideExplicit = context.dataStore.get(HideExplicitKey, false)
                    val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
                    val songs = playlistPage?.songs
                        ?.take(YOUTUBE_PLAYLIST_MAX_SONGS)
                        ?.filterExplicit(hideExplicit)
                        ?.filterVideoSongs(hideVideoSongs)
                        ?.distinctBy { it.id }
                        ?.map { it.toMediaItem() }
                        ?: emptyList()

                    if (songs.isEmpty()) return@future emptyResult

                    val title = playlistPage?.playlist?.title ?: context.getString(R.string.mixes)
                    if (songId == MusicService.SHUFFLE_ACTION) {
                        val shuffled = songs.shuffled()
                        adoptListQueue(title, shuffled)
                        MediaItemsWithStartPosition(shuffled, 0, C.TIME_UNSET)
                    } else {
                        val index = songs.indexOfFirst { it.mediaId == songId }.let {
                            if (it != -1) it else 0
                        }
                        adoptListQueue(title, songs)
                        MediaItemsWithStartPosition(songs, index, C.TIME_UNSET)
                    }
                }

                MusicService.SEARCH -> {
                    val query = parsed.query.orEmpty().trim()
                    val songId = parsed.itemId.orEmpty()
                    if (query.isEmpty() && songId.isBlank()) return@future emptyResult
                    handleSearchPlayback(
                        rawQuery = query,
                        selectedSongId = songId,
                        isVoiceSearch = songId.isBlank() && query.isNotEmpty(),
                        extras = requestExtras,
                    )
                }

                else -> {
                    val resolved = resolvePlayableMediaItem(firstItem.mediaId) ?: return@future emptyResult
                    val items = listOf(resolved)
                    adoptListQueue(resolved.mediaMetadata.title?.toString(), items)
                    MediaItemsWithStartPosition(items, 0, startPositionMs)
                }
            }
        }

    private fun buildRootChildren(): List<MediaItem> {
        val sectionsRaw = context.dataStore.get(
            AndroidAutoSectionsOrderKey,
            serializeSections(AndroidAutoSection.entries.map { it to true }),
        )
        val sections = deserializeSections(sectionsRaw)
        val showYoutubePlaylists = context.dataStore.get(AndroidAutoYouTubePlaylistsKey, false)
        val rootItems = sections
            .filter { (_, enabled) -> enabled }
            .ifEmpty { listOf(AndroidAutoSection.LIKED to true) }
            .map { (section, _) ->
                when (section) {
                    AndroidAutoSection.LIKED -> browsableMediaItem(
                        "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
                        context.getString(R.string.liked_songs),
                        null,
                        drawableUri(R.drawable.favorite),
                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    )

                    AndroidAutoSection.SONGS -> browsableMediaItem(
                        MusicService.SONG,
                        context.getString(R.string.songs),
                        null,
                        drawableUri(R.drawable.music_note),
                        MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                    )

                    AndroidAutoSection.ARTISTS -> browsableMediaItem(
                        MusicService.ARTIST,
                        context.getString(R.string.artists),
                        null,
                        drawableUri(R.drawable.artist),
                        MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS,
                    )

                    AndroidAutoSection.ALBUMS -> browsableMediaItem(
                        MusicService.ALBUM,
                        context.getString(R.string.albums),
                        null,
                        drawableUri(R.drawable.album),
                        MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                    )

                    AndroidAutoSection.PLAYLISTS -> browsableMediaItem(
                        MusicService.PLAYLIST,
                        context.getString(R.string.playlists),
                        null,
                        drawableUri(R.drawable.queue_music),
                        MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                    )
                }
            }

        return if (showYoutubePlaylists) {
            rootItems + browsableMediaItem(
                MusicService.YOUTUBE_PLAYLIST,
                context.getString(R.string.mixes),
                null,
                drawableUri(R.drawable.explore_outlined),
                MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
            )
        } else {
            rootItems
        }
    }

    private suspend fun buildPlaylistFolderChildren(): List<MediaItem> {
        val likedSongCount = database.likedSongsCount().first()
        val downloadedSongCount = downloadsProvider().count { it.value.state == Download.STATE_COMPLETED }

        return listOf(
            browsableMediaItem(
                "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
                context.getString(R.string.liked_songs),
                context.resources.getQuantityString(R.plurals.n_song, likedSongCount, likedSongCount),
                drawableUri(R.drawable.favorite),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
            browsableMediaItem(
                "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}",
                context.getString(R.string.downloaded_songs),
                context.resources.getQuantityString(R.plurals.n_song, downloadedSongCount, downloadedSongCount),
                drawableUri(R.drawable.download),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
        ) + database.playlistsByCreateDateAsc().first()
            .distinctBy { it.id }
            .map { playlist ->
                browsableMediaItem(
                    "${MusicService.PLAYLIST}/${playlist.id}",
                    playlist.playlist.name,
                    context.resources.getQuantityString(
                        R.plurals.n_song,
                        playlist.songCount,
                        playlist.songCount,
                    ),
                    playlist.thumbnails.firstOrNull()?.toUri(),
                    MediaMetadata.MEDIA_TYPE_PLAYLIST,
                )
            }
    }

    private suspend fun buildYouTubeMixesChildren(): List<MediaItem> {
        if (!context.dataStore.get(AndroidAutoYouTubePlaylistsKey, false)) {
            return emptyList()
        }
        return try {
            val allSections = mutableListOf<HomePage.Section>()
            var continuation: String? = null
            val maxPages = 4

            var pagesLoaded = 0
            while (pagesLoaded < maxPages) {
                pagesLoaded++
                val result = youtubeProvider.home(continuation)
                    .onFailure { reportException(it) }
                    .getOrNull() ?: break
                allSections.addAll(result.sections)
                continuation = result.continuation
                if (continuation == null) break
            }

            // Drop playlists already saved to the local library, exposed under MusicService.PLAYLIST.
            val savedBrowseIds = database.playlistsByCreateDateAsc()
                .first()
                .mapNotNullTo(mutableSetOf()) { it.playlist.browseId }

            allSections
                .flatMap { it.items }
                .filterIsInstance<PlaylistItem>()
                .filterNot { it.id in savedBrowseIds }
                .distinctBy { it.id }
                .map { playlist ->
                    browsableMediaItem(
                        "${MusicService.YOUTUBE_PLAYLIST}/${playlist.id}",
                        playlist.title,
                        playlist.author?.name,
                        playlist.thumbnail?.toUri(),
                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    )
                }
        } catch (e: Exception) {
            reportException(e)
            emptyList()
        }
    }

    private suspend fun loadLocalPlaylistSongs(playlistId: String): List<Song> =
        when (playlistId) {
            PlaylistEntity.LIKED_PLAYLIST_ID -> database.likedSongs(
                SongSortType.CREATE_DATE,
                descending = true,
            )

            PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> {
                val downloads = downloadsProvider()
                database
                    .allSongs()
                    .flowOn(Dispatchers.IO)
                    .map { songs ->
                        songs.filter {
                            downloads[it.id]?.state == Download.STATE_COMPLETED
                        }
                    }.map { songs ->
                        songs
                            .map { it to downloads[it.id] }
                            .sortedBy { it.second?.updateTimeMs ?: 0L }
                            .map { it.first }
                    }
            }

            else -> database.playlistSongs(playlistId).map { list ->
                list.map { it.song }
            }
        }.first()

    private suspend fun loadYouTubePlaylistSongs(playlistId: String): List<SongItem> =
        try {
            val hideExplicit = context.dataStore.get(HideExplicitKey, false)
            val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
            youtubeProvider.playlist(playlistId).getOrNull()?.songs
                ?.take(YOUTUBE_PLAYLIST_MAX_SONGS)
                ?.filterExplicit(hideExplicit)
                ?.filterVideoSongs(hideVideoSongs)
                ?: emptyList()
        } catch (e: Exception) {
            reportException(e)
            emptyList()
        }

    private suspend fun resolveLocalPlaylistTitle(playlistId: String): String =
        when (playlistId) {
            PlaylistEntity.LIKED_PLAYLIST_ID -> context.getString(R.string.liked_songs)
            PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> context.getString(R.string.downloaded_songs)
            else -> database.playlist(playlistId).first()?.playlist?.name
                ?: context.getString(R.string.playlists)
        }

    private suspend fun resolveLibraryItem(mediaId: String): MediaItem? {
        return when (mediaId) {
            MusicService.ROOT -> buildRootMediaItem()
            MusicService.SONG -> browsableMediaItem(
                MusicService.SONG,
                context.getString(R.string.songs),
                null,
                drawableUri(R.drawable.music_note),
                MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            )

            MusicService.ARTIST -> browsableMediaItem(
                MusicService.ARTIST,
                context.getString(R.string.artists),
                null,
                drawableUri(R.drawable.artist),
                MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS,
            )

            MusicService.ALBUM -> browsableMediaItem(
                MusicService.ALBUM,
                context.getString(R.string.albums),
                null,
                drawableUri(R.drawable.album),
                MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
            )

            MusicService.PLAYLIST -> browsableMediaItem(
                MusicService.PLAYLIST,
                context.getString(R.string.playlists),
                null,
                drawableUri(R.drawable.queue_music),
                MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
            )

            MusicService.YOUTUBE_PLAYLIST -> browsableMediaItem(
                MusicService.YOUTUBE_PLAYLIST,
                context.getString(R.string.mixes),
                null,
                drawableUri(R.drawable.explore_outlined),
                MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
            )

            else -> {
                val parsed = parseMediaId(mediaId)
                if (parsed != null && parsed.itemId == null && parsed.containerId != null) {
                    when (parsed.root) {
                        MusicService.ARTIST -> database.artist(parsed.containerId).first()?.let { artist ->
                            browsableMediaItem(
                                mediaId,
                                artist.artist.name,
                                context.resources.getQuantityString(
                                    R.plurals.n_song,
                                    artist.songCount,
                                    artist.songCount,
                                ),
                                artist.artist.thumbnailUrl?.toUri(),
                                MediaMetadata.MEDIA_TYPE_ARTIST,
                            )
                        }

                        MusicService.ALBUM -> database.album(parsed.containerId).first()?.let { album ->
                            browsableMediaItem(
                                mediaId,
                                album.album.title,
                                album.artists.joinToArtistString(getArtistSeparator(context)) { it.name },
                                album.album.thumbnailUrl?.toUri(),
                                MediaMetadata.MEDIA_TYPE_ALBUM,
                            )
                        }

                        MusicService.PLAYLIST -> when (parsed.containerId) {
                            PlaylistEntity.LIKED_PLAYLIST_ID -> browsableMediaItem(
                                mediaId,
                                context.getString(R.string.liked_songs),
                                null,
                                drawableUri(R.drawable.favorite),
                                MediaMetadata.MEDIA_TYPE_PLAYLIST,
                            )

                            PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> browsableMediaItem(
                                mediaId,
                                context.getString(R.string.downloaded_songs),
                                null,
                                drawableUri(R.drawable.download),
                                MediaMetadata.MEDIA_TYPE_PLAYLIST,
                            )

                            else -> database.playlist(parsed.containerId).first()?.let { playlist ->
                                browsableMediaItem(
                                    mediaId,
                                    playlist.playlist.name,
                                    context.resources.getQuantityString(
                                        R.plurals.n_song,
                                        playlist.songCount,
                                        playlist.songCount,
                                    ),
                                    playlist.thumbnails.firstOrNull()?.toUri(),
                                    MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                )
                            }
                        }

                        MusicService.YOUTUBE_PLAYLIST -> browsableMediaItem(
                            mediaId,
                            context.getString(R.string.mixes),
                            null,
                            drawableUri(R.drawable.explore_outlined),
                            MediaMetadata.MEDIA_TYPE_PLAYLIST,
                        )

                        else -> null
                    }
                } else {
                    val songId = parsed?.itemId ?: mediaId
                    database.song(songId).first()?.toBrowsableTreeSongItem(
                        path = mediaId.substringBeforeLast('/', missingDelimiterValue = MusicService.SONG),
                        exactMediaId = mediaId,
                    )
                }
            }
        }
    }

    private suspend fun getOrBuildSearchItems(
        query: String,
        forceRefresh: Boolean,
    ): List<MediaItem> {
        val cacheKey = query.lowercase()
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            synchronized(searchCacheLock) {
                val cached = searchCache[cacheKey]
                if (cached != null && now - cached.timestampMs <= SEARCH_CACHE_TTL_MS) {
                    return cached.items
                }
            }
        }

        val items = buildSearchItems(query)
        synchronized(searchCacheLock) {
            searchCache[cacheKey] = CachedSearchResult(items = items, timestampMs = now)
        }
        return items
    }

    private suspend fun buildSearchItems(query: String): List<MediaItem> {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return emptyList()

        val results = mutableListOf<MediaItem>()
        val seenMediaIds = mutableSetOf<String>()

        val rawLimit = context.dataStore.get(AndroidAutoSearchLocalLimitKey, 75)
        val localLimit = if (rawLimit < 0) Int.MAX_VALUE else rawLimit

        val allLocalSongs = if (localLimit > 0) {
            database.searchSongsExtended(trimmedQuery, localLimit).first().distinctBy { it.id }
        } else {
            emptyList()
        }

        val searchPathPrefix = encodeSearchPathPrefix(trimmedQuery)
        allLocalSongs.forEach { song ->
            val item = song.toBrowsableTreeSongItem(
                path = searchPathPrefix,
                isPlayable = true,
                isBrowsable = false,
            )
            if (seenMediaIds.add(item.mediaId)) {
                results.add(item)
            }
        }

        try {
            val hideExplicit = context.dataStore.get(HideExplicitKey, false)
            val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
            val onlineResults = youtubeProvider.searchSongs(trimmedQuery)
                .getOrNull()
                ?.items
                ?.filterIsInstance<SongItem>()
                ?.filterExplicit(hideExplicit)
                ?.filterVideoSongs(hideVideoSongs)
                ?.distinctBy { it.id }
                ?.filter { onlineSong ->
                    allLocalSongs.none { localSong ->
                        isDuplicateSong(localSong, onlineSong)
                    }
                } ?: emptyList()

            onlineResults.forEach { songItem ->
                runCatching {
                    database.query { insert(songItem.toMediaMetadata()) }
                }
                val item = songItem.toBrowsableTreeSongItem(searchPathPrefix)
                if (seenMediaIds.add(item.mediaId)) {
                    results.add(item)
                }
            }
        } catch (e: Exception) {
            reportException(e)
        }

        // Browsable matching categories (Artists, Albums, Playlists)
        database.searchArtists(trimmedQuery, SEARCH_CATEGORY_PREVIEW_LIMIT).first()
            .distinctBy { it.id }
            .forEach { artist ->
                val item = browsableMediaItem(
                    "${MusicService.ARTIST}/${artist.id}",
                    artist.artist.name,
                    context.resources.getQuantityString(
                        R.plurals.n_song,
                        artist.songCount,
                        artist.songCount,
                    ),
                    artist.artist.thumbnailUrl?.toUri(),
                    MediaMetadata.MEDIA_TYPE_ARTIST,
                )
                if (seenMediaIds.add(item.mediaId)) {
                    results.add(item)
                }
            }

        database.searchAlbums(trimmedQuery, SEARCH_CATEGORY_PREVIEW_LIMIT).first()
            .distinctBy { it.id }
            .forEach { album ->
                val item = browsableMediaItem(
                    "${MusicService.ALBUM}/${album.id}",
                    album.album.title,
                    album.artists.joinToArtistString(getArtistSeparator(context)) { it.name },
                    album.album.thumbnailUrl?.toUri(),
                    MediaMetadata.MEDIA_TYPE_ALBUM,
                )
                if (seenMediaIds.add(item.mediaId)) {
                    results.add(item)
                }
            }

        if (isVirtualLikedPlaylistQuery(trimmedQuery)) {
            val likedId = "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}"
            if (seenMediaIds.add(likedId)) {
                results.add(
                    browsableMediaItem(
                        likedId,
                        context.getString(R.string.liked_songs),
                        null,
                        drawableUri(R.drawable.favorite),
                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    ),
                )
            }
        }

        if (isVirtualDownloadedPlaylistQuery(trimmedQuery)) {
            val downloadedId = "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}"
            if (seenMediaIds.add(downloadedId)) {
                results.add(
                    browsableMediaItem(
                        downloadedId,
                        context.getString(R.string.downloaded_songs),
                        null,
                        drawableUri(R.drawable.download),
                        MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    ),
                )
            }
        }

        database.searchPlaylists(trimmedQuery, SEARCH_CATEGORY_PREVIEW_LIMIT).first()
            .distinctBy { it.id }
            .forEach { playlist ->
                val item = browsableMediaItem(
                    "${MusicService.PLAYLIST}/${playlist.id}",
                    playlist.playlist.name,
                    context.resources.getQuantityString(
                        R.plurals.n_song,
                        playlist.songCount,
                        playlist.songCount,
                    ),
                    playlist.thumbnails.firstOrNull()?.toUri(),
                    MediaMetadata.MEDIA_TYPE_PLAYLIST,
                )
                if (seenMediaIds.add(item.mediaId)) {
                    results.add(item)
                }
            }

        return results
    }

    private suspend fun handleSearchPlayback(
        rawQuery: String,
        selectedSongId: String,
        isVoiceSearch: Boolean,
        extras: Bundle?,
    ): MediaItemsWithStartPosition {
        val emptyResult = MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)

        val focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS)
        val extraArtist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST)?.trim().orEmpty()
        val extraAlbum = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM)?.trim().orEmpty()
        val extraTitle = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE)?.trim().orEmpty()
        @Suppress("DEPRECATION")
        val extraPlaylist = extras?.getString(MediaStore.EXTRA_MEDIA_PLAYLIST)?.trim().orEmpty()

        val searchQuery = rawQuery.ifBlank {
            listOf(extraTitle, extraArtist, extraAlbum, extraPlaylist)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .trim()
        }

        if (searchQuery.isEmpty() && selectedSongId.isBlank()) {
            return emptyResult
        }

        if (isVoiceSearch) {
            resolveVoiceSearchPlaylist(
                query = extraPlaylist.ifBlank { searchQuery },
                focus = focus,
            )?.let { return it }

            resolveVoiceSearchAlbum(
                query = extraAlbum.ifBlank { searchQuery },
                focus = focus,
            )?.let { return it }

            if (focus == MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE) {
                resolveVoiceSearchArtist(
                    query = extraArtist.ifBlank { searchQuery },
                )?.let { return it }
            }
        }

        val searchResults = mutableListOf<Song>()
        val seenIds = mutableSetOf<String>()

        val rawLimit = context.dataStore.get(AndroidAutoSearchLocalLimitKey, 75)
        val localLimit = if (rawLimit < 0) Int.MAX_VALUE else rawLimit

        val allLocalSongs = if (searchQuery.isNotEmpty() && localLimit > 0) {
            database.searchSongsExtended(searchQuery, localLimit).first().distinctBy { it.id }
        } else {
            emptyList()
        }
        allLocalSongs.forEach { song ->
            if (seenIds.add(song.id)) {
                searchResults.add(song)
            }
        }

        if (!isVoiceSearch && selectedSongId.isNotBlank() && seenIds.add(selectedSongId)) {
            database.song(selectedSongId).first()?.let { searchResults.add(it) }
        }

        if (searchQuery.isNotEmpty()) {
            try {
                val hideExplicit = context.dataStore.get(HideExplicitKey, false)
                val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
                val onlineResults = youtubeProvider.searchSongs(searchQuery)
                    .getOrNull()
                    ?.items
                    ?.filterIsInstance<SongItem>()
                    ?.filterExplicit(hideExplicit)
                    ?.filterVideoSongs(hideVideoSongs)
                    ?.distinctBy { it.id }
                    ?.filter { onlineSong ->
                        allLocalSongs.none { localSong ->
                            isDuplicateSong(localSong, onlineSong)
                        }
                    } ?: emptyList()

                onlineResults.forEach { songItem ->
                    runCatching {
                        database.query { insert(songItem.toMediaMetadata()) }
                    }
                    val dbSong = runCatching { database.song(songItem.id).first() }.getOrNull()
                    val candidate = dbSong ?: songItem.toEntitySong()
                    if (seenIds.add(candidate.id)) {
                        searchResults.add(candidate)
                    }
                }
            } catch (e: Exception) {
                reportException(e)
            }
        }

        if (searchResults.isEmpty()) {
            if (isVoiceSearch) {
                resolveVoiceSearchArtist(extraArtist.ifBlank { searchQuery })?.let { return it }
            }
            return emptyResult
        }

        val selectedSong = if (isVoiceSearch) {
            val snapshot = searchResults.toList()
            val matchQuery = extraTitle.ifBlank { searchQuery }
            VoiceSearchMatcher.findBestOrFallback(matchQuery, snapshot)
        } else {
            searchResults.firstOrNull { it.id == selectedSongId }
        } ?: return emptyResult

        if (context.dataStore.get(AutoRadioQueueKey, true)) {
            val (radioQueue, radioStatus) = youtubeProvider.getRadioQueue(
                song = selectedSong.toMediaMetadata(),
                hideExplicit = context.dataStore.get(HideExplicitKey, false),
                hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false),
            )
            if (radioStatus != null && radioStatus.items.isNotEmpty()) {
                val distinctItems = radioStatus.items.distinctBy { it.mediaId }
                val startIdx = distinctItems.indexOfFirst { it.mediaId == selectedSong.id }.coerceAtLeast(0)
                if (::service.isInitialized) {
                    withContext(Dispatchers.Main) {
                        service.adoptQueue(radioQueue, radioStatus.title, distinctItems.size)
                    }
                }
                return MediaItemsWithStartPosition(
                    distinctItems,
                    startIdx,
                    C.TIME_UNSET,
                )
            }
        }

        val queueItems = searchResults.map { it.toMediaItem() }.distinctBy { it.mediaId }
        val startIdx = queueItems.indexOfFirst { it.mediaId == selectedSong.id }.coerceAtLeast(0)
        adoptListQueue(selectedSong.song.title, queueItems)
        return MediaItemsWithStartPosition(
            queueItems,
            startIdx,
            C.TIME_UNSET,
        )
    }

    private suspend fun resolveVoiceSearchPlaylist(
        query: String,
        focus: String?,
    ): MediaItemsWithStartPosition? {
        val cleaned = cleanPlaylistQuery(query)
        if (cleaned.isBlank()) return null

        if (isVirtualLikedPlaylistQuery(cleaned)) {
            val likedSongs = loadLocalPlaylistSongs(PlaylistEntity.LIKED_PLAYLIST_ID).distinctBy { it.id }
            if (likedSongs.isNotEmpty()) {
                val items = likedSongs.map { it.toMediaItem() }
                adoptListQueue(context.getString(R.string.liked_songs), items)
                return MediaItemsWithStartPosition(items, 0, C.TIME_UNSET)
            }
        }

        if (isVirtualDownloadedPlaylistQuery(cleaned)) {
            val downloadedSongs = loadLocalPlaylistSongs(PlaylistEntity.DOWNLOADED_PLAYLIST_ID).distinctBy { it.id }
            if (downloadedSongs.isNotEmpty()) {
                val items = downloadedSongs.map { it.toMediaItem() }
                adoptListQueue(context.getString(R.string.downloaded_songs), items)
                return MediaItemsWithStartPosition(items, 0, C.TIME_UNSET)
            }
        }

        val localPlaylists = database.searchPlaylists(cleaned, 20).first()
        @Suppress("DEPRECATION")
        val isPlaylistFocus = focus == MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE ||
            query.contains("playlist", ignoreCase = true)

        val matchedPlaylist = localPlaylists.firstOrNull {
            it.playlist.name.equals(cleaned, ignoreCase = true)
        } ?: if (isPlaylistFocus) {
            localPlaylists.firstOrNull { it.songCount > 0 }
        } else {
            null
        }

        if (matchedPlaylist != null) {
            val playlistSongs = database.playlistSongs(matchedPlaylist.playlist.id).first()
                .map { it.song }
                .distinctBy { it.id }
            if (playlistSongs.isNotEmpty()) {
                val items = playlistSongs.map { it.toMediaItem() }
                adoptListQueue(matchedPlaylist.playlist.name, items)
                return MediaItemsWithStartPosition(items, 0, C.TIME_UNSET)
            }
        }
        return null
    }

    private suspend fun resolveVoiceSearchAlbum(
        query: String,
        focus: String?,
    ): MediaItemsWithStartPosition? {
        val cleaned = cleanAlbumQuery(query)
        if (cleaned.isBlank()) return null

        val albums = database.searchAlbums(cleaned, 10).first()
        val isAlbumFocus = focus == MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE ||
            query.contains("album", ignoreCase = true)

        val matchedAlbum = albums.firstOrNull {
            it.album.title.equals(cleaned, ignoreCase = true)
        } ?: if (isAlbumFocus) {
            albums.firstOrNull()
        } else {
            null
        }

        if (matchedAlbum != null) {
            val albumWithSongs = database.albumWithSongs(matchedAlbum.id).first()
            val songs = albumWithSongs?.songs.orEmpty().distinctBy { it.id }
            if (songs.isNotEmpty()) {
                val items = songs.map { it.toMediaItem() }
                adoptListQueue(matchedAlbum.album.title, items)
                return MediaItemsWithStartPosition(items, 0, C.TIME_UNSET)
            }
        }
        return null
    }

    private suspend fun resolveVoiceSearchArtist(query: String): MediaItemsWithStartPosition? {
        val cleaned = query.trim()
        if (cleaned.isBlank()) return null

        val artists = database.searchArtists(cleaned, 10).first()
        val matchedArtist = artists.firstOrNull {
            it.artist.name.equals(cleaned, ignoreCase = true)
        } ?: artists.firstOrNull { it.songCount > 0 }
            ?: return null

        val songs = database.artistSongsByCreateDateAsc(matchedArtist.id).first().distinctBy { it.id }
        if (songs.isEmpty()) return null

        val items = songs.map { it.toMediaItem() }
        adoptListQueue(matchedArtist.artist.name, items)
        return MediaItemsWithStartPosition(items, 0, C.TIME_UNSET)
    }

    private suspend fun resolvePlayableMediaItem(mediaId: String): MediaItem? {
        if (mediaId.isBlank()) return null
        val parsed = parseMediaId(mediaId)
        val songId = parsed?.itemId ?: mediaId
        if (songId.isBlank() || songId == MusicService.SHUFFLE_ACTION) return null

        if (parsed?.root == MusicService.YOUTUBE_PLAYLIST && parsed.containerId != null) {
            loadYouTubePlaylistSongs(parsed.containerId)
                .firstOrNull { it.id == songId }
                ?.let { return it.toMediaItem() }
        }
        return database.song(songId).first()?.toMediaItem()
    }

    private suspend fun adoptListQueue(
        title: String?,
        items: List<MediaItem>,
    ) {
        if (::service.isInitialized) {
            withContext(Dispatchers.Main) {
                service.adoptQueue(
                    ListQueue(title = title, items = items),
                    title = title,
                    initialQueueSize = items.size,
                )
            }
        }
    }

    private fun buildRootMediaItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(MusicService.ROOT)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(context.getString(R.string.app_name))
                    .setIsPlayable(false)
                    .setIsBrowsable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            ).build()

    private fun shuffleActionItem(parentId: String): MediaItem =
        MediaItem.Builder()
            .setMediaId("$parentId/${MusicService.SHUFFLE_ACTION}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(context.getString(R.string.shuffle))
                    .setArtworkUri(drawableUri(R.drawable.shuffle))
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            ).build()

    private fun drawableUri(
        @DrawableRes id: Int,
    ): Uri =
        Uri.Builder()
            .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(context.resources.getResourcePackageName(id))
            .appendPath(context.resources.getResourceTypeName(id))
            .appendPath(context.resources.getResourceEntryName(id))
            .build()

    private fun browsableMediaItem(
        id: String,
        title: String,
        subtitle: String?,
        iconUri: Uri?,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_MUSIC,
    ): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtist(subtitle)
                    .setArtworkUri(iconUri)
                    .setIsPlayable(false)
                    .setIsBrowsable(true)
                    .setMediaType(mediaType)
                    .build(),
            ).build()

    private fun Song.toBrowsableTreeSongItem(
        path: String,
        isPlayable: Boolean = true,
        isBrowsable: Boolean = false,
        exactMediaId: String? = null,
    ): MediaItem {
        val artistText = artists.joinToArtistString(getArtistSeparator(context)) { it.name }
        val extras = Bundle().apply {
            song.thumbnailUrl?.let { putString("artwork_uri", it) }
            if (song.explicit) {
                putLong(
                    MediaConstants.EXTRAS_KEY_IS_EXPLICIT,
                    MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT,
                )
            }
        }
        return MediaItem.Builder()
            .setMediaId(exactMediaId ?: "$path/$id")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setDisplayTitle(song.title)
                    .setSubtitle(artistText)
                    .setArtist(artistText)
                    .setAlbumTitle(song.albumName)
                    .setAlbumArtist(orderedArtists.firstOrNull()?.name)
                    .setArtworkUri(song.thumbnailUrl?.toUri())
                    .setIsPlayable(isPlayable)
                    .setIsBrowsable(isBrowsable)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(extras)
                    .build(),
            ).build()
    }

    private fun SongItem.toBrowsableTreeSongItem(path: String): MediaItem {
        val artistText = artists.joinToArtistString(getArtistSeparator(context)) { it.name }
        val extras = Bundle().apply {
            putString("artwork_uri", thumbnail)
            if (explicit) {
                putLong(
                    MediaConstants.EXTRAS_KEY_IS_EXPLICIT,
                    MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT,
                )
            }
        }
        return MediaItem.Builder()
            .setMediaId("$path/$id")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setDisplayTitle(title)
                    .setSubtitle(artistText)
                    .setArtist(artistText)
                    .setAlbumTitle(album?.name)
                    .setAlbumArtist(artists.firstOrNull()?.name)
                    .setArtworkUri(thumbnail.toUri())
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(extras)
                    .build(),
            ).build()
    }

    private fun SongItem.toEntitySong(): Song {
        val meta = toMediaMetadata()
        return Song(
            song = com.metrolist.music.db.entities.SongEntity(
                id = meta.id,
                title = meta.title,
                duration = meta.duration,
                thumbnailUrl = meta.thumbnailUrl,
                albumId = meta.album?.id,
                albumName = meta.album?.title,
                explicit = meta.explicit,
                isVideo = meta.isVideoSong,
            ),
            artists = meta.artists.map {
                com.metrolist.music.db.entities.ArtistEntity(id = it.id ?: it.name, name = it.name)
            },
        )
    }

    internal data class ParsedMediaId(
        val root: String,
        val containerId: String? = null,
        val itemId: String? = null,
        val query: String? = null,
    )

    internal companion object {
        private const val YOUTUBE_PLAYLIST_MAX_SONGS = 100
        private const val SEARCH_CATEGORY_PREVIEW_LIMIT = 10
        private const val SEARCH_CACHE_MAX_ENTRIES = 10
        private const val SEARCH_CACHE_TTL_MS = 30_000L

        internal fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (page < 0 || pageSize <= 0 || items.isEmpty()) return emptyList()
            val fromIndex = page.toLong() * pageSize.toLong()
            if (fromIndex >= items.size) return emptyList()
            val toIndex = minOf(fromIndex + pageSize.toLong(), items.size.toLong()).toInt()
            return items.subList(fromIndex.toInt(), toIndex)
        }

        internal fun encodeSearchPathPrefix(query: String): String =
            "${MusicService.SEARCH}/${Uri.encode(query)}"

        internal fun parseMediaId(mediaId: String?): ParsedMediaId? {
            if (mediaId.isNullOrBlank()) return null
            val firstSlash = mediaId.indexOf('/')
            if (firstSlash == -1) {
                return ParsedMediaId(root = mediaId)
            }
            val root = mediaId.substring(0, firstSlash)
            val rest = mediaId.substring(firstSlash + 1)
            return when (root) {
                MusicService.SONG -> ParsedMediaId(
                    root = root,
                    itemId = rest.takeIf { it.isNotBlank() },
                )

                MusicService.SEARCH -> {
                    val lastSlash = rest.lastIndexOf('/')
                    if (lastSlash == -1) {
                        ParsedMediaId(
                            root = root,
                            query = Uri.decode(rest),
                            itemId = "",
                        )
                    } else {
                        ParsedMediaId(
                            root = root,
                            query = Uri.decode(rest.substring(0, lastSlash)),
                            itemId = rest.substring(lastSlash + 1),
                        )
                    }
                }

                MusicService.ARTIST,
                MusicService.ALBUM,
                MusicService.PLAYLIST,
                MusicService.YOUTUBE_PLAYLIST,
                -> {
                    val slash = rest.indexOf('/')
                    if (slash == -1) {
                        ParsedMediaId(
                            root = root,
                            containerId = rest.takeIf { it.isNotBlank() },
                        )
                    } else {
                        ParsedMediaId(
                            root = root,
                            containerId = rest.substring(0, slash).takeIf { it.isNotBlank() },
                            itemId = rest.substring(slash + 1).takeIf { it.isNotBlank() },
                        )
                    }
                }

                else -> ParsedMediaId(
                    root = root,
                    itemId = rest.takeIf { it.isNotBlank() },
                )
            }
        }

        private fun hasVoiceSearchExtras(extras: Bundle?): Boolean {
            if (extras == null) return false
            @Suppress("DEPRECATION")
            return !extras.getString(MediaStore.EXTRA_MEDIA_TITLE).isNullOrBlank() ||
                !extras.getString(MediaStore.EXTRA_MEDIA_ARTIST).isNullOrBlank() ||
                !extras.getString(MediaStore.EXTRA_MEDIA_ALBUM).isNullOrBlank() ||
                !extras.getString(MediaStore.EXTRA_MEDIA_PLAYLIST).isNullOrBlank()
        }

        private fun isDuplicateSong(localSong: Song, onlineSong: SongItem): Boolean {
            if (localSong.id == onlineSong.id) return true
            if (!localSong.song.title.equals(onlineSong.title, ignoreCase = true)) return false
            return localSong.artists.any { localArtist ->
                onlineSong.artists.any { onlineArtist ->
                    onlineArtist.name.equals(localArtist.name, ignoreCase = true)
                }
            }
        }

        private fun isVirtualLikedPlaylistQuery(query: String): Boolean {
            val normalized = query.trim().lowercase()
            return normalized in setOf(
                "liked",
                "liked songs",
                "liked music",
                "my liked songs",
                "favorites",
                "favourite",
                "favourites",
                "favorite songs",
                "favourite songs",
            )
        }

        private fun isVirtualDownloadedPlaylistQuery(query: String): Boolean {
            val normalized = query.trim().lowercase()
            return normalized in setOf(
                "downloaded",
                "downloaded songs",
                "downloads",
                "my downloads",
                "offline songs",
            )
        }

        private fun cleanPlaylistQuery(query: String): String =
            query.trim()
                .replace(Regex("^(?:play|open)\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^(?:my|the)\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+playlist$", RegexOption.IGNORE_CASE), "")
                .trim()

        private fun cleanAlbumQuery(query: String): String =
            query.trim()
                .replace(Regex("^(?:play|open)\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^(?:the\\s+)?album\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+album$", RegexOption.IGNORE_CASE), "")
                .trim()
    }
}
