/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.app.Application
import com.metrolist.music.listentogether.FirebaseListenTogetherAuthProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GoogleAuthRepositoryTest {

    private class FakeFirebaseAuthGateway(
        initialAccount: AuthAccount? = null,
    ) : FirebaseAuthGateway {
        var storedAccount: AuthAccount? = initialAccount
        var authListener: ((AuthAccount?) -> Unit)? = null
        var nextSignInResult: AuthGatewayResult? = null
        var deferSignInCallback: Boolean = false
        var pendingCallback: ((AuthGatewayResult) -> Unit)? = null
        var signOutCalls: Int = 0
        var signInCalls: Int = 0
        var lastCredentialIdToken: String? = null

        override fun currentAccount(): AuthAccount? = storedAccount

        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
            authListener = onChanged
        }

        override fun createGoogleCredential(idToken: String): AuthCredentialRef {
            lastCredentialIdToken = idToken
            return GoogleIdTokenCredentialRef(idToken)
        }

        override fun signInWithCredential(
            credential: AuthCredentialRef,
            onComplete: (AuthGatewayResult) -> Unit,
        ) {
            signInCalls++
            if (deferSignInCallback) {
                pendingCallback = onComplete
                return
            }
            val result = nextSignInResult ?: error("nextSignInResult must be configured")
            if (result is AuthGatewayResult.Success) {
                storedAccount = result.account
                authListener?.invoke(result.account)
            }
            onComplete(result)
        }

        fun completeDeferredSignIn(result: AuthGatewayResult) {
            if (result is AuthGatewayResult.Success) {
                storedAccount = result.account
                authListener?.invoke(result.account)
            }
            pendingCallback?.invoke(result)
            pendingCallback = null
        }

        override fun signOut() {
            signOutCalls++
            storedAccount = null
            authListener?.invoke(null)
        }
    }

    private fun googleAccount(
        uid: String = "uid-google-1",
        email: String? = "user1@example.com",
        displayName: String? = "User One",
    ) = AuthAccount(
        uid = uid,
        email = email,
        displayName = displayName,
        providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID),
        isAnonymous = false,
    )

    @Test
    fun `initial Google session restores across app restart and updates ListenTogether auth provider`() {
        val existing = googleAccount(uid = "uid-persisted", email = "persisted@example.com")
        val gateway = FakeFirebaseAuthGateway(initialAccount = existing)
        val repository = GoogleAuthRepository(gateway)
        val listenTogetherAuth = FirebaseListenTogetherAuthProvider(repository)

        assertTrue(repository.isLoggedIn)
        assertEquals("uid-persisted", repository.userId)
        assertEquals("persisted@example.com", repository.userDisplayLabel)
        assertEquals("uid-persisted", listenTogetherAuth.currentUserId.value)
        assertTrue(listenTogetherAuth.isSignedIn())
    }

    @Test
    fun `non-Google or anonymous Firebase session is automatically rejected and signed out`() {
        val anonymous = AuthAccount(
            uid = "uid-anon",
            providerIds = emptySet(),
            isAnonymous = true,
        )
        val gatewayAnon = FakeFirebaseAuthGateway(initialAccount = anonymous)
        val repoAnon = GoogleAuthRepository(gatewayAnon)

        assertFalse(repoAnon.isLoggedIn)
        assertNull(repoAnon.userId)
        assertEquals(1, gatewayAnon.signOutCalls)

        val phoneOnly = AuthAccount(
            uid = "uid-phone",
            providerIds = setOf("phone"),
            isAnonymous = false,
        )
        val gatewayPhone = FakeFirebaseAuthGateway(initialAccount = phoneOnly)
        val repoPhone = GoogleAuthRepository(gatewayPhone)

        assertFalse(repoPhone.isLoggedIn)
        assertNull(repoPhone.userId)
        assertEquals(1, gatewayPhone.signOutCalls)
    }

    @Test
    fun `first-time and returning Google sign-in reuse account identity cleanly without duplicate calls`() {
        val gateway = FakeFirebaseAuthGateway()
        val repository = GoogleAuthRepository(gateway)
        val returningUser = googleAccount(uid = "uid-same", email = "same@example.com")
        gateway.nextSignInResult = AuthGatewayResult.Success(returningUser)

        assertTrue(repository.beginGoogleSignIn())
        assertFalse(repository.beginGoogleSignIn()) // duplicate click ignored
        assertEquals(GoogleAuthState.SigningIn, repository.authState.value)

        repository.signInWithGoogle("  token-123  ")
        assertEquals("token-123", gateway.lastCredentialIdToken)
        assertEquals(1, gateway.signInCalls)
        assertEquals(
            GoogleAuthState.Success(displayLabel = "same@example.com", uid = "uid-same"),
            repository.authState.value,
        )
        assertEquals("uid-same", repository.userId)

        // Attempting to sign in again while already authenticated is rejected without overwriting session
        repository.signInWithGoogle("token-456")
        assertEquals(1, gateway.signInCalls)
        assertTrue(repository.authState.value is GoogleAuthState.Error)
        assertEquals("uid-same", repository.userId)
    }

    @Test
    fun `user cancellation and blank token return cleanly to expected states`() {
        val gateway = FakeFirebaseAuthGateway()
        val repository = GoogleAuthRepository(gateway)

        assertTrue(repository.beginGoogleSignIn())
        assertEquals(GoogleAuthState.SigningIn, repository.authState.value)

        repository.onGoogleSignInCancelled()
        assertEquals(GoogleAuthState.Idle, repository.authState.value)

        // Subsequent sign-in can start again after cancellation
        assertTrue(repository.beginGoogleSignIn())
        repository.signInWithGoogle("   ")
        assertTrue(repository.authState.value is GoogleAuthState.Error)
        assertEquals(0, gateway.signInCalls)
    }

    @Test
    fun `concurrent credential submission ignores duplicate invocation until first completes`() {
        val gateway = FakeFirebaseAuthGateway().apply { deferSignInCallback = true }
        val repository = GoogleAuthRepository(gateway)

        repository.signInWithGoogle("token-first")
        repository.signInWithGoogle("token-second")
        assertEquals(1, gateway.signInCalls)

        gateway.completeDeferredSignIn(AuthGatewayResult.Success(googleAccount(uid = "uid-1")))
        assertEquals("uid-1", repository.userId)
        assertTrue(repository.authState.value is GoogleAuthState.Success)
    }

    @Test
    fun `network, invalid credentials, and user collision errors surface actionable messages`() {
        val gateway = FakeFirebaseAuthGateway()
        val repository = GoogleAuthRepository(gateway)

        gateway.nextSignInResult = AuthGatewayResult.Failure(
            kind = AuthFailureKind.NETWORK,
            message = "Network error during Google Sign-In.",
        )
        repository.signInWithGoogle("token-net")
        assertEquals(
            GoogleAuthState.Error("Network error during Google Sign-In."),
            repository.authState.value,
        )
        assertFalse(repository.isLoggedIn)

        gateway.nextSignInResult = AuthGatewayResult.Failure(
            kind = AuthFailureKind.INVALID_CREDENTIALS,
            message = "Invalid credential.",
        )
        repository.signInWithGoogle("token-bad")
        assertEquals(GoogleAuthState.Error("Invalid credential."), repository.authState.value)

        gateway.nextSignInResult = AuthGatewayResult.Failure(
            kind = AuthFailureKind.USER_COLLISION,
            message = "Raw collision",
        )
        repository.signInWithGoogle("token-collision")
        val errorState = repository.authState.value as? GoogleAuthState.Error
        assertNotNull(errorState)
        assertTrue(errorState!!.message.contains("conflicts", ignoreCase = true))
    }

    @Test
    fun `non-Google result returned from gateway is rejected and signed out`() {
        val gateway = FakeFirebaseAuthGateway()
        val repository = GoogleAuthRepository(gateway)
        gateway.nextSignInResult = AuthGatewayResult.Success(
            AuthAccount(
                uid = "uid-non-google",
                providerIds = setOf("password"),
                isAnonymous = false,
            ),
        )

        repository.signInWithGoogle("token-non-google")
        assertFalse(repository.isLoggedIn)
        assertNull(repository.userId)
        assertTrue(repository.authState.value is GoogleAuthState.Error)
        assertTrue(gateway.signOutCalls >= 1)
    }

    @Test
    fun `signOut clears current account, resets state, and updates ListenTogether auth provider`() {
        val gateway = FakeFirebaseAuthGateway(initialAccount = googleAccount(uid = "uid-out"))
        val repository = GoogleAuthRepository(gateway)
        val listenTogetherAuth = FirebaseListenTogetherAuthProvider(repository)

        assertTrue(repository.isLoggedIn)
        repository.signOut()

        assertFalse(repository.isLoggedIn)
        assertNull(repository.userId)
        assertNull(repository.currentAccount.value)
        assertEquals(GoogleAuthState.Idle, repository.authState.value)
        assertEquals(1, gateway.signOutCalls)
        assertNull(listenTogetherAuth.currentUserId.value)
        assertFalse(listenTogetherAuth.isSignedIn())
    }
}
