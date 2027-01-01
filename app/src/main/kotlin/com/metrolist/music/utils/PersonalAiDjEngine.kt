/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.api.AiDjTrackPromptItem
import com.metrolist.music.api.OpenRouterErrorType
import com.metrolist.music.api.OpenRouterException
import com.metrolist.music.api.OpenRouterService
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongWithStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDateTime

interface AiDjDatabaseSource {
    fun songsByNameAsc(): Flow<List<Song>>
    fun likedSongsByNameAsc(): Flow<List<Song>>
    fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int = 50,
        offset: Int = 0,
        toTimeStamp: LocalDateTime? = null,
    ): Flow<List<SongWithStats>>
}

data class AiDjTrackRecommendation(
    val song: Song,
    val selectionReason: String,
    val isAiPowered: Boolean,
)

enum class AiDjIssueType {
    NONE,
    EMPTY_LIBRARY,
    ALL_DISLIKED,
    OFFLINE,
    TIMEOUT,
    RATE_LIMITED,
    AUTH_ERROR,
    NETWORK_ERROR,
    INVALID_AI_RESPONSE,
}

data class AiDjBatchResult(
    val recommendations: List<AiDjTrackRecommendation>,
    val issueType: AiDjIssueType = AiDjIssueType.NONE,
    val issueDetail: String? = null,
    val usedAi: Boolean = false,
)

class PersonalAiDjEngine(
    private val dataSource: AiDjDatabaseSource,
) {
    constructor(database: DatabaseDao) : this(
        object : AiDjDatabaseSource {
            override fun songsByNameAsc(): Flow<List<Song>> = database.songsByNameAsc()
            override fun likedSongsByNameAsc(): Flow<List<Song>> = database.likedSongsByNameAsc()
            override fun mostPlayedSongsStats(
                fromTimeStamp: LocalDateTime,
                limit: Int,
                offset: Int,
                toTimeStamp: LocalDateTime?,
            ): Flow<List<SongWithStats>> = database.mostPlayedSongsStats(fromTimeStamp, limit, offset, toTimeStamp)
        },
    )

    private val sessionLock = Any()
    private val sessionSeenSongIds = mutableSetOf<String>()
    private val sessionDislikedSongIds = mutableSetOf<String>()
    private val sessionCommentaryCache = mutableMapOf<String, String>()

    @Volatile
    private var rateLimitedUntilMs: Long = 0L

    @Volatile
    private var authFailedKeyHash: Int? = null

    internal var timeProvider: () -> Long = { System.currentTimeMillis() }

    internal var aiCommentaryFetcher: suspend (
        tracks: List<AiDjTrackPromptItem>,
        apiKey: String,
        baseUrl: String,
        model: String,
    ) -> Result<Map<String, String>> = { tracks, apiKey, baseUrl, model ->
        OpenRouterService.generateAiDjCommentaries(
            tracks = tracks,
            apiKey = apiKey,
            baseUrl = baseUrl,
            model = model,
        )
    }

    /**
     * Generates a batch of personalized tracks for the AI DJ session.
     * Weighs user affinity (liked +5, most played +up to 5), excludes disliked tracks,
     * avoids duplicate recommendations, and attaches DJ insight reasons via a single bounded
     * batch LLM request when configured and online.
     */
    suspend fun generateDjSessionBatch(
        batchSize: Int = 10,
        openRouterApiKey: String? = null,
        openRouterBaseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
        openRouterModel: String = "google/gemini-2.5-flash-lite",
    ): List<AiDjTrackRecommendation> =
        generateDjSessionResult(
            batchSize = batchSize,
            openRouterApiKey = openRouterApiKey,
            openRouterBaseUrl = openRouterBaseUrl,
            openRouterModel = openRouterModel,
        ).recommendations

    suspend fun generateDjSessionResult(
        batchSize: Int = 10,
        openRouterApiKey: String? = null,
        openRouterBaseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
        openRouterModel: String = "google/gemini-2.5-flash-lite",
        excludeSongIds: Set<String> = emptySet(),
        isNetworkConnected: Boolean = true,
        forceAiRetry: Boolean = false,
    ): AiDjBatchResult {
        if (batchSize <= 0) {
            return AiDjBatchResult(recommendations = emptyList())
        }

        val effectiveBatchSize = batchSize.coerceAtMost(MAX_BATCH_SIZE)
        val allLocalSongs = dataSource.songsByNameAsc().first().distinctBy { it.id }
        if (allLocalSongs.isEmpty()) {
            return AiDjBatchResult(
                recommendations = emptyList(),
                issueType = AiDjIssueType.EMPTY_LIBRARY,
            )
        }

        val likedSongIds = dataSource.likedSongsByNameAsc().first().mapTo(hashSetOf()) { it.id }
        val oneWeekAgo = LocalDateTime.now().minusDays(7)
        val mostPlayedStats = dataSource.mostPlayedSongsStats(fromTimeStamp = oneWeekAgo, limit = 50).first()
        val mostPlayedMap = mostPlayedStats.associate { it.id to it.songCountListened }

        val pool =
            synchronized(sessionLock) {
                val eligibleAll =
                    allLocalSongs.filter { song ->
                        song.id !in sessionDislikedSongIds && song.id !in excludeSongIds
                    }
                if (eligibleAll.isEmpty()) {
                    emptyList()
                } else {
                    val unseen = eligibleAll.filter { it.id !in sessionSeenSongIds }
                    if (unseen.isEmpty()) {
                        sessionSeenSongIds.clear()
                        eligibleAll
                    } else {
                        unseen
                    }
                }
            }

        if (pool.isEmpty()) {
            val allDisliked =
                synchronized(sessionLock) {
                    allLocalSongs.all { it.id in sessionDislikedSongIds }
                }
            return AiDjBatchResult(
                recommendations = emptyList(),
                issueType = if (allDisliked) AiDjIssueType.ALL_DISLIKED else AiDjIssueType.NONE,
            )
        }

        // Score each candidate based on user affinity
        val scoredSongs =
            pool.map { song ->
                var score = 1.0
                if (song.id in likedSongIds) score += 5.0
                val playCount = mostPlayedMap[song.id] ?: 0
                score += (playCount * 0.5).coerceAtMost(5.0)

                // Randomize score slightly for music discovery variety
                val scoreWithJitter = score * (0.8 + Math.random() * 0.4)
                song to scoreWithJitter
            }.sortedByDescending { it.second }

        val selected = scoredSongs.take(effectiveBatchSize).map { it.first }
        val selectedIds = selected.mapTo(hashSetOf()) { it.id }

        val trimmedKey = openRouterApiKey?.trim().orEmpty()
        var issueType = AiDjIssueType.NONE
        var issueDetail: String? = null
        val aiCommentaries = linkedMapOf<String, String>()

        if (trimmedKey.isNotEmpty()) {
            val cachePrefix = "${openRouterBaseUrl.trim()}|${openRouterModel.trim()}|"
            val uncachedTracks = mutableListOf<Song>()

            synchronized(sessionLock) {
                if (forceAiRetry) {
                    rateLimitedUntilMs = 0L
                    authFailedKeyHash = null
                }
                for (song in selected) {
                    val cached = if (forceAiRetry) null else sessionCommentaryCache[cachePrefix + song.id]
                    if (!cached.isNullOrBlank()) {
                        aiCommentaries[song.id] = cached
                    } else {
                        uncachedTracks.add(song)
                    }
                }
            }

            if (uncachedTracks.isNotEmpty()) {
                val now = timeProvider()
                when {
                    !isNetworkConnected -> {
                        issueType = AiDjIssueType.OFFLINE
                    }
                    !forceAiRetry && authFailedKeyHash == trimmedKey.hashCode() -> {
                        issueType = AiDjIssueType.AUTH_ERROR
                    }
                    !forceAiRetry && now < rateLimitedUntilMs -> {
                        issueType = AiDjIssueType.RATE_LIMITED
                    }
                    else -> {
                        val promptItems =
                            uncachedTracks.map { song ->
                                AiDjTrackPromptItem(
                                    id = song.id,
                                    title = song.title,
                                    artist = song.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" },
                                )
                            }

                        try {
                            val result =
                                aiCommentaryFetcher(
                                    promptItems,
                                    trimmedKey,
                                    openRouterBaseUrl,
                                    openRouterModel,
                                )

                            result.fold(
                                onSuccess = { fetched ->
                                    val validEntries =
                                        fetched.filterKeys { it in selectedIds }
                                    if (validEntries.isEmpty() && aiCommentaries.isEmpty()) {
                                        issueType = AiDjIssueType.INVALID_AI_RESPONSE
                                    } else {
                                        synchronized(sessionLock) {
                                            validEntries.forEach { (id, reason) ->
                                                if (reason.isNotBlank()) {
                                                    aiCommentaries[id] = reason
                                                    sessionCommentaryCache[cachePrefix + id] = reason
                                                }
                                            }
                                        }
                                    }
                                },
                                onFailure = { error ->
                                    if (error is CancellationException) throw error
                                    val mapped = mapAiFailure(error, trimmedKey.hashCode())
                                    issueType = mapped.first
                                    issueDetail = mapped.second
                                },
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            val mapped = mapAiFailure(e, trimmedKey.hashCode())
                            issueType = mapped.first
                            issueDetail = mapped.second
                        }
                    }
                }
            }
        }

        // Commit seen IDs only once generation succeeds cleanly without cancellation
        synchronized(sessionLock) {
            selected.forEach { sessionSeenSongIds.add(it.id) }
        }

        val recommendations =
            selected.map { song ->
                val localReason =
                    generateLocalSelectionReason(
                        song = song,
                        isLiked = song.id in likedSongIds,
                        playCount = mostPlayedMap[song.id] ?: 0,
                    )
                val aiReason = aiCommentaries[song.id]
                if (!aiReason.isNullOrBlank()) {
                    AiDjTrackRecommendation(
                        song = song,
                        selectionReason = "✨ AI DJ Choice: $aiReason",
                        isAiPowered = true,
                    )
                } else {
                    AiDjTrackRecommendation(
                        song = song,
                        selectionReason = "Smart Local DJ: $localReason",
                        isAiPowered = false,
                    )
                }
            }

        return AiDjBatchResult(
            recommendations = recommendations,
            issueType = issueType,
            issueDetail = issueDetail,
            usedAi = recommendations.any { it.isAiPowered },
        )
    }

    fun markDisliked(songId: String) {
        synchronized(sessionLock) {
            sessionDislikedSongIds.add(songId)
            sessionSeenSongIds.add(songId)
        }
    }

    fun resetSession() {
        synchronized(sessionLock) {
            sessionSeenSongIds.clear()
            sessionDislikedSongIds.clear()
            sessionCommentaryCache.clear()
            rateLimitedUntilMs = 0L
            authFailedKeyHash = null
        }
    }

    private fun mapAiFailure(
        error: Throwable,
        keyHash: Int,
    ): Pair<AiDjIssueType, String?> {
        if (error is OpenRouterException) {
            return when (error.errorType) {
                OpenRouterErrorType.OFFLINE -> AiDjIssueType.OFFLINE to null
                OpenRouterErrorType.TIMEOUT -> AiDjIssueType.TIMEOUT to null
                OpenRouterErrorType.RATE_LIMITED -> {
                    val cooldownMs = ((error.retryAfterSeconds ?: DEFAULT_RATE_LIMIT_COOLDOWN_SEC).coerceIn(5L, 300L)) * 1000L
                    rateLimitedUntilMs = timeProvider() + cooldownMs
                    AiDjIssueType.RATE_LIMITED to OpenRouterService.sanitizeErrorMessage(error.message)
                }
                OpenRouterErrorType.AUTH_ERROR -> {
                    authFailedKeyHash = keyHash
                    AiDjIssueType.AUTH_ERROR to OpenRouterService.sanitizeErrorMessage(error.message)
                }
                OpenRouterErrorType.INVALID_RESPONSE -> {
                    AiDjIssueType.INVALID_AI_RESPONSE to null
                }
                OpenRouterErrorType.HTTP_ERROR -> {
                    AiDjIssueType.NETWORK_ERROR to OpenRouterService.sanitizeErrorMessage(error.message)
                }
            }
        }

        val type =
            when {
                error is SocketTimeoutException || error is InterruptedIOException -> AiDjIssueType.TIMEOUT
                error is UnknownHostException ||
                    error is ConnectException ||
                    error is NoRouteToHostException ||
                    error is SocketException -> AiDjIssueType.OFFLINE
                else -> AiDjIssueType.NETWORK_ERROR
            }
        return type to null
    }

    private fun generateLocalSelectionReason(
        song: Song,
        isLiked: Boolean,
        playCount: Int,
    ): String {
        val artistName = song.artists.firstOrNull()?.name ?: "your favorite artists"
        return when {
            isLiked && playCount > 5 -> "One of your all-time favorites by $artistName"
            isLiked -> "Liked track in your library by $artistName"
            playCount > 3 -> "Frequently played this week"
            else -> "Matching your taste in $artistName"
        }
    }

    companion object {
        private const val MAX_BATCH_SIZE = 15
        private const val DEFAULT_RATE_LIMIT_COOLDOWN_SEC = 30L
    }
}
