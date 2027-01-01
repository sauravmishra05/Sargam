/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.sync.CloudSyncMetadataStore
import com.metrolist.music.sync.FirebaseCloudSyncAuthProvider
import com.metrolist.music.utils.SensitivePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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
import java.util.UUID
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LocalGuestSessionTest {

    private class FakeAuthGateway(
        override val isAvailable: Boolean,
        var account: AuthAccount? = null,
    ) : FirebaseAuthGateway {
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
            onComplete(
                AuthGatewayResult.Failure(
                    kind = AuthFailureKind.CONFIGURATION,
                    message = GoogleAuthRepository.UNAVAILABLE_MESSAGE,
                ),
            )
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

    private val json = Json { ignoreUnknownKeys = true }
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

    @Before
    fun setup() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 17).toByte() }, "AES"))
        testRoot = Files.createTempDirectory("srg_guest").toFile()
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

    private fun googleAccount(uid: String) = AuthAccount(
        uid = uid,
        email = "$uid@example.com",
        displayName = "User $uid",
        providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID),
        isAnonymous = false,
    )

    private fun createManager(
        isAuthAvailable: Boolean,
        initialAccount: AuthAccount? = null,
    ): Pair<FakeAuthGateway, UserSessionDataManager> {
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
        return gateway to manager
    }

    private fun readPersistedState(): SessionIsolationState {
        val file = File(filesDir, "user_profiles/session_state.json")
        assertTrue("session_state.json must exist", file.isFile)
        return json.decodeFromString(SessionIsolationState.serializer(), file.readText())
    }

    @Test
    fun `unavailable auth generates persistent local guest id and keeps isolatedUid null`() = runBlocking {
        val (_, manager1) = createManager(isAuthAvailable = false)
        val cloudSyncAuth = FirebaseCloudSyncAuthProvider(manager1)

        manager1.initializeOnStartup()

        // Guest Mode retired in AUTH-2/AUTH-4: unavailable auth resolves to SignedOut
        assertEquals(SessionIdentity.SignedOut, manager1.sessionIdentityValue)
        assertFalse(manager1.hasActiveWorkspace)
        assertFalse(manager1.isLocalGuest)
        assertNull(manager1.workspaceKey)
        assertNull(manager1.isolatedUidValue)
        assertNull(cloudSyncAuth.currentUidValue)

        val persisted = readPersistedState()
        assertNull(persisted.localGuestId)
        assertFalse(persisted.activeWorkspaceIsLocalGuest)
        assertNull(persisted.activeLocalUid)
        assertTrue(persisted.knownUids.isEmpty())

        // Repeated initialization stays SignedOut without creating a guest identity
        val (_, manager2) = createManager(isAuthAvailable = false)
        manager2.initializeOnStartup()
        assertEquals(SessionIdentity.SignedOut, manager2.sessionIdentityValue)
        assertNull(manager2.isolatedUidValue)
        assertNull(readPersistedState().localGuestId)
    }

    @Test
    fun `startObservingAuth and null switchToUid do not wipe active local guest session when auth unavailable`() = runBlocking {
        val (_, manager) = createManager(isAuthAvailable = false)
        manager.initializeOnStartup()

        val job = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + job)
        try {
            manager.startObservingAuth(scope)
            manager.switchToUid(null, null)
            assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
            assertFalse(manager.hasActiveWorkspace)
            assertFalse(manager.isLocalGuest)
            assertNull(manager.isolatedUidValue)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `available auth with no Google account resolves to SignedOut`() = runBlocking {
        val (_, manager) = createManager(isAuthAvailable = true, initialAccount = null)
        manager.initializeOnStartup()

        assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
        assertFalse(manager.hasActiveWorkspace)
        assertFalse(manager.isLocalGuest)
        assertNull(manager.workspaceKey)
        assertNull(manager.isolatedUidValue)

        val persisted = readPersistedState()
        assertNull(persisted.activeLocalUid)
        assertNull(persisted.localGuestId)
        assertFalse(persisted.activeWorkspaceIsLocalGuest)
    }

    @Test
    fun `available auth with Google account preserves original UID and workspace`() = runBlocking {
        val account = googleAccount("google-uid-123")
        val (_, manager) = createManager(isAuthAvailable = true, initialAccount = account)
        val cloudSyncAuth = FirebaseCloudSyncAuthProvider(manager)

        manager.initializeOnStartup()

        assertEquals(SessionIdentity.GoogleAuthenticated("google-uid-123"), manager.sessionIdentityValue)
        assertTrue(manager.hasActiveWorkspace)
        assertFalse(manager.isLocalGuest)
        assertEquals("google-uid-123", manager.workspaceKey)
        assertEquals("google-uid-123", manager.isolatedUidValue)
        assertEquals("google-uid-123", cloudSyncAuth.currentUidValue)

        val persisted = readPersistedState()
        assertEquals("google-uid-123", persisted.activeLocalUid)
        assertEquals(setOf("google-uid-123"), persisted.knownUids)
        assertFalse(persisted.activeWorkspaceIsLocalGuest)
        assertNull(persisted.localGuestId)
    }

    @Test
    fun `switching between Google profile and local guest keeps both databases and knownUids strictly separate`() = runBlocking {
        val account = googleAccount("google-uid-keep")
        val now = LocalDateTime.of(2026, 12, 15, 10, 0)

        // Start in GMS with Google account and save Google data
        val (_, gmsManager) = createManager(isAuthAvailable = true, initialAccount = account)
        gmsManager.initializeOnStartup()
        database.insert(SongEntity(id = "g-song-1", title = "Google Song", duration = 200, liked = true, likedDate = now, inLibrary = now))
        database.insert(PlaylistEntity(id = "g-pl-1", name = "Google Mix", bookmarkedAt = now))
        liveDataStore.edit { it[DarkModeKey] = "DARK" }

        // Install/launch FOSS (unavailable auth) over the same filesDir
        val (_, fossManager) = createManager(isAuthAvailable = false)
        fossManager.initializeOnStartup()

        // Guest Mode retired: unavailable auth resolves to SignedOut without exposing Google data
        assertEquals(SessionIdentity.SignedOut, fossManager.sessionIdentityValue)
        assertFalse(fossManager.isLocalGuest)
        assertNull(fossManager.isolatedUidValue)
        val stateAfterFoss = readPersistedState()
        assertNull(stateAfterFoss.activeLocalUid)
        assertEquals(setOf("google-uid-keep"), stateAfterFoss.knownUids)
        assertFalse(stateAfterFoss.activeWorkspaceIsLocalGuest)
        assertNull(database.songEntity("g-song-1"))

        // Switch back to GMS with Google account -> Google data restored intact
        val (_, gmsReturnManager) = createManager(isAuthAvailable = true, initialAccount = account)
        gmsReturnManager.initializeOnStartup()

        assertEquals(SessionIdentity.GoogleAuthenticated("google-uid-keep"), gmsReturnManager.sessionIdentityValue)
        assertEquals("google-uid-keep", gmsReturnManager.isolatedUidValue)
        assertEquals("Google Song", database.songEntity("g-song-1")?.title)
        assertEquals(setOf("google-uid-keep"), readPersistedState().knownUids)

        // Switch back to FOSS -> SignedOut again with Google profile archive intact
        val (_, fossReturnManager) = createManager(isAuthAvailable = false)
        fossReturnManager.initializeOnStartup()

        assertEquals(SessionIdentity.SignedOut, fossReturnManager.sessionIdentityValue)
        assertNull(database.songEntity("g-song-1"))
        assertTrue(File(fossReturnManager.profileDir("google-uid-keep"), InternalDatabase.DB_NAME).isFile)
    }

    @Test
    fun `existing unowned data is preserved without deletion or Google UID assignment in unavailable auth mode`() = runBlocking {
        val now = LocalDateTime.of(2026, 12, 1, 8, 0)
        database.insert(SongEntity(id = "unowned-song", title = "Existing Local Track", duration = 210, liked = true, likedDate = now, inLibrary = now))
        database.insert(PlaylistEntity(id = "unowned-pl", name = "Existing Playlist", bookmarkedAt = now))
        liveDataStore.edit { it[DarkModeKey] = "DARK" }

        val (_, manager) = createManager(isAuthAvailable = false)
        manager.initializeOnStartup()

        // Guest Mode retired: unowned data is preserved via non-destructive staging while SignedOut
        assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
        assertFalse(manager.isLocalGuest)
        assertNull(manager.isolatedUidValue)
        assertTrue(File(filesDir, "user_profiles/_legacy_unowned/${InternalDatabase.DB_NAME}").isFile)

        val persisted = readPersistedState()
        assertNull(persisted.activeLocalUid)
        assertTrue(persisted.knownUids.isEmpty())
        assertTrue(persisted.legacyDataStaged)
        assertFalse(persisted.activeWorkspaceIsLocalGuest)
    }

    @Test
    fun `download ownership isolates guest downloads from Google profiles and ignores legacy staging`() = runBlocking {
        val googleDir = File(filesDir, "user_profiles/google-uid-dl").apply { mkdirs() }
        File(googleDir, "owned_downloads.json").writeText("""{"songIds":["google-only-dl"]}""")
        val guestArchiveDir = File(filesDir, "user_profiles/_local_guest").apply { mkdirs() }
        File(guestArchiveDir, "owned_downloads.json").writeText("""{"songIds":["guest-only-dl"]}""")
        val legacyDir = File(filesDir, "user_profiles/_legacy_unowned").apply { mkdirs() }
        File(legacyDir, "owned_downloads.json").writeText("""{"songIds":["legacy-staged-dl"]}""")

        // Signed-out unavailable auth does not create a guest workspace or claim ownership
        val (_, guestManager) = createManager(isAuthAvailable = false)
        guestManager.initializeOnStartup()
        assertEquals(SessionIdentity.SignedOut, guestManager.sessionIdentityValue)
        assertFalse(guestManager.hasActiveWorkspace)

        // Google profile sees archived guest downloads as other-profile owned and ignores legacy staging
        val (_, gmsManager) = createManager(isAuthAvailable = true, initialAccount = googleAccount("google-uid-dl"))
        gmsManager.initializeOnStartup()

        assertTrue(downloadUtil.isDownloadOwnedByOtherProfile("guest-only-dl"))
        assertFalse(downloadUtil.isDownloadOwnedByOtherProfile("legacy-staged-dl"))
        assertFalse(downloadUtil.isDownloadOwnedByOtherProfile("google-only-dl"))
    }

    @Test
    fun `platform factory resolves to LocalGuest in FOSS and Izzy when auth unavailable and SignedOut in GMS`() = runBlocking {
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

        manager.initializeOnStartup()

        // All flavors resolve to SignedOut when no user is authenticated (Guest Mode retired)
        assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
        assertFalse(manager.hasActiveWorkspace)
        assertFalse(manager.isLocalGuest)
        assertNull(manager.isolatedUidValue)
    }
}
