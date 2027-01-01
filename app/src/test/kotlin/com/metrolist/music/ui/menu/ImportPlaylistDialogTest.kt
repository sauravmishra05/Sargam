package com.metrolist.music.ui.menu

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ImportPlaylistDialogTest {
    private lateinit var database: MusicDatabase

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val internalDb =
            Room.inMemoryDatabaseBuilder(
                application,
                InternalDatabase::class.java,
            ).allowMainThreadQueries().build()
        database = MusicDatabase(delegate = internalDb)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private fun allPlaylists(): List<Pair<String, String>> {
        val rows = mutableListOf<Pair<String, String>>()
        database.openHelper.readableDatabase.query("SELECT id, name FROM playlist").use { cursor ->
            while (cursor.moveToNext()) {
                rows += cursor.getString(0) to cursor.getString(1)
            }
        }
        return rows
    }

    @Test
    fun `successful song fetch creates playlist with valid songs atomically`() =
        runBlocking {
            val fetchCalledBeforeInsert = AtomicBoolean(false)
            database.withTransaction {
                insert(SongEntity(id = "song-1", title = "Track 1", duration = 180))
                insert(SongEntity(id = "song-2", title = "Track 2", duration = 200))
            }

            val result =
                importPlaylistSongs(
                    database = database,
                    playlistName = "  Imported Favorites  ",
                    onGetSong = {
                        fetchCalledBeforeInsert.set(allPlaylists().isEmpty())
                        listOf("song-1", "", "   ", "song-2")
                    },
                )

            assertTrue(fetchCalledBeforeInsert.get())
            assertTrue(result is ImportPlaylistResult.Success)
            val success = result as ImportPlaylistResult.Success
            assertEquals(2, success.songCount)

            val playlists = allPlaylists()
            assertEquals(1, playlists.size)
            assertEquals(success.playlistId, playlists.single().first)
            assertEquals("Imported Favorites", playlists.single().second)

            val linkedSongs = database.playlistSongs(success.playlistId).first()
            assertEquals(listOf("song-1", "song-2"), linkedSongs.map { it.song.id })
        }

    @Test
    fun `null song IDs do not create an orphan playlist`() =
        runBlocking {
            val result =
                importPlaylistSongs(
                    database = database,
                    playlistName = "Null Fetch",
                    onGetSong = { null },
                )

            assertEquals(ImportPlaylistResult.Empty, result)
            assertTrue(allPlaylists().isEmpty())
        }

    @Test
    fun `empty and blank-only song IDs do not create an orphan playlist`() =
        runBlocking {
            val emptyResult =
                importPlaylistSongs(
                    database = database,
                    playlistName = "Empty Fetch",
                    onGetSong = { emptyList() },
                )
            val blankResult =
                importPlaylistSongs(
                    database = database,
                    playlistName = "Blank Fetch",
                    onGetSong = { listOf("", "   ") },
                )

            assertEquals(ImportPlaylistResult.Empty, emptyResult)
            assertEquals(ImportPlaylistResult.Empty, blankResult)
            assertTrue(allPlaylists().isEmpty())
        }

    @Test
    fun `non-existent song IDs in database do not create an orphan playlist`() =
        runBlocking {
            val result =
                importPlaylistSongs(
                    database = database,
                    playlistName = "Ghost Songs",
                    onGetSong = { listOf("missing-id-1", "missing-id-2") },
                )

            assertEquals(ImportPlaylistResult.Empty, result)
            assertTrue(allPlaylists().isEmpty())
        }

    @Test
    fun `song fetch exception returns Failure and does not create a playlist`() =
        runBlocking {
            val result =
                importPlaylistSongs(
                    database = database,
                    playlistName = "Failing Fetch",
                    onGetSong = { throw IOException("Network timeout") },
                )

            assertTrue(result is ImportPlaylistResult.Failure)
            assertEquals("Network timeout", (result as ImportPlaylistResult.Failure).throwable.message)
            assertTrue(allPlaylists().isEmpty())
        }

    @Test
    fun `database insertion failure is handled safely and leaves no orphan playlist`() =
        runBlocking {
            val result =
                importPlaylistSongs(
                    database = database,
                    playlistName = "DB Error",
                    onGetSong = { listOf("song-1") },
                    onInsertPlaylist = { _, _ -> throw IllegalStateException("Disk full") },
                )

            assertTrue(result is ImportPlaylistResult.Failure)
            assertEquals("Disk full", (result as ImportPlaylistResult.Failure).throwable.message)
            assertTrue(allPlaylists().isEmpty())
        }

    @Test
    fun `CancellationException is rethrown and does not create a playlist`() =
        runBlocking {
            var cancelled = false
            try {
                importPlaylistSongs(
                    database = database,
                    playlistName = "Cancelled Import",
                    onGetSong = { throw CancellationException("User dismissed") },
                )
            } catch (_: CancellationException) {
                cancelled = true
            }

            assertTrue(cancelled)
            assertTrue(allPlaylists().isEmpty())
        }

    @Test
    fun `submission controller prevents duplicate rapid submission resets loading and dismisses only once`() {
        val dismissCalls = AtomicInteger(0)
        val controller = PlaylistImportSubmissionController { dismissCalls.incrementAndGet() }

        assertTrue(controller.tryBeginSubmission())
        assertTrue(controller.isImporting)
        assertFalse("Second rapid tap must be ignored", controller.tryBeginSubmission())

        controller.finishSubmission()
        assertFalse(controller.isImporting)

        assertTrue(controller.dismissOnce())
        assertFalse("Dialog must not dismiss twice", controller.dismissOnce())
        assertEquals(1, dismissCalls.get())

        // Re-opening dialog resets state cleanly.
        controller.reset()
        assertFalse(controller.isImporting)
        assertTrue(controller.tryBeginSubmission())
        controller.finishSubmission()
        assertTrue(controller.dismissOnce())
        assertEquals(2, dismissCalls.get())
    }
}
