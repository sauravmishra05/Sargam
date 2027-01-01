/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.FirebaseAuthEmailKey
import com.metrolist.music.constants.FirebaseAuthIdTokenKey
import com.metrolist.music.constants.FirebaseAuthProviderIdsKey
import com.metrolist.music.constants.FirebaseAuthRefreshTokenKey
import com.metrolist.music.constants.FirebaseAuthTokenExpiryKey
import com.metrolist.music.constants.FirebaseAuthUidKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.constants.ListenTogetherIsHostKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherSessionTimestampKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.ProxyPasswordKey
import com.metrolist.music.constants.ProxyUsernameKey
import com.metrolist.music.constants.VisitorDataKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import java.io.File

internal data class SanitizedBackupResult(
    val excludedKeyNames: Set<String>,
    val retainedKeyCount: Int,
)

internal data class SanitizedImportResult(
    val sanitizedPreferences: Preferences,
    val skippedSensitiveKeyNames: Set<String>,
)

/**
 * Sanitizes DataStore [Preferences] for backup export and restore import so that
 * cookies, API keys, proxy credentials, and active session tokens are never
 * exported in plaintext backups or silently reintroduced from older backups.
 */
internal object BackupPreferencesSanitizer {
    /**
     * All DataStore preference key names that hold credentials, session tokens,
     * cookies, API keys, or account-auth identity metadata tied to active login.
     */
    val SENSITIVE_CREDENTIAL_KEY_NAMES: Set<String> = setOf(
        InnerTubeCookieKey.name,
        VisitorDataKey.name,
        DataSyncIdKey.name,
        AccountEmailKey.name,
        AccountChannelHandleKey.name,
        OpenRouterApiKey.name,
        DeeplApiKey.name,
        ProxyUsernameKey.name,
        ProxyPasswordKey.name,
        LastFMSessionKey.name,
        ListenTogetherSessionTokenKey.name,
        ListenTogetherRoomCodeKey.name,
        ListenTogetherUserIdKey.name,
        ListenTogetherIsHostKey.name,
        ListenTogetherSessionTimestampKey.name,
        FirebaseAuthIdTokenKey.name,
        FirebaseAuthRefreshTokenKey.name,
        FirebaseAuthTokenExpiryKey.name,
        FirebaseAuthUidKey.name,
        FirebaseAuthEmailKey.name,
        FirebaseAuthProviderIdsKey.name,
    )

    val YOUTUBE_AUTH_KEY_NAMES: Set<String> = setOf(
        InnerTubeCookieKey.name,
        VisitorDataKey.name,
        DataSyncIdKey.name,
        AccountEmailKey.name,
        AccountChannelHandleKey.name,
    )

    private const val EMPTY_WRITE_SENTINEL = "__sargam_backup_sanitize_sentinel__"

    fun isSensitiveCredentialKey(key: Preferences.Key<*>): Boolean =
        key.name in SENSITIVE_CREDENTIAL_KEY_NAMES

    /**
     * Filters sensitive credentials out of [source] without mutating [source].
     */
    fun filterSensitivePreferences(source: Preferences): Pair<Preferences, Set<String>> {
        val excluded = linkedSetOf<String>()
        val mutable = emptyPreferences().toMutablePreferences()
        source.asMap().forEach { (key, value) ->
            if (isSensitiveCredentialKey(key)) {
                if (hasNonEmptyCredentialValue(value)) {
                    excluded.add(key.name)
                }
            } else {
                mutable.putUnchecked(key, value)
            }
        }
        return mutable.toPreferences() to excluded
    }

    /**
     * Serializes a sanitized copy of [sourcePreferences] to [destinationFile] using
     * official Jetpack DataStore preferences serialization, then reads it back to
     * verify that zero sensitive keys remain on disk.
     */
    suspend fun writeSanitizedPreferences(
        sourcePreferences: Preferences,
        destinationFile: File,
    ): SanitizedBackupResult {
        val (sanitizedPrefs, excludedKeys) = filterSensitivePreferences(sourcePreferences)
        val retainedMap = sanitizedPrefs.asMap()

        destinationFile.parentFile?.mkdirs()
        if (destinationFile.exists() && !destinationFile.delete()) {
            error("Unable to reset staged backup preferences file")
        }

        writeWithScopedDataStore(destinationFile) { store ->
            if (retainedMap.isNotEmpty()) {
                store.edit { prefs ->
                    prefs.clear()
                    retainedMap.forEach { (key, value) ->
                        prefs.putUnchecked(key, value)
                    }
                }
            } else {
                // Ensure DataStore persists a valid empty preferences file to disk.
                val sentinel = booleanPreferencesKey(EMPTY_WRITE_SENTINEL)
                store.edit { prefs ->
                    prefs.clear()
                    prefs[sentinel] = true
                }
                store.edit { prefs ->
                    prefs.remove(sentinel)
                }
            }
        }

        if (!destinationFile.exists()) {
            error("Sanitized backup preferences file was not created")
        }

        val writtenPrefs = readPreferencesFile(destinationFile)
        val writtenMap = writtenPrefs.asMap()
        val leakedKeys = writtenMap.keys.filter { isSensitiveCredentialKey(it) }
        val leakedEncryptedValues = writtenMap.values.any { value ->
            value is String && SensitivePreferences.isEncryptedValue(value)
        }
        if (leakedKeys.isNotEmpty() || leakedEncryptedValues) {
            destinationFile.delete()
            error("Sanitized backup preferences verification failed: unexpected sensitive keys present")
        }

        if (writtenMap.size != retainedMap.size ||
            retainedMap.any { (key, value) -> writtenMap[key] != value }
        ) {
            destinationFile.delete()
            error("Sanitized backup preferences verification failed: retained settings mismatch")
        }

        return SanitizedBackupResult(
            excludedKeyNames = excludedKeys,
            retainedKeyCount = retainedMap.size,
        )
    }

    /**
     * Atomically writes an exact (unsanitized) live [Preferences] snapshot to [destinationFile]
     * for local crash-recovery rollback ONLY. Never export this file to user backups.
     */
    suspend fun writePreferencesSnapshotToFile(
        snapshot: Preferences,
        destinationFile: File,
    ) {
        val parent = destinationFile.parentFile
        parent?.mkdirs()
        val tempFile = File(parent, "tmp_${destinationFile.name}")
        if (tempFile.exists() && !tempFile.delete()) {
            error("Unable to reset temporary preferences recovery snapshot")
        }

        val entries = snapshot.asMap()
        writeWithScopedDataStore(tempFile) { store ->
            if (entries.isNotEmpty()) {
                store.edit { prefs ->
                    prefs.clear()
                    entries.forEach { (key, value) ->
                        prefs.putUnchecked(key, value)
                    }
                }
            } else {
                val sentinel = booleanPreferencesKey(EMPTY_WRITE_SENTINEL)
                store.edit { prefs ->
                    prefs.clear()
                    prefs[sentinel] = true
                }
                store.edit { prefs ->
                    prefs.remove(sentinel)
                }
            }
        }

        if (!tempFile.exists()) {
            error("Preferences recovery snapshot file was not written")
        }
        if (destinationFile.exists() && !destinationFile.delete()) {
            tempFile.delete()
            error("Unable to replace existing preferences recovery snapshot")
        }
        if (!tempFile.renameTo(destinationFile)) {
            tempFile.delete()
            error("Unable to promote preferences recovery snapshot")
        }
    }

    /**
     * Reads a backed-up preferences protobuf file via DataStore without touching the live
     * DataStore, stripping any sensitive credential keys present in legacy backups.
     */
    suspend fun readAndSanitizeImportedPreferences(sourceFile: File): SanitizedImportResult {
        val imported = readPreferencesFile(sourceFile)
        val (sanitized, skippedSensitiveKeys) = filterSensitivePreferences(imported)
        return SanitizedImportResult(
            sanitizedPreferences = sanitized,
            skippedSensitiveKeyNames = skippedSensitiveKeys,
        )
    }

    /**
     * Applies [sanitizedPreferences] to [liveDataStore] while preserving existing live
     * sensitive credentials unless [clearAuthData] explicitly requests clearing YouTube auth.
     */
    suspend fun applySanitizedRestorePreferences(
        liveDataStore: DataStore<Preferences>,
        sanitizedPreferences: Preferences,
        clearAuthData: Boolean = false,
    ) {
        val safeEntries = sanitizedPreferences.asMap().filterKeys { !isSensitiveCredentialKey(it) }
        liveDataStore.edit { livePrefs ->
            val keysToRemove = livePrefs.asMap().keys.filter { existingKey ->
                !isSensitiveCredentialKey(existingKey) ||
                    (clearAuthData && existingKey.name in YOUTUBE_AUTH_KEY_NAMES)
            }
            keysToRemove.forEach { livePrefs.remove(it) }
            safeEntries.forEach { (key, value) ->
                livePrefs.putUnchecked(key, value)
            }
        }
    }

    /**
     * Restores [liveDataStore] back to an exact pre-restore [snapshot] during rollback.
     */
    suspend fun restorePreferencesSnapshot(
        liveDataStore: DataStore<Preferences>,
        snapshot: Preferences,
    ) {
        val entries = snapshot.asMap()
        liveDataStore.edit { livePrefs ->
            livePrefs.clear()
            entries.forEach { (key, value) ->
                livePrefs.putUnchecked(key, value)
            }
        }
    }

    internal suspend fun readPreferencesFile(file: File): Preferences {
        var result: Preferences = emptyPreferences()
        writeWithScopedDataStore(file) { store ->
            result = store.data.first()
        }
        return result
    }

    private suspend fun writeWithScopedDataStore(
        file: File,
        block: suspend (DataStore<Preferences>) -> Unit,
    ) {
        val job = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + job)
        try {
            val store = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { file },
            )
            block(store)
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun hasNonEmptyCredentialValue(value: Any): Boolean =
        when (value) {
            is String -> value.isNotBlank()
            is Boolean -> value
            is Number -> value.toLong() != 0L
            is Set<*> -> value.isNotEmpty()
            is ByteArray -> value.isNotEmpty()
            else -> true
        }

    @Suppress("UNCHECKED_CAST")
    private fun <T> MutablePreferences.putUnchecked(
        key: Preferences.Key<T>,
        value: Any,
    ) {
        this[key] = value as T
    }
}
