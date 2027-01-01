// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@OptIn(ExperimentalSerializationApi::class)
val CompanionJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = true
}

@Serializable
data class ServerInfoDto(
    val appName: String = "ThreadLog",
    val version: String = "0.1.0",
    val requiresPin: Boolean = true,
)

@Serializable
data class PairRequestDto(
    val pin: String,
)

@Serializable
data class PairResponseDto(
    val token: String,
)

@Serializable
data class ErrorDto(
    val error: String,
    val retryAfterSeconds: Long? = null,
)

@Serializable
data class OkDto(
    val ok: Boolean = true,
)

@Serializable
data class DrawerOverviewDto(
    val totalEntryCount: Int,
    val allCount: Int = totalEntryCount,
    val openTodoCount: Int,
    val completedTodoCount: Int,
    val archivedCount: Int,
    val latestEntryPreview: String? = null,
    val latestOpenTodoPreview: String? = null,
)

@Serializable
data class CompanionTagDto(
    val id: String,
    val parentId: String? = null,
    val fullPath: String,
    val leafName: String,
    val rootCategory: String,
    val colorToken: String,
    val aliases: List<String> = emptyList(),
    val displayLabel: String? = null,
)

@Serializable
data class CompanionTagSummaryDto(
    val id: String,
    val fullPath: String,
    val leafName: String,
    val parentId: String? = null,
    val rootCategory: String,
    val colorToken: String,
    val entryCount: Int,
    val openTodoCount: Int = 0,
    val lastUsedMs: Long? = null,
    val latestCreatedAtMs: Long? = lastUsedMs,
    val latestPreview: String? = null,
    val aliases: List<String> = emptyList(),
    val displayLabel: String? = null,
)

@Serializable
data class TagsResponseDto(
    val tagSortOrder: String,
    val weekStart: String,
    val overview: DrawerOverviewDto,
    val tags: List<CompanionTagSummaryDto>,
    val recentTags: List<CompanionTagDto>,
)

@Serializable
data class TodoCountsDto(
    val openCount: Int,
    val completedCount: Int,
)

@Serializable
data class CompanionReplyPreviewDto(
    val entryId: String,
    val snippet: String,
    val createdAtMs: Long,
    val zoneId: String,
    val isDeleted: Boolean,
)

@Serializable
data class CompanionEntryTagDto(
    val id: String,
    val fullPath: String,
    val leafName: String,
    val rootCategory: String,
    val colorToken: String,
    val state: String,
)

@Serializable
data class CompanionBookmarkDto(
    val id: String,
    val urlRaw: String,
    val domain: String,
    val title: String? = null,
    val description: String? = null,
    val siteName: String? = null,
    val twitterCard: String? = null,
    val hasThumbnail: Boolean = false,
    val isCollapsed: Boolean = true,
)

@Serializable
data class CompanionAttachmentDto(
    val id: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val byteSize: Long,
)

@Serializable
data class CompanionEntryDto(
    val id: String,
    val createdAtMs: Long,
    val updatedAtMs: Long? = null,
    val zoneId: String,
    val localDate: String,
    val bodyRaw: String,
    val bodyPlain: String = bodyRaw,
    val taskStatus: String,
    val taskPriority: String,
    val isHighlighted: Boolean,
    val archivedAtMs: Long? = null,
    val deletedAtMs: Long? = null,
    val reactions: List<String> = emptyList(),
    val dailyOrdinal: Int = 0,
    val replyToId: String? = null,
    val replyPreview: CompanionReplyPreviewDto? = null,
    val tags: List<CompanionEntryTagDto> = emptyList(),
    val bookmarks: List<CompanionBookmarkDto> = emptyList(),
    val attachments: List<CompanionAttachmentDto> = emptyList(),
)

@Serializable
data class EntriesResponseDto(
    val entries: List<CompanionEntryDto>,
    val hasMore: Boolean,
    val todoCounts: TodoCountsDto,
)

@Serializable
data class EntriesByDateResponseDto(
    val entries: List<CompanionEntryDto>,
)

@Serializable
data class CalendarDayDto(
    val localDate: String,
    val entryCount: Int,
    val openTodoCount: Int,
    val completedTodoCount: Int,
)

@Serializable
data class CalendarMonthResponseDto(
    val days: List<CalendarDayDto>,
)

@Serializable
data class StagedAttachmentDto(
    val localFilename: String,
    val mimeType: String,
    val byteSize: Long,
    val width: Int,
    val height: Int,
    val sha256: String,
)

@Serializable
data class MediaUploadResponseDto(
    val attachment: StagedAttachmentDto,
)

@Serializable
data class CreateEntryRequestDto(
    val bodyRaw: String,
    val tagIds: List<String> = emptyList(),
    val replyToId: String? = null,
    val isTask: Boolean = false,
    val taskPriority: String = "NONE",
    val isHighlighted: Boolean = false,
    val createdAtMs: Long? = null,
    val zoneId: String? = null,
    val stagedAttachments: List<StagedAttachmentDto> = emptyList(),
)

@Serializable
data class PatchEntryRequestDto(
    val bodyRaw: String? = null,
    val taskStatus: String? = null,
    val taskPriority: String? = null,
    val isHighlighted: Boolean? = null,
    val archived: Boolean? = null,
    val toggleReaction: String? = null,
    val addTagId: String? = null,
    val removeTagId: String? = null,
    val bookmarkId: String? = null,
    val bookmarkCollapsed: Boolean? = null,
)

@Serializable
data class CreateTagRequestDto(
    val fullPath: String,
)

@Serializable
data class PatchTagRequestDto(
    val colorToken: String,
)

@Serializable
data class PatchSettingsRequestDto(
    val tagSortOrder: String,
)

@Serializable
data class EntryResponseDto(
    val entry: CompanionEntryDto,
)

@Serializable
data class TagResponseDto(
    val tag: CompanionTagDto,
)

@Serializable
data class SseChangeEventDto(
    val version: Long,
)
