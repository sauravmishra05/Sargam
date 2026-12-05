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
import com.metrolist.music.utils.BackupPreferencesSanitizer
import com.metrolist.music.utils.dataStore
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BackupRestoreSecurityTest {
    private lateinit var context: Context
    private lateinit var database: MusicDatabase
    private lateinit var testDir: File
    private lateinit var logRecorder: RecordingTree
    private var seq = 0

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
        testDir = File(context.cacheDir, "t").apply {
            deleteRecursively()
            mkdirs()
        }
        cleanStagingDirs()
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
            context.dataStore.edit { it.clear() }
            resetDatabaseFiles()
            cleanStagingDirs()
            testDir.deleteRecursively()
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

            // Raw protobuf payload must not contain any test secret values
            val rawProtoText = extractedSettings.readBytes().decodeToString(throwOnInvalidSequence = false)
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
    fun `restore sanitizes legacy backup and keeps live credentials`() =
        runBlocking {
            // Existing credentials signed in on the target device
            context.dataStore.edit { prefs ->
                prefs[InnerTubeCookieKey] = "SAPISID=device_live_cookie_keep_me"
                prefs[VisitorDataKey] = "device_live_visitor_keep_me"
                prefs[DataSyncIdKey] = "device_live_sync_keep_me"
                prefs[AccountEmailKey] = "device@example.com"
                prefs[AccountChannelHandleKey] = "@deviceHandle"
                prefs[OpenRouterApiKey] = "device_live_openrouter_keep_me"
                prefs[DeeplApiKey] = "device_live_deepl_keep_me"
                prefs[ProxyUsernameKey] = "device_proxy_user"
                prefs[ProxyPasswordKey] = "device_proxy_pass"
                prefs[LastFMSessionKey] = "device_lastfm_session"
                prefs[ListenTogetherSessionTokenKey] = "device_lt_token"
                prefs[ListenTogetherRoomCodeKey] = "LIVE99"
                prefs[ListenTogetherUserIdKey] = "device_lt_user"
                prefs[ListenTogetherIsHostKey] = true
                prefs[ListenTogetherSessionTimestampKey] = 987654321L
                prefs[AccountNameKey] = "Old Device Name"
                prefs[DarkModeKey] = "OFF"
                prefs[DynamicThemeKey] = false
            }

            // Create a legacy plaintext backup containing attacker/old credentials + restored DB + settings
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
            assertTrue(preview.hasSettings)
            assertTrue(preview.hasDatabase)
            assertTrue(preview.hasSkippedCredentials)
            assertEquals(15, preview.skippedCredentialCount)

            val restoreResult = viewModel.restoreFromUri(
                context = context,
                uri = Uri.fromFile(legacyZip),
                clearAuthData = false,
                restartAppOnSuccess = false,
            )
            assertEquals(RestoreResult.Success, restoreResult)

            val restoredPrefs = context.dataStore.data.first()

            // Device credentials must be preserved, NEVER overwritten by backup credentials
            assertEquals("SAPISID=device_live_cookie_keep_me", restoredPrefs[InnerTubeCookieKey])
            assertEquals("device_live_visitor_keep_me", restoredPrefs[VisitorDataKey])
            assertEquals("device_live_sync_keep_me", restoredPrefs[DataSyncIdKey])
            assertEquals("device@example.com", restoredPrefs[AccountEmailKey])
            assertEquals("@deviceHandle", restoredPrefs[AccountChannelHandleKey])
            assertEquals("device_live_openrouter_keep_me", restoredPrefs[OpenRouterApiKey])
            assertEquals("device_live_deepl_keep_me", restoredPrefs[DeeplApiKey])
            assertEquals("device_proxy_user", restoredPrefs[ProxyUsernameKey])
            assertEquals("device_proxy_pass", restoredPrefs[ProxyPasswordKey])
            assertEquals("device_lastfm_session", restoredPrefs[LastFMSessionKey])
            assertEquals("device_lt_token", restoredPrefs[ListenTogetherSessionTokenKey])
            assertEquals("LIVE99", restoredPrefs[ListenTogetherRoomCodeKey])
            assertEquals("device_lt_user", restoredPrefs[ListenTogetherUserIdKey])
            assertEquals(true, restoredPrefs[ListenTogetherIsHostKey])
            assertEquals(987654321L, restoredPrefs[ListenTogetherSessionTimestampKey])

            // Ordinary settings from backup must be restored
            assertNormalSettingsMatch(restoredPrefs)

            // Reopen DB and verify Room data from backup was restored
            withContext(Dispatchers.IO) {
                val reopenedDb = InternalDatabase.newInstance(context)
                try {
                    val restoredSong = reopenedDb.getSongById("legacy_song_1")
                    assertEquals("Legacy Restored Track", restoredSong?.song?.title)
                } finally {
                    reopenedDb.close()
                }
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
                prefs[InnerTubeCookieKey] = "SAPISID=device_live_cookie_clear_me"
                prefs[VisitorDataKey] = "device_live_visitor_clear_me"
                prefs[DataSyncIdKey] = "device_live_sync_clear_me"
                prefs[AccountEmailKey] = "device@example.com"
                prefs[AccountChannelHandleKey] = "@deviceHandle"
                prefs[OpenRouterApiKey] = "device_live_openrouter_keep_me"
                prefs[LastFMSessionKey] = "device_lastfm_keep_me"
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
            )
            assertEquals(RestoreResult.Success, restoreResult)

            val restoredPrefs = context.dataStore.data.first()
            assertNull(restoredPrefs[InnerTubeCookieKey])
            assertNull(restoredPrefs[VisitorDataKey])
            assertNull(restoredPrefs[DataSyncIdKey])
            assertNull(restoredPrefs[AccountEmailKey])
            assertNull(restoredPrefs[AccountChannelHandleKey])
            assertEquals("device_live_openrouter_keep_me", restoredPrefs[OpenRouterApiKey])
            assertEquals("device_lastfm_keep_me", restoredPrefs[LastFMSessionKey])
            assertNormalSettingsMatch(restoredPrefs)
            assertLogsContainNoSecrets("device_live_cookie_clear_me", "device_live_openrouter_keep_me")
            assertNoStagingTempFilesRemain()
        }

    @Test
    fun `backup and restore work with empty prefs and wal shm`() =
        runBlocking {
            // Fresh/empty DataStore backup
            val emptyBackupFile = File(testDir, "empty_prefs.backup")
            val viewModel = BackupRestoreViewModel(database)
            val backupResult = viewModel.createSanitizedBackup(context, Uri.fromFile(emptyBackupFile))
            assertTrue(backupResult.isSuccess)

            val entries = readZipEntries(emptyBackupFile)
            assertTrue(entries.containsKey(BackupRestoreViewModel.SETTINGS_FILENAME))
            assertTrue(entries.containsKey(InternalDatabase.DB_NAME))

            // Archive containing optional -wal and -shm entries alongside settings + song.db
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

            val result = viewModel.createSanitizedBackup(context, unwritableTarget)
            assertTrue("Unwritable destination must fail clearly", result.isFailure)
            assertNoStagingTempFilesRemain()
            assertLogsContainNoSecrets()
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
                viewModel.restoreFromUri(context, Uri.fromFile(corruptedPrefsZip), restartAppOnSuccess = false),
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
                viewModel.restoreFromUri(context, Uri.fromFile(futureDbZip), restartAppOnSuccess = false),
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
                viewModel.restoreFromUri(context, Uri.fromFile(emptyZip), restartAppOnSuccess = false),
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
                hooks = RestoreTransactionHooks(
                    applyPreferences = { _, _, _ -> error("Simulated DataStore write failure") },
                ),
            )

            assertEquals(RestoreResult.Failed, result)
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())

            withContext(Dispatchers.IO) {
                val reopened = InternalDatabase.newInstance(context)
                try {
                    assertEquals("Original Before DS Fail", reopened.getSongById("orig_ds_fail")?.song?.title)
                    assertNull(reopened.getSongById("new_ds_fail"))
                } finally {
                    reopened.close()
                }
            }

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
                hooks = RestoreTransactionHooks(
                    promoteDatabase = { _, _ -> error("Simulated DB promotion failure") },
                ),
            )

            assertEquals(RestoreResult.Failed, result)
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())

            withContext(Dispatchers.IO) {
                val reopened = InternalDatabase.newInstance(context)
                try {
                    assertEquals("Original Before Promote Fail", reopened.getSongById("orig_promote")?.song?.title)
                    assertNull(reopened.getSongById("new_promote"))
                } finally {
                    reopened.close()
                }
            }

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
                hooks = RestoreTransactionHooks(
                    beforeCommit = {
                        val midPrefs = context.dataStore.data.first()
                        sawNewPrefsBeforeCommit = midPrefs[DarkModeKey] == "ON" && midPrefs[AccountNameKey] == "Listener Display Name"
                        sawClearedYoutubeBeforeCommit = midPrefs[InnerTubeCookieKey] == null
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

            // Both DataStore (including credentials!) and DB and persistent files must roll back.
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())
            assertTrue(queueFile.exists())
            assertEquals("original-queue-state", queueFile.readText())

            withContext(Dispatchers.IO) {
                val reopened = InternalDatabase.newInstance(context)
                try {
                    assertEquals("Original Before Later Fail", reopened.getSongById("orig_later")?.song?.title)
                    assertNull(reopened.getSongById("new_later"))
                } finally {
                    reopened.close()
                }
            }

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
                hooks = RestoreTransactionHooks(
                    applyPreferences = { _, _, _ -> error("Simulated DataStore failure") },
                    rollbackDatabase = { _, _ -> error("Simulated DB rollback IO failure") },
                ),
            )

            assertEquals(RestoreResult.Failed, dbRollbackFailureResult)
            assertEquals(expectedLivePrefs, context.dataStore.data.first().asMap())

            // Original DB backup must NOT be discarded when rollback itself fails.
            val dbBackupFile = File("${context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath}.restore_backup")
            assertTrue("Recovery DB backup must be preserved when DB rollback fails", dbBackupFile.exists())
            assertNoStagingTempFilesRemain()
            assertFalse(File("${context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath}.restore_staged").exists())

            // Clean up & verify preferences rollback failure still rolls back DB cleanly.
            withContext(Dispatchers.IO) {
                runCatching {
                    database.close()
                    database.openHelper.close()
                }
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

            // Seed companion WAL/SHM bytes after DB close so Windows does not hold an active mmap lock.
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
            assertEquals("live-shm-marker", liveShm.readText())
            assertNoDbRollbackTempFilesRemain()

            // Now perform a full successful restore with WAL/SHM present & confirm commit cleans backups.
            withContext(Dispatchers.IO) {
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

            withContext(Dispatchers.IO) {
                val reopened = InternalDatabase.newInstance(context)
                try {
                    assertEquals("Committed WAL Song", reopened.getSongById("committed_wal_song")?.song?.title)
                    assertNull(reopened.getSongById("orig_wal_song"))
                } finally {
                    reopened.close()
                }
            }
        }

    private suspend fun populateLiveSecrets(context: Context) {
        context.dataStore.edit { prefs ->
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

        // Build a valid SQLite copy of the Room database with requested song and DB version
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
