/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class Auth4StartupGateAndProtectionTest {
    private class RestoringFakeGateway(
        var restoredAccount: AuthAccount? = null,
        var restoreGate: CompletableDeferred<Unit>? = null,
        var throwOnRestore: Throwable? = null,
    ) : SargamAuthGateway {
        val restoreCalls = AtomicInteger(0)
        val signOutCalls = AtomicInteger(0)

        override val capabilities: AuthCapabilities =
            AuthCapabilities(
                supportsEmailPassword = true,
                supportsGoogleSignIn = false,
                supportsAccountLinking = false,
            )

        override fun currentAccount(): AuthAccount? = null

        override suspend fun restoreSession(): AuthAccount? {
            restoreCalls.incrementAndGet()
            val snapshot = restoredAccount
            restoreGate?.await()
            throwOnRestore?.let { throw it }
            return snapshot
        }

        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) = Unit

        override suspend fun signUpWithEmail(email: String, password: String): AuthGatewayResult =
            AuthGatewayResult.Failure(AuthFailureKind.GENERAL, "unused")

        override suspend fun signInWithEmail(email: String, password: String): AuthGatewayResult =
            AuthGatewayResult.Failure(AuthFailureKind.GENERAL, "unused")

        override suspend fun sendPasswordResetEmail(email: String): PasswordResetResult =
            PasswordResetResult.Sent

        override suspend fun signInWithGoogle(idToken: String): AuthGatewayResult =
            AuthGatewayResult.Failure(AuthFailureKind.CONFIGURATION, "unused")

        override suspend fun linkGoogleCredential(idToken: String): AuthGatewayResult =
            AuthGatewayResult.Failure(AuthFailureKind.CONFIGURATION, "unused")

        override suspend fun signOut() {
            signOutCalls.incrementAndGet()
            restoredAccount = null
        }
    }

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath")
    }

    @Test
    fun `repository restoreSession restores valid account and rejects anonymous or blank UIDs`() =
        runBlocking {
            val validAccount =
                AuthAccount(
                    uid = "uid-restored-1",
                    email = "user@example.com",
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                    isAnonymous = false,
                )
            val validRepo = SargamAuthRepository(RestoringFakeGateway(restoredAccount = validAccount))
            val restored = validRepo.restoreSession()
            assertEquals("uid-restored-1", restored?.uid)
            assertEquals("uid-restored-1", validRepo.currentUid)
            assertTrue(validRepo.authState.value is AuthUiState.Authenticated)

            val anonGateway =
                RestoringFakeGateway(
                    restoredAccount = AuthAccount(uid = "anon-1", providerIds = emptySet(), isAnonymous = true),
                )
            val anonRepo = SargamAuthRepository(anonGateway)
            assertNull(anonRepo.restoreSession())
            assertNull(anonRepo.currentAccount.value)
            assertEquals(1, anonGateway.signOutCalls.get())

            val blankGateway =
                RestoringFakeGateway(
                    restoredAccount = AuthAccount(uid = "   ", providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID)),
                )
            val blankRepo = SargamAuthRepository(blankGateway)
            assertNull(blankRepo.restoreSession())
            assertNull(blankRepo.currentAccount.value)
            assertEquals(1, blankGateway.signOutCalls.get())
        }

    @Test
    fun `concurrent restoreSession calls serialize and signOut during restore prevents resurrection`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val gateway =
                RestoringFakeGateway(
                    restoredAccount =
                        AuthAccount(
                            uid = "uid-race",
                            email = "race@example.com",
                            providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                        ),
                    restoreGate = gate,
                )
            val repo = SargamAuthRepository(gateway)

            val r1 = async { repo.restoreSession() }
            val r2 = async { repo.restoreSession() }
            delay(25)

            // Sign out while restore is still suspended inside gateway
            repo.signOut()
            gate.complete(Unit)
            val results = listOf(r1, r2).awaitAll()

            // First restore was invalidated by signOut; second saw cleared account
            assertTrue(results.all { it == null })
            assertNull(repo.currentAccount.value)
            assertEquals(AuthUiState.Idle, repo.authState.value)
            assertTrue(gateway.signOutCalls.get() >= 2)
        }

    @Test
    fun `restoreSession preserves existing offline session on transient exception and propagates cancellation`() =
        runBlocking {
            val existing =
                AuthAccount(
                    uid = "uid-offline",
                    email = "offline@example.com",
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                )
            val gateway =
                RestoringFakeGateway(
                    restoredAccount = existing,
                    throwOnRestore = RuntimeException("temporary failure"),
                )
            val repo = SargamAuthRepository(gateway)
            // Seed session first
            gateway.throwOnRestore = null
            assertEquals("uid-offline", repo.restoreSession()?.uid)

            // Now fail restore transiently — existing session must remain intact
            gateway.throwOnRestore = RuntimeException("offline")
            assertEquals("uid-offline", repo.restoreSession()?.uid)
            assertEquals("uid-offline", repo.currentUid)

            // Cancellation must propagate
            gateway.throwOnRestore = CancellationException("cancelled")
            var caught = false
            try {
                repo.restoreSession()
            } catch (_: CancellationException) {
                caught = true
            }
            assertTrue(caught)
        }

    @Test
    fun `App onCreate avoids main-thread runBlocking and delegates startup to StartupCoordinator`() {
        val appSrc = resolveProjectFile("app/src/main/kotlin/com/metrolist/music/App.kt").readText()
        val onCreateSection = appSrc.substringAfter("override fun onCreate()").substringBefore("private suspend fun initializeSettings()")
        assertFalse("App.onCreate must not call runBlocking", onCreateSection.contains("runBlocking("))
        assertTrue(onCreateSection.contains("startupCoordinator.start()"))
        assertTrue(onCreateSection.contains("startupCoordinator.awaitReady()"))
        assertTrue(onCreateSection.contains("cloudSyncManager.start(applicationScope)"))
    }

    @Test
    fun `MainActivity enforces 5-state startup gate and MusicService guards protected operations`() {
        val mainSrc = resolveProjectFile("app/src/main/kotlin/com/metrolist/music/MainActivity.kt").readText()
        assertTrue(mainSrc.contains("resolveStartupGateState("))
        assertTrue(mainSrc.contains("StartupGateState.Initializing"))
        assertTrue(mainSrc.contains("StartupGateState.RestoringSession"))
        assertTrue(mainSrc.contains("StartupGateState.RecoverableError"))
        assertTrue(mainSrc.contains("StartupGateState.SignedOut"))
        assertTrue(mainSrc.contains("StartupLoadingScreen("))
        assertTrue(mainSrc.contains("StartupErrorScreen("))
        assertTrue(mainSrc.contains("startupCoordinator.retry()"))
        assertTrue(mainSrc.contains("AuthScreen("))

        val serviceSrc =
            resolveProjectFile("app/src/main/kotlin/com/metrolist/music/playback/MusicService.kt")
                .readText()
                .replace("\r\n", "\n")
        assertTrue(serviceSrc.contains("if (!restoringQueue && !userSessionDataManager.isAuthenticated)"))
        assertTrue(serviceSrc.contains("val isSignedIn = userSessionDataManager.isAuthenticated"))
        assertTrue(serviceSrc.contains("fun toggleLike() {\n        if (!userSessionDataManager.isAuthenticated) return"))
        assertTrue(serviceSrc.contains("fun toggleLibrary() {\n        if (!userSessionDataManager.isAuthenticated) return"))
        assertTrue(serviceSrc.contains("fun addToTargetPlaylist() {\n        if (!userSessionDataManager.isAuthenticated) return"))
        assertTrue(serviceSrc.contains("fun toggleStartRadio() {\n        if (!userSessionDataManager.isAuthenticated) return"))
        assertTrue(serviceSrc.contains("private fun handleAlarmTrigger(intent: Intent) {\n        if (!userSessionDataManager.isAuthenticated) return"))
    }
}
