/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

const val GOOGLE_AUTH_PROVIDER_ID = "google.com"
const val PASSWORD_AUTH_PROVIDER_ID = "password"

sealed class GoogleAuthState {
    object Idle : GoogleAuthState()
    object SigningIn : GoogleAuthState()
    data class Success(
        val displayLabel: String,
        val uid: String,
    ) : GoogleAuthState()
    data class Error(val message: String) : GoogleAuthState()

    val isInProgress: Boolean
        get() = this is SigningIn
}

data class AuthAccount(
    val uid: String,
    val email: String? = null,
    val displayName: String? = null,
    val photoUrl: String? = null,
    val providerIds: Set<String> = emptySet(),
    val isAnonymous: Boolean = false,
) {
    val hasGoogleProvider: Boolean
        get() = GOOGLE_AUTH_PROVIDER_ID in providerIds

    val hasPasswordProvider: Boolean
        get() = PASSWORD_AUTH_PROVIDER_ID in providerIds

    val isValidGoogleSession: Boolean
        get() = !isAnonymous && uid.isNotBlank() && hasGoogleProvider

    val isValidAuthenticatedSession: Boolean
        get() = !isAnonymous && uid.isNotBlank() && (hasPasswordProvider || hasGoogleProvider)

    val displayLabel: String
        get() = email?.takeIf { it.isNotBlank() }
            ?: displayName?.takeIf { it.isNotBlank() }
            ?: if (hasGoogleProvider) "Google Account" else "Sargam Account"
}

enum class AuthFailureKind {
    USER_COLLISION,
    EMAIL_ALREADY_IN_USE,
    INVALID_CREDENTIALS,
    INVALID_EMAIL,
    WEAK_PASSWORD,
    ACCOUNT_DISABLED,
    SESSION_REVOKED,
    RATE_LIMITED,
    OPERATION_NOT_ALLOWED,
    NETWORK,
    RECENT_LOGIN_REQUIRED,
    CONFIGURATION,
    GENERAL,
}

sealed class AuthGatewayResult {
    data class Success(val account: AuthAccount) : AuthGatewayResult()
    data class Failure(
        val kind: AuthFailureKind,
        val message: String,
    ) : AuthGatewayResult()
}

internal interface AuthCredentialRef

internal data class GoogleIdTokenCredentialRef(
    val idToken: String,
) : AuthCredentialRef

internal interface FirebaseAuthGateway {
    val isAvailable: Boolean
        get() = true

    fun currentAccount(): AuthAccount?

    fun observeAuthState(onChanged: (AuthAccount?) -> Unit)

    fun createGoogleCredential(idToken: String): AuthCredentialRef

    fun signInWithCredential(
        credential: AuthCredentialRef,
        onComplete: (AuthGatewayResult) -> Unit,
    )

    fun signOut()
}

@Singleton
class GoogleAuthRepository internal constructor(
    private val gateway: FirebaseAuthGateway,
) {
    @Inject
    constructor() : this(PlatformAuthGatewayFactory.create())

    private val _authState = MutableStateFlow<GoogleAuthState>(GoogleAuthState.Idle)
    val authState: StateFlow<GoogleAuthState> = _authState.asStateFlow()

    private val _currentAccount = MutableStateFlow<AuthAccount?>(null)
    val currentAccount: StateFlow<AuthAccount?> = _currentAccount.asStateFlow()

    val currentUser: StateFlow<AuthAccount?>
        get() = currentAccount

    val isAvailable: Boolean
        get() = gateway.isAvailable

    private val credentialSubmissionInProgress = AtomicBoolean(false)
    private val googleInteractiveFlowInProgress = AtomicBoolean(false)

    init {
        if (gateway.isAvailable) {
            runCatching {
                val initialAccount = gateway.currentAccount()
                updateSessionAccount(initialAccount)
                gateway.observeAuthState { account ->
                    updateSessionAccount(account)
                }
            }.onFailure { e ->
                Timber.w(e, "Firebase Auth not available or google-services missing")
            }
        }
    }

    val isLoggedIn: Boolean
        get() = _currentAccount.value != null

    val userId: String?
        get() = _currentAccount.value?.uid

    val userDisplayLabel: String?
        get() = _currentAccount.value?.displayLabel

    private fun updateSessionAccount(account: AuthAccount?) {
        val validAccount = account?.takeIf { it.isValidGoogleSession }
        if (account != null && validAccount == null) {
            Timber.tag(TAG).w("Ignoring non-Google or anonymous Firebase session (uid=${account.uid}); signing out")
            runCatching { gateway.signOut() }
        }
        _currentAccount.value = validAccount
    }

    /**
     * Marks the interactive Google Identity picker flow as started so duplicate clicks are ignored.
     * Returns `true` if this caller acquired the flow lock, `false` if sign-in is already active.
     */
    fun beginGoogleSignIn(): Boolean {
        if (!gateway.isAvailable) {
            _authState.value = GoogleAuthState.Error(UNAVAILABLE_MESSAGE)
            return false
        }
        if (credentialSubmissionInProgress.get() ||
            !googleInteractiveFlowInProgress.compareAndSet(false, true)
        ) {
            Timber.tag(TAG).d("Ignoring duplicate Google Sign-In request while authentication is in progress")
            return false
        }
        _authState.value = GoogleAuthState.SigningIn
        return true
    }

    fun onGoogleSignInCancelled() {
        googleInteractiveFlowInProgress.set(false)
        if (!credentialSubmissionInProgress.get() && _authState.value is GoogleAuthState.SigningIn) {
            _authState.value = GoogleAuthState.Idle
        }
        Timber.tag(TAG).d("Google Sign-In cancelled by user")
    }

    fun onGoogleSignInClientError(message: String) {
        googleInteractiveFlowInProgress.set(false)
        credentialSubmissionInProgress.set(false)
        _authState.value = GoogleAuthState.Error(
            message.ifBlank { "Google Sign-In failed. Please try again." },
        )
    }

    fun signInWithGoogle(idToken: String) {
        googleInteractiveFlowInProgress.set(false)
        if (!gateway.isAvailable) {
            credentialSubmissionInProgress.set(false)
            _authState.value = GoogleAuthState.Error(UNAVAILABLE_MESSAGE)
            return
        }
        val trimmedToken = idToken.trim()
        if (trimmedToken.isBlank()) {
            credentialSubmissionInProgress.set(false)
            _authState.value = GoogleAuthState.Error("Google Sign-In failed: missing authentication token.")
            return
        }
        if (!credentialSubmissionInProgress.compareAndSet(false, true)) {
            Timber.tag(TAG).d("Ignoring duplicate signInWithGoogle while authentication is in progress")
            return
        }

        _authState.value = GoogleAuthState.SigningIn
        try {
            val credential = gateway.createGoogleCredential(trimmedToken)
            val existingAccount = _currentAccount.value ?: gateway.currentAccount()?.takeIf { it.isValidGoogleSession }
            if (existingAccount != null) {
                credentialSubmissionInProgress.set(false)
                _authState.value = GoogleAuthState.Error(
                    "Already signed in with Google. Sign out first to switch accounts.",
                )
                return
            }

            gateway.signInWithCredential(credential) { result ->
                handleAuthGatewayResult(result)
            }
        } catch (e: Exception) {
            credentialSubmissionInProgress.set(false)
            Timber.tag(TAG).e(e, "Google Sign-In credential error")
            _authState.value = GoogleAuthState.Error("Google Sign-In failed: invalid credential.")
        }
    }

    private fun handleAuthGatewayResult(result: AuthGatewayResult) {
        credentialSubmissionInProgress.set(false)
        when (result) {
            is AuthGatewayResult.Success -> {
                if (!result.account.isValidGoogleSession) {
                    Timber.tag(TAG).e("Rejected non-Google Firebase session result")
                    runCatching { gateway.signOut() }
                    updateSessionAccount(null)
                    _authState.value = GoogleAuthState.Error("Only Google accounts are supported for signing in.")
                    return
                }
                Timber.tag(TAG).i("Google authentication successful (uid=%s)", result.account.uid)
                updateSessionAccount(result.account)
                _authState.value = GoogleAuthState.Success(
                    displayLabel = result.account.displayLabel,
                    uid = result.account.uid,
                )
            }
            is AuthGatewayResult.Failure -> {
                val userMessage = when (result.kind) {
                    AuthFailureKind.USER_COLLISION,
                    AuthFailureKind.EMAIL_ALREADY_IN_USE,
                    -> "This Google account conflicts with an existing account configuration. Please sign out and try again."
                    AuthFailureKind.INVALID_CREDENTIALS,
                    AuthFailureKind.INVALID_EMAIL,
                    AuthFailureKind.WEAK_PASSWORD,
                    AuthFailureKind.ACCOUNT_DISABLED,
                    AuthFailureKind.SESSION_REVOKED,
                    AuthFailureKind.RATE_LIMITED,
                    AuthFailureKind.OPERATION_NOT_ALLOWED,
                    AuthFailureKind.NETWORK,
                    AuthFailureKind.RECENT_LOGIN_REQUIRED,
                    AuthFailureKind.CONFIGURATION,
                    AuthFailureKind.GENERAL,
                    -> result.message
                }
                Timber.tag(TAG).e("Google authentication failed (kind=%s)", result.kind)
                _authState.value = GoogleAuthState.Error(userMessage)
            }
        }
    }

    fun signOut() {
        credentialSubmissionInProgress.set(false)
        googleInteractiveFlowInProgress.set(false)
        try {
            gateway.signOut()
            updateSessionAccount(null)
            _authState.value = GoogleAuthState.Idle
            Timber.tag(TAG).i("Signed out successfully")
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during sign out")
        }
    }

    fun resetState() {
        if (!credentialSubmissionInProgress.get() && !googleInteractiveFlowInProgress.get()) {
            _authState.value = GoogleAuthState.Idle
        }
    }

    fun clearTransientStatus() {
        val current = _authState.value
        if ((current is GoogleAuthState.Error || current is GoogleAuthState.Success) &&
            !credentialSubmissionInProgress.get() &&
            !googleInteractiveFlowInProgress.get()
        ) {
            _authState.value = GoogleAuthState.Idle
        }
    }

    internal companion object {
        private const val TAG = "GoogleAuth"
        const val UNAVAILABLE_MESSAGE = "Google Sign-In is not available in this build."
    }
}
