/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.text.format.Formatter
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.MediaInfo
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.LoudnessLevel
import com.metrolist.music.constants.LoudnessLevelKey
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.component.shimmer.ShimmerHost
import com.metrolist.music.ui.component.shimmer.TextPlaceholder
import com.metrolist.music.utils.AudioContainerHeaderParser
import com.metrolist.music.utils.AudioDeviceHelper
import com.metrolist.music.utils.AudioOutputDeviceInfo
import com.metrolist.music.utils.AudioQualityHelper
import com.metrolist.music.utils.AudioQualityInfo
import com.metrolist.music.utils.LocalAudioRoomSync
import com.metrolist.music.utils.SourceAudioMetadata
import com.metrolist.music.utils.cipher.CipherDeobfuscator
import com.metrolist.music.utils.cipher.PlayerDatesStore
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.flow.MutableStateFlow

internal data class MediaInfoRow(
    val label: String,
    val value: String?,
    @DrawableRes val iconRes: Int,
)

internal fun isLocalMediaTrack(
    videoId: String,
    song: Song?,
    format: FormatEntity?,
): Boolean {
    if (videoId.startsWith(LocalAudioRoomSync.LOCAL_ID_PREFIX)) return true
    if (song?.song?.isLocal == true) return true
    @Suppress("DEPRECATION")
    val playbackUrl = format?.playbackUrl.orEmpty()
    return playbackUrl.startsWith("content://") || playbackUrl.startsWith("file://")
}

internal fun shouldShowMediaInfoContent(
    isLocalTrack: Boolean,
    youTubeInfo: MediaInfo?,
): Boolean = isLocalTrack || youTubeInfo != null

internal fun formatChannelCountLabel(channels: Int?): String? =
    when (channels) {
        null -> null
        1 -> "1 (Mono)"
        2 -> "2 (Stereo)"
        else -> if (channels > 0) "$channels ch" else null
    }

internal fun resolveEffectiveQualityInfo(
    trackId: String,
    format: FormatEntity?,
    parsedHeader: AudioContainerHeaderParser.ParsedHeaderMetadata?,
    isEqActive: Boolean = false,
    isNormalizationActive: Boolean = false,
    isDspActive: Boolean = false,
): AudioQualityInfo {
    val effectiveMimeType = format?.mimeType ?: parsedHeader?.formatName?.let { "audio/${it.lowercase()}" }
    val effectiveCodec = when {
        parsedHeader?.isLossless == true && parsedHeader.formatName.equals("WAV", ignoreCase = true) -> {
            parsedHeader.bitsPerSample?.takeIf { it > 0 }?.let { "pcm_s${it}le" } ?: "pcm"
        }
        !format?.codecs.isNullOrBlank() -> format.codecs
        else -> parsedHeader?.formatName
    }
    val effectiveSampleRate = parsedHeader?.sampleRate ?: format?.sampleRate?.takeIf { it > 0 }
    val effectiveBitrate = format?.bitrate?.takeIf { it > 0 }

    return AudioQualityHelper.classifySourceAudioForTrack(
        trackMediaId = trackId,
        formatMimeType = effectiveMimeType,
        formatCodec = effectiveCodec,
        formatBitrate = effectiveBitrate,
        formatSampleRate = effectiveSampleRate,
        formatEntityId = format?.id ?: trackId.takeIf { parsedHeader != null },
        bitsPerSample = parsedHeader?.bitsPerSample,
        isEqActive = isEqActive,
        isNormalizationActive = isNormalizationActive,
        isDspActive = isDspActive,
    )
}

internal fun buildLocalMediaInfoRows(
    format: FormatEntity?,
    parsedHeader: AudioContainerHeaderParser.ParsedHeaderMetadata?,
    qualityInfo: AudioQualityInfo,
    mimeTypeLabel: String,
    codecsLabel: String,
    sampleRateLabel: String,
    bitrateLabel: String,
    volumeLabel: String,
    fileSizeLabel: String,
    volumePercent: Int?,
    formattedFileSize: String?,
    notApplicableLabel: String,
): List<MediaInfoRow> = buildList {
    add(MediaInfoRow("Audio Quality", qualityInfo.category.label, R.drawable.key))

    val containerName = parsedHeader?.formatName
        ?: format?.codecs?.takeIf { it.isNotBlank() }
        ?: format?.mimeType
    add(MediaInfoRow("Container / Format", containerName ?: notApplicableLabel, R.drawable.info))

    add(MediaInfoRow(mimeTypeLabel, format?.mimeType, R.drawable.radio))
    add(MediaInfoRow(codecsLabel, format?.codecs, R.drawable.gradient))

    val effectiveSampleRate = parsedHeader?.sampleRate ?: format?.sampleRate?.takeIf { it > 0 }
    add(
        MediaInfoRow(
            sampleRateLabel,
            effectiveSampleRate?.let { "$it Hz" } ?: notApplicableLabel,
            R.drawable.volume_up,
        ),
    )

    val effectiveSourceBits = parsedHeader?.bitsPerSample ?: run {
        val lowerCodec = format?.codecs?.lowercase().orEmpty()
        when {
            lowerCodec.contains("s24le") || lowerCodec.contains("24-bit") || lowerCodec.contains("flac24") || lowerCodec.contains("pcm_s24") || lowerCodec.contains("alac24") -> 24
            lowerCodec.contains("s16le") || lowerCodec.contains("16-bit") || lowerCodec.contains("flac16") || lowerCodec.contains("pcm_s16") || lowerCodec.contains("alac16") -> 16
            lowerCodec.contains("s32le") || lowerCodec.contains("32-bit") || lowerCodec.contains("flac32") || lowerCodec.contains("pcm_s32") || lowerCodec.contains("pcm_f32") || lowerCodec.contains("alac32") -> 32
            lowerCodec.contains("s20le") || lowerCodec.contains("20-bit") || lowerCodec.contains("flac20") || lowerCodec.contains("pcm_s20") || lowerCodec.contains("alac20") -> 20
            lowerCodec.contains("8-bit") || lowerCodec.contains("flac8") || lowerCodec.contains("pcm_s8") || lowerCodec.contains("pcm_u8") -> 8
            else -> null
        }
    }
    if (effectiveSourceBits != null) {
        add(MediaInfoRow("Source Bit Depth", "$effectiveSourceBits-bit", R.drawable.volume_up))
    }

    formatChannelCountLabel(parsedHeader?.channels)?.let { channelText ->
        add(MediaInfoRow("Channels", channelText, R.drawable.radio))
    }

    format?.bitrate?.takeIf { it > 0 }?.let { validBitrate ->
        add(MediaInfoRow(bitrateLabel, "${validBitrate / 1000} Kbps", R.drawable.contrast))
    }

    if (volumePercent != null) {
        add(MediaInfoRow(volumeLabel, "$volumePercent%", R.drawable.volume_mute))
    }

    if (formattedFileSize != null) {
        add(MediaInfoRow(fileSizeLabel, formattedFileSize, R.drawable.content_copy))
    }
}

internal fun formatOutputDeviceDescription(info: AudioOutputDeviceInfo): String =
    if (!info.isRouteConfirmed || info.deviceName == info.deviceTypeLabel) {
        info.deviceName
    } else {
        "${info.deviceName} (${info.deviceTypeLabel})"
    }

@Composable
fun getLoudnessLevelLabel(loudnessLevel: LoudnessLevel): String {
    return when (loudnessLevel) {
        LoudnessLevel.AGGRESSIVE -> stringResource(R.string.loudness_level_aggressive)
        LoudnessLevel.LOUD -> stringResource(R.string.loudness_level_loud)
        LoudnessLevel.BALANCED -> stringResource(R.string.loudness_level_balanced)
        LoudnessLevel.QUIET -> stringResource(R.string.loudness_level_quiet)
    }
}

@Composable
fun ShowMediaInfo(videoId: String) {
    if (videoId.isBlank() || videoId.isEmpty()) return

    val windowInsets = WindowInsets.systemBars

    var info by remember(videoId) {
        mutableStateOf<MediaInfo?>(null)
    }

    val database = LocalDatabase.current
    var song by remember(videoId) { mutableStateOf<Song?>(null) }

    var currentFormat by remember(videoId) { mutableStateOf<FormatEntity?>(null) }

    val playerConnection = LocalPlayerConnection.current
    val currentStreamClient by playerConnection?.currentStreamClient?.collectAsState() ?: remember { mutableStateOf(null) }
    val currentPlayingId by playerConnection?.mediaMetadata?.collectAsState() ?: remember { mutableStateOf(null) }
    val pipelineStatusFlow = remember(playerConnection) {
        playerConnection?.service?.audioPipelineStatus ?: MutableStateFlow(null)
    }
    val pipelineStatus by pipelineStatusFlow.collectAsState()
    val confirmedRoutedDeviceFlow = remember(playerConnection) {
        playerConnection?.service?.activeRoutedAudioDevice ?: MutableStateFlow(null)
    }
    val confirmedRoutedDevice by confirmedRoutedDeviceFlow.collectAsState()
    val context = LocalContext.current
    var audioDeviceChangeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val callback = if (audioManager != null) {
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    audioDeviceChangeTick++
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    audioDeviceChangeTick++
                }
            }.also { audioManager.registerAudioDeviceCallback(it, null) }
        } else {
            null
        }
        onDispose {
            callback?.let { audioManager?.unregisterAudioDeviceCallback(it) }
        }
    }

    val loudnessLevel by rememberEnumPreference(
        LoudnessLevelKey,
        defaultValue = LoudnessLevel.BALANCED
    )

    val targetLufs: Float = loudnessLevel.targetLufs

    val isLocalById = remember(videoId) {
        videoId.startsWith(LocalAudioRoomSync.LOCAL_ID_PREFIX)
    }

    LaunchedEffect(videoId, isLocalById) {
        info = if (isLocalById) {
            null
        } else {
            YouTube.getMediaInfo(videoId).getOrNull()
        }
    }

    LaunchedEffect(videoId) {
        database.song(videoId).collect {
            song = it
        }
    }

    LaunchedEffect(videoId) {
        database.format(videoId).collect {
            currentFormat = it
        }
    }

    val isLocalTrack = remember(videoId, song, currentFormat) {
        isLocalMediaTrack(videoId = videoId, song = song, format = currentFormat)
    }

    @Suppress("DEPRECATION")
    val playbackUrl = currentFormat?.playbackUrl
    var parsedHeader by remember(playbackUrl) {
        mutableStateOf<AudioContainerHeaderParser.ParsedHeaderMetadata?>(null)
    }

    LaunchedEffect(playbackUrl) {
        val url = playbackUrl.orEmpty()
        parsedHeader = if (url.startsWith("content://") || url.startsWith("file://")) {
            runCatching {
                AudioContainerHeaderParser.parseUriHeader(context, url.toUri())
            }.getOrNull()
        } else {
            null
        }
    }

    LazyColumn(
        state = rememberLazyListState(),
        modifier = Modifier
            .padding(
                windowInsets
                    .asPaddingValues()
            )
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (shouldShowMediaInfoContent(isLocalTrack = isLocalTrack, youTubeInfo = info)) {
            item(contentType = "MediaDetails") {
                Column {
                    val baseRows = buildList {
                        add(
                            MediaInfoRow(
                                label = stringResource(R.string.song_title),
                                value = song?.song?.title ?: info?.title,
                                iconRes = R.drawable.music_note,
                            ),
                        )
                        add(
                            MediaInfoRow(
                                label = stringResource(R.string.song_artists),
                                value = song?.artists?.joinToString { it.name }?.takeIf { it.isNotBlank() } ?: info?.author,
                                iconRes = R.drawable.person,
                            ),
                        )
                        if (isLocalTrack && !song?.song?.albumName.isNullOrBlank()) {
                            add(
                                MediaInfoRow(
                                    label = "Album",
                                    value = song?.song?.albumName,
                                    iconRes = R.drawable.album,
                                ),
                            )
                        }
                        add(
                            MediaInfoRow(
                                label = stringResource(R.string.media_id),
                                value = song?.id ?: info?.videoId ?: videoId,
                                iconRes = R.drawable.media3_icon_bookmark_filled,
                            ),
                        )
                    }

                    val notApplicable = stringResource(R.string.not_applicable)
                    val isThisTrackPlaying = currentPlayingId?.id == videoId
                    val activePipeline = if (isThisTrackPlaying) pipelineStatus else null
                    val isEqActive = activePipeline != null &&
                        !activePipeline.isDirectBypassEnabled &&
                        ("EQ" in activePipeline.activeDspNames || "AutoEQ" in activePipeline.activeDspNames)
                    val isNormalizationActive = activePipeline != null &&
                        !activePipeline.isDirectBypassEnabled &&
                        ("Normalization" in activePipeline.activeDspNames || "ReplayGain" in activePipeline.activeDspNames)
                    val isDspActive = activePipeline?.isAnyDspActive == true

                    val qualityInfo = remember(
                        videoId,
                        currentFormat,
                        parsedHeader,
                        isThisTrackPlaying,
                        isEqActive,
                        isNormalizationActive,
                        isDspActive,
                    ) {
                        resolveEffectiveQualityInfo(
                            trackId = videoId,
                            format = currentFormat,
                            parsedHeader = parsedHeader,
                            isEqActive = isEqActive,
                            isNormalizationActive = isNormalizationActive,
                            isDspActive = isDspActive,
                        )
                    }

                    val infoRows: List<MediaInfoRow> = if (isLocalTrack) {
                        val volumePercent = if (playerConnection != null) {
                            (playerConnection.player.volume * 100).toInt()
                        } else {
                            null
                        }
                        val formattedFileSize = currentFormat?.contentLength?.takeIf { it > 0 }?.let {
                            Formatter.formatShortFileSize(context, it)
                        }
                        buildLocalMediaInfoRows(
                            format = currentFormat,
                            parsedHeader = parsedHeader,
                            qualityInfo = qualityInfo,
                            mimeTypeLabel = stringResource(R.string.mime_type),
                            codecsLabel = stringResource(R.string.codecs),
                            sampleRateLabel = stringResource(R.string.sample_rate),
                            bitrateLabel = stringResource(R.string.bitrate),
                            volumeLabel = stringResource(R.string.volume),
                            fileSizeLabel = stringResource(R.string.file_size),
                            volumePercent = volumePercent,
                            formattedFileSize = formattedFileSize,
                            notApplicableLabel = notApplicable,
                        )
                    } else if (currentFormat != null) {
                        // Player hash + cipher support date apply only to deciphered web clients;
                        // direct-URL clients (VISIONOS/ANDROID_VR/IOS) never run the cipher.
                        val isWebStream = currentStreamClient in setOf("WEB_REMIX", "WEB_CREATOR", "TVHTML5", "WEB")
                        val playerHash = if (isWebStream) CipherDeobfuscator.lastUsedPlayerHash else null
                        val measuredLufs: Double? = currentFormat?.perceptualLoudnessDb ?: currentFormat?.loudnessDb?.let {
                            it + LoudnessLevel.AGGRESSIVE.targetLufs
                        }
                        val sourceMetadata = SourceAudioMetadata(
                            mimeType = currentFormat?.mimeType,
                            codec = currentFormat?.codecs,
                            bitrate = currentFormat?.bitrate,
                            sampleRate = parsedHeader?.sampleRate ?: currentFormat?.sampleRate,
                            bitsPerSample = parsedHeader?.bitsPerSample,
                        )

                        buildList {
                            add(MediaInfoRow(stringResource(R.string.views), info?.viewCount?.let(::numberFormatter).orEmpty(), R.drawable.media3_icon_feed))
                            add(MediaInfoRow(stringResource(R.string.likes), info?.like?.let(::numberFormatter).orEmpty(), R.drawable.media3_icon_thumb_up_unfilled))
                            add(MediaInfoRow(stringResource(R.string.dislikes), info?.dislike?.let(::numberFormatter).orEmpty(), R.drawable.media3_icon_thumb_down_unfilled))
                            add(MediaInfoRow("Audio Quality", qualityInfo.category.label, R.drawable.key))
                            add(MediaInfoRow("Itag", currentFormat?.itag?.toString(), R.drawable.play))
                            add(MediaInfoRow(stringResource(R.string.stream_client), currentStreamClient, R.drawable.lock))
                            add(
                                MediaInfoRow(
                                    stringResource(R.string.format_player_hash),
                                    if (isWebStream) playerHash else notApplicable,
                                    R.drawable.key_vertical,
                                ),
                            )
                            add(
                                MediaInfoRow(
                                    stringResource(R.string.format_cipher_support_added),
                                    if (isWebStream) PlayerDatesStore.get(playerHash) else notApplicable,
                                    R.drawable.info,
                                ),
                            )
                            add(MediaInfoRow(stringResource(R.string.mime_type), currentFormat?.mimeType, R.drawable.radio))
                            add(MediaInfoRow(stringResource(R.string.codecs), currentFormat?.codecs, R.drawable.gradient))
                            add(MediaInfoRow(stringResource(R.string.bitrate), currentFormat?.bitrate?.let { "${it / 1000} Kbps" }, R.drawable.contrast))
                            add(MediaInfoRow(stringResource(R.string.sample_rate), currentFormat?.sampleRate?.let { "$it Hz" }, R.drawable.volume_up))
                            if (sourceMetadata.bitsPerSample != null) {
                                add(MediaInfoRow("Source Bit Depth", "${sourceMetadata.bitsPerSample}-bit", R.drawable.volume_up))
                            }
                            add(
                                MediaInfoRow(
                                    stringResource(R.string.loudness),
                                    measuredLufs?.let {
                                        String.format(LocalLocale.current.platformLocale, "%.2f dB", it - targetLufs)
                                    },
                                    R.drawable.volume_up,
                                ),
                            )
                            add(MediaInfoRow(stringResource(R.string.loudness_level), getLoudnessLevelLabel(loudnessLevel), R.drawable.volume_up))
                            add(
                                MediaInfoRow(
                                    stringResource(R.string.volume),
                                    if (playerConnection != null) "${(playerConnection.player.volume * 100).toInt()}%" else null,
                                    R.drawable.volume_mute,
                                ),
                            )
                            add(
                                MediaInfoRow(
                                    stringResource(R.string.file_size),
                                    currentFormat?.contentLength?.let {
                                        Formatter.formatShortFileSize(context, it)
                                    },
                                    R.drawable.content_copy,
                                ),
                            )
                        }
                    } else {
                        emptyList()
                    }

                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

                    val cardsBaseList = baseRows.map { row ->
                        val displayText = row.value ?: stringResource(R.string.unknown)
                        Material3SettingsItem(
                            title = { Text(row.label) },
                            description = { Text(displayText) },
                            icon = painterResource(row.iconRes),
                            onClick = {
                                cm.setPrimaryClip(ClipData.newPlainText("text", displayText))
                                Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                            },
                        )
                    }

                    val cardsExtendedList = infoRows.map { row ->
                        val displayText = row.value ?: stringResource(R.string.unknown)
                        Material3SettingsItem(
                            title = { Text(row.label) },
                            description = { Text(displayText) },
                            icon = painterResource(row.iconRes),
                            onClick = {
                                cm.setPrimaryClip(ClipData.newPlainText("text", displayText))
                                Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                            },
                        )
                    }

                    Material3SettingsGroup(
                        title = stringResource(R.string.general),
                        items = cardsBaseList
                    )

                    if (cardsExtendedList.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))

                        Material3SettingsGroup(
                            title = stringResource(R.string.information),
                            items = cardsExtendedList
                        )
                    }

                    val audioDeviceInfo = remember(confirmedRoutedDevice, audioDeviceChangeTick, context) {
                        AudioDeviceHelper.getActiveOutputDeviceInfo(
                            context = context,
                            confirmedActiveDevice = confirmedRoutedDevice,
                        )
                    }
                    val pipelineDescription = pipelineStatus?.summaryText
                        ?: "Actual output format not exposed by Android"
                    if (audioDeviceInfo != null) {
                        val deviceItems = listOf(
                            Material3SettingsItem(
                                title = { Text("Output Device") },
                                description = { Text(formatOutputDeviceDescription(audioDeviceInfo)) },
                                icon = painterResource(if (audioDeviceInfo.isUsbDac) R.drawable.volume_up else R.drawable.radio),
                                onClick = {}
                            ),
                            Material3SettingsItem(
                                title = { Text("Device Supported Sample Rates") },
                                description = { Text(audioDeviceInfo.supportedSampleRatesLabel) },
                                icon = painterResource(R.drawable.info),
                                onClick = {}
                            ),
                            Material3SettingsItem(
                                title = { Text("Output Pipeline Status") },
                                description = { Text(pipelineDescription) },
                                icon = painterResource(R.drawable.contrast),
                                onClick = {}
                            )
                        )

                        Spacer(Modifier.height(8.dp))

                        Material3SettingsGroup(
                            title = "Output Device",
                            items = deviceItems
                        )
                    } else if (pipelineStatus != null) {
                        Spacer(Modifier.height(8.dp))

                        Material3SettingsGroup(
                            title = "Output Pipeline",
                            items = listOf(
                                Material3SettingsItem(
                                    title = { Text("Output Pipeline Status") },
                                    description = { Text(pipelineDescription) },
                                    icon = painterResource(R.drawable.contrast),
                                    onClick = {}
                                )
                            )
                        )
                    }

                    val descriptionText = info?.description
                    if (!isLocalTrack || !descriptionText.isNullOrBlank()) {
                        val finalDescription = descriptionText ?: stringResource(R.string.unknown)
                        Spacer(Modifier.height(8.dp))

                        Material3SettingsGroup(
                            title = stringResource(R.string.description),
                            items = listOf(
                                Material3SettingsItem(
                                    title = { Text(stringResource(R.string.description)) },
                                    description = { Text(finalDescription) },
                                    onClick = {
                                        cm.setPrimaryClip(ClipData.newPlainText("text", finalDescription))
                                        Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                                    }
                                )
                            )
                        )
                    }
                }
            }
        } else {
            item(contentType = "MediaInfoLoader") {
                ShimmerHost {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(all = 16.dp)
                    ) {
                        TextPlaceholder()
                    }
                }
            }
        }
    }
}