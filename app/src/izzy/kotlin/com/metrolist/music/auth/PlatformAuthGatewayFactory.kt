/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import com.metrolist.music.BuildConfig

internal object PlatformAuthGatewayFactory {
    fun create(): FirebaseAuthGateway = UnavailableFirebaseAuthGateway

    fun createSargamGateway(tokenStore: FirebaseAuthTokenStore): SargamAuthGateway =
        FirebaseRestAuthGateway(
            apiKey = BuildConfig.FIREBASE_WEB_API_KEY,
            tokenStore = tokenStore,
        )
}

private object UnavailableFirebaseAuthGateway : FirebaseAuthGateway {
    override val isAvailable: Boolean = false

    override fun currentAccount(): AuthAccount? = null

    override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) = Unit

    override fun createGoogleCredential(idToken: String): AuthCredentialRef =
        GoogleIdTokenCredentialRef(idToken)

    override fun signInWithCredential(
        credential: AuthCredentialRef,
        onComplete: (AuthGatewayResult) -> Unit,
    ) {
        onComplete(
            AuthGatewayResult.Failure(
                kind = AuthFailureKind.CONFIGURATION,
                message = GoogleAuthRepository.UNAVAILABLE_MESSAGE,
            ),
        )
    }

    override fun signOut() = Unit
}
