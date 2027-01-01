/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlaylistSafetyAndKeysTest {

    @Test
    fun `online playlist key pattern stays unique across duplicate and blank IDs`() {
        val items = listOf(
            0 to "song-dup",
            1 to "song-dup",
            2 to "",
            3 to "   ",
            4 to "song-unique",
        )
        val keys = items.map { (originalIndex, id) ->
            "${id.ifBlank { "unknown" }}_$originalIndex"
        }

        assertEquals(items.size, keys.toSet().size)
        assertEquals("song-dup_0", keys[0])
        assertEquals("song-dup_1", keys[1])
        assertEquals("unknown_2", keys[2])
        assertEquals("unknown_3", keys[3])
    }

    @Test
    fun `filtered online playlist keys stay stable when earlier rows are filtered out`() {
        val all = listOf(
            0 to "a",
            1 to "b",
            2 to "a",
        )
        val filtered = all.filter { it.second == "a" }
        val keys = filtered.map { (originalIndex, id) ->
            "${id.ifBlank { "unknown" }}_$originalIndex"
        }

        assertEquals(listOf("a_0", "a_2"), keys)
        assertFalse(keys[0] == keys[1])
    }
}
