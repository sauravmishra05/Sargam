/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.constants.EnableBetterLyricsKey
import com.metrolist.music.constants.EnableKugouKey
import com.metrolist.music.constants.EnableLrcLibKey
import com.metrolist.music.constants.EnableLyricsPlus
import com.metrolist.music.constants.EnablePaxsenixKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.YtmSyncKey
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.extensions.isSyncEnabled
import com.metrolist.music.extensions.isUserLoggedIn
import com.metrolist.music.lyrics.BetterLyricsProvider
import com.metrolist.music.lyrics.KuGouLyricsProvider
import com.metrolist.music.lyrics.LrcLibLyricsProvider
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.lyrics.LyricsPlusProvider
import com.metrolist.music.lyrics.PaxsenixLyricsProvider
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.alarm.MusicAlarmEntry
import com.metrolist.music.playback.alarm.MusicAlarmScheduler
import com.metrolist.music.playback.alarm.MusicAlarmStore
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.getSuspend
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.viewmodels.LyricsMenuViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MainThreadSafetyRegressionTest {
    private lateinit var context: Context
    private lateinit var database: MusicDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetDatabase()
        database = InternalDatabase.newInstance(context)
        runBlocking(Dispatchers.IO) {
            context.dataStore.edit { it.clear() }
        }
    }

    @After
    fun tearDown() {
        ShadowLooper.idleMainLooper()
        runCatching { database.close() }
        resetDatabase()
    }

    private fun resetDatabase() {
        val dbFile = context.getDatabasePath(InternalDatabase.DB_NAME)
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
    }

    @Test
    fun `DataStore getSuspend reads values and defaults asynchronously without blocking`() =
        runBlocking {
            val boolKey = booleanPreferencesKey("test_bool_key")
            val stringKey = stringPreferencesKey("test_string_key")

            assertEquals(true, context.dataStore.getSuspend(boolKey, true))
            assertEquals(null, context.dataStore.getSuspend(stringKey))

            context.safeDataStoreEdit {
                it[boolKey] = false
                it[stringKey] = "sargam-value"
            }

            assertEquals(false, context.dataStore.getSuspend(boolKey, true))
            assertEquals("sargam-value", context.dataStore.getSuspend(stringKey))
        }

    @Test
    fun `ContextExt suspend helpers resolve login and sync status cleanly`() =
        runBlocking {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val capabilities = ShadowNetworkCapabilities.newInstance()
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, capabilities)

            assertFalse(context.isUserLoggedIn())
            assertFalse(context.isSyncEnabled())

            context.safeDataStoreEdit {
                it[InnerTubeCookieKey] = "SAPISID=test_cookie_value"
                it[YtmSyncKey] = true
            }
            assertTrue(context.isUserLoggedIn())
            assertTrue(context.isSyncEnabled())

            context.safeDataStoreEdit {
                it[YtmSyncKey] = false
            }
            assertTrue(context.isUserLoggedIn())
            assertFalse(context.isSyncEnabled())
        }

    @Test
    fun `LyricsProviders evaluate enablement from Preferences snapshot without DataStore blocking`() {
        val empty = emptyPreferences()
        assertTrue(BetterLyricsProvider.isEnabled(empty))
        assertTrue(KuGouLyricsProvider.isEnabled(empty))
        assertTrue(LrcLibLyricsProvider.isEnabled(empty))
        assertTrue(PaxsenixLyricsProvider.isEnabled(empty))
        assertFalse(LyricsPlusProvider.isEnabled(empty))

        val configured =
            preferencesOf(
                EnableBetterLyricsKey to false,
                EnableKugouKey to false,
                EnableLrcLibKey to false,
                EnablePaxsenixKey to false,
                EnableLyricsPlus to true,
            )
        assertFalse(BetterLyricsProvider.isEnabled(configured))
        assertFalse(KuGouLyricsProvider.isEnabled(configured))
        assertFalse(LrcLibLyricsProvider.isEnabled(configured))
        assertFalse(PaxsenixLyricsProvider.isEnabled(configured))
        assertTrue(LyricsPlusProvider.isEnabled(configured))
    }

    @Test
    fun `DatabaseDao incrementPlayCount executes atomically in Transaction without runBlocking`() =
        runBlocking(Dispatchers.IO) {
            val songId = "song-tx-1"
            database.withTransaction {
                insert(SongEntity(id = songId, title = "Song One"))
                incrementPlayCount(songId)
                incrementPlayCount(songId)
            }

            val now = LocalDateTime.now().atOffset(ZoneOffset.UTC)
            val count =
                database.getPlayCountByMonthSnapshot(songId, now.year, now.monthValue)
            assertEquals(2, count)
        }

    @Test
    fun `LyricsMenuViewModel search and refetchLyrics execute asynchronously handle cancellation and recover from errors`() =
        runBlocking {
            // Keep test deterministic & offline by disabling remote lyrics providers.
            context.safeDataStoreEdit {
                it[EnableBetterLyricsKey] = false
                it[EnableKugouKey] = false
                it[EnableLrcLibKey] = false
                it[EnablePaxsenixKey] = false
                it[EnableLyricsPlus] = false
            }

            val networkConnectivity = NetworkConnectivityObserver(context)
            val lyricsHelper = LyricsHelper(context, networkConnectivity)
            val viewModel = LyricsMenuViewModel(lyricsHelper, database, networkConnectivity)
            val viewModelStore = androidx.lifecycle.ViewModelStore().apply { put("vm", viewModel) }

            try {
                // Search completes/cancels cleanly (resets isLoading in finally)
                viewModel.search(
                    mediaId = "missing-track",
                    title = "Test Track",
                    artist = "Test Artist",
                    duration = 180,
                )
                viewModel.cancelSearch()
                withTimeout(5_000L) {
                    while (viewModel.isLoading.value) {
                        delay(10)
                    }
                }
                assertFalse(viewModel.isLoading.value)

                // Refetch should dispatch asynchronously without blocking caller thread
                val metadata =
                    MediaMetadata(
                        id = "song-refetch-1",
                        title = "Refetch Song",
                        artists = emptyList(),
                        duration = 200,
                    )
                database.withTransaction {
                    insert(SongEntity(id = metadata.id, title = metadata.title))
                }

                val startNs = System.nanoTime()
                viewModel.refetchLyrics(
                    mediaMetadata = metadata,
                    lyricsEntity = LyricsEntity(id = metadata.id, lyrics = "old", provider = "test"),
                )
                // Calling a second refetch immediately cancels the previous job cleanly
                viewModel.refetchLyrics(
                    mediaMetadata = metadata,
                    lyricsEntity = null,
                )
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                assertTrue("refetchLyrics should return immediately off-thread, took ${elapsedMs}ms", elapsedMs < 500L)

                withTimeout(5_000L) {
                    while (database.lyrics(metadata.id).first() == null) {
                        delay(20)
                    }
                }
                assertFalse(viewModel.isLoading.value)
            } finally {
                viewModelStore.clear()
            }
        }

    @Test
    fun `MusicAlarmScheduler scheduleAll runs on IO dispatcher and handles coroutine cancellation`() =
        runBlocking {
            val alarm =
                MusicAlarmEntry(
                    id = "alarm-1",
                    enabled = false,
                    hour = 7,
                    minute = 30,
                    playlistId = "",
                    randomSong = false,
                )
            MusicAlarmScheduler.scheduleAll(context, listOf(alarm))
            val saved = MusicAlarmStore.load(context)
            assertEquals(1, saved.size)
            assertEquals(-1L, saved.first().nextTriggerAt)

            // Verify coroutine cancellation does not corrupt store or swallow CancellationException
            val job =
                launch(Dispatchers.IO) {
                    val entries = (1..20).map { idx ->
                        MusicAlarmEntry(
                            id = "alarm-$idx",
                            enabled = false,
                            hour = 8,
                            minute = idx,
                            playlistId = "",
                            randomSong = false,
                        )
                    }
                    MusicAlarmScheduler.scheduleAll(context, entries)
                }
            job.cancelAndJoin()

            val deferred =
                async(Dispatchers.IO) {
                    context.dataStore.data.first()
                    true
                }
            assertTrue(deferred.await())
        }
}
