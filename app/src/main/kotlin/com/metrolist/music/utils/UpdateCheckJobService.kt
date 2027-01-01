/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.metrolist.music.BuildConfig
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.constants.CheckForUpdatesKey
import com.metrolist.music.constants.UpdateNotificationsEnabledKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Schedules a periodic, network-constrained background update check using Android's
 * built-in [JobScheduler] (zero extra dependencies, survives device reboots).
 */
object UpdateCheckScheduler {
    private const val TAG = "UpdateCheckScheduler"
    const val PERIODIC_UPDATE_CHECK_JOB_ID = 41010
    private const val PERIODIC_INTERVAL_MS = 12L * 60L * 60L * 1000L // 12 hours

    fun schedulePeriodicCheck(context: Context) {
        if (!BuildConfig.UPDATER_AVAILABLE) {
            cancel(context)
            return
        }
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        if (scheduler.getPendingJob(PERIODIC_UPDATE_CHECK_JOB_ID) != null) {
            return
        }
        val component = ComponentName(context, UpdateCheckJobService::class.java)
        val jobInfo = JobInfo.Builder(PERIODIC_UPDATE_CHECK_JOB_ID, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(PERIODIC_INTERVAL_MS)
            .setPersisted(true)
            .build()
        val result = runCatching { scheduler.schedule(jobInfo) }.getOrNull()
        Timber.tag(TAG).d("Scheduled periodic update check job: result=$result")
    }

    fun cancel(context: Context) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        runCatching {
            scheduler.cancel(PERIODIC_UPDATE_CHECK_JOB_ID)
        }.onFailure { e ->
            Timber.tag(TAG).w(e, "Failed cancelling periodic update check job")
        }
    }
}

internal fun shouldSendUpdateNotification(
    latestVersion: String,
    lastNotifiedVersion: String?,
): Boolean {
    val trimmedLatest = latestVersion.trim()
    if (trimmedLatest.isEmpty()) return false
    return !trimmedLatest.equals(lastNotifiedVersion?.trim(), ignoreCase = true)
}

class UpdateCheckJobService : JobService() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private var activeJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!BuildConfig.UPDATER_AVAILABLE) {
            UpdateCheckScheduler.cancel(applicationContext)
            jobFinished(params, false)
            return false
        }

        activeJob?.cancel()
        activeJob = serviceScope.launch {
            try {
                val updatesEnabled = dataStore.getSuspend(CheckForUpdatesKey, true)
                val notifEnabled = dataStore.getSuspend(UpdateNotificationsEnabledKey, true)
                if (!updatesEnabled || !notifEnabled) {
                    UpdateCheckScheduler.cancel(applicationContext)
                    return@launch
                }

                Updater.checkForUpdate(forceRefresh = true).onSuccess { (releaseInfo, hasUpdate) ->
                    if (releaseInfo == null || !hasUpdate) return@onSuccess
                    if (Updater.getReleaseAssetForCurrentVariant(releaseInfo) == null) return@onSuccess

                    val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    val lastNotified = prefs.getString(KEY_LAST_NOTIFIED_VERSION, null)
                    if (!shouldSendUpdateNotification(releaseInfo.versionName, lastNotified)) {
                        return@onSuccess
                    }

                    if (postUpdateNotification(releaseInfo.versionName)) {
                        prefs.edit {
                            putString(KEY_LAST_NOTIFIED_VERSION, releaseInfo.versionName)
                        }
                    }
                }.onFailure { e ->
                    Timber.tag(TAG).d(e, "Background update check failed")
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeJob?.cancel()
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private fun postUpdateNotification(versionName: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        val notificationManager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            UPDATES_CHANNEL_ID,
            getString(R.string.update_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = getString(R.string.update_channel_desc)
        }
        notificationManager?.createNotificationChannel(channel)

        val intent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_TRIGGER_VERIFIED_UPDATE
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            UPDATE_NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(this, UPDATES_CHANNEL_ID)
            .setSmallIcon(R.drawable.update)
            .setContentTitle(getString(R.string.update_available_title))
            .setContentText(versionName)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        NotificationManagerCompat.from(this).notify(UPDATE_NOTIFICATION_ID, notification)
        return true
    }

    companion object {
        private const val TAG = "UpdateCheckJobService"
        private const val UPDATES_CHANNEL_ID = "updates"
        private const val UPDATE_NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "sargam_update_notifications"
        private const val KEY_LAST_NOTIFIED_VERSION = "last_notified_version"
    }
}
