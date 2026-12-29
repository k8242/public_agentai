// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "entries",
    indices = [
        Index(value = ["created_at_ms"]),
        Index(value = ["local_date"]),
        Index(value = ["iso_week"]),
        Index(value = ["deleted_at_ms"]),
        Index(value = ["task_status"]),
        Index(value = ["task_priority"]),
        Index(value = ["archived_at_ms"]),
    ],
)
data class EntryEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
    @ColumnInfo(name = "zone_id")
    val zoneId: String,
    @ColumnInfo(name = "local_date")
    val localDate: String,
    @ColumnInfo(name = "iso_week")
    val isoWeek: String,
    @ColumnInfo(name = "body_raw")
    val bodyRaw: String,
    @ColumnInfo(name = "body_plain")
    val bodyPlain: String,
    @ColumnInfo(name = "reply_to_id")
    val replyToId: String? = null,
    @ColumnInfo(name = "content_hash")
    val contentHash: String,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long? = null,
    @ColumnInfo(name = "deleted_at_ms")
    val deletedAtMs: Long? = null,
    @ColumnInfo(name = "task_status", defaultValue = "NONE")
    val taskStatus: String = "NONE",
    @ColumnInfo(name = "reactions_json", defaultValue = "[]")
    val reactionsJson: String = "[]",
    @ColumnInfo(name = "task_priority", defaultValue = "NONE")
    val taskPriority: String = "NONE",
    @ColumnInfo(name = "archived_at_ms")
    val archivedAtMs: Long? = null,
    @ColumnInfo(name = "is_highlighted", defaultValue = "0")
    val isHighlighted: Boolean = false,
)

@Entity(
    tableName = "tags",
    indices = [
        Index(value = ["full_path"], unique = true),
    ],
)
data class TagEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "parent_id")
    val parentId: String? = null,
    @ColumnInfo(name = "full_path")
    val fullPath: String,
    @ColumnInfo(name = "leaf_name")
    val leafName: String,
    @ColumnInfo(name = "root_category")
    val rootCategory: String,
    @ColumnInfo(name = "color_token")
    val colorToken: String,
    @ColumnInfo(name = "aliases_json")
    val aliasesJson: String = "[]",
)

@Entity(
    tableName = "entry_tags",
    primaryKeys = ["entry_id", "tag_id"],
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tag_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["entry_id"]),
        Index(value = ["tag_id"]),
        Index(value = ["state"]),
    ],
)
data class EntryTagEntity(
    @ColumnInfo(name = "entry_id")
    val entryId: String,
    @ColumnInfo(name = "tag_id")
    val tagId: String,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "confidence")
    val confidence: Float = 1.0f,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long,
)

@Entity(
    tableName = "bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["entry_id"]),
    ],
)
data class BookmarkEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "entry_id")
    val entryId: String,
    @ColumnInfo(name = "url_raw")
    val urlRaw: String,
    @ColumnInfo(name = "domain")
    val domain: String,
    @ColumnInfo(name = "title")
    val title: String? = null,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "is_collapsed")
    val isCollapsed: Boolean = true,
    @ColumnInfo(name = "description")
    val description: String? = null,
    @ColumnInfo(name = "site_name")
    val siteName: String? = null,
    @ColumnInfo(name = "twitter_card")
    val twitterCard: String? = null,
    @ColumnInfo(name = "image_url")
    val imageUrl: String? = null,
    @ColumnInfo(name = "cached_thumbnail_path")
    val cachedThumbnailPath: String? = null,
    @ColumnInfo(name = "metadata_fetched_at_ms")
    val metadataFetchedAtMs: Long? = null,
)

@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["entry_id"]),
        Index(value = ["sha256"]),
    ],
)
data class AttachmentEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "entry_id")
    val entryId: String,
    @ColumnInfo(name = "local_filename")
    val localFilename: String,
    @ColumnInfo(name = "mime_type")
    val mimeType: String,
    @ColumnInfo(name = "byte_size")
    val byteSize: Long,
    @ColumnInfo(name = "width")
    val width: Int,
    @ColumnInfo(name = "height")
    val height: Int,
    @ColumnInfo(name = "sha256")
    val sha256: String,
    @ColumnInfo(name = "drive_file_id")
    val driveFileId: String? = null,
)

@Entity(tableName = "auto_tag_rules")
data class AutoTagRuleEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "pattern")
    val pattern: String,
    @ColumnInfo(name = "match_type")
    val matchType: String,
    @ColumnInfo(name = "target_tag_path")
    val targetTagPath: String,
    @ColumnInfo(name = "confidence")
    val confidence: Float = 0.85f,
    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true,
)

@Entity(tableName = "sync_entry_hashes")
data class SyncEntryHashEntity(
    @PrimaryKey
    @ColumnInfo(name = "entry_id")
    val entryId: String,
    @ColumnInfo(name = "last_synced_content_hash")
    val lastSyncedContentHash: String,
    @ColumnInfo(name = "synced_at_ms")
    val syncedAtMs: Long,
)

/**
 * A note's review mark. [currentFingerprint] follows the note on every write, so a mark is out of
 * date exactly when it differs from [reviewedFingerprint], which SQL can test for the chat filters.
 */
@Entity(tableName = "note_reviews")
data class NoteReviewEntity(
    @PrimaryKey
    @ColumnInfo(name = "entry_id")
    val entryId: String,
    @ColumnInfo(name = "is_reviewed")
    val isReviewed: Boolean,
    @ColumnInfo(name = "marked_at_ms")
    val markedAtMs: Long,
    @ColumnInfo(name = "reviewed_fingerprint")
    val reviewedFingerprint: String,
    @ColumnInfo(name = "current_fingerprint")
    val currentFingerprint: String,
)

/** A week's review mark, with a JSON map of entry id to fingerprint for the notes it covered. */
@Entity(tableName = "week_reviews")
data class WeekReviewEntity(
    @PrimaryKey
    @ColumnInfo(name = "week_start")
    val weekStart: String,
    @ColumnInfo(name = "is_reviewed")
    val isReviewed: Boolean,
    @ColumnInfo(name = "marked_at_ms")
    val markedAtMs: Long,
    @ColumnInfo(name = "note_fingerprints_json")
    val noteFingerprintsJson: String,
)
