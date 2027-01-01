package com.metrolist.music.ui.screens

import android.app.Application
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.EventWithSong
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.ui.screens.settings.resolveStorageCacheAvailability
import com.metrolist.music.viewmodels.DateAgo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class HistoryAndStorageSafetyTest {

    @Test
    fun `buildUniqueRemoteHistoryKeys handles duplicate equal songs and duplicate section titles`() {
        val songA = SongItem(id = "song-a", title = "Song A", artists = emptyList(), thumbnail = "")
        val duplicateSongA = songA.copy()
        val blankId1 = SongItem(id = "", title = "Blank 1", artists = emptyList(), thumbnail = "")
        val blankId2 = SongItem(id = "", title = "Blank 2", artists = emptyList(), thumbnail = "")

        val section0Keys =
            buildUniqueRemoteHistoryKeys(
                sectionIndex = 0,
                sectionTitle = "Today",
                songs = listOf(songA, duplicateSongA, blankId1, blankId2),
            )
        val section1SameTitleKeys =
            buildUniqueRemoteHistoryKeys(
                sectionIndex = 1,
                sectionTitle = "Today",
                songs = listOf(songA),
            )

        assertEquals(4, section0Keys.size)
        assertEquals(section0Keys.size, section0Keys.distinct().size)
        val combined = section0Keys + section1SameTitleKeys
        assertEquals(combined.size, combined.distinct().size)
    }

    @Test
    fun `buildUniqueLocalHistoryKeys and dateAgoKey produce unique stable keys for duplicate events`() {
        val dateOneKey = dateAgoKey(DateAgo.Other(LocalDate.of(2026, 1, 1)))
        val dateTwoKey = dateAgoKey(DateAgo.Other(LocalDate.of(2026, 2, 1)))
        assertNotEquals(dateOneKey, dateTwoKey)
        assertEquals("other_2026-01-01", dateOneKey)

        val now = LocalDateTime.of(2026, 12, 16, 12, 0)
        val event1 =
            EventWithSong(
                event = Event(id = 42L, songId = "s1", timestamp = now, playTime = 1_000L),
                song = Song(song = SongEntity(id = "s1", title = "Track 1"), artists = emptyList()),
            )
        val duplicateEventSameIds =
            EventWithSong(
                event = Event(id = 42L, songId = "s1", timestamp = now.minusMinutes(1), playTime = 500L),
                song = Song(song = SongEntity(id = "s1", title = "Track 1"), artists = emptyList()),
            )

        val keys = buildUniqueLocalHistoryKeys(dateAgoKey(DateAgo.Today), listOf(event1, duplicateEventSameIds))
        assertEquals(2, keys.size)
        assertEquals(2, keys.distinct().size)
    }

    @Test
    fun `resolveStorageCacheAvailability keeps screen rendered even when caches or player service are null`() {
        val allMissing =
            resolveStorageCacheAvailability(
                hasImageDiskCache = false,
                hasPlayerCache = false,
                hasDownloadCache = false,
            )
        assertTrue(allMissing.showsScreenContent)
        assertFalse(allMissing.hasImageDiskCache)
        assertFalse(allMissing.hasPlayerCache)
        assertFalse(allMissing.hasDownloadCache)

        val serviceDisconnectedOnly =
            resolveStorageCacheAvailability(
                hasImageDiskCache = true,
                hasPlayerCache = false,
                hasDownloadCache = false,
            )
        assertTrue(serviceDisconnectedOnly.showsScreenContent)
        assertTrue(serviceDisconnectedOnly.hasImageDiskCache)
        assertFalse(serviceDisconnectedOnly.hasPlayerCache)
        assertFalse(serviceDisconnectedOnly.hasDownloadCache)
    }
}
