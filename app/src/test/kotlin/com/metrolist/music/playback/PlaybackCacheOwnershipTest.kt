/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.WritableDownloadIndex
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class PlaybackCacheOwnershipTest {

    private class MemoryBytesDataSource(
        private val payloadById: (String) -> ByteArray,
        private val onOpenCallback: ((String) -> Unit)? = null,
    ) : BaseDataSource(/* isNetwork = */ true) {
        private var currentBytes: ByteArray = ByteArray(0)
        private var readPos: Int = 0
        private var currentUri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            val key = dataSpec.key ?: dataSpec.uri.toString()
            onOpenCallback?.invoke(key)
            currentBytes = payloadById(key)
            readPos = dataSpec.position.toInt().coerceAtLeast(0).coerceAtMost(currentBytes.size)
            currentUri = dataSpec.uri
            transferStarted(dataSpec)
            return (currentBytes.size - readPos).toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (readPos >= currentBytes.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, currentBytes.size - readPos)
            System.arraycopy(currentBytes, readPos, buffer, offset, count)
            readPos += count
            bytesTransferred(count)
            return count
        }

        override fun getUri(): Uri? = currentUri

        override fun close() {
            if (currentUri != null) {
                currentUri = null
                transferEnded()
            }
        }
    }

    private lateinit var testRoot: File
    private lateinit var filesDir: File
    private lateinit var dbDir: File
    private lateinit var testContext: Context
    private lateinit var database: MusicDatabase
    private lateinit var databaseProvider: StandaloneDatabaseProvider
    private lateinit var downloadCache: SimpleCache
    private lateinit var playerCache: SimpleCache
    private lateinit var downloadUtil: DownloadUtil

    @Before
    fun setup() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        testRoot = Files.createTempDirectory("playback_cache_iso").toFile()
        filesDir = File(testRoot, "f").apply { mkdirs() }
        dbDir = File(testRoot, "d").apply { mkdirs() }
        testContext = object : ContextWrapper(baseContext) {
            private val dirFiles = filesDir
            private val dirDb = dbDir
            override fun getFilesDir(): File = dirFiles
            override fun getDatabasePath(name: String): File = File(dirDb, name)
            override fun getApplicationContext(): Context = this
        }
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
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching { downloadUtil.release() }
            runCatching { downloadCache.release() }
            runCatching { playerCache.release() }
            runCatching { databaseProvider.close() }
            runCatching { database.close() }
            runCatching { Shadows.shadowOf(Looper.getMainLooper()).idle() }
            testRoot.deleteRecursively()
        }
    }

    private fun buildInternalDb(): InternalDatabase =
        Room.databaseBuilder(testContext, InternalDatabase::class.java, InternalDatabase.DB_NAME)
            .allowMainThreadQueries()
            .build()

    private fun readFully(factory: DataSource.Factory, mediaId: String): ByteArray {
        val ds = factory.createDataSource()
        val spec = DataSpec.Builder()
            .setUri("https://example.com/$mediaId".toUri())
            .setKey(mediaId)
            .build()
        ds.open(spec)
        return try {
            val out = mutableListOf<Byte>()
            val buf = ByteArray(1024)
            while (true) {
                val read = ds.read(buf, 0, buf.size)
                if (read == C.RESULT_END_OF_INPUT) break
                for (i in 0 until read) out.add(buf[i])
            }
            out.toByteArray()
        } finally {
            ds.close()
        }
    }

    private fun seedPlayerCacheRawKey(cacheKey: String, mediaId: String, payload: ByteArray) {
        val upstream = DataSource.Factory { MemoryBytesDataSource({ payload }) }
        val writer = CacheDataSource.Factory()
            .setCache(playerCache)
            .setCacheKeyFactory { cacheKey }
            .setUpstreamDataSourceFactory(upstream)
        readFully(writer, mediaId)
    }

    private fun seedDownloadCacheEntry(songId: String, payload: ByteArray) {
        val upstream = DataSource.Factory { MemoryBytesDataSource({ payload }) }
        val writer = CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(upstream)
        readFully(writer, songId)

        val index = downloadUtil.downloadManager.downloadIndex as WritableDownloadIndex
        val request = DownloadRequest.Builder(songId, "https://example.com/$songId".toUri()).build()
        val progress = DownloadProgress().apply {
            bytesDownloaded = payload.size.toLong()
            percentDownloaded = 100f
        }
        index.putDownload(
            Download(
                request,
                Download.STATE_COMPLETED,
                100L,
                200L,
                payload.size.toLong(),
                Download.STOP_REASON_NONE,
                Download.FAILURE_REASON_NONE,
                progress,
            ),
        )
    }

    @Test
    fun `playerCache and downloadCache hits are isolated per UID and restored when switching back to User A`() {
        val userAPlayerBytes = "USER_A_PLAYER_BYTES_1234567890".toByteArray()
        val userADownloadBytes = "USER_A_DOWNLOAD_BYTES_1234567890".toByteArray()
        val userBUpstreamBytes = "USER_B_UPSTREAM_BYTES_0987654321".toByteArray()

        seedPlayerCacheRawKey(playerCacheKey("uid-a", "song-player-1"), "song-player-1", userAPlayerBytes)
        seedDownloadCacheEntry("song-dl-1", userADownloadBytes)

        downloadUtil.setActiveUserSession("uid-a", setOf("song-dl-1"), allowLegacyPlayerCacheFallback = false)

        val upstreamOpens = AtomicInteger(0)
        val currentUpstreamPayload = userBUpstreamBytes
        val playbackFactory = downloadUtil.createPlaybackCacheDataSourceFactory(
            upstreamDataSourceFactory = DataSource.Factory {
                MemoryBytesDataSource(
                    payloadById = { currentUpstreamPayload },
                    onOpenCallback = { upstreamOpens.incrementAndGet() },
                )
            },
        )

        // User A gets cache hits for both playerCache and downloadCache without hitting upstream
        assertTrue(downloadUtil.isPlayerCacheCached("song-player-1", 0L, userAPlayerBytes.size.toLong()))
        assertTrue(downloadUtil.isDownloadOwnedByCurrentUser("song-dl-1"))
        assertArrayEquals(userAPlayerBytes, readFully(playbackFactory, "song-player-1"))
        assertArrayEquals(userADownloadBytes, readFully(playbackFactory, "song-dl-1"))
        assertEquals(0, upstreamOpens.get())

        // Switch to User B -> User B cannot see or read User A's playerCache or downloadCache
        downloadUtil.setActiveUserSession("uid-b", emptySet(), allowLegacyPlayerCacheFallback = false)
        assertFalse(downloadUtil.isPlayerCacheCached("song-player-1"))
        assertFalse(downloadUtil.isDownloadOwnedByCurrentUser("song-dl-1"))
        assertTrue(downloadUtil.extractOwnedPlayerCacheSongIds(playerCache.keys).isEmpty())
        assertTrue(downloadUtil.downloads.value.isEmpty())

        assertArrayEquals(userBUpstreamBytes, readFully(playbackFactory, "song-player-1"))
        assertArrayEquals(userBUpstreamBytes, readFully(playbackFactory, "song-dl-1"))
        assertEquals(2, upstreamOpens.get())

        // Signed out -> bypasses caches completely
        downloadUtil.setActiveUserSession(null, emptySet(), allowLegacyPlayerCacheFallback = false)
        assertFalse(downloadUtil.isPlayerCacheCached("song-player-1"))
        assertArrayEquals(userBUpstreamBytes, readFully(playbackFactory, "song-player-1"))
        assertEquals(3, upstreamOpens.get())

        // Switch back to User A -> original cache visibility & hits are restored
        downloadUtil.setActiveUserSession("uid-a", setOf("song-dl-1"), allowLegacyPlayerCacheFallback = false)
        assertTrue(downloadUtil.isPlayerCacheCached("song-player-1", 0L, userAPlayerBytes.size.toLong()))
        assertTrue(downloadUtil.isDownloadOwnedByCurrentUser("song-dl-1"))
        assertArrayEquals(userAPlayerBytes, readFully(playbackFactory, "song-player-1"))
        assertArrayEquals(userADownloadBytes, readFully(playbackFactory, "song-dl-1"))
        assertEquals(3, upstreamOpens.get())
    }

    @Test
    fun `User B clearing playerCache or releasing download does not delete User A cache or mutate User B DB`() = runBlocking {
        val userABytes = "USER_A_PROTECTED_CACHE_DATA".toByteArray()
        val userBBytes = "USER_B_OWN_CACHE_DATA".toByteArray()

        seedPlayerCacheRawKey(playerCacheKey("uid-a", "shared-track"), "shared-track", userABytes)
        seedPlayerCacheRawKey(playerCacheKey("uid-b", "user-b-track"), "user-b-track", userBBytes)
        seedDownloadCacheEntry("shared-dl", userABytes)

        val ownedByProfiles = mutableMapOf(
            "uid-a" to setOf("shared-dl"),
            "uid-b" to emptySet(),
        )
        downloadUtil.setOwnedDownloadsPersistenceHandler(
            onChanged = { uid, ids -> ownedByProfiles[uid] = ids },
            isOwnedByOtherProfile = { currentUid, songId ->
                ownedByProfiles.any { (uid, ids) -> uid != currentUid && songId in ids }
            },
        )

        // Activate User B and attempt cache clear + download release on User A's IDs
        downloadUtil.setActiveUserSession("uid-b", emptySet(), allowLegacyPlayerCacheFallback = false)
        database.insert(
            SongEntity(
                id = "shared-dl",
                title = "Shared Title",
                isDownloaded = false,
                dateDownload = null,
            ),
        )

        assertTrue(downloadUtil.isDownloadOwnedByOtherProfile("shared-dl"))
        assertFalse(downloadUtil.releaseDownloadOwnership("shared-dl"))
        downloadUtil.removePlayerCacheForCurrentUser("shared-track")
        downloadUtil.clearPlayerCacheForCurrentUser()

        // Allow dbWriteDispatcher coroutines to flush
        delay(kotlin.time.Duration.parse("100ms"))

        // User B's song metadata stays untouched (not marked downloaded)
        val userBSong = database.songEntity("shared-dl")
        assertFalse(userBSong!!.isDownloaded)
        assertNull(userBSong.dateDownload)

        // User B's own track was cleared, while User A's playerCache & downloadCache remain intact
        assertFalse(downloadUtil.isPlayerCacheCached("user-b-track"))
        downloadUtil.setActiveUserSession("uid-a", setOf("shared-dl"), allowLegacyPlayerCacheFallback = false)
        assertTrue(downloadUtil.isPlayerCacheCached("shared-track", 0L, userABytes.size.toLong()))
        assertTrue(downloadCache.isCached("shared-dl", 0L, userABytes.size.toLong()))
    }

    @Test
    fun `legacy unprefixed playerCache fallback is scoped exclusively to legacy owner UID`() {
        val legacyBytes = "LEGACY_SINGLE_USER_CACHE_BYTES".toByteArray()
        val userBUpstreamBytes = "USER_B_FRESH_STREAM_BYTES".toByteArray()

        seedPlayerCacheRawKey("legacy-track", "legacy-track", legacyBytes)

        val upstreamOpens = AtomicInteger(0)
        val playbackFactory = downloadUtil.createPlaybackCacheDataSourceFactory(
            upstreamDataSourceFactory = DataSource.Factory {
                MemoryBytesDataSource(
                    payloadById = { userBUpstreamBytes },
                    onOpenCallback = { upstreamOpens.incrementAndGet() },
                )
            },
        )

        // Legacy owner UID can read pre-existing unprefixed cache
        downloadUtil.setActiveUserSession("uid-legacy-owner", emptySet(), allowLegacyPlayerCacheFallback = true)
        assertTrue(downloadUtil.isPlayerCacheCached("legacy-track", 0L, legacyBytes.size.toLong()))
        assertArrayEquals(legacyBytes, readFully(playbackFactory, "legacy-track"))
        assertEquals(0, upstreamOpens.get())

        // Different Google account cannot access legacy unprefixed cache
        downloadUtil.setActiveUserSession("uid-other", emptySet(), allowLegacyPlayerCacheFallback = false)
        assertFalse(downloadUtil.isPlayerCacheCached("legacy-track"))
        assertTrue(downloadUtil.extractOwnedPlayerCacheSongIds(playerCache.keys).isEmpty())
        assertArrayEquals(userBUpstreamBytes, readFully(playbackFactory, "legacy-track"))
        assertEquals(1, upstreamOpens.get())
    }
}
