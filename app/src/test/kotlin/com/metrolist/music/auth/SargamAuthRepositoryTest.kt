/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SargamAuthRepositoryTest {
    private class FakeSargamAuthGateway(
        override val capabilities: AuthCapabilities = AuthCapabilities(
            supportsEmailPassword = true,
            supportsGoogleSignIn = true,
            supportsAccountLinking = true,
        ),
        initialAccount: AuthAccount? = null,
    ) : SargamAuthGateway {
        var storedAccount: AuthAccount? = initialAccount
        var authListener: ((AuthAccount?) -> Unit)? = null

        var nextSignUpResult: AuthGatewayResult =
            AuthGatewayResult.Success(passwordAccount())
        var nextSignInResult: AuthGatewayResult =
            AuthGatewayResult.Success(passwordAccount())
        var nextResetResult: PasswordResetResult = PasswordResetResult.Sent
        var nextGoogleResult: AuthGatewayResult =
            AuthGatewayResult.Success(googleAccount())
        var nextLinkResult: AuthGatewayResult =
            AuthGatewayResult.Success(
                passwordAccount(providers = setOf(PASSWORD_AUTH_PROVIDER_ID, GOOGLE_AUTH_PROVIDER_ID)),
            )

        var signUpGate: CompletableDeferred<Unit>? = null
        var signInGate: CompletableDeferred<Unit>? = null
        var throwOnSignIn: Throwable? = null

        val signUpCalls = AtomicInteger(0)
        val signInCalls = AtomicInteger(0)
        val resetCalls = AtomicInteger(0)
        val googleCalls = AtomicInteger(0)
        val linkCalls = AtomicInteger(0)
        val signOutCalls = AtomicInteger(0)
        var lastEmail: String? = null

        override fun currentAccount(): AuthAccount? = storedAccount

        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
            authListener = onChanged
        }

        override suspend fun signUpWithEmail(
            email: String,
            password: String,
        ): AuthGatewayResult {
            signUpCalls.incrementAndGet()
            lastEmail = email
            signUpGate?.await()
            return nextSignUpResult
        }

        override suspend fun signInWithEmail(
            email: String,
            password: String,
        ): AuthGatewayResult {
            signInCalls.incrementAndGet()
            lastEmail = email
            signInGate?.await()
            throwOnSignIn?.let { throw it }
            return nextSignInResult
        }

        override suspend fun sendPasswordResetEmail(email: String): PasswordResetResult {
            resetCalls.incrementAndGet()
            lastEmail = email
            return nextResetResult
        }

        override suspend fun signInWithGoogle(idToken: String): AuthGatewayResult {
            googleCalls.incrementAndGet()
            return nextGoogleResult
        }

        override suspend fun linkGoogleCredential(idToken: String): AuthGatewayResult {
            linkCalls.incrementAndGet()
            return nextLinkResult
        }

        override suspend fun signOut() {
            signOutCalls.incrementAndGet()
            storedAccount = null
            authListener?.invoke(null)
        }
    }

    private companion object {
        fun passwordAccount(
            uid: String = "uid-email-1",
            email: String = "user@example.com",
            providers: Set<String> = setOf(PASSWORD_AUTH_PROVIDER_ID),
            isAnonymous: Boolean = false,
        ) = AuthAccount(
            uid = uid,
            email = email,
            providerIds = providers,
            isAnonymous = isAnonymous,
        )

        fun googleAccount(
            uid: String = "uid-google-1",
            email: String = "user@example.com",
            isAnonymous: Boolean = false,
        ) = AuthAccount(
            uid = uid,
            email = email,
            providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID),
            isAnonymous = isAnonymous,
        )
    }

    @Test
    fun `email sign up succeeds with trimmed email and rejects invalid email or weak password`() =
        runBlocking {
            val gateway = FakeSargamAuthGateway()
            val repo = SargamAuthRepository(gateway)

            val badEmail = repo.signUpWithEmail("not-an-email", "strongPass1!")
            assertTrue(badEmail is AuthUiState.Error)
            assertEquals(AuthFailureKind.INVALID_EMAIL, (badEmail as AuthUiState.Error).kind)
            assertEquals(0, gateway.signUpCalls.get())

            val weakPw = repo.signUpWithEmail("user@example.com", "12345")
            assertTrue(weakPw is AuthUiState.Error)
            assertEquals(AuthFailureKind.WEAK_PASSWORD, (weakPw as AuthUiState.Error).kind)
            assertEquals(0, gateway.signUpCalls.get())

            val ok = repo.signUpWithEmail("  user@example.com  ", "strongPass1!")
            assertTrue(ok is AuthUiState.Authenticated)
            assertEquals("user@example.com", gateway.lastEmail)
            assertEquals("uid-email-1", repo.currentUid)
            assertTrue(repo.isLoggedIn)
        }

    @Test
    fun `email login sanitizes raw error text and handles invalid credentials`() =
        runBlocking {
            val gateway = FakeSargamAuthGateway()
            gateway.nextSignInResult = AuthGatewayResult.Failure(
                kind = AuthFailureKind.INVALID_CREDENTIALS,
                message = "INTERNAL_FIREBASE_DEBUG_SECRET_LEAK",
            )
            val repo = SargamAuthRepository(gateway)

            val state = repo.signInWithEmail("user@example.com", "wrong-pass")
            assertTrue(state is AuthUiState.Error)
            val error = state as AuthUiState.Error
            assertEquals(AuthFailureKind.INVALID_CREDENTIALS, error.kind)
            assertFalse(error.isNetworkError)
            assertFalse(error.message.contains("INTERNAL_FIREBASE_DEBUG_SECRET_LEAK"))
            assertNull(repo.currentAccount.value)

            val emptyPw = repo.signInWithEmail("user@example.com", "")
            assertEquals(AuthFailureKind.INVALID_CREDENTIALS, (emptyPw as AuthUiState.Error).kind)
            assertEquals(1, gateway.signInCalls.get())
        }

    @Test
    fun `password reset emits generic PasswordResetSent and validates email`() =
        runBlocking {
            val gateway = FakeSargamAuthGateway()
            val repo = SargamAuthRepository(gateway)

            val invalid = repo.sendPasswordResetEmail("   ")
            assertEquals(AuthFailureKind.INVALID_EMAIL, (invalid as AuthUiState.Error).kind)
            assertEquals(0, gateway.resetCalls.get())

            val sent = repo.sendPasswordResetEmail("  user@example.com ")
            assertEquals(AuthUiState.PasswordResetSent, sent)
            assertEquals("user@example.com", gateway.lastEmail)
            assertNull(repo.currentAccount.value)

            repo.clearTransientState()
            assertEquals(AuthUiState.Idle, repo.authState.value)
        }

    @Test
    fun `Google sign-in and linking respect flavor capabilities`() =
        runBlocking {
            val fossGateway = FakeSargamAuthGateway(
                capabilities = AuthCapabilities(
                    supportsEmailPassword = true,
                    supportsGoogleSignIn = false,
                    supportsAccountLinking = false,
                ),
            )
            val fossRepo = SargamAuthRepository(fossGateway)

            val googleAttempt = fossRepo.signInWithGoogle("token-123")
            assertEquals(AuthFailureKind.CONFIGURATION, (googleAttempt as AuthUiState.Error).kind)
            assertEquals(0, fossGateway.googleCalls.get())

            val linkAttempt = fossRepo.linkGoogleAccount("token-123")
            assertEquals(AuthFailureKind.CONFIGURATION, (linkAttempt as AuthUiState.Error).kind)
            assertEquals(0, fossGateway.linkCalls.get())

            val gmsGateway = FakeSargamAuthGateway()
            val gmsRepo = SargamAuthRepository(gmsGateway)
            val ok = gmsRepo.signInWithGoogle("valid-google-token")
            assertTrue(ok is AuthUiState.Authenticated)
            assertEquals(1, gmsGateway.googleCalls.get())
        }

    @Test
    fun `anonymous accounts are rejected on restore and sign-in`() =
        runBlocking {
            val restoreGateway = FakeSargamAuthGateway(
                initialAccount = passwordAccount(uid = "anon-1", isAnonymous = true),
            )
            val restoreRepo = SargamAuthRepository(restoreGateway)
            assertNull(restoreRepo.currentAccount.value)
            assertFalse(restoreRepo.isLoggedIn)

            val signInGateway = FakeSargamAuthGateway()
            signInGateway.nextSignInResult = AuthGatewayResult.Success(
                passwordAccount(uid = "anon-2", isAnonymous = true),
            )
            val signInRepo = SargamAuthRepository(signInGateway)
            val result = signInRepo.signInWithEmail("user@example.com", "secret123")

            assertEquals(AuthFailureKind.INVALID_CREDENTIALS, (result as AuthUiState.Error).kind)
            assertNull(signInRepo.currentAccount.value)
            assertEquals(1, signInGateway.signOutCalls.get())
        }

    @Test
    fun `blank UID accounts are rejected on restore and sign-in`() =
        runBlocking {
            val restoreGateway = FakeSargamAuthGateway(
                initialAccount = passwordAccount(uid = "   "),
            )
            val restoreRepo = SargamAuthRepository(restoreGateway)
            assertNull(restoreRepo.currentAccount.value)

            val signInGateway = FakeSargamAuthGateway()
            signInGateway.nextSignUpResult = AuthGatewayResult.Success(passwordAccount(uid = ""))
            val signInRepo = SargamAuthRepository(signInGateway)
            val result = signInRepo.signUpWithEmail("user@example.com", "secret123")

            assertEquals(AuthFailureKind.INVALID_CREDENTIALS, (result as AuthUiState.Error).kind)
            assertNull(signInRepo.currentAccount.value)
            assertEquals(1, signInGateway.signOutCalls.get())
        }

    @Test
    fun `authentication state transitions cleanly across login, logout, and listener updates`() =
        runBlocking {
            val gateway = FakeSargamAuthGateway()
            val repo = SargamAuthRepository(gateway)

            assertEquals(AuthUiState.Idle, repo.authState.value)

            val authState = repo.signInWithEmail("user@example.com", "secret123")
            assertTrue(authState is AuthUiState.Authenticated)
            assertEquals("uid-email-1", (authState as AuthUiState.Authenticated).uid)

            repo.signOut()
            assertEquals(AuthUiState.Idle, repo.authState.value)
            assertNull(repo.currentAccount.value)
            assertEquals(1, gateway.signOutCalls.get())
        }

    @Test
    fun `network failure is classified separately and preserves valid session while revocation clears it`() =
        runBlocking {
            val gateway = FakeSargamAuthGateway(initialAccount = passwordAccount(uid = "uid-keep"))
            gateway.nextResetResult = PasswordResetResult.Failure(
                kind = AuthFailureKind.NETWORK,
                message = "socket timeout",
            )
            val repo = SargamAuthRepository(gateway)
            assertEquals("uid-keep", repo.currentUid)

            val netErr = repo.sendPasswordResetEmail("user@example.com") as AuthUiState.Error
            assertEquals(AuthFailureKind.NETWORK, netErr.kind)
            assertTrue(netErr.isNetworkError)
            assertEquals("uid-keep", repo.currentUid)

            // Revocation clears the active session.
            val revokeRepo = SargamAuthRepository(
                FakeSargamAuthGateway(initialAccount = passwordAccount(uid = "uid-old")).apply {
                    nextLinkResult = AuthGatewayResult.Failure(
                        kind = AuthFailureKind.SESSION_REVOKED,
                        message = "revoked",
                    )
                },
            )
            val revoked = revokeRepo.linkGoogleAccount("token-123") as AuthUiState.Error
            assertEquals(AuthFailureKind.SESSION_REVOKED, revoked.kind)
            assertFalse(revoked.isNetworkError)
            assertNull(revokeRepo.currentAccount.value)
        }

    @Test
    fun `account collision never auto-merges and link requires active session with matching UID`() =
        runBlocking {
            val gateway = FakeSargamAuthGateway()
            val repo = SargamAuthRepository(gateway)

            // Linking while signed out is refused.
            val linkUnauth = repo.linkGoogleAccount("token-123") as AuthUiState.Error
            assertEquals(AuthFailureKind.RECENT_LOGIN_REQUIRED, linkUnauth.kind)
            assertEquals(0, gateway.linkCalls.get())

            // Collision during Google sign-in returns safe message without mutating session.
            gateway.nextGoogleResult = AuthGatewayResult.Failure(
                kind = AuthFailureKind.USER_COLLISION,
                message = "raw collision detail",
            )
            val collision = repo.signInWithGoogle("token-123") as AuthUiState.Error
            assertEquals(AuthFailureKind.USER_COLLISION, collision.kind)
            assertFalse(collision.message.contains("raw collision detail"))
            assertNull(repo.currentAccount.value)

            // Linking after email login succeeds and preserves UID.
            repo.signInWithEmail("user@example.com", "secret123")
            gateway.nextLinkResult = AuthGatewayResult.Success(
                passwordAccount(
                    uid = "different-uid",
                    providers = setOf(PASSWORD_AUTH_PROVIDER_ID, GOOGLE_AUTH_PROVIDER_ID),
                ),
            )
            val mismatch = repo.linkGoogleAccount("token-123") as AuthUiState.Error
            assertEquals(AuthFailureKind.USER_COLLISION, mismatch.kind)
            assertEquals("uid-email-1", repo.currentUid)

            gateway.nextLinkResult = AuthGatewayResult.Success(
                passwordAccount(
                    uid = "uid-email-1",
                    providers = setOf(PASSWORD_AUTH_PROVIDER_ID, GOOGLE_AUTH_PROVIDER_ID),
                ),
            )
            val linked = repo.linkGoogleAccount("token-123")
            assertTrue(linked is AuthUiState.Authenticated)
            assertEquals("uid-email-1", repo.currentUid)
            assertEquals(
                setOf(PASSWORD_AUTH_PROVIDER_ID, GOOGLE_AUTH_PROVIDER_ID),
                (linked as AuthUiState.Authenticated).providerIds,
            )
        }

    @Test
    fun `single-flight rejects duplicate concurrent auth requests and resets on CancellationException`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val gateway = FakeSargamAuthGateway().apply { signUpGate = gate }
            val repo = SargamAuthRepository(gateway)

            val first = async { repo.signUpWithEmail("user@example.com", "secret123") }
            // Wait until first request reaches Submitting state.
            while (!repo.authState.value.isInProgress) {
                kotlinx.coroutines.yield()
            }

            val duplicate = repo.signInWithEmail("other@example.com", "secret123")
            assertEquals(AuthUiState.Submitting, duplicate)
            assertEquals(0, gateway.signInCalls.get())

            gate.complete(Unit)
            val firstResult = first.await()
            assertNotNull(firstResult)
            assertTrue(firstResult is AuthUiState.Authenticated)
            assertEquals(1, gateway.signUpCalls.get())

            // CancellationException propagates and resets single-flight flag cleanly.
            val cancelGateway = FakeSargamAuthGateway().apply {
                throwOnSignIn = CancellationException("cancelled")
            }
            val cancelRepo = SargamAuthRepository(cancelGateway)
            var caught = false
            val job =
                launch {
                    try {
                        cancelRepo.signInWithEmail("user@example.com", "secret123")
                    } catch (_: CancellationException) {
                        caught = true
                    }
                }
            job.join()
            assertTrue(caught)
            assertEquals(AuthUiState.Idle, cancelRepo.authState.value)

            cancelGateway.throwOnSignIn = null
            val retryResult = cancelRepo.signInWithEmail("user@example.com", "secret123")
            assertTrue(retryResult is AuthUiState.Authenticated)
        }

    @Test
    fun `concurrent signOut during in-flight login prevents session resurrection and keeps lock owned`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val gateway = FakeSargamAuthGateway().apply { signInGate = gate }
            val repo = SargamAuthRepository(gateway)

            val inFlightLogin = async { repo.signInWithEmail("user@example.com", "secret123") }
            while (!repo.authState.value.isInProgress) {
                kotlinx.coroutines.yield()
            }

            // Sign out while login is still suspended inside gateway
            repo.signOut()
            assertNull(repo.currentAccount.value)
            assertEquals(AuthUiState.Idle, repo.authState.value)
            assertEquals(1, gateway.signOutCalls.get())

            // Duplicate call while original login still owns requestInProgress must be rejected
            val duplicate = repo.signUpWithEmail("other@example.com", "secret123")
            assertEquals(AuthUiState.Submitting, duplicate)
            assertEquals(0, gateway.signUpCalls.get())

            // Completing the stale login must NOT resurrect the session and must clean up backend
            gate.complete(Unit)
            val staleResult = inFlightLogin.await()
            assertEquals(AuthUiState.Idle, staleResult)
            assertNull(repo.currentAccount.value)
            assertEquals(AuthUiState.Idle, repo.authState.value)
            assertEquals(2, gateway.signOutCalls.get())

            // Once original request releases lock, a fresh login succeeds normally
            gateway.signInGate = null
            val freshLogin = repo.signInWithEmail("user@example.com", "secret123")
            assertTrue(freshLogin is AuthUiState.Authenticated)
        }

    @Test
    fun `session revocation calls gateway signOut and external null listener resets Authenticated state`() =
        runBlocking {
            val gateway = FakeSargamAuthGateway()
            val repo = SargamAuthRepository(gateway)

            val authState = repo.signInWithGoogle("google-token")
            assertTrue(authState is AuthUiState.Authenticated)

            // External sign-out/revocation event moves authState back to Idle
            gateway.authListener?.invoke(null)
            assertNull(repo.currentAccount.value)
            assertEquals(AuthUiState.Idle, repo.authState.value)

            // Re-auth then simulate SESSION_REVOKED from gateway
            val revokeGateway =
                FakeSargamAuthGateway(initialAccount = passwordAccount(uid = "uid-rev")).apply {
                    nextLinkResult =
                        AuthGatewayResult.Failure(
                            kind = AuthFailureKind.SESSION_REVOKED,
                            message = "revoked",
                        )
                }
            val revokeRepo = SargamAuthRepository(revokeGateway)
            val err = revokeRepo.linkGoogleAccount("token") as AuthUiState.Error
            assertEquals(AuthFailureKind.SESSION_REVOKED, err.kind)
            assertNull(revokeRepo.currentAccount.value)
            assertEquals(1, revokeGateway.signOutCalls.get())
        }
}
