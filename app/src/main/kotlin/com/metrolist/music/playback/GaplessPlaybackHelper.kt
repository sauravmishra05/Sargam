/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.media3.common.MediaItem
import com.metrolist.music.extensions.metadata

/**
 * Pure playback-transition helpers supporting gapless album detection and
 * crossfade/prefetch decision making.
 */
object GaplessPlaybackHelper {

    private const val UNKNOWN_ALBUM_PLACEHOLDER = "Unknown Album"

    /**
     * Returns true when [current] and [next] belong to the same real album so
     * crossfade should yield to native gapless transition when `CrossfadeGaplessKey`
     * is enabled. Rejects null, blank, and "Unknown Album" placeholder metadata,
     * as well as distinct albums that merely share a title.
     */
    fun isGaplessAlbumTransition(current: MediaItem?, next: MediaItem?): Boolean {
        if ((current == null) || (next == null)) return false

        val currentMeta = current.metadata
        val nextMeta = next.metadata

        val currentAlbumId = currentMeta?.album?.id?.trim().orEmpty()
        val nextAlbumId = nextMeta?.album?.id?.trim().orEmpty()

        if (currentAlbumId.isNotEmpty() && nextAlbumId.isNotEmpty()) {
            if (currentAlbumId != nextAlbumId) return false
            val resolvedTitle = currentMeta?.album?.title
                ?.takeIf { it.isNotBlank() }
                ?: current.mediaMetadata.albumTitle?.toString()
            return !resolvedTitle.equals(UNKNOWN_ALBUM_PLACEHOLDER, ignoreCase = true)
        }

        val currentTitle = (currentMeta?.album?.title?.takeIf { it.isNotBlank() }
            ?: current.mediaMetadata.albumTitle?.toString())
            ?.trim()
            .orEmpty()
        val nextTitle = (nextMeta?.album?.title?.takeIf { it.isNotBlank() }
            ?: next.mediaMetadata.albumTitle?.toString())
            ?.trim()
            .orEmpty()

        if (currentTitle.isEmpty() || nextTitle.isEmpty()) return false
        return !currentTitle.equals(UNKNOWN_ALBUM_PLACEHOLDER, ignoreCase = true) && currentTitle == nextTitle
    }
}
