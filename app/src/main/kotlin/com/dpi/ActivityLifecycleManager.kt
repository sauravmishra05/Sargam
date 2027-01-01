package com.dpi

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import timber.log.Timber
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages activity lifecycle events and associated logic.
 * Provides hooks for monitoring and responding to activity lifecycle changes.
 */
abstract class ActivityLifecycleManager : BaseLifecycleContentProvider() {

    private val activeActivities: MutableSet<Activity> =
        Collections.newSetFromMap(ConcurrentHashMap())

    private val handler = Handler(Looper.getMainLooper())
    private val callbacksRegistered = AtomicBoolean(false)

    private val activityTimerRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!enableActivityTimer || activeActivities.isEmpty()) return
            try {
                activeActivities.forEach { activity ->
                    try {
                        onActivityTimer(activity)
                    } catch (e: Exception) {
                        Timber.tag(TAG).w(e, "Error in activity timer")
                    }
                }
                if (enableActivityTimer && activeActivities.isNotEmpty()) {
                    handler.postDelayed(this, activityTimerDelayMillis.coerceAtLeast(1).toLong())
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Error in activity timer runnable")
            }
        }
    }

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            this@ActivityLifecycleManager.onActivityCreated(activity)
        }

        override fun onActivityStarted(activity: Activity) {
            this@ActivityLifecycleManager.onActivityStarted(activity)
        }

        override fun onActivityResumed(activity: Activity) {
            activeActivities.add(activity)
            startTimerIfNeeded()
            this@ActivityLifecycleManager.onActivityResumed(activity)
        }

        override fun onActivityPaused(activity: Activity) {
            activeActivities.remove(activity)
            stopTimerIfIdle()
            this@ActivityLifecycleManager.onActivityPaused(activity)
        }

        override fun onActivityStopped(activity: Activity) {
            this@ActivityLifecycleManager.onActivityStopped(activity)
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityDestroyed(activity: Activity) {
            activeActivities.remove(activity)
            stopTimerIfIdle()
            this@ActivityLifecycleManager.onActivityDestroyed(activity)
        }
    }

    protected open val enableActivityTimer: Boolean
        get() = false

    protected open val activityTimerDelayMillis: Int
        get() = 3000

    protected open fun onActivityTimer(activity: Activity) {}

    private fun startTimerIfNeeded() {
        if (!enableActivityTimer || activeActivities.isEmpty()) return
        handler.removeCallbacks(activityTimerRunnable)
        handler.post(activityTimerRunnable)
    }

    private fun stopTimerIfIdle() {
        if (activeActivities.isEmpty()) {
            handler.removeCallbacks(activityTimerRunnable)
        }
    }

    fun initialize(application: Application): Boolean {
        if (!callbacksRegistered.compareAndSet(false, true)) {
            return true
        }

        return try {
            if (!onInit(application)) {
                callbacksRegistered.set(false)
                return false
            }

            application.registerActivityLifecycleCallbacks(lifecycleCallbacks)
            true
        } catch (e: Exception) {
            callbacksRegistered.set(false)
            Timber.tag(TAG).w(e, "Failed to register activity lifecycle callbacks")
            false
        }
    }

    override fun onCreate(): Boolean {
        val application = context?.applicationContext as? Application ?: context as? Application ?: return true
        initialize(application)
        return true
    }

    protected open fun onInit(application: Application): Boolean = true

    protected open fun onActivityCreated(activity: Activity) {}
    protected open fun onActivityStarted(activity: Activity) {}
    protected open fun onActivityResumed(activity: Activity) {}
    protected open fun onActivityPaused(activity: Activity) {}
    protected open fun onActivityStopped(activity: Activity) {}
    protected open fun onActivityDestroyed(activity: Activity) {}

    companion object {
        private val TAG = ActivityLifecycleManager::class.java.simpleName
    }
}
