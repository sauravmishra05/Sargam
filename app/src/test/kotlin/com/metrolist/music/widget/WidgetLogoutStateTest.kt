/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.RemoteViews
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.R
import com.metrolist.music.auth.AuthAccount
import com.metrolist.music.auth.AuthCredentialRef
import com.metrolist.music.auth.AuthGatewayResult
import com.metrolist.music.auth.FirebaseAuthGateway
import com.metrolist.music.auth.GOOGLE_AUTH_PROVIDER_ID
import com.metrolist.music.auth.GoogleAuthRepository
import com.metrolist.music.auth.GoogleIdTokenCredentialRef
import com.metrolist.music.auth.UserSessionDataManager
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.playback.MusicService
import com.metrolist.music.sync.CloudSyncMetadataStore
import com.metrolist.music.utils.SensitivePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAppWidgetManager
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    application = WidgetLogoutStateTest.WidgetLogoutTestApplication::class,
    shadows = [WidgetLogoutStateTest.RecordingAppWidgetManagerShadow::class],
)
class WidgetLogoutStateTest {

    @Implements(AppWidgetManager::class)
    class RecordingAppWidgetManagerShadow : ShadowAppWidgetManager() {
        @Implementation
        override fun updateAppWidget(appWidgetId: Int, views: RemoteViews?) {
            if (views != null) {
                recordedRemoteViews[appWidgetId] = views
            }
        }
    }

    class WidgetLogoutTestApplication : Application() {
        private val stringMap = mapOf(
            R.string.no_song_playing to "No song playing",
            R.string.tap_to_open to "Tap to open",
            R.string.not_playing to "Not playing",
            R.string.choose_something_below to "Choose something below",
            R.string.liked_songs to "Liked songs",
            R.string.downloaded_songs to "Downloaded songs",
            R.string.my_top to "My top",
            R.string.widget_recognizer_tap_to_search to "Tap to recognize music",
            R.string.widget_recognizer_listening to "Listening...",
            R.string.widget_recognizer_processing to "Processing...",
            R.string.widget_recognizer_no_match to "No match found",
            R.string.widget_recognizer_error to "Recognition error",
            R.string.widget_recognizer_error_generic to "Could not recognize song",
            R.string.widget_recognizer_unknown_song to "Unknown song",
            R.string.widget_recognizer_unknown_artist to "Unknown artist",
        )

        @Suppress("DEPRECATION")
        private val testResources by lazy {
            val base = super.getResources()
            object : Resources(base.assets, base.displayMetrics, base.configuration) {
                override fun getString(id: Int): String =
                    stringMap[id] ?: runCatching { super.getString(id) }.getOrElse { "string_$id" }

                override fun getString(id: Int, vararg formatArgs: Any?): String =
                    stringMap[id]?.let { String.format(it, *formatArgs) }
                        ?: runCatching { super.getString(id, *formatArgs) }.getOrElse { "string_$id" }

                override fun getText(id: Int): CharSequence = getString(id)

                override fun getText(id: Int, def: CharSequence?): CharSequence =
                    stringMap[id] ?: runCatching { super.getText(id, def) }.getOrNull() ?: def ?: "string_$id"

                override fun getDrawable(id: Int, theme: Theme?): Drawable =
                    runCatching { super.getDrawable(id, theme) }.getOrElse { ColorDrawable(Color.TRANSPARENT) }
            }
        }

        override fun getResources(): Resources = testResources
    }

    companion object {
        val recordedRemoteViews = ConcurrentHashMap<Int, RemoteViews>()
    }

    private class FakeAuthGateway(initialAccount: AuthAccount?) : FirebaseAuthGateway {
        var account: AuthAccount? = initialAccount
        private var listener: ((AuthAccount?) -> Unit)? = null
        override fun currentAccount(): AuthAccount? = account
        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
            listener = onChanged
        }
        override fun createGoogleCredential(idToken: String): AuthCredentialRef =
            GoogleIdTokenCredentialRef(idToken)
        override fun signInWithCredential(credential: AuthCredentialRef, onComplete: (AuthGatewayResult) -> Unit) {
            val acc = account ?: error("No account")
            listener?.invoke(acc)
            onComplete(AuthGatewayResult.Success(acc))
        }
        override fun signOut() {
            account = null
            listener?.invoke(null)
        }
    }

    private lateinit var app: WidgetLogoutTestApplication
    private lateinit var testRoot: File
    private lateinit var filesDir: File
    private lateinit var dbDir: File
    private lateinit var testContext: Context
    private lateinit var database: MusicDatabase
    private lateinit var dataStoreJob: kotlinx.coroutines.Job
    private lateinit var widgetJob: kotlinx.coroutines.Job
    private lateinit var liveDataStore: DataStore<Preferences>
    private lateinit var databaseProvider: StandaloneDatabaseProvider
    private lateinit var downloadCache: SimpleCache
    private lateinit var playerCache: SimpleCache
    private lateinit var downloadUtil: DownloadUtil
    private lateinit var gateway: FakeAuthGateway
    private lateinit var sessionManager: UserSessionDataManager
    private lateinit var playlistWidgetManager: PlaylistWidgetManager
    private lateinit var metrolistWidgetManager: MetrolistWidgetManager
    private lateinit var appWidgetManager: AppWidgetManager

    private val musicWidgetId = 101
    private val turntableWidgetId = 102
    private val playlistWidgetId = 103
    private val recognizerWidgetId = 104

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 3).toByte() }, "AES"))
        testRoot = Files.createTempDirectory("widget_logout").toFile()
        filesDir = File(testRoot, "f").apply { mkdirs() }
        dbDir = File(testRoot, "d").apply { mkdirs() }
        val testFilesDir = filesDir
        val testCacheDir = File(testRoot, "c").apply { mkdirs() }
        val testDbDir = dbDir

        testContext = object : ContextWrapper(app) {
            override fun getFilesDir(): File = testFilesDir
            override fun getCacheDir(): File = testCacheDir
            override fun getDatabasePath(name: String): File = File(testDbDir, name)
            override fun getApplicationContext(): Context = this
        }

        dataStoreJob = SupervisorJob()
        liveDataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + dataStoreJob),
            produceFile = { File(filesDir, "prefs.preferences_pb") },
        )
        database = MusicDatabase(
            delegate = buildInternalDb(),
            reopenFactory = ::buildInternalDb,
        )
        databaseProvider = StandaloneDatabaseProvider(testContext)
        downloadCache = SimpleCache(
            File(testRoot, "dl").apply { mkdirs() },
            NoOpCacheEvictor(),
            databaseProvider,
        )
        playerCache = SimpleCache(
            File(testRoot, "pl").apply { mkdirs() },
            NoOpCacheEvictor(),
            databaseProvider,
        )
        downloadUtil = DownloadUtil(
            context = testContext,
            database = database,
            databaseProvider = databaseProvider,
            downloadCache = downloadCache,
            playerCache = playerCache,
        )
        gateway = FakeAuthGateway(
            AuthAccount(
                uid = "uid-a",
                email = "a@example.com",
                displayName = "User A",
                providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID),
                isAnonymous = false,
            ),
        )
        sessionManager = UserSessionDataManager(
            context = testContext,
            database = database,
            liveDataStore = liveDataStore,
            googleAuthRepository = GoogleAuthRepository(gateway),
            cloudSyncMetadataStore = CloudSyncMetadataStore(testContext),
            downloadUtil = downloadUtil,
            dbFileName = InternalDatabase.DB_NAME,
            databaseDirectoryProvider = { dbDir },
            clearWebViewCookies = {},
        )

        widgetJob = SupervisorJob()
        playlistWidgetManager = PlaylistWidgetManager(
            context = testContext,
            database = database,
            applicationScope = CoroutineScope(Dispatchers.IO + widgetJob),
            userSessionDataManager = sessionManager,
        )
        metrolistWidgetManager = MetrolistWidgetManager(
            context = testContext,
            database = database,
            playlistWidgetManager = playlistWidgetManager,
            userSessionDataManager = sessionManager,
        )

        sessionManager.registerWidgetRefreshHandler { activeUid ->
            metrolistWidgetManager.onSessionChanged(activeUid)
            MusicRecognizerWidgetReceiver.resetWidgetState(testContext)
        }

        WidgetDependenciesResolver.testProvider = {
            object : WidgetDependencies {
                override val metrolistWidgetManager: MetrolistWidgetManager =
                    this@WidgetLogoutStateTest.metrolistWidgetManager
                override val playlistWidgetManager: PlaylistWidgetManager =
                    this@WidgetLogoutStateTest.playlistWidgetManager
                override val userSessionDataManager: UserSessionDataManager =
                    this@WidgetLogoutStateTest.sessionManager
            }
        }

        appWidgetManager = AppWidgetManager.getInstance(testContext)
        val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
        shadowWidgetManager.bindAppWidgetId(musicWidgetId, ComponentName(testContext, MusicWidgetReceiver::class.java))
        shadowWidgetManager.bindAppWidgetId(turntableWidgetId, ComponentName(testContext, TurntableWidgetReceiver::class.java))
        shadowWidgetManager.bindAppWidgetId(playlistWidgetId, ComponentName(testContext, PlaylistWidgetReceiver::class.java))
        shadowWidgetManager.bindAppWidgetId(recognizerWidgetId, ComponentName(testContext, MusicRecognizerWidgetReceiver::class.java))
        appWidgetManager.updateAppWidgetOptions(
            musicWidgetId,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 260)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
            },
        )
        appWidgetManager.updateAppWidgetOptions(
            playlistWidgetId,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 260)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 240)
            },
        )
        appWidgetManager.updateAppWidgetOptions(
            recognizerWidgetId,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 260)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 80)
            },
        )

        recordedRemoteViews.clear()
        MusicService.setRunningForTest(false)
        Shadows.shadowOf(app).clearStartedServices()
    }

    @After
    fun tearDown() {
        runBlocking {
            recordedRemoteViews.clear()
            WidgetDependenciesResolver.testProvider = null
            MusicService.setRunningForTest(false)
            runCatching { widgetJob.cancelAndJoin() }
            runCatching { downloadUtil.release() }
            runCatching { downloadCache.release() }
            runCatching { playerCache.release() }
            runCatching { databaseProvider.close() }
            runCatching { database.close() }
            runCatching { dataStoreJob.cancelAndJoin() }
            runCatching { Shadows.shadowOf(Looper.getMainLooper()).idle() }
            SensitivePreferences.setTestKey(null)
            testRoot.deleteRecursively()
        }
    }

    private fun buildInternalDb(): InternalDatabase =
        Room.databaseBuilder(testContext, InternalDatabase::class.java, InternalDatabase.DB_NAME)
            .allowMainThreadQueries()
            .build()

    private fun readField(target: Any, fieldName: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val field = runCatching { cls.getDeclaredField(fieldName) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return field.get(target)
            }
            cls = cls.superclass
        }
        return null
    }

    private fun remoteViewsText(widgetId: Int, targetViewId: Int): String? {
        val views = recordedRemoteViews[widgetId] ?: return null
        val actions = readField(views, "mActions") as? List<*> ?: return null
        var result: String? = null
        for (action in actions) {
            if (action == null) continue
            val viewId = readField(action, "viewId") as? Int
            val methodName = readField(action, "methodName") as? String
            if (viewId == targetViewId && methodName == "setText") {
                result = readField(action, "value")?.toString()
            }
        }
        return result
    }

    private fun remoteViewsVisibility(widgetId: Int, targetViewId: Int): Int? {
        val views = recordedRemoteViews[widgetId] ?: return null
        val actions = readField(views, "mActions") as? List<*> ?: return null
        var result: Int? = null
        for (action in actions) {
            if (action == null) continue
            val viewId = readField(action, "viewId") as? Int
            val methodName = readField(action, "methodName") as? String
            if (viewId == targetViewId && methodName == "setVisibility") {
                result = readField(action, "value") as? Int
            }
        }
        return result
    }

    @Test
    fun `logout while MusicService is stopped clears all widgets including playback, playlist, and recognizer`() = runBlocking {
        sessionManager.initializeOnStartup()
        database.insert(
            SongEntity(
                id = "song-secret-1",
                title = "Secret User A Song",
                liked = true,
                likedDate = LocalDateTime.now(),
            ),
        )

        metrolistWidgetManager.updateWidgets(
            title = "Secret User A Song",
            artist = "Secret User A Artist",
            artworkUri = null,
            isPlaying = true,
            isLiked = true,
            duration = 180_000L,
            currentPosition = 30_000L,
        )

        val recognizerArt = File(testContext.cacheDir, MusicRecognizerWidgetService.ALBUM_ART_CACHE_FILE).apply {
            writeText("fake-art")
        }
        testContext.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(MusicRecognizerWidgetService.PREF_STATE, MusicRecognizerWidgetService.STATE_SUCCESS)
            .putString(MusicRecognizerWidgetService.PREF_SONG_TITLE, "Recognized Secret Song")
            .putString(MusicRecognizerWidgetService.PREF_ARTIST_NAME, "Recognized Secret Artist")
            .putString(MusicRecognizerWidgetService.PREF_COVER_ART_PATH, recognizerArt.absolutePath)
            .commit()
        MusicRecognizerWidgetReceiver().onUpdate(testContext, appWidgetManager, intArrayOf(recognizerWidgetId))

        // Sanity check: widgets show User A's data prior to logout
        assertEquals("Secret User A Song", remoteViewsText(musicWidgetId, R.id.widget_song_title))
        assertEquals("Secret User A Song", remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))
        assertEquals("Recognized Secret Song", remoteViewsText(recognizerWidgetId, R.id.widget_recognizer_song_title))

        // Logout with MusicService stopped
        assertFalse(MusicService.isRunning)
        gateway.signOut()
        sessionManager.switchToUid(null, null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // All widgets show safe signed-out idle state with zero personal metadata
        assertEquals("No song playing", remoteViewsText(musicWidgetId, R.id.widget_song_title))
        assertEquals("Tap to open", remoteViewsText(musicWidgetId, R.id.widget_artist_name))
        assertNotNull(recordedRemoteViews[turntableWidgetId])

        assertEquals("Not playing", remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))
        assertEquals("Choose something below", remoteViewsText(playlistWidgetId, R.id.widget_playlist_artist_name))
        assertEquals(View.GONE, remoteViewsVisibility(playlistWidgetId, R.id.widget_playlist_quick_picks_section))

        assertEquals("Tap to recognize music", remoteViewsText(recognizerWidgetId, R.id.widget_recognizer_song_title))
        assertFalse(recognizerArt.exists())
        assertNull(Shadows.shadowOf(app).nextStartedService)
    }

    @Test
    fun `widget onUpdate after restart while signed out resets stale widgets without starting MusicService`() = runBlocking {
        // Seed signed-out session + stale widget state before reboot/onUpdate
        gateway.signOut()
        sessionManager.initializeOnStartup()
        assertNull(sessionManager.isolatedUidValue)

        testContext.getSharedPreferences(MusicRecognizerWidgetService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(MusicRecognizerWidgetService.PREF_STATE, MusicRecognizerWidgetService.STATE_SUCCESS)
            .putString(MusicRecognizerWidgetService.PREF_SONG_TITLE, "Stale Recognized Title")
            .putString(MusicRecognizerWidgetService.PREF_ARTIST_NAME, "Stale Recognized Artist")
            .commit()

        MusicService.setRunningForTest(false)
        MusicWidgetReceiver().onUpdate(testContext, appWidgetManager, intArrayOf(musicWidgetId))
        TurntableWidgetReceiver().onUpdate(testContext, appWidgetManager, intArrayOf(turntableWidgetId))
        PlaylistWidgetReceiver().onUpdate(testContext, appWidgetManager, intArrayOf(playlistWidgetId))
        MusicRecognizerWidgetReceiver().onUpdate(testContext, appWidgetManager, intArrayOf(recognizerWidgetId))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull(Shadows.shadowOf(app).nextStartedService)
        assertEquals("No song playing", remoteViewsText(musicWidgetId, R.id.widget_song_title))
        assertEquals("Not playing", remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))
        assertEquals(View.GONE, remoteViewsVisibility(playlistWidgetId, R.id.widget_playlist_quick_picks_section))
        assertEquals("Tap to recognize music", remoteViewsText(recognizerWidgetId, R.id.widget_recognizer_song_title))
    }

    @Test
    fun `switching User A to User B clears User A track info and prevents signed-out widget clicks from starting MusicService`() = runBlocking {
        sessionManager.initializeOnStartup()
        metrolistWidgetManager.updateWidgets(
            title = "User A Track",
            artist = "User A Artist",
            artworkUri = null,
            isPlaying = true,
            isLiked = true,
        )

        val accountB = AuthAccount(
            uid = "uid-b",
            email = "b@example.com",
            displayName = "User B",
            providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID),
            isAnonymous = false,
        )
        gateway.account = accountB
        sessionManager.switchToUid("uid-b", accountB)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("No song playing", remoteViewsText(musicWidgetId, R.id.widget_song_title))
        assertEquals("Not playing", remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))

        // Signed-out widget clicks must not start MusicService
        gateway.signOut()
        sessionManager.switchToUid(null, null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Shadows.shadowOf(app).clearStartedServices()

        MusicWidgetReceiver().onReceive(testContext, Intent(MusicWidgetReceiver.ACTION_PLAY_PAUSE))
        TurntableWidgetReceiver().onReceive(testContext, Intent(TurntableWidgetReceiver.ACTION_TURNTABLE_NEXT))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull(Shadows.shadowOf(app).nextStartedService)
    }

    @Test
    fun `TurntableWidgetReceiver dispatches ACTION_UPDATE_TURNTABLE_WIDGET when MusicService is running and signed in`() = runBlocking {
        sessionManager.initializeOnStartup()
        MusicService.setRunningForTest(true)
        Shadows.shadowOf(app).clearStartedServices()

        TurntableWidgetReceiver().onUpdate(testContext, appWidgetManager, intArrayOf(turntableWidgetId))

        val startedIntent = Shadows.shadowOf(app).nextStartedService
        assertTrue(startedIntent != null)
        assertEquals(TurntableWidgetReceiver.ACTION_UPDATE_TURNTABLE_WIDGET, startedIntent.action)
    }

    @Test
    fun `logout while MusicService is running immediately resets widgets to idle state`() = runBlocking {
        sessionManager.initializeOnStartup()
        MusicService.setRunningForTest(true)
        metrolistWidgetManager.updateWidgets(
            title = "Active Playback Song",
            artist = "Active Playback Artist",
            artworkUri = null,
            isPlaying = true,
            isLiked = true,
            duration = 200_000L,
            currentPosition = 50_000L,
        )

        assertEquals("Active Playback Song", remoteViewsText(musicWidgetId, R.id.widget_song_title))

        gateway.signOut()
        sessionManager.switchToUid(null, null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("No song playing", remoteViewsText(musicWidgetId, R.id.widget_song_title))
        assertEquals("Tap to open", remoteViewsText(musicWidgetId, R.id.widget_artist_name))
        assertEquals("Not playing", remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))
        assertEquals(View.GONE, remoteViewsVisibility(playlistWidgetId, R.id.widget_playlist_quick_picks_section))
    }

    @Test
    fun `concurrent quick-pick DB updates and playback updates do not overwrite active song with Not playing`() = runBlocking {
        sessionManager.initializeOnStartup()

        repeat(5) { iteration ->
            val expectedTitle = "Active Track $iteration"
            val dbJob = launch(Dispatchers.IO) {
                database.insert(
                    SongEntity(
                        id = "race-song-$iteration",
                        title = "DB Song $iteration",
                        liked = true,
                        likedDate = LocalDateTime.now(),
                    ),
                )
            }
            val widgetUpdateJob = launch(Dispatchers.Default) {
                playlistWidgetManager.updateWidgets(
                    title = expectedTitle,
                    artist = "Artist $iteration",
                    artworkUri = null,
                    isPlaying = true,
                    isLiked = true,
                    duration = 180_000L,
                    currentPosition = 10_000L,
                )
            }
            joinAll(dbJob, widgetUpdateJob)
            assertEquals(expectedTitle, remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))

            // Wait past the 500ms quick-pick debounce and verify it preserves the active track
            delay(650L)
            assertEquals(expectedTitle, remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))
            assertEquals(View.VISIBLE, remoteViewsVisibility(playlistWidgetId, R.id.widget_playlist_quick_picks_section))
        }
    }

    @Test
    fun `concurrent playback updates and logout deterministically clear playlist widget without leaking track metadata`() = runBlocking {
        sessionManager.initializeOnStartup()

        val updateJobs = (1..20).map { index ->
            launch(Dispatchers.Default) {
                playlistWidgetManager.updateWidgets(
                    title = "Secret Concurrent Song $index",
                    artist = "Secret Artist $index",
                    artworkUri = null,
                    isPlaying = true,
                    isLiked = true,
                )
            }
        }
        delay(5L)
        gateway.signOut()
        sessionManager.switchToUid(null, null)
        updateJobs.joinAll()
        delay(650L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Not playing", remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))
        assertEquals("Choose something below", remoteViewsText(playlistWidgetId, R.id.widget_playlist_artist_name))
        assertEquals(View.GONE, remoteViewsVisibility(playlistWidgetId, R.id.widget_playlist_quick_picks_section))
    }

    @Test
    fun `repeated concurrent updateWidgets calls converge deterministically to final playback state`() = runBlocking {
        sessionManager.initializeOnStartup()

        val burstJobs = (1..25).map { index ->
            launch(Dispatchers.Default) {
                playlistWidgetManager.updateWidgets(
                    title = "Burst Track $index",
                    artist = "Burst Artist $index",
                    artworkUri = null,
                    isPlaying = index % 2 == 0,
                    isLiked = false,
                    duration = 200_000L,
                    currentPosition = index * 1000L,
                )
            }
        }
        burstJobs.joinAll()

        playlistWidgetManager.updateWidgets(
            title = "Final Deterministic Track",
            artist = "Final Deterministic Artist",
            artworkUri = null,
            isPlaying = true,
            isLiked = true,
            duration = 240_000L,
            currentPosition = 42_000L,
        )

        assertEquals("Final Deterministic Track", remoteViewsText(playlistWidgetId, R.id.widget_playlist_song_title))
        assertEquals("Final Deterministic Artist", remoteViewsText(playlistWidgetId, R.id.widget_playlist_artist_name))
    }
}
