/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.App
import com.metrolist.music.auth.AuthAccount
import com.metrolist.music.auth.AuthCapabilities
import com.metrolist.music.auth.GoogleAuthRepository
import com.metrolist.music.auth.GoogleSignInHelper
import com.metrolist.music.auth.SargamAuthRepository
import com.metrolist.music.auth.UserSessionDataManager
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.sync.CloudSyncManager
import com.metrolist.music.sync.CloudSyncStatus
import com.metrolist.music.sync.SyncTrigger
import com.metrolist.music.utils.SyncUtils
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.utils.setSensitive
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class AccountSettingsViewModel @Inject constructor(
    private val syncUtils: SyncUtils,
    private val googleAuthRepository: GoogleAuthRepository,
    private val sargamAuthRepository: SargamAuthRepository,
    private val userSessionDataManager: UserSessionDataManager,
    private val cloudSyncManager: CloudSyncManager,
) : ViewModel() {

    val cloudUser: StateFlow<AuthAccount?> = googleAuthRepository.currentUser
    val cloudAccount: StateFlow<AuthAccount?> = sargamAuthRepository.currentAccount
    val cloudSyncStatus: StateFlow<CloudSyncStatus> = cloudSyncManager.syncStatus
    val authCapabilities: AuthCapabilities
        get() = sargamAuthRepository.capabilities
    val isGoogleSignInAvailable: Boolean
        get() = googleAuthRepository.isAvailable && sargamAuthRepository.capabilities.supportsGoogleSignIn
    val isCloudSyncAvailable: Boolean
        get() = googleAuthRepository.isAvailable

    fun triggerCloudSyncNow() {
        viewModelScope.launch(Dispatchers.IO) {
            cloudSyncManager.syncNow(SyncTrigger.MANUAL)
        }
    }

    fun signOutCloud(context: Context? = null) {
        if (context != null && googleAuthRepository.isAvailable) {
            GoogleSignInHelper.signOutGoogleClient(context)
        }
        viewModelScope.launch(Dispatchers.IO) {
            userSessionDataManager.signOutSargamAuth()
        }
    }

    /**
     * Logout user and clear all synced content to prevent data mixing between accounts
     */
    fun logoutAndClearSyncedContent(context: Context, onCookieChange: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            syncUtils.clearAllSyncedContent()
            App.forgetAccount(context)
            onCookieChange("")
        }
    }

    /**
     * Clear all library data including songs, albums, artists, playlists, podcasts.
     */
    suspend fun clearAllLibraryData() {
        Timber.d("[LOGOUT_CLEAR] ViewModel: clearAllLibraryData called")
        syncUtils.clearAllLibraryData()
        Timber.d("[LOGOUT_CLEAR] ViewModel: clearAllLibraryData completed")
    }

    /**
     * Forget the account FIRST (clearing auth so all background syncs skip),
     * THEN clear all library data.
     */
    suspend fun logoutAndClearLibraryData(context: Context) {
        Timber.d("[LOGOUT_CLEAR] ViewModel: logoutAndClearLibraryData called")
        withContext(Dispatchers.IO) {
            App.forgetAccount(context)
            syncUtils.clearAllLibraryData()
        }
        Timber.d("[LOGOUT_CLEAR] ViewModel: logoutAndClearLibraryData completed")
    }

    /**
     * Just logout without clearing library data
     */
    suspend fun logoutKeepData(context: Context, onCookieChange: (String) -> Unit) {
        Timber.d("[LOGOUT_KEEP] ViewModel: logoutKeepData called")
        withContext(Dispatchers.IO) {
            App.forgetAccount(context)
        }
        Timber.d("[LOGOUT_KEEP] ViewModel: Account forgotten, clearing cookie in UI")
        onCookieChange("")
    }

    /**
     * Save token credentials atomically to DataStore, then restart the app.
     */
    fun saveTokenAndRestart(
        context: Context,
        cookie: String,
        visitorData: String,
        dataSyncId: String,
        accountName: String,
        accountEmail: String,
        accountChannelHandle: String,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = context.safeDataStoreEdit { settings ->
                settings.setSensitive(InnerTubeCookieKey, cookie)
                settings.setSensitive(VisitorDataKey, visitorData)
                settings.setSensitive(DataSyncIdKey, dataSyncId)
                settings[AccountNameKey] = accountName
                settings.setSensitive(AccountEmailKey, accountEmail)
                settings.setSensitive(AccountChannelHandleKey, accountChannelHandle)
            }
            if (!saved) {
                Timber.e("saveTokenAndRestart: DataStore write failed — skipping restart to avoid losing credentials")
                return@launch
            }
            withContext(Dispatchers.Main) {
                val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
                intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                context.startActivity(intent)
                Runtime.getRuntime().exit(0)
            }
        }
    }
}
