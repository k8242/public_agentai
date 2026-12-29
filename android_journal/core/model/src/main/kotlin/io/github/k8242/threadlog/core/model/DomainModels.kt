// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.model

import kotlinx.serialization.Serializable

@Serializable
data class Entry(
    val id: String,                    // UUID v7 (time-sortable)
    val createdAtMs: Long,             // Immutable original capture epoch ms
    val zoneId: String,                // IANA ZoneId captured at write time (e.g. "America/Los_Angeles")
    val localDate: String,             // "YYYY-MM-DD" anchored in zoneId
    val isoWeek: String,               // "YYYY-Www" e.g. "2026-W47" (ISO Monday-start canonical key)
    val bodyRaw: String,               // Raw WhatsApp-formatted text
    val bodyPlain: String,             // Stripped plain text for FTS5 & 1-line previews
    val replyToId: String? = null,     // Nullable FK to quoted entry
    val contentHash: String,           // SHA-256 hex for 3-way sync diffing
    val updatedAtMs: Long? = null,     // Set on edit; null if never edited
    val deletedAtMs: Long? = null,     // Non-null = soft-deleted tombstone
    val taskStatus: TaskStatus = TaskStatus.NONE,
    val reactions: List<String> = emptyList(),
    val taskPriority: TaskPriority = TaskPriority.NONE,
    val isHighlighted: Boolean = false,
    val archivedAtMs: Long? = null,
) {
    val isEdited: Boolean get() = updatedAtMs != null && updatedAtMs > createdAtMs
    val isDeleted: Boolean get() = deletedAtMs != null
    val isArchived: Boolean get() = archivedAtMs != null
    val isTask: Boolean get() = taskStatus != TaskStatus.NONE
    val isTaskDone: Boolean get() = taskStatus == TaskStatus.DONE
}

@Serializable
data class Tag(
    val id: String,
    val parentId: String? = null,
    val fullPath: String,              // Unique normalized path, e.g. "people/friends/Lex"
    val leafName: String,              // e.g. "Lex"
    val rootCategory: TagRootCategory,
    val colorToken: String,            // Semantic token: "people" | "topics" | "projects" | "auto" | "other"
    val aliases: List<String> = emptyList(),
)

@Serializable
data class EntryTag(
    val entryId: String,
    val tagId: String,
    val tag: Tag,
    val state: TagState,
    val confidence: Float = 1.0f,
    val updatedAtMs: Long,
)

@Serializable
data class Bookmark(
    val id: String,
    val entryId: String,
    val urlRaw: String,
    val domain: String,
    val title: String? = null,
    val note: String? = null,
    val isCollapsed: Boolean = true,
    val description: String? = null,
    val siteName: String? = null,
    val twitterCard: String? = null,
    val imageUrl: String? = null,
    val cachedThumbnailPath: String? = null,
    val metadataFetchedAtMs: Long? = null,
)

@Serializable
data class LinkPreviewMetadata(
    val title: String? = null,
    val description: String? = null,
    val siteName: String? = null,
    val twitterCard: String? = null,
    val imageUrl: String? = null,
    val cachedThumbnailPath: String? = null,
    val fetchedAtMs: Long = 0L,
)

@Serializable
data class Attachment(
    val id: String,
    val entryId: String,
    val localFilename: String,         // Relative path under filesDir, e.g. "media/<uuid>.webp"
    val mimeType: String,              // "image/webp" or "image/jpeg"
    val byteSize: Long,                // Guaranteed <= 655_360L
    val width: Int,
    val height: Int,
    val sha256: String,
    val driveFileId: String? = null,
)

data class ReplyPreview(
    val entryId: String,
    val snippet: String,
    val createdAtMs: Long,
    val zoneId: String,
    val isDeleted: Boolean,
)

data class EntryWithDetails(
    val entry: Entry,
    val tags: List<EntryTag>,
    val bookmarks: List<Bookmark>,
    val attachments: List<Attachment>,
    val replyPreview: ReplyPreview? = null,
    val dailyOrdinal: Int = 0,
    val review: NoteReview? = null,    // Null when not marked reviewed
) {
    val visibleTags: List<EntryTag>
        get() = tags.filter { it.state == TagState.USER || it.state == TagState.AUTO_PROMOTED }
    val hiddenAutoTags: List<EntryTag>
        get() = tags.filter { it.state == TagState.AUTO_HIDDEN }
    val rejectedTags: List<EntryTag>
        get() = tags.filter { it.state == TagState.AUTO_REJECTED }
}

/** Fast SQLite projection for Compact Weekly View (`substr(body_plain, 1, 140)`). */
data class CompactEntrySummary(
    val id: String,
    val createdAtMs: Long,
    val zoneId: String,
    val localDate: String,
    val preview140: String,
    val hasAttachments: Boolean,
    val hasBookmarks: Boolean,
    val hasCodeBlock: Boolean,
    val taskStatus: TaskStatus = TaskStatus.NONE,
    val taskPriority: TaskPriority = TaskPriority.NONE,
    val isHighlighted: Boolean = false,
) {
    val isTask: Boolean get() = taskStatus != TaskStatus.NONE
    val isTaskDone: Boolean get() = taskStatus == TaskStatus.DONE
}

data class CalendarDayCount(
    val localDate: String,             // "YYYY-MM-DD"
    val entryCount: Int,
    val openTodoCount: Int = 0,
    val completedTodoCount: Int = 0,
)

@Serializable
data class AutoTagRule(
    val id: String,
    val pattern: String,               // Keyword, alias, or domain (e.g. "github.com")
    val matchType: RuleMatchType,
    val targetTagPath: String,         // e.g. "projects/journal-app"
    val confidence: Float = 0.85f,
    val enabled: Boolean = true,
)

data class AutoTagSuggestion(
    val tagPath: String,
    val confidence: Float,
    val reason: String,
)

/** Active filter controlling which notes appear in the Chat feed. */
sealed interface ChatFeedFilter {
    data class All(
        val untaggedOnly: Boolean = false,
        val hideTodos: Boolean = false,
        val reviewFilter: ReviewFilter = ReviewFilter.ANY,
    ) : ChatFeedFilter

    data class Todos(
        val mode: TodoFilterMode = TodoFilterMode.OPEN,
        val priorityFilter: TaskPriority? = null,
        val sortOrder: TodoSortOrder = TodoSortOrder.NEWEST,
        val tagId: String? = null,
        val tagFullPath: String? = null,
        val tagDisplayLabel: String? = null,
    ) : ChatFeedFilter

    data class TagSubtree(
        val tagId: String,
        val fullPath: String,
        val displayLabel: String,
        val selectedSubTagId: String? = null,
        val selectedSubTagPath: String? = null,
        val todoFilterMode: TodoFilterMode? = null,
        val priorityFilter: TaskPriority? = null,
        val todoSortOrder: TodoSortOrder = TodoSortOrder.NEWEST,
    ) : ChatFeedFilter {
        val effectiveTagId: String get() = selectedSubTagId ?: tagId
        val effectiveFullPath: String get() = selectedSubTagPath ?: fullPath
    }

    data object Archived : ChatFeedFilter
}

/** Aggregate open and completed TODO counts (globally or scoped to a tag subtree). */
data class TodoCounts(
    val openCount: Int = 0,
    val completedCount: Int = 0,
)

/** High-level counts & previews displayed in the hidable left panel. */
data class DrawerOverviewSummary(
    val totalEntryCount: Int = 0,
    val latestEntryPreview: String? = null,
    val openTodoCount: Int = 0,
    val completedTodoCount: Int = 0,
    val latestOpenTodoPreview: String? = null,
    val archivedCount: Int = 0,
)

/** Per-day entry bucket for fast timeline scrubber indexing. */
data class TimelineDateBucket(
    val localDate: String,
    val entryCount: Int,
)

/** Per-tag conversation-style summary row displayed in the hidable left panel. */
data class DrawerTagSummary(
    val tag: Tag,
    val entryCount: Int,
    val openTodoCount: Int,
    val latestPreview: String? = null,
    val latestCreatedAtMs: Long? = null,
)

@Serializable
data class UserSettings(
    val weekStart: WeekStart = WeekStart.MONDAY,
    val offlineOnlyLinks: Boolean = false,
    val showHiddenAutoTagsInChat: Boolean = false,
    val showHiddenPlaceholderMessages: Boolean = false,
    val scheduledBackupCadence: BackupCadence = BackupCadence.SMART,
    val linkedSpreadsheetId: String? = null,
    val linkedMediaFolderId: String? = null,
    val lastExportIso: String? = null,
    val deviceId: String = "",
    val colorScheme: AppColorScheme = AppColorScheme.TEAL,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val tagSortOrder: TagSortOrder = TagSortOrder.RECENT,
    val googleOAuthClientId: String? = null,
    val lastRemoteChecksum: String? = null,
    val lastBackupSuccessAtMs: Long = 0L,
    val lastUserActivityAtMs: Long = 0L,
    val lastBackupError: String? = null,
)
