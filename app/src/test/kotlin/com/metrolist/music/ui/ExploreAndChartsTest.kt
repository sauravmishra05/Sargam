package com.metrolist.music.ui

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertube.models.AlbumItem
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.BrowseEndpoint
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.pages.ChartsPage
import com.metrolist.innertube.pages.ExplorePage
import com.metrolist.innertube.pages.MoodAndGenres
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.ui.screens.Screens
import com.metrolist.music.ui.screens.youtubeBrowseRoute
import com.metrolist.music.viewmodels.ChartsViewModel
import com.metrolist.music.viewmodels.ExploreViewModel
import com.metrolist.music.viewmodels.YouTubeBrowseViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.shadows.ShadowLooper
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ExploreAndChartsTest {

    private lateinit var context: Context
    private lateinit var database: MusicDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val internalDb = Room.inMemoryDatabaseBuilder(
            context,
            InternalDatabase::class.java,
        ).allowMainThreadQueries().build()
        database = MusicDatabase(delegate = internalDb)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                ShadowLooper.idleMainLooper()
                delay(20)
            }
        }
    }

    private fun song(id: String, title: String = "Song $id") = SongItem(
        id = id,
        title = title,
        artists = listOf(Artist("Artist", "UC1")),
        thumbnail = "https://img/$id.jpg",
    )

    private fun album(id: String, title: String = "Album $id", explicit: Boolean = false) = AlbumItem(
        browseId = id,
        playlistId = "PL_$id",
        title = title,
        artists = listOf(Artist("Artist", "UC1")),
        year = 2026,
        thumbnail = "https://img/$id.jpg",
        explicit = explicit,
    )

    @Test
    fun chartsViewModel_loadsPaginatesDeduplicatesAndHandlesErrors() = runBlocking {
        var failFirst = true
        val viewModel = ChartsViewModel { continuation ->
            when {
                failFirst -> Result.failure(UnknownHostException("offline"))
                continuation == null -> Result.success(
                    ChartsPage(
                        sections = listOf(
                            ChartsPage.ChartSection(
                                title = "Trending",
                                items = listOf(song("s1"), song("s1"), song("s2")),
                                chartType = ChartsPage.ChartType.TRENDING,
                            ),
                        ),
                        continuation = "page2",
                    ),
                )
                continuation == "page2" -> Result.success(
                    ChartsPage(
                        sections = listOf(
                            ChartsPage.ChartSection(
                                title = "Trending",
                                items = listOf(song("s2"), song("s3")),
                                chartType = ChartsPage.ChartType.TRENDING,
                            ),
                            ChartsPage.ChartSection(
                                title = "Top music videos",
                                items = listOf(song("v1")),
                                chartType = ChartsPage.ChartType.TOP,
                            ),
                        ),
                        continuation = null,
                    ),
                )
                else -> Result.success(ChartsPage(emptyList(), null))
            }
        }

        // Offline/error path
        viewModel.loadCharts()
        waitUntil { !viewModel.isLoading.value && viewModel.error.value != null }
        assertFalse(viewModel.isLoading.value)
        assertNull(viewModel.chartsPage.value)
        assertNotNull(viewModel.error.value)

        // Retry succeeds and deduplicates s1
        failFirst = false
        viewModel.retry()
        waitUntil { !viewModel.isLoading.value && viewModel.chartsPage.value != null }
        assertFalse(viewModel.isLoading.value)
        assertNull(viewModel.error.value)
        val firstPage = viewModel.chartsPage.value!!
        assertEquals(listOf("s1", "s2"), firstPage.sections.first().items.map { it.id })
        assertEquals("page2", firstPage.continuation)

        // Load more merges sections stably without duplicating s2
        viewModel.loadMore()
        waitUntil { !viewModel.isLoadingMore.value && viewModel.chartsPage.value?.continuation == null }
        val secondPage = viewModel.chartsPage.value!!
        assertEquals(2, secondPage.sections.size)
        assertEquals(listOf("s1", "s2", "s3"), secondPage.sections[0].items.map { it.id })
        assertEquals("Top music videos", secondPage.sections[1].title)
        assertNull(secondPage.continuation)
    }

    @Test
    fun chartsViewModel_emptyCharts_resolvesCleanlyWithoutError() = runBlocking {
        val viewModel = ChartsViewModel {
            Result.success(ChartsPage(sections = emptyList(), continuation = null))
        }
        viewModel.loadCharts()
        waitUntil { !viewModel.isLoading.value && viewModel.chartsPage.value != null }
        assertFalse(viewModel.isLoading.value)
        assertNull(viewModel.error.value)
        assertTrue(viewModel.chartsPage.value?.sections?.isEmpty() == true)
    }

    @Test
    fun exploreViewModel_loadsDeduplicatesAndRecoversOnRetry() = runBlocking {
        var shouldFail = true

        val moodA = MoodAndGenres.Item("Chill", 0xFF00FF00L, BrowseEndpoint("FEmusic_moods_and_genres_category", "p1"))
        val moodB = MoodAndGenres.Item("Workout", 0xFFFF0000L, BrowseEndpoint("FEmusic_moods_and_genres_category", null))

        val viewModel = ExploreViewModel(
            context = context,
            database = database,
            exploreLoader = {
                if (shouldFail) {
                    Result.failure(UnknownHostException("offline"))
                } else {
                    Result.success(
                        ExplorePage(
                            newReleaseAlbums = listOf(album("a1"), album("a1"), album("a2", explicit = true)),
                            moodAndGenres = listOf(moodA, moodA, moodB),
                        ),
                    )
                }
            },
            hideExplicitProvider = { false },
            autoLoad = true,
        )

        waitUntil { !viewModel.isLoading.value && viewModel.error.value != null }
        assertFalse(viewModel.isLoading.value)
        assertNull(viewModel.explorePage.value)
        assertNotNull(viewModel.error.value)

        shouldFail = false
        viewModel.retry()
        waitUntil { !viewModel.isLoading.value && viewModel.explorePage.value != null }
        assertFalse(viewModel.isLoading.value)
        assertNull(viewModel.error.value)
        val page = viewModel.explorePage.value!!
        assertEquals(listOf("a1", "a2"), page.newReleaseAlbums.map { it.id })
        assertEquals(listOf("Chill", "Workout"), page.moodAndGenres.map { it.title })
    }

    @Test
    fun youtubeBrowseRoute_omitsNullOrBlankParams_andMainScreensPreserved() {
        assertEquals("youtube_browse/FEtest", youtubeBrowseRoute("FEtest", null))
        assertEquals("youtube_browse/FEtest", youtubeBrowseRoute("FEtest", ""))
        assertEquals("youtube_browse/FEtest", youtubeBrowseRoute("FEtest", "null"))
        assertEquals("youtube_browse/FEtest?params=abc", youtubeBrowseRoute("FEtest", "abc"))
        assertNull(YouTubeBrowseViewModel.sanitizeParams("null"))
        assertNull(YouTubeBrowseViewModel.sanitizeParams("  "))
        assertEquals("abc", YouTubeBrowseViewModel.sanitizeParams("abc"))

        assertEquals(
            listOf("home", "search_input", "listen_together", "library"),
            Screens.MainScreens.map { it.route },
        )
    }
}
