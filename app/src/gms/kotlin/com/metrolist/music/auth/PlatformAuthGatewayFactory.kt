/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider

private data class FirebaseAuthCredentialRef(
    val credential: AuthCredential,
) : AuthCredentialRef

internal object PlatformAuthGatewayFactory {
    fun create(): FirebaseAuthGateway = DefaultFirebaseAuthGateway()

    fun createSargamGateway(tokenStore: FirebaseAuthTokenStore): SargamAuthGateway =
        GmsSargamAuthGateway(tokenStore = tokenStore)
}

private class DefaultFirebaseAuthGateway : FirebaseAuthGateway {
    private val firebaseAuth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    override fun currentAccount(): AuthAccount? = firebaseAuth.currentUser?.toAuthAccount()

    override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
        firebaseAuth.addAuthStateListener { auth ->
            onChanged(auth.currentUser?.toAuthAccount())
        }
    }

    override fun createGoogleCredential(idToken: String): AuthCredentialRef =
        FirebaseAuthCredentialRef(GoogleAuthProvider.getCredential(idToken, null))

    override fun signInWithCredential(
        credential: AuthCredentialRef,
        onComplete: (AuthGatewayResult) -> Unit,
    ) {
        val firebaseCredential = (credential as? FirebaseAuthCredentialRef)?.credential
        if (firebaseCredential == null) {
            onComplete(
                AuthGatewayResult.Failure(
                    kind = AuthFailureKind.INVALID_CREDENTIALS,
                    message = "Google authentication credentials were invalid or expired. Please try again.",
                ),
            )
            return
        }
        try {
            firebaseAuth.signInWithCredential(firebaseCredential)
                .addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        val user = task.result?.user ?: firebaseAuth.currentUser
                        if (user != null) {
                            onComplete(AuthGatewayResult.Success(user.toAuthAccount()))
                        } else {
                            onComplete(
                                AuthGatewayResult.Failure(
                                    kind = AuthFailureKind.GENERAL,
                                    message = "Sign-in succeeded but user profile was unavailable.",
                                ),
                            )
                        }
                    } else {
                        onComplete(mapExceptionToFailure(task.exception))
                    }
                }
        } catch (e: Exception) {
            onComplete(mapExceptionToFailure(e))
        }
    }

    override fun signOut() {
        firebaseAuth.signOut()
    }

    private fun FirebaseUser.toAuthAccount(): AuthAccount {
        val providers = providerData
            .asSequence()
            .mapNotNull { it.providerId.takeIf { id -> id.isNotBlank() && id != "firebase" } }
            .toSet()
        return AuthAccount(
            uid = uid,
            email = email,
            displayName = displayName,
            photoUrl = photoUrl?.toString()?.takeIf { it.isNotBlank() },
            providerIds = providers,
            isAnonymous = isAnonymous,
        )
    }

    private fun mapExceptionToFailure(exception: Exception?): AuthGatewayResult.Failure {
        val rawMessage = exception?.localizedMessage?.takeIf { it.isNotBlank() }
        return when (exception) {
            is FirebaseAuthUserCollisionException -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.USER_COLLISION,
                message = rawMessage ?: "This Google account conflicts with an existing account.",
            )
            is FirebaseAuthRecentLoginRequiredException -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.RECENT_LOGIN_REQUIRED,
                message = "Please sign in again with Google to continue.",
            )
            is FirebaseAuthInvalidCredentialsException -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.INVALID_CREDENTIALS,
                message = "Google authentication credentials were invalid or expired. Please try again.",
            )
            is FirebaseAuthInvalidUserException -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.INVALID_CREDENTIALS,
                message = "This Google account is disabled or no longer exists.",
            )
            is FirebaseNetworkException -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.NETWORK,
                message = "Network error during Google Sign-In. Please check your connection and try again.",
            )
            is FirebaseAuthException -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.GENERAL,
                message = rawMessage ?: "Google Sign-In failed. Please try again.",
            )
            is IllegalStateException -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.CONFIGURATION,
                message = "Firebase Authentication is not configured for this build.",
            )
            else -> AuthGatewayResult.Failure(
                kind = AuthFailureKind.GENERAL,
                message = rawMessage ?: "Google Sign-In failed. Please try again.",
            )
        }
    }
}
