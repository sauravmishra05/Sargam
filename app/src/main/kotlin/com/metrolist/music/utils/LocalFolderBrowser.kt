/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.db.entities.Song

data class MusicFolderNode(
    val folderPath: String,
    val folderName: String,
    val songs: List<Song> = emptyList(),
    val subFolders: List<MusicFolderNode> = emptyList()
)

/**
 * Parses and builds a hierarchical folder tree structure from local audio songs.
 */
object LocalFolderBrowser {

    /**
     * Group local songs into directory folders based on local path or URI.
     */
    fun buildFolderTree(songs: List<Song>): List<MusicFolderNode> {
        val folderMap = mutableMapOf<String, MutableList<Song>>()

        songs.forEach { song ->
            val path = song.song.id
            val parentPath = if (path.contains("/")) path.substringBeforeLast("/") else "Music"
            folderMap.getOrPut(parentPath) { mutableListOf() }.add(song)
        }

        return folderMap.map { (path, songList) ->
            val folderName = if (path.contains("/")) path.substringAfterLast("/") else path
            MusicFolderNode(
                folderPath = path,
                folderName = folderName,
                songs = songList
            )
        }.sortedBy { it.folderName }
    }
}
