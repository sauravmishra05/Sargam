/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.widget.Toast
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.KeyEvent
import android.view.Menu
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.coroutineScope
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.offline.Download
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.toBitmap
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.constants.AppBarHeight
import com.metrolist.music.ui.component.OfflineBanner
import com.metrolist.music.ui.component.UpdateDialog
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.constants.AppLanguageKey
import com.metrolist.music.constants.CheckForUpdatesKey
import com.metrolist.music.constants.CropAlbumArtKey
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.constants.DefaultOpenTabKey
import com.metrolist.music.constants.DisableScreenshotKey
import com.metrolist.music.constants.DynamicThemeKey
import com.metrolist.music.constants.EnableHighRefreshRateKey
import com.metrolist.music.constants.EnableLandscapeScalingKey
import com.metrolist.music.constants.ExperimentalLyricsKey
import com.metrolist.music.constants.GridItemSize
import com.metrolist.music.constants.GridItemsSizeKey
import com.metrolist.music.constants.LastSeenVersionKey
import com.metrolist.music.constants.ListenTogetherInTopBarKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.constants.LyricsProviderOrderKey
import com.metrolist.music.constants.MiniPlayerBottomSpacing
import com.metrolist.music.constants.MiniPlayerHeight
import com.metrolist.music.constants.NavigationBarAnimationSpec
import com.metrolist.music.constants.NavigationBarHeight
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.constants.PauseSearchHistoryKey
import com.metrolist.music.constants.PreferredLyricsProvider
import com.metrolist.music.constants.PreferredLyricsProviderKey
import com.metrolist.music.constants.PureBlackKey
import com.metrolist.music.constants.SYSTEM_DEFAULT
import com.metrolist.music.constants.SelectedThemeColorKey
import com.metrolist.music.constants.SimpMusicMigrationDoneKey
import com.metrolist.music.constants.SlimNavBarHeight
import com.metrolist.music.constants.SlimNavBarKey
import com.metrolist.music.constants.StopMusicOnTaskClearKey
import com.metrolist.music.constants.SwipeToSongKey
import com.metrolist.music.constants.UpdateNotificationsEnabledKey
import com.metrolist.music.constants.UseNewMiniPlayerDesignKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SearchHistory
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.lyrics.LyricsProviderRegistry
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.playback.MusicService
import com.metrolist.music.playback.MusicService.MusicBinder
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.queues.YouTubeQueue
import com.metrolist.music.auth.GoogleAuthRepository
import com.metrolist.music.auth.SessionIdentity
import com.metrolist.music.auth.UserSessionDataManager
import com.metrolist.music.startup.StartupCoordinator
import com.metrolist.music.startup.StartupGateState
import com.metrolist.music.startup.resolveStartupGateState
import com.metrolist.music.ui.screens.auth.StartupErrorScreen
import com.metrolist.music.ui.screens.auth.StartupLoadingScreen
import com.metrolist.music.ui.component.AccountSettingsDialog
import com.metrolist.music.ui.component.AppNavigationBar
import com.metrolist.music.ui.component.AppNavigationRail
import com.metrolist.music.ui.component.SplashScreenAnimation
import com.metrolist.music.ui.component.BottomSheetMenu
import com.metrolist.music.ui.component.BottomSheetPage
import com.metrolist.music.ui.component.LocalBottomSheetPageState
import com.metrolist.music.ui.component.LocalMenuState
import com.metrolist.music.ui.component.rememberBottomSheetState
import com.metrolist.music.ui.component.shimmer.ShimmerTheme
import com.metrolist.music.ui.menu.YouTubeSongMenu
import com.metrolist.music.ui.player.BottomSheetPlayer
import com.metrolist.music.ui.screens.SargamNavTransitions
import com.metrolist.music.ui.screens.Screens
import com.metrolist.music.ui.screens.auth.AuthScreen
import com.metrolist.music.ui.screens.navigationBuilder
import com.metrolist.music.ui.screens.settings.ChangelogScreen
import com.metrolist.music.ui.screens.settings.DarkMode
import com.metrolist.music.ui.screens.settings.NavigationTab
import com.metrolist.music.ui.theme.ColorSaver
import com.metrolist.music.ui.theme.DefaultThemeColor
import com.metrolist.music.ui.theme.MetrolistTheme
import com.metrolist.music.ui.theme.LuminousAmbientBackground
import com.metrolist.music.ui.theme.extractThemeColor
import com.metrolist.music.ui.utils.appBarScrollBehavior
import com.metrolist.music.ui.utils.resetHeightOffset
import com.metrolist.music.utils.IntentSecurityValidator
import com.metrolist.music.utils.LogSanitizer
import com.metrolist.music.utils.ReleaseInfo
import com.metrolist.music.utils.SearchRoutes
import com.metrolist.music.utils.SyncUtils
import com.metrolist.music.utils.Updater
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.utils.getSuspend
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.setAppLocale
import com.metrolist.music.viewmodels.HomeViewModel
import com.metrolist.music.widget.PlaylistWidgetReceiver
import com.valentinilk.shimmer.LocalShimmerTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.Locale
import javax.inject.Inject

@Suppress("DEPRECATION", "ASSIGNED_BUT_NEVER_ACCESSED_VARIABLE")
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_SEARCH = "com.metrolist.music.action.SEARCH"
        const val ACTION_LIBRARY = "com.metrolist.music.action.LIBRARY"
        const val ACTION_RECOGNITION = "com.metrolist.music.action.RECOGNITION"
        const val ACTION_OPEN_WIDGET_TARGET = "com.metrolist.music.action.OPEN_WIDGET_TARGET"
        const val EXTRA_AUTO_START_RECOGNITION = "auto_start_recognition"
        const val EXTRA_WIDGET_TARGET_TYPE = "widget_target_type"
        const val EXTRA_WIDGET_TARGET_ID = "widget_target_id"
        const val ACTION_TRIGGER_VERIFIED_UPDATE = "com.metrolist.music.action.TRIGGER_VERIFIED_UPDATE"
    }

    @Inject
    lateinit var database: MusicDatabase

    @Inject
    lateinit var downloadUtil: DownloadUtil

    @Inject
    lateinit var syncUtils: SyncUtils

    @Inject
    lateinit var listenTogetherManager: com.metrolist.music.listentogether.ListenTogetherManager

    @Inject
    lateinit var googleAuthRepository: GoogleAuthRepository

    @Inject
    lateinit var userSessionDataManager: UserSessionDataManager

    @Inject
    lateinit var startupCoordinator: StartupCoordinator

    private var pendingIntent: Intent? = null
    private var initialIntentConsumed = false
    private var hasActiveIntentListener = false
    private var latestVersionName by mutableStateOf(BuildConfig.VERSION_NAME)
    @Volatile
    private var stopMusicOnTaskClearCached = false

    // Keep PlayerConnection as regular property - NOT mutableStateOf to prevent UI recomposition
    // when it becomes null during onStop. Only update the snapshot for Compose when needed.
    private var playerConnection: PlayerConnection? = null

    // This is the snapshot we pass to Compose - changes here trigger recomposition
    private var playerConnectionSnapshot by mutableStateOf<PlayerConnection?>(null)

    private var isServiceBound = false

    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                service: IBinder?,
            ) {
                if (service is MusicBinder) {
                    playerConnection = PlayerConnection(this@MainActivity, service, database, lifecycleScope)
                    playerConnectionSnapshot = playerConnection
                    listenTogetherManager.setPlayerConnection(playerConnection)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                // Disconnect Listen Together manager
                listenTogetherManager.setPlayerConnection(null)
                playerConnection?.dispose()
                // DO NOT null out playerConnection here - keep it for when service reconnects
                // DO NOT update playerConnectionSnapshot - this is the key to preventing recomposition
            }
        }

    private fun safeUnbindService(source: String) {
        if (!isServiceBound) return
        try {
            unbindService(serviceConnection)
        } catch (e: IllegalArgumentException) {
            Timber.tag("MainActivity").w(e, "Service was not bound when attempting to unbind in $source")
        } finally {
            isServiceBound = false
            listenTogetherManager.setPlayerConnection(null)
            playerConnection?.dispose()
            // DO NOT null out playerConnection here - keep it for reconnection
            // DO NOT update playerConnectionSnapshot - this prevents UI recomposition
        }
    }

    private var hasRequestedAudioPermission = false

    fun requestAudioPermissionIfNeeded() {
        if (hasRequestedAudioPermission) return
        hasRequestedAudioPermission = true

        val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        if (ContextCompat.checkSelfPermission(this, audioPermission) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(audioPermission), 1001)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            NOTIFICATION_PERMISSION_REQUEST_CODE -> {
                when (classifyPermissionResult(grantResults)) {
                    PermissionResultOutcome.Granted -> {
                        Timber.tag("MainActivity").d("Notification permission granted")
                    }
                    PermissionResultOutcome.Denied -> {
                        val shouldRedirectToSettings =
                            shouldShowNotificationSettingsRedirect(
                                sdkInt = Build.VERSION.SDK_INT,
                                isPermissionGranted = false,
                                hasAlreadyPrompted = true,
                                shouldShowRationale =
                                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ActivityCompat.shouldShowRequestPermissionRationale(
                                            this,
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        ),
                            )
                        Timber.tag("MainActivity").d(
                            if (shouldRedirectToSettings) {
                                "Notification permission permanently denied"
                            } else {
                                "Notification permission denied"
                            },
                        )
                    }
                    PermissionResultOutcome.Empty -> {
                        Timber.tag("MainActivity").d("Notification permission result empty")
                    }
                }
            }
            AUDIO_PERMISSION_REQUEST_CODE -> {
                when (classifyPermissionResult(grantResults)) {
                    PermissionResultOutcome.Granted -> {
                        Timber.tag("MainActivity").d("Audio storage permission granted")
                    }
                    PermissionResultOutcome.Denied -> {
                        Timber.tag("MainActivity").d("Audio storage permission denied")
                    }
                    PermissionResultOutcome.Empty -> {
                        Timber.tag("MainActivity").d("Audio storage permission result empty")
                    }
                }
            }
        }
    }

    private var hasPromptedBatteryOptimization = false

    fun requestIgnoreBatteryOptimizationIfNeeded() {
        if (hasPromptedBatteryOptimization) return
        hasPromptedBatteryOptimization = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
            if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = android.net.Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    try {
                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        startActivity(intent)
                    } catch (e2: Exception) {
                        Timber.w(e2, "Failed to open battery optimization settings")
                    }
                }
            }
        }
    }

    internal fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        val isGranted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        val prefs = getSharedPreferences(NOTIFICATION_PERMISSION_PREFS_NAME, MODE_PRIVATE)
        val hasAlreadyPrompted = prefs.getBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, false)

        if (!shouldRequestNotificationPermission(Build.VERSION.SDK_INT, isGranted, hasAlreadyPrompted)) {
            return
        }

        // Commit synchronously before launching so a failed write cannot cause an unpersisted prompt loop.
        val canLaunch =
            persistAndShouldRequestNotificationPermission(
                sdkInt = Build.VERSION.SDK_INT,
                isPermissionGranted = isGranted,
                hasAlreadyPrompted = hasAlreadyPrompted,
                persistPrompted = {
                    prefs.edit().putBoolean(KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION, true).commit()
                },
            )
        if (!canLaunch) return

        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            NOTIFICATION_PERMISSION_REQUEST_CODE,
        )
    }

    fun openAppNotificationSettings() {
        val intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            try {
                val fallback =
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = android.net.Uri.fromParts("package", packageName, null)
                    }
                startActivity(fallback)
            } catch (e2: Exception) {
                Timber.tag("MainActivity").w(e2, "Failed to open notification settings")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Battery optimization exemption is user-initiated from Settings (e.g. AlarmSettings)
        // and must not be launched unsolicited alongside runtime permission prompts.
        requestNotificationPermissionIfNeeded()

        // Start the playback service explicitly once so it can outlive binding.
        // Re-issuing startForegroundService() while an existing service instance is already
        // running can trigger "did not then call startForeground" on some Android 9 devices
        // when the framework expects a fresh foreground promotion for that start request.
        if (!MusicService.isRunning) {
            val serviceIntent = Intent(this, MusicService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ContextCompat.startForegroundService(this, serviceIntent)
                } else {
                    startService(serviceIntent)
                }
            } catch (e: Exception) {
                Timber.w(e, "Failed to start foreground service")
            }
        }

        // Bind to service - if already bound, this is a no-op but ensures we stay connected
        if (!isServiceBound) {
            bindService(
                Intent(this, MusicService::class.java),
                serviceConnection,
                BIND_AUTO_CREATE,
            )
            isServiceBound = true
        }
    }

    override fun onStop() {
        // Keep the service binding, PlayerConnection and Listen Together wiring alive while
        // the Activity is backgrounded. The MusicService is a foreground service and keeps
        // running, so the host must keep reporting playback state to the LT server; detaching
        // the player listener here used to break LT for any host that wasn't staring at the
        // app the whole session. Full teardown happens in onDestroy() via safeUnbindService().
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) {
            listenTogetherManager.disconnect()
        }
        super.onDestroy()
        // Use effective playing state so Cast (local player paused, remote playing) is included.
        val stopServiceOnClear =
            stopMusicOnTaskClearCached &&
                playerConnection?.isEffectivelyPlaying?.value == true &&
                isFinishing

        // Full cleanup - only on actual destroy
        playerConnection?.dispose()
        playerConnection = null
        playerConnectionSnapshot = null

        // Unbind before stopService: a started+bound service does not stop until all clients unbind.
        safeUnbindService("onDestroy()")

        if (stopServiceOnClear) {
            stopService(Intent(this, MusicService::class.java))
        }
    }

    override fun onNewIntent(intent: Intent) {
        if (!hasActiveIntentListener) {
            pendingIntent = intent
        }
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun applyRefreshRatePolicy(enableHighRefreshRate: Boolean) {
        try {
            val lp = window.attributes
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val displayObj = display ?: @Suppress("DEPRECATION") window.windowManager.defaultDisplay
                val currentMode = displayObj?.mode
                val allModes = displayObj?.supportedModes
                if (allModes.isNullOrEmpty()) return

                val candidateModes = if (currentMode != null) {
                    val sameResModes = allModes.filter {
                        it.physicalWidth == currentMode.physicalWidth &&
                            it.physicalHeight == currentMode.physicalHeight
                    }
                    if (sameResModes.isNotEmpty()) sameResModes else allModes.toList()
                } else {
                    allModes.toList()
                }

                val targetMode = if (enableHighRefreshRate) {
                    candidateModes.maxByOrNull { it.refreshRate }
                } else {
                    candidateModes.firstOrNull { kotlin.math.abs(it.refreshRate - 60f) < 1f }
                        ?: candidateModes.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }
                }

                val targetModeId = targetMode?.modeId ?: 0
                val targetRefreshRate = targetMode?.refreshRate ?: if (enableHighRefreshRate) 0f else 60f

                if (lp.preferredDisplayModeId != targetModeId || lp.preferredRefreshRate != targetRefreshRate) {
                    lp.preferredDisplayModeId = targetModeId
                    lp.preferredRefreshRate = targetRefreshRate
                    window.attributes = lp
                    Timber.tag("MainActivity").d(
                        "Applied refresh rate policy (high=$enableHighRefreshRate): ${targetRefreshRate}Hz (mode $targetModeId)"
                    )
                }
            } else {
                val targetRefreshRate = if (enableHighRefreshRate) 0f else 60f
                if (lp.preferredRefreshRate != targetRefreshRate) {
                    lp.preferredRefreshRate = targetRefreshRate
                    window.attributes = lp
                }
            }
        } catch (e: Exception) {
            Timber.tag("MainActivity").w(e, "Failed to apply refresh rate policy")
        }
    }

    @SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_LTR
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // Initialize Listen Together manager
        listenTogetherManager.initialize()

        if (BuildConfig.DEBUG) {
            try {
                val crashFile = java.io.File(filesDir, "latest_crash.txt")
                if (crashFile.exists()) {
                    val crashText = LogSanitizer.redact(crashFile.readText())
                    Timber.tag("PREVIOUS_CRASH").e("Previous Crash Stacktrace:\n$crashText")
                }
            } catch (e: Exception) {
                Timber.w(e, "Failed to read previous crash log")
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[StopMusicOnTaskClearKey] ?: false }
                .distinctUntilChanged()
                .collectLatest { stopMusicOnTaskClearCached = it }
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val systemDefaultLocale = Locale.getDefault()
            lifecycleScope.launch(Dispatchers.IO) {
                dataStore.data
                    .map { it[AppLanguageKey] }
                    .distinctUntilChanged()
                    .collectLatest { appLanguage ->
                        val targetLocale =
                            appLanguage
                                ?.takeUnless { it == SYSTEM_DEFAULT || it.isBlank() }
                                ?.let { Locale.forLanguageTag(it) }
                                ?: systemDefaultLocale
                        withContext(Dispatchers.Main) {
                            val currentLocale = resources.configuration.locales.get(0)
                            if (currentLocale != targetLocale) {
                                setAppLocale(this@MainActivity, targetLocale)
                            }
                        }
                    }
            }
        }

        lifecycleScope.launch {
            dataStore.data
                .map { it[DisableScreenshotKey] ?: false }
                .distinctUntilChanged()
                .collectLatest {
                    if (it) {
                        window.setFlags(
                            WindowManager.LayoutParams.FLAG_SECURE,
                            WindowManager.LayoutParams.FLAG_SECURE,
                        )
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
        }

        // Defer migration and version tracking to avoid blocking first frame
        lifecycleScope.launch(Dispatchers.IO) {
            val preferences = dataStore.data.first()
            val currentVersion = BuildConfig.VERSION_NAME

            // SimpMusic Removal Migration
            if (preferences[SimpMusicMigrationDoneKey] != true) {
                safeDataStoreEdit { settings ->
                    val currentOrder = settings[LyricsProviderOrderKey] ?: ""
                    if (currentOrder.contains("SimpMusic")) {
                        val orderList =
                            currentOrder
                                .split(",")
                                .map { it.trim() }
                                .filter { it.isNotBlank() && it != "SimpMusic" }
                                .toMutableList()
                        if (orderList.isEmpty()) {
                            settings[LyricsProviderOrderKey] = ""
                        } else {
                            settings[LyricsProviderOrderKey] = orderList.joinToString(",")
                        }
                    }
                    if (settings[PreferredLyricsProviderKey] == "SIMPMUSIC") {
                        settings[PreferredLyricsProviderKey] = PreferredLyricsProvider.LRCLIB.name
                    }
                    settings[SimpMusicMigrationDoneKey] = true
                    settings[LastSeenVersionKey] = currentVersion
                }
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            safeDataStoreEdit { settings ->
                settings[LastSeenVersionKey] = BuildConfig.VERSION_NAME
            }
        }

        setContent {
            MetrolistApp(
                latestVersionName = latestVersionName,
                onLatestVersionNameChange = { latestVersionName = it },
                playerConnection = playerConnectionSnapshot,
                database = database,
                downloadUtil = downloadUtil,
                syncUtils = syncUtils,
            )
        }
    }

    @SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun MetrolistApp(
        latestVersionName: String,
        onLatestVersionNameChange: (String) -> Unit,
        playerConnection: PlayerConnection?,
        database: MusicDatabase,
        downloadUtil: DownloadUtil,
        syncUtils: SyncUtils,
    ) {
        val networkConnectivityObserver = remember { NetworkConnectivityObserver(this@MainActivity) }
        val isNetworkConnected by networkConnectivityObserver.isNetworkConnected.collectAsStateWithLifecycle()
        var availableUpdateRelease by remember { mutableStateOf<ReleaseInfo?>(null) }
        var updateDialogDismissed by rememberSaveable { mutableStateOf(false) }
        var showSplashScreen by rememberSaveable { mutableStateOf(false) }

        val checkForUpdates by rememberPreference(CheckForUpdatesKey, defaultValue = true)
        var kmpRelease by remember { mutableStateOf<ReleaseInfo?>(null) }
        var kmpUpgradeDismissed by rememberSaveable { mutableStateOf(false) }

        if (BuildConfig.UPDATER_AVAILABLE) {
            LaunchedEffect(checkForUpdates) {
                if (checkForUpdates) {
                    withContext(Dispatchers.IO) {
                        val updatesEnabled = dataStore.getSuspend(CheckForUpdatesKey, true)
                        val notifEnabled = dataStore.getSuspend(UpdateNotificationsEnabledKey, true)
                        if (!updatesEnabled) return@withContext

                        Updater.checkForUpdate().onSuccess { (releaseInfo, hasUpdate) ->
                            if (releaseInfo != null) {
                                onLatestVersionNameChange(releaseInfo.versionName)
                                if (hasUpdate) {
                                    availableUpdateRelease = releaseInfo
                                    if (notifEnabled) {
                                        val asset = Updater.getReleaseAssetForCurrentVariant(releaseInfo)
                                        if (asset != null) {
                                            val intent = Intent(this@MainActivity, MainActivity::class.java).apply {
                                                action = ACTION_TRIGGER_VERIFIED_UPDATE
                                            }

                                            val flags =
                                                PendingIntent.FLAG_UPDATE_CURRENT or
                                                    (PendingIntent.FLAG_IMMUTABLE)
                                            val pending = PendingIntent.getActivity(this@MainActivity, 1001, intent, flags)

                                            val notif =
                                                NotificationCompat
                                                    .Builder(this@MainActivity, "updates")
                                                    .setSmallIcon(R.drawable.update)
                                                    .setContentTitle(getString(R.string.update_available_title))
                                                    .setContentText(releaseInfo.versionName)
                                                    .setContentIntent(pending)
                                                    .setAutoCancel(true)
                                                    .build()

                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                                                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) ==
                                                PackageManager.PERMISSION_GRANTED
                                            ) {
                                                NotificationManagerCompat.from(this@MainActivity).notify(1001, notif)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Updater.getLatestKmpRelease().onSuccess { releaseInfo ->
                            kmpRelease = releaseInfo
                        }
                    }
                } else {
                    onLatestVersionNameChange(BuildConfig.VERSION_NAME)
                    kmpRelease = null
                }
            }
        }

        val enableDynamicTheme by rememberPreference(DynamicThemeKey, defaultValue = true)
        val enableHighRefreshRate by rememberPreference(EnableHighRefreshRateKey, defaultValue = true)

        LaunchedEffect(enableHighRefreshRate) {
            applyRefreshRatePolicy(enableHighRefreshRate)
        }

        val darkTheme by rememberEnumPreference(DarkModeKey, defaultValue = DarkMode.ON)
        val isSystemInDarkTheme = isSystemInDarkTheme()
        val useDarkTheme =
            remember(darkTheme, isSystemInDarkTheme) {
                if (darkTheme == DarkMode.AUTO) isSystemInDarkTheme else darkTheme == DarkMode.ON
            }

        LaunchedEffect(useDarkTheme) {
            setSystemBarAppearance(useDarkTheme)
        }

        val enableLandscapeScaling by rememberPreference(EnableLandscapeScalingKey, defaultValue = false)
        val pureBlackEnabled by rememberPreference(PureBlackKey, defaultValue = false)
        val pureBlack =
            remember(pureBlackEnabled, useDarkTheme) {
                pureBlackEnabled && useDarkTheme
            }

        val (selectedThemeColorInt) = rememberPreference(SelectedThemeColorKey, defaultValue = DefaultThemeColor.toArgb())
        val selectedThemeColor = Color(selectedThemeColorInt)

        val showChangelog = rememberSaveable { mutableStateOf(false) }

        var themeColor by rememberSaveable(stateSaver = ColorSaver) {
            mutableStateOf(selectedThemeColor)
        }

        val themeColorCache = remember { mutableMapOf<String, Color>() }

        LaunchedEffect(selectedThemeColor) {
            if (!enableDynamicTheme) {
                themeColor = selectedThemeColor
            }
        }

        LaunchedEffect(playerConnection, enableDynamicTheme, selectedThemeColor) {
            val playerConnection = playerConnection
            if (!enableDynamicTheme || playerConnection == null) {
                themeColor = selectedThemeColor
                return@LaunchedEffect
            }

            playerConnection.service.currentMediaMetadata
                .distinctUntilChanged { old, new -> old?.id == new?.id }
                .collectLatest { song ->
                    if (song?.thumbnailUrl != null) {
                        val cached = themeColorCache[song.thumbnailUrl]
                        if (cached != null) {
                            withFrameNanos { }
                            themeColor = cached
                            return@collectLatest
                        }
                        withContext(Dispatchers.IO) {
                            try {
                                val result =
                                    imageLoader.execute(
                                        ImageRequest
                                            .Builder(this@MainActivity)
                                            .data(song.thumbnailUrl)
                                            .allowHardware(false)
                                            .memoryCachePolicy(CachePolicy.ENABLED)
                                            .diskCachePolicy(CachePolicy.ENABLED)
                                            .networkCachePolicy(CachePolicy.ENABLED)
                                            .crossfade(false)
                                            .build(),
                                    )
                                val extractedColor = result.image?.toBitmap()?.extractThemeColor() ?: selectedThemeColor
                                themeColorCache[song.thumbnailUrl] = extractedColor
                                withFrameNanos { }
                                themeColor = extractedColor
                            } catch (e: Exception) {
                                withFrameNanos { }
                                themeColor = selectedThemeColor
                            }
                        }
                    } else {
                        themeColor = selectedThemeColor
                    }
                }
        }

        MetrolistTheme(
            darkTheme = useDarkTheme,
            pureBlack = pureBlack,
            themeColor = themeColor,
        ) {
            LuminousAmbientBackground(
                ambientColor = themeColor,
                isDark = useDarkTheme,
                pureBlack = pureBlack,
            ) {
                val currentDensity = LocalDensity.current
            val windowInfo = LocalWindowInfo.current
            val containerSize = windowInfo.containerDpSize
            val smallestDimensionDp = minOf(containerSize.width, containerSize.height)

            val densityScale = remember(smallestDimensionDp, enableLandscapeScaling) {
                if (enableLandscapeScaling) {
                    when {
                        smallestDimensionDp >= 840.dp -> 1.15f
                        smallestDimensionDp >= 720.dp -> 1.1f
                        smallestDimensionDp >= 600.dp -> 1.05f
                        else -> 1.0f
                    }
                } else {
                    1.0f
                }
            }
            val scaledDensity: Density = remember(currentDensity, densityScale) {
                Density(
                    density = currentDensity.density * densityScale,
                    fontScale = currentDensity.fontScale,
                )
            }

            val startupState by startupCoordinator.startupState.collectAsStateWithLifecycle()
            val sessionIdentity by userSessionDataManager.sessionIdentity.collectAsStateWithLifecycle()
            val gateState = remember(startupState, sessionIdentity) {
                resolveStartupGateState(
                    startupState = startupState,
                    sessionIdentity = sessionIdentity,
                )
            }
            val activeWorkspaceKey = (gateState as? StartupGateState.Authenticated)?.uid
            val isSwitchingAccount by userSessionDataManager.isSwitchingAccount.collectAsStateWithLifecycle()
            val pendingLegacyImportPrompt by userSessionDataManager.pendingLegacyImportPrompt.collectAsStateWithLifecycle()
            val authScope = rememberCoroutineScope()

            CompositionLocalProvider(LocalDensity provides scaledDensity) {
            when {
                gateState is StartupGateState.Initializing -> {
                    StartupLoadingScreen(isRestoringSession = false)
                }

                gateState is StartupGateState.RestoringSession -> {
                    StartupLoadingScreen(isRestoringSession = true)
                }

                gateState is StartupGateState.RecoverableError -> {
                    StartupErrorScreen(
                        onRetry = { startupCoordinator.retry() },
                    )
                }

                isSwitchingAccount -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .systemBarsPadding(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = stringResource(R.string.switching_account),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                gateState is StartupGateState.SignedOut || activeWorkspaceKey == null -> {
                    AuthScreen(
                        isOffline = !isNetworkConnected,
                    )
                }

                else -> {
                    val activeUid = activeWorkspaceKey
                    val sessionViewModelStoreOwner = remember(activeUid) {
                        val store = ViewModelStore()
                        object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
                            override val viewModelStore: ViewModelStore = store
                            override val defaultViewModelProviderFactory: ViewModelProvider.Factory
                                get() = this@MainActivity.defaultViewModelProviderFactory
                            override val defaultViewModelCreationExtras: CreationExtras
                                get() = this@MainActivity.defaultViewModelCreationExtras
                        }
                    }
                    DisposableEffect(activeUid) {
                        onDispose {
                            sessionViewModelStoreOwner.viewModelStore.clear()
                        }
                    }

                    CompositionLocalProvider(LocalViewModelStoreOwner provides sessionViewModelStoreOwner) {
                        key(activeUid) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
            ) {
                val density = LocalDensity.current
                val configuration = LocalWindowInfo.current
                val cutoutInsets = WindowInsets.displayCutout
                val windowsInsets = WindowInsets.systemBars
                val bottomInset = with(density) { windowsInsets.getBottom(density).toDp() }
                val bottomInsetDp = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()

                val navController = rememberNavController()

                LaunchedEffect(Unit) {
                    val lastSeenVersion = dataStore.data.first()[LastSeenVersionKey] ?: ""
                    val currentVersion = BuildConfig.VERSION_NAME
                    if (lastSeenVersion != currentVersion) {
                        showChangelog.value = true
                    }
                }

                val homeViewModel: HomeViewModel = hiltViewModel()
                val accountImageUrl by homeViewModel.accountImageUrl.collectAsStateWithLifecycle()
                val navBackStackEntry by navController.currentBackStackEntryAsState()
                val (previousTab, setPreviousTab) = rememberSaveable { mutableStateOf("home") }

                val (listenTogetherInTopBar) = rememberPreference(ListenTogetherInTopBarKey, defaultValue = true)
                val navigationItems =
                    remember(listenTogetherInTopBar) {
                        if (listenTogetherInTopBar) {
                            Screens.MainScreens.filter { it != Screens.ListenTogether }
                        } else {
                            Screens.MainScreens
                        }
                    }
                val routeIndexMap = remember(navigationItems) {
                    navigationItems.mapIndexed { i, s -> s.route to i }.toMap()
                }
                val (slimNav) = rememberPreference(SlimNavBarKey, defaultValue = false)
                val (useNewMiniPlayerDesign) = rememberPreference(UseNewMiniPlayerDesignKey, defaultValue = true)
                val (defaultOpenTabInt) = rememberPreference(DefaultOpenTabKey, defaultValue = NavigationTab.HOME.name)
                val defaultOpenTab = remember(defaultOpenTabInt) {
                    try {
                        NavigationTab.valueOf(defaultOpenTabInt)
                    } catch (_: IllegalArgumentException) {
                        NavigationTab.HOME
                    }
                }
                val tabOpenedFromShortcutName =
                    rememberSaveable {
                        LauncherShortcutHandler.resolveShortcutTab(intent)?.name ?: ""
                    }
                val tabOpenedFromShortcut =
                    remember(tabOpenedFromShortcutName) {
                        tabOpenedFromShortcutName.takeIf { it.isNotEmpty() }?.let { tabName ->
                            runCatching { NavigationTab.valueOf(tabName) }.getOrNull()
                        }
                    }

                val topLevelScreens =
                    remember {
                        listOf(
                            Screens.Home.route,
                            Screens.Library.route,
                            Screens.ListenTogether.route,
                            "settings",
                        )
                    }

                val (query, onQueryChange) =
                    rememberSaveable(stateSaver = TextFieldValue.Saver) {
                        mutableStateOf(TextFieldValue())
                    }

                val pauseSearchHistory by rememberPreference(PauseSearchHistoryKey, defaultValue = false)
                val currentPauseSearchHistory by rememberUpdatedState(pauseSearchHistory)

                val onSearch: (String) -> Unit =
                    remember {
                        { searchQuery ->
                            if (searchQuery.isNotEmpty()) {
                                navController.navigate(SearchRoutes.resultRoute(searchQuery))

                                if (!currentPauseSearchHistory) {
                                    lifecycleScope.launch(Dispatchers.IO) {
                                        runCatching {
                                            database.insert(SearchHistory(query = searchQuery))
                                        }.onFailure { throwable ->
                                            Timber
                                                .tag("MainActivity")
                                                .w(throwable, "Failed to save search history")
                                        }
                                    }
                                }
                            }
                        }
                    }

                val currentRoute by remember {
                    derivedStateOf { navBackStackEntry?.destination?.route }
                }

                val inSearchScreen by remember {
                    derivedStateOf { currentRoute?.startsWith("search/") == true }
                }
                val navigationItemRoutes =
                    remember(navigationItems) {
                        navigationItems.map { it.route }.toSet()
                    }

                val shouldShowNavigationBar =
                    remember(currentRoute, navigationItemRoutes) {
                        currentRoute == null ||
                            navigationItemRoutes.contains(currentRoute) ||
                            currentRoute!!.startsWith("search/")
                    }

                val isLandscape = configuration.containerDpSize.width > configuration.containerDpSize.height
                val isTablet = configuration.containerDpSize.width >= 600.dp

                val showRail = (isLandscape || isTablet) && !inSearchScreen

                val navPadding =
                    if (shouldShowNavigationBar && !showRail) {
                        if (slimNav) SlimNavBarHeight else NavigationBarHeight
                    } else {
                        0.dp
                    }

                val navigationBarHeight by animateDpAsState(
                    targetValue = if (shouldShowNavigationBar && !showRail) NavigationBarHeight else 0.dp,
                    animationSpec = NavigationBarAnimationSpec,
                    label = "navBarHeight",
                )

                val playerBottomSheetState =
                    rememberBottomSheetState(
                        dismissedBound = 0.dp,
                        collapsedBound =
                            bottomInset +
                                (if (!showRail && shouldShowNavigationBar) navPadding else 0.dp) +
                                (if (useNewMiniPlayerDesign) MiniPlayerBottomSpacing else 0.dp) +
                                MiniPlayerHeight,
                        expandedBound = maxHeight,
                    )

                val playerReadyState =
                    playerConnection?.service?.isPlayerReady?.collectAsStateWithLifecycle()
                        ?: remember { mutableStateOf(false) }
                val playerReady by playerReadyState
                val activePlayerConnection = if (playerReady) playerConnection else null

                val playerAwareWindowInsets =
                    remember(
                        bottomInset,
                        shouldShowNavigationBar,
                        playerBottomSheetState.isDismissed,
                        showRail,
                    ) {
                        var bottom = bottomInset
                        if (shouldShowNavigationBar && !showRail) {
                            bottom += NavigationBarHeight
                        }
                        if (!playerBottomSheetState.isDismissed) bottom += MiniPlayerHeight
                        windowsInsets
                            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
                            .add(WindowInsets(top = AppBarHeight, bottom = bottom + 32.dp))
                    }
                appBarScrollBehavior(
                    canScroll = {
                        !inSearchScreen &&
                            (playerBottomSheetState.isCollapsed || playerBottomSheetState.isDismissed)
                    },
                )

                val topAppBarScrollBehavior =
                    appBarScrollBehavior(
                        canScroll = {
                            !inSearchScreen &&
                                (playerBottomSheetState.isCollapsed || playerBottomSheetState.isDismissed)
                        },
                    )

                // Navigation tracking
                LaunchedEffect(navBackStackEntry) {
                    if (inSearchScreen) {
                        val searchQuery =
                            SearchRoutes.decodeQuery(
                                navBackStackEntry?.arguments?.getString("query").orEmpty(),
                            )
                        onQueryChange(
                            TextFieldValue(
                                searchQuery,
                                TextRange(searchQuery.length),
                            ),
                        )
                    } else if (navigationItems.fastAny { it.route == navBackStackEntry?.destination?.route }) {
                        onQueryChange(TextFieldValue())
                    }

                    // Reset scroll behavior for main navigation items
                    if (navigationItems.fastAny { it.route == navBackStackEntry?.destination?.route }) {
                        if (navigationItems.fastAny { it.route == previousTab }) {
                            topAppBarScrollBehavior.state.resetHeightOffset()
                        }
                    }

                    topAppBarScrollBehavior.state.resetHeightOffset()

                    // Collapse player when navigating to equalizer
                    if (navBackStackEntry?.destination?.route == "equalizer" &&
                        playerBottomSheetState.isExpanded
                    ) {
                        playerBottomSheetState.collapseSoft()
                    }

                    // Track previous tab for animations
                    navController.currentBackStackEntry?.destination?.route?.let {
                        setPreviousTab(it)
                    }
                }

                LaunchedEffect(activePlayerConnection) {
                    val player = runCatching { activePlayerConnection?.player }.getOrNull()
                    if (player?.currentMediaItem == null) {
                        if (!playerBottomSheetState.isDismissed) {
                            playerBottomSheetState.dismiss()
                        }
                        return@LaunchedEffect
                    }

                    if (playerBottomSheetState.isDismissed) {
                        playerBottomSheetState.collapseSoft()
                    }
                }

                DisposableEffect(activePlayerConnection, playerBottomSheetState) {
                    val player = runCatching { activePlayerConnection?.player }.getOrNull()
                        ?: return@DisposableEffect onDispose { }
                    val listener =
                        object : Player.Listener {
                            override fun onMediaItemTransition(
                                mediaItem: MediaItem?,
                                reason: Int,
                            ) {
                                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                                    mediaItem != null &&
                                    playerBottomSheetState.isDismissed
                                ) {
                                    playerBottomSheetState.collapseSoft()
                                }
                            }
                        }
                    player.addListener(listener)
                    onDispose {
                        player.removeListener(listener)
                    }
                }

                var shouldShowTopBar by rememberSaveable { mutableStateOf(false) }

                LaunchedEffect(navBackStackEntry, listenTogetherInTopBar) {
                    val currentRoute = navBackStackEntry?.destination?.route
                    val isListenTogetherScreen =
                        currentRoute == Screens.ListenTogether.route ||
                            currentRoute?.startsWith("listen_together_from_topbar") == true
                    shouldShowTopBar = currentRoute in topLevelScreens &&
                        currentRoute != "settings" &&
                        !(isListenTogetherScreen && listenTogetherInTopBar)
                }

                val coroutineScope = rememberCoroutineScope()
                var sharedSong: SongItem? by remember {
                    mutableStateOf(null)
                }
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(Unit) {
                    val intentToHandle = pendingIntent ?: if (!initialIntentConsumed) {
                        initialIntentConsumed = true
                        intent
                    } else {
                        null
                    }
                    pendingIntent = null
                    handleIncomingIntent(intentToHandle, navController, playerBottomSheetState)
                }

                DisposableEffect(navController, playerBottomSheetState) {
                    val listener =
                        Consumer<Intent> { newIntent ->
                            handleIncomingIntent(newIntent, navController, playerBottomSheetState)
                        }

                    hasActiveIntentListener = true
                    addOnNewIntentListener(listener)
                    onDispose {
                        hasActiveIntentListener = false
                        removeOnNewIntentListener(listener)
                    }
                }

                val currentTitleRes =
                    remember(navBackStackEntry) {
                        when (navBackStackEntry?.destination?.route) {
                            Screens.Home.route -> R.string.home
                            Screens.Search.route -> R.string.search
                            Screens.Library.route -> R.string.filter_library
                            Screens.ListenTogether.route -> R.string.together
                            else -> null
                        }
                    }

                var showAccountDialog by remember { mutableStateOf(false) }

                val pauseListenHistory by rememberPreference(PauseListenHistoryKey, defaultValue = false)
                val eventCount by database.eventCount().collectAsStateWithLifecycle(initialValue = 0)
                val showHistoryButton =
                    remember(pauseListenHistory, eventCount) {
                        !(pauseListenHistory && eventCount == 0)
                    }

                val baseBg = if (pureBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainer

                val downloadsState = downloadUtil.downloads.collectAsStateWithLifecycle()
                val swipeToSongState = rememberPreference(SwipeToSongKey, defaultValue = false)
                val cropAlbumArtState = rememberPreference(CropAlbumArtKey, defaultValue = false)
                val gridItemSizeState = rememberEnumPreference(GridItemsSizeKey, GridItemSize.BIG)

                CompositionLocalProvider(
                    LocalDatabase provides database,
                    LocalNavController provides navController,
                    LocalContentColor provides if (pureBlack) Color.White else contentColorFor(MaterialTheme.colorScheme.surface),
                    LocalPlayerConnection provides playerConnection,
                    LocalPlayerAwareWindowInsets provides playerAwareWindowInsets,
                    LocalDownloadUtil provides downloadUtil,
                    LocalDownloadsState provides downloadsState,
                    LocalSwipeToSongState provides swipeToSongState,
                    LocalCropAlbumArtState provides cropAlbumArtState,
                    LocalGridItemSizeState provides gridItemSizeState,
                    LocalShimmerTheme provides ShimmerTheme,
                    LocalSyncUtils provides syncUtils,
                    LocalListenTogetherManager provides listenTogetherManager,
                    LocalChangelogState provides showChangelog,
                    LocalNetworkConnectivity provides networkConnectivityObserver,
                ) {
                    val rootFocusRequester = remember { FocusRequester() }
                    val rootCoroutineScope = rememberCoroutineScope()
                    LaunchedEffect(Unit) {
                        runCatching { rootFocusRequester.requestFocus() }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .focusRequester(rootFocusRequester)
                            .focusable()
                            .onKeyEvent { keyEvent ->
                                if (keyEvent.type == KeyEventType.KeyDown && keyEvent.nativeKeyEvent.repeatCount == 0) {
                                    val isCtrl = keyEvent.isCtrlPressed
                                    when {
                                        isCtrl && keyEvent.key == Key.F -> {
                                            navController.navigate(Screens.Search.route)
                                            true
                                        }
                                        isCtrl && keyEvent.key == Key.One -> {
                                            navController.navigate(Screens.Home.route)
                                            true
                                        }
                                        isCtrl && keyEvent.key == Key.Three -> {
                                            navController.navigate(Screens.Library.route)
                                            true
                                        }
                                        isCtrl && keyEvent.key == Key.Five -> {
                                            navController.navigate("settings")
                                            true
                                        }
                                        keyEvent.key == Key.Escape -> {
                                            if (playerBottomSheetState.isExpanded) {
                                                rootCoroutineScope.launch { playerBottomSheetState.collapseSoft() }
                                                true
                                            } else if (navController.previousBackStackEntry != null) {
                                                navController.popBackStack()
                                                true
                                            } else false
                                        }
                                        else -> {
                                            activePlayerConnection?.let { conn ->
                                                when {
                                                    keyEvent.key == Key.Spacebar -> {
                                                        conn.togglePlayPause()
                                                        true
                                                    }
                                                    isCtrl && keyEvent.key == Key.DirectionRight -> {
                                                        conn.seekToNext()
                                                        true
                                                    }
                                                    isCtrl && keyEvent.key == Key.DirectionLeft -> {
                                                        conn.seekToPrevious()
                                                        true
                                                    }
                                                    !isCtrl && keyEvent.key == Key.DirectionRight -> {
                                                        val player = conn.getPlayerOrNull() ?: return@let false
                                                        val pos = player.currentPosition
                                                        val dur = player.duration
                                                        conn.seekTo((pos + 5000L).coerceAtMost(if (dur > 0) dur else Long.MAX_VALUE))
                                                        true
                                                    }
                                                    !isCtrl && keyEvent.key == Key.DirectionLeft -> {
                                                        val player = conn.getPlayerOrNull() ?: return@let false
                                                        val pos = player.currentPosition
                                                        conn.seekTo((pos - 5000L).coerceAtLeast(0L))
                                                        true
                                                    }
                                                    keyEvent.key == Key.DirectionUp -> {
                                                        val player = conn.getPlayerOrNull() ?: return@let false
                                                        player.volume = (player.volume + 0.1f).coerceIn(0f, 1f)
                                                        true
                                                    }
                                                    keyEvent.key == Key.DirectionDown -> {
                                                        val player = conn.getPlayerOrNull() ?: return@let false
                                                        player.volume = (player.volume - 0.1f).coerceIn(0f, 1f)
                                                        true
                                                    }
                                                    keyEvent.key == Key.M && !isCtrl -> {
                                                        conn.toggleMute()
                                                        true
                                                    }
                                                    keyEvent.key == Key.L && !isCtrl -> {
                                                        conn.toggleLike()
                                                        true
                                                    }
                                                    keyEvent.key == Key.S && !isCtrl -> {
                                                        val player = conn.getPlayerOrNull() ?: return@let false
                                                        player.shuffleModeEnabled = !player.shuffleModeEnabled
                                                        true
                                                    }
                                                    keyEvent.key == Key.R && !isCtrl -> {
                                                        val player = conn.getPlayerOrNull() ?: return@let false
                                                        player.repeatMode = when (player.repeatMode) {
                                                            androidx.media3.common.Player.REPEAT_MODE_OFF -> androidx.media3.common.Player.REPEAT_MODE_ALL
                                                            androidx.media3.common.Player.REPEAT_MODE_ALL -> androidx.media3.common.Player.REPEAT_MODE_ONE
                                                            else -> androidx.media3.common.Player.REPEAT_MODE_OFF
                                                        }
                                                        true
                                                    }
                                                    else -> false
                                                }
                                            } ?: false
                                        }
                                    }
                                } else false
                            }
                    ) {
                    if (availableUpdateRelease != null && !updateDialogDismissed) {
                        UpdateDialog(
                            releaseInfo = availableUpdateRelease!!,
                            onDismiss = { updateDialogDismissed = true }
                        )
                    }

                    if (showChangelog.value) {
                        ChangelogScreen(onDismiss = { showChangelog.value = false })
                    }

                    Scaffold(
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        containerColor = Color.Transparent,
                        contentColor = if (pureBlack) Color.White else MaterialTheme.colorScheme.onBackground,
                        topBar = {
                            Column {
                                OfflineBanner(isOffline = !isNetworkConnected)
                                AnimatedVisibility(
                                    visible = shouldShowTopBar,
                                    enter = fadeIn(animationSpec = tween(durationMillis = 220, easing = SargamNavTransitions.FadeInEasing)),
                                    exit = fadeOut(animationSpec = tween(durationMillis = 120, easing = SargamNavTransitions.FadeOutEasing)),
                                ) {
                                    Row {
                                    TopAppBar(
                                        title = {
                                            Text(
                                                text = currentTitleRes?.let { stringResource(it) } ?: "",
                                                style = MaterialTheme.typography.titleLarge,
                                            )
                                        },
                                        actions = {
                                            if (showHistoryButton) {
                                                IconButton(onClick = { navController.navigate("history") }) {
                                                    Icon(
                                                        painter = painterResource(R.drawable.history),
                                                        contentDescription = stringResource(R.string.history),
                                                    )
                                                }
                                            }
                                            IconButton(onClick = { navController.navigate("stats") }) {
                                                Icon(
                                                    painter = painterResource(R.drawable.stats),
                                                    contentDescription = stringResource(R.string.stats),
                                                )
                                            }
                                            if (listenTogetherInTopBar) {
                                                IconButton(onClick = { navController.navigate("listen_together_from_topbar") }) {
                                                    Icon(
                                                        painter = painterResource(R.drawable.group_outlined),
                                                        contentDescription = stringResource(R.string.together),
                                                    )
                                                }
                                            }
                                            IconButton(onClick = { showAccountDialog = true }) {
                                                BadgedBox(badge = {
                                                    if (latestVersionName != BuildConfig.VERSION_NAME) {
                                                        Badge()
                                                    }
                                                }) {
                                                    if (accountImageUrl != null) {
                                                        AsyncImage(
                                                            model = accountImageUrl,
                                                            contentDescription = stringResource(R.string.account),
                                                            modifier =
                                                                Modifier
                                                                    .size(24.dp)
                                                                    .clip(CircleShape),
                                                        )
                                                    } else {
                                                        Icon(
                                                            painter = painterResource(R.drawable.account),
                                                            contentDescription = stringResource(R.string.account),
                                                            modifier = Modifier.size(24.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        scrollBehavior = topAppBarScrollBehavior,
                                        colors =
                                            TopAppBarDefaults.topAppBarColors(
                                                containerColor = if (pureBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f),
                                                scrolledContainerColor = if (pureBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                                                titleContentColor = MaterialTheme.colorScheme.onSurface,
                                                actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            ),
                                        modifier =
                                            Modifier.windowInsetsPadding(
                                                if (showRail) {
                                                    WindowInsets(left = NavigationBarHeight)
                                                        .add(cutoutInsets.only(WindowInsetsSides.Start))
                                                } else {
                                                    cutoutInsets.only(WindowInsetsSides.Start + WindowInsetsSides.End)
                                                },
                                            ),
                                    )
                                }
                            }
                        }
                    },
                    bottomBar = {
                            val currentBackStackEntry = navController.currentBackStackEntry // reads reactively outside remember

                            val onNavItemClick: (Screens, Boolean) -> Unit =
                                remember(
                                    navController,
                                    coroutineScope,
                                    topAppBarScrollBehavior,
                                    playerBottomSheetState,
                                    currentBackStackEntry,
                                ) {
                                    { screen: Screens, isSelected: Boolean ->
                                        if (playerBottomSheetState.isExpanded) {
                                            playerBottomSheetState.collapseSoft()
                                        }
                                        if (isSelected) {
                                            val targetEntry =
                                                try {
                                                    val route = navController.currentBackStackEntry?.destination?.route
                                                    if (route == SearchRoutes.ROUTE || route == "search_input") {
                                                        // For search screens, use search_input entry
                                                        navController.getBackStackEntry("search_input")
                                                    } else {
                                                        // For other screens, use current entry
                                                        navController.currentBackStackEntry
                                                    }
                                                } catch (e: Exception) {
                                                    null
                                                }

                                            // Use appropriate key based on screen type
                                            if (screen == Screens.Search) {
                                                val current = targetEntry?.savedStateHandle?.get<Int>("scrollToTopCount") ?: 0
                                                targetEntry?.savedStateHandle?.set("scrollToTopCount", current + 1)
                                            } else {
                                                targetEntry?.savedStateHandle?.set("scrollToTop", true)
                                            }

                                            coroutineScope.launch {
                                                topAppBarScrollBehavior.state.resetHeightOffset()
                                            }
                                        } else {
                                            navController.navigate(screen.route) {
                                                popUpTo(navController.graph.startDestinationId) {
                                                    saveState = true
                                                }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        }
                                    }
                                }

                            val onSearchLongClick: () -> Unit =
                                remember(navController) {
                                    {
                                        navController.navigate("recognition") {
                                            launchSingleTop = true
                                        }
                                    }
                                }

                            // Pre-calculate values for graphicsLayer to avoid reading state during composition
                            val navBarTotalHeight = bottomInset + NavigationBarHeight

                            if (!showRail && currentRoute != "wrapped") {
                                Box {
                                    if (activePlayerConnection != null) {
                                        BottomSheetPlayer(
                                            state = playerBottomSheetState,
                                            navController = navController,
                                            pureBlack = pureBlack,
                                        )
                                    }

                                    AppNavigationBar(
                                        navigationItems = navigationItems,
                                        currentRoute = currentRoute,
                                        onItemClick = onNavItemClick,
                                        pureBlack = pureBlack,
                                        slimNav = slimNav,
                                        onSearchLongClick = onSearchLongClick,
                                        modifier =
                                            Modifier
                                                .align(Alignment.BottomCenter)
                                                .height(bottomInset + navPadding)
                                                // Use graphicsLayer instead of offset to avoid recomposition
                                                // graphicsLayer runs during draw phase, not composition phase
                                                .graphicsLayer {
                                                    val navBarHeightPx = navigationBarHeight.toPx()
                                                    val totalHeightPx = navBarTotalHeight.toPx()

                                                    translationY =
                                                        if (navBarHeightPx == 0f) {
                                                            totalHeightPx
                                                        } else {
                                                            // Read progress only during draw phase
                                                            val progress = playerBottomSheetState.progress.coerceIn(0f, 1f)
                                                            val slideOffset = totalHeightPx * progress
                                                            val hideOffset =
                                                                totalHeightPx * (1 - navBarHeightPx / NavigationBarHeight.toPx())
                                                            slideOffset + hideOffset
                                                        }
                                                },
                                    )

                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .align(Alignment.BottomCenter)
                                                .height(bottomInsetDp)
                                                // Use graphicsLayer for background color changes
                                                .graphicsLayer {
                                                    val progress = playerBottomSheetState.progress
                                                    alpha =
                                                        if (progress > 0f ||
                                                            (useNewMiniPlayerDesign && !shouldShowNavigationBar)
                                                        ) {
                                                            0f
                                                        } else {
                                                            1f
                                                        }
                                                }.background(baseBg),
                                    )
                                }
                            } else {
                                if (currentRoute != "wrapped") {
                                    if (activePlayerConnection != null) {
                                        BottomSheetPlayer(
                                            state = playerBottomSheetState,
                                            navController = navController,
                                            pureBlack = pureBlack,
                                        )
                                    }
                                }

                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .align(Alignment.BottomCenter)
                                            .height(bottomInsetDp)
                                            // Use graphicsLayer for background color changes
                                            .graphicsLayer {
                                                val progress = playerBottomSheetState.progress
                                                alpha =
                                                    if (progress > 0f || (useNewMiniPlayerDesign && !shouldShowNavigationBar)) 0f else 1f
                                            }.background(baseBg),
                                )
                            }
                        },
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                    ) {
                        Row(Modifier.fillMaxSize()) {
                            val onRailItemClick: (Screens, Boolean) -> Unit =
                                remember(navController, coroutineScope, topAppBarScrollBehavior, playerBottomSheetState) {
                                    { screen: Screens, isSelected: Boolean ->
                                        if (playerBottomSheetState.isExpanded) {
                                            playerBottomSheetState.collapseSoft()
                                        }

                                        if (isSelected) {
                                            navController.currentBackStackEntry?.savedStateHandle?.set("scrollToTop", true)
                                            coroutineScope.launch {
                                                topAppBarScrollBehavior.state.resetHeightOffset()
                                            }
                                        } else {
                                            navController.navigate(screen.route) {
                                                popUpTo(navController.graph.startDestinationId) {
                                                    saveState = true
                                                }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        }
                                    }
                                }

                            val onRailSearchLongClick: () -> Unit =
                                remember(navController) {
                                    {
                                        navController.navigate("recognition") {
                                            launchSingleTop = true
                                        } }
                                }

                            if (showRail && currentRoute != "wrapped") {
                                AppNavigationRail(
                                    navigationItems = navigationItems,
                                    currentRoute = currentRoute,
                                    onItemClick = onRailItemClick,
                                    pureBlack = pureBlack,
                                    onSearchLongClick = onRailSearchLongClick,
                                )
                            }
                            Box(Modifier.weight(1f)) {
                                // NavHost with ColorOS 17-inspired fluid screen transitions
                                NavHost(
                                    navController = navController,
                                    startDestination =
                                        LauncherShortcutHandler
                                            .resolveStartDestination(
                                                shortcutTab = tabOpenedFromShortcut,
                                                defaultOpenTab = defaultOpenTab,
                                            ).route,
                                    enterTransition = {
                                        SargamNavTransitions.resolveEnterTransition(
                                            initialRoute = initialState.destination.route,
                                            targetRoute = targetState.destination.route,
                                            routeIndexMap = routeIndexMap,
                                        )
                                    },
                                    exitTransition = {
                                        SargamNavTransitions.resolveExitTransition(
                                            initialRoute = initialState.destination.route,
                                            targetRoute = targetState.destination.route,
                                            routeIndexMap = routeIndexMap,
                                        )
                                    },
                                    popEnterTransition = {
                                        SargamNavTransitions.resolvePopEnterTransition(
                                            initialRoute = initialState.destination.route,
                                            targetRoute = targetState.destination.route,
                                            routeIndexMap = routeIndexMap,
                                        )
                                    },
                                    popExitTransition = {
                                        SargamNavTransitions.resolvePopExitTransition(
                                            initialRoute = initialState.destination.route,
                                            targetRoute = targetState.destination.route,
                                            routeIndexMap = routeIndexMap,
                                        )
                                    },
                                    modifier = Modifier.nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                                ) {
                                    navigationBuilder(
                                        navController = navController,
                                        scrollBehavior = topAppBarScrollBehavior,
                                        latestVersionName = latestVersionName,
                                        activity = this@MainActivity,
                                        snackbarHostState = snackbarHostState,
                                        routeIndexMap = routeIndexMap,
                                    )
                                }
                            }
                        }
                    }

                    BottomSheetMenu(
                        state = LocalMenuState.current,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )

                    BottomSheetPage(
                        state = LocalBottomSheetPageState.current,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )

                    if (showAccountDialog) {
                        AccountSettingsDialog(
                            onDismiss = {
                                showAccountDialog = false
                                homeViewModel.refresh()
                            },
                            latestVersionName = latestVersionName,
                        )
                    }

                    sharedSong?.let { song ->
                        playerConnection?.let {
                            Dialog(
                                onDismissRequest = { sharedSong = null },
                                properties = DialogProperties(usePlatformDefaultWidth = false),
                            ) {
                                Surface(
                                    modifier = Modifier.padding(24.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    color = AlertDialogDefaults.containerColor,
                                    tonalElevation = AlertDialogDefaults.TonalElevation,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        YouTubeSongMenu(
                                            song = song,
                                            onDismiss = { sharedSong = null },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (!showChangelog.value && !kmpUpgradeDismissed) {
                        kmpRelease?.let { release ->
                            val downloadUrl = release.assets.first { it.name == Updater.KMP_APK_NAME }.downloadUrl
                            AlertDialog(
                                onDismissRequest = { kmpUpgradeDismissed = true },
                                title = {
                                    Text(stringResource(R.string.kmp_upgrade_title, release.versionName))
                                },
                                text = {
                                    Column(
                                        modifier =
                                            Modifier
                                                .heightIn(max = 480.dp)
                                                .verticalScroll(rememberScrollState()),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.kmp_upgrade_warning),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                        Text(
                                            text = stringResource(R.string.changelog),
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                                        )
                                        Text(
                                            text = release.description.ifBlank { stringResource(R.string.changelog_empty) },
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                },
                                confirmButton = {
                                    TextButton(
                                        onClick = {
                                            kmpUpgradeDismissed = true
                                            startActivity(Intent(Intent.ACTION_VIEW, downloadUrl.toUri()))
                                        },
                                    ) {
                                        Text(stringResource(R.string.kmp_upgrade_action))
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { kmpUpgradeDismissed = true }) {
                                        Text(stringResource(R.string.kmp_upgrade_later))
                                    }
                                },
                            )
                        }
                    }

                    pendingLegacyImportPrompt?.let { legacySummary ->
                        val summaryText =
                            if (legacySummary.likedSongsCount > 0 ||
                                legacySummary.playlistCount > 0 ||
                                legacySummary.historyCount > 0
                            ) {
                                stringResource(
                                    R.string.legacy_data_summary_counts,
                                    legacySummary.likedSongsCount,
                                    legacySummary.playlistCount,
                                    legacySummary.historyCount,
                                )
                            } else {
                                stringResource(R.string.legacy_data_generic_summary)
                            }

                        AlertDialog(
                            onDismissRequest = {
                                authScope.launch(Dispatchers.IO) {
                                    userSessionDataManager.declineLegacyDataForCurrentUser()
                                }
                            },
                            title = {
                                Text(stringResource(R.string.legacy_data_import_title))
                            },
                            text = {
                                Text(stringResource(R.string.legacy_data_import_message, summaryText))
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        authScope.launch(Dispatchers.IO) {
                                            val result = userSessionDataManager.importLegacyDataForCurrentUser()
                                            withContext(Dispatchers.Main) {
                                                val msgRes = if (result.isSuccess) {
                                                    homeViewModel.refresh()
                                                    R.string.legacy_data_import_success
                                                } else {
                                                    R.string.legacy_data_import_failed
                                                }
                                                Toast.makeText(this@MainActivity, msgRes, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                ) {
                                    Text(stringResource(R.string.legacy_data_import_action))
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = {
                                        authScope.launch(Dispatchers.IO) {
                                            userSessionDataManager.declineLegacyDataForCurrentUser()
                                        }
                                    },
                                ) {
                                    Text(stringResource(R.string.legacy_data_keep_separate))
                                }
                            },
                        )
                    }
                }
            }
        }
        }
        }
        }
        }
    }
}
}
}

    private fun handleIncomingIntent(
        intent: Intent?,
        navController: NavHostController,
        playerBottomSheetState: com.metrolist.music.ui.component.BottomSheetState,
    ) {
        if (intent == null) return
        val handledShortcut =
            LauncherShortcutHandler.handleShortcutIntent(intent, navController) {
                if (playerBottomSheetState.isExpanded) {
                    playerBottomSheetState.collapseSoft()
                }
            }
        if (handledShortcut) return

        handleVerifiedUpdateIntent(intent, navController, playerBottomSheetState)
        handleWidgetTargetIntent(intent, navController)
        handleRecognitionIntent(intent, navController)
        handleDeepLinkIntent(intent, navController, playerBottomSheetState)
    }

    private fun handleVerifiedUpdateIntent(
        intent: Intent,
        navController: NavHostController,
        playerBottomSheetState: com.metrolist.music.ui.component.BottomSheetState,
    ) {
        if (intent.action != ACTION_TRIGGER_VERIFIED_UPDATE) return
        intent.action = null
        if (playerBottomSheetState.isExpanded) {
            playerBottomSheetState.collapseSoft()
        }
        navController.navigate("settings/updater") {
            launchSingleTop = true
        }
    }

    /**
     * Handles the ACTION_RECOGNITION intent sent from the Music Recognizer Widget.
     * Always navigates to the recognition screen to show the result.
     */
    private fun handleRecognitionIntent(
        intent: Intent,
        navController: NavHostController,
    ) {
        if (intent.action != ACTION_RECOGNITION) return
        val autoStart = intent.getBooleanExtra(EXTRA_AUTO_START_RECOGNITION, false)
        intent.action = null
        intent.removeExtra(EXTRA_AUTO_START_RECOGNITION)
        navController.navigate(if (autoStart) "recognition?autoStart=true" else "recognition") {
            launchSingleTop = true
        }
    }

    private sealed class WidgetTargetRoute(val route: String) {
        data class LocalPlaylist(val id: String) : WidgetTargetRoute("local_playlist/$id")
        data class OnlinePlaylist(val id: String) : WidgetTargetRoute("online_playlist/$id")
        data object LikedSongs : WidgetTargetRoute("auto_playlist/liked")
        data object DownloadedSongs : WidgetTargetRoute("auto_playlist/downloaded")
        data class TopSongs(val limit: String) : WidgetTargetRoute("top_playlist/$limit")
    }

    private fun handleWidgetTargetIntent(
        intent: Intent,
        navController: NavHostController,
    ) {
        if (intent.action != ACTION_OPEN_WIDGET_TARGET) return

        val targetType = intent.getStringExtra(EXTRA_WIDGET_TARGET_TYPE)
        val targetId = intent.getStringExtra(EXTRA_WIDGET_TARGET_ID)
        intent.action = null
        intent.removeExtra(EXTRA_WIDGET_TARGET_TYPE)
        intent.removeExtra(EXTRA_WIDGET_TARGET_ID)

        val normalizedTargetId = IntentSecurityValidator.sanitizeRouteSegment(targetId)

        val targetRoute = when (targetType) {
            PlaylistWidgetReceiver.TARGET_TYPE_LOCAL ->
                normalizedTargetId?.let { WidgetTargetRoute.LocalPlaylist(it) }

            PlaylistWidgetReceiver.TARGET_TYPE_ONLINE ->
                normalizedTargetId?.let { WidgetTargetRoute.OnlinePlaylist(it) }

            PlaylistWidgetReceiver.TARGET_TYPE_LIKED ->
                WidgetTargetRoute.LikedSongs

            PlaylistWidgetReceiver.TARGET_TYPE_DOWNLOADED ->
                WidgetTargetRoute.DownloadedSongs

            PlaylistWidgetReceiver.TARGET_TYPE_TOP ->
                WidgetTargetRoute.TopSongs(IntentSecurityValidator.sanitizeTopSongsLimit(targetId))

            else -> null
        } ?: return

        navController.navigate(targetRoute.route)
    }

    private fun handleDeepLinkIntent(
        intent: Intent,
        navController: NavHostController,
        playerBottomSheetState: com.metrolist.music.ui.component.BottomSheetState,
    ) {
        val listenOutcome =
            ListenTogetherDeepLinkHandler.handleIntent(
                intent = intent,
                navController = navController,
            ) {
                if (playerBottomSheetState.isExpanded) {
                    playerBottomSheetState.collapseSoft()
                }
            }
        if (listenOutcome != ListenDeepLinkHandleOutcome.NOT_LISTEN_LINK) {
            return
        }

        val uri = intent.data ?: intent.extras?.getString(Intent.EXTRA_TEXT)?.toUri() ?: return
        intent.data = null
        intent.removeExtra(Intent.EXTRA_TEXT)
        val uriString = uri.toString()
        val coroutineScope = lifecycle.coroutineScope

        if (!IntentSecurityValidator.isTrustedYouTubeUrl(uriString)) {
            return
        }

        when (val path = uri.pathSegments.firstOrNull()) {
            "playlist" -> {
                IntentSecurityValidator.sanitizeRouteSegment(uri.getQueryParameter("list"))?.let { playlistId ->
                    if (playlistId.startsWith("OLAK5uy_")) {
                        coroutineScope.launch(Dispatchers.IO) {
                            YouTube
                                .albumSongs(playlistId)
                                .onSuccess { songs ->
                                    IntentSecurityValidator.sanitizeRouteSegment(songs.firstOrNull()?.album?.id)
                                        ?.let { browseId ->
                                            withContext(Dispatchers.Main) {
                                                navController.navigate("album/$browseId")
                                            }
                                        }
                                }.onFailure { reportException(it) }
                        }
                    } else {
                        navController.navigate("online_playlist/$playlistId")
                    }
                }
            }

            "browse" -> {
                IntentSecurityValidator.sanitizeRouteSegment(uri.lastPathSegment)?.let { browseId ->
                    navController.navigate("album/$browseId")
                }
            }

            "channel", "c" -> {
                IntentSecurityValidator.sanitizeRouteSegment(uri.lastPathSegment)?.let { artistId ->
                    navController.navigate("artist/$artistId")
                }
            }

            "search" -> {
                uri.getQueryParameter("q")?.let {
                    navController.navigate(SearchRoutes.resultRoute(it))
                }
            }

            else -> {
                val videoId =
                    IntentSecurityValidator.sanitizeRouteSegment(
                        when {
                            path == "watch" -> uri.getQueryParameter("v")
                            uri.host.equals("youtu.be", ignoreCase = true) -> uri.pathSegments.firstOrNull()
                            else -> null
                        },
                    )

                val playlistId = IntentSecurityValidator.sanitizeRouteSegment(uri.getQueryParameter("list"))

                if (videoId != null) {
                    coroutineScope.launch(Dispatchers.IO) {
                        YouTube
                            .queue(listOf(videoId), playlistId)
                            .onSuccess { queue ->
                                withContext(Dispatchers.Main) {
                                    playerConnection?.playQueue(
                                        YouTubeQueue(
                                            WatchEndpoint(videoId = queue.firstOrNull()?.id, playlistId = playlistId),
                                            queue.firstOrNull()?.toMediaMetadata(),
                                        ),
                                    )
                                }
                            }.onFailure {
                                reportException(it)
                            }
                    }
                } else if (playlistId != null) {
                    coroutineScope.launch(Dispatchers.IO) {
                        YouTube
                            .queue(null, playlistId)
                            .onSuccess { queue ->
                                val firstItem = queue.firstOrNull()
                                withContext(Dispatchers.Main) {
                                    playerConnection?.playQueue(
                                        YouTubeQueue(
                                            WatchEndpoint(videoId = firstItem?.id, playlistId = playlistId),
                                            firstItem?.toMediaMetadata(),
                                        ),
                                    )
                                }
                            }.onFailure {
                                reportException(it)
                            }
                    }
                }
            }
        }
    }

    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int
    ) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        val mediaGroup = KeyboardShortcutGroup(
            getString(R.string.media_controls),
            listOf(
                KeyboardShortcutInfo(getString(R.string.play_pause), KeyEvent.KEYCODE_SPACE, 0),
                KeyboardShortcutInfo(getString(R.string.next), KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.previous), KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.seek_forward), KeyEvent.KEYCODE_DPAD_RIGHT, 0),
                KeyboardShortcutInfo(getString(R.string.seek_backward), KeyEvent.KEYCODE_DPAD_LEFT, 0),
                KeyboardShortcutInfo(getString(R.string.mute), KeyEvent.KEYCODE_M, 0),
                KeyboardShortcutInfo(getString(R.string.like), KeyEvent.KEYCODE_L, 0),
                KeyboardShortcutInfo(getString(R.string.shuffle), KeyEvent.KEYCODE_S, 0),
                KeyboardShortcutInfo(getString(R.string.repeat), KeyEvent.KEYCODE_R, 0),
            )
        )
        val navigationGroup = KeyboardShortcutGroup(
            getString(R.string.search),
            listOf(
                KeyboardShortcutInfo(getString(R.string.search), KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.home), KeyEvent.KEYCODE_1, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.filter_library), KeyEvent.KEYCODE_3, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.settings), KeyEvent.KEYCODE_5, KeyEvent.META_CTRL_ON),
            )
        )
        data?.add(mediaGroup)
        data?.add(navigationGroup)
    }

    @SuppressLint("ObsoleteSdkInt")
    private fun setSystemBarAppearance(isDark: Boolean) {
        WindowCompat.getInsetsController(window, window.decorView.rootView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            window.statusBarColor = (if (isDark) Color.Transparent else Color.Black.copy(alpha = 0.2f)).toArgb()
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            window.navigationBarColor = (if (isDark) Color.Transparent else Color.Black.copy(alpha = 0.2f)).toArgb()
        }
    }
}

val LocalDatabase = staticCompositionLocalOf<MusicDatabase> { error("No database provided") }
val LocalNavController = staticCompositionLocalOf<NavController> { error("No NavController provided") }
val LocalPlayerConnection = staticCompositionLocalOf<PlayerConnection?> { error("No PlayerConnection provided") }
val LocalPlayerAwareWindowInsets = compositionLocalOf<WindowInsets> { error("No WindowInsets provided") }
val LocalDownloadUtil = staticCompositionLocalOf<DownloadUtil> { error("No DownloadUtil provided") }
val LocalSyncUtils = staticCompositionLocalOf<SyncUtils> { error("No SyncUtils provided") }
val LocalListenTogetherManager = staticCompositionLocalOf<com.metrolist.music.listentogether.ListenTogetherManager?> { null }
val LocalChangelogState = staticCompositionLocalOf<MutableState<Boolean>> { error("No LocalChangelogState provided") }
val LocalIsPlayerExpanded = compositionLocalOf { false }
val LocalNetworkConnectivity = staticCompositionLocalOf<NetworkConnectivityObserver?> { null }
val LocalDownloadsState = staticCompositionLocalOf<State<Map<String, Download>>?> { null }
val LocalSwipeToSongState = staticCompositionLocalOf<State<Boolean>?> { null }
val LocalCropAlbumArtState = staticCompositionLocalOf<State<Boolean>?> { null }
val LocalGridItemSizeState = staticCompositionLocalOf<State<GridItemSize>?> { null }

internal const val NOTIFICATION_PERMISSION_PREFS_NAME = "metrolist_settings"
internal const val KEY_HAS_PROMPTED_NOTIFICATION_PERMISSION = "has_prompted_notification_permission"
internal const val NOTIFICATION_PERMISSION_REQUEST_CODE = 1000
internal const val AUDIO_PERMISSION_REQUEST_CODE = 1001

internal fun shouldRequestNotificationPermission(
    sdkInt: Int,
    isPermissionGranted: Boolean,
    hasAlreadyPrompted: Boolean,
): Boolean =
    sdkInt >= Build.VERSION_CODES.TIRAMISU &&
        !isPermissionGranted &&
        !hasAlreadyPrompted

internal inline fun persistAndShouldRequestNotificationPermission(
    sdkInt: Int,
    isPermissionGranted: Boolean,
    hasAlreadyPrompted: Boolean,
    persistPrompted: () -> Boolean,
): Boolean {
    if (!shouldRequestNotificationPermission(sdkInt, isPermissionGranted, hasAlreadyPrompted)) {
        return false
    }
    return persistPrompted()
}

internal fun shouldShowNotificationSettingsRedirect(
    sdkInt: Int,
    isPermissionGranted: Boolean,
    hasAlreadyPrompted: Boolean,
    shouldShowRationale: Boolean,
): Boolean =
    sdkInt >= Build.VERSION_CODES.TIRAMISU &&
        !isPermissionGranted &&
        hasAlreadyPrompted &&
        !shouldShowRationale

internal sealed interface PermissionResultOutcome {
    data object Granted : PermissionResultOutcome
    data object Denied : PermissionResultOutcome
    data object Empty : PermissionResultOutcome
}

internal fun classifyPermissionResult(grantResults: IntArray): PermissionResultOutcome {
    if (grantResults.isEmpty()) return PermissionResultOutcome.Empty
    return if (grantResults[0] == PackageManager.PERMISSION_GRANTED) {
        PermissionResultOutcome.Granted
    } else {
        PermissionResultOutcome.Denied
    }
}
