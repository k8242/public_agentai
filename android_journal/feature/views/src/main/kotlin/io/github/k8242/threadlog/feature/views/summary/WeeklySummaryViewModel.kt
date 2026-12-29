// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.WeekReview
import io.github.k8242.threadlog.core.model.contract.EntryRepository
import io.github.k8242.threadlog.core.model.contract.TagRepository
import io.github.k8242.threadlog.core.model.contract.WeekReviewRepository
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WeeklySummaryUiState(
    val summary: WeeklySummary? = null,
    /** The week's review mark, or null when it isn't marked. */
    val review: WeekReview? = null,
    val isSaving: Boolean = false,
    /** One-off result of saving, cleared with [WeeklySummaryViewModel.onMessageShown]. */
    val message: String? = null,
)

/** Shows a live summary of one Monday-to-Sunday week, and can save it as a note. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class WeeklySummaryViewModel @Inject constructor(
    private val entryRepository: EntryRepository,
    private val tagRepository: TagRepository,
    private val weekReviewRepository: WeekReviewRepository,
) : ViewModel() {

    private data class SaveState(val isSaving: Boolean = false, val message: String? = null)

    private var openedDate: String? = null
    private val week = MutableStateFlow<WeekCalendar?>(null)
    private val template = MutableStateFlow(WeeklySummaryTemplate.JOURNAL)
    private val saveState = MutableStateFlow(SaveState())

    private val summary: Flow<WeeklySummary> = combine(
        week.filterNotNull().flatMapLatest { calendar ->
            observeWeek(calendar).map { entries -> calendar to entries }
        },
        template,
    ) { (calendar, entries), selected ->
        WeeklySummaryBuilder.build(entries, calendar, selected)
    }

    private val review: Flow<Pair<LocalDate, WeekReview?>> = week.filterNotNull().flatMapLatest { calendar ->
        weekReviewRepository.observeWeekReview(calendar.monday.toString()).map { calendar.monday to it }
    }

    val uiState: StateFlow<WeeklySummaryUiState> = combine(summary, review, saveState) { summary, review, save ->
        val (monday, weekReview) = review
        WeeklySummaryUiState(
            summary = summary,
            // While moving between weeks, never show one week's mark on another.
            review = weekReview.takeIf { monday == summary.calendar.monday },
            isSaving = save.isSaving,
            message = save.message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = WeeklySummaryUiState(),
    )

    /** Opens the week containing [localDate]. Repeat calls, as after a rotation, keep the week on screen. */
    fun open(localDate: String) {
        if (openedDate == localDate) return
        openedDate = localDate
        week.value = WeekCalendar.containing(LocalDate.parse(localDate))
    }

    fun showPreviousWeek() = moveWeeks(-1)

    fun showNextWeek() = moveWeeks(1)

    fun selectTemplate(selected: WeeklySummaryTemplate) {
        template.value = selected
    }

    /** Saves [summary] as a new note tagged `digest/weekly` and with its year, as the web app does. */
    fun saveAsNote(summary: WeeklySummary) {
        if (saveState.value.isSaving) return
        saveState.value = SaveState(isSaving = true)
        viewModelScope.launch {
            val message = try {
                val tags = listOf(WeeklySummaryBuilder.SUMMARY_TAG_PATH, summary.calendar.yearTag)
                    .map { tagRepository.createOrGetTagByPath(it) }
                entryRepository.createEntry(
                    bodyRaw = escapeInlineTags(summary.text),
                    userTagIds = tags.map { it.id },
                )
                "Saved to #${WeeklySummaryBuilder.SUMMARY_TAG_PATH}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Couldn't save the summary"
            }
            saveState.value = SaveState(message = message)
        }
    }

    /** Marks the week of [summary] and its notes reviewed as they were in it, or clears the week's mark. */
    fun setReviewed(summary: WeeklySummary, reviewed: Boolean) {
        val weekStart = summary.calendar.monday.toString()
        viewModelScope.launch {
            try {
                if (reviewed) {
                    weekReviewRepository.markWeekReviewed(weekStart, summary.entries)
                } else {
                    weekReviewRepository.clearWeekReviewed(weekStart)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saveState.update { it.copy(message = e.message ?: "Couldn't update the review mark") }
            }
        }
    }

    fun onMessageShown() {
        saveState.update { it.copy(message = null) }
    }

    private fun moveWeeks(weeks: Long) {
        week.update { current ->
            current?.let { WeekCalendar.containing(it.monday.plusWeeks(weeks)) }
        }
    }

    private fun observeWeek(calendar: WeekCalendar): Flow<List<EntryWithDetails>> =
        combine(calendar.days.map { entryRepository.observeEntriesForDate(it.dateKey) }) { days ->
            days.flatMap { it }
        }

    internal companion object {
        private val INLINE_TAG_START = Regex("""(^|[\s(\[\{])([@#+])(?=\S)""", RegexOption.MULTILINE)

        /** Keeps `#tag`, `@name` and `+project` in the summary as text, instead of tagging the saved note. */
        fun escapeInlineTags(text: String): String =
            INLINE_TAG_START.replace(text) { "${it.groupValues[1]}\\${it.groupValues[2]}" }
    }
}
