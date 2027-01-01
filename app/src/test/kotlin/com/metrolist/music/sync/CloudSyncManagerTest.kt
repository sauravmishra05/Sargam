/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.sync

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.AppLanguageKey
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.ProxyPasswordKey
import com.metrolist.music.constants.ProxyUsernameKey
import com.metrolist.music.constants.PureBlackKey
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.PlayCountEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.utils.SensitivePreferences
import com.metrolist.music.utils.setSensitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class CloudSyncManagerTest {
    private lateinit var context: Context
    private lateinit var testRoot: File
    private lateinit var remoteServer: FakeRemoteServer
    private var deviceSeq = 0

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        val keyBytes = ByteArray(32) { (it + 7).toByte() }
        SensitivePreferences.setTestKey(SecretKeySpec(keyBytes, "AES"))
        testRoot = File(context.cacheDir, "cloud_sync_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        remoteServer = FakeRemoteServer()
    }

    @After
    fun tearDown() {
        SensitivePreferences.setTestKey(null)
        testRoot.deleteRecursively()
    }

    private inner class DeviceHarness(
        val name: String,
        val initialTimeMs: Long = 10_000L,
    ) {
        val nowMs = AtomicLong(initialTimeMs)
        val deviceDir = File(testRoot, "device_${++deviceSeq}_$name").apply { mkdirs() }
        val internalDb: InternalDatabase = Room.inMemoryDatabaseBuilder(
            context,
            InternalDatabase::class.java,
        ).allowMainThreadQueries().build()
        val database = MusicDatabase(delegate = internalDb)

        private val dataStoreJob = SupervisorJob()
        private val dataStoreScope = CoroutineScope(Dispatchers.IO + dataStoreJob)
        val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(deviceDir, "prefs.preferences_pb") },
        )

        val authProvider = FakeAuthProvider()
        val scheduler = FakeScheduler()
        val metadataStore = CloudSyncMetadataStore(
            object : android.content.ContextWrapper(context) {
                override fun getFilesDir(): File = deviceDir
            },
        )
        val manager = CloudSyncManager(
            database = database,
            authProvider = authProvider,
            remoteDataSource = remoteServer,
            metadataStore = metadataStore,
            scheduler = scheduler,
            dataStore = dataStore,
            clock = { nowMs.get() },
        )

        fun advanceTime(deltaMs: Long): Long = nowMs.addAndGet(deltaMs)

        fun setTime(valueMs: Long) {
            nowMs.set(valueMs)
        }

        suspend fun dispose() {
            manager.stopRealtimeSync()
            internalDb.close()
            dataStoreJob.cancelAndJoin()
        }
    }

    private class FakeAuthProvider : CloudSyncAuthProvider {
        private val _uid = MutableStateFlow<String?>(null)
        override val currentUid: Flow<String?> = _uid
        override val currentUidValue: String?
            get() = _uid.value

        fun signIn(uid: String) {
            _uid.value = uid
        }

        fun signOut() {
            _uid.value = null
        }
    }

    private class FakeScheduler : CloudSyncScheduler {
        var periodicScheduledCount = 0
        var retryScheduledCount = 0
        var cancelCount = 0

        override fun schedulePeriodicSync() {
            periodicScheduledCount++
        }

        override fun scheduleRetrySync() {
            retryScheduledCount++
        }

        override fun cancelAll() {
            cancelCount++
        }
    }

    private class FakeRemoteServer : CloudSyncRemoteDataSource {
        private val lock = Any()
        private val userData = linkedMapOf<String, MutableUserBucket>()
        private val listeners = linkedMapOf<String, MutableList<Pair<() -> Unit, (CloudSyncException) -> Unit>>>()

        val fetchCalls = AtomicInteger(0)
        val mutationCalls = AtomicInteger(0)

        var fetchFailure: CloudSyncException? = null
        var mutationFailure: CloudSyncException? = null
        var artificialDelayMs: Long = 0L

        class MutableUserBucket(
            val likedSongs: MutableMap<String, RemoteLikedSong> = linkedMapOf(),
            val playlists: MutableMap<String, RemotePlaylist> = linkedMapOf(),
            val preferences: MutableMap<String, RemotePreferenceEntry> = linkedMapOf(),
            val listenHistory: MutableMap<String, RemoteListenHistoryEvent> = linkedMapOf(),
            val playCounts: MutableMap<String, RemotePlayCount> = linkedMapOf(),
            val downloadsMetadata: MutableMap<String, RemoteDownloadMetadata> = linkedMapOf(),
        )

        fun bucketFor(uid: String): MutableUserBucket = synchronized(lock) {
            userData.getOrPut(uid) { MutableUserBucket() }
        }

        fun listenerCount(uid: String): Int = synchronized(lock) {
            listeners[uid]?.size ?: 0
        }

        fun emitRemoteChange(uid: String) {
            val callbacks = synchronized(lock) { listeners[uid]?.map { it.first }.orEmpty() }
            callbacks.forEach { it.invoke() }
        }

        override suspend fun fetchUserSnapshot(uid: String): RemoteUserSnapshot {
            fetchCalls.incrementAndGet()
            if (artificialDelayMs > 0) delay(artificialDelayMs)
            fetchFailure?.let { throw it }
            return synchronized(lock) {
                val bucket = bucketFor(uid)
                RemoteUserSnapshot(
                    likedSongs = bucket.likedSongs.toMap(),
                    playlists = bucket.playlists.toMap(),
                    preferences = bucket.preferences.toMap(),
                    listenHistory = bucket.listenHistory.toMap(),
                    playCounts = bucket.playCounts.toMap(),
                    downloadsMetadata = bucket.downloadsMetadata.toMap(),
                )
            }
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
            mutationCalls.incrementAndGet()
            if (artificialDelayMs > 0) delay(artificialDelayMs)
            mutationFailure?.let { throw it }
            synchronized(lock) {
                val bucket = bucketFor(uid)
                likedSongs.forEach { bucket.likedSongs[it.songId] = it }
                playlists.forEach { bucket.playlists[it.playlistId] = it }
                preferences.forEach { bucket.preferences[it.key] = it }
                listenHistory.forEach { bucket.listenHistory[it.eventId] = it }
                playCounts.forEach { bucket.playCounts[it.entryId] = it }
                downloadsMetadata.forEach { bucket.downloadsMetadata[it.songId] = it }
            }
        }

        override fun observeUserChanges(
            uid: String,
            onRemoteChanged: () -> Unit,
            onError: (CloudSyncException) -> Unit,
        ): CloudSyncListenerHandle {
            val entry = onRemoteChanged to onError
            synchronized(lock) {
                listeners.getOrPut(uid) { mutableListOf() }.add(entry)
            }
            return object : CloudSyncListenerHandle {
                override fun remove() {
                    synchronized(lock) {
                        listeners[uid]?.remove(entry)
                    }
                }
            }
        }
    }

    private fun epochToLdt(millis: Long): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)

    @Test
    fun `1_sync triggers on sign-in and manual action without premature synced status`() = runBlocking {
        val device = DeviceHarness("signin_manual", initialTimeMs = 1_000L)
        val lifecycleJob = SupervisorJob()
        val lifecycleScope = CoroutineScope(Dispatchers.IO + lifecycleJob)
        try {
            assertEquals(CloudSyncStatus.NotConnected, device.manager.syncStatus.value)

            // Signing out cannot sync
            val signedOutResult = device.manager.syncNow(SyncTrigger.MANUAL)
            assertFalse(signedOutResult.success)
            assertEquals(CloudSyncFailureType.NOT_SIGNED_IN, signedOutResult.failureType)

            // Block fetch briefly or fail first to prove Ready does NOT report Synced before a real sync succeeds
            remoteServer.fetchFailure = CloudSyncException(
                CloudSyncFailureType.NETWORK_OFFLINE,
                "Offline during initial sign-in",
            )
            device.manager.start(lifecycleScope)
            device.authProvider.signIn("uid-1")

            var waited = 0
            while (remoteServer.fetchCalls.get() == 0 && waited < 50) {
                delay(20)
                waited++
            }
            delay(60)
            assertTrue(device.manager.syncStatus.value is CloudSyncStatus.Error)
            assertNull(device.manager.syncStatus.value.lastSuccessfulSyncAt)
            assertEquals(1, device.scheduler.periodicScheduledCount)

            // Recover network and trigger manual sync
            remoteServer.fetchFailure = null
            device.advanceTime(5_000L)
            val manualResult = device.manager.syncNow(SyncTrigger.MANUAL)
            assertTrue(manualResult.success)
            assertTrue(device.manager.syncStatus.value is CloudSyncStatus.Synced)
            assertEquals(device.nowMs.get(), device.manager.syncStatus.value.lastSuccessfulSyncAt)
        } finally {
            lifecycleJob.cancelAndJoin()
            device.dispose()
        }
    }

    @Test
    fun `2_duplicate simultaneous syncs are coalesced into a single execution`() = runBlocking {
        val device = DeviceHarness("coalesce")
        try {
            device.authProvider.signIn("uid-1")
            device.database.insert(
                SongEntity(
                    id = "song-1",
                    title = "Coalesced Track",
                    liked = true,
                    likedDate = epochToLdt(10_000L),
                ),
            )
            remoteServer.artificialDelayMs = 150L

            val results = (1..5).map {
                async(Dispatchers.IO) {
                    device.manager.syncNow(SyncTrigger.MANUAL)
                }
            }.awaitAll()

            assertTrue(results.all { it.success })
            assertEquals(1, remoteServer.fetchCalls.get())
            assertEquals(1, remoteServer.mutationCalls.get())
        } finally {
            device.dispose()
        }
    }

    @Test
    fun `3_failed remote write does not emit fake success and preserves error state`() = runBlocking {
        val device = DeviceHarness("write_fail", initialTimeMs = 20_000L)
        try {
            device.authProvider.signIn("uid-1")
            device.database.insert(
                SongEntity(
                    id = "song-fail",
                    title = "Write Failure Track",
                    liked = true,
                    likedDate = epochToLdt(20_000L),
                ),
            )
            remoteServer.mutationFailure = CloudSyncException(
                CloudSyncFailureType.NETWORK_OFFLINE,
                "Socket closed before commit",
            )

            val result = device.manager.syncNow(SyncTrigger.MANUAL)

            assertFalse(result.success)
            assertEquals(CloudSyncFailureType.NETWORK_OFFLINE, result.failureType)
            val status = device.manager.syncStatus.value
            assertTrue(status is CloudSyncStatus.Error)
            assertNull(status.lastSuccessfulSyncAt)
            assertTrue((status as CloudSyncStatus.Error).isRetryScheduled)
            assertEquals(1, device.scheduler.retryScheduledCount)
            assertTrue(remoteServer.bucketFor("uid-1").likedSongs.isEmpty())
        } finally {
            device.dispose()
        }
    }

    @Test
    fun `4_remote liked songs missing locally are inserted into Room with artists`() = runBlocking {
        val device = DeviceHarness("remote_like_insert", initialTimeMs = 30_000L)
        try {
            remoteServer.bucketFor("uid-1").likedSongs["yt-abc"] = RemoteLikedSong(
                songId = "yt-abc",
                title = "Remote Banger",
                artists = listOf(RemoteArtistRef(id = "UC123", name = "Sargam Artist")),
                albumId = "MPREb_1",
                albumName = "Debut Album",
                duration = 215,
                thumbnailUrl = "https://example.com/art.jpg",
                explicit = true,
                liked = true,
                likedAt = 25_000L,
                updatedAt = 25_000L,
                deleted = false,
            )

            device.authProvider.signIn("uid-1")
            val result = device.manager.syncNow(SyncTrigger.MANUAL)

            assertTrue(result.success)
            assertEquals(1, result.pulledLikedSongs)

            val storedSong = device.database.getSongById("yt-abc")
            assertNotNull(storedSong)
            assertEquals("Remote Banger", storedSong!!.song.title)
            assertTrue(storedSong.song.liked)
            assertEquals("Debut Album", storedSong.song.albumName)
            assertEquals(215, storedSong.song.duration)
            assertEquals(1, storedSong.orderedArtists.size)
            assertEquals("Sargam Artist", storedSong.orderedArtists.first().name)
        } finally {
            device.dispose()
        }
    }

    @Test
    fun `5_local liked songs sync to remote while skipping local audio files`() = runBlocking {
        val device = DeviceHarness("local_like_push", initialTimeMs = 40_000L)
        try {
            device.authProvider.signIn("uid-1")
            device.database.insert(
                SongEntity(
                    id = "yt-online-1",
                    title = "Online Song",
                    duration = 180,
                    thumbnailUrl = "https://example.com/thumb.jpg",
                    liked = true,
                    likedDate = epochToLdt(40_000L),
                    isLocal = false,
                ),
            )
            device.database.insert(
                ArtistEntity(id = "UC999", name = "Online Artist", channelId = "UC999"),
            )
            device.database.insert(
                SongArtistMap(songId = "yt-online-1", artistId = "UC999", position = 0),
            )
            // Device-local audio file should NEVER be uploaded to cloud
            device.database.insert(
                SongEntity(
                    id = "LOCAL_999",
                    title = "Voice Memo.mp3",
                    liked = true,
                    likedDate = epochToLdt(40_000L),
                    isLocal = true,
                ),
            )

            val result = device.manager.syncNow(SyncTrigger.MANUAL)
            assertTrue(result.success)

            val remoteBucket = remoteServer.bucketFor("uid-1")
            assertEquals(1, remoteBucket.likedSongs.size)
            val pushed = remoteBucket.likedSongs["yt-online-1"]
            assertNotNull(pushed)
            assertEquals("Online Song", pushed!!.title)
            assertEquals(listOf("Online Artist"), pushed.artists.map { it.name })
            assertNull(remoteBucket.likedSongs["LOCAL_999"])
        } finally {
            device.dispose()
        }
    }

    @Test
    fun `6_playlists and PlaylistSongMap order sync bidirectionally even when songs missing locally`() = runBlocking {
        val deviceA = DeviceHarness("A", initialTimeMs = 50_000L)
        val deviceB = DeviceHarness("B", initialTimeMs = 50_000L)
        try {
            deviceA.authProvider.signIn("uid-1")
            deviceB.authProvider.signIn("uid-1")

            val songs = listOf("s1" to "First", "s2" to "Second", "s3" to "Third")
            songs.forEach { (id, title) ->
                deviceA.database.insert(
                    SongEntity(
                        id = id,
                        title = title,
                        duration = 200,
                        thumbnailUrl = "https://example.com/$id.jpg",
                    ),
                )
            }
            deviceA.database.insert(
                PlaylistEntity(
                    id = "pl-roadtrip",
                    name = "Road Trip",
                    createdAt = epochToLdt(50_000L),
                    lastUpdateTime = epochToLdt(50_000L),
                    bookmarkedAt = epochToLdt(50_000L),
                    isEditable = true,
                ),
            )
            songs.forEachIndexed { idx, (id, _) ->
                deviceA.database.insert(
                    PlaylistSongMap(
                        playlistId = "pl-roadtrip",
                        songId = id,
                        position = idx,
                        setVideoId = "sv-$id",
                    ),
                )
            }

            assertTrue(deviceA.manager.syncNow(SyncTrigger.MANUAL).success)
            assertTrue(deviceB.manager.syncNow(SyncTrigger.MANUAL).success)

            val bPlaylists = deviceB.database.playlistsByNameAsc().first()
            assertEquals(1, bPlaylists.size)
            assertEquals("Road Trip", bPlaylists.first().playlist.name)

            val bPlaylistSongs = deviceB.database.playlistSongsBlocking("pl-roadtrip")
            assertEquals(listOf("s1", "s2", "s3"), bPlaylistSongs.map { it.song.id })
            assertEquals(listOf("First", "Second", "Third"), bPlaylistSongs.map { it.song.song.title })
            assertEquals(listOf(0, 1, 2), bPlaylistSongs.map { it.map.position })

            // Reorder on Device B: move s3 to index 0 -> [s3, s1, s2]
            deviceB.advanceTime(5_000L)
            deviceB.database.move("pl-roadtrip", 2, 0)
            assertTrue(deviceB.manager.syncNow(SyncTrigger.MANUAL).success)

            deviceA.advanceTime(5_000L)
            assertTrue(deviceA.manager.syncNow(SyncTrigger.MANUAL).success)
            val aReordered = deviceA.database.playlistSongsBlocking("pl-roadtrip")
            assertEquals(listOf("s3", "s1", "s2"), aReordered.map { it.song.id })
        } finally {
            deviceA.dispose()
            deviceB.dispose()
        }
    }

    @Test
    fun `7_playlist rename, song removal, and deletion propagate cleanly across devices`() = runBlocking {
        val deviceA = DeviceHarness("A", initialTimeMs = 60_000L)
        val deviceB = DeviceHarness("B", initialTimeMs = 60_000L)
        try {
            deviceA.authProvider.signIn("uid-1")
            deviceB.authProvider.signIn("uid-1")

            deviceA.database.insert(SongEntity(id = "s1", title = "Song 1"))
            deviceA.database.insert(SongEntity(id = "s2", title = "Song 2"))
            val pl = PlaylistEntity(
                id = "pl-1",
                name = "Original Name",
                createdAt = epochToLdt(60_000L),
                lastUpdateTime = epochToLdt(60_000L),
                bookmarkedAt = epochToLdt(60_000L),
            )
            deviceA.database.insert(pl)
            deviceA.database.insert(PlaylistSongMap(playlistId = "pl-1", songId = "s1", position = 0))
            deviceA.database.insert(PlaylistSongMap(playlistId = "pl-1", songId = "s2", position = 1))

            assertTrue(deviceA.manager.syncNow().success)
            assertTrue(deviceB.manager.syncNow().success)

            // Device A renames and removes s1
            deviceA.advanceTime(2_000L)
            deviceA.database.update(pl.copy(name = "Renamed Mix", lastUpdateTime = epochToLdt(deviceA.nowMs.get())))
            val s1Map = deviceA.database.playlistSongsBlocking("pl-1").first { it.song.id == "s1" }.map
            deviceA.database.delete(s1Map)

            assertTrue(deviceA.manager.syncNow().success)
            deviceB.advanceTime(2_000L)
            assertTrue(deviceB.manager.syncNow().success)

            val bPl = deviceB.database.playlist("pl-1").first()
            assertNotNull(bPl)
            assertEquals("Renamed Mix", bPl!!.playlist.name)
            assertEquals(listOf("s2"), deviceB.database.playlistSongsBlocking("pl-1").map { it.song.id })

            // Device A deletes playlist
            deviceA.advanceTime(2_000L)
            deviceA.database.clearPlaylist("pl-1")
            deviceA.database.delete(pl)
            assertTrue(deviceA.manager.syncNow().success)

            deviceB.advanceTime(2_000L)
            assertTrue(deviceB.manager.syncNow().success)
            assertNull(deviceB.database.playlist("pl-1").first())
            assertTrue(deviceB.database.playlistSongsBlocking("pl-1").isEmpty())
        } finally {
            deviceA.dispose()
            deviceB.dispose()
        }
    }

    @Test
    fun `8_simultaneous offline edits resolve deterministically with newer timestamp winning`() = runBlocking {
        val deviceA = DeviceHarness("A", initialTimeMs = 100_000L)
        val deviceB = DeviceHarness("B", initialTimeMs = 100_000L)
        try {
            deviceA.authProvider.signIn("uid-1")
            deviceB.authProvider.signIn("uid-1")

            deviceA.database.insert(SongEntity(id = "s1", title = "Base Song"))
            val basePl = PlaylistEntity(
                id = "pl-conflict",
                name = "Base",
                createdAt = epochToLdt(100_000L),
                lastUpdateTime = epochToLdt(100_000L),
                bookmarkedAt = epochToLdt(100_000L),
            )
            deviceA.database.insert(basePl)
            deviceA.database.insert(PlaylistSongMap(playlistId = "pl-conflict", songId = "s1", position = 0))

            assertTrue(deviceA.manager.syncNow().success)
            assertTrue(deviceB.manager.syncNow().success)

            // Device A edits at t=110_000
            deviceA.setTime(110_000L)
            deviceA.database.update(basePl.copy(name = "Edit A Older", lastUpdateTime = epochToLdt(110_000L)))

            // Device B edits at t=120_000 (newer!)
            deviceB.setTime(120_000L)
            deviceB.database.update(basePl.copy(name = "Edit B Newer", lastUpdateTime = epochToLdt(120_000L)))

            // Device A pushes first, then Device B syncs, then Device A syncs
            assertTrue(deviceA.manager.syncNow().success)
            assertTrue(deviceB.manager.syncNow().success)
            deviceA.setTime(125_000L)
            assertTrue(deviceA.manager.syncNow().success)

            assertEquals("Edit B Newer", deviceB.database.playlist("pl-conflict").first()!!.playlist.name)
            assertEquals("Edit B Newer", deviceA.database.playlist("pl-conflict").first()!!.playlist.name)
        } finally {
            deviceA.dispose()
            deviceB.dispose()
        }
    }

    @Test
    fun `9_deletion vs edit conflict preserves newer edit or applies newer deletion cleanly`() = runBlocking {
        val deviceA = DeviceHarness("A", initialTimeMs = 200_000L)
        val deviceB = DeviceHarness("B", initialTimeMs = 200_000L)
        try {
            deviceA.authProvider.signIn("uid-1")
            deviceB.authProvider.signIn("uid-1")

            deviceA.database.insert(SongEntity(id = "s1", title = "Song 1"))
            val plKeep = PlaylistEntity(
                id = "pl-revive",
                name = "Will Revive",
                createdAt = epochToLdt(200_000L),
                lastUpdateTime = epochToLdt(200_000L),
                bookmarkedAt = epochToLdt(200_000L),
            )
            val plDrop = PlaylistEntity(
                id = "pl-drop",
                name = "Will Drop",
                createdAt = epochToLdt(200_000L),
                lastUpdateTime = epochToLdt(200_000L),
                bookmarkedAt = epochToLdt(200_000L),
            )
            deviceA.database.insert(plKeep)
            deviceA.database.insert(plDrop)
            assertTrue(deviceA.manager.syncNow().success)
            assertTrue(deviceB.manager.syncNow().success)

            // pl-revive: A deletes at 210_000, B edits at 220_000 -> edit wins!
            deviceA.setTime(210_000L)
            deviceA.database.delete(plKeep)
            deviceB.setTime(220_000L)
            deviceB.database.update(plKeep.copy(name = "Revived On B", lastUpdateTime = epochToLdt(220_000L)))

            // pl-drop: A edits at 210_000, B deletes at 220_000 -> deletion wins!
            deviceA.database.update(plDrop.copy(name = "Edited Earlier", lastUpdateTime = epochToLdt(210_000L)))
            deviceB.database.delete(plDrop)

            assertTrue(deviceA.manager.syncNow().success)
            assertTrue(deviceB.manager.syncNow().success)
            deviceA.setTime(230_000L)
            assertTrue(deviceA.manager.syncNow().success)

            assertEquals("Revived On B", deviceA.database.playlist("pl-revive").first()?.playlist?.name)
            assertEquals("Revived On B", deviceB.database.playlist("pl-revive").first()?.playlist?.name)
            assertNull(deviceA.database.playlist("pl-drop").first())
            assertNull(deviceB.database.playlist("pl-drop").first())
        } finally {
            deviceA.dispose()
            deviceB.dispose()
        }
    }

    @Test
    fun `10_repeated syncs are strictly idempotent with zero redundant remote writes`() = runBlocking {
        val device = DeviceHarness("idempotent", initialTimeMs = 300_000L)
        try {
            device.authProvider.signIn("uid-1")
            device.database.insert(SongEntity(id = "s1", title = "Song 1", liked = true, likedDate = epochToLdt(300_000L)))
            device.database.insert(
                PlaylistEntity(
                    id = "pl-1",
                    name = "Chill",
                    createdAt = epochToLdt(300_000L),
                    lastUpdateTime = epochToLdt(300_000L),
                    bookmarkedAt = epochToLdt(300_000L),
                ),
            )
            device.database.insert(PlaylistSongMap(playlistId = "pl-1", songId = "s1", position = 0))
            device.dataStore.edit { it[PureBlackKey] = true }

            val firstResult = device.manager.syncNow()
            assertTrue(firstResult.success)
            assertEquals(1, remoteServer.mutationCalls.get())

            // Second and third syncs without changes must push 0 items and invoke 0 remote writes
            device.advanceTime(10_000L)
            val secondResult = device.manager.syncNow()
            val thirdResult = device.manager.syncNow()
            assertTrue(secondResult.success)
            assertTrue(thirdResult.success)
            assertEquals(0, secondResult.pushedLikedSongs)
            assertEquals(0, secondResult.pushedPlaylists)
            assertEquals(0, secondResult.pushedPreferences)
            assertEquals(0, secondResult.pulledLikedSongs)
            assertEquals(0, secondResult.pulledPlaylists)
            assertEquals(0, secondResult.pulledPreferences)
            assertEquals(1, remoteServer.mutationCalls.get())
            assertEquals(1, device.database.playlistSongsBlocking("pl-1").size)
        } finally {
            device.dispose()
        }
    }

    @Test
    fun `11_network auth permission and quota errors are handled cleanly while keeping local data`() = runBlocking {
        val device = DeviceHarness("errors", initialTimeMs = 400_000L)
        try {
            device.authProvider.signIn("uid-1")
            device.database.insert(SongEntity(id = "local-keep", title = "Keep Me", liked = true, likedDate = epochToLdt(400_000L)))

            // Offline -> retry scheduled
            remoteServer.fetchFailure = CloudSyncException(CloudSyncFailureType.NETWORK_OFFLINE, "Offline")
            var res = device.manager.syncNow()
            assertFalse(res.success)
            assertEquals(CloudSyncFailureType.NETWORK_OFFLINE, res.failureType)
            assertTrue((device.manager.syncStatus.value as CloudSyncStatus.Error).isRetryScheduled)
            assertEquals(1, device.scheduler.retryScheduledCount)

            // Quota -> retry scheduled
            remoteServer.fetchFailure = CloudSyncException(CloudSyncFailureType.QUOTA_EXCEEDED, "Quota")
            res = device.manager.syncNow()
            assertFalse(res.success)
            assertEquals(CloudSyncFailureType.QUOTA_EXCEEDED, res.failureType)
            assertTrue((device.manager.syncStatus.value as CloudSyncStatus.Error).isRetryScheduled)
            assertEquals(2, device.scheduler.retryScheduledCount)

            // Auth expired -> NO automatic retry loop scheduled, local data kept intact
            remoteServer.fetchFailure = CloudSyncException(CloudSyncFailureType.AUTH_EXPIRED, "Token expired")
            res = device.manager.syncNow()
            assertFalse(res.success)
            assertEquals(CloudSyncFailureType.AUTH_EXPIRED, res.failureType)
            assertFalse((device.manager.syncStatus.value as CloudSyncStatus.Error).isRetryScheduled)
            assertEquals(2, device.scheduler.retryScheduledCount)

            // Permission denied -> NO retry loop scheduled, local data kept intact
            remoteServer.fetchFailure = CloudSyncException(CloudSyncFailureType.PERMISSION_DENIED, "Rules denied")
            res = device.manager.syncNow()
            assertFalse(res.success)
            assertEquals(CloudSyncFailureType.PERMISSION_DENIED, res.failureType)
            assertFalse((device.manager.syncStatus.value as CloudSyncStatus.Error).isRetryScheduled)
            assertEquals(2, device.scheduler.retryScheduledCount)

            assertTrue(device.database.getSongById("local-keep")?.song?.liked == true)
        } finally {
            device.dispose()
        }
    }

    @Test
    fun `12_sensitive credentials are never uploaded while non-sensitive preferences sync`() = runBlocking {
        val deviceA = DeviceHarness("prefsA", initialTimeMs = 500_000L)
        val deviceB = DeviceHarness("prefsB", initialTimeMs = 500_000L)
        try {
            deviceA.authProvider.signIn("uid-1")
            deviceB.authProvider.signIn("uid-1")

            deviceA.dataStore.edit { prefs ->
                prefs.setSensitive(InnerTubeCookieKey, "SAPISID=secret_cookie")
                prefs.setSensitive(VisitorDataKey, "secret_visitor")
                prefs.setSensitive(DataSyncIdKey, "secret_datasync")
                prefs.setSensitive(AccountEmailKey, "secret@example.com")
                prefs.setSensitive(AccountChannelHandleKey, "@secret")
                prefs.setSensitive(OpenRouterApiKey, "sk-or-secret")
                prefs.setSensitive(DeeplApiKey, "deepl-secret")
                prefs.setSensitive(ProxyUsernameKey, "proxy_user")
                prefs.setSensitive(ProxyPasswordKey, "proxy_pass")
                prefs.setSensitive(LastFMSessionKey, "lastfm_secret")
                prefs.setSensitive(ListenTogetherSessionTokenKey, "lt_jwt_secret")
                prefs.setSensitive(ListenTogetherRoomCodeKey, "SECRET")
                prefs.setSensitive(ListenTogetherUserIdKey, "lt_user_secret")
                prefs[PureBlackKey] = true
                prefs[DarkModeKey] = "ON"
            }

            assertTrue(deviceA.manager.syncNow().success)
            val remotePrefs = remoteServer.bucketFor("uid-1").preferences

            assertTrue(PureBlackKey.name in remotePrefs)
            assertTrue(DarkModeKey.name in remotePrefs)
            assertEquals("true", remotePrefs[PureBlackKey.name]?.value)
            assertEquals("ON", remotePrefs[DarkModeKey.name]?.value)

            val forbiddenKeys = listOf(
                InnerTubeCookieKey.name,
                VisitorDataKey.name,
                DataSyncIdKey.name,
                AccountEmailKey.name,
                AccountChannelHandleKey.name,
                OpenRouterApiKey.name,
                DeeplApiKey.name,
                ProxyUsernameKey.name,
                ProxyPasswordKey.name,
                LastFMSessionKey.name,
                ListenTogetherSessionTokenKey.name,
                ListenTogetherRoomCodeKey.name,
                ListenTogetherUserIdKey.name,
            )
            forbiddenKeys.forEach { forbidden ->
                assertFalse("Sensitive key $forbidden leaked to remote", forbidden in remotePrefs)
            }

            // Device B pulls safe preferences cleanly
            assertTrue(deviceB.manager.syncNow().success)
            val bPrefs = deviceB.dataStore.data.first()
            assertEquals(true, bPrefs[PureBlackKey])
            assertEquals("ON", bPrefs[DarkModeKey])
        } finally {
            deviceA.dispose()
            deviceB.dispose()
        }
    }

    @Test
    fun `13_sign-out detaches listeners, cancels scheduler, keeps local data, and sets NotConnected`() = runBlocking {
        val device = DeviceHarness("signout", initialTimeMs = 600_000L)
        val lifecycleJob = SupervisorJob()
        val lifecycleScope = CoroutineScope(Dispatchers.IO + lifecycleJob)
        try {
            device.database.insert(SongEntity(id = "s-local", title = "Keep Local", liked = true, likedDate = epochToLdt(600_000L)))
            device.manager.start(lifecycleScope)
            device.authProvider.signIn("uid-1")

            var waited = 0
            while (device.manager.syncStatus.value !is CloudSyncStatus.Synced && waited < 50) {
                delay(20)
                waited++
            }
            assertTrue(device.manager.syncStatus.value is CloudSyncStatus.Synced)
            assertEquals(1, remoteServer.listenerCount("uid-1"))

            // Sign out
            device.authProvider.signOut()
            waited = 0
            while (device.manager.syncStatus.value != CloudSyncStatus.NotConnected && waited < 50) {
                delay(20)
                waited++
            }

            assertEquals(CloudSyncStatus.NotConnected, device.manager.syncStatus.value)
            assertEquals(0, remoteServer.listenerCount("uid-1"))
            assertTrue(device.scheduler.cancelCount >= 1)
            assertTrue(device.database.getSongById("s-local")?.song?.liked == true)
        } finally {
            lifecycleJob.cancelAndJoin()
            device.dispose()
        }
    }

    @Test
    fun `14_switching accounts isolates user data and never uploads account A items to account B`() = runBlocking {
        val device = DeviceHarness("switch", initialTimeMs = 700_000L)
        try {
            // Seed remote accounts A and B separately
            remoteServer.bucketFor("uid-A").likedSongs["song-A"] = RemoteLikedSong(
                songId = "song-A",
                title = "Account A Song",
                liked = true,
                likedAt = 700_000L,
                updatedAt = 700_000L,
            )
            remoteServer.bucketFor("uid-A").playlists["pl-A"] = RemotePlaylist(
                playlistId = "pl-A",
                name = "Account A Playlist",
                createdAt = 700_000L,
                updatedAt = 700_000L,
                songs = listOf(RemotePlaylistSong(songId = "song-A", position = 0, title = "Account A Song")),
            )

            remoteServer.bucketFor("uid-B").likedSongs["song-B"] = RemoteLikedSong(
                songId = "song-B",
                title = "Account B Song",
                liked = true,
                likedAt = 700_000L,
                updatedAt = 700_000L,
            )
            remoteServer.bucketFor("uid-B").playlists["pl-B"] = RemotePlaylist(
                playlistId = "pl-B",
                name = "Account B Playlist",
                createdAt = 700_000L,
                updatedAt = 700_000L,
                songs = listOf(RemotePlaylistSong(songId = "song-B", position = 0, title = "Account B Song")),
            )

            // Sign in as A and sync
            device.authProvider.signIn("uid-A")
            assertTrue(device.manager.syncNow().success)
            assertNotNull(device.database.getSongById("song-A"))
            assertNotNull(device.database.playlist("pl-A").first())

            // Sign out A, then sign in as B without wiping Room
            device.authProvider.signOut()
            device.advanceTime(10_000L)
            device.authProvider.signIn("uid-B")
            assertTrue(device.manager.syncNow().success)

            // Account B's Firestore must NOT contain Account A's liked songs or playlists
            val bucketB = remoteServer.bucketFor("uid-B")
            assertFalse("song-A leaked to uid-B", "song-A" in bucketB.likedSongs)
            assertFalse("pl-A leaked to uid-B", "pl-A" in bucketB.playlists)

            // Account B's items were still pulled into Room cleanly
            assertNotNull(device.database.getSongById("song-B"))
            assertNotNull(device.database.playlist("pl-B").first())
            // And local data from earlier stayed intact without being destroyed
            assertNotNull(device.database.playlist("pl-A").first())
        } finally {
            device.dispose()
        }
    }

    @Test
    fun `15_realtime listener and unlike tombstones propagate cleanly`() = runBlocking {
        val deviceA = DeviceHarness("rtA", initialTimeMs = 800_000L)
        val deviceB = DeviceHarness("rtB", initialTimeMs = 800_000L)
        val lifecycleJob = SupervisorJob()
        val lifecycleScope = CoroutineScope(Dispatchers.IO + lifecycleJob)
        try {
            deviceA.authProvider.signIn("uid-1")
            deviceA.database.insert(SongEntity(id = "s-rt", title = "Realtime Song", liked = true, likedDate = epochToLdt(800_000L)))
            assertTrue(deviceA.manager.syncNow().success)

            deviceB.manager.start(lifecycleScope)
            deviceB.authProvider.signIn("uid-1")
            var waited = 0
            while (deviceB.database.getSongById("s-rt")?.song?.liked != true && waited < 100) {
                delay(20)
                waited++
            }
            assertEquals(true, deviceB.database.getSongById("s-rt")?.song?.liked)

            // Device A unlikes and pushes tombstone, then remote notifies Device B
            deviceA.advanceTime(5_000L)
            deviceA.database.update(deviceA.database.songEntity("s-rt")!!.copy(liked = false, likedDate = null))
            assertTrue(deviceA.manager.syncNow().success)

            deviceB.advanceTime(5_000L)
            remoteServer.emitRemoteChange("uid-1")
            waited = 0
            while (deviceB.database.getSongById("s-rt")?.song?.liked == true && waited < 150) {
                delay(30)
                waited++
            }
            assertEquals(false, deviceB.database.getSongById("s-rt")?.song?.liked)
        } finally {
            lifecycleJob.cancelAndJoin()
            deviceA.dispose()
            deviceB.dispose()
        }
    }

    @Test
    fun `16_syncs listening history, play counts, and downloads metadata per uid without leaking across accounts`() = runBlocking {
        val deviceA = DeviceHarness("histA", initialTimeMs = 900_000L)
        val deviceB = DeviceHarness("histB", initialTimeMs = 900_000L)
        val deviceOther = DeviceHarness("histOther", initialTimeMs = 900_000L)
        try {
            deviceA.authProvider.signIn("uid-hist-A")
            deviceA.database.insert(
                SongEntity(
                    id = "song-hist-1",
                    title = "History Track",
                    isDownloaded = true,
                    dateDownload = epochToLdt(900_000L),
                ),
            )
            deviceA.database.insert(
                Event(
                    songId = "song-hist-1",
                    timestamp = epochToLdt(899_000L),
                    playTime = 120_000L,
                ),
            )
            deviceA.database.insert(PlayCountEntity(song = "song-hist-1", year = 2026, month = 12, count = 4))

            val pushRes = deviceA.manager.syncNow()
            assertTrue(pushRes.success)
            assertEquals(1, pushRes.pushedHistoryEvents)
            assertEquals(1, pushRes.pushedPlayCounts)
            assertEquals(1, pushRes.pushedDownloadsMetadata)

            // Second device on SAME UID pulls history, play count, and download metadata
            // without falsely marking audio bytes as downloaded locally.
            deviceB.authProvider.signIn("uid-hist-A")
            val pullRes = deviceB.manager.syncNow()
            assertTrue(pullRes.success)
            assertEquals(1, pullRes.pulledHistoryEvents)
            assertEquals(1, pullRes.pulledPlayCounts)
            assertEquals(1, pullRes.pulledDownloadsMetadata)

            val pulledEvents = deviceB.database.events().first()
            assertEquals(1, pulledEvents.size)
            assertEquals("song-hist-1", pulledEvents.first().event.songId)
            assertEquals(4, deviceB.database.getPlayCountByMonthSnapshot("song-hist-1", 2026, 12))
            assertFalse(deviceB.database.songEntity("song-hist-1")!!.isDownloaded)

            // Different UID does not receive any of uid-hist-A's history, play counts, or downloads metadata
            deviceOther.authProvider.signIn("uid-hist-B")
            val otherRes = deviceOther.manager.syncNow()
            assertTrue(otherRes.success)
            assertTrue(deviceOther.database.events().first().isEmpty())
            assertNull(deviceOther.database.getPlayCountByMonthSnapshot("song-hist-1", 2026, 12))
        } finally {
            deviceA.dispose()
            deviceB.dispose()
            deviceOther.dispose()
        }
    }

    @Test
    fun `17_syncing AppLanguageKey for User A restores it on User A second device without affecting User B`() = runBlocking {
        val deviceA1 = DeviceHarness("langA1", initialTimeMs = 1_000_000L)
        val deviceA2 = DeviceHarness("langA2", initialTimeMs = 1_000_000L)
        val deviceB = DeviceHarness("langB", initialTimeMs = 1_000_000L)
        try {
            deviceA1.authProvider.signIn("uid-lang-sync-A")
            deviceA1.dataStore.edit { prefs ->
                prefs[AppLanguageKey] = "hi"
            }
            assertTrue(deviceA1.manager.syncNow().success)

            deviceB.authProvider.signIn("uid-lang-sync-B")
            deviceB.dataStore.edit { prefs ->
                prefs[AppLanguageKey] = "en"
            }
            assertTrue(deviceB.manager.syncNow().success)
            assertEquals("en", deviceB.dataStore.data.first()[AppLanguageKey])

            deviceA2.authProvider.signIn("uid-lang-sync-A")
            assertTrue(deviceA2.manager.syncNow().success)
            assertEquals("hi", deviceA2.dataStore.data.first()[AppLanguageKey])
        } finally {
            deviceA1.dispose()
            deviceA2.dispose()
            deviceB.dispose()
        }
    }
}
