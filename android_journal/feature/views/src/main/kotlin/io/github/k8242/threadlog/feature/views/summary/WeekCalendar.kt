// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters

/** One day of a summary week, labelled the way the weekly journal format writes it (`thur`, `Thur 11/26`). */
data class SummaryDay(
    val date: LocalDate,
    val key: String,
    val label: String,
) {
    val dateKey: String get() = date.toString()
    val headerLabel: String get() = "$label ${date.monthValue}/${date.dayOfMonth}"
}

/**
 * Monday-start ISO week containing an anchor date, with its position in the year and quarter.
 *
 * Mirrors `computeWeekCalendarMeta` in `companion_web/js/ui/digest.js`. The summary is always
 * Monday to Sunday, whatever the week-start setting, so its title is the same on phone and web.
 */
data class WeekCalendar(
    val monday: LocalDate,
    val weekYear: Int,
    val weekOfYear: Int,
) {
    val sunday: LocalDate get() = monday.plusDays(6)
    val quarter: Int get() = minOf(4, (weekOfYear - 1) / WEEKS_PER_QUARTER + 1)

    /** 1..13, or 14 for the last week of a 53-week year. */
    val weekOfQuarter: Int get() = weekOfYear - (quarter - 1) * WEEKS_PER_QUARTER
    val title: String get() = "Week of $monday ($weekOfYear: $weekOfQuarter/$WEEKS_PER_QUARTER)"
    val dateRange: String get() = "$monday \u2013 $sunday"
    val yearTag: String get() = "z$weekYear"

    val days: List<SummaryDay>
        get() = DAY_NAMES.mapIndexed { offset, (key, label) ->
            SummaryDay(date = monday.plusDays(offset.toLong()), key = key, label = label)
        }

    companion object {
        const val WEEKS_PER_QUARTER = 13

        private val DAY_NAMES = listOf(
            "mon" to "Mon",
            "tue" to "Tue",
            "wed" to "Wed",
            "thur" to "Thur",
            "fri" to "Fri",
            "sat" to "Sat",
            "sun" to "Sun",
        )

        fun containing(date: LocalDate): WeekCalendar = WeekCalendar(
            monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
            weekYear = date.get(IsoFields.WEEK_BASED_YEAR),
            weekOfYear = date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR),
        )
    }
}
