/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.allowHardware
import coil3.request.crossfade
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.ArtistConjunctions
import com.metrolist.innertube.models.YouTubeLocale
import com.metrolist.kugou.KuGou
import com.metrolist.lastfm.LastFM
import com.metrolist.music.BuildConfig
import com.metrolist.music.auth.UserSessionDataManager
import com.metrolist.music.constants.*
import com.metrolist.music.di.ApplicationScope
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.extensions.toInetSocketAddress
import com.metrolist.music.listentogether.ListenTogetherClient
import com.metrolist.music.listentogether.ListenTogetherManager
import com.metrolist.music.startup.StartupCoordinator
import com.metrolist.music.startup.StartupState
import com.metrolist.music.sync.CloudSyncManager
import com.metrolist.music.utils.CrashHandler
import com.metrolist.music.utils.SensitivePreferences
import com.metrolist.music.utils.UpdateCheckScheduler
import com.metrolist.music.utils.YTPlayerUtils
import com.metrolist.music.utils.cipher.CipherDeobfuscator
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getSensitive
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.utils.reportException
import com.metrolist.music.utils.setSensitive
import com.metrolist.music.widget.MetrolistWidgetManager
import com.metrolist.music.widget.MusicRecognizerWidgetReceiver
import com.metrolist.music.widget.PlaylistWidgetManager
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.net.Proxy
import java.util.Locale
import javax.inject.Inject

@HiltAndroidApp
class App :
    Application(),
    SingletonImageLoader.Factory {
    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var cloudSyncManager: CloudSyncManager

    @Inject
    lateinit var userSessionDataManager: UserSessionDataManager

    @Inject
    lateinit var playlistWidgetManager: PlaylistWidgetManager

    @Inject
    lateinit var metrolistWidgetManager: MetrolistWidgetManager

    @Inject
    lateinit var listenTogetherManager: ListenTogetherManager

    @Inject
    lateinit var startupCoordinator: StartupCoordinator

    override fun onCreate() {
        super.onCreate()

        // Install crash handler first
        CrashHandler.install(this)

        // preferencesDataStore uses filesDir/datastore; proactive mkdir reduces failures on odd ROM states
        try {
            val datastoreDir = File(filesDir, "datastore")
            if (!datastoreDir.isDirectory && !datastoreDir.mkdirs()) {
                Timber.w("Could not create DataStore directory at ${datastoreDir.path}")
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to ensure DataStore directory")
        }

        // Plant logging BEFORE cipher init so the synchronous config-store load
        // (bundled asset + cached overlay) is captured, not just the async remote refresh.
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        userSessionDataManager.registerOnSessionDataMutated {
            cloudSyncManager.notifyLocalChange()
        }
        userSessionDataManager.registerWidgetRefreshHandler { activeUid ->
            metrolistWidgetManager.onSessionChanged(activeUid)
            MusicRecognizerWidgetReceiver.resetWidgetState(this@App)
        }

        // Kick off non-blocking single-flight startup recovery, session restoration, and UID workspace init.
        // Never block App.onCreate() on the main thread with runBlocking.
        startupCoordinator.start()

        // Initialize cipher deobfuscator for WEB_REMIX streaming on background I/O dispatcher
        applicationScope.launch(Dispatchers.IO) {
            CipherDeobfuscator.initialize(this@App)
        }

        // Wait for startup coordinator before attaching auth observers, Cloud Sync, widgets, or DataStore readers.
        applicationScope.launch(Dispatchers.IO) {
            val startupResult = startupCoordinator.awaitReady()
            if (startupResult !is StartupState.Ready) {
                Timber.tag("AppStartup").e("Startup halted before workspace init: %s", startupResult)
                return@launch
            }

            val activeWorkspaceKey = userSessionDataManager.workspaceKey
            metrolistWidgetManager.onSessionChanged(activeWorkspaceKey)
            if (activeWorkspaceKey == null) {
                MusicRecognizerWidgetReceiver.resetWidgetState(this@App)
            }

            userSessionDataManager.startObservingAuth(applicationScope)

            // Connect Cloud Sync engine to UID-isolated auth / Room / DataStore lifecycle.
            cloudSyncManager.start(applicationScope)

            // Terminate active Listen Together sessions on sign-out or account switch.
            launch {
                var previousUid: String? = userSessionDataManager.isolatedUidValue
                userSessionDataManager.isolatedUid
                    .collect { currentUid ->
                        if (previousUid != null && previousUid != currentUid) {
                            listenTogetherManager.onAuthenticationExpired("Account signed out")
                        }
                        previousUid = currentUid
                    }
            }

            // Pre-read Coil cache size on background once workspace DataStore is ready.
            cachedCoilCacheSize = dataStore.data.map { it[MaxImageCacheSizeKey] ?: 512 }.first()

            // Apply settings (incl. YouTube.proxy) FIRST: the cipher/PoToken OkHttpClients are built
            // once and cached, so warming them before the proxy is set would snapshot a null proxy and
            // bypass a configured proxy for the whole session. Warm-up is launched only after this.
            initializeSettings()

            // Warm the cipher WebView off the first-play critical path. It needs no session, so kick it
            // as soon as settings settle (don't gate it behind visitorData — that's the bigger cold
            // cost). Best-effort; on failure the WebView is created lazily on first play.
            launch(Dispatchers.IO) {
                delay(1500)
                runCatching { CipherDeobfuscator.prewarm() }
            }

            // Warm the PoToken/BotGuard generator (the ~2-5s cold cost) once a session (visitorData) is
            // available; gate only this half on it. Best-effort and delayed so it never competes with startup.
            launch(Dispatchers.IO) {
                delay(2500)
                var waitedMs = 0
                while (YouTube.visitorData == null && waitedMs < 12_000) {
                    delay(500)
                    waitedMs += 500
                }
                runCatching { YTPlayerUtils.prewarmPoToken() }
            }

            observeSettingsChanges()
        }
    }

    private suspend fun initializeSettings() {
        // Idempotently migrate any legacy plaintext credentials to Android Keystore protection.
        SensitivePreferences.migratePlaintextCredentials(dataStore)
        val settings = dataStore.data.first()
        val locale = Locale.getDefault()
        val languageTag = locale.language

        ArtistConjunctions.conjunctions = listOf(
            R.string.and,
        ).mapNotNull { id ->
            runCatching { getString(id) }.getOrNull()
        }

        YouTube.locale =
            YouTubeLocale(
                gl =
                    settings[ContentCountryKey]?.takeIf { it != SYSTEM_DEFAULT }
                        ?: locale.country.takeIf { it in CountryCodeToName }
                        ?: "US",
                hl =
                    settings[ContentLanguageKey]?.takeIf { it != SYSTEM_DEFAULT }
                        ?: locale.language.takeIf { it in LanguageCodeToName }
                        ?: languageTag.takeIf { it in LanguageCodeToName }
                        ?: "en",
            )

        if (languageTag == "zh-TW") {
            KuGou.useTraditionalChinese = true
        }

        // Initialize LastFM with API keys from BuildConfig (GitHub Secrets)
        LastFM.initialize(
            apiKey = BuildConfig.LASTFM_API_KEY.takeIf { it.isNotEmpty() } ?: "",
            secret = BuildConfig.LASTFM_SECRET.takeIf { it.isNotEmpty() } ?: "",
        )

        if (settings[ProxyEnabledKey] == true) {
            val username = settings.getSensitive(ProxyUsernameKey).orEmpty()
            val password = settings.getSensitive(ProxyPasswordKey).orEmpty()
            val type = settings[ProxyTypeKey].toEnum(defaultValue = Proxy.Type.HTTP)

            if (username.isNotEmpty() || password.isNotEmpty()) {
                if (type == Proxy.Type.HTTP) {
                    YouTube.proxyAuth = Credentials.basic(username, password)
                } else {
                    Authenticator.setDefault(
                        object : Authenticator() {
                            override fun getPasswordAuthentication(): PasswordAuthentication =
                                PasswordAuthentication(username, password.toCharArray())
                        },
                    )
                }
            }
            try {
                settings[ProxyUrlKey]?.let {
                    YouTube.proxy = Proxy(type, it.toInetSocketAddress())
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@App, getString(R.string.failed_to_parse_proxy), Toast.LENGTH_SHORT).show()
                }
                reportException(e)
            }
        }

        YouTube.useLoginForBrowse = settings[UseLoginForBrowse] ?: true
        YTPlayerUtils.disabledStreamClients = YTPlayerUtils.disabledClientsFromPreferences(settings)

        val channel =
            NotificationChannel(
                "updates",
                getString(R.string.update_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = getString(R.string.update_channel_desc)
            }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)

        if (BuildConfig.UPDATER_AVAILABLE &&
            (settings[CheckForUpdatesKey] ?: true) &&
            (settings[UpdateNotificationsEnabledKey] ?: true)
        ) {
            UpdateCheckScheduler.schedulePeriodicCheck(this)
        } else {
            UpdateCheckScheduler.cancel(this)
        }
    }

    private fun observeSettingsChanges() {
        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it.getSensitive(VisitorDataKey) }
                .distinctUntilChanged()
                .collect { visitorData ->
                    YouTube.visitorData = visitorData?.takeIf { it != "null" }
                        ?: YouTube.visitorData().getOrNull()?.also { newVisitorData ->
                            try {
                                safeDataStoreEdit { settings ->
                                    settings.setSensitive(VisitorDataKey, newVisitorData)
                                }
                            } catch (e: IOException) {
                                Timber.e(e, "DataStore write failed for visitor data")
                                reportException(e)
                            }
                        }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it.getSensitive(DataSyncIdKey) }
                .distinctUntilChanged()
                .collect { dataSyncId ->
                    YouTube.dataSyncId =
                        dataSyncId?.let {
                            it.takeIf { !it.contains("||") }
                                ?: it.takeIf { it.endsWith("||") }?.substringBefore("||")
                                ?: it.substringAfter("||")
                        }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it.getSensitive(InnerTubeCookieKey) }
                .distinctUntilChanged()
                .collect { cookie ->
                    try {
                        YouTube.cookie = cookie
                    } catch (e: Exception) {
                        Timber.e(e, "Could not parse cookie. Clearing existing cookie.")
                        forgetAccount(this@App)
                    }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it.getSensitive(LastFMSessionKey) }
                .distinctUntilChanged()
                .collect { session ->
                    try {
                        LastFM.sessionKey = session
                    } catch (e: Exception) {
                        Timber.e("Error while loading last.fm session key. %s", e.message)
                    }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { YTPlayerUtils.disabledClientsFromPreferences(it) }
                .distinctUntilChanged()
                .collect { YTPlayerUtils.disabledStreamClients = it }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { Triple(it[ContentCountryKey], it[ContentLanguageKey], it[AppLanguageKey]) }
                .distinctUntilChanged()
                .collect { (contentCountry, contentLanguage, appLanguage) ->
                    val systemLocale = Locale.getDefault()
                    val effectiveAppLocale =
                        appLanguage
                            ?.takeUnless { it == SYSTEM_DEFAULT }
                            ?.let { Locale.forLanguageTag(it) }
                            ?: systemLocale

                    YouTube.locale =
                        YouTubeLocale(
                            gl =
                                contentCountry?.takeIf { it != SYSTEM_DEFAULT }
                                    ?: effectiveAppLocale.country.takeIf { it in CountryCodeToName }
                                    ?: systemLocale.country.takeIf { it in CountryCodeToName }
                                    ?: "US",
                            hl =
                                contentLanguage?.takeIf { it != SYSTEM_DEFAULT }
                                    ?: effectiveAppLocale.toLanguageTag().takeIf { it in LanguageCodeToName }
                                    ?: effectiveAppLocale.language.takeIf { it in LanguageCodeToName }
                                    ?: "en",
                        )
                }
        }

        if (BuildConfig.UPDATER_AVAILABLE) {
            applicationScope.launch(Dispatchers.IO) {
                dataStore.data
                    .map { prefs ->
                        (prefs[CheckForUpdatesKey] ?: true) &&
                            (prefs[UpdateNotificationsEnabledKey] ?: true)
                    }
                    .distinctUntilChanged()
                    .collect { shouldSchedule ->
                        if (shouldSchedule) {
                            UpdateCheckScheduler.schedulePeriodicCheck(this@App)
                        } else {
                            UpdateCheckScheduler.cancel(this@App)
                        }
                    }
            }
        }
    }

    @Volatile
    private var cachedCoilCacheSize: Int? = null

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val cacheSize = cachedCoilCacheSize ?: 512
        return ImageLoader
            .Builder(this)
            .apply {
                crossfade(true)
                allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                // Memory cache for fast image loading (prevents network requests on recomposition)
                memoryCache {
                    MemoryCache
                        .Builder()
                        .maxSizePercent(context, 0.15)
                        .build()
                }
                if (cacheSize == 0) {
                    diskCachePolicy(CachePolicy.DISABLED)
                } else {
                    diskCache(
                        DiskCache
                            .Builder()
                            .directory(cacheDir.resolve("coil"))
                            .maxSizeBytes(cacheSize * 1024 * 1024L)
                            .build(),
                    )
                    // Allow reading from disk cache as fallback when network is unavailable
                    networkCachePolicy(CachePolicy.ENABLED)
                }
            }.build()
    }

    companion object {
        suspend fun forgetAccount(context: Context) {
            Timber.d("forgetAccount: Starting logout process")

            // Clear DataStore preferences
            Timber.d("forgetAccount: Clearing DataStore preferences")
            val cleared = context.safeDataStoreEdit { settings ->
                settings.remove(InnerTubeCookieKey)
                settings.remove(VisitorDataKey)
                settings.remove(DataSyncIdKey)
                settings.remove(AccountNameKey)
                settings.remove(AccountEmailKey)
                settings.remove(AccountChannelHandleKey)
                settings.remove(ListenTogetherSessionTokenKey)
                settings.remove(ListenTogetherRoomCodeKey)
                settings.remove(ListenTogetherUserIdKey)
                settings.remove(ListenTogetherIsHostKey)
                settings.remove(ListenTogetherSessionTimestampKey)
            }
            if (!cleared) {
                Timber.e("forgetAccount: Failed to clear DataStore preferences — proceeding with in-memory cleanup only")
            } else {
                Timber.d("forgetAccount: DataStore preferences cleared")
            }

            // Immediately clear YouTube object's auth state
            Timber.d("forgetAccount: Clearing YouTube object auth state")
            Timber.d(
                "forgetAccount: Before - cookiePresent=%s, visitorDataPresent=%s, dataSyncIdPresent=%s",
                !YouTube.cookie.isNullOrEmpty(),
                !YouTube.visitorData.isNullOrEmpty(),
                !YouTube.dataSyncId.isNullOrEmpty(),
            )
            YouTube.cookie = null
            YouTube.visitorData = null
            YouTube.dataSyncId = null
            ListenTogetherClient.getInstance()?.onAuthenticationExpired("Account signed out")
            Timber.d("forgetAccount: After - cleared in-memory auth state")

            // Clear WebView cookies to prevent auto-relogin
            Timber.d("forgetAccount: Clearing WebView CookieManager")
            withContext(Dispatchers.Main) {
                android.webkit.CookieManager.getInstance().apply {
                    removeAllCookies { removed ->
                        Timber.d("forgetAccount: CookieManager.removeAllCookies callback: removed=$removed")
                    }
                    flush()
                }
            }
            Timber.d("forgetAccount: Logout process complete")
        }
    }
}
