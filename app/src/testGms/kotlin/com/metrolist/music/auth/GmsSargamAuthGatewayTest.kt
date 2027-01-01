/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.sync.FirestoreCloudSyncRemoteDataSource
import com.metrolist.music.utils.SensitivePreferences
import com.metrolist.music.utils.getSensitive
import com.metrolist.music.utils.setSensitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GmsSargamAuthGatewayTest {
    private class FakeGmsOperations(
        var activeUser: AuthAccount? = null,
    ) : GmsFirebaseAuthOperations {
        var nextEmailResult: AuthAccount? = activeUser
        var nextGoogleResult: AuthAccount? = null
        var nextLinkResult: AuthAccount? = null
        var throwOnOperation: Throwable? = null

        val createCalls = AtomicInteger(0)
        val signInCalls = AtomicInteger(0)
        val resetCalls = AtomicInteger(0)
        val googleCalls = AtomicInteger(0)
        val linkCalls = AtomicInteger(0)
        val signOutCalls = AtomicInteger(0)

        override fun currentAccount(): AuthAccount? = activeUser

        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) = Unit

        override suspend fun createUserWithEmailAndPassword(
            email: String,
            password: String,
        ): AuthAccount? {
            createCalls.incrementAndGet()
            throwOnOperation?.let { throw it }
            return nextEmailResult?.also { activeUser = it }
        }

        override suspend fun signInWithEmailAndPassword(
            email: String,
            password: String,
        ): AuthAccount? {
            signInCalls.incrementAndGet()
            throwOnOperation?.let { throw it }
            return nextEmailResult?.also { activeUser = it }
        }

        override suspend fun sendPasswordResetEmail(email: String) {
            resetCalls.incrementAndGet()
            throwOnOperation?.let { throw it }
        }

        override suspend fun signInWithGoogleIdToken(idToken: String): AuthAccount? {
            googleCalls.incrementAndGet()
            throwOnOperation?.let { throw it }
            return nextGoogleResult?.also { activeUser = it }
        }

        override suspend fun linkGoogleIdTokenToCurrentUser(idToken: String): AuthAccount? {
            linkCalls.incrementAndGet()
            throwOnOperation?.let { throw it }
            val current = activeUser ?: throw MissingCurrentUserException()
            return (nextLinkResult ?: current.copy(providerIds = current.providerIds + GOOGLE_AUTH_PROVIDER_ID))
                .also { activeUser = it }
        }

        override fun signOut() {
            signOutCalls.incrementAndGet()
            activeUser = null
        }
    }

    private lateinit var testDir: File
    private lateinit var dsJob: kotlinx.coroutines.CompletableJob
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var tokenStore: FirebaseAuthTokenStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 71).toByte() }, "AES"))
        testDir = File(context.cacheDir, "gms_auth_test_${System.nanoTime()}").apply { mkdirs() }
        dsJob = SupervisorJob()
        dataStore =
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(Dispatchers.IO + dsJob),
                produceFile = { File(testDir, FirebaseAuthTokenStore.DATASTORE_FILE_NAME) },
            )
        tokenStore = FirebaseAuthTokenStore(dataStore)
    }

    @After
    fun tearDown() {
        runBlocking {
            SensitivePreferences.setTestKey(null)
            dsJob.cancelAndJoin()
            testDir.deleteRecursively()
        }
    }

    @Test
    fun `gms gateway supports email auth, google sign-in, and explicit account linking`() =
        runBlocking {
            val ops = FakeGmsOperations()
            val gateway = GmsSargamAuthGateway(operations = ops, tokenStore = tokenStore)
            val repo = SargamAuthRepository(gateway)

            assertTrue(gateway.capabilities.supportsEmailPassword)
            assertTrue(gateway.capabilities.supportsGoogleSignIn)
            assertTrue(gateway.capabilities.supportsAccountLinking)

            // Sign up with email
            val emailAccount =
                AuthAccount(
                    uid = "gms-uid-1",
                    email = "user@example.com",
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                )
            ops.nextEmailResult = emailAccount
            val signedUp = repo.signUpWithEmail("user@example.com", "strongPass1!")
            assertTrue(signedUp is AuthUiState.Authenticated)
            assertEquals(1, ops.createCalls.get())

            // Explicitly link Google credential to active email account (preserves UID)
            val linked = repo.linkGoogleAccount("google-id-token-1")
            assertTrue(linked is AuthUiState.Authenticated)
            assertEquals(1, ops.linkCalls.get())
            assertEquals("gms-uid-1", (linked as AuthUiState.Authenticated).uid)
            assertEquals(
                setOf(PASSWORD_AUTH_PROVIDER_ID, GOOGLE_AUTH_PROVIDER_ID),
                linked.providerIds,
            )

            // Sign out clears Firebase SDK & token store without clearing YouTube Music credentials
            dataStore.edit { it.setSensitive(InnerTubeCookieKey, "SAPISID=ytm-keep") }
            tokenStore.saveSession(
                StoredFirebaseSession(
                    uid = "gms-uid-1",
                    email = "user@example.com",
                    idToken = "id-tok",
                    refreshToken = "ref-tok",
                    expiresAtEpochMs = 1_900_000_000_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID, GOOGLE_AUTH_PROVIDER_ID),
                ),
            )
            repo.signOut()
            assertEquals(1, ops.signOutCalls.get())
            assertNull(tokenStore.loadSession())
            assertEquals("SAPISID=ytm-keep", dataStore.data.first().getSensitive(InnerTubeCookieKey))
        }

    @Test
    fun `gms linkGoogleCredential requires active session and never silently merges on collision`() =
        runBlocking {
            val ops = FakeGmsOperations()
            val gateway = GmsSargamAuthGateway(operations = ops, tokenStore = tokenStore)

            val unauth = gateway.linkGoogleCredential("google-token")
            assertEquals(AuthFailureKind.RECENT_LOGIN_REQUIRED, (unauth as AuthGatewayResult.Failure).kind)
            assertEquals(0, ops.linkCalls.get())

            ops.activeUser =
                AuthAccount(
                    uid = "gms-uid-existing",
                    email = "existing@example.com",
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                )
            ops.throwOnOperation =
                FirebaseAuthUserCollisionException(
                    "ERROR_CREDENTIAL_ALREADY_IN_USE",
                    "raw internal collision message",
                )

            val collision = gateway.linkGoogleCredential("google-token") as AuthGatewayResult.Failure
            assertEquals(AuthFailureKind.USER_COLLISION, collision.kind)
            assertFalse(collision.message.contains("raw internal collision message"))
            assertEquals("gms-uid-existing", ops.activeUser?.uid)
        }

    @Test
    fun `gms password reset hides missing user and propagates cancellation`() =
        runBlocking {
            val ops = FakeGmsOperations()
            val gateway = GmsSargamAuthGateway(operations = ops, tokenStore = tokenStore)

            assertEquals(PasswordResetResult.Sent, gateway.sendPasswordResetEmail("user@example.com"))

            ops.throwOnOperation = FirebaseAuthInvalidUserException("ERROR_USER_NOT_FOUND", "not found")
            assertEquals(PasswordResetResult.Sent, gateway.sendPasswordResetEmail("missing@example.com"))

            ops.throwOnOperation = CancellationException("cancelled")
            var caught = false
            try {
                gateway.signInWithEmail("user@example.com", "secret123")
            } catch (_: CancellationException) {
                caught = true
            }
            assertTrue(caught)
        }

    @Test
    fun `gms error mapping handles SDK exceptions safely and Firestore remote source is available`() {
        assertEquals(
            AuthFailureKind.WEAK_PASSWORD,
            GmsSargamAuthGateway.mapException(
                FirebaseAuthWeakPasswordException("ERROR_WEAK_PASSWORD", "weak", "reason"),
                isSignUp = true,
            ).kind,
        )
        assertEquals(
            AuthFailureKind.EMAIL_ALREADY_IN_USE,
            GmsSargamAuthGateway.mapException(
                FirebaseAuthUserCollisionException("ERROR_EMAIL_ALREADY_IN_USE", "raw"),
                isSignUp = true,
            ).kind,
        )
        assertEquals(
            AuthFailureKind.INVALID_CREDENTIALS,
            GmsSargamAuthGateway.mapException(
                FirebaseAuthInvalidCredentialsException("ERROR_WRONG_PASSWORD", "raw"),
                isSignUp = false,
            ).kind,
        )
        assertEquals(
            AuthFailureKind.INVALID_EMAIL,
            GmsSargamAuthGateway.mapException(
                FirebaseAuthInvalidCredentialsException("ERROR_INVALID_EMAIL", "raw"),
                isSignUp = false,
            ).kind,
        )
        assertEquals(
            AuthFailureKind.ACCOUNT_DISABLED,
            GmsSargamAuthGateway.mapException(
                FirebaseAuthInvalidUserException("ERROR_USER_DISABLED", "raw"),
                isSignUp = false,
            ).kind,
        )
        assertEquals(
            AuthFailureKind.NETWORK,
            GmsSargamAuthGateway.mapException(
                FirebaseNetworkException("raw"),
                isSignUp = false,
            ).kind,
        )
        assertEquals(
            AuthFailureKind.SESSION_REVOKED,
            GmsSargamAuthGateway.mapErrorCode("ERROR_USER_TOKEN_EXPIRED"),
        )
        assertEquals(
            AuthFailureKind.RATE_LIMITED,
            GmsSargamAuthGateway.mapErrorCode("ERROR_TOO_MANY_REQUESTS"),
        )
        assertEquals(
            AuthFailureKind.OPERATION_NOT_ALLOWED,
            GmsSargamAuthGateway.mapErrorCode("ERROR_OPERATION_NOT_ALLOWED"),
        )
        assertEquals(
            AuthFailureKind.RECENT_LOGIN_REQUIRED,
            GmsSargamAuthGateway.mapErrorCode("ERROR_REQUIRES_RECENT_LOGIN"),
        )

        val gateway = PlatformAuthGatewayFactory.createSargamGateway(tokenStore)
        assertTrue(gateway is GmsSargamAuthGateway)
        assertTrue(FirestoreCloudSyncRemoteDataSource().isAvailable)
    }
}
