/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsEntryTest {

    @Test
    fun `compareTo handles equal, ascending, and descending timestamps`() {
        val a = LyricsEntry(time = 1_000L, text = "a")
        val b = LyricsEntry(time = 1_000L, text = "b")
        val c = LyricsEntry(time = 2_500L, text = "c")

        assertEquals(0, a.compareTo(b))
        assertTrue(a.compareTo(c) < 0)
        assertTrue(c.compareTo(a) > 0)
    }

    @Test
    fun `compareTo does not overflow on Long extreme timestamp differences`() {
        val min = LyricsEntry(time = Long.MIN_VALUE, text = "min")
        val zero = LyricsEntry(time = 0L, text = "zero")
        val max = LyricsEntry(time = Long.MAX_VALUE, text = "max")
        val farFuture = LyricsEntry(time = Int.MAX_VALUE.toLong() + 10_000L, text = "far")

        assertTrue(min.compareTo(zero) < 0)
        assertTrue(zero.compareTo(min) > 0)
        assertTrue(min.compareTo(max) < 0)
        assertTrue(max.compareTo(min) > 0)
        assertTrue(zero.compareTo(farFuture) < 0)
        assertTrue(farFuture.compareTo(zero) > 0)

        val sorted = listOf(max, farFuture, zero, min).sorted()
        assertEquals(listOf("min", "zero", "far", "max"), sorted.map { it.text })
    }
}
