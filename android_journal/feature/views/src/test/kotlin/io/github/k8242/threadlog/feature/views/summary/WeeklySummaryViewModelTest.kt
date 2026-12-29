// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.Tag
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.core.model.contract.EntryRepository
import io.github.k8242.threadlog.core.model.contract.PendingAttachment
import io.github.k8242.threadlog.core.model.contract.TagRepository
import io.github.k8242.threadlog.core.parser.DefaultMessageParser
import io.github.k8242.threadlog.feature.views.FakeEntryRepository
import io.github.k8242.threadlog.feature.views.FakeTagRepository
import io.github.k8242.threadlog.feature.views.FakeWeekReviewRepository
import io.github.k8242.threadlog.feature.views.MainDispatcherRule
import io.github.k8242.threadlog.feature.views.ViewsTestData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeeklySummaryViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val entries = FakeEntryRepository()
    private val savedNotes = mutableListOf<Pair<String, List<String>>>()
    private val weekReviews = FakeWeekReviewRepository()
    private var saveError: Exception? = null

    private val entryRepository = object : EntryRepository by entries {
        override suspend fun createEntry(
            bodyRaw: String,
            userTagIds: List<String>,
            replyToId: String?,
            pendingAttachments: List<PendingAttachment>,
            nowMs: Long,
            zoneId: String?,
            taskStatus: TaskStatus,
        ): EntryWithDetails {
            saveError?.let { throw it }
            savedNotes += bodyRaw to userTagIds
            return ViewsTestData.entryDetails("saved", "2026-11-29", bodyPlain = bodyRaw)
        }
    }

    private val tagRepository = object : TagRepository by FakeTagRepository() {
        override suspend fun createOrGetTagByPath(fullPath: String, aliases: List<String>): Tag =
            ViewsTestData.tag(id = "id:$fullPath", fullPath = fullPath)
    }

    private fun TestScope.openViewModel(localDate: String): WeeklySummaryViewModel {
        val viewModel = WeeklySummaryViewModel(entryRepository, tagRepository, weekReviews)
        backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.open(localDate)
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun `opens the anchor week, follows edits, and keeps the chosen week when reopened`() = runTest {
        entries.setEntries(
            listOf(
                ViewsTestData.entryDetails("last", "2026-11-22"),
                ViewsTestData.entryDetails("mon", "2026-11-23"),
                ViewsTestData.entryDetails("sun", "2026-11-29"),
            ),
        )
        val viewModel = openViewModel("2026-11-26")
        val opened = viewModel.uiState.value.summary!!
        assertThat(opened.calendar.monday.toString()).isEqualTo("2026-11-23")
        assertThat(opened.stats.noteCount).isEqualTo(2)

        viewModel.showPreviousWeek()
        viewModel.open("2026-11-26")
        advanceUntilIdle()
        val previous = viewModel.uiState.value.summary!!
        assertThat(previous.calendar.monday.toString()).isEqualTo("2026-11-16")
        assertThat(previous.stats.noteCount).isEqualTo(1)

        entries.setEntries(emptyList())
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.summary!!.stats.noteCount).isEqualTo(0)
    }

    @Test
    fun `saves the summary with its tags and without turning its text into tags`() = runTest {
        entries.setEntries(
            listOf(
                ViewsTestData.entryDetails(
                    id = "a",
                    localDate = "2026-11-24",
                    bodyPlain = "Lunch with @Lex (+garden) https://example.com/#top",
                    tags = listOf(ViewsTestData.tag("t", "projects/threadlog")),
                ),
            ),
        )
        val viewModel = openViewModel("2026-11-24")
        viewModel.selectTemplate(WeeklySummaryTemplate.COMPACT)
        advanceUntilIdle()
        val summary = viewModel.uiState.value.summary!!

        viewModel.saveAsNote(summary)
        viewModel.saveAsNote(summary)
        advanceUntilIdle()

        val (body, tagIds) = savedNotes.single()
        assertThat(tagIds).containsExactly("id:digest/weekly", "id:z2026").inOrder()
        val (storedText, inlineTags) = DefaultMessageParser.stripInlineTagsAndUnescape(body)
        assertThat(inlineTags).isEmpty()
        assertThat(storedText).isEqualTo(summary.text)
        assertThat(viewModel.uiState.value.isSaving).isFalse()
        assertThat(viewModel.uiState.value.message).isEqualTo("Saved to #digest/weekly")

        viewModel.onMessageShown()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.message).isNull()
    }

    @Test
    fun `reports why a summary could not be saved`() = runTest {
        saveError = IllegalArgumentException("Blocked: notes cannot contain PINs.")
        entries.setEntries(listOf(ViewsTestData.entryDetails("a", "2026-11-24")))
        val viewModel = openViewModel("2026-11-24")

        viewModel.saveAsNote(viewModel.uiState.value.summary!!)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.message).isEqualTo("Blocked: notes cannot contain PINs.")
        assertThat(viewModel.uiState.value.isSaving).isFalse()
    }

    @Test
    fun `marks the notes the summary was built from, and only shows a mark on its own week`() = runTest {
        entries.setEntries(
            listOf(
                ViewsTestData.entryDetails("a", "2026-11-24", bodyPlain = "copied"),
                ViewsTestData.entryDetails(
                    id = "digest",
                    localDate = "2026-11-25",
                    tags = listOf(ViewsTestData.tag("t", WeeklySummaryBuilder.SUMMARY_TAG_PATH)),
                ),
            ),
        )
        val viewModel = openViewModel("2026-11-24")
        val copied = viewModel.uiState.value.summary!!
        entries.setEntries(listOf(ViewsTestData.entryDetails("a", "2026-11-24", bodyPlain = "synced later")))
        advanceUntilIdle()

        viewModel.setReviewed(copied, true)
        advanceUntilIdle()
        val (weekStart, notes) = weekReviews.marked.single()
        assertThat(weekStart).isEqualTo("2026-11-23")
        assertThat(notes.map { it.entry.bodyPlain }).containsExactly("copied")
        assertThat(viewModel.uiState.value.review).isNotNull()

        viewModel.showNextWeek()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.review).isNull()

        viewModel.setReviewed(copied, false)
        viewModel.showPreviousWeek()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.review).isNull()
    }
}
