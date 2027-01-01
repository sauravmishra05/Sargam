package com.metrolist.music.viewmodels

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class CsvImportStabilityTest {
    private lateinit var database: MusicDatabase
    private lateinit var viewModel: BackupRestoreViewModel

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val internalDb =
            Room.inMemoryDatabaseBuilder(
                application,
                InternalDatabase::class.java,
            ).allowMainThreadQueries().build()
        database = MusicDatabase(delegate = internalDb)
        viewModel = BackupRestoreViewModel(database)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private fun csvStream(content: String): InputStream =
        ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8))

    @Test
    fun `valid CSV with header imports songs and clamps progress to 100`() =
        runBlocking {
            val csv =
                """
                Artist,Title
                Artist One,Song One
                Artist Two; Artist Three,Song Two
                """.trimIndent()
            val progressEvents = mutableListOf<Int>()
            val logSnapshots = mutableListOf<List<ConvertedSongLog>>()

            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream(csv) },
                    columnMapping = CsvImportState(artistColumnIndex = 0, titleColumnIndex = 1, hasHeader = true),
                    onProgress = { progressEvents += it },
                    onLogUpdate = { logSnapshots += it },
                )

            assertNull(outcome.errorMessage)
            assertEquals(listOf("Song One", "Song Two"), outcome.songs.map { it.song.title })
            assertEquals(listOf("Artist One"), outcome.songs[0].artists.map { it.name })
            assertEquals(listOf("Artist Two", "Artist Three"), outcome.songs[1].artists.map { it.name })
            assertEquals(listOf(50, 100), progressEvents)
            assertTrue(progressEvents.all { it in 0..100 })
            assertEquals(2, logSnapshots.size)
            assertEquals("Song Two", logSnapshots.last().first().title)
        }

    @Test
    fun `valid CSV without header imports all rows`() =
        runBlocking {
            val csv = "Artist A,Title A\nArtist B,Title B"
            val progressEvents = mutableListOf<Int>()

            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream(csv) },
                    columnMapping = CsvImportState(artistColumnIndex = 0, titleColumnIndex = 1, hasHeader = false),
                    onProgress = { progressEvents += it },
                )

            assertNull(outcome.errorMessage)
            assertEquals(listOf("Title A", "Title B"), outcome.songs.map { it.song.title })
            assertEquals(listOf(50, 100), progressEvents)
        }

    @Test
    fun `empty CSV returns empty outcome with safe 100 progress and no error`() =
        runBlocking {
            val progressEvents = mutableListOf<Int>()

            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream("") },
                    columnMapping = CsvImportState(hasHeader = true),
                    onProgress = { progressEvents += it },
                )

            assertNull(outcome.errorMessage)
            assertTrue(outcome.songs.isEmpty())
            assertEquals(listOf(100), progressEvents)
        }

    @Test
    fun `header-only CSV returns empty outcome with safe 100 progress and no error`() =
        runBlocking {
            val progressEvents = mutableListOf<Int>()

            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream("Artist,Title\n") },
                    columnMapping = CsvImportState(hasHeader = true),
                    onProgress = { progressEvents += it },
                )

            assertNull(outcome.errorMessage)
            assertTrue(outcome.songs.isEmpty())
            assertEquals(listOf(100), progressEvents)
        }

    @Test
    fun `negative artistColumnIndex returns validation error without crashing`() =
        runBlocking {
            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream("Artist,Title\nA,T") },
                    columnMapping = CsvImportState(artistColumnIndex = -1, titleColumnIndex = 1, hasHeader = true),
                )

            assertTrue(outcome.songs.isEmpty())
            assertEquals("Invalid CSV column mapping.", outcome.errorMessage)
        }

    @Test
    fun `negative titleColumnIndex returns validation error without crashing`() =
        runBlocking {
            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream("Artist,Title\nA,T") },
                    columnMapping = CsvImportState(artistColumnIndex = 0, titleColumnIndex = -2, hasHeader = true),
                )

            assertTrue(outcome.songs.isEmpty())
            assertEquals("Invalid CSV column mapping.", outcome.errorMessage)
        }

    @Test
    fun `out-of-range column indices skip rows safely without crashing`() =
        runBlocking {
            val progressEvents = mutableListOf<Int>()
            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream("Artist,Title\nA,T\nB,U") },
                    columnMapping = CsvImportState(artistColumnIndex = 0, titleColumnIndex = 5, hasHeader = true),
                    onProgress = { progressEvents += it },
                )

            assertNull(outcome.errorMessage)
            assertTrue(outcome.songs.isEmpty())
            assertEquals(listOf(50, 100), progressEvents)
        }

    @Test
    fun `malformed rows and blank fields are skipped while valid rows succeed`() =
        runBlocking {
            val csv =
                """
                Artist,Title
                only_one_column
                ,Missing Artist
                Missing Title,
                Valid Artist,Valid Title
                "Quoted, Artist","Quoted, Title"
                """.trimIndent()

            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream(csv) },
                    columnMapping = CsvImportState(artistColumnIndex = 0, titleColumnIndex = 1, hasHeader = true),
                )

            assertNull(outcome.errorMessage)
            assertEquals(listOf("Valid Title", "Quoted, Title"), outcome.songs.map { it.song.title })
        }

    @Test
    fun `null stream and IOException return explicit error outcomes instead of silent empty success`() =
        runBlocking {
            val nullOutcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { null },
                    columnMapping = CsvImportState(),
                )
            assertTrue(nullOutcome.songs.isEmpty())
            assertNotNull(nullOutcome.errorMessage)

            val ioOutcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { throw IOException("Disk read error") },
                    columnMapping = CsvImportState(),
                )
            assertTrue(ioOutcome.songs.isEmpty())
            assertEquals("Disk read error", ioOutcome.errorMessage)
        }

    @Test
    fun `CancellationException is rethrown from import and preview`() =
        runBlocking {
            var importCancelled = false
            try {
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { throw CancellationException("User cancelled") },
                    columnMapping = CsvImportState(),
                )
            } catch (_: CancellationException) {
                importCancelled = true
            }
            assertTrue(importCancelled)

            var previewCancelled = false
            try {
                viewModel.previewCsvFileFromStream { throw CancellationException("Cancelled preview") }
            } catch (_: CancellationException) {
                previewCancelled = true
            }
            assertTrue(previewCancelled)
        }

    @Test
    fun `previewCsvFileFromStream previews at most 6 lines and handles unreadable streams`() {
        val tenLines = (1..10).joinToString("\n") { "Artist $it,Title $it" }
        val ok = viewModel.previewCsvFileFromStream { csvStream(tenLines) }
        assertNull(ok.errorMessage)
        assertTrue(ok.state.hasHeader)
        assertEquals(6, ok.state.previewRows.size)

        val fail = viewModel.previewCsvFileFromStream { throw IOException("Broken URI") }
        assertNotNull(fail.errorMessage)
        assertTrue(fail.state.previewRows.isEmpty())

        val nullStream = viewModel.previewCsvFileFromStream { null }
        assertNotNull(nullStream.errorMessage)
        assertTrue(nullStream.state.previewRows.isEmpty())
    }

    @Test
    fun `recent logs list stays capped at 3 newest entries`() =
        runBlocking {
            val csv =
                (1..5).joinToString("\n") { "Artist $it,Title $it" }
            val latestLogs = mutableListOf<ConvertedSongLog>()

            val outcome =
                viewModel.importPlaylistFromCsvFromStream(
                    openStream = { csvStream(csv) },
                    columnMapping = CsvImportState(hasHeader = false),
                    onLogUpdate = {
                        latestLogs.clear()
                        latestLogs.addAll(it)
                    },
                )

            assertNull(outcome.errorMessage)
            assertEquals(5, outcome.songs.size)
            assertEquals(listOf("Title 5", "Title 4", "Title 3"), latestLogs.map { it.title })
        }
}
