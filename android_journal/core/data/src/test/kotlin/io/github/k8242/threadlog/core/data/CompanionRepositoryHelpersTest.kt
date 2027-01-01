// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data

import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.ChatFeedFilter
import io.github.k8242.threadlog.core.model.LinkPreviewMetadata
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.core.model.TodoFilterMode
import io.github.k8242.threadlog.core.model.TodoSortOrder
import io.github.k8242.threadlog.core.model.contract.PendingAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

class CompanionRepositoryHelpersTest {

    private lateinit var graph: TestDataGraph

    @Before
    fun setUp() {
        graph = TestDatabaseFactory.createGraph()
    }

    @After
    fun tearDown() {
        graph.close()
    }

    /** The cheap pre-check in EntryDao must never let a placeholder through or hide a real note. */
    @Test
    fun hiddenPlaceholders_areRecognisedInEveryForm_andSimilarNotesStayVisible() = runTest {
        val rtl = "\u200F"
        val hidden = listOf(
            "<Media omitted>",
            "IMAGE OMITTED",
            "Alex: video omitted",
            "This message was deleted.",
            "You deleted this message",
            "$rtl<Media omitted>",
            "<Media om${rtl}itted>",
            "<attached: photo.jpg>",
            "<atta\u202Cched: photo.jpg>",
        )
        val visible = listOf(
            "I omitted the last step",
            "Alex deleted this message yesterday",
            "see <attached: photo.jpg> for details",
            "Plain note",
            "${rtl}Plain note with a direction mark",
        )
        (hidden + visible).forEachIndexed { index, body ->
            graph.entryRepository.createEntry(
                bodyRaw = body,
                userTagIds = emptyList(),
                nowMs = 1_763_600_000_000L + index,
                zoneId = "UTC",
            )
        }

        val shown = graph.entryRepository.getEntriesPage(ChatFeedFilter.All())

        assertThat(shown.map { it.entry.bodyRaw }).containsExactlyElementsIn(visible.reversed()).inOrder()
        assertThat(graph.entryRepository.observeDrawerOverview().first().totalEntryCount).isEqualTo(visible.size)
    }

    @Test
    fun getEntriesPage_allFilter_variantsHiddenPlaceholdersAndHydration() = runTest {
        val workTag = graph.tagRepository.createOrGetTagByPath("projects/companion")
        val t0 = 1_763_600_000_000L

        val untaggedNote = graph.entryRepository.createEntry(
            bodyRaw = "Untagged note https://example.com/a",
            userTagIds = emptyList(),
            pendingAttachments = listOf(
                PendingAttachment(
                    localFilename = "media/img1.webp",
                    mimeType = "image/webp",
                    byteSize = 42_000L,
                    width = 800,
                    height = 600,
                    sha256 = "sha-img1",
                ),
            ),
            nowMs = t0,
            zoneId = "UTC",
        )
        val taggedNote = graph.entryRepository.createEntry(
            bodyRaw = "Tagged note replying to first",
            userTagIds = listOf(workTag.id),
            replyToId = untaggedNote.entry.id,
            nowMs = t0 + 1_000L,
            zoneId = "UTC",
        )
        val untaggedTodo = graph.entryRepository.createEntry(
            bodyRaw = "Untagged open task",
            userTagIds = emptyList(),
            nowMs = t0 + 2_000L,
            zoneId = "UTC",
            taskStatus = TaskStatus.TODO,
            taskPriority = TaskPriority.HIGH,
        )
        val hiddenPlaceholder = graph.entryRepository.createEntry(
            bodyRaw = "<Media omitted>",
            userTagIds = emptyList(),
            nowMs = t0 + 3_000L,
            zoneId = "UTC",
        )
        val archivedNote = graph.entryRepository.createEntry(
            bodyRaw = "Archived entry",
            userTagIds = listOf(workTag.id),
            nowMs = t0 + 4_000L,
            zoneId = "UTC",
        )
        graph.entryRepository.setArchived(archivedNote.entry.id, archived = true, nowMs = t0 + 4_500L)

        val deletedNote = graph.entryRepository.createEntry(
            bodyRaw = "Deleted entry",
            userTagIds = emptyList(),
            nowMs = t0 + 5_000L,
            zoneId = "UTC",
        )
        graph.entryRepository.softDeleteEntry(deletedNote.entry.id, nowMs = t0 + 5_500L)

        // Default All excludes hidden placeholders, archived, and deleted entries (newest first).
        val defaultAll = graph.entryRepository.getEntriesPage(ChatFeedFilter.All())
        assertThat(defaultAll.map { it.entry.id }).containsExactly(
            untaggedTodo.entry.id,
            taggedNote.entry.id,
            untaggedNote.entry.id,
        ).inOrder()

        // Verify full hydration (tags, bookmarks, attachments, reply preview).
        val hydratedUntagged = defaultAll.first { it.entry.id == untaggedNote.entry.id }
        assertThat(hydratedUntagged.bookmarks).hasSize(1)
        assertThat(hydratedUntagged.attachments).hasSize(1)
        val hydratedTagged = defaultAll.first { it.entry.id == taggedNote.entry.id }
        assertThat(hydratedTagged.visibleTags.map { it.tag.fullPath }).containsExactly("projects/companion")
        assertThat(hydratedTagged.replyPreview?.entryId).isEqualTo(untaggedNote.entry.id)

        // includeHiddenPlaceholders = true includes "<Media omitted>".
        val withHidden = graph.entryRepository.getEntriesPage(
            filter = ChatFeedFilter.All(),
            includeHiddenPlaceholders = true,
        )
        assertThat(withHidden.map { it.entry.id }).containsExactly(
            hiddenPlaceholder.entry.id,
            untaggedTodo.entry.id,
            taggedNote.entry.id,
            untaggedNote.entry.id,
        ).inOrder()

        // All(untaggedOnly = true) excludes taggedNote.
        val untaggedOnly = graph.entryRepository.getEntriesPage(
            filter = ChatFeedFilter.All(untaggedOnly = true),
        )
        assertThat(untaggedOnly.map { it.entry.id }).containsExactly(
            untaggedTodo.entry.id,
            untaggedNote.entry.id,
        ).inOrder()

        // All(hideTodos = true) excludes untaggedTodo.
        val hideTodos = graph.entryRepository.getEntriesPage(
            filter = ChatFeedFilter.All(hideTodos = true),
        )
        assertThat(hideTodos.map { it.entry.id }).containsExactly(
            taggedNote.entry.id,
            untaggedNote.entry.id,
        ).inOrder()

        // All(untaggedOnly = true, hideTodos = true) leaves only untagged non-todo note.
        val untaggedAndHideTodos = graph.entryRepository.getEntriesPage(
            filter = ChatFeedFilter.All(untaggedOnly = true, hideTodos = true),
        )
        assertThat(untaggedAndHideTodos.map { it.entry.id }).containsExactly(
            untaggedNote.entry.id,
        ).inOrder()
    }

    @Test
    fun getEntriesPage_todosFilter_modesPrioritiesSortAndTagScope() = runTest {
        val subTag = graph.tagRepository.createOrGetTagByPath("projects/companion/server")
        val otherTag = graph.tagRepository.createOrGetTagByPath("topics/reading")
        val t0 = 1_763_600_000_000L

        val lowOldOpen = graph.entryRepository.createEntry(
            bodyRaw = "Low priority server task",
            userTagIds = listOf(subTag.id),
            nowMs = t0,
            zoneId = "UTC",
            taskStatus = TaskStatus.TODO,
            taskPriority = TaskPriority.LOW,
        )
        val highMidOpen = graph.entryRepository.createEntry(
            bodyRaw = "High priority server task",
            userTagIds = listOf(subTag.id),
            nowMs = t0 + 1_000L,
            zoneId = "UTC",
            taskStatus = TaskStatus.TODO,
            taskPriority = TaskPriority.HIGH,
        )
        val medNewOpenOther = graph.entryRepository.createEntry(
            bodyRaw = "Medium priority reading task",
            userTagIds = listOf(otherTag.id),
            nowMs = t0 + 2_000L,
            zoneId = "UTC",
            taskStatus = TaskStatus.TODO,
            taskPriority = TaskPriority.MEDIUM,
        )
        val highDone = graph.entryRepository.createEntry(
            bodyRaw = "Completed server task",
            userTagIds = listOf(subTag.id),
            nowMs = t0 + 3_000L,
            zoneId = "UTC",
            taskStatus = TaskStatus.DONE,
            taskPriority = TaskPriority.HIGH,
        )
        // Regular non-todo entry should never appear in Todos feed.
        graph.entryRepository.createEntry(
            bodyRaw = "Regular note",
            userTagIds = listOf(subTag.id),
            nowMs = t0 + 4_000L,
            zoneId = "UTC",
        )

        val openNewest = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.Todos(mode = TodoFilterMode.OPEN, sortOrder = TodoSortOrder.NEWEST),
        )
        assertThat(openNewest.map { it.entry.id }).containsExactly(
            medNewOpenOther.entry.id,
            highMidOpen.entry.id,
            lowOldOpen.entry.id,
        ).inOrder()

        val openByPriority = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.Todos(mode = TodoFilterMode.OPEN, sortOrder = TodoSortOrder.PRIORITY),
        )
        assertThat(openByPriority.map { it.entry.id }).containsExactly(
            highMidOpen.entry.id,
            medNewOpenOther.entry.id,
            lowOldOpen.entry.id,
        ).inOrder()

        val doneOnly = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.Todos(mode = TodoFilterMode.DONE),
        )
        assertThat(doneOnly.map { it.entry.id }).containsExactly(highDone.entry.id)

        val allHighInProjectsSubtree = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.Todos(
                mode = TodoFilterMode.ALL,
                priorityFilter = TaskPriority.HIGH,
                sortOrder = TodoSortOrder.NEWEST,
                tagFullPath = "projects/companion",
            ),
        )
        assertThat(allHighInProjectsSubtree.map { it.entry.id }).containsExactly(
            highDone.entry.id,
            highMidOpen.entry.id,
        ).inOrder()
    }

    @Test
    fun getEntriesPage_tagSubtree_subTagAndTodoMode_andArchived() = runTest {
        val parentTag = graph.tagRepository.createOrGetTagByPath("projects/companion")
        val subTag = graph.tagRepository.createOrGetTagByPath("projects/companion/ui")
        val otherTag = graph.tagRepository.createOrGetTagByPath("topics/misc")
        val t0 = 1_763_600_000_000L

        val parentNote = graph.entryRepository.createEntry(
            bodyRaw = "Parent project note",
            userTagIds = listOf(parentTag.id),
            nowMs = t0,
            zoneId = "UTC",
        )
        val subLowTodo = graph.entryRepository.createEntry(
            bodyRaw = "UI low todo",
            userTagIds = listOf(subTag.id),
            nowMs = t0 + 1_000L,
            zoneId = "UTC",
            taskStatus = TaskStatus.TODO,
            taskPriority = TaskPriority.LOW,
        )
        val subHighTodo = graph.entryRepository.createEntry(
            bodyRaw = "UI high todo",
            userTagIds = listOf(subTag.id),
            nowMs = t0 + 2_000L,
            zoneId = "UTC",
            taskStatus = TaskStatus.TODO,
            taskPriority = TaskPriority.HIGH,
        )
        val subDoneTodo = graph.entryRepository.createEntry(
            bodyRaw = "UI done todo",
            userTagIds = listOf(subTag.id),
            nowMs = t0 + 3_000L,
            zoneId = "UTC",
            taskStatus = TaskStatus.DONE,
            taskPriority = TaskPriority.MEDIUM,
        )
        val archivedOld = graph.entryRepository.createEntry(
            bodyRaw = "Archived older",
            userTagIds = listOf(otherTag.id),
            nowMs = t0 + 4_000L,
            zoneId = "UTC",
        )
        graph.entryRepository.setArchived(archivedOld.entry.id, archived = true, nowMs = t0 + 4_500L)
        val archivedNew = graph.entryRepository.createEntry(
            bodyRaw = "Archived newer",
            userTagIds = listOf(subTag.id),
            nowMs = t0 + 5_000L,
            zoneId = "UTC",
        )
        graph.entryRepository.setArchived(archivedNew.entry.id, archived = true, nowMs = t0 + 5_500L)

        // Parent subtree includes parent + subTag active entries.
        val parentFeed = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.TagSubtree(
                tagId = parentTag.id,
                fullPath = parentTag.fullPath,
                displayLabel = "companion",
            ),
        )
        assertThat(parentFeed.map { it.entry.id }).containsExactly(
            subDoneTodo.entry.id,
            subHighTodo.entry.id,
            subLowTodo.entry.id,
            parentNote.entry.id,
        ).inOrder()

        // Narrowed by selectedSubTagPath excludes parentNote.
        val subTagFeed = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.TagSubtree(
                tagId = parentTag.id,
                fullPath = parentTag.fullPath,
                displayLabel = "companion",
                selectedSubTagId = subTag.id,
                selectedSubTagPath = subTag.fullPath,
            ),
        )
        assertThat(subTagFeed.map { it.entry.id }).containsExactly(
            subDoneTodo.entry.id,
            subHighTodo.entry.id,
            subLowTodo.entry.id,
        ).inOrder()

        // SubTag + todoFilterMode = OPEN sorted by PRIORITY.
        val subTagOpenTodos = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.TagSubtree(
                tagId = parentTag.id,
                fullPath = parentTag.fullPath,
                displayLabel = "companion",
                selectedSubTagId = subTag.id,
                selectedSubTagPath = subTag.fullPath,
                todoFilterMode = TodoFilterMode.OPEN,
                todoSortOrder = TodoSortOrder.PRIORITY,
            ),
        )
        assertThat(subTagOpenTodos.map { it.entry.id }).containsExactly(
            subHighTodo.entry.id,
            subLowTodo.entry.id,
        ).inOrder()

        // SubTag + todoFilterMode = ALL + priorityFilter = MEDIUM.
        val subTagMediumTodos = graph.entryRepository.getEntriesPage(
            ChatFeedFilter.TagSubtree(
                tagId = parentTag.id,
                fullPath = parentTag.fullPath,
                displayLabel = "companion",
                selectedSubTagId = subTag.id,
                selectedSubTagPath = subTag.fullPath,
                todoFilterMode = TodoFilterMode.ALL,
                priorityFilter = TaskPriority.MEDIUM,
            ),
        )
        assertThat(subTagMediumTodos.map { it.entry.id }).containsExactly(subDoneTodo.entry.id)

        // Archived feed returns only archived entries newest-first.
        val archivedFeed = graph.entryRepository.getEntriesPage(ChatFeedFilter.Archived)
        assertThat(archivedFeed.map { it.entry.id }).containsExactly(
            archivedNew.entry.id,
            archivedOld.entry.id,
        ).inOrder()
    }

    @Test
    fun getEntriesPage_paginationLimitOffsetAndClamping() = runTest {
        val t0 = 1_763_600_000_000L
        val created = (1..5).map { idx ->
            graph.entryRepository.createEntry(
                bodyRaw = "Entry #$idx",
                userTagIds = emptyList(),
                nowMs = t0 + idx * 1_000L,
                zoneId = "UTC",
            )
        }
        // Newest-first order: [5, 4, 3, 2, 1]
        val expectedNewestFirst = created.reversed().map { it.entry.id }

        val page1 = graph.entryRepository.getEntriesPage(limit = 2, offset = 0)
        assertThat(page1.map { it.entry.id }).containsExactly(expectedNewestFirst[0], expectedNewestFirst[1]).inOrder()

        val page2 = graph.entryRepository.getEntriesPage(limit = 2, offset = 2)
        assertThat(page2.map { it.entry.id }).containsExactly(expectedNewestFirst[2], expectedNewestFirst[3]).inOrder()

        val page3 = graph.entryRepository.getEntriesPage(limit = 2, offset = 4)
        assertThat(page3.map { it.entry.id }).containsExactly(expectedNewestFirst[4]).inOrder()

        val pastEnd = graph.entryRepository.getEntriesPage(limit = 2, offset = 10)
        assertThat(pastEnd).isEmpty()

        // Negative/zero limit clamps to 1; negative offset clamps to 0.
        val clampedLow = graph.entryRepository.getEntriesPage(limit = 0, offset = -5)
        assertThat(clampedLow.map { it.entry.id }).containsExactly(expectedNewestFirst[0])

        // Limit above 200 clamps cleanly without error.
        val clampedHigh = graph.entryRepository.getEntriesPage(limit = 500, offset = 0)
        assertThat(clampedHigh.map { it.entry.id }).containsExactlyElementsIn(expectedNewestFirst).inOrder()
    }

    @Test
    fun getAttachmentById_andGetBookmarkById_returnDomainModelsOrNull() = runTest {
        val created = graph.entryRepository.createEntry(
            bodyRaw = "Check out https://example.org/spec for details",
            userTagIds = emptyList(),
            pendingAttachments = listOf(
                PendingAttachment(
                    localFilename = "media/spec_diagram.webp",
                    mimeType = "image/webp",
                    byteSize = 98_765L,
                    width = 1024,
                    height = 768,
                    sha256 = "sha-spec-diagram",
                ),
            ),
            nowMs = 1_763_600_000_000L,
            zoneId = "UTC",
        )

        val expectedAttachment = created.attachments.single()
        val fetchedAttachment = graph.entryRepository.getAttachmentById(expectedAttachment.id)
        assertThat(fetchedAttachment).isEqualTo(expectedAttachment)
        assertThat(graph.entryRepository.getAttachmentById("missing-attachment-id")).isNull()

        val bookmark = created.bookmarks.single()
        graph.bookmarkRepository.updateBookmarkMetadata(
            bookmarkId = bookmark.id,
            metadata = LinkPreviewMetadata(
                title = "Companion Spec",
                description = "Stage 1 API design",
                siteName = "Example",
                fetchedAtMs = 1_763_600_010_000L,
            ),
        )
        val fetchedBookmark = graph.bookmarkRepository.getBookmarkById(bookmark.id)
        assertThat(fetchedBookmark).isNotNull()
        assertThat(fetchedBookmark!!.id).isEqualTo(bookmark.id)
        assertThat(fetchedBookmark.entryId).isEqualTo(created.entry.id)
        assertThat(fetchedBookmark.urlRaw).isEqualTo("https://example.org/spec")
        assertThat(fetchedBookmark.title).isEqualTo("Companion Spec")
        assertThat(fetchedBookmark.description).isEqualTo("Stage 1 API design")
        assertThat(graph.bookmarkRepository.getBookmarkById("missing-bookmark-id")).isNull()
    }

    @Test
    fun observeDataVersion_emitsMonotonicallyOnEntryCreation() = runBlocking {
        val versions = Channel<Long>(Channel.UNLIMITED)
        val collectorJob = launch(Dispatchers.IO) {
            graph.entryRepository.observeDataVersion().collect { version ->
                versions.send(version)
            }
        }

        try {
            // Give Room InvalidationTracker time to register the observer (emitInitialState = false).
            delay(150)
            assertThat(versions.tryReceive().isFailure).isTrue()

            graph.entryRepository.createEntry(
                bodyRaw = "First live entry",
                userTagIds = emptyList(),
                nowMs = 1_763_600_000_000L,
                zoneId = "UTC",
            )
            val v1 = withTimeout(5_000L) { versions.receive() }
            assertThat(v1).isAtLeast(1L)

            graph.entryRepository.createEntry(
                bodyRaw = "Second live entry",
                userTagIds = emptyList(),
                nowMs = 1_763_600_001_000L,
                zoneId = "UTC",
            )
            val v2 = withTimeout(5_000L) { versions.receive() }
            assertThat(v2).isGreaterThan(v1)
        } finally {
            collectorJob.cancel()
        }
    }
}
