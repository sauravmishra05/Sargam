/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import timber.log.Timber

/**
 * Thin seam over Firebase Auth SDK operations so GMS auth behavior can be unit-tested
 * without real Firebase credentials or Play Services.
 */
internal interface GmsFirebaseAuthOperations {
    fun currentAccount(): AuthAccount?

    fun observeAuthState(onChanged: (AuthAccount?) -> Unit)

    suspend fun createUserWithEmailAndPassword(
        email: String,
        password: String,
    ): AuthAccount?

    suspend fun signInWithEmailAndPassword(
        email: String,
        password: String,
    ): AuthAccount?

    suspend fun sendPasswordResetEmail(email: String)

    suspend fun signInWithGoogleIdToken(idToken: String): AuthAccount?

    suspend fun linkGoogleIdTokenToCurrentUser(idToken: String): AuthAccount?

    fun signOut()
}

private class RealGmsFirebaseAuthOperations(
    private val firebaseAuthProvider: () -> FirebaseAuth = { FirebaseAuth.getInstance() },
) : GmsFirebaseAuthOperations {
    private val firebaseAuth: FirebaseAuth by lazy(firebaseAuthProvider)

    override fun currentAccount(): AuthAccount? = firebaseAuth.currentUser?.toAuthAccount()

    override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
        firebaseAuth.addAuthStateListener { auth ->
            onChanged(auth.currentUser?.toAuthAccount())
        }
    }

    override suspend fun createUserWithEmailAndPassword(
        email: String,
        password: String,
    ): AuthAccount? {
        val result = firebaseAuth.createUserWithEmailAndPassword(email, password).await()
        return (result.user ?: firebaseAuth.currentUser)?.toAuthAccount()
    }

    override suspend fun signInWithEmailAndPassword(
        email: String,
        password: String,
    ): AuthAccount? {
        val result = firebaseAuth.signInWithEmailAndPassword(email, password).await()
        return (result.user ?: firebaseAuth.currentUser)?.toAuthAccount()
    }

    override suspend fun sendPasswordResetEmail(email: String) {
        firebaseAuth.sendPasswordResetEmail(email).await()
    }

    override suspend fun signInWithGoogleIdToken(idToken: String): AuthAccount? {
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val result = firebaseAuth.signInWithCredential(credential).await()
        return (result.user ?: firebaseAuth.currentUser)?.toAuthAccount()
    }

    override suspend fun linkGoogleIdTokenToCurrentUser(idToken: String): AuthAccount? {
        val currentUser = firebaseAuth.currentUser
            ?: throw MissingCurrentUserException()
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val result = currentUser.linkWithCredential(credential).await()
        return (result.user ?: firebaseAuth.currentUser)?.toAuthAccount()
    }

    override fun signOut() {
        firebaseAuth.signOut()
    }

    private fun FirebaseUser.toAuthAccount(): AuthAccount {
        val providers =
            FirebaseAuthTokenStore.normalizeProviderIds(
                providerData.mapNotNull { it.providerId },
            )
        return AuthAccount(
            uid = uid,
            email = email,
            displayName = displayName,
            photoUrl = photoUrl?.toString()?.takeIf { it.isNotBlank() },
            providerIds = providers,
            isAnonymous = isAnonymous,
        )
    }
}

internal class MissingCurrentUserException : IllegalStateException("No authenticated user for linking")

/**
 * GMS [SargamAuthGateway] backed by the existing Firebase Auth SDK.
 *
 * - Supports Email/Password Sign Up, Sign In, Password Reset, Google Sign-In,
 *   session restoration via Firebase SDK, and explicit `linkWithCredential` account linking.
 * - Never silently merges accounts by matching email addresses.
 * - Never returns raw Firebase SDK exception messages or logs sensitive credentials.
 */
class GmsSargamAuthGateway internal constructor(
    private val operations: GmsFirebaseAuthOperations,
    private val tokenStore: FirebaseAuthTokenStore? = null,
) : SargamAuthGateway {
    constructor(tokenStore: FirebaseAuthTokenStore? = null) : this(
        operations = RealGmsFirebaseAuthOperations(),
        tokenStore = tokenStore,
    )

    override val capabilities: AuthCapabilities =
        AuthCapabilities(
            supportsEmailPassword = true,
            supportsGoogleSignIn = true,
            supportsAccountLinking = true,
        )

    override fun currentAccount(): AuthAccount? = operations.currentAccount()

    override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
        operations.observeAuthState(onChanged)
    }

    override suspend fun signUpWithEmail(
        email: String,
        password: String,
    ): AuthGatewayResult =
        executeAccountOperation(isSignUp = true) {
            operations.createUserWithEmailAndPassword(email, password)
        }

    override suspend fun signInWithEmail(
        email: String,
        password: String,
    ): AuthGatewayResult =
        executeAccountOperation(isSignUp = false) {
            operations.signInWithEmailAndPassword(email, password)
        }

    override suspend fun sendPasswordResetEmail(email: String): PasswordResetResult =
        try {
            operations.sendPasswordResetEmail(email)
            PasswordResetResult.Sent
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Prevent email enumeration when enumeration protection is disabled server-side.
            if (e is FirebaseAuthInvalidUserException && e.errorCode == "ERROR_USER_NOT_FOUND") {
                PasswordResetResult.Sent
            } else {
                val failure = mapException(e, isSignUp = false)
                Timber.tag(TAG).w("GMS password reset failed (kind=%s)", failure.kind)
                PasswordResetResult.Failure(kind = failure.kind, message = GENERIC_AUTH_FAILURE_MESSAGE)
            }
        }

    override suspend fun signInWithGoogle(idToken: String): AuthGatewayResult =
        executeAccountOperation(isSignUp = false) {
            operations.signInWithGoogleIdToken(idToken)
        }

    override suspend fun linkGoogleCredential(idToken: String): AuthGatewayResult {
        if (operations.currentAccount() == null) {
            return AuthGatewayResult.Failure(
                kind = AuthFailureKind.RECENT_LOGIN_REQUIRED,
                message = "Please sign in again to continue.",
            )
        }
        return executeAccountOperation(isSignUp = false) {
            operations.linkGoogleIdTokenToCurrentUser(idToken)
        }
    }

    override suspend fun signOut() {
        try {
            operations.signOut()
        } finally {
            tokenStore?.clear()
        }
    }

    private suspend fun executeAccountOperation(
        isSignUp: Boolean,
        block: suspend () -> AuthAccount?,
    ): AuthGatewayResult =
        try {
            val account = block()
            if (account != null) {
                AuthGatewayResult.Success(account)
            } else {
                AuthGatewayResult.Failure(
                    kind = AuthFailureKind.GENERAL,
                    message = GENERIC_AUTH_FAILURE_MESSAGE,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MissingCurrentUserException) {
            AuthGatewayResult.Failure(
                kind = AuthFailureKind.RECENT_LOGIN_REQUIRED,
                message = "Please sign in again to continue.",
            )
        } catch (e: Exception) {
            val failure = mapException(e, isSignUp = isSignUp)
            Timber.tag(TAG).w("GMS auth operation failed (type=%s, kind=%s)", e.javaClass.simpleName, failure.kind)
            failure
        }

    internal companion object {
        private const val TAG = "GmsSargamAuth"
        private const val GENERIC_AUTH_FAILURE_MESSAGE = "Authentication failed. Please try again."

        internal fun mapException(
            exception: Exception?,
            isSignUp: Boolean,
            isSessionOperation: Boolean = false,
        ): AuthGatewayResult.Failure {
            val kind =
                when (exception) {
                    is FirebaseAuthWeakPasswordException -> AuthFailureKind.WEAK_PASSWORD
                    is FirebaseAuthUserCollisionException ->
                        mapErrorCode(
                            errorCode = exception.errorCode,
                            isSignUp = isSignUp,
                            isSessionOperation = isSessionOperation,
                            fallback =
                                if (isSignUp) {
                                    AuthFailureKind.EMAIL_ALREADY_IN_USE
                                } else {
                                    AuthFailureKind.USER_COLLISION
                                },
                        )
                    is FirebaseAuthRecentLoginRequiredException -> AuthFailureKind.RECENT_LOGIN_REQUIRED
                    is FirebaseAuthInvalidCredentialsException ->
                        mapErrorCode(
                            errorCode = exception.errorCode,
                            isSignUp = isSignUp,
                            isSessionOperation = isSessionOperation,
                            fallback = AuthFailureKind.INVALID_CREDENTIALS,
                        )
                    is FirebaseAuthInvalidUserException ->
                        mapErrorCode(
                            errorCode = exception.errorCode,
                            isSignUp = isSignUp,
                            isSessionOperation = isSessionOperation,
                            fallback =
                                if (isSessionOperation) {
                                    AuthFailureKind.SESSION_REVOKED
                                } else {
                                    AuthFailureKind.INVALID_CREDENTIALS
                                },
                        )
                    is FirebaseNetworkException -> AuthFailureKind.NETWORK
                    is FirebaseTooManyRequestsException -> AuthFailureKind.RATE_LIMITED
                    is FirebaseAuthException ->
                        mapErrorCode(
                            errorCode = exception.errorCode,
                            isSignUp = isSignUp,
                            isSessionOperation = isSessionOperation,
                            fallback = AuthFailureKind.GENERAL,
                        )
                    is IllegalStateException -> AuthFailureKind.CONFIGURATION
                    else -> AuthFailureKind.GENERAL
                }
            return AuthGatewayResult.Failure(
                kind = kind,
                message = SargamAuthRepository.sanitizeFailureMessage(kind),
            )
        }

        internal fun mapErrorCode(
            errorCode: String?,
            isSignUp: Boolean = false,
            isSessionOperation: Boolean = false,
            fallback: AuthFailureKind = AuthFailureKind.GENERAL,
        ): AuthFailureKind =
            when (errorCode?.trim()?.uppercase()) {
                "ERROR_EMAIL_ALREADY_IN_USE" ->
                    if (isSignUp) AuthFailureKind.EMAIL_ALREADY_IN_USE else AuthFailureKind.USER_COLLISION
                "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL",
                "ERROR_CREDENTIAL_ALREADY_IN_USE",
                "ERROR_PROVIDER_ALREADY_LINKED",
                -> AuthFailureKind.USER_COLLISION
                "ERROR_INVALID_EMAIL" -> AuthFailureKind.INVALID_EMAIL
                "ERROR_WEAK_PASSWORD" -> AuthFailureKind.WEAK_PASSWORD
                "ERROR_WRONG_PASSWORD",
                "ERROR_INVALID_CREDENTIAL",
                "ERROR_INVALID_LOGIN_CREDENTIALS",
                -> AuthFailureKind.INVALID_CREDENTIALS
                "ERROR_USER_DISABLED" -> AuthFailureKind.ACCOUNT_DISABLED
                "ERROR_USER_TOKEN_EXPIRED",
                "ERROR_INVALID_USER_TOKEN",
                -> AuthFailureKind.SESSION_REVOKED
                "ERROR_USER_NOT_FOUND" ->
                    if (isSessionOperation) {
                        AuthFailureKind.SESSION_REVOKED
                    } else {
                        AuthFailureKind.INVALID_CREDENTIALS
                    }
                "ERROR_REQUIRES_RECENT_LOGIN" -> AuthFailureKind.RECENT_LOGIN_REQUIRED
                "ERROR_TOO_MANY_REQUESTS" -> AuthFailureKind.RATE_LIMITED
                "ERROR_OPERATION_NOT_ALLOWED" -> AuthFailureKind.OPERATION_NOT_ALLOWED
                "ERROR_INVALID_API_KEY",
                "ERROR_APP_NOT_AUTHORIZED",
                "ERROR_PROJECT_NOT_FOUND",
                -> AuthFailureKind.CONFIGURATION
                else -> fallback
            }
    }
}
