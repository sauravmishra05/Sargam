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
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.utils.SensitivePreferences
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FirebaseRestAuthGatewayTest {
    private lateinit var testDir: File
    private lateinit var dsJob: kotlinx.coroutines.CompletableJob
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var tokenStore: FirebaseAuthTokenStore
    private val nowMs = AtomicLong(1_700_000_000_000L)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 53).toByte() }, "AES"))
        testDir = File(context.cacheDir, "firebase_rest_test_${System.nanoTime()}").apply { mkdirs() }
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

    private fun createGateway(
        apiKey: String = "test-web-api-key-placeholder",
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): FirebaseRestAuthGateway {
        val client = HttpClient(MockEngine(handler)) { expectSuccess = false }
        return FirebaseRestAuthGateway(
            apiKey = apiKey,
            tokenStore = tokenStore,
            httpClient = client,
            clock = { nowMs.get() },
        )
    }

    private fun MockRequestHandleScope.jsonResponse(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ): HttpResponseData =
        respond(
            content = body,
            status = status,
            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
        )

    @Test
    fun `email sign up succeeds, sends email and password, and persists encrypted tokens`() =
        runBlocking {
            var capturedBody = ""
            var capturedPath = ""
            val gateway =
                createGateway { request ->
                    capturedPath = request.url.encodedPath
                    capturedBody = (request.body as TextContent).text
                    jsonResponse(
                        """
                        {
                          "localId": "uid-signup-1",
                          "email": "new@example.com",
                          "idToken": "id-token-1",
                          "refreshToken": "refresh-token-1",
                          "expiresIn": "3600"
                        }
                        """.trimIndent(),
                    )
                }

            val result = gateway.signUpWithEmail("new@example.com", "strongPass1!")
            assertTrue(result is AuthGatewayResult.Success)
            val account = (result as AuthGatewayResult.Success).account
            assertEquals("uid-signup-1", account.uid)
            assertEquals("new@example.com", account.email)
            assertFalse(account.isAnonymous)
            assertTrue(account.hasPasswordProvider)
            assertEquals("/v1/accounts:signUp", capturedPath)
            assertTrue(capturedBody.contains("\"email\":\"new@example.com\""))
            assertTrue(capturedBody.contains("\"password\":\"strongPass1!\""))
            assertTrue(capturedBody.contains("\"returnSecureToken\":true"))

            val stored = tokenStore.loadSession()
            assertNotNull(stored)
            assertEquals("uid-signup-1", stored!!.uid)
            assertEquals("id-token-1", stored.idToken)
            assertEquals("refresh-token-1", stored.refreshToken)
            assertEquals(nowMs.get() + 3_600_000L, stored.expiresAtEpochMs)
        }

    @Test
    fun `email sign up rejects incomplete response preventing accidental anonymous session`() =
        runBlocking {
            val gateway =
                createGateway {
                    jsonResponse("""{"idToken":"only-id","refreshToken":"only-ref","expiresIn":"3600"}""")
                }
            val result = gateway.signUpWithEmail("new@example.com", "strongPass1!")
            assertTrue(result is AuthGatewayResult.Failure)
            assertEquals(AuthFailureKind.GENERAL, (result as AuthGatewayResult.Failure).kind)
            assertNull(tokenStore.loadSession())
        }

    @Test
    fun `email sign in succeeds and failure maps invalid credentials without leaking raw message`() =
        runBlocking {
            val failGateway =
                createGateway {
                    jsonResponse(
                        """{"error":{"code":400,"message":"INVALID_LOGIN_CREDENTIALS : RAW_SECRET_DETAIL"}}""",
                        status = HttpStatusCode.BadRequest,
                    )
                }
            val fail = failGateway.signInWithEmail("user@example.com", "wrong")
            assertTrue(fail is AuthGatewayResult.Failure)
            val failure = fail as AuthGatewayResult.Failure
            assertEquals(AuthFailureKind.INVALID_CREDENTIALS, failure.kind)
            assertFalse(failure.message.contains("RAW_SECRET_DETAIL"))

            val okGateway =
                createGateway { request ->
                    assertEquals("/v1/accounts:signInWithPassword", request.url.encodedPath)
                    jsonResponse(
                        """
                        {
                          "localId": "uid-login-1",
                          "email": "user@example.com",
                          "idToken": "id-login-1",
                          "refreshToken": "ref-login-1",
                          "expiresIn": "3600"
                        }
                        """.trimIndent(),
                    )
                }
            val ok = okGateway.signInWithEmail("user@example.com", "correctPass")
            assertTrue(ok is AuthGatewayResult.Success)
            assertEquals("uid-login-1", (ok as AuthGatewayResult.Success).account.uid)
        }

    @Test
    fun `password reset sends OOB request, hides EMAIL_NOT_FOUND, and maps INVALID_EMAIL`() =
        runBlocking {
            val okGateway =
                createGateway { request ->
                    assertEquals("/v1/accounts:sendOobCode", request.url.encodedPath)
                    val body = (request.body as TextContent).text
                    assertTrue(body.contains("\"requestType\":\"PASSWORD_RESET\""))
                    jsonResponse("""{"email":"user@example.com"}""")
                }
            assertEquals(PasswordResetResult.Sent, okGateway.sendPasswordResetEmail("user@example.com"))

            val notFoundGateway =
                createGateway {
                    jsonResponse(
                        """{"error":{"code":400,"message":"EMAIL_NOT_FOUND"}}""",
                        status = HttpStatusCode.BadRequest,
                    )
                }
            assertEquals(PasswordResetResult.Sent, notFoundGateway.sendPasswordResetEmail("missing@example.com"))

            val invalidGateway =
                createGateway {
                    jsonResponse(
                        """{"error":{"code":400,"message":"INVALID_EMAIL"}}""",
                        status = HttpStatusCode.BadRequest,
                    )
                }
            val invalid = invalidGateway.sendPasswordResetEmail("bad")
            assertTrue(invalid is PasswordResetResult.Failure)
            assertEquals(AuthFailureKind.INVALID_EMAIL, (invalid as PasswordResetResult.Failure).kind)
        }

    @Test
    fun `expired access token refreshes once for concurrent callers and updates encrypted store`() =
        runBlocking {
            tokenStore.saveSession(
                StoredFirebaseSession(
                    uid = "uid-refresh",
                    email = "user@example.com",
                    idToken = "old-id-token",
                    refreshToken = "old-refresh-token",
                    expiresAtEpochMs = nowMs.get() - 5_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                ),
            )

            val refreshCalls = AtomicInteger(0)
            val gateway =
                createGateway { request ->
                    assertEquals("/v1/token", request.url.encodedPath)
                    refreshCalls.incrementAndGet()
                    delay(40)
                    jsonResponse(
                        """
                        {
                          "user_id": "uid-refresh",
                          "id_token": "new-id-token",
                          "refresh_token": "new-refresh-token",
                          "expires_in": "3600"
                        }
                        """.trimIndent(),
                    )
                }

            val results =
                listOf(
                    async { gateway.refreshIdToken(force = false) },
                    async { gateway.refreshIdToken(force = false) },
                ).awaitAll()

            results.forEach { assertTrue(it is AuthGatewayResult.Success) }
            assertEquals(1, refreshCalls.get())
            val stored = tokenStore.loadSession()
            assertEquals("new-id-token", stored?.idToken)
            assertEquals("new-refresh-token", stored?.refreshToken)
        }

    @Test
    fun `revoked refresh token clears persisted session and notifies listeners`() =
        runBlocking {
            tokenStore.saveSession(
                StoredFirebaseSession(
                    uid = "uid-revoked",
                    email = "user@example.com",
                    idToken = "expired-id",
                    refreshToken = "revoked-ref",
                    expiresAtEpochMs = nowMs.get() - 1_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                ),
            )

            val observed = mutableListOf<AuthAccount?>()
            val gateway =
                createGateway {
                    jsonResponse(
                        """{"error":{"code":400,"message":"INVALID_REFRESH_TOKEN"}}""",
                        status = HttpStatusCode.BadRequest,
                    )
                }
            gateway.observeAuthState { observed.add(it) }

            val restored = gateway.restoreSession()
            assertNull(restored)
            assertNull(tokenStore.loadSession())
            assertTrue(observed.lastOrNull() == null)
        }

    @Test
    fun `network failure returns NETWORK and preserves stored session during restore`() =
        runBlocking {
            tokenStore.saveSession(
                StoredFirebaseSession(
                    uid = "uid-offline",
                    email = "offline@example.com",
                    idToken = "expired-id",
                    refreshToken = "valid-ref",
                    expiresAtEpochMs = nowMs.get() - 1_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                ),
            )

            val gateway = createGateway { throw IOException("No internet connection") }

            val signInResult = gateway.signInWithEmail("user@example.com", "secret123")
            assertTrue(signInResult is AuthGatewayResult.Failure)
            assertEquals(AuthFailureKind.NETWORK, (signInResult as AuthGatewayResult.Failure).kind)

            val restored = gateway.restoreSession()
            assertNotNull(restored)
            assertEquals("uid-offline", restored!!.uid)
            assertNotNull(tokenStore.loadSession())
        }

    @Test
    fun `missing api key and google operations fail with CONFIGURATION without network calls`() =
        runBlocking {
            val networkCalls = AtomicInteger(0)
            val noKeyGateway =
                createGateway(apiKey = "   ") {
                    networkCalls.incrementAndGet()
                    jsonResponse("{}")
                }
            assertEquals(
                AuthFailureKind.CONFIGURATION,
                (noKeyGateway.signInWithEmail("a@b.com", "secret123") as AuthGatewayResult.Failure).kind,
            )
            assertEquals(
                AuthFailureKind.CONFIGURATION,
                (noKeyGateway.sendPasswordResetEmail("a@b.com") as PasswordResetResult.Failure).kind,
            )
            assertEquals(
                AuthFailureKind.CONFIGURATION,
                (noKeyGateway.refreshIdToken() as AuthGatewayResult.Failure).kind,
            )
            assertEquals(0, networkCalls.get())

            val gateway =
                createGateway {
                    networkCalls.incrementAndGet()
                    jsonResponse("{}")
                }
            assertFalse(gateway.capabilities.supportsGoogleSignIn)
            assertFalse(gateway.capabilities.supportsAccountLinking)
            assertEquals(
                AuthFailureKind.CONFIGURATION,
                (gateway.signInWithGoogle("token") as AuthGatewayResult.Failure).kind,
            )
            assertEquals(
                AuthFailureKind.CONFIGURATION,
                (gateway.linkGoogleCredential("token") as AuthGatewayResult.Failure).kind,
            )
            assertEquals(0, networkCalls.get())
        }

    @Test
    fun `fetchCurrentAccount refreshes expired token and clears disabled user`() =
        runBlocking {
            tokenStore.saveSession(
                StoredFirebaseSession(
                    uid = "uid-disabled",
                    email = "disabled@example.com",
                    idToken = "expired-id",
                    refreshToken = "valid-ref",
                    expiresAtEpochMs = nowMs.get() - 1_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                ),
            )
            val gateway =
                createGateway { request ->
                    when (request.url.encodedPath) {
                        "/v1/token" ->
                            jsonResponse(
                                """{"user_id":"uid-disabled","id_token":"fresh-id","refresh_token":"fresh-ref","expires_in":"3600"}""",
                            )
                        "/v1/accounts:lookup" ->
                            jsonResponse(
                                """{"users":[{"localId":"uid-disabled","email":"disabled@example.com","disabled":true,"providerUserInfo":[{"providerId":"password"}]}]}""",
                            )
                        else -> error("Unexpected path: ${request.url.encodedPath}")
                    }
                }
            val result = gateway.fetchCurrentAccount()
            assertEquals(AuthFailureKind.ACCOUNT_DISABLED, (result as AuthGatewayResult.Failure).kind)
            assertNull(tokenStore.loadSession())
        }

    @Test
    fun `firebase REST error mapping covers all required auth error codes`() {
        assertEquals(AuthFailureKind.EMAIL_ALREADY_IN_USE, FirebaseRestAuthGateway.mapFirebaseRestError("EMAIL_EXISTS"))
        assertEquals(AuthFailureKind.INVALID_EMAIL, FirebaseRestAuthGateway.mapFirebaseRestError("INVALID_EMAIL"))
        assertEquals(
            AuthFailureKind.WEAK_PASSWORD,
            FirebaseRestAuthGateway.mapFirebaseRestError("WEAK_PASSWORD : Password should be at least 6 characters"),
        )
        assertEquals(AuthFailureKind.INVALID_CREDENTIALS, FirebaseRestAuthGateway.mapFirebaseRestError("INVALID_PASSWORD"))
        assertEquals(AuthFailureKind.INVALID_CREDENTIALS, FirebaseRestAuthGateway.mapFirebaseRestError("EMAIL_NOT_FOUND"))
        assertEquals(AuthFailureKind.INVALID_CREDENTIALS, FirebaseRestAuthGateway.mapFirebaseRestError("INVALID_LOGIN_CREDENTIALS"))
        assertEquals(AuthFailureKind.ACCOUNT_DISABLED, FirebaseRestAuthGateway.mapFirebaseRestError("USER_DISABLED"))
        assertEquals(AuthFailureKind.SESSION_REVOKED, FirebaseRestAuthGateway.mapFirebaseRestError("TOKEN_EXPIRED"))
        assertEquals(AuthFailureKind.SESSION_REVOKED, FirebaseRestAuthGateway.mapFirebaseRestError("INVALID_REFRESH_TOKEN"))
        assertEquals(
            AuthFailureKind.SESSION_REVOKED,
            FirebaseRestAuthGateway.mapFirebaseRestError("USER_NOT_FOUND", isSessionOperation = true),
        )
        assertEquals(
            AuthFailureKind.INVALID_CREDENTIALS,
            FirebaseRestAuthGateway.mapFirebaseRestError("USER_NOT_FOUND", isSessionOperation = false),
        )
        assertEquals(AuthFailureKind.RATE_LIMITED, FirebaseRestAuthGateway.mapFirebaseRestError("TOO_MANY_ATTEMPTS_TRY_LATER"))
        assertEquals(AuthFailureKind.OPERATION_NOT_ALLOWED, FirebaseRestAuthGateway.mapFirebaseRestError("OPERATION_NOT_ALLOWED"))
        assertEquals(
            AuthFailureKind.USER_COLLISION,
            FirebaseRestAuthGateway.mapFirebaseRestError("ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL"),
        )
        assertEquals(AuthFailureKind.CONFIGURATION, FirebaseRestAuthGateway.mapFirebaseRestError("API_KEY_INVALID"))
        assertEquals(AuthFailureKind.GENERAL, FirebaseRestAuthGateway.mapFirebaseRestError("SOMETHING_UNEXPECTED"))
    }
}
