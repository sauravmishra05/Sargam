package com.metrolist.music.utils.potoken

import android.webkit.CookieManager
import com.metrolist.music.utils.cipher.CipherDeobfuscator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

internal interface PoTokenClient {
    val isExpired: Boolean
    val isDead: Boolean

    suspend fun generatePoToken(identifier: String): String

    fun close()
}

private class RealPoTokenClient(
    private val delegate: PoTokenWebView,
) : PoTokenClient {
    override val isExpired: Boolean get() = delegate.isExpired
    override val isDead: Boolean get() = delegate.isDead

    override suspend fun generatePoToken(identifier: String): String = delegate.generatePoToken(identifier)

    override fun close() = delegate.close()
}

class PoTokenGenerator internal constructor(
    private val isWebViewSupportedProvider: () -> Boolean,
    private val createClient: suspend () -> PoTokenClient,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val timeoutMs: Long = POTOKEN_TIMEOUT_MS,
) {
    constructor() : this(
        isWebViewSupportedProvider = { runCatching { CookieManager.getInstance() }.isSuccess },
        createClient = { RealPoTokenClient(PoTokenWebView.getNewPoTokenGenerator(CipherDeobfuscator.appContext)) },
    )

    private val TAG = "PoTokenGenerator"

    private val webViewSupported by lazy { isWebViewSupportedProvider() }
    @Volatile
    private var webViewBadImpl = false // whether the system has a bad WebView implementation

    private val webPoTokenGenLock = Mutex()
    private var webPoTokenSessionId: String? = null
    private var webPoTokenStreamingPot: String? = null
    private var webPoTokenGenerator: PoTokenClient? = null

    suspend fun getWebClientPoToken(videoId: String, sessionId: String): PoTokenResult? {
        Timber.tag(TAG).d("getWebClientPoToken called: videoId=%s, sessionIdLen=%d", videoId, sessionId.length)
        Timber.tag(TAG).d("WebView state: supported=$webViewSupported, badImpl=$webViewBadImpl")
        if (!webViewSupported || webViewBadImpl) {
            Timber.tag(TAG).d("WebView not available: supported=$webViewSupported, badImpl=$webViewBadImpl")
            return null
        }

        return try {
            val result = withTimeoutOrNull(timeoutMs) {
                getWebClientPoToken(videoId, sessionId, forceRecreate = false)
            }
            if (result == null) {
                // The WebView's sandboxed process can be culled by the OS (storage pressure, low
                // memory, etc.) which leaves the PoToken WebView call hung indefinitely. Cap it so
                // playerResponseForPlayback can fall through to non-PoToken fallback clients (e.g.
                // ANDROID_VR) instead of blocking the entire playback path.
                Timber.tag(TAG).w("poToken generation timed out after ${timeoutMs}ms; proceeding without PoToken")
                resetGeneratorSafely()
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: BadWebViewException) {
            Timber.tag(TAG).e(e, "Could not obtain poToken because WebView is broken")
            webViewBadImpl = true
            resetGeneratorSafely()
            null
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "poToken generation exception: ${e.javaClass.simpleName}: ${e.message}")
            throw e // includes PoTokenException
        }
    }

    private suspend fun resetGeneratorSafely() {
        withContext(NonCancellable) {
            val toClose = webPoTokenGenLock.withLock {
                val previous = webPoTokenGenerator
                webPoTokenGenerator = null
                webPoTokenStreamingPot = null
                webPoTokenSessionId = null
                previous
            }
            closeClientQuietly(toClose)
        }
    }

    private suspend fun closeClientQuietly(client: PoTokenClient?) {
        if (client == null) return
        try {
            withContext(NonCancellable + mainDispatcher) {
                client.close()
            }
        } catch (closeEx: Exception) {
            Timber.tag(TAG).e(closeEx, "Exception closing PoTokenWebView during cleanup")
        }
    }

    private companion object {
        // Healthy cold-start (WebView spin-up + botguard JS + token gen) is ~2–5s in practice;
        // 8s leaves slack for a slow device without making the user wait too long before the
        // fallback chain (ANDROID_VR, etc.) takes over when the WebView hangs.
        const val POTOKEN_TIMEOUT_MS = 8_000L
    }

    /**
     * @param forceRecreate whether to force the recreation of [webPoTokenGenerator], to be used in
     * case the current [webPoTokenGenerator] threw an error last time
     * [PoTokenClient.generatePoToken] was called
     */
    private suspend fun getWebClientPoToken(videoId: String, sessionId: String, forceRecreate: Boolean): PoTokenResult {
        Timber.tag(TAG).d("Web poToken requested: videoId=%s, sessionIdLen=%d", videoId, sessionId.length)

        val (poTokenGenerator, streamingPot, hasBeenRecreated) =
            webPoTokenGenLock.withLock {
                val existing = webPoTokenGenerator
                val shouldRecreate =
                    forceRecreate || existing == null || existing.isExpired ||
                        // Renderer died (OOM kill) — recreate proactively instead of letting the
                        // first post-crash generatePoToken() fail against the dead instance.
                        existing.isDead ||
                        webPoTokenSessionId != sessionId

                if (shouldRecreate) {
                    Timber.tag(TAG).d("Creating new PoTokenWebView (forceRecreate=$forceRecreate)")

                    // Clear the committed state BEFORE the fallible steps below: if creation or
                    // the streaming-pot mint throws, the next call must compute
                    // shouldRecreate=true instead of pairing the already-updated sessionId with
                    // a null/stale streaming pot at the Triple below.
                    webPoTokenGenerator = null
                    webPoTokenStreamingPot = null
                    webPoTokenSessionId = null

                    closeClientQuietly(existing)

                    val newGenerator = createClient()

                    // The streaming poToken needs to be generated exactly once before generating
                    // any other (player) tokens.
                    val newStreamingPot = try {
                        newGenerator.generatePoToken(sessionId)
                    } catch (t: Throwable) {
                        // Don't leak the freshly created WebView even if caller was cancelled.
                        closeClientQuietly(newGenerator)
                        throw t
                    }

                    webPoTokenGenerator = newGenerator
                    webPoTokenStreamingPot = newStreamingPot
                    webPoTokenSessionId = sessionId
                    Timber.tag(TAG).d("Streaming poToken generated (len=%d)", newStreamingPot.length)
                }

                Triple(webPoTokenGenerator!!, webPoTokenStreamingPot!!, shouldRecreate)
            }

        val playerPot = try {
            poTokenGenerator.generatePoToken(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (throwable: Throwable) {
            if (hasBeenRecreated) {
                // the poTokenGenerator has just been recreated (and possibly this is already the
                // second time we try), so there is likely nothing we can do
                throw throwable
            } else {
                // retry, this time recreating the [webPoTokenGenerator] from scratch;
                // this might happen for example if the app goes in the background and the WebView
                // content is lost
                Timber.tag(TAG).e(throwable, "Failed to obtain poToken, retrying")
                return getWebClientPoToken(videoId = videoId, sessionId = sessionId, forceRecreate = true)
            }
        }

        Timber.tag(TAG).d("poToken generated successfully (sessionLen=%d, videoLen=%d)", streamingPot.length, playerPot.length)

        return PoTokenResult(
            playerRequestPoToken = streamingPot,
            streamingDataPoToken = playerPot,
        )
    }
}
