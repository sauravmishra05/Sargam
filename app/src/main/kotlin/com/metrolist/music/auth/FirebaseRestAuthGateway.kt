/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.util.network.UnresolvedAddressException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Ktor Firebase Authentication REST gateway for FOSS and Izzy builds.
 *
 * - Zero Firebase Android SDK or Google Play Services dependencies.
 * - Shares the exact same Firebase project and user accounts/UIDs as GMS via FIREBASE_WEB_API_KEY.
 * - Persists ID/refresh tokens only inside [FirebaseAuthTokenStore] (Android Keystore AES-256-GCM).
 * - Never creates anonymous accounts, never exposes raw Firebase error strings, and never logs
 *   passwords, API keys, ID tokens, refresh tokens, or full request URLs.
 */
class FirebaseRestAuthGateway(
    private val apiKey: String,
    private val tokenStore: FirebaseAuthTokenStore,
    private val httpClient: HttpClient = defaultHttpClient(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val identityToolkitBaseUrl: String = DEFAULT_IDENTITY_TOOLKIT_BASE_URL,
    private val secureTokenBaseUrl: String = DEFAULT_SECURE_TOKEN_BASE_URL,
) : SargamAuthGateway {
    override val capabilities: AuthCapabilities =
        AuthCapabilities(
            supportsEmailPassword = true,
            supportsGoogleSignIn = false,
            supportsAccountLinking = false,
        )

    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }

    private val authOperationMutex = Mutex()
    private val refreshMutex = Mutex()
    private val stateEpoch = AtomicLong(0L)
    private val listeners = CopyOnWriteArrayList<(AuthAccount?) -> Unit>()

    override fun currentAccount(): AuthAccount? = tokenStore.cachedAccount()

    override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
        listeners.add(onChanged)
    }

    /**
     * Loads and validates the encrypted session on startup, refreshing an expired ID token when needed.
     * Transient network failures preserve the stored session so offline launches do not log users out.
     */
    override suspend fun restoreSession(): AuthAccount? {
        val loaded = tokenStore.loadSession() ?: run {
            notifyListeners(null)
            return null
        }
        val account =
            if (loaded.isTokenExpired(clock())) {
                when (val refreshed = refreshIdToken()) {
                    is AuthGatewayResult.Success -> refreshed.account
                    is AuthGatewayResult.Failure -> {
                        if (refreshed.kind == AuthFailureKind.SESSION_REVOKED ||
                            refreshed.kind == AuthFailureKind.ACCOUNT_DISABLED
                        ) {
                            null
                        } else {
                            loaded.toAuthAccount().takeIf { it.isValidAuthenticatedSession }
                        }
                    }
                }
            } else {
                loaded.toAuthAccount().takeIf { it.isValidAuthenticatedSession }
            }
        notifyListeners(account)
        return account
    }

    override suspend fun signUpWithEmail(
        email: String,
        password: String,
    ): AuthGatewayResult {
        if (!hasApiKey()) {
            return configFailure()
        }
        if (email.isBlank() || password.isBlank()) {
            return AuthGatewayResult.Failure(
                kind = AuthFailureKind.INVALID_CREDENTIALS,
                message = "Invalid email or password.",
            )
        }
        return authOperationMutex.withLock {
            val epoch = stateEpoch.get()
            executeEmailPasswordRequest(
                endpoint = "$identityToolkitBaseUrl/accounts:signUp",
                email = email,
                password = password,
                isSignUp = true,
                expectedEpoch = epoch,
            )
        }
    }

    override suspend fun signInWithEmail(
        email: String,
        password: String,
    ): AuthGatewayResult {
        if (!hasApiKey()) {
            return configFailure()
        }
        if (email.isBlank() || password.isBlank()) {
            return AuthGatewayResult.Failure(
                kind = AuthFailureKind.INVALID_CREDENTIALS,
                message = "Invalid email or password.",
            )
        }
        return authOperationMutex.withLock {
            val epoch = stateEpoch.get()
            executeEmailPasswordRequest(
                endpoint = "$identityToolkitBaseUrl/accounts:signInWithPassword",
                email = email,
                password = password,
                isSignUp = false,
                expectedEpoch = epoch,
            )
        }
    }

    override suspend fun sendPasswordResetEmail(email: String): PasswordResetResult {
        if (!hasApiKey()) {
            return PasswordResetResult.Failure(
                kind = AuthFailureKind.CONFIGURATION,
                message = "Authentication is not configured for this build.",
            )
        }
        if (email.isBlank()) {
            return PasswordResetResult.Failure(
                kind = AuthFailureKind.INVALID_EMAIL,
                message = "Please enter a valid email address.",
            )
        }
        return try {
            val payload =
                json.encodeToString(
                    SendOobCodeRequest.serializer(),
                    SendOobCodeRequest(requestType = PASSWORD_RESET_REQUEST_TYPE, email = email),
                )
            val response =
                httpClient.post("$identityToolkitBaseUrl/accounts:sendOobCode") {
                    url { parameters.append("key", apiKey.trim()) }
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }
            if (response.status == HttpStatusCode.OK) {
                PasswordResetResult.Sent
            } else {
                val rawCode = extractErrorCode(response)
                // Prevent account enumeration if email enumeration protection is disabled server-side.
                if (normalizeErrorCode(rawCode) == "EMAIL_NOT_FOUND") {
                    PasswordResetResult.Sent
                } else {
                    val kind = mapFirebaseRestError(rawCode = rawCode, isSessionOperation = false)
                    Timber.tag(TAG).w("Password reset request failed (kind=%s)", kind)
                    PasswordResetResult.Failure(kind = kind, message = "Unable to send password reset email.")
                }
            }
        } catch (e: TimeoutCancellationException) {
            Timber.tag(TAG).w("Password reset timed out")
            PasswordResetResult.Failure(kind = AuthFailureKind.NETWORK, message = NETWORK_ERROR_MESSAGE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val kind = mapTransportException(e)
            Timber.tag(TAG).w("Password reset failed (type=%s, kind=%s)", e.javaClass.simpleName, kind)
            PasswordResetResult.Failure(kind = kind, message = GENERIC_AUTH_ERROR_MESSAGE)
        }
    }

    /**
     * Refreshes the persisted Firebase ID token using the stored refresh token.
     * Single-flight guarded so concurrent callers share one refresh cycle instead of issuing duplicates.
     */
    suspend fun refreshIdToken(force: Boolean = true): AuthGatewayResult {
        if (!hasApiKey()) {
            return configFailure()
        }
        return refreshMutex.withLock {
            val epoch = stateEpoch.get()
            val stored = tokenStore.cachedSession() ?: tokenStore.loadSession()
                ?: return@withLock AuthGatewayResult.Failure(
                    kind = AuthFailureKind.SESSION_REVOKED,
                    message = SESSION_EXPIRED_MESSAGE,
                )

            if (!force && !stored.isTokenExpired(clock())) {
                return@withLock AuthGatewayResult.Success(stored.toAuthAccount())
            }

            try {
                val response =
                    httpClient.submitForm(
                        url = "$secureTokenBaseUrl/token?key=${apiKey.trim()}",
                        formParameters =
                            parameters {
                                append("grant_type", "refresh_token")
                                append("refresh_token", stored.refreshToken)
                            },
                    )

                if (response.status != HttpStatusCode.OK) {
                    val kind =
                        mapFirebaseRestError(
                            rawCode = extractErrorCode(response),
                            isSessionOperation = true,
                        )
                    Timber.tag(TAG).w("Token refresh failed (kind=%s)", kind)
                    if (kind == AuthFailureKind.SESSION_REVOKED || kind == AuthFailureKind.ACCOUNT_DISABLED) {
                        clearSessionIfEpochMatches(epoch)
                    }
                    return@withLock AuthGatewayResult.Failure(kind = kind, message = GENERIC_AUTH_ERROR_MESSAGE)
                }

                val parsed =
                    json.decodeFromString(
                        RefreshTokenResponse.serializer(),
                        response.bodyAsText(),
                    )
                val uid = parsed.userId.orEmpty().trim()
                val newIdToken = parsed.idToken.orEmpty().trim()
                val newRefreshToken = parsed.refreshToken.orEmpty().trim().ifEmpty { stored.refreshToken }
                val expiresInSec = parsed.expiresIn.orEmpty().toLongOrNull() ?: DEFAULT_EXPIRES_IN_SECONDS

                if (uid.isEmpty() || newIdToken.isEmpty() || newRefreshToken.isEmpty() || uid != stored.uid) {
                    Timber.tag(TAG).w("Rejected invalid token refresh response")
                    clearSessionIfEpochMatches(epoch)
                    return@withLock AuthGatewayResult.Failure(
                        kind = AuthFailureKind.SESSION_REVOKED,
                        message = SESSION_EXPIRED_MESSAGE,
                    )
                }

                if (stateEpoch.get() != epoch) {
                    return@withLock AuthGatewayResult.Failure(
                        kind = AuthFailureKind.SESSION_REVOKED,
                        message = SESSION_EXPIRED_MESSAGE,
                    )
                }

                val updated =
                    stored.copy(
                        idToken = newIdToken,
                        refreshToken = newRefreshToken,
                        expiresAtEpochMs = clock() + (expiresInSec.coerceAtLeast(0L) * 1_000L),
                    )
                tokenStore.saveSession(updated)
                val account = updated.toAuthAccount()
                notifyListeners(account)
                AuthGatewayResult.Success(account)
            } catch (e: TimeoutCancellationException) {
                Timber.tag(TAG).w("Token refresh timed out")
                AuthGatewayResult.Failure(kind = AuthFailureKind.NETWORK, message = NETWORK_ERROR_MESSAGE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val kind = mapTransportException(e)
                Timber.tag(TAG).w("Token refresh failed (type=%s, kind=%s)", e.javaClass.simpleName, kind)
                AuthGatewayResult.Failure(kind = kind, message = GENERIC_AUTH_ERROR_MESSAGE)
            }
        }
    }

    /**
     * Fetches the current authenticated account profile from Firebase `accounts:lookup`.
     * Automatically attempts one token refresh if the current ID token is expired.
     */
    suspend fun fetchCurrentAccount(): AuthGatewayResult {
        if (!hasApiKey()) {
            return configFailure()
        }
        val stored = tokenStore.cachedSession() ?: tokenStore.loadSession()
            ?: return AuthGatewayResult.Failure(
                kind = AuthFailureKind.SESSION_REVOKED,
                message = SESSION_EXPIRED_MESSAGE,
            )
        val activeSession =
            if (stored.isTokenExpired(clock())) {
                when (val refreshed = refreshIdToken(force = true)) {
                    is AuthGatewayResult.Success -> tokenStore.cachedSession() ?: return refreshed
                    is AuthGatewayResult.Failure -> return refreshed
                }
            } else {
                stored
            }
        return lookupAccount(activeSession, allowRefreshRetry = true)
    }

    override suspend fun signInWithGoogle(idToken: String): AuthGatewayResult =
        AuthGatewayResult.Failure(
            kind = AuthFailureKind.CONFIGURATION,
            message = "Google Sign-In is not available in this build.",
        )

    override suspend fun linkGoogleCredential(idToken: String): AuthGatewayResult =
        AuthGatewayResult.Failure(
            kind = AuthFailureKind.CONFIGURATION,
            message = "Google account linking is not available in this build.",
        )

    override suspend fun signOut() {
        stateEpoch.incrementAndGet()
        tokenStore.clear()
        notifyListeners(null)
    }

    private suspend fun executeEmailPasswordRequest(
        endpoint: String,
        email: String,
        password: String,
        isSignUp: Boolean,
        expectedEpoch: Long,
    ): AuthGatewayResult =
        try {
            val payload =
                json.encodeToString(
                    EmailPasswordRequest.serializer(),
                    EmailPasswordRequest(email = email, password = password, returnSecureToken = true),
                )
            val response =
                httpClient.post(endpoint) {
                    url { parameters.append("key", apiKey.trim()) }
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }

            if (response.status != HttpStatusCode.OK) {
                val kind =
                    mapFirebaseRestError(
                        rawCode = extractErrorCode(response),
                        isSessionOperation = false,
                        isSignUp = isSignUp,
                    )
                Timber.tag(TAG).w("Email/password auth failed (signUp=%s, kind=%s)", isSignUp, kind)
                AuthGatewayResult.Failure(kind = kind, message = GENERIC_AUTH_ERROR_MESSAGE)
            } else {
                val parsed =
                    json.decodeFromString(
                        EmailPasswordResponse.serializer(),
                        response.bodyAsText(),
                    )
                val uid = parsed.localId.orEmpty().trim()
                val idToken = parsed.idToken.orEmpty().trim()
                val refreshToken = parsed.refreshToken.orEmpty().trim()
                val expiresInSec = parsed.expiresIn.orEmpty().toLongOrNull() ?: DEFAULT_EXPIRES_IN_SECONDS
                if (uid.isEmpty() || idToken.isEmpty() || refreshToken.isEmpty()) {
                    Timber.tag(TAG).w("Rejected incomplete email/password auth response")
                    AuthGatewayResult.Failure(kind = AuthFailureKind.GENERAL, message = GENERIC_AUTH_ERROR_MESSAGE)
                } else if (stateEpoch.get() != expectedEpoch) {
                    AuthGatewayResult.Failure(kind = AuthFailureKind.SESSION_REVOKED, message = SESSION_EXPIRED_MESSAGE)
                } else {
                    val session =
                        StoredFirebaseSession(
                            uid = uid,
                            email = parsed.email?.trim()?.takeIf { it.isNotEmpty() } ?: email.trim(),
                            idToken = idToken,
                            refreshToken = refreshToken,
                            expiresAtEpochMs = clock() + (expiresInSec.coerceAtLeast(0L) * 1_000L),
                            providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                        )
                    tokenStore.saveSession(session)
                    val account = session.toAuthAccount()
                    notifyListeners(account)
                    AuthGatewayResult.Success(account)
                }
            }
        } catch (e: TimeoutCancellationException) {
            Timber.tag(TAG).w("Email/password auth timed out (signUp=%s)", isSignUp)
            AuthGatewayResult.Failure(kind = AuthFailureKind.NETWORK, message = NETWORK_ERROR_MESSAGE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val kind = mapTransportException(e)
            Timber.tag(TAG).w("Email/password auth failed (signUp=%s, type=%s, kind=%s)", isSignUp, e.javaClass.simpleName, kind)
            AuthGatewayResult.Failure(kind = kind, message = GENERIC_AUTH_ERROR_MESSAGE)
        }

    private suspend fun lookupAccount(
        session: StoredFirebaseSession,
        allowRefreshRetry: Boolean,
    ): AuthGatewayResult {
        val epoch = stateEpoch.get()
        return try {
            val payload =
                json.encodeToString(
                    LookupAccountRequest.serializer(),
                    LookupAccountRequest(idToken = session.idToken),
                )
            val response =
                httpClient.post("$identityToolkitBaseUrl/accounts:lookup") {
                    url { parameters.append("key", apiKey.trim()) }
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }

            if (response.status != HttpStatusCode.OK) {
                val rawCode = extractErrorCode(response)
                val normalized = normalizeErrorCode(rawCode)
                if (allowRefreshRetry && (normalized == "TOKEN_EXPIRED" || normalized == "INVALID_ID_TOKEN")) {
                    return when (val refreshed = refreshIdToken(force = true)) {
                        is AuthGatewayResult.Success -> {
                            val updatedSession = tokenStore.cachedSession() ?: return refreshed
                            lookupAccount(updatedSession, allowRefreshRetry = false)
                        }
                        is AuthGatewayResult.Failure -> refreshed
                    }
                }
                val kind = mapFirebaseRestError(rawCode = rawCode, isSessionOperation = true)
                if (kind == AuthFailureKind.SESSION_REVOKED || kind == AuthFailureKind.ACCOUNT_DISABLED) {
                    clearSessionIfEpochMatches(epoch)
                }
                return AuthGatewayResult.Failure(kind = kind, message = GENERIC_AUTH_ERROR_MESSAGE)
            }

            val parsed =
                json.decodeFromString(
                    LookupAccountResponse.serializer(),
                    response.bodyAsText(),
                )
            val user = parsed.users?.firstOrNull()
            val uid = user?.localId.orEmpty().trim()
            if (user == null || uid.isEmpty()) {
                clearSessionIfEpochMatches(epoch)
                return AuthGatewayResult.Failure(
                    kind = AuthFailureKind.SESSION_REVOKED,
                    message = SESSION_EXPIRED_MESSAGE,
                )
            }
            if (user.disabled == true) {
                clearSessionIfEpochMatches(epoch)
                return AuthGatewayResult.Failure(
                    kind = AuthFailureKind.ACCOUNT_DISABLED,
                    message = GENERIC_AUTH_ERROR_MESSAGE,
                )
            }
            val providers =
                FirebaseAuthTokenStore.normalizeProviderIds(
                    user.providerUserInfo.orEmpty().mapNotNull { it.providerId },
                )
            val account =
                AuthAccount(
                    uid = uid,
                    email = user.email?.trim()?.takeIf { it.isNotEmpty() } ?: session.email,
                    displayName = user.displayName?.trim()?.takeIf { it.isNotEmpty() },
                    photoUrl = user.photoUrl?.trim()?.takeIf { it.isNotEmpty() },
                    providerIds = providers,
                    isAnonymous = false,
                )
            if (!account.isValidAuthenticatedSession) {
                clearSessionIfEpochMatches(epoch)
                return AuthGatewayResult.Failure(
                    kind = AuthFailureKind.INVALID_CREDENTIALS,
                    message = GENERIC_AUTH_ERROR_MESSAGE,
                )
            }
            if (stateEpoch.get() == epoch) {
                val updated =
                    session.copy(
                        uid = account.uid,
                        email = account.email,
                        providerIds = account.providerIds,
                    )
                tokenStore.saveSession(updated)
                notifyListeners(account)
            }
            AuthGatewayResult.Success(account)
        } catch (e: TimeoutCancellationException) {
            Timber.tag(TAG).w("Account lookup timed out")
            AuthGatewayResult.Failure(kind = AuthFailureKind.NETWORK, message = NETWORK_ERROR_MESSAGE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val kind = mapTransportException(e)
            Timber.tag(TAG).w("Account lookup failed (type=%s, kind=%s)", e.javaClass.simpleName, kind)
            AuthGatewayResult.Failure(kind = kind, message = GENERIC_AUTH_ERROR_MESSAGE)
        }
    }

    private suspend fun clearSessionIfEpochMatches(epoch: Long) {
        if (stateEpoch.get() == epoch) {
            tokenStore.clear()
            notifyListeners(null)
        }
    }

    private fun notifyListeners(account: AuthAccount?) {
        listeners.forEach { listener ->
            runCatching { listener(account) }
                .onFailure { e ->
                    Timber.tag(TAG).w("Auth listener error (type=%s)", e.javaClass.simpleName)
                }
        }
    }

    private fun hasApiKey(): Boolean = apiKey.isNotBlank()

    private fun configFailure(): AuthGatewayResult.Failure {
        Timber.tag(TAG).w("FIREBASE_WEB_API_KEY is missing; REST auth is unavailable")
        return AuthGatewayResult.Failure(
            kind = AuthFailureKind.CONFIGURATION,
            message = "Authentication is not configured for this build.",
        )
    }

    private suspend fun extractErrorCode(response: HttpResponse): String? =
        runCatching {
            val body = response.bodyAsText()
            if (body.isBlank()) return@runCatching null
            json.decodeFromString(FirebaseRestErrorEnvelope.serializer(), body).error?.message
        }.getOrNull()

    private fun mapTransportException(e: Exception): AuthFailureKind =
        when (e) {
            is HttpRequestTimeoutException,
            is ConnectTimeoutException,
            is SocketTimeoutException,
            is UnresolvedAddressException,
            is IOException,
            -> AuthFailureKind.NETWORK
            else -> AuthFailureKind.GENERAL
        }

    @Serializable
    private data class EmailPasswordRequest(
        val email: String,
        val password: String,
        val returnSecureToken: Boolean = true,
    )

    @Serializable
    private data class EmailPasswordResponse(
        val localId: String? = null,
        val email: String? = null,
        val idToken: String? = null,
        val refreshToken: String? = null,
        val expiresIn: String? = null,
    )

    @Serializable
    private data class SendOobCodeRequest(
        val requestType: String,
        val email: String,
    )

    @Serializable
    private data class RefreshTokenResponse(
        @SerialName("user_id") val userId: String? = null,
        @SerialName("id_token") val idToken: String? = null,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("expires_in") val expiresIn: String? = null,
    )

    @Serializable
    private data class LookupAccountRequest(
        val idToken: String,
    )

    @Serializable
    private data class LookupAccountResponse(
        val users: List<LookupAccountUser>? = null,
    )

    @Serializable
    private data class LookupAccountUser(
        val localId: String? = null,
        val email: String? = null,
        val displayName: String? = null,
        val photoUrl: String? = null,
        val disabled: Boolean? = null,
        val providerUserInfo: List<ProviderUserInfo>? = null,
    )

    @Serializable
    private data class ProviderUserInfo(
        val providerId: String? = null,
    )

    @Serializable
    private data class FirebaseRestErrorEnvelope(
        val error: FirebaseRestErrorBody? = null,
    )

    @Serializable
    private data class FirebaseRestErrorBody(
        val message: String? = null,
    )

    companion object {
        private const val TAG = "FirebaseRestAuth"
        const val DEFAULT_IDENTITY_TOOLKIT_BASE_URL = "https://identitytoolkit.googleapis.com/v1"
        const val DEFAULT_SECURE_TOKEN_BASE_URL = "https://securetoken.googleapis.com/v1"
        private const val PASSWORD_RESET_REQUEST_TYPE = "PASSWORD_RESET"
        private const val DEFAULT_EXPIRES_IN_SECONDS = 3600L
        private const val REQUEST_TIMEOUT_MS = 15_000L

        private const val GENERIC_AUTH_ERROR_MESSAGE = "Authentication failed. Please try again."
        private const val NETWORK_ERROR_MESSAGE = "Network error. Please check your connection and try again."
        private const val SESSION_EXPIRED_MESSAGE = "Your session has expired. Please sign in again."

        internal fun defaultHttpClient(): HttpClient =
            HttpClient(CIO) {
                expectSuccess = false
                install(HttpTimeout) {
                    requestTimeoutMillis = REQUEST_TIMEOUT_MS
                    connectTimeoutMillis = REQUEST_TIMEOUT_MS
                    socketTimeoutMillis = REQUEST_TIMEOUT_MS
                }
            }

        internal fun normalizeErrorCode(rawCode: String?): String =
            rawCode?.substringBefore(':')?.trim()?.uppercase().orEmpty()

        internal fun mapFirebaseRestError(
            rawCode: String?,
            isSessionOperation: Boolean = false,
            isSignUp: Boolean = false,
        ): AuthFailureKind =
            when (normalizeErrorCode(rawCode)) {
                "EMAIL_EXISTS" -> AuthFailureKind.EMAIL_ALREADY_IN_USE
                "INVALID_EMAIL",
                "MISSING_EMAIL",
                -> AuthFailureKind.INVALID_EMAIL
                "WEAK_PASSWORD" -> AuthFailureKind.WEAK_PASSWORD
                "EMAIL_NOT_FOUND",
                "INVALID_PASSWORD",
                "INVALID_LOGIN_CREDENTIALS",
                "MISSING_PASSWORD",
                "INVALID_CREDENTIAL",
                -> AuthFailureKind.INVALID_CREDENTIALS
                "USER_NOT_FOUND" ->
                    if (isSessionOperation) {
                        AuthFailureKind.SESSION_REVOKED
                    } else {
                        AuthFailureKind.INVALID_CREDENTIALS
                    }
                "USER_DISABLED" -> AuthFailureKind.ACCOUNT_DISABLED
                "TOKEN_EXPIRED",
                "INVALID_REFRESH_TOKEN",
                "INVALID_ID_TOKEN",
                "MISSING_REFRESH_TOKEN",
                -> AuthFailureKind.SESSION_REVOKED
                "CREDENTIAL_TOO_OLD_LOGIN_AGAIN" -> AuthFailureKind.RECENT_LOGIN_REQUIRED
                "TOO_MANY_ATTEMPTS_TRY_LATER",
                "QUOTA_EXCEEDED",
                "RESET_PASSWORD_EXCEED_LIMIT",
                -> AuthFailureKind.RATE_LIMITED
                "OPERATION_NOT_ALLOWED",
                "PASSWORD_LOGIN_DISABLED",
                -> AuthFailureKind.OPERATION_NOT_ALLOWED
                "ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL" -> AuthFailureKind.USER_COLLISION
                "API_KEY_INVALID",
                "INVALID_API_KEY",
                "KEY_NOT_FOUND",
                "APP_NOT_AUTHORIZED",
                "MISSING_APP_CREDENTIAL",
                "PROJECT_NOT_FOUND",
                "INVALID_APP_CREDENTIAL",
                -> AuthFailureKind.CONFIGURATION
                "EMAIL_ALREADY_IN_USE" ->
                    if (isSignUp) AuthFailureKind.EMAIL_ALREADY_IN_USE else AuthFailureKind.USER_COLLISION
                else -> AuthFailureKind.GENERAL
            }
    }
}
