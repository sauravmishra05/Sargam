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
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.playback.DownloadUtil
import com.metrolist.music.playback.MusicService
import com.metrolist.music.sync.CloudSyncMetadataStore
import com.metrolist.music.sync.FirebaseCloudSyncAuthProvider
import com.metrolist.music.utils.SensitivePreferences
import com.metrolist.music.utils.getSensitive
import com.metrolist.music.utils.setSensitive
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class Auth2GuestRetirementAndMigrationTest {
    private class UnavailableGoogleGateway : FirebaseAuthGateway {
        override val isAvailable: Boolean = false
        override fun currentAccount(): AuthAccount? = null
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
        override fun signOut() = Unit
    }

    private class FakeSargamGateway(
        var account: AuthAccount? = null,
    ) : SargamAuthGateway {
        var listener: ((AuthAccount?) -> Unit)? = null
        val signOutCalls = AtomicInteger(0)

        override val capabilities: AuthCapabilities =
            AuthCapabilities(
                supportsEmailPassword = true,
                supportsGoogleSignIn = false,
                supportsAccountLinking = false,
            )

        override fun currentAccount(): AuthAccount? = account

        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) {
            listener = onChanged
        }

        override suspend fun signUpWithEmail(
            email: String,
            password: String,
        ): AuthGatewayResult =
            account?.let { AuthGatewayResult.Success(it) }
                ?: AuthGatewayResult.Failure(AuthFailureKind.GENERAL, "missing")

        override suspend fun signInWithEmail(
            email: String,
            password: String,
        ): AuthGatewayResult =
            account?.let { AuthGatewayResult.Success(it) }
                ?: AuthGatewayResult.Failure(AuthFailureKind.INVALID_CREDENTIALS, "invalid")

        override suspend fun sendPasswordResetEmail(email: String): PasswordResetResult =
            PasswordResetResult.Sent

        override suspend fun signInWithGoogle(idToken: String): AuthGatewayResult =
            AuthGatewayResult.Failure(AuthFailureKind.CONFIGURATION, "disabled")

        override suspend fun linkGoogleCredential(idToken: String): AuthGatewayResult =
            AuthGatewayResult.Failure(AuthFailureKind.CONFIGURATION, "disabled")

        override suspend fun signOut() {
            signOutCalls.incrementAndGet()
            account = null
            listener?.invoke(null)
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

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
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
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 67).toByte() }, "AES"))
        testRoot = Files.createTempDirectory("srg_auth2").toFile()
        filesDir = File(testRoot, "f").apply { mkdirs() }
        dbDir = File(testRoot, "d").apply { mkdirs() }
        testContext = IsolatedTestContext(baseContext, filesDir, dbDir)
        database =
            MusicDatabase(
                delegate = buildInternalDb(),
                reopenFactory = ::buildInternalDb,
            )
        dataStoreJob = SupervisorJob()
        liveDataStore =
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(Dispatchers.IO + dataStoreJob),
                produceFile = { File(filesDir, "live_prefs.preferences_pb") },
            )
        databaseProvider = StandaloneDatabaseProvider(baseContext)
        downloadCache = SimpleCache(File(testRoot, "dl_cache"), NoOpCacheEvictor(), databaseProvider)
        playerCache = SimpleCache(File(testRoot, "pl_cache"), NoOpCacheEvictor(), databaseProvider)
        downloadUtil = DownloadUtil(testContext, database, databaseProvider, downloadCache, playerCache)
        cloudSyncMetadataStore = CloudSyncMetadataStore(testContext)
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching { database.close() }
            runCatching { downloadCache.release() }
            runCatching { playerCache.release() }
            runCatching { Shadows.shadowOf(Looper.getMainLooper()).idle() }
            runCatching { dataStoreJob.cancelAndJoin() }
            SensitivePreferences.setTestKey(null)
            testRoot.deleteRecursively()
        }
    }

    private fun buildInternalDb(): InternalDatabase =
        Room.databaseBuilder(testContext, InternalDatabase::class.java, InternalDatabase.DB_NAME)
            .allowMainThreadQueries()
            .build()

    private fun passwordAccount(
        uid: String,
        email: String = "$uid@example.com",
        isAnonymous: Boolean = false,
    ) = AuthAccount(
        uid = uid,
        email = email,
        providerIds = if (isAnonymous) emptySet() else setOf(PASSWORD_AUTH_PROVIDER_ID),
        isAnonymous = isAnonymous,
    )

    private fun createManager(
        initialAccount: AuthAccount? = null,
        legacyPrefsMerger: suspend (DataStore<Preferences>, File) -> Unit =
            UserPreferenceIsolation::mergeNonSensitiveLegacyPreferences,
    ): Triple<FakeSargamGateway, SargamAuthRepository, UserSessionDataManager> {
        val googleRepo = GoogleAuthRepository(UnavailableGoogleGateway())
        val sargamGateway = FakeSargamGateway(account = initialAccount)
        val sargamRepo = SargamAuthRepository(sargamGateway)
        val manager =
            UserSessionDataManager(
                context = testContext,
                database = database,
                liveDataStore = liveDataStore,
                googleAuthRepository = googleRepo,
                cloudSyncMetadataStore = cloudSyncMetadataStore,
                downloadUtil = downloadUtil,
                dbFileName = InternalDatabase.DB_NAME,
                databaseDirectoryProvider = { dbDir },
                clearWebViewCookies = {},
                legacyPreferencesMerger = legacyPrefsMerger,
                sargamAuthRepository = sargamRepo,
            )
        return Triple(sargamGateway, sargamRepo, manager)
    }

    private fun readPersistedState(): SessionIsolationState {
        val file = File(filesDir, "user_profiles/session_state.json")
        assertTrue("session_state.json must exist", file.isFile)
        return json.decodeFromString(SessionIsolationState.serializer(), file.readText())
    }

    private fun writePersistedState(state: SessionIsolationState) {
        val file = File(filesDir, "user_profiles/session_state.json")
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(SessionIsolationState.serializer(), state))
    }

    private suspend fun seedActiveLocalGuestWorkspace() {
        val now = LocalDateTime.of(2026, 12, 20, 12, 0)
        database.insert(
            SongEntity(
                id = "guest-song-1",
                title = "Guest Favorite",
                duration = 210,
                liked = true,
                likedDate = now,
                inLibrary = now,
            ),
        )
        database.insert(PlaylistEntity(id = "guest-pl-1", name = "Guest Mix", bookmarkedAt = now))
        liveDataStore.edit { it[DarkModeKey] = "ON" }
        File(filesDir, MusicService.PERSISTENT_QUEUE_FILE).writeText("guest-queue-bytes")
        writePersistedState(
            SessionIsolationState(
                activeLocalUid = null,
                knownUids = emptySet(),
                legacyDataStaged = false,
                localGuestId = "guest-uuid-existing",
                activeWorkspaceIsLocalGuest = true,
            ),
        )
    }

    @Test
    fun `no automatic guest activation or anonymous fallback when unauthenticated`() =
        runBlocking {
            val (_, _, manager) = createManager(initialAccount = null)
            manager.initializeOnStartup()

            assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
            assertFalse(manager.isLocalGuest)
            assertFalse(manager.hasActiveWorkspace)
            assertNull(manager.isolatedUidValue)
            assertNull(manager.workspaceKey)
            assertFalse(readPersistedState().activeWorkspaceIsLocalGuest)

            // Reject anonymous, blank, and guest-prefixed UIDs
            manager.switchToUid("uid-anon", passwordAccount(uid = "uid-anon", isAnonymous = true))
            assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
            assertNull(manager.isolatedUidValue)

            manager.switchToUid("   ", null)
            assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
            assertNull(manager.isolatedUidValue)

            manager.switchToUid("local_guest:spoof-id", null)
            assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
            assertNull(manager.isolatedUidValue)
        }

    @Test
    fun `retiring active LocalGuest archives data non-destructively and stages prompt without auto-import`() =
        runBlocking {
            seedActiveLocalGuestWorkspace()

            val (_, _, manager) = createManager(initialAccount = null)
            manager.initializeOnStartup()

            // Signed out after guest retirement — no guest active, live DB emptied
            assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
            assertFalse(manager.isLocalGuest)
            assertNull(manager.isolatedUidValue)
            assertNull(database.songEntity("guest-song-1"))
            assertNull(liveDataStore.data.first()[DarkModeKey])
            assertFalse(File(filesDir, MusicService.PERSISTENT_QUEUE_FILE).isFile)

            // Both _local_guest archive and _legacy_unowned staging copy exist intact
            val guestDir = File(filesDir, "user_profiles/_local_guest")
            val legacyDir = File(filesDir, "user_profiles/_legacy_unowned")
            assertTrue(File(guestDir, InternalDatabase.DB_NAME).isFile)
            assertTrue(File(guestDir, "user_prefs.preferences_pb").isFile)
            assertTrue(File(guestDir, MusicService.PERSISTENT_QUEUE_FILE).isFile)
            assertTrue(File(legacyDir, InternalDatabase.DB_NAME).isFile)
            assertTrue(File(legacyDir, "user_prefs.preferences_pb").isFile)
            assertTrue(readPersistedState().legacyDataStaged)
            assertFalse(readPersistedState().activeWorkspaceIsLocalGuest)

            // Sign in as new authenticated user — prompt appears, data is NOT auto-imported
            manager.switchToUid("uid-user-a", passwordAccount("uid-user-a"))
            assertEquals(SessionIdentity.GoogleAuthenticated("uid-user-a"), manager.sessionIdentityValue)
            val prompt = manager.pendingLegacyImportPrompt.value
            assertNotNull(prompt)
            assertEquals(1, prompt!!.likedSongsCount)
            assertEquals(1, prompt.playlistCount)
            assertTrue(prompt.hasPreferencesOrQueue)
            assertNull("Must NOT auto-import guest data", database.songEntity("guest-song-1"))
        }

    @Test
    fun `declining migration preserves both _legacy_unowned and _local_guest archives`() =
        runBlocking {
            seedActiveLocalGuestWorkspace()
            val (_, _, manager) = createManager(initialAccount = null)
            manager.initializeOnStartup()
            manager.switchToUid("uid-user-a", passwordAccount("uid-user-a"))

            manager.declineLegacyDataForCurrentUser()

            assertNull(manager.pendingLegacyImportPrompt.value)
            assertNull(database.songEntity("guest-song-1"))
            assertTrue(File(filesDir, "user_profiles/_legacy_unowned/${InternalDatabase.DB_NAME}").isFile)
            assertTrue(File(filesDir, "user_profiles/_local_guest/${InternalDatabase.DB_NAME}").isFile)
            assertTrue("uid-user-a" in readPersistedState().legacyHandledByUids)
            assertNull(readPersistedState().legacyImportedByUid)

            // Re-initializing for same user does not re-prompt
            val (_, _, restarted) = createManager(initialAccount = passwordAccount("uid-user-a"))
            restarted.initializeOnStartup()
            assertNull(restarted.pendingLegacyImportPrompt.value)
            assertTrue(File(filesDir, "user_profiles/_local_guest/${InternalDatabase.DB_NAME}").isFile)
        }

    @Test
    fun `explicit import merges data, prevents duplicate import, and preserves _local_guest archive`() =
        runBlocking {
            seedActiveLocalGuestWorkspace()
            val (_, _, manager) = createManager(initialAccount = null)
            manager.initializeOnStartup()
            manager.switchToUid("uid-importer", passwordAccount("uid-importer"))

            val importResult = manager.importLegacyDataForCurrentUser()
            assertTrue(importResult.isSuccess)
            assertEquals("Guest Favorite", database.songEntity("guest-song-1")?.title)
            assertEquals("Guest Mix", database.playlistEntitiesByNameAsc().single().name)
            assertEquals("ON", liveDataStore.data.first()[DarkModeKey])
            assertTrue(File(filesDir, MusicService.PERSISTENT_QUEUE_FILE).isFile)
            assertNull(manager.pendingLegacyImportPrompt.value)

            val stateAfter = readPersistedState()
            assertFalse(stateAfter.legacyDataStaged)
            assertEquals("uid-importer", stateAfter.legacyImportedByUid)
            assertFalse(
                "Staging copy should be removed after persisted completion",
                File(filesDir, "user_profiles/_legacy_unowned").exists(),
            )
            assertTrue(
                "Original _local_guest archive must NEVER be deleted",
                File(filesDir, "user_profiles/_local_guest/${InternalDatabase.DB_NAME}").isFile,
            )

            // Duplicate import by same UID is a safe idempotent no-op
            val secondImport = manager.importLegacyDataForCurrentUser()
            assertTrue(secondImport.isSuccess)
            assertEquals(1, database.playlistEntitiesByNameAsc().size)

            // Restart must NOT re-stage _local_guest after import completed
            val (_, _, restarted) = createManager(initialAccount = passwordAccount("uid-importer"))
            restarted.initializeOnStartup()
            assertNull(restarted.pendingLegacyImportPrompt.value)
            assertFalse(File(filesDir, "user_profiles/_legacy_unowned").exists())

            // Different account cannot import already-imported legacy data
            restarted.switchToUid("uid-other", passwordAccount("uid-other"))
            val crossAccountImport = restarted.importLegacyDataForCurrentUser()
            assertTrue(crossAccountImport.isFailure)
            assertNull(database.songEntity("guest-song-1"))
        }

    @Test
    fun `migration failure preserves archives and resumes safely from journaled progress`() =
        runBlocking {
            seedActiveLocalGuestWorkspace()
            val shouldFailPrefs = AtomicBoolean(true)
            val (_, _, manager) =
                createManager(
                    initialAccount = null,
                    legacyPrefsMerger = { store, file ->
                        if (shouldFailPrefs.get()) {
                            error("Simulated preference merge failure")
                        }
                        UserPreferenceIsolation.mergeNonSensitiveLegacyPreferences(store, file)
                    },
                )
            manager.initializeOnStartup()
            manager.switchToUid("uid-retry", passwordAccount("uid-retry"))

            val failed = manager.importLegacyDataForCurrentUser()
            assertTrue(failed.isFailure)
            assertTrue(
                "Staging directory must remain intact on failure",
                File(filesDir, "user_profiles/_legacy_unowned/${InternalDatabase.DB_NAME}").isFile,
            )
            assertTrue(
                "Original _local_guest archive must remain intact on failure",
                File(filesDir, "user_profiles/_local_guest/${InternalDatabase.DB_NAME}").isFile,
            )
            assertNull(readPersistedState().legacyImportedByUid)

            // Retry after fixing failure resumes cleanly without duplicating playlists
            shouldFailPrefs.set(false)
            val retry = manager.importLegacyDataForCurrentUser()
            assertTrue(retry.isSuccess)
            assertEquals(1, database.playlistEntitiesByNameAsc().size)
            assertEquals("ON", liveDataStore.data.first()[DarkModeKey])
            assertEquals("uid-retry", readPersistedState().legacyImportedByUid)
            assertTrue(File(filesDir, "user_profiles/_local_guest/${InternalDatabase.DB_NAME}").isFile)
        }

    @Test
    fun `account A and B stay isolated and logout preserves local data and YouTube credentials`() =
        runBlocking {
            val (gateway, _, manager) = createManager(initialAccount = passwordAccount("uid-a"))
            val cloudSyncAuth = FirebaseCloudSyncAuthProvider(manager)
            manager.initializeOnStartup()

            assertEquals("uid-a", manager.isolatedUidValue)
            assertEquals("uid-a", cloudSyncAuth.currentUidValue)

            val now = LocalDateTime.of(2026, 12, 21, 9, 0)
            database.insert(SongEntity(id = "song-a", title = "Account A Track", liked = true, likedDate = now))
            liveDataStore.edit {
                it[DarkModeKey] = "DARK"
                it.setSensitive(InnerTubeCookieKey, "SAPISID=ytm-cookie-a")
            }
            File(filesDir, MusicService.PERSISTENT_QUEUE_FILE).writeText("queue-a")

            // Switch to Account B — zero leakage from A
            gateway.account = passwordAccount("uid-b")
            manager.switchToUid("uid-b", passwordAccount("uid-b"))
            assertEquals("uid-b", manager.isolatedUidValue)
            assertNull(database.songEntity("song-a"))
            assertNull(liveDataStore.data.first().getSensitive(InnerTubeCookieKey))
            assertFalse(File(filesDir, MusicService.PERSISTENT_QUEUE_FILE).isFile)

            database.insert(SongEntity(id = "song-b", title = "Account B Track", liked = true, likedDate = now))

            // Switch back to Account A — A's data & YouTube Music cookie are fully restored
            gateway.account = passwordAccount("uid-a")
            manager.switchToUid("uid-a", passwordAccount("uid-a"))
            assertEquals("Account A Track", database.songEntity("song-a")?.title)
            assertNull(database.songEntity("song-b"))
            assertEquals("SAPISID=ytm-cookie-a", liveDataStore.data.first().getSensitive(InnerTubeCookieKey))
            assertEquals("queue-a", File(filesDir, MusicService.PERSISTENT_QUEUE_FILE).readText())

            // Logout via signOutSargamAuth() clears Sargam auth & moves to SignedOut,
            // preserving User A's archived DB, prefs, queue, and YouTube Music credentials.
            manager.signOutSargamAuth()
            assertEquals(1, gateway.signOutCalls.get())
            assertEquals(SessionIdentity.SignedOut, manager.sessionIdentityValue)
            assertNull(manager.isolatedUidValue)
            assertNull(cloudSyncAuth.currentUidValue)
            assertNull(database.songEntity("song-a"))
            assertTrue(File(filesDir, "user_profiles/uid-a/${InternalDatabase.DB_NAME}").isFile)
            assertTrue(File(filesDir, "user_profiles/uid-a/user_prefs.preferences_pb").isFile)
            assertTrue(File(filesDir, "user_profiles/uid-a/${MusicService.PERSISTENT_QUEUE_FILE}").isFile)

            // Re-authenticating as User A restores everything intact including YouTube cookie
            gateway.account = passwordAccount("uid-a")
            manager.switchToUid("uid-a", passwordAccount("uid-a"))
            assertEquals("Account A Track", database.songEntity("song-a")?.title)
            assertEquals("SAPISID=ytm-cookie-a", liveDataStore.data.first().getSensitive(InnerTubeCookieKey))
            assertEquals("queue-a", File(filesDir, MusicService.PERSISTENT_QUEUE_FILE).readText())
        }
}
