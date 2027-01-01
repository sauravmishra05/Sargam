package com.dpi

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import timber.log.Timber
import kotlin.math.roundToInt

/**
 * Configuration class for adjusting screen density dynamically.
 * Applies density scaling to the entire application and maintains it across activity lifecycle events.
 */
internal class DensityConfiguration(
    private val densityScale: Float
) : ActivityLifecycleManager() {

    internal var originalDensityDpi: Int = 0
        private set

    /**
     * Applies the density scaling to the application context.
     * This method should be called once during initialization.
     */
    fun applyDensityScaling(
        context: Context,
        application: Application? = context.applicationContext as? Application,
    ) {
        if (!isValidDensityScale(densityScale) || densityScale == 1.0f) return
        if (application == null) return

        try {
            val resources = context.resources
            val config = Configuration(resources.configuration)
            if (config.densityDpi <= 0) return

            val scaledDpi = computeScaledDensityDpi(config.densityDpi, densityScale) ?: return

            // Capture original density before registering lifecycle callbacks.
            originalDensityDpi = config.densityDpi
            if (!initialize(application)) {
                originalDensityDpi = 0
                return
            }

            updateDensityDpi(config, resources, scaledDpi)
        } catch (e: Exception) {
            originalDensityDpi = 0
            Timber.tag(TAG).w(e, "Failed to apply configuration")
        }
    }

    /**
     * Updates the density DPI in the configuration and applies it to resources.
     */
    private fun updateDensityDpi(
        config: Configuration,
        resources: Resources,
        newDensityDpi: Int,
    ) {
        config.densityDpi = newDensityDpi
        Timber.tag(TAG).i("Updated densityDpi to: $newDensityDpi")
        @Suppress("DEPRECATION")
        resources.updateConfiguration(config, resources.displayMetrics)
    }

    /**
     * Reapply density scaling when an activity is created.
     */
    override fun onActivityCreated(activity: Activity) {
        applyDensityToActivity(activity)
    }

    /**
     * Reapply density scaling when an activity is resumed.
     */
    override fun onActivityResumed(activity: Activity) {
        applyDensityToActivity(activity)
    }

    /**
     * Reapply density scaling when an activity is started.
     */
    override fun onActivityStarted(activity: Activity) {
        applyDensityToActivity(activity)
    }

    /**
     * Applies the density configuration to a specific activity's resources.
     */
    private fun applyDensityToActivity(activity: Activity) {
        if (!isValidDensityScale(densityScale) || densityScale == 1.0f || originalDensityDpi <= 0) return
        try {
            val newDensityDpi = computeScaledDensityDpi(originalDensityDpi, densityScale) ?: return
            val configCopy = Configuration(activity.resources.configuration)
            updateDensityDpi(configCopy, activity.resources, newDensityDpi)
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to update density for activity")
        }
    }

    companion object {
        private val TAG = DensityConfiguration::class.java.simpleName

        internal const val MIN_DENSITY_SCALE = 0.25f
        internal const val MAX_DENSITY_SCALE = 4.0f
        internal const val MAX_DENSITY_DPI = 1280

        internal fun isValidDensityScale(scale: Float): Boolean =
            scale.isFinite() && scale in MIN_DENSITY_SCALE..MAX_DENSITY_SCALE

        internal fun computeScaledDensityDpi(
            originalDpi: Int,
            scale: Float,
        ): Int? {
            if (originalDpi <= 0 || !isValidDensityScale(scale)) return null
            val scaledDpi = originalDpi.toDouble() * scale.toDouble()
            if (!scaledDpi.isFinite() || scaledDpi > MAX_DENSITY_DPI) return null
            val rounded = scaledDpi.roundToInt()
            return rounded.takeIf { it in 1..MAX_DENSITY_DPI }
        }
    }
}
