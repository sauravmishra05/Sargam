/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.api

import com.metrolist.music.utils.LogSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class OpenRouterErrorType {
    OFFLINE,
    TIMEOUT,
    RATE_LIMITED,
    AUTH_ERROR,
    HTTP_ERROR,
    INVALID_RESPONSE,
}

class OpenRouterException(
    val errorType: OpenRouterErrorType,
    val httpCode: Int? = null,
    val retryAfterSeconds: Long? = null,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class AiDjTrackPromptItem(
    val id: String,
    val title: String,
    val artist: String,
)

internal sealed class JsonNode {
    data class Obj(val map: Map<String, JsonNode>) : JsonNode()
    data class Arr(val list: List<JsonNode>) : JsonNode()
    data class Str(val value: String) : JsonNode()
    data class Num(val value: Double) : JsonNode()
    data class Bool(val value: Boolean) : JsonNode()
    object Null : JsonNode()
}

internal class StructuralJsonParser(private val json: String) {
    private var index = 0

    private fun isJsonWhitespace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r'

    private fun skipWhitespace() {
        while (index < json.length && isJsonWhitespace(json[index])) {
            index++
        }
    }

    private fun peek(): Char? {
        skipWhitespace()
        return if (index < json.length) json[index] else null
    }

    private fun nextChar(): Char {
        skipWhitespace()
        if (index >= json.length) throw IllegalArgumentException("Unexpected end of JSON input")
        return json[index++]
    }

    fun parseValue(): JsonNode {
        val ch = peek() ?: throw IllegalArgumentException("Empty JSON value")
        return when (ch) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> JsonNode.Str(parseString())
            't', 'f' -> JsonNode.Bool(parseBoolean())
            'n' -> parseNull()
            in '0'..'9', '-' -> JsonNode.Num(parseNumber())
            else -> throw IllegalArgumentException("Unexpected character '$ch' at index $index")
        }
    }

    private fun parseObject(): JsonNode.Obj {
        nextChar() // consume '{'
        val map = mutableMapOf<String, JsonNode>()
        if (peek() == '}') {
            nextChar() // consume '}'
            return JsonNode.Obj(map)
        }

        while (true) {
            if (peek() != '"') throw IllegalArgumentException("Expected string key in object at index $index")
            val key = parseString()
            if (peek() != ':') throw IllegalArgumentException("Expected ':' after key '$key' at index $index")
            nextChar() // consume ':'

            val value = parseValue()
            map[key] = value

            val trailing = peek()
            if (trailing == '}') {
                nextChar() // consume '}'
                break
            } else if (trailing == ',') {
                nextChar() // consume ','
                if (peek() == '}') throw IllegalArgumentException("Trailing comma in object at index $index")
            } else {
                throw IllegalArgumentException("Expected ',' or '}' in object at index $index")
            }
        }
        return JsonNode.Obj(map)
    }

    private fun parseArray(): JsonNode.Arr {
        nextChar() // consume '['
        val list = mutableListOf<JsonNode>()
        if (peek() == ']') {
            nextChar() // consume ']'
            return JsonNode.Arr(list)
        }

        while (true) {
            val value = parseValue()
            list.add(value)

            val trailing = peek()
            if (trailing == ']') {
                nextChar() // consume ']'
                break
            } else if (trailing == ',') {
                nextChar() // consume ','
                if (peek() == ']') throw IllegalArgumentException("Trailing comma in array at index $index")
            } else {
                throw IllegalArgumentException("Expected ',' or ']' in array at index $index")
            }
        }
        return JsonNode.Arr(list)
    }

    private fun parseString(): String {
        nextChar() // consume opening '"'
        val sb = StringBuilder()
        while (index < json.length) {
            val ch = json[index++]
            if (ch == '"') return sb.toString()
            if (ch.code in 0x00..0x1F) {
                throw IllegalArgumentException("Unescaped control character in string")
            }
            if (ch == '\\') {
                if (index >= json.length) throw IllegalArgumentException("Unterminated escape sequence")
                when (val esc = json[index++]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (index + 4 > json.length) throw IllegalArgumentException("Incomplete unicode escape")
                        val hex = json.substring(index, index + 4)
                        if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                            throw IllegalArgumentException("Invalid unicode escape")
                        }
                        index += 4
                        sb.append(hex.toInt(16).toChar())
                    }
                    else -> throw IllegalArgumentException("Invalid escape sequence '\\$esc' in string")
                }
            } else {
                sb.append(ch)
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun parseBoolean(): Boolean {
        if (json.startsWith("true", index)) {
            index += 4
            return true
        }
        if (json.startsWith("false", index)) {
            index += 5
            return false
        }
        throw IllegalArgumentException("Invalid boolean at index $index")
    }

    private fun parseNull(): JsonNode.Null {
        if (json.startsWith("null", index)) {
            index += 4
            return JsonNode.Null
        }
        throw IllegalArgumentException("Invalid null at index $index")
    }

    private fun parseNumber(): Double {
        val start = index
        if (json[index] == '-') index++

        if (index >= json.length) throw IllegalArgumentException("Invalid number")

        if (json[index] == '0') {
            index++
            if (index < json.length && json[index] in '0'..'9') {
                throw IllegalArgumentException("Leading zero not allowed in number")
            }
        } else if (json[index] in '1'..'9') {
            index++
            while (index < json.length && json[index] in '0'..'9') {
                index++
            }
        } else {
            throw IllegalArgumentException("Expected digits in number")
        }

        if (index < json.length && json[index] == '.') {
            index++
            if (index >= json.length || json[index] !in '0'..'9') {
                throw IllegalArgumentException("Expected digits after decimal point")
            }
            while (index < json.length && json[index] in '0'..'9') {
                index++
            }
        }

        if (index < json.length && (json[index] == 'e' || json[index] == 'E')) {
            index++
            if (index < json.length && (json[index] == '+' || json[index] == '-')) {
                index++
            }
            if (index >= json.length || json[index] !in '0'..'9') {
                throw IllegalArgumentException("Expected digits in exponent")
            }
            while (index < json.length && json[index] in '0'..'9') {
                index++
            }
        }

        val numStr = json.substring(start, index)
        return numStr.toDouble()
    }

    fun ensureFinished() {
        skipWhitespace()
        if (index < json.length) {
            throw IllegalArgumentException("Unexpected trailing content at index $index")
        }
    }
}

internal object OpenRouterResponseParser {

    data class ParsedChoice(
        val finishReason: String?,
        val content: String?
    )

    fun parseChoice(responseBody: String): Result<ParsedChoice> {
        if (responseBody.isBlank()) {
            return Result.failure(Exception("Empty response body"))
        }

        return try {
            val parser = StructuralJsonParser(responseBody)
            val root = parser.parseValue() as? JsonNode.Obj
                ?: return Result.failure(Exception("Response body is not a JSON object"))
            parser.ensureFinished()

            val choicesArr = root.map["choices"] as? JsonNode.Arr
                ?: return Result.failure(Exception("Missing choices in response"))

            if (choicesArr.list.isEmpty()) {
                return Result.failure(Exception("Choices array is empty"))
            }

            val choice0 = choicesArr.list[0] as? JsonNode.Obj
                ?: return Result.failure(Exception("First choice is not a JSON object"))

            val finishReason = (choice0.map["finish_reason"] as? JsonNode.Str)?.value
            if (finishReason.isNullOrBlank()) {
                return Result.failure(Exception("Missing finish_reason in OpenRouter choice response"))
            }

            val messageObj = choice0.map["message"] as? JsonNode.Obj
                ?: return Result.failure(Exception("Missing message in OpenRouter choice response"))

            val contentStr = (messageObj.map["content"] as? JsonNode.Str)?.value
                ?: return Result.failure(Exception("Missing content in OpenRouter choice response"))

            Result.success(ParsedChoice(finishReason = finishReason, content = contentStr))
        } catch (e: Exception) {
            Result.failure(Exception("Malformed JSON in response: ${e.message}"))
        }
    }

    fun validateJsonArrayContent(rawContent: String): Result<String> {
        val cleanContent = rawContent.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

        return try {
            val parser = StructuralJsonParser(cleanContent)
            val root = parser.parseValue()
            parser.ensureFinished()

            val trackArray = root as? JsonNode.Arr
                ?: return Result.failure(Exception("Content is not a JSON array"))

            if (trackArray.list.isEmpty()) {
                return Result.failure(Exception("Playlist content JSON array is empty"))
            }

            for (element in trackArray.list) {
                val obj = element as? JsonNode.Obj
                    ?: return Result.failure(Exception("Playlist content array element is not a JSON object"))

                val title = (obj.map["title"] as? JsonNode.Str)?.value?.trim()
                val artist = (obj.map["artist"] as? JsonNode.Str)?.value?.trim()

                if (title.isNullOrBlank()) {
                    return Result.failure(Exception("Track object missing non-blank title"))
                }
                if (artist.isNullOrBlank()) {
                    return Result.failure(Exception("Track object missing non-blank artist"))
                }
            }

            Result.success(cleanContent)
        } catch (e: Exception) {
            Result.failure(Exception("Content is not a valid JSON array: ${e.message}"))
        }
    }

    fun parseDjChoice(responseBody: String): Result<ParsedChoice> {
        if (responseBody.isBlank()) {
            return Result.failure(
                OpenRouterException(
                    errorType = OpenRouterErrorType.INVALID_RESPONSE,
                    message = "Empty response body",
                ),
            )
        }

        return try {
            val parser = StructuralJsonParser(responseBody)
            val root = parser.parseValue() as? JsonNode.Obj
                ?: return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "Response body is not a JSON object",
                    ),
                )
            parser.ensureFinished()

            val choicesArr = root.map["choices"] as? JsonNode.Arr
                ?: return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "Missing choices in response",
                    ),
                )

            if (choicesArr.list.isEmpty()) {
                return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "Choices array is empty",
                    ),
                )
            }

            val choice0 = choicesArr.list[0] as? JsonNode.Obj
                ?: return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "First choice is not a JSON object",
                    ),
                )

            val finishReason = (choice0.map["finish_reason"] as? JsonNode.Str)?.value
            val messageObj = choice0.map["message"] as? JsonNode.Obj
                ?: return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "Missing message in OpenRouter choice response",
                    ),
                )

            val contentStr = (messageObj.map["content"] as? JsonNode.Str)?.value
                ?: return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "Missing content in OpenRouter choice response",
                    ),
                )

            Result.success(ParsedChoice(finishReason = finishReason, content = contentStr))
        } catch (e: Exception) {
            Result.failure(
                OpenRouterException(
                    errorType = OpenRouterErrorType.INVALID_RESPONSE,
                    message = "Malformed JSON in response",
                    cause = e,
                ),
            )
        }
    }

    fun validateDjCommentaries(
        rawContent: String,
        expectedIds: Set<String>,
    ): Result<Map<String, String>> {
        val stripped =
            rawContent
                .trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()

        val jsonPayload =
            if (stripped.startsWith("[")) {
                stripped
            } else {
                val startIdx = stripped.indexOf('[')
                val endIdx = stripped.lastIndexOf(']')
                if (startIdx >= 0 && endIdx > startIdx) {
                    stripped.substring(startIdx, endIdx + 1)
                } else {
                    stripped
                }
            }

        return try {
            val parser = StructuralJsonParser(jsonPayload)
            val root = parser.parseValue()
            parser.ensureFinished()

            val items = root as? JsonNode.Arr
                ?: return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "AI DJ response is not a JSON array",
                    ),
                )

            if (items.list.isEmpty()) {
                return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "AI DJ response array is empty",
                    ),
                )
            }

            val mapped = linkedMapOf<String, String>()
            for (element in items.list) {
                val obj = element as? JsonNode.Obj ?: continue
                val id =
                    ((obj.map["id"] ?: obj.map["trackId"]) as? JsonNode.Str)
                        ?.value
                        ?.trim()
                val reason =
                    ((obj.map["reason"] ?: obj.map["intro"] ?: obj.map["commentary"]) as? JsonNode.Str)
                        ?.value
                        ?.replace(Regex("""\s+"""), " ")
                        ?.trim()

                if (!id.isNullOrBlank() && id in expectedIds && !reason.isNullOrBlank()) {
                    mapped[id] = reason.take(160)
                }
            }

            if (mapped.isEmpty()) {
                return Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = "AI DJ response contained no matching library tracks",
                    ),
                )
            }

            Result.success(mapped)
        } catch (e: Exception) {
            Result.failure(
                OpenRouterException(
                    errorType = OpenRouterErrorType.INVALID_RESPONSE,
                    message = "Invalid AI DJ JSON response",
                    cause = e,
                ),
            )
        }
    }
}

object OpenRouterService {
    private val defaultClient =
        OkHttpClient
            .Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

    var customClient: OkHttpClient? = null

    private val client: OkHttpClient
        get() = customClient ?: defaultClient

    private val JSON = "application/json; charset=utf-8".toMediaType()

    suspend fun translate(
        text: String,
        targetLanguage: String,
        apiKey: String,
        baseUrl: String,
        model: String,
        mode: String,
        maxRetries: Int = 3,
        sourceLanguage: String? = null,
        customSystemPrompt: String = "",
    ): Result<List<String>> =
        withContext(Dispatchers.IO) {
            var currentAttempt = 0

            // Validate input
            if (text.isBlank()) {
                return@withContext Result.failure(Exception("Input text is empty"))
            }

            val resolvedUrl = try {
                validateAndResolveBaseUrl(baseUrl)
            } catch (e: IllegalArgumentException) {
                return@withContext Result.failure(e)
            }

            val lines = text.lines()
            val lineCount = lines.size

            while (currentAttempt < maxRetries) {
                try {
                    val systemPrompt = if (customSystemPrompt.isNotBlank()) {
                        customSystemPrompt.replace("{targetLanguage}", targetLanguage).replace("{lineCount}", lineCount.toString())
                    } else if (sourceLanguage.isNullOrBlank()) {
                        "You are an expert lyrics translator. Translate the following $lineCount lines of song lyrics into $targetLanguage. CRITICAL RULES:\n1. Maintain line-by-line alignment. Return EXACTLY $lineCount non-empty lines.\n2. Do NOT summarize or skip lines.\n3. Do NOT add line numbers or explanatory text.\n4. Output ONLY the translated lyrics."
                    } else {
                        "You are an expert lyrics translator. Translate the following $lineCount lines of song lyrics from $sourceLanguage into $targetLanguage. CRITICAL RULES:\n1. Maintain line-by-line alignment. Return EXACTLY $lineCount non-empty lines.\n2. Do NOT summarize or skip lines.\n3. Do NOT add line numbers or explanatory text.\n4. Output ONLY the translated lyrics."
                    }

                    val userPrompt = "Translate these lyrics to $targetLanguage:\n\n$text"

                    val messages = JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "system")
                            put("content", systemPrompt)
                        })
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", userPrompt)
                        })
                    }

                    val jsonBody = JSONObject().apply {
                        if (model.isNotBlank()) put("model", model)
                        put("messages", messages)
                        put("temperature", 0.3)
                    }

                    val request = Request.Builder()
                        .url(resolvedUrl)
                        .addHeader("Authorization", "Bearer ${apiKey.trim()}")
                        .addHeader("Content-Type", "application/json")
                        .addHeader("HTTP-Referer", "https://github.com/MetrolistGroup/Metrolist")
                        .addHeader("X-Title", "Metrolist")
                        .post(jsonBody.toString().toRequestBody(JSON))
                        .build()

                    val response = client.newCall(request).execute()
                    val responseBody = response.body?.string()

                    if (!response.isSuccessful) {
                        if (response.code >= 500 && currentAttempt < maxRetries - 1) {
                            currentAttempt++
                            kotlinx.coroutines.delay(1000L * currentAttempt)
                            continue
                        }
                        val rawErrorMsg = try {
                            JSONObject(responseBody ?: "").optJSONObject("error")?.optString("message")
                                ?: "HTTP ${response.code}: ${response.message}"
                        } catch (_: Exception) {
                            "HTTP ${response.code}: ${response.message}"
                        }
                        val safeErrorMsg = sanitizeErrorMessage(rawErrorMsg) ?: "HTTP ${response.code}"
                        return@withContext Result.failure(Exception(safeErrorMsg))
                    }

                    if (responseBody.isNullOrBlank()) {
                        currentAttempt++
                        continue
                    }

                    val jsonResponse = JSONObject(responseBody)
                    val choices = jsonResponse.optJSONArray("choices")
                    if (choices != null && choices.length() > 0) {
                        val message = choices.getJSONObject(0).optJSONObject("message")
                        val content = message?.optString("content")?.trim()

                        if (!content.isNullOrBlank()) {
                            val translatedLines = content.lines().filter { it.isNotBlank() }

                            if (translatedLines.size == lineCount) {
                                return@withContext Result.success(translatedLines)
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (currentAttempt == maxRetries - 1) {
                        return@withContext Result.failure(
                            Exception(sanitizeErrorMessage(e.message) ?: "Translation failed", e),
                        )
                    }
                }
                currentAttempt++
                kotlinx.coroutines.delay(1000L * currentAttempt)
            }

            return@withContext Result.failure(Exception("Failed to translate lyrics after $maxRetries attempts"))
        }

    /**
     * Dedicated OpenRouter chat completion method for generating structured multi-item playlist track suggestions.
     * Unlike [translate], this method does NOT enforce lineCount truncation, preserving full 1 -> N JSON arrays.
     */
    suspend fun generateAiPlaylistSuggestions(
        prompt: String,
        apiKey: String,
        baseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
        model: String = "google/gemini-2.5-flash-lite",
        targetCount: Int = 15,
        maxRetries: Int = 2
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("OpenRouter API key is blank"))
        }

        val resolvedUrl = try {
            validateAndResolveBaseUrl(baseUrl)
        } catch (e: IllegalArgumentException) {
            return@withContext Result.failure(e)
        }

        val calculatedMaxTokens = maxOf(1000, targetCount * 60).coerceAtMost(4000)

        var currentAttempt = 0
        val systemPrompt = """You are an expert music curator. Return ONLY a valid JSON array of objects with 'title' and 'artist' keys matching the user's prompt request.
Example: [{"title": "Song Title 1", "artist": "Artist 1"}, {"title": "Song Title 2", "artist": "Artist 2"}]
CRITICAL RULES:
1. Output ONLY a valid JSON array. NO explanations, NO markdown formatting, NO conversational text.
2. Suggest $targetCount tracks strictly matching the requested language, genre, and mood.
3. Keep titles and artist names accurate and clean."""

        val userPrompt = "Suggest $targetCount popular tracks for playlist: $prompt"

        while (currentAttempt < maxRetries) {
            try {
                val escapedSystem = escapeJson(systemPrompt)
                val escapedUser = escapeJson(userPrompt)
                val modelProp = if (model.isNotBlank()) "\"model\": \"${escapeJson(model.trim())}\"," else ""

                val jsonBody = """{$modelProp"messages":[{"role":"system","content":"$escapedSystem"},{"role":"user","content":"$escapedUser"}],"temperature":0.5,"max_tokens":$calculatedMaxTokens}"""

                val request = Request.Builder()
                    .url(resolvedUrl)
                    .addHeader("Authorization", "Bearer ${apiKey.trim()}")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("HTTP-Referer", "https://github.com/MetrolistGroup/Metrolist")
                    .addHeader("X-Title", "Sargam")
                    .post(jsonBody.toRequestBody(JSON))
                    .build()

                val response = client.newCall(request).execute()
                val responseBody = response.body?.string().orEmpty()

                if (!response.isSuccessful) {
                    if (response.code >= 500 && currentAttempt < maxRetries - 1) {
                        currentAttempt++
                        kotlinx.coroutines.delay(1000L * currentAttempt)
                        continue
                    }
                    val errRegex = Regex(""""message"\s*:\s*"([^"]+)"""")
                    val rawErrorMsg = errRegex.find(responseBody)?.groupValues?.get(1)
                        ?: "HTTP ${response.code}: ${response.message}"
                    val safeErrorMsg = sanitizeErrorMessage(rawErrorMsg) ?: "HTTP ${response.code}"
                    return@withContext Result.failure(Exception(safeErrorMsg))
                }

                if (responseBody.isBlank()) {
                    currentAttempt++
                    continue
                }

                val parseResult = OpenRouterResponseParser.parseChoice(responseBody)
                if (parseResult.isFailure) {
                    return@withContext Result.failure(parseResult.exceptionOrNull()!!)
                }

                val choice = parseResult.getOrThrow()
                if (choice.finishReason == "length") {
                    return@withContext Result.failure(Exception("OpenRouter response truncated due to token limit (finish_reason=length)"))
                }

                val validContentResult = OpenRouterResponseParser.validateJsonArrayContent(choice.content.orEmpty())
                if (validContentResult.isSuccess) {
                    return@withContext Result.success(validContentResult.getOrThrow())
                } else {
                    return@withContext Result.failure(validContentResult.exceptionOrNull()!!)
                }
            } catch (e: Exception) {
                if (currentAttempt == maxRetries - 1) {
                    return@withContext Result.failure(
                        Exception(sanitizeErrorMessage(e.message) ?: "Failed to receive AI response", e),
                    )
                }
            }
            currentAttempt++
            kotlinx.coroutines.delay(1000L * currentAttempt)
        }

        return@withContext Result.failure(Exception("Failed to receive AI response"))
    }

    /**
     * Generates concise DJ intro commentary for a bounded batch of existing library tracks in ONE
     * cancellable LLM request. Never fabricates track IDs or uploads audio files.
     */
    suspend fun generateAiDjCommentaries(
        tracks: List<AiDjTrackPromptItem>,
        apiKey: String,
        baseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
        model: String = "google/gemini-2.5-flash-lite",
        maxRetries: Int = 2,
        timeoutMs: Long = 20_000L,
        retryDelayMs: Long = 400L,
    ): Result<Map<String, String>> =
        withContext(Dispatchers.IO) {
            val boundedTracks =
                tracks
                    .filter { it.id.isNotBlank() && it.title.isNotBlank() }
                    .distinctBy { it.id }
                    .take(15)

            if (boundedTracks.isEmpty()) {
                return@withContext Result.success(emptyMap())
            }

            val trimmedKey = apiKey.trim()
            if (trimmedKey.isEmpty()) {
                return@withContext Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.AUTH_ERROR,
                        message = "OpenRouter API key is blank",
                    ),
                )
            }

            val resolvedUrl = try {
                validateAndResolveBaseUrl(baseUrl)
            } catch (e: IllegalArgumentException) {
                return@withContext Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.INVALID_RESPONSE,
                        message = e.message ?: "Invalid AI base URL",
                        cause = e,
                    ),
                )
            }

            val expectedIds = boundedTracks.mapTo(linkedSetOf()) { it.id }
            val maxAttempts = maxRetries.coerceIn(1, 3)
            val effectiveTimeoutMs = timeoutMs.coerceAtLeast(50L)
            val maxTokens = minOf(900, boundedTracks.size * 70 + 120)

            val trackJsonItems =
                boundedTracks.joinToString(separator = ",", prefix = "[", postfix = "]") { track ->
                    val safeTitle = escapeJson(track.title.take(80))
                    val safeArtist = escapeJson(track.artist.ifBlank { "Unknown Artist" }.take(60))
                    val safeId = escapeJson(track.id)
                    """{"id":"$safeId","title":"$safeTitle","artist":"$safeArtist"}"""
                }

            val systemPrompt =
                "You are a concise radio DJ. Given a JSON array of tracks (id, title, artist), return ONLY a valid JSON array of objects with 'id' and 'reason' (1 short DJ intro under 15 words per track). Use ONLY the provided ids. No markdown or extra text."
            val userPrompt = "Tracks:\n$trackJsonItems"

            val modelProp = if (model.isNotBlank()) """"model":"${escapeJson(model.trim())}",""" else ""
            val jsonBody =
                """{$modelProp"messages":[{"role":"system","content":"${escapeJson(systemPrompt)}"},{"role":"user","content":"${escapeJson(userPrompt)}"}],"temperature":0.5,"max_tokens":$maxTokens}"""

            var lastFailure: OpenRouterException? = null

            try {
                return@withContext withTimeout(effectiveTimeoutMs) {
                    var attempt = 0
                    while (attempt < maxAttempts) {
                        val request =
                            Request.Builder()
                                .url(resolvedUrl)
                                .addHeader("Authorization", "Bearer $trimmedKey")
                                .addHeader("Content-Type", "application/json")
                                .addHeader("HTTP-Referer", "https://github.com/MetrolistGroup/Metrolist")
                                .addHeader("X-Title", "Sargam")
                                .post(jsonBody.toRequestBody(JSON))
                                .build()

                        try {
                            executeCancellable(client.newCall(request)).use { response ->
                                val responseBody = response.body?.string().orEmpty()
                                val code = response.code

                                if (!response.isSuccessful) {
                                    val cleanMessage = extractSafeHttpErrorMessage(code, response.message, responseBody)
                                    val errorType =
                                        when (code) {
                                            429 -> OpenRouterErrorType.RATE_LIMITED
                                            401, 403 -> OpenRouterErrorType.AUTH_ERROR
                                            else -> OpenRouterErrorType.HTTP_ERROR
                                        }
                                    val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                                    val ex =
                                        OpenRouterException(
                                            errorType = errorType,
                                            httpCode = code,
                                            retryAfterSeconds = retryAfter,
                                            message = cleanMessage,
                                        )
                                    if (code >= 500 && attempt < maxAttempts - 1) {
                                        lastFailure = ex
                                        return@use
                                    }
                                    return@withTimeout Result.failure<Map<String, String>>(ex)
                                }

                                val choiceResult = OpenRouterResponseParser.parseDjChoice(responseBody)
                                if (choiceResult.isFailure) {
                                    return@withTimeout Result.failure<Map<String, String>>(
                                        choiceResult.exceptionOrNull()!!,
                                    )
                                }

                                val choice = choiceResult.getOrThrow()
                                if (choice.finishReason == "length") {
                                    return@withTimeout Result.failure<Map<String, String>>(
                                        OpenRouterException(
                                            errorType = OpenRouterErrorType.INVALID_RESPONSE,
                                            message = "AI response was truncated due to token limit",
                                        ),
                                    )
                                }

                                return@withTimeout OpenRouterResponseParser.validateDjCommentaries(
                                    rawContent = choice.content.orEmpty(),
                                    expectedIds = expectedIds,
                                )
                            }
                        } catch (e: TimeoutCancellationException) {
                            throw e
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: SocketTimeoutException) {
                            lastFailure =
                                OpenRouterException(
                                    errorType = OpenRouterErrorType.TIMEOUT,
                                    message = "AI request timed out",
                                    cause = e,
                                )
                            if (attempt >= maxAttempts - 1) {
                                return@withTimeout Result.failure<Map<String, String>>(lastFailure!!)
                            }
                        } catch (e: InterruptedIOException) {
                            lastFailure =
                                OpenRouterException(
                                    errorType = OpenRouterErrorType.TIMEOUT,
                                    message = "AI request timed out",
                                    cause = e,
                                )
                            if (attempt >= maxAttempts - 1) {
                                return@withTimeout Result.failure<Map<String, String>>(lastFailure!!)
                            }
                        } catch (e: IOException) {
                            val offline =
                                e is UnknownHostException ||
                                    e is ConnectException ||
                                    e is NoRouteToHostException ||
                                    e is SocketException ||
                                    e.message?.contains("Unable to resolve host", ignoreCase = true) == true
                            lastFailure =
                                OpenRouterException(
                                    errorType = if (offline) OpenRouterErrorType.OFFLINE else OpenRouterErrorType.HTTP_ERROR,
                                    message =
                                        if (offline) {
                                            "No internet connection"
                                        } else {
                                            sanitizeErrorMessage(e.message) ?: "Network error"
                                        },
                                    cause = e,
                                )
                            if (offline || attempt >= maxAttempts - 1) {
                                return@withTimeout Result.failure<Map<String, String>>(lastFailure!!)
                            }
                        } catch (e: Exception) {
                            return@withTimeout Result.failure<Map<String, String>>(
                                OpenRouterException(
                                    errorType = OpenRouterErrorType.INVALID_RESPONSE,
                                    message = sanitizeErrorMessage(e.message) ?: "Failed to process AI response",
                                    cause = e,
                                ),
                            )
                        }

                        attempt++
                        delay(retryDelayMs * attempt)
                    }

                    Result.failure(
                        lastFailure ?: OpenRouterException(
                            errorType = OpenRouterErrorType.HTTP_ERROR,
                            message = "Failed to receive AI response",
                        ),
                    )
                }
            } catch (e: TimeoutCancellationException) {
                return@withContext Result.failure(
                    OpenRouterException(
                        errorType = OpenRouterErrorType.TIMEOUT,
                        message = "AI request timed out",
                        cause = e,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            }
        }

    private suspend fun executeCancellable(call: Call): Response =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (continuation.isActive) {
                            continuation.resume(response)
                        } else {
                            response.close()
                        }
                    }
                },
            )
        }

    private fun extractSafeHttpErrorMessage(
        code: Int,
        httpMessage: String,
        responseBody: String,
    ): String {
        val parsed =
            try {
                if (responseBody.isBlank()) {
                    null
                } else {
                    val root = StructuralJsonParser(responseBody).parseValue() as? JsonNode.Obj
                    val errorObj = root?.map?.get("error") as? JsonNode.Obj
                    (errorObj?.map?.get("message") as? JsonNode.Str)?.value
                }
            } catch (_: Exception) {
                null
            }
        val raw = parsed?.takeIf { it.isNotBlank() } ?: "HTTP $code${if (httpMessage.isNotBlank()) ": $httpMessage" else ""}"
        return sanitizeErrorMessage(raw) ?: "HTTP $code"
    }

    internal fun validateAndResolveBaseUrl(baseUrl: String): String {
        val candidate = baseUrl.trim().ifBlank { "https://openrouter.ai/api/v1/chat/completions" }
        val httpUrl = candidate.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid AI base URL")
        if (httpUrl.username.isNotEmpty() || httpUrl.password.isNotEmpty()) {
            throw IllegalArgumentException("AI base URL must not contain embedded credentials")
        }
        val scheme = httpUrl.scheme.lowercase(Locale.US)
        val host = httpUrl.host.lowercase(Locale.US)
        val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "::1"
        if (scheme != "https" && !(scheme == "http" && isLoopback)) {
            throw IllegalArgumentException("AI base URL must use HTTPS")
        }
        return httpUrl.toString()
    }

    internal fun sanitizeErrorMessage(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return LogSanitizer.redact(raw)
            .trim()
            .take(160)
    }

    private fun escapeJson(value: String): String =
        buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            append("\\u")
                            append(ch.code.toString(16).padStart(4, '0'))
                        } else {
                            append(ch)
                        }
                    }
                }
            }
        }
}
