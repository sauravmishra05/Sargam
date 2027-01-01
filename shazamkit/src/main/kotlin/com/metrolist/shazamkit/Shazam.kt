package com.metrolist.shazamkit

import com.metrolist.shazamkit.models.RecognitionResult
import com.metrolist.shazamkit.models.ShazamRequestJson
import com.metrolist.shazamkit.models.ShazamResponseJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Shazam music recognition with bounded concurrency, lock-free rate-limit spacing,
 * single-flight deduplication, request timeouts, and recoverable cleanup lifecycle.
 */
object Shazam {
    private const val TAG = "ShazamApi"

    private const val DEFAULT_BASE_URL = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag"
    private const val DEFAULT_MAX_CONCURRENT_REQUESTS = 2
    private const val DEFAULT_MIN_REQUEST_INTERVAL_MS = 1000L
    private const val DEFAULT_MAX_RETRIES = 3
    private const val DEFAULT_INITIAL_RETRY_DELAY_MS = 2000L
    private const val DEFAULT_CACHE_DURATION_MS = 300_000L
    private const val DEFAULT_MAX_QUEUE_SIZE = 50
    private const val DEFAULT_REQUEST_TIMEOUT_MS = 45_000L
    private const val DEFAULT_HTTP_TIMEOUT_MS = 30_000L

    @Volatile
    private var maxConcurrentRequests = DEFAULT_MAX_CONCURRENT_REQUESTS

    @Volatile
    private var minRequestIntervalMs = DEFAULT_MIN_REQUEST_INTERVAL_MS

    @Volatile
    private var maxRetries = DEFAULT_MAX_RETRIES

    @Volatile
    private var initialRetryDelayMs = DEFAULT_INITIAL_RETRY_DELAY_MS

    @Volatile
    private var cacheDurationMs = DEFAULT_CACHE_DURATION_MS

    @Volatile
    private var maxQueueSize = DEFAULT_MAX_QUEUE_SIZE

    @Volatile
    private var requestTimeoutMs = DEFAULT_REQUEST_TIMEOUT_MS

    @Volatile
    private var baseUrl = DEFAULT_BASE_URL

    @Volatile
    private var workerDispatcher: CoroutineDispatcher = Dispatchers.IO

    @Volatile
    private var timeProvider: () -> Long = System::currentTimeMillis

    @Volatile
    private var httpClientFactory: () -> HttpClient = ::createDefaultHttpClient

    @Volatile
    private var customRecognizer: (suspend (signature: String, sampleDurationMs: Long) -> RecognitionResult)? = null

    private val epoch = AtomicLong(0L)
    private val pendingRequests = AtomicInteger(0)
    private val activeRequests = AtomicInteger(0)

    private val clientLock = Any()
    @Volatile
    private var clientInstance: HttpClient? = null

    private val scopeLock = Any()
    @Volatile
    private var scope: CoroutineScope = newWorkerScope()

    private val semaphoreLock = Any()
    @Volatile
    private var executionSemaphore = Semaphore(DEFAULT_MAX_CONCURRENT_REQUESTS)

    private val rateLimitLock = Any()
    private var nextAllowedRequestTimeMs = 0L

    private val inFlightLock = Any()
    private val inFlightRequests = ConcurrentHashMap<String, InFlightEntry>()

    private val resultCache = ConcurrentHashMap<String, CachedResult>()

    private val userAgents = listOf(
        "Shazam/14.2.0 (Android; Android 14; Build/UP1A.231005.007)",
        "Shazam/13.25.0 (Android; Android 13; Build/TP1A.220624.014)",
        "Shazam/12.11.0 (Android; Android 12; Build/SP1A.210812.016)",
    )

    private val timezones = listOf(
        "Europe/Paris",
        "Europe/London",
        "America/New_York",
        "America/Los_Angeles",
        "Asia/Tokyo",
        "Asia/Dubai",
    )

    private fun newWorkerScope(): CoroutineScope = CoroutineScope(workerDispatcher + SupervisorJob())

    private fun createDefaultHttpClient(): HttpClient =
        HttpClient(CIO) {
            install(ContentNegotiation) {
                json(
                    Json {
                        isLenient = true
                        ignoreUnknownKeys = true
                        encodeDefaults = true
                    },
                )
            }
            install(HttpTimeout) {
                requestTimeoutMillis = DEFAULT_HTTP_TIMEOUT_MS
                connectTimeoutMillis = 15_000L
                socketTimeoutMillis = DEFAULT_HTTP_TIMEOUT_MS
            }
            expectSuccess = false
            engine {
                requestTimeout = DEFAULT_HTTP_TIMEOUT_MS
            }
        }

    private fun getOrCreateClient(): HttpClient {
        clientInstance?.let { return it }
        synchronized(clientLock) {
            clientInstance?.let { return it }
            return httpClientFactory().also { clientInstance = it }
        }
    }

    private fun getOrCreateScope(): CoroutineScope {
        return synchronized(scopeLock) { scope }
    }

    /**
     * Recognize music from audio signature.
     *
     * Concurrent callers with distinct signatures run concurrently up to [maxConcurrentRequests]
     * without holding any lock across network I/O. Concurrent callers for the exact same
     * signature coalesce on a single in-flight request.
     */
    suspend fun recognize(signature: String, sampleDurationMs: Long): Result<RecognitionResult> {
        currentCoroutineContext().ensureActive()
        val cacheKey = generateCacheKey(signature)
        getCachedResult(cacheKey)?.let {
            Timber.tag(TAG).d("Cache hit for key=%s", cacheKey.take(12))
            return Result.success(it)
        }

        val (entry, isOwner) = acquireOrCreateInFlight(cacheKey, signature, sampleDurationMs)
            ?: return Result.failure(Exception("Request queue is full. Please wait."))

        if (isOwner) {
            startInFlightWorker(entry)
        }

        return awaitEntryResult(entry)
    }

    /**
     * Get number of queued requests waiting for execution capacity.
     */
    fun getPendingRequestsCount(): Int = pendingRequests.get().coerceAtLeast(0)

    /**
     * Get number of requests currently executing.
     */
    fun getActiveRequestsCount(): Int = activeRequests.get().coerceAtLeast(0)

    /**
     * Clear cached recognition results.
     */
    fun clearCache() {
        resultCache.clear()
    }

    /**
     * Cancel all pending and in-flight requests cleanly.
     */
    fun cancelPendingRequests() {
        val reason = RecognitionCancelledException("Recognition request cancelled")
        val oldScope = synchronized(scopeLock) {
            val previous = scope
            scope = newWorkerScope()
            previous
        }
        val entriesToCancel: List<InFlightEntry> = synchronized(inFlightLock) {
            val snapshot = inFlightRequests.values.toList()
            inFlightRequests.clear()
            snapshot
        }
        entriesToCancel.forEach { entry ->
            entry.cancelled.set(true)
            entry.job?.cancel()
            entry.deferred.complete(Result.failure(reason))
        }
        oldScope.cancel()
    }

    /**
     * Clean up resources and close the current HTTP client without permanently disabling
     * future recognition calls (a fresh client and worker scope are created lazily on demand).
     */
    fun cleanup() {
        epoch.incrementAndGet()
        cancelPendingRequests()
        clearCache()
        synchronized(rateLimitLock) {
            nextAllowedRequestTimeMs = 0L
        }
        val oldClient = synchronized(clientLock) {
            val current = clientInstance
            clientInstance = null
            current
        }
        runCatching { oldClient?.close() }
            .onFailure { Timber.tag(TAG).w(it, "Error closing Shazam HTTP client during cleanup") }
    }

    private fun acquireOrCreateInFlight(
        cacheKey: String,
        signature: String,
        sampleDurationMs: Long,
    ): Pair<InFlightEntry, Boolean>? {
        synchronized(inFlightLock) {
            val currentEpoch = epoch.get()
            val existing = inFlightRequests[cacheKey]
            if (existing != null &&
                existing.epoch == currentEpoch &&
                !existing.cancelled.get() &&
                !existing.deferred.isCompleted
            ) {
                existing.waiters.incrementAndGet()
                return existing to false
            }

            val totalInSystem = inFlightRequests.size
            if (totalInSystem >= maxQueueSize) {
                Timber.tag(TAG).w("Request queue full (%d/%d), rejecting request", totalInSystem, maxQueueSize)
                return null
            }

            val entry = InFlightEntry(
                cacheKey = cacheKey,
                signature = signature,
                sampleDurationMs = sampleDurationMs,
                epoch = currentEpoch,
            )
            inFlightRequests[cacheKey] = entry
            return entry to true
        }
    }

    private fun startInFlightWorker(entry: InFlightEntry) {
        val workerScope = getOrCreateScope()
        val sem = synchronized(semaphoreLock) { executionSemaphore }

        val job = workerScope.launch {
            pendingRequests.incrementAndGet()
            var decrementedPending = false
            try {
                if (entry.cancelled.get() || entry.epoch != epoch.get()) {
                    entry.deferred.complete(Result.failure(RecognitionCancelledException("Recognition request cancelled")))
                    return@launch
                }

                sem.withPermit {
                    pendingRequests.decrementAndGet()
                    decrementedPending = true

                    if (entry.cancelled.get() || entry.epoch != epoch.get()) {
                        entry.deferred.complete(Result.failure(RecognitionCancelledException("Recognition request cancelled")))
                        return@withPermit
                    }

                    activeRequests.incrementAndGet()
                    try {
                        val result = executeRequestWithRetries(entry)
                        if (entry.epoch == epoch.get() && !entry.cancelled.get()) {
                            result.onSuccess { cached ->
                                cacheResult(entry.cacheKey, cached)
                            }
                            entry.deferred.complete(result)
                        } else {
                            entry.deferred.complete(
                                Result.failure(RecognitionCancelledException("Recognition request cancelled")),
                            )
                        }
                    } finally {
                        activeRequests.decrementAndGet()
                    }
                }
            } catch (e: CancellationException) {
                if (!entry.deferred.isCompleted) {
                    entry.deferred.complete(Result.failure(RecognitionCancelledException("Recognition request cancelled")))
                }
                throw e
            } catch (t: Throwable) {
                if (!entry.deferred.isCompleted) {
                    entry.deferred.complete(Result.failure(t))
                }
            } finally {
                if (!decrementedPending) {
                    pendingRequests.decrementAndGet()
                }
                synchronized(inFlightLock) {
                    if (inFlightRequests[entry.cacheKey] === entry) {
                        inFlightRequests.remove(entry.cacheKey)
                    }
                }
            }
        }
        entry.job = job
    }

    private suspend fun awaitEntryResult(entry: InFlightEntry): Result<RecognitionResult> {
        return try {
            withTimeout(requestTimeoutMs) {
                entry.deferred.await()
            }
        } catch (_: TimeoutCancellationException) {
            // Distinguish caller coroutine cancellation from our internal request timeout.
            currentCoroutineContext().ensureActive()
            Timber.tag(TAG).w("Shazam recognition request timed out after %dms", requestTimeoutMs)
            detachWaiter(entry, RecognitionTimeoutException("Recognition request timed out after ${requestTimeoutMs}ms"))
            Result.failure(RecognitionTimeoutException("Recognition request timed out after ${requestTimeoutMs}ms"))
        } catch (e: CancellationException) {
            detachWaiter(entry, e)
            throw e
        }
    }

    private fun detachWaiter(entry: InFlightEntry, cause: Throwable) {
        val remaining = entry.waiters.decrementAndGet()
        if (remaining <= 0) {
            entry.cancelled.set(true)
            synchronized(inFlightLock) {
                if (inFlightRequests[entry.cacheKey] === entry) {
                    inFlightRequests.remove(entry.cacheKey)
                }
            }
            entry.job?.cancel(CancellationException(cause.message ?: "Cancelled"))
            if (!entry.deferred.isCompleted) {
                entry.deferred.complete(Result.failure(cause))
            }
        }
    }

    private suspend fun executeRequestWithRetries(entry: InFlightEntry): Result<RecognitionResult> {
        var lastException: Exception? = null
        val retries = maxRetries.coerceAtLeast(1)

        for (attempt in 0 until retries) {
            currentCoroutineContext().ensureActive()
            if (entry.cancelled.get() || entry.epoch != epoch.get()) {
                return Result.failure(RecognitionCancelledException("Recognition request cancelled"))
            }

            try {
                enforceRateLimit()
                currentCoroutineContext().ensureActive()
                if (entry.cancelled.get() || entry.epoch != epoch.get()) {
                    return Result.failure(RecognitionCancelledException("Recognition request cancelled"))
                }

                val result = performRecognition(entry.signature, entry.sampleDurationMs)
                Timber.tag(TAG).d("Request succeeded on attempt %d", attempt + 1)
                return Result.success(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastException = e
                Timber.tag(TAG).w(e, "Request failed on attempt %d/%d: %s", attempt + 1, retries, e.message)

                val isRateLimited =
                    e.message?.contains("429") == true ||
                        e.message?.contains("Too many requests", ignoreCase = true) == true
                if (isRateLimited && attempt < retries - 1) {
                    val delayTime = calculateBackoffDelay(attempt)
                    Timber.tag(TAG).d("Rate limited, retrying in %dms (attempt %d/%d)", delayTime, attempt + 2, retries)
                    delay(delayTime)
                    continue
                }
                return Result.failure(e)
            }
        }

        return Result.failure(lastException ?: Exception("Recognition failed after $retries attempts"))
    }

    private suspend fun performRecognition(
        signature: String,
        sampleDurationMs: Long,
    ): RecognitionResult {
        customRecognizer?.let { return it(signature, sampleDurationMs) }

        val timestamp = timeProvider() / 1000
        val uuid1 = UUID.randomUUID().toString().uppercase()
        val uuid2 = UUID.randomUUID().toString()

        val request = ShazamRequestJson(
            geolocation = ShazamRequestJson.Geolocation(
                altitude = Random.nextDouble() * 400 + 100,
                latitude = Random.nextDouble() * 180 - 90,
                longitude = Random.nextDouble() * 360 - 180,
            ),
            signature = ShazamRequestJson.Signature(
                samplems = sampleDurationMs,
                timestamp = timestamp,
                uri = signature,
            ),
            timestamp = timestamp,
            timezone = timezones.random(),
        )

        val endpointBase = baseUrl.trimEnd('/')
        Timber.tag(TAG).d("Sending recognition request to Shazam API")
        val response = getOrCreateClient().post("$endpointBase/$uuid1/$uuid2") {
            parameter("sync", "true")
            parameter("webv3", "true")
            parameter("sampling", "true")
            parameter("connected", "")
            parameter("shazamapiversion", "v3")
            parameter("sharehub", "true")
            parameter("video", "v3")
            header("User-Agent", userAgents.random())
            header("Content-Language", "en_US")
            contentType(ContentType.Application.Json)
            setBody(request)
        }

        if (!response.status.isSuccess()) {
            val statusCode = response.status.value
            Timber.tag(TAG).w("Shazam API returned HTTP %d", statusCode)
            when (statusCode) {
                429 -> throw Exception("Too many requests")
                404 -> throw Exception("No match found")
                in 500..599 -> throw Exception("Shazam service temporarily unavailable")
                else -> throw Exception("Recognition failed (error $statusCode)")
            }
        }

        val shazamResponse = response.body<ShazamResponseJson>()
        Timber.tag(TAG).d("Shazam API response received, hasTrack=%s", shazamResponse.track != null)
        return shazamResponse.toRecognitionResult()
            ?: throw Exception("No match found")
    }

    /**
     * Reserve the next rate-limit timestamp inside a short non-suspending lock and
     * perform any wait outside all locks so concurrent requests never serialize on I/O.
     */
    private suspend fun enforceRateLimit() {
        val interval = minRequestIntervalMs
        if (interval <= 0L) return

        val delayMs = synchronized(rateLimitLock) {
            val now = timeProvider()
            val scheduled = maxOf(now, nextAllowedRequestTimeMs)
            nextAllowedRequestTimeMs = scheduled + interval
            scheduled - now
        }

        if (delayMs > 0L) {
            delay(delayMs)
        }
    }

    private fun calculateBackoffDelay(attempt: Int): Long {
        return initialRetryDelayMs * (1 shl attempt)
    }

    private fun generateCacheKey(signature: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
    }

    private fun getCachedResult(key: String): RecognitionResult? {
        val cached = resultCache[key] ?: return null
        val currentTime = timeProvider()

        if (currentTime - cached.timestamp > cacheDurationMs) {
            resultCache.remove(key)
            return null
        }

        return cached.result
    }

    private fun cacheResult(key: String, result: RecognitionResult) {
        resultCache[key] = CachedResult(
            timestamp = timeProvider(),
            result = result,
        )
        Timber.tag(TAG).d("Result cached for key=%s (cache size=%d)", key.take(12), resultCache.size)

        cleanupCache()
    }

    private fun cleanupCache() {
        if (resultCache.size < 100) return
        Timber.tag(TAG).d("Cache cleanup: %d entries, pruning expired", resultCache.size)

        val currentTime = timeProvider()
        val iterator = resultCache.entries.iterator()

        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (currentTime - entry.value.timestamp > cacheDurationMs) {
                iterator.remove()
            }
        }
    }

    private fun ShazamResponseJson.toRecognitionResult(): RecognitionResult? {
        val track = this.track ?: return null

        val songSection = track.sections?.find { it?.type == "SONG" }
        val metadata = songSection?.metadata
        val album = metadata?.find { it?.title == "Album" }?.text
        val label = metadata?.find { it?.title == "Label" }?.text
        val releaseDate = metadata?.find { it?.title == "Released" }?.text

        val lyricsSection = track.sections?.find { it?.type == "LYRICS" }
        val lyrics = lyricsSection?.text

        val appleAction = track.hub?.options?.firstOrNull {
            it?.providername?.contains("apple", ignoreCase = true) == true
        }?.actions?.firstOrNull()

        val spotifyProvider = track.hub?.providers?.find {
            it?.caption?.contains("spotify", ignoreCase = true) == true
        }

        val youtubeAction = track.hub?.options?.find {
            it?.type?.contains("video", ignoreCase = true) == true
        }?.actions?.firstOrNull()

        val youtubeVideoId = youtubeAction?.uri?.let { uri ->
            uri.substringAfterLast("v=", "").takeIf { it.isNotEmpty() }
                ?: uri.substringAfterLast("/", "").takeIf { it.isNotEmpty() && it.length == 11 }
        }

        return RecognitionResult(
            trackId = track.key ?: tagid ?: "",
            title = track.title ?: "",
            artist = track.subtitle ?: "",
            album = album,
            coverArtUrl = track.images?.coverart,
            coverArtHqUrl = track.images?.coverarthq,
            genre = track.genres?.primary,
            releaseDate = releaseDate,
            label = label,
            lyrics = lyrics,
            shazamUrl = track.url,
            appleMusicUrl = appleAction?.uri,
            spotifyUrl = spotifyProvider?.actions?.firstOrNull()?.uri,
            isrc = track.isrc,
            youtubeVideoId = youtubeVideoId,
        )
    }

    internal fun configureForTest(
        baseUrl: String = DEFAULT_BASE_URL,
        maxConcurrentRequests: Int = DEFAULT_MAX_CONCURRENT_REQUESTS,
        minRequestIntervalMs: Long = DEFAULT_MIN_REQUEST_INTERVAL_MS,
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        initialRetryDelayMs: Long = DEFAULT_INITIAL_RETRY_DELAY_MS,
        cacheDurationMs: Long = DEFAULT_CACHE_DURATION_MS,
        maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE,
        requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
        workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
        timeProvider: () -> Long = System::currentTimeMillis,
        httpClientFactory: () -> HttpClient = ::createDefaultHttpClient,
        customRecognizer: (suspend (signature: String, sampleDurationMs: Long) -> RecognitionResult)? = null,
    ) {
        cleanup()
        this.baseUrl = baseUrl
        this.maxConcurrentRequests = maxConcurrentRequests
        synchronized(semaphoreLock) {
            this.executionSemaphore = Semaphore(maxConcurrentRequests)
        }
        this.minRequestIntervalMs = minRequestIntervalMs
        this.maxRetries = maxRetries
        this.initialRetryDelayMs = initialRetryDelayMs
        this.cacheDurationMs = cacheDurationMs
        this.maxQueueSize = maxQueueSize
        this.requestTimeoutMs = requestTimeoutMs
        this.workerDispatcher = workerDispatcher
        synchronized(scopeLock) {
            this.scope = newWorkerScope()
        }
        this.timeProvider = timeProvider
        this.httpClientFactory = httpClientFactory
        this.customRecognizer = customRecognizer
    }

    internal fun resetDefaultsForTest() {
        configureForTest()
    }

    private class InFlightEntry(
        val cacheKey: String,
        val signature: String,
        val sampleDurationMs: Long,
        val epoch: Long,
        val deferred: CompletableDeferred<Result<RecognitionResult>> = CompletableDeferred(),
        val waiters: AtomicInteger = AtomicInteger(1),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var job: Job? = null,
    )

    private data class CachedResult(
        val timestamp: Long,
        val result: RecognitionResult,
    )

    class RecognitionTimeoutException(message: String) : Exception(message)

    class RecognitionCancelledException(message: String) : Exception(message)
}
