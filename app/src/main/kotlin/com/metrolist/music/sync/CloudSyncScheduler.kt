/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

interface CloudSyncScheduler {
    fun schedulePeriodicSync()

    fun scheduleRetrySync()

    fun cancelAll()
}

/**
 * Schedules network-constrained background sync and exponential-backoff retries
 * using Android's built-in [JobScheduler]. Fixed job IDs coalesce duplicate
 * periodic or retry requests cleanly without extra dependencies.
 */
@Singleton
class JobSchedulerCloudSyncScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : CloudSyncScheduler {
    private val jobScheduler: JobScheduler?
        get() = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler

    override fun schedulePeriodicSync() {
        val scheduler = jobScheduler ?: return
        if (scheduler.getPendingJob(PERIODIC_SYNC_JOB_ID) != null) {
            return
        }
        val component = ComponentName(context, CloudSyncJobService::class.java)
        val jobInfo = JobInfo.Builder(PERIODIC_SYNC_JOB_ID, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(PERIODIC_INTERVAL_MS)
            .setPersisted(true)
            .build()
        val result = runCatching { scheduler.schedule(jobInfo) }.getOrNull()
        Timber.tag(TAG).d("Scheduled periodic cloud sync job: result=$result")
    }

    override fun scheduleRetrySync() {
        val scheduler = jobScheduler ?: return
        if (scheduler.getPendingJob(RETRY_SYNC_JOB_ID) != null) {
            return
        }
        val component = ComponentName(context, CloudSyncJobService::class.java)
        val jobInfo = JobInfo.Builder(RETRY_SYNC_JOB_ID, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(RETRY_MIN_LATENCY_MS)
            .setBackoffCriteria(RETRY_INITIAL_BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .build()
        val result = runCatching { scheduler.schedule(jobInfo) }.getOrNull()
        Timber.tag(TAG).d("Scheduled retry cloud sync job: result=$result")
    }

    override fun cancelAll() {
        val scheduler = jobScheduler ?: return
        runCatching {
            scheduler.cancel(PERIODIC_SYNC_JOB_ID)
            scheduler.cancel(RETRY_SYNC_JOB_ID)
        }.onFailure { e ->
            Timber.tag(TAG).w(e, "Failed cancelling cloud sync jobs")
        }
    }

    companion object {
        private const val TAG = "CloudSyncScheduler"
        const val PERIODIC_SYNC_JOB_ID = 41001
        const val RETRY_SYNC_JOB_ID = 41002
        private const val PERIODIC_INTERVAL_MS = 6L * 60L * 60L * 1000L
        private const val RETRY_MIN_LATENCY_MS = 15_000L
        private const val RETRY_INITIAL_BACKOFF_MS = 30_000L
    }
}
