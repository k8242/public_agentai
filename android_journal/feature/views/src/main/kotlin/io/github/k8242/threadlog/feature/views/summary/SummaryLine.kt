// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

/** One line of a summary as shown on screen. */
internal sealed interface SummaryLine {
    data class Heading(val text: String) : SummaryLine
    data class Bullet(val depth: Int, val text: String) : SummaryLine
    data class Source(val text: String) : SummaryLine
    data object Divider : SummaryLine
}

private val MARKDOWN_BULLET = Regex("""^( *)- (.*)$""")
private val MARKDOWN_BOLD_LINE = Regex("""^\*\*(.*)\*\*$""")
private val MARKDOWN_LINK = Regex("""\[([^\]]+)\]\(https?://[^)\s]+\)""")

/**
 * Splits a summary into display lines. Reads only the Markdown the built-in templates produce, and
 * drops the opening title and tag or period line, which the screen already shows above the text.
 */
internal fun summaryDisplayLines(summary: WeeklySummary): List<SummaryLine> {
    val lines = summary.text.trimEnd().lines()
    if (summary.template.format != SummaryFormat.MARKDOWN) {
        return lines.map { SummaryLine.Source(it) }
    }
    return lines.drop(2).filter { it.isNotBlank() }.map { line ->
        val bullet = MARKDOWN_BULLET.find(line)
        val boldLine = MARKDOWN_BOLD_LINE.find(line)
        when {
            line == "---" -> SummaryLine.Divider
            line.startsWith("## ") -> SummaryLine.Heading(line.removePrefix("## "))
            boldLine != null -> SummaryLine.Heading(boldLine.groupValues[1].replace("==", "").removeSuffix(":"))
            bullet != null -> SummaryLine.Bullet(
                depth = bullet.groupValues[1].length / 2 + 1,
                text = bullet.groupValues[2].replace(MARKDOWN_LINK, "$1"),
            )
            else -> SummaryLine.Source(line)
        }
    }
}
