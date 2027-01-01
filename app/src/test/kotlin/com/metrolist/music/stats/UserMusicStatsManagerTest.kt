/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.stats

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.HistoryDuration
import com.metrolist.music.constants.PauseListenHistoryKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.SongEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
import java.time.LocalDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class UserMusicStatsManagerTest {
    private lateinit var context: Context
    private lateinit var database: MusicDatabase
    private lateinit var testDir: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var remoteCalls: CopyOnWriteArrayList<Pair<String, String?>>
    private lateinit var manager: UserMusicStatsManager
    private var currentTimestamp = LocalDateTime.of(2026, 12, 7, 12, 0, 0)

    @Before
    fun setup() {
        runBlocking {
            context = ApplicationProvider.getApplicationContext()
            testDir = File(context.cacheDir, "stats_test_${System.nanoTime()}").apply {
                deleteRecursively()
                mkdirs()
            }
            resetDatabaseFiles()
            database = InternalDatabase.newInstance(context)

            val job = SupervisorJob()
            dataStoreScope = CoroutineScope(Dispatchers.IO + job)
            dataStore = PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { File(testDir, "test_settings.preferences_pb") },
            )

            remoteCalls = CopyOnWriteArrayList()
            manager = UserMusicStatsManager(
                database = database,
                dataStore = dataStore,
                remotePlaybackRegistrar = { songId, cachedUrl ->
                    remoteCalls += songId to cachedUrl
                    Result.success(Unit)
                },
                ioDispatcher = Dispatchers.IO,
                timeProvider = {
                    currentTimestamp.also {
                        currentTimestamp = currentTimestamp.plusSeconds(1)
                    }
                },
            )
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            runCatching { database.close() }
            val job = dataStoreScope.coroutineContext[kotlinx.coroutines.Job]
            job?.cancelAndJoin()
            resetDatabaseFiles()
            testDir.deleteRecursively()
        }
    }

    @Test
    fun `1_history paused during track transition records nothing`() = runBlocking {
        insertSong("song_a", "Track A")
        insertSong("song_b", "Track B")
        dataStore.edit { it[PauseListenHistoryKey] = true }

        manager.onTrackTransition("song_a", "song_b", Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        val manualRecorded = manager.recordPlayEventSuspending("song_a", 30L)

        assertFalse("Manual play event must be blocked while history is paused", manualRecorded)
        assertTrue("No Event rows should be inserted", eventsFor("song_a").isEmpty())
        assertEquals(0L, totalPlayTimeFor("song_a"))
        assertTrue("No remote registration should occur", remoteCalls.isEmpty())
    }

    @Test
    fun `2_history paused during playback stats callback records no local stats or events`() = runBlocking {
        insertSong("song_a", "Track A")
        dataStore.edit { it[PauseListenHistoryKey] = true }

        val outcome = manager.processPlaybackStats(
            sessionKey = session("song_a", realtimeMs = 1_000L, seq = 1L),
            totalPlayTimeMs = 45_000L,
            cachedPlaybackUrl = "https://music.youtube.com/api/stats/playback?v=song_a",
        )

        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.PAUSED, outcome)
        assertTrue("No Event rows should be inserted while paused", eventsFor("song_a").isEmpty())
        assertEquals(0L, totalPlayTimeFor("song_a"))
    }

    @Test
    fun `3_youtube registration blocked while history is paused and enabled when resumed`() = runBlocking {
        insertSong("song_a", "Track A")
        insertSong("song_b", "Track B")
        dataStore.edit { it[PauseListenHistoryKey] = true }

        manager.processPlaybackStats(
            sessionKey = session("song_a", realtimeMs = 1_000L, seq = 1L),
            totalPlayTimeMs = 60_000L,
            cachedPlaybackUrl = "https://music.youtube.com/api/stats/playback?v=song_a",
        )
        assertTrue("YouTube.registerPlayback must not run while history is paused", remoteCalls.isEmpty())

        // Resume history and verify normal recording + remote registration resumes
        dataStore.edit { it[PauseListenHistoryKey] = false }
        val resumedOutcome = manager.processPlaybackStats(
            sessionKey = session("song_b", realtimeMs = 2_000L, seq = 2L),
            totalPlayTimeMs = 52_000L,
            cachedPlaybackUrl = "https://music.youtube.com/api/stats/playback?v=song_b",
        )

        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.RECORDED, resumedOutcome)
        assertEquals(listOf("song_b" to "https://music.youtube.com/api/stats/playback?v=song_b"), remoteCalls)
        assertEquals(1, eventsFor("song_b").size)
        assertEquals(52_000L, eventsFor("song_b").single().playTime)
        assertEquals(52_000L, totalPlayTimeFor("song_b"))
    }

    @Test
    fun `4_one qualifying playback creates exactly one event with accurate duration`() = runBlocking {
        insertSong("song_a", "Track A")
        insertSong("song_b", "Track B")

        manager.onTrackTransition("song_a", "song_b", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        val job = manager.onPlaybackStatsReady(
            sessionKey = session("song_a", realtimeMs = 10_000L, seq = 1L),
            totalPlayTimeMs = 47_500L,
            cachedPlaybackUrl = "https://music.youtube.com/api/stats/playback?v=song_a",
        )
        assertNotNull(job)
        job!!.join()

        val events = eventsFor("song_a")
        assertEquals("One qualifying playback must create exactly one Event", 1, events.size)
        assertEquals(47_500L, events.single().playTime)
        assertEquals(47_500L, totalPlayTimeFor("song_a"))
        assertEquals(1, remoteCalls.size)
    }

    @Test
    fun `5_repeated transition and duplicate stats callbacks do not duplicate`() = runBlocking {
        insertSong("song_a", "Track A")
        insertSong("song_b", "Track B")

        val key = session("song_a", realtimeMs = 10_000L, seq = 1L)
        repeat(4) {
            manager.onTrackTransition("song_a", "song_b", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
        val first = manager.processPlaybackStats(key, 40_000L, "https://example.test/a")
        repeat(3) {
            manager.onTrackTransition("song_a", "song_b", Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        }
        val duplicate = manager.processPlaybackStats(key, 40_000L, "https://example.test/a")
        val asyncDuplicateJob = manager.onPlaybackStatsReady(key, 40_000L, "https://example.test/a")

        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.RECORDED, first)
        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.DUPLICATE_SESSION, duplicate)
        assertNull("Duplicate onPlaybackStatsReady should be dropped synchronously", asyncDuplicateJob)
        assertEquals(1, eventsFor("song_a").size)
        assertEquals(40_000L, totalPlayTimeFor("song_a"))
        assertEquals(1, remoteCalls.size)
    }

    @Test
    fun `6_both callback execution orders produce exactly one event`() = runBlocking {
        insertSong("song_order_1", "Order 1")
        insertSong("song_order_2", "Order 2")
        insertSong("song_next", "Next")

        // Order A: onTrackTransition THEN onPlaybackStatsReady
        manager.onTrackTransition("song_order_1", "song_next", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        val orderA = manager.processPlaybackStats(
            sessionKey = session("song_order_1", realtimeMs = 100L, seq = 1L),
            totalPlayTimeMs = 35_000L,
            cachedPlaybackUrl = "https://example.test/1",
        )

        // Order B: onPlaybackStatsReady THEN onTrackTransition
        val orderB = manager.processPlaybackStats(
            sessionKey = session("song_order_2", realtimeMs = 200L, seq = 2L),
            totalPlayTimeMs = 42_000L,
            cachedPlaybackUrl = "https://example.test/2",
        )
        manager.onTrackTransition("song_order_2", "song_next", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)

        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.RECORDED, orderA)
        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.RECORDED, orderB)
        assertEquals(1, eventsFor("song_order_1").size)
        assertEquals(35_000L, eventsFor("song_order_1").single().playTime)
        assertEquals(1, eventsFor("song_order_2").size)
        assertEquals(42_000L, eventsFor("song_order_2").single().playTime)
        assertEquals(2, remoteCalls.size)
    }

    @Test
    fun `7_playback below threshold creates no event and skipped tracks do not count as 30s`() = runBlocking {
        insertSong("song_skip", "Skipped Song")
        insertSong("song_custom", "Custom Threshold Song")

        // Quick 4s skip with default 30s threshold
        manager.onTrackTransition("song_skip", "song_custom", Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        val shortOutcome = manager.processPlaybackStats(
            sessionKey = session("song_skip", realtimeMs = 1_000L, seq = 1L),
            totalPlayTimeMs = 4_000L,
        )
        // Just below 30s threshold (29,999ms)
        val nearThresholdOutcome = manager.processPlaybackStats(
            sessionKey = session("song_skip", realtimeMs = 2_000L, seq = 2L),
            totalPlayTimeMs = 29_999L,
        )

        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.BELOW_THRESHOLD, shortOutcome)
        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.BELOW_THRESHOLD, nearThresholdOutcome)
        assertTrue(eventsFor("song_skip").isEmpty())
        assertEquals(0L, totalPlayTimeFor("song_skip"))

        // Custom 45s threshold configured by user
        dataStore.edit { it[HistoryDuration] = 45f }
        val customOutcome = manager.processPlaybackStats(
            sessionKey = session("song_custom", realtimeMs = 3_000L, seq = 3L),
            totalPlayTimeMs = 40_000L,
        )
        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.BELOW_THRESHOLD, customOutcome)
        assertTrue(eventsFor("song_custom").isEmpty())
        assertTrue(remoteCalls.isEmpty())
    }

    @Test
    fun `8_next song records normally after skipped or recorded previous song`() = runBlocking {
        insertSong("song_1", "Song 1")
        insertSong("song_2", "Song 2")
        insertSong("song_3", "Song 3")

        // Song 1 skipped at 3s -> no event
        manager.onTrackTransition("song_1", "song_2", Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertEquals(
            UserMusicStatsManager.PlaybackRecordOutcome.BELOW_THRESHOLD,
            manager.processPlaybackStats(session("song_1", 100L, 1L), 3_000L),
        )

        // Song 2 played for 31s -> 1 event
        manager.onTrackTransition("song_2", "song_3", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(
            UserMusicStatsManager.PlaybackRecordOutcome.RECORDED,
            manager.processPlaybackStats(session("song_2", 200L, 2L), 31_000L, "https://example.test/2"),
        )

        // Song 3 played for 65s -> 1 event
        assertEquals(
            UserMusicStatsManager.PlaybackRecordOutcome.RECORDED,
            manager.processPlaybackStats(session("song_3", 300L, 3L), 65_000L, "https://example.test/3"),
        )

        assertTrue(eventsFor("song_1").isEmpty())
        assertEquals(1, eventsFor("song_2").size)
        assertEquals(31_000L, totalPlayTimeFor("song_2"))
        assertEquals(1, eventsFor("song_3").size)
        assertEquals(65_000L, totalPlayTimeFor("song_3"))
        assertEquals(listOf("song_2" to "https://example.test/2", "song_3" to "https://example.test/3"), remoteCalls)
    }

    @Test
    fun `9_replaying the same song creates a new legitimate event`() = runBlocking {
        insertSong("song_repeat", "Replay Song")

        val play1 = manager.processPlaybackStats(
            sessionKey = session("song_repeat", realtimeMs = 1_000L, windowIndex = 0, seq = 1L),
            totalPlayTimeMs = 45_000L,
            cachedPlaybackUrl = "https://example.test/r1",
        )
        manager.onTrackTransition("song_repeat", "song_repeat", Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        val play2 = manager.processPlaybackStats(
            sessionKey = session("song_repeat", realtimeMs = 50_000L, windowIndex = 0, seq = 2L),
            totalPlayTimeMs = 55_000L,
            cachedPlaybackUrl = "https://example.test/r2",
        )

        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.RECORDED, play1)
        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.RECORDED, play2)

        val events = eventsFor("song_repeat").sortedBy { it.playTime }
        assertEquals("Replaying the same song must create two separate events", 2, events.size)
        assertEquals(listOf(45_000L, 55_000L), events.map { it.playTime })
        assertEquals(100_000L, totalPlayTimeFor("song_repeat"))
        assertEquals(2, remoteCalls.size)
    }

    @Test
    fun `10_existing history remains unchanged when history is paused and resumed`() = runBlocking {
        insertSong("song_old", "Existing Track", initialTotalPlayTime = 80_000L)
        insertSong("song_new", "Paused Track")
        insertSong("song_after", "Resumed Track")

        val existingTimestamp = LocalDateTime.of(2026, 12, 1, 9, 30, 0)
        withContext(Dispatchers.IO) {
            database.insert(
                Event(
                    songId = "song_old",
                    timestamp = existingTimestamp,
                    playTime = 80_000L,
                ),
            )
        }
        val beforeEvents = allEvents()

        // Enable pause listen history
        dataStore.edit { it[PauseListenHistoryKey] = true }

        // Attempt multiple recording paths while paused
        manager.onTrackTransition("song_old", "song_new", Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        manager.processPlaybackStats(session("song_old", 1_000L, 1L), 40_000L, "https://example.test/old")
        manager.processPlaybackStats(session("song_new", 2_000L, 2L), 50_000L, "https://example.test/new")
        manager.recordPlayEventSuspending("song_new", 30L)

        // Existing events & play time must remain completely unchanged
        assertEquals(beforeEvents, allEvents())
        assertEquals(80_000L, totalPlayTimeFor("song_old"))
        assertEquals(0L, totalPlayTimeFor("song_new"))
        assertTrue(remoteCalls.isEmpty())

        // Resume history and verify new song records alongside preserved history
        dataStore.edit { it[PauseListenHistoryKey] = false }
        manager.processPlaybackStats(session("song_after", 3_000L, 3L), 36_000L, "https://example.test/after")

        assertEquals(2, allEvents().size)
        assertEquals(80_000L, totalPlayTimeFor("song_old"))
        assertEquals(36_000L, totalPlayTimeFor("song_after"))
        assertEquals(listOf("song_after" to "https://example.test/after"), remoteCalls)
    }

    @Test
    fun `concurrent callbacks for same session are deduplicated without race conditions`() = runBlocking {
        insertSong("song_race", "Concurrent Song")
        val remoteCount = AtomicInteger(0)
        val raceManager = UserMusicStatsManager(
            database = database,
            dataStore = dataStore,
            remotePlaybackRegistrar = { _, _ ->
                remoteCount.incrementAndGet()
                Result.success(Unit)
            },
            ioDispatcher = Dispatchers.IO,
        )

        val key = session("song_race", realtimeMs = 9_999L, seq = 42L)
        val outcomes = (1..12).map {
            async(Dispatchers.Default) {
                raceManager.processPlaybackStats(key, 44_000L, "https://example.test/race")
            }
        }.awaitAll()

        assertEquals(1, outcomes.count { it == UserMusicStatsManager.PlaybackRecordOutcome.RECORDED })
        assertEquals(11, outcomes.count { it == UserMusicStatsManager.PlaybackRecordOutcome.DUPLICATE_SESSION })
        assertEquals(1, eventsFor("song_race").size)
        assertEquals(44_000L, totalPlayTimeFor("song_race"))
        assertEquals(1, remoteCount.get())
    }

    @Test
    fun `local audio records locally without calling YouTube remote registration`() = runBlocking {
        val localId = "local_audio_12345"
        insertSong(localId, "Local FLAC", isLocal = true)

        val outcome = manager.processPlaybackStats(
            sessionKey = session(localId, realtimeMs = 5_000L, seq = 7L),
            totalPlayTimeMs = 60_000L,
            cachedPlaybackUrl = null,
        )

        assertEquals(UserMusicStatsManager.PlaybackRecordOutcome.RECORDED, outcome)
        assertEquals(1, eventsFor(localId).size)
        assertEquals(60_000L, totalPlayTimeFor(localId))
        assertTrue("Local files must not call YouTube.registerPlayback", remoteCalls.isEmpty())
    }

    private fun session(
        songId: String,
        realtimeMs: Long,
        seq: Long?,
        windowIndex: Int = 0,
    ) = UserMusicStatsManager.PlaybackSessionKey(
        songId = songId,
        sessionStartRealtimeMs = realtimeMs,
        windowIndex = windowIndex,
        windowSequenceNumber = seq,
    )

    private suspend fun insertSong(
        id: String,
        title: String,
        initialTotalPlayTime: Long = 0L,
        isLocal: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        database.insert(
            SongEntity(
                id = id,
                title = title,
                totalPlayTime = initialTotalPlayTime,
                isLocal = isLocal,
            ),
        )
    }

    private suspend fun eventsFor(songId: String): List<Event> =
        allEvents().filter { it.songId == songId }

    private suspend fun allEvents(): List<Event> =
        withContext(Dispatchers.IO) {
            database.events().first().map { it.event }
        }

    private suspend fun totalPlayTimeFor(songId: String): Long =
        withContext(Dispatchers.IO) {
            database.getTotalPlayTimeForSong(songId) ?: 0L
        }

    private fun resetDatabaseFiles() {
        val dbFile = context.getDatabasePath(InternalDatabase.DB_NAME)
        dbFile.parentFile?.mkdirs()
        listOf(
            dbFile,
            File("${dbFile.absolutePath}-wal"),
            File("${dbFile.absolutePath}-shm"),
        ).forEach { it.delete() }
    }
}
