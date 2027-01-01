/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import android.content.Context
import com.metrolist.music.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class LyricsHelperTest {
    private fun fakeProvider(providerName: String): LyricsProvider =
        object : LyricsProvider {
            override val name: String = providerName

            override fun isEnabled(context: Context): Boolean = true

            override suspend fun getLyrics(
                context: Context,
                id: String,
                title: String,
                artist: String,
                duration: Int,
                album: String?,
            ): Result<String> = Result.failure(UnsupportedOperationException("Use test fetch lambda"))
        }

    @Test
    fun `fetchFirstAvailableLyrics accepts non-blank lyrics and filters credit lines`() =
        runBlocking {
            val provider = fakeProvider("LrcLib")
            val result =
                fetchFirstAvailableLyrics(
                    enabledProviders = listOf(provider),
                    fetchFromProvider = {
                        Result.success("[00:00.00]Synced by Someone\n[00:01.00]Hello world")
                    },
                )

            assertEquals("LrcLib", result.provider)
            assertEquals("[00:01.00]Hello world", result.lyrics)
        }

    @Test
    fun `fetchFirstAvailableLyrics ignores blank and credit-only responses and tries next provider`() =
        runBlocking {
            val blankProvider = fakeProvider("Blank")
            val creditOnlyProvider = fakeProvider("CreditsOnly")
            val validProvider = fakeProvider("Valid")
            val called = mutableListOf<String>()

            val result =
                fetchFirstAvailableLyrics(
                    enabledProviders = listOf(blankProvider, creditOnlyProvider, validProvider),
                    fetchFromProvider = { provider ->
                        called += provider.name
                        when (provider.name) {
                            "Blank" -> Result.success("   \n\t  ")
                            "CreditsOnly" -> Result.success("[00:00.00]Lyrics by Author")
                            else -> Result.success("[00:02.00]Real lyric line")
                        }
                    },
                )

            assertEquals(listOf("Blank", "CreditsOnly", "Valid"), called)
            assertEquals("Valid", result.provider)
            assertEquals("[00:02.00]Real lyric line", result.lyrics)
        }

    @Test
    fun `fetchFirstAvailableLyrics handles failed and throwing providers without crashing`() =
        runBlocking {
            val failingProvider = fakeProvider("Failing")
            val throwingProvider = fakeProvider("Throwing")
            val fallbackProvider = fakeProvider("Fallback")

            val result =
                fetchFirstAvailableLyrics(
                    enabledProviders = listOf(failingProvider, throwingProvider, fallbackProvider),
                    fetchFromProvider = { provider ->
                        when (provider.name) {
                            "Failing" -> Result.failure(IllegalStateException("upstream error"))
                            "Throwing" -> throw RuntimeException("network boom")
                            else -> Result.success("Fallback lyrics")
                        }
                    },
                )

            assertEquals("Fallback", result.provider)
            assertEquals("Fallback lyrics", result.lyrics)
        }

    @Test
    fun `fetchFirstAvailableLyrics returns not found when all providers fail or return blank`() =
        runBlocking {
            val result =
                fetchFirstAvailableLyrics(
                    enabledProviders = listOf(fakeProvider("A"), fakeProvider("B")),
                    fetchFromProvider = { provider ->
                        if (provider.name == "A") Result.success("") else Result.failure(Exception("err"))
                    },
                )

            assertEquals(LYRICS_NOT_FOUND, result.lyrics)
            assertEquals("", result.provider)
        }

    @Test
    fun `fetchAllLyricsStructured ignores blank results and preserves valid callbacks`() =
        runBlocking {
            val delivered = CopyOnWriteArrayList<LyricsResult>()
            val errors = CopyOnWriteArrayList<Exception>()

            val cached =
                fetchAllLyricsStructured(
                    enabledProviders = listOf(fakeProvider("A"), fakeProvider("B")),
                    fetchFromProvider = { provider, emit ->
                        when (provider.name) {
                            "A" -> {
                                emit("   ")
                                emit("[00:00.00]Lyrics by Someone")
                                emit("[00:01.00]Line from A")
                            }
                            "B" -> emit("[00:02.00]Line from B")
                        }
                    },
                    callback = { delivered += it },
                    onError = { errors += it },
                )

            assertTrue(errors.isEmpty())
            assertEquals(2, delivered.size)
            assertEquals(2, cached?.size)
            assertTrue(delivered.any { it.providerName == "A" && it.lyrics == "[00:01.00]Line from A" })
            assertTrue(delivered.any { it.providerName == "B" && it.lyrics == "[00:02.00]Line from B" })
        }

    @Test
    fun `fetchAllLyricsStructured cancels provider requests immediately when parent job is cancelled`() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val providerCancelled = CompletableDeferred<Unit>()
            val lateCallbackInvoked = AtomicBoolean(false)
            val completedResult = AtomicBoolean(false)

            val parentJob =
                launch {
                    val result =
                        fetchAllLyricsStructured(
                            enabledProviders = listOf(fakeProvider("SlowProvider")),
                            fetchFromProvider = { _, emit ->
                                started.complete(Unit)
                                try {
                                    awaitCancellation()
                                } catch (e: CancellationException) {
                                    providerCancelled.complete(Unit)
                                    emit("[00:01.00]Should never be delivered")
                                    throw e
                                }
                            },
                            callback = { lateCallbackInvoked.set(true) },
                        )
                    if (result != null) {
                        completedResult.set(true)
                    }
                }

            started.await()
            parentJob.cancel()
            parentJob.join()
            providerCancelled.await()

            assertTrue(providerCancelled.isCompleted)
            assertFalse(lateCallbackInvoked.get())
            assertFalse(completedResult.get())
        }

    @Test
    fun `fetchAllLyricsStructured cancels active job via handle and prevents caching and late callbacks`() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val providerCancelled = CompletableDeferred<Unit>()
            val lateCallbackInvoked = AtomicBoolean(false)
            val handleRef = arrayOfNulls<Job>(1)
            val returnedList = arrayOfNulls<List<LyricsResult>>(1)

            val job =
                launch {
                    returnedList[0] =
                        fetchAllLyricsStructured(
                            enabledProviders = listOf(fakeProvider("SlowProvider")),
                            fetchFromProvider = { _, emit ->
                                started.complete(Unit)
                                try {
                                    delay(30_000L)
                                    emit("[00:01.00]Too late")
                                } catch (e: CancellationException) {
                                    providerCancelled.complete(Unit)
                                    emit("[00:01.00]Should never be delivered")
                                    throw e
                                }
                            },
                            callback = { lateCallbackInvoked.set(true) },
                            onJobStarted = { handleRef[0] = it },
                            onJobFinished = { finished ->
                                if (handleRef[0] === finished) handleRef[0] = null
                            },
                        )
                }

            started.await()
            requireNotNull(handleRef[0]).cancel()
            job.join()
            providerCancelled.await()

            assertTrue(providerCancelled.isCompleted)
            assertFalse(lateCallbackInvoked.get())
            assertNull(returnedList[0])
            assertNull(handleRef[0])
        }
}
