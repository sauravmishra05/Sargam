package com.metrolist.music.playback

import android.app.Application
import android.os.Bundle
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import com.metrolist.music.extensions.metadata
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.ui.player.AutomixQueueEffect
import com.metrolist.music.ui.player.calculateQueueDurationSeconds
import com.metrolist.music.ui.player.resolveQueueMediaMetadata
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class QueueAndAutomixSafetyTest {

    @Test
    fun `calculateQueueDurationSeconds handles empty queue and null metadata without skipping valid items`() {
        assertEquals(0, calculateQueueDurationSeconds(emptyList()))

        val validSong =
            MediaItem.Builder()
                .setMediaId("song-1")
                .setUri("song-1")
                .setTag(
                    MediaMetadata(
                        id = "song-1",
                        title = "Valid Song",
                        artists = listOf(MediaMetadata.Artist(id = "a1", name = "Artist 1")),
                        duration = 185,
                    ),
                ).build()
        val ipcSongWithoutTag =
            MediaItem.Builder()
                .setMediaId("ipc-2")
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle("Bridged Track")
                        .build(),
                ).build()
        val anotherValidSong =
            MediaItem.Builder()
                .setMediaId("song-3")
                .setUri("song-3")
                .setTag(
                    MediaMetadata(
                        id = "song-3",
                        title = "Another Valid Song",
                        artists = emptyList(),
                        duration = 215,
                    ),
                ).build()
        val negativeDurationSong =
            MediaItem.Builder()
                .setMediaId("song-4")
                .setUri("song-4")
                .setTag(
                    MediaMetadata(
                        id = "song-4",
                        title = "Unknown Length",
                        artists = emptyList(),
                        duration = -1,
                    ),
                ).build()

        val windows =
            listOf(
                Timeline.Window().apply { mediaItem = validSong },
                Timeline.Window().apply { mediaItem = ipcSongWithoutTag },
                Timeline.Window().apply { mediaItem = anotherValidSong },
                Timeline.Window().apply { mediaItem = negativeDurationSong },
            )

        assertNull(ipcSongWithoutTag.metadata)
        assertEquals(400, calculateQueueDurationSeconds(windows))
    }

    @Test
    fun `resolveQueueMediaMetadata preserves existing tag and builds safe fallback when metadata is null`() {
        val original =
            MediaMetadata(
                id = "orig-1",
                title = "Original Title",
                artists = listOf(MediaMetadata.Artist(id = "ar-1", name = "Original Artist")),
                duration = 240,
            )
        val itemWithTag =
            MediaItem.Builder()
                .setMediaId("orig-1")
                .setUri("orig-1")
                .setTag(original)
                .build()
        assertSame(original, itemWithTag.resolveQueueMediaMetadata())

        val itemWithoutTag =
            MediaItem.Builder()
                .setMediaId("media-42")
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle("External Track")
                        .setArtist("External Artist")
                        .setAlbumTitle("External Album")
                        .setArtworkUri("https://example.com/art.jpg".toUri())
                        .setExtras(Bundle().apply { putString("artwork_uri", "https://example.com/hi.jpg") })
                        .build(),
                ).build()
        assertNull(itemWithoutTag.metadata)

        val resolved = itemWithoutTag.resolveQueueMediaMetadata()
        assertEquals("media-42", resolved.id)
        assertEquals("External Track", resolved.title)
        assertEquals(listOf("External Artist"), resolved.artists.map { it.name })
        assertEquals("External Album", resolved.album?.title)
        assertEquals("https://example.com/hi.jpg", resolved.thumbnailUrl)
        assertEquals(0, resolved.duration)

        val minimalItem = MediaItem.Builder().setMediaId("bare-id").build()
        val minimalResolved = minimalItem.resolveQueueMediaMetadata()
        assertEquals("bare-id", minimalResolved.id)
        assertEquals("bare-id", minimalResolved.title)
        assertTrue(minimalResolved.artists.isEmpty())
    }

    @Test
    fun `consumeAutomixItem handles empty list, invalid indexes, shifted items, and valid removals`() {
        val a = MediaItem.Builder().setMediaId("a").build()
        val b = MediaItem.Builder().setMediaId("b").build()
        val c = MediaItem.Builder().setMediaId("c").build()
        val unknown = MediaItem.Builder().setMediaId("x").build()

        // Empty automix list -> returns null safely without throwing
        assertNull(MusicService.consumeAutomixItem(emptyList(), a, 0))
        assertNull(MusicService.consumeAutomixItem(emptyList(), a, -1))

        // Out-of-bounds index when item is not in list -> returns null safely
        assertNull(MusicService.consumeAutomixItem(listOf(a, b), unknown, -1))
        assertNull(MusicService.consumeAutomixItem(listOf(a, b), unknown, 2))
        assertNull(MusicService.consumeAutomixItem(listOf(a, b), unknown, 99))

        // Stale index after concurrent shift (c used to be at index 2, now at index 1) -> removes c cleanly
        val afterShiftedRemoval = MusicService.consumeAutomixItem(listOf(a, c), c, 2)
        assertNotNull(afterShiftedRemoval)
        assertEquals(listOf("a"), afterShiftedRemoval!!.map { it.mediaId })

        // Valid removal preserves order of remaining items
        val afterNormalRemoval = MusicService.consumeAutomixItem(listOf(a, b, c), b, 1)
        assertNotNull(afterNormalRemoval)
        assertEquals(listOf("a", "c"), afterNormalRemoval!!.map { it.mediaId })

        // Repeated call for already-consumed item -> returns null on second invocation
        val afterFirst = MusicService.consumeAutomixItem(listOf(a), a, 0)!!
        assertTrue(afterFirst.isEmpty())
        assertNull(MusicService.consumeAutomixItem(afterFirst, a, 0))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `AutomixQueueEffect triggers in LaunchedEffect rather than during composition and resists recomposition`() =
        runBlocking {
            val a = MediaItem.Builder().setMediaId("a").build()
            val b = MediaItem.Builder().setMediaId("b").build()

            var canSkipNext by mutableStateOf(false)
            var automix by mutableStateOf(listOf(a, b))
            var unrelatedCounter by mutableIntStateOf(0)
            val enqueued = mutableListOf<String>()
            var effectTriggerDuringComposition = false
            var composing: Boolean

            val clock =
                object : MonotonicFrameClock {
                    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(0L)
                }
            val recomposer = Recomposer(coroutineContext + clock)
            val applier =
                object : AbstractApplier<Unit>(Unit) {
                    override fun onClear() {}

                    override fun insertBottomUp(index: Int, instance: Unit) {}

                    override fun insertTopDown(index: Int, instance: Unit) {}

                    override fun move(from: Int, to: Int, count: Int) {}

                    override fun remove(index: Int, count: Int) {}
                }
            val composition = Composition(applier, recomposer)
            val recomposerJob = launch(clock) { recomposer.runRecomposeAndApplyChanges() }

            try {
                composition.setContent {
                    composing = true
                    check(unrelatedCounter >= 0)
                    AutomixQueueEffect(
                        canSkipNext = canSkipNext,
                        automix = automix,
                        onAddFirstAutomixItem = { item ->
                            if (composing) effectTriggerDuringComposition = true
                            enqueued += item.mediaId
                            // Emulate addToQueueAutomix removing the head item synchronously
                            automix = automix.drop(1)
                        },
                    )
                    composing = false
                }

                // Side effects must never execute synchronously inside composition
                assertTrue(!effectTriggerDuringComposition)

                suspend fun flushComposeEffects() {
                    repeat(5) { kotlinx.coroutines.yield() }
                }

                // Flush effects -> LaunchedEffect runs once for "a"
                flushComposeEffects()
                assertEquals(listOf("a"), enqueued)
                assertEquals(listOf("b"), automix.map { it.mediaId })

                // Unrelated recomposition must NOT enqueue "b"
                unrelatedCounter += 1
                Snapshot.sendApplyNotifications()
                flushComposeEffects()
                assertEquals(listOf("a"), enqueued)

                // Queue reflects added song (canSkipNext = true), then later reaches end (canSkipNext = false)
                canSkipNext = true
                Snapshot.sendApplyNotifications()
                flushComposeEffects()
                assertEquals(listOf("a"), enqueued)

                canSkipNext = false
                Snapshot.sendApplyNotifications()
                flushComposeEffects()
                assertEquals(listOf("a", "b"), enqueued)
                assertTrue(automix.isEmpty())

                // Empty automix + recomposition triggers nothing
                unrelatedCounter += 1
                Snapshot.sendApplyNotifications()
                flushComposeEffects()
                assertEquals(listOf("a", "b"), enqueued)
            } finally {
                composition.dispose()
                recomposer.cancel()
                recomposerJob.join()
            }
        }
}
