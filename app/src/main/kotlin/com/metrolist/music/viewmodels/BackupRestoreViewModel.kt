/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.R
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.extensions.zipInputStream
import com.metrolist.music.extensions.zipOutputStream
import com.metrolist.music.playback.MusicService
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_AUTOMIX_FILE
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_PLAYER_STATE_FILE
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_QUEUE_FILE
import com.metrolist.music.utils.BackupArchiveCrypto
import com.metrolist.music.utils.BackupContainerFormat
import com.metrolist.music.utils.BackupCryptoException
import com.metrolist.music.utils.BackupPreferencesSanitizer
import com.metrolist.music.utils.RestoreJournalRecord
import com.metrolist.music.utils.RestoreStage
import com.metrolist.music.utils.RestoreTransactionManager
import com.metrolist.music.utils.SanitizedBackupResult
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import javax.inject.Inject

internal data class BackupArchiveLimits(
    val maxEntries: Int = BackupArchiveCrypto.MAX_BACKUP_ZIP_ENTRIES,
    val maxSettingsEntryBytes: Long = BackupArchiveCrypto.MAX_SETTINGS_ENTRY_BYTES,
    val maxDatabaseEntryBytes: Long = BackupArchiveCrypto.MAX_DATABASE_ENTRY_BYTES,
    val maxWalOrShmEntryBytes: Long = BackupArchiveCrypto.MAX_WAL_OR_SHM_ENTRY_BYTES,
    val maxTotalUncompressedBytes: Long = BackupArchiveCrypto.MAX_TOTAL_UNCOMPRESSED_BYTES,
    val maxDecryptedArchiveBytes: Long = BackupArchiveCrypto.MAX_DECRYPTED_ARCHIVE_BYTES,
)

internal data class ExtractedBackupSummary(
    val foundSettings: Boolean,
    val foundDatabase: Boolean,
    val entryCount: Int,
    val totalUncompressedBytes: Long,
)

data class BackupPreviewInfo(
    val isValidBackup: Boolean = false,
    val isEncrypted: Boolean = false,
    val isContentsValidated: Boolean = false,
    val hasSettings: Boolean = false,
    val hasDatabase: Boolean = false,
    val hasSkippedCredentials: Boolean = false,
    val skippedCredentialCount: Int = 0,
)

internal sealed interface RestoreResult {
    data object Success : RestoreResult
    data object IncompatibleDatabase : RestoreResult
    data object PasswordRequired : RestoreResult
    data object WrongPassword : RestoreResult
    data object UnencryptedConfirmationRequired : RestoreResult
    data object Failed : RestoreResult
}

internal data class RestoreTransactionHooks(
    val onDatabaseClosed: () -> Unit = {},
    val promoteDatabase: (stagedFile: File, targetFile: File) -> Unit = { staged, target ->
        if (!staged.renameTo(target)) {
            error("Failed to promote restored DB")
        }
    },
    val applyPreferences: suspend (
        liveDataStore: DataStore<Preferences>,
        sanitizedPreferences: Preferences,
        clearAuthData: Boolean,
    ) -> Unit = { liveDataStore, sanitizedPreferences, clearAuthData ->
        BackupPreferencesSanitizer.applySanitizedRestorePreferences(
            liveDataStore = liveDataStore,
            sanitizedPreferences = sanitizedPreferences,
            clearAuthData = clearAuthData,
        )
    },
    val beforeCommit: suspend () -> Unit = {},
    val rollbackDatabase: (backupFile: File, targetFile: File) -> Unit = { backup, target ->
        if (!backup.renameTo(target)) {
            error("Failed to restore database backup during rollback")
        }
    },
    val rollbackPreferences: suspend (
        liveDataStore: DataStore<Preferences>,
        snapshot: Preferences,
    ) -> Unit = { liveDataStore, snapshot ->
        BackupPreferencesSanitizer.restorePreferencesSnapshot(
            liveDataStore = liveDataStore,
            snapshot = snapshot,
        )
    },
    val afterJournalStage: suspend (RestoreStage) -> Unit = {},
)

data class CsvImportState(
    val previewRows: List<List<String>> = emptyList(),
    val artistColumnIndex: Int = 0,
    val titleColumnIndex: Int = 1,
    val urlColumnIndex: Int = -1,
    val hasHeader: Boolean = true,
)

data class ConvertedSongLog(
    val title: String,
    val artists: String,
)

internal data class CsvPreviewOutcome(
    val state: CsvImportState = CsvImportState(),
    val errorMessage: String? = null,
)

internal data class CsvImportOutcome(
    val songs: ArrayList<Song> = arrayListOf(),
    val errorMessage: String? = null,
)

@HiltViewModel
class BackupRestoreViewModel @Inject constructor(
    val database: MusicDatabase,
) : ViewModel() {
    fun backup(
        context: Context,
        uri: Uri,
        password: CharArray,
    ) {
        val appContext = context.applicationContext
        val passwordCopy = password.copyOf()
        password.fill('\u0000')
        viewModelScope.launch(Dispatchers.IO) {
            try {
                createSanitizedBackup(appContext, uri, password = passwordCopy)
                    .onSuccess {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, R.string.backup_create_success, Toast.LENGTH_SHORT).show()
                        }
                    }.onFailure {
                        reportException(it)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, R.string.backup_create_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
            } finally {
                passwordCopy.fill('\u0000')
            }
        }
    }

    internal suspend fun createSanitizedBackup(
        context: Context,
        uri: Uri,
        password: CharArray? = null,
        pbkdf2Iterations: Int = BackupArchiveCrypto.DEFAULT_PBKDF2_ITERATIONS,
    ): Result<SanitizedBackupResult> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val stagingDir = File(appContext.cacheDir, "sargam_backup_${UUID.randomUUID()}")
        stagingDir.mkdirs()

        try {
            runCatching {
                val livePreferences = appContext.dataStore.data.first()
                val stagedSettingsFile = File(stagingDir, SETTINGS_FILENAME)
                val sanitizedResult =
                    BackupPreferencesSanitizer.writeSanitizedPreferences(
                        sourcePreferences = livePreferences,
                        destinationFile = stagedSettingsFile,
                    )

                database.checkpoint()
                val stagedZipFile = File(stagingDir, "backup.zip")
                stagedZipFile.outputStream().buffered().zipOutputStream().use { outputStream ->
                    stagedSettingsFile.inputStream().buffered().use { inputStream ->
                        outputStream.putNextEntry(ZipEntry(SETTINGS_FILENAME))
                        inputStream.copyTo(outputStream)
                    }

                    val dbPath = database.openHelper.writableDatabase.path
                    if (dbPath != null) {
                        val stagedDbCopy = File(stagingDir, InternalDatabase.DB_NAME)
                        File(dbPath).copyTo(stagedDbCopy, overwrite = true)
                        val walFile = File("$dbPath-wal")
                        if (walFile.exists()) {
                            walFile.copyTo(File(stagingDir, "${InternalDatabase.DB_NAME}-wal"), overwrite = true)
                        }
                        val shmFile = File("$dbPath-shm")
                        if (shmFile.exists()) {
                            shmFile.copyTo(File(stagingDir, "${InternalDatabase.DB_NAME}-shm"), overwrite = true)
                        }
                        runCatching {
                            android.database.sqlite.SQLiteDatabase.openDatabase(
                                stagedDbCopy.absolutePath,
                                null,
                                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE,
                            ).use { tempSqlite ->
                                tempSqlite.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                                tempSqlite.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
                            }
                        }

                        FileInputStream(stagedDbCopy).use { inputStream ->
                            outputStream.putNextEntry(ZipEntry(InternalDatabase.DB_NAME))
                            inputStream.copyTo(outputStream)
                        }
                    }
                }

                appContext.contentResolver.openOutputStream(uri)?.use { out ->
                    if (password != null) {
                        BackupArchiveCrypto.encryptFileToStream(
                            sourceZip = stagedZipFile,
                            outputStream = out,
                            password = password,
                            iterations = pbkdf2Iterations,
                        )
                    } else {
                        stagedZipFile.inputStream().buffered().use { it.copyTo(out) }
                    }
                } ?: error("Could not open backup destination stream")

                Timber.tag("BACKUP").i(
                    "Created sanitized backup (encrypted=${password != null}, excludedKeys=${sanitizedResult.excludedKeyNames.size}, retainedKeys=${sanitizedResult.retainedKeyCount})",
                )
                sanitizedResult
            }
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    fun restore(
        context: Context,
        uri: Uri,
        clearAuthData: Boolean = false,
        password: CharArray? = null,
        allowUnencryptedBackup: Boolean = false,
    ) {
        val appContext = context.applicationContext
        val passwordCopy = password?.copyOf()
        password?.fill('\u0000')
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (
                    restoreFromUri(
                        context = appContext,
                        uri = uri,
                        clearAuthData = clearAuthData,
                        restartAppOnSuccess = true,
                        password = passwordCopy,
                        allowUnencryptedBackup = allowUnencryptedBackup,
                    )
                ) {
                    RestoreResult.Success -> Unit
                    RestoreResult.IncompatibleDatabase -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, R.string.restore_database_incompatible, Toast.LENGTH_LONG).show()
                        }
                    }
                    RestoreResult.PasswordRequired -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, R.string.restore_password_required, Toast.LENGTH_SHORT).show()
                        }
                    }
                    RestoreResult.WrongPassword -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, R.string.restore_wrong_password, Toast.LENGTH_LONG).show()
                        }
                    }
                    RestoreResult.UnencryptedConfirmationRequired -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, R.string.restore_unencrypted_confirm_required, Toast.LENGTH_LONG).show()
                        }
                    }
                    RestoreResult.Failed -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, R.string.restore_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } finally {
                passwordCopy?.fill('\u0000')
            }
        }
    }

    internal suspend fun restoreFromUri(
        context: Context,
        uri: Uri,
        clearAuthData: Boolean = false,
        restartAppOnSuccess: Boolean = true,
        password: CharArray? = null,
        allowUnencryptedBackup: Boolean = false,
        hooks: RestoreTransactionHooks = RestoreTransactionHooks(),
        limits: BackupArchiveLimits = BackupArchiveLimits(),
    ): RestoreResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val stagingDir = File(appContext.cacheDir, "sargam_restore_${UUID.randomUUID()}")
        stagingDir.mkdirs()
        val restoreDbFile = File(stagingDir, InternalDatabase.DB_NAME)
        val tempSettingsFile = File(stagingDir, SETTINGS_FILENAME)
        val decryptedZipFile = File(stagingDir, "decrypted.zip")

        var stagedDbFile: File? = null
        var backupDbFile: File? = null
        var backupWalFile: File? = null
        var backupShmFile: File? = null
        var currentDbFile: File? = null
        var currentWalFile: File? = null
        var currentShmFile: File? = null

        var dbBackedUp = false
        var walBackedUp = false
        var shmBackedUp = false
        var dbPromoted = false
        var dbExistedBefore = false
        var databaseClosedForRestore = false

        var previousPreferences: Preferences? = null
        var preferencesAttempted = false
        var preferencesApplied = false

        val backedUpPersistentFiles = mutableListOf<Pair<File, File>>()
        var committed = false
        var mutationsStarted = false
        var activeJournal: RestoreJournalRecord?

        try {
            Timber.tag("RESTORE").i("Starting secure restore (clearAuthData=$clearAuthData)")

            val format = BackupArchiveCrypto.detectFormat(appContext, uri)
            val zipInputSource: InputStream = when (format) {
                BackupContainerFormat.ENCRYPTED -> {
                    if (password == null || password.isEmpty()) {
                        return@withContext RestoreResult.PasswordRequired
                    }
                    try {
                        appContext.contentResolver.openInputStream(uri)?.use { encryptedStream ->
                            BackupArchiveCrypto.decryptStreamToFile(
                                inputStream = encryptedStream,
                                destinationZip = decryptedZipFile,
                                password = password,
                                maxDecryptedBytes = limits.maxDecryptedArchiveBytes,
                            )
                        } ?: run {
                            Timber.tag("RESTORE").e("Could not open encrypted backup input stream")
                            return@withContext RestoreResult.Failed
                        }
                    } catch (_: BackupCryptoException.PasswordRequired) {
                        return@withContext RestoreResult.PasswordRequired
                    } catch (_: BackupCryptoException.AuthenticationFailed) {
                        Timber.tag("RESTORE").w("Encrypted backup authentication failed (wrong password or tampered archive)")
                        return@withContext RestoreResult.WrongPassword
                    } catch (e: BackupCryptoException.InvalidFormat) {
                        Timber.tag("RESTORE").w(e, "Invalid encrypted backup format")
                        return@withContext RestoreResult.Failed
                    }
                    FileInputStream(decryptedZipFile)
                }
                BackupContainerFormat.LEGACY_ZIP -> {
                    if (!allowUnencryptedBackup) {
                        Timber.tag("RESTORE").w("Blocked silent restore of unencrypted backup without user confirmation")
                        return@withContext RestoreResult.UnencryptedConfirmationRequired
                    }
                    appContext.contentResolver.openInputStream(uri) ?: run {
                        Timber.tag("RESTORE").e("Could not open legacy backup input stream")
                        return@withContext RestoreResult.Failed
                    }
                }
                BackupContainerFormat.UNKNOWN -> {
                    Timber.tag("RESTORE").w("Unrecognized backup file format")
                    return@withContext RestoreResult.Failed
                }
            }

            val currentDbPath = database.openHelper.writableDatabase.path
            if (currentDbPath == null) {
                Timber.tag("RESTORE").e("Database path is null, cannot restore")
                return@withContext RestoreResult.Failed
            }

            val extractionSummary = extractAndValidateBackupZip(
                zipInputSource = zipInputSource,
                settingsOutputFile = tempSettingsFile,
                databaseOutputFile = restoreDbFile,
                limits = limits,
            )
            val foundDb = extractionSummary.foundDatabase
            val foundSettings = extractionSummary.foundSettings

            // Parse and sanitize settings before touching MusicService, database, or live DataStore.
            val sanitizedImport = if (foundSettings) {
                BackupPreferencesSanitizer.readAndSanitizeImportedPreferences(tempSettingsFile)
            } else {
                null
            }

            if (foundDb) {
                val backupDbVersion = InternalDatabase.readDatabaseVersion(restoreDbFile.absolutePath)
                if (backupDbVersion <= 0) {
                    Timber.tag("RESTORE").e("Cannot read backup database version")
                    return@withContext RestoreResult.IncompatibleDatabase
                }
                val currentDbVersion = database.openHelper.writableDatabase.version
                if (backupDbVersion > currentDbVersion) {
                    Timber.tag("RESTORE").w(
                        "Backup DB version $backupDbVersion > current $currentDbVersion, incompatible",
                    )
                    return@withContext RestoreResult.IncompatibleDatabase
                }
                validateExtractedDatabase(restoreDbFile)
            }

            // Capture live preferences snapshot & stage DB before mutating live stores.
            val prefsRecoveryFile = RestoreTransactionManager.prefsBackupFile(appContext)
            if (sanitizedImport != null) {
                val liveSnapshot = appContext.dataStore.data.first()
                previousPreferences = liveSnapshot
                BackupPreferencesSanitizer.writePreferencesSnapshotToFile(liveSnapshot, prefsRecoveryFile)
            }

            if (foundDb) {
                currentDbFile = File(currentDbPath)
                currentWalFile = File("$currentDbPath-wal")
                currentShmFile = File("$currentDbPath-shm")
                stagedDbFile = File("$currentDbPath.restore_staged")
                backupDbFile = File("$currentDbPath.restore_backup")
                backupWalFile = File("$currentDbPath-wal.restore_backup")
                backupShmFile = File("$currentDbPath-shm.restore_backup")

                stagedDbFile.delete()
                backupDbFile.delete()
                backupWalFile.delete()
                backupShmFile.delete()

                restoreDbFile.copyTo(stagedDbFile, overwrite = true)
            }

            // Stop playback service first — ensures no pending DB writes during swap.
            appContext.stopService(Intent(appContext, MusicService::class.java))
            try {
                withTimeout(5000) {
                    MusicService.shutdownDeferred.await()
                }
            } catch (e: Exception) {
                Timber.e(e, "Timeout waiting for MusicService to shutdown")
            }

            val existingPersistentNames = listOf(
                PERSISTENT_QUEUE_FILE,
                PERSISTENT_AUTOMIX_FILE,
                PERSISTENT_PLAYER_STATE_FILE,
            ).filter { appContext.filesDir.resolve(it).exists() }

            dbExistedBefore = currentDbFile?.exists() == true
            val walExistedBefore = currentWalFile?.exists() == true
            val shmExistedBefore = currentShmFile?.exists() == true

            mutationsStarted = true

            activeJournal = RestoreJournalRecord(
                stage = RestoreStage.STARTED,
                dbPath = currentDbPath.takeIf { foundDb },
                hadLiveDb = dbExistedBefore,
                hadLiveWal = walExistedBefore,
                hadLiveShm = shmExistedBefore,
                prefsBackupPath = prefsRecoveryFile.takeIf { sanitizedImport != null }?.absolutePath,
                persistentFileNames = existingPersistentNames,
            )
            RestoreTransactionManager.writeJournalAtomically(appContext, activeJournal)
            hooks.afterJournalStage(RestoreStage.STARTED)

            if (foundDb) {
                val liveDb = currentDbFile!!
                val liveWal = currentWalFile!!
                val liveShm = currentShmFile!!
                val stagedDb = stagedDbFile!!
                val backupDb = backupDbFile!!
                val backupWal = backupWalFile!!
                val backupShm = backupShmFile!!

                runCatching { database.checkpoint() }
                database.close()
                databaseClosedForRestore = true
                hooks.onDatabaseClosed()

                if (dbExistedBefore) {
                    moveFileOrThrow(liveDb, backupDb, "Failed to preserve current DB before restore")
                    dbBackedUp = true
                }
                if (liveWal.exists()) {
                    moveFileOrThrow(liveWal, backupWal, "Failed to preserve current DB WAL before restore")
                    walBackedUp = true
                }
                if (liveShm.exists()) {
                    moveFileOrThrow(liveShm, backupShm, "Failed to preserve current DB SHM before restore")
                    shmBackedUp = true
                }

                activeJournal = activeJournal.copy(
                    stage = RestoreStage.DB_BACKED_UP,
                    hadLiveWal = walExistedBefore || walBackedUp,
                    hadLiveShm = shmExistedBefore || shmBackedUp,
                )
                RestoreTransactionManager.writeJournalAtomically(appContext, activeJournal)
                hooks.afterJournalStage(RestoreStage.DB_BACKED_UP)

                hooks.promoteDatabase(stagedDb, liveDb)
                dbPromoted = true

                if (!liveDb.exists() || InternalDatabase.readDatabaseVersion(liveDb.absolutePath) <= 0) {
                    error("Promoted database failed post-swap readability check")
                }

                activeJournal = activeJournal.copy(stage = RestoreStage.DB_PROMOTED)
                RestoreTransactionManager.writeJournalAtomically(appContext, activeJournal)
                hooks.afterJournalStage(RestoreStage.DB_PROMOTED)
            }

            if (sanitizedImport != null) {
                activeJournal = activeJournal.copy(stage = RestoreStage.APPLYING_PREFS)
                RestoreTransactionManager.writeJournalAtomically(appContext, activeJournal)
                hooks.afterJournalStage(RestoreStage.APPLYING_PREFS)

                preferencesAttempted = true
                hooks.applyPreferences(
                    appContext.dataStore,
                    sanitizedImport.sanitizedPreferences,
                    clearAuthData,
                )
                preferencesApplied = true

                activeJournal = activeJournal.copy(stage = RestoreStage.PREFS_APPLIED)
                RestoreTransactionManager.writeJournalAtomically(appContext, activeJournal)
                hooks.afterJournalStage(RestoreStage.PREFS_APPLIED)

                if (sanitizedImport.skippedSensitiveKeyNames.isNotEmpty()) {
                    Timber.tag("RESTORE").i(
                        "Skipped ${sanitizedImport.skippedSensitiveKeyNames.size} credential keys during restore",
                    )
                }
            }

            existingPersistentNames.forEach { fileName ->
                val original = appContext.filesDir.resolve(fileName)
                if (original.exists()) {
                    val backup = appContext.filesDir.resolve("$fileName.restore_backup")
                    moveFileOrThrow(original, backup, "Failed to stage $fileName removal")
                    backedUpPersistentFiles += original to backup
                }
            }

            activeJournal = activeJournal.copy(stage = RestoreStage.PERSISTENT_FILES_CLEANED)
            RestoreTransactionManager.writeJournalAtomically(appContext, activeJournal)
            hooks.afterJournalStage(RestoreStage.PERSISTENT_FILES_CLEANED)

            hooks.beforeCommit()

            // Commit point: persist COMMITTING stage, then discard recovery backups and journal.
            activeJournal = activeJournal.copy(stage = RestoreStage.COMMITTING)
            RestoreTransactionManager.writeJournalAtomically(appContext, activeJournal)
            hooks.afterJournalStage(RestoreStage.COMMITTING)
            committed = true

            backupDbFile?.delete()
            backupWalFile?.delete()
            backupShmFile?.delete()
            stagedDbFile?.delete()
            backedUpPersistentFiles.forEach { (_, backup) -> backup.delete() }
            RestoreTransactionManager.deleteJournalAndPrefsBackup(appContext)
            stagingDir.deleteRecursively()

            if (databaseClosedForRestore && !restartAppOnSuccess) {
                database.reopen()
            }

            if (restartAppOnSuccess) {
                val intent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                if (intent != null) {
                    appContext.startActivity(intent)
                }
                Runtime.getRuntime().exit(0)
            }

            RestoreResult.Success
        } catch (e: Exception) {
            reportException(e)
            Timber.tag("RESTORE").e(e, "Restore failed unexpectedly")

            var rollbackSucceeded = true
            if (mutationsStarted && !committed) {
                backedUpPersistentFiles.forEach { (original, backup) ->
                    if (backup.exists()) {
                        runCatching {
                            moveFileOrThrow(backup, original, "Failed to restore ${original.name}")
                        }.onFailure { rollbackError ->
                            rollbackSucceeded = false
                            reportException(rollbackError)
                            Timber.tag("RESTORE").e(rollbackError, "Rollback failed for ${original.name}")
                        }
                    }
                }

                val snapshotToRestore = previousPreferences
                if (snapshotToRestore != null && preferencesAttempted) {
                    val needsPreferencesRollback =
                        preferencesApplied ||
                            runCatching {
                                appContext.dataStore.data.first().asMap() != snapshotToRestore.asMap()
                            }.getOrDefault(true)
                    if (needsPreferencesRollback) {
                        runCatching {
                            hooks.rollbackPreferences(appContext.dataStore, snapshotToRestore)
                        }.onFailure { rollbackError ->
                            rollbackSucceeded = false
                            reportException(rollbackError)
                            Timber.tag("RESTORE").e(rollbackError, "Rollback failed for DataStore preferences")
                        }
                    }
                }

                val liveDb = currentDbFile
                val liveWal = currentWalFile
                val liveShm = currentShmFile
                val backupDb = backupDbFile
                val backupWal = backupWalFile
                val backupShm = backupShmFile

                if (liveDb != null && (dbBackedUp || dbPromoted || walBackedUp || shmBackedUp)) {
                    if (liveWal != null && liveWal.exists() && !liveWal.delete()) {
                        rollbackSucceeded = false
                        Timber.tag("RESTORE").e("Failed to delete temporary restored WAL during rollback")
                    }
                    if (liveShm != null && liveShm.exists() && !liveShm.delete()) {
                        rollbackSucceeded = false
                        Timber.tag("RESTORE").e("Failed to delete temporary restored SHM during rollback")
                    }

                    if (dbBackedUp && backupDb != null && backupDb.exists()) {
                        runCatching {
                            if (liveDb.exists() && !liveDb.delete()) {
                                error("Failed to delete partially restored DB before rollback")
                            }
                            hooks.rollbackDatabase(backupDb, liveDb)
                        }.onFailure { rollbackError ->
                            rollbackSucceeded = false
                            reportException(rollbackError)
                            Timber.tag("RESTORE").e(rollbackError, "Rollback failed for database; backup preserved")
                        }
                    } else if (!dbExistedBefore && dbPromoted && liveDb.exists()) {
                        if (!liveDb.delete()) {
                            rollbackSucceeded = false
                            Timber.tag("RESTORE").e("Failed to delete newly created DB during rollback")
                        }
                    }

                    if (walBackedUp && backupWal != null && backupWal.exists() && liveWal != null) {
                        runCatching {
                            moveFileOrThrow(backupWal, liveWal, "Failed to restore DB WAL backup")
                        }.onFailure { rollbackError ->
                            rollbackSucceeded = false
                            reportException(rollbackError)
                            Timber.tag("RESTORE").e(rollbackError, "Rollback failed for DB WAL; backup preserved")
                        }
                    }

                    if (shmBackedUp && backupShm != null && backupShm.exists() && liveShm != null) {
                        runCatching {
                            moveFileOrThrow(backupShm, liveShm, "Failed to restore DB SHM backup")
                        }.onFailure { rollbackError ->
                            rollbackSucceeded = false
                            reportException(rollbackError)
                            Timber.tag("RESTORE").e(rollbackError, "Rollback failed for DB SHM; backup preserved")
                        }
                    }
                }

                if (rollbackSucceeded) {
                    RestoreTransactionManager.deleteJournalAndPrefsBackup(appContext)
                    if (databaseClosedForRestore) {
                        database.reopen()
                    }
                    Timber.tag("RESTORE").w("Restore failed; rolled back database and preferences cleanly")
                } else {
                    Timber.tag("RESTORE").e("Restore failed and rollback encountered errors; recovery backups preserved")
                }
            } else if (!mutationsStarted) {
                RestoreTransactionManager.deleteJournalAndPrefsBackup(appContext)
            }

            RestoreResult.Failed
        } finally {
            stagedDbFile?.delete()
            stagingDir.deleteRecursively()
        }
    }

    private fun moveFileOrThrow(
        source: File,
        destination: File,
        errorMessage: String,
    ) {
        if (destination.exists() && !destination.delete()) {
            error("$errorMessage (could not clear ${destination.name})")
        }
        if (!source.renameTo(destination)) {
            error(errorMessage)
        }
    }

    suspend fun previewBackup(context: Context, uri: Uri): BackupPreviewInfo =
        previewBackup(context = context, uri = uri, limits = BackupArchiveLimits())

    internal suspend fun previewBackup(
        context: Context,
        uri: Uri,
        limits: BackupArchiveLimits = BackupArchiveLimits(),
    ): BackupPreviewInfo =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val stagingDir = File(appContext.cacheDir, "sargam_preview_${UUID.randomUUID()}")
            stagingDir.mkdirs()
            val tempSettingsFile = File(stagingDir, SETTINGS_FILENAME)
            val tempDbFile = File(stagingDir, InternalDatabase.DB_NAME)

            try {
                when (BackupArchiveCrypto.detectFormat(appContext, uri)) {
                    BackupContainerFormat.ENCRYPTED -> {
                        BackupPreviewInfo(
                            isValidBackup = true,
                            isEncrypted = true,
                            isContentsValidated = false,
                        )
                    }
                    BackupContainerFormat.LEGACY_ZIP -> {
                        val rawStream =
                            appContext.contentResolver.openInputStream(uri)
                                ?: return@withContext BackupPreviewInfo(
                                    isValidBackup = false,
                                    isContentsValidated = false,
                                )

                        val summary = extractAndValidateBackupZip(
                            zipInputSource = rawStream,
                            settingsOutputFile = tempSettingsFile,
                            databaseOutputFile = tempDbFile,
                            limits = limits,
                        )

                        if (summary.foundDatabase) {
                            val backupDbVersion = InternalDatabase.readDatabaseVersion(tempDbFile.absolutePath)
                            if (backupDbVersion <= 0) {
                                Timber.tag("BACKUP_PREVIEW").w("Invalid database version during backup preview")
                                return@withContext BackupPreviewInfo(
                                    isValidBackup = false,
                                    isContentsValidated = false,
                                )
                            }
                            validateExtractedDatabase(tempDbFile)
                        }

                        val importResult =
                            if (summary.foundSettings && tempSettingsFile.exists()) {
                                BackupPreferencesSanitizer.readAndSanitizeImportedPreferences(tempSettingsFile)
                            } else {
                                null
                            }

                        val isValidated = summary.foundSettings || summary.foundDatabase
                        BackupPreviewInfo(
                            isValidBackup = isValidated,
                            isEncrypted = false,
                            isContentsValidated = isValidated,
                            hasSettings = summary.foundSettings,
                            hasDatabase = summary.foundDatabase,
                            hasSkippedCredentials = importResult?.skippedSensitiveKeyNames?.isNotEmpty() == true,
                            skippedCredentialCount = importResult?.skippedSensitiveKeyNames?.size ?: 0,
                        )
                    }
                    BackupContainerFormat.UNKNOWN -> BackupPreviewInfo(
                        isValidBackup = false,
                        isContentsValidated = false,
                    )
                }
            } catch (e: Exception) {
                Timber.tag("BACKUP_PREVIEW").e(e, "Failed to preview backup")
                BackupPreviewInfo(
                    isValidBackup = false,
                    isContentsValidated = false,
                )
            } finally {
                stagingDir.deleteRecursively()
            }
        }

    internal fun extractAndValidateBackupZip(
        zipInputSource: InputStream,
        settingsOutputFile: File,
        databaseOutputFile: File,
        limits: BackupArchiveLimits = BackupArchiveLimits(),
    ): ExtractedBackupSummary {
        var entryCount = 0
        var totalUncompressedBytes = 0L
        var foundSettings = false
        var foundDatabase = false
        val seenEntryNames = hashSetOf<String>()

        zipInputSource.use { raw ->
            raw.buffered().zipInputStream().use { inputStream ->
                while (true) {
                    val entry = inputStream.nextEntry ?: break
                    entryCount++
                    if (entryCount > limits.maxEntries) {
                        throw IllegalArgumentException(
                            "Backup archive exceeds maximum entry count (${limits.maxEntries})",
                        )
                    }

                    val entryName = entry.name
                    if (entry.isDirectory || entryName.endsWith("/") || entryName.endsWith("\\")) {
                        throw IllegalArgumentException(
                            "Unsupported directory entry in backup archive: $entryName",
                        )
                    }
                    if (entryName !in ALLOWED_BACKUP_ENTRY_NAMES) {
                        throw IllegalArgumentException(
                            "Unexpected entry in backup archive: $entryName",
                        )
                    }
                    if (!seenEntryNames.add(entryName)) {
                        throw IllegalArgumentException(
                            "Duplicate entry in backup archive: $entryName",
                        )
                    }

                    Timber.tag("RESTORE").i("Found zip entry: $entryName")
                    val remainingTotalBudget = limits.maxTotalUncompressedBytes - totalUncompressedBytes
                    val bytesCopied =
                        when (entryName) {
                            SETTINGS_FILENAME -> {
                                foundSettings = true
                                FileOutputStream(settingsOutputFile).use { out ->
                                    copyStreamWithByteLimit(
                                        input = inputStream,
                                        output = out,
                                        maxEntryBytes = limits.maxSettingsEntryBytes,
                                        remainingTotalBytes = remainingTotalBudget,
                                        entryName = entryName,
                                    )
                                }
                            }
                            InternalDatabase.DB_NAME -> {
                                foundDatabase = true
                                FileOutputStream(databaseOutputFile).use { out ->
                                    copyStreamWithByteLimit(
                                        input = inputStream,
                                        output = out,
                                        maxEntryBytes = limits.maxDatabaseEntryBytes,
                                        remainingTotalBytes = remainingTotalBudget,
                                        entryName = entryName,
                                    )
                                }
                            }
                            "${InternalDatabase.DB_NAME}-wal",
                            "${InternalDatabase.DB_NAME}-shm",
                            -> {
                                // Drain optional WAL/SHM entries through bounded stream so oversize or corrupt streams fail validation.
                                copyStreamWithByteLimit(
                                    input = inputStream,
                                    output = NullOutputStream,
                                    maxEntryBytes = limits.maxWalOrShmEntryBytes,
                                    remainingTotalBytes = remainingTotalBudget,
                                    entryName = entryName,
                                )
                            }
                            else -> error("Unexpected non-allowlisted entry: $entryName")
                        }
                    totalUncompressedBytes += bytesCopied
                    inputStream.closeEntry()
                }
            }
        }

        if (!foundSettings && !foundDatabase) {
            throw IllegalArgumentException("No expected entries found in backup archive")
        }

        return ExtractedBackupSummary(
            foundSettings = foundSettings,
            foundDatabase = foundDatabase,
            entryCount = entryCount,
            totalUncompressedBytes = totalUncompressedBytes,
        )
    }

    private fun copyStreamWithByteLimit(
        input: InputStream,
        output: OutputStream,
        maxEntryBytes: Long,
        remainingTotalBytes: Long,
        entryName: String,
    ): Long {
        val buffer = ByteArray(ZIP_COPY_BUFFER_BYTES)
        var entryBytes = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            entryBytes += read
            if (entryBytes > maxEntryBytes) {
                throw IllegalArgumentException(
                    "Backup entry '$entryName' exceeds maximum decompressed size ($maxEntryBytes bytes)",
                )
            }
            if (entryBytes > remainingTotalBytes) {
                throw IllegalArgumentException(
                    "Backup archive exceeds maximum total decompressed size",
                )
            }
            output.write(buffer, 0, read)
        }
        return entryBytes
    }

    private fun validateExtractedDatabase(dbFile: File) {
        val header = ByteArray(100)
        FileInputStream(dbFile).use { input ->
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read == -1) break
                offset += read
            }
            check(offset == header.size) { "Truncated SQLite database header" }
        }

        val rawPageSize = ((header[16].toInt() and 0xFF) shl 8) or (header[17].toInt() and 0xFF)
        val pageSize = if (rawPageSize == 1) 65_536 else rawPageSize
        check(pageSize in 512..65_536 && (pageSize and (pageSize - 1)) == 0) {
            "Invalid SQLite page size: $pageSize"
        }
        check(dbFile.length() >= pageSize.toLong()) {
            "Truncated SQLite database file (size=${dbFile.length()}, pageSize=$pageSize)"
        }

        // Legacy backups may leave WAL header markers without companion -wal/-shm files;
        // verify DELETE/journal-mode databases directly via sqlite_master query.
        val isWalHeader = header[18].toInt() == 2 || header[19].toInt() == 2
        if (!isWalHeader) {
            android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY or
                    android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { sqliteDb ->
                sqliteDb.rawQuery("SELECT count(*) FROM sqlite_master", null).use { cursor ->
                    check(cursor.moveToFirst()) { "Unreadable backup database schema" }
                }
            }
        }
    }

    internal suspend fun previewCsvFileDetailed(
        context: Context,
        uri: Uri,
    ): CsvPreviewOutcome =
        withContext(Dispatchers.IO) {
            previewCsvFileFromStream { context.contentResolver.openInputStream(uri) }
        }

    internal fun previewCsvFileFromStream(
        openStream: () -> InputStream?,
    ): CsvPreviewOutcome =
        try {
            val stream =
                openStream()
                    ?: return CsvPreviewOutcome(errorMessage = "Unable to open CSV file.")
            stream.use { input ->
                val lines =
                    input.bufferedReader().useLines { sequence ->
                        sequence.take(6).toList()
                    }
                val previewRows = lines.map { parseCsvLine(it) }
                val hasHeader = lines.isNotEmpty() && lines[0].contains(",")
                CsvPreviewOutcome(
                    state =
                        CsvImportState(
                            previewRows = previewRows,
                            hasHeader = hasHeader,
                        ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportException(e)
            CsvPreviewOutcome(errorMessage = "Failed to preview CSV file")
        }

    fun previewCsvFile(context: Context, uri: Uri): CsvImportState {
        val outcome = previewCsvFileFromStream { context.contentResolver.openInputStream(uri) }
        if (outcome.errorMessage != null) {
            Toast.makeText(context, outcome.errorMessage, Toast.LENGTH_SHORT).show()
        }
        return outcome.state
    }

    internal suspend fun importPlaylistFromCsvDetailed(
        context: Context,
        uri: Uri,
        columnMapping: CsvImportState,
        onProgress: (Int) -> Unit = {},
        onLogUpdate: (List<ConvertedSongLog>) -> Unit = {},
    ): CsvImportOutcome =
        importPlaylistFromCsvFromStream(
            openStream = { context.contentResolver.openInputStream(uri) },
            columnMapping = columnMapping,
            onProgress = onProgress,
            onLogUpdate = onLogUpdate,
        )

    internal suspend fun importPlaylistFromCsvFromStream(
        openStream: () -> InputStream?,
        columnMapping: CsvImportState,
        onProgress: (Int) -> Unit = {},
        onLogUpdate: (List<ConvertedSongLog>) -> Unit = {},
    ): CsvImportOutcome =
        withContext(Dispatchers.IO) {
            val songs = arrayListOf<Song>()
            val recentLogs = mutableListOf<ConvertedSongLog>()

            if (columnMapping.artistColumnIndex < 0 || columnMapping.titleColumnIndex < 0) {
                return@withContext CsvImportOutcome(
                    songs = songs,
                    errorMessage = "Invalid CSV column mapping.",
                )
            }

            try {
                val stream =
                    openStream()
                        ?: return@withContext CsvImportOutcome(
                            songs = songs,
                            errorMessage = "Unable to open CSV file.",
                        )

                stream.use { input ->
                    val lines = input.bufferedReader().readLines()
                    val startIndex = if (columnMapping.hasHeader) 1 else 0
                    val dataLines = if (lines.size > startIndex) lines.drop(startIndex) else emptyList()
                    val totalLines = dataLines.size

                    if (totalLines <= 0) {
                        onProgress(100)
                        return@withContext CsvImportOutcome(songs = songs)
                    }

                    dataLines.forEachIndexed { index, line ->
                        currentCoroutineContext().ensureActive()
                        val parts = parseCsvLine(line)

                        if (parts.isNotEmpty() &&
                            columnMapping.artistColumnIndex in parts.indices &&
                            columnMapping.titleColumnIndex in parts.indices
                        ) {
                            val title = parts[columnMapping.titleColumnIndex].trim()
                            val artistStr = parts[columnMapping.artistColumnIndex].trim()

                            if (title.isNotEmpty() && artistStr.isNotEmpty()) {
                                val artists = artistStr.split(";", ",").map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .map { ArtistEntity(id = "", name = it) }

                                if (artists.isNotEmpty()) {
                                    val mockSong = Song(
                                        song = SongEntity(
                                            id = "",
                                            title = title,
                                        ),
                                        artists = artists,
                                    )
                                    songs.add(mockSong)

                                    val logEntry = ConvertedSongLog(
                                        title = title,
                                        artists = artists.joinToString(", ") { it.name },
                                    )
                                    recentLogs.add(0, logEntry)
                                    if (recentLogs.size > 3) {
                                        recentLogs.removeAt(recentLogs.size - 1)
                                    }
                                    onLogUpdate(recentLogs.toList())
                                }
                            }
                        }

                        val progress = (((index + 1) * 100) / totalLines).coerceIn(0, 100)
                        onProgress(progress)
                    }
                }
                CsvImportOutcome(songs = songs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportException(e)
                CsvImportOutcome(
                    songs = songs,
                    errorMessage = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Failed to import CSV file.",
                )
            }
        }

    suspend fun importPlaylistFromCsv(
        context: Context,
        uri: Uri,
        columnMapping: CsvImportState,
        onProgress: (Int) -> Unit = {},
        onLogUpdate: (List<ConvertedSongLog>) -> Unit = {},
    ): ArrayList<Song> =
        importPlaylistFromCsvDetailed(
            context = context,
            uri = uri,
            columnMapping = columnMapping,
            onProgress = onProgress,
            onLogUpdate = onLogUpdate,
        ).songs

    suspend fun importPlaylistFromCsv(context: Context, uri: Uri): ArrayList<Song> {
        return importPlaylistFromCsv(context, uri, CsvImportState())
    }

    private fun parseCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        var current = StringBuilder()
        var inQuotes = false

        for (char in line) {
            when {
                char == '"' -> inQuotes = !inQuotes
                char == ',' && !inQuotes -> {
                    result.add(current.toString())
                    current = StringBuilder()
                }
                else -> current.append(char)
            }
        }
        result.add(current.toString())
        return result.map { it.trim().trim('"') }
    }

    fun loadM3UOnline(
        context: Context,
        uri: Uri,
    ): ArrayList<Song> {
        val songs = ArrayList<Song>()

        runCatching {
            context.applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
                val lines = stream.bufferedReader().readLines()
                if (lines.isNotEmpty() && lines.first().startsWith("#EXTM3U")) {
                    lines.forEachIndexed { _, rawLine ->
                        if (rawLine.startsWith("#EXTINF:")) {
                            val artists =
                                rawLine.substringAfter("#EXTINF:").substringAfter(',').substringBefore(" - ").split(';')
                            val title = rawLine.substringAfter("#EXTINF:").substringAfter(',').substringAfter(" - ")

                            val mockSong = Song(
                                song = SongEntity(
                                    id = "",
                                    title = title,
                                ),
                                artists = artists.map { ArtistEntity("", it) },
                            )
                            songs.add(mockSong)
                        }
                    }
                }
            }
        }

        if (songs.isEmpty()) {
            Toast.makeText(
                context,
                "No songs found. Invalid file, or perhaps no song matches were found.",
                Toast.LENGTH_SHORT
            ).show()
        }
        return songs
    }

    companion object {
        const val SETTINGS_FILENAME = "settings.preferences_pb"
        private const val ZIP_COPY_BUFFER_BYTES = 64 * 1024

        private val ALLOWED_BACKUP_ENTRY_NAMES = setOf(
            SETTINGS_FILENAME,
            InternalDatabase.DB_NAME,
            "${InternalDatabase.DB_NAME}-wal",
            "${InternalDatabase.DB_NAME}-shm",
        )
    }

    private object NullOutputStream : OutputStream() {
        override fun write(b: Int) = Unit

        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
}
