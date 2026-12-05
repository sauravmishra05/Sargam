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
import com.metrolist.music.extensions.tryOrNull
import com.metrolist.music.extensions.zipInputStream
import com.metrolist.music.extensions.zipOutputStream
import com.metrolist.music.playback.MusicService
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_AUTOMIX_FILE
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_PLAYER_STATE_FILE
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_QUEUE_FILE
import com.metrolist.music.utils.BackupPreferencesSanitizer
import com.metrolist.music.utils.SanitizedBackupResult
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import javax.inject.Inject

data class BackupPreviewInfo(
    val isValidBackup: Boolean = false,
    val hasSettings: Boolean = false,
    val hasDatabase: Boolean = false,
    val hasSkippedCredentials: Boolean = false,
    val skippedCredentialCount: Int = 0,
)

internal sealed interface RestoreResult {
    data object Success : RestoreResult
    data object IncompatibleDatabase : RestoreResult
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

@HiltViewModel
class BackupRestoreViewModel @Inject constructor(
    val database: MusicDatabase,
) : ViewModel() {
    fun backup(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            createSanitizedBackup(appContext, uri)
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
        }
    }

    internal suspend fun createSanitizedBackup(
        context: Context,
        uri: Uri,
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
                        FileInputStream(dbPath).use { inputStream ->
                            outputStream.putNextEntry(ZipEntry(InternalDatabase.DB_NAME))
                            inputStream.copyTo(outputStream)
                        }
                        val walFile = File("$dbPath-wal")
                        if (walFile.exists()) {
                            FileInputStream(walFile).use { inputStream ->
                                outputStream.putNextEntry(ZipEntry("${InternalDatabase.DB_NAME}-wal"))
                                inputStream.copyTo(outputStream)
                            }
                        }
                        val shmFile = File("$dbPath-shm")
                        if (shmFile.exists()) {
                            FileInputStream(shmFile).use { inputStream ->
                                outputStream.putNextEntry(ZipEntry("${InternalDatabase.DB_NAME}-shm"))
                                inputStream.copyTo(outputStream)
                            }
                        }
                    }
                }

                appContext.contentResolver.openOutputStream(uri)?.use { out ->
                    stagedZipFile.inputStream().buffered().use { it.copyTo(out) }
                } ?: error("Could not open backup destination stream")

                Timber.tag("BACKUP").i(
                    "Created sanitized backup (excludedKeys=${sanitizedResult.excludedKeyNames.size}, retainedKeys=${sanitizedResult.retainedKeyCount})",
                )
                sanitizedResult
            }
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    fun restore(context: Context, uri: Uri, clearAuthData: Boolean = false) {
        val appContext = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            when (restoreFromUri(appContext, uri, clearAuthData = clearAuthData, restartAppOnSuccess = true)) {
                RestoreResult.Success -> Unit
                RestoreResult.IncompatibleDatabase -> {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, R.string.restore_database_incompatible, Toast.LENGTH_LONG).show()
                    }
                }
                RestoreResult.Failed -> {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, R.string.restore_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    internal suspend fun restoreFromUri(
        context: Context,
        uri: Uri,
        clearAuthData: Boolean = false,
        restartAppOnSuccess: Boolean = true,
        hooks: RestoreTransactionHooks = RestoreTransactionHooks(),
    ): RestoreResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val stagingDir = File(appContext.cacheDir, "sargam_restore_${UUID.randomUUID()}")
        stagingDir.mkdirs()
        val restoreDbFile = File(stagingDir, InternalDatabase.DB_NAME)
        val tempSettingsFile = File(stagingDir, SETTINGS_FILENAME)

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

        var previousPreferences: Preferences? = null
        var preferencesAttempted = false
        var preferencesApplied = false

        val backedUpPersistentFiles = mutableListOf<Pair<File, File>>()
        var committed = false
        var mutationsStarted = false

        try {
            Timber.tag("RESTORE").i("Starting secure restore (clearAuthData=$clearAuthData)")

            val currentDbPath = database.openHelper.writableDatabase.path
            if (currentDbPath == null) {
                Timber.tag("RESTORE").e("Database path is null, cannot restore")
                return@withContext RestoreResult.Failed
            }

            var foundDb = false
            var foundSettings = false

            appContext.contentResolver.openInputStream(uri)?.use { raw ->
                raw.zipInputStream().use { inputStream ->
                    var entry = tryOrNull { inputStream.nextEntry }
                    while (entry != null) {
                        Timber.tag("RESTORE").i("Found zip entry: ${entry.name}")
                        when (entry.name) {
                            SETTINGS_FILENAME -> {
                                foundSettings = true
                                FileOutputStream(tempSettingsFile).use { out ->
                                    inputStream.copyTo(out)
                                }
                            }
                            InternalDatabase.DB_NAME -> {
                                foundDb = true
                                FileOutputStream(restoreDbFile).use { out ->
                                    inputStream.copyTo(out)
                                }
                            }
                            "${InternalDatabase.DB_NAME}-wal" -> {
                                // Skip WAL — live WAL/SHM are handled safely below and replaced DB starts clean
                            }
                            "${InternalDatabase.DB_NAME}-shm" -> {
                                // Skip SHM — live WAL/SHM are handled safely below and replaced DB starts clean
                            }
                            else -> Timber.tag("RESTORE").i("Skipping unexpected entry: ${entry.name}")
                        }
                        entry = tryOrNull { inputStream.nextEntry }
                    }
                }
            } ?: run {
                Timber.tag("RESTORE").e("Could not open backup input stream")
                return@withContext RestoreResult.Failed
            }

            if (!foundDb && !foundSettings) {
                Timber.tag("RESTORE").w("No expected entries found in archive")
                return@withContext RestoreResult.Failed
            }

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
            }

            // Capture live preferences snapshot & stage DB before mutating live stores.
            if (sanitizedImport != null) {
                previousPreferences = appContext.dataStore.data.first()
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

            mutationsStarted = true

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
                runCatching { database.openHelper.close() }
                hooks.onDatabaseClosed()

                dbExistedBefore = liveDb.exists()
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

                hooks.promoteDatabase(stagedDb, liveDb)
                dbPromoted = true

                if (!liveDb.exists() || InternalDatabase.readDatabaseVersion(liveDb.absolutePath) <= 0) {
                    error("Promoted database failed post-swap readability check")
                }
            }

            if (sanitizedImport != null) {
                preferencesAttempted = true
                hooks.applyPreferences(
                    appContext.dataStore,
                    sanitizedImport.sanitizedPreferences,
                    clearAuthData,
                )
                preferencesApplied = true
                if (sanitizedImport.skippedSensitiveKeyNames.isNotEmpty()) {
                    Timber.tag("RESTORE").i(
                        "Skipped ${sanitizedImport.skippedSensitiveKeyNames.size} credential keys during restore",
                    )
                }
            }

            listOf(
                PERSISTENT_QUEUE_FILE,
                PERSISTENT_AUTOMIX_FILE,
                PERSISTENT_PLAYER_STATE_FILE,
            ).forEach { fileName ->
                val original = appContext.filesDir.resolve(fileName)
                if (original.exists()) {
                    val backup = appContext.filesDir.resolve("$fileName.restore_backup")
                    moveFileOrThrow(original, backup, "Failed to stage $fileName removal")
                    backedUpPersistentFiles += original to backup
                }
            }

            hooks.beforeCommit()

            // Commit: all stores succeeded — discard rollback backups and staging files.
            committed = true
            backupDbFile?.delete()
            backupWalFile?.delete()
            backupShmFile?.delete()
            stagedDbFile?.delete()
            backedUpPersistentFiles.forEach { (_, backup) -> backup.delete() }
            stagingDir.deleteRecursively()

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

            if (mutationsStarted && !committed) {
                var rollbackSucceeded = true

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
                    Timber.tag("RESTORE").w("Restore failed; rolled back database and preferences cleanly")
                } else {
                    Timber.tag("RESTORE").e("Restore failed and rollback encountered errors; recovery backups preserved")
                }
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
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val stagingDir = File(appContext.cacheDir, "sargam_preview_${UUID.randomUUID()}")
            stagingDir.mkdirs()
            val tempSettingsFile = File(stagingDir, SETTINGS_FILENAME)

            try {
                var foundSettings = false
                var foundDb = false

                appContext.contentResolver.openInputStream(uri)?.use { raw ->
                    raw.zipInputStream().use { inputStream ->
                        var entry = tryOrNull { inputStream.nextEntry }
                        while (entry != null) {
                            when (entry.name) {
                                SETTINGS_FILENAME -> {
                                    foundSettings = true
                                    FileOutputStream(tempSettingsFile).use { out ->
                                        inputStream.copyTo(out)
                                    }
                                }
                                InternalDatabase.DB_NAME -> {
                                    foundDb = true
                                }
                            }
                            entry = tryOrNull { inputStream.nextEntry }
                        }
                    }
                }

                val importResult =
                    if (foundSettings && tempSettingsFile.exists()) {
                        BackupPreferencesSanitizer.readAndSanitizeImportedPreferences(tempSettingsFile)
                    } else {
                        null
                    }

                BackupPreviewInfo(
                    isValidBackup = foundSettings || foundDb,
                    hasSettings = foundSettings,
                    hasDatabase = foundDb,
                    hasSkippedCredentials = importResult?.skippedSensitiveKeyNames?.isNotEmpty() == true,
                    skippedCredentialCount = importResult?.skippedSensitiveKeyNames?.size ?: 0,
                )
            } catch (e: Exception) {
                Timber.tag("BACKUP_PREVIEW").e(e, "Failed to preview backup")
                BackupPreviewInfo()
            } finally {
                stagingDir.deleteRecursively()
            }
        }

    fun previewCsvFile(context: Context, uri: Uri): CsvImportState {
        val previewRows = mutableListOf<List<String>>()
        val csvState: CsvImportState
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val lines = stream.bufferedReader().readLines()
                val rowsToPreview = lines.take(6).map { parseCsvLine(it) }
                previewRows.addAll(rowsToPreview)

                val hasHeader = lines.isNotEmpty() && lines[0].contains(",")
                csvState = CsvImportState(
                    previewRows = previewRows,
                    hasHeader = hasHeader,
                )
                return csvState
            }
        }.onFailure {
            reportException(it)
            Toast.makeText(context, "Failed to preview CSV file", Toast.LENGTH_SHORT).show()
        }
        return CsvImportState()
    }

    suspend fun importPlaylistFromCsv(
        context: Context,
        uri: Uri,
        columnMapping: CsvImportState,
        onProgress: (Int) -> Unit = {},
        onLogUpdate: (List<ConvertedSongLog>) -> Unit = {},
    ): ArrayList<Song> = withContext(Dispatchers.IO) {
        val songs = arrayListOf<Song>()
        val recentLogs = mutableListOf<ConvertedSongLog>()

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val lines = stream.bufferedReader().readLines()
                val startIndex = if (columnMapping.hasHeader) 1 else 0
                val totalLines = lines.size - startIndex

                lines.drop(startIndex).forEachIndexed { index, line ->
                    val parts = parseCsvLine(line)

                    if (parts.isNotEmpty()) {
                        if (columnMapping.artistColumnIndex < parts.size && columnMapping.titleColumnIndex < parts.size) {
                            val title = parts[columnMapping.titleColumnIndex].trim()
                            val artistStr = parts[columnMapping.artistColumnIndex].trim()

                            if (title.isNotEmpty() && artistStr.isNotEmpty()) {
                                val artists = artistStr.split(";", ",").map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .map { ArtistEntity(id = "", name = it) }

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

                    val progress = ((index + 1) * 100) / totalLines
                    onProgress(progress)
                }
            }
        }.onFailure {
            reportException(it)
        }

        songs
    }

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
    }
}
