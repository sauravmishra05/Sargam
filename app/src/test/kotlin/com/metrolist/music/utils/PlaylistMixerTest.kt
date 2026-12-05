package com.metrolist.music.utils

import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistMixerTest {

    @Test
    fun `combinePlaylists preserves relative track order and deduplicates using stable song id`() {
        val song1 = Song(song = SongEntity(id = "song_1", title = "Song One"), artists = emptyList())
        val song2 = Song(song = SongEntity(id = "song_2", title = "Song Two"), artists = emptyList())
        val song3 = Song(song = SongEntity(id = "song_3", title = "Song Three"), artists = emptyList())

        // Playlist A: [song1, song2]
        val playlistA = listOf(song1, song2)
        // Playlist B: [song2, song3] -> song2 is duplicate
        val playlistB = listOf(song2, song3)

        val combined = PlaylistMixer.combinePlaylists(listOf(playlistA, playlistB))

        // Assert 3 unique songs
        assertEquals(3, combined.size)
        assertEquals("song_1", combined[0].id)
        assertEquals("song_2", combined[1].id)
        assertEquals("song_3", combined[2].id)

        // Verify original playlists remain untouched
        assertEquals(2, playlistA.size)
        assertEquals(2, playlistB.size)
    }

    @Test
    fun `combinePlaylists handles empty input lists cleanly`() {
        val emptyResult = PlaylistMixer.combinePlaylists(emptyList())
        assertTrue(emptyResult.isEmpty())

        val listWithEmpty = PlaylistMixer.combinePlaylists(listOf(emptyList(), emptyList()))
        assertTrue(listWithEmpty.isEmpty())
    }
}
