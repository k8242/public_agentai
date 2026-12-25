// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

import com.google.common.truth.Truth.assertWithMessage
import io.github.k8242.threadlog.core.model.Bookmark
import io.github.k8242.threadlog.core.model.Entry
import io.github.k8242.threadlog.core.model.EntryTag
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.Tag
import io.github.k8242.threadlog.core.model.TagRootCategory
import io.github.k8242.threadlog.core.model.TagState
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.TaskStatus
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/** Holds [WeeklySummaryBuilder] to the output of the web app's `digest.js`, using its test fixtures. */
class WeeklySummaryParityTest {

    private val fixtures = File("../../companion_web/test/fixtures/weekly_digest")

    @Test
    fun `summary text matches the web app for every template`() {
        val entries = Json.parseToJsonElement(fixtures.resolve("entries.json").readText())
            .jsonArray
            .map { it.jsonObject.toEntry() }
        val webTemplateIds = mapOf(
            WeeklySummaryTemplate.JOURNAL to "weekly_journal_md",
            WeeklySummaryTemplate.COMPACT to "compact_review_md",
            WeeklySummaryTemplate.TIDDLYWIKI to "weekly_journal_tiddlywiki",
        )

        for (monday in listOf("2025-12-29", "2026-11-23")) {
            for (template in WeeklySummaryTemplate.entries) {
                val name = "$monday.${webTemplateIds.getValue(template)}.txt"
                val calendar = WeekCalendar.containing(LocalDate.parse(monday))
                assertWithMessage(name)
                    .that(WeeklySummaryBuilder.build(entries, calendar, template).text)
                    .isEqualTo(fixtures.resolve(name).readText())
            }
        }
    }

    private fun JsonObject.string(key: String): String? = get(key)?.jsonPrimitive?.contentOrNull

    private fun JsonObject.array(key: String): JsonArray = get(key)?.jsonArray ?: JsonArray(emptyList())

    private fun JsonObject.toEntry(): EntryWithDetails {
        val id = string("id")!!
        val at = string("at")!!
        val body = string("body")!!
        return EntryWithDetails(
            entry = Entry(
                id = id,
                createdAtMs = Instant.parse(at).toEpochMilli(),
                zoneId = "UTC",
                localDate = at.take(10),
                isoWeek = "",
                bodyRaw = body,
                bodyPlain = body,
                replyToId = string("replyToId"),
                contentHash = "",
                taskStatus = TaskStatus.valueOf(string("taskStatus") ?: "NONE"),
                taskPriority = TaskPriority.valueOf(string("taskPriority") ?: "NONE"),
                reactions = array("reactions").map { it.jsonPrimitive.content },
                isHighlighted = get("isHighlighted")?.jsonPrimitive?.boolean ?: false,
            ),
            tags = array("tags").map { it.jsonPrimitive.content }.map { path ->
                EntryTag(
                    entryId = id,
                    tagId = path,
                    tag = Tag(
                        id = path,
                        fullPath = path,
                        leafName = path.substringAfterLast('/'),
                        rootCategory = TagRootCategory.fromPath(path),
                        colorToken = "",
                    ),
                    state = TagState.USER,
                    updatedAtMs = 0L,
                )
            },
            bookmarks = array("bookmarks").map { it.jsonObject }.map { bookmark ->
                Bookmark(
                    id = bookmark.string("url")!!,
                    entryId = id,
                    urlRaw = bookmark.string("url")!!,
                    domain = bookmark.string("domain")!!,
                    title = bookmark.string("title"),
                )
            },
            attachments = emptyList(),
        )
    }
}
