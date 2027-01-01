/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.WritableDownloadIndex
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.YouTube
import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.AppLanguageKey
import com.metrolist.music.constants.CheckForUpdatesKey
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.constants.EnableHighRefreshRateKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.PlayCountEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.PodcastEntity
import com.metrolist.music.db.entities.RecognitionHistory
import com.metrolist.music.db.entities.SearchHistory
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.db.entities.SpeedDialItem
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.playback.MusicService
import com.metrolist.music.sync.CloudSyncMetadataStore
import com.metrolist.music.sync.FirebaseCloudSyncAuthProvider
import com.metrolist.music.utils.SensitivePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class UserSessionDataManagerTest {

    private class FakeFirebaseAuthGateway(
        initialAccount: AuthAccount? = null,
    ) : FirebaseAuthGateway {
        var account: AuthAccount? = initialAccount
        var authListener: ((AuthAccount?) -> Unit)? = null

        override fun currentAccount(): AuthAccount? = account

        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
            authListener = onChanged
        }

        override fun createGoogleCredential(idToken: String): AuthCredentialRef =
            GoogleIdTokenCredentialRef(idToken)

        override fun signInWithCredential(
            credential: AuthCredentialRef,
            onComplete: (AuthGatewayResult) -> Unit,
        ) {
            val signedIn = account ?: error("account must be set")
            authListener?.invoke(signedIn)
            onComplete(AuthGatewayResult.Success(signedIn))
        }

        override fun signOut() {
            account = null
            authListener?.invoke(null)
        }
    }

    private class IsolatedTestContext(
        base: Context,
        private val customFilesDir: File,
        private val customDbDir: File,
    ) : ContextWrapper(base) {
        override fun getFilesDir(): File = customFilesDir
        override fun getDatabasePath(name: String): File = File(customDbDir, name)
        override fun getApplicationContext(): Context = this
    }

    private lateinit var testRoot: File
    private lateinit var filesDir: File
    private lateinit var dbDir: File
    private lateinit var testContext: IsolatedTestContext
    private lateinit var database: MusicDatabase
    private lateinit var dataStoreJob: kotlinx.coroutines.Job
    private lateinit var liveDataStore: DataStore<Preferences>
    private lateinit var databaseProvider: StandaloneDatabaseProvider
    private lateinit var downloadCache: SimpleCache
    private lateinit var playerCache: SimpleCache
    private lateinit var downloadUtil: DownloadUtil
    private lateinit var cloudSyncMetadataStore: CloudSyncMetadataStore
    private val cookiesClearedCount = AtomicInteger(0)

    @Before
    fun setup() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 11).toByte() }, "AES"))
        testRoot = Files.createTempDirectory("srg").toFile()
        filesDir = File(testRoot, "f").apply { mkdirs() }
        dbDir = File(testRoot, "d").apply { mkdirs() }
        testContext = IsolatedTestContext(baseContext, filesDir, dbDir)

        dataStoreJob = SupervisorJob()
        liveDataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + dataStoreJob),
            produceFile = { File(filesDir, "test_settings.preferences_pb") },
        )

        database = MusicDatabase(
            delegate = buildInternalDb(),
            reopenFactory = ::buildInternalDb,
        )

        databaseProvider = StandaloneDatabaseProvider(testContext)
        downloadCache = SimpleCache(
            File(testRoot, "download_cache").apply { mkdirs() },
            NoOpCacheEvictor(),
            databaseProvider,
        )
        playerCache = SimpleCache(
            File(testRoot, "player_cache").apply { mkdirs() },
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
        cloudSyncMetadataStore = CloudSyncMetadataStore(testContext)
        cookiesClearedCount.set(0)
        YouTube.cookie = null
        YouTube.visitorData = null
        YouTube.dataSyncId = null
        LastFM.sessionKey = null
    }

    @After
    fun tearDown() {
        runBlocking {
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

    private fun googleAccount(
        uid: String,
        email: String = "$uid@example.com",
        displayName: String = "Name $uid",
    ) = AuthAccount(
        uid = uid,
        email = email,
        displayName = displayName,
        providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID),
        isAnonymous = false,
    )

    private fun createSessionManager(
        gateway: FakeFirebaseAuthGateway,
        legacyPreferencesMerger: suspend (DataStore<Preferences>, File) -> Unit =
            UserPreferenceIsolation::mergeNonSensitiveLegacyPreferences,
    ): Pair<GoogleAuthRepository, UserSessionDataManager> {
        val authRepo = GoogleAuthRepository(gateway)
        val manager = UserSessionDataManager(
            context = testContext,
            database = database,
            liveDataStore = liveDataStore,
            googleAuthRepository = authRepo,
            cloudSyncMetadataStore = cloudSyncMetadataStore,
            downloadUtil = downloadUtil,
            dbFileName = InternalDatabase.DB_NAME,
            databaseDirectoryProvider = { dbDir },
            clearWebViewCookies = { cookiesClearedCount.incrementAndGet() },
            legacyPreferencesMerger = legacyPreferencesMerger,
        )
        return authRepo to manager
    }

    private fun putCompletedDownloadInIndex(songId: String) {
        val index = downloadUtil.downloadManager.downloadIndex as WritableDownloadIndex
        val request = DownloadRequest.Builder(songId, Uri.parse("https://example.com/$songId")).build()
        val progress = DownloadProgress().apply {
            bytesDownloaded = 2048L
            percentDownloaded = 100f
        }
        val download = Download(
            request,
            Download.STATE_COMPLETED,
            100L,
            200L,
            2048L,
            Download.STOP_REASON_NONE,
            Download.FAILURE_REASON_NONE,
            progress,
        )
        index.putDownload(download)
    }

    @Test
    fun `user data is strictly isolated across sign-out and Google account switches`() = runBlocking {
        val accountA = googleAccount(uid = "uid-alpha", displayName = "Alpha User")
        val accountB = googleAccount(uid = "uid-beta", displayName = "Beta User")
        val gateway = FakeFirebaseAuthGateway(initialAccount = accountA)
        val (_, manager) = createSessionManager(gateway)
        val cloudSyncAuth = FirebaseCloudSyncAuthProvider(manager)

        val playbackEvents = mutableListOf<String>()
        manager.registerPlaybackController(
            object : SessionPlaybackController {
                override suspend fun onBeforeSessionSwitch(previousUid: String?) {
                    playbackEvents += "before:$previousUid"
                }

                override suspend fun onSessionActivated(newUid: String?) {
                    playbackEvents += "activated:$newUid"
                }
            },
        )

        manager.initializeOnStartup()
        assertEquals("uid-alpha", manager.isolatedUidValue)
        assertEquals("uid-alpha", cloudSyncAuth.currentUidValue)

        // Populate Account A personal data across Room, DataStore, persistent queue, and downloads
        val now = LocalDateTime.now()
        database.insert(
            SongEntity(
                id = "song-a1",
                title = "Alpha Song",
                duration = 180,
                liked = true,
                likedDate = now,
                inLibrary = now,
                totalPlayTime = 90_000L,
                isDownloaded = true,
                dateDownload = now,
            ),
        )
        database.insert(PlaylistEntity(id = "pl-a1", name = "Alpha Playlist", bookmarkedAt = now))
        database.insert(PlaylistSongMap(playlistId = "pl-a1", songId = "song-a1", position = 0))
        database.insert(Event(songId = "song-a1", timestamp = now, playTime = 45_000L))
        database.insert(PlayCountEntity(song = "song-a1", year = 2026, month = 12, count = 9))
        database.insert(SearchHistory(query = "alpha search"))
        database.insert(
            RecognitionHistory(
                trackId = "rec-a1",
                title = "Alpha Recognized",
                artist = "Alpha Artist",
                recognizedAt = now,
            ),
        )
        database.speedDialDao.insert(
            SpeedDialItem(id = "sd-a1", title = "Alpha Dial", type = "SONG", createDate = 100L),
        )
        database.insert(PodcastEntity(id = "MPSP_a1", title = "Alpha Podcast", bookmarkedAt = now))

        putCompletedDownloadInIndex("song-a1")
        downloadUtil.claimDownloadOwnership("song-a1")

        liveDataStore.edit { prefs ->
            prefs[EnableHighRefreshRateKey] = true // device-global
            prefs[CheckForUpdatesKey] = false // device-global
            prefs[DarkModeKey] = "DARK" // user-owned theme preference
            prefs[AccountNameKey] = "Alpha Custom Name" // user-owned
            prefs[InnerTubeCookieKey] = "SAPISID=alpha_cookie" // user-owned
            prefs[LastFMSessionKey] = "alpha_lfm" // user-owned
        }
        YouTube.cookie = "SAPISID=alpha_cookie"
        LastFM.sessionKey = "alpha_lfm"
        filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).writeText("alpha-queue-bytes")

        // 1. Sign out -> all active user data cleared, device-global preferences preserved
        gateway.account = null
        manager.switchToUid(null, null)

        assertNull(manager.isolatedUidValue)
        assertNull(cloudSyncAuth.currentUidValue)
        assertTrue(database.likedSongEntitiesByNameAsc().isEmpty())
        assertTrue(database.playlistEntitiesByNameAsc().isEmpty())
        assertTrue(database.recentEventsBlocking(50).isEmpty())
        assertTrue(database.allPlayCountsBlocking().isEmpty())
        assertTrue(database.searchHistory().first().isEmpty())
        assertTrue(database.recognitionHistory().first().isEmpty())
        assertTrue(database.speedDialDao.getAll().first().isEmpty())
        assertTrue(database.downloadedSongsBlocking().isEmpty())
        assertTrue(downloadUtil.downloads.value.isEmpty())
        assertFalse(filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).exists())
        assertNull(YouTube.cookie)
        assertNull(LastFM.sessionKey)
        assertTrue(cookiesClearedCount.get() >= 1)

        val signedOutPrefs = liveDataStore.data.first()
        assertEquals(true, signedOutPrefs[EnableHighRefreshRateKey])
        assertEquals(false, signedOutPrefs[CheckForUpdatesKey])
        assertNull(signedOutPrefs[DarkModeKey])
        assertNull(signedOutPrefs[AccountNameKey])
        assertNull(signedOutPrefs[InnerTubeCookieKey])
        assertNull(signedOutPrefs[LastFMSessionKey])

        // 2. Sign in as Account B -> starts completely clean, zero leakage from Account A
        gateway.account = accountB
        manager.switchToUid(accountB.uid, accountB)

        assertEquals("uid-beta", manager.isolatedUidValue)
        assertTrue(database.likedSongEntitiesByNameAsc().isEmpty())
        assertTrue(database.playlistEntitiesByNameAsc().isEmpty())
        assertTrue(database.recentEventsBlocking(50).isEmpty())
        assertTrue(database.allPlayCountsBlocking().isEmpty())
        assertTrue(database.downloadedSongsBlocking().isEmpty())
        assertTrue(downloadUtil.downloads.value.isEmpty())
        assertFalse(filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).exists())

        val betaPrefs = liveDataStore.data.first()
        assertEquals("Beta User", betaPrefs[AccountNameKey])
        assertNull(betaPrefs[DarkModeKey])
        assertNull(betaPrefs[InnerTubeCookieKey])
        assertEquals(true, betaPrefs[EnableHighRefreshRateKey])
        assertEquals(false, betaPrefs[CheckForUpdatesKey])

        database.insert(
            SongEntity(
                id = "song-b1",
                title = "Beta Song",
                liked = true,
                likedDate = now,
                inLibrary = now,
            ),
        )
        database.insert(PlaylistEntity(id = "pl-b1", name = "Beta Playlist", bookmarkedAt = now))

        // 3. Switch back to Account A -> Account A's data & downloads restored without Account B's data
        gateway.account = accountA
        manager.switchToUid(accountA.uid, accountA)

        assertEquals("uid-alpha", manager.isolatedUidValue)
        assertEquals(listOf("song-a1"), database.likedSongEntitiesByNameAsc().map { it.id })
        assertEquals(listOf("pl-a1"), database.playlistEntitiesByNameAsc().map { it.id })
        assertEquals(1, database.recentEventsBlocking(50).size)
        assertEquals(9, database.allPlayCountsBlocking().single().count)
        assertEquals(listOf("alpha search"), database.searchHistory().first().map { it.query })
        assertEquals(listOf("rec-a1"), database.recognitionHistory().first().map { it.trackId })
        assertEquals(listOf("sd-a1"), database.speedDialDao.getAll().first().map { it.id })
        assertEquals(listOf("song-a1"), database.downloadedSongsBlocking().map { it.song.id })
        assertTrue("song-a1" in downloadUtil.downloads.value)
        assertEquals("alpha-queue-bytes", filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).readText())
        val restoredAlphaPrefs = liveDataStore.data.first()
        assertEquals("DARK", restoredAlphaPrefs[DarkModeKey])
        assertEquals("Alpha Custom Name", restoredAlphaPrefs[AccountNameKey])
        assertEquals("SAPISID=alpha_cookie", restoredAlphaPrefs[InnerTubeCookieKey])

        assertTrue("before:uid-alpha" in playbackEvents)
        assertTrue("activated:null" in playbackEvents)
        assertTrue("activated:uid-beta" in playbackEvents)
        assertTrue("activated:uid-alpha" in playbackEvents)
    }

    @Test
    fun `pre-existing unowned legacy data is staged safely and requires explicit confirmation before import`() = runBlocking {
        // Seed pre-existing unowned data (prior to Google-only auth / no session_state.json)
        val now = LocalDateTime.now()
        database.insert(
            SongEntity(
                id = "legacy-song-1",
                title = "Legacy Track",
                duration = 210,
                liked = true,
                likedDate = now,
                inLibrary = now,
                totalPlayTime = 60_000L,
                isDownloaded = true,
                dateDownload = now,
            ),
        )
        database.insert(PlaylistEntity(id = "legacy-pl-1", name = "Legacy Mix", bookmarkedAt = now))
        database.insert(PlaylistSongMap(playlistId = "legacy-pl-1", songId = "legacy-song-1", position = 0))
        database.insert(Event(songId = "legacy-song-1", timestamp = now, playTime = 30_000L))
        database.insert(PlayCountEntity(song = "legacy-song-1", year = 2026, month = 11, count = 4))
        database.insert(SearchHistory(query = "legacy query"))
        putCompletedDownloadInIndex("legacy-song-1")

        liveDataStore.edit { prefs ->
            prefs[DarkModeKey] = "LIGHT" // device-global
            prefs[AccountNameKey] = "Legacy Listener" // non-sensitive user pref
            prefs[InnerTubeCookieKey] = "SAPISID=legacy_secret_cookie" // sensitive user pref
        }
        filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).writeText("legacy-queue")

        // User signs in with Google for the first time
        val newAccount = googleAccount(uid = "uid-new-google", displayName = "New Google User")
        val gateway = FakeFirebaseAuthGateway(initialAccount = newAccount)
        val (_, manager) = createSessionManager(gateway)
        val mutatedSignals = AtomicInteger(0)
        manager.registerOnSessionDataMutated { mutatedSignals.incrementAndGet() }

        manager.initializeOnStartup()

        // Legacy data must NOT be silently auto-merged into the Google account
        assertEquals("uid-new-google", manager.isolatedUidValue)
        assertTrue(database.likedSongEntitiesByNameAsc().isEmpty())
        assertTrue(database.playlistEntitiesByNameAsc().isEmpty())
        assertTrue(database.recentEventsBlocking(50).isEmpty())
        assertFalse(filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).exists())

        val prompt = manager.pendingLegacyImportPrompt.value
        assertNotNull(prompt)
        assertEquals(1, prompt!!.likedSongsCount)
        assertEquals(1, prompt.playlistCount)
        assertEquals(1, prompt.historyCount)
        assertTrue(prompt.hasPreferencesOrQueue)

        // Declining keeps account empty and retains staged legacy data on disk
        manager.declineLegacyDataForCurrentUser()
        assertNull(manager.pendingLegacyImportPrompt.value)
        assertTrue(database.likedSongEntitiesByNameAsc().isEmpty())
        assertTrue(File(filesDir, "user_profiles/_legacy_unowned").isDirectory)

        // Another Google user (or explicit user import trigger) sees the prompt and chooses Import
        val secondAccount = googleAccount(uid = "uid-second-google", displayName = "Second User")
        gateway.account = secondAccount
        manager.switchToUid(secondAccount.uid, secondAccount)
        assertNotNull(manager.pendingLegacyImportPrompt.value)

        // Ensure second user's existing song data isn't overwritten and sensitive legacy cookie isn't imported
        val importResult = manager.importLegacyDataForCurrentUser()
        assertTrue(importResult.isSuccess)
        assertNull(manager.pendingLegacyImportPrompt.value)
        assertEquals(1, mutatedSignals.get())

        assertEquals(listOf("legacy-song-1"), database.likedSongEntitiesByNameAsc().map { it.id })
        assertEquals(listOf("legacy-pl-1"), database.playlistEntitiesByNameAsc().map { it.id })
        assertEquals(1, database.recentEventsBlocking(50).size)
        assertEquals(4, database.allPlayCountsBlocking().single().count)
        assertEquals(listOf("legacy query"), database.searchHistory().first().map { it.query })
        assertEquals(listOf("legacy-song-1"), database.downloadedSongsBlocking().map { it.song.id })
        assertTrue("legacy-song-1" in downloadUtil.downloads.value)
        assertEquals("legacy-queue", filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).readText())

        // Sensitive legacy credentials must NOT be imported automatically
        val importedPrefs = liveDataStore.data.first()
        assertNull(importedPrefs[InnerTubeCookieKey])
        assertEquals("LIGHT", importedPrefs[DarkModeKey])
    }

    @Test
    fun `app language is isolated per Google user and pre-migration selection survives only for first or single user`() = runBlocking {
        // User picks Hindi before signing in (or pre-migration single-user setting)
        liveDataStore.edit { prefs ->
            prefs[AppLanguageKey] = "hi"
        }

        val accountA = googleAccount(uid = "uid-lang-a", displayName = "User A")
        val accountB = googleAccount(uid = "uid-lang-b", displayName = "User B")
        val gateway = FakeFirebaseAuthGateway(initialAccount = accountA)
        val (_, manager) = createSessionManager(gateway)

        manager.initializeOnStartup()
        // First user keeps pre-existing language selection
        assertEquals("hi", liveDataStore.data.first()[AppLanguageKey])

        // Sign out -> language resets to signed-out/system default
        gateway.account = null
        manager.switchToUid(null, null)
        assertNull(liveDataStore.data.first()[AppLanguageKey])

        // Sign in as User B -> starts fresh, does NOT inherit User A's Hindi language
        gateway.account = accountB
        manager.switchToUid(accountB.uid, accountB)
        assertNull(liveDataStore.data.first()[AppLanguageKey])

        liveDataStore.edit { prefs ->
            prefs[AppLanguageKey] = "en"
        }

        // Switch back to User A -> User A's Hindi language is restored
        gateway.account = accountA
        manager.switchToUid(accountA.uid, accountA)
        assertEquals("hi", liveDataStore.data.first()[AppLanguageKey])

        // Switch back to User B -> User B's English language is preserved
        gateway.account = accountB
        manager.switchToUid(accountB.uid, accountB)
        assertEquals("en", liveDataStore.data.first()[AppLanguageKey])
    }

    @Test
    fun `legacy migration retry after preference failure is idempotent and deletes staging only after full completion`() = runBlocking {
        val now = LocalDateTime.of(2026, 12, 1, 12, 0)
        database.insert(
            SongEntity(
                id = "song-shared-id",
                title = "Legacy Song",
                duration = 200,
                liked = true,
                likedDate = now,
                inLibrary = now,
                totalPlayTime = 60_000L,
            ),
        )
        database.insert(PlaylistEntity(id = "shared-playlist-id", name = "Legacy Mix", bookmarkedAt = now))
        database.insert(PlaylistSongMap(playlistId = "shared-playlist-id", songId = "song-shared-id", position = 0))
        database.insert(Event(songId = "song-shared-id", timestamp = now, playTime = 30_000L))
        database.insert(PlayCountEntity(song = "song-shared-id", year = 2026, month = 11, count = 4))
        liveDataStore.edit { prefs ->
            prefs[DarkModeKey] = "DARK"
            prefs[AccountNameKey] = "Legacy Listener"
        }
        filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).writeText("legacy-queue-data")

        val prefMergeAttempts = AtomicInteger(0)
        val accountA = googleAccount(uid = "uid-idempotent", displayName = "Idempotent User")
        val gateway = FakeFirebaseAuthGateway(initialAccount = accountA)
        val (_, manager) = createSessionManager(
            gateway = gateway,
            legacyPreferencesMerger = { store, file ->
                if (prefMergeAttempts.incrementAndGet() == 1) {
                    throw java.io.IOException("Simulated preference merge failure")
                }
                UserPreferenceIsolation.mergeNonSensitiveLegacyPreferences(store, file)
            },
        )

        manager.initializeOnStartup()

        // Populate pre-existing data on accountA so conflict resolution (totalPlayTime sum + playlist ID remap) runs
        database.insert(
            SongEntity(
                id = "song-shared-id",
                title = "Account Song",
                duration = 200,
                totalPlayTime = 15_000L,
            ),
        )
        database.insert(PlaylistEntity(id = "shared-playlist-id", name = "Account Existing Mix", bookmarkedAt = now))

        // First attempt: DB merge commits, then preferences merge fails
        val firstAttempt = manager.importLegacyDataForCurrentUser()
        assertTrue(firstAttempt.isFailure)
        val legacyRoot = File(filesDir, "user_profiles/_legacy_unowned")
        assertTrue(legacyRoot.isDirectory)
        assertTrue(File(legacyRoot, "legacy_migration_progress.json").isFile)
        assertNotNull(manager.pendingLegacyImportPrompt.value)
        assertEquals(75_000L, database.songEntity("song-shared-id")!!.totalPlayTime)

        // Retry: skips already-completed DB merge, completes prefs + queue, and deletes _legacy_unowned
        val secondAttempt = manager.importLegacyDataForCurrentUser()
        assertTrue(secondAttempt.isSuccess)
        assertFalse(legacyRoot.exists())
        assertNull(manager.pendingLegacyImportPrompt.value)

        // Verify zero duplication across playTime, playCount, events, and remapped playlists
        assertEquals(75_000L, database.songEntity("song-shared-id")!!.totalPlayTime)
        assertEquals(4, database.allPlayCountsBlocking().single().count)
        assertEquals(1, database.recentEventsBlocking(50).size)
        val playlists = database.playlistEntitiesByNameAsc()
        assertEquals(2, playlists.size)
        assertEquals(listOf("Account Existing Mix", "Legacy Mix"), playlists.map { it.name })
        assertEquals("DARK", liveDataStore.data.first()[DarkModeKey])
        assertEquals("legacy-queue-data", filesDir.resolve(MusicService.PERSISTENT_QUEUE_FILE).readText())
    }

    @Test
    fun `default clearWebViewCookies does not deadlock during startup runBlocking IO on main thread`() {
        val profilesDir = File(filesDir, "user_profiles").apply { mkdirs() }
        File(profilesDir, "session_state.json").writeText(
            """{"activeLocalUid":"uid-stale","knownUids":["uid-stale"],"legacyDataStaged":false}""",
        )

        val authRepo = GoogleAuthRepository(FakeFirebaseAuthGateway(initialAccount = null))
        val manager = UserSessionDataManager(
            context = testContext,
            database = database,
            liveDataStore = liveDataStore,
            googleAuthRepository = authRepo,
            cloudSyncMetadataStore = cloudSyncMetadataStore,
            downloadUtil = downloadUtil,
            dbFileName = InternalDatabase.DB_NAME,
            databaseDirectoryProvider = { dbDir },
        )

        // Warm lazy Room & DataStore initialization so cold Robolectric native loading
        // does not skew the startup deadlock timeout check.
        database.openHelper.writableDatabase
        runBlocking { liveDataStore.data.first() }

        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        runBlocking(Dispatchers.IO) {
            withTimeout(5_000L) {
                manager.initializeOnStartup()
            }
        }

        assertNull(manager.isolatedUidValue)
        val persistedState = File(profilesDir, "session_state.json").readText()
        assertTrue(persistedState.contains("\"activeLocalUid\":null"))
    }

    @Test
    fun `initializeOnStartup restores archived database when live db is missing for active UID`() = runBlocking {
        val account = googleAccount(uid = "uid-recover", displayName = "Recover User")
        val gateway = FakeFirebaseAuthGateway(initialAccount = account)
        val (_, manager) = createSessionManager(gateway)

        manager.initializeOnStartup()
        database.insert(
            SongEntity(
                id = "song-recovered",
                title = "Recovered Track",
                duration = 180,
                liked = true,
                likedDate = LocalDateTime.of(2026, 12, 10, 9, 0),
                inLibrary = LocalDateTime.of(2026, 12, 10, 9, 0),
            ),
        )

        // Archive the DB into the profile directory and simulate a missing live DB after a mid-switch kill.
        val profileDir = manager.profileDir(account.uid).apply { mkdirs() }
        database.checkpoint()
        database.close()
        val liveDb = File(dbDir, InternalDatabase.DB_NAME)
        val archivedDb = File(profileDir, InternalDatabase.DB_NAME)
        liveDb.copyTo(archivedDb, overwrite = true)
        File("${liveDb.absolutePath}-wal").takeIf { it.isFile }?.copyTo(File("${archivedDb.absolutePath}-wal"), overwrite = true)
        File("${liveDb.absolutePath}-shm").takeIf { it.isFile }?.copyTo(File("${archivedDb.absolutePath}-shm"), overwrite = true)
        android.database.sqlite.SQLiteDatabase.openDatabase(
            archivedDb.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE,
        ).use { sqlite ->
            sqlite.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            sqlite.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
        }
        File("${archivedDb.absolutePath}-wal").delete()
        File("${archivedDb.absolutePath}-shm").delete()
        liveDb.delete()
        File("${liveDb.absolutePath}-wal").delete()
        File("${liveDb.absolutePath}-shm").delete()

        assertFalse(liveDb.exists())
        assertTrue(archivedDb.isFile)

        manager.initializeOnStartup()

        assertTrue(liveDb.isFile)
        assertEquals("Recovered Track", database.songEntity("song-recovered")?.title)
    }
}
