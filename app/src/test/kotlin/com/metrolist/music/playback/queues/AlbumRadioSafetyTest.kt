package com.metrolist.music.playback.queues

import android.app.Application
import com.metrolist.innertube.models.Album
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.pages.AlbumPage
import com.metrolist.innertube.pages.NextResult
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.AlbumWithSongs
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AlbumRadioSafetyTest {

    @Test
    fun `YouTubeAlbumRadio handles blank playlistId and API failures safely`() = runBlocking {
        var albumSongsCalled = false
        val blankRadio =
            YouTubeAlbumRadio(
                playlistId = "",
                fetchAlbumSongs = {
                    albumSongsCalled = true
                    Result.success(emptyList())
                },
            )
        val blankStatus = blankRadio.getInitialStatus()
        assertFalse(albumSongsCalled)
        assertTrue(blankStatus.items.isEmpty())
        assertEquals(0, blankStatus.mediaItemIndex)
        assertFalse(blankRadio.hasNextPage())
        assertTrue(blankRadio.nextPage().isEmpty())

        val failingRadio =
            YouTubeAlbumRadio(
                playlistId = "OLAK_fail",
                fetchAlbumSongs = { Result.failure(IllegalStateException("Network error")) },
            )
        val failedStatus = failingRadio.getInitialStatus()
        assertEquals("", failedStatus.title)
        assertTrue(failedStatus.items.isEmpty())
        assertFalse(failingRadio.hasNextPage())
    }

    @Test
    fun `YouTubeAlbumRadio handles empty album songs and short nextPage results without crashing`() = runBlocking {
        val emptySongsRadio =
            YouTubeAlbumRadio(
                playlistId = "OLAK_empty",
                fetchAlbumSongs = { Result.success(emptyList()) },
            )
        val emptyStatus = emptySongsRadio.getInitialStatus()
        assertEquals("", emptyStatus.title)
        assertTrue(emptyStatus.items.isEmpty())
        assertFalse(emptySongsRadio.hasNextPage())

        val albumSongs =
            listOf(
                fakeSongItem(id = "s1", albumName = null),
                fakeSongItem(id = "s2", albumName = null),
                fakeSongItem(id = "s3", albumName = null),
            )
        val shortNextResult =
            NextResult(
                items = listOf(fakeSongItem(id = "s1", albumName = "Alb")),
                continuation = null,
                endpoint = WatchEndpoint(playlistId = "OLAK_short"),
            )
        val shortNextRadio =
            YouTubeAlbumRadio(
                playlistId = "OLAK_short",
                fetchAlbumSongs = { Result.success(albumSongs) },
                fetchNextPage = { _, _ -> Result.success(shortNextResult) },
            )

        val initial = shortNextRadio.getInitialStatus()
        assertEquals("", initial.title)
        assertEquals(listOf("s1", "s2", "s3"), initial.items.map { it.mediaId })
        assertTrue(shortNextRadio.hasNextPage())

        // nextResult has 1 item while albumSongCount == 3 -> must NOT crash in subList
        val nextItems = shortNextRadio.nextPage()
        assertTrue(nextItems.isEmpty())
        assertFalse(shortNextRadio.hasNextPage())
    }

    @Test
    fun `YouTubeAlbumRadio preserves normal initial load and continuation pagination`() = runBlocking {
        val albumSongs =
            listOf(
                fakeSongItem(id = "s1", albumName = "Debut Album"),
                fakeSongItem(id = "s2", albumName = "Debut Album"),
            )
        val page1 =
            NextResult(
                items = listOf(albumSongs[0], albumSongs[1], fakeSongItem(id = "r1", albumName = "Other")),
                continuation = "cont-2",
                endpoint = WatchEndpoint(playlistId = "OLAK_ok"),
            )
        val page2 =
            NextResult(
                items = listOf(fakeSongItem(id = "r2", albumName = "Other")),
                continuation = null,
                endpoint = WatchEndpoint(playlistId = "OLAK_ok"),
            )
        val radio =
            YouTubeAlbumRadio(
                playlistId = "OLAK_ok",
                fetchAlbumSongs = { Result.success(albumSongs) },
                fetchNextPage = { _, cont ->
                    Result.success(if (cont == null) page1 else page2)
                },
            )

        val initial = radio.getInitialStatus()
        assertEquals("Debut Album", initial.title)
        assertEquals(listOf("s1", "s2"), initial.items.map { it.mediaId })
        assertEquals(listOf("r1"), radio.nextPage().map { it.mediaId })
        assertTrue(radio.hasNextPage())
        assertEquals(listOf("r2"), radio.nextPage().map { it.mediaId })
        assertFalse(radio.hasNextPage())
    }

    @Test
    fun `LocalAlbumRadio handles empty songs, invalid startIndex, local-only album, and short nextPage safely`() =
        runBlocking {
            val localEmptyAlbum =
                AlbumWithSongs(
                    album = AlbumEntity(id = "local_1", title = "Local Empty", songCount = 0, duration = 0, isLocal = true),
                    artists = emptyList(),
                    songs = emptyList(),
                )
            var albumFetchCalled = false
            val emptyLocalRadio =
                LocalAlbumRadio(
                    albumWithSongs = localEmptyAlbum,
                    startIndex = 5,
                    fetchAlbum = {
                        albumFetchCalled = true
                        Result.failure(IllegalStateException("Should not fetch for local album"))
                    },
                )
            val emptyStatus = emptyLocalRadio.getInitialStatus()
            assertEquals("Local Empty", emptyStatus.title)
            assertTrue(emptyStatus.items.isEmpty())
            assertEquals(0, emptyStatus.mediaItemIndex)
            assertFalse(emptyLocalRadio.hasNextPage())
            assertTrue(emptyLocalRadio.nextPage().isEmpty())
            assertFalse(albumFetchCalled)

            val twoSongAlbum =
                AlbumWithSongs(
                    album = AlbumEntity(id = "MPREb_ok", title = "My Album", songCount = 2, duration = 200, isLocal = false),
                    artists = emptyList(),
                    songs = listOf(fakeDbSong("db1"), fakeDbSong("db2")),
                )
            val clampedRadio =
                LocalAlbumRadio(
                    albumWithSongs = twoSongAlbum,
                    startIndex = 10,
                    fetchAlbum = { Result.failure(IllegalStateException("Offline")) },
                )
            val clampedStatus = clampedRadio.getInitialStatus()
            assertEquals(1, clampedStatus.mediaItemIndex)
            assertTrue(clampedRadio.nextPage().isEmpty())
            assertFalse(clampedRadio.hasNextPage())

            val shortNextRadio =
                LocalAlbumRadio(
                    albumWithSongs = twoSongAlbum,
                    startIndex = -3,
                    fetchAlbum = {
                        Result.success(
                            AlbumPage(
                                album =
                                    AlbumItem(
                                        browseId = "MPREb_ok",
                                        playlistId = "OLAK_remote",
                                        title = "My Album",
                                        artists = emptyList(),
                                        thumbnail = "",
                                    ),
                                songs = emptyList(),
                                otherVersions = emptyList(),
                            ),
                        )
                    },
                    fetchNextPage = { _, _ ->
                        Result.success(
                            NextResult(
                                items = listOf(fakeSongItem(id = "only-1", albumName = "My Album")),
                                continuation = null,
                                endpoint = WatchEndpoint(playlistId = "OLAK_remote"),
                            ),
                        )
                    },
                )
            assertEquals(0, shortNextRadio.getInitialStatus().mediaItemIndex)
            assertTrue(shortNextRadio.nextPage().isEmpty())
            assertFalse(shortNextRadio.hasNextPage())
        }

    private fun fakeSongItem(
        id: String,
        albumName: String?,
    ): SongItem =
        SongItem(
            id = id,
            title = "Song $id",
            artists = emptyList(),
            album = albumName?.let { Album(name = it, id = "alb_$id") },
            duration = 180,
            thumbnail = "https://example.com/$id.jpg",
        )

    private fun fakeDbSong(id: String): Song =
        Song(
            song = SongEntity(id = id, title = "Song $id", duration = 100),
            artists = emptyList(),
        )
}
