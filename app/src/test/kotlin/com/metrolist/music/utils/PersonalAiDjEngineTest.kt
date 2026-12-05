package com.metrolist.music.utils

import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.db.entities.SongWithStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class FakeTestAiDjDatabaseSource : AiDjDatabaseSource {
    val song1 = Song(song = SongEntity(id = "song_1", title = "Liked Peak Song"), artists = emptyList())
    val song2 = Song(song = SongEntity(id = "song_2", title = "Standard Song"), artists = emptyList())
    val song3 = Song(song = SongEntity(id = "song_3", title = "Most Played Song"), artists = emptyList())

    override fun songsByNameAsc(): Flow<List<Song>> = flowOf(listOf(song1, song2, song3))
    override fun likedSongsByNameAsc(): Flow<List<Song>> = flowOf(listOf(song1))
    override fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int,
        offset: Int,
        toTimeStamp: LocalDateTime?
    ): Flow<List<SongWithStats>> = flowOf(
        listOf(
            SongWithStats(
                id = "song_3",
                title = "Most Played Song",
                artists = emptyList(),
                thumbnailUrl = "",
                artistName = "Artist",
                songCountListened = 15,
                timeListened = 450000L
            )
        )
    )
}

class EmptyTestAiDjDatabaseSource : AiDjDatabaseSource {
    override fun songsByNameAsc(): Flow<List<Song>> = flowOf(emptyList())
    override fun likedSongsByNameAsc(): Flow<List<Song>> = flowOf(emptyList())
    override fun mostPlayedSongsStats(
        fromTimeStamp: LocalDateTime,
        limit: Int,
        offset: Int,
        toTimeStamp: LocalDateTime?
    ): Flow<List<SongWithStats>> = flowOf(emptyList())
}

class PersonalAiDjEngineTest {

    @Test
    fun `generateDjSessionBatch prioritizes liked and frequently played songs`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        val batch = engine.generateDjSessionBatch(batchSize = 2)

        assertEquals(2, batch.size)
        val songIds = batch.map { it.song.id }

        // Both song1 (liked) and song3 (most played) should be selected over song2
        assertTrue(songIds.contains("song_1"))
        assertTrue(songIds.contains("song_3"))
    }

    @Test
    fun `markDisliked excludes track from subsequent session batches`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        engine.markDisliked("song_1")

        val batch = engine.generateDjSessionBatch(batchSize = 2)
        val songIds = batch.map { it.song.id }

        assertFalse("Disliked track song_1 must be excluded", songIds.contains("song_1"))
    }

    @Test
    fun `resetSession clears session history enabling re-recommendation`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        engine.markDisliked("song_1")
        engine.resetSession()

        val batch = engine.generateDjSessionBatch(batchSize = 3)
        assertEquals(3, batch.size)
    }

    @Test
    fun `empty library returns empty batch safely without exception`() = runBlocking {
        val emptySource = EmptyTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(emptySource)

        val batch = engine.generateDjSessionBatch(batchSize = 10)
        assertTrue("Empty library must produce empty batch", batch.isEmpty())
    }

    @Test
    fun `local recommendation engine labels recommendations as Smart Local DJ`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        val batch = engine.generateDjSessionBatch(batchSize = 1, openRouterApiKey = null)
        assertEquals(1, batch.size)
        val rec = batch.first()

        assertFalse("Local recommendation must not claim AI powered", rec.isAiPowered)
        assertTrue(
            "Selection reason must indicate Smart Local DJ source",
            rec.selectionReason.contains("Smart Local DJ")
        )
    }

    @Test
    fun `session batch contains distinct track ids preventing duplicate recommendations`() = runBlocking {
        val fakeSource = FakeTestAiDjDatabaseSource()
        val engine = PersonalAiDjEngine(fakeSource)

        val batch = engine.generateDjSessionBatch(batchSize = 3)
        val distinctIds = batch.map { it.song.id }.distinct()

        assertEquals("Session batch must have all distinct song IDs", batch.size, distinctIds.size)
    }
}
