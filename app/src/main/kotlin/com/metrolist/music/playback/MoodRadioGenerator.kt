/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.playback.queues.YouTubeQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

enum class MoodType(
    val displayName: String,
    val queryKeyword: String,
    val radioBrowseId: String
) {
    WORKOUT("Workout Energy", "workout music gym energy", "FEmusic_mood_categories"),
    CHILL("Chill & Rainy Vibes", "lofi chill acoustic relaxed", "FEmusic_mood_categories"),
    FOCUS("Focus & Study", "study focus instrumental classical lofi", "FEmusic_mood_categories"),
    DRIVE("Late Night Long Drive", "night drive synthwave roadtrip phonk", "FEmusic_mood_categories"),
    PARTY("Party Bangers", "party dance edm bollywood party club", "FEmusic_mood_categories");
}

/**
 * Generates automated themed radio queues for mood presets.
 */
@Singleton
class MoodRadioGenerator @Inject constructor() {

    companion object {
        private const val TAG = "MoodRadioGenerator"
    }

    suspend fun createMoodRadioQueue(mood: MoodType): Result<YouTubeQueue> = withContext(Dispatchers.IO) {
        try {
            Timber.tag(TAG).d("Generating mood radio queue for %s", mood.displayName)

            val searchResult = YouTube.search(mood.queryKeyword, filter = YouTube.SearchFilter.FILTER_SONG)
            val songs = searchResult.getOrNull()?.items.orEmpty()

            if (songs.isNotEmpty()) {
                val firstSong = songs.first()
                val endpoint = WatchEndpoint(videoId = firstSong.id)
                Timber.tag(TAG).i("Created mood radio for %s starting with song %s", mood.displayName, firstSong.title)
                Result.success(YouTubeQueue(endpoint))
            } else {
                Result.failure(IllegalStateException("No tracks found for mood ${mood.displayName}"))
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error generating mood radio queue")
            Result.failure(e)
        }
    }
}
