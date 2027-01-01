/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import com.metrolist.music.ui.component.SargamTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.metrolist.music.BuildConfig
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.constants.AudioNormalizationKey
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.constants.AutoEqSelectionMode
import com.metrolist.music.constants.AutoHeadphonePresetKey
import com.metrolist.music.constants.SmartPrefetchEnabledKey
import com.metrolist.music.constants.SmartVolumeBoosterEnabledKey
import com.metrolist.music.constants.SmartVolumeBoosterLevelKey
import com.metrolist.music.constants.VolumeBoosterLevel
import com.metrolist.music.constants.EnableAudioVisualizerKey
import com.metrolist.music.constants.AutoDownloadOnLikeKey
import com.metrolist.music.constants.CrossfadeDurationKey
import com.metrolist.music.constants.CrossfadeEnabledKey
import com.metrolist.music.constants.CrossfadeGaplessKey
import com.metrolist.music.constants.CrossfeedMode
import com.metrolist.music.constants.CrossfeedModeKey
import com.metrolist.music.constants.DirectLosslessBypassDspKey
import com.metrolist.music.constants.AutoLoadMoreKey
import com.metrolist.music.constants.AutoRadioQueueKey
import com.metrolist.music.constants.AutoSkipNextOnErrorKey
import com.metrolist.music.constants.AutoplayKey
import com.metrolist.music.constants.DisableLoadMoreWhenRepeatAllKey
import com.metrolist.music.constants.EnableGoogleCastKey
import com.metrolist.music.constants.HistoryDuration
import com.metrolist.music.constants.KeepScreenOn
import com.metrolist.music.constants.LoudnessLevel
import com.metrolist.music.constants.LoudnessLevelKey
import com.metrolist.music.constants.ReplayGainMode
import com.metrolist.music.constants.ReplayGainModeKey
import com.metrolist.music.constants.PauseOnMute
import com.metrolist.music.constants.PersistentQueueKey
import com.metrolist.music.constants.PersistentShuffleAcrossQueuesKey
import com.metrolist.music.constants.PreventDuplicateTracksInQueueKey
import com.metrolist.music.constants.RememberShuffleAndRepeatKey
import com.metrolist.music.constants.ResumeOnBluetoothConnectKey
import com.metrolist.music.constants.SeekExtraSeconds
import com.metrolist.music.constants.ShufflePlaylistFirstKey
import com.metrolist.music.constants.SimilarContent
import com.metrolist.music.constants.SkipSilenceInstantKey
import com.metrolist.music.constants.SkipSilenceKey
import com.metrolist.music.constants.StopMusicOnTaskClearKey
import com.metrolist.music.ui.component.EnumDialog
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference
import kotlin.math.roundToInt
import com.metrolist.music.ui.component.SleepTimerDialog
import com.metrolist.music.constants.SleepTimerEnabledKey
import com.metrolist.music.constants.SleepTimerRepeatKey
import com.metrolist.music.constants.SleepTimerCustomDaysKey
import com.metrolist.music.constants.SleepTimerEndTimeKey
import com.metrolist.music.constants.SleepTimerStartTimeKey
import com.metrolist.music.constants.SleepTimerDayTimesKey
import com.metrolist.music.ui.component.decodeDayTimes
import com.metrolist.music.ui.component.encodeDayTimes
import com.metrolist.music.constants.SleepTimerFadeOutKey
import com.metrolist.music.constants.SleepTimerStopAfterCurrentSongKey
import com.metrolist.music.eq.AudioOutputCategory
import com.metrolist.music.eq.AutoEQManager
import com.metrolist.music.eq.AutoEqCalibrationStatus
import com.metrolist.music.eq.SargamSoundMode
import com.metrolist.music.ui.utils.getLoudnessLevelLabel
import com.metrolist.music.viewmodels.AutoEqSettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSettings(
    navController: NavController
) {
    val (audioQuality, onAudioQualityChange) = rememberEnumPreference(
        AudioQualityKey,
        defaultValue = AudioQuality.AUTO
    )
    val (crossfadeEnabled, onCrossfadeEnabledChange) = rememberPreference(
        CrossfadeEnabledKey,
        defaultValue = false
    )
    val (crossfadeDuration, onCrossfadeDurationChange) = rememberPreference(
        CrossfadeDurationKey,
        defaultValue = 5f
    )
    val (crossfadeGapless, onCrossfadeGaplessChange) = rememberPreference(
        CrossfadeGaplessKey,
        defaultValue = true
    )
    val (persistentQueue, onPersistentQueueChange) = rememberPreference(
        PersistentQueueKey,
        defaultValue = true
    )
    val (skipSilence, onSkipSilenceChange) = rememberPreference(
        SkipSilenceKey,
        defaultValue = false
    )
    val (skipSilenceInstant, onSkipSilenceInstantChange) = rememberPreference(
        SkipSilenceInstantKey,
        defaultValue = false
    )
    val (audioNormalization, onAudioNormalizationChange) = rememberPreference(
        AudioNormalizationKey,
        defaultValue = false
    )

    val (loudnessLevel, onLoudnessLevelChange) = rememberEnumPreference(
        LoudnessLevelKey,
        defaultValue = LoudnessLevel.BALANCED,
    )

    val (replayGainMode, onReplayGainModeChange) = rememberEnumPreference(
        ReplayGainModeKey,
        defaultValue = ReplayGainMode.OFF,
    )

    val (smartVolumeBoosterEnabled, onSmartVolumeBoosterEnabledChange) = rememberPreference(
        SmartVolumeBoosterEnabledKey,
        defaultValue = false,
    )

    val (volumeBoosterLevel, onVolumeBoosterLevelChange) = rememberEnumPreference(
        SmartVolumeBoosterLevelKey,
        defaultValue = VolumeBoosterLevel.BALANCED,
    )

    val (crossfeedMode, onCrossfeedModeChange) = rememberEnumPreference(
        CrossfeedModeKey,
        defaultValue = CrossfeedMode.OFF,
    )

    val (directLosslessBypass, onDirectLosslessBypassChange) = rememberPreference(
        DirectLosslessBypassDspKey,
        defaultValue = false,
    )

    val (autoHeadphonePreset, onAutoHeadphonePresetChange) = rememberPreference(
        AutoHeadphonePresetKey,
        defaultValue = "DISABLED"
    )
    val autoEqViewModel: AutoEqSettingsViewModel = hiltViewModel()
    val autoEqState by autoEqViewModel.state.collectAsStateWithLifecycle()
    val autoEqSavedProfiles by autoEqViewModel.savedProfiles.collectAsStateWithLifecycle()
    var showAutoEqModeDialog by remember { mutableStateOf(false) }
    var showAutoEqOverrideDialog by remember { mutableStateOf(false) }
    var showAutoEqDeviceBindingDialog by remember { mutableStateOf(false) }
    val (smartPrefetchEnabled, onSmartPrefetchEnabledChange) = rememberPreference(
        SmartPrefetchEnabledKey,
        defaultValue = true
    )
    val (enableAudioVisualizer, onEnableAudioVisualizerChange) = rememberPreference(
        EnableAudioVisualizerKey,
        defaultValue = true
    )

    val (enableGoogleCast, onEnableGoogleCastChange) = rememberPreference(
        key = EnableGoogleCastKey,
        defaultValue = true
    )

    val (seekExtraSeconds, onSeekExtraSeconds) = rememberPreference(
        SeekExtraSeconds,
        defaultValue = false
    )

    val (autoLoadMore, onAutoLoadMoreChange) = rememberPreference(
        AutoLoadMoreKey,
        defaultValue = true
    )
    val (autoRadioQueue, onAutoRadioQueueChange) = rememberPreference(
        AutoRadioQueueKey,
        defaultValue = true
    )
    val (disableLoadMoreWhenRepeatAll, onDisableLoadMoreWhenRepeatAllChange) = rememberPreference(
        DisableLoadMoreWhenRepeatAllKey,
        defaultValue = false
    )
    val (autoDownloadOnLike, onAutoDownloadOnLikeChange) = rememberPreference(
        AutoDownloadOnLikeKey,
        defaultValue = false
    )
    val (similarContentEnabled, similarContentEnabledChange) = rememberPreference(
        key = SimilarContent,
        defaultValue = true
    )
    val (autoSkipNextOnError, onAutoSkipNextOnErrorChange) = rememberPreference(
        AutoSkipNextOnErrorKey,
        defaultValue = false
    )
    val (autoplay, onAutoplayChange) = rememberPreference(
        AutoplayKey,
        defaultValue = true
    )
    val (persistentShuffleAcrossQueues, onPersistentShuffleAcrossQueuesChange) = rememberPreference(
        PersistentShuffleAcrossQueuesKey,
        defaultValue = false
    )
    val (rememberShuffleAndRepeat, onRememberShuffleAndRepeatChange) = rememberPreference(
        RememberShuffleAndRepeatKey,
        defaultValue = true
    )
    val (shufflePlaylistFirst, onShufflePlaylistFirstChange) = rememberPreference(
        ShufflePlaylistFirstKey,
        defaultValue = false
    )
    val (preventDuplicateTracksInQueue, onPreventDuplicateTracksInQueueChange) = rememberPreference(
        PreventDuplicateTracksInQueueKey,
        defaultValue = false
    )
    val (stopMusicOnTaskClear, onStopMusicOnTaskClearChange) = rememberPreference(
        StopMusicOnTaskClearKey,
        defaultValue = false
    )
    val (pauseOnMute, onPauseOnMuteChange) = rememberPreference(
        PauseOnMute,
        defaultValue = false
    )
    val (resumeOnBluetoothConnect, onResumeOnBluetoothConnectChange) = rememberPreference(
        ResumeOnBluetoothConnectKey,
        defaultValue = false
    )
    val (keepScreenOn, onKeepScreenOnChange) = rememberPreference(
        KeepScreenOn,
        defaultValue = false
    )
    val (historyDuration, onHistoryDurationChange) = rememberPreference(
        HistoryDuration,
        defaultValue = 30f
    )

    var showAudioQualityDialog by remember {
        mutableStateOf(false)
    }
    var showHeadphonePresetDialog by remember {
        mutableStateOf(false)
    }

    var showLoudnessLevelDialog by remember {
        mutableStateOf(false)
    }

    var showReplayGainDialog by remember {
        mutableStateOf(false)
    }

    var showVolumeBoosterLevelDialog by remember {
        mutableStateOf(false)
    }

    var showCrossfeedDialog by remember {
        mutableStateOf(false)
    }

    if (showAudioQualityDialog) {
        EnumDialog(
            onDismiss = { showAudioQualityDialog = false },
            onSelect = {
                onAudioQualityChange(it)
                showAudioQualityDialog = false
            },
            title = stringResource(R.string.audio_quality),
            current = audioQuality,
            values = AudioQuality.values().toList(),
            valueText = {
                when (it) {
                    AudioQuality.AUTO -> stringResource(R.string.audio_quality_auto)
                    AudioQuality.HIGH -> stringResource(R.string.audio_quality_high)
                    AudioQuality.LOW -> stringResource(R.string.audio_quality_low)
                }
            }
        )
    }

    if (showLoudnessLevelDialog) {
        EnumDialog(
            onDismiss = { showLoudnessLevelDialog = false },
            onSelect = {
                onLoudnessLevelChange(it)
                showLoudnessLevelDialog = false
            },
            title = stringResource(R.string.loudness_level),
            current = loudnessLevel,
            values = LoudnessLevel.values().toList(),
            valueText = { getLoudnessLevelLabel(it) }
        )
    }

    if (showReplayGainDialog) {
        EnumDialog(
            onDismiss = { showReplayGainDialog = false },
            onSelect = {
                onReplayGainModeChange(it)
                showReplayGainDialog = false
            },
            title = stringResource(R.string.replay_gain),
            current = replayGainMode,
            values = ReplayGainMode.entries,
            valueText = {
                when (it) {
                    ReplayGainMode.OFF -> stringResource(R.string.replay_gain_off)
                    ReplayGainMode.TRACK -> stringResource(R.string.replay_gain_track)
                    ReplayGainMode.ALBUM -> stringResource(R.string.replay_gain_album)
                }
            }
        )
    }

    if (showVolumeBoosterLevelDialog) {
        EnumDialog(
            onDismiss = { showVolumeBoosterLevelDialog = false },
            onSelect = {
                onVolumeBoosterLevelChange(it)
                showVolumeBoosterLevelDialog = false
            },
            title = stringResource(R.string.volume_booster_level),
            current = volumeBoosterLevel,
            values = VolumeBoosterLevel.entries,
            valueText = {
                when (it) {
                    VolumeBoosterLevel.GENTLE -> stringResource(R.string.volume_booster_level_gentle)
                    VolumeBoosterLevel.BALANCED -> stringResource(R.string.volume_booster_level_balanced)
                    VolumeBoosterLevel.STRONG -> stringResource(R.string.volume_booster_level_strong)
                }
            }
        )
    }

    if (showCrossfeedDialog) {
        EnumDialog(
            onDismiss = { showCrossfeedDialog = false },
            onSelect = {
                onCrossfeedModeChange(it)
                showCrossfeedDialog = false
            },
            title = stringResource(R.string.crossfeed),
            current = crossfeedMode,
            values = CrossfeedMode.entries,
            valueText = {
                when (it) {
                    CrossfeedMode.OFF -> stringResource(R.string.crossfeed_off)
                    CrossfeedMode.LOW -> stringResource(R.string.crossfeed_low)
                    CrossfeedMode.MEDIUM -> stringResource(R.string.crossfeed_medium)
                    CrossfeedMode.HIGH -> stringResource(R.string.crossfeed_high)
                }
            }
        )
    }

    val autoEqProfileOptions = remember(autoEqSavedProfiles) {
        buildList {
            add("" to "")
            add(AutoEQManager.PROFILE_REF_FLAT to "flat")
            autoEqSavedProfiles.forEach { profile ->
                val ref = "${AutoEQManager.PROFILE_REF_SAVED_PREFIX}${profile.id}"
                val meta = if (profile.source != "unknown" && profile.source.isNotBlank()) {
                    "${profile.name} (${profile.source})"
                } else {
                    profile.name
                }
                add(ref to meta)
            }
            SargamSoundMode.entries.filter { it != SargamSoundMode.CUSTOM }.forEach { mode ->
                add("${AutoEQManager.PROFILE_REF_MODE_PREFIX}${mode.name}" to mode.displayName)
            }
        }
    }

    if (showAutoEqModeDialog) {
        EnumDialog(
            onDismiss = { showAutoEqModeDialog = false },
            onSelect = { mode ->
                autoEqViewModel.setSelectionMode(mode)
                showAutoEqModeDialog = false
            },
            title = stringResource(R.string.auto_eq_selection_mode),
            current = autoEqState.selectionMode,
            values = AutoEqSelectionMode.entries,
            valueText = { mode ->
                when (mode) {
                    AutoEqSelectionMode.AUTOMATIC -> stringResource(R.string.auto_eq_mode_automatic)
                    AutoEqSelectionMode.MANUAL -> stringResource(R.string.auto_eq_mode_manual)
                }
            }
        )
    }

    if (showAutoEqOverrideDialog) {
        val optionRefs = autoEqProfileOptions.map { it.first }
        EnumDialog(
            onDismiss = { showAutoEqOverrideDialog = false },
            onSelect = { ref ->
                if (ref.isBlank()) {
                    autoEqViewModel.setManualOverride("", switchToManual = false)
                    autoEqViewModel.setSelectionMode(AutoEqSelectionMode.AUTOMATIC)
                } else {
                    autoEqViewModel.setManualOverride(ref, switchToManual = true)
                }
                showAutoEqOverrideDialog = false
            },
            title = stringResource(R.string.auto_eq_manual_override),
            current = if (optionRefs.contains(autoEqState.manualProfileId)) autoEqState.manualProfileId else "",
            values = optionRefs,
            valueText = { ref ->
                when {
                    ref.isBlank() -> stringResource(R.string.auto_eq_manual_override_none)
                    ref == AutoEQManager.PROFILE_REF_FLAT -> stringResource(R.string.auto_eq_manual_override_flat)
                    else -> autoEqProfileOptions.find { it.first == ref }?.second ?: ref
                }
            }
        )
    }

    if (showAutoEqDeviceBindingDialog) {
        val detectedDevice = autoEqState.detectedDevice
        val optionRefs = autoEqProfileOptions.map { it.first }
        val currentBinding = detectedDevice?.let { autoEqState.deviceBindings[it.deviceKey] }.orEmpty()
        EnumDialog(
            onDismiss = { showAutoEqDeviceBindingDialog = false },
            onSelect = { ref ->
                if (detectedDevice != null) {
                    autoEqViewModel.setDeviceBinding(detectedDevice.deviceKey, ref.ifBlank { null })
                }
                showAutoEqDeviceBindingDialog = false
            },
            title = stringResource(R.string.auto_eq_device_binding),
            current = if (optionRefs.contains(currentBinding)) currentBinding else "",
            values = optionRefs,
            valueText = { ref ->
                when {
                    ref.isBlank() -> stringResource(R.string.auto_eq_device_binding_none)
                    ref == AutoEQManager.PROFILE_REF_FLAT -> stringResource(R.string.auto_eq_manual_override_flat)
                    else -> autoEqProfileOptions.find { it.first == ref }?.second ?: ref
                }
            }
        )
    }

    val presetOptions = remember {
        listOf(
            "DISABLED",
            "SARGAM_IMMERSIVE",
            "DEEP_BASS",
            "CRYSTAL_VOCALS",
            "STUDIO_SOUND",
            "ROCK",
            "EDM",
            "BOLLYWOOD",
            "PUNJABI"
        )
    }

    if (showHeadphonePresetDialog) {
        EnumDialog(
            onDismiss = { showHeadphonePresetDialog = false },
            onSelect = {
                onAutoHeadphonePresetChange(it)
                showHeadphonePresetDialog = false
            },
            title = stringResource(R.string.auto_headphone_preset),
            current = autoHeadphonePreset,
            values = presetOptions,
            valueText = { key ->
                when (key) {
                    "DISABLED" -> stringResource(R.string.sleep_timer_off)
                    "SARGAM_IMMERSIVE" -> stringResource(R.string.sound_mode_sargam_immersive)
                    "DEEP_BASS" -> stringResource(R.string.sound_mode_deep_bass)
                    "CRYSTAL_VOCALS" -> stringResource(R.string.sound_mode_crystal_vocals)
                    "STUDIO_SOUND" -> stringResource(R.string.sound_mode_studio_sound)
                    "ROCK" -> stringResource(R.string.sound_mode_rock)
                    "EDM" -> stringResource(R.string.sound_mode_edm)
                    "BOLLYWOOD" -> stringResource(R.string.sound_mode_bollywood)
                    "PUNJABI" -> stringResource(R.string.sound_mode_punjabi)
                    else -> key
                }
            }
        )
    }

    Column(
        Modifier
            .windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                )
            )
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(
            Modifier.windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Top
                )
            )
        )

        Material3SettingsGroup(
            title = stringResource(R.string.player),
            items = buildList {
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.equalizer),
                    title = { Text(stringResource(R.string.sargam_audio_engine)) },
                    description = { Text(stringResource(R.string.sargam_audio_engine_desc)) },
                    onClick = { navController.navigate("equalizer") }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.graphic_eq),
                    title = { Text(stringResource(R.string.audio_quality)) },
                    description = {
                        Text(
                            when (audioQuality) {
                                AudioQuality.AUTO -> stringResource(R.string.audio_quality_auto)
                                AudioQuality.HIGH -> stringResource(R.string.audio_quality_high)
                                AudioQuality.LOW -> stringResource(R.string.audio_quality_low)
                            }
                        )
                    },
                    onClick = { showAudioQualityDialog = true }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.sliders),
                    title = { Text(stringResource(R.string.stream_sources)) },
                    description = { Text(stringResource(R.string.stream_sources_desc)) },
                    onClick = { navController.navigate("settings/stream_sources") }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.linear_scale),
                    title = { Text(stringResource(R.string.crossfade)) },
                    description = { Text(stringResource(R.string.crossfade_desc)) },
                    trailingContent = {
                        Switch(
                            checked = crossfadeEnabled,
                            onCheckedChange = onCrossfadeEnabledChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (crossfadeEnabled) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onCrossfadeEnabledChange(!crossfadeEnabled) }
                ))
                if (crossfadeEnabled) {
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.timer),
                        title = { Text(stringResource(R.string.crossfade_duration)) },
                        description = {
                            Column {
                                Text(pluralStringResource(R.plurals.seconds, crossfadeDuration.toInt(), crossfadeDuration.toInt()))
                                Slider(
                                    value = crossfadeDuration,
                                    onValueChange = onCrossfadeDurationChange,
                                    valueRange = 1f..15f,
                                    steps = 14
                                )
                            }
                        }
                    ))
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.album),
                        title = { Text(stringResource(R.string.crossfade_gapless)) },
                        description = { Text(stringResource(R.string.crossfade_gapless_desc)) },
                        trailingContent = {
                            Switch(
                                checked = crossfadeGapless,
                                onCheckedChange = onCrossfadeGaplessChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (crossfadeGapless) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onCrossfadeGaplessChange(!crossfadeGapless) }
                    ))
                }
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.history),
                    title = { Text(stringResource(R.string.history_duration)) },
                    description = {
                        Column {
                            Text(historyDuration.roundToInt().toString())
                            Slider(
                                value = historyDuration,
                                onValueChange = onHistoryDurationChange,
                                valueRange = 1f..100f
                            )
                        }
                    }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.fast_forward),
                    title = { Text(stringResource(R.string.skip_silence)) },
                    description = { Text(stringResource(R.string.skip_silence_desc)) },
                    trailingContent = {
                        Switch(
                            checked = skipSilence,
                            onCheckedChange = onSkipSilenceChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (skipSilence) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onSkipSilenceChange(!skipSilence) }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.skip_next),
                    title = { Text(stringResource(R.string.skip_silence_instant)) },
                    description = { Text(stringResource(R.string.skip_silence_instant_desc)) },
                    trailingContent = {
                        Switch(
                            checked = skipSilenceInstant,
                            onCheckedChange = { onSkipSilenceInstantChange(it) },
                            enabled = skipSilence,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (skipSilenceInstant) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { if (skipSilence) onSkipSilenceInstantChange(!skipSilenceInstant) }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.volume_up),
                    title = { Text(stringResource(R.string.audio_normalization)) },
                    trailingContent = {
                        Switch(
                            checked = audioNormalization,
                            onCheckedChange = onAudioNormalizationChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (audioNormalization) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onAudioNormalizationChange(!audioNormalization) }
                ))
                if (audioNormalization) {
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.volume_up),
                        title = { Text(stringResource(R.string.loudness_level)) },
                        description = {
                            Text(getLoudnessLevelLabel(loudnessLevel))
                        },
                        onClick = { showLoudnessLevelDialog = true }
                    ))
                }
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.volume_up),
                    title = { Text(stringResource(R.string.replay_gain)) },
                    description = {
                        val modeLabel = when (replayGainMode) {
                            ReplayGainMode.OFF -> stringResource(R.string.replay_gain_off)
                            ReplayGainMode.TRACK -> stringResource(R.string.replay_gain_track)
                            ReplayGainMode.ALBUM -> stringResource(R.string.replay_gain_album)
                        }
                        Text("$modeLabel · ${stringResource(R.string.replay_gain_desc)}")
                    },
                    onClick = { showReplayGainDialog = true }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.volume_up),
                    title = { Text(stringResource(R.string.volume_booster)) },
                    description = { Text(stringResource(R.string.volume_booster_desc)) },
                    trailingContent = {
                        Switch(
                            checked = smartVolumeBoosterEnabled,
                            onCheckedChange = onSmartVolumeBoosterEnabledChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (smartVolumeBoosterEnabled) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onSmartVolumeBoosterEnabledChange(!smartVolumeBoosterEnabled) }
                ))
                if (smartVolumeBoosterEnabled) {
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.graphic_eq),
                        title = { Text(stringResource(R.string.volume_booster_level)) },
                        description = {
                            Text(
                                when (volumeBoosterLevel) {
                                    VolumeBoosterLevel.GENTLE -> stringResource(R.string.volume_booster_level_gentle)
                                    VolumeBoosterLevel.BALANCED -> stringResource(R.string.volume_booster_level_balanced)
                                    VolumeBoosterLevel.STRONG -> stringResource(R.string.volume_booster_level_strong)
                                }
                            )
                        },
                        onClick = { showVolumeBoosterLevelDialog = true }
                    ))
                }
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.graphic_eq),
                    title = { Text(stringResource(R.string.crossfeed)) },
                    description = {
                        val modeLabel = when (crossfeedMode) {
                            CrossfeedMode.OFF -> stringResource(R.string.crossfeed_off)
                            CrossfeedMode.LOW -> stringResource(R.string.crossfeed_low)
                            CrossfeedMode.MEDIUM -> stringResource(R.string.crossfeed_medium)
                            CrossfeedMode.HIGH -> stringResource(R.string.crossfeed_high)
                        }
                        Text("$modeLabel · ${stringResource(R.string.crossfeed_desc)}")
                    },
                    onClick = { showCrossfeedDialog = true }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.equalizer),
                    title = { Text(stringResource(R.string.direct_lossless_bypass_dsp)) },
                    description = { Text(stringResource(R.string.direct_lossless_bypass_dsp_desc)) },
                    trailingContent = {
                        Switch(
                            checked = directLosslessBypass,
                            onCheckedChange = onDirectLosslessBypassChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (directLosslessBypass) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onDirectLosslessBypassChange(!directLosslessBypass) }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.radio),
                    title = { Text(stringResource(R.string.car_drive_mode)) },
                    description = { Text(stringResource(R.string.car_drive_mode_desc)) },
                    onClick = { navController.navigate("car_drive_mode") }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.bluetooth),
                    title = { Text(stringResource(R.string.auto_headphone_preset)) },
                    description = {
                        Text(
                            if (autoEqState.enabled) {
                                stringResource(R.string.auto_headphone_preset_overridden_by_autoeq)
                            } else {
                                stringResource(R.string.auto_headphone_preset_desc)
                            }
                        )
                    },
                    onClick = { if (!autoEqState.enabled) showHeadphonePresetDialog = true }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.speed),
                    title = { Text(stringResource(R.string.smart_prefetch)) },
                    description = { Text(stringResource(R.string.smart_prefetch_desc)) },
                    trailingContent = {
                        Switch(
                            checked = smartPrefetchEnabled,
                            onCheckedChange = onSmartPrefetchEnabledChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (smartPrefetchEnabled) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onSmartPrefetchEnabledChange(!smartPrefetchEnabled) }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.graphic_eq),
                    title = { Text(stringResource(R.string.audio_visualizer)) },
                    description = { Text(stringResource(R.string.audio_visualizer_desc)) },
                    trailingContent = {
                        Switch(
                            checked = enableAudioVisualizer,
                            onCheckedChange = onEnableAudioVisualizerChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (enableAudioVisualizer) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onEnableAudioVisualizerChange(!enableAudioVisualizer) }
                ))
                // Only show Cast setting in GMS builds (not in F-Droid/FOSS)
                if (BuildConfig.CAST_AVAILABLE) {
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.cast),
                        title = { Text(stringResource(R.string.google_cast)) },
                        description = { Text(stringResource(R.string.google_cast_description)) },
                        trailingContent = {
                            Switch(
                                checked = enableGoogleCast,
                                onCheckedChange = onEnableGoogleCastChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (enableGoogleCast) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onEnableGoogleCastChange(!enableGoogleCast) }
                    ))
                }
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.arrow_forward),
                    title = { Text(stringResource(R.string.seek_seconds_addup)) },
                    description = { Text(stringResource(R.string.seek_seconds_addup_description)) },
                    trailingContent = {
                        Switch(
                            checked = seekExtraSeconds,
                            onCheckedChange = onSeekExtraSeconds,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (seekExtraSeconds) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onSeekExtraSeconds(!seekExtraSeconds) }
                ))
            }
        )

        Spacer(modifier = Modifier.height(27.dp))

        val detectedDevice = autoEqState.detectedDevice
        val deviceIcon = when (detectedDevice?.category) {
            AudioOutputCategory.BLUETOOTH -> painterResource(R.drawable.bluetooth)
            AudioOutputCategory.USB, AudioOutputCategory.SPEAKER -> painterResource(R.drawable.volume_up)
            else -> painterResource(R.drawable.graphic_eq)
        }
        val statusSummary = when (autoEqState.calibrationStatus) {
            AutoEqCalibrationStatus.DISABLED -> stringResource(R.string.auto_eq_status_disabled)
            AutoEqCalibrationStatus.CALIBRATED_VERIFIED -> stringResource(R.string.auto_eq_status_verified)
            AutoEqCalibrationStatus.USER_IMPORTED -> stringResource(R.string.auto_eq_status_imported)
            AutoEqCalibrationStatus.USER_DEVICE_BOUND -> stringResource(R.string.auto_eq_status_device_bound)
            AutoEqCalibrationStatus.MANUAL_OVERRIDE -> stringResource(R.string.auto_eq_status_manual)
            AutoEqCalibrationStatus.NO_VERIFIED_PROFILE -> stringResource(R.string.auto_eq_status_uncalibrated)
            AutoEqCalibrationStatus.UNSUPPORTED_DEVICE -> stringResource(R.string.auto_eq_status_unsupported)
        }

        Material3SettingsGroup(
            title = stringResource(R.string.advanced_auto_eq),
            items = buildList {
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.equalizer),
                    title = { Text(stringResource(R.string.advanced_auto_eq)) },
                    description = { Text(stringResource(R.string.advanced_auto_eq_desc)) },
                    trailingContent = {
                        Switch(
                            checked = autoEqState.enabled,
                            onCheckedChange = { autoEqViewModel.setEnabled(it) },
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (autoEqState.enabled) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { autoEqViewModel.setEnabled(!autoEqState.enabled) }
                ))
                add(Material3SettingsItem(
                    icon = deviceIcon,
                    title = { Text(stringResource(R.string.auto_eq_detected_device)) },
                    description = {
                        val routeLabel = if (detectedDevice != null) {
                            "${detectedDevice.name} · ${detectedDevice.typeLabel}"
                        } else {
                            stringResource(R.string.auto_eq_device_refresh_hint)
                        }
                        Text("$routeLabel\n$statusSummary")
                    },
                    onClick = { autoEqViewModel.refreshDevices() }
                ))
                add(Material3SettingsItem(
                    icon = painterResource(R.drawable.graphic_eq),
                    title = { Text(stringResource(R.string.auto_eq_active_profile)) },
                    description = {
                        val profileLabel = autoEqState.activeProfileName?.let { name ->
                            val src = autoEqState.activeProfileSource
                            if (!src.isNullOrBlank()) "$name ($src)" else name
                        } ?: stringResource(R.string.auto_eq_active_profile_none)
                        Text("$profileLabel\n${stringResource(R.string.auto_eq_active_profile_wizard_hint)}")
                    },
                    onClick = { navController.navigate("eq_wizard") }
                ))
                if (autoEqState.enabled) {
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.discover_tune),
                        title = { Text(stringResource(R.string.auto_eq_selection_mode)) },
                        description = {
                            Text(
                                when (autoEqState.selectionMode) {
                                    AutoEqSelectionMode.AUTOMATIC -> stringResource(R.string.auto_eq_mode_automatic)
                                    AutoEqSelectionMode.MANUAL -> stringResource(R.string.auto_eq_mode_manual)
                                }
                            )
                        },
                        onClick = { showAutoEqModeDialog = true }
                    ))
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.tune),
                        title = { Text(stringResource(R.string.auto_eq_manual_override)) },
                        description = {
                            val label = when {
                                autoEqState.manualProfileId.isBlank() -> stringResource(R.string.auto_eq_manual_override_none)
                                autoEqState.manualProfileId == AutoEQManager.PROFILE_REF_FLAT -> stringResource(R.string.auto_eq_manual_override_flat)
                                else -> autoEqProfileOptions.find { it.first == autoEqState.manualProfileId }?.second
                                    ?: autoEqState.manualProfileId
                            }
                            Text(label)
                        },
                        onClick = { showAutoEqOverrideDialog = true }
                    ))
                    if (autoEqState.selectionMode == AutoEqSelectionMode.AUTOMATIC &&
                        detectedDevice != null &&
                        detectedDevice.category != AudioOutputCategory.UNAVAILABLE
                    ) {
                        val currentBinding = autoEqState.deviceBindings[detectedDevice.deviceKey].orEmpty()
                        add(Material3SettingsItem(
                            icon = deviceIcon,
                            title = { Text(stringResource(R.string.auto_eq_device_binding)) },
                            description = {
                                val label = when {
                                    currentBinding.isBlank() -> stringResource(R.string.auto_eq_device_binding_none)
                                    currentBinding == AutoEQManager.PROFILE_REF_FLAT -> stringResource(R.string.auto_eq_manual_override_flat)
                                    else -> autoEqProfileOptions.find { it.first == currentBinding }?.second
                                        ?: currentBinding
                                }
                                Text("${detectedDevice.name}: $label")
                            },
                            onClick = { showAutoEqDeviceBindingDialog = true }
                        ))
                    }
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.restore),
                        title = { Text(stringResource(R.string.auto_eq_reset_default)) },
                        description = { Text(stringResource(R.string.auto_eq_reset_default_desc)) },
                        onClick = { autoEqViewModel.resetToDefault() }
                    ))
                }
            }
        )

        Spacer(modifier = Modifier.height(27.dp))

        var showSleepTimerDialog by remember { mutableStateOf(false) }

        val (sleepTimerEnabled, onSleepTimerEnabledChange) = rememberPreference(
            SleepTimerEnabledKey,
            defaultValue = false
        )
        val (sleepTimerRepeat, onSleepTimerRepeatChange) = rememberPreference(
            SleepTimerRepeatKey,
            defaultValue = "daily"
        )
        val (sleepTimerStartTime, onSleepTimerStartTimeChange) = rememberPreference(
            SleepTimerStartTimeKey,
            defaultValue = "22:00"
        )
        val (sleepTimerEndTime, onSleepTimerEndTimeChange) = rememberPreference(
            SleepTimerEndTimeKey,
            defaultValue = "06:00"
        )
        val (sleepTimerCustomDays, onSleepTimerCustomDaysChange) = rememberPreference(
            SleepTimerCustomDaysKey,
            defaultValue = "0,1,2,3,4"
        )
        // Per-day time ranges used in custom mode
        val (sleepTimerDayTimes, onSleepTimerDayTimesChange) = rememberPreference(
            SleepTimerDayTimesKey,
            defaultValue = ""
        )

        val (sleepTimerStopAfterCurrentSong, onSleepTimerStopAfterCurrentSongChange) = rememberPreference (
        SleepTimerStopAfterCurrentSongKey,
        defaultValue = false)
        val (sleepTimerFadeOut, onSleepTimerFadeOutChange) = rememberPreference(
            SleepTimerFadeOutKey,
            false
        )

        if (showSleepTimerDialog) {
            val customDays = sleepTimerCustomDays.split(",").mapNotNull { it.toIntOrNull() }
            val dayTimesMap = decodeDayTimes(sleepTimerDayTimes)

            SleepTimerDialog(
                isVisible = true,
                onDismiss = { showSleepTimerDialog = false },
                onConfirm = { repeat, startTime, endTime, days, dayTimes ->
                    onSleepTimerRepeatChange(repeat)
                    onSleepTimerStartTimeChange(startTime)
                    onSleepTimerEndTimeChange(endTime)
                    onSleepTimerCustomDaysChange(days?.joinToString(",") ?: "0,1,2,3,4")
                    onSleepTimerDayTimesChange(encodeDayTimes(dayTimes))
                    showSleepTimerDialog = false
                },
                initialRepeat = sleepTimerRepeat,
                initialStartTime = sleepTimerStartTime,
                initialEndTime = sleepTimerEndTime,
                initialCustomDays = customDays,
                initialDayTimes = dayTimesMap
            )
        }

        Material3SettingsGroup(
            title = stringResource(R.string.sleep_timer),
            items = buildList {
                add(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.time_auto),
                        title = { Text(stringResource(R.string.enable_automatic_sleeptimer)) },
                        description = { Text(stringResource(R.string.sleeptimer_description)) },
                        trailingContent = {
                            Switch(
                                checked = sleepTimerEnabled,
                                onCheckedChange = onSleepTimerEnabledChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (sleepTimerEnabled) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onSleepTimerEnabledChange(!sleepTimerEnabled) }
                    )
                )

                    add(
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.baseline_event_repeat_24),
                            title = { Text(stringResource(R.string.sleep_timer_repeat)) },
                            description = {
                                Text(
                                    stringResource(R.string.sleep_timer_repeat_description)
                                )
                            },
                            onClick = { showSleepTimerDialog = true }
                        )
                    )


                add(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.more_time),
                        title = { Text(stringResource(R.string.sleep_timer_stop_after_current_song_title)) },
                        description = { Text(stringResource(R.string.sleep_timer_stop_after_current_song_description)) },
                        trailingContent = {
                            Switch(
                                checked = sleepTimerStopAfterCurrentSong,
                                onCheckedChange = onSleepTimerStopAfterCurrentSongChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (sleepTimerStopAfterCurrentSong) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onSleepTimerStopAfterCurrentSongChange(!sleepTimerStopAfterCurrentSong) }
                    )
                )

                add(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.timer_arrow_down),
                        title = { Text(stringResource(R.string.sleep_timer_fade_out_title)) },
                        description = { Text(stringResource(R.string.sleep_timer_fade_out_description)) },
                        trailingContent = {
                            Switch(
                                checked = sleepTimerFadeOut,
                                onCheckedChange = onSleepTimerFadeOutChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (sleepTimerFadeOut) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onSleepTimerFadeOutChange(!sleepTimerFadeOut) }
                    )
                )

            }
        )

        Spacer(modifier = Modifier.height(16.dp))

        AlarmSettingsSection()

        Spacer(modifier = Modifier.height(27.dp))

        Material3SettingsGroup(
            title = stringResource(R.string.queue),
            items = listOf(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.queue_music),
                    title = { Text(stringResource(R.string.persistent_queue)) },
                    description = { Text(stringResource(R.string.persistent_queue_desc)) },
                    trailingContent = {
                        Switch(
                            checked = persistentQueue,
                            onCheckedChange = onPersistentQueueChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (persistentQueue) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onPersistentQueueChange(!persistentQueue) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.playlist_add),
                    title = { Text(stringResource(R.string.auto_load_more)) },
                    description = { Text(stringResource(R.string.auto_load_more_desc)) },
                    trailingContent = {
                        Switch(
                            checked = autoLoadMore,
                            onCheckedChange = onAutoLoadMoreChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (autoLoadMore) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onAutoLoadMoreChange(!autoLoadMore) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.radio),
                    title = { Text(stringResource(R.string.auto_radio_queue)) },
                    description = { Text(stringResource(R.string.auto_radio_queue_desc)) },
                    trailingContent = {
                        Switch(
                            checked = autoRadioQueue,
                            onCheckedChange = onAutoRadioQueueChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (autoRadioQueue) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onAutoRadioQueueChange(!autoRadioQueue) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.skip_next),
                    title = { Text(stringResource(R.string.autoplay)) },
                    description = { Text(stringResource(R.string.autoplay_desc)) },
                    trailingContent = {
                        Switch(
                            checked = autoplay,
                            onCheckedChange = onAutoplayChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (autoplay) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onAutoplayChange(!autoplay) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.repeat),
                    title = { Text(stringResource(R.string.disable_load_more_when_repeat_all)) },
                    description = { Text(stringResource(R.string.disable_load_more_when_repeat_all_desc)) },
                    trailingContent = {
                        Switch(
                            checked = disableLoadMoreWhenRepeatAll,
                            onCheckedChange = onDisableLoadMoreWhenRepeatAllChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (disableLoadMoreWhenRepeatAll) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onDisableLoadMoreWhenRepeatAllChange(!disableLoadMoreWhenRepeatAll) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.download),
                    title = { Text(stringResource(R.string.auto_download_on_like)) },
                    description = { Text(stringResource(R.string.auto_download_on_like_desc)) },
                    trailingContent = {
                        Switch(
                            checked = autoDownloadOnLike,
                            onCheckedChange = onAutoDownloadOnLikeChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (autoDownloadOnLike) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onAutoDownloadOnLikeChange(!autoDownloadOnLike) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.similar),
                    title = { Text(stringResource(R.string.enable_similar_content)) },
                    description = { Text(stringResource(R.string.similar_content_desc)) },
                    trailingContent = {
                        Switch(
                            checked = similarContentEnabled,
                            onCheckedChange = similarContentEnabledChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (similarContentEnabled) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { similarContentEnabledChange(!similarContentEnabled) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.shuffle),
                    title = { Text(stringResource(R.string.persistent_shuffle_title)) },
                    description = { Text(stringResource(R.string.persistent_shuffle_desc)) },
                    trailingContent = {
                        Switch(
                            checked = persistentShuffleAcrossQueues,
                            onCheckedChange = onPersistentShuffleAcrossQueuesChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (persistentShuffleAcrossQueues) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onPersistentShuffleAcrossQueuesChange(!persistentShuffleAcrossQueues) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.shuffle),
                    title = { Text(stringResource(R.string.remember_shuffle_and_repeat)) },
                    description = { Text(stringResource(R.string.remember_shuffle_and_repeat_desc)) },
                    trailingContent = {
                        Switch(
                            checked = rememberShuffleAndRepeat,
                            onCheckedChange = onRememberShuffleAndRepeatChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (rememberShuffleAndRepeat) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onRememberShuffleAndRepeatChange(!rememberShuffleAndRepeat) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.shuffle),
                    title = { Text(stringResource(R.string.shuffle_playlist_first)) },
                    description = { Text(stringResource(R.string.shuffle_playlist_first_desc)) },
                    trailingContent = {
                        Switch(
                            checked = shufflePlaylistFirst,
                            onCheckedChange = onShufflePlaylistFirstChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (shufflePlaylistFirst) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onShufflePlaylistFirstChange(!shufflePlaylistFirst) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.queue_music),
                    title = { Text(stringResource(R.string.prevent_duplicate_tracks_in_queue)) },
                    description = { Text(stringResource(R.string.prevent_duplicate_tracks_in_queue_desc)) },
                    trailingContent = {
                        Switch(
                            checked = preventDuplicateTracksInQueue,
                            onCheckedChange = onPreventDuplicateTracksInQueueChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (preventDuplicateTracksInQueue) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onPreventDuplicateTracksInQueueChange(!preventDuplicateTracksInQueue) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.skip_next),
                    title = { Text(stringResource(R.string.auto_skip_next_on_error)) },
                    description = { Text(stringResource(R.string.auto_skip_next_on_error_desc)) },
                    trailingContent = {
                        Switch(
                            checked = autoSkipNextOnError,
                            onCheckedChange = onAutoSkipNextOnErrorChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (autoSkipNextOnError) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onAutoSkipNextOnErrorChange(!autoSkipNextOnError) }
                )
            )
        )

        Spacer(modifier = Modifier.height(27.dp))

        Material3SettingsGroup(
            title = stringResource(R.string.misc),
            items = listOf(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.clear_all),
                    title = { Text(stringResource(R.string.stop_music_on_task_clear)) },
                    trailingContent = {
                        Switch(
                            checked = stopMusicOnTaskClear,
                            onCheckedChange = onStopMusicOnTaskClearChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (stopMusicOnTaskClear) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onStopMusicOnTaskClearChange(!stopMusicOnTaskClear) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.volume_off_pause),
                    title = { Text(stringResource(R.string.pause_music_when_media_is_muted)) },
                    trailingContent = {
                        Switch(
                            checked = pauseOnMute,
                            onCheckedChange = onPauseOnMuteChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (pauseOnMute) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onPauseOnMuteChange(!pauseOnMute) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.bluetooth),
                    title = { Text(stringResource(R.string.resume_on_bluetooth_connect)) },
                    trailingContent = {
                        Switch(
                            checked = resumeOnBluetoothConnect,
                            onCheckedChange = onResumeOnBluetoothConnectChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (resumeOnBluetoothConnect) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onResumeOnBluetoothConnectChange(!resumeOnBluetoothConnect) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.screenshot),
                    title = { Text(stringResource(R.string.keep_screen_on_when_player_is_expanded)) },
                    trailingContent = {
                        Switch(
                            checked = keepScreenOn,
                            onCheckedChange = onKeepScreenOnChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (keepScreenOn) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onKeepScreenOnChange(!keepScreenOn) }
                )
            )
        )
        Spacer(modifier = Modifier.height(16.dp))
    }

    SargamTopAppBar(
        title = stringResource(R.string.player_and_audio),
        onNavigateUp = navController::navigateUp,
        onNavigateUpLongClick = navController::backToMain,
    )
}
