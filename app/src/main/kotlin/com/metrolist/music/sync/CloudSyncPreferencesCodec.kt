/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.metrolist.music.constants.AppLanguageKey
import com.metrolist.music.constants.AudioNormalizationKey
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.constants.AutoDownloadOnLikeKey
import com.metrolist.music.constants.AutoLoadMoreKey
import com.metrolist.music.constants.AutoRadioQueueKey
import com.metrolist.music.constants.AutoSkipNextOnErrorKey
import com.metrolist.music.constants.AutoplayKey
import com.metrolist.music.constants.ContentCountryKey
import com.metrolist.music.constants.ContentLanguageKey
import com.metrolist.music.constants.CropAlbumArtKey
import com.metrolist.music.constants.CrossfadeDurationKey
import com.metrolist.music.constants.CrossfadeEnabledKey
import com.metrolist.music.constants.CrossfadeGaplessKey
import com.metrolist.music.constants.CrossfeedModeKey
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.constants.DefaultOpenTabKey
import com.metrolist.music.constants.DisableLoadMoreWhenRepeatAllKey
import com.metrolist.music.constants.DynamicThemeKey
import com.metrolist.music.constants.EnableBetterLyricsKey
import com.metrolist.music.constants.EnableKugouKey
import com.metrolist.music.constants.EnableLrcLibKey
import com.metrolist.music.constants.EnableLyricsPlus
import com.metrolist.music.constants.EnablePaxsenixKey
import com.metrolist.music.constants.GridItemsSizeKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HidePlayerThumbnailKey
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HideYoutubeShortsKey
import com.metrolist.music.constants.KeepScreenOn
import com.metrolist.music.constants.LoudnessLevelKey
import com.metrolist.music.constants.LyricsAnimationStyleKey
import com.metrolist.music.constants.LyricsClickKey
import com.metrolist.music.constants.LyricsGlowEffectKey
import com.metrolist.music.constants.LyricsLineSpacingKey
import com.metrolist.music.constants.LyricsProviderOrderKey
import com.metrolist.music.constants.LyricsRomanizeAsMainKey
import com.metrolist.music.constants.LyricsRomanizeCyrillicByLineKey
import com.metrolist.music.constants.LyricsScrollKey
import com.metrolist.music.constants.LyricsTextPositionKey
import com.metrolist.music.constants.LyricsTextSizeKey
import com.metrolist.music.constants.MiniPlayerBackgroundStyleKey
import com.metrolist.music.constants.MiniPlayerOutlineKey
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.constants.PauseOnMute
import com.metrolist.music.constants.PauseSearchHistoryKey
import com.metrolist.music.constants.PersistentQueueKey
import com.metrolist.music.constants.PersistentShuffleAcrossQueuesKey
import com.metrolist.music.constants.PlayerBackgroundStyleKey
import com.metrolist.music.constants.PlayerButtonsStyleKey
import com.metrolist.music.constants.PreferredLyricsProviderKey
import com.metrolist.music.constants.PreventDuplicateTracksInQueueKey
import com.metrolist.music.constants.PureBlackKey
import com.metrolist.music.constants.PureBlackMiniPlayerKey
import com.metrolist.music.constants.QuickPicksKey
import com.metrolist.music.constants.RandomizeHomeOrderKey
import com.metrolist.music.constants.RememberShuffleAndRepeatKey
import com.metrolist.music.constants.ReplayGainModeKey
import com.metrolist.music.constants.RespectAgentPositioningKey
import com.metrolist.music.constants.ResumeOnBluetoothConnectKey
import com.metrolist.music.constants.SeekExtraSeconds
import com.metrolist.music.constants.SelectedThemeColorKey
import com.metrolist.music.constants.ShowArtistDescriptionKey
import com.metrolist.music.constants.ShowArtistSubscriberCountKey
import com.metrolist.music.constants.ShowCachedPlaylistKey
import com.metrolist.music.constants.ShowDownloadedPlaylistKey
import com.metrolist.music.constants.ShowIntervalIndicatorKey
import com.metrolist.music.constants.ShowLikedPlaylistKey
import com.metrolist.music.constants.ShowLyricsKey
import com.metrolist.music.constants.ShowMonthlyListenersKey
import com.metrolist.music.constants.ShowMostStatsPlaylistsKey
import com.metrolist.music.constants.ShowTopPlaylistKey
import com.metrolist.music.constants.ShowUploadedPlaylistKey
import com.metrolist.music.constants.ShowWrappedCardKey
import com.metrolist.music.constants.ShufflePlaylistFirstKey
import com.metrolist.music.constants.SimilarContent
import com.metrolist.music.constants.SkipSilenceInstantKey
import com.metrolist.music.constants.SkipSilenceKey
import com.metrolist.music.constants.SliderStyleKey
import com.metrolist.music.constants.SlimNavBarKey
import com.metrolist.music.constants.SmartPrefetchEnabledKey
import com.metrolist.music.constants.SquigglySliderKey
import com.metrolist.music.constants.SwipeSensitivityKey
import com.metrolist.music.constants.SwipeThumbnailKey
import com.metrolist.music.constants.SwipeToRemoveSongKey
import com.metrolist.music.constants.SwipeToSongKey
import com.metrolist.music.constants.TopSize
import com.metrolist.music.constants.UseNewMiniPlayerDesignKey
import com.metrolist.music.constants.UseNewPlayerDesignKey
import com.metrolist.music.utils.BackupPreferencesSanitizer
import com.metrolist.music.utils.SensitivePreferences
import timber.log.Timber

/**
 * Strict allowlist codec for non-sensitive user preferences synchronized across devices.
 *
 * Sensitive credentials, authentication cookies/tokens, API keys, proxy settings,
 * local cache sizes, and device-specific runtime state are explicitly excluded.
 */
object CloudSyncPreferencesCodec {
    private data class SyncableSpec(
        val key: Preferences.Key<*>,
        val type: PreferenceValueType,
    )

    private val BOOLEAN_KEYS: List<Preferences.Key<Boolean>> = listOf(
        DynamicThemeKey,
        PureBlackKey,
        PureBlackMiniPlayerKey,
        MiniPlayerOutlineKey,
        SlimNavBarKey,
        SquigglySliderKey,
        SwipeToSongKey,
        SwipeToRemoveSongKey,
        UseNewPlayerDesignKey,
        UseNewMiniPlayerDesignKey,
        HidePlayerThumbnailKey,
        CropAlbumArtKey,
        SeekExtraSeconds,
        PauseOnMute,
        ResumeOnBluetoothConnectKey,
        KeepScreenOn,
        EnableKugouKey,
        EnableLrcLibKey,
        EnableBetterLyricsKey,
        EnablePaxsenixKey,
        EnableLyricsPlus,
        HideExplicitKey,
        HideVideoSongsKey,
        HideYoutubeShortsKey,
        ShowArtistDescriptionKey,
        ShowArtistSubscriberCountKey,
        ShowMonthlyListenersKey,
        AudioNormalizationKey,
        AutoLoadMoreKey,
        AutoRadioQueueKey,
        DisableLoadMoreWhenRepeatAllKey,
        AutoDownloadOnLikeKey,
        SimilarContent,
        AutoSkipNextOnErrorKey,
        AutoplayKey,
        PersistentQueueKey,
        PersistentShuffleAcrossQueuesKey,
        RememberShuffleAndRepeatKey,
        ShufflePlaylistFirstKey,
        PreventDuplicateTracksInQueueKey,
        CrossfadeEnabledKey,
        CrossfadeGaplessKey,
        SkipSilenceKey,
        SkipSilenceInstantKey,
        SmartPrefetchEnabledKey,
        PauseListenHistoryKey,
        PauseSearchHistoryKey,
        RandomizeHomeOrderKey,
        ShowLikedPlaylistKey,
        ShowDownloadedPlaylistKey,
        ShowTopPlaylistKey,
        ShowCachedPlaylistKey,
        ShowUploadedPlaylistKey,
        ShowMostStatsPlaylistsKey,
        ShowWrappedCardKey,
        ShowLyricsKey,
        LyricsClickKey,
        LyricsScrollKey,
        LyricsGlowEffectKey,
        LyricsRomanizeAsMainKey,
        LyricsRomanizeCyrillicByLineKey,
        RespectAgentPositioningKey,
        ShowIntervalIndicatorKey,
        SwipeThumbnailKey,
    )

    private val INT_KEYS: List<Preferences.Key<Int>> = listOf(
        SelectedThemeColorKey,
    )

    private val FLOAT_KEYS: List<Preferences.Key<Float>> = listOf(
        CrossfadeDurationKey,
        LyricsTextSizeKey,
        LyricsLineSpacingKey,
        SwipeSensitivityKey,
    )

    private val STRING_KEYS: List<Preferences.Key<String>> = listOf(
        DarkModeKey,
        MiniPlayerBackgroundStyleKey,
        DefaultOpenTabKey,
        GridItemsSizeKey,
        SliderStyleKey,
        AppLanguageKey,
        ContentLanguageKey,
        ContentCountryKey,
        AudioQualityKey,
        LoudnessLevelKey,
        QuickPicksKey,
        PreferredLyricsProviderKey,
        LyricsProviderOrderKey,
        TopSize,
        PlayerButtonsStyleKey,
        PlayerBackgroundStyleKey,
        LyricsTextPositionKey,
        LyricsAnimationStyleKey,
        CrossfeedModeKey,
        ReplayGainModeKey,
    )

    private val ALLOWED_SPECS: Map<String, SyncableSpec> = buildMap {
        BOOLEAN_KEYS.forEach { key ->
            requireAllowedKey(key)
            put(key.name, SyncableSpec(key, PreferenceValueType.BOOLEAN))
        }
        INT_KEYS.forEach { key ->
            requireAllowedKey(key)
            put(key.name, SyncableSpec(key, PreferenceValueType.INT))
        }
        FLOAT_KEYS.forEach { key ->
            requireAllowedKey(key)
            put(key.name, SyncableSpec(key, PreferenceValueType.FLOAT))
        }
        STRING_KEYS.forEach { key ->
            requireAllowedKey(key)
            put(key.name, SyncableSpec(key, PreferenceValueType.STRING))
        }
    }

    private fun requireAllowedKey(key: Preferences.Key<*>) {
        require(!BackupPreferencesSanitizer.isSensitiveCredentialKey(key)) {
            "Refusing to include sensitive key in Cloud Sync allowlist: ${key.name}"
        }
        require(!SensitivePreferences.isEncryptedAtRestKey(key)) {
            "Refusing to include encrypted-at-rest key in Cloud Sync allowlist: ${key.name}"
        }
    }

    fun isSyncableKeyName(keyName: String): Boolean = keyName in ALLOWED_SPECS

    fun readSyncablePreferences(preferences: Preferences): Map<String, SyncPreferenceValue> {
        val result = linkedMapOf<String, SyncPreferenceValue>()
        preferences.asMap().forEach { (key, value) ->
            if (BackupPreferencesSanitizer.isSensitiveCredentialKey(key) ||
                SensitivePreferences.isEncryptedAtRestKey(key)
            ) {
                return@forEach
            }
            val spec = ALLOWED_SPECS[key.name] ?: return@forEach
            if (value is String && SensitivePreferences.isEncryptedValue(value)) {
                return@forEach
            }
            val encoded = encodeValue(spec.type, value) ?: return@forEach
            result[key.name] = encoded
        }
        return result
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun applySyncedPreferences(
        dataStore: DataStore<Preferences>,
        updates: Map<String, SyncPreferenceValue>,
    ) {
        if (updates.isEmpty()) return
        dataStore.edit { mutable ->
            updates.forEach { (keyName, prefValue) ->
                val spec = ALLOWED_SPECS[keyName] ?: return@forEach
                if (spec.type != prefValue.type) return@forEach
                if (BackupPreferencesSanitizer.isSensitiveCredentialKey(spec.key) ||
                    SensitivePreferences.isEncryptedAtRestKey(spec.key)
                ) {
                    return@forEach
                }
                if (prefValue.type == PreferenceValueType.STRING &&
                    SensitivePreferences.isEncryptedValue(prefValue.value)
                ) {
                    return@forEach
                }
                applySingle(mutable, spec.key, prefValue)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun applySingle(
        mutable: MutablePreferences,
        key: Preferences.Key<*>,
        prefValue: SyncPreferenceValue,
    ) {
        try {
            when (prefValue.type) {
                PreferenceValueType.BOOLEAN -> {
                    val parsed = prefValue.value.toBooleanStrictOrNull() ?: return
                    mutable[key as Preferences.Key<Boolean>] = parsed
                }
                PreferenceValueType.INT -> {
                    val parsed = prefValue.value.toIntOrNull() ?: return
                    mutable[key as Preferences.Key<Int>] = parsed
                }
                PreferenceValueType.FLOAT -> {
                    val parsed = prefValue.value.toFloatOrNull() ?: return
                    if (parsed.isNaN() || parsed.isInfinite()) return
                    mutable[key as Preferences.Key<Float>] = parsed
                }
                PreferenceValueType.STRING -> {
                    mutable[key as Preferences.Key<String>] = prefValue.value
                }
            }
        } catch (e: Exception) {
            Timber.tag("CloudSyncPrefs").w(e, "Failed applying synced preference key=${key.name}")
        }
    }

    private fun encodeValue(type: PreferenceValueType, rawValue: Any): SyncPreferenceValue? =
        when (type) {
            PreferenceValueType.BOOLEAN -> (rawValue as? Boolean)?.let {
                SyncPreferenceValue(PreferenceValueType.BOOLEAN, it.toString())
            }
            PreferenceValueType.INT -> (rawValue as? Int)?.let {
                SyncPreferenceValue(PreferenceValueType.INT, it.toString())
            }
            PreferenceValueType.FLOAT -> (rawValue as? Float)
                ?.takeIf { !it.isNaN() && !it.isInfinite() }
                ?.let { SyncPreferenceValue(PreferenceValueType.FLOAT, it.toString()) }
            PreferenceValueType.STRING -> (rawValue as? String)?.let {
                SyncPreferenceValue(PreferenceValueType.STRING, it)
            }
        }
}
