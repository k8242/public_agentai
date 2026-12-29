// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data

import androidx.paging.testing.asSnapshot
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.BackupFormat
import io.github.k8242.threadlog.core.model.BackupWorkbook
import io.github.k8242.threadlog.core.model.ChatFeedFilter
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.NoteReview
import io.github.k8242.threadlog.core.model.NoteReviewChange
import io.github.k8242.threadlog.core.model.ReviewBackup
import io.github.k8242.threadlog.core.model.ReviewFilter
import io.github.k8242.threadlog.core.model.SyncDiffPreview
import io.github.k8242.threadlog.core.model.SyncMetaRecord
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.core.model.WEEKLY_SUMMARY_TAG_PATH
import io.github.k8242.threadlog.core.model.WeekReview
import io.github.k8242.threadlog.core.model.WeekReviewChangeKind
import io.github.k8242.threadlog.core.model.contract.PendingAttachment
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test

class ReviewMarksTest {

    private lateinit var graph: TestDataGraph
    private val entries get() = graph.entryRepository
    private val weeks get() = graph.weekReviewRepository

    @Before
    fun setUp() {
        graph = TestDatabaseFactory.createGraph()
    }

    @After
    fun tearDown() {
        graph.close()
    }

    private suspend fun note(
        body: String,
        iso: String = "2026-11-24T10:00:00Z",
        taskStatus: TaskStatus = TaskStatus.NONE,
        tagIds: List<String> = emptyList(),
        images: List<PendingAttachment> = emptyList(),
    ): String = entries.createEntry(
        bodyRaw = body,
        userTagIds = tagIds,
        pendingAttachments = images,
        nowMs = Instant.parse(iso).toEpochMilli(),
        zoneId = "UTC",
        taskStatus = taskStatus,
    ).entry.id

    private fun image(name: String, sha256: String) = PendingAttachment(
        localFilename = name,
        mimeType = "image/webp",
        byteSize = 10L,
        width = 1,
        height = 1,
        sha256 = sha256,
    )

    private suspend fun review(id: String): NoteReview? = entries.getEntry(id)!!.review

    private suspend fun weekNotes(vararg ids: String): List<EntryWithDetails> = ids.map { entries.getEntry(it)!! }

    private suspend fun weekReview(): WeekReview? = weeks.observeWeekReview(MONDAY).first()

    private suspend fun weekChanges() = weekReview()!!.changes.map { it.entryId to it.kind }

    @Test
    fun editingANoteTurnsItsMarkOff_andUndoingTheEditTurnsItBackOn() = runTest {
        val id = note("Original")
        assertThat(review(id)).isNull()

        entries.setReviewed(listOf(id), true, nowMs = MARKED_AT)
        assertThat(review(id)).isEqualTo(NoteReview(MARKED_AT))

        entries.editEntry(id, "Changed")
        assertThat(review(id)).isEqualTo(NoteReview(MARKED_AT, NoteReviewChange.EDITED))
        entries.editEntry(id, "Original")
        assertThat(review(id)).isEqualTo(NoteReview(MARKED_AT))

        entries.editEntry(id, "Changed")
        entries.setReviewed(listOf(id), true, nowMs = MARKED_AT + 1)
        assertThat(review(id)).isEqualTo(NoteReview(MARKED_AT + 1))

        entries.setReviewed(listOf(id), false)
        assertThat(review(id)).isNull()
    }

    @Test
    fun completingOrReopeningATodoTurnsItsMarkOff() = runTest {
        val open = note("Open", taskStatus = TaskStatus.TODO)
        val done = note("Done", taskStatus = TaskStatus.DONE)
        entries.setReviewed(listOf(open, done), true, nowMs = MARKED_AT)

        entries.setTaskStatus(open, TaskStatus.DONE)
        entries.setTaskStatus(done, TaskStatus.TODO)

        assertThat(review(open)?.change).isEqualTo(NoteReviewChange.TODO_COMPLETED)
        assertThat(review(done)?.change).isEqualTo(NoteReviewChange.TODO_REOPENED)
    }

    @Test
    fun addingAnImageCountsAsAnEdit() = runTest {
        val id = note("With image", images = listOf(image("a.webp", "aa")))
        entries.setReviewed(listOf(id), true, nowMs = MARKED_AT)

        entries.editEntry(id, "With image", addedAttachments = listOf(image("b.webp", "bb")))

        assertThat(review(id)?.change).isEqualTo(NoteReviewChange.EDITED)
    }

    @Test
    fun organisingANoteKeepsItsMark() = runTest {
        val tag = graph.tagRepository.createOrGetTagByPath("topics/work")
        val id = note("Task", taskStatus = TaskStatus.TODO)
        entries.setReviewed(listOf(id), true, nowMs = MARKED_AT)

        entries.setTaskPriority(id, TaskPriority.HIGH)
        entries.setHighlighted(id, true)
        entries.toggleReaction(id, "\uD83D\uDC4D")
        graph.tagRepository.setUserTag(id, tag.id, true)
        entries.setArchived(id, true)

        assertThat(review(id)).isEqualTo(NoteReview(MARKED_AT))
    }

    @Test
    fun filtersShowNotReviewedAndChangedNotes() = runTest {
        val reviewed = note("Reviewed", "2026-11-23T10:00:00Z")
        val changed = note("Changed", "2026-11-24T10:00:00Z")
        val cleared = note("Cleared", "2026-11-25T10:00:00Z")
        val untouched = note("Untouched", "2026-11-26T10:00:00Z")
        entries.setReviewed(listOf(reviewed, changed, cleared), true, nowMs = MARKED_AT)
        entries.setReviewed(listOf(cleared), false, nowMs = MARKED_AT + 1)
        entries.editEntry(changed, "Changed again")

        val notReviewed = ChatFeedFilter.All(reviewFilter = ReviewFilter.NOT_REVIEWED)
        assertThat(entries.observePagedEntries(notReviewed).asSnapshot().map { it.entry.id })
            .containsExactly(untouched, cleared).inOrder()
        assertThat(entries.findEntryOffset(cleared, notReviewed)).isEqualTo(1)
        assertThat(entries.findEntryOffset(reviewed, notReviewed)).isNull()
        assertThat(entries.observeTimelineDateBuckets(notReviewed).first().map { it.localDate })
            .containsExactly("2026-11-26", "2026-11-25").inOrder()

        val changedOnly = ChatFeedFilter.All(reviewFilter = ReviewFilter.CHANGED)
        assertThat(entries.observePagedEntries(changedOnly).asSnapshot().map { it.entry.id }).containsExactly(changed)
        assertThat(entries.findEntryOffset(changed, changedOnly)).isEqualTo(0)
    }

    @Test
    fun markingAWeekMarksItsNotes_andClearingItKeepsTheirMarks() = runTest {
        val a = note("A")
        val b = note("B")
        weeks.markWeekReviewed(MONDAY, weekNotes(a, b), nowMs = MARKED_AT)

        assertThat(weekReview()).isEqualTo(WeekReview(MARKED_AT))
        assertThat(weeks.observeWeekReviews().first()).containsExactly(MONDAY, WeekReview(MARKED_AT))
        assertThat(listOf(review(a), review(b))).containsExactly(NoteReview(MARKED_AT), NoteReview(MARKED_AT))

        weeks.clearWeekReviewed(MONDAY)
        assertThat(weekReview()).isNull()
        assertThat(weeks.observeWeekReviews().first()).isEmpty()
        assertThat(review(a)).isEqualTo(NoteReview(MARKED_AT))
    }

    @Test
    fun aWeekListsNotesAddedChangedAndRemovedSinceItWasMarked() = runTest {
        val edited = note("Edited")
        val deleted = note("Deleted")
        val prioritised = note("Prioritised", taskStatus = TaskStatus.TODO)
        weeks.markWeekReviewed(MONDAY, weekNotes(edited, deleted, prioritised), nowMs = MARKED_AT)

        entries.editEntry(edited, "Edited now")
        entries.softDeleteEntry(deleted)
        entries.setTaskPriority(prioritised, TaskPriority.HIGH)
        val added = note("Added", "2026-11-29T23:00:00Z")
        note("Next week", "2026-11-30T00:00:00Z")

        assertThat(weekChanges()).containsExactly(
            edited to WeekReviewChangeKind.CHANGED,
            deleted to WeekReviewChangeKind.REMOVED,
            prioritised to WeekReviewChangeKind.CHANGED,
            added to WeekReviewChangeKind.ADDED,
        )
        // Only the edit touches a note's own mark.
        assertThat(review(edited)?.isCurrent).isFalse()
        assertThat(review(prioritised)?.isCurrent).isTrue()
    }

    @Test
    fun imagesArchivingAndSavedSummariesLeaveTheWeekMarkOn() = runTest {
        val a = note("A")
        val b = note("B")
        weeks.markWeekReviewed(MONDAY, weekNotes(a, b), nowMs = MARKED_AT)

        entries.editEntry(a, "A", addedAttachments = listOf(image("a.webp", "aa")))
        entries.setArchived(b, true)
        val summaryTag = graph.tagRepository.createOrGetTagByPath(WEEKLY_SUMMARY_TAG_PATH)
        note("Saved summary", tagIds = listOf(summaryTag.id))

        assertThat(weekReview()).isEqualTo(WeekReview(MARKED_AT))
        assertThat(review(a)?.change).isEqualTo(NoteReviewChange.EDITED)
    }

    @Test
    fun markingAWeekCoversTheVersionThatWasCopied() = runTest {
        val id = note("Copied")
        val copied = weekNotes(id)
        entries.editEntry(id, "Edited after copying")

        weeks.markWeekReviewed(MONDAY, copied, nowMs = MARKED_AT)

        assertThat(weekChanges()).containsExactly(id to WeekReviewChangeKind.CHANGED)
        assertThat(review(id)?.change).isEqualTo(NoteReviewChange.EDITED)
    }

    @Test
    fun restoringABackupTakesNewerMarksOnly() = runTest {
        val a = note("A")
        val b = note("B")
        weeks.markWeekReviewed(MONDAY, weekNotes(a, b), nowMs = MARKED_AT)
        val backup = graph.backupDataGateway.exportReviews()

        entries.setReviewed(listOf(a), false, nowMs = MARKED_AT + 1)
        restore(backup)
        assertThat(review(a)).isNull()

        graph.database.reviewDao().putNoteReview(
            graph.database.reviewDao().getNoteReviews(listOf(a)).single().copy(markedAtMs = MARKED_AT - 1),
        )
        entries.editEntry(a, "A edited")
        weeks.clearWeekReviewed(MONDAY, nowMs = MARKED_AT - 1)
        restore(backup)
        assertThat(review(a)).isEqualTo(NoteReview(MARKED_AT, NoteReviewChange.EDITED))
        assertThat(review(b)).isEqualTo(NoteReview(MARKED_AT))
        assertThat(weekChanges()).containsExactly(a to WeekReviewChangeKind.CHANGED)
        assertThat(graph.backupDataGateway.exportReviews()).isEqualTo(backup)
    }

    private suspend fun restore(reviews: ReviewBackup) = graph.backupDataGateway.applyMergeRestore(
        diff = SyncDiffPreview(
            sourceFormat = BackupFormat.ZIP_JSON_MEDIA,
            newItems = emptyList(),
            editedItems = emptyList(),
            deletedItems = emptyList(),
            conflicts = emptyList(),
            tagChangesCount = 0,
            missingMediaIds = emptyList(),
            remoteWorkbook = BackupWorkbook(
                entries = emptyList(),
                tags = emptyList(),
                meta = SyncMetaRecord(
                    lastExportIso = "2026-11-29T00:00:00Z",
                    entryCount = 0,
                    deviceId = "test",
                    checksum = "",
                ),
                reviews = reviews,
            ),
        ),
        resolutions = emptyMap(),
        downloadedMedia = emptyMap(),
    )

    private companion object {
        const val MONDAY = "2026-11-23"
        const val MARKED_AT = 1_800_000_000_000L
    }
}
