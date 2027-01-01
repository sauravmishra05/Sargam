/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.constants

import com.metrolist.music.ui.screens.OptionStats
import java.time.LocalDateTime
import java.time.ZoneOffset

enum class StatPeriod {
    WEEK_1,
    MONTH_1,
    MONTH_3,
    MONTH_6,
    YEAR_1,
    ALL,
    ;

    fun toLocalDateTime(): LocalDateTime =
        when (this) {
            WEEK_1 ->
                LocalDateTime
                    .now()
                    .minusWeeks(1)

            MONTH_1 ->
                LocalDateTime
                    .now()
                    .minusMonths(1)

            MONTH_3 ->
                LocalDateTime
                    .now()
                    .minusMonths(3)

            MONTH_6 ->
                LocalDateTime
                    .now()
                    .minusMonths(6)

            YEAR_1 ->
                LocalDateTime
                    .now()
                    .minusMonths(12)

            ALL -> LocalDateTime.of(1970, 1, 1, 0, 0)
        }
}

fun statToPeriod(
    selection: OptionStats,
    test: Int,
    now: LocalDateTime = LocalDateTime.now(),
): LocalDateTime {
    val offset = test.coerceAtLeast(0)
    return when (selection) {
        OptionStats.WEEKS -> {
            now
                .minusWeeks(offset.toLong())
                .minusDays(1)
        }

        OptionStats.MONTHS -> {
            now
                .toLocalDate()
                .withDayOfMonth(1)
                .minusMonths(offset.toLong())
                .atStartOfDay()
        }

        OptionStats.YEARS -> {
            now
                .toLocalDate()
                .withDayOfYear(1)
                .minusYears(offset.toLong())
                .atStartOfDay()
        }

        OptionStats.CONTINUOUS -> {
            val index = if (offset >= StatPeriod.entries.size) 0 else offset
            StatPeriod.entries[index].toLocalDateTime()
        }
    }
}

fun buildYearlyStatsChips(
    currentDate: LocalDateTime,
    firstEventTimestamp: LocalDateTime?,
): List<Pair<Int, String>> {
    if (firstEventTimestamp == null) return emptyList()
    val startYear = currentDate.year
    val firstYear = firstEventTimestamp.year
    if (firstYear > startYear) return emptyList()
    return (0..(startYear - firstYear)).map { index ->
        index to "${startYear - index}"
    }
}
