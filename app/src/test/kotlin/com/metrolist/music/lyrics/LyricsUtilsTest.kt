/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsUtilsTest {
    @Test
    fun `parseWordTimestamps preserves trailing space when earlier word matches final word`() {
        val parsed = LyricsUtils.parseWordTimestamps("run:0.0:0.5|fast:0.5:1.0|run:1.0:1.5")

        assertNotNull(parsed)
        assertEquals(3, parsed!!.size)
        assertEquals("run", parsed[0].text)
        assertEquals(0.0, parsed[0].startTime, 0.0001)
        assertEquals(0.5, parsed[0].endTime, 0.0001)
        assertTrue(parsed[0].hasTrailingSpace)

        assertEquals("fast", parsed[1].text)
        assertEquals(0.5, parsed[1].startTime, 0.0001)
        assertEquals(1.0, parsed[1].endTime, 0.0001)
        assertTrue(parsed[1].hasTrailingSpace)

        assertEquals("run", parsed[2].text)
        assertEquals(1.0, parsed[2].startTime, 0.0001)
        assertEquals(1.5, parsed[2].endTime, 0.0001)
        assertFalse(parsed[2].hasTrailingSpace)
    }

    @Test
    fun `parseWordTimestamps handles repeated identical tokens across entire line`() {
        val parsed = LyricsUtils.parseWordTimestamps("la:0.0:0.2|la:0.2:0.4|la:0.4:0.6")

        assertNotNull(parsed)
        assertEquals(listOf(true, true, false), parsed!!.map { it.hasTrailingSpace })
    }

    @Test
    fun `parseWordTimestamps handles single token, trailing pipe, colons in text, and blank data`() {
        assertNull(LyricsUtils.parseWordTimestamps(""))
        assertNull(LyricsUtils.parseWordTimestamps("   "))

        val single = LyricsUtils.parseWordTimestamps("solo:1.0:2.0")
        assertNotNull(single)
        assertEquals(1, single!!.size)
        assertFalse(single[0].hasTrailingSpace)

        val withTrailingPipe = LyricsUtils.parseWordTimestamps("hi:0.0:0.5|there:0.5:1.0|")
        assertNotNull(withTrailingPipe)
        assertEquals(listOf(true, false), withTrailingPipe!!.map { it.hasTrailingSpace })

        val withColonText = LyricsUtils.parseWordTimestamps("12:30:0.0:0.5|now:0.5:1.0")
        assertNotNull(withColonText)
        assertEquals("12:30", withColonText!![0].text)
        assertTrue(withColonText[0].hasTrailingSpace)
        assertFalse(withColonText[1].hasTrailingSpace)
    }
}
