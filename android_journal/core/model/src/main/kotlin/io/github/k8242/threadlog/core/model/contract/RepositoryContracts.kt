// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.model.contract

import androidx.paging.PagingData
import io.github.k8242.threadlog.core.model.AppColorScheme
import io.github.k8242.threadlog.core.model.Attachment
import io.github.k8242.threadlog.core.model.AutoTagRule
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.Bookmark
import io.github.k8242.threadlog.core.model.CalendarDayCount
import io.github.k8242.threadlog.core.model.ChatFeedFilter
import io.github.k8242.threadlog.core.model.CompactEntrySummary
import io.github.k8242.threadlog.core.model.DrawerOverviewSummary
import io.github.k8242.threadlog.core.model.DrawerTagSummary
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.HybridSearchResult
import io.github.k8242.threadlog.core.model.LinkPreviewMetadata
import io.github.k8242.threadlog.core.model.Tag
import io.github.k8242.threadlog.core.model.TagSortOrder
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.core.model.ThemeMode
import io.github.k8242.threadlog.core.model.TimelineDateBucket
import io.github.k8242.threadlog.core.model.TodoCounts
import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.WeekReview
import io.github.k8242.threadlog.core.model.WeekStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface EntryRepository {
    fun observePagedEntries(): Flow<PagingData<EntryWithDetails>>
    fun observePagedEntries(filter: ChatFeedFilter): Flow<PagingData<EntryWithDetails>> =
        observePagedEntries()
    fun observePagedEntries(
        filter: ChatFeedFilter = ChatFeedFilter.All(),
        includeHiddenPlaceholders: Boolean,
    ): Flow<PagingData<EntryWithDetails>> =
        observePagedEntries(filter)
    fun observeEntry(entryId: String): Flow<EntryWithDetails?>
    suspend fun getEntry(entryId: String): EntryWithDetails?
    suspend fun createEntry(
        bodyRaw: String,
        userTagIds: List<String>,
        replyToId: String? = null,
        pendingAttachments: List<PendingAttachment> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        zoneId: String? = null,
        taskStatus: TaskStatus = TaskStatus.NONE,
    ): EntryWithDetails
    suspend fun createEntry(
        bodyRaw: String,
        userTagIds: List<String>,
        replyToId: String? = null,
        pendingAttachments: List<PendingAttachment> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        zoneId: String? = null,
        taskStatus: TaskStatus = TaskStatus.NONE,
        taskPriority: TaskPriority,
    ): EntryWithDetails = createEntry(
        bodyRaw = bodyRaw,
        userTagIds = userTagIds,
        replyToId = replyToId,
        pendingAttachments = pendingAttachments,
        nowMs = nowMs,
        zoneId = zoneId,
        taskStatus = taskStatus,
    )
    suspend fun editEntry(
        entryId: String,
        newBodyRaw: String,
        nowMs: Long = System.currentTimeMillis(),
    ): EntryWithDetails
    suspend fun editEntry(
        entryId: String,
        newBodyRaw: String,
        nowMs: Long = System.currentTimeMillis(),
        addedAttachments: List<PendingAttachment>,
        removedAttachmentIds: Set<String> = emptySet(),
    ): EntryWithDetails = editEntry(
        entryId = entryId,
        newBodyRaw = newBodyRaw,
        nowMs = nowMs,
    )
    suspend fun setTaskStatus(
        entryId: String,
        taskStatus: TaskStatus,
        nowMs: Long = System.currentTimeMillis(),
    ) {}
    suspend fun setTaskPriority(
        entryId: String,
        taskPriority: TaskPriority,
        nowMs: Long = System.currentTimeMillis(),
    ) {}
    suspend fun setHighlighted(
        entryId: String,
        highlighted: Boolean,
    ) {}
    /** Marks notes reviewed as they are now, or clears their marks. */
    suspend fun setReviewed(
        entryIds: List<String>,
        reviewed: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {}
    suspend fun setArchived(
        entryId: String,
        archived: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {}
    suspend fun updateEntryMetadata(
        entryId: String,
        createdAtMs: Long,
        zoneId: String,
        taskStatus: TaskStatus,
        taskPriority: TaskPriority,
        isHighlighted: Boolean,
        archivedAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ) {}
    suspend fun toggleReaction(
        entryId: String,
        emoji: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {}
    suspend fun softDeleteEntry(entryId: String, nowMs: Long = System.currentTimeMillis())
    suspend fun undoSoftDelete(entryId: String)
    suspend fun findEntryOffset(
        entryId: String,
        filter: ChatFeedFilter = ChatFeedFilter.All(),
        includeHiddenPlaceholders: Boolean = false,
    ): Int? = null
    suspend fun findDateOffset(
        localDate: String,
        filter: ChatFeedFilter = ChatFeedFilter.All(),
        includeHiddenPlaceholders: Boolean = false,
    ): Int? = null
    fun observeTimelineDateBuckets(
        filter: ChatFeedFilter = ChatFeedFilter.All(),
        includeHiddenPlaceholders: Boolean = false,
    ): Flow<List<TimelineDateBucket>> = flowOf(emptyList())
    fun observeTodoCounts(tagFullPath: String? = null): Flow<TodoCounts> = flowOf(TodoCounts())
    fun observeCompactSummaries(): Flow<List<CompactEntrySummary>>
    fun observeCalendarDayCounts(yearMonth: String, filterTagPathPrefix: String? = null): Flow<List<CalendarDayCount>>
    fun observeEntriesForDate(localDate: String, filterTagPathPrefix: String? = null): Flow<List<EntryWithDetails>>
    fun observeContextWindow(startMs: Long, endMs: Long): Flow<List<EntryWithDetails>>
    fun observeEntriesWithPendingAutoTags(): Flow<List<EntryWithDetails>>
    fun observeDrawerOverview(): Flow<DrawerOverviewSummary> = flowOf(DrawerOverviewSummary())
    fun observeDrawerTagSummaries(): Flow<List<DrawerTagSummary>> = flowOf(emptyList())
    suspend fun getEntriesPage(
        filter: ChatFeedFilter = ChatFeedFilter.All(),
        includeHiddenPlaceholders: Boolean = false,
        limit: Int = 60,
        offset: Int = 0,
    ): List<EntryWithDetails> = emptyList()
    fun observeDataVersion(): Flow<Long> = flowOf(0L)
    suspend fun getAttachmentById(attachmentId: String): Attachment? = null
}

/** Review marks on Monday-to-Sunday weeks, keyed by the Monday as `YYYY-MM-DD`. */
interface WeekReviewRepository {
    fun observeWeekReview(weekStart: String): Flow<WeekReview?>
    fun observeWeekReviews(): Flow<Map<String, WeekReview>>

    /**
     * Marks the week and each of its [entries] reviewed. The marks describe [entries] as given, so
     * a note that changed after the summary was copied shows as changed straight away.
     */
    suspend fun markWeekReviewed(
        weekStart: String,
        entries: List<EntryWithDetails>,
        nowMs: Long = System.currentTimeMillis(),
    )

    /** Clears the week's own mark. Its notes keep theirs. */
    suspend fun clearWeekReviewed(weekStart: String, nowMs: Long = System.currentTimeMillis())
}

interface TagRepository {
    fun observeAllTags(): Flow<List<Tag>>
    fun observeRecentTags(limit: Int = 6): Flow<List<Tag>> = flowOf(emptyList())
    suspend fun getAllTags(): List<Tag>
    suspend fun createOrGetTagByPath(fullPath: String, aliases: List<String> = emptyList()): Tag
    suspend fun renameOrMoveTag(tagId: String, newFullPath: String)
    suspend fun updateAliases(tagId: String, aliases: List<String>)
    suspend fun updateTagColor(tagId: String, colorToken: String) {}
    suspend fun deleteTag(tagId: String)
    suspend fun setUserTag(entryId: String, tagId: String, attached: Boolean, nowMs: Long = System.currentTimeMillis())
    suspend fun applyAutoTags(entryId: String, suggestions: List<Pair<String, Float>>, nowMs: Long = System.currentTimeMillis())
    suspend fun promoteAutoTag(entryId: String, tagId: String, nowMs: Long = System.currentTimeMillis())
    suspend fun rejectAutoTag(entryId: String, tagId: String, nowMs: Long = System.currentTimeMillis())
}

interface BookmarkRepository {
    suspend fun getBookmarkById(bookmarkId: String): Bookmark? = null
    suspend fun updateBookmarkTitle(bookmarkId: String, title: String)
    suspend fun setCollapsed(bookmarkId: String, collapsed: Boolean)
    suspend fun getBookmarksMissingTitle(entryId: String): List<Bookmark>
    suspend fun getBookmarksNeedingMetadata(entryId: String): List<Bookmark> =
        getBookmarksMissingTitle(entryId)
    suspend fun updateBookmarkMetadata(bookmarkId: String, metadata: LinkPreviewMetadata) {
        val title = metadata.title?.trim()?.takeIf { it.isNotEmpty() }
        if (title != null) {
            updateBookmarkTitle(bookmarkId, title)
        }
    }
}

interface SearchRepository {
    suspend fun search(
        query: String,
        includeHiddenAutoTags: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): HybridSearchResult

    suspend fun search(
        query: String,
        includeHiddenAutoTags: Boolean = true,
        includeArchived: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): HybridSearchResult = search(
        query = query,
        includeHiddenAutoTags = includeHiddenAutoTags,
        nowMs = nowMs,
    )
}

interface AutoTagRuleRepository {
    fun observeRules(): Flow<List<AutoTagRule>>
    suspend fun getEnabledRules(): List<AutoTagRule>
    suspend fun upsertRule(rule: AutoTagRule)
    suspend fun deleteRule(ruleId: String)
}

interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun getSettings(): UserSettings
    suspend fun setWeekStart(weekStart: WeekStart)
    suspend fun setOfflineOnlyLinks(enabled: Boolean)
    suspend fun setShowHiddenAutoTagsInChat(show: Boolean)
    suspend fun setShowHiddenPlaceholderMessages(show: Boolean) {}
    suspend fun setScheduledBackupCadence(cadence: BackupCadence)
    suspend fun updateSyncLinks(spreadsheetId: String?, mediaFolderId: String?, lastExportIso: String?)
    suspend fun setColorScheme(colorScheme: AppColorScheme) {}
    suspend fun setThemeMode(themeMode: ThemeMode) {}
    suspend fun setTagSortOrder(sortOrder: TagSortOrder) {}
    suspend fun setGoogleOAuthClientId(clientId: String?) {}
    suspend fun updateSyncState(
        spreadsheetId: String?,
        mediaFolderId: String?,
        lastExportIso: String?,
        lastRemoteChecksum: String?,
        lastBackupSuccessAtMs: Long,
        lastBackupError: String? = null,
    ) {
        updateSyncLinks(spreadsheetId, mediaFolderId, lastExportIso)
    }
    suspend fun setLastBackupError(error: String?) {}
    suspend fun recordUserActivity(atMs: Long = System.currentTimeMillis()) {}
}
