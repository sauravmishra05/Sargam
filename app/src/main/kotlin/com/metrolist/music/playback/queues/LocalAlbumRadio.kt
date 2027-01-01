/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback.queues

import androidx.media3.common.MediaItem
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.pages.AlbumPage
import com.metrolist.innertube.pages.NextResult
import com.metrolist.music.db.entities.AlbumWithSongs
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext

class LocalAlbumRadio(
    private val albumWithSongs: AlbumWithSongs,
    private val startIndex: Int = 0,
    private val fetchAlbum: suspend (String) -> Result<AlbumPage> = { id -> YouTube.album(id) },
    private val fetchNextPage: suspend (WatchEndpoint, String?) -> Result<NextResult> = { ep, cont -> YouTube.next(ep, cont) },
) : Queue {
    override val preloadItem: MediaMetadata? = null

    private var playlistId: String? = albumWithSongs.album.playlistId?.takeIf { it.isNotBlank() }
    private val endpoint: WatchEndpoint?
        get() = playlistId?.takeIf { it.isNotBlank() }?.let { WatchEndpoint(playlistId = it) }

    private var continuation: String? = null
    private var firstTimeLoaded: Boolean = false

    override suspend fun getInitialStatus(): Queue.Status = withContext(IO) {
        val items = albumWithSongs.songs.map { it.toMediaItem() }
        val safeStartIndex =
            if (items.isEmpty()) {
                firstTimeLoaded = true
                continuation = null
                0
            } else {
                startIndex.coerceIn(0, items.lastIndex)
            }
        Queue.Status(
            title = albumWithSongs.album.title,
            items = items,
            mediaItemIndex = safeStartIndex
        )
    }

    override fun hasNextPage(): Boolean {
        val canResolveRemote = !albumWithSongs.album.isLocal && albumWithSongs.album.id.isNotBlank()
        if (playlistId.isNullOrBlank() && !canResolveRemote) return false
        return !firstTimeLoaded || continuation != null
    }

    override suspend fun nextPage(): List<MediaItem> = withContext(IO) {
        if (!firstTimeLoaded) {
            if (playlistId.isNullOrBlank()) {
                if (albumWithSongs.album.isLocal || albumWithSongs.album.id.isBlank()) {
                    firstTimeLoaded = true
                    continuation = null
                    return@withContext emptyList()
                }
                playlistId =
                    fetchAlbum(albumWithSongs.album.id)
                        .getOrNull()
                        ?.album
                        ?.playlistId
                        ?.takeIf { it.isNotBlank() }
            }
            val resolvedEndpoint =
                endpoint ?: run {
                    firstTimeLoaded = true
                    continuation = null
                    return@withContext emptyList()
                }
            val nextResult =
                fetchNextPage(resolvedEndpoint, continuation).getOrElse {
                    firstTimeLoaded = true
                    continuation = null
                    return@withContext emptyList()
                }
            continuation = nextResult.continuation
            firstTimeLoaded = true
            return@withContext nextResult.items
                .drop(albumWithSongs.songs.size.coerceAtLeast(0))
                .map { it.toMediaItem() }
        }
        val resolvedEndpoint =
            endpoint ?: run {
                continuation = null
                return@withContext emptyList()
            }
        val nextResult =
            fetchNextPage(resolvedEndpoint, continuation).getOrElse {
                continuation = null
                return@withContext emptyList()
            }
        continuation = nextResult.continuation
        nextResult.items.map { it.toMediaItem() }
    }
}
