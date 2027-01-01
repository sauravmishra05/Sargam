/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queues

import androidx.media3.common.MediaItem
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.pages.NextResult
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext

class YouTubeAlbumRadio(
    private var playlistId: String,
    private val fetchAlbumSongs: suspend (String) -> Result<List<SongItem>> = { id -> YouTube.albumSongs(id) },
    private val fetchNextPage: suspend (WatchEndpoint, String?) -> Result<NextResult> = { ep, cont -> YouTube.next(ep, cont) },
) : Queue {
    override val preloadItem: MediaMetadata? = null

    private val endpoint: WatchEndpoint
        get() = WatchEndpoint(
            playlistId = playlistId
        )

    private var albumSongCount = 0
    private var continuation: String? = null
    private var firstTimeLoaded: Boolean = false

    override suspend fun getInitialStatus(): Queue.Status = withContext(IO) {
        if (playlistId.isBlank()) {
            firstTimeLoaded = true
            continuation = null
            return@withContext Queue.Status(title = "", items = emptyList(), mediaItemIndex = 0)
        }
        val albumSongs =
            fetchAlbumSongs(playlistId).getOrElse {
                firstTimeLoaded = true
                continuation = null
                return@withContext Queue.Status(title = "", items = emptyList(), mediaItemIndex = 0)
            }
        albumSongCount = albumSongs.size
        if (albumSongs.isEmpty()) {
            firstTimeLoaded = true
            continuation = null
            return@withContext Queue.Status(title = "", items = emptyList(), mediaItemIndex = 0)
        }
        Queue.Status(
            title = albumSongs.firstOrNull()?.album?.name.orEmpty(),
            items = albumSongs.map { it.toMediaItem() },
            mediaItemIndex = 0
        )
    }

    override fun hasNextPage(): Boolean =
        playlistId.isNotBlank() && (!firstTimeLoaded || continuation != null)

    override suspend fun nextPage(): List<MediaItem> = withContext(IO) {
        if (playlistId.isBlank()) {
            firstTimeLoaded = true
            continuation = null
            return@withContext emptyList()
        }
        val nextResult =
            fetchNextPage(endpoint, continuation).getOrElse {
                firstTimeLoaded = true
                continuation = null
                return@withContext emptyList()
            }
        continuation = nextResult.continuation
        if (!firstTimeLoaded) {
            firstTimeLoaded = true
            nextResult.items.drop(albumSongCount.coerceAtLeast(0)).map { it.toMediaItem() }
        } else {
            nextResult.items.map { it.toMediaItem() }
        }
    }
}
