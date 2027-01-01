package com.metrolist.music.lyrics

import com.metrolist.music.ui.component.romanizeLyricsEntries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalLyricsRomanizationTest {
    @Test
    fun `unmatched synchronized lines remain null instead of empty string`() {
        runBlocking {
            val entries =
                listOf(
                    LyricsEntry.HEAD_LYRICS_ENTRY,
                    LyricsEntry(time = 1000L, text = "Plain English line"),
                    LyricsEntry(time = 2000L, text = "Matched line"),
                )

            romanizeLyricsEntries(
                entries = entries,
                lyrics = "[00:01.00]Plain English line\n[00:02.00]Matched line",
                enabledLanguages = listOf("Japanese"),
                romanizeCyrillicByLine = false,
                computeDispatcher = Dispatchers.Unconfined,
                romanizeLine = { _, line, _, _ ->
                    if (line == "Matched line") "matched romaji" else null
                },
            )

            assertNull(LyricsEntry.HEAD_LYRICS_ENTRY.romanizedTextFlow.value)
            assertNull(entries[1].romanizedTextFlow.value)
            assertEquals("matched romaji", entries[2].romanizedTextFlow.value)
        }
    }

    @Test
    fun `disabling all languages clears existing romanized values to null`() {
        runBlocking {
            val entry = LyricsEntry(time = 1000L, text = "Line")
            entry.romanizedTextFlow.value = "stale romaji"

            romanizeLyricsEntries(
                entries = listOf(LyricsEntry.HEAD_LYRICS_ENTRY, entry),
                lyrics = "[00:01.00]Line",
                enabledLanguages = emptyList(),
                romanizeCyrillicByLine = false,
                computeDispatcher = Dispatchers.Unconfined,
            )

            assertNull(LyricsEntry.HEAD_LYRICS_ENTRY.romanizedTextFlow.value)
            assertNull(entry.romanizedTextFlow.value)
        }
    }

    @Test
    fun `cancelled romanization does not publish stale results or swallow cancellation`() {
        runBlocking {
            val entry1 = LyricsEntry(time = 1000L, text = "First")
            val entry2 = LyricsEntry(time = 2000L, text = "Second")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var caughtCancellation = false

            val job =
                launch(Dispatchers.Unconfined) {
                    try {
                        romanizeLyricsEntries(
                            entries = listOf(entry1, entry2),
                            lyrics = "[00:01.00]First\n[00:02.00]Second",
                            enabledLanguages = listOf("Korean"),
                            romanizeCyrillicByLine = false,
                            computeDispatcher = Dispatchers.Unconfined,
                            romanizeLine = { _, line, _, _ ->
                                started.complete(Unit)
                                gate.await()
                                "romanized $line"
                            },
                        )
                    } catch (_: CancellationException) {
                        caughtCancellation = true
                    }
                }

            started.await()
            job.cancel()
            gate.complete(Unit)
            job.join()

            assertTrue(caughtCancellation)
            assertNull(entry1.romanizedTextFlow.value)
            assertNull(entry2.romanizedTextFlow.value)
        }
    }

    @Test
    fun `romanizeCyrillicByLine and enabledLanguages are forwarded to romanizer`() {
        runBlocking {
            val entry = LyricsEntry(time = 1000L, text = "Привет")
            val calls = mutableListOf<Pair<List<String>, Boolean>>()

            romanizeLyricsEntries(
                entries = listOf(entry),
                lyrics = "[00:01.00]Привет",
                enabledLanguages = listOf("Russian"),
                romanizeCyrillicByLine = true,
                computeDispatcher = Dispatchers.Unconfined,
                romanizeLine = { _, _, langs, byLine ->
                    calls += langs to byLine
                    "Privet"
                },
            )

            assertEquals(listOf(listOf("Russian") to true), calls)
            assertEquals("Privet", entry.romanizedTextFlow.value)
        }
    }

    @Test
    fun `real LyricsUtils romanize returns null for unmatched English synced line`() {
        runBlocking {
            val entry = LyricsEntry(time = 1000L, text = "Hello world")

            romanizeLyricsEntries(
                entries = listOf(LyricsEntry.HEAD_LYRICS_ENTRY, entry),
                lyrics = "[00:01.00]Hello world",
                enabledLanguages = listOf("Japanese", "Korean", "Chinese", "Hindi", "Russian"),
                romanizeCyrillicByLine = false,
                computeDispatcher = Dispatchers.Unconfined,
            )

            assertNull(LyricsEntry.HEAD_LYRICS_ENTRY.romanizedTextFlow.value)
            assertNull(entry.romanizedTextFlow.value)
        }
    }

    @Test
    fun `romanizeHindi converts Devanagari into natural Hinglish with schwa deletion`() {
        runBlocking {
            assertEquals("namaste", LyricsUtils.romanizeHindi("नमस्ते"))
            assertEquals("mohabbat", LyricsUtils.romanizeHindi("मोहब्बत"))
            assertEquals("sanam", LyricsUtils.romanizeHindi("सनम"))
            assertEquals("safar", LyricsUtils.romanizeHindi("सफ़र"))
            assertEquals("zindagi", LyricsUtils.romanizeHindi("ज़िंदगी"))
            assertEquals("karna", LyricsUtils.romanizeHindi("करना"))
            assertEquals("chalte", LyricsUtils.romanizeHindi("चलते"))
            assertEquals("dhadkan", LyricsUtils.romanizeHindi("धड़कन"))
            assertEquals("ishq", LyricsUtils.romanizeHindi("इश्क़"))
            assertEquals("pyaar", LyricsUtils.romanizeHindi("प्यार"))
            assertEquals("tera naam", LyricsUtils.romanizeHindi("तेरा नाम"))
            assertEquals("meri khushi", LyricsUtils.romanizeHindi("मेरी ख़ुशी"))
            assertEquals("samajhna", LyricsUtils.romanizeHindi("समझना"))
            assertEquals("main hoon, tu nahi", LyricsUtils.romanizeHindi("मैं हूँ, तू नही"))
            assertEquals("dil mein hai pyaar", LyricsUtils.romanizeHindi("दिल में है प्यार"))
            assertEquals("kshama tra gyaani shram", LyricsUtils.romanizeHindi("क्षमा त्र ज्ञानी श्रम"))
        }
    }

    @Test
    fun `romanize handles Hindi overrides, mixed English lines, and Punjabi Gurmukhi`() {
        runBlocking {
            assertEquals(
                "Baby, dil mein tu hi hai!",
                LyricsUtils.romanize(
                    text = "Baby, दिल में तू ही है!",
                    line = "Baby, दिल में तू ही है!",
                    enabledLanguages = listOf("Hindi"),
                    romanizeCyrillicByLine = false,
                ),
            )
            assertEquals(
                "nahin kyon wo",
                LyricsUtils.romanizeHindi("नहीं क्यों वो"),
            )
            assertEquals(
                "st",
                LyricsUtils.romanize(
                    text = "ਸਤ",
                    line = "ਸਤ",
                    enabledLanguages = listOf("Punjabi"),
                    romanizeCyrillicByLine = false,
                ),
            )
        }
    }
}
