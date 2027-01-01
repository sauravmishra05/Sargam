package com.metrolist.shazamkit

import com.metrolist.shazamkit.models.RecognitionResult
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class ShazamTest {

    @Before
    fun setUp() {
        Shazam.resetDefaultsForTest()
    }

    @After
    fun tearDown() {
        Shazam.resetDefaultsForTest()
    }

    @Test
    fun `concurrent distinct requests execute concurrently without blocking each other`() = runBlocking {
        val enteredCount = AtomicInteger(0)
        val activeCount = AtomicInteger(0)
        val maxActiveObserved = AtomicInteger(0)
        val bothEntered = CompletableDeferred<Unit>()
        val releaseBarrier = CompletableDeferred<Unit>()

        Shazam.configureForTest(
            maxConcurrentRequests = 2,
            minRequestIntervalMs = 0L,
            workerDispatcher = Dispatchers.Default,
            customRecognizer = { sig, _ ->
                val active = activeCount.incrementAndGet()
                maxActiveObserved.updateAndGet { prev -> maxOf(prev, active) }
                if (enteredCount.incrementAndGet() == 2) {
                    bothEntered.complete(Unit)
                }
                try {
                    releaseBarrier.await()
                    fakeResult(trackId = sig, title = "Title-$sig")
                } finally {
                    activeCount.decrementAndGet()
                }
            },
        )

        val job1 = async(Dispatchers.Default) { Shazam.recognize("sig-alpha", 4000L) }
        val job2 = async(Dispatchers.Default) { Shazam.recognize("sig-beta", 4000L) }

        withTimeout(3_000L) {
            bothEntered.await()
        }
        assertEquals(2, maxActiveObserved.get())
        assertEquals(2, Shazam.getActiveRequestsCount())

        releaseBarrier.complete(Unit)
        val res1 = job1.await()
        val res2 = job2.await()

        assertTrue(res1.isSuccess)
        assertTrue(res2.isSuccess)
        assertEquals("Title-sig-alpha", res1.getOrThrow().title)
        assertEquals("Title-sig-beta", res2.getOrThrow().title)
        assertEquals(0, Shazam.getActiveRequestsCount())
        assertEquals(0, Shazam.getPendingRequestsCount())
    }

    @Test
    fun `duplicate concurrent requests coalesce into a single execution`() = runBlocking {
        val executions = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        Shazam.configureForTest(
            maxConcurrentRequests = 2,
            minRequestIntervalMs = 0L,
            workerDispatcher = Dispatchers.Default,
            customRecognizer = { sig, _ ->
                executions.incrementAndGet()
                started.complete(Unit)
                release.await()
                fakeResult(trackId = "dup-1", title = "Coalesced-$sig")
            },
        )

        val first = async(Dispatchers.Default) { Shazam.recognize("same-signature", 4000L) }
        withTimeout(2_000L) { started.await() }
        val second = async(Dispatchers.Default) { Shazam.recognize("same-signature", 4000L) }

        delay(50L)
        release.complete(Unit)

        val r1 = first.await()
        val r2 = second.await()

        assertEquals(1, executions.get())
        assertTrue(r1.isSuccess)
        assertTrue(r2.isSuccess)
        assertEquals(r1.getOrThrow(), r2.getOrThrow())
    }

    @Test
    fun `cancelling one waiter of duplicate request does not cancel remaining waiter`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        Shazam.configureForTest(
            maxConcurrentRequests = 2,
            minRequestIntervalMs = 0L,
            workerDispatcher = Dispatchers.Default,
            customRecognizer = { _, _ ->
                started.complete(Unit)
                release.await()
                fakeResult(trackId = "shared-1", title = "Survivor")
            },
        )

        val waiter1 = async(Dispatchers.Default) { Shazam.recognize("shared-sig", 4000L) }
        withTimeout(2_000L) { started.await() }
        val waiter2 = async(Dispatchers.Default) { Shazam.recognize("shared-sig", 4000L) }

        delay(40L)
        waiter1.cancel()
        runCatching { waiter1.await() }

        release.complete(Unit)
        val result2 = withTimeout(2_000L) { waiter2.await() }
        assertTrue(result2.isSuccess)
        assertEquals("Survivor", result2.getOrThrow().title)
    }

    @Test
    fun `caller cancellation aborts execution cleanly and does not populate cache`() = runBlocking {
        val invocations = AtomicInteger(0)
        val firstEntered = CompletableDeferred<Unit>()
        val firstCancelled = CompletableDeferred<Unit>()

        Shazam.configureForTest(
            maxConcurrentRequests = 2,
            minRequestIntervalMs = 0L,
            workerDispatcher = Dispatchers.Default,
            customRecognizer = { _, _ ->
                val count = invocations.incrementAndGet()
                if (count == 1) {
                    firstEntered.complete(Unit)
                    try {
                        delay(10_000L)
                    } catch (e: CancellationException) {
                        firstCancelled.complete(Unit)
                        throw e
                    }
                }
                fakeResult(trackId = "fresh", title = "FreshAfterCancel")
            },
        )

        val cancelledJob = async(Dispatchers.Default) {
            Shazam.recognize("cancel-sig", 4000L)
        }
        withTimeout(2_000L) { firstEntered.await() }
        cancelledJob.cancel()

        var caughtCancellation = false
        try {
            cancelledJob.await()
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
        withTimeout(2_000L) { firstCancelled.await() }
        assertEquals(0, Shazam.getActiveRequestsCount())

        val secondResult = withTimeout(2_000L) {
            Shazam.recognize("cancel-sig", 4000L)
        }
        assertTrue(secondResult.isSuccess)
        assertEquals("FreshAfterCancel", secondResult.getOrThrow().title)
        assertEquals(2, invocations.get())
    }

    @Test
    fun `request timeout returns RecognitionTimeoutException without poisoning cache`() = runBlocking {
        val invocations = AtomicInteger(0)
        val lateFinish = CompletableDeferred<Unit>()

        Shazam.configureForTest(
            maxConcurrentRequests = 2,
            minRequestIntervalMs = 0L,
            requestTimeoutMs = 150L,
            workerDispatcher = Dispatchers.Default,
            customRecognizer = { _, _ ->
                val count = invocations.incrementAndGet()
                if (count == 1) {
                    try {
                        delay(5_000L)
                    } finally {
                        lateFinish.complete(Unit)
                    }
                    fakeResult(trackId = "late", title = "LateTitle")
                } else {
                    fakeResult(trackId = "ok", title = "RecoveredTitle")
                }
            },
        )

        val timedOut = withTimeout(2_000L) {
            Shazam.recognize("timeout-sig", 4000L)
        }
        assertTrue(timedOut.isFailure)
        assertTrue(timedOut.exceptionOrNull() is Shazam.RecognitionTimeoutException)

        withTimeout(2_000L) { lateFinish.await() }
        assertEquals(0, Shazam.getActiveRequestsCount())

        val retry = withTimeout(2_000L) {
            Shazam.recognize("timeout-sig", 4000L)
        }
        assertTrue(retry.isSuccess)
        assertEquals("RecoveredTitle", retry.getOrThrow().title)
        assertEquals(2, invocations.get())
    }

    @Test
    fun `cleanup resets HTTP client cleanly and subsequent recognize succeeds against real server`() = runBlocking {
        val requestCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/") { exchange ->
                val n = requestCount.incrementAndGet()
                val body = """
                    {
                      "tagid": "tag-$n",
                      "track": {
                        "key": "track-$n",
                        "title": "Server Song $n",
                        "subtitle": "Server Artist"
                      }
                    }
                """.trimIndent().toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()

            val port = server.address.port
            Shazam.configureForTest(
                baseUrl = "http://127.0.0.1:$port/discovery/v5/en/US/android/-/tag",
                minRequestIntervalMs = 0L,
                maxRetries = 1,
                workerDispatcher = Dispatchers.IO,
            )

            val first = Shazam.recognize("real-http-1", 4000L)
            assertTrue("Expected first request to succeed, got ${first.exceptionOrNull()}", first.isSuccess)
            assertEquals("Server Song 1", first.getOrThrow().title)

            Shazam.cleanup()

            val second = Shazam.recognize("real-http-2", 4000L)
            assertTrue("Expected request after cleanup() to recover, got ${second.exceptionOrNull()}", second.isSuccess)
            assertEquals("Server Song 2", second.getOrThrow().title)
            assertEquals(2, requestCount.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `late response after cleanup does not populate cache`() = runBlocking {
        val invocations = AtomicInteger(0)
        val entered = CompletableDeferred<Unit>()
        val releaseLate = CompletableDeferred<Unit>()

        Shazam.configureForTest(
            maxConcurrentRequests = 2,
            minRequestIntervalMs = 0L,
            workerDispatcher = Dispatchers.Default,
            customRecognizer = { _, _ ->
                val n = invocations.incrementAndGet()
                if (n == 1) {
                    entered.complete(Unit)
                    releaseLate.await()
                    fakeResult(trackId = "stale", title = "StaleTitle")
                } else {
                    fakeResult(trackId = "clean", title = "CleanTitle")
                }
            },
        )

        val job = async(Dispatchers.Default) { Shazam.recognize("late-sig", 4000L) }
        withTimeout(2_000L) { entered.await() }

        Shazam.cleanup()
        releaseLate.complete(Unit)

        val firstResult = withTimeout(2_000L) { job.await() }
        assertTrue(firstResult.isFailure)
        assertTrue(firstResult.exceptionOrNull() is Shazam.RecognitionCancelledException)

        val nextResult = withTimeout(2_000L) { Shazam.recognize("late-sig", 4000L) }
        assertTrue(nextResult.isSuccess)
        assertEquals("CleanTitle", nextResult.getOrThrow().title)
        assertEquals(2, invocations.get())
    }

    @Test
    fun `network failure status codes and 429 retry exhaustion return clean failures`() = runBlocking {
        val statusCodeToServe = AtomicInteger(404)
        val serverCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/") { exchange ->
                serverCalls.incrementAndGet()
                val code = statusCodeToServe.get()
                val payload = "{}".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(code, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            server.start()

            val port = server.address.port
            Shazam.configureForTest(
                baseUrl = "http://127.0.0.1:$port/discovery/v5/en/US/android/-/tag",
                minRequestIntervalMs = 0L,
                maxRetries = 2,
                initialRetryDelayMs = 10L,
                workerDispatcher = Dispatchers.IO,
            )

            statusCodeToServe.set(404)
            val notFound = Shazam.recognize("sig-404", 4000L)
            assertFalse(notFound.isSuccess)
            assertEquals("No match found", notFound.exceptionOrNull()?.message)
            assertEquals(1, serverCalls.get())

            statusCodeToServe.set(503)
            val serverErr = Shazam.recognize("sig-503", 4000L)
            assertFalse(serverErr.isSuccess)
            assertEquals("Shazam service temporarily unavailable", serverErr.exceptionOrNull()?.message)
            assertEquals(2, serverCalls.get())

            statusCodeToServe.set(429)
            val rateLimited = Shazam.recognize("sig-429", 4000L)
            assertFalse(rateLimited.isSuccess)
            assertEquals("Too many requests", rateLimited.exceptionOrNull()?.message)
            // 2 attempts due to maxRetries = 2
            assertEquals(4, serverCalls.get())
        } finally {
            server.stop(0)
        }
    }

    private fun fakeResult(trackId: String, title: String) = RecognitionResult(
        trackId = trackId,
        title = title,
        artist = "Artist",
        album = null,
        coverArtUrl = null,
        coverArtHqUrl = null,
        genre = null,
        releaseDate = null,
        label = null,
        lyrics = null,
        shazamUrl = null,
        appleMusicUrl = null,
        spotifyUrl = null,
        isrc = null,
        youtubeVideoId = null,
    )
}
