/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Bundle
import android.os.Looper
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.datastore.preferences.core.edit
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.PlaylistItem
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.HomePage
import com.metrolist.innertube.pages.PlaylistPage
import com.metrolist.innertube.pages.SearchResult
import com.metrolist.music.R
import com.metrolist.music.constants.AndroidAutoSectionsOrderKey
import com.metrolist.music.constants.AndroidAutoYouTubePlaylistsKey
import com.metrolist.music.constants.AutoRadioQueueKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.MediaSessionConstants
import com.metrolist.music.constants.PersistentQueueKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.PersistQueue
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.playback.queues.Queue
import com.metrolist.music.ui.screens.settings.AndroidAutoSection
import com.metrolist.music.ui.screens.settings.serializeSections
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.IOException
import java.io.ObjectOutputStream
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MediaLibrarySessionCallbackTest {

    private lateinit var context: Context
    private lateinit var database: MusicDatabase
    private lateinit var player: TestPlayer
    private lateinit var callback: MediaLibrarySessionCallback
    private lateinit var session: MediaLibrarySession
    private lateinit var controllerInfo: MediaSession.ControllerInfo

    private var fakeDownloads: Map<String, Download> = emptyMap()
    private val fakeYouTube = FakeYouTubeProvider()

    @Before
    fun setUp() {
        val baseContext: Context = ApplicationProvider.getApplicationContext()
        context = createResourceAwareContext(baseContext)
        resetDatabaseAndFiles()
        database = InternalDatabase.newInstance(context)
        player = TestPlayer()
        callback = MediaLibrarySessionCallback(
            context = context,
            database = database,
            downloadsProvider = { fakeDownloads },
        ).apply {
            youtubeProvider = fakeYouTube
        }
        session = MediaLibrarySession.Builder(context, player, callback)
            .setId("auto-test-${sessionCounter.incrementAndGet()}")
            .build()
        controllerInfo = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.google.android.projection.gearhead",
            1000,
            1000,
            MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION,
            MediaSession.ControllerInfo.LEGACY_CONTROLLER_INTERFACE_VERSION,
            true,
            Bundle.EMPTY,
            true,
        )
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit { it.clear() }
        }
    }

    @After
    fun tearDown() {
        callback.release()
        session.release()
        player.release()
        ShadowLooper.idleMainLooper()
        runCatching { database.close() }
        resetDatabaseAndFiles()
    }

    private fun resetDatabaseAndFiles() {
        val dbFile = context.getDatabasePath(InternalDatabase.DB_NAME)
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
        context.filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).delete()
    }

    private fun <T> awaitFuture(future: ListenableFuture<T>): T {
        val deadline = System.currentTimeMillis() + 30_000L
        while (!future.isDone && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        ShadowLooper.idleMainLooper()
        return future.get(1, TimeUnit.SECONDS)
    }

    private fun seedSampleLibrary() = runBlocking(Dispatchers.IO) {
        val now = LocalDateTime.of(2026, 6, 1, 12, 0)
        val artistQueen = ArtistEntity(id = "ar_queen", name = "Queen")
        val artistPink = ArtistEntity(id = "ar_pink", name = "Pink Floyd")
        val albumNight = AlbumEntity(
            id = "al_night",
            title = "A Night at the Opera",
            songCount = 1,
            duration = 354,
            inLibrary = now,
        )
        val song1 = SongEntity(
            id = "song_bohemian",
            title = "Bohemian Rhapsody",
            duration = 354,
            albumId = albumNight.id,
            albumName = albumNight.title,
            thumbnailUrl = "https://example.com/bohemian.jpg",
            liked = true,
            likedDate = now,
            inLibrary = now,
        )
        val song2 = SongEntity(
            id = "song_time",
            title = "Time",
            duration = 413,
            albumId = null,
            albumName = "Dark Side of the Moon",
            thumbnailUrl = "https://example.com/time.jpg",
            liked = false,
            inLibrary = now.plusMinutes(1),
        )
        val playlist = PlaylistEntity(
            id = "pl_roadtrip",
            name = "Road Trip",
            browseId = "VL_saved_mix",
            bookmarkedAt = now,
        )

        database.insert(artistQueen)
        database.insert(artistPink)
        database.insert(albumNight)
        database.insert(song1)
        database.insert(song2)
        database.insert(SongArtistMap(songId = song1.id, artistId = artistQueen.id, position = 0))
        database.insert(SongArtistMap(songId = song2.id, artistId = artistPink.id, position = 0))
        database.insert(SongAlbumMap(songId = song1.id, albumId = albumNight.id, index = 0))
        database.insert(playlist)
        database.insert(PlaylistSongMap(playlistId = playlist.id, songId = song1.id, position = 0))
        database.insert(PlaylistSongMap(playlistId = playlist.id, songId = song2.id, position = 1))
    }

    @Test
    fun `onGetLibraryRoot returns browsable root with search and list content styles`() {
        val result = awaitFuture(callback.onGetLibraryRoot(session, controllerInfo, null))
        assertEquals(LibraryResult.RESULT_SUCCESS, result.resultCode)
        val root = result.value!!
        assertEquals(MusicService.ROOT, root.mediaId)
        assertTrue(root.mediaMetadata.isBrowsable == true)
        assertFalse(root.mediaMetadata.isPlayable == true)

        val extras = result.params?.extras!!
        assertTrue(extras.getBoolean("android.media.browse.SEARCH_SUPPORTED"))
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            extras.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE),
        )
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            extras.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE),
        )
    }

    @Test
    fun `onGetChildren root respects section order, disabled fallback, and YouTube mixes toggle`() {
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit { prefs ->
                prefs[AndroidAutoSectionsOrderKey] = serializeSections(
                    listOf(
                        AndroidAutoSection.PLAYLISTS to true,
                        AndroidAutoSection.SONGS to true,
                        AndroidAutoSection.LIKED to false,
                        AndroidAutoSection.ARTISTS to false,
                        AndroidAutoSection.ALBUMS to false,
                    ),
                )
                prefs[AndroidAutoYouTubePlaylistsKey] = true
            }
        }

        val rootResult = awaitFuture(
            callback.onGetChildren(session, controllerInfo, MusicService.ROOT, 0, 20, null),
        )
        assertEquals(LibraryResult.RESULT_SUCCESS, rootResult.resultCode)
        assertEquals(
            listOf(MusicService.PLAYLIST, MusicService.SONG, MusicService.YOUTUBE_PLAYLIST),
            rootResult.value!!.map { it.mediaId },
        )

        // When every section is disabled, Liked Songs remains as a safe fallback root entry.
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit { prefs ->
                prefs[AndroidAutoSectionsOrderKey] = serializeSections(
                    AndroidAutoSection.entries.map { it to false },
                )
                prefs[AndroidAutoYouTubePlaylistsKey] = false
            }
        }
        val fallbackResult = awaitFuture(
            callback.onGetChildren(session, controllerInfo, MusicService.ROOT, 0, 20, null),
        )
        assertEquals(
            listOf("${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}"),
            fallbackResult.value!!.map { it.mediaId },
        )
    }

    @Test
    fun `onGetChildren supports empty library safely across all categories`() {
        val categories = listOf(
            MusicService.SONG,
            MusicService.ARTIST,
            MusicService.ALBUM,
            "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
            "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}",
            MusicService.YOUTUBE_PLAYLIST,
            "unknown_parent",
            "",
        )
        categories.forEach { parentId ->
            val result = awaitFuture(callback.onGetChildren(session, controllerInfo, parentId, 0, 50, null))
            assertEquals("Expected success for $parentId", LibraryResult.RESULT_SUCCESS, result.resultCode)
            assertTrue("Expected empty children for $parentId", result.value!!.isEmpty())
        }
    }

    @Test
    fun `onGetChildren browses songs, artists, albums, playlists, downloads, and mixes without duplicates`() {
        seedSampleLibrary()
        fakeDownloads = mapOf(
            "song_time" to Download(
                DownloadRequest.Builder("song_time", "https://example.com/time".toUri()).build(),
                Download.STATE_COMPLETED,
                10L,
                100L,
                1024L,
                Download.STOP_REASON_NONE,
                Download.FAILURE_REASON_NONE,
            ),
            "song_bohemian" to Download(
                DownloadRequest.Builder("song_bohemian", "https://example.com/bohemian".toUri()).build(),
                Download.STATE_QUEUED,
                10L,
                200L,
                1024L,
                Download.STOP_REASON_NONE,
                Download.FAILURE_REASON_NONE,
            ),
        )

        val songs = awaitFuture(callback.onGetChildren(session, controllerInfo, MusicService.SONG, 0, 50, null)).value!!
        assertEquals(2, songs.size)
        assertTrue(songs.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })
        assertEquals(
            "https://example.com/bohemian.jpg",
            songs.first { it.mediaId.endsWith("song_bohemian") }.mediaMetadata.extras?.getString("artwork_uri"),
        )

        val playlists = awaitFuture(callback.onGetChildren(session, controllerInfo, MusicService.PLAYLIST, 0, 50, null)).value!!
        assertEquals(
            listOf(
                "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}",
                "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}",
                "${MusicService.PLAYLIST}/pl_roadtrip",
            ),
            playlists.map { it.mediaId },
        )

        val downloadedChildren = awaitFuture(
            callback.onGetChildren(
                session,
                controllerInfo,
                "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}",
                0,
                50,
                null,
            ),
        ).value!!
        assertEquals(
            listOf(
                "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}/${MusicService.SHUFFLE_ACTION}",
                "${MusicService.PLAYLIST}/${PlaylistEntity.DOWNLOADED_PLAYLIST_ID}/song_time",
            ),
            downloadedChildren.map { it.mediaId },
        )

        // YouTube mixes: enables continuation fetch, filters already saved VL_saved_mix, deduplicates.
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit { it[AndroidAutoYouTubePlaylistsKey] = true }
        }
        fakeYouTube.homePages = mapOf(
            null to Result.success(
                HomePage(
                    chips = null,
                    sections = listOf(
                        HomePage.Section(
                            title = "Mixes",
                            label = null,
                            thumbnail = null,
                            endpoint = null,
                            items = listOf(
                                playlistItem("VL_saved_mix", "Already Saved"),
                                playlistItem("VL_mix_1", "Daily Mix 1"),
                            ),
                        ),
                    ),
                    continuation = "page2",
                ),
            ),
            "page2" to Result.success(
                HomePage(
                    chips = null,
                    sections = listOf(
                        HomePage.Section(
                            title = "More",
                            label = null,
                            thumbnail = null,
                            endpoint = null,
                            items = listOf(
                                playlistItem("VL_mix_1", "Daily Mix 1 Duplicate"),
                                playlistItem("VL_mix_2", "Daily Mix 2"),
                            ),
                        ),
                    ),
                    continuation = null,
                ),
            ),
        )
        val mixes = awaitFuture(
            callback.onGetChildren(session, controllerInfo, MusicService.YOUTUBE_PLAYLIST, 0, 50, null),
        ).value!!
        assertEquals(
            listOf("${MusicService.YOUTUBE_PLAYLIST}/VL_mix_1", "${MusicService.YOUTUBE_PLAYLIST}/VL_mix_2"),
            mixes.map { it.mediaId },
        )

        // Pagination on onGetChildren
        val page0Songs = awaitFuture(
            callback.onGetChildren(session, controllerInfo, MusicService.SONG, 0, 1, null),
        ).value!!
        val page1Songs = awaitFuture(
            callback.onGetChildren(session, controllerInfo, MusicService.SONG, 1, 1, null),
        ).value!!
        assertEquals(1, page0Songs.size)
        assertEquals(1, page1Songs.size)
        assertFalse(page0Songs[0].mediaId == page1Songs[0].mediaId)

        // Network failure in YouTube mixes returns empty safely without throwing
        fakeYouTube.homePages = emptyMap()
        val offlineMixes = awaitFuture(
            callback.onGetChildren(session, controllerInfo, MusicService.YOUTUBE_PLAYLIST, 0, 50, null),
        )
        assertEquals(LibraryResult.RESULT_SUCCESS, offlineMixes.resultCode)
        assertTrue(offlineMixes.value!!.isEmpty())
    }

    @Test
    fun `paginate and parseMediaId handle bounds, overflow, and encoded search paths`() {
        val list = (1..5).toList()
        assertEquals(listOf(1, 2), MediaLibrarySessionCallback.paginate(list, page = 0, pageSize = 2))
        assertEquals(listOf(3, 4), MediaLibrarySessionCallback.paginate(list, page = 1, pageSize = 2))
        assertEquals(listOf(5), MediaLibrarySessionCallback.paginate(list, page = 2, pageSize = 2))
        assertEquals(emptyList<Int>(), MediaLibrarySessionCallback.paginate(list, page = 3, pageSize = 2))
        assertEquals(list, MediaLibrarySessionCallback.paginate(list, page = 0, pageSize = Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), MediaLibrarySessionCallback.paginate(list, page = 1, pageSize = Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), MediaLibrarySessionCallback.paginate(list, page = -1, pageSize = 2))
        assertEquals(emptyList<Int>(), MediaLibrarySessionCallback.paginate(list, page = 0, pageSize = 0))

        assertNull(MediaLibrarySessionCallback.parseMediaId(""))
        assertNull(MediaLibrarySessionCallback.parseMediaId("   "))

        val searchPrefix = MediaLibrarySessionCallback.encodeSearchPathPrefix("AC/DC Live")
        val parsedSearchSong = MediaLibrarySessionCallback.parseMediaId("$searchPrefix/song_123")!!
        assertEquals(MusicService.SEARCH, parsedSearchSong.root)
        assertEquals("AC/DC Live", parsedSearchSong.query)
        assertEquals("song_123", parsedSearchSong.itemId)

        val parsedAlbum = MediaLibrarySessionCallback.parseMediaId("${MusicService.ALBUM}/al_1/s_2")!!
        assertEquals(MusicService.ALBUM, parsedAlbum.root)
        assertEquals("al_1", parsedAlbum.containerId)
        assertEquals("s_2", parsedAlbum.itemId)
    }

    @Test
    fun `onSearch and onGetSearchResult combine local, online, and virtual categories without duplicates and handle failures`() {
        seedSampleLibrary()
        fakeYouTube.searchResults["bohemian"] = Result.success(
            SearchResult(
                items = listOf(
                    // Duplicate of local song_bohemian by same title & artist -> should be skipped.
                    songItem("yt_dup_bohemian", "Bohemian Rhapsody", "Queen"),
                    songItem("yt_new_live", "Bohemian Rhapsody (Live Aid)", "Queen"),
                ),
            ),
        )

        val badSearch = awaitFuture(callback.onSearch(session, controllerInfo, "   ", null))
        assertEquals(SessionError.ERROR_BAD_VALUE, badSearch.resultCode)

        val searchVoid = awaitFuture(callback.onSearch(session, controllerInfo, "bohemian", null))
        assertEquals(LibraryResult.RESULT_SUCCESS, searchVoid.resultCode)

        val results = awaitFuture(
            callback.onGetSearchResult(session, controllerInfo, "bohemian", 0, 20, null),
        ).value!!
        val mediaIds = results.map { it.mediaId }
        val expectedPrefix = MediaLibrarySessionCallback.encodeSearchPathPrefix("bohemian")
        assertTrue(mediaIds.contains("$expectedPrefix/song_bohemian"))
        assertTrue(mediaIds.contains("$expectedPrefix/yt_new_live"))
        assertFalse(mediaIds.contains("$expectedPrefix/yt_dup_bohemian"))
        assertEquals(mediaIds.distinct().size, mediaIds.size)

        // Virtual playlist search and YouTube network error still return local items cleanly.
        fakeYouTube.searchResults["liked songs"] = Result.failure(IOException("Network offline"))
        awaitFuture(callback.onSearch(session, controllerInfo, "liked songs", null))
        val likedSearch = awaitFuture(
            callback.onGetSearchResult(session, controllerInfo, "liked songs", 0, 20, null),
        ).value!!
        assertTrue(
            likedSearch.any {
                it.mediaId == "${MusicService.PLAYLIST}/${PlaylistEntity.LIKED_PLAYLIST_ID}"
            },
        )
    }

    @Test
    fun `onSetMediaItems plays browsed tree items, playlist shuffle, and YouTube playlist with filters`() {
        seedSampleLibrary()
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit {
                it[HideExplicitKey] = true
                it[AutoRadioQueueKey] = false
            }
        }

        // Playlist specific song
        val playlistPlay = awaitFuture(
            callback.onSetMediaItems(
                session,
                controllerInfo,
                mutableListOf(
                    MediaItem.Builder().setMediaId("${MusicService.PLAYLIST}/pl_roadtrip/song_time").build(),
                ),
                0,
                0L,
            ),
        )
        assertEquals(2, playlistPlay.mediaItems.size)
        assertEquals(1, playlistPlay.startIndex)
        assertEquals("song_time", playlistPlay.mediaItems[1].mediaId)

        // Playlist shuffle
        val shuffledPlay = awaitFuture(
            callback.onSetMediaItems(
                session,
                controllerInfo,
                mutableListOf(
                    MediaItem.Builder()
                        .setMediaId("${MusicService.PLAYLIST}/pl_roadtrip/${MusicService.SHUFFLE_ACTION}")
                        .build(),
                ),
                0,
                0L,
            ),
        )
        assertEquals(2, shuffledPlay.mediaItems.size)
        assertEquals(0, shuffledPlay.startIndex)

        // YouTube playlist filters explicit songs
        fakeYouTube.playlists["VL_mix_1"] = Result.success(
            PlaylistPage(
                playlist = playlistItem("VL_mix_1", "Mix 1"),
                songs = listOf(
                    songItem("yt_explicit", "Explicit Track", "Artist", explicit = true),
                    songItem("yt_clean", "Clean Track", "Artist", explicit = false),
                ),
                songsContinuation = null,
                continuation = null,
            ),
        )
        val ytPlay = awaitFuture(
            callback.onSetMediaItems(
                session,
                controllerInfo,
                mutableListOf(
                    MediaItem.Builder().setMediaId("${MusicService.YOUTUBE_PLAYLIST}/VL_mix_1/yt_clean").build(),
                ),
                0,
                0L,
            ),
        )
        assertEquals(listOf("yt_clean"), ytPlay.mediaItems.map { it.mediaId })
        assertEquals(0, ytPlay.startIndex)
    }

    @Test
    fun `onSetMediaItems resolves voice search for playlist, album, artist, song, radio, and no-results`() {
        seedSampleLibrary()
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit { it[AutoRadioQueueKey] = true }
        }

        // Playlist voice query ("play my liked songs playlist")
        val likedVoiceItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery("play my liked songs playlist")
                    .build(),
            ).build()
        val likedVoiceResult = awaitFuture(
            callback.onSetMediaItems(session, controllerInfo, mutableListOf(likedVoiceItem), 0, 0L),
        )
        assertEquals(listOf("song_bohemian"), likedVoiceResult.mediaItems.map { it.mediaId })

        // Album voice query with album focus
        val albumVoiceItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery("A Night at the Opera")
                    .setExtras(
                        Bundle().apply {
                            putString(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE)
                        },
                    ).build(),
            ).build()
        val albumVoiceResult = awaitFuture(
            callback.onSetMediaItems(session, controllerInfo, mutableListOf(albumVoiceItem), 0, 0L),
        )
        assertEquals(listOf("song_bohemian"), albumVoiceResult.mediaItems.map { it.mediaId })

        // Artist voice query with artist focus
        val artistVoiceItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery("Pink Floyd")
                    .setExtras(
                        Bundle().apply {
                            putString(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE)
                        },
                    ).build(),
            ).build()
        val artistVoiceResult = awaitFuture(
            callback.onSetMediaItems(session, controllerInfo, mutableListOf(artistVoiceItem), 0, 0L),
        )
        assertEquals(listOf("song_time"), artistVoiceResult.mediaItems.map { it.mediaId })

        // Song voice query adopts radio queue when AutoRadioQueueKey is true
        val radioItem = songItem("yt_radio_next", "Another One Bites The Dust", "Queen").toMediaItem()
        val matchedBohemian = songItem("song_bohemian", "Bohemian Rhapsody", "Queen").toMediaItem()
        fakeYouTube.radioResponse = { songMeta ->
            val queue = ListQueue(title = songMeta.title, items = listOf(matchedBohemian, radioItem))
            queue to Queue.Status(title = songMeta.title, items = listOf(matchedBohemian, radioItem), mediaItemIndex = 0)
        }
        val songVoiceItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery("Bohemian Rhapsody")
                    .build(),
            ).build()
        val songVoiceResult = awaitFuture(
            callback.onSetMediaItems(session, controllerInfo, mutableListOf(songVoiceItem), 0, 0L),
        )
        assertEquals(listOf("song_bohemian", "yt_radio_next"), songVoiceResult.mediaItems.map { it.mediaId })

        // Unmatched voice query with offline YouTube returns empty safely
        fakeYouTube.searchResults.clear()
        val emptyVoiceItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery("Nonexistent Song XYZ123")
                    .build(),
            ).build()
        val emptyVoiceResult = awaitFuture(
            callback.onSetMediaItems(session, controllerInfo, mutableListOf(emptyVoiceItem), 0, 0L),
        )
        assertTrue(emptyVoiceResult.mediaItems.isEmpty())
        assertEquals(C.INDEX_UNSET, emptyVoiceResult.startIndex)
    }

    @Test
    fun `onAddMediaItems resolves browsed tree ids, deduplicates, and skips deleted or missing songs`() {
        seedSampleLibrary()
        val resolved = awaitFuture(
            callback.onAddMediaItems(
                session,
                controllerInfo,
                mutableListOf(
                    MediaItem.Builder().setMediaId("${MusicService.SONG}/song_bohemian").build(),
                    MediaItem.Builder().setMediaId("${MusicService.SONG}/song_bohemian").build(),
                    MediaItem.Builder().setMediaId("${MusicService.SONG}/deleted_song_id").build(),
                ),
            ),
        )
        assertEquals(1, resolved.size)
        assertEquals("song_bohemian", resolved[0].mediaId)
    }

    @Test
    fun `reconnecting controller and callback release behave safely`() {
        val firstConnect = callback.onConnect(session, controllerInfo)
        val reconnect = callback.onConnect(session, controllerInfo)
        assertTrue(firstConnect.isAccepted)
        assertTrue(reconnect.isAccepted)

        callback.release()
        // Recreating callback after release/service recreation works cleanly against persisted DB.
        seedSampleLibrary()
        val recreatedCallback = MediaLibrarySessionCallback(
            context = context,
            database = database,
            downloadsProvider = { fakeDownloads },
        ).apply {
            youtubeProvider = fakeYouTube
        }
        try {
            val recreatedSession = MediaLibrarySession.Builder(context, player, recreatedCallback)
                .setId("auto-recreate-${sessionCounter.incrementAndGet()}")
                .build()
            try {
                val root = awaitFuture(recreatedCallback.onGetLibraryRoot(recreatedSession, controllerInfo, null))
                assertEquals(LibraryResult.RESULT_SUCCESS, root.resultCode)
                val songs = awaitFuture(
                    recreatedCallback.onGetChildren(recreatedSession, controllerInfo, MusicService.SONG, 0, 10, null),
                )
                assertEquals(2, songs.value!!.size)
            } finally {
                recreatedSession.release()
            }
        } finally {
            recreatedCallback.release()
        }
    }

    @Test
    fun `onGetItem resolves folders, containers, songs, and errors for blank or missing ids`() {
        seedSampleLibrary()
        assertEquals(
            MusicService.ROOT,
            awaitFuture(callback.onGetItem(session, controllerInfo, MusicService.ROOT)).value?.mediaId,
        )
        assertEquals(
            "${MusicService.ALBUM}/al_night",
            awaitFuture(callback.onGetItem(session, controllerInfo, "${MusicService.ALBUM}/al_night")).value?.mediaId,
        )
        assertEquals(
            "${MusicService.SONG}/song_bohemian",
            awaitFuture(callback.onGetItem(session, controllerInfo, "${MusicService.SONG}/song_bohemian")).value?.mediaId,
        )
        assertEquals(
            SessionError.ERROR_BAD_VALUE,
            awaitFuture(callback.onGetItem(session, controllerInfo, "  ")).resultCode,
        )
        assertEquals(
            SessionError.ERROR_UNKNOWN,
            awaitFuture(callback.onGetItem(session, controllerInfo, "${MusicService.SONG}/missing_id")).resultCode,
        )
    }

    @Test
    fun `onConnect and onCustomCommand grant commands and toggle playback actions`() {
        val connection = callback.onConnect(session, controllerInfo)
        assertTrue(connection.isAccepted)
        assertTrue(connection.availablePlayerCommands.contains(Player.COMMAND_PLAY_PAUSE))
        assertTrue(connection.availablePlayerCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(connection.availablePlayerCommands.contains(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertTrue(connection.availableSessionCommands.contains(MediaSessionConstants.CommandToggleLike))
        assertTrue(connection.availableSessionCommands.contains(MediaSessionConstants.CommandToggleShuffle))
        assertTrue(connection.availableSessionCommands.contains(MediaSessionConstants.CommandToggleRepeatMode))

        var likedCalled = false
        var radioCalled = false
        var libraryCalled = false
        var addToPlaylistCalled = false
        callback.toggleLike = { likedCalled = true }
        callback.toggleStartRadio = { radioCalled = true }
        callback.toggleLibrary = { libraryCalled = true }
        callback.addToTargetPlaylist = { addToPlaylistCalled = true }

        assertEquals(
            SessionResult.RESULT_SUCCESS,
            awaitFuture(
                callback.onCustomCommand(session, controllerInfo, MediaSessionConstants.CommandToggleLike, Bundle.EMPTY),
            ).resultCode,
        )
        assertTrue(likedCalled)

        assertEquals(
            SessionResult.RESULT_SUCCESS,
            awaitFuture(
                callback.onCustomCommand(
                    session,
                    controllerInfo,
                    MediaSessionConstants.CommandToggleStartRadio,
                    Bundle.EMPTY,
                ),
            ).resultCode,
        )
        assertTrue(radioCalled)

        assertEquals(
            SessionResult.RESULT_SUCCESS,
            awaitFuture(
                callback.onCustomCommand(session, controllerInfo, MediaSessionConstants.CommandToggleLibrary, Bundle.EMPTY),
            ).resultCode,
        )
        assertTrue(libraryCalled)

        assertEquals(
            SessionResult.RESULT_SUCCESS,
            awaitFuture(
                callback.onCustomCommand(
                    session,
                    controllerInfo,
                    MediaSessionConstants.CommandAddToTargetPlaylist,
                    Bundle.EMPTY,
                ),
            ).resultCode,
        )
        assertTrue(addToPlaylistCalled)

        assertFalse(player.shuffleModeEnabled)
        awaitFuture(
            callback.onCustomCommand(session, controllerInfo, MediaSessionConstants.CommandToggleShuffle, Bundle.EMPTY),
        )
        ShadowLooper.idleMainLooper()
        assertTrue(player.shuffleModeEnabled)

        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
        awaitFuture(
            callback.onCustomCommand(session, controllerInfo, MediaSessionConstants.CommandToggleRepeatMode, Bundle.EMPTY),
        )
        ShadowLooper.idleMainLooper()
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)

        assertEquals(
            SessionError.ERROR_NOT_SUPPORTED,
            awaitFuture(
                callback.onCustomCommand(
                    session,
                    controllerInfo,
                    SessionCommand("unsupported_action", Bundle.EMPTY),
                    Bundle.EMPTY,
                ),
            ).resultCode,
        )
    }

    @Test
    fun `onPlaybackResumption restores persisted queue, falls back to liked songs, and handles empty state`() {
        // Empty DB + no persisted queue -> empty resumption result
        val emptyResume = awaitFuture(callback.onPlaybackResumption(session, controllerInfo, true))
        assertTrue(emptyResume.mediaItems.isEmpty())
        assertEquals(C.INDEX_UNSET, emptyResume.startIndex)

        // Seed library -> falls back to liked songs
        seedSampleLibrary()
        val dbResume = awaitFuture(callback.onPlaybackResumption(session, controllerInfo, true))
        assertEquals(listOf("song_bohemian"), dbResume.mediaItems.map { it.mediaId })
        assertEquals(0, dbResume.startIndex)

        // Write persisted queue -> restores persisted queue with clamped index and position
        val persisted = PersistQueue(
            title = "Persisted Mix",
            items = listOf(
                songItem("p1", "Track One", "Artist 1").toMediaMetadata(),
                songItem("p2", "Track Two", "Artist 2").toMediaMetadata(),
            ),
            mediaItemIndex = 1,
            position = 42_000L,
        )
        ObjectOutputStream(context.filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).outputStream()).use {
            it.writeObject(persisted)
        }
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit { it[PersistentQueueKey] = true }
        }

        val fullResume = awaitFuture(callback.onPlaybackResumption(session, controllerInfo, true))
        assertEquals(listOf("p1", "p2"), fullResume.mediaItems.map { it.mediaId })
        assertEquals(1, fullResume.startIndex)
        assertEquals(42_000L, fullResume.startPositionMs)

        // Preview-only resumption (isForPlayback = false) returns single item at index 0
        val previewResume = awaitFuture(callback.onPlaybackResumption(session, controllerInfo, false))
        assertEquals(listOf("p2"), previewResume.mediaItems.map { it.mediaId })
        assertEquals(0, previewResume.startIndex)
        assertEquals(42_000L, previewResume.startPositionMs)
    }

    private fun songItem(
        id: String,
        title: String,
        artistName: String,
        explicit: Boolean = false,
    ): SongItem =
        SongItem(
            id = id,
            title = title,
            artists = listOf(Artist(name = artistName, id = "ar_${artistName.lowercase()}")),
            thumbnail = "https://example.com/$id.jpg",
            explicit = explicit,
        )

    private fun playlistItem(
        id: String,
        title: String,
    ): PlaylistItem =
        PlaylistItem(
            id = id,
            title = title,
            author = Artist(name = "YouTube Music", id = null),
            songCountText = "10 songs",
            thumbnail = "https://example.com/$id.jpg",
            playEndpoint = null,
            shuffleEndpoint = null,
            radioEndpoint = null,
        )

    private class FakeYouTubeProvider : AndroidAutoYouTubeProvider {
        var homePages: Map<String?, Result<HomePage>> = emptyMap()
        val playlists: MutableMap<String, Result<PlaylistPage>> = mutableMapOf()
        val searchResults: MutableMap<String, Result<SearchResult>> = mutableMapOf()
        var radioResponse: (com.metrolist.music.models.MediaMetadata) -> Pair<Queue, Queue.Status?> = { song ->
            ListQueue(title = song.title, items = emptyList()) to null
        }

        override suspend fun home(continuation: String?): Result<HomePage> =
            homePages[continuation] ?: Result.failure(IOException("No home page configured"))

        override suspend fun playlist(playlistId: String): Result<PlaylistPage> =
            playlists[playlistId] ?: Result.failure(IOException("No playlist configured"))

        override suspend fun searchSongs(query: String): Result<SearchResult> =
            searchResults[query.lowercase()] ?: Result.failure(IOException("Offline"))

        override suspend fun getRadioQueue(
            song: com.metrolist.music.models.MediaMetadata,
            hideExplicit: Boolean,
            hideVideoSongs: Boolean,
        ): Pair<Queue, Queue.Status?> = radioResponse(song)
    }

    private class TestPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private var currentRepeatMode: Int = REPEAT_MODE_OFF
        private var currentShuffleModeEnabled: Boolean = false

        override fun getState(): State =
            State.Builder()
                .setAvailableCommands(
                    Player.Commands.Builder()
                        .addAllCommands()
                        .build(),
                )
                .setRepeatMode(currentRepeatMode)
                .setShuffleModeEnabled(currentShuffleModeEnabled)
                .build()

        override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
            currentRepeatMode = repeatMode
            return Futures.immediateVoidFuture()
        }

        override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
            currentShuffleModeEnabled = shuffleModeEnabled
            return Futures.immediateVoidFuture()
        }

        override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
    }

    private fun createResourceAwareContext(base: Context): Context {
        val stringMap = mapOf(
            R.string.app_name to "Sargam",
            R.string.songs to "Songs",
            R.string.artists to "Artists",
            R.string.albums to "Albums",
            R.string.playlists to "Playlists",
            R.string.liked_songs to "Liked songs",
            R.string.downloaded_songs to "Downloaded songs",
            R.string.mixes to "Mixes",
            R.string.shuffle to "Shuffle",
            R.string.and to "and",
        )
        val drawableEntries = mapOf(
            R.drawable.favorite to "favorite",
            R.drawable.music_note to "music_note",
            R.drawable.artist to "artist",
            R.drawable.album to "album",
            R.drawable.queue_music to "queue_music",
            R.drawable.explore_outlined to "explore_outlined",
            R.drawable.download to "download",
            R.drawable.shuffle to "shuffle",
        )
        @Suppress("DEPRECATION")
        val testResources = object : Resources(
            base.assets,
            base.resources.displayMetrics,
            base.resources.configuration,
        ) {
            override fun getString(id: Int): String =
                stringMap[id] ?: runCatching { super.getString(id) }.getOrElse { "string_$id" }

            override fun getString(id: Int, vararg formatArgs: Any?): String =
                stringMap[id]?.let { String.format(it, *formatArgs) }
                    ?: runCatching { super.getString(id, *formatArgs) }.getOrElse { "string_$id" }

            override fun getText(id: Int): CharSequence = getString(id)

            override fun getText(id: Int, def: CharSequence?): CharSequence =
                stringMap[id] ?: runCatching { super.getText(id, def) }.getOrNull() ?: def ?: "string_$id"

            override fun getQuantityString(id: Int, quantity: Int): String =
                if (id == R.plurals.n_song) {
                    if (quantity == 1) "$quantity song" else "$quantity songs"
                } else {
                    runCatching { super.getQuantityString(id, quantity) }.getOrElse { "$quantity" }
                }

            override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String =
                if (id == R.plurals.n_song) {
                    val count = formatArgs.firstOrNull() ?: quantity
                    if (quantity == 1) "$count song" else "$count songs"
                } else {
                    runCatching { super.getQuantityString(id, quantity, *formatArgs) }.getOrElse { "$quantity" }
                }

            override fun getQuantityText(id: Int, quantity: Int): CharSequence =
                getQuantityString(id, quantity)

            override fun getResourcePackageName(resid: Int): String =
                if (drawableEntries.containsKey(resid) || stringMap.containsKey(resid) || resid == R.plurals.n_song) {
                    base.packageName
                } else {
                    super.getResourcePackageName(resid)
                }

            override fun getResourceTypeName(resid: Int): String =
                when {
                    drawableEntries.containsKey(resid) -> "drawable"
                    stringMap.containsKey(resid) -> "string"
                    resid == R.plurals.n_song -> "plurals"
                    else -> super.getResourceTypeName(resid)
                }

            override fun getResourceEntryName(resid: Int): String =
                drawableEntries[resid] ?: super.getResourceEntryName(resid)
        }

        return object : ContextWrapper(base) {
            override fun getResources(): Resources = testResources
        }
    }

    private companion object {
        val sessionCounter = AtomicInteger(0)
    }
}
