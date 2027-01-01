/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import android.text.format.DateUtils
import kotlinx.coroutines.launch
import timber.log.Timber
import com.metrolist.music.utils.reportException
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.metrolist.innertube.utils.parseCookieString
import com.metrolist.music.BuildConfig
import com.metrolist.music.R
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.YtmSyncKey
import com.metrolist.music.sync.CloudSyncStatus
import com.metrolist.music.ui.component.DefaultDialog
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.component.SargamTopBarIconButton
import com.metrolist.music.ui.theme.pressScaleEffect
import com.metrolist.music.utils.Updater
import com.metrolist.music.utils.rememberPreference
import com.metrolist.music.viewmodels.AccountSettingsViewModel
import com.metrolist.music.viewmodels.HomeViewModel

@Composable
fun AccountSettings(
    navController: NavController,
    onClose: () -> Unit,
    latestVersionName: String
) {
    val context = LocalContext.current

    val (innerTubeCookie, onInnerTubeCookieChange) = rememberPreference(InnerTubeCookieKey, "")

    val isLoggedIn = remember(innerTubeCookie) {
        "SAPISID" in parseCookieString(innerTubeCookie)
    }
    val (ytmSync, onYtmSyncChange) = rememberPreference(YtmSyncKey, true)

    val homeViewModel: HomeViewModel = hiltViewModel()
    val accountSettingsViewModel: AccountSettingsViewModel = hiltViewModel()
    val accountName by homeViewModel.accountName.collectAsStateWithLifecycle()
    val accountImageUrl by homeViewModel.accountImageUrl.collectAsStateWithLifecycle()

    var showLogoutDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(id = R.string.app_name),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(start = 4.dp)
            )
            Spacer(modifier = Modifier.weight(1f))
            SargamTopBarIconButton(onClick = onClose) {
                Icon(
                    painter = painterResource(R.drawable.close),
                    contentDescription = stringResource(R.string.close),
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Logout confirmation dialog
        if (showLogoutDialog) {
            DefaultDialog(
                onDismiss = { showLogoutDialog = false },
                title = { Text(stringResource(R.string.logout_dialog_title)) },
                content = {
                    Text(
                        text = stringResource(R.string.logout_dialog_message),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 18.dp)
                    )
                },
                buttons = {
                    TextButton(
                        onClick = {
                            Timber.d("[LOGOUT_CLEAR] User chose to clear data")
                            scope.launch {
                                try {
                                    Timber.d("[LOGOUT_CLEAR] Starting clear and logout process")
                                    // Forget account first (stops all sync), then clear data.
                                    // This prevents background syncs from re-adding songs.
                                    accountSettingsViewModel.logoutAndClearLibraryData(context)
                                    Timber.d("[LOGOUT_CLEAR] Library data cleared and account forgotten")
                                } catch (e: Exception) {
                                    Timber.e(e, "[LOGOUT_CLEAR] Error clearing library data, proceeding with logout")
                                    reportException(e)
                                }
                                onInnerTubeCookieChange("")
                                Timber.d("[LOGOUT_CLEAR] Logout complete")
                                showLogoutDialog = false
                                onClose()
                            }
                        }
                    ) {
                        Text(stringResource(R.string.logout_clear))
                    }
                    TextButton(
                        onClick = {
                            Timber.d("[LOGOUT_KEEP] User chose to keep data")
                            scope.launch {
                                Timber.d("[LOGOUT_KEEP] Starting logout process (keeping data)")
                                accountSettingsViewModel.logoutKeepData(context, onInnerTubeCookieChange)
                                Timber.d("[LOGOUT_KEEP] Logout complete")
                                showLogoutDialog = false
                                onClose()
                            }
                        }
                    ) {
                        Text(stringResource(R.string.logout_keep))
                    }
                }
            )
        }

        Material3SettingsGroup(
            items = listOf(
                Material3SettingsItem(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isLoggedIn && accountImageUrl != null) {
                                AsyncImage(
                                    model = accountImageUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(40.dp).clip(CircleShape)
                                )

                                Spacer(Modifier.width(12.dp))
                            }

                            Text(
                                text = if (isLoggedIn) accountName else stringResource(R.string.yt_music_login_title),
                            )
                        }
                    },
                    description = if (!isLoggedIn) {
                        { Text(stringResource(R.string.yt_music_login_desc)) }
                    } else {
                        null
                    },
                    icon = if (!isLoggedIn) painterResource(R.drawable.login) else null,
                    trailingContent = {
                        if (isLoggedIn) {
                            val logoutInteraction = remember { MutableInteractionSource() }
                            OutlinedButton(
                                onClick = {
                                    Timber.d("[LOGOUT] User clicked logout button, showing dialog")
                                    showLogoutDialog = true
                                },
                                interactionSource = logoutInteraction,
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .pressScaleEffect(
                                        targetScale = 0.95f,
                                        interactionSource = logoutInteraction,
                                    ),
                            ) {
                                Text(stringResource(R.string.action_logout))
                            }
                        }
                    },
                    onClick = {
                        onClose()
                        if (isLoggedIn) {
                            navController.navigate("account")
                        } else {
                            navController.navigate("login")
                        }
                    }
                )
            ),
            useLowContrast = true
        )

        Spacer(Modifier.height(8.dp))

        val currentUser by accountSettingsViewModel.cloudUser.collectAsStateWithLifecycle()
        val currentAccount by accountSettingsViewModel.cloudAccount.collectAsStateWithLifecycle()
        val cloudSyncStatus by accountSettingsViewModel.cloudSyncStatus.collectAsStateWithLifecycle()
        val accountLabel = currentAccount?.displayLabel
            ?: currentUser?.email?.takeIf { it.isNotBlank() }
            ?: currentUser?.displayName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.cloud_sync_signed_in_account)

        val formattedLastSync = cloudSyncStatus.lastSuccessfulSyncAt?.let { timestamp ->
            DateUtils.getRelativeTimeSpanString(
                timestamp,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            ).toString()
        }

        val syncStatusText = when (val status = cloudSyncStatus) {
            CloudSyncStatus.NotConnected -> stringResource(R.string.cloud_sync_status_not_connected)
            is CloudSyncStatus.Syncing -> stringResource(R.string.syncing)
            is CloudSyncStatus.Error -> stringResource(R.string.cloud_sync_status_error, status.message)
            is CloudSyncStatus.Synced -> stringResource(
                R.string.cloud_sync_last_synced,
                formattedLastSync ?: "",
            )
            is CloudSyncStatus.Ready -> {
                if (formattedLastSync != null) {
                    stringResource(R.string.cloud_sync_last_synced, formattedLastSync)
                } else {
                    stringResource(R.string.cloud_sync_status_never_synced)
                }
            }
        }

        val isCloudSyncAvailable = accountSettingsViewModel.isCloudSyncAvailable
        val isSargamSignedIn = currentAccount != null || (isCloudSyncAvailable && currentUser != null)
        val cloudItems = buildList {
            add(
                Material3SettingsItem(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val profilePhoto = currentAccount?.photoUrl ?: currentUser?.photoUrl
                            if (profilePhoto != null) {
                                AsyncImage(
                                    model = profilePhoto,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(36.dp).clip(CircleShape)
                                )
                                Spacer(Modifier.width(12.dp))
                            }
                            Text(
                                text = if (isSargamSignedIn) accountLabel else stringResource(R.string.auth_account_title),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    },
                    description = {
                        Text(
                            text = when {
                                isSargamSignedIn && isCloudSyncAvailable -> syncStatusText
                                isSargamSignedIn -> stringResource(R.string.auth_account_local_only_desc)
                                else -> stringResource(R.string.auth_account_signed_out_desc)
                            },
                        )
                    },
                    icon = if ((currentAccount?.photoUrl ?: currentUser?.photoUrl) == null) painterResource(R.drawable.login) else null,
                    trailingContent = {
                        val cloudActionInteraction = remember { MutableInteractionSource() }
                        if (isSargamSignedIn) {
                            OutlinedButton(
                                onClick = {
                                    onClose()
                                    accountSettingsViewModel.signOutCloud(context)
                                },
                                interactionSource = cloudActionInteraction,
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .pressScaleEffect(
                                        targetScale = 0.95f,
                                        interactionSource = cloudActionInteraction,
                                    ),
                            ) {
                                Text(stringResource(R.string.action_logout))
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    onClose()
                                    accountSettingsViewModel.signOutCloud(context)
                                },
                                interactionSource = cloudActionInteraction,
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .pressScaleEffect(
                                        targetScale = 0.95f,
                                        interactionSource = cloudActionInteraction,
                                    ),
                            ) {
                                Text(stringResource(R.string.auth_account_sign_in_action))
                            }
                        }
                    },
                    onClick = {},
                ),
            )
            if (isSargamSignedIn && isCloudSyncAvailable) {
                val isSyncing = cloudSyncStatus.isSyncing
                val syncActionDesc = when (cloudSyncStatus) {
                    is CloudSyncStatus.Error -> {
                        if (formattedLastSync != null) {
                            "${stringResource(R.string.cloud_sync_retry_desc)} (${stringResource(R.string.cloud_sync_last_synced, formattedLastSync)})"
                        } else {
                            stringResource(R.string.cloud_sync_retry_desc)
                        }
                    }
                    else -> stringResource(R.string.cloud_sync_now_desc)
                }
                add(
                    Material3SettingsItem(
                        title = {
                            Text(
                                text = stringResource(if (isSyncing) R.string.syncing else R.string.sync_now),
                            )
                        },
                        description = { Text(text = syncActionDesc) },
                        icon = painterResource(R.drawable.sync),
                        trailingContent = if (isSyncing) {
                            {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        } else {
                            null
                        },
                        enabled = !isSyncing,
                        onClick = { accountSettingsViewModel.triggerCloudSyncNow() },
                    )
                )
            }
        }

        Material3SettingsGroup(
            items = cloudItems,
            useLowContrast = true
        )

        Spacer(Modifier.height(8.dp))

        Material3SettingsGroup(
            items = listOf(
                Material3SettingsItem(
                    title = { Text(stringResource(R.string.yt_music_sync_title)) },
                    description = if (!isLoggedIn) {
                        { Text(stringResource(R.string.yt_music_sync_desc)) }
                    } else {
                        null
                    },
                    icon = painterResource(R.drawable.cached),
                    trailingContent = {
                        Switch(
                            enabled = isLoggedIn,
                            checked = ytmSync,
                            onCheckedChange = onYtmSyncChange,
                            thumbContent = {
                                Icon(
                                    painter = painterResource(
                                        id = if (ytmSync) R.drawable.check else R.drawable.close
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(SwitchDefaults.IconSize)
                                )
                            }
                        )
                    },
                    enabled = isLoggedIn
                )
            ),
            useLowContrast = true
        )

        Spacer(Modifier.height(8.dp))

        val footerItems = buildList {
            add(
                Material3SettingsItem(
                    icon = painterResource(R.drawable.settings),
                    title = { Text(stringResource(R.string.settings)) },
                    showBadge = BuildConfig.UPDATER_AVAILABLE && latestVersionName != BuildConfig.VERSION_NAME,
                    onClick = {
                        onClose()
                        navController.navigate("settings")
                    }
                )
            )
            if (BuildConfig.UPDATER_AVAILABLE && latestVersionName != BuildConfig.VERSION_NAME) {
                val releaseInfo = Updater.getCachedLatestRelease()
                val asset = releaseInfo?.let { Updater.getReleaseAssetForCurrentVariant(it) }

                if (asset != null) {
                    add(
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.update),
                            title = { Text(stringResource(R.string.new_version_available)) },
                            description = { Text(latestVersionName) },
                            showBadge = true,
                            onClick = {
                                onClose()
                                navController.navigate("settings/updater")
                            }
                        )
                    )
                }
            }
        }

        Material3SettingsGroup(
            items = footerItems,
            useLowContrast = true
        )
    }
}
