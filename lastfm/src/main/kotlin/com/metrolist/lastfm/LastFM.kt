package com.metrolist.lastfm

import com.metrolist.lastfm.models.Authentication
import com.metrolist.lastfm.models.LastFmError
import com.metrolist.lastfm.models.TokenResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.userAgent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import java.security.MessageDigest

object LastFM {
    @Volatile
    var sessionKey: String? = null

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
    }

    private val defaultClient by lazy {
        HttpClient(OkHttp) {
            install(ContentNegotiation) {
                json(json)
            }
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000L
                requestTimeoutMillis = 15_000L
                socketTimeoutMillis = 15_000L
            }
            defaultRequest { url("https://ws.audioscrobbler.com/2.0/") }
            expectSuccess = false
        }
    }

    @Volatile
    private var overrideClient: HttpClient? = null

    private fun activeClient(): HttpClient = overrideClient ?: defaultClient

    fun setHttpClientForTest(httpClient: HttpClient?) {
        overrideClient = httpClient
    }

    private fun Map<String, String>.apiSig(secret: String): String {
        val sorted = toSortedMap()
        val toHash = sorted.entries.joinToString("") { it.key + it.value } + secret
        val digest = MessageDigest.getInstance("MD5").digest(toHash.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun HttpRequestBuilder.lastfmParams(
        method: String,
        apiKey: String,
        secret: String,
        sessionKey: String? = null,
        extra: Map<String, String> = emptyMap(),
        format: String = "json",
    ) {
        contentType(ContentType.Application.FormUrlEncoded)
        userAgent("Metrolist (https://github.com/MetrolistGroup/Metrolist)")
        val paramsForSig = mutableMapOf(
            "method" to method,
            "api_key" to apiKey,
        ).apply {
            sessionKey?.let { put("sk", it) }
            putAll(extra)
        }
        val apiSig = paramsForSig.apiSig(secret)
        setBody(
            FormDataContent(
                Parameters.build {
                    paramsForSig.forEach { (k, v) -> append(k, v) }
                    append("api_sig", apiSig)
                    append("format", format)
                },
            ),
        )
    }

    private fun requireCredentials(): Pair<String, String> {
        val key = API_KEY
        val secret = SECRET
        if (key.isBlank() || secret.isBlank()) {
            throw LastFmException(
                code = 10,
                message = "Last.fm API is not configured",
            )
        }
        return key to secret
    }

    private fun requireSessionKey(): String {
        return sessionKey?.takeIf { it.isNotBlank() }
            ?: throw LastFmException(
                code = 9,
                message = "Last.fm session is not active",
            )
    }

    private suspend fun executeAndValidate(
        block: HttpRequestBuilder.() -> Unit,
    ): Pair<HttpResponse, String> {
        val response = activeClient().post(block)
        val responseText = response.bodyAsText()
        if (responseText.contains("\"error\"")) {
            val parsedError = runCatching { json.decodeFromString<LastFmError>(responseText) }.getOrNull()
            if (parsedError != null) {
                throw LastFmException(
                    code = parsedError.error,
                    message = parsedError.message,
                    httpStatus = response.status.value,
                )
            }
        }
        if (!response.status.isSuccess()) {
            throw LastFmException(
                code = if (response.status.value == 429) 29 else response.status.value,
                message = "HTTP ${response.status.value}: ${response.status.description}",
                httpStatus = response.status.value,
            )
        }
        return response to responseText
    }

    // OAuth methods (kept for backward compatibility)
    suspend fun getToken(): Result<TokenResponse> = runCatching {
        val (apiKey, secret) = requireCredentials()
        val (_, responseText) = executeAndValidate {
            lastfmParams(
                method = "auth.getToken",
                apiKey = apiKey,
                secret = secret,
            )
        }
        json.decodeFromString<TokenResponse>(responseText)
    }

    suspend fun getSession(token: String): Result<Authentication> = runCatching {
        val (apiKey, secret) = requireCredentials()
        val (_, responseText) = executeAndValidate {
            lastfmParams(
                method = "auth.getSession",
                apiKey = apiKey,
                secret = secret,
                extra = mapOf("token" to token),
            )
        }
        json.decodeFromString<Authentication>(responseText)
    }

    fun getAuthUrl(token: String): String {
        return "https://www.last.fm/api/auth/?api_key=$API_KEY&token=$token"
    }

    // Mobile session authentication
    suspend fun getMobileSession(username: String, password: String): Result<Authentication> = runCatching {
        val (apiKey, secret) = requireCredentials()
        val (_, responseText) = executeAndValidate {
            lastfmParams(
                method = "auth.getMobileSession",
                apiKey = apiKey,
                secret = secret,
                extra = mapOf("username" to username, "password" to password),
            )
        }
        json.decodeFromString<Authentication>(responseText)
    }

    class LastFmException(
        val code: Int,
        override val message: String,
        val httpStatus: Int? = null,
    ) : Exception(message) {
        val isInvalidSession: Boolean
            get() = code == 4 || code == 9 || code == 14 || code == 17

        val isRateLimited: Boolean
            get() = httpStatus == 429 || code == 29

        val isTransient: Boolean
            get() = isRateLimited || code == 11 || code == 16 || (httpStatus != null && httpStatus >= 500)

        override fun toString(): String =
            "LastFmException(code=$code, httpStatus=$httpStatus, message=$message)"
    }

    suspend fun updateNowPlaying(
        artist: String,
        track: String,
        album: String? = null,
        trackNumber: Int? = null,
        duration: Int? = null,
    ): Result<HttpResponse> = runCatching {
        val (apiKey, secret) = requireCredentials()
        val activeSessionKey = requireSessionKey()
        val (response, _) = executeAndValidate {
            lastfmParams(
                method = "track.updateNowPlaying",
                apiKey = apiKey,
                secret = secret,
                sessionKey = activeSessionKey,
                extra = buildMap {
                    put("artist", artist)
                    put("track", track)
                    album?.let { put("album", it) }
                    trackNumber?.let { put("trackNumber", it.toString()) }
                    duration?.takeIf { it > 0 }?.let { put("duration", it.toString()) }
                },
            )
        }
        response
    }

    suspend fun scrobble(
        artist: String,
        track: String,
        timestamp: Long,
        album: String? = null,
        trackNumber: Int? = null,
        duration: Int? = null,
    ): Result<HttpResponse> = runCatching {
        val (apiKey, secret) = requireCredentials()
        val activeSessionKey = requireSessionKey()
        val (response, _) = executeAndValidate {
            lastfmParams(
                method = "track.scrobble",
                apiKey = apiKey,
                secret = secret,
                sessionKey = activeSessionKey,
                extra = buildMap {
                    put("artist[0]", artist)
                    put("track[0]", track)
                    put("timestamp[0]", timestamp.toString())
                    album?.let { put("album[0]", it) }
                    trackNumber?.let { put("trackNumber[0]", it.toString()) }
                    duration?.takeIf { it > 0 }?.let { put("duration[0]", it.toString()) }
                },
            )
        }
        response
    }

    suspend fun setLoveStatus(
        artist: String,
        track: String,
        love: Boolean,
    ): Result<HttpResponse> = runCatching {
        val (apiKey, secret) = requireCredentials()
        val activeSessionKey = requireSessionKey()
        val method = if (love) "track.love" else "track.unlove"
        val (response, _) = executeAndValidate {
            lastfmParams(
                method = method,
                apiKey = apiKey,
                secret = secret,
                sessionKey = activeSessionKey,
                extra = buildMap {
                    put("artist", artist)
                    put("track", track)
                },
            )
        }
        response
    }

    // API keys passed from the app module (loaded from BuildConfig/GitHub Secrets)
    @Volatile
    private var API_KEY = ""

    @Volatile
    private var SECRET = ""

    /**
     * Initialize LastFM with API credentials
     * @param apiKey LastFM API key
     * @param secret LastFM secret key
     */
    fun initialize(apiKey: String, secret: String) {
        API_KEY = apiKey
        SECRET = secret
    }

    fun isInitialized(): Boolean = API_KEY.isNotBlank() && SECRET.isNotBlank()

    const val DEFAULT_SCROBBLE_DELAY_PERCENT = 0.5f
    const val DEFAULT_SCROBBLE_MIN_SONG_DURATION = 30
    const val DEFAULT_SCROBBLE_DELAY_SECONDS = 180
}
