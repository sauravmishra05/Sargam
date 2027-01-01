/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.metrolist.music.ui.component.SargamTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.db.entities.Song
import com.metrolist.music.ui.component.DefaultDialog
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.menu.AddToPlaylistDialogOnline
import com.metrolist.music.ui.menu.CsvColumnMappingDialog
import com.metrolist.music.ui.menu.CsvImportProgressDialog
import com.metrolist.music.ui.menu.LoadingScreen
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.BackupArchiveCrypto
import com.metrolist.music.viewmodels.BackupPreviewInfo
import com.metrolist.music.viewmodels.BackupRestoreViewModel
import com.metrolist.music.viewmodels.ConvertedSongLog
import com.metrolist.music.viewmodels.CsvImportState
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupAndRestore(
    navController: NavController,
    viewModel: BackupRestoreViewModel = hiltViewModel(),
) {
    var importedTitle by remember { mutableStateOf("") }
    val importedSongs = remember { mutableStateListOf<Song>() }
    var showChoosePlaylistDialogOnline by rememberSaveable {
        mutableStateOf(false)
    }

    var currentImportSong by rememberSaveable { mutableStateOf("") }
    var isProgressStarted by rememberSaveable {
        mutableStateOf(false)
    }

    var progressPercentage by rememberSaveable {
        mutableIntStateOf(0)
    }

    // CSV column mapping state
    var csvImportState by remember { mutableStateOf<CsvImportState?>(null) }
    var showCsvColumnMapping by rememberSaveable { mutableStateOf(false) }
    var showCsvImportProgress by rememberSaveable { mutableStateOf(false) }
    var csvImportProgress by rememberSaveable { mutableIntStateOf(0) }
    val csvRecentLogs = remember { mutableStateListOf<ConvertedSongLog>() }
    var pendingCsvUri by remember { mutableStateOf<android.net.Uri?>(null) }

    // Backup encryption password state (ephemeral in-memory only, never persisted to SavedState)
    var showBackupPasswordDialog by remember { mutableStateOf(false) }
    var backupPasswordInput by remember { mutableStateOf("") }
    var backupPasswordConfirmInput by remember { mutableStateOf("") }
    var showBackupPassword by remember { mutableStateOf(false) }
    var pendingBackupPassword by remember { mutableStateOf<CharArray?>(null) }

    // Restore confirmation dialog state (password/confirmation never persisted to SavedState)
    var showRestoreConfirmDialog by remember { mutableStateOf(false) }
    var pendingRestoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var backupPreviewInfo by remember { mutableStateOf<BackupPreviewInfo?>(null) }
    var isCheckingBackup by remember { mutableStateOf(false) }
    var restorePasswordInput by remember { mutableStateOf("") }
    var showRestorePassword by remember { mutableStateOf(false) }
    var confirmUnencryptedChecked by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            pendingBackupPassword?.fill('\u0000')
            pendingBackupPassword = null
            backupPasswordInput = ""
            backupPasswordConfirmInput = ""
            restorePasswordInput = ""
        }
    }

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)

    val backupLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            val passwordChars = pendingBackupPassword
            pendingBackupPassword = null
            if (uri != null && passwordChars != null) {
                viewModel.backup(context, uri, passwordChars)
            } else {
                passwordChars?.fill('\u0000')
            }
        }
    val restoreLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                pendingRestoreUri = uri
                backupPreviewInfo = null
                restorePasswordInput = ""
                showRestorePassword = false
                confirmUnencryptedChecked = false
                isCheckingBackup = true
                showRestoreConfirmDialog = true

                coroutineScope.launch {
                    backupPreviewInfo = viewModel.previewBackup(context, uri)
                    isCheckingBackup = false
                }
            }
        }
    val importPlaylistFromCsv =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            pendingCsvUri = uri
            coroutineScope.launch {
                val previewOutcome = viewModel.previewCsvFileDetailed(context, uri)
                if (previewOutcome.errorMessage != null) {
                    Toast.makeText(context, previewOutcome.errorMessage, Toast.LENGTH_SHORT).show()
                } else {
                    csvImportState = previewOutcome.state
                    showCsvColumnMapping = true
                }
            }
        }
    val importM3uLauncherOnline =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val result = viewModel.loadM3UOnline(context, uri)
            importedSongs.clear()
            importedSongs.addAll(result)

            if (importedSongs.isNotEmpty()) {
                showChoosePlaylistDialogOnline = true
            }
        }

    Column(
        Modifier
            .windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(
            Modifier.windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Top,
                ),
            ),
        )

        Material3SettingsGroup(
            items =
                listOf(
                    Material3SettingsItem(
                        title = { Text(stringResource(R.string.action_backup)) },
                        description = { Text(stringResource(R.string.backup_safe_description)) },
                        icon = painterResource(R.drawable.backup),
                        onClick = {
                            backupPasswordInput = ""
                            backupPasswordConfirmInput = ""
                            showBackupPassword = false
                            showBackupPasswordDialog = true
                        },
                    ),
                    Material3SettingsItem(
                        title = { Text(stringResource(R.string.action_restore)) },
                        icon = painterResource(R.drawable.restore),
                        onClick = {
                            restoreLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                        },
                    ),
                    Material3SettingsItem(
                        title = { Text(stringResource(R.string.import_online)) },
                        icon = painterResource(R.drawable.playlist_add),
                        onClick = {
                            importM3uLauncherOnline.launch(arrayOf("audio/*"))
                        },
                    ),
                    Material3SettingsItem(
                        title = { Text(stringResource(R.string.import_csv)) },
                        icon = painterResource(R.drawable.playlist_add),
                        onClick = {
                            importPlaylistFromCsv.launch(
                                arrayOf("text/csv", "text/comma-separated-values", "application/csv", "text/plain"),
                            )
                        },
                    ),
                ),
        )
    }

    SargamTopAppBar(
        title = stringResource(R.string.backup_restore),
        onNavigateUp = navController::navigateUp,
        onNavigateUpLongClick = navController::backToMain,
    )

    AddToPlaylistDialogOnline(
        isVisible = showChoosePlaylistDialogOnline,
        allowSyncing = false,
        initialTextFieldValue = importedTitle,
        songs = importedSongs,
        onDismiss = { showChoosePlaylistDialogOnline = false },
        onProgressStart = { newVal -> isProgressStarted = newVal },
        onPercentageChange = { newPercentage -> progressPercentage = newPercentage },
        onSongChange = { currentImportSong = it },
    )

    LoadingScreen(
        isVisible = isProgressStarted,
        value = progressPercentage,
        songTitle = currentImportSong,
    )

    // CSV column mapping dialog
    csvImportState?.let { state ->
        CsvColumnMappingDialog(
            isVisible = showCsvColumnMapping,
            csvState = state,
            onDismiss = {
                showCsvColumnMapping = false
                csvImportState = null
            },
            onConfirm = { mappingState ->
                showCsvColumnMapping = false
                csvImportState = mappingState
                pendingCsvUri?.let { uri ->
                    showCsvImportProgress = true
                    csvImportProgress = 0
                    csvRecentLogs.clear()
                    val importActive = AtomicBoolean(true)
                    coroutineScope.launch {
                        try {
                            val outcome =
                                viewModel.importPlaylistFromCsvDetailed(
                                    context = context,
                                    uri = uri,
                                    columnMapping = mappingState,
                                    onProgress = { progress ->
                                        if (importActive.get()) {
                                            coroutineScope.launch(Dispatchers.Main.immediate) {
                                                if (importActive.get()) {
                                                    csvImportProgress = progress.coerceIn(0, 100)
                                                }
                                            }
                                        }
                                    },
                                    onLogUpdate = { logs ->
                                        if (importActive.get()) {
                                            coroutineScope.launch(Dispatchers.Main.immediate) {
                                                if (importActive.get()) {
                                                    csvRecentLogs.clear()
                                                    csvRecentLogs.addAll(logs)
                                                }
                                            }
                                        }
                                    },
                                )
                            importActive.set(false)
                            importedSongs.clear()
                            importedSongs.addAll(outcome.songs)
                            when {
                                outcome.errorMessage != null -> {
                                    Toast.makeText(context, outcome.errorMessage, Toast.LENGTH_SHORT).show()
                                }
                                outcome.songs.isEmpty() -> {
                                    Toast.makeText(
                                        context,
                                        "No valid songs found in CSV file.",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                                else -> {
                                    showChoosePlaylistDialogOnline = true
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Toast.makeText(
                                context,
                                e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Failed to import CSV file.",
                                Toast.LENGTH_SHORT,
                            ).show()
                        } finally {
                            importActive.set(false)
                            withContext(NonCancellable + Dispatchers.Main.immediate) {
                                showCsvImportProgress = false
                                csvImportProgress = 0
                                csvRecentLogs.clear()
                            }
                        }
                    }
                }
            },
        )
    }

    // CSV import progress dialog
    CsvImportProgressDialog(
        isVisible = showCsvImportProgress,
        progress = csvImportProgress,
        recentLogs = csvRecentLogs.toList(),
        onDismiss = {
            // Cannot dismiss while importing
        },
    )

    // Backup encryption password dialog
    if (showBackupPasswordDialog) {
        val passwordTooShort =
            backupPasswordInput.isNotEmpty() &&
                (backupPasswordInput.length < BackupArchiveCrypto.MIN_PASSWORD_LENGTH || backupPasswordInput.all { it.isWhitespace() })
        val passwordMismatch =
            backupPasswordConfirmInput.isNotEmpty() &&
                backupPasswordInput != backupPasswordConfirmInput
        val canProceedBackup =
            backupPasswordInput.length >= BackupArchiveCrypto.MIN_PASSWORD_LENGTH &&
                backupPasswordInput.any { !it.isWhitespace() } &&
                backupPasswordInput == backupPasswordConfirmInput

        val dismissBackupDialog = {
            showBackupPasswordDialog = false
            backupPasswordInput = ""
            backupPasswordConfirmInput = ""
            showBackupPassword = false
        }

        DefaultDialog(
            onDismiss = dismissBackupDialog,
            icon = {
                Icon(
                    painter = painterResource(R.drawable.lock),
                    contentDescription = null,
                )
            },
            title = { Text(stringResource(R.string.backup_password_title)) },
            buttons = {
                TextButton(onClick = dismissBackupDialog) {
                    Text(stringResource(android.R.string.cancel))
                }
                TextButton(
                    enabled = canProceedBackup,
                    onClick = {
                        pendingBackupPassword?.fill('\u0000')
                        pendingBackupPassword = backupPasswordInput.toCharArray()
                        dismissBackupDialog()
                        val formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
                        backupLauncher.launch(
                            "${appName}_${LocalDateTime.now().format(formatter)}.backup",
                        )
                    },
                ) {
                    Text(stringResource(R.string.backup_password_continue))
                }
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.backup_password_message, BackupArchiveCrypto.MIN_PASSWORD_LENGTH),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = backupPasswordInput,
                    onValueChange = { backupPasswordInput = it },
                    label = { Text(stringResource(R.string.backup_password_label)) },
                    singleLine = true,
                    isError = passwordTooShort,
                    visualTransformation = if (showBackupPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { showBackupPassword = !showBackupPassword }) {
                            Text(
                                stringResource(
                                    if (showBackupPassword) R.string.backup_password_hide else R.string.backup_password_show,
                                ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (passwordTooShort) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.backup_password_too_short, BackupArchiveCrypto.MIN_PASSWORD_LENGTH),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = backupPasswordConfirmInput,
                    onValueChange = { backupPasswordConfirmInput = it },
                    label = { Text(stringResource(R.string.backup_password_confirm_label)) },
                    singleLine = true,
                    isError = passwordMismatch,
                    visualTransformation = if (showBackupPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (passwordMismatch) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.backup_password_mismatch),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    // Restore confirmation dialog
    if (showRestoreConfirmDialog) {
        val preview = backupPreviewInfo
        val canRestore = !isCheckingBackup &&
            preview != null &&
            preview.isValidBackup &&
            ((preview.isEncrypted && restorePasswordInput.isNotEmpty()) ||
                (!preview.isEncrypted && confirmUnencryptedChecked))

        val dismissRestoreDialog = {
            showRestoreConfirmDialog = false
            pendingRestoreUri = null
            backupPreviewInfo = null
            isCheckingBackup = false
            restorePasswordInput = ""
            showRestorePassword = false
            confirmUnencryptedChecked = false
        }

        DefaultDialog(
            onDismiss = dismissRestoreDialog,
            icon = {
                Icon(
                    painter = painterResource(R.drawable.restore),
                    contentDescription = null,
                )
            },
            title = { Text(stringResource(R.string.restore_confirm_title)) },
            buttons = {
                TextButton(onClick = dismissRestoreDialog) {
                    Text(stringResource(android.R.string.cancel))
                }
                TextButton(
                    enabled = canRestore,
                    onClick = {
                        val targetUri = pendingRestoreUri
                        val currentPreview = backupPreviewInfo
                        val passwordChars =
                            if (currentPreview?.isEncrypted == true) restorePasswordInput.toCharArray() else null
                        val allowUnencrypted =
                            currentPreview?.isEncrypted == false && confirmUnencryptedChecked
                        dismissRestoreDialog()
                        if (targetUri != null && currentPreview?.isValidBackup == true) {
                            viewModel.restore(
                                context = context,
                                uri = targetUri,
                                clearAuthData = false,
                                password = passwordChars,
                                allowUnencryptedBackup = allowUnencrypted,
                            )
                        } else {
                            passwordChars?.fill('\u0000')
                        }
                    },
                ) {
                    Text(stringResource(R.string.restore))
                }
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.restore_confirm_message),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(16.dp))

                when {
                    isCheckingBackup -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(
                                text = stringResource(R.string.restore_credentials_preserved),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    preview == null || !preview.isValidBackup -> {
                        Text(
                            text = stringResource(R.string.restore_invalid_backup),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    preview.isEncrypted -> {
                        Text(
                            text = stringResource(R.string.restore_encrypted_notice),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = restorePasswordInput,
                            onValueChange = { restorePasswordInput = it },
                            label = { Text(stringResource(R.string.backup_password_label)) },
                            singleLine = true,
                            visualTransformation = if (showRestorePassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            trailingIcon = {
                                TextButton(onClick = { showRestorePassword = !showRestorePassword }) {
                                    Text(
                                        stringResource(
                                            if (showRestorePassword) R.string.backup_password_hide else R.string.backup_password_show,
                                        ),
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.restore_credentials_preserved),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.restore_unencrypted_warning),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(
                                if (preview.hasSkippedCredentials) {
                                    R.string.restore_credentials_skipped
                                } else {
                                    R.string.restore_credentials_preserved
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { confirmUnencryptedChecked = !confirmUnencryptedChecked }
                                .padding(vertical = 4.dp),
                        ) {
                            Checkbox(
                                checked = confirmUnencryptedChecked,
                                onCheckedChange = { confirmUnencryptedChecked = it },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.restore_unencrypted_confirm_checkbox),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}
