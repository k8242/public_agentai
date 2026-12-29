// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.TagState
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.feature.views.ViewsTestData
import java.time.LocalDate
import org.junit.Test

class WeeklySummaryBuilderTest {

    private val calendar = WeekCalendar.containing(LocalDate.parse("2026-11-25"))

    private fun build(
        vararg entries: EntryWithDetails,
        template: WeeklySummaryTemplate = WeeklySummaryTemplate.COMPACT,
    ) = WeeklySummaryBuilder.build(entries.toList(), calendar, template)

    @Test
    fun `week title counts ISO weeks and 13-week quarters across year boundaries`() {
        fun title(date: String) = WeekCalendar.containing(LocalDate.parse(date)).title

        assertThat(title("2026-11-23")).isEqualTo("Week of 2026-11-23 (48: 9/13)")
        assertThat(title("2026-11-29")).isEqualTo("Week of 2026-11-23 (48: 9/13)")
        assertThat(title("2026-01-01")).isEqualTo("Week of 2025-12-29 (1: 1/13)")
        assertThat(title("2026-03-25")).isEqualTo("Week of 2026-03-23 (13: 13/13)")
        assertThat(title("2026-04-01")).isEqualTo("Week of 2026-03-30 (14: 1/13)")
        assertThat(title("2027-01-03")).isEqualTo("Week of 2026-12-28 (53: 14/13)")
    }

    @Test
    fun `large amounts without a comma are read in full`() {
        val summary = build(ViewsTestData.entryDetails("rent", "2026-11-24", bodyPlain = "Paid $1200 rent"))

        assertThat(summary.stats.spendingTotal).isEqualTo("$1200.00")
        assertThat(summary.text).contains("- tue: $1200 rent")
    }

    @Test
    fun `cents add up exactly`() {
        val entries = (1..3).map { ViewsTestData.entryDetails("e$it", "2026-11-24", bodyPlain = "$0.10 gum") }

        assertThat(build(*entries.toTypedArray()).stats.spendingTotal).isEqualTo("$0.30")
    }

    @Test
    fun `a saved summary does not count towards its own week`() {
        val lunch = ViewsTestData.entryDetails("lunch", "2026-11-24", bodyPlain = "$15 lunch")
        val saved = ViewsTestData.entryDetails(
            id = "saved",
            localDate = "2026-11-29",
            bodyPlain = "- tue: $15 lunch",
            tags = listOf(ViewsTestData.tag("t", WeeklySummaryBuilder.SUMMARY_TAG_PATH)),
        )

        val stats = build(lunch, saved).stats
        assertThat(stats.noteCount).isEqualTo(1)
        assertThat(stats.spendingTotal).isEqualTo("$15.00")
    }

    @Test
    fun `hidden auto-tags are not used and image-only notes are labelled`() {
        val summary = build(
            ViewsTestData.entryDetails(
                id = "hidden",
                localDate = "2026-11-24",
                bodyPlain = "Quiet day",
                tags = listOf(ViewsTestData.tag("t", "wins")),
                tagState = TagState.AUTO_HIDDEN,
            ),
            ViewsTestData.entryDetails("image", "2026-11-24", bodyPlain = "", taskStatus = TaskStatus.TODO),
        )

        assertThat(summary.stats.winCount).isEqualTo(0)
        assertThat(summary.text).doesNotContain("#wins")
        assertThat(summary.text).contains("## Open TODOs\n- (Attachment)")
    }

    @Test
    fun `topics of thought lists highlighted notes only, whatever their tags`() {
        val thoughts = listOf(ViewsTestData.tag("t", "thoughts"))
        val summary = build(
            ViewsTestData.entryDetails("plain", "2026-11-24", bodyPlain = "Tagged thought", tags = thoughts),
            ViewsTestData.entryDetails("star", "2026-11-24", bodyPlain = "Big idea", isHighlighted = true),
            template = WeeklySummaryTemplate.JOURNAL,
        )

        val topics = summary.text.substringAfter("**Topics of thought:**").substringBefore("**Chats")
        assertThat(topics).contains("- tue\n  - Big idea\n- mon")
        assertThat(topics).doesNotContain("Tagged thought")
        assertThat(summary.text.substringAfter("**Tue 11/24:**")).contains("- Tagged thought")
    }

    @Test
    fun `display lines drop the repeated title and format headings, nesting and links`() {
        val summary = build(
            ViewsTestData.entryDetails(
                id = "a",
                localDate = "2026-11-24",
                bodyPlain = "Read [this](https://example.com/x)",
                isHighlighted = true,
            ),
            template = WeeklySummaryTemplate.JOURNAL,
        )

        val lines = summaryDisplayLines(summary)
        assertThat(lines.first()).isEqualTo(SummaryLine.Heading("Topics of thought"))
        assertThat(lines).contains(SummaryLine.Heading("Spending: $0.00"))
        assertThat(lines).contains(SummaryLine.Bullet(depth = 2, text = "Read this"))
        assertThat(lines).contains(SummaryLine.Divider)
        assertThat(lines.filterIsInstance<SummaryLine.Source>()).isEmpty()
    }
}
