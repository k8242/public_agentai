// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.model

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable

/** What happened to a note after it was marked reviewed. */
enum class NoteReviewChange {
    EDITED,
    TODO_COMPLETED,
    TODO_REOPENED,
}

/**
 * The "Reviewed" mark on a note: the owner has read it or copied it elsewhere. A note whose
 * [change] is set no longer matches what was reviewed, so its toggle shows as off with the reason.
 */
data class NoteReview(
    val markedAtMs: Long,
    val change: NoteReviewChange? = null,
) {
    val isCurrent: Boolean get() = change == null
}

enum class WeekReviewChangeKind {
    ADDED,
    CHANGED,
    REMOVED,
}

/** One note that no longer matches the week as it was marked reviewed. */
data class WeekReviewChange(
    val entryId: String,
    val kind: WeekReviewChangeKind,
    val preview: String,
)

/** The "Reviewed" mark on a week's summary. Any [changes] turn the toggle off. */
data class WeekReview(
    val markedAtMs: Long,
    val changes: List<WeekReviewChange> = emptyList(),
) {
    val isCurrent: Boolean get() = changes.isEmpty()
}

private val REVIEW_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, yyyy, h:mm a", Locale.US)

/** When a mark was made, in the phone's own time zone, such as "Dec 27, 2026, 6:02 PM". */
fun formatReviewTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(epochMs).atZone(zone).format(REVIEW_TIME_FORMATTER)

/** Why a note's toggle is off, or when it was reviewed. */
fun NoteReview.label(zone: ZoneId = ZoneId.systemDefault()): String {
    val time = formatReviewTime(markedAtMs, zone)
    return when (change) {
        null -> "Reviewed $time"
        NoteReviewChange.EDITED -> "Edited since last marked on $time"
        NoteReviewChange.TODO_COMPLETED -> "TODO completed since last marked on $time"
        NoteReviewChange.TODO_REOPENED -> "TODO reopened since last marked on $time"
    }
}

/** Why a week's toggle is off, such as "2 notes changed and 1 added since last marked on …". */
fun WeekReview.label(zone: ZoneId = ZoneId.systemDefault()): String {
    val time = formatReviewTime(markedAtMs, zone)
    val counts = WeekReviewChangeKind.entries
        .sortedBy { it != WeekReviewChangeKind.CHANGED }
        .map { kind -> kind to changes.count { it.kind == kind } }
        .filter { (_, count) -> count > 0 }
        .mapIndexed { index, (kind, count) ->
            val noun = if (index > 0) "" else if (count == 1) " note" else " notes"
            "$count$noun ${kind.name.lowercase(Locale.ROOT)}"
        }
    if (counts.isEmpty()) return "Reviewed $time"
    val summary = listOf(counts.dropLast(1).joinToString(", "), counts.last())
        .filter { it.isNotEmpty() }
        .joinToString(" and ")
    return "$summary since last marked on $time"
}

/** Which notes the "All notes" feed shows, by review state. */
enum class ReviewFilter {
    ANY,
    NOT_REVIEWED,
    CHANGED,
}

/** Tag path given to weekly summaries saved as notes. They are left out of their own week. */
const val WEEKLY_SUMMARY_TAG_PATH: String = "digest/weekly"

/** A note's mark as stored in a .zip backup. */
@Serializable
data class NoteReviewRecord(
    val entryId: String,
    val isReviewed: Boolean,
    val markedAtMs: Long,
    val fingerprint: String,
)

/** A week's mark as stored in a .zip backup, with one fingerprint per note in the summary. */
@Serializable
data class WeekReviewRecord(
    val weekStart: String,             // Monday, "YYYY-MM-DD"
    val isReviewed: Boolean,
    val markedAtMs: Long,
    val noteFingerprints: Map<String, String>,
)

@Serializable
data class ReviewBackup(
    val notes: List<NoteReviewRecord> = emptyList(),
    val weeks: List<WeekReviewRecord> = emptyList(),
)
