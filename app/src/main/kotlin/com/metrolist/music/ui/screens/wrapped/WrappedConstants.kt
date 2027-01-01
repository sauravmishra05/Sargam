/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.wrapped

import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.format.DateTimeFormatter
import java.util.Locale

object WrappedConstants {
    fun resolveWrappedYear(date: LocalDate = LocalDate.now()): Int =
        if (date.month == Month.JANUARY) {
            date.year - 1
        } else {
            date.year
        }

    fun resolveWrappedYear(clock: Clock): Int = resolveWrappedYear(LocalDate.now(clock))

    fun isWrappedSeason(date: LocalDate = LocalDate.now()): Boolean =
        date.month == Month.DECEMBER || date.month == Month.JANUARY

    fun shouldShowWrappedCard(
        date: LocalDate,
        showWrappedPref: Boolean,
        seenYear: Int?,
        legacySeen: Boolean,
    ): Boolean {
        val targetYear = resolveWrappedYear(date)
        val hasSeenTargetYear =
            when {
                seenYear != null -> seenYear == targetYear
                legacySeen && targetYear == 2025 -> true
                else -> false
            }
        return showWrappedPref || (isWrappedSeason(date) && !hasSeenTargetYear)
    }

    /**
     * Returns the inclusive local timestamp bounds covering Jan 1 00:00:00.000
     * through Dec 31 23:59:59.999 for [year].
     */
    fun yearDateRange(year: Int): Pair<LocalDateTime, LocalDateTime> {
        val from = LocalDateTime.of(year, Month.JANUARY, 1, 0, 0, 0, 0)
        val to = LocalDateTime.of(year, Month.DECEMBER, 31, 23, 59, 59, 999_000_000)
        return from to to
    }

    fun formatDateRange(year: Int, locale: Locale = Locale.getDefault()): String {
        val start = LocalDate.of(year, Month.JANUARY, 1)
        val end = LocalDate.of(year, Month.DECEMBER, 31)
        val startFormatter = DateTimeFormatter.ofPattern("MMM d", locale)
        val endFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", locale)
        return "${start.format(startFormatter)} – ${end.format(endFormatter)}"
    }

    fun playlistName(year: Int): String = "Sargam $year"
}
