/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.DynamicThemeKey
import com.metrolist.music.constants.EnableLastFMScrobblingKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.constants.LastFMUsernameKey
import com.metrolist.music.constants.ListenTogetherIsHostKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.constants.ListenTogetherSessionTimestampKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.PlayerVolumeKey
import com.metrolist.music.constants.ProxyEnabledKey
import com.metrolist.music.constants.ProxyPasswordKey
import com.metrolist.music.constants.ProxyTypeKey
import com.metrolist.music.constants.ProxyUrlKey
import com.metrolist.music.constants.ProxyUsernameKey
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.playback.MusicService
import com.metrolist.music.utils.BackupArchiveCrypto
import com.metrolist.music.utils.BackupContainerFormat
import com.metrolist.music.utils.BackupPreferencesSanitizer
import com.metrolist.music.utils.RecoveryOutcome
import com.metrolist.music.utils.RestoreStage
import com.metrolist.music.utils.RestoreTransactionManager
import com.metrolist.music.utils.SensitivePreferences
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getSensitive
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.utils.setSensitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
import org.w3c.dom.Element
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BackupRestoreSecurityTest {
    private class SimulatedProcessDeathError : Error("Simulated sudden process death")

    private lateinit var context: Context
    private lateinit var database: MusicDatabase
    private lateinit var testDir: File
    private lateinit var logRecorder: RecordingTree
    private var seq = 0

    private val primaryTestKey: SecretKey = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
    private val wrongTestKey: SecretKey = SecretKeySpec(ByteArray(32) { (it + 99).toByte() }, "AES")

    private val testSecrets = listOf(
        "SAPISID=secret_sapisid_cookie_value_9911; SID=secret_sid_value_8822",
        "secret_visitor_data_token_7733",
        "secret_data_sync_id_6644",
        "private.user@example.com",
        "@privateHandle99",
        "sk-or-v1-secret-openrouter-api-key-5511",
        "secret-deepl-api-key-4411:fx",
        "secret_proxy_user_3311",
        "secret_proxy_password_2211",
        "secret_lastfm_session_1111",
        "secret_listen_together_jwt_0011",
        "ROOM7788",
        "lt_secret_user_id_9900",
    )

    @Before
    fun setup() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        SensitivePreferences.setTestKey(primaryTestKey)
        testDir = File(context.cacheDir, "t").apply {
            deleteRecursively()
            mkdirs()
        }
        cleanStagingDirs()
        RestoreTransactionManager.deleteJournalAndPrefsBackup(context)
        context.dataStore.edit { it.clear() }
        resetDatabaseFiles()
        database = InternalDatabase.newInstance(context)
        logRecorder = RecordingTree()
        Timber.plant(logRecorder)
    }

    @After
    fun tearDown() {
        runBlocking {
            Timber.uproot(logRecorder)
            runCatching { database.close() }
            RestoreTransactionManager.deleteJournalAndPrefsBackup(context)
            context.dataStore.edit { it.clear() }
            resetDatabaseFiles()
            cleanStagingDirs()
            testDir.deleteRecursively()
            SensitivePreferences.setTestKey(null)
        }
    }

    @Test
    fun `backup excludes secrets and keeps settings`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "song_1", title = "Backup Track"))
            }

            val beforeSnapshot = context.dataStore.data.first().asMap().toMap()
            val backupFile = File(testDir, "safe.backup")
            val viewModel = BackupRestoreViewModel(database)

            val result = viewModel.createSanitizedBackup(context, Uri.fromFile(backupFile))
            assertTrue("Backup should succeed", result.isSuccess)
            assertTrue("Backup file should exist", backupFile.exists())

            val entries = readZipEntries(backupFile)
            assertTrue("Backup must include settings.preferences_pb", entries.containsKey(BackupRestoreViewModel.SETTINGS_FILENAME))
            assertTrue("Backup must include song.db", entries.containsKey(InternalDatabase.DB_NAME))

            val extractedSettings = File(testDir, "extracted_settings.preferences_pb")
            extractedSettings.writeBytes(entries.getValue(BackupRestoreViewModel.SETTINGS_FILENAME))

            // Raw protobuf payload must not contain any test secret values or Keystore envelopes
            val rawProtoText = extractedSettings.readBytes().decodeToString(throwOnInvalidSequence = false)
            assertFalse(rawProtoText.contains(SensitivePreferences.ENCRYPTED_PREFIX))
            testSecrets.forEach { secret ->
                assertFalse("Exported backup protobuf leaked sensitive value", rawProtoText.contains(secret))
            }

            // Parsed preferences must contain zero sensitive keys and preserve all ordinary settings
            val exportedPrefs = BackupPreferencesSanitizer.readPreferencesFile(extractedSettings)
            BackupPreferencesSanitizer.SENSITIVE_CREDENTIAL_KEY_NAMES.forEach { sensitiveKeyName ->
                assertNull(
                    "Sensitive key $sensitiveKeyName must be absent from backup",
                    exportedPrefs[stringPreferencesKey(sensitiveKeyName)],
                )
                assertFalse(
                    "Sensitive key $sensitiveKeyName must not appear in exported keys",
                    exportedPrefs.asMap().keys.any { it.name == sensitiveKeyName },
                )
            }

            assertNormalSettingsMatch(exportedPrefs)

            // Original live DataStore must remain completely unchanged
            val afterSnapshot = context.dataStore.data.first().asMap()
            assertEquals("Live DataStore must not be mutated during backup", beforeSnapshot, afterSnapshot)

            assertLogsContainNoSecrets()
            assertNoStagingTempFilesRemain()
        }

    @Test
    fun `sensitive credentials are encrypted at rest in datastore`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)

            val prefs = context.dataStore.data.first()
            SensitivePreferences.ENCRYPTED_STRING_KEYS.forEachIndexed { idx, key ->
                val rawStored = prefs[key]
                assertNotNull("Missing stored entry for ${key.name}", rawStored)
                assertTrue(
                    "Credential ${key.name} must be encrypted at rest",
                    SensitivePreferences.isEncryptedValue(rawStored),
                )
                assertEquals(testSecrets[idx], prefs.getSensitive(key))
            }

            val datastoreFile = File(context.filesDir, "datastore/settings.preferences_pb")
            assertTrue("Live DataStore file should exist", datastoreFile.exists())
            val rawDiskBytesText = datastoreFile.readBytes().decodeToString(throwOnInvalidSequence = false)
            testSecrets.forEach { secret ->
                assertFalse("Plaintext secret leaked to DataStore disk file", rawDiskBytesText.contains(secret))
            }
            assertLogsContainNoSecrets()
        }

    @Test
    fun `legacy plaintext migration is idempotent and non-destructive on keystore failure`() =
        runBlocking {
            // Seed legacy plaintext secrets directly into DataStore.
            context.dataStore.edit { prefs ->
                SensitivePreferences.ENCRYPTED_STRING_KEYS.forEachIndexed { idx, key ->
                    prefs[key] = testSecrets[idx]
                }
                prefs[DarkModeKey] = "ON"
            }

            // Simulate unavailable Keystore during first launch migration attempt.
            SensitivePreferences.setTestKeyProvider(
                object : SensitivePreferences.KeyProvider {
                    override fun getOrCreateSecretKey(): SecretKey {
                        throw GeneralSecurityException("Simulated Keystore unavailable")
                    }

                    override fun getExistingSecretKey(): SecretKey? = null
                },
            )

            val failedAttempt = SensitivePreferences.migratePlaintextCredentials(context.dataStore)
            assertTrue(failedAttempt.migratedKeys.isEmpty())
            assertEquals(
                SensitivePreferences.ENCRYPTED_STRING_KEYS.map { it.name }.toSet(),
                failedAttempt.failedKeys,
            )

            // Plaintext credentials must NOT be wiped on Keystore failure and remain readable.
            val prefsAfterFailure = context.dataStore.data.first()
            SensitivePreferences.ENCRYPTED_STRING_KEYS.forEachIndexed { idx, key ->
                assertEquals(testSecrets[idx], prefsAfterFailure.getSensitive(key))
            }
            assertEquals("ON", prefsAfterFailure[DarkModeKey])

            // Recover Keystore and run migration -> all keys encrypted cleanly.
            SensitivePreferences.setTestKey(primaryTestKey)
            val firstSuccess = SensitivePreferences.migratePlaintextCredentials(context.dataStore)
            assertTrue(firstSuccess.failedKeys.isEmpty())
            assertEquals(
                SensitivePreferences.ENCRYPTED_STRING_KEYS.map { it.name }.toSet(),
                firstSuccess.migratedKeys,
            )

            val migratedPrefs = context.dataStore.data.first()
            SensitivePreferences.ENCRYPTED_STRING_KEYS.forEachIndexed { idx, key ->
                assertTrue(SensitivePreferences.isEncryptedValue(migratedPrefs[key]))
                assertEquals(testSecrets[idx], migratedPrefs.getSensitive(key))
            }

            // Running migration again must be a no-op (idempotent).
            val secondPass = SensitivePreferences.migratePlaintextCredentials(context.dataStore)
            assertTrue(secondPass.migratedKeys.isEmpty())
            assertTrue(secondPass.failedKeys.isEmpty())
            assertEquals(
                SensitivePreferences.ENCRYPTED_STRING_KEYS.map { it.name }.toSet(),
                secondPass.alreadyEncryptedKeys,
            )
            assertLogsContainNoSecrets()
        }

    @Test
    fun `unavailable or wrong keystore key fails closed on write and never persists plaintext`() =
        runBlocking {
            populateLiveSecrets(context)
            val originalEncryptedDeepl = context.dataStore.data.first()[DeeplApiKey]

            // Switch to wrong key -> reading encrypted values safely returns null instead of crashing.
            SensitivePreferences.setTestKey(wrongTestKey)
            val withWrongKey = context.dataStore.data.first()
            assertNull(withWrongKey.getSensitive(InnerTubeCookieKey))
            assertNull(withWrongKey.getSensitive(OpenRouterApiKey))

            // Unavailable key on write must fail closed without persisting plaintext or overwriting existing value.
            SensitivePreferences.setTestKeyProvider(
                object : SensitivePreferences.KeyProvider {
                    override fun getOrCreateSecretKey(): SecretKey {
                        throw GeneralSecurityException("Keystore unavailable")
                    }

                    override fun getExistingSecretKey(): SecretKey? = null
                },
            )
            var thrown: Throwable? = null
            try {
                context.dataStore.edit { prefs ->
                    prefs.setSensitive(DeeplApiKey, "secret_never_plaintext")
                }
            } catch (e: SensitivePreferences.SensitiveStorageException) {
                thrown = e
            }
            assertTrue("Direct edit must throw SensitiveStorageException", thrown is SensitivePreferences.SensitiveStorageException)

            val saved = context.safeDataStoreEdit { prefs ->
                prefs.setSensitive(DeeplApiKey, "secret_never_plaintext")
            }
            assertFalse("safeDataStoreEdit must return false when encryption fails", saved)

            val afterFailedWrite = context.dataStore.data.first()
            assertEquals(
                "Existing encrypted value must remain untouched after failed write",
                originalEncryptedDeepl,
                afterFailedWrite[DeeplApiKey],
            )
            assertFalse(
                "Plaintext must never be persisted on encryption failure",
                afterFailedWrite[DeeplApiKey].orEmpty().contains("secret_never_plaintext"),
            )
            assertLogsContainNoSecrets("secret_never_plaintext")

            // Non-sensitive preference writes continue working even when Keystore is unavailable.
            val normalSaved = context.safeDataStoreEdit { prefs ->
                prefs[DarkModeKey] = "OFF"
            }
            assertTrue("Non-sensitive write should still succeed", normalSaved)
            assertEquals("OFF", context.dataStore.data.first()[DarkModeKey])
        }

    @Test
    fun `malformed encrypted prefix value is encrypted and never bypasses encryption`() =
        runBlocking {
            val spoofedPrefixedSecret = "${SensitivePreferences.ENCRYPTED_PREFIX}not-valid-base64!!!"

            // Valid Keystore encrypts the spoofed value as plaintext and roundtrips it intact.
            val saved = context.safeDataStoreEdit { prefs ->
                prefs.setSensitive(DeeplApiKey, spoofedPrefixedSecret)
            }
            assertTrue(saved)
            val stored = context.dataStore.data.first()
            val rawStored = stored[DeeplApiKey]
            assertTrue(SensitivePreferences.isEncryptedValue(rawStored))
            assertFalse("Spoofed prefixed value must not be stored verbatim", rawStored == spoofedPrefixedSecret)
            assertEquals(spoofedPrefixedSecret, stored.getSensitive(DeeplApiKey))

            // Unavailable Keystore still fails closed on malformed prefixed input.
            SensitivePreferences.setTestKeyProvider(
                object : SensitivePreferences.KeyProvider {
                    override fun getOrCreateSecretKey(): SecretKey {
                        throw GeneralSecurityException("Keystore unavailable")
                    }

                    override fun getExistingSecretKey(): SecretKey? = null
                },
            )
            val failed = context.safeDataStoreEdit { prefs ->
                prefs.setSensitive(OpenRouterApiKey, spoofedPrefixedSecret)
            }
            assertFalse("Malformed prefixed value must fail closed when Keystore is unavailable", failed)
            assertNull(context.dataStore.data.first()[OpenRouterApiKey])
            assertLogsContainNoSecrets(spoofedPrefixedSecret)
        }

    @Test
    fun `cross-key encrypted envelope cannot bypass encryption for destination key`() =
        runBlocking {
            val cookieEnvelope = SensitivePreferences.encryptValue(InnerTubeCookieKey.name, "test_cookie_placeholder")
            assertTrue(SensitivePreferences.isEncryptedValue(cookieEnvelope))

            val saved = context.safeDataStoreEdit { prefs ->
                prefs.setSensitive(DeeplApiKey, cookieEnvelope)
            }
            assertTrue(saved)

            val storedPrefs = context.dataStore.data.first()
            val storedForDeepl = storedPrefs[DeeplApiKey]
            assertTrue(SensitivePreferences.isEncryptedValue(storedForDeepl))
            assertFalse(
                "Envelope bound to InnerTubeCookieKey must not be accepted verbatim for DeeplApiKey",
                storedForDeepl == cookieEnvelope,
            )
            // Decrypting under DeeplApiKey yields the literal envelope string that was wrapped as plaintext
            assertEquals(cookieEnvelope, storedPrefs.getSensitive(DeeplApiKey))
            // Stored ciphertext must fail decryption if re-bound to InnerTubeCookieKey AAD
            assertNull(SensitivePreferences.decryptValue(InnerTubeCookieKey.name, storedForDeepl))
        }

    @Test
    fun `multi-key safeDataStoreEdit rolls back atomically on encryption failure`() =
        runBlocking {
            populateLiveSecrets(context)
            context.dataStore.edit { prefs ->
                prefs[DarkModeKey] = "ON"
            }
            val originalDarkMode = context.dataStore.data.first()[DarkModeKey]
            val originalEncryptedDeepl = context.dataStore.data.first()[DeeplApiKey]

            SensitivePreferences.setTestKeyProvider(
                object : SensitivePreferences.KeyProvider {
                    override fun getOrCreateSecretKey(): SecretKey {
                        throw GeneralSecurityException("Keystore unavailable")
                    }

                    override fun getExistingSecretKey(): SecretKey? = null
                },
            )

            val saved = context.safeDataStoreEdit { prefs ->
                prefs[DarkModeKey] = "OFF"
                prefs.setSensitive(DeeplApiKey, "should_rollback_secret")
            }

            assertFalse("safeDataStoreEdit must return false when sensitive write fails", saved)
            val afterRollback = context.dataStore.data.first()
            assertEquals("Non-sensitive write in same edit must roll back", originalDarkMode, afterRollback[DarkModeKey])
            assertEquals("Existing sensitive value must remain unchanged", originalEncryptedDeepl, afterRollback[DeeplApiKey])
            assertLogsContainNoSecrets("should_rollback_secret")
        }

    @Test
    fun `valid encrypted envelope pass-through is not double-encrypted`() =
        runBlocking {
            val originalPlaintext = "test_openrouter_placeholder"
            val validEnvelope = SensitivePreferences.encryptValue(OpenRouterApiKey.name, originalPlaintext)

            val saved = context.safeDataStoreEdit { prefs ->
                prefs.setSensitive(OpenRouterApiKey, validEnvelope)
            }
            assertTrue(saved)

            val storedPrefs = context.dataStore.data.first()
            assertEquals(
                "Valid envelope for same key must be stored verbatim without double-encryption",
                validEnvelope,
                storedPrefs[OpenRouterApiKey],
            )
            assertEquals(originalPlaintext, storedPrefs.getSensitive(OpenRouterApiKey))
        }

    @Test
    fun `partial migration encrypts successful keys defers failures and retries idempotently`() =
        runBlocking {
            val cookiePlain = "legacy_cookie_placeholder"
            val visitorPlain = "legacy_visitor_placeholder"
            val openRouterPlain = "legacy_openrouter_placeholder"
            val deeplPlain = "legacy_deepl_placeholder"

            context.dataStore.edit { prefs ->
                prefs[InnerTubeCookieKey] = cookiePlain
                prefs[VisitorDataKey] = visitorPlain
                prefs[OpenRouterApiKey] = openRouterPlain
                prefs[DeeplApiKey] = deeplPlain
            }

            var encryptionAttempts = 0
            SensitivePreferences.setTestKeyProvider(
                object : SensitivePreferences.KeyProvider {
                    override fun getOrCreateSecretKey(): SecretKey {
                        encryptionAttempts++
                        if (encryptionAttempts <= 2) {
                            return primaryTestKey
                        }
                        throw GeneralSecurityException("Transient Keystore failure")
                    }

                    override fun getExistingSecretKey(): SecretKey = primaryTestKey
                },
            )

            val partialResult = SensitivePreferences.migratePlaintextCredentials(context.dataStore)
            assertEquals(
                setOf(InnerTubeCookieKey.name, VisitorDataKey.name),
                partialResult.migratedKeys,
            )
            assertEquals(
                setOf(OpenRouterApiKey.name, DeeplApiKey.name),
                partialResult.failedKeys,
            )

            val afterPartial = context.dataStore.data.first()
            assertTrue(SensitivePreferences.isEncryptedValue(afterPartial[InnerTubeCookieKey]))
            assertTrue(SensitivePreferences.isEncryptedValue(afterPartial[VisitorDataKey]))
            assertEquals(cookiePlain, afterPartial.getSensitive(InnerTubeCookieKey))
            assertEquals(visitorPlain, afterPartial.getSensitive(VisitorDataKey))
            assertEquals(openRouterPlain, afterPartial[OpenRouterApiKey])
            assertEquals(deeplPlain, afterPartial[DeeplApiKey])

            // Restore Keystore and retry migration -> only deferred keys migrate.
            SensitivePreferences.setTestKey(primaryTestKey)
            val retryResult = SensitivePreferences.migratePlaintextCredentials(context.dataStore)
            assertEquals(
                setOf(InnerTubeCookieKey.name, VisitorDataKey.name),
                retryResult.alreadyEncryptedKeys,
            )
            assertEquals(
                setOf(OpenRouterApiKey.name, DeeplApiKey.name),
                retryResult.migratedKeys,
            )
            assertTrue(retryResult.failedKeys.isEmpty())

            val afterRetry = context.dataStore.data.first()
            listOf(
                Pair(InnerTubeCookieKey, cookiePlain),
                Pair(VisitorDataKey, visitorPlain),
                Pair(OpenRouterApiKey, openRouterPlain),
                Pair(DeeplApiKey, deeplPlain),
            ).forEach { (key, expected) ->
                assertTrue(SensitivePreferences.isEncryptedValue(afterRetry[key]))
                assertEquals(expected, afterRetry.getSensitive(key))
            }

            // Third pass must be a complete no-op (idempotent).
            val idempotentResult = SensitivePreferences.migratePlaintextCredentials(context.dataStore)
            assertTrue(idempotentResult.migratedKeys.isEmpty())
            assertTrue(idempotentResult.failedKeys.isEmpty())
            assertEquals(
                setOf(
                    InnerTubeCookieKey.name,
                    VisitorDataKey.name,
                    OpenRouterApiKey.name,
                    DeeplApiKey.name,
                ),
                idempotentResult.alreadyEncryptedKeys,
            )
        }

    @Test
    fun `null removal and empty sensitive values succeed when keystore is unavailable`() =
        runBlocking {
            populateLiveSecrets(context)

            SensitivePreferences.setTestKeyProvider(
                object : SensitivePreferences.KeyProvider {
                    override fun getOrCreateSecretKey(): SecretKey {
                        throw GeneralSecurityException("Keystore unavailable")
                    }

                    override fun getExistingSecretKey(): SecretKey? = null
                },
            )

            val saved = context.safeDataStoreEdit { prefs ->
                prefs.setSensitive(InnerTubeCookieKey, null)
                prefs.setSensitive(DeeplApiKey, "")
            }

            assertTrue("Null removal and empty writes must not require encryption", saved)
            val after = context.dataStore.data.first()
            assertNull(after[InnerTubeCookieKey])
            assertEquals("", after[DeeplApiKey])
            assertEquals("", after.getSensitive(DeeplApiKey))
        }

    @Test
    fun `encrypted backup roundtrip restores settings and database while keeping live secrets`() =
        runBlocking {
            // Device A creates an encrypted backup
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "enc_song_1", title = "Encrypted Backup Song"))
            }

            val backupPassword = "Sargam!Backup#Password9".toCharArray()
            val backupFile = File(testDir, "encrypted_roundtrip.backup")
            val viewModel = BackupRestoreViewModel(database)
            val createResult = viewModel.createSanitizedBackup(
                context = context,
                uri = Uri.fromFile(backupFile),
                password = backupPassword.copyOf(),
                pbkdf2Iterations = BackupArchiveCrypto.MIN_PBKDF2_ITERATIONS,
            )
            assertTrue("Encrypted backup should succeed", createResult.isSuccess)
            assertEquals(BackupContainerFormat.ENCRYPTED, BackupArchiveCrypto.detectFormat(backupFile))

            // Encrypted file on disk must not expose ZIP header, settings, or secrets
            val rawEncryptedBytes = backupFile.readBytes()
            val rawEncryptedText = rawEncryptedBytes.decodeToString(throwOnInvalidSequence = false)
            assertTrue(rawEncryptedText.startsWith("SARGAM_BK_V1"))
            assertFalse(rawEncryptedBytes.take(4).toByteArray().contentEquals(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
            assertFalse(rawEncryptedText.contains("Listener Display Name"))
            assertFalse(rawEncryptedText.contains("proxy.example.com"))
            testSecrets.forEach { secret ->
                assertFalse("Encrypted backup leaked secret", rawEncryptedText.contains(secret))
            }

            // Preview detects encrypted header (compatible isValidBackup = true) without claiming contents validated
            val preview = viewModel.previewBackup(context, Uri.fromFile(backupFile))
            assertTrue(preview.isValidBackup)
            assertTrue(preview.isEncrypted)
            assertFalse(preview.isContentsValidated)

            // Replace device state with Device B before restoring
            context.dataStore.edit { prefs ->
                prefs.clear()
                prefs.setSensitive(InnerTubeCookieKey, "SAPISID=device_b_live_cookie")
                prefs.setSensitive(OpenRouterApiKey, "device_b_openrouter_key")
                prefs[AccountNameKey] = "Device B Name"
                prefs[DarkModeKey] = "OFF"
                prefs[DynamicThemeKey] = false
            }
            withContext(Dispatchers.IO) {
                database.close()
                resetDatabaseFiles()
                database = InternalDatabase.newInstance(context)
                database.insert(SongEntity(id = "device_b_song", title = "Device B Song"))
            }

            val restoreViewModel = BackupRestoreViewModel(database)
            val restoreResult = restoreViewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(backupFile),
                clearAuthData = false,
                restartAppOnSuccess = false,
                password = backupPassword.copyOf(),
                allowUnencryptedBackup = false,
            )
            assertEquals(RestoreResult.Success, restoreResult)

            val restoredPrefs = context.dataStore.data.first()
            // Device B live secrets stay intact & encrypted
            assertEquals("SAPISID=device_b_live_cookie", restoredPrefs.getSensitive(InnerTubeCookieKey))
            assertEquals("device_b_openrouter_key", restoredPrefs.getSensitive(OpenRouterApiKey))
            assertTrue(SensitivePreferences.isEncryptedValue(restoredPrefs[InnerTubeCookieKey]))
            assertNull(restoredPrefs.getSensitive(LastFMSessionKey))
            // Device A normal settings restored
            assertNormalSettingsMatch(restoredPrefs)

            // Database singleton is reopened and reflects Device A song
            assertTrue("Database singleton must reopen on commit", restoreViewModel.database.isOpen)
            withContext(Dispatchers.IO) {
                assertEquals("Encrypted Backup Song", restoreViewModel.database.getSongById("enc_song_1")?.song?.title)
                assertNull(restoreViewModel.database.getSongById("device_b_song"))
            }

            assertLogsContainNoSecrets("SAPISID=device_b_live_cookie", "device_b_openrouter_key", "Sargam!Backup#Password9")
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
        }

    @Test
    fun `encrypted backup rejects missing wrong tampered and truncated inputs`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "live_guard", title = "Live Guard Song"))
            }

            val backupFile = File(testDir, "guarded.backup")
            val viewModel = BackupRestoreViewModel(database)
            assertTrue(
                viewModel.createSanitizedBackup(
                    context = context,
                    uri = Uri.fromFile(backupFile),
                    password = "RightPassword123".toCharArray(),
                    pbkdf2Iterations = BackupArchiveCrypto.MIN_PBKDF2_ITERATIONS,
                ).isSuccess,
            )

            // Mutate live DB & prefs slightly to verify failed restores leave current state untouched
            context.dataStore.edit { it[AccountNameKey] = "Current Guard Name" }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()

            // 1. Missing / empty password
            assertEquals(
                RestoreResult.PasswordRequired,
                viewModel.restoreFromUri(context, Uri.fromFile(backupFile), password = null, restartAppOnSuccess = false),
            )
            assertEquals(
                RestoreResult.PasswordRequired,
                viewModel.restoreFromUri(context, Uri.fromFile(backupFile), password = CharArray(0), restartAppOnSuccess = false),
            )

            // 2. Wrong password
            assertEquals(
                RestoreResult.WrongPassword,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(backupFile),
                    password = "WrongPassword123".toCharArray(),
                    restartAppOnSuccess = false,
                ),
            )

            // 3. Tampered ciphertext / GCM tag byte
            val tamperedPayloadFile = File(testDir, "tampered_payload.backup")
            val payloadBytes = backupFile.readBytes()
            payloadBytes[payloadBytes.size - 1] = (payloadBytes.last().toInt() xor 0xFF).toByte()
            tamperedPayloadFile.writeBytes(payloadBytes)
            assertEquals(
                RestoreResult.WrongPassword,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(tamperedPayloadFile),
                    password = "RightPassword123".toCharArray(),
                    restartAppOnSuccess = false,
                ),
            )

            // 4. Tampered header byte (AAD mismatch)
            val tamperedHeaderFile = File(testDir, "tampered_header.backup")
            val headerBytes = backupFile.readBytes()
            headerBytes[20] = (headerBytes[20].toInt() xor 0x01).toByte()
            tamperedHeaderFile.writeBytes(headerBytes)
            assertEquals(
                RestoreResult.WrongPassword,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(tamperedHeaderFile),
                    password = "RightPassword123".toCharArray(),
                    restartAppOnSuccess = false,
                ),
            )

            // 5. Truncated encrypted files
            val truncatedHeaderFile = File(testDir, "truncated_header.backup").apply {
                writeBytes(backupFile.readBytes().copyOfRange(0, 30))
            }
            val truncatedPreview = viewModel.previewBackup(context, Uri.fromFile(truncatedHeaderFile))
            assertFalse(truncatedPreview.isValidBackup)
            assertFalse(truncatedPreview.isContentsValidated)

            val tamperedPreview = viewModel.previewBackup(context, Uri.fromFile(tamperedPayloadFile))
            assertTrue(tamperedPreview.isValidBackup)
            assertTrue(tamperedPreview.isEncrypted)
            assertFalse(tamperedPreview.isContentsValidated)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(truncatedHeaderFile),
                    password = "RightPassword123".toCharArray(),
                    restartAppOnSuccess = false,
                ),
            )

            val truncatedBodyFile = File(testDir, "truncated_body.backup").apply {
                val orig = backupFile.readBytes()
                writeBytes(orig.copyOfRange(0, (orig.size / 2).coerceAtLeast(65)))
            }
            val truncatedBodyResult = viewModel.restoreFromUri(
                context,
                Uri.fromFile(truncatedBodyFile),
                password = "RightPassword123".toCharArray(),
                restartAppOnSuccess = false,
            )
            assertTrue(
                "Truncated encrypted body must be rejected (was $truncatedBodyResult)",
                truncatedBodyResult == RestoreResult.WrongPassword || truncatedBodyResult == RestoreResult.Failed,
            )

            // 6. Truncated legacy ZIP archive (must fail loudly, never silently skip entries)
            val validLegacyZip = createLegacyPlaintextBackupZip(
                dbVersion = withContext(Dispatchers.IO) { database.openHelper.writableDatabase.version },
                songId = "trunc_zip",
                songTitle = "Truncated Zip Song",
            )
            val truncatedZip = File(testDir, "truncated_zip.backup").apply {
                val orig = validLegacyZip.readBytes()
                writeBytes(orig.copyOfRange(0, orig.size / 2))
            }
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(truncatedZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                ),
            )

            // Verify live data stayed untouched across every rejection
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            withContext(Dispatchers.IO) {
                assertEquals("Live Guard Song", database.getSongById("live_guard")?.song?.title)
            }
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
            assertLogsContainNoSecrets()
        }

    @Test
    fun `legacy unencrypted zip rejected without explicit confirmation`() =
        runBlocking {
            populateLiveSecrets(context)
            context.dataStore.edit { it[AccountNameKey] = "Keep Live Unconfirmed" }
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "keep_unconfirmed", title = "Keep Live Unconfirmed"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()

            val legacyZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "legacy_blocked",
                songTitle = "Should Not Restore Yet",
            )

            val viewModel = BackupRestoreViewModel(database)
            val preview = viewModel.previewBackup(context, Uri.fromFile(legacyZip))
            assertTrue(preview.isValidBackup)
            assertFalse(preview.isEncrypted)
            assertTrue(preview.isContentsValidated)

            val result = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(legacyZip),
                allowUnencryptedBackup = false,
                restartAppOnSuccess = false,
            )
            assertEquals(RestoreResult.UnencryptedConfirmationRequired, result)
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            withContext(Dispatchers.IO) {
                assertEquals("Keep Live Unconfirmed", database.getSongById("keep_unconfirmed")?.song?.title)
                assertNull(database.getSongById("legacy_blocked"))
            }
            assertNoStagingTempFilesRemain()
        }

    @Test
    fun `restore sanitizes legacy backup and keeps live credentials`() =
        runBlocking {
            context.dataStore.edit { prefs ->
                prefs.setSensitive(InnerTubeCookieKey, "SAPISID=device_live_cookie_keep_me")
                prefs.setSensitive(VisitorDataKey, "device_live_visitor_keep_me")
                prefs.setSensitive(DataSyncIdKey, "device_live_sync_keep_me")
                prefs.setSensitive(AccountEmailKey, "device@example.com")
                prefs.setSensitive(AccountChannelHandleKey, "@deviceHandle")
                prefs.setSensitive(OpenRouterApiKey, "device_live_openrouter_keep_me")
                prefs.setSensitive(DeeplApiKey, "device_live_deepl_keep_me")
                prefs.setSensitive(ProxyUsernameKey, "device_proxy_user")
                prefs.setSensitive(ProxyPasswordKey, "device_proxy_pass")
                prefs.setSensitive(LastFMSessionKey, "device_lastfm_session")
                prefs.setSensitive(ListenTogetherSessionTokenKey, "device_lt_token")
                prefs.setSensitive(ListenTogetherRoomCodeKey, "LIVE99")
                prefs.setSensitive(ListenTogetherUserIdKey, "device_lt_user")
                prefs[ListenTogetherIsHostKey] = true
                prefs[ListenTogetherSessionTimestampKey] = 987654321L
                prefs[AccountNameKey] = "Old Device Name"
                prefs[DarkModeKey] = "OFF"
                prefs[DynamicThemeKey] = false
            }

            val currentDbVersion = withContext(Dispatchers.IO) {
                database.openHelper.writableDatabase.version
            }
            val legacyZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "legacy_song_1",
                songTitle = "Legacy Restored Track",
            )

            val viewModel = BackupRestoreViewModel(database)
            val preview = viewModel.previewBackup(context, Uri.fromFile(legacyZip))
            assertTrue(preview.isValidBackup)
            assertFalse(preview.isEncrypted)
            assertTrue(preview.isContentsValidated)
            assertTrue(preview.hasSettings)
            assertTrue(preview.hasDatabase)
            assertTrue(preview.hasSkippedCredentials)
            assertEquals(15, preview.skippedCredentialCount)

            val restoreResult = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(legacyZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
            )
            assertEquals(RestoreResult.Success, restoreResult)

            val restoredPrefs = context.dataStore.data.first()

            // Device credentials must be preserved and still encrypted at rest
            assertEquals("SAPISID=device_live_cookie_keep_me", restoredPrefs.getSensitive(InnerTubeCookieKey))
            assertTrue(SensitivePreferences.isEncryptedValue(restoredPrefs[InnerTubeCookieKey]))
            assertEquals("device_live_visitor_keep_me", restoredPrefs.getSensitive(VisitorDataKey))
            assertEquals("device_live_sync_keep_me", restoredPrefs.getSensitive(DataSyncIdKey))
            assertEquals("device@example.com", restoredPrefs.getSensitive(AccountEmailKey))
            assertEquals("@deviceHandle", restoredPrefs.getSensitive(AccountChannelHandleKey))
            assertEquals("device_live_openrouter_keep_me", restoredPrefs.getSensitive(OpenRouterApiKey))
            assertEquals("device_live_deepl_keep_me", restoredPrefs.getSensitive(DeeplApiKey))
            assertEquals("device_proxy_user", restoredPrefs.getSensitive(ProxyUsernameKey))
            assertEquals("device_proxy_pass", restoredPrefs.getSensitive(ProxyPasswordKey))
            assertEquals("device_lastfm_session", restoredPrefs.getSensitive(LastFMSessionKey))
            assertEquals("device_lt_token", restoredPrefs.getSensitive(ListenTogetherSessionTokenKey))
            assertEquals("LIVE99", restoredPrefs.getSensitive(ListenTogetherRoomCodeKey))
            assertEquals("device_lt_user", restoredPrefs.getSensitive(ListenTogetherUserIdKey))
            assertEquals(true, restoredPrefs[ListenTogetherIsHostKey])
            assertEquals(987654321L, restoredPrefs[ListenTogetherSessionTimestampKey])

            // Ordinary settings from backup must be restored
            assertNormalSettingsMatch(restoredPrefs)

            // Reopened Room singleton reflects restored song
            assertTrue(database.isOpen)
            withContext(Dispatchers.IO) {
                assertEquals("Legacy Restored Track", database.getSongById("legacy_song_1")?.song?.title)
            }

            assertLogsContainNoSecrets("device_live_cookie_keep_me", "device_live_openrouter_keep_me")
            assertNoStagingTempFilesRemain()
        }

    @Test
    fun `restore legacy backup into empty datastore adds no secrets`() =
        runBlocking {
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.openHelper.writableDatabase.version
            }
            val legacyZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "fresh_song",
                songTitle = "Fresh Song",
            )

            val viewModel = BackupRestoreViewModel(database)
            val restoreResult = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(legacyZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
            )
            assertEquals(RestoreResult.Success, restoreResult)

            val restoredPrefs = context.dataStore.data.first()
            BackupPreferencesSanitizer.SENSITIVE_CREDENTIAL_KEY_NAMES.forEach { keyName ->
                assertFalse(
                    "Legacy credential key $keyName must not be introduced into empty DataStore",
                    restoredPrefs.asMap().keys.any { it.name == keyName },
                )
            }
            assertNormalSettingsMatch(restoredPrefs)
            assertLogsContainNoSecrets()
            assertNoStagingTempFilesRemain()
        }

    @Test
    fun `restore with clearAuthData clears only youtube auth`() =
        runBlocking {
            context.dataStore.edit { prefs ->
                prefs.setSensitive(InnerTubeCookieKey, "SAPISID=device_live_cookie_clear_me")
                prefs.setSensitive(VisitorDataKey, "device_live_visitor_clear_me")
                prefs.setSensitive(DataSyncIdKey, "device_live_sync_clear_me")
                prefs.setSensitive(AccountEmailKey, "device@example.com")
                prefs.setSensitive(AccountChannelHandleKey, "@deviceHandle")
                prefs.setSensitive(OpenRouterApiKey, "device_live_openrouter_keep_me")
                prefs.setSensitive(LastFMSessionKey, "device_lastfm_keep_me")
            }

            val currentDbVersion = withContext(Dispatchers.IO) {
                database.openHelper.writableDatabase.version
            }
            val legacyZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "clear_auth_song",
                songTitle = "Clear Auth Track",
            )

            val viewModel = BackupRestoreViewModel(database)
            val restoreResult = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(legacyZip),
                clearAuthData = true,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
            )
            assertEquals(RestoreResult.Success, restoreResult)

            val restoredPrefs = context.dataStore.data.first()
            assertNull(restoredPrefs.getSensitive(InnerTubeCookieKey))
            assertNull(restoredPrefs.getSensitive(VisitorDataKey))
            assertNull(restoredPrefs.getSensitive(DataSyncIdKey))
            assertNull(restoredPrefs.getSensitive(AccountEmailKey))
            assertNull(restoredPrefs.getSensitive(AccountChannelHandleKey))
            assertEquals("device_live_openrouter_keep_me", restoredPrefs.getSensitive(OpenRouterApiKey))
            assertEquals("device_lastfm_keep_me", restoredPrefs.getSensitive(LastFMSessionKey))
            assertNormalSettingsMatch(restoredPrefs)
            assertLogsContainNoSecrets("device_live_cookie_clear_me", "device_live_openrouter_keep_me")
            assertNoStagingTempFilesRemain()
        }

    @Test
    fun `backup and restore work with empty prefs and wal shm`() =
        runBlocking {
            val emptyBackupFile = File(testDir, "empty_prefs.backup")
            val viewModel = BackupRestoreViewModel(database)
            val backupResult = viewModel.createSanitizedBackup(context, Uri.fromFile(emptyBackupFile))
            assertTrue(backupResult.isSuccess)

            val entries = readZipEntries(emptyBackupFile)
            assertTrue(entries.containsKey(BackupRestoreViewModel.SETTINGS_FILENAME))
            assertTrue(entries.containsKey(InternalDatabase.DB_NAME))

            val currentDbVersion = withContext(Dispatchers.IO) {
                database.openHelper.writableDatabase.version
            }
            val walShmBackup = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "wal_song",
                songTitle = "WAL Layout Song",
                includeWalAndShm = true,
            )
            val restoreResult = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(walShmBackup),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
            )
            assertEquals(RestoreResult.Success, restoreResult)
            assertNoStagingTempFilesRemain()
        }

    @Test
    fun `backup failure cleans temp files and leaks nothing`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)

            val viewModel = BackupRestoreViewModel(database)
            val unwritableTarget = Uri.fromFile(File(testDir, "missing_parent_dir/backup.zip"))

            val result = viewModel.createSanitizedBackup(
                context,
                unwritableTarget,
                password = "BackupFailurePwd1".toCharArray(),
                pbkdf2Iterations = BackupArchiveCrypto.MIN_PBKDF2_ITERATIONS,
            )
            assertTrue("Unwritable destination must fail clearly", result.isFailure)
            assertNoStagingTempFilesRemain()
            assertLogsContainNoSecrets("BackupFailurePwd1")
        }

    @Test
    fun `restore failures keep live data and clean temp files`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val liveDbBytes = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "keep_me", title = "Keep Live DB Song"))
                database.checkpoint()
                File(database.openHelper.writableDatabase.path!!).readBytes()
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()

            val viewModel = BackupRestoreViewModel(database)

            // 1. Corrupted settings.preferences_pb
            val corruptedPrefsZip = File(testDir, "corrupted_prefs.backup")
            writeZip(
                corruptedPrefsZip,
                mapOf(
                    BackupRestoreViewModel.SETTINGS_FILENAME to byteArrayOf(0x01, 0x02, 0x7F, -1, -2),
                    InternalDatabase.DB_NAME to liveDbBytes,
                ),
            )
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(corruptedPrefsZip),
                    restartAppOnSuccess = false,
                    allowUnencryptedBackup = true,
                ),
            )
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            assertNoStagingTempFilesRemain()

            // 2. Incompatible future DB version 999
            val futureDbZip = createLegacyPlaintextBackupZip(
                dbVersion = 999,
                songId = "future_song",
                songTitle = "Future Song",
            )
            assertEquals(
                RestoreResult.IncompatibleDatabase,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(futureDbZip),
                    restartAppOnSuccess = false,
                    allowUnencryptedBackup = true,
                ),
            )
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            val retainedTitle = withContext(Dispatchers.IO) {
                database.getSongById("keep_me")?.song?.title
            }
            assertEquals("Keep Live DB Song", retainedTitle)
            assertNoStagingTempFilesRemain()

            // 3. Archive missing expected entries
            val emptyZip = File(testDir, "missing_entries.backup")
            writeZip(emptyZip, mapOf("unrelated.txt" to "hello".toByteArray()))
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(emptyZip),
                    restartAppOnSuccess = false,
                    allowUnencryptedBackup = true,
                ),
            )
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            assertNoStagingTempFilesRemain()
            assertLogsContainNoSecrets()
        }

    @Test
    fun `rollback db when datastore fails after db swap`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "orig_ds_fail", title = "Original Before DS Fail"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()

            val incomingZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "new_ds_fail",
                songTitle = "Incoming Should Rollback",
            )

            val viewModel = BackupRestoreViewModel(database)
            val result = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(incomingZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
                hooks = RestoreTransactionHooks(
                    applyPreferences = { _, _, _ -> error("Simulated DataStore write failure") },
                ),
            )

            assertEquals(RestoreResult.Failed, result)
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())

            // Same database singleton must reopen on rollback and serve original DB data.
            assertTrue("Database singleton must reopen on rollback", database.isOpen)
            withContext(Dispatchers.IO) {
                assertEquals("Original Before DS Fail", database.getSongById("orig_ds_fail")?.song?.title)
                assertNull(database.getSongById("new_ds_fail"))
            }

            assertFalse(RestoreTransactionManager.journalFile(context).exists())
            assertFalse(RestoreTransactionManager.prefsBackupFile(context).exists())
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
            assertLogsContainNoSecrets()
        }

    @Test
    fun `rollback preserves live state when db promotion fails`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "orig_promote", title = "Original Before Promote Fail"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()

            val incomingZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "new_promote",
                songTitle = "Incoming Promote Fail",
            )

            val viewModel = BackupRestoreViewModel(database)
            val result = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(incomingZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
                hooks = RestoreTransactionHooks(
                    promoteDatabase = { _, _ -> error("Simulated DB promotion failure") },
                ),
            )

            assertEquals(RestoreResult.Failed, result)
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            assertTrue(database.isOpen)
            withContext(Dispatchers.IO) {
                assertEquals("Original Before Promote Fail", database.getSongById("orig_promote")?.song?.title)
                assertNull(database.getSongById("new_promote"))
            }

            assertFalse(RestoreTransactionManager.journalFile(context).exists())
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
            assertLogsContainNoSecrets()
        }

    @Test
    fun `rollback both stores when later step fails after datastore`() =
        runBlocking {
            populateLiveSecrets(context)
            context.dataStore.edit { prefs ->
                prefs[AccountNameKey] = "Original Listener"
                prefs[DarkModeKey] = "OFF"
                prefs[DynamicThemeKey] = false
            }
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "orig_later", title = "Original Before Later Fail"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()

            val queueFile = context.filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).apply {
                writeText("original-queue-state")
            }

            val incomingZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "new_later",
                songTitle = "Incoming Before Later Fail",
            )

            var sawNewPrefsBeforeCommit = false
            var sawClearedYoutubeBeforeCommit = false
            var sawNewDbBeforeCommit = false

            val viewModel = BackupRestoreViewModel(database)
            val result = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(incomingZip),
                clearAuthData = true,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
                hooks = RestoreTransactionHooks(
                    beforeCommit = {
                        val midPrefs = context.dataStore.data.first()
                        sawNewPrefsBeforeCommit = midPrefs[DarkModeKey] == "ON" && midPrefs[AccountNameKey] == "Listener Display Name"
                        sawClearedYoutubeBeforeCommit = midPrefs.getSensitive(InnerTubeCookieKey) == null
                        val dbPath = context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath
                        val checkDb = InternalDatabase.newInstance(context)
                        try {
                            sawNewDbBeforeCommit = checkDb.getSongById("new_later") != null && File(dbPath).exists()
                        } finally {
                            checkDb.close()
                        }
                        error("Simulated post-DataStore failure")
                    },
                ),
            )

            assertEquals(RestoreResult.Failed, result)
            assertTrue("DataStore should have updated before failure hook", sawNewPrefsBeforeCommit)
            assertTrue("clearAuthData should have applied before failure hook", sawClearedYoutubeBeforeCommit)
            assertTrue("Database should have swapped before failure hook", sawNewDbBeforeCommit)

            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            assertTrue(queueFile.exists())
            assertEquals("original-queue-state", queueFile.readText())
            assertTrue(database.isOpen)

            withContext(Dispatchers.IO) {
                assertEquals("Original Before Later Fail", database.getSongById("orig_later")?.song?.title)
                assertNull(database.getSongById("new_later"))
            }

            assertFalse(RestoreTransactionManager.journalFile(context).exists())
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
            assertLogsContainNoSecrets()
        }

    @Test
    fun `rollback error returns failure and keeps recovery backup`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "orig_rb_err", title = "Original Rollback Error"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()

            val incomingZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "new_rb_err",
                songTitle = "Incoming Rollback Error",
            )

            val viewModel = BackupRestoreViewModel(database)
            val dbRollbackFailureResult = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(incomingZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
                hooks = RestoreTransactionHooks(
                    applyPreferences = { _, _, _ -> error("Simulated DataStore failure") },
                    rollbackDatabase = { _, _ -> error("Simulated DB rollback IO failure") },
                ),
            )

            assertEquals(RestoreResult.Failed, dbRollbackFailureResult)
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())

            val dbBackupFile = File("${context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath}.restore_backup")
            assertTrue("Recovery DB backup must be preserved when DB rollback fails", dbBackupFile.exists())
            assertTrue("Restore journal must be preserved when DB rollback fails", RestoreTransactionManager.journalFile(context).exists())
            assertNoStagingTempFilesRemain()
            assertFalse(File("${context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath}.restore_staged").exists())

            // Clean up & verify preferences rollback failure still rolls back DB cleanly while preserving prefs snapshot/journal.
            withContext(Dispatchers.IO) {
                runCatching { database.close() }
                RestoreTransactionManager.deleteJournalAndPrefsBackup(context)
                resetDatabaseFiles()
                database = InternalDatabase.newInstance(context)
                database.insert(SongEntity(id = "orig_pref_rb_err", title = "Original Pref Rollback Error"))
            }
            var prefRollbackHookInvoked = false
            val secondViewModel = BackupRestoreViewModel(database)
            val prefRollbackFailureResult = secondViewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(incomingZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
                hooks = RestoreTransactionHooks(
                    beforeCommit = { error("Simulated post-DataStore failure") },
                    rollbackPreferences = { _, _ ->
                        prefRollbackHookInvoked = true
                        error("Simulated DataStore rollback failure")
                    },
                ),
            )
            assertEquals(RestoreResult.Failed, prefRollbackFailureResult)
            assertTrue("Preferences rollback hook should be invoked", prefRollbackHookInvoked)
            assertTrue("Prefs backup preserved when prefs rollback fails", RestoreTransactionManager.prefsBackupFile(context).exists())
            assertTrue("Journal preserved when prefs rollback fails", RestoreTransactionManager.journalFile(context).exists())

            withContext(Dispatchers.IO) {
                val reopened = InternalDatabase.newInstance(context)
                try {
                    assertEquals("Original Pref Rollback Error", reopened.getSongById("orig_pref_rb_err")?.song?.title)
                    assertNull(reopened.getSongById("new_rb_err"))
                } finally {
                    reopened.close()
                }
            }
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
            assertLogsContainNoSecrets()
        }

    @Test
    fun `wal and shm files handled safely on rollback and commit`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "orig_wal_song", title = "Original WAL Song"))
                database.openHelper.writableDatabase.version
            }
            val dbPath = context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath
            val liveWal = File("$dbPath-wal")
            val liveShm = File("$dbPath-shm")
            val backupWal = File("$dbPath-wal.restore_backup")
            val backupShm = File("$dbPath-shm.restore_backup")

            val walBytes = "live-wal-marker".toByteArray()
            val shmBytes = "live-shm-marker".toByteArray()

            val incomingZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "committed_wal_song",
                songTitle = "Committed WAL Song",
                includeWalAndShm = true,
            )

            var liveWalClearedDuringPromote = false
            var liveShmClearedDuringPromote = false
            var walBackedUpDuringPromote = false
            var shmBackedUpDuringPromote = false

            val viewModel = BackupRestoreViewModel(database)
            val rollbackResult = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(incomingZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
                hooks = RestoreTransactionHooks(
                    onDatabaseClosed = {
                        liveWal.writeBytes(walBytes)
                        liveShm.writeBytes(shmBytes)
                    },
                    promoteDatabase = { staged, target ->
                        liveWalClearedDuringPromote = !liveWal.exists()
                        liveShmClearedDuringPromote = !liveShm.exists()
                        walBackedUpDuringPromote = backupWal.exists()
                        shmBackedUpDuringPromote = backupShm.exists()
                        assertTrue(staged.renameTo(target))
                    },
                    applyPreferences = { _, _, _ -> error("Force rollback after DB swap") },
                ),
            )

            assertEquals(RestoreResult.Failed, rollbackResult)
            assertTrue("Live WAL must be moved aside before DB promotion", liveWalClearedDuringPromote)
            assertTrue("Live SHM must be moved aside before DB promotion", liveShmClearedDuringPromote)
            assertTrue("Live WAL backup must exist during swap", walBackedUpDuringPromote)
            assertTrue("Live SHM backup must exist during swap", shmBackedUpDuringPromote)
            assertTrue("Original WAL must be restored on rollback", liveWal.exists())
            assertTrue("Original SHM must be restored on rollback", liveShm.exists())
            assertEquals("live-wal-marker", liveWal.readText())
            assertTrue(viewModel.database.isOpen)
            withContext(Dispatchers.IO) {
                assertEquals("Original WAL Song", viewModel.database.getSongById("orig_wal_song")?.song?.title)
            }
            assertNoDbRollbackTempFilesRemain()

            // Now perform a full successful restore with WAL/SHM present & confirm commit cleans backups.
            withContext(Dispatchers.IO) {
                database.close()
                liveWal.delete()
                liveShm.delete()
                database = InternalDatabase.newInstance(context)
                database.openHelper.writableDatabase
            }

            val queueFile = context.filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).apply {
                writeText("stale-queue")
            }

            val commitViewModel = BackupRestoreViewModel(database)
            val commitResult = commitViewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(incomingZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
                allowUnencryptedBackup = true,
                hooks = RestoreTransactionHooks(
                    onDatabaseClosed = {
                        liveWal.writeBytes(walBytes)
                        liveShm.writeBytes(shmBytes)
                    },
                ),
            )
            assertEquals(RestoreResult.Success, commitResult)
            assertFalse("Stale queue file must be deleted on commit", queueFile.exists())
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
            assertTrue(commitViewModel.database.isOpen)

            withContext(Dispatchers.IO) {
                assertEquals("Committed WAL Song", commitViewModel.database.getSongById("committed_wal_song")?.song?.title)
                assertNull(commitViewModel.database.getSongById("orig_wal_song"))
            }
        }

    @Test
    fun `interrupted restore recovers across every journal stage on startup`() =
        runBlocking {
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.openHelper.writableDatabase.version
            }
            val incomingEncryptedBackup = createEncryptedBackupFile(
                dbVersion = currentDbVersion,
                songId = "crash_restored_song",
                songTitle = "Crash Restored Song",
                password = "CrashRecoveryPwd1".toCharArray(),
            )

            for (crashStage in RestoreStage.entries) {
                // Reset clean live state before simulating sudden process death at `crashStage`
                withContext(Dispatchers.IO) {
                    database.close()
                    RestoreTransactionManager.deleteJournalAndPrefsBackup(context)
                    resetDatabaseFiles()
                    database = InternalDatabase.newInstance(context)
                    database.insert(SongEntity(id = "crash_orig_song", title = "Crash Original Song"))
                }
                context.dataStore.edit { prefs ->
                    prefs.clear()
                    prefs.setSensitive(InnerTubeCookieKey, "SAPISID=crash_live_cookie")
                    prefs[AccountNameKey] = "Original Before Crash"
                    prefs[DarkModeKey] = "OFF"
                    prefs[DynamicThemeKey] = false
                }
                val queueFile = context.filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).apply {
                    writeText("live-queue-$crashStage")
                }

                val viewModel = BackupRestoreViewModel(database)
                var threwSimulatedCrash = false
                try {
                    viewModel.restoreFromUri(
                        context = context,
                        uri = Uri.fromFile(incomingEncryptedBackup),
                        clearAuthData = false,
                        restartAppOnSuccess = false,
                        password = "CrashRecoveryPwd1".toCharArray(),
                        hooks = RestoreTransactionHooks(
                            afterJournalStage = { stage ->
                                if (stage == crashStage) {
                                    throw SimulatedProcessDeathError()
                                }
                            },
                        ),
                    )
                } catch (_: SimulatedProcessDeathError) {
                    threwSimulatedCrash = true
                }
                assertTrue("Expected simulated process death at stage $crashStage", threwSimulatedCrash)
                withContext(Dispatchers.IO) {
                    runCatching { database.close() }
                }
                assertTrue(
                    "Journal must exist after sudden termination at stage $crashStage",
                    RestoreTransactionManager.journalFile(context).exists(),
                )

                val outcome = RestoreTransactionManager.recoverInterruptedRestoreIfNeeded(context)
                val recoveredPrefs = context.dataStore.data.first()
                assertEquals("SAPISID=crash_live_cookie", recoveredPrefs.getSensitive(InnerTubeCookieKey))
                assertFalse(RestoreTransactionManager.journalFile(context).exists())
                assertFalse(RestoreTransactionManager.prefsBackupFile(context).exists())
                assertNoDbRollbackTempFilesRemain()

                // Second recovery pass must be an idempotent no-op
                assertEquals(RecoveryOutcome.NONE, RestoreTransactionManager.recoverInterruptedRestoreIfNeeded(context))

                if (crashStage == RestoreStage.COMMITTING) {
                    assertEquals(RecoveryOutcome.COMPLETED_COMMIT, outcome)
                    assertNormalSettingsMatch(recoveredPrefs)
                    assertFalse(queueFile.exists())
                    withContext(Dispatchers.IO) {
                        database = InternalDatabase.newInstance(context)
                        assertEquals("Crash Restored Song", database.getSongById("crash_restored_song")?.song?.title)
                        assertNull(database.getSongById("crash_orig_song"))
                    }
                } else {
                    assertEquals(RecoveryOutcome.ROLLED_BACK, outcome)
                    assertEquals("Original Before Crash", recoveredPrefs[AccountNameKey])
                    assertEquals("OFF", recoveredPrefs[DarkModeKey])
                    assertEquals(false, recoveredPrefs[DynamicThemeKey])
                    assertTrue("Queue file must be restored on rollback at $crashStage", queueFile.exists())
                    assertEquals("live-queue-$crashStage", queueFile.readText())
                    withContext(Dispatchers.IO) {
                        database = InternalDatabase.newInstance(context)
                        assertEquals("Crash Original Song", database.getSongById("crash_orig_song")?.song?.title)
                        assertNull(database.getSongById("crash_restored_song"))
                    }
                }
            }
            assertNoStagingTempFilesRemain()
            assertLogsContainNoSecrets("SAPISID=crash_live_cookie", "CrashRecoveryPwd1")
        }

    @Test
    fun `auto backup and data extraction rules exclude all sensitive stores`() {
        val xmlDir = findXmlResDir()

        val backupRulesDoc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(xmlDir, "backup_rules.xml"))
        val fullBackupExcludes = collectExcludes(backupRulesDoc.documentElement)
        assertRequiredExclusionsPresent("backup_rules.xml", fullBackupExcludes)

        val extractionDoc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(xmlDir, "data_extraction_rules.xml"))
        val cloudBackupNodes = extractionDoc.getElementsByTagName("cloud-backup")
        assertEquals(1, cloudBackupNodes.length)
        val cloudBackupEl = cloudBackupNodes.item(0) as Element
        assertEquals("true", cloudBackupEl.getAttribute("disableIfNoEncryptionCapabilities"))
        assertRequiredExclusionsPresent("cloud-backup", collectExcludes(cloudBackupEl))

        val deviceTransferNodes = extractionDoc.getElementsByTagName("device-transfer")
        assertEquals(1, deviceTransferNodes.length)
        val deviceTransferEl = deviceTransferNodes.item(0) as Element
        assertRequiredExclusionsPresent("device-transfer", collectExcludes(deviceTransferEl))
    }

    @Test
    fun `bounded zip rejects too many entries duplicate entries unexpected entries and directory entries`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "guard_zip_1", title = "Keep Live Guard 1"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()
            val viewModel = BackupRestoreViewModel(database)

            val validFourEntryBackup = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "four_entry_ok",
                songTitle = "Four Entry OK",
                includeWalAndShm = true,
            )

            // Maximum allowed entry count (4: settings, song.db, -wal, -shm) succeeds in both preview and restore
            val fourEntryPreview = viewModel.previewBackup(context, Uri.fromFile(validFourEntryBackup))
            assertTrue(fourEntryPreview.isValidBackup)
            assertTrue(fourEntryPreview.hasSettings)
            assertTrue(fourEntryPreview.hasDatabase)
            assertEquals(
                RestoreResult.Success,
                viewModel.restoreFromUri(
                    context = context,
                    uri = Uri.fromFile(validFourEntryBackup),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                ),
            )
            withContext(Dispatchers.IO) {
                assertEquals("Four Entry OK", database.getSongById("four_entry_ok")?.song?.title)
            }

            // Re-seed live state for negative tests
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val livePrefs = context.dataStore.data.first().asMap().toMap()
            val validEntries = readZipEntries(validFourEntryBackup)

            // 1. Too many entries (> maxEntries)
            val tooManyZip = File(testDir, "too_many_entries.backup")
            writeZip(
                tooManyZip,
                validEntries + mapOf("extra_unexpected.txt" to "overflow".toByteArray()),
            )
            assertFalse(
                viewModel.previewBackup(
                    context,
                    Uri.fromFile(tooManyZip),
                    BackupArchiveLimits(maxEntries = 4),
                ).isValidBackup,
            )
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(tooManyZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                    limits = BackupArchiveLimits(maxEntries = 4),
                ),
            )

            // 2. Duplicate ZIP entry names (two song.db entries written directly via raw ZIP framing)
            val duplicateZip = File(testDir, "duplicate_entry.backup")
            writeRawDeflatedZipEntries(
                duplicateZip,
                listOf(
                    Triple(
                        BackupRestoreViewModel.SETTINGS_FILENAME,
                        validEntries.getValue(BackupRestoreViewModel.SETTINGS_FILENAME),
                        null,
                    ),
                    Triple(
                        InternalDatabase.DB_NAME,
                        validEntries.getValue(InternalDatabase.DB_NAME),
                        null,
                    ),
                    Triple(
                        InternalDatabase.DB_NAME,
                        validEntries.getValue(InternalDatabase.DB_NAME),
                        null,
                    ),
                ),
            )
            assertFalse(viewModel.previewBackup(context, Uri.fromFile(duplicateZip)).isValidBackup)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(duplicateZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                ),
            )

            // 3. Directory entry inside ZIP
            val dirEntryZip = File(testDir, "dir_entry.backup")
            writeZip(
                dirEntryZip,
                mapOf(
                    "nested/" to ByteArray(0),
                    BackupRestoreViewModel.SETTINGS_FILENAME to validEntries.getValue(BackupRestoreViewModel.SETTINGS_FILENAME),
                    InternalDatabase.DB_NAME to validEntries.getValue(InternalDatabase.DB_NAME),
                ),
            )
            assertFalse(viewModel.previewBackup(context, Uri.fromFile(dirEntryZip)).isValidBackup)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(dirEntryZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                ),
            )

            // 4. ZIP Slip / path traversal and unexpected separators must fail both preview & restore
            val traversalZip = File(testDir, "zip_slip.backup")
            writeZip(
                traversalZip,
                mapOf(
                    "../${InternalDatabase.DB_NAME}" to validEntries.getValue(InternalDatabase.DB_NAME),
                    "/${BackupRestoreViewModel.SETTINGS_FILENAME}" to validEntries.getValue(BackupRestoreViewModel.SETTINGS_FILENAME),
                    "..\\${InternalDatabase.DB_NAME}" to validEntries.getValue(InternalDatabase.DB_NAME),
                ),
            )
            assertFalse(viewModel.previewBackup(context, Uri.fromFile(traversalZip)).isValidBackup)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(traversalZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                ),
            )

            assertEquals(livePrefs, context.dataStore.data.first().asMap())
            withContext(Dispatchers.IO) {
                assertEquals("Four Entry OK", database.getSongById("four_entry_ok")?.song?.title)
            }
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
            assertFalse(File(context.cacheDir, BackupRestoreViewModel.SETTINGS_FILENAME).exists())
            assertEquals(expectedLivePrefs.keys, livePrefs.keys)
        }

    @Test
    fun `bounded zip rejects oversized entry total size and misleading zip metadata`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "guard_size_song", title = "Keep Size Guard"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()
            val viewModel = BackupRestoreViewModel(database)

            val baseZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "should_not_restore",
                songTitle = "Should Not Restore",
            )
            val validEntries = readZipEntries(baseZip)
            val validSettingsBytes = validEntries.getValue(BackupRestoreViewModel.SETTINGS_FILENAME)
            val validDbBytes = validEntries.getValue(InternalDatabase.DB_NAME)

            // 1. Oversized individual entry (highly compressible zero bomb in settings.preferences_pb)
            val zipBombSettings = ByteArray(256 * 1024)
            val oversizedSettingsZip = File(testDir, "oversized_settings.backup")
            writeZip(
                oversizedSettingsZip,
                mapOf(
                    BackupRestoreViewModel.SETTINGS_FILENAME to zipBombSettings,
                    InternalDatabase.DB_NAME to validDbBytes,
                ),
            )
            val tightSettingsLimit = BackupArchiveLimits(maxSettingsEntryBytes = 64L * 1024L)
            assertFalse(viewModel.previewBackup(context, Uri.fromFile(oversizedSettingsZip), tightSettingsLimit).isValidBackup)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(oversizedSettingsZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                    limits = tightSettingsLimit,
                ),
            )

            // 2. Oversized individual database entry (preview must also reject it!)
            val tightDbLimit = BackupArchiveLimits(
                maxDatabaseEntryBytes = (validDbBytes.size - 1).coerceAtLeast(1).toLong(),
            )
            assertFalse(viewModel.previewBackup(context, Uri.fromFile(baseZip), tightDbLimit).isValidBackup)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(baseZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                    limits = tightDbLimit,
                ),
            )

            // 3. Aggregate decompressed size limit across entries (each entry individually under per-entry limit, sum exceeds total)
            val combinedTooLargeLimit = BackupArchiveLimits(
                maxSettingsEntryBytes = validSettingsBytes.size + 1024L,
                maxDatabaseEntryBytes = validDbBytes.size + 1024L,
                maxTotalUncompressedBytes = (validSettingsBytes.size + validDbBytes.size - 1).toLong(),
            )
            assertFalse(viewModel.previewBackup(context, Uri.fromFile(baseZip), combinedTooLargeLimit).isValidBackup)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(baseZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                    limits = combinedTooLargeLimit,
                ),
            )

            // 4. Misleading ZIP header metadata claiming tiny uncompressed size (10 bytes) when deflate stream outputs 128 KiB
            val spoofedMetadataZip = File(testDir, "spoofed_size_metadata.backup")
            writeRawDeflatedZipEntries(
                targetFile = spoofedMetadataZip,
                entries = listOf(
                    Triple(BackupRestoreViewModel.SETTINGS_FILENAME, ByteArray(128 * 1024), 10),
                ),
            )
            val spoofLimits = BackupArchiveLimits(maxSettingsEntryBytes = 32L * 1024L)
            assertFalse(viewModel.previewBackup(context, Uri.fromFile(spoofedMetadataZip), spoofLimits).isValidBackup)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(spoofedMetadataZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                    limits = spoofLimits,
                ),
            )

            // Live data & staging dirs stay clean
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            withContext(Dispatchers.IO) {
                assertEquals("Keep Size Guard", database.getSongById("guard_size_song")?.song?.title)
                assertNull(database.getSongById("should_not_restore"))
            }
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
        }

    @Test
    fun `preview rejects corrupt or truncated song db and encrypted restore bounds decrypted output`() =
        runBlocking {
            populateLiveSecrets(context)
            populateLiveNormalSettings(context)
            val currentDbVersion = withContext(Dispatchers.IO) {
                database.insert(SongEntity(id = "guard_enc_song", title = "Keep Encrypted Guard"))
                database.openHelper.writableDatabase.version
            }
            val expectedLivePrefs = context.dataStore.data.first().asMap().toMap()
            val viewModel = BackupRestoreViewModel(database)

            val validZip = createLegacyPlaintextBackupZip(
                dbVersion = currentDbVersion,
                songId = "preview_db_song",
                songTitle = "Preview Valid Song",
            )
            val validEntries = readZipEntries(validZip)

            // 1. Preview rejects non-SQLite / corrupt song.db even when settings.preferences_pb is valid
            val corruptDbZip = File(testDir, "corrupt_db_in_preview.backup")
            writeZip(
                corruptDbZip,
                mapOf(
                    BackupRestoreViewModel.SETTINGS_FILENAME to validEntries.getValue(BackupRestoreViewModel.SETTINGS_FILENAME),
                    InternalDatabase.DB_NAME to "NOT_A_VALID_SQLITE_DATABASE_PAYLOAD".toByteArray(),
                ),
            )
            val corruptPreview = viewModel.previewBackup(context, Uri.fromFile(corruptDbZip))
            assertFalse(
                "Preview must reject corrupt song.db",
                corruptPreview.isValidBackup,
            )
            assertFalse(corruptPreview.isContentsValidated)
            assertEquals(
                RestoreResult.IncompatibleDatabase,
                viewModel.restoreFromUri(
                    context,
                    Uri.fromFile(corruptDbZip),
                    allowUnencryptedBackup = true,
                    restartAppOnSuccess = false,
                ),
            )

            // 2. Preview rejects truncated ZIP archive
            val truncatedZip = File(testDir, "preview_truncated.backup").apply {
                val raw = validZip.readBytes()
                writeBytes(raw.copyOfRange(0, raw.size / 2))
            }
            val truncatedZipPreview = viewModel.previewBackup(context, Uri.fromFile(truncatedZip))
            assertFalse(truncatedZipPreview.isValidBackup)
            assertFalse(truncatedZipPreview.isContentsValidated)

            // 3. Encrypted backup exceeding decrypted plaintext budget is aborted mid-stream & deletes temp decrypted zip
            val encryptedFile = File(testDir, "bounded_encrypted.backup")
            val password = "BoundPassword99".toCharArray()
            BackupArchiveCrypto.encryptFileToStream(
                sourceZip = validZip,
                outputStream = encryptedFile.outputStream().buffered(),
                password = password,
                iterations = BackupArchiveCrypto.MIN_PBKDF2_ITERATIONS,
            )
            val tightDecryptedLimit = BackupArchiveLimits(maxDecryptedArchiveBytes = 64L)
            assertEquals(
                RestoreResult.Failed,
                viewModel.restoreFromUri(
                    context = context,
                    uri = Uri.fromFile(encryptedFile),
                    password = password,
                    restartAppOnSuccess = false,
                    limits = tightDecryptedLimit,
                ),
            )

            // Verify live data untouched and staging files deleted
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            withContext(Dispatchers.IO) {
                assertEquals("Keep Encrypted Guard", database.getSongById("guard_enc_song")?.song?.title)
                assertNull(database.getSongById("preview_db_song"))
            }
            assertNoStagingTempFilesRemain()
            assertNoDbRollbackTempFilesRemain()
        }

    private fun assertRequiredExclusionsPresent(label: String, excludes: Set<Pair<String, String>>) {
        val required = listOf(
            "sharedpref" to ".",
            "database" to ".",
            "file" to "datastore",
            "file" to "database_backups",
            "file" to RestoreTransactionManager.JOURNAL_FILENAME,
            "file" to RestoreTransactionManager.PREFS_BACKUP_FILENAME,
            "file" to MusicService.PERSISTENT_QUEUE_FILE,
            "file" to MusicService.PERSISTENT_AUTOMIX_FILE,
            "file" to MusicService.PERSISTENT_PLAYER_STATE_FILE,
        )
        required.forEach { entry ->
            assertTrue(
                "$label must exclude ${entry.first}:${entry.second}",
                entry in excludes,
            )
        }
    }

    private fun collectExcludes(parent: Element): Set<Pair<String, String>> {
        val result = linkedSetOf<Pair<String, String>>()
        val nodes = parent.getElementsByTagName("exclude")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            result += el.getAttribute("domain") to el.getAttribute("path")
        }
        return result
    }

    private fun findXmlResDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val direct = File(dir, "app/src/main/res/xml")
            if (direct.isDirectory) return direct
            val nested = File(dir, "src/main/res/xml")
            if (nested.isDirectory) return nested
            dir = dir.parentFile
        }
        error("Could not locate app/src/main/res/xml directory")
    }

    private suspend fun populateLiveSecrets(context: Context) {
        context.dataStore.edit { prefs ->
            prefs.setSensitive(InnerTubeCookieKey, testSecrets[0])
            prefs.setSensitive(VisitorDataKey, testSecrets[1])
            prefs.setSensitive(DataSyncIdKey, testSecrets[2])
            prefs.setSensitive(AccountEmailKey, testSecrets[3])
            prefs.setSensitive(AccountChannelHandleKey, testSecrets[4])
            prefs.setSensitive(OpenRouterApiKey, testSecrets[5])
            prefs.setSensitive(DeeplApiKey, testSecrets[6])
            prefs.setSensitive(ProxyUsernameKey, testSecrets[7])
            prefs.setSensitive(ProxyPasswordKey, testSecrets[8])
            prefs.setSensitive(LastFMSessionKey, testSecrets[9])
            prefs.setSensitive(ListenTogetherSessionTokenKey, testSecrets[10])
            prefs.setSensitive(ListenTogetherRoomCodeKey, testSecrets[11])
            prefs.setSensitive(ListenTogetherUserIdKey, testSecrets[12])
            prefs[ListenTogetherIsHostKey] = true
            prefs[ListenTogetherSessionTimestampKey] = 1712345678901L
        }
    }

    private suspend fun populateLiveNormalSettings(context: Context) {
        context.dataStore.edit { prefs ->
            prefs[AccountNameKey] = "Listener Display Name"
            prefs[DarkModeKey] = "ON"
            prefs[DynamicThemeKey] = true
            prefs[PlayerVolumeKey] = 0.72f
            prefs[ProxyEnabledKey] = true
            prefs[ProxyTypeKey] = "HTTP"
            prefs[ProxyUrlKey] = "proxy.example.com:8080"
            prefs[LastFMUsernameKey] = "public_lastfm_user"
            prefs[EnableLastFMScrobblingKey] = true
            prefs[ListenTogetherUsernameKey] = "RoomFriend"
            prefs[ListenTogetherServerUrlKey] = "wss://listen.example.org/ws"
        }
    }

    private fun assertNormalSettingsMatch(prefs: Preferences) {
        assertEquals("Listener Display Name", prefs[AccountNameKey])
        assertEquals("ON", prefs[DarkModeKey])
        assertEquals(true, prefs[DynamicThemeKey])
        assertEquals(0.72f, prefs[PlayerVolumeKey])
        assertEquals(true, prefs[ProxyEnabledKey])
        assertEquals("HTTP", prefs[ProxyTypeKey])
        assertEquals("proxy.example.com:8080", prefs[ProxyUrlKey])
        assertEquals("public_lastfm_user", prefs[LastFMUsernameKey])
        assertEquals(true, prefs[EnableLastFMScrobblingKey])
        assertEquals("RoomFriend", prefs[ListenTogetherUsernameKey])
        assertEquals("wss://listen.example.org/ws", prefs[ListenTogetherServerUrlKey])
    }

    private suspend fun createEncryptedBackupFile(
        dbVersion: Int,
        songId: String,
        songTitle: String,
        password: CharArray,
    ): File {
        val plainZip = createLegacyPlaintextBackupZip(dbVersion = dbVersion, songId = songId, songTitle = songTitle)
        val encryptedFile = File(testDir, "enc_${++seq}.backup")
        encryptedFile.outputStream().buffered().use { out ->
            BackupArchiveCrypto.encryptFileToStream(
                sourceZip = plainZip,
                outputStream = out,
                password = password,
                iterations = BackupArchiveCrypto.MIN_PBKDF2_ITERATIONS,
            )
        }
        return encryptedFile
    }

    private suspend fun createLegacyPlaintextBackupZip(
        dbVersion: Int,
        songId: String,
        songTitle: String,
        includeWalAndShm: Boolean = false,
    ): File {
        val id = ++seq
        val rawPrefsFile = File(testDir, "raw_$id.preferences_pb")
        val job = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + job)
        try {
            val legacyStore = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { rawPrefsFile },
            )
            legacyStore.edit { prefs ->
                prefs[InnerTubeCookieKey] = testSecrets[0]
                prefs[VisitorDataKey] = testSecrets[1]
                prefs[DataSyncIdKey] = testSecrets[2]
                prefs[AccountEmailKey] = testSecrets[3]
                prefs[AccountChannelHandleKey] = testSecrets[4]
                prefs[OpenRouterApiKey] = testSecrets[5]
                prefs[DeeplApiKey] = testSecrets[6]
                prefs[ProxyUsernameKey] = testSecrets[7]
                prefs[ProxyPasswordKey] = testSecrets[8]
                prefs[LastFMSessionKey] = testSecrets[9]
                prefs[ListenTogetherSessionTokenKey] = testSecrets[10]
                prefs[ListenTogetherRoomCodeKey] = testSecrets[11]
                prefs[ListenTogetherUserIdKey] = testSecrets[12]
                prefs[ListenTogetherIsHostKey] = true
                prefs[ListenTogetherSessionTimestampKey] = 1712345678901L
                // Normal settings
                prefs[AccountNameKey] = "Listener Display Name"
                prefs[DarkModeKey] = "ON"
                prefs[DynamicThemeKey] = true
                prefs[PlayerVolumeKey] = 0.72f
                prefs[ProxyEnabledKey] = true
                prefs[ProxyTypeKey] = "HTTP"
                prefs[ProxyUrlKey] = "proxy.example.com:8080"
                prefs[LastFMUsernameKey] = "public_lastfm_user"
                prefs[EnableLastFMScrobblingKey] = true
                prefs[ListenTogetherUsernameKey] = "RoomFriend"
                prefs[ListenTogetherServerUrlKey] = "wss://listen.example.org/ws"
            }
        } finally {
            job.cancelAndJoin()
        }

        val dbBytes = withContext(Dispatchers.IO) {
            database.checkpoint()
            if (dbVersion == database.openHelper.writableDatabase.version) {
                val tempDbName = "src_$id.db"
                val tempDb = InternalDatabase.newInternalDatabaseInstance(context, tempDbName)
                try {
                    tempDb.dao.insert(SongEntity(id = songId, title = songTitle))
                    tempDb.dao.checkpoint()
                    val path = tempDb.openHelper.writableDatabase.path!!
                    tempDb.close()
                    File(path).readBytes().also {
                        File(path).delete()
                        File("$path-wal").delete()
                        File("$path-shm").delete()
                    }
                } finally {
                    runCatching { tempDb.close() }
                }
            } else {
                val futureDbFile = File(testDir, "fut_$id.db")
                SQLiteDatabase.openOrCreateDatabase(futureDbFile, null).use { sqliteDb ->
                    sqliteDb.version = dbVersion
                }
                futureDbFile.readBytes()
            }
        }

        val entries = linkedMapOf(
            BackupRestoreViewModel.SETTINGS_FILENAME to rawPrefsFile.readBytes(),
            InternalDatabase.DB_NAME to dbBytes,
        )
        if (includeWalAndShm) {
            entries["${InternalDatabase.DB_NAME}-wal"] = byteArrayOf(1, 2, 3)
            entries["${InternalDatabase.DB_NAME}-shm"] = byteArrayOf(4, 5, 6)
        }

        val zipFile = File(testDir, "leg_$id.backup")
        writeZip(zipFile, entries)
        return zipFile
    }

    private fun writeZip(targetFile: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(targetFile.outputStream().buffered()).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    private fun writeRawDeflatedZipEntries(
        targetFile: File,
        entries: List<Triple<String, ByteArray, Int?>>,
    ) {
        val localChunks = ByteArrayOutputStream()
        val centralChunks = ByteArrayOutputStream()

        entries.forEach { (entryName, actualPayload, declaredSizeOverride) ->
            val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
            val compressedOut = ByteArrayOutputStream()
            deflater.setInput(actualPayload)
            deflater.finish()
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) compressedOut.write(buf, 0, n)
            }
            deflater.end()
            val compressedBytes = compressedOut.toByteArray()

            val crc = CRC32().apply { update(actualPayload) }.value.toInt()
            val declaredSize = declaredSizeOverride ?: actualPayload.size
            val nameBytes = entryName.toByteArray(Charsets.UTF_8)
            val localOffset = localChunks.size()

            val localHeader = ByteBuffer.allocate(30 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x04034B50)
                putShort(20)
                putShort(0) // no data descriptor — ZipInputStream reads declaredSize directly
                putShort(8) // DEFLATED
                putShort(0)
                putShort(0)
                putInt(crc)
                putInt(compressedBytes.size)
                putInt(declaredSize)
                putShort(nameBytes.size.toShort())
                putShort(0)
                put(nameBytes)
            }.array()
            localChunks.write(localHeader)
            localChunks.write(compressedBytes)

            val centralHeader = ByteBuffer.allocate(46 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x02014B50)
                putShort(20)
                putShort(20)
                putShort(0)
                putShort(8)
                putShort(0)
                putShort(0)
                putInt(crc)
                putInt(compressedBytes.size)
                putInt(declaredSize)
                putShort(nameBytes.size.toShort())
                putShort(0)
                putShort(0)
                putShort(0)
                putShort(0)
                putInt(0)
                putInt(localOffset)
                put(nameBytes)
            }.array()
            centralChunks.write(centralHeader)
        }

        val centralOffset = localChunks.size()
        val centralBytes = centralChunks.toByteArray()
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054B50)
            putShort(0)
            putShort(0)
            putShort(entries.size.toShort())
            putShort(entries.size.toShort())
            putInt(centralBytes.size)
            putInt(centralOffset)
            putShort(0)
        }.array()

        targetFile.outputStream().buffered().use { out ->
            out.write(localChunks.toByteArray())
            out.write(centralBytes)
            out.write(eocd)
        }
    }

    private fun readZipEntries(zipFile: File): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(FileInputStream(zipFile).buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entries[entry.name] = zis.readBytes()
                entry = zis.nextEntry
            }
        }
        return entries
    }

    private fun assertLogsContainNoSecrets(vararg extraSecrets: String) {
        val allSecrets = testSecrets + extraSecrets.toList()
        logRecorder.messages.forEach { message ->
            allSecrets.forEach { secret ->
                assertFalse("Log message leaked secret value: $message", message.contains(secret))
            }
        }
    }

    private fun assertNoStagingTempFilesRemain() {
        val leftoverCacheDirs = context.cacheDir.listFiles().orEmpty().filter {
            it.name.startsWith("sargam_backup_") ||
                it.name.startsWith("sargam_restore_") ||
                it.name.startsWith("sargam_preview_")
        }
        assertTrue("Unexpected leftover cache staging dirs: $leftoverCacheDirs", leftoverCacheDirs.isEmpty())

        val datastoreDir = File(context.filesDir, "datastore")
        val leftoverDatastoreTemp = datastoreDir.listFiles().orEmpty().filter {
            it.name.endsWith(".restore") || it.name.contains(".stage.")
        }
        assertTrue("Unexpected leftover datastore temp files: $leftoverDatastoreTemp", leftoverDatastoreTemp.isEmpty())
    }

    private fun assertNoDbRollbackTempFilesRemain() {
        val dbPath = context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath
        assertFalse(File("$dbPath.restore_staged").exists())
        assertFalse(File("$dbPath.restore_backup").exists())
        assertFalse(File("$dbPath-wal.restore_backup").exists())
        assertFalse(File("$dbPath-shm.restore_backup").exists())
        listOf(
            MusicService.PERSISTENT_QUEUE_FILE,
            MusicService.PERSISTENT_AUTOMIX_FILE,
            MusicService.PERSISTENT_PLAYER_STATE_FILE,
        ).forEach { name ->
            assertFalse(context.filesDir.resolve("$name.restore_backup").exists())
        }
    }

    private fun cleanStagingDirs() {
        context.cacheDir.listFiles().orEmpty().forEach {
            if (it.name.startsWith("sargam_backup_") ||
                it.name.startsWith("sargam_restore_") ||
                it.name.startsWith("sargam_preview_")
            ) {
                it.deleteRecursively()
            }
        }
    }

    private fun resetDatabaseFiles() {
        val dbFile = context.getDatabasePath(InternalDatabase.DB_NAME)
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        File("${dbFile.absolutePath}.restore_staged").delete()
        File("${dbFile.absolutePath}.restore_backup").delete()
        File("${dbFile.absolutePath}-wal.restore_backup").delete()
        File("${dbFile.absolutePath}-shm.restore_backup").delete()
        listOf(
            MusicService.PERSISTENT_QUEUE_FILE,
            MusicService.PERSISTENT_AUTOMIX_FILE,
            MusicService.PERSISTENT_PLAYER_STATE_FILE,
        ).forEach { name ->
            context.filesDir.resolve(name).delete()
            context.filesDir.resolve("$name.restore_backup").delete()
        }
    }

    private class RecordingTree : Timber.Tree() {
        val messages = mutableListOf<String>()

        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            messages.add("${tag.orEmpty()}: $message ${t?.message.orEmpty()}")
        }
    }
}
