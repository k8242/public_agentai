// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.TaskStatus
import java.math.BigDecimal
import java.math.RoundingMode

data class WeeklySummaryStats(
    val noteCount: Int = 0,
    val winCount: Int = 0,
    val openTodoCount: Int = 0,
    val spendingTotal: String = "$0.00",
)

data class WeeklySummary(
    val calendar: WeekCalendar,
    val template: WeeklySummaryTemplate,
    val text: String,
    val stats: WeeklySummaryStats,
)

/**
 * Builds the text of a weekly summary from one week of entries.
 *
 * A port of `populateDigestTemplate` in `companion_web/js/ui/digest.js`, limited to the built-in
 * templates and default options. `WeeklySummaryParityTest` holds both to the same expected output,
 * so change them together. Three deliberate differences from the web version:
 *  - saved summaries ([SUMMARY_TAG_PATH]) are left out, so saving one doesn't count its week twice;
 *  - amounts of four or more digits without a comma (`$1200`) are read in full;
 *  - notes with no text (images only) read "(Attachment)" instead of leaving an empty bullet.
 */
object WeeklySummaryBuilder {

    /** Tag given to summaries saved as notes, the same one the web app uses. */
    const val SUMMARY_TAG_PATH = "digest/weekly"

    private const val EMPTY_SECTION = "(none)"
    private const val EMPTY_DAY = "\u2014"
    private const val ATTACHMENT_ONLY = "(Attachment)"
    private const val MAX_DEPTH = 4
    private const val MAX_TAGS = 12

    private val TOPIC_TAGS = setOf("thoughts", "thought", "topics", "topic", "ideas", "idea", "reflection", "journal")
    private val CHAT_TAGS = setOf("chats", "chat", "shares", "share", "groupchat", "social")
    private val READING_TAGS =
        setOf("reading", "read", "books", "book", "media", "watch", "podcast", "article", "articles")
    private val WIN_TAGS = setOf("wins", "win", "accomplishments", "milestone")
    private val TIL_TAGS = setOf("til", "learned", "learning")
    private val SPENDING_TAGS = setOf("spending", "spend", "expense", "expenses", "money", "finance", "budget")

    private val TRACKER_EMOJIS = linkedSetOf(
        "☕", "🍷", "🍺", "🍶", "🥃", "🍵",
        "🏃", "🚶", "🚴", "🏋️", "🧘", "😴",
        "🔥", "💪", "📚", "🎉", "❤️", "💡", "✅", "❌",
    )

    private val TOKEN = Regex("""\{\{([a-z_]+)\}\}""")
    private val LINE_BREAKS = Regex("""(?:\r?\n)+""")
    private val WHITESPACE = Regex("""\s+""")
    private val INLINE_TAG = Regex("""(?:^|\s)#[A-Za-z0-9_/\-]+""")
    private val AMOUNT = Regex("""\$([0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)""")
    private val SPENT_PREFIX = Regex("""^\s*(?:spent|spend|paid)\s+""", RegexOption.IGNORE_CASE)
    private val NOTE_EDGES = Regex("""^[\s:–—\-]+|[\s.,;]+$""")
    private val MULTIPLIERS = TRACKER_EMOJIS.associateWith { emoji ->
        Regex(Regex.escape(emoji) + """\s*[x×]\s*([0-9]+)""", RegexOption.IGNORE_CASE)
    }

    fun build(
        entries: List<EntryWithDetails>,
        calendar: WeekCalendar,
        template: WeeklySummaryTemplate,
    ): WeeklySummary {
        val week = WeekContent(entries, calendar, template.format)
        val text = TOKEN.replace(template.content) { match ->
            week.render(match.groupValues[1]) ?: match.value
        }
        return WeeklySummary(
            calendar = calendar,
            template = template,
            text = text,
            stats = WeeklySummaryStats(
                noteCount = week.entries.size,
                winCount = week.wins.size,
                openTodoCount = week.openTodos.size,
                spendingTotal = week.spendingTotal,
            ),
        )
    }

    private class WeekContent(
        allEntries: List<EntryWithDetails>,
        private val calendar: WeekCalendar,
        private val format: SummaryFormat,
    ) {
        private val days = calendar.days
        private val newestDayFirst = days.reversed()
        private val dayByDate = days.associateBy { it.dateKey }

        val entries: List<EntryWithDetails> = allEntries
            .filter {
                !it.entry.isDeleted &&
                    it.entry.localDate in dayByDate &&
                    it.visibleTags.none { tag -> tag.tag.fullPath.equals(SUMMARY_TAG_PATH, ignoreCase = true) }
            }
            .sortedWith(compareBy<EntryWithDetails> { it.entry.createdAtMs }.thenBy { it.entry.id })

        private val entriesByDate = entries.groupBy { it.entry.localDate }

        val wins = entries.filter {
            it.hasAnyTag(WIN_TAGS) || it.entry.taskStatus == TaskStatus.DONE || it.entry.isHighlighted
        }
        val openTodos = entries.filter { it.entry.taskStatus == TaskStatus.TODO }

        private val spendingByDate = entriesByDate.mapValues { (_, dayEntries) ->
            dayEntries.flatMap(::spendingItems)
        }
        val spendingTotal: String = formatAmount(
            spendingByDate.values.flatten().sumOf { it.amount },
            alwaysCents = true,
        )

        fun render(token: String): String? = when (token) {
            "title" -> calendar.title
            "date_range" -> calendar.dateRange
            "year_tag" -> calendar.yearTag
            "quarter" -> calendar.quarter.toString()
            "week_of_quarter" -> calendar.weekOfQuarter.toString()
            "quarter_weeks" -> WeekCalendar.WEEKS_PER_QUARTER.toString()
            "entry_count" -> entries.size.toString()
            "topics_by_day" -> topicsByDay()
            "chats" -> section(entries.filter { it.hasAnyTag(CHAT_TAGS) }.map { it.text() })
            "reading_media" -> section(readingLines())
            "wins" -> section(wins.map { "[${dayByDate.getValue(it.entry.localDate).label}] ${it.text()}" })
            "til" -> section(entries.filter { it.hasAnyTag(TIL_TAGS) }.map { it.text() })
            "open_todos" -> section(openTodos.map { priorityPrefix(it) + it.text() })
            "spending_total" -> spendingTotal
            "spending_by_day" -> spendingByDay()
            "tags_summary" -> section(topTags())
            "daily_logs" -> newestDayFirst.joinToString("\n\n", transform = ::dailyLog)
            else -> null
        }

        private fun section(lines: List<String>): String =
            lines.ifEmpty { listOf(EMPTY_SECTION) }.joinToString("\n") { bullet(1, it) }

        private fun bullet(depth: Int, text: String): String = when (format) {
            SummaryFormat.MARKDOWN -> "${"  ".repeat(depth - 1)}- $text"
            SummaryFormat.TIDDLYWIKI -> "${"*".repeat(depth)} $text"
        }

        /** Notes tagged as topics or, when the week has none, every note not tagged as spending. */
        private fun topicsByDay(): String {
            val hasTopics = entries.any { it.hasAnyTag(TOPIC_TAGS) }
            return newestDayFirst.flatMap { day ->
                val topics = entriesByDate[day.dateKey].orEmpty()
                    .filter { if (hasTopics) it.hasAnyTag(TOPIC_TAGS) else !it.hasAnyTag(SPENDING_TAGS) }
                    .map { it.text() }
                listOf(bullet(1, day.key)) + topics.ifEmpty { listOf(EMPTY_DAY) }.map { bullet(2, it) }
            }.joinToString("\n")
        }

        /** Every link saved in the week, plus notes tagged as reading that have no link of their own. */
        private fun readingLines(): List<String> {
            val seenUrls = HashSet<String>()
            val seenTexts = HashSet<String>()
            return entries.flatMap { entry ->
                if (entry.bookmarks.isNotEmpty()) {
                    entry.bookmarks
                        .filter { it.urlRaw.isNotEmpty() && seenUrls.add(it.urlRaw) }
                        .map { link(it.title?.ifEmpty { null } ?: it.domain.ifEmpty { it.urlRaw }, it.urlRaw) }
                } else {
                    listOf(entry.text()).filter { entry.hasAnyTag(READING_TAGS) && seenTexts.add(it.lowercase()) }
                }
            }
        }

        private fun link(rawTitle: String, url: String): String {
            val title = rawTitle.trim()
            return when {
                title.isEmpty() || title == url -> url
                format == SummaryFormat.TIDDLYWIKI -> "[[$title|$url]]"
                else -> "[$title]($url)"
            }
        }

        private fun spendingByDay(): String = newestDayFirst.joinToString("\n") { day ->
            val items = spendingByDate[day.dateKey].orEmpty()
            val total = formatAmount(items.sumOf { it.amount }, alwaysCents = false)
            val notes = items.map { it.note }.filter { it.isNotEmpty() }.joinToString("; ")
            bullet(1, "${day.key}: $total $notes".trimEnd())
        }

        private fun topTags(): List<String> = entries
            .flatMap { it.visibleTags }
            .groupingBy { it.tag.fullPath }
            .eachCount()
            .entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.key },
            )
            .take(MAX_TAGS)
            .map { (path, count) -> "#$path ($count)" }

        /** One day's notes in time order, with same-day replies nested under the note they answer. */
        private fun dailyLog(day: SummaryDay): String {
            val dayEntries = entriesByDate[day.dateKey].orEmpty()
            val emojis = formatEmojiCounts(countEmojis(dayEntries))
            val header = if (emojis.isEmpty()) "${day.headerLabel}:" else "${day.headerLabel}: ($emojis)"
            val lines = mutableListOf(
                if (format == SummaryFormat.TIDDLYWIKI) "''$header''" else "**$header**",
                "",
            )

            val dayIds = dayEntries.mapTo(HashSet()) { it.entry.id }
            val (replies, topLevel) = dayEntries.partition { it.entry.replyToId in dayIds }
            val repliesByParent = replies.groupBy { it.entry.replyToId }

            fun addWithReplies(entry: EntryWithDetails, depth: Int) {
                lines += bullet(depth, statusPrefix(entry) + entry.text())
                repliesByParent[entry.entry.id].orEmpty().forEach {
                    addWithReplies(it, minOf(depth + 1, MAX_DEPTH))
                }
            }

            topLevel.forEach { addWithReplies(it, depth = 1) }
            if (topLevel.isEmpty()) lines += bullet(1, EMPTY_DAY)
            return lines.joinToString("\n")
        }
    }

    internal data class SpendingItem(val amount: BigDecimal, val note: String)

    /** Reads every `$amount` in an entry, using the rest of its line as the note. */
    internal fun spendingItems(details: EntryWithDetails): List<SpendingItem> =
        details.rawText().lines().flatMap { line ->
            val amounts = AMOUNT.findAll(line)
                .map { it.groupValues[1] }
                .filter { it != "00.00" }
                .map { BigDecimal(it.replace(",", "")) }
                .filter { it.signum() > 0 }
                .toList()
            if (amounts.isEmpty()) return@flatMap emptyList()

            val note = line
                .replace(INLINE_TAG, "")
                .replace(SPENT_PREFIX, "")
                .replace(AMOUNT, "")
                .replace(NOTE_EDGES, "")
                .replace(WHITESPACE, " ")
                .trim()
            amounts.map { SpendingItem(amount = it, note = note) }
        }

    internal fun formatAmount(amount: BigDecimal, alwaysCents: Boolean): String {
        val fixed = amount.setScale(2, RoundingMode.HALF_UP).toPlainString()
        return "$" + if (alwaysCents) fixed else fixed.removeSuffix(".00")
    }

    /** Tracked emojis from reactions and note text, where `☕x4` in the text counts as four. */
    private fun countEmojis(entries: List<EntryWithDetails>): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        fun add(emoji: String, count: Int) {
            if (count > 0) counts[emoji] = (counts[emoji] ?: 0) + count
        }
        entries.forEach { details ->
            details.entry.reactions.map { it.trim() }.filter { it in TRACKER_EMOJIS }.forEach { add(it, 1) }

            val body = details.entry.bodyRaw
            MULTIPLIERS.forEach { (emoji, multiplier) ->
                if (emoji in body) {
                    multiplier.findAll(body).forEach { add(emoji, it.groupValues[1].toIntOrNull() ?: 0) }
                    add(emoji, body.replace(multiplier, "").split(emoji).size - 1)
                }
            }
        }
        return counts
    }

    internal fun formatEmojiCounts(counts: Map<String, Int>): String =
        counts.entries.joinToString(" ") { (emoji, count) ->
            if (count >= 4) "${emoji}x$count" else emoji.repeat(count)
        }

    private fun statusPrefix(details: EntryWithDetails): String {
        val entry = details.entry
        val status = when {
            entry.taskStatus == TaskStatus.DONE -> "✅ "
            entry.taskStatus != TaskStatus.TODO -> ""
            entry.taskPriority == TaskPriority.NONE -> "☐ "
            else -> "[TODO/${entry.taskPriority}] "
        }
        return if (entry.isHighlighted) "$status★ " else status
    }

    private fun priorityPrefix(details: EntryWithDetails): String =
        details.entry.taskPriority.let { if (it == TaskPriority.NONE) "" else "[$it] " }

    /** True when a visible tag is one of [names], sits under one, or ends in one. */
    private fun EntryWithDetails.hasAnyTag(names: Set<String>): Boolean = visibleTags.any {
        val path = it.tag.fullPath.trim().lowercase()
        path.substringBefore('/') in names || path.substringAfterLast('/') in names
    }

    private fun EntryWithDetails.rawText(): String = entry.bodyPlain.ifEmpty { entry.bodyRaw }

    private fun EntryWithDetails.text(): String = rawText()
        .trim()
        .replace(INLINE_TAG, " ")
        .replace(LINE_BREAKS, " — ")
        .replace(WHITESPACE, " ")
        .trim()
        .ifEmpty { ATTACHMENT_ONLY }
}
