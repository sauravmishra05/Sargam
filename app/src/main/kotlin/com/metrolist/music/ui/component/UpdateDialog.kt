/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.metrolist.music.BuildConfig
import com.metrolist.music.R
import com.metrolist.music.ui.theme.liquidGlassCard
import com.metrolist.music.ui.theme.pressScaleEffect
import com.metrolist.music.utils.DownloadResult
import com.metrolist.music.utils.ExplicitInstallOutcome
import com.metrolist.music.utils.ReleaseInfo
import com.metrolist.music.utils.UpdateFailureReason
import com.metrolist.music.utils.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun UpdateDialog(
    releaseInfo: ReleaseInfo,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var isDownloading by remember { mutableStateOf(false) }
    var isCancelling by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var downloadStatusMessage by remember { mutableStateOf<String?>(null) }
    var showPermissionExplanation by remember { mutableStateOf(false) }
    var activeDownloadJob by remember { mutableStateOf<Job?>(null) }
    var verifiedApkFile by remember(releaseInfo.tagName) { mutableStateOf<File?>(null) }

    val downloadFailedText = stringResource(R.string.download_failed)
    val downloadCancelledText = stringResource(R.string.update_download_cancelled)
    val downloadTimeoutText = stringResource(R.string.update_download_timeout)
    val insufficientStorageText = stringResource(R.string.update_insufficient_storage)
    val downloadInProgressText = stringResource(R.string.update_download_in_progress)
    val noCompatibleApkText = stringResource(R.string.no_compatible_apk)
    val verificationFailedText = stringResource(R.string.update_verification_failed)
    val installerLaunchFailedText = stringResource(R.string.installer_launch_failed)
    val readyToInstallText = stringResource(R.string.update_ready_to_install)

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && Updater.canRequestPackageInstalls(context)) {
                showPermissionExplanation = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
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

    fun handlePrimaryAction() {
        val asset = Updater.getReleaseAssetForCurrentVariant(releaseInfo)

        if (asset == null) {
            downloadError = noCompatibleApkText
            downloadStatusMessage = null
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

        // Check install permission on Android O+
        if (!Updater.canRequestPackageInstalls(context)) {
            showPermissionExplanation = true
            return
        }

        isDownloading = true
        isCancelling = false
        downloadProgress = 0f
        downloadError = null
        downloadStatusMessage = null
        showPermissionExplanation = false

        activeDownloadJob = coroutineScope.launch {
            try {
                val result = Updater.downloadAndVerifyApkDetailed(
                    context = context,
                    downloadUrl = asset.downloadUrl,
                    expectedSha256 = asset.sha256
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

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    Dialog(
        onDismissRequest = {
            if (!isDownloading && !releaseInfo.isCritical) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isDownloading && !releaseInfo.isCritical,
            dismissOnClickOutside = !isDownloading && !releaseInfo.isCritical,
        ),
    ) {
        SargamGlassDialogSurface(
            modifier = Modifier.padding(24.dp),
            shape = RoundedCornerShape(28.dp),
            elevation = 12.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    painter = painterResource(R.drawable.update),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = stringResource(R.string.update_dialog_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(16.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(weight = 1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    // Version Info Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.current_version_label, BuildConfig.VERSION_NAME),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.new_version_label, releaseInfo.versionName),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Changelog Card
                    if (releaseInfo.description.isNotBlank()) {
                        Text(
                            text = stringResource(R.string.changelog_label),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 160.dp)
                                .liquidGlassCard(
                                    shape = RoundedCornerShape(16.dp),
                                    elevation = 0.dp,
                                    isDark = isDark,
                                )
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        ) {
                            Text(
                                text = releaseInfo.description.trim(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    // Permission Explanation Notice
                    if (showPermissionExplanation) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.45f else 0.85f),
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = stringResource(R.string.install_permission_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.install_permission_msg),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                val permInteraction = remember { MutableInteractionSource() }
                                Button(
                                    onClick = {
                                        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                                            data = "package:${context.packageName}".toUri()
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(intent)
                                    },
                                    interactionSource = permInteraction,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error
                                    ),
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .align(Alignment.End)
                                        .heightIn(min = 48.dp)
                                        .pressScaleEffect(
                                            targetScale = 0.95f,
                                            interactionSource = permInteraction,
                                        )
                                ) {
                                    Text(stringResource(R.string.grant_permission))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    // Downloading State
                    if (isDownloading) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (isCancelling) {
                                    stringResource(R.string.update_cancelling)
                                } else {
                                    stringResource(R.string.downloading_update) +
                                        if (downloadProgress > 0f) " ${(downloadProgress * 100).toInt()}%" else ""
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            if (!isCancelling && downloadProgress > 0f) {
                                LinearProgressIndicator(
                                    progress = { downloadProgress },
                                    strokeCap = StrokeCap.Round,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(
                                    strokeCap = StrokeCap.Round,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    // Cancellation Status
                    if (downloadStatusMessage != null && !isDownloading) {
                        Text(
                            text = downloadStatusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Error State
                    if (downloadError != null && !isDownloading) {
                        Text(
                            text = downloadError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                FlowRow(
                    modifier = Modifier.align(Alignment.End),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isDownloading) {
                        val cancelInteraction = remember { MutableInteractionSource() }
                        OutlinedButton(
                            onClick = { cancelDownload() },
                            enabled = !isCancelling,
                            interactionSource = cancelInteraction,
                            shape = CircleShape,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .pressScaleEffect(
                                    enabled = !isCancelling,
                                    targetScale = 0.95f,
                                    interactionSource = cancelInteraction,
                                )
                        ) {
                            Text(stringResource(R.string.cancel))
                        }
                    } else {
                        if (!releaseInfo.isCritical) {
                            val laterInteraction = remember { MutableInteractionSource() }
                            OutlinedButton(
                                onClick = onDismiss,
                                interactionSource = laterInteraction,
                                shape = CircleShape,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .pressScaleEffect(
                                        targetScale = 0.95f,
                                        interactionSource = laterInteraction,
                                    )
                            ) {
                                Text(stringResource(R.string.later))
                            }
                        }

                        val primaryInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = { handlePrimaryAction() },
                            interactionSource = primaryInteraction,
                            shape = CircleShape,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .pressScaleEffect(
                                    targetScale = 0.95f,
                                    interactionSource = primaryInteraction,
                                )
                        ) {
                            Text(
                                text = when {
                                    downloadError != null -> stringResource(R.string.retry)
                                    verifiedApkFile != null -> stringResource(R.string.install_update)
                                    else -> stringResource(R.string.download_update)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
