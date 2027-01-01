package com.metrolist.music.viewmodels

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.pages.AlbumPage
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.AlbumArtistMap
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.utils.SyncUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SavedStateHandleSafetyTest {
    private lateinit var application: Application
    private lateinit var database: MusicDatabase
    private lateinit var syncUtils: SyncUtils

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        val internalDb =
            Room.inMemoryDatabaseBuilder(
                application,
                InternalDatabase::class.java,
            ).allowMainThreadQueries().build()
        database = MusicDatabase(delegate = internalDb)
        syncUtils = SyncUtils(application, database)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private fun invalidHandles(key: String): List<SavedStateHandle> =
        listOf(
            SavedStateHandle(),
            SavedStateHandle(mapOf(key to null)),
            SavedStateHandle(mapOf(key to "")),
            SavedStateHandle(mapOf(key to "   ")),
        )

    private suspend fun <T> awaitFlowValue(
        flow: StateFlow<T>,
        timeoutMs: Long = 5_000L,
        predicate: (T) -> Boolean,
    ): T {
        val latest = AtomicReference(flow.value)
        return kotlinx.coroutines.coroutineScope {
            val job = launch(Dispatchers.Default) {
                flow.collect { latest.set(it) }
            }
            try {
                withTimeout(timeoutMs.milliseconds) {
                    while (!predicate(latest.get())) {
                        ShadowLooper.idleMainLooper()
                        delay(15.milliseconds)
                    }
                    ShadowLooper.idleMainLooper()
                }
                latest.get()
            } finally {
                job.cancel()
            }
        }
    }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs.milliseconds) {
            while (!predicate()) {
                ShadowLooper.idleMainLooper()
                delay(15.milliseconds)
            }
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun `AlbumViewModel handles missing, null, empty, whitespace, and valid albumId`() =
        runBlocking {
            val fetchCalls = AtomicInteger(0)
            for (handle in invalidHandles("albumId")) {
                val vm =
                    AlbumViewModel(
                        database = database,
                        savedStateHandle = handle,
                        fetchAlbum = {
                            fetchCalls.incrementAndGet()
                            Result.failure<AlbumPage>(IOException("Should not be called"))
                        },
                    )
                val store = ViewModelStore().apply { put("vm", vm) }
                try {
                    ShadowLooper.idleMainLooper()
                    assertTrue(vm.albumId.isBlank())
                    assertNull(vm.albumWithSongs.value)
                    assertEquals(0, fetchCalls.get())
                } finally {
                    store.clear()
                }
            }

            database.withTransaction {
                insert(AlbumEntity(id = "alb-1", title = "Valid Album", songCount = 1, duration = 120))
            }
            val validVm =
                AlbumViewModel(
                    database = database,
                    savedStateHandle = SavedStateHandle(mapOf("albumId" to "alb-1")),
                    fetchAlbum = {
                        fetchCalls.incrementAndGet()
                        Result.failure<AlbumPage>(IOException("Offline stub"))
                    },
                )
            val store = ViewModelStore().apply { put("vm", validVm) }
            try {
                awaitCondition { fetchCalls.get() == 1 && validVm.albumWithSongs.value != null }
                assertEquals("alb-1", validVm.albumId)
                assertEquals("Valid Album", validVm.albumWithSongs.value?.album?.title)
            } finally {
                store.clear()
            }
        }

    @Test
    fun `ArtistAlbumsViewModel handles missing, null, empty, whitespace, and valid artistId`() =
        runBlocking {
            for (handle in invalidHandles("artistId")) {
                val vm = ArtistAlbumsViewModel(database, handle)
                val store = ViewModelStore().apply { put("vm", vm) }
                try {
                    assertNull(vm.artist.value)
                    assertTrue(vm.albums.value.isEmpty())
                } finally {
                    store.clear()
                }
            }

            database.withTransaction {
                insert(ArtistEntity(id = "art-1", name = "Valid Artist"))
                insert(AlbumEntity(id = "alb-a", title = "Artist Album", songCount = 1, duration = 100))
                insert(AlbumArtistMap(albumId = "alb-a", artistId = "art-1", order = 0))
                insert(SongEntity(id = "s-1", title = "Track 1", duration = 100, albumId = "alb-a", inLibrary = LocalDateTime.now()))
                insert(SongArtistMap(songId = "s-1", artistId = "art-1", position = 0))
                insert(SongAlbumMap(songId = "s-1", albumId = "alb-a", index = 0))
            }
            val validVm = ArtistAlbumsViewModel(database, SavedStateHandle(mapOf("artistId" to "art-1")))
            val store = ViewModelStore().apply { put("vm", validVm) }
            try {
                val artist = awaitFlowValue(validVm.artist) { it != null }
                assertEquals("Valid Artist", artist?.artist?.name)
                val albums = awaitFlowValue(validVm.albums) { it.isNotEmpty() }
                assertEquals("alb-a", albums.single().id)
            } finally {
                store.clear()
            }
        }

    @Test
    fun `ArtistItemsViewModel handles missing, null, empty, whitespace, and valid browseId`() {
        for (handle in invalidHandles("browseId")) {
            val vm = ArtistItemsViewModel(application, handle)
            val store = ViewModelStore().apply { put("vm", vm) }
            try {
                ShadowLooper.idleMainLooper()
                val page = vm.itemsPage.value
                assertNotNull(page)
                assertTrue(page!!.items.isEmpty())
                assertNull(page.continuation)
                vm.loadMore()
                ShadowLooper.idleMainLooper()
                assertTrue(vm.itemsPage.value!!.items.isEmpty())
            } finally {
                store.clear()
            }
        }

        val validVm = ArtistItemsViewModel(application, SavedStateHandle(mapOf("browseId" to "MPAD_valid")))
        val store = ViewModelStore().apply { put("vm", validVm) }
        try {
            // Valid browseId starts unpopulated (awaits fetch) rather than forcing empty terminal page immediately.
            assertNull(validVm.itemsPage.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `ArtistViewModel handles missing, null, empty, whitespace, and valid artistId`() {
        for (handle in invalidHandles("artistId")) {
            val vm = ArtistViewModel(application, database, syncUtils, handle)
            val store = ViewModelStore().apply { put("vm", vm) }
            try {
                ShadowLooper.idleMainLooper()
                assertTrue(vm.artistId.isBlank())
                assertNull(vm.libraryArtist.value)
                assertFalse(vm.isChannelSubscribed.value)
                assertTrue(vm.librarySongs.value.isEmpty())
                assertTrue(vm.libraryAlbums.value.isEmpty())
                assertNull(vm.artistPage)
                vm.fetchArtistsFromYTM()
                vm.toggleChannelSubscription()
                ShadowLooper.idleMainLooper()
                assertFalse(vm.isChannelSubscribed.value)
            } finally {
                store.clear()
            }
        }

        val validVm = ArtistViewModel(application, database, syncUtils, SavedStateHandle(mapOf("artistId" to "UC_valid_artist")))
        val store = ViewModelStore().apply { put("vm", validVm) }
        try {
            assertEquals("UC_valid_artist", validVm.artistId)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `AutoPlaylistViewModel handles missing, null, empty, whitespace, and valid playlist`() =
        runBlocking {
            for (handle in invalidHandles("playlist")) {
                val vm = AutoPlaylistViewModel(application, database, handle, syncUtils)
                val store = ViewModelStore().apply { put("vm", vm) }
                try {
                    assertTrue(vm.playlist.isBlank())
                    assertTrue(vm.likedSongs.value.isEmpty())
                    vm.refresh()
                    assertFalse(vm.isRefreshing.value)
                } finally {
                    store.clear()
                }
            }

            database.withTransaction {
                insert(
                    SongEntity(
                        id = "dl-1",
                        title = "Downloaded Track",
                        duration = 150,
                        isDownloaded = true,
                        dateDownload = LocalDateTime.now(),
                    ),
                )
            }
            val validVm =
                AutoPlaylistViewModel(
                    application,
                    database,
                    SavedStateHandle(mapOf("playlist" to "downloaded")),
                    syncUtils,
                )
            val store = ViewModelStore().apply { put("vm", validVm) }
            try {
                assertEquals("downloaded", validVm.playlist)
                val songs = awaitFlowValue(validVm.likedSongs) { it.isNotEmpty() }
                assertEquals(listOf("dl-1"), songs.map { it.id })
            } finally {
                store.clear()
            }
        }

    @Test
    fun `ArtistSongsViewModel handles missing, null, empty, whitespace, and valid artistId`() =
        runBlocking {
            for (handle in invalidHandles("artistId")) {
                val vm = ArtistSongsViewModel(application, database, handle)
                val store = ViewModelStore().apply { put("vm", vm) }
                try {
                    assertNull(vm.artist.value)
                    assertTrue(vm.songs.value.isEmpty())
                } finally {
                    store.clear()
                }
            }

            database.withTransaction {
                insert(ArtistEntity(id = "art-songs-1", name = "Songs Artist"))
                insert(
                    SongEntity(
                        id = "art-s-1",
                        title = "Artist Track",
                        duration = 180,
                        inLibrary = LocalDateTime.now(),
                    ),
                )
                insert(SongArtistMap(songId = "art-s-1", artistId = "art-songs-1", position = 0))
            }
            val validVm =
                ArtistSongsViewModel(
                    application,
                    database,
                    SavedStateHandle(mapOf("artistId" to "art-songs-1")),
                )
            val store = ViewModelStore().apply { put("vm", validVm) }
            try {
                val artist = awaitFlowValue(validVm.artist) { it != null }
                assertEquals("Songs Artist", artist?.artist?.name)
                val songs = awaitFlowValue(validVm.songs) { it.isNotEmpty() }
                assertEquals(listOf("art-s-1"), songs.map { it.id })
            } finally {
                store.clear()
            }
        }

    @Test
    fun `LocalPlaylistViewModel handles missing, null, empty, whitespace, and valid playlistId`() =
        runBlocking {
            for (handle in invalidHandles("playlistId")) {
                val vm = LocalPlaylistViewModel(application, database, handle)
                val store = ViewModelStore().apply { put("vm", vm) }
                try {
                    ShadowLooper.idleMainLooper()
                    assertTrue(vm.playlistId.isBlank())
                    assertNull(vm.playlist.value)
                    assertTrue(vm.playlistSongs.value.isEmpty())
                    assertNull(vm.onlinePlaylist.value)
                } finally {
                    store.clear()
                }
            }

            database.withTransaction {
                insert(PlaylistEntity(id = "pl-local-1", name = "My Local Playlist", browseId = null))
            }
            val validVm =
                LocalPlaylistViewModel(
                    application,
                    database,
                    SavedStateHandle(mapOf("playlistId" to "pl-local-1")),
                )
            val store = ViewModelStore().apply { put("vm", validVm) }
            try {
                assertEquals("pl-local-1", validVm.playlistId)
                val pl = awaitFlowValue(validVm.playlist) { it != null }
                assertEquals("My Local Playlist", pl?.playlist?.name)
            } finally {
                store.clear()
            }
        }

    @Test
    fun `OnlinePlaylistViewModel handles missing, null, empty, whitespace, and valid playlistId`() {
        for (handle in invalidHandles("playlistId")) {
            val vm = OnlinePlaylistViewModel(application, handle, database)
            val store = ViewModelStore().apply { put("vm", vm) }
            try {
                ShadowLooper.idleMainLooper()
                assertFalse(vm.isLoading.value)
                assertEquals("Invalid playlist ID", vm.error.value)
                assertNull(vm.dbPlaylist.value)
                assertNull(vm.playlist.value)
                assertTrue(vm.playlistSongs.value.isEmpty())
                vm.loadMoreSongs()
                vm.retry()
                assertFalse(vm.isLoading.value)
                assertEquals("Invalid playlist ID", vm.error.value)
            } finally {
                store.clear()
            }
        }

        val validVm = OnlinePlaylistViewModel(application, SavedStateHandle(mapOf("playlistId" to "VLSE")), database)
        val store = ViewModelStore().apply { put("vm", validVm) }
        try {
            assertTrue(validVm.isLoading.value)
            assertNull(validVm.error.value)
            assertTrue(validVm.isPodcastPlaylist)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `OnlinePodcastViewModel handles missing, null, empty, whitespace, and valid podcastId`() {
        for (handle in invalidHandles("podcastId")) {
            val vm = OnlinePodcastViewModel(handle, database, syncUtils)
            val store = ViewModelStore().apply { put("vm", vm) }
            try {
                ShadowLooper.idleMainLooper()
                assertFalse(vm.isLoading.value)
                assertEquals("Invalid podcast ID", vm.error.value)
                assertNull(vm.podcast.value)
                assertTrue(vm.episodes.value.isEmpty())
                vm.retry()
                assertFalse(vm.isLoading.value)
                assertEquals("Invalid podcast ID", vm.error.value)
                vm.toggleSubscription()
            } finally {
                store.clear()
            }
        }

        val validVm = OnlinePodcastViewModel(SavedStateHandle(mapOf("podcastId" to "PL_podcast_1")), database, syncUtils)
        val store = ViewModelStore().apply { put("vm", validVm) }
        try {
            assertTrue(validVm.isLoading.value)
            assertNull(validVm.error.value)
        } finally {
            store.clear()
        }
    }
}
