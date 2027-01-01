/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.metrolist.music.MainActivity
import com.metrolist.music.playback.MusicService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import timber.log.Timber

class TurntableWidgetReceiver : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        triggerRefresh(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        triggerRefresh(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)

        when (intent.action) {
            ACTION_TURNTABLE_PLAY_PAUSE, ACTION_TURNTABLE_NEXT, ACTION_TURNTABLE_PREVIOUS -> {
                val deps = WidgetDependenciesResolver.resolve(context)
                if (deps != null && !deps.userSessionDataManager.hasActiveWorkspace) {
                    resetToIdleWidgets(deps)
                    openAppForSignIn(context)
                    return
                }
                // User interactions from widget buttons can start the service
                // Android allows starting FGS from widget PendingIntent clicks
                val serviceIntent = Intent(context, MusicService::class.java).apply {
                    action = when (intent.action) {
                        ACTION_TURNTABLE_PLAY_PAUSE -> MusicWidgetReceiver.ACTION_PLAY_PAUSE
                        ACTION_TURNTABLE_NEXT -> MusicWidgetReceiver.ACTION_NEXT
                        ACTION_TURNTABLE_PREVIOUS -> MusicWidgetReceiver.ACTION_PREVIOUS
                        else -> intent.action
                    }
                    putExtras(intent)
                }
                try {
                    ContextCompat.startForegroundService(context, serviceIntent)
                } catch (e: Exception) {
                    // Service might be restricted in background
                }
            }

            ACTION_UPDATE_TURNTABLE_WIDGET -> triggerRefresh(context)
        }
    }

    private fun triggerRefresh(context: Context) {
        val deps = WidgetDependenciesResolver.resolve(context)
        val isSignedIn = deps?.userSessionDataManager?.hasActiveWorkspace == true
        // Only trigger update through MusicService if it's already running and signed in.
        // This prevents BackgroundServiceStartNotAllowedException on Android 14+.
        if (MusicService.isRunning && (deps == null || isSignedIn)) {
            val intent = Intent(context, MusicService::class.java).apply {
                action = ACTION_UPDATE_TURNTABLE_WIDGET
            }
            try {
                context.startService(intent)
                return
            } catch (e: Exception) {
                // Service might be restricted in background; fall through to safe manager refresh
            }
        }
        val manager = deps?.metrolistWidgetManager ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                manager.refreshWidgetsWhenServiceStopped()
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to refresh turntable widgets")
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun resetToIdleWidgets(deps: WidgetDependencies) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                deps.metrolistWidgetManager.updateIdleWidgets(includePlaylistWidget = true)
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to reset turntable widgets to idle")
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun openAppForSignIn(context: Context) {
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
            )
        }
    }

    companion object {
        private const val TAG = "TurntableWidgetReceiver"
        const val ACTION_TURNTABLE_PLAY_PAUSE = "com.metrolist.music.widget.TURNTABLE_PLAY_PAUSE"
        const val ACTION_TURNTABLE_NEXT = "com.metrolist.music.widget.TURNTABLE_NEXT"
        const val ACTION_TURNTABLE_PREVIOUS = "com.metrolist.music.widget.TURNTABLE_PREVIOUS"
        const val ACTION_UPDATE_TURNTABLE_WIDGET = "com.metrolist.music.widget.UPDATE_TURNTABLE_WIDGET"
    }
}
