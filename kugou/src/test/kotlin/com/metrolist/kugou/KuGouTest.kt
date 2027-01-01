package com.metrolist.kugou

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
class KuGouTest {
    @Test
    fun `decodeLyricsContent returns null for malformed or blank base64`() {
        assertNull(KuGou.decodeLyricsContent(""))
        assertNull(KuGou.decodeLyricsContent("   "))
        assertNull(KuGou.decodeLyricsContent("!!!not-valid-base64!!!"))
        assertNull(KuGou.decodeLyricsContent("abc"))
    }

    @Test
    fun `decodeLyricsContent decodes valid base64 lyrics`() {
        val raw = "[00:01.00]Hello world\n[00:05.00]Second line"
        val encoded = Base64.Default.encode(raw.encodeToByteArray())

        assertEquals(raw, KuGou.decodeLyricsContent(encoded))
    }

    @Test
    fun `normalizeLyrics removes header and footer credits in short song`() {
        val raw =
            """
            [00:00.00]Song Title - Artist
            [00:01.00]Lyricist: Alice
            [00:02.00]Composer: Bob
            [00:05.00]First lyric line
            [00:10.00]Second lyric line
            [00:15.00]Third lyric line
            [00:20.00]Mixer: Carol
            [00:21.00]Studio: SoundLab
            """.trimIndent()

        val normalized = KuGou.normalizeLyrics(raw)

        assertEquals(
            "[00:05.00]First lyric line\n[00:10.00]Second lyric line\n[00:15.00]Third lyric line",
            normalized,
        )
    }

    @Test
    fun `normalizeLyrics removes header and footer credits in long song and preserves valid closing lines`() {
        val header =
            listOf(
                "[00:00.00]Title - Artist",
                "[00:01.00]Writer: Alice",
                "[00:02.00]Composer: Bob",
            )
        val body =
            (1..30).map { i ->
                val mm = (i / 60).toString().padStart(2, '0')
                val ss = (i % 60).toString().padStart(2, '0')
                "[$mm:$ss.00]Lyric line $i"
            }
        val closing =
            listOf(
                "[00:31.00]She whispered: stay",
                "[00:32.00]Valid closing line one",
                "[00:33.00]Valid closing line two",
            )
        val footer =
            listOf(
                "[00:34.00]Producer: Dave",
                "[00:35.00]Master: Eve",
            )
        val raw = (header + body + closing + footer).joinToString("\n")

        val normalized = KuGou.normalizeLyrics(raw)
        val lines = normalized.lines()

        assertFalse(lines.any { it.contains("Writer:") || it.contains("Composer:") })
        assertFalse(lines.any { it.contains("Producer:") || it.contains("Master:") })
        assertEquals(body.first(), lines.first())
        assertEquals(closing.last(), lines.last())
        assertTrue(lines.contains("[00:31.00]She whispered: stay"))
        assertTrue(lines.contains("[00:32.00]Valid closing line one"))
        assertTrue(lines.contains("[00:33.00]Valid closing line two"))
        assertEquals((body + closing).size, lines.size)
    }

    @Test
    fun `normalizeLyrics handles empty, non-lrc, credits-only, and single-line inputs safely`() {
        assertEquals("", KuGou.normalizeLyrics(""))
        assertEquals("", KuGou.normalizeLyrics("plain text without timestamps\nanother line"))
        assertEquals("", KuGou.normalizeLyrics("[00:00.00]Writer: Alice"))
        assertEquals("", KuGou.normalizeLyrics("[00:00.00]Writer: Alice\n[00:01.00]Composer: Bob"))
        assertEquals("[00:05.00]Only lyric line", KuGou.normalizeLyrics("[00:05.00]Only lyric line"))
    }
}
