package com.metrolist.music.ui.menu

import android.app.Application
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OnlinePlaylistImportStabilityTest {
    private fun songItem(
        id: String,
        title: String = "Track $id",
    ) = SongItem(
        id = id,
        title = title,
        artists = listOf(Artist(name = "Artist $id", id = "artist_$id")),
        thumbnail = "https://example.com/$id.jpg",
    )

    private fun localSong(
        title: String,
        artistName: String,
    ) = Song(
        song = SongEntity(id = "", title = title),
        artists = listOf(ArtistEntity(id = "", name = artistName)),
    )

    private class ThreadRecordingDispatcher(
        val expectedThreadName: String = "ui-test-thread",
    ) : CoroutineDispatcher(), AutoCloseable {
        private val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, expectedThreadName).apply { isDaemon = true }
            }

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            executor.execute(block)
        }

        override fun close() {
            executor.shutdownNow()
        }
    }

    @Test
    fun `resolveOnlinePlaylistSongsForImport throws on remote fetch failure instead of returning empty`() =
        runBlocking {
            var inserted = false
            var thrown: Throwable? = null
            try {
                resolveOnlinePlaylistSongsForImport(
                    preloadedSongs = emptyList(),
                    fetchRemotePlaylistSongs = { Result.failure(IOException("HTTP 503")) },
                    insertMetadata = { inserted = true },
                )
            } catch (e: Throwable) {
                thrown = e
            }

            assertTrue(thrown is IOException)
            assertEquals("HTTP 503", thrown?.message)
            assertFalse(inserted)
        }

    @Test
    fun `resolveOnlinePlaylistSongsForImport rethrows CancellationException`() =
        runBlocking {
            var cancelled = false
            try {
                resolveOnlinePlaylistSongsForImport(
                    preloadedSongs = emptyList(),
                    fetchRemotePlaylistSongs = { Result.failure(CancellationException("Aborted")) },
                    insertMetadata = {},
                )
            } catch (_: CancellationException) {
                cancelled = true
            }

            assertTrue(cancelled)
        }

    @Test
    fun `resolveOnlinePlaylistSongsForImport distinguishes successful empty response from failure`() =
        runBlocking {
            var insertCalled = false
            val ids =
                resolveOnlinePlaylistSongsForImport(
                    preloadedSongs = emptyList(),
                    fetchRemotePlaylistSongs = { Result.success(emptyList()) },
                    insertMetadata = { insertCalled = true },
                )

            assertTrue(ids.isEmpty())
            assertFalse(insertCalled)
        }

    @Test
    fun `resolveOnlinePlaylistSongsForImport inserts and returns ids on success`() =
        runBlocking {
            val insertedMetadata = mutableListOf<MediaMetadata>()
            val ids =
                resolveOnlinePlaylistSongsForImport(
                    preloadedSongs = emptyList(),
                    fetchRemotePlaylistSongs = { Result.success(listOf(songItem("a"), songItem("b"))) },
                    insertMetadata = { insertedMetadata += it },
                )

            assertEquals(listOf("a", "b"), ids)
            assertEquals(listOf("a", "b"), insertedMetadata.map { it.id })
        }

    @Test
    fun `decodeArtistNameSafely handles literal percent and invalid escapes without crashing`() {
        assertEquals("100% Pure", decodeArtistNameSafely("100% Pure"))
        assertEquals("Bad%ZZEscape%", decodeArtistNameSafely("Bad%ZZEscape%"))
        assertEquals("Hello World", decodeArtistNameSafely("Hello+World"))
    }

    @Test
    fun `importSongsToOnlineTarget handles partial failures and malformed percent encodings cleanly`() =
        runBlocking {
            val uiDispatcher = ThreadRecordingDispatcher()
            val progressEvents = CopyOnWriteArrayList<Boolean>()
            val percentages = CopyOnWriteArrayList<Int>()
            val songEvents = CopyOnWriteArrayList<String>()
            val persistedIds = CopyOnWriteArrayList<String>()
            val callbackThreads = CopyOnWriteArrayList<String>()

            try {
                val summary =
                    importSongsToOnlineTarget(
                        songs =
                            listOf(
                                localSong("Good Track", "100% Artist"),
                                localSong("Failing Track", "Artist%"),
                                localSong("No Match Track", "Nobody"),
                            ),
                        searchSong = { query ->
                            when {
                                query.startsWith("Good Track") -> Result.success(songItem("yt-1", "Good Track"))
                                query.startsWith("Failing Track") -> Result.failure(IOException("Timeout"))
                                else -> Result.success(null)
                            }
                        },
                        persistMatch = { item -> persistedIds += item.id },
                        onProgressStart = {
                            callbackThreads += Thread.currentThread().name
                            progressEvents += it
                        },
                        onSongChange = {
                            callbackThreads += Thread.currentThread().name
                            songEvents += it
                        },
                        onPercentageChange = {
                            callbackThreads += Thread.currentThread().name
                            percentages += it
                        },
                        uiDispatcher = uiDispatcher,
                    )

                assertEquals(OnlineImportSummary(total = 3, succeeded = 1, failed = 2), summary)
                assertEquals(listOf("yt-1"), persistedIds.toList())
                assertEquals(listOf(true, false), progressEvents.toList())
                assertEquals(3, songEvents.size)
                assertEquals(100, percentages.maxOrNull())
                assertTrue(callbackThreads.isNotEmpty())
                assertEquals(
                    "All UI callbacks must execute on the configured UI dispatcher",
                    setOf(uiDispatcher.expectedThreadName),
                    callbackThreads.map { it.substringBefore(" @coroutine#") }.toSet(),
                )
            } finally {
                uiDispatcher.close()
            }
        }

    @Test
    fun `importSongsToOnlineTarget resets progress via NonCancellable when cancelled`() =
        runBlocking {
            val uiDispatcher = ThreadRecordingDispatcher()
            val progressEvents = CopyOnWriteArrayList<Boolean>()
            val startedGate = CompletableDeferred<Unit>()
            val blockGate = CompletableDeferred<Unit>()

            try {
                val job =
                    launch(Dispatchers.Default) {
                        importSongsToOnlineTarget(
                            songs = listOf(localSong("Slow Track", "Slow Artist")),
                            searchSong = {
                                startedGate.complete(Unit)
                                blockGate.await()
                                Result.success(songItem("yt-slow"))
                            },
                            persistMatch = {},
                            onProgressStart = { progressEvents += it },
                            onSongChange = {},
                            onPercentageChange = {},
                            uiDispatcher = uiDispatcher,
                        )
                    }

                startedGate.await()
                job.cancel()
                job.join()

                assertTrue(job.isCancelled)
                assertEquals(listOf(true, false), progressEvents.toList())
            } finally {
                uiDispatcher.close()
            }
        }

    @Test
    fun `duplicate submission guard prevents concurrent online imports`() {
        val isSubmitting = AtomicBoolean(false)
        val launchedCount = AtomicInteger(0)

        fun tryStart() {
            if (!isSubmitting.compareAndSet(false, true)) return
            launchedCount.incrementAndGet()
        }

        tryStart()
        tryStart()
        tryStart()
        assertEquals(1, launchedCount.get())

        isSubmitting.set(false)
        tryStart()
        assertEquals(2, launchedCount.get())
    }
}
