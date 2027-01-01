/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.stats

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.buildYearlyStatsChips
import com.metrolist.music.constants.statToPeriod
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.ui.screens.OptionStats
import com.metrolist.music.ui.screens.wrapped.PlaylistCreationState
import com.metrolist.music.ui.screens.wrapped.WrappedConstants
import com.metrolist.music.ui.screens.wrapped.WrappedManager
import com.metrolist.music.ui.screens.wrapped.WrappedScreenType
import kotlinx.coroutines.Dispatchers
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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class WrappedAndYearlyStatsTest {
    private lateinit var context: Context
    private lateinit var database: MusicDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        resetDatabaseFiles()
        database = InternalDatabase.newInstance(context)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        resetDatabaseFiles()
    }

    @Test
    fun `current year calculation derives dynamic year across 2025 2026 and future years`() {
        assertEquals(2025, WrappedConstants.resolveWrappedYear(LocalDate.of(2025, 12, 15)))
        assertEquals(2025, WrappedConstants.resolveWrappedYear(LocalDate.of(2026, 1, 1)))
        assertEquals(2025, WrappedConstants.resolveWrappedYear(LocalDate.of(2026, 1, 31)))
        assertEquals(2026, WrappedConstants.resolveWrappedYear(LocalDate.of(2026, 2, 1)))
        assertEquals(2026, WrappedConstants.resolveWrappedYear(LocalDate.of(2026, 12, 8)))
        assertEquals(2026, WrappedConstants.resolveWrappedYear(LocalDate.of(2026, 12, 31)))
        assertEquals(2026, WrappedConstants.resolveWrappedYear(LocalDate.of(2027, 1, 15)))
        assertEquals(2027, WrappedConstants.resolveWrappedYear(LocalDate.of(2027, 12, 20)))
        assertEquals("Sargam 2026", WrappedConstants.playlistName(2026))
        assertEquals("Sargam 2027", WrappedConstants.playlistName(2027))

        val kolkataClock = Clock.fixed(Instant.parse("2026-12-31T20:00:00Z"), ZoneId.of("Asia/Kolkata"))
        // 2026-12-31T20:00:00Z is 2027-01-01T01:30:00+05:30 in Asia/Kolkata -> Jan 1 wraps 2026
        assertEquals(2026, WrappedConstants.resolveWrappedYear(kolkataClock))

        val utcClock = Clock.fixed(Instant.parse("2027-02-01T00:00:00Z"), ZoneOffset.UTC)
        assertEquals(2027, WrappedConstants.resolveWrappedYear(utcClock))
    }

    @Test
    fun `home wrapped card visibility respects dynamic season and per-year seen tracking`() {
        // Legacy 2025 seen flag must not suppress 2026 Wrapped in December 2026
        assertTrue(
            WrappedConstants.shouldShowWrappedCard(
                date = LocalDate.of(2026, 12, 8),
                showWrappedPref = false,
                seenYear = null,
                legacySeen = true,
            ),
        )
        // Dismissing 2026 Wrapped hides auto card in Dec 2026 and Jan 2027 unless preference forced on
        assertFalse(
            WrappedConstants.shouldShowWrappedCard(
                date = LocalDate.of(2026, 12, 15),
                showWrappedPref = false,
                seenYear = 2026,
                legacySeen = true,
            ),
        )
        assertFalse(
            WrappedConstants.shouldShowWrappedCard(
                date = LocalDate.of(2027, 1, 10),
                showWrappedPref = false,
                seenYear = 2026,
                legacySeen = true,
            ),
        )
        assertTrue(
            WrappedConstants.shouldShowWrappedCard(
                date = LocalDate.of(2026, 12, 15),
                showWrappedPref = true,
                seenYear = 2026,
                legacySeen = true,
            ),
        )
        // New year 2027 Wrapped appears again in Dec 2027 even though 2026 was seen
        assertTrue(
            WrappedConstants.shouldShowWrappedCard(
                date = LocalDate.of(2027, 12, 5),
                showWrappedPref = false,
                seenYear = 2026,
                legacySeen = true,
            ),
        )
    }

    @Test
    fun `previous year statistics and yearly chip ranges exclude adjacent years cleanly`() = runBlocking {
        insertSong("s_2025", "Song 2025", thumbnailUrl = "https://img/2025.jpg")
        insertSong("s_2026", "Song 2026", thumbnailUrl = "https://img/2026.jpg")
        insertEvent("s_2025", LocalDateTime.of(2025, 6, 15, 14, 0, 0), 180_000L)
        insertEvent("s_2025", LocalDateTime.of(2025, 12, 31, 23, 59, 59, 999_000_000), 120_000L)
        insertEvent("s_2026", LocalDateTime.of(2026, 1, 1, 0, 0, 0, 0), 240_000L)

        // Yearly stats chips on Dec 8 2026 at 10:53:22 when first event is Dec 31 2025 23:59:59
        val now = LocalDateTime.of(2026, 12, 8, 10, 53, 22)
        val firstEvent = withContext(Dispatchers.IO) { database.firstEvent().first() }
        val chips = buildYearlyStatsChips(now, firstEvent?.event?.timestamp)
        assertEquals(listOf(0 to "2026", 1 to "2025"), chips)

        // Chip 1 (2025): [2025-01-01 00:00:00.000, 2025-12-31 23:59:59.999]
        val from2025 = statToPeriod(OptionStats.YEARS, 1, now)
        val to2025 = statToPeriod(OptionStats.YEARS, 0, now).minusNanos(1_000_000)
        assertEquals(LocalDateTime.of(2025, 1, 1, 0, 0, 0, 0), from2025)
        assertEquals(LocalDateTime.of(2025, 12, 31, 23, 59, 59, 999_000_000), to2025)

        val stats2025 = withContext(Dispatchers.IO) {
            database.mostPlayedSongsStats(from2025, limit = -1, toTimeStamp = to2025).first()
        }
        assertEquals(listOf("s_2025"), stats2025.map { it.id })
        assertEquals(300_000L, stats2025.single().timeListened)

        // Wrapped for 2025 (viewed in Jan 2026) and for 2026 (viewed in Dec 2026)
        val jan2026Manager = createManager(Instant.parse("2026-01-10T12:00:00Z"))
        jan2026Manager.prepare()
        assertEquals(2025, jan2026Manager.state.value.year)
        assertEquals(5L, jan2026Manager.state.value.totalMinutes)
        assertEquals(listOf("s_2025"), jan2026Manager.state.value.topSongs.map { it.id })

        val dec2026Manager = createManager(Instant.parse("2026-12-08T10:53:22Z"))
        dec2026Manager.prepare()
        assertEquals(2026, dec2026Manager.state.value.year)
        assertEquals(4L, dec2026Manager.state.value.totalMinutes)
        assertEquals(listOf("s_2026"), dec2026Manager.state.value.topSongs.map { it.id })
    }

    @Test
    fun `january 1 and december 31 boundaries are included with exact millisecond precision`() = runBlocking {
        insertSong("s_before", "Before Year", thumbnailUrl = "https://img/b")
        insertSong("s_jan1", "Midnight Jan 1", thumbnailUrl = "https://img/j1")
        insertSong("s_dec31", "Last Second Dec 31", thumbnailUrl = "https://img/d31")
        insertSong("s_after", "Next Year Midnight", thumbnailUrl = "https://img/a")

        insertEvent("s_before", LocalDateTime.of(2025, 12, 31, 23, 59, 59, 999_000_000), 120_000L)
        insertEvent("s_jan1", LocalDateTime.of(2026, 1, 1, 0, 0, 0, 0), 180_000L)
        insertEvent("s_dec31", LocalDateTime.of(2026, 12, 31, 23, 59, 59, 999_000_000), 240_000L)
        insertEvent("s_after", LocalDateTime.of(2027, 1, 1, 0, 0, 0, 0), 300_000L)

        val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))
        manager.prepare(year = 2026)

        val state = manager.state.value
        assertEquals(2, state.uniqueSongCount)
        assertEquals(7L, state.totalMinutes) // 180s + 240s = 420s = 7m
        assertEquals(listOf("s_dec31", "s_jan1"), state.topSongs.map { it.id })
    }

    @Test
    fun `zero listening history completes safely with empty state`() = runBlocking {
        val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))
        manager.prepare()

        val state = manager.state.value
        assertTrue(state.isDataReady)
        assertEquals(2026, state.year)
        assertEquals(0L, state.totalMinutes)
        assertEquals(0, state.uniqueSongCount)
        assertEquals(0, state.uniqueArtistCount)
        assertEquals(0, state.totalAlbums)
        assertTrue(state.topSongs.isEmpty())
        assertTrue(state.topArtists.isEmpty())
        assertTrue(state.top5Albums.isEmpty())
        assertNull(state.topAlbum)
        assertTrue(state.trackMap.isEmpty())

        // Attempting playlist creation with zero songs should stay Idle without crashing
        manager.createPlaylist("wrapped_playlistv1")
        withContext(Dispatchers.IO) { kotlinx.coroutines.delay(150L) }
        assertEquals(PlaylistCreationState.Idle, manager.state.value.playlistCreationState)
    }

    @Test
    fun `createPlaylist creates dynamic year playlist using only selected year songs`() = runBlocking {
        insertSong("s_2025", "Old Song", thumbnailUrl = "https://img/2025")
        insertSong("s_2026", "Current Song", thumbnailUrl = "https://img/2026")
        insertEvent("s_2025", LocalDateTime.of(2025, 11, 1, 12, 0), 300_000L)
        insertEvent("s_2026", LocalDateTime.of(2026, 9, 1, 12, 0), 240_000L)

        val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))
        manager.prepare(year = 2026)
        manager.createPlaylist("wrapped_playlistv1")

        // Wait briefly for IO coroutine to finish creating playlist
        var createdState: PlaylistCreationState = manager.state.value.playlistCreationState
        repeat(20) {
            if (createdState == PlaylistCreationState.Success) return@repeat
            withContext(Dispatchers.IO) { kotlinx.coroutines.delay(50L) }
            createdState = manager.state.value.playlistCreationState
        }
        assertEquals(PlaylistCreationState.Success, createdState)

        val playlists = withContext(Dispatchers.IO) { database.playlistsByNameAsc().first() }
        val wrappedPlaylist = playlists.find { it.playlist.name == "Sargam 2026" }
        assertNotNull("Expected playlist named 'Sargam 2026'", wrappedPlaylist)
        val playlistSongs = withContext(Dispatchers.IO) { database.playlistSongs(wrappedPlaylist!!.id).first() }
        assertEquals(listOf("s_2026"), playlistSongs.map { it.song.id })
    }

    @Test
    fun `sparse song counts 1 3 5 and fewer than 10 do not crash generatePlaylistMap`() = runBlocking {
        for (count in listOf(1, 3, 5, 7)) {
            resetDatabaseFiles()
            runCatching { database.close() }
            database = InternalDatabase.newInstance(context)

            for (i in 1..count) {
                val songId = "song_$i"
                insertSong(songId, "Song $i", thumbnailUrl = "https://img/$i")
                insertEvent(songId, LocalDateTime.of(2026, 5, i, 12, 0, 0), (100 - i) * 60_000L)
            }

            val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))
            manager.prepare(year = 2026)

            val state = manager.state.value
            assertTrue("Count=$count should mark data ready", state.isDataReady)
            assertEquals(count, state.uniqueSongCount)
            assertEquals(count, state.topSongs.size)
            assertEquals("song_1", state.topSongs.first().id)
            assertNotNull(state.trackMap[WrappedScreenType.Welcome])
            assertEquals("song_1", state.trackMap[WrappedScreenType.TopSongReveal])
            assertNotNull(state.trackMap[WrappedScreenType.Playlist])
            assertEquals("2-p9DM2Xvsc", state.trackMap[WrappedScreenType.Conclusion])
        }
    }

    @Test
    fun `empty artist and album lists with missing song metadata do not crash`() = runBlocking {
        // Songs without artist map, without album map, and with null thumbnailUrl
        insertSong("local_1", "Local Track 1", thumbnailUrl = null, isLocal = true)
        insertSong("local_2", "Local Track 2", thumbnailUrl = null, isLocal = true)
        insertEvent("local_1", LocalDateTime.of(2026, 7, 1, 10, 0, 0), 180_000L)
        insertEvent("local_2", LocalDateTime.of(2026, 7, 2, 10, 0, 0), 120_000L)

        val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))
        manager.prepare(year = 2026)

        val state = manager.state.value
        assertTrue(state.isDataReady)
        assertEquals(2, state.uniqueSongCount)
        assertEquals(0, state.uniqueArtistCount)
        assertEquals(0, state.totalAlbums)
        assertTrue(state.topArtists.isEmpty())
        assertTrue(state.top5Albums.isEmpty())
        assertNull(state.topAlbum)
        assertNull(state.topSongs.first().thumbnailUrl)
        assertEquals("local_1", state.trackMap[WrappedScreenType.TopArtistReveal])
        assertEquals("local_1", state.trackMap[WrappedScreenType.TopAlbumReveal])
    }

    @Test
    fun `deleted song metadata is cleanly excluded without stale counts or crashes`() = runBlocking {
        val songKept = SongEntity(id = "kept", title = "Kept Song", thumbnailUrl = "https://img/kept")
        val songDeleted = SongEntity(id = "deleted", title = "Deleted Song", thumbnailUrl = "https://img/deleted")
        withContext(Dispatchers.IO) {
            database.insert(songKept)
            database.insert(songDeleted)
        }
        insertEvent("kept", LocalDateTime.of(2026, 3, 1, 10, 0, 0), 120_000L)
        insertEvent("deleted", LocalDateTime.of(2026, 3, 2, 10, 0, 0), 300_000L)

        withContext(Dispatchers.IO) {
            database.delete(songDeleted)
        }

        val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))
        manager.prepare(year = 2026)

        val state = manager.state.value
        assertTrue(state.isDataReady)
        assertEquals(1, state.uniqueSongCount)
        assertEquals(2L, state.totalMinutes)
        assertEquals(listOf("kept"), state.topSongs.map { it.id })
    }

    @Test
    fun `top songs artists and albums maintain descending play-time ordering`() = runBlocking {
        withContext(Dispatchers.IO) {
            database.insert(ArtistEntity(id = "art_low", name = "Low Artist"))
            database.insert(ArtistEntity(id = "art_high", name = "High Artist"))
            database.insert(AlbumEntity(id = "alb_low", title = "Low Album", songCount = 1, duration = 200))
            database.insert(AlbumEntity(id = "alb_high", title = "High Album", songCount = 1, duration = 200))
        }
        insertSong("s_mid", "Mid Song", thumbnailUrl = "https://img/mid", albumId = "alb_low")
        insertSong("s_high", "High Song", thumbnailUrl = "https://img/high", albumId = "alb_high")
        insertSong("s_low", "Low Song", thumbnailUrl = "https://img/low", albumId = "alb_low")
        insertSong("s_high_2", "High Artist 2nd Song", thumbnailUrl = "https://img/high2", albumId = "alb_high")

        withContext(Dispatchers.IO) {
            database.insert(SongArtistMap("s_high", "art_high", 0))
            database.insert(SongArtistMap("s_high_2", "art_high", 0))
            database.insert(SongArtistMap("s_mid", "art_low", 0))
            database.insert(SongArtistMap("s_low", "art_low", 0))
            database.insert(SongAlbumMap("s_high", "alb_high", 0))
            database.insert(SongAlbumMap("s_high_2", "alb_high", 1))
            database.insert(SongAlbumMap("s_mid", "alb_low", 0))
            database.insert(SongAlbumMap("s_low", "alb_low", 1))
        }

        insertEvent("s_low", LocalDateTime.of(2026, 4, 1, 10, 0), 60_000L)
        insertEvent("s_mid", LocalDateTime.of(2026, 4, 2, 10, 0), 180_000L)
        insertEvent("s_high", LocalDateTime.of(2026, 4, 3, 10, 0), 300_000L)
        insertEvent("s_high_2", LocalDateTime.of(2026, 4, 4, 10, 0), 120_000L)

        val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))
        manager.prepare(year = 2026)

        val state = manager.state.value
        assertEquals(listOf("s_high", "s_mid", "s_high_2", "s_low"), state.topSongs.map { it.id })
        assertEquals(listOf("art_high", "art_low"), state.topArtists.map { it.id })
        assertEquals(listOf("alb_high", "alb_low"), state.top5Albums.map { it.id })
        assertEquals("alb_high", state.topAlbum?.id)
        // Top artist's #1 song equals overall #1 song ("s_high"), so artist screen uses artist's #2 song ("s_high_2")
        assertEquals("s_high_2", state.trackMap[WrappedScreenType.TopArtistReveal])
    }

    @Test
    fun `repeated wrapped prepare calls do not duplicate statistics or insert events`() = runBlocking {
        insertSong("s_1", "Track 1", thumbnailUrl = "https://img/1")
        insertEvent("s_1", LocalDateTime.of(2026, 8, 10, 18, 0), 300_000L)

        val beforeEventCount = withContext(Dispatchers.IO) { database.eventCount().first() }
        val manager = createManager(Instant.parse("2026-12-08T12:00:00Z"))

        manager.prepare(year = 2026)
        manager.prepare(year = 2026)
        manager.prepare(year = 2026, forceRefresh = true)

        val afterEventCount = withContext(Dispatchers.IO) { database.eventCount().first() }
        assertEquals(beforeEventCount, afterEventCount)
        assertEquals(5L, manager.state.value.totalMinutes)
        assertEquals(1, manager.state.value.uniqueSongCount)
        assertEquals(1, manager.state.value.topSongs.single().songCountListened)
        assertEquals(300_000L, manager.state.value.topSongs.single().timeListened)
    }

    private fun createManager(instant: Instant, zoneId: ZoneId = ZoneOffset.UTC): WrappedManager =
        WrappedManager(
            databaseDao = database,
            context = context,
            clock = Clock.fixed(instant, zoneId),
            ioDispatcher = Dispatchers.IO,
            accountInfoProvider = { null },
        )

    private suspend fun insertSong(
        id: String,
        title: String,
        thumbnailUrl: String?,
        albumId: String? = null,
        isLocal: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        database.insert(
            SongEntity(
                id = id,
                title = title,
                thumbnailUrl = thumbnailUrl,
                albumId = albumId,
                isLocal = isLocal,
            ),
        )
    }

    private suspend fun insertEvent(
        songId: String,
        timestamp: LocalDateTime,
        playTimeMs: Long,
    ) = withContext(Dispatchers.IO) {
        database.insert(
            Event(
                songId = songId,
                timestamp = timestamp,
                playTime = playTimeMs,
            ),
        )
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
