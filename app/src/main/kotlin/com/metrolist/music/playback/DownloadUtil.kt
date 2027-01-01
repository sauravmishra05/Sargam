/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.strategy.ContentHints
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.di.DownloadCache
import com.metrolist.music.di.PlayerCache
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.utils.YTPlayerUtils
import com.metrolist.music.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadUtil
@Inject
constructor(
    @ApplicationContext context: Context,
    val database: MusicDatabase,
    val databaseProvider: DatabaseProvider,
    @DownloadCache val downloadCache: Cache,
    @PlayerCache val playerCache: Cache,
) {
    private val TAG = "DownloadUtil"
    private val connectivityManager = context.getSystemService<ConnectivityManager>()!!
    @Volatile
    private var audioQuality: AudioQuality = AudioQuality.AUTO
    private val songUrlCache = StreamUrlCache()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val dbWriteDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val sharedHttpClient: OkHttpClient = buildSharedHttpClient()

    @Volatile
    private var currentOwnerUid: String? = null

    @Volatile
    private var allowLegacyPlayerCacheFallback: Boolean = false
    private val ownedDownloadIdsLock = Any()
    private val ownedDownloadIds = mutableSetOf<String>()

    @Volatile
    private var onOwnedDownloadsChanged: ((String, Set<String>) -> Unit)? = null

    @Volatile
    private var isDownloadOwnedByOtherProfileChecker: ((String?, String) -> Boolean)? = null

    val downloads = MutableStateFlow<Map<String, Download>>(emptyMap())

    private val dataSourceFactory =
        ResolvingDataSource.Factory(
            buildOwnershipScopedPlayerCacheDataSourceFactory(
                playerCache = playerCache,
                upstreamDataSourceFactory = OkHttpDataSource.Factory(sharedHttpClient),
                ownerUidProvider = { currentOwnerUid },
                legacyFallbackProvider = { allowLegacyPlayerCacheFallback },
            ),
        ) { dataSpec ->
            val mediaId = dataSpec.key ?: throw IOException("No media id for download")
            val resolveOwnerUid = currentOwnerUid
                ?: throw InterruptedIOException("No active user session for download resolution")
            if (!isDownloadOwnedByCurrentUser(mediaId)) {
                throw InterruptedIOException("Download $mediaId is not owned by active user")
            }
            val length = if (dataSpec.length >= 0) dataSpec.length else 1

            if (isPlayerCacheCached(mediaId, dataSpec.position, length)) {
                return@Factory dataSpec
            }

            songUrlCache[mediaId]?.let { cachedStream ->
                return@Factory dataSpec
                    .withUri(cachedStream.url.toUri())
                    .withRequestHeaders(dataSpec.httpRequestHeaders + cachedStream.requestHeaders)
            }
            val cacheGeneration = songUrlCache.generation(mediaId)

            val playbackData =
                try {
                    runBlocking(Dispatchers.IO) {
                        val song = database.songEntity(mediaId)
                        YTPlayerUtils.playerResponseForPlayback(
                            mediaId,
                            audioQuality = audioQuality,
                            connectivityManager = connectivityManager,
                            contentHints = ContentHints(
                                isExplicit = song?.explicit,
                                isUploaded = song?.isUploaded,
                            ),
                        )
                    }.getOrThrow()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Download resolution interrupted").apply { initCause(e) }
                } catch (e: CancellationException) {
                    throw InterruptedIOException("Download resolution cancelled").apply { initCause(e) }
                } catch (e: IOException) {
                    throw e
                } catch (e: Exception) {
                    throw IOException("Failed to resolve download stream for $mediaId: ${e.message}", e)
                }
            val format = playbackData.format

            if (!isValidStreamUrl(playbackData.streamUrl)) {
                throw IOException("Invalid stream URL resolved for $mediaId")
            }

            val actualContentLength =
                format.contentLength?.takeIf { it > 0L }
                    ?: resolveContentLength(
                        client = sharedHttpClient,
                        streamUrl = playbackData.streamUrl,
                        headers = playbackData.streamHeaders,
                    )

            if (currentOwnerUid != resolveOwnerUid || !isDownloadOwnedByCurrentUser(mediaId)) {
                throw InterruptedIOException("Session or ownership changed during download resolution")
            }

            database.query {
                upsert(
                    FormatEntity(
                        id = mediaId,
                        itag = format.itag,
                        mimeType = extractMimeType(format.mimeType),
                        codecs = extractCodecs(format.mimeType),
                        bitrate = format.bitrate,
                        sampleRate = format.audioSampleRate,
                        contentLength = actualContentLength,
                        loudnessDb = playbackData.audioConfig?.loudnessDb,
                        perceptualLoudnessDb = playbackData.audioConfig?.perceptualLoudnessDb,
                        playbackUrl = playbackData.playbackTracking?.videostatsPlaybackUrl?.baseUrl
                    ),
                )

                // Metadata registration only — dateDownload is intentionally NOT set here.
                // It belongs solely to onDownloadChanged()'s STATE_COMPLETED branch below,
                // which only fires once the download has actually finished. Setting it here
                // (at URL-resolve time, i.e. the moment the download merely *starts*) would
                // mark the song as "cached" before a single byte is written.
                val existing = getSongByIdBlocking(mediaId)?.song
                val updatedSong = existing ?: SongEntity(
                    id = mediaId,
                    title = playbackData.videoDetails?.title ?: "Unknown",
                    duration = playbackData.videoDetails?.lengthSeconds?.toIntOrNull() ?: 0,
                    thumbnailUrl = playbackData.videoDetails?.thumbnail?.thumbnails?.lastOrNull()?.url,
                    dateDownload = null,
                    isDownloaded = false
                )

                upsert(updatedSong)
            }

            val streamUrl = appendRangeIfMissing(playbackData.streamUrl, actualContentLength)

            songUrlCache.put(
                mediaId = mediaId,
                url = streamUrl,
                requestHeaders = playbackData.streamHeaders,
                clientName = playbackData.streamClient,
                expiresInSeconds = playbackData.streamExpiresInSeconds,
                expectedGeneration = cacheGeneration,
            )
            dataSpec
                .withUri(streamUrl.toUri())
                .withRequestHeaders(dataSpec.httpRequestHeaders + playbackData.streamHeaders)
        }

    val downloadNotificationHelper =
        DownloadNotificationHelper(context, ExoDownloadService.CHANNEL_ID)

    @OptIn(DelicateCoroutinesApi::class)
    val downloadManager: DownloadManager =
        DownloadManager(
            context,
            databaseProvider,
            downloadCache,
            dataSourceFactory,
            Executor(Runnable::run)
        ).apply {
            maxParallelDownloads = 3
            addListener(
                object : DownloadManager.Listener {
                    override fun onDownloadChanged(
                        downloadManager: DownloadManager,
                        download: Download,
                        finalException: Exception?,
                    ) {
                        val downloadId = download.request.id
                        if (download.state == Download.STATE_FAILED &&
                            (finalException.isExpiredStreamError() || finalException.isRetryableOrHttpError())
                        ) {
                            songUrlCache.invalidate(downloadId)
                        }

                        val activeUid = currentOwnerUid
                        val isOwned = activeUid != null && synchronized(ownedDownloadIdsLock) {
                            downloadId in ownedDownloadIds
                        }

                        if (download.state == Download.STATE_COMPLETED && !isValidCompletedDownload(download)) {
                            Timber.tag(TAG).w(
                                "Completed download $downloadId failed integrity check " +
                                    "(bytes=${download.bytesDownloaded}, expected=${download.contentLength}); invalidating",
                            )
                            songUrlCache.invalidate(downloadId)
                            if (isOwned) {
                                downloads.update { map ->
                                    map.toMutableMap().apply {
                                        remove(downloadId)
                                    }
                                }
                            }
                            scope.launch(dbWriteDispatcher) {
                                runCatching { downloadCache.removeResource(downloadId) }
                                    .onFailure { Timber.tag(TAG).w(it, "Failed to remove corrupt cache entry for $downloadId") }
                                if (isOwned && currentOwnerUid == activeUid) {
                                    runCatching {
                                        database.updateDownloadedInfo(downloadId, false, null)
                                    }.onFailure { error ->
                                        Timber.tag(TAG).e(error, "Failed to clear corrupt download state for $downloadId")
                                    }
                                }
                            }
                            return
                        }

                        if (activeUid == null || !isOwned) {
                            return
                        }

                        downloads.update { map ->
                            map.toMutableMap().apply {
                                set(downloadId, download)
                            }
                        }

                        scope.launch(dbWriteDispatcher) {
                            if (currentOwnerUid != activeUid) return@launch
                            when (download.state) {
                                Download.STATE_COMPLETED -> {
                                    runCatching {
                                        database.updateDownloadedInfo(downloadId, true, LocalDateTime.now())
                                    }.onFailure { error ->
                                        Timber.tag(TAG).e(error, "Failed to persist completed download state for $downloadId")
                                    }
                                }
                                Download.STATE_FAILED,
                                Download.STATE_STOPPED,
                                Download.STATE_REMOVING -> {
                                    runCatching {
                                        database.updateDownloadedInfo(downloadId, false, null)
                                    }.onFailure { error ->
                                        Timber.tag(TAG).e(error, "Failed to clear download state for $downloadId")
                                    }
                                }
                                else -> {
                                }
                            }
                        }
                    }

                    override fun onDownloadRemoved(
                        downloadManager: DownloadManager,
                        download: Download,
                    ) {
                        val downloadId = download.request.id
                        songUrlCache.invalidate(downloadId)

                        val activeUid = currentOwnerUid
                        val isOwned = activeUid != null && synchronized(ownedDownloadIdsLock) {
                            downloadId in ownedDownloadIds
                        }
                        if (!isOwned) {
                            return
                        }

                        downloads.update { map ->
                            map.toMutableMap().apply {
                                remove(downloadId)
                            }
                        }
                        scope.launch(dbWriteDispatcher) {
                            if (currentOwnerUid != activeUid) return@launch
                            runCatching {
                                database.updateDownloadedInfo(downloadId, false, null)
                            }.onSuccess {
                                Timber.tag(TAG).d("Removed download $downloadId from database")
                            }.onFailure { error ->
                                Timber.tag(TAG).e(error, "Failed to update database for removed download $downloadId")
                            }
                        }
                    }
                }
            )
        }

    init {
        scope.launch {
            context.dataStore.data
                .map { it[AudioQualityKey].toEnum(AudioQuality.AUTO) }
                .distinctUntilChanged()
                .collect { audioQuality = it }
        }
    }

    fun setOwnedDownloadsPersistenceHandler(
        onChanged: (uid: String, songIds: Set<String>) -> Unit,
        isOwnedByOtherProfile: (currentUid: String?, songId: String) -> Boolean,
    ) {
        onOwnedDownloadsChanged = onChanged
        isDownloadOwnedByOtherProfileChecker = isOwnedByOtherProfile
    }

    fun getCurrentOwnerUid(): String? = currentOwnerUid

    fun isLegacyPlayerCacheFallbackEnabled(): Boolean = allowLegacyPlayerCacheFallback

    fun setLegacyPlayerCacheFallbackEnabled(enabled: Boolean) {
        allowLegacyPlayerCacheFallback = enabled && currentOwnerUid != null
    }

    fun getOwnedDownloadIds(): Set<String> = synchronized(ownedDownloadIdsLock) {
        ownedDownloadIds.toSet()
    }

    fun isDownloadOwnedByCurrentUser(songId: String): Boolean =
        currentOwnerUid != null && synchronized(ownedDownloadIdsLock) {
            songId in ownedDownloadIds
        }

    fun isDownloadOwnedByOtherProfile(songId: String): Boolean =
        isDownloadOwnedByOtherProfileChecker?.invoke(currentOwnerUid, songId) ?: false

    fun isPlayerCacheCached(
        mediaId: String,
        position: Long = 0L,
        length: Long = 1L,
    ): Boolean {
        val activeUid = currentOwnerUid ?: return false
        return isPlayerCacheCachedForSession(activeUid, mediaId, position, length)
    }

    fun isPlayerCacheCachedForSession(
        uid: String,
        mediaId: String,
        position: Long = 0L,
        length: Long = 1L,
    ): Boolean {
        val scopedKey = playerCacheKey(uid, mediaId)
        if (playerCache.isCached(scopedKey, position, length)) {
            return true
        }
        return allowLegacyPlayerCacheFallback &&
            uid == currentOwnerUid &&
            playerCache.isCached(mediaId, position, length)
    }

    fun extractOwnedPlayerCacheSongIds(keys: Collection<String>): Set<String> {
        val activeUid = currentOwnerUid ?: return emptySet()
        val prefix = playerCacheUidPrefix(activeUid)
        val result = linkedSetOf<String>()
        keys.forEach { key ->
            when {
                key.startsWith(prefix) -> result.add(key.removePrefix(prefix))
                allowLegacyPlayerCacheFallback && !key.startsWith(PLAYER_CACHE_UID_KEY_PREFIX) -> result.add(key)
            }
        }
        return result
    }

    fun removePlayerCacheForCurrentUser(mediaId: String) {
        val activeUid = currentOwnerUid ?: return
        runCatching { playerCache.removeResource(playerCacheKey(activeUid, mediaId)) }
        if (allowLegacyPlayerCacheFallback) {
            runCatching { playerCache.removeResource(mediaId) }
        }
    }

    fun clearPlayerCacheForCurrentUser() {
        val activeUid = currentOwnerUid ?: return
        val prefix = playerCacheUidPrefix(activeUid)
        val keysSnapshot = runCatching { playerCache.keys.toList() }.getOrDefault(emptyList())
        keysSnapshot.forEach { key ->
            val owned = key.startsWith(prefix) ||
                (allowLegacyPlayerCacheFallback && !key.startsWith(PLAYER_CACHE_UID_KEY_PREFIX))
            if (owned) {
                runCatching { playerCache.removeResource(key) }
            }
        }
    }

    fun setActiveUserSession(
        uid: String?,
        initialOwnedIds: Set<String>,
        allowLegacyPlayerCacheFallback: Boolean = false,
    ) {
        if (uid == null) {
            currentOwnerUid = null
            this.allowLegacyPlayerCacheFallback = false
            synchronized(ownedDownloadIdsLock) {
                ownedDownloadIds.clear()
            }
            downloads.value = emptyMap()
            runCatching { downloadManager.pauseDownloads() }
            return
        }

        currentOwnerUid = uid
        this.allowLegacyPlayerCacheFallback = allowLegacyPlayerCacheFallback
        val snapshot = synchronized(ownedDownloadIdsLock) {
            ownedDownloadIds.clear()
            ownedDownloadIds.addAll(initialOwnedIds)
            ownedDownloadIds.toSet()
        }

        val filtered = mutableMapOf<String, Download>()
        val completedToSync = mutableListOf<String>()
        runCatching {
            downloadManager.downloadIndex.getDownloads().use { cursor ->
                while (cursor.moveToNext()) {
                    val download = cursor.download
                    if (download.request.id in snapshot) {
                        filtered[download.request.id] = download
                        if (download.state == Download.STATE_COMPLETED && isValidCompletedDownload(download)) {
                            completedToSync += download.request.id
                        }
                    }
                }
            }
        }.onFailure { error ->
            Timber.tag(TAG).e(error, "Failed to load isolated downloads from DownloadIndex")
        }
        downloads.value = filtered
        if (completedToSync.isNotEmpty()) {
            scope.launch(dbWriteDispatcher) {
                val now = LocalDateTime.now()
                completedToSync.forEach { songId ->
                    if (currentOwnerUid != uid) return@forEach
                    runCatching {
                        val existing = database.songEntity(songId)
                        if (existing != null && !existing.isDownloaded) {
                            database.updateDownloadedInfo(songId, true, existing.dateDownload ?: now)
                        }
                    }
                }
            }
        }
        runCatching { downloadManager.resumeDownloads() }
    }

    fun claimDownloadOwnership(songId: String) {
        val activeUid = currentOwnerUid ?: return
        val updatedIds = synchronized(ownedDownloadIdsLock) {
            ownedDownloadIds.add(songId)
            ownedDownloadIds.toSet()
        }
        onOwnedDownloadsChanged?.invoke(activeUid, updatedIds)

        runCatching {
            downloadManager.downloadIndex.getDownload(songId)
        }.getOrNull()?.let { existing ->
            if (existing.state == Download.STATE_COMPLETED && isValidCompletedDownload(existing)) {
                downloads.update { it + (songId to existing) }
                scope.launch(dbWriteDispatcher) {
                    if (currentOwnerUid != activeUid) return@launch
                    runCatching {
                        database.updateDownloadedInfo(songId, true, LocalDateTime.now())
                    }
                }
            }
        }
    }

    fun claimExistingCompletedDownloads(candidateIds: Set<String>): Set<String> {
        val activeUid = currentOwnerUid ?: return emptySet()
        if (candidateIds.isEmpty()) return getOwnedDownloadIds()

        val newlyClaimed = mutableMapOf<String, Download>()
        runCatching {
            candidateIds.forEach { songId ->
                val download = downloadManager.downloadIndex.getDownload(songId)
                if (download != null && download.state == Download.STATE_COMPLETED && isValidCompletedDownload(download)) {
                    newlyClaimed[songId] = download
                }
            }
        }
        if (newlyClaimed.isEmpty()) return getOwnedDownloadIds()

        val updatedIds = synchronized(ownedDownloadIdsLock) {
            ownedDownloadIds.addAll(newlyClaimed.keys)
            ownedDownloadIds.toSet()
        }
        downloads.update { it + newlyClaimed }
        onOwnedDownloadsChanged?.invoke(activeUid, updatedIds)
        scope.launch(dbWriteDispatcher) {
            val now = LocalDateTime.now()
            newlyClaimed.keys.forEach { songId ->
                if (currentOwnerUid != activeUid) return@forEach
                runCatching { database.updateDownloadedInfo(songId, true, now) }
            }
        }
        return updatedIds
    }

    /**
     * Releases download ownership for the currently signed-in user.
     * Returns `true` if no other local user profile owns [songId] and the underlying
     * Media3 download/cache entry may be removed cleanly.
     */
    fun releaseDownloadOwnership(songId: String): Boolean {
        val activeUid = currentOwnerUid
        val updatedIds = synchronized(ownedDownloadIdsLock) {
            ownedDownloadIds.remove(songId)
            ownedDownloadIds.toSet()
        }
        if (activeUid != null) {
            onOwnedDownloadsChanged?.invoke(activeUid, updatedIds)
        }
        downloads.update { map ->
            map.toMutableMap().apply { remove(songId) }
        }
        scope.launch(dbWriteDispatcher) {
            if (currentOwnerUid != activeUid) return@launch
            runCatching { database.updateDownloadedInfo(songId, false, null) }
        }
        return !(isDownloadOwnedByOtherProfileChecker?.invoke(activeUid, songId) ?: false)
    }

    fun clearCurrentUserDownloads() {
        val activeUid = currentOwnerUid
        val previouslyOwned = synchronized(ownedDownloadIdsLock) {
            ownedDownloadIds.toSet().also { ownedDownloadIds.clear() }
        }
        downloads.value = emptyMap()
        if (activeUid != null) {
            onOwnedDownloadsChanged?.invoke(activeUid, emptySet())
        }
        previouslyOwned.forEach { songId ->
            val canDeleteMedia = !(isDownloadOwnedByOtherProfileChecker?.invoke(activeUid, songId) ?: false)
            if (canDeleteMedia) {
                runCatching { downloadManager.removeDownload(songId) }
                runCatching { downloadCache.removeResource(songId) }
            }
            scope.launch(dbWriteDispatcher) {
                if (currentOwnerUid != activeUid) return@launch
                runCatching { database.updateDownloadedInfo(songId, false, null) }
            }
        }
    }

    fun createPlaybackCacheDataSourceFactory(
        upstreamDataSourceFactory: DataSource.Factory,
        cacheFlags: Int = 0,
    ): DataSource.Factory =
        buildOwnershipScopedCombinedCacheDataSourceFactory(
            downloadCache = downloadCache,
            playerCache = playerCache,
            upstreamDataSourceFactory = upstreamDataSourceFactory,
            ownerUidProvider = { currentOwnerUid },
            downloadOwnedChecker = ::isDownloadOwnedByCurrentUser,
            legacyFallbackProvider = { allowLegacyPlayerCacheFallback },
            cacheFlags = cacheFlags,
        )

    fun getDownload(songId: String): Flow<Download?> = downloads.map { it[songId] }

    fun release() {
        scope.cancel()
    }

    private fun Throwable?.isExpiredStreamError(): Boolean {
        var current = this
        while (current != null) {
            if (current is HttpDataSource.InvalidResponseCodeException &&
                (current.responseCode == 403 || current.responseCode == 410)
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun Throwable?.isRetryableOrHttpError(): Boolean {
        var current = this
        while (current != null) {
            if (current is HttpDataSource.HttpDataSourceException || current is IOException) {
                return true
            }
            current = current.cause
        }
        return false
    }
}

private class RetryableHttpProbeException(
    code: Int,
) : IOException("Retryable HTTP $code while probing stream length")

private class NonRetryableHttpProbeException(
    code: Int,
    message: String = "HTTP $code while probing stream length",
) : IOException(message)

private fun countPriorResponses(response: Response): Int {
    var count = 1
    var prior = response.priorResponse
    while (prior != null) {
        count++
        prior = prior.priorResponse
    }
    return count
}

internal fun buildSharedHttpClient(
    proxyProvider: () -> Proxy? = { YouTube.proxy },
    proxyAuthProvider: () -> String? = { YouTube.proxyAuth },
): OkHttpClient =
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .proxySelector(
            object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> {
                    val configuredProxy = proxyProvider()
                    if (configuredProxy != null) {
                        return listOf(configuredProxy)
                    }
                    return runCatching {
                        getDefault()?.select(uri)
                    }.getOrNull()?.takeIf { it.isNotEmpty() } ?: listOf(Proxy.NO_PROXY)
                }

                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
                    runCatching { getDefault()?.connectFailed(uri, sa, ioe) }
                }
            },
        )
        .proxyAuthenticator { _, response ->
            val auth = proxyAuthProvider()?.takeIf { it.isNotBlank() } ?: return@proxyAuthenticator null
            if (response.request.header("Proxy-Authorization") != null || countPriorResponses(response) >= 2) {
                return@proxyAuthenticator null
            }
            response.request.newBuilder()
                .header("Proxy-Authorization", auth)
                .build()
        }
        .build()

internal fun isValidStreamUrl(url: String?): Boolean {
    val trimmed = url?.trim()
    if (trimmed.isNullOrEmpty()) return false
    val parsed = trimmed.toHttpUrlOrNull() ?: return false
    return parsed.host.isNotBlank()
}

internal fun extractMimeType(rawMimeType: String): String =
    rawMimeType.substringBefore(";").trim().ifBlank { rawMimeType.trim() }

internal fun extractCodecs(rawMimeType: String): String {
    val afterCodecs = rawMimeType.substringAfter("codecs=", "")
    if (afterCodecs.isEmpty()) return ""
    return afterCodecs.substringBefore(";").trim().trim('"', '\'')
}

internal fun appendRangeIfMissing(streamUrl: String, contentLength: Long): String {
    if (contentLength <= 0L) return streamUrl
    val parsed = streamUrl.toHttpUrlOrNull() ?: return streamUrl
    if (parsed.queryParameter("range") != null) return streamUrl
    return parsed.newBuilder()
        .addQueryParameter("range", "0-$contentLength")
        .build()
        .toString()
}

internal fun parseContentRangeTotalLength(contentRangeHeader: String?): Long? {
    val header = contentRangeHeader?.trim().orEmpty()
    if (!header.startsWith("bytes", ignoreCase = true) || "/" !in header) return null
    val totalPart = header.substringAfterLast("/").trim()
    if (totalPart == "*") return null
    return totalPart.toLongOrNull()?.takeIf { it > 0L }
}

internal fun resolveContentLength(
    client: OkHttpClient,
    streamUrl: String,
    headers: Map<String, String> = emptyMap(),
    maxAttempts: Int = 3,
): Long {
    if (!isValidStreamUrl(streamUrl)) {
        throw IOException("Invalid stream URL")
    }

    var lastError: IOException? = null
    val totalAttempts = maxAttempts.coerceAtLeast(1)

    for (attempt in 1..totalAttempts) {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Content length probe interrupted")
        }

        try {
            val headRequest =
                Request.Builder()
                    .url(streamUrl)
                    .head()
                    .apply {
                        headers.forEach { (name, value) -> header(name, value) }
                    }
                    .build()

            client.newCall(headRequest).execute().use { response ->
                when {
                    response.isSuccessful -> {
                        val contentLength = response.header("Content-Length")?.trim()?.toLongOrNull()
                        if (contentLength != null && contentLength > 0L) {
                            return contentLength
                        }
                    }
                    response.code == 403 || response.code == 405 || response.code == 501 -> {
                        // Fall through to byte-range GET probe
                    }
                    response.code == 429 || response.code >= 500 -> {
                        throw RetryableHttpProbeException(response.code)
                    }
                    else -> {
                        throw NonRetryableHttpProbeException(response.code)
                    }
                }
            }

            val rangeRequest =
                Request.Builder()
                    .url(streamUrl)
                    .get()
                    .header("Range", "bytes=0-0")
                    .apply {
                        headers.forEach { (name, value) ->
                            if (!name.equals("Range", ignoreCase = true)) {
                                header(name, value)
                            }
                        }
                    }
                    .build()

            client.newCall(rangeRequest).execute().use { response ->
                when {
                    response.code == 206 -> {
                        val totalLength = parseContentRangeTotalLength(response.header("Content-Range"))
                        if (totalLength != null && totalLength > 0L) {
                            return totalLength
                        }
                        throw NonRetryableHttpProbeException(
                            code = response.code,
                            message = "Missing or invalid Content-Range header on 206 probe",
                        )
                    }
                    response.isSuccessful -> {
                        val contentLength = response.header("Content-Length")?.trim()?.toLongOrNull()
                        if (contentLength != null && contentLength > 0L) {
                            return contentLength
                        }
                        throw NonRetryableHttpProbeException(
                            code = response.code,
                            message = "Missing or invalid Content-Length header on GET probe",
                        )
                    }
                    response.code == 429 || response.code >= 500 -> {
                        throw RetryableHttpProbeException(response.code)
                    }
                    else -> {
                        throw NonRetryableHttpProbeException(response.code)
                    }
                }
            }
        } catch (e: NonRetryableHttpProbeException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            lastError = e
            if (attempt < totalAttempts) {
                try {
                    Thread.sleep(150L * attempt)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Content length probe interrupted").apply { initCause(ie) }
                }
            }
        }
    }

    throw lastError ?: IOException("Unable to resolve valid stream content length")
}

internal fun isValidCompletedDownload(download: Download): Boolean {
    if (download.state != Download.STATE_COMPLETED) return false
    if (download.bytesDownloaded <= 0L) return false
    val expectedLength = download.contentLength
    if (expectedLength != C.LENGTH_UNSET.toLong() && expectedLength > 0L && download.bytesDownloaded < expectedLength) {
        return false
    }
    return true
}

internal const val PLAYER_CACHE_UID_KEY_PREFIX = "pc_"

internal fun playerCacheUidPrefix(uid: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
    return "$PLAYER_CACHE_UID_KEY_PREFIX$hex:"
}

internal fun playerCacheKey(uid: String, mediaId: String): String =
    playerCacheUidPrefix(uid) + mediaId

internal fun buildOwnershipScopedPlayerCacheDataSourceFactory(
    playerCache: Cache,
    upstreamDataSourceFactory: DataSource.Factory,
    ownerUidProvider: () -> String?,
    legacyFallbackProvider: () -> Boolean,
    cacheFlags: Int = 0,
): DataSource.Factory {
    val scopedCacheFactory =
        CacheDataSource.Factory()
            .setCache(playerCache)
            .setCacheKeyFactory(
                CacheKeyFactory { dataSpec ->
                    val rawKey = dataSpec.key
                    val activeUid = ownerUidProvider()
                    if (rawKey == null || activeUid == null) {
                        CacheKeyFactory.DEFAULT.buildCacheKey(dataSpec)
                    } else {
                        val scopedKey = playerCacheKey(activeUid, rawKey)
                        val useLegacy =
                            legacyFallbackProvider() &&
                                runCatching {
                                    playerCache.getCachedSpans(scopedKey).isEmpty() &&
                                        playerCache.getCachedSpans(rawKey).isNotEmpty()
                                }.getOrDefault(false)
                        if (useLegacy) rawKey else scopedKey
                    }
                },
            )
            .setUpstreamDataSourceFactory(upstreamDataSourceFactory)
            .setFlags(cacheFlags)

    return DataSource.Factory {
        val cachedDataSource = scopedCacheFactory.createDataSource()
        val uncachedDataSource = upstreamDataSourceFactory.createDataSource()

        object : DataSource {
            private var activeDataSource: DataSource? = null

            override fun addTransferListener(transferListener: TransferListener) {
                cachedDataSource.addTransferListener(transferListener)
                uncachedDataSource.addTransferListener(transferListener)
            }

            override fun open(dataSpec: DataSpec): Long {
                val target = if (ownerUidProvider() != null) cachedDataSource else uncachedDataSource
                activeDataSource = target
                return target.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                (activeDataSource ?: uncachedDataSource).read(buffer, offset, length)

            override fun getUri(): Uri? = activeDataSource?.uri

            override fun getResponseHeaders(): Map<String, List<String>> =
                activeDataSource?.responseHeaders ?: emptyMap()

            override fun close() {
                try {
                    activeDataSource?.close()
                } finally {
                    activeDataSource = null
                }
            }
        }
    }
}

internal fun buildOwnershipScopedCombinedCacheDataSourceFactory(
    downloadCache: Cache,
    playerCache: Cache,
    upstreamDataSourceFactory: DataSource.Factory,
    ownerUidProvider: () -> String?,
    downloadOwnedChecker: (String) -> Boolean,
    legacyFallbackProvider: () -> Boolean,
    cacheFlags: Int = 0,
): DataSource.Factory {
    val playerCacheFactory =
        buildOwnershipScopedPlayerCacheDataSourceFactory(
            playerCache = playerCache,
            upstreamDataSourceFactory = upstreamDataSourceFactory,
            ownerUidProvider = ownerUidProvider,
            legacyFallbackProvider = legacyFallbackProvider,
            cacheFlags = cacheFlags,
        )

    val downloadCacheFactory =
        CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(playerCacheFactory)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(cacheFlags)

    return DataSource.Factory {
        val ownedDownloadDataSource = downloadCacheFactory.createDataSource()
        val playerOnlyDataSource = playerCacheFactory.createDataSource()

        object : DataSource {
            private var activeDataSource: DataSource? = null

            override fun addTransferListener(transferListener: TransferListener) {
                ownedDownloadDataSource.addTransferListener(transferListener)
                playerOnlyDataSource.addTransferListener(transferListener)
            }

            override fun open(dataSpec: DataSpec): Long {
                val mediaId = dataSpec.key
                val isOwnedDownload =
                    mediaId != null && ownerUidProvider() != null && downloadOwnedChecker(mediaId)
                val target = if (isOwnedDownload) ownedDownloadDataSource else playerOnlyDataSource
                activeDataSource = target
                return target.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                (activeDataSource ?: playerOnlyDataSource).read(buffer, offset, length)

            override fun getUri(): Uri? = activeDataSource?.uri

            override fun getResponseHeaders(): Map<String, List<String>> =
                activeDataSource?.responseHeaders ?: emptyMap()

            override fun close() {
                try {
                    activeDataSource?.close()
                } finally {
                    activeDataSource = null
                }
            }
        }
    }
}
