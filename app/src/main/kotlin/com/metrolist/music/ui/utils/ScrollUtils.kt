/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.utils

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.util.packInts
import androidx.compose.ui.util.unpackInt1
import androidx.compose.ui.util.unpackInt2
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun LazyListState.isScrollingUp(): Boolean {
    var scrollingUp by remember(this) { mutableStateOf(true) }
    LaunchedEffect(this) {
        var previousIndex = firstVisibleItemIndex
        var previousScrollOffset = firstVisibleItemScrollOffset
        snapshotFlow { packInts(firstVisibleItemIndex, firstVisibleItemScrollOffset) }
            .distinctUntilChanged()
            .collect { packed ->
                val currentIndex = unpackInt1(packed)
                val currentOffset = unpackInt2(packed)
                val newDirection = if (previousIndex != currentIndex) {
                    previousIndex > currentIndex
                } else {
                    previousScrollOffset >= currentOffset
                }
                previousIndex = currentIndex
                previousScrollOffset = currentOffset
                if (scrollingUp != newDirection) {
                    scrollingUp = newDirection
                }
            }
    }
    return scrollingUp
}

@Composable
fun LazyGridState.isScrollingUp(): Boolean {
    var scrollingUp by remember(this) { mutableStateOf(true) }
    LaunchedEffect(this) {
        var previousIndex = firstVisibleItemIndex
        var previousScrollOffset = firstVisibleItemScrollOffset
        snapshotFlow { packInts(firstVisibleItemIndex, firstVisibleItemScrollOffset) }
            .distinctUntilChanged()
            .collect { packed ->
                val currentIndex = unpackInt1(packed)
                val currentOffset = unpackInt2(packed)
                val newDirection = if (previousIndex != currentIndex) {
                    previousIndex > currentIndex
                } else {
                    previousScrollOffset >= currentOffset
                }
                previousIndex = currentIndex
                previousScrollOffset = currentOffset
                if (scrollingUp != newDirection) {
                    scrollingUp = newDirection
                }
            }
    }
    return scrollingUp
}

@Composable
fun ScrollState.isScrollingUp(): Boolean {
    var scrollingUp by remember(this) { mutableStateOf(true) }
    LaunchedEffect(this) {
        var previousScrollOffset = value
        snapshotFlow { value }
            .distinctUntilChanged()
            .collect { currentOffset ->
                val newDirection = previousScrollOffset >= currentOffset
                previousScrollOffset = currentOffset
                if (scrollingUp != newDirection) {
                    scrollingUp = newDirection
                }
            }
    }
    return scrollingUp
}
