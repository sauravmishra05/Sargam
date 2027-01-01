/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import com.metrolist.music.ui.component.SargamTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.metrolist.music.BuildConfig
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.constants.CheckForUpdatesKey
import com.metrolist.music.constants.UpdateNotificationsEnabledKey
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.DownloadResult
import com.metrolist.music.utils.ExplicitInstallOutcome
import com.metrolist.music.utils.ReleaseInfo
import com.metrolist.music.utils.UpdateFailureReason
import com.metrolist.music.utils.Updater
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdaterScreen(
    navController: NavController
) {
    val (checkForUpdates, onCheckForUpdatesChange) = rememberPreference(CheckForUpdatesKey, true)
    val (updateNotifications, onUpdateNotificationsChange) = rememberPreference(UpdateNotificationsEnabledKey, true)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cachedRelease = remember { Updater.getCachedLatestRelease() }

    var isChecking by remember { mutableStateOf(false) }
    var hasChecked by remember { mutableStateOf(cachedRelease != null) }
    var releaseInfo by remember { mutableStateOf<ReleaseInfo?>(cachedRelease) }
    var updateAvailable by remember {
        mutableStateOf(
            cachedRelease != null &&
                Updater.isUpdateAvailable(BuildConfig.VERSION_NAME, cachedRelease.versionName),
        )
    }
    var latestVersion by remember { mutableStateOf(cachedRelease?.versionName) }
    var showChangelog by remember { mutableStateOf(false) }
    var changelogContent by remember {
        mutableStateOf(cachedRelease?.cleanedDescription?.ifBlank { cachedRelease.description })
    }
    var checkError by remember { mutableStateOf<String?>(null) }

    var isDownloading by remember { mutableStateOf(false) }
    var isCancelling by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var downloadStatusMessage by remember { mutableStateOf<String?>(null) }
    var showPermissionExplanation by remember {
        mutableStateOf(!Updater.canRequestPackageInstalls(context))
    }
    var hasNotificationPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var activeDownloadJob by remember { mutableStateOf<Job?>(null) }
    var verifiedApkFile by remember(releaseInfo?.tagName) { mutableStateOf<File?>(null) }

    val failedToCheckUpdatesTemplate = stringResource(R.string.failed_to_check_updates)
    val downloadFailedText = stringResource(R.string.download_failed)
    val downloadCancelledText = stringResource(R.string.update_download_cancelled)
    val downloadTimeoutText = stringResource(R.string.update_download_timeout)
    val insufficientStorageText = stringResource(R.string.update_insufficient_storage)
    val downloadInProgressText = stringResource(R.string.update_download_in_progress)
    val noCompatibleApkText = stringResource(R.string.no_compatible_apk)
    val verificationFailedText = stringResource(R.string.update_verification_failed)
    val installerLaunchFailedText = stringResource(R.string.installer_launch_failed)
    val readyToInstallText = stringResource(R.string.update_ready_to_install)

    val coroutineScope = rememberCoroutineScope()

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (Updater.canRequestPackageInstalls(context)) {
                    showPermissionExplanation = false
                }
                hasNotificationPermission =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (activeDownloadJob?.isActive == true) {
                Updater.cancelActiveDownload()
                activeDownloadJob?.cancel()
            }
        }
    }

    fun cancelDownload() {
        if (!isDownloading || isCancelling) return
        isCancelling = true
        Updater.cancelActiveDownload()
    }

    fun performManualCheck() {
        if (isChecking || isDownloading || Updater.isDownloadInProgress()) return
        coroutineScope.launch {
            isChecking = true
            checkError = null
            downloadError = null
            downloadStatusMessage = null
            verifiedApkFile = null
            withContext(Dispatchers.IO) {
                Updater
                    .checkForUpdate(forceRefresh = true)
                    .onSuccess { (fetchedRelease, hasUpdate) ->
                        hasChecked = true
                        releaseInfo = fetchedRelease
                        if (fetchedRelease != null) {
                            latestVersion = fetchedRelease.versionName
                            updateAvailable = hasUpdate
                            changelogContent = fetchedRelease.cleanedDescription.ifBlank { fetchedRelease.description }
                        }
                    }.onFailure {
                        checkError = String.format(failedToCheckUpdatesTemplate, it.message ?: "Unknown error")
                    }
            }
            isChecking = false
        }
    }

    fun handlePrimaryAction() {
        val currentRelease = releaseInfo ?: return
        val asset = Updater.getReleaseAssetForCurrentVariant(currentRelease)
        if (asset == null) {
            downloadStatusMessage = null
            downloadError = noCompatibleApkText
            return
        }

        if (isDownloading || activeDownloadJob?.isActive == true || Updater.isDownloadInProgress()) {
            downloadStatusMessage = null
            downloadError = downloadInProgressText
            return
        }

        val existingFile = verifiedApkFile
        if (existingFile != null && existingFile.exists()) {
            when (Updater.tryInstallVerifiedUpdate(context, existingFile, asset.sha256)) {
                ExplicitInstallOutcome.LAUNCHED -> {
                    downloadError = null
                    showPermissionExplanation = false
                }
                ExplicitInstallOutcome.PERMISSION_REQUIRED -> {
                    showPermissionExplanation = true
                }
                ExplicitInstallOutcome.VERIFICATION_FAILED,
                ExplicitInstallOutcome.NOT_DOWNLOADED -> {
                    verifiedApkFile = null
                    downloadStatusMessage = null
                    downloadError = verificationFailedText
                }
                ExplicitInstallOutcome.INSTALLER_LAUNCH_FAILED -> {
                    downloadStatusMessage = null
                    downloadError = installerLaunchFailedText
                }
            }
            return
        }

        if (!Updater.canRequestPackageInstalls(context)) {
            showPermissionExplanation = true
            return
        }

        showPermissionExplanation = false
        downloadError = null
        downloadStatusMessage = null
        isDownloading = true
        isCancelling = false
        downloadProgress = 0f

        activeDownloadJob = coroutineScope.launch {
            try {
                val result = Updater.downloadAndVerifyApkDetailed(
                    context = context,
                    downloadUrl = asset.downloadUrl,
                    expectedSha256 = asset.sha256,
                ) { progress ->
                    downloadProgress = progress
                }

                when (result) {
                    is DownloadResult.Success -> {
                        verifiedApkFile = result.file
                        downloadError = null
                        downloadStatusMessage = readyToInstallText
                    }
                    is DownloadResult.Failure -> {
                        verifiedApkFile = null
                        when (result.reason) {
                            UpdateFailureReason.CANCELLED -> {
                                downloadError = null
                                downloadStatusMessage = downloadCancelledText
                            }
                            UpdateFailureReason.TIMEOUT -> {
                                downloadStatusMessage = null
                                downloadError = downloadTimeoutText
                            }
                            UpdateFailureReason.INSUFFICIENT_STORAGE -> {
                                downloadStatusMessage = null
                                downloadError = insufficientStorageText
                            }
                            UpdateFailureReason.DOWNLOAD_ALREADY_IN_PROGRESS -> {
                                downloadStatusMessage = null
                                downloadError = downloadInProgressText
                            }
                            UpdateFailureReason.CHECKSUM_MISMATCH,
                            UpdateFailureReason.IDENTITY_MISMATCH,
                            UpdateFailureReason.INVALID_CHECKSUM,
                            UpdateFailureReason.INVALID_URL -> {
                                downloadStatusMessage = null
                                downloadError = verificationFailedText
                            }
                            UpdateFailureReason.NO_COMPATIBLE_ASSET -> {
                                downloadStatusMessage = null
                                downloadError = noCompatibleApkText
                            }
                            UpdateFailureReason.INSTALLER_ERROR -> {
                                downloadStatusMessage = null
                                downloadError = installerLaunchFailedText
                            }
                            UpdateFailureReason.NETWORK_OR_HTTP_ERROR -> {
                                downloadStatusMessage = null
                                downloadError = downloadFailedText
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                verifiedApkFile = null
                downloadError = null
                downloadStatusMessage = downloadCancelledText
            } finally {
                isDownloading = false
                isCancelling = false
                activeDownloadJob = null
            }
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    LocalPlayerAwareWindowInsets.current.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                    ),
                ).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(
            Modifier.windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Top,
                ),
            ),
        )

        Spacer(Modifier.height(4.dp))

        Material3SettingsGroup(
            title = stringResource(R.string.current_version),
            items =
                listOf(
                    Material3SettingsItem(
                        title = {
                            Text(stringResource(R.string.version_format, BuildConfig.VERSION_NAME))
                        },
                        description = {
                            val arch = BuildConfig.ARCHITECTURE
                            val variant = if (BuildConfig.CAST_AVAILABLE) "GMS" else "FOSS"
                            Text("$arch - $variant")
                        },
                    ),
                ),
        )

        Spacer(Modifier.height(16.dp))

        Material3SettingsGroup(
            title = stringResource(R.string.update_settings),
            items =
                buildList {
                    add(
                        Material3SettingsItem(
                            title = { Text(stringResource(R.string.check_for_updates)) },
                            icon = painterResource(R.drawable.update),
                            trailingContent = {
                                Switch(
                                    checked = checkForUpdates,
                                    onCheckedChange = onCheckForUpdatesChange,
                                )
                            },
                            onClick = { onCheckForUpdatesChange(!checkForUpdates) },
                        ),
                    )

                    if (checkForUpdates) {
                        add(
                            Material3SettingsItem(
                                title = { Text(stringResource(R.string.update_notifications)) },
                                icon = painterResource(R.drawable.notification),
                                trailingContent = {
                                    Switch(
                                        checked = updateNotifications,
                                        onCheckedChange = onUpdateNotificationsChange,
                                    )
                                },
                                onClick = { onUpdateNotificationsChange(!updateNotifications) },
                            ),
                        )
                        if (
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            updateNotifications &&
                            !hasNotificationPermission
                        ) {
                            add(
                                Material3SettingsItem(
                                    icon = painterResource(R.drawable.warning),
                                    title = { Text(stringResource(R.string.notification_permission_denied_title)) },
                                    description = { Text(stringResource(R.string.notification_permission_denied_desc)) },
                                    onClick = {
                                        (context as? MainActivity)?.openAppNotificationSettings()
                                    },
                                ),
                            )
                        }
                    }
                },
        )

        Spacer(Modifier.height(16.dp))

        Material3SettingsGroup(
            title = stringResource(R.string.check_for_updates_title),
            items =
                listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.refresh),
                        title = {
                            if (isChecking) {
                                Text(stringResource(R.string.checking_for_updates))
                            } else if (latestVersion != null) {
                                Text(stringResource(R.string.latest_version_format, latestVersion!!))
                            } else {
                                Text(stringResource(R.string.check_for_updates_button))
                            }
                        },
                        description = if (!isChecking && hasChecked && checkError == null && !updateAvailable) {
                            { Text(stringResource(R.string.up_to_date)) }
                        } else {
                            null
                        },
                        trailingContent = {
                            if (isChecking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.padding(end = 16.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else if (updateAvailable) {
                                Icon(
                                    painter = painterResource(R.drawable.download),
                                    contentDescription = stringResource(R.string.update_available_title),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        onClick = { if (!isChecking && !isDownloading) performManualCheck() },
                    ),
                ),
        )

        checkError?.let {
            Spacer(Modifier.height(12.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { performManualCheck() },
                enabled = !isChecking && !isDownloading,
            ) {
                Text(stringResource(R.string.retry))
            }
        }

        if (updateAvailable && latestVersion != null && releaseInfo != null) {
            val matchingAsset = Updater.getReleaseAssetForCurrentVariant(releaseInfo!!)

            if (showPermissionExplanation) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = stringResource(R.string.install_permission_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.install_permission_msg),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                                    data = "package:${context.packageName}".toUri()
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(R.string.grant_permission))
                        }
                    }
                }
            }

            if (isDownloading) {
                Spacer(Modifier.height(16.dp))
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                ) {
                    Text(
                        text = if (isCancelling) {
                            stringResource(R.string.update_cancelling)
                        } else {
                            stringResource(R.string.downloading_update) +
                                if (downloadProgress > 0f) " ${(downloadProgress * 100).toInt()}%" else ""
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (!isCancelling && downloadProgress > 0f) {
                        LinearProgressIndicator(
                            progress = { downloadProgress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { cancelDownload() },
                        enabled = !isCancelling,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }

            downloadStatusMessage?.takeIf { !isDownloading }?.let { statusMsg ->
                Spacer(Modifier.height(12.dp))
                Text(
                    text = statusMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            downloadError?.takeIf { !isDownloading }?.let { errorMsg ->
                Spacer(Modifier.height(12.dp))
                Text(
                    text = errorMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { handlePrimaryAction() },
                enabled = !isDownloading && !isChecking && matchingAsset != null,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
            ) {
                Text(
                    when {
                        downloadError != null -> stringResource(R.string.retry)
                        verifiedApkFile != null -> stringResource(R.string.install_update)
                        else -> stringResource(R.string.download_update)
                    },
                )
            }

            if (matchingAsset == null && downloadError == null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = noCompatibleApkText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showChangelog = !showChangelog },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
            ) {
                Text(if (showChangelog) stringResource(R.string.hide_changelog) else stringResource(R.string.view_changelog))
            }

            if (showChangelog && !changelogContent.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = changelogContent!!,
                    style = MaterialTheme.typography.bodySmall,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                )
            }
        }

        Spacer(Modifier.height(32.dp))
    }

    SargamTopAppBar(
        title = stringResource(R.string.updater),
        onNavigateUp = navController::navigateUp,
        onNavigateUpLongClick = navController::backToMain,
    )
}
