/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_AUTOMIX_FILE
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_PLAYER_STATE_FILE
import com.metrolist.music.playback.MusicService.Companion.PERSISTENT_QUEUE_FILE
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream

internal enum class RestoreStage {
    STARTED,
    DB_BACKED_UP,
    DB_PROMOTED,
    APPLYING_PREFS,
    PREFS_APPLIED,
    PERSISTENT_FILES_CLEANED,
    COMMITTING,
}

internal enum class RecoveryOutcome {
    NONE,
    ROLLED_BACK,
    COMPLETED_COMMIT,
    ROLLBACK_FAILED,
}

internal data class RestoreJournalRecord(
    val stage: RestoreStage,
    val dbPath: String?,
    val hadLiveDb: Boolean,
    val hadLiveWal: Boolean,
    val hadLiveShm: Boolean,
    val prefsBackupPath: String?,
    val persistentFileNames: List<String>,
) {
    fun toJsonString(): String {
        val json = JSONObject().apply {
            put("version", 1)
            put("stage", stage.name)
            put("dbPath", dbPath ?: JSONObject.NULL)
            put("hadLiveDb", hadLiveDb)
            put("hadLiveWal", hadLiveWal)
            put("hadLiveShm", hadLiveShm)
            put("prefsBackupPath", prefsBackupPath ?: JSONObject.NULL)
            put("persistentFileNames", JSONArray(persistentFileNames))
        }
        return json.toString()
    }

    companion object {
        fun fromJsonString(raw: String): RestoreJournalRecord {
            val json = JSONObject(raw)
            val stage = RestoreStage.valueOf(json.getString("stage"))
            val dbPath = if (json.isNull("dbPath")) null else json.optString("dbPath", "").takeIf { it.isNotEmpty() }
            val prefsBackupPath =
                if (json.isNull("prefsBackupPath")) null else json.optString("prefsBackupPath", "").takeIf { it.isNotEmpty() }
            val namesArray = json.optJSONArray("persistentFileNames")
            val persistentNames = buildList {
                if (namesArray != null) {
                    for (i in 0 until namesArray.length()) {
                        namesArray.optString(i).takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }
            return RestoreJournalRecord(
                stage = stage,
                dbPath = dbPath,
                hadLiveDb = json.optBoolean("hadLiveDb", false),
                hadLiveWal = json.optBoolean("hadLiveWal", false),
                hadLiveShm = json.optBoolean("hadLiveShm", false),
                prefsBackupPath = prefsBackupPath,
                persistentFileNames = persistentNames,
            )
        }
    }
}

/**
 * Manages durable crash-recovery journals and startup rollback for restore transactions
 * without altering the Room database schema.
 */
internal object RestoreTransactionManager {
    private const val TAG = "RESTORE_TXN"
    const val JOURNAL_FILENAME = "sargam_restore_txn.json"
    const val PREFS_BACKUP_FILENAME = "sargam_restore_prefs_backup.preferences_pb"

    private val KNOWN_PERSISTENT_FILES = listOf(
        PERSISTENT_QUEUE_FILE,
        PERSISTENT_AUTOMIX_FILE,
        PERSISTENT_PLAYER_STATE_FILE,
    )

    fun journalFile(context: Context): File = File(context.filesDir, JOURNAL_FILENAME)

    fun prefsBackupFile(context: Context): File = File(context.filesDir, PREFS_BACKUP_FILENAME)

    fun writeJournalAtomically(
        context: Context,
        record: RestoreJournalRecord,
    ) {
        val target = journalFile(context)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        if (temp.exists() && !temp.delete()) {
            error("Unable to clear temporary restore journal")
        }
        FileOutputStream(temp).use { fos ->
            fos.write(record.toJsonString().toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (target.exists() && !target.delete()) {
            temp.delete()
            error("Unable to replace restore journal")
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            error("Unable to commit restore journal")
        }
    }

    fun deleteJournalAndPrefsBackup(context: Context) {
        val prefsFile = prefsBackupFile(context)
        if (prefsFile.exists()) {
            prefsFile.delete()
        }
        val tmpPrefsFile = File(prefsFile.parentFile, "tmp_${prefsFile.name}")
        if (tmpPrefsFile.exists()) {
            tmpPrefsFile.delete()
        }
        val jFile = journalFile(context)
        if (jFile.exists()) {
            jFile.delete()
        }
        val tmpFile = File(jFile.parentFile, "${jFile.name}.tmp")
        if (tmpFile.exists()) {
            tmpFile.delete()
        }
    }

    /**
     * Inspects any interrupted restore transaction journal on startup (before Room or DataStore
     * readers initialize) and idempotently rolls back or finishes committing cleanup.
     */
    suspend fun recoverInterruptedRestoreIfNeeded(context: Context): RecoveryOutcome {
        val appContext = context.applicationContext
        val jFile = journalFile(appContext)
        val tmpJournal = File(jFile.parentFile, "${jFile.name}.tmp")
        if (tmpJournal.exists()) {
            tmpJournal.delete()
        }

        if (!jFile.exists()) {
            // Clean up any harmless pre-mutation staged DB left behind before journal creation.
            val defaultDbPath = appContext.getDatabasePath(InternalDatabase.DB_NAME).absolutePath
            File("$defaultDbPath.restore_staged").takeIf { it.exists() }?.delete()
            return RecoveryOutcome.NONE
        }

        val record = try {
            RestoreJournalRecord.fromJsonString(jFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Corrupted restore journal detected; preserving recovery files")
            return RecoveryOutcome.ROLLBACK_FAILED
        }

        Timber.tag(TAG).w("Found unfinished restore journal at stage=${record.stage}")

        if (record.stage == RestoreStage.COMMITTING) {
            cleanupCommitArtifacts(appContext, record)
            deleteJournalAndPrefsBackup(appContext)
            Timber.tag(TAG).i("Completed interrupted restore commit cleanup")
            return RecoveryOutcome.COMPLETED_COMMIT
        }

        var rollbackSucceeded = true

        // 1. Restore persistent playback files if any were moved aside.
        val persistentCandidates = (record.persistentFileNames + KNOWN_PERSISTENT_FILES).distinct()
        persistentCandidates.forEach { fileName ->
            val original = appContext.filesDir.resolve(fileName)
            val backup = appContext.filesDir.resolve("$fileName.restore_backup")
            if (backup.exists()) {
                runCatching {
                    moveFileOrThrow(backup, original, "Failed to restore $fileName during recovery")
                }.onFailure {
                    rollbackSucceeded = false
                    Timber.tag(TAG).e(it, "Startup recovery failed for $fileName")
                }
            }
        }

        // 2. Restore DataStore preferences if a recovery snapshot exists on disk.
        val backupPrefsFile = record.prefsBackupPath?.let(::File) ?: prefsBackupFile(appContext)
        if (backupPrefsFile.exists()) {
            val shouldRestorePrefs = record.stage.ordinal >= RestoreStage.APPLYING_PREFS.ordinal ||
                record.stage == RestoreStage.STARTED
            if (shouldRestorePrefs) {
                runCatching {
                    val snapshot = BackupPreferencesSanitizer.readPreferencesFile(backupPrefsFile)
                    BackupPreferencesSanitizer.restorePreferencesSnapshot(appContext.dataStore, snapshot)
                }.onFailure {
                    rollbackSucceeded = false
                    Timber.tag(TAG).e(it, "Startup recovery failed for DataStore preferences")
                }
            }
        }

        // 3. Restore Room database + WAL/SHM files idempotently.
        val dbPath = record.dbPath ?: appContext.getDatabasePath(InternalDatabase.DB_NAME).absolutePath
        val liveDb = File(dbPath)
        val liveWal = File("$dbPath-wal")
        val liveShm = File("$dbPath-shm")
        val backupDb = File("$dbPath.restore_backup")
        val backupWal = File("$dbPath-wal.restore_backup")
        val backupShm = File("$dbPath-shm.restore_backup")
        val stagedDb = File("$dbPath.restore_staged")

        stagedDb.takeIf { it.exists() }?.delete()

        val dbMayHaveMutated = backupDb.exists() ||
            backupWal.exists() ||
            backupShm.exists() ||
            record.stage.ordinal >= RestoreStage.DB_BACKED_UP.ordinal

        if (dbMayHaveMutated) {
            if (liveWal.exists() && !liveWal.delete()) {
                rollbackSucceeded = false
                Timber.tag(TAG).e("Startup recovery could not remove temporary WAL")
            }
            if (liveShm.exists() && !liveShm.delete()) {
                rollbackSucceeded = false
                Timber.tag(TAG).e("Startup recovery could not remove temporary SHM")
            }

            if (record.hadLiveDb && backupDb.exists()) {
                runCatching {
                    if (liveDb.exists() && !liveDb.delete()) {
                        error("Could not remove partial restored DB before recovery")
                    }
                    moveFileOrThrow(backupDb, liveDb, "Failed to restore DB backup during startup recovery")
                }.onFailure {
                    rollbackSucceeded = false
                    Timber.tag(TAG).e(it, "Startup recovery failed for DB; preserving backup")
                }
            } else if (!record.hadLiveDb && record.stage.ordinal >= RestoreStage.DB_PROMOTED.ordinal && liveDb.exists()) {
                if (!liveDb.delete()) {
                    rollbackSucceeded = false
                    Timber.tag(TAG).e("Startup recovery could not remove newly promoted DB")
                }
            }

            if (record.hadLiveWal && backupWal.exists()) {
                runCatching {
                    moveFileOrThrow(backupWal, liveWal, "Failed to restore DB WAL backup during startup recovery")
                }.onFailure {
                    rollbackSucceeded = false
                    Timber.tag(TAG).e(it, "Startup recovery failed for DB WAL")
                }
            }

            if (record.hadLiveShm && backupShm.exists()) {
                runCatching {
                    moveFileOrThrow(backupShm, liveShm, "Failed to restore DB SHM backup during startup recovery")
                }.onFailure {
                    rollbackSucceeded = false
                    Timber.tag(TAG).e(it, "Startup recovery failed for DB SHM")
                }
            }
        }

        return if (rollbackSucceeded) {
            deleteJournalAndPrefsBackup(appContext)
            Timber.tag(TAG).i("Successfully rolled back interrupted restore on startup")
            RecoveryOutcome.ROLLED_BACK
        } else {
            Timber.tag(TAG).e("Startup restore recovery had failures; preserving recovery backups")
            RecoveryOutcome.ROLLBACK_FAILED
        }
    }

    private fun cleanupCommitArtifacts(
        context: Context,
        record: RestoreJournalRecord,
    ) {
        val dbPath = record.dbPath ?: context.getDatabasePath(InternalDatabase.DB_NAME).absolutePath
        File("$dbPath.restore_backup").takeIf { it.exists() }?.delete()
        File("$dbPath-wal.restore_backup").takeIf { it.exists() }?.delete()
        File("$dbPath-shm.restore_backup").takeIf { it.exists() }?.delete()
        File("$dbPath.restore_staged").takeIf { it.exists() }?.delete()
        (record.persistentFileNames + KNOWN_PERSISTENT_FILES).distinct().forEach { name ->
            context.filesDir.resolve("$name.restore_backup").takeIf { it.exists() }?.delete()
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
}
