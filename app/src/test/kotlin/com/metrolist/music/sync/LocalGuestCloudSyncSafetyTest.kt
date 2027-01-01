/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.auth.GoogleAuthRepository
import com.metrolist.music.auth.SessionIdentity
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.utils.SensitivePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LocalGuestCloudSyncSafetyTest {

    private class FakeAuthProvider(
        initialUid: String? = null,
    ) : CloudSyncAuthProvider {
        val state = MutableStateFlow(initialUid)
        override val currentUid: Flow<String?> = state
        override val currentUidValue: String?
            get() = state.value
    }

    private class RecordingScheduler : CloudSyncScheduler {
        val periodicScheduled = AtomicInteger(0)
        val retryScheduled = AtomicInteger(0)
        val cancelled = AtomicInteger(0)

        override fun schedulePeriodicSync() {
            periodicScheduled.incrementAndGet()
        }

        override fun scheduleRetrySync() {
            retryScheduled.incrementAndGet()
        }

        override fun cancelAll() {
            cancelled.incrementAndGet()
        }
    }

    private class RecordingRemoteDataSource(
        private val onFetch: (String) -> Unit = {},
    ) : CloudSyncRemoteDataSource {
        val fetchCalls = mutableListOf<String>()
        val mutationCalls = mutableListOf<String>()
        val observeCalls = mutableListOf<String>()

        override suspend fun fetchUserSnapshot(uid: String): RemoteUserSnapshot {
            fetchCalls += uid
            onFetch(uid)
            return RemoteUserSnapshot()
        }

        override suspend fun applyMutations(
            uid: String,
            likedSongs: List<RemoteLikedSong>,
            playlists: List<RemotePlaylist>,
            preferences: List<RemotePreferenceEntry>,
            listenHistory: List<RemoteListenHistoryEvent>,
            playCounts: List<RemotePlayCount>,
            downloadsMetadata: List<RemoteDownloadMetadata>,
        ) {
            mutationCalls += uid
        }

        override fun observeUserChanges(
            uid: String,
            onRemoteChanged: () -> Unit,
            onError: (CloudSyncException) -> Unit,
        ): CloudSyncListenerHandle {
            observeCalls += uid
            return object : CloudSyncListenerHandle {
                override fun remove() = Unit
            }
        }
    }

    private lateinit var testRoot: File
    private lateinit var dataStoreJob: Job
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var database: MusicDatabase
    private lateinit var metadataStore: CloudSyncMetadataStore

    @Before
    fun setup() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        SensitivePreferences.setTestKey(SecretKeySpec(ByteArray(32) { (it + 31).toByte() }, "AES"))
        testRoot = Files.createTempDirectory("srg_cs_safety").toFile()
        dataStoreJob = SupervisorJob()
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + dataStoreJob),
            produceFile = { File(testRoot, "prefs.preferences_pb") },
        )
        val internalDb = Room.inMemoryDatabaseBuilder(baseContext, InternalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database = MusicDatabase(delegate = internalDb)
        metadataStore = CloudSyncMetadataStore(
            object : ContextWrapper(baseContext) {
                override fun getFilesDir(): File = testRoot
            },
        )
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching { database.close() }
            runCatching { dataStoreJob.cancelAndJoin() }
            SensitivePreferences.setTestKey(null)
            testRoot.deleteRecursively()
        }
    }

    @Test
    fun `resolveAuthorizedCloudSyncUid strictly allows only valid GoogleAuthenticated UIDs`() {
        assertNull(resolveAuthorizedCloudSyncUid(SessionIdentity.SignedOut))
        assertNull(resolveAuthorizedCloudSyncUid(SessionIdentity.LocalGuest("guest-123")))
        assertNull(resolveAuthorizedCloudSyncUid(SessionIdentity.GoogleAuthenticated("")))
        assertNull(resolveAuthorizedCloudSyncUid(SessionIdentity.GoogleAuthenticated("   ")))
        assertNull(resolveAuthorizedCloudSyncUid(SessionIdentity.GoogleAuthenticated("local_guest:spoof")))
        assertEquals(
            "real-google-uid",
            resolveAuthorizedCloudSyncUid(SessionIdentity.GoogleAuthenticated("real-google-uid")),
        )
    }

    @Test
    fun `manual and background sync reject null and local_guest keys, cancel scheduler, and preserve local data`() = runBlocking {
        val now = LocalDateTime.of(2026, 12, 22, 10, 0)
        database.insert(SongEntity(id = "guest-s1", title = "Guest Track", duration = 180, liked = true, likedDate = now, inLibrary = now))
        database.insert(PlaylistEntity(id = "guest-p1", name = "Guest Playlist", bookmarkedAt = now))
        dataStore.edit { it[DarkModeKey] = "DARK" }

        val authProvider = FakeAuthProvider(initialUid = null)
        val scheduler = RecordingScheduler()
        val remote = RecordingRemoteDataSource()
        val manager = CloudSyncManager(
            database = database,
            dataStore = dataStore,
            authProvider = authProvider,
            remoteDataSource = remote,
            metadataStore = metadataStore,
            scheduler = scheduler,
        )

        // SignedOut / LocalGuest (isolatedUid = null)
        val manualResult = manager.syncNow(SyncTrigger.MANUAL)
        assertFalse(manualResult.success)
        assertEquals(CloudSyncFailureType.NOT_SIGNED_IN, manualResult.failureType)
        assertEquals(CloudSyncStatus.NotConnected, manager.syncStatus.value)
        assertEquals(1, scheduler.cancelled.get())
        assertTrue(remote.fetchCalls.isEmpty())
        assertTrue(remote.mutationCalls.isEmpty())

        // Even if a provider were miswired to pass a local_guest:* key, CloudSyncManager rejects it
        authProvider.state.value = "local_guest:abc-123"
        val spoofedResult = manager.syncNow(SyncTrigger.SCHEDULED_BACKGROUND)
        assertFalse(spoofedResult.success)
        assertEquals(CloudSyncFailureType.NOT_SIGNED_IN, spoofedResult.failureType)
        assertEquals(2, scheduler.cancelled.get())
        assertTrue(remote.fetchCalls.isEmpty())
        assertTrue(remote.mutationCalls.isEmpty())

        // Local guest data remains completely intact
        assertEquals("Guest Track", database.songEntity("guest-s1")?.title)
        assertEquals("Guest Playlist", database.playlistEntitiesByNameAsc().single().name)
        assertEquals("DARK", dataStore.data.first()[DarkModeKey])
    }

    @Test
    fun `CloudSyncManager start does not observe or schedule for null or local_guest UIDs`() = runBlocking {
        val authProvider = FakeAuthProvider(initialUid = "local_guest:ignored")
        val scheduler = RecordingScheduler()
        val remote = RecordingRemoteDataSource()
        val manager = CloudSyncManager(
            database = database,
            dataStore = dataStore,
            authProvider = authProvider,
            remoteDataSource = remote,
            metadataStore = metadataStore,
            scheduler = scheduler,
        )

        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + scopeJob)
        try {
            manager.start(scope)
            delay(150)
            assertEquals(0, scheduler.periodicScheduled.get())
            assertEquals(0, scheduler.retryScheduled.get())
            assertTrue(remote.observeCalls.isEmpty())
            assertTrue(remote.fetchCalls.isEmpty())
            assertEquals(CloudSyncStatus.NotConnected, manager.syncStatus.value)
        } finally {
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun `account switch during sync aborts cleanly without uploading stale mutations`() = runBlocking {
        val now = LocalDateTime.of(2026, 12, 22, 11, 0)
        database.insert(SongEntity(id = "uA-s1", title = "User A Track", duration = 200, liked = true, likedDate = now, inLibrary = now))

        val authProvider = FakeAuthProvider(initialUid = "google-user-a")
        val scheduler = RecordingScheduler()
        val remote = RecordingRemoteDataSource(
            onFetch = {
                // Simulate switching account mid-flight right after remote fetch returns
                authProvider.state.value = "google-user-b"
            },
        )
        val manager = CloudSyncManager(
            database = database,
            dataStore = dataStore,
            authProvider = authProvider,
            remoteDataSource = remote,
            metadataStore = metadataStore,
            scheduler = scheduler,
        )

        val result = manager.syncNow(SyncTrigger.MANUAL)
        assertFalse(result.success)
        assertEquals(CloudSyncFailureType.AUTH_EXPIRED, result.failureType)
        assertEquals(listOf("google-user-a"), remote.fetchCalls)
        assertTrue("Stale mutations must never be uploaded after account switch", remote.mutationCalls.isEmpty())
        assertEquals(CloudSyncStatus.NotConnected, manager.syncStatus.value)
    }

    @Test
    fun `GoogleAuthenticated session continues using normal sync path with real UID`() = runBlocking {
        val authProvider = FakeAuthProvider(initialUid = "real-google-user")
        val scheduler = RecordingScheduler()
        val remote = RecordingRemoteDataSource()
        val manager = CloudSyncManager(
            database = database,
            dataStore = dataStore,
            authProvider = authProvider,
            remoteDataSource = remote,
            metadataStore = metadataStore,
            scheduler = scheduler,
        )

        val result = manager.syncNow(SyncTrigger.MANUAL)
        assertTrue(result.success)
        assertEquals(listOf("real-google-user"), remote.fetchCalls)
        assertTrue(manager.syncStatus.value is CloudSyncStatus.Synced)
    }

    @Test
    fun `GoogleAuthRepository availability matches flavor build capability`() {
        val repo = GoogleAuthRepository()
        // FOSS and Izzy bind UnavailableFirebaseAuthGateway (isAvailable=false); GMS binds DefaultFirebaseAuthGateway (true)
        val isUnavailableFlavor = !repo.isAvailable
        if (isUnavailableFlavor) {
            assertFalse(repo.isLoggedIn)
            assertNull(repo.userId)
            assertFalse(repo.beginGoogleSignIn())
        } else {
            assertTrue(repo.isAvailable)
        }
    }
}
