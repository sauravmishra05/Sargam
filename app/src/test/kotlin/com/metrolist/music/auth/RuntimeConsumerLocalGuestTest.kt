/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.listentogether.FirebaseListenTogetherAuthProvider
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.sync.CloudSyncMetadataStore
import com.metrolist.music.sync.FirebaseCloudSyncAuthProvider
import com.metrolist.music.utils.SensitivePreferences
import com.metrolist.music.widget.MetrolistWidgetManager
import com.metrolist.music.widget.PlaylistWidgetManager
import com.metrolist.music.widget.WidgetLogoutStateTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    application = WidgetLogoutStateTest.WidgetLogoutTestApplication::class,
    shadows = [WidgetLogoutStateTest.RecordingAppWidgetManagerShadow::class],
)
class RuntimeConsumerLocalGuestTest {

    private class FakeAuthGateway(
        override val isAvailable: Boolean,
        var account: AuthAccount? = null,
    ) : FirebaseAuthGateway {
        override fun currentAccount(): AuthAccount? = account

        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) = Unit

        override fun createGoogleCredential(idToken: String): AuthCredentialRef =
            GoogleIdTokenCredentialRef(idToken)

        override fun signInWithCredential(
            credential: AuthCredentialRef,
            onComplete: (AuthGatewayResult) -> Unit,
        ) {
            onComplete(
                AuthGatewayResult.Failure(
                    kind = AuthFailureKind.CONFIGURATION,
                    message = GoogleAuthRepository.UNAVAILABLE_MESSAGE,
                ),
            )
        }

        override fun signOut() {
            account = null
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
    private lateinit var dataStoreJob: Job
    private lateinit var liveDataStore: DataStore<Preferences>
    private lateinit var databaseProvider: StandaloneDatabaseProvider
    private lateinit var downloadCache: SimpleCache
    private lateinit var playerCache: SimpleCache
    private lateinit var downloadUtil: DownloadUtil
    private lateinit var cloudSyncMetadataStore: CloudSyncMetadataStore
    private lateinit var widgetScopeJob: Job
    private lateinit var widgetScope: CoroutineScope

    @Before
    fun setup() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 23).toByte() }, "AES"))
        testRoot = Files.createTempDirectory("srg_rt_guest").toFile()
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
        widgetScopeJob = SupervisorJob()
        widgetScope = CoroutineScope(Dispatchers.IO + widgetScopeJob)
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching { widgetScopeJob.cancelAndJoin() }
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

    private fun googleAccount(uid: String) = AuthAccount(
        uid = uid,
        email = "$uid@example.com",
        displayName = "User $uid",
        providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID),
        isAnonymous = false,
    )

    private fun createStack(
        isAuthAvailable: Boolean,
        initialAccount: AuthAccount? = null,
    ): Pair<GoogleAuthRepository, UserSessionDataManager> {
        val gateway = FakeAuthGateway(isAvailable = isAuthAvailable, account = initialAccount)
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
            clearWebViewCookies = {},
        )
        return authRepo to manager
    }

    @Test
    fun `flavor platform auth gates login vs home screen cleanly and keeps cloud and listen together isolated`() = runBlocking {
        val authRepo = GoogleAuthRepository()
        val manager = UserSessionDataManager(
            context = testContext,
            database = database,
            liveDataStore = liveDataStore,
            googleAuthRepository = authRepo,
            cloudSyncMetadataStore = cloudSyncMetadataStore,
            downloadUtil = downloadUtil,
            dbFileName = InternalDatabase.DB_NAME,
            databaseDirectoryProvider = { dbDir },
            clearWebViewCookies = {},
        )
        val cloudSyncAuth = FirebaseCloudSyncAuthProvider(manager)
        val listenTogetherAuth = FirebaseListenTogetherAuthProvider(authRepo)

        // Startup runs synchronously before UI observes sessionIdentity (no login-screen flash)
        manager.initializeOnStartup()

        // All flavors resolve to SignedOut when unauthenticated (Guest Mode retired in AUTH-2/AUTH-4)
        assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
        assertFalse(manager.hasActiveWorkspace)
        assertNull(manager.workspaceKey)
        assertNull(manager.isolatedUidValue)
        assertNull(cloudSyncAuth.currentUidValue)
        assertNull(listenTogetherAuth.currentUserId.value)
    }

    @Test
    fun `gms authenticated account retains home screen access and cloud identity`() = runBlocking {
        val (authRepo, manager) = createStack(
            isAuthAvailable = true,
            initialAccount = googleAccount("gms-uid-home"),
        )
        val cloudSyncAuth = FirebaseCloudSyncAuthProvider(manager)
        val listenTogetherAuth = FirebaseListenTogetherAuthProvider(authRepo)

        manager.initializeOnStartup()

        assertEquals(SessionIdentity.GoogleAuthenticated("gms-uid-home"), manager.sessionIdentityValue)
        assertTrue(manager.hasActiveWorkspace)
        assertEquals("gms-uid-home", manager.workspaceKey)
        assertEquals("gms-uid-home", manager.isolatedUidValue)
        assertEquals("gms-uid-home", cloudSyncAuth.currentUidValue)
        assertEquals("gms-uid-home", listenTogetherAuth.currentUserId.value)
    }

    @Test
    fun `widgets resolve and isolate track state for LocalGuest and GoogleAuthenticated using workspaceKey`() = runBlocking {
        // Guest Mode retired: unavailable auth resolves to SignedOut and must not expose tracks
        val (_, guestManager) = createStack(isAuthAvailable = false)
        guestManager.initializeOnStartup()
        assertFalse(guestManager.isLocalGuest)
        assertFalse(guestManager.hasActiveWorkspace)
        assertNull(guestManager.isolatedUidValue)

        val guestStateField = PlaylistWidgetManager::class.java.getDeclaredField("lastWidgetState")
        guestStateField.isAccessible = true

        // Signed-out widget state clears track info completely
        val (_, signedOutManager) = createStack(isAuthAvailable = true, initialAccount = null)
        signedOutManager.initializeOnStartup()
        assertFalse(signedOutManager.hasActiveWorkspace)
        val signedOutPlaylistWidget = PlaylistWidgetManager(
            context = testContext,
            database = database,
            applicationScope = widgetScope,
            userSessionDataManager = signedOutManager,
        )
        signedOutPlaylistWidget.onSessionChanged(signedOutManager.workspaceKey)
        signedOutPlaylistWidget.updateWidgets(
            title = "Should Not Leak",
            artist = "Hidden",
            artworkUri = null,
            isPlaying = true,
            isLiked = false,
        )
        val signedOutStateText = guestStateField.get(signedOutPlaylistWidget)?.toString().orEmpty()
        assertFalse(
            "Signed-out widget state must not display track metadata: $signedOutStateText",
            signedOutStateText.contains("Should Not Leak"),
        )
    }

    @Test
    fun `LocalGuest can persist local library data without Google UID and stays isolated from Google session`() = runBlocking {
        val now = LocalDateTime.of(2026, 12, 20, 11, 0)
        // Guest Mode retired: unavailable auth resolves to SignedOut without an active workspace
        val (_, guestManager) = createStack(isAuthAvailable = false)
        guestManager.initializeOnStartup()
        assertFalse(guestManager.hasActiveWorkspace)
        assertNull(guestManager.isolatedUidValue)

        // Switching to authenticated Account A isolates its library data and downloads from Account B
        val (_, accountAManager) = createStack(isAuthAvailable = true, initialAccount = googleAccount("gms-uid-a"))
        accountAManager.initializeOnStartup()
        database.insert(SongEntity(id = "acct-a-lib-1", title = "Account A Track", duration = 205, liked = true, likedDate = now, inLibrary = now))
        database.insert(PlaylistEntity(id = "acct-a-pl-1", name = "Account A Mix", bookmarkedAt = now))
        downloadUtil.claimDownloadOwnership("acct-a-lib-1")

        assertEquals("Account A Track", database.songEntity("acct-a-lib-1")?.title)
        assertEquals("Account A Mix", database.playlistEntitiesByNameAsc().single().name)
        assertTrue(downloadUtil.isDownloadOwnedByCurrentUser("acct-a-lib-1"))

        val (_, accountBManager) = createStack(isAuthAvailable = true, initialAccount = googleAccount("gms-uid-b"))
        accountBManager.initializeOnStartup()
        assertNull(database.songEntity("acct-a-lib-1"))
        assertTrue(database.playlistEntitiesByNameAsc().isEmpty())
        assertFalse(downloadUtil.isDownloadOwnedByCurrentUser("acct-a-lib-1"))
        assertTrue(downloadUtil.isDownloadOwnedByOtherProfile("acct-a-lib-1"))
    }

    @Test
    fun `PlaylistWidgetManager retains state on same LocalGuest refresh and clears stale state across all transitions`() = runBlocking {
        val stateField = PlaylistWidgetManager::class.java.getDeclaredField("lastWidgetState").apply {
            isAccessible = true
        }
        fun currentStateText(mgr: PlaylistWidgetManager): String = stateField.get(mgr)?.toString().orEmpty()

        // Guest Mode retired: unavailable auth starts SignedOut
        val (_, signedOutManager) = createStack(isAuthAvailable = false)
        signedOutManager.initializeOnStartup()
        assertEquals(SessionIdentity.SignedOut, signedOutManager.sessionIdentityValue)
        assertNull(signedOutManager.workspaceKey)

        // Authenticated Account A -> Account B -> SignedOut transitions clear stale metadata
        val (_, gmsManager) = createStack(isAuthAvailable = true, initialAccount = googleAccount("google-a"))
        gmsManager.initializeOnStartup()
        val gmsWidget = PlaylistWidgetManager(
            context = testContext,
            database = database,
            applicationScope = widgetScope,
            userSessionDataManager = gmsManager,
        )

        gmsWidget.updateWidgets(
            title = "Google A Track",
            artist = "Google A Artist",
            artworkUri = null,
            isPlaying = true,
            isLiked = false,
        )
        assertTrue(currentStateText(gmsWidget).contains("Google A Track"))

        // Same workspace refresh retains state
        gmsWidget.onSessionChanged("google-a")
        assertTrue(currentStateText(gmsWidget).contains("Google A Track"))

        // Google A -> Google B clears Google A state
        gmsManager.switchToUid("google-b", googleAccount("google-b"))
        gmsWidget.onSessionChanged("google-b")
        assertFalse(currentStateText(gmsWidget).contains("Google A Track"))

        // GoogleAuthenticated B -> SignedOut clears visible metadata
        gmsWidget.updateWidgets(
            title = "Google B Track",
            artist = "Google B Artist",
            artworkUri = null,
            isPlaying = true,
            isLiked = false,
        )
        assertTrue(currentStateText(gmsWidget).contains("Google B Track"))
        gmsManager.switchToUid(null, null)
        gmsWidget.onSessionChanged(null)
        assertFalse(currentStateText(gmsWidget).contains("Google B Track"))
    }
}
