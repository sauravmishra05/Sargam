/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.db.entities.Song

object PlaylistMixer {

    /**
     * Combines multiple song lists into a single deduplicated list.
     * Preserves relative track ordering across selected playlists,
     * keeping only the first occurrence of each song ID.
     */
    fun combinePlaylists(playlistTrackLists: List<List<Song>>): List<Song> {
        val seenIds = mutableSetOf<String>()
        val result = mutableListOf<Song>()

        for (trackList in playlistTrackLists) {
            for (song in trackList) {
                if (song.id.isNotBlank() && seenIds.add(song.id)) {
                    result.add(song)
                }
            }
        }

        return result
    }
}
