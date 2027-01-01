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
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.listentogether.BackendFailure
import com.metrolist.music.listentogether.PlatformListenTogetherBackendFactory
import com.metrolist.music.listentogether.RtdbBufferSignal
import com.metrolist.music.listentogether.RtdbBufferingEntry
import com.metrolist.music.listentogether.RtdbConnectionObserver
import com.metrolist.music.listentogether.RtdbJoinRequest
import com.metrolist.music.listentogether.RtdbKickedEntry
import com.metrolist.music.listentogether.RtdbPendingJoinObserver
import com.metrolist.music.listentogether.RtdbPlaybackState
import com.metrolist.music.listentogether.RtdbRoomMeta
import com.metrolist.music.listentogether.RtdbRoomObserver
import com.metrolist.music.listentogether.RtdbRoomSnapshot
import com.metrolist.music.listentogether.RtdbRoomUser
import com.metrolist.music.listentogether.RtdbSuggestion
import com.metrolist.music.listentogether.TrackInfo
import com.metrolist.music.listentogether.UnavailableListenTogetherDatabaseUrlProvider
import com.metrolist.music.listentogether.UnavailableListenTogetherRealtimeBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class IzzyUnavailableServicesTest {
    @Test
    fun `listen together database url provider returns null and factory creates unavailable backend`() =
        runBlocking {
            val urlProvider = UnavailableListenTogetherDatabaseUrlProvider()
            assertNull(urlProvider.getFirebaseOptionsDatabaseUrl())

            val backend = PlatformListenTogetherBackendFactory.create()
            assertTrue(backend is UnavailableListenTogetherRealtimeBackend)

            var connectedValue: Boolean? = null
            var connectFailure: BackendFailure? = null
            backend.connect(
                databaseUrl = "https://example.invalid",
                observer =
                    object : RtdbConnectionObserver {
                        override fun onConnectedChanged(connected: Boolean) {
                            connectedValue = connected
                        }

                        override fun onServerTimeOffsetChanged(offsetMs: Long) = Unit

                        override fun onError(failure: BackendFailure) {
                            connectFailure = failure
                        }
                    },
            ).close()
            assertEquals(false, connectedValue)
            assertTrue(connectFailure is BackendFailure.NotConfigured)

            var pendingFailure: BackendFailure? = null
            backend.observePendingJoin(
                databaseUrl = "https://example.invalid",
                roomCode = "ROOM1234",
                uid = "uid-1",
                observer =
                    object : RtdbPendingJoinObserver {
                        override fun onApproved(snapshot: RtdbRoomSnapshot) {
                            throw AssertionError("Unavailable backend must not approve join")
                        }

                        override fun onRejected(reason: String) {
                            throw AssertionError("Unavailable backend must not reject join")
                        }

                        override fun onUnavailable(failure: BackendFailure) {
                            pendingFailure = failure
                        }
                    },
            ).close()
            assertTrue(pendingFailure is BackendFailure.NotConfigured)

            var roomFailure: BackendFailure? = null
            backend.observeRoom(
                databaseUrl = "https://example.invalid",
                roomCode = "ROOM1234",
                uid = "uid-1",
                isHost = true,
                observer =
                    object : RtdbRoomObserver {
                        override fun onRoomMetaChanged(meta: RtdbRoomMeta?) = Unit

                        override fun onUsersChanged(users: List<RtdbRoomUser>) = Unit

                        override fun onPlaybackChanged(playback: RtdbPlaybackState?) = Unit

                        override fun onJoinRequestsChanged(requests: List<RtdbJoinRequest>) = Unit

                        override fun onBufferingChanged(entries: List<RtdbBufferingEntry>) = Unit

                        override fun onBufferSignalChanged(signal: RtdbBufferSignal?) = Unit

                        override fun onSuggestionsChanged(suggestions: List<RtdbSuggestion>) = Unit

                        override fun onKicked(entry: RtdbKickedEntry) = Unit

                        override fun onCancelled(failure: BackendFailure) {
                            roomFailure = failure
                        }
                    },
            ).close()
            assertTrue(roomFailure is BackendFailure.NotConfigured)

            val track = TrackInfo(id = "t1", title = "Song", artist = "Artist", duration = 180_000L)
            val suggestion = RtdbSuggestion("s1", "u1", "User", track, "pending")
            val results =
                listOf(
                    backend.createRoom("https://example.invalid", "u1", "User", true, true, 1_000L),
                    backend.requestJoinRoom("https://example.invalid", "ROOM1234", "u1", "User", 0L),
                    backend.cancelJoinRequest("https://example.invalid", "ROOM1234", "u1"),
                    backend.reconnectToRoom("https://example.invalid", "ROOM1234", "u1", 0L),
                    backend.fetchRoomSnapshot("https://example.invalid", "ROOM1234"),
                    backend.leaveRoom("https://example.invalid", "ROOM1234", "u1", true),
                    backend.cleanupExpiredRoom("https://example.invalid", "ROOM1234", "u1"),
                    backend.approveJoin("https://example.invalid", "ROOM1234", "u2", "Guest"),
                    backend.rejectJoin("https://example.invalid", "ROOM1234", "u2", "No"),
                    backend.kickUser("https://example.invalid", "ROOM1234", "u2", "Bye", false),
                    backend.transferHost("https://example.invalid", "ROOM1234", "u1", "u2"),
                    backend.writePlaybackState("https://example.invalid", "ROOM1234", RtdbPlaybackState("play")),
                    backend.writeBufferReady("https://example.invalid", "ROOM1234", "u1", "t1"),
                    backend.writeBufferComplete("https://example.invalid", "ROOM1234", "t1"),
                    backend.clearBuffering("https://example.invalid", "ROOM1234"),
                    backend.submitSuggestion("https://example.invalid", "ROOM1234", suggestion),
                    backend.updateSuggestionStatus("https://example.invalid", "ROOM1234", "s1", "approved", null),
                    backend.clearKickedMarker("https://example.invalid", "ROOM1234", "u1"),
                )
            results.forEach { result ->
                assertTrue("Expected failure result for unavailable backend", result.isFailure)
                assertTrue(result.exceptionOrNull() is BackendFailure.NotConfigured)
            }
        }

    @Test
    fun `cloud sync unavailable data source reports failure without modifying local data`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val dir = File(context.cacheDir, "izzy_sync_test_${System.nanoTime()}").apply { mkdirs() }
            val internalDb =
                Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            val database = MusicDatabase(delegate = internalDb)
            val dsJob = SupervisorJob()
            val dataStore: DataStore<Preferences> =
                PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(Dispatchers.IO + dsJob),
                    produceFile = { File(dir, "prefs.preferences_pb") },
                )
            try {
                database.query {
                    insert(
                        SongEntity(
                            id = "local-song-1",
                            title = "Keep Me Local",
                            liked = true,
                            likedDate = LocalDateTime.of(2026, 1, 1, 0, 0),
                        ),
                    )
                    insert(
                        PlaylistEntity(
                            id = "local-pl-1",
                            name = "Offline Playlist",
                            isLocal = true,
                        ),
                    )
                }
                dataStore.edit { it[DarkModeKey] = "ON" }

                val remoteDataSource = UnavailableCloudSyncRemoteDataSource()
                var observerError: CloudSyncException? = null
                var remoteChangedCalled = false
                remoteDataSource.observeUserChanges(
                    uid = "uid-1",
                    onRemoteChanged = { remoteChangedCalled = true },
                    onError = { observerError = it },
                ).remove()
                assertFalse(remoteChangedCalled)
                assertEquals(CloudSyncFailureType.UNKNOWN, observerError?.failureType)
                assertFalse(observerError!!.failureType.isRetryable)

                var applyError: CloudSyncException? = null
                try {
                    remoteDataSource.applyMutations(uid = "uid-1")
                } catch (e: CloudSyncException) {
                    applyError = e
                }
                assertEquals(CloudSyncFailureType.UNKNOWN, applyError?.failureType)

                var retryCount = 0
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
                        remoteDataSource = remoteDataSource,
                        metadataStore =
                            CloudSyncMetadataStore(
                                object : ContextWrapper(context) {
                                    override fun getFilesDir(): File = dir
                                },
                            ),
                        scheduler =
                            object : CloudSyncScheduler {
                                override fun schedulePeriodicSync() = Unit

                                override fun scheduleRetrySync() {
                                    retryCount++
                                }

                                override fun cancelAll() = Unit
                            },
                        dataStore = dataStore,
                    )

                val result = manager.syncNow(SyncTrigger.MANUAL)
                assertFalse("Unavailable cloud sync must never report success", result.success)
                assertEquals(CloudSyncFailureType.UNKNOWN, result.failureType)
                assertEquals(0, retryCount)
                assertTrue(manager.syncStatus.value is CloudSyncStatus.Error)

                // Local data must remain completely intact
                assertEquals("Keep Me Local", database.songEntity("local-song-1")?.title)
                assertEquals(true, database.songEntity("local-song-1")?.liked)
                assertEquals("Offline Playlist", database.playlistBlocking("local-pl-1")?.playlist?.name)
                assertEquals("ON", dataStore.data.first()[DarkModeKey])
            } finally {
                internalDb.close()
                dsJob.cancelAndJoin()
                dir.deleteRecursively()
            }
        }
}
