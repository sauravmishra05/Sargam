/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import android.app.job.JobParameters
import android.app.job.JobService
import com.metrolist.music.auth.SessionIdentity
import com.metrolist.music.auth.UserSessionDataManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CloudSyncJobEntryPoint {
    fun cloudSyncManager(): CloudSyncManager
    fun userSessionDataManager(): UserSessionDataManager
    fun cloudSyncScheduler(): CloudSyncScheduler
}

internal fun resolveAuthorizedCloudSyncUid(identity: SessionIdentity): String? =
    (identity as? SessionIdentity.GoogleAuthenticated)
        ?.uid
        ?.takeIf { it.isNotBlank() && !it.startsWith(UserSessionDataManager.LOCAL_GUEST_WORKSPACE_PREFIX) }

class CloudSyncJobService : JobService() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private var activeSyncJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val entryPoint = runCatching {
            EntryPointAccessors.fromApplication(
                applicationContext,
                CloudSyncJobEntryPoint::class.java,
            )
        }.getOrElse { error ->
            Timber.tag(TAG).e(error, "Unable to resolve CloudSync dependencies for background sync job")
            jobFinished(params, false)
            return false
        }

        val sessionManager = entryPoint.userSessionDataManager()
        val scheduler = entryPoint.cloudSyncScheduler()
        val expectedUid = resolveAuthorizedCloudSyncUid(sessionManager.sessionIdentityValue)
        if (expectedUid == null) {
            Timber.tag(TAG).i("Terminating background cloud sync job: no Google-authenticated session active")
            scheduler.cancelAll()
            jobFinished(params, false)
            return false
        }

        val manager = entryPoint.cloudSyncManager()
        activeSyncJob?.cancel()
        activeSyncJob = serviceScope.launch {
            val currentUid = resolveAuthorizedCloudSyncUid(sessionManager.sessionIdentityValue)
            if (currentUid != expectedUid) {
                Timber.tag(TAG).i("Skipping stale background cloud sync job after session change")
                if (currentUid == null) {
                    scheduler.cancelAll()
                }
                jobFinished(params, false)
                return@launch
            }
            val result = manager.syncNow(SyncTrigger.SCHEDULED_BACKGROUND)
            val stillSameUid = resolveAuthorizedCloudSyncUid(sessionManager.sessionIdentityValue) == expectedUid
            if (!stillSameUid && resolveAuthorizedCloudSyncUid(sessionManager.sessionIdentityValue) == null) {
                scheduler.cancelAll()
            }
            val needsReschedule = stillSameUid && !result.success && (result.failureType?.isRetryable == true)
            jobFinished(params, needsReschedule)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeSyncJob?.cancel()
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private const val TAG = "CloudSyncJobService"
    }
}
