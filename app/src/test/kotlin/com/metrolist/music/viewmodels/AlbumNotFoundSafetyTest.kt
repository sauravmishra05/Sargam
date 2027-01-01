package com.metrolist.music.viewmodels

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.pages.AlbumPage
import com.metrolist.innertube.pages.ArtistPage
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.delay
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
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AlbumNotFoundSafetyTest {
    private lateinit var application: Application
    private lateinit var database: MusicDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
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

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        predicate: suspend () -> Boolean,
    ) {
        withTimeout(timeoutMs.milliseconds) {
            while (!predicate()) {
                ShadowLooper.idleMainLooper()
                delay(15.milliseconds)
            }
            ShadowLooper.idleMainLooper()
        }
    }

    private fun notFoundFailure(): Result<AlbumPage> = Result.failure(Exception("NOT_FOUND"))

    private fun networkFailure(): Result<AlbumPage> = Result.failure(IOException("NETWORK_TIMEOUT"))

    private fun artistFailure(): Result<ArtistPage> = Result.failure(IOException("IGNORED"))

    @Test
    fun `AlbumViewModel preserves local album on NOT_FOUND error`() =
        runBlocking {
            val localAlbum =
                AlbumEntity(
                    id = "local_album_1",
                    title = "My Local Album",
                    songCount = 2,
                    duration = 360,
                    isLocal = true,
                )
            database.withTransaction {
                insert(localAlbum)
            }

            val fetchCalls = AtomicInteger(0)
            AlbumViewModel(
                database = database,
                savedStateHandle = SavedStateHandle(mapOf("albumId" to localAlbum.id)),
                fetchAlbum = {
                    fetchCalls.incrementAndGet()
                    notFoundFailure()
                },
            )

            awaitCondition { fetchCalls.get() == 1 }
            // Drain main-thread coroutine continuation after fetchAlbum completes
            repeat(5) {
                ShadowLooper.idleMainLooper()
                delay(15.milliseconds)
            }

            val persisted = database.albumEntity(localAlbum.id)
            assertNotNull("Local album must remain in DB after NOT_FOUND", persisted)
            assertTrue(persisted!!.isLocal)
        }

    @Test
    fun `AlbumViewModel preserves remote album when linked local, downloaded, or liked songs exist on NOT_FOUND`() =
        runBlocking {
            val mappedLocalAlbumId = "remote_album_with_mapped_local"
            val downloadedAlbumId = "remote_album_with_downloaded"
            val likedAlbumId = "remote_album_with_liked"
            val unmappedLocalAlbumId = "remote_album_with_unmapped_local"

            database.withTransaction {
                insert(AlbumEntity(id = mappedLocalAlbumId, title = "Mapped Local", songCount = 1, duration = 180))
                insert(SongEntity(id = "song_local_mapped", title = "Local Track", duration = 180, isLocal = true))
                insert(SongAlbumMap(songId = "song_local_mapped", albumId = mappedLocalAlbumId, index = 0))

                insert(AlbumEntity(id = downloadedAlbumId, title = "Downloaded Ref", songCount = 1, duration = 200))
                insert(
                    SongEntity(
                        id = "song_downloaded",
                        title = "Downloaded Track",
                        duration = 200,
                        albumId = downloadedAlbumId,
                        isDownloaded = true,
                    ),
                )

                insert(AlbumEntity(id = likedAlbumId, title = "Liked Ref", songCount = 1, duration = 210))
                insert(
                    SongEntity(
                        id = "song_liked",
                        title = "Liked Track",
                        duration = 210,
                        albumId = likedAlbumId,
                        liked = true,
                    ),
                )

                insert(AlbumEntity(id = unmappedLocalAlbumId, title = "Unmapped Local", songCount = 1, duration = 190))
                insert(
                    SongEntity(
                        id = "song_local_unmapped",
                        title = "Unmapped Local Track",
                        duration = 190,
                        albumId = unmappedLocalAlbumId,
                        isLocal = true,
                    ),
                )
            }

            for (albumId in listOf(mappedLocalAlbumId, downloadedAlbumId, likedAlbumId, unmappedLocalAlbumId)) {
                val calls = AtomicInteger(0)
                AlbumViewModel(
                    database = database,
                    savedStateHandle = SavedStateHandle(mapOf("albumId" to albumId)),
                    fetchAlbum = {
                        calls.incrementAndGet()
                        notFoundFailure()
                    },
                )
                awaitCondition { calls.get() == 1 }
                repeat(5) {
                    ShadowLooper.idleMainLooper()
                    delay(15.milliseconds)
                }
                assertNotNull("Album $albumId with local/saved song reference must not be deleted", database.albumEntity(albumId))
            }
        }

    @Test
    fun `AlbumViewModel still deletes remote-only album with no local references on NOT_FOUND`() =
        runBlocking {
            val remoteAlbum =
                AlbumEntity(
                    id = "remote_only_album",
                    title = "Deleted Remote Album",
                    songCount = 1,
                    duration = 200,
                    isLocal = false,
                )
            database.withTransaction {
                insert(remoteAlbum)
                insert(
                    SongEntity(
                        id = "remote_transient_song",
                        title = "Remote Track",
                        duration = 200,
                        albumId = remoteAlbum.id,
                        isLocal = false,
                        isDownloaded = false,
                        liked = false,
                    ),
                )
                insert(SongAlbumMap(songId = "remote_transient_song", albumId = remoteAlbum.id, index = 0))
            }

            val calls = AtomicInteger(0)
            AlbumViewModel(
                database = database,
                savedStateHandle = SavedStateHandle(mapOf("albumId" to remoteAlbum.id)),
                fetchAlbum = {
                    calls.incrementAndGet()
                    notFoundFailure()
                },
            )

            awaitCondition { calls.get() == 1 && database.albumEntity(remoteAlbum.id) == null }
            assertNull("Remote-only album with no local references should be deleted on NOT_FOUND", database.albumEntity(remoteAlbum.id))
        }

    @Test
    fun `AlbumViewModel preserves remote-only album on non-NOT_FOUND API errors`() =
        runBlocking {
            val remoteAlbum =
                AlbumEntity(
                    id = "remote_album_network_error",
                    title = "Transient Error Album",
                    songCount = 0,
                    duration = 0,
                    isLocal = false,
                )
            database.withTransaction {
                insert(remoteAlbum)
            }

            val calls = AtomicInteger(0)
            AlbumViewModel(
                database = database,
                savedStateHandle = SavedStateHandle(mapOf("albumId" to remoteAlbum.id)),
                fetchAlbum = {
                    calls.incrementAndGet()
                    networkFailure()
                },
            )

            awaitCondition { calls.get() == 1 }
            repeat(5) {
                ShadowLooper.idleMainLooper()
                delay(15.milliseconds)
            }

            assertNotNull("Non-NOT_FOUND error must not delete album", database.albumEntity(remoteAlbum.id))
        }

    @Test
    fun `StatsViewModel preserves local album and remote album with local songs on NOT_FOUND`() =
        runBlocking {
            val localAlbum =
                AlbumEntity(
                    id = "stats_local_album",
                    title = "Local Stats Album",
                    songCount = 0,
                    duration = 180,
                    isLocal = true,
                )
            val remoteWithDownloaded =
                AlbumEntity(
                    id = "stats_remote_downloaded_album",
                    title = "Downloaded Stats Album",
                    songCount = 0,
                    duration = 210,
                    isLocal = false,
                )
            database.withTransaction {
                insert(localAlbum)
                insert(SongEntity(id = "stats_local_song", title = "Local", duration = 180, isLocal = false))
                insert(SongAlbumMap(songId = "stats_local_song", albumId = localAlbum.id, index = 0))
                insert(Event(songId = "stats_local_song", timestamp = LocalDateTime.now().minusMinutes(5), playTime = 60_000L))

                insert(remoteWithDownloaded)
                insert(
                    SongEntity(
                        id = "stats_dl_song",
                        title = "Downloaded",
                        duration = 210,
                        albumId = remoteWithDownloaded.id,
                        isDownloaded = true,
                    ),
                )
                insert(SongAlbumMap(songId = "stats_dl_song", albumId = remoteWithDownloaded.id, index = 0))
                insert(Event(songId = "stats_dl_song", timestamp = LocalDateTime.now().minusMinutes(4), playTime = 50_000L))
            }

            val requestedIds = mutableListOf<String>()
            StatsViewModel(
                context = application,
                database = database,
                fetchAlbum = { id ->
                    synchronized(requestedIds) { requestedIds.add(id) }
                    notFoundFailure()
                },
                fetchArtist = { artistFailure() },
            )

            awaitCondition {
                synchronized(requestedIds) {
                    requestedIds.contains(localAlbum.id) && requestedIds.contains(remoteWithDownloaded.id)
                }
            }
            repeat(5) {
                ShadowLooper.idleMainLooper()
                delay(15.milliseconds)
            }

            assertNotNull("StatsViewModel must not delete local album on NOT_FOUND", database.albumEntity(localAlbum.id))
            assertNotNull(
                "StatsViewModel must not delete album with downloaded song on NOT_FOUND",
                database.albumEntity(remoteWithDownloaded.id),
            )
        }

    @Test
    fun `StatsViewModel still deletes remote-only zero-count album on NOT_FOUND and keeps on other errors`() =
        runBlocking {
            val remoteOnly =
                AlbumEntity(
                    id = "stats_remote_only_album",
                    title = "Stats Remote Stub",
                    songCount = 0,
                    duration = 190,
                    isLocal = false,
                )
            database.withTransaction {
                insert(remoteOnly)
                insert(
                    SongEntity(
                        id = "stats_remote_song",
                        title = "Streamed Once",
                        duration = 190,
                        albumId = remoteOnly.id,
                        isLocal = false,
                        isDownloaded = false,
                        liked = false,
                    ),
                )
                insert(SongAlbumMap(songId = "stats_remote_song", albumId = remoteOnly.id, index = 0))
                insert(Event(songId = "stats_remote_song", timestamp = LocalDateTime.now().minusMinutes(3), playTime = 40_000L))
            }

            // 1. Non-NOT_FOUND error must leave the album intact
            val networkCalls = AtomicInteger(0)
            StatsViewModel(
                context = application,
                database = database,
                fetchAlbum = {
                    networkCalls.incrementAndGet()
                    networkFailure()
                },
                fetchArtist = { artistFailure() },
            )
            awaitCondition { networkCalls.get() >= 1 }
            repeat(5) {
                ShadowLooper.idleMainLooper()
                delay(15.milliseconds)
            }
            assertNotNull("Other API error must preserve album in StatsViewModel", database.albumEntity(remoteOnly.id))

            // 2. NOT_FOUND on remote-only album with no local/downloaded/liked song references still deletes it
            val notFoundCalls = AtomicInteger(0)
            StatsViewModel(
                context = application,
                database = database,
                fetchAlbum = {
                    notFoundCalls.incrementAndGet()
                    notFoundFailure()
                },
                fetchArtist = { artistFailure() },
            )
            awaitCondition { notFoundCalls.get() >= 1 && database.albumEntity(remoteOnly.id) == null }
            assertEquals(1, notFoundCalls.get().coerceAtLeast(1))
            assertNull("Remote-only album in StatsViewModel should still be deleted on NOT_FOUND", database.albumEntity(remoteOnly.id))
        }

    @Test
    fun `deleteAlbumIfSafeOnNotFound returns false for local or protected albums and true for remote-only`() =
        runBlocking {
            val local = AlbumEntity(id = "helper_local", title = "Local", songCount = 0, duration = 0, isLocal = true)
            val remoteProtected = AlbumEntity(id = "helper_protected", title = "Liked", songCount = 0, duration = 0)
            val remoteDeletable = AlbumEntity(id = "helper_remote", title = "Remote", songCount = 0, duration = 0)

            database.withTransaction {
                insert(local)
                insert(remoteProtected)
                insert(SongEntity(id = "helper_liked_song", title = "Liked", duration = 120, albumId = remoteProtected.id, liked = true))
                insert(remoteDeletable)
            }

            assertFalse(deleteAlbumIfSafeOnNotFound(database, local))
            assertNotNull(database.albumEntity(local.id))

            assertFalse(deleteAlbumIfSafeOnNotFound(database, remoteProtected))
            assertNotNull(database.albumEntity(remoteProtected.id))

            assertTrue(deleteAlbumIfSafeOnNotFound(database, remoteDeletable))
            assertNull(database.albumEntity(remoteDeletable.id))
        }

    @Test
    fun `deleteAlbumIfSafeOnNotFound aborts inside transaction when local song reference appears after pre-check`() =
        runBlocking {
            val mappedAlbum = AlbumEntity(id = "toctou_mapped_album", title = "Race Mapped", songCount = 0, duration = 0)
            val unmappedAlbum = AlbumEntity(id = "toctou_unmapped_album", title = "Race Unmapped", songCount = 0, duration = 0)

            database.withTransaction {
                insert(mappedAlbum)
                insert(unmappedAlbum)
            }

            // 1. A local song linked via SongAlbumMap (albumSongs check inside transaction) appears after initial check
            val deletedMapped =
                deleteAlbumIfSafeOnNotFound(
                    database = database,
                    album = mappedAlbum,
                    beforeTransaction = {
                        database.withTransaction {
                            insert(SongEntity(id = "race_mapped_local", title = "Race Local", duration = 120, isLocal = true))
                            insert(SongAlbumMap(songId = "race_mapped_local", albumId = mappedAlbum.id, index = 0))
                        }
                    },
                )
            assertFalse("Transaction-time albumSongs check must abort deletion", deletedMapped)
            assertNotNull("Album with concurrent mapped local song must remain", database.albumEntity(mappedAlbum.id))

            // 2. An unmapped local song referencing song.albumId (allSongs check inside transaction) appears after initial check
            val deletedUnmapped =
                deleteAlbumIfSafeOnNotFound(
                    database = database,
                    album = unmappedAlbum,
                    beforeTransaction = {
                        database.withTransaction {
                            insert(
                                SongEntity(
                                    id = "race_unmapped_local",
                                    title = "Race Unmapped Local",
                                    duration = 120,
                                    albumId = unmappedAlbum.id,
                                    isLocal = true,
                                ),
                            )
                        }
                    },
                )
            assertFalse("Transaction-time allSongs check must abort deletion", deletedUnmapped)
            assertNotNull("Album with concurrent unmapped local song must remain", database.albumEntity(unmappedAlbum.id))
        }
}
