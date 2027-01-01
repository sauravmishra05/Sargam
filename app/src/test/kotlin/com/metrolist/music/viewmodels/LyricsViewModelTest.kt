package com.metrolist.music.viewmodels

import android.app.Application
import androidx.lifecycle.ViewModelStore
import com.metrolist.music.lyrics.LyricsEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LyricsViewModelTest {
    private class ManualQueueDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            queue.addLast(block)
        }

        fun runAll() {
            while (queue.isNotEmpty()) {
                queue.pollFirst()?.run()
            }
        }
    }

    @Test
    fun `mid-loop cancellation stops subsequent romanization and skips stale write`() {
        val dispatcher = ManualQueueDispatcher()
        val processedCalls = mutableListOf<String>()
        lateinit var viewModelStore: ViewModelStore

        val viewModel =
            LyricsViewModel(
                computeDispatcher = dispatcher,
                romanizeLine = { _, line, _, _ ->
                    processedCalls += line
                    if (line == "Line One") {
                        // Cancel viewModelScope mid-loop to verify immediate cancellation safety.
                        viewModelStore.clear()
                    }
                    "romanized $line"
                },
            )
        viewModelStore = ViewModelStore().apply { put("vm", viewModel) }

        viewModel.processLyrics(
            lyrics = "[00:01.00]Line One\n[00:02.00]Line Two\n[00:03.00]Line Three",
            enabledLanguages = listOf("Japanese"),
            romanizeCyrillicByLine = false,
            showIntervalIndicator = false,
        )

        dispatcher.runAll()

        assertEquals(listOf("Line One"), processedCalls)
        assertTrue(viewModel.lines.value.all { it.romanizedTextFlow.value == null })
    }

    @Test
    fun `rapid consecutive requests publish only the latest track`() {
        val dispatcher = ManualQueueDispatcher()
        val romanizedLines = mutableListOf<String>()
        val viewModel =
            LyricsViewModel(
                computeDispatcher = dispatcher,
                romanizeLine = { _, line, _, _ ->
                    romanizedLines += line
                    "romaji:$line"
                },
            )
        val viewModelStore = ViewModelStore().apply { put("vm", viewModel) }

        try {
            viewModel.processLyrics(
                lyrics = "[00:01.00]Old Track Line",
                enabledLanguages = listOf("Japanese"),
                romanizeCyrillicByLine = false,
                showIntervalIndicator = false,
            )
            viewModel.processLyrics(
                lyrics = "[00:01.00]New Track Line",
                enabledLanguages = listOf("Japanese"),
                romanizeCyrillicByLine = false,
                showIntervalIndicator = false,
            )

            dispatcher.runAll()

            val nonHeaderLines = viewModel.lines.value.filter { it !== LyricsEntry.HEAD_LYRICS_ENTRY }
            assertEquals(listOf("New Track Line"), nonHeaderLines.map { it.text })
            assertEquals(listOf("romaji:New Track Line"), nonHeaderLines.map { it.romanizedTextFlow.value })
            assertEquals(listOf("New Track Line"), romanizedLines)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun `empty enabledLanguages skips romanization`() {
        val dispatcher = ManualQueueDispatcher()
        var romanizeCalls = 0
        val viewModel =
            LyricsViewModel(
                computeDispatcher = dispatcher,
                romanizeLine = { _, _, _, _ ->
                    romanizeCalls++
                    "unexpected"
                },
            )
        val viewModelStore = ViewModelStore().apply { put("vm", viewModel) }

        try {
            viewModel.processLyrics(
                lyrics = "[00:01.00]Hello\n[00:02.00]World",
                enabledLanguages = emptyList(),
                romanizeCyrillicByLine = false,
                showIntervalIndicator = false,
            )

            dispatcher.runAll()

            assertEquals(0, romanizeCalls)
            assertTrue(viewModel.lines.value.all { it.romanizedTextFlow.value == null })
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun `header entry is never romanized`() {
        val dispatcher = ManualQueueDispatcher()
        val seenLines = mutableListOf<String>()
        val viewModel =
            LyricsViewModel(
                computeDispatcher = dispatcher,
                romanizeLine = { _, line, _, _ ->
                    seenLines += line
                    "romaji:$line"
                },
            )
        val viewModelStore = ViewModelStore().apply { put("vm", viewModel) }

        try {
            LyricsEntry.HEAD_LYRICS_ENTRY.romanizedTextFlow.value = null
            viewModel.processLyrics(
                lyrics = "[00:01.00]First line",
                enabledLanguages = listOf("Japanese"),
                romanizeCyrillicByLine = false,
                showIntervalIndicator = false,
            )

            dispatcher.runAll()

            assertTrue(viewModel.lines.value.first() === LyricsEntry.HEAD_LYRICS_ENTRY)
            assertNull(LyricsEntry.HEAD_LYRICS_ENTRY.romanizedTextFlow.value)
            assertEquals(listOf("First line"), seenLines)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun `unmatched lines remain null`() {
        val dispatcher = ManualQueueDispatcher()
        val viewModel =
            LyricsViewModel(
                computeDispatcher = dispatcher,
                romanizeLine = { _, line, _, _ ->
                    if (line == "Match") "matched" else null
                },
            )
        val viewModelStore = ViewModelStore().apply { put("vm", viewModel) }

        try {
            viewModel.processLyrics(
                lyrics = "[00:01.00]NoMatch\n[00:02.00]Match",
                enabledLanguages = listOf("Korean"),
                romanizeCyrillicByLine = false,
                showIntervalIndicator = false,
            )

            dispatcher.runAll()

            val nonHeader = viewModel.lines.value.filter { it !== LyricsEntry.HEAD_LYRICS_ENTRY }
            assertNull(nonHeader[0].romanizedTextFlow.value)
            assertEquals("matched", nonHeader[1].romanizedTextFlow.value)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun `synced and unsynced lyrics parsing remains correct`() {
        val dispatcher = ManualQueueDispatcher()
        val viewModel =
            LyricsViewModel(
                computeDispatcher = dispatcher,
                romanizeLine = { _, _, _, _ -> null },
            )
        val viewModelStore = ViewModelStore().apply { put("vm", viewModel) }

        try {
            // Synced LRC lyrics prepend HEAD_LYRICS_ENTRY and preserve timestamps.
            viewModel.processLyrics(
                lyrics = "[00:01.00]First\n[00:06.00]Second",
                enabledLanguages = listOf("Japanese"),
                romanizeCyrillicByLine = false,
                showIntervalIndicator = false,
            )
            dispatcher.runAll()

            assertEquals(3, viewModel.lines.value.size)
            assertTrue(viewModel.lines.value[0] === LyricsEntry.HEAD_LYRICS_ENTRY)
            assertEquals("First", viewModel.lines.value[1].text)
            assertEquals(1000L, viewModel.lines.value[1].time)
            assertEquals("Second", viewModel.lines.value[2].text)
            assertEquals(6000L, viewModel.lines.value[2].time)
            assertEquals(2, viewModel.mergedLyricsList.value.size)

            // Unsynced lyrics omit HEAD_LYRICS_ENTRY, skip blank lines, and assign sequential base times.
            viewModel.processLyrics(
                lyrics = "Alpha\n\nBeta",
                enabledLanguages = emptyList(),
                romanizeCyrillicByLine = false,
                showIntervalIndicator = false,
            )
            dispatcher.runAll()

            assertEquals(listOf("Alpha", "Beta"), viewModel.lines.value.map { it.text })
            assertEquals(listOf(1000000L, 1000001L), viewModel.lines.value.map { it.time })
            assertEquals(2, viewModel.mergedLyricsList.value.size)
        } finally {
            viewModelStore.clear()
        }
    }
}
