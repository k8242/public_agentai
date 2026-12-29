// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data.repository

import io.github.k8242.threadlog.core.data.local.ThreadLogDatabase
import io.github.k8242.threadlog.core.data.local.dao.EntryDao
import io.github.k8242.threadlog.core.data.local.dao.ReviewDao
import io.github.k8242.threadlog.core.data.local.entity.NoteReviewEntity
import io.github.k8242.threadlog.core.data.local.entity.WeekReviewEntity
import io.github.k8242.threadlog.core.data.local.inReadTransaction
import io.github.k8242.threadlog.core.data.local.inWriteTransaction
import io.github.k8242.threadlog.core.data.mapper.NoteFingerprintsJsonCodec
import io.github.k8242.threadlog.core.data.mapper.ReviewFingerprints
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.WEEKLY_SUMMARY_TAG_PATH
import io.github.k8242.threadlog.core.model.WeekReview
import io.github.k8242.threadlog.core.model.WeekReviewChange
import io.github.k8242.threadlog.core.model.WeekReviewChangeKind
import io.github.k8242.threadlog.core.model.contract.WeekReviewRepository
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class DefaultWeekReviewRepository @Inject constructor(
    private val database: ThreadLogDatabase,
    private val entryDao: EntryDao,
    private val reviewDao: ReviewDao,
    private val hydrator: EntryHydrator,
) : WeekReviewRepository {

    override fun observeWeekReview(weekStart: String): Flow<WeekReview?> =
        observeReviewedTables()
            .mapLatest {
                database.inReadTransaction { reviewDao.getWeekReview(weekStart)?.let { evaluate(it) } }
            }
            .distinctUntilChanged()

    override fun observeWeekReviews(): Flow<Map<String, WeekReview>> =
        observeReviewedTables()
            .mapLatest {
                database.inReadTransaction {
                    reviewDao.getAllWeekReviews()
                        .mapNotNull { week -> evaluate(week)?.let { week.weekStart to it } }
                        .toMap()
                }
            }
            .distinctUntilChanged()

    override suspend fun markWeekReviewed(
        weekStart: String,
        entries: List<EntryWithDetails>,
        nowMs: Long,
    ) {
        database.inWriteTransaction {
            reviewDao.putWeekReview(
                WeekReviewEntity(
                    weekStart = weekStart,
                    isReviewed = true,
                    markedAtMs = nowMs,
                    noteFingerprintsJson = NoteFingerprintsJsonCodec.encode(
                        entries.associate { it.entry.id to ReviewFingerprints.inWeek(it) },
                    ),
                ),
            )
            val stored = hydrator.hydrateEntries(entries.mapNotNull { entryDao.getById(it.entry.id) })
                .associateBy { it.entry.id }
            for (reviewed in entries) {
                val current = stored[reviewed.entry.id] ?: continue
                reviewDao.putNoteReview(
                    NoteReviewEntity(
                        entryId = reviewed.entry.id,
                        isReviewed = true,
                        markedAtMs = nowMs,
                        reviewedFingerprint = ReviewFingerprints.note(reviewed),
                        currentFingerprint = ReviewFingerprints.note(current),
                    ),
                )
            }
        }
    }

    override suspend fun clearWeekReviewed(weekStart: String, nowMs: Long) {
        database.inWriteTransaction {
            val existing = reviewDao.getWeekReview(weekStart) ?: return@inWriteTransaction
            reviewDao.putWeekReview(existing.copy(isReviewed = false, markedAtMs = nowMs))
        }
    }

    private fun observeReviewedTables(): Flow<Set<String>> =
        database.invalidationTracker.createFlow(
            "week_reviews",
            "entries",
            "entry_tags",
            "tags",
            "attachments",
            emitInitialState = true,
        )

    /** Compares the week's notes with the ones it was marked with, or returns null if it isn't marked. */
    private suspend fun evaluate(week: WeekReviewEntity): WeekReview? {
        if (!week.isReviewed) return null
        val reviewed = NoteFingerprintsJsonCodec.decode(week.noteFingerprintsJson)
        val monday = LocalDate.parse(week.weekStart)
        val weekDates = (0L..6L).map { monday.plusDays(it).toString() }
        val current = hydrator
            .hydrateEntries(weekDates.flatMap { entryDao.getEntriesForDate(it) })
            .filterNot { it.isSavedSummary() }

        val changes = current.mapNotNull { details ->
            val id = details.entry.id
            val kind = when (reviewed[id]) {
                null -> WeekReviewChangeKind.ADDED
                ReviewFingerprints.inWeek(details) -> return@mapNotNull null
                else -> WeekReviewChangeKind.CHANGED
            }
            WeekReviewChange(entryId = id, kind = kind, preview = preview(details.entry.bodyPlain))
        }

        val currentIds = current.mapTo(HashSet()) { it.entry.id }
        val removals = reviewed.keys.filter { it !in currentIds }.mapNotNull { id ->
            val entry = entryDao.getById(id)
            // Archiving takes a note out of the summary, but the copy already made is still right.
            val onlyArchived = entry != null && entry.archivedAtMs != null &&
                entry.deletedAtMs == null && entry.localDate in weekDates
            if (onlyArchived) {
                null
            } else {
                WeekReviewChange(
                    entryId = id,
                    kind = WeekReviewChangeKind.REMOVED,
                    preview = preview(entry?.bodyPlain.orEmpty()),
                )
            }
        }
        return WeekReview(markedAtMs = week.markedAtMs, changes = changes + removals)
    }

    private fun EntryWithDetails.isSavedSummary(): Boolean =
        visibleTags.any { it.tag.fullPath.equals(WEEKLY_SUMMARY_TAG_PATH, ignoreCase = true) }

    private fun preview(bodyPlain: String): String =
        bodyPlain.trim().replace(WHITESPACE, " ").take(PREVIEW_MAX_CHARS)

    private companion object {
        const val PREVIEW_MAX_CHARS = 140
        val WHITESPACE = Regex("""\s+""")
    }
}
