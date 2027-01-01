/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import com.metrolist.music.ui.component.SargamGlassSheetDefaults
import com.metrolist.music.ui.component.SargamTopAppBar
import com.metrolist.music.ui.theme.SargamAquaGlow
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.ui.theme.liquidGlassCard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.imageLoader
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalDownloadUtil
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.EnableSongCacheKey
import com.metrolist.music.constants.MaxImageCacheSizeKey
import com.metrolist.music.constants.MaxSongCacheSizeKey
import com.metrolist.music.extensions.tryOrNull
import com.metrolist.music.ui.component.ActionPromptDialog
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import android.text.format.Formatter
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalCoilApi::class, ExperimentalMaterial3Api::class, DelicateCoilApi::class)
@Composable
fun StorageSettings(
    navController: NavController
) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val downloadUtil = LocalDownloadUtil.current
    val imageDiskCache = context.imageLoader.diskCache
    val service = LocalPlayerConnection.current?.service
    val playerCache = service?.playerCache
    val downloadCache = service?.downloadCache
    val cacheAvailability =
        remember(imageDiskCache, playerCache, downloadCache) {
            resolveStorageCacheAvailability(
                hasImageDiskCache = imageDiskCache != null,
                hasPlayerCache = playerCache != null,
                hasDownloadCache = downloadCache != null,
            )
        }

    val coroutineScope = rememberCoroutineScope()
    val songCacheString = stringResource(R.string.song_cache).lowercase()
    val imageCacheString = stringResource(R.string.image_cache).lowercase()
    val (maxImageCacheSize, onMaxImageCacheSizeChange) = rememberPreference(
        key = MaxImageCacheSizeKey,
        defaultValue = 512
    )
    val (maxSongCacheSize, onMaxSongCacheSizeChange) = rememberPreference(
        key = MaxSongCacheSizeKey,
        defaultValue = 1024
    )
    val (enableSongCache, onEnableSongCacheChange) = rememberPreference(
        key = EnableSongCacheKey,
        defaultValue = true
    )

    var clearDownloads by remember { mutableStateOf(false) }
    var clearCacheDialog by remember { mutableStateOf(false) }
    var clearImageCacheDialog by remember { mutableStateOf(false) }

    // State for the confirmation dialog
    var showCacheWarningDialog by remember { mutableStateOf(false) }
    var cacheType by remember { mutableStateOf("") }
    var cacheUsage by remember { mutableLongStateOf(0L) }
    var onConfirmAction by remember { mutableStateOf<() -> Unit>({}) }

    var imageCacheSize by remember {
        mutableLongStateOf(tryOrNull { imageDiskCache?.size } ?: 0L)
    }
    var playerCacheSize by remember {
        mutableLongStateOf(tryOrNull { playerCache?.cacheSpace } ?: 0L)
    }
    var downloadCacheSize by remember {
        mutableLongStateOf(tryOrNull { downloadCache?.cacheSpace } ?: 0L)
    }
    val imageCacheProgress by animateFloatAsState(
        targetValue =
            if (maxImageCacheSize > 0) {
                (imageCacheSize.toFloat() / (maxImageCacheSize * 1024 * 1024L)).coerceIn(0f, 1f)
            } else {
                0f
            },
        label = "imageCacheProgress",
    )
    val playerCacheProgress by animateFloatAsState(
        targetValue =
            if (maxSongCacheSize > 0) {
                (playerCacheSize.toFloat() / (maxSongCacheSize * 1024 * 1024L)).coerceIn(0f, 1f)
            } else {
                0f
            },
        label = "playerCacheProgress",
    )

    LaunchedEffect(maxImageCacheSize, imageDiskCache) {
        SingletonImageLoader.reset()
        if (maxImageCacheSize == 0 && imageDiskCache != null) {
            coroutineScope.launch(Dispatchers.IO) {
                tryOrNull { imageDiskCache.clear() }
            }
        }
    }
    LaunchedEffect(maxSongCacheSize) {
        if (maxSongCacheSize == 0) {
            coroutineScope.launch(Dispatchers.IO) {
                downloadUtil.clearPlayerCacheForCurrentUser()
            }
        }
    }

    LaunchedEffect(imageDiskCache) {
        val cache = imageDiskCache
        if (cache == null) {
            imageCacheSize = 0L
            return@LaunchedEffect
        }
        while (isActive) {
            delay(500)
            imageCacheSize = tryOrNull { cache.size } ?: 0L
        }
    }
    LaunchedEffect(playerCache) {
        val cache = playerCache
        if (cache == null) {
            playerCacheSize = 0L
            return@LaunchedEffect
        }
        while (isActive) {
            delay(500)
            playerCacheSize = tryOrNull { cache.cacheSpace } ?: 0L
        }
    }
    LaunchedEffect(downloadCache) {
        val cache = downloadCache
        if (cache == null) {
            downloadCacheSize = 0L
            return@LaunchedEffect
        }
        while (isActive) {
            delay(500)
            downloadCacheSize = tryOrNull { cache.cacheSpace } ?: 0L
        }
    }

    if (clearDownloads) {
        ActionPromptDialog(
            title = stringResource(R.string.clear_all_downloads),
            onDismiss = { clearDownloads = false },
            onConfirm = {
                coroutineScope.launch(Dispatchers.IO) {
                    downloadUtil.clearCurrentUserDownloads()
                }
                clearDownloads = false
            },
            onCancel = { clearDownloads = false },
            content = {
                Text(text = stringResource(R.string.clear_downloads_dialog))
            },
        )
    }
    if (clearCacheDialog) {
        ActionPromptDialog(
            title = stringResource(R.string.clear_song_cache),
            onDismiss = { clearCacheDialog = false },
            onConfirm = {
                coroutineScope.launch(Dispatchers.IO) {
                    downloadUtil.clearPlayerCacheForCurrentUser()
                }
                clearCacheDialog = false
            },
            onCancel = { clearCacheDialog = false },
            content = {
                Text(text = stringResource(R.string.clear_song_cache_dialog))
            },
        )
    }
    if (clearImageCacheDialog) {
        ActionPromptDialog(
            title = stringResource(R.string.clear_image_cache),
            onDismiss = { clearImageCacheDialog = false },
            onConfirm = {
                coroutineScope.launch(Dispatchers.IO) {
                    val urlsToPreserve = mutableSetOf<String>()
                    val downloadedSongs =
                        try {
                            database.downloadedSongsByNameAsc().first()
                        } catch (e: Exception) {
                            emptyList()
                        }
                    downloadedSongs.forEach { song ->
                        song.song.thumbnailUrl?.let { urlsToPreserve.add(it.encodeUtf8().sha256().hex()) }
                        song.album?.thumbnailUrl?.let { urlsToPreserve.add(it.encodeUtf8().sha256().hex()) }
                    }
                    val diskCache = imageDiskCache
                    if (diskCache != null) {
                        val directory = diskCache.directory.toFile()
                        if (directory.exists() && directory.isDirectory) {
                            directory.listFiles()?.forEach { file ->
                                if (file.isFile && !file.name.startsWith("journal")) {
                                    val isPreserved = urlsToPreserve.any { hash -> file.name.startsWith(hash) }
                                    if (!isPreserved) {
                                        file.delete()
                                    }
                                }
                            }
                        }
                        tryOrNull { diskCache.clear() }
                    }
                }
                clearImageCacheDialog = false
            },
            onCancel = { clearImageCacheDialog = false },
            content = {
                Text(text = stringResource(R.string.clear_image_cache_dialog))
            },
        )
    }

    // Confirmation Dialog
    if (showCacheWarningDialog) {
        AlertDialog(
            onDismissRequest = { showCacheWarningDialog = false },
            containerColor = SargamGlassSheetDefaults.containerColor(),
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 0.dp,
            title = { Text(stringResource(R.string.cache_size_warning_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.cache_size_warning_message,
                        Formatter.formatShortFileSize(context, cacheUsage),
                        cacheType,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConfirmAction()
                        showCacheWarningDialog = false
                    },
                ) {
                    Text(
                        stringResource(R.string.cache_size_warning_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showCacheWarningDialog = false }) {
                    Text(stringResource(id = android.R.string.cancel))
                }
            },
        )
    }

    Column(
        Modifier
            .windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                ),
            ).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(
            Modifier.windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Top,
                ),
            ),
        )
        StorageBreakdownCard(
            downloadBytes = downloadCacheSize,
            songCacheBytes = playerCacheSize,
            imageCacheBytes = imageCacheSize,
            canClearTemp = cacheAvailability.hasPlayerCache || cacheAvailability.hasImageDiskCache,
            onClearTempCaches = {
                cacheType = "$songCacheString & $imageCacheString"
                cacheUsage = playerCacheSize + imageCacheSize
                onConfirmAction = {
                    coroutineScope.launch(Dispatchers.IO) {
                        if (cacheAvailability.hasPlayerCache) {
                            downloadUtil.clearPlayerCacheForCurrentUser()
                        }
                        if (cacheAvailability.hasImageDiskCache) {
                            val urlsToPreserve = mutableSetOf<String>()
                            val downloadedSongs =
                                try {
                                    database.downloadedSongsByNameAsc().first()
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            downloadedSongs.forEach { song ->
                                song.song.thumbnailUrl?.let { urlsToPreserve.add(it.encodeUtf8().sha256().hex()) }
                                song.album?.thumbnailUrl?.let { urlsToPreserve.add(it.encodeUtf8().sha256().hex()) }
                            }
                            val diskCache = imageDiskCache
                            if (diskCache != null) {
                                val directory = diskCache.directory.toFile()
                                if (directory.exists() && directory.isDirectory) {
                                    directory.listFiles()?.forEach { file ->
                                        if (file.isFile && !file.name.startsWith("journal")) {
                                            val isPreserved = urlsToPreserve.any { hash -> file.name.startsWith(hash) }
                                            if (!isPreserved) file.delete()
                                        }
                                    }
                                }
                                tryOrNull { diskCache.clear() }
                            }
                        }
                    }
                }
                showCacheWarningDialog = true
            },
            modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
        )
        Material3SettingsGroup(
            title = stringResource(R.string.storage),
            items =
                listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.storage),
                        title = { Text(stringResource(R.string.downloaded_songs)) },
                        description = {
                            Text(
                                text =
                                    if (cacheAvailability.hasDownloadCache) {
                                        Formatter.formatShortFileSize(context, downloadCacheSize)
                                    } else {
                                        stringResource(R.string.service_unavailable)
                                    },
                            )
                        },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.clear_all),
                        title = { Text(stringResource(R.string.clear_all_downloads)) },
                        onClick = {
                            clearDownloads = true
                        },
                    ),
                ),
        )

        Material3SettingsGroup(
            title = stringResource(R.string.song_cache),
            items = listOf(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.cached),
                    title = { Text(stringResource(R.string.enable_song_cache)) },
                    description = { Text(stringResource(R.string.enable_song_cache_desc)) },
                    trailingContent = {
                        Switch(
                            checked = enableSongCache,
                            onCheckedChange = onEnableSongCacheChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (enableSongCache) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    onClick = { onEnableSongCacheChange(!enableSongCache) }
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.cached),
                    title = { Text(stringResource(R.string.max_song_cache_size)) },
                    enabled = enableSongCache,
                    description = {
                        val songCacheValues =
                            remember { listOf(0, 128, 256, 512, 1024, 2048, 4096, 8192, -1) }
                        val songSliderIndex =
                            songCacheValues.indexOf(maxSongCacheSize).let { if (it >= 0) it else 0 }
                        Column {
                            Text(
                                text = when (maxSongCacheSize) {
                                    0 -> stringResource(R.string.disable)
                                    -1 -> stringResource(R.string.unlimited)
                                    else -> Formatter.formatShortFileSize(context, maxSongCacheSize * 1024 * 1024L)
                                }
                            )
                            Slider(
                                value = songSliderIndex.toFloat(),
                                enabled = enableSongCache,
                                onValueChange = {
                                    val clampedIndex = it.roundToInt().coerceIn(0, songCacheValues.lastIndex)
                                    val newValue = songCacheValues[clampedIndex]
                                    val newLimitInBytes = if (newValue == -1) {
                                        Long.MAX_VALUE
                                    } else {
                                        newValue * 1024 * 1024L
                                    }

                                    if (cacheAvailability.hasPlayerCache && newLimitInBytes < playerCacheSize) {
                                        cacheUsage = playerCacheSize
                                        cacheType = songCacheString
                                        onConfirmAction = { onMaxSongCacheSizeChange(newValue) }
                                        showCacheWarningDialog = true
                                    } else {
                                        onMaxSongCacheSizeChange(newValue)
                                    }
                                },
                                steps = songCacheValues.size - 2,
                                valueRange = 0f..(songCacheValues.size - 1).toFloat(),
                            )
                            LinearProgressIndicator(
                                progress = { playerCacheProgress },
                                modifier = Modifier.fillMaxWidth(),
                                strokeCap = StrokeCap.Round,
                            )
                            Spacer(modifier = Modifier.padding(2.dp))
                            Text(
                                text =
                                    when {
                                        !cacheAvailability.hasPlayerCache ->
                                            stringResource(R.string.service_unavailable)
                                        maxSongCacheSize == -1 ->
                                            Formatter.formatShortFileSize(context, playerCacheSize)
                                        else ->
                                            "${Formatter.formatShortFileSize(context, playerCacheSize)} / ${
                                                Formatter.formatShortFileSize(
                                                    context,
                                                    maxSongCacheSize * 1024 * 1024L,
                                                )
                                            }"
                                    },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    },
                ),
                Material3SettingsItem(
                    icon = painterResource(R.drawable.clear_all),
                    title = { Text(stringResource(R.string.clear_song_cache)) },
                    onClick = {
                        clearCacheDialog = true
                    },
                ),
            ),
        )

        Material3SettingsGroup(
            title = stringResource(R.string.image_cache),
            items =
                listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.manage_search),
                        title = { Text(stringResource(R.string.max_image_cache_size)) },
                        description = {
                            val imageCacheValues =
                                remember { listOf(0, 128, 256, 512, 1024, 2048, 4096, 8192) }
                            val imageSliderIndex =
                                imageCacheValues.indexOf(maxImageCacheSize).let { if (it >= 0) it else 0 }
                            Column {
                                Text(
                                    text =
                                        when (maxImageCacheSize) {
                                            0 -> stringResource(R.string.disable)
                                            else -> Formatter.formatShortFileSize(context, maxImageCacheSize * 1024 * 1024L)
                                        },
                                )
                                Slider(
                                    value = imageSliderIndex.toFloat(),
                                    onValueChange = {
                                        val clampedIndex = it.roundToInt().coerceIn(0, imageCacheValues.lastIndex)
                                        val newValue = imageCacheValues[clampedIndex]
                                        val newLimitInBytes = newValue * 1024 * 1024L

                                        if (cacheAvailability.hasImageDiskCache && newLimitInBytes < imageCacheSize) {
                                            cacheUsage = imageCacheSize
                                            cacheType = imageCacheString
                                            onConfirmAction = { onMaxImageCacheSizeChange(newValue) }
                                            showCacheWarningDialog = true
                                        } else {
                                            onMaxImageCacheSizeChange(newValue)
                                        }
                                    },
                                    steps = imageCacheValues.size - 2,
                                    valueRange = 0f..(imageCacheValues.size - 1).toFloat(),
                                )
                                LinearProgressIndicator(
                                    progress = { imageCacheProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                    strokeCap = StrokeCap.Round,
                                )
                                Spacer(modifier = Modifier.padding(2.dp))
                                Text(
                                    text =
                                        if (!cacheAvailability.hasImageDiskCache) {
                                            stringResource(R.string.service_unavailable)
                                        } else {
                                            "${Formatter.formatShortFileSize(context, imageCacheSize)} / ${
                                                Formatter.formatShortFileSize(
                                                    context,
                                                    maxImageCacheSize * 1024 * 1024L,
                                                )
                                            }"
                                        },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.clear_all),
                        title = { Text(stringResource(R.string.clear_image_cache)) },
                        enabled = cacheAvailability.hasImageDiskCache,
                        onClick = {
                            if (cacheAvailability.hasImageDiskCache) {
                                clearImageCacheDialog = true
                            }
                        },
                    ),
                ),
        )
    }

    SargamTopAppBar(
        title = stringResource(R.string.storage),
        onNavigateUp = navController::navigateUp,
        onNavigateUpLongClick = navController::backToMain,
    )
}

internal data class StorageCacheAvailability(
    val hasImageDiskCache: Boolean,
    val hasPlayerCache: Boolean,
    val hasDownloadCache: Boolean,
    val showsScreenContent: Boolean = true,
)

internal fun resolveStorageCacheAvailability(
    hasImageDiskCache: Boolean,
    hasPlayerCache: Boolean,
    hasDownloadCache: Boolean,
): StorageCacheAvailability =
    StorageCacheAvailability(
        hasImageDiskCache = hasImageDiskCache,
        hasPlayerCache = hasPlayerCache,
        hasDownloadCache = hasDownloadCache,
        showsScreenContent = true,
    )

@Composable
private fun StorageBreakdownCard(
    downloadBytes: Long,
    songCacheBytes: Long,
    imageCacheBytes: Long,
    canClearTemp: Boolean,
    onClearTempCaches: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cardShape = RoundedCornerShape(24.dp)
    val totalBytes = (downloadBytes + songCacheBytes + imageCacheBytes).coerceAtLeast(0L)
    val safeTotal = totalBytes.coerceAtLeast(1L).toFloat()

    val downloadColor = SargamEmeraldAccent
    val songCacheColor = SargamAquaGlow
    val imageCacheColor = MaterialTheme.colorScheme.tertiary

    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = cardShape, elevation = 0.dp, isDark = isDark)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(
                    text = stringResource(R.string.storage_total_used),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = Formatter.formatShortFileSize(context, totalBytes),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // Proportion bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        ) {
            if (downloadBytes > 0L) {
                Box(
                    modifier = Modifier
                        .weight((downloadBytes / safeTotal).coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .background(downloadColor),
                )
            }
            if (songCacheBytes > 0L) {
                Box(
                    modifier = Modifier
                        .weight((songCacheBytes / safeTotal).coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .background(songCacheColor),
                )
            }
            if (imageCacheBytes > 0L) {
                Box(
                    modifier = Modifier
                        .weight((imageCacheBytes / safeTotal).coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .background(imageCacheColor),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StorageLegendRow(downloadColor, stringResource(R.string.storage_downloads_short), Formatter.formatShortFileSize(context, downloadBytes))
            StorageLegendRow(songCacheColor, stringResource(R.string.storage_song_cache_short), Formatter.formatShortFileSize(context, songCacheBytes))
            StorageLegendRow(imageCacheColor, stringResource(R.string.storage_image_cache_short), Formatter.formatShortFileSize(context, imageCacheBytes))
        }

        if (canClearTemp && (songCacheBytes + imageCacheBytes) > 0L) {
            FilledTonalButton(
                onClick = onClearTempCaches,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.clear_all),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.storage_clear_temp_caches))
            }
        }
    }
}

@Composable
private fun StorageLegendRow(
    color: androidx.compose.ui.graphics.Color,
    label: String,
    sizeText: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = sizeText,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

