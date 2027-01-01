/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class AuthCapabilities(
    val supportsEmailPassword: Boolean,
    val supportsGoogleSignIn: Boolean,
    val supportsAccountLinking: Boolean,
)

sealed interface AuthUiState {
    data object Idle : AuthUiState

    data object Submitting : AuthUiState

    data class Authenticated(
        val uid: String,
        val displayLabel: String,
        val providerIds: Set<String>,
    ) : AuthUiState

    data object PasswordResetSent : AuthUiState

    data class Error(
        val kind: AuthFailureKind,
        val message: String,
        val isNetworkError: Boolean = (kind == AuthFailureKind.NETWORK),
    ) : AuthUiState

    val isInProgress: Boolean
        get() = this is Submitting
}

sealed interface PasswordResetResult {
    data object Sent : PasswordResetResult

    data class Failure(
        val kind: AuthFailureKind,
        val message: String = "",
    ) : PasswordResetResult
}

/**
 * Flavor-agnostic authentication gateway contract.
 * Implementations live in flavor source sets (Ktor REST for FOSS/Izzy, Firebase SDK for GMS).
 * No Firebase SDK or Google Play Services types may appear in this contract.
 */
interface SargamAuthGateway {
    val capabilities: AuthCapabilities

    fun currentAccount(): AuthAccount?

    suspend fun restoreSession(): AuthAccount? = currentAccount()

    fun observeAuthState(onChanged: (AuthAccount?) -> Unit)

    suspend fun signUpWithEmail(
        email: String,
        password: String,
    ): AuthGatewayResult

    suspend fun signInWithEmail(
        email: String,
        password: String,
    ): AuthGatewayResult

    suspend fun sendPasswordResetEmail(email: String): PasswordResetResult

    suspend fun signInWithGoogle(idToken: String): AuthGatewayResult

    suspend fun linkGoogleCredential(idToken: String): AuthGatewayResult

    suspend fun signOut()
}

/**
 * Shared authentication domain repository enforcing:
 * - No guest or anonymous sessions.
 * - Non-blank UID and supported provider validation (`password` or `google.com`).
 * - Single-flight submission protection.
 * - Sanitized user-facing error messages (never forwarding raw backend/SDK exception text).
 * - Separation of transient network errors from genuine auth/session revocation failures.
 * - No silent email-based account merging; account linking requires an authenticated session.
 */
class SargamAuthRepository(
    private val gateway: SargamAuthGateway,
) {
    val capabilities: AuthCapabilities
        get() = gateway.capabilities

    private val _authState = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private val _currentAccount = MutableStateFlow<AuthAccount?>(null)
    val currentAccount: StateFlow<AuthAccount?> = _currentAccount.asStateFlow()

    val isLoggedIn: Boolean
        get() = _currentAccount.value != null

    val currentUid: String?
        get() = _currentAccount.value?.uid

    private val requestInProgress = AtomicBoolean(false)
    private val sessionEpoch = AtomicLong(0L)
    private val stateLock = Any()
    private val signOutMutex = Mutex()
    private val restoreMutex = Mutex()

    init {
        runCatching {
            val initial = gateway.currentAccount()
            updateSessionAccount(initial, signOutInvalid = true)
            gateway.observeAuthState { account ->
                updateSessionAccount(account, signOutInvalid = true)
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            Timber.tag(TAG).w("Auth gateway initialization failed (kind=%s)", e.javaClass.simpleName)
        }
    }

    /**
     * Restores and validates any persisted authenticated session via the gateway.
     * Single-flight guarded and epoch-checked so a concurrent [signOut] cannot be resurrected.
     * Transient network errors inside the gateway preserve valid offline sessions.
     */
    suspend fun restoreSession(): AuthAccount? =
        restoreMutex.withLock {
            val startEpoch = synchronized(stateLock) { sessionEpoch.get() }
            val restored =
                try {
                    gateway.restoreSession()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Session restoration failed (type=%s)", e.javaClass.simpleName)
                    return@withLock _currentAccount.value?.takeIf { it.isValidAuthenticatedSession }
                }

            val valid = restored?.takeIf { it.isValidAuthenticatedSession }
            val shouldClearStale =
                synchronized(stateLock) {
                    if (sessionEpoch.get() != startEpoch) {
                        valid != null
                    } else {
                        _currentAccount.value = valid
                        if (valid != null && !requestInProgress.get()) {
                            _authState.value =
                                AuthUiState.Authenticated(
                                    uid = valid.uid,
                                    displayLabel = valid.displayLabel,
                                    providerIds = valid.providerIds,
                                )
                        } else if (valid == null && _authState.value is AuthUiState.Authenticated) {
                            _authState.value = AuthUiState.Idle
                        }
                        false
                    }
                }
            if (shouldClearStale) {
                safeRejectInvalidSession()
                return@withLock null
            }
            if (restored != null && valid == null) {
                Timber.tag(TAG).w(
                    "Rejected invalid restored session (anonymous=%s, blankUid=%s)",
                    restored.isAnonymous,
                    restored.uid.isBlank(),
                )
                safeRejectInvalidSession()
                return@withLock null
            }
            valid
        }

    suspend fun signUpWithEmail(
        email: String,
        password: String,
    ): AuthUiState {
        if (!capabilities.supportsEmailPassword) {
            return publishError(AuthFailureKind.CONFIGURATION)
        }
        val normalizedEmail = validateEmail(email)
            ?: return publishError(AuthFailureKind.INVALID_EMAIL)
        if (password.length < MIN_PASSWORD_LENGTH) {
            return publishError(AuthFailureKind.WEAK_PASSWORD)
        }
        return runSingleFlight { startEpoch ->
            if (_currentAccount.value != null) {
                return@runSingleFlight publishErrorIfEpochMatches(
                    startEpoch = startEpoch,
                    kind = AuthFailureKind.USER_COLLISION,
                    overrideMessage = ALREADY_SIGNED_IN_MESSAGE,
                )
            }
            handleAuthResult(
                result = gateway.signUpWithEmail(normalizedEmail, password),
                startEpoch = startEpoch,
            )
        }
    }

    suspend fun signInWithEmail(
        email: String,
        password: String,
    ): AuthUiState {
        if (!capabilities.supportsEmailPassword) {
            return publishError(AuthFailureKind.CONFIGURATION)
        }
        val normalizedEmail = validateEmail(email)
            ?: return publishError(AuthFailureKind.INVALID_EMAIL)
        if (password.isEmpty()) {
            return publishError(AuthFailureKind.INVALID_CREDENTIALS)
        }
        return runSingleFlight { startEpoch ->
            if (_currentAccount.value != null) {
                return@runSingleFlight publishErrorIfEpochMatches(
                    startEpoch = startEpoch,
                    kind = AuthFailureKind.USER_COLLISION,
                    overrideMessage = ALREADY_SIGNED_IN_MESSAGE,
                )
            }
            handleAuthResult(
                result = gateway.signInWithEmail(normalizedEmail, password),
                startEpoch = startEpoch,
            )
        }
    }

    suspend fun sendPasswordResetEmail(email: String): AuthUiState {
        if (!capabilities.supportsEmailPassword) {
            return publishError(AuthFailureKind.CONFIGURATION)
        }
        val normalizedEmail = validateEmail(email)
            ?: return publishError(AuthFailureKind.INVALID_EMAIL)
        return runSingleFlight { startEpoch ->
            when (val result = gateway.sendPasswordResetEmail(normalizedEmail)) {
                PasswordResetResult.Sent -> {
                    synchronized(stateLock) {
                        if (sessionEpoch.get() != startEpoch) {
                            AuthUiState.Idle
                        } else {
                            AuthUiState.PasswordResetSent.also { _authState.value = it }
                        }
                    }
                }
                is PasswordResetResult.Failure -> {
                    publishErrorIfEpochMatches(startEpoch = startEpoch, kind = result.kind)
                }
            }
        }
    }

    suspend fun signInWithGoogle(idToken: String): AuthUiState {
        if (!capabilities.supportsGoogleSignIn) {
            return publishError(AuthFailureKind.CONFIGURATION)
        }
        val trimmedToken = idToken.trim()
        if (trimmedToken.isEmpty()) {
            return publishError(AuthFailureKind.INVALID_CREDENTIALS)
        }
        return runSingleFlight { startEpoch ->
            if (_currentAccount.value != null) {
                return@runSingleFlight publishErrorIfEpochMatches(
                    startEpoch = startEpoch,
                    kind = AuthFailureKind.USER_COLLISION,
                    overrideMessage = ALREADY_SIGNED_IN_MESSAGE,
                )
            }
            handleAuthResult(
                result = gateway.signInWithGoogle(trimmedToken),
                startEpoch = startEpoch,
            )
        }
    }

    suspend fun linkGoogleAccount(idToken: String): AuthUiState {
        if (!capabilities.supportsGoogleSignIn || !capabilities.supportsAccountLinking) {
            return publishError(AuthFailureKind.CONFIGURATION)
        }
        val trimmedToken = idToken.trim()
        if (trimmedToken.isEmpty()) {
            return publishError(AuthFailureKind.INVALID_CREDENTIALS)
        }
        return runSingleFlight { startEpoch ->
            val activeAccount = _currentAccount.value
            if (activeAccount == null) {
                return@runSingleFlight publishErrorIfEpochMatches(
                    startEpoch = startEpoch,
                    kind = AuthFailureKind.RECENT_LOGIN_REQUIRED,
                )
            }
            val result = gateway.linkGoogleCredential(trimmedToken)
            handleAuthResult(
                result = result,
                startEpoch = startEpoch,
                expectedExistingUid = activeAccount.uid,
            )
        }
    }

    suspend fun signOut() {
        // Bump epoch and clear visible state immediately without resetting requestInProgress,
        // so any in-flight request still owns its lock and cannot resurrect a logged-out session.
        synchronized(stateLock) {
            sessionEpoch.incrementAndGet()
            _currentAccount.value = null
            _authState.value = AuthUiState.Idle
        }
        signOutMutex.withLock {
            try {
                gateway.signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w("Sign-out gateway error (type=%s)", e.javaClass.simpleName)
            } finally {
                synchronized(stateLock) {
                    _currentAccount.value = null
                    _authState.value = AuthUiState.Idle
                }
            }
        }
    }

    fun clearTransientState() {
        if (requestInProgress.get()) return
        synchronized(stateLock) {
            val current = _authState.value
            if (current is AuthUiState.Error || current is AuthUiState.PasswordResetSent) {
                _authState.value = AuthUiState.Idle
            }
        }
    }

    private suspend fun runSingleFlight(block: suspend (startEpoch: Long) -> AuthUiState): AuthUiState {
        if (!requestInProgress.compareAndSet(false, true)) {
            Timber.tag(TAG).d("Ignoring duplicate auth request while another request is in progress")
            return AuthUiState.Submitting
        }
        val startEpoch = synchronized(stateLock) {
            _authState.value = AuthUiState.Submitting
            sessionEpoch.get()
        }
        return try {
            block(startEpoch)
        } catch (e: CancellationException) {
            synchronized(stateLock) {
                if (sessionEpoch.get() == startEpoch && _authState.value is AuthUiState.Submitting) {
                    _authState.value = AuthUiState.Idle
                }
            }
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).e("Unexpected auth exception (type=%s)", e.javaClass.simpleName)
            publishErrorIfEpochMatches(startEpoch = startEpoch, kind = AuthFailureKind.GENERAL)
        } finally {
            requestInProgress.set(false)
        }
    }

    private suspend fun handleAuthResult(
        result: AuthGatewayResult,
        startEpoch: Long,
        expectedExistingUid: String? = null,
    ): AuthUiState =
        when (result) {
            is AuthGatewayResult.Success -> {
                val account = result.account
                if (!account.isValidAuthenticatedSession) {
                    Timber.tag(TAG).w(
                        "Rejected invalid auth session (anonymous=%s, blankUid=%s, providers=%d)",
                        account.isAnonymous,
                        account.uid.isBlank(),
                        account.providerIds.size,
                    )
                    safeRejectInvalidSession()
                    publishErrorIfEpochMatches(startEpoch = startEpoch, kind = AuthFailureKind.INVALID_CREDENTIALS)
                } else if (expectedExistingUid != null && account.uid != expectedExistingUid) {
                    // Prevent silent account swap/takeover during linking.
                    Timber.tag(TAG).e("Rejected account-link result with mismatched UID")
                    publishErrorIfEpochMatches(startEpoch = startEpoch, kind = AuthFailureKind.USER_COLLISION)
                } else {
                    val staleDueToSignOut =
                        synchronized(stateLock) {
                            if (sessionEpoch.get() != startEpoch) {
                                true
                            } else {
                                _currentAccount.value = account
                                _authState.value =
                                    AuthUiState.Authenticated(
                                        uid = account.uid,
                                        displayLabel = account.displayLabel,
                                        providerIds = account.providerIds,
                                    )
                                false
                            }
                        }
                    if (staleDueToSignOut) {
                        Timber.tag(TAG).d("Discarded stale auth success after concurrent signOut")
                        safeRejectInvalidSession()
                        AuthUiState.Idle
                    } else {
                        _authState.value
                    }
                }
            }

            is AuthGatewayResult.Failure -> {
                when (result.kind) {
                    AuthFailureKind.SESSION_REVOKED,
                    AuthFailureKind.ACCOUNT_DISABLED,
                    -> {
                        safeRejectInvalidSession()
                    }
                    else -> {
                        // Transient NETWORK and form validation errors must NOT drop an existing session.
                    }
                }
                Timber.tag(TAG).w("Authentication failed (kind=%s)", result.kind)
                publishErrorIfEpochMatches(startEpoch = startEpoch, kind = result.kind)
            }
        }

    private fun updateSessionAccount(
        account: AuthAccount?,
        signOutInvalid: Boolean,
    ) {
        synchronized(stateLock) {
            if (account == null) {
                _currentAccount.value = null
                if (_authState.value is AuthUiState.Authenticated) {
                    _authState.value = AuthUiState.Idle
                }
                return
            }
            if (!account.isValidAuthenticatedSession) {
                Timber.tag(TAG).w(
                    "Ignoring unsupported/anonymous/blank-UID auth session (anonymous=%s, blankUid=%s)",
                    account.isAnonymous,
                    account.uid.isBlank(),
                )
                _currentAccount.value = null
                if (_authState.value is AuthUiState.Authenticated) {
                    _authState.value = AuthUiState.Idle
                }
                if (signOutInvalid) {
                    // Note: gateway.signOut() is suspend; state is immediately cleared locally.
                    Timber.tag(TAG).d("Cleared invalid session locally")
                }
                return
            }
            _currentAccount.value = account
        }
    }

    private suspend fun safeRejectInvalidSession() {
        synchronized(stateLock) {
            _currentAccount.value = null
        }
        try {
            gateway.signOut()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w("Failed signing out rejected session (type=%s)", e.javaClass.simpleName)
        }
    }

    private fun publishErrorIfEpochMatches(
        startEpoch: Long,
        kind: AuthFailureKind,
        overrideMessage: String? = null,
    ): AuthUiState =
        synchronized(stateLock) {
            if (sessionEpoch.get() != startEpoch) {
                AuthUiState.Idle
            } else {
                publishErrorLocked(kind = kind, overrideMessage = overrideMessage)
            }
        }

    private fun publishError(
        kind: AuthFailureKind,
        overrideMessage: String? = null,
    ): AuthUiState.Error =
        synchronized(stateLock) {
            publishErrorLocked(kind = kind, overrideMessage = overrideMessage)
        }

    private fun publishErrorLocked(
        kind: AuthFailureKind,
        overrideMessage: String? = null,
    ): AuthUiState.Error {
        val state =
            AuthUiState.Error(
                kind = kind,
                message = overrideMessage ?: sanitizeFailureMessage(kind),
                isNetworkError = (kind == AuthFailureKind.NETWORK),
            )
        _authState.value = state
        return state
    }

    companion object {
        private const val TAG = "SargamAuth"
        internal const val MIN_PASSWORD_LENGTH = 6
        internal const val ALREADY_SIGNED_IN_MESSAGE =
            "Already signed in. Sign out first to switch accounts."

        private val SIMPLE_EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

        internal fun validateEmail(rawEmail: String): String? {
            val trimmed = rawEmail.trim()
            return trimmed.takeIf { it.isNotEmpty() && SIMPLE_EMAIL_REGEX.matches(it) }
        }

        internal fun sanitizeFailureMessage(kind: AuthFailureKind): String =
            when (kind) {
                AuthFailureKind.USER_COLLISION ->
                    "This email or sign-in method belongs to another account. Sign in with your existing method first to link accounts."
                AuthFailureKind.EMAIL_ALREADY_IN_USE ->
                    "Unable to create account with this email. Try logging in or resetting your password."
                AuthFailureKind.INVALID_CREDENTIALS ->
                    "Invalid email or password."
                AuthFailureKind.INVALID_EMAIL ->
                    "Please enter a valid email address."
                AuthFailureKind.WEAK_PASSWORD ->
                    "Password must be at least $MIN_PASSWORD_LENGTH characters."
                AuthFailureKind.ACCOUNT_DISABLED ->
                    "This account has been disabled."
                AuthFailureKind.SESSION_REVOKED ->
                    "Your session has expired. Please sign in again."
                AuthFailureKind.RATE_LIMITED ->
                    "Too many attempts. Please wait a moment and try again."
                AuthFailureKind.OPERATION_NOT_ALLOWED ->
                    "This sign-in method is currently unavailable."
                AuthFailureKind.NETWORK ->
                    "Network error. Please check your connection and try again."
                AuthFailureKind.RECENT_LOGIN_REQUIRED ->
                    "Please sign in again to continue."
                AuthFailureKind.CONFIGURATION ->
                    "This authentication method is not available in this build."
                AuthFailureKind.GENERAL ->
                    "Authentication failed. Please try again."
            }
    }
}
