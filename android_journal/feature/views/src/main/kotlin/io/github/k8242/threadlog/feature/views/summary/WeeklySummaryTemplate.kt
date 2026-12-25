// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

enum class SummaryFormat {
    MARKDOWN,
    TIDDLYWIKI,
}

/** Built-in layouts, kept identical to `BUILTIN_DIGEST_TEMPLATES` in `companion_web/js/ui/digest.js`. */
enum class WeeklySummaryTemplate(
    val label: String,
    val format: SummaryFormat,
    internal val content: String,
) {
    JOURNAL(
        label = "Journal",
        format = SummaryFormat.MARKDOWN,
        content = """
            |# 📅 {{title}}
            |Tags: `jrnl` `keep-note` `{{year_tag}}`
            |
            |**Topics of thought:**
            |
            |{{topics_by_day}}
            |
            |**Chats / Groupchat shares**
            |
            |{{chats}}
            |
            |**Reading / Media**
            |
            |{{reading_media}}
            |
            |**Wins**
            |
            |{{wins}}
            |
            |**TIL**
            |
            |{{til}}
            |
            |**Spending: =={{spending_total}}==**
            |
            |{{spending_by_day}}
            |
            |---
            |
            |- → ! $ ☑ ✅ ❌ 🍔 🏃 🚶 🚴
            |- FAIL 🔥
            |- Distractions
            |
            |{{daily_logs}}
            |
        """.trimMargin(),
    ),
    COMPACT(
        label = "Compact",
        format = SummaryFormat.MARKDOWN,
        content = """
            |# 📅 {{title}}
            |_Period: {{date_range}} · {{entry_count}} notes · Quarter Q{{quarter}} ({{week_of_quarter}}/{{quarter_weeks}})_
            |
            |## Highlights & Wins
            |{{wins}}
            |
            |## Open TODOs
            |{{open_todos}}
            |
            |## Reading & Bookmarks
            |{{reading_media}}
            |
            |## Spending ({{spending_total}})
            |{{spending_by_day}}
            |
            |## Top Tags
            |{{tags_summary}}
            |
            |## Daily Log
            |{{daily_logs}}
            |
        """.trimMargin(),
    ),
    TIDDLYWIKI(
        label = "TiddlyWiki",
        format = SummaryFormat.TIDDLYWIKI,
        content = """
            |title: 📅 {{title}}
            |tags: jrnl keep-note {{year_tag}}
            |type: text/vnd.tiddlywiki
            |
            |''Topics of thought:''
            |
            |{{topics_by_day}}
            |
            |''Chats / Groupchat shares''
            |
            |{{chats}}
            |
            |''Reading / Media''
            |
            |{{reading_media}}
            |
            |''Wins''
            |
            |{{wins}}
            |
            |''TIL''
            |
            |{{til}}
            |
            |''Spending: @@background-color:yellow;{{spending_total}}@@''
            |
            |{{spending_by_day}}
            |
            |---
            |
            |* → ! $ ☑ ✅ ❌ 🍔 🏃 🚶 🚴
            |* FAIL 🔥
            |* Distractions
            |
            |{{daily_logs}}
            |
        """.trimMargin(),
    ),
}
