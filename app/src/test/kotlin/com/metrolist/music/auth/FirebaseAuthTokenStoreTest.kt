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
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.FirebaseAuthEmailKey
import com.metrolist.music.constants.FirebaseAuthIdTokenKey
import com.metrolist.music.constants.FirebaseAuthProviderIdsKey
import com.metrolist.music.constants.FirebaseAuthRefreshTokenKey
import com.metrolist.music.constants.FirebaseAuthTokenExpiryKey
import com.metrolist.music.constants.FirebaseAuthUidKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.utils.BackupPreferencesSanitizer
import com.metrolist.music.utils.SensitivePreferences
import com.metrolist.music.utils.getSensitive
import com.metrolist.music.utils.setSensitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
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
import java.security.GeneralSecurityException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FirebaseAuthTokenStoreTest {
    private lateinit var testDir: File
    private lateinit var dsJob: kotlinx.coroutines.CompletableJob
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var tokenStore: FirebaseAuthTokenStore
    private lateinit var testKey: SecretKey

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        testKey = SecretKeySpec(ByteArray(32) { (it + 41).toByte() }, "AES")
        SensitivePreferences.setTestKey(testKey)
        testDir = File(context.cacheDir, "firebase_token_store_test_${System.nanoTime()}").apply { mkdirs() }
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
    fun `all six firebase auth keys are registered for encryption and excluded from backups`() {
        val keys =
            listOf(
                FirebaseAuthIdTokenKey,
                FirebaseAuthRefreshTokenKey,
                FirebaseAuthTokenExpiryKey,
                FirebaseAuthUidKey,
                FirebaseAuthEmailKey,
                FirebaseAuthProviderIdsKey,
            )
        keys.forEach { key ->
            assertTrue("Expected encrypted key: ${key.name}", SensitivePreferences.isEncryptedAtRestKey(key))
            assertTrue(
                "Expected excluded from backups: ${key.name}",
                BackupPreferencesSanitizer.isSensitiveCredentialKey(key),
            )
            assertFalse(
                "Must not be grouped with YouTube auth keys: ${key.name}",
                key.name in BackupPreferencesSanitizer.YOUTUBE_AUTH_KEY_NAMES,
            )
        }
    }

    @Test
    fun `saveSession encrypts all fields at rest and loadSession decrypts them accurately`() =
        runBlocking {
            val session =
                StoredFirebaseSession(
                    uid = "uid-rest-123",
                    email = "listener@example.com",
                    idToken = "id-token-placeholder-xyz",
                    refreshToken = "refresh-token-placeholder-abc",
                    expiresAtEpochMs = 1_900_000_000_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID, GOOGLE_AUTH_PROVIDER_ID),
                )

            tokenStore.saveSession(session)

            val rawPrefs = dataStore.data.first()
            listOf(
                FirebaseAuthUidKey,
                FirebaseAuthEmailKey,
                FirebaseAuthIdTokenKey,
                FirebaseAuthRefreshTokenKey,
                FirebaseAuthTokenExpiryKey,
                FirebaseAuthProviderIdsKey,
            ).forEach { key ->
                val raw = rawPrefs[key]
                assertNotNull("Expected stored value for ${key.name}", raw)
                assertTrue("Expected encrypted envelope for ${key.name}", SensitivePreferences.isEncryptedValue(raw))
            }
            assertFalse(rawPrefs[FirebaseAuthIdTokenKey]!!.contains("id-token-placeholder-xyz"))
            assertFalse(rawPrefs[FirebaseAuthRefreshTokenKey]!!.contains("refresh-token-placeholder-abc"))

            val reloaded = FirebaseAuthTokenStore(dataStore).loadSession()
            assertEquals(session, reloaded)
        }

    @Test
    fun `saveSession fails closed when keystore encryption is unavailable`() =
        runBlocking {
            SensitivePreferences.setTestKeyProvider(
                object : SensitivePreferences.KeyProvider {
                    override fun getOrCreateSecretKey(): SecretKey =
                        throw GeneralSecurityException("Keystore unavailable")

                    override fun getExistingSecretKey(): SecretKey? = null
                },
            )

            var caught: Exception? = null
            try {
                tokenStore.saveSession(
                    StoredFirebaseSession(
                        uid = "uid-1",
                        email = "a@example.com",
                        idToken = "tok-id",
                        refreshToken = "tok-ref",
                        expiresAtEpochMs = 1_900_000_000_000L,
                        providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                    ),
                )
            } catch (e: SensitivePreferences.SensitiveStorageException) {
                caught = e
            }

            assertNotNull("Expected fail-closed SensitiveStorageException", caught)
            val rawPrefs = dataStore.data.first()
            assertNull(rawPrefs[FirebaseAuthIdTokenKey])
            assertNull(rawPrefs[FirebaseAuthRefreshTokenKey])
            assertNull(tokenStore.cachedSession())
        }

    @Test
    fun `clear removes only firebase auth keys and preserves youtube music credentials`() =
        runBlocking {
            dataStore.edit { prefs ->
                prefs.setSensitive(InnerTubeCookieKey, "SAPISID=keep-ytm-cookie")
                prefs.setSensitive(VisitorDataKey, "keep-visitor-data")
                prefs.setSensitive(DataSyncIdKey, "keep-datasync-id")
                prefs.setSensitive(AccountEmailKey, "ytm@example.com")
                prefs.setSensitive(AccountChannelHandleKey, "@ytmhandle")
            }

            tokenStore.saveSession(
                StoredFirebaseSession(
                    uid = "uid-clear",
                    email = "firebase@example.com",
                    idToken = "id-tok",
                    refreshToken = "ref-tok",
                    expiresAtEpochMs = 1_900_000_000_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                ),
            )

            tokenStore.clear()

            assertNull(tokenStore.cachedSession())
            assertNull(tokenStore.loadSession())

            val prefs = dataStore.data.first()
            assertNull(prefs[FirebaseAuthIdTokenKey])
            assertNull(prefs[FirebaseAuthRefreshTokenKey])
            assertNull(prefs[FirebaseAuthTokenExpiryKey])
            assertNull(prefs[FirebaseAuthUidKey])
            assertNull(prefs[FirebaseAuthEmailKey])
            assertNull(prefs[FirebaseAuthProviderIdsKey])

            // YouTube Music credentials must remain intact
            assertEquals("SAPISID=keep-ytm-cookie", prefs.getSensitive(InnerTubeCookieKey))
            assertEquals("keep-visitor-data", prefs.getSensitive(VisitorDataKey))
            assertEquals("keep-datasync-id", prefs.getSensitive(DataSyncIdKey))
            assertEquals("ytm@example.com", prefs.getSensitive(AccountEmailKey))
            assertEquals("@ytmhandle", prefs.getSensitive(AccountChannelHandleKey))
        }

    @Test
    fun `loadSession returns null safely on tampered ciphertext or wrong key`() =
        runBlocking {
            tokenStore.saveSession(
                StoredFirebaseSession(
                    uid = "uid-1",
                    email = "a@example.com",
                    idToken = "id-tok",
                    refreshToken = "ref-tok",
                    expiresAtEpochMs = 1_900_000_000_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                ),
            )

            SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 99).toByte() }, "AES"))
            val reloaded = FirebaseAuthTokenStore(dataStore).loadSession()
            assertNull(reloaded)
        }

    @Test
    fun `saveSession rejects anonymous or unsupported providers and expiry check handles skew`() =
        runBlocking {
            var threw = false
            try {
                tokenStore.saveSession(
                    StoredFirebaseSession(
                        uid = "uid-anon",
                        email = null,
                        idToken = "tok",
                        refreshToken = "ref",
                        expiresAtEpochMs = 10_000L,
                        providerIds = emptySet(),
                    ),
                )
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue(threw)

            val session =
                StoredFirebaseSession(
                    uid = "uid-1",
                    email = "a@example.com",
                    idToken = "tok",
                    refreshToken = "ref",
                    expiresAtEpochMs = 100_000L,
                    providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID),
                )
            assertFalse(session.isTokenExpired(nowEpochMs = 30_000L, skewMs = 60_000L))
            assertTrue(session.isTokenExpired(nowEpochMs = 40_000L, skewMs = 60_000L))
            assertTrue(session.copy(expiresAtEpochMs = 0L).isTokenExpired(nowEpochMs = 1_000L))
        }
}
