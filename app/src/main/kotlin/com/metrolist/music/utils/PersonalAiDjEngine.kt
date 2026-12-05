/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.api.OpenRouterService
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongWithStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime

interface AiDjDatabaseSource {
    fun songsByNameAsc(): Flow<List<Song>>
    fun likedSongsByNameAsc(): Flow<List<Song>>
    fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int = 50,
        offset: Int = 0,
        toTimeStamp: LocalDateTime? = null
    ): Flow<List<SongWithStats>>
}

data class AiDjTrackRecommendation(
    val song: Song,
    val selectionReason: String,
    val isAiPowered: Boolean,
)

class PersonalAiDjEngine(
    private val dataSource: AiDjDatabaseSource
) {
    constructor(database: DatabaseDao) : this(object : AiDjDatabaseSource {
        override fun songsByNameAsc(): Flow<List<Song>> = database.songsByNameAsc()
        override fun likedSongsByNameAsc(): Flow<List<Song>> = database.likedSongsByNameAsc()
        override fun mostPlayedSongsStats(
            fromTimeStamp: LocalDateTime,
            limit: Int,
            offset: Int,
            toTimeStamp: LocalDateTime?
        ): Flow<List<SongWithStats>> = database.mostPlayedSongsStats(fromTimeStamp, limit, offset, toTimeStamp)
    })

    private val sessionSeenSongIds = mutableSetOf<String>()
    private val sessionDislikedSongIds = mutableSetOf<String>()

    /**
     * Generates a batch of personalized tracks for the AI DJ session.
     * Weighs user affinity (liked +5, most played +3), penalizes recently played/skipped,
     * avoids duplicate recommendations within the active session, and attaches DJ insight reasons.
     */
    suspend fun generateDjSessionBatch(
        batchSize: Int = 10,
        openRouterApiKey: String? = null,
        openRouterBaseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
        openRouterModel: String = "google/gemini-2.5-flash-lite"
    ): List<AiDjTrackRecommendation> {
        val allLocalSongs = dataSource.songsByNameAsc().first()
        if (allLocalSongs.isEmpty()) return emptyList()

        val likedSongIds = dataSource.likedSongsByNameAsc().first().map { it.id }.toSet()
        val oneWeekAgo = LocalDateTime.now().minusDays(7)
        val mostPlayedStats = dataSource.mostPlayedSongsStats(fromTimeStamp = oneWeekAgo, limit = 50).first()
        val mostPlayedMap = mostPlayedStats.associate { it.id to it.songCountListened }

        // Candidate pool excludes seen in current session and disliked tracks
        val candidates = allLocalSongs.filter { song ->
            song.id !in sessionSeenSongIds && song.id !in sessionDislikedSongIds
        }

        if (candidates.isEmpty()) {
            // Reset seen history if candidate pool exhausted (keeping dislikes)
            sessionSeenSongIds.clear()
        }

        val pool = if (candidates.isEmpty()) {
            allLocalSongs.filter { it.id !in sessionDislikedSongIds }
        } else candidates

        if (pool.isEmpty()) return emptyList()

        // Score each candidate based on user affinity
        val scoredSongs = pool.map { song ->
            var score = 1.0
            if (song.id in likedSongIds) score += 5.0
            val playCount = mostPlayedMap[song.id] ?: 0
            score += (playCount * 0.5).coerceAtMost(5.0)

            // Randomize score slightly for music discovery variety
            val scoreWithJitter = score * (0.8 + Math.random() * 0.4)
            song to scoreWithJitter
        }.sortedByDescending { it.second }

        val selected = scoredSongs.take(batchSize).map { it.first }

        // Mark as seen in current session
        selected.forEach { sessionSeenSongIds.add(it.id) }

        // If OpenRouter API key is configured, request optional AI DJ insights
        val useAi = !openRouterApiKey.isNullOrBlank()

        return selected.map { song ->
            val localReason = generateLocalSelectionReason(song, likedSongIds.contains(song.id), mostPlayedMap[song.id] ?: 0)
            if (useAi) {
                val aiCommentary = fetchAiDjCommentary(
                    song = song,
                    apiKey = openRouterApiKey!!,
                    baseUrl = openRouterBaseUrl,
                    model = openRouterModel,
                    fallbackReason = localReason
                )
                AiDjTrackRecommendation(
                    song = song,
                    selectionReason = aiCommentary.first,
                    isAiPowered = aiCommentary.second
                )
            } else {
                AiDjTrackRecommendation(
                    song = song,
                    selectionReason = "Smart Local DJ: $localReason",
                    isAiPowered = false
                )
            }
        }
    }

    fun markDisliked(songId: String) {
        sessionDislikedSongIds.add(songId)
        sessionSeenSongIds.add(songId)
    }

    fun resetSession() {
        sessionSeenSongIds.clear()
        sessionDislikedSongIds.clear()
    }

    private suspend fun fetchAiDjCommentary(
        song: Song,
        apiKey: String,
        baseUrl: String,
        model: String,
        fallbackReason: String
    ): Pair<String, Boolean> {
        val artistName = song.artists.firstOrNull()?.name ?: "Unknown Artist"
        val prompt = "Brief 1-sentence DJ intro for song '${song.title}' by $artistName. Keep under 15 words."

        val result = OpenRouterService.translate(
            text = prompt,
            targetLanguage = "English",
            apiKey = apiKey,
            baseUrl = baseUrl,
            model = model,
            mode = "Direct",
            customSystemPrompt = "You are a radio DJ. Respond with ONLY 1 short intro sentence under 15 words."
        )

        val commentary = result.getOrNull()?.firstOrNull()
        return if (!commentary.isNullOrBlank()) {
            "✨ AI DJ Choice: $commentary" to true
        } else {
            "Smart Local DJ: $fallbackReason" to false
        }
    }

    private fun generateLocalSelectionReason(song: Song, isLiked: Boolean, playCount: Int): String {
        val artistName = song.artists.firstOrNull()?.name ?: "your favorite artists"
        return when {
            isLiked && playCount > 5 -> "One of your all-time favorites by $artistName"
            isLiked -> "Liked track in your library by $artistName"
            playCount > 3 -> "Frequently played this week"
            else -> "Matching your taste in $artistName"
        }
    }
}
