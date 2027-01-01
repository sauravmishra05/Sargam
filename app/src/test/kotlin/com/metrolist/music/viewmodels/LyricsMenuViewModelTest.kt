package com.metrolist.music.viewmodels

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.lyrics.LyricsResult
import com.metrolist.music.utils.NetworkConnectivityObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.suspendCancellableCoroutine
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
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LyricsMenuViewModelTest {
    private lateinit var application: Application
    private lateinit var database: MusicDatabase
    private lateinit var networkConnectivity: NetworkConnectivityObserver
    private lateinit var lyricsHelper: LyricsHelper

    private class ManualQueueDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            queue.addLast(block)
        }

        val pendingCount: Int
            get() = queue.size

        fun runNext(): Boolean {
            val next = queue.pollFirst() ?: return false
            next.run()
            return true
        }

        fun runAll() {
            while (runNext()) {
                // Drain queued tasks deterministically on the test thread.
            }
        }
    }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        val internalDb =
            Room.inMemoryDatabaseBuilder(
                application,
                InternalDatabase::class.java,
            ).allowMainThreadQueries().build()
        database = MusicDatabase(delegate = internalDb)
        networkConnectivity = NetworkConnectivityObserver(application)
        lyricsHelper = LyricsHelper(application, networkConnectivity)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private fun createViewModel(
        dispatcher: CoroutineDispatcher,
        fetchAllLyrics: suspend (
            mediaId: String,
            title: String,
            artist: String,
            duration: Int,
            album: String?,
            callback: (LyricsResult) -> Unit,
        ) -> Unit,
    ): Pair<LyricsMenuViewModel, ViewModelStore> {
        val viewModel =
            LyricsMenuViewModel(
                lyricsHelper = lyricsHelper,
                database = database,
                networkConnectivity = networkConnectivity,
                ioDispatcher = dispatcher,
                fetchAllLyrics = fetchAllLyrics,
            )
        val store = ViewModelStore().apply { put("vm", viewModel) }
        return viewModel to store
    }

    @Test
    fun `immediate cancelSearch after search resets isLoading before IO body starts`() {
        val dispatcher = ManualQueueDispatcher()
        val bodyEntered = AtomicBoolean(false)
        val (vm, store) =
            createViewModel(dispatcher) { _, _, _, _, _, _ ->
                bodyEntered.set(true)
            }

        try {
            vm.search("m1", "Title", "Artist", 180)
            assertTrue(vm.isLoading.value)
            assertEquals(1, dispatcher.pendingCount)

            vm.cancelSearch()
            assertFalse("isLoading must reset immediately on cancelSearch()", vm.isLoading.value)

            // Even after draining the queued dispatch, the canceled coroutine must not enter its body.
            dispatcher.runAll()
            assertFalse(bodyEntered.get())
            assertFalse(vm.isLoading.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `cancellation rethrows CancellationException and does not leave loading true`() {
        val dispatcher = ManualQueueDispatcher()
        val caughtCancellation = AtomicBoolean(false)
        val (vm, store) =
            createViewModel(dispatcher) { _, _, _, _, _, _ ->
                try {
                    suspendCancellableCoroutine<Unit> { }
                } catch (e: CancellationException) {
                    caughtCancellation.set(true)
                    throw e
                }
            }

        try {
            vm.search("m1", "Title", "Artist", 180)
            assertTrue(vm.isLoading.value)

            // Enter the coroutine body and suspend.
            dispatcher.runAll()
            assertTrue(vm.isLoading.value)

            // Cancel while suspended inside fetchAllLyrics.
            vm.cancelSearch()
            assertFalse(vm.isLoading.value)

            dispatcher.runAll()
            assertTrue("CancellationException must propagate", caughtCancellation.get())
            assertFalse(vm.isLoading.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `normal search completion collects results and resets isLoading`() {
        val dispatcher = ManualQueueDispatcher()
        val (vm, store) =
            createViewModel(dispatcher) { _, _, _, _, _, callback ->
                callback(LyricsResult("ProviderA", "Line 1"))
                callback(LyricsResult("ProviderB", "Line 2"))
            }

        try {
            vm.search("m1", "Title", "Artist", 180)
            assertTrue(vm.isLoading.value)
            assertTrue(vm.results.value.isEmpty())

            dispatcher.runAll()
            assertFalse(vm.isLoading.value)
            assertEquals(
                listOf(
                    LyricsResult("ProviderA", "Line 1"),
                    LyricsResult("ProviderB", "Line 2"),
                ),
                vm.results.value,
            )
        } finally {
            store.clear()
        }
    }

    @Test
    fun `search failure resets isLoading cleanly`() {
        val dispatcher = ManualQueueDispatcher()
        val (vm, store) =
            createViewModel(dispatcher) { _, _, _, _, _, callback ->
                callback(LyricsResult("Partial", "Partial lyrics"))
                throw IOException("Provider failure")
            }

        try {
            vm.search("m1", "Title", "Artist", 180)
            assertTrue(vm.isLoading.value)

            dispatcher.runAll()
            assertFalse(vm.isLoading.value)
            assertEquals(listOf(LyricsResult("Partial", "Partial lyrics")), vm.results.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `two consecutive searches cancel the first and preserve newer loading state and results`() {
        val dispatcher = ManualQueueDispatcher()
        val calls = AtomicInteger(0)
        val firstResumed = AtomicBoolean(false)
        val firstCancelled = AtomicBoolean(false)
        var secondContinuation: kotlin.coroutines.Continuation<Unit>? = null

        val (vm, store) =
            createViewModel(dispatcher) { mediaId, _, _, _, _, callback ->
                val callNum = calls.incrementAndGet()
                if (callNum == 1) {
                    firstResumed.set(true)
                    try {
                        suspendCancellableCoroutine<Unit> { }
                    } catch (e: CancellationException) {
                        firstCancelled.set(true)
                        throw e
                    }
                } else {
                    suspendCancellableCoroutine<Unit> { cont ->
                        secondContinuation = cont
                    }
                    callback(LyricsResult("Provider2", "Lyrics for $mediaId"))
                }
            }

        try {
            // Start first search and enter its body.
            vm.search("song-1", "First", "Artist", 180)
            dispatcher.runAll()
            assertTrue(firstResumed.get())
            assertTrue(vm.isLoading.value)

            // Start second search: first must be canceled, loading must stay true.
            vm.search("song-2", "Second", "Artist", 200)
            dispatcher.runAll()
            assertTrue(firstCancelled.get())
            assertTrue("First search's finally must not reset newer search's isLoading", vm.isLoading.value)

            // Complete second search: loading resets and only second search's results appear.
            secondContinuation!!.resume(Unit)
            dispatcher.runAll()
            assertFalse(vm.isLoading.value)
            assertEquals(listOf(LyricsResult("Provider2", "Lyrics for song-2")), vm.results.value)
        } finally {
            store.clear()
        }
    }

    @Test
    fun `older coroutine finishing after newer search starts does not reset newer loading state or leak stale results`() {
        val dispatcher = ManualQueueDispatcher()
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        var callCount = 0

        val (vm, store) =
            createViewModel(dispatcher) { mediaId, _, _, _, _, callback ->
                val index = ++callCount
                if (index == 1) {
                    // Simulate an older search that ignores cancellation until completion.
                    try {
                        gate1.await()
                    } catch (_: CancellationException) {
                        // Intentionally swallow briefly only in this test fixture to simulate
                        // non-cooperative completion racing with a newer search's finally check.
                    }
                    callback(LyricsResult("StaleProvider", "Stale lyrics for $mediaId"))
                } else {
                    gate2.await()
                    callback(LyricsResult("FreshProvider", "Fresh lyrics for $mediaId"))
                }
            }

        try {
            vm.search("old-song", "Old", "Artist", 180)
            dispatcher.runAll()
            assertTrue(vm.isLoading.value)

            // Second search supersedes the first while the first completes non-cooperatively.
            vm.search("new-song", "New", "Artist", 200)
            dispatcher.runAll()

            // First search has now emitted a stale result and exited its finally block.
            assertTrue("Stale search must not clear newer search's isLoading", vm.isLoading.value)
            assertTrue("Stale search results must be discarded", vm.results.value.isEmpty())

            // Now let the newer search finish normally.
            gate2.complete(Unit)
            dispatcher.runAll()
            assertFalse(vm.isLoading.value)
            assertEquals(listOf(LyricsResult("FreshProvider", "Fresh lyrics for new-song")), vm.results.value)
        } finally {
            gate1.complete(Unit)
            gate2.complete(Unit)
            store.clear()
        }
    }

    @Test
    fun `ViewModel cleanup cancels queued search and resets isLoading immediately`() {
        val dispatcher = ManualQueueDispatcher()
        val bodyEntered = AtomicBoolean(false)
        val (vm, store) =
            createViewModel(dispatcher) { _, _, _, _, _, _ ->
                bodyEntered.set(true)
            }

        vm.search("cleanup-song", "Title", "Artist", 180)
        assertTrue(vm.isLoading.value)
        assertEquals(1, dispatcher.pendingCount)

        store.clear()
        assertFalse("onCleared must cancel active search and reset isLoading", vm.isLoading.value)

        dispatcher.runAll()
        assertFalse(bodyEntered.get())
        assertFalse(vm.isLoading.value)
    }
}
