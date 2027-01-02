// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The hour at which a new journal day starts. Before it, notes still belong to the previous day,
 * so with a 3 AM start a note written at 1 AM on Friday is one of Thursday's notes.
 */
object DayStart {
    const val DEFAULT_HOUR: Int = 3

    /** Hours offered in Settings, from midnight to 6 AM. */
    val HOURS: IntRange = 0..6

    /** The journal day that [epochMs] belongs to, by the wall clock in [zone]. */
    fun journalDate(epochMs: Long, zone: ZoneId, dayStartHour: Int): LocalDate {
        val local = Instant.ofEpochMilli(epochMs).atZone(zone)
        val date = local.toLocalDate()
        return if (local.hour < dayStartHour) date.minusDays(1) else date
    }
}
