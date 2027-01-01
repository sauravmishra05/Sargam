/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils.potoken

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

class PoTokenGeneratorTest {
    private class RecordingDispatcher(
        val dispatchCount: AtomicInteger = AtomicInteger(0),
    ) : CoroutineDispatcher() {
        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            dispatchCount.incrementAndGet()
            block.run()
        }
    }

    private class FakePoTokenClient(
        override var isExpired: Boolean = false,
        override var isDead: Boolean = false,
        private val onGenerate: suspend (String) -> String = { id -> "pot:$id" },
        private val onClose: () -> Unit = {},
    ) : PoTokenClient {
        val generatedIds = mutableListOf<String>()
        val closeCount = AtomicInteger(0)

        override suspend fun generatePoToken(identifier: String): String {
            generatedIds += identifier
            return onGenerate(identifier)
        }

        override fun close() {
            closeCount.incrementAndGet()
            onClose()
        }
    }

    @Test
    fun `getWebClientPoToken generates streaming and player tokens successfully`() =
        runBlocking {
            val client = FakePoTokenClient()
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = { client },
                    mainDispatcher = RecordingDispatcher(),
                )

            val result = generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")

            assertNotNull(result)
            assertEquals("pot:sess1", result!!.playerRequestPoToken)
            assertEquals("pot:vid1", result.streamingDataPoToken)
            assertEquals(listOf("sess1", "vid1"), client.generatedIds)
            assertEquals(0, client.closeCount.get())
        }

    @Test
    fun `getWebClientPoToken reuses valid generator for same session`() =
        runBlocking {
            val createCount = AtomicInteger(0)
            val client = FakePoTokenClient()
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        createCount.incrementAndGet()
                        client
                    },
                    mainDispatcher = RecordingDispatcher(),
                )

            val first = generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")
            val second = generator.getWebClientPoToken(videoId = "vid2", sessionId = "sess1")

            assertEquals(1, createCount.get())
            assertEquals("pot:sess1", first?.playerRequestPoToken)
            assertEquals("pot:vid1", first?.streamingDataPoToken)
            assertEquals("pot:sess1", second?.playerRequestPoToken)
            assertEquals("pot:vid2", second?.streamingDataPoToken)
            assertEquals(0, client.closeCount.get())
        }

    @Test
    fun `getWebClientPoToken recreates generator when session changes`() =
        runBlocking {
            val clients = mutableListOf<FakePoTokenClient>()
            val mainDispatcher = RecordingDispatcher()
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        FakePoTokenClient().also { clients += it }
                    },
                    mainDispatcher = mainDispatcher,
                )

            val first = generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")
            val second = generator.getWebClientPoToken(videoId = "vid2", sessionId = "sess2")

            assertEquals(2, clients.size)
            assertEquals(1, clients[0].closeCount.get())
            assertEquals(0, clients[1].closeCount.get())
            assertTrue(mainDispatcher.dispatchCount.get() >= 1)
            assertEquals("pot:sess1", first?.playerRequestPoToken)
            assertEquals("pot:sess2", second?.playerRequestPoToken)
        }

    @Test
    fun `getWebClientPoToken recreates generator when existing client is expired or dead`() =
        runBlocking {
            val clients = mutableListOf<FakePoTokenClient>()
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        FakePoTokenClient().also { clients += it }
                    },
                    mainDispatcher = RecordingDispatcher(),
                )

            generator.getWebClientPoToken(videoId = "v1", sessionId = "s1")
            clients[0].isExpired = true
            generator.getWebClientPoToken(videoId = "v2", sessionId = "s1")
            clients[1].isDead = true
            generator.getWebClientPoToken(videoId = "v3", sessionId = "s1")

            assertEquals(3, clients.size)
            assertEquals(1, clients[0].closeCount.get())
            assertEquals(1, clients[1].closeCount.get())
            assertEquals(0, clients[2].closeCount.get())
        }

    @Test
    fun `getWebClientPoToken timeout returns null, closes client on mainDispatcher, and clears state`() =
        runBlocking {
            val clients = mutableListOf<FakePoTokenClient>()
            val mainDispatcher = RecordingDispatcher()
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        val idx = clients.size
                        FakePoTokenClient(
                            onGenerate = { id ->
                                if (idx == 0 && id == "vidSlow") {
                                    awaitCancellation()
                                } else {
                                    "pot:$idx:$id"
                                }
                            },
                        ).also { clients += it }
                    },
                    mainDispatcher = mainDispatcher,
                    timeoutMs = 100L,
                )

            val timedOut = generator.getWebClientPoToken(videoId = "vidSlow", sessionId = "sess1")
            assertNull(timedOut)
            assertEquals(1, clients.size)
            assertEquals(1, clients[0].closeCount.get())
            assertTrue(mainDispatcher.dispatchCount.get() >= 1)

            // State was cleared, so next call creates a fresh client and succeeds.
            val recovered = generator.getWebClientPoToken(videoId = "vidOk", sessionId = "sess1")
            assertNotNull(recovered)
            assertEquals(2, clients.size)
            assertEquals("pot:1:sess1", recovered!!.playerRequestPoToken)
            assertEquals("pot:1:vidOk", recovered.streamingDataPoToken)
        }

    @Test
    fun `getWebClientPoToken propagates caller cancellation without swallowing it`() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val clientCancelled = CompletableDeferred<Unit>()
            val caughtCancellation = AtomicBoolean(false)
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        FakePoTokenClient(
                            onGenerate = { id ->
                                if (id == "vidHang") {
                                    started.complete(Unit)
                                    try {
                                        awaitCancellation()
                                    } catch (e: CancellationException) {
                                        clientCancelled.complete(Unit)
                                        throw e
                                    }
                                } else {
                                    "pot:$id"
                                }
                            },
                        )
                    },
                    mainDispatcher = RecordingDispatcher(),
                    timeoutMs = 8_000L,
                )

            val job =
                launch {
                    try {
                        generator.getWebClientPoToken(videoId = "vidHang", sessionId = "sess1")
                    } catch (e: CancellationException) {
                        caughtCancellation.set(true)
                        throw e
                    }
                }

            started.await()
            job.cancel()
            job.join()
            clientCancelled.await()

            assertTrue(clientCancelled.isCompleted)
            assertTrue(caughtCancellation.get())
        }

    @Test
    fun `cancellation during initialization closes created client and leaves no stale state`() =
        runBlocking {
            val clients = mutableListOf<FakePoTokenClient>()
            val initStarted = CompletableDeferred<Unit>()
            val mainDispatcher = RecordingDispatcher()
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        val idx = clients.size
                        FakePoTokenClient(
                            onGenerate = { id ->
                                if (idx == 0 && id == "sess1") {
                                    initStarted.complete(Unit)
                                    awaitCancellation()
                                } else {
                                    "pot:$idx:$id"
                                }
                            },
                        ).also { clients += it }
                    },
                    mainDispatcher = mainDispatcher,
                    timeoutMs = 8_000L,
                )

            val job =
                launch {
                    generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")
                }

            initStarted.await()
            job.cancel()
            job.join()

            assertEquals(1, clients.size)
            assertEquals(1, clients[0].closeCount.get())
            assertTrue(mainDispatcher.dispatchCount.get() >= 1)

            // No stale state: subsequent call initializes a fresh client cleanly.
            val result = generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")
            assertNotNull(result)
            assertEquals(2, clients.size)
            assertEquals("pot:1:sess1", result!!.playerRequestPoToken)
            assertEquals("pot:1:vid1", result.streamingDataPoToken)
        }

    @Test
    fun `BadWebViewException returns null, closes client, and permanently disables WebView usage`() =
        runBlocking {
            val createCount = AtomicInteger(0)
            var lastClient: FakePoTokenClient? = null
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        createCount.incrementAndGet()
                        FakePoTokenClient(
                            onGenerate = { throw BadWebViewException("broken webview") },
                        ).also { lastClient = it }
                    },
                    mainDispatcher = RecordingDispatcher(),
                )

            val first = generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")
            val second = generator.getWebClientPoToken(videoId = "vid2", sessionId = "sess2")

            assertNull(first)
            assertNull(second)
            assertEquals(1, createCount.get())
            assertEquals(1, lastClient?.closeCount?.get())
        }

    @Test
    fun `unsupported WebView returns null without creating client`() =
        runBlocking {
            val createCount = AtomicInteger(0)
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { false },
                    createClient = {
                        createCount.incrementAndGet()
                        FakePoTokenClient()
                    },
                    mainDispatcher = RecordingDispatcher(),
                )

            val result = generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")

            assertNull(result)
            assertEquals(0, createCount.get())
        }

    @Test(expected = PoTokenException::class)
    fun `other PoTokenException propagates unchanged`() =
        runBlocking {
            val generator =
                PoTokenGenerator(
                    isWebViewSupportedProvider = { true },
                    createClient = {
                        FakePoTokenClient(
                            onGenerate = { throw PoTokenException("transient botguard failure") },
                        )
                    },
                    mainDispatcher = RecordingDispatcher(),
                )

            generator.getWebClientPoToken(videoId = "vid1", sessionId = "sess1")
            Unit
        }
}
