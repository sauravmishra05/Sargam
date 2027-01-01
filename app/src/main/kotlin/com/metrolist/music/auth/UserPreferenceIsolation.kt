/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.metrolist.music.constants.AppLanguageKey
import com.metrolist.music.constants.AudioOffload
import com.metrolist.music.constants.AudioTrackPlaybackParamsKey
import com.metrolist.music.constants.CheckForUpdatesKey
import com.metrolist.music.constants.CustomDensityScaleKey
import com.metrolist.music.constants.DensityScaleKey
import com.metrolist.music.constants.DeveloperModeKey
import com.metrolist.music.constants.DisableScreenshotKey
import com.metrolist.music.constants.EnableDynamicIconKey
import com.metrolist.music.constants.EnableHighRefreshRateKey
import com.metrolist.music.constants.EnableLandscapeScalingKey
import com.metrolist.music.constants.EnableSongCacheKey
import com.metrolist.music.constants.LastSeenVersionKey
import com.metrolist.music.constants.LastUpdateCheckTimeKey
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.constants.MaxImageCacheSizeKey
import com.metrolist.music.constants.MaxSongCacheSizeKey
import com.metrolist.music.constants.ProxyEnabledKey
import com.metrolist.music.constants.ProxyPasswordKey
import com.metrolist.music.constants.ProxyTypeKey
import com.metrolist.music.constants.ProxyUrlKey
import com.metrolist.music.constants.ProxyUsernameKey
import com.metrolist.music.constants.SimpMusicMigrationDoneKey
import com.metrolist.music.constants.StreamSourceAndroidCreatorKey
import com.metrolist.music.constants.StreamSourceAndroidVRKey
import com.metrolist.music.constants.StreamSourceIOSKey
import com.metrolist.music.constants.StreamSourceTVHTML5Key
import com.metrolist.music.constants.StreamSourceVisionOSKey
import com.metrolist.music.constants.StreamSourceWebCreatorKey
import com.metrolist.music.constants.StreamSourceWebRemixKey
import com.metrolist.music.constants.UpdateNotificationsEnabledKey
import com.metrolist.music.utils.BackupPreferencesSanitizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * Separates device-global preferences (display refresh rate, proxy, cache limits, app update
 * configuration, device audio offload) from user-owned preferences (themes, library sorting/filters,
 * lyrics preferences, playback behavior, YT Music/LastFM/Discord/Listen Together accounts & sessions).
 *
 * Any preference key not explicitly listed in [DEVICE_GLOBAL_KEY_NAMES] defaults to user-owned
 * so newly added personal preferences never leak across Google accounts.
 */
internal object UserPreferenceIsolation {
    private const val EMPTY_SENTINEL = "__sargam_user_prefs_empty_sentinel__"

    val DEVICE_GLOBAL_KEY_NAMES: Set<String> = setOf(
        EnableHighRefreshRateKey.name,
        EnableLandscapeScalingKey.name,
        DensityScaleKey.name,
        CustomDensityScaleKey.name,
        CheckForUpdatesKey.name,
        UpdateNotificationsEnabledKey.name,
        LastUpdateCheckTimeKey.name,
        LastSeenVersionKey.name,
        DeveloperModeKey.name,
        EnableDynamicIconKey.name,
        ProxyEnabledKey.name,
        ProxyUrlKey.name,
        ProxyTypeKey.name,
        ProxyUsernameKey.name,
        ProxyPasswordKey.name,
        StreamSourceWebRemixKey.name,
        StreamSourceTVHTML5Key.name,
        StreamSourceAndroidVRKey.name,
        StreamSourceVisionOSKey.name,
        StreamSourceIOSKey.name,
        StreamSourceWebCreatorKey.name,
        StreamSourceAndroidCreatorKey.name,
        MaxImageCacheSizeKey.name,
        MaxSongCacheSizeKey.name,
        EnableSongCacheKey.name,
        AudioOffload.name,
        AudioTrackPlaybackParamsKey.name,
        SimpMusicMigrationDoneKey.name,
        ListenTogetherServerUrlKey.name,
        DisableScreenshotKey.name,
    )

    fun isDeviceGlobalKey(key: Preferences.Key<*>): Boolean = key.name in DEVICE_GLOBAL_KEY_NAMES

    fun isUserOwnedKey(key: Preferences.Key<*>): Boolean =
        key.name != EMPTY_SENTINEL && !isDeviceGlobalKey(key)

    fun extractUserOwnedPreferences(source: Preferences): Preferences {
        val mutable = emptyPreferences().toMutablePreferences()
        source.asMap().forEach { (key, value) ->
            if (isUserOwnedKey(key)) {
                mutable.putUnchecked(key, value)
            }
        }
        return mutable.toPreferences()
    }

    fun hasUserOwnedPreferences(
        source: Preferences,
        includeAppLanguage: Boolean = true,
    ): Boolean = source.asMap().keys.any {
        isUserOwnedKey(it) && (includeAppLanguage || it != AppLanguageKey)
    }

    suspend fun snapshotUserOwnedPreferences(
        liveDataStore: DataStore<Preferences>,
        destinationFile: File,
    ) {
        val current = liveDataStore.data.first()
        val userOwned = extractUserOwnedPreferences(current)
        writePreferencesFile(userOwned, destinationFile)
    }

    suspend fun clearUserOwnedPreferences(liveDataStore: DataStore<Preferences>) {
        liveDataStore.edit { prefs ->
            val keysToRemove = prefs.asMap().keys.filter { isUserOwnedKey(it) }
            keysToRemove.forEach { prefs.remove(it) }
        }
    }

    suspend fun restoreUserOwnedPreferences(
        liveDataStore: DataStore<Preferences>,
        sourceFile: File,
    ) {
        val loaded = if (sourceFile.isFile) {
            readPreferencesFile(sourceFile)
        } else {
            emptyPreferences()
        }
        liveDataStore.edit { prefs ->
            val keysToRemove = prefs.asMap().keys.filter { isUserOwnedKey(it) }
            keysToRemove.forEach { prefs.remove(it) }
            loaded.asMap().forEach { (key, value) ->
                if (isUserOwnedKey(key)) {
                    prefs.putUnchecked(key, value)
                }
            }
        }
    }

    suspend fun mergeNonSensitiveLegacyPreferences(
        liveDataStore: DataStore<Preferences>,
        legacyPrefsFile: File,
    ) {
        if (!legacyPrefsFile.isFile) return
        val legacyPrefs = readPreferencesFile(legacyPrefsFile)
        val (sanitizedLegacy, _) = BackupPreferencesSanitizer.filterSensitivePreferences(legacyPrefs)
        liveDataStore.edit { prefs ->
            sanitizedLegacy.asMap().forEach { (key, value) ->
                if (isUserOwnedKey(key) && key !in prefs) {
                    prefs.putUnchecked(key, value)
                }
            }
        }
    }

    suspend fun readPreferencesFile(file: File): Preferences {
        var result: Preferences = emptyPreferences()
        withScopedDataStore(file) { store ->
            result = store.data.first()
        }
        return result
    }

    suspend fun writePreferencesFile(
        preferences: Preferences,
        destinationFile: File,
    ) {
        destinationFile.parentFile?.mkdirs()
        if (destinationFile.exists() && !destinationFile.delete()) {
            error("Unable to overwrite staged user preferences file at ${destinationFile.path}")
        }
        val entries = preferences.asMap()
        withScopedDataStore(destinationFile) { store ->
            if (entries.isNotEmpty()) {
                store.edit { prefs ->
                    prefs.clear()
                    entries.forEach { (key, value) ->
                        prefs.putUnchecked(key, value)
                    }
                }
            } else {
                val sentinel = booleanPreferencesKey(EMPTY_SENTINEL)
                store.edit { prefs ->
                    prefs.clear()
                    prefs[sentinel] = true
                }
                store.edit { prefs ->
                    prefs.remove(sentinel)
                }
            }
        }
    }

    private suspend inline fun withScopedDataStore(
        file: File,
        crossinline block: suspend (DataStore<Preferences>) -> Unit,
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

    @Suppress("UNCHECKED_CAST")
    private fun MutablePreferences.putUnchecked(
        key: Preferences.Key<*>,
        value: Any,
    ) {
        this[key as Preferences.Key<Any>] = value
    }
}
