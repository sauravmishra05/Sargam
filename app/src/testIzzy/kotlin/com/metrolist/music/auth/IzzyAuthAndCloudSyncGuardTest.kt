/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.sync.CloudSyncAuthProvider
import com.metrolist.music.sync.CloudSyncFailureType
import com.metrolist.music.sync.CloudSyncManager
import com.metrolist.music.sync.CloudSyncMetadataStore
import com.metrolist.music.sync.CloudSyncScheduler
import com.metrolist.music.sync.SyncTrigger
import com.metrolist.music.sync.UnavailableCloudSyncRemoteDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class IzzyAuthAndCloudSyncGuardTest {
    @Test
    fun `izzy factory returns REST gateway with google and linking disabled`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dir = File(context.cacheDir, "izzy_auth_cap_${System.nanoTime()}").apply { mkdirs() }
            val dsJob = SupervisorJob()
            val ds: DataStore<Preferences> =
                PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(Dispatchers.IO + dsJob),
                    produceFile = { File(dir, "auth.preferences_pb") },
                )
            try {
                val gateway = PlatformAuthGatewayFactory.createSargamGateway(FirebaseAuthTokenStore(ds))
                assertTrue(gateway is FirebaseRestAuthGateway)
                assertTrue(gateway.capabilities.supportsEmailPassword)
                assertFalse(gateway.capabilities.supportsGoogleSignIn)
                assertFalse(gateway.capabilities.supportsAccountLinking)
                assertFalse(PlatformAuthGatewayFactory.create().isAvailable)
            } finally {
                dsJob.cancelAndJoin()
                dir.deleteRecursively()
            }
        }

    @Test
    fun `izzy unavailable remote data source prevents CloudSyncManager from scheduling or executing sync`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dir = File(context.cacheDir, "izzy_guard_${System.nanoTime()}").apply { mkdirs() }
            val internalDb =
                Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            val database = MusicDatabase(delegate = internalDb)
            val dsJob = SupervisorJob()
            val scope = CoroutineScope(Dispatchers.IO + dsJob)
            val ds: DataStore<Preferences> =
                PreferenceDataStoreFactory.create(
                    scope = scope,
                    produceFile = { File(dir, "prefs.preferences_pb") },
                )
            try {
                val remote = UnavailableCloudSyncRemoteDataSource()
                assertFalse(remote.isAvailable)

                val periodicScheduled = AtomicInteger(0)
                val retryScheduled = AtomicInteger(0)
                val cancelled = AtomicInteger(0)
                val uidFlow = MutableStateFlow<String?>("uid-1")
                val manager =
                    CloudSyncManager(
                        database = database,
                        authProvider =
                            object : CloudSyncAuthProvider {
                                override val currentUid: Flow<String?> = uidFlow
                                override val currentUidValue: String?
                                    get() = uidFlow.value
                            },
                        remoteDataSource = remote,
                        metadataStore =
                            CloudSyncMetadataStore(
                                object : ContextWrapper(context) {
                                    override fun getFilesDir(): File = dir
                                },
                            ),
                        scheduler =
                            object : CloudSyncScheduler {
                                override fun schedulePeriodicSync() {
                                    periodicScheduled.incrementAndGet()
                                }

                                override fun scheduleRetrySync() {
                                    retryScheduled.incrementAndGet()
                                }

                                override fun cancelAll() {
                                    cancelled.incrementAndGet()
                                }
                            },
                        dataStore = ds,
                    )

                manager.start(scope)
                manager.notifyLocalChange()
                val result = manager.syncNow(SyncTrigger.MANUAL)

                assertFalse(result.success)
                assertEquals(CloudSyncFailureType.UNKNOWN, result.failureType)
                assertEquals(0, periodicScheduled.get())
                assertEquals(0, retryScheduled.get())
                assertTrue(cancelled.get() >= 1)
            } finally {
                internalDb.close()
                dsJob.cancelAndJoin()
                dir.deleteRecursively()
            }
        }
}
