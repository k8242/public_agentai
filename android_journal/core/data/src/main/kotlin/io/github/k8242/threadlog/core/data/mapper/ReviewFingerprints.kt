// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data.mapper

import io.github.k8242.threadlog.core.data.local.entity.NoteReviewEntity
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.NoteReview
import io.github.k8242.threadlog.core.model.NoteReviewChange
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.core.parser.ContentHasher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Fingerprints of what a review covers. `updated_at_ms` can't stand in for them: changing a TODO's
 * priority moves it, and a row edited by hand in Google Sheets doesn't.
 *
 * They are stored and backed up, so changing how one is computed would mark everything as changed.
 */
internal object ReviewFingerprints {
    private const val DONE = "done:"
    private const val OPEN = "open:"

    /** A note's text, images and whether its TODO is done. */
    fun note(bodyRaw: String, attachmentSha256s: Collection<String>, isTaskDone: Boolean): String =
        (if (isTaskDone) DONE else OPEN) +
            hash(listOf(bodyRaw, attachmentSha256s.map { it.lowercase() }.sorted().joinToString(",")))

    fun note(details: EntryWithDetails): String = note(
        bodyRaw = details.entry.bodyRaw,
        attachmentSha256s = details.attachments.map { it.sha256 },
        isTaskDone = details.entry.taskStatus == TaskStatus.DONE,
    )

    /**
     * Everything about a note that its week's summary prints. Link titles are left out because they
     * load by themselves, and archiving because a copy already made is still correct.
     */
    fun inWeek(details: EntryWithDetails): String {
        val entry = details.entry
        return hash(
            listOf(
                entry.bodyRaw,
                entry.localDate,
                entry.replyToId.orEmpty(),
                entry.taskStatus.name,
                entry.taskPriority.name,
                entry.isHighlighted.toString(),
                entry.reactions.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted().joinToString(","),
                details.visibleTags.map { it.tag.fullPath }.sorted().joinToString(","),
            ),
        )
    }

    /** Length prefixes keep text from moving between parts without changing the hash. */
    private fun hash(parts: List<String>): String =
        ContentHasher.sha256Hex(parts.joinToString("\n") { "${it.length}:$it" })

    fun changeBetween(reviewed: String, current: String): NoteReviewChange? = when {
        reviewed == current -> null
        reviewed.substringAfter(':') != current.substringAfter(':') -> NoteReviewChange.EDITED
        current.startsWith(DONE) -> NoteReviewChange.TODO_COMPLETED
        else -> NoteReviewChange.TODO_REOPENED
    }
}

internal fun NoteReviewEntity.toDomain(): NoteReview? =
    if (isReviewed) {
        NoteReview(
            markedAtMs = markedAtMs,
            change = ReviewFingerprints.changeBetween(reviewedFingerprint, currentFingerprint),
        )
    } else {
        null
    }

internal object NoteFingerprintsJsonCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(fingerprints: Map<String, String>): String = json.encodeToString(fingerprints)

    fun decode(raw: String): Map<String, String> =
        runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
}
