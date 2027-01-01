/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import android.content.Context
import android.util.LruCache
import com.metrolist.music.constants.LyricsProviderOrderKey
import com.metrolist.music.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject

private const val MAX_LYRICS_FETCH_MS = 25000L
private const val PER_PROVIDER_TIMEOUT_MS = 8000L
private const val PROVIDER_NONE = ""

internal suspend fun fetchFirstAvailableLyrics(
    enabledProviders: List<LyricsProvider>,
    fetchFromProvider: suspend (LyricsProvider) -> Result<String>,
    perProviderTimeoutMs: Long = PER_PROVIDER_TIMEOUT_MS,
    maxFetchMs: Long = MAX_LYRICS_FETCH_MS,
): LyricsWithProvider {
    val result = withTimeoutOrNull(maxFetchMs) {
        for (provider in enabledProviders) {
            Timber.tag("LyricsHelper").d("Trying provider: ${provider.name}")
            val providerResult = try {
                withTimeoutOrNull(perProviderTimeoutMs) {
                    fetchFromProvider(provider)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag("LyricsHelper").w("${provider.name} threw: ${e.message}")
                null
            }

            val rawLyrics = providerResult?.getOrNull()?.takeIf { it.isNotBlank() }
            if (providerResult != null && providerResult.isSuccess && rawLyrics != null) {
                val filtered = LyricsUtils.filterLyricsCreditLines(rawLyrics)
                if (filtered.isNotBlank()) {
                    Timber.tag("LyricsHelper").i("Got lyrics from ${provider.name}")
                    return@withTimeoutOrNull LyricsWithProvider(filtered, provider.name)
                }
                Timber.tag("LyricsHelper").w("${provider.name} returned blank lyrics after filtering")
            } else {
                val errorMsg =
                    when {
                        providerResult == null -> "timeout or exception"
                        providerResult.isSuccess -> "blank lyrics"
                        else -> providerResult.exceptionOrNull()?.message ?: "unknown error"
                    }
                Timber.tag("LyricsHelper").w("${provider.name} failed: $errorMsg")
            }
        }

        Timber.tag("LyricsHelper").w("No lyrics found after checking all providers")
        LyricsWithProvider(LYRICS_NOT_FOUND, PROVIDER_NONE)
    }

    return result ?: LyricsWithProvider(LYRICS_NOT_FOUND, PROVIDER_NONE)
}

internal suspend fun fetchAllLyricsStructured(
    enabledProviders: List<LyricsProvider>,
    fetchFromProvider: suspend (LyricsProvider, (String) -> Unit) -> Unit,
    callback: (LyricsResult) -> Unit,
    onError: (Exception) -> Unit = ::reportException,
    onJobStarted: (Job) -> Unit = {},
    onJobFinished: (Job) -> Unit = {},
): List<LyricsResult>? =
    supervisorScope {
        val allResult = mutableListOf<LyricsResult>()
        val callbackMutex = Any()

        val requestJob = launch {
            val otherProviders = enabledProviders.filter { it.name != "LyricsPlus" }
            val lyricsPlusProvider = enabledProviders.find { it.name == "LyricsPlus" }

            val otherJobs = otherProviders.map { provider ->
                launch {
                    try {
                        fetchFromProvider(provider) { lyrics ->
                            if (!isActive) return@fetchFromProvider
                            val filteredLyrics = LyricsUtils.filterLyricsCreditLines(lyrics)
                            if (filteredLyrics.isBlank()) return@fetchFromProvider
                            val result = LyricsResult(provider.name, filteredLyrics)
                            synchronized(callbackMutex) {
                                if (!isActive) return@fetchFromProvider
                                allResult += result
                                callback(result)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onError(e)
                    }
                }
            }
            otherJobs.forEach { it.join() }

            currentCoroutineContext().ensureActive()

            val otherLyricsCount = synchronized(callbackMutex) {
                allResult.count { it.providerName != "LyricsPlus" }
            }
            if (lyricsPlusProvider != null && otherLyricsCount <= 2) {
                try {
                    fetchFromProvider(lyricsPlusProvider) { lyrics ->
                        if (!isActive) return@fetchFromProvider
                        val filteredLyrics = LyricsUtils.filterLyricsCreditLines(lyrics)
                        if (filteredLyrics.isBlank()) return@fetchFromProvider
                        val result = LyricsResult(lyricsPlusProvider.name, filteredLyrics)
                        synchronized(callbackMutex) {
                            if (!isActive) return@fetchFromProvider
                            allResult += result
                            callback(result)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onError(e)
                }
            }
        }

        onJobStarted(requestJob)
        try {
            requestJob.join()
        } finally {
            onJobFinished(requestJob)
        }

        if (requestJob.isCancelled) null else synchronized(callbackMutex) { allResult.toList() }
    }

class LyricsHelper
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val networkConnectivity: NetworkConnectivityObserver,
) {
    val preferred =
        context.dataStore.data
            .map { preferences ->
                resolveLyricsProviders(preferences)
            }.distinctUntilChanged()

    private val cache = LruCache<String, List<LyricsResult>>(MAX_CACHE_SIZE)
    @Volatile
    private var currentLyricsJob: Job? = null

    suspend fun getLyrics(mediaMetadata: MediaMetadata): LyricsWithProvider {
        currentLyricsJob?.cancel()

        val cached = cache.get(mediaMetadata.id)?.firstOrNull()
        if (cached != null) {
            return LyricsWithProvider(cached.lyrics, cached.providerName)
        }

        val preferences = withContext(Dispatchers.IO) {
            context.dataStore.data.first()
        }
        val orderedProviders = resolveLyricsProviders(preferences)

        val isNetworkAvailable = try {
            networkConnectivity.isCurrentlyConnected()
        } catch (e: Exception) {
            true
        }

        if (!isNetworkAvailable) {
            return LyricsWithProvider(LYRICS_NOT_FOUND, PROVIDER_NONE)
        }

        val cleanedTitle = LyricsUtils.cleanTitleForSearch(mediaMetadata.title)
        val enabledProviders = orderedProviders.filter { it.isEnabled(preferences) }
        val artists = mediaMetadata.artists.joinToString { it.name }

        Timber.tag("LyricsHelper").d("Starting sequential fetch for: $cleanedTitle by $artists")
        Timber.tag("LyricsHelper").d("Enabled providers in order: ${enabledProviders.joinToString { it.name }}")

        return fetchFirstAvailableLyrics(
            enabledProviders = enabledProviders,
            fetchFromProvider = { provider ->
                provider.getLyrics(
                    context,
                    mediaMetadata.id,
                    cleanedTitle,
                    artists,
                    mediaMetadata.duration,
                    mediaMetadata.album?.title,
                )
            },
        )
    }

    suspend fun getAllLyrics(
        mediaId: String,
        songTitle: String,
        songArtists: String,
        duration: Int,
        album: String? = null,
        callback: (LyricsResult) -> Unit,
    ) {
        currentLyricsJob?.cancel()

        val cacheKey = "$songArtists-$songTitle".replace(" ", "")
        cache.get(cacheKey)?.let { results ->
            results.forEach { callback(it) }
            return
        }

        val isNetworkAvailable = try {
            networkConnectivity.isCurrentlyConnected()
        } catch (e: Exception) {
            true
        }

        if (!isNetworkAvailable) return

        val results = withContext(Dispatchers.IO) {
            val cleanedTitle = LyricsUtils.cleanTitleForSearch(songTitle)
            val preferences = context.dataStore.data.first()
            val allProviders = resolveLyricsProviders(preferences)
            val enabledProviders = allProviders.filter { it.isEnabled(preferences) }

            fetchAllLyricsStructured(
                enabledProviders = enabledProviders,
                fetchFromProvider = { provider, onLyrics ->
                    provider.getAllLyrics(context, mediaId, cleanedTitle, songArtists, duration, album, onLyrics)
                },
                callback = callback,
                onJobStarted = { currentLyricsJob = it },
                onJobFinished = { finished ->
                    if (currentLyricsJob === finished) {
                        currentLyricsJob = null
                    }
                },
            )
        }

        if (results != null) {
            cache.put(cacheKey, results)
        }
    }

    private fun resolveLyricsProviders(preferences: androidx.datastore.preferences.core.Preferences): List<LyricsProvider> {
        val providerOrder = preferences[LyricsProviderOrderKey].orEmpty()
        if (providerOrder.isNotBlank()) {
            return LyricsProviderRegistry.getOrderedProviders(providerOrder)
        }

        return LyricsProviderRegistry.getDefaultProviderOrder()
            .mapNotNull { LyricsProviderRegistry.getProviderByName(it) }
    }

    companion object {
        private const val MAX_CACHE_SIZE = 3
    }
}

data class LyricsResult(
    val providerName: String,
    val lyrics: String,
)

data class LyricsWithProvider(
    val lyrics: String,
    val provider: String,
)
