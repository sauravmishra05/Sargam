/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.api.OpenRouterService
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import java.time.LocalDateTime
import java.util.Locale

data class PromptParseResult(
    val language: String?,
    val genre: String?,
    val mood: String?,
    val requestedCount: Int,
    val suggestedName: String,
)

data class AiSuggestedTrack(
    val title: String,
    val artist: String,
)

object AiPlaylistGenerator {

    private val commonStopWords = setOf("song", "love", "party", "track", "music", "feat", "featuring", "official", "audio", "video", "full", "lyrics", "hd", "4k", "mix", "remix")

    /**
     * Parses natural-language prompt into structured music criteria.
     */
    fun parsePrompt(prompt: String, explicitLanguage: String? = null): PromptParseResult {
        val lower = prompt.lowercase(Locale.US)

        val language = LanguageDetector.detectLanguage(prompt, explicitLanguage)

        val mood = when {
            lower.contains("party") || lower.contains("dance") -> "Party"
            lower.contains("romantic") || lower.contains("love") -> "Romantic"
            lower.contains("workout") || lower.contains("gym") || lower.contains("energetic") -> "Workout"
            lower.contains("relax") || lower.contains("chilling") || lower.contains("sleep") -> "Relaxing"
            lower.contains("study") || lower.contains("lofi") || lower.contains("lo-fi") || lower.contains("focus") -> "Lo-Fi Study"
            else -> null
        }

        val genre = when {
            lower.contains("pop") -> "Pop"
            lower.contains("hip hop") || lower.contains("rap") -> "Hip Hop"
            lower.contains("folk") -> "Folk"
            lower.contains("classical") -> "Classical"
            lower.contains("rock") -> "Rock"
            else -> null
        }

        // Extract requested track count if specified (e.g. "30-song" or "20 songs")
        val numberRegex = Regex("""(\d+)[\s-]*(?:song|track)s?""")
        val requestedCount = numberRegex.find(lower)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(5, 50) ?: 15

        val titleParts = listOfNotNull(language, mood, genre, "Playlist").filter { it.isNotBlank() }
        val trimmedPrompt = prompt.take(20).trim()
        val suggestedName = when {
            titleParts.size > 1 -> titleParts.joinToString(" ")
            trimmedPrompt.isNotEmpty() -> "AI Mix: $trimmedPrompt"
            else -> "AI Mix"
        }

        return PromptParseResult(
            language = language,
            genre = genre,
            mood = mood,
            requestedCount = requestedCount,
            suggestedName = suggestedName
        )
    }

    /**
     * Parses structured JSON array response from OpenRouter/Gemini AI.
     */
    fun parseAiJsonResponse(jsonText: String): List<AiSuggestedTrack> {
        val cleanJson = jsonText.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()

        val regex = Regex("""\{\s*"title"\s*:\s*"([^"]+)"\s*,\s*"artist"\s*:\s*"([^"]+)"\s*\}""")
        val matches = regex.findAll(cleanJson).toList()
        if (matches.isNotEmpty()) {
            return matches.map { match ->
                AiSuggestedTrack(
                    title = match.groupValues[1].trim(),
                    artist = match.groupValues[2].trim()
                )
            }
        }

        return try {
            val array = JSONArray(cleanJson)
            val result = mutableListOf<AiSuggestedTrack>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val title = obj.optString("title", "").trim()
                val artist = obj.optString("artist", "").trim()
                if (title.isNotBlank()) {
                    result.add(AiSuggestedTrack(title, artist))
                }
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun normalizeText(text: String): String {
        val cleanPromoTags = text.lowercase(Locale.US)
            .replace(Regex("""\((?:official\s*(?:video|audio|music\s*video|lyrical\s*video|lyrics)?|audio|video|lyrical|lyrics|full\s*song|hd|4k|1080p|720p|mv)\)"""), "")
            .replace(Regex("""\[(?:official\s*(?:video|audio|music\s*video|lyrical\s*video|lyrics)?|audio|video|lyrical|lyrics|full\s*song|hd|4k|1080p|720p|mv)\]"""), "")
        return cleanPromoTags
            .replace(Regex("""[^\p{L}\p{M}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun extractCollaborators(artistStr: String): List<String> {
        return artistStr.split(Regex("""(?i)[&,]|feat|featuring|vs|with"""))
            .map { normalizeText(it) }
            .filter { it.isNotBlank() }
    }

    private fun isArtistMatchExact(suggA: String, itemA: String): Boolean {
        val suggTokens = suggA.split("\\s+".toRegex()).filter { it.isNotBlank() }
        val itemTokens = itemA.split("\\s+".toRegex()).filter { it.isNotBlank() }

        if (suggTokens.isEmpty() || itemTokens.isEmpty()) return false
        if (suggTokens.size != itemTokens.size) return false
        return suggTokens.zip(itemTokens).all { (s, i) -> s == i }
    }

    /**
     * Type-safe overload accepting a List<String> for actual individual YouTube artist names.
     */
    fun isSearchResultRelevant(
        suggTitle: String,
        suggArtist: String,
        itemTitle: String,
        itemArtistList: List<String>
    ): Boolean {
        val normSuggTitle = normalizeText(suggTitle)
        val normItemTitle = normalizeText(itemTitle)
        val normSuggArtist = normalizeText(suggArtist)

        if (normSuggTitle.isBlank() || normItemTitle.isBlank()) return false

        // 1. REJECT if suggested artist is blank or YouTube artist list is empty
        if (suggArtist.isBlank() || normSuggArtist.isBlank() || itemArtistList.isEmpty()) return false

        // 2. Reject blank actual artist entries in itemArtistList
        val rawItemCollabs = itemArtistList.map { normalizeText(it) }
        if (rawItemCollabs.any { it.isBlank() }) return false

        // 3. Reject version modifications (remix, cover, acoustic) when not requested in suggTitle
        val versionKeywords = setOf("remix", "cover", "acoustic", "unplugged", "slowed", "reverb", "sad", "lounge")
        val versionMismatch = versionKeywords.any { vk ->
            normItemTitle.split("\\s+".toRegex()).contains(vk) && !normSuggTitle.split("\\s+".toRegex()).contains(vk)
        }
        if (versionMismatch) return false

        // 4. Word-Boundary Title Matching Logic
        val titleTokens = normSuggTitle.split("\\s+".toRegex()).filter { it.length > 1 }
        val nonStopTitleTokens = titleTokens.filter { it !in commonStopWords }

        val itemTitleTokens = normItemTitle.split("\\s+".toRegex()).filter { it.length > 1 }
        val nonStopItemTokens = itemTitleTokens.filter { it !in commonStopWords }

        val titleMatch = when {
            nonStopTitleTokens.isEmpty() -> {
                normItemTitle == normSuggTitle
            }
            else -> {
                val attributionRegex = Regex("""^\b${Regex.escape(normSuggTitle)}\b\s+from\s+[\p{L}\p{M}\p{N}\s]+$""")
                normItemTitle == normSuggTitle ||
                    attributionRegex.matches(normItemTitle) ||
                    (nonStopTitleTokens.size == nonStopItemTokens.size && nonStopTitleTokens.zip(nonStopItemTokens).all { (s, i) -> s == i })
            }
        }

        if (!titleMatch) return false

        // 4. Strict 1-to-1 Distinct Collaborator Matching Logic
        val suggCollabs = extractCollaborators(suggArtist)
        if (suggCollabs.isEmpty()) return false

        // Reject duplicate suggested collaborators (e.g. "Arijit Singh & Arijit Singh")
        if (suggCollabs.distinct().size != suggCollabs.size) return false

        // Reject duplicate actual artist entries (e.g. ["Pawan Singh", "Pawan Singh"])
        if (rawItemCollabs.distinct().size != rawItemCollabs.size) return false

        val itemCollabs = rawItemCollabs
        if (suggCollabs.size != itemCollabs.size) return false

        val matchedItemIndices = mutableSetOf<Int>()

        for (suggC in suggCollabs) {
            val matchIndex = itemCollabs.indices.firstOrNull { idx ->
                idx !in matchedItemIndices && isArtistMatchExact(suggC, itemCollabs[idx])
            } ?: return false

            matchedItemIndices.add(matchIndex)
        }

        return matchedItemIndices.size == suggCollabs.size
    }

    /**
     * Backward-compatible overload accepting a formatted artist string.
     */
    fun isSearchResultRelevant(suggTitle: String, suggArtist: String, itemTitle: String, itemArtist: String): Boolean {
        val itemArtistList = extractCollaborators(itemArtist)
        return isSearchResultRelevant(suggTitle, suggArtist, itemTitle, itemArtistList)
    }

    fun matchesKeywordToken(combinedText: String, kw: String): Boolean {
        val normKw = normalizeText(kw)
        val normCombined = normalizeText(combinedText)
        if (normKw.isBlank() || normCombined.isBlank()) return false

        val songTokens = normCombined.split(Regex("""[^\p{L}\p{M}\p{N}]+""")).filter { it.isNotBlank() }
        val kwTokens = normKw.split(Regex("""[^\p{L}\p{M}\p{N}]+""")).filter { it.isNotBlank() }

        if (kwTokens.isEmpty() || songTokens.isEmpty()) return false

        if (kwTokens.size == 1) {
            return songTokens.contains(kwTokens.first())
        }

        return songTokens.containsAll(kwTokens)
    }

    /**
     * Converts SongItem from YouTube search into a local Song entity.
     */
    fun SongItem.toSong(): Song {
        val entity = SongEntity(
            id = id,
            title = title,
            duration = duration ?: -1,
            thumbnailUrl = thumbnail,
            albumId = album?.id,
            albumName = album?.name,
            explicit = explicit
        )
        val artistEntities = artists.map {
            ArtistEntity(id = it.id.orEmpty(), name = it.name)
        }
        return Song(song = entity, artists = artistEntities)
    }

    /**
     * Generates a deduplicated playlist of verified songs matching the prompt using AI and local search.
     */
    suspend fun generatePlaylistFromPrompt(
        prompt: String,
        dataSource: AiDjDatabaseSource,
        openRouterApiKey: String? = null,
        openRouterBaseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
        openRouterModel: String = "google/gemini-2.5-flash-lite",
        targetCount: Int = 15,
        searchSongs: suspend (String) -> List<SongItem> = { query ->
            YouTube.search(query, YouTube.SearchFilter.FILTER_SONG)
                .getOrNull()
                ?.items
                ?.filterIsInstance<SongItem>()
                .orEmpty()
        }
    ): Pair<String, List<Song>> {
        if (prompt.isBlank() || normalizeText(prompt).isBlank()) {
            return "AI Mix" to emptyList()
        }

        val parseResult = parsePrompt(prompt)
        val effectiveCount = if (parseResult.requestedCount > 0) parseResult.requestedCount else targetCount

        val matchingSongs = mutableListOf<Song>()
        val seenIds = mutableSetOf<String>()

        // 1. If OpenRouter API Key is present, query AI using dedicated multi-item request
        if (!openRouterApiKey.isNullOrBlank()) {
            try {
                val aiResult = OpenRouterService.generateAiPlaylistSuggestions(
                    prompt = prompt,
                    apiKey = openRouterApiKey,
                    baseUrl = openRouterBaseUrl,
                    model = openRouterModel,
                    targetCount = effectiveCount
                )

                val responseText = aiResult.getOrNull().orEmpty()
                val suggestions = parseAiJsonResponse(responseText)

                for (sugg in suggestions) {
                    if (matchingSongs.size >= effectiveCount) break

                    val query = "${sugg.title} ${sugg.artist}".trim()
                    if (query.isBlank()) continue

                    val items = runCatching { searchSongs(query) }.getOrNull().orEmpty()
                    // Find first relevant matching item passing list-based artist verification
                    val matchingItem = items.firstOrNull { item ->
                        isSearchResultRelevant(
                            suggTitle = sugg.title,
                            suggArtist = sugg.artist,
                            itemTitle = item.title,
                            itemArtistList = item.artists.map { it.name }
                        )
                    }

                    if (matchingItem != null && seenIds.add(matchingItem.id)) {
                        matchingSongs.add(matchingItem.toSong())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fallback to local search if AI request fails
            }
        }

        // 2. Local Database Search
        val allLocalSongs = dataSource.songsByNameAsc().first()
        val detectedLanguage = parseResult.language
        val moodGenreKeywords = listOfNotNull(parseResult.mood, parseResult.genre).filter { it.isNotBlank() }

        // Match language (when explicitly detected) and mood/genre keywords using token matching
        for (song in allLocalSongs) {
            if (matchingSongs.size >= effectiveCount) break
            val combinedText = "${normalizeText(song.title)} ${normalizeText(song.artists.joinToString(" ") { it.name })} ${normalizeText(song.album?.title.orEmpty())}"
            val matchesKeywords = if (detectedLanguage != null) {
                val matchesLanguage = matchesKeywordToken(combinedText, detectedLanguage)
                val matchesMoodOrGenre = moodGenreKeywords.isEmpty() || moodGenreKeywords.any { kw -> matchesKeywordToken(combinedText, kw) }
                matchesLanguage && matchesMoodOrGenre
            } else {
                moodGenreKeywords.isNotEmpty() && moodGenreKeywords.any { kw -> matchesKeywordToken(combinedText, kw) }
            }
            if (matchesKeywords && seenIds.add(song.id)) {
                matchingSongs.add(song)
            }
        }

        val resultSongs = matchingSongs.take(effectiveCount)
        return parseResult.suggestedName to resultSongs
    }

    suspend fun generatePlaylistFromPrompt(
        prompt: String,
        database: DatabaseDao,
        openRouterApiKey: String? = null,
        openRouterBaseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
        openRouterModel: String = "google/gemini-2.5-flash-lite",
        targetCount: Int = 15
    ): Pair<String, List<Song>> {
        return generatePlaylistFromPrompt(
            prompt = prompt,
            dataSource = object : AiDjDatabaseSource {
                override fun songsByNameAsc() = database.songsByNameAsc()
                override fun likedSongsByNameAsc() = database.likedSongsByNameAsc()
                override fun mostPlayedSongsStats(fromTimeStamp: LocalDateTime, limit: Int, offset: Int, toTimeStamp: LocalDateTime?) =
                    database.mostPlayedSongsStats(fromTimeStamp, limit, offset, toTimeStamp)
            },
            openRouterApiKey = openRouterApiKey,
            openRouterBaseUrl = openRouterBaseUrl,
            openRouterModel = openRouterModel,
            targetCount = targetCount
        )
    }
}
