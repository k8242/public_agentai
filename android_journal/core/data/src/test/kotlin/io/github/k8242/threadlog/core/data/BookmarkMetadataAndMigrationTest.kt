// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data

import android.content.Context
import android.content.ContextWrapper
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.data.local.ThreadLogDatabase
import io.github.k8242.threadlog.core.data.local.ThreadLogDatabaseCallback
import io.github.k8242.threadlog.core.model.BackupFormat
import io.github.k8242.threadlog.core.model.BackupWorkbook
import io.github.k8242.threadlog.core.model.DiffChangeType
import io.github.k8242.threadlog.core.model.EntryDiffItem
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.LinkPreviewMetadata
import io.github.k8242.threadlog.core.model.SheetEntryRow
import io.github.k8242.threadlog.core.model.SyncDiffPreview
import io.github.k8242.threadlog.core.model.SyncMetaRecord
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

class BookmarkMetadataAndMigrationTest {

    private lateinit var graph: TestDataGraph

    @Before
    fun setUp() {
        graph = TestDatabaseFactory.createGraph()
    }

    @After
    fun tearDown() {
        graph.close()
    }

    @Test
    fun migration4To5_migratesExistingV4DatabaseCleanlyWithoutLosingBookmarks() = runTest {
        val tempDir = Files.createTempDirectory("threadlog-v4-mig").toFile()
        val dbFile = File(tempDir, "threadlog_v4.db")
        try {
            // Seed a real v4 SQLite database matching exported schema 4.json.
            val driver = BundledSQLiteDriver()
            val conn = driver.open(dbFile.absolutePath)
            try {
                conn.execSQL("PRAGMA user_version = 4")
                conn.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `entries` (
                        `id` TEXT NOT NULL,
                        `created_at_ms` INTEGER NOT NULL,
                        `zone_id` TEXT NOT NULL,
                        `local_date` TEXT NOT NULL,
                        `iso_week` TEXT NOT NULL,
                        `body_raw` TEXT NOT NULL,
                        `body_plain` TEXT NOT NULL,
                        `reply_to_id` TEXT,
                        `content_hash` TEXT NOT NULL,
                        `updated_at_ms` INTEGER,
                        `deleted_at_ms` INTEGER,
                        `task_status` TEXT NOT NULL DEFAULT 'NONE',
                        `reactions_json` TEXT NOT NULL DEFAULT '[]',
                        `task_priority` TEXT NOT NULL DEFAULT 'NONE',
                        `archived_at_ms` INTEGER,
                        `is_highlighted` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entries_created_at_ms` ON `entries` (`created_at_ms`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entries_local_date` ON `entries` (`local_date`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entries_iso_week` ON `entries` (`iso_week`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entries_deleted_at_ms` ON `entries` (`deleted_at_ms`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entries_task_status` ON `entries` (`task_status`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entries_task_priority` ON `entries` (`task_priority`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entries_archived_at_ms` ON `entries` (`archived_at_ms`)")

                conn.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `tags` (
                        `id` TEXT NOT NULL,
                        `parent_id` TEXT,
                        `full_path` TEXT NOT NULL,
                        `leaf_name` TEXT NOT NULL,
                        `root_category` TEXT NOT NULL,
                        `color_token` TEXT NOT NULL,
                        `aliases_json` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                conn.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_full_path` ON `tags` (`full_path`)")

                conn.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `entry_tags` (
                        `entry_id` TEXT NOT NULL,
                        `tag_id` TEXT NOT NULL,
                        `state` TEXT NOT NULL,
                        `confidence` REAL NOT NULL,
                        `updated_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`entry_id`, `tag_id`),
                        FOREIGN KEY(`entry_id`) REFERENCES `entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`tag_id`) REFERENCES `tags`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entry_tags_entry_id` ON `entry_tags` (`entry_id`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entry_tags_tag_id` ON `entry_tags` (`tag_id`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_entry_tags_state` ON `entry_tags` (`state`)")

                conn.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `bookmarks` (
                        `id` TEXT NOT NULL,
                        `entry_id` TEXT NOT NULL,
                        `url_raw` TEXT NOT NULL,
                        `domain` TEXT NOT NULL,
                        `title` TEXT,
                        `note` TEXT,
                        `is_collapsed` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`entry_id`) REFERENCES `entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_entry_id` ON `bookmarks` (`entry_id`)")

                conn.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `attachments` (
                        `id` TEXT NOT NULL,
                        `entry_id` TEXT NOT NULL,
                        `local_filename` TEXT NOT NULL,
                        `mime_type` TEXT NOT NULL,
                        `byte_size` INTEGER NOT NULL,
                        `width` INTEGER NOT NULL,
                        `height` INTEGER NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `drive_file_id` TEXT,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`entry_id`) REFERENCES `entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_attachments_entry_id` ON `attachments` (`entry_id`)")
                conn.execSQL("CREATE INDEX IF NOT EXISTS `index_attachments_sha256` ON `attachments` (`sha256`)")

                conn.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `auto_tag_rules` (
                        `id` TEXT NOT NULL,
                        `pattern` TEXT NOT NULL,
                        `match_type` TEXT NOT NULL,
                        `target_tag_path` TEXT NOT NULL,
                        `confidence` REAL NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )

                conn.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_entry_hashes` (
                        `entry_id` TEXT NOT NULL,
                        `last_synced_content_hash` TEXT NOT NULL,
                        `synced_at_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`entry_id`)
                    )
                    """.trimIndent(),
                )

                conn.execSQL(
                    "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
                )
                conn.execSQL(
                    "INSERT OR REPLACE INTO room_master_table (id, identity_hash) " +
                        "VALUES(42, '23b3dd190a474fb426653c700e7e24f9')",
                )

                conn.execSQL(
                    """
                    INSERT INTO entries (id, created_at_ms, zone_id, local_date, iso_week, body_raw, body_plain, content_hash)
                    VALUES ('entry-v4', 1763600000000, 'UTC', '2026-11-20', '2026-W47', 'Read https://kotlinlang.org', 'Read https://kotlinlang.org', 'hash-v4')
                    """.trimIndent(),
                )
                conn.execSQL(
                    """
                    INSERT INTO bookmarks (id, entry_id, url_raw, domain, title, note, is_collapsed)
                    VALUES ('bm-v4', 'entry-v4', 'https://kotlinlang.org', 'kotlinlang.org', 'Kotlin', 'Docs', 0)
                    """.trimIndent(),
                )
            } finally {
                conn.close()
            }

            // Open with the current Room version and every migration to exercise Room's full schema validation.
            val fileContext: Context = object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
                override fun getDatabasePath(name: String): File = dbFile
            }
            val migratedDb = Room.databaseBuilder(
                context = fileContext,
                klass = ThreadLogDatabase::class.java,
                name = dbFile.name,
            )
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .addMigrations(
                    ThreadLogDatabase.MIGRATION_1_2,
                    ThreadLogDatabase.MIGRATION_2_3,
                    ThreadLogDatabase.MIGRATION_3_4,
                    ThreadLogDatabase.MIGRATION_4_5,
                    ThreadLogDatabase.MIGRATION_5_6,
                )
                .addCallback(ThreadLogDatabaseCallback())
                .build()

            try {
                val migrated = migratedDb.bookmarkDao().getById("bm-v4")
                assertThat(migrated).isNotNull()
                assertThat(migrated!!.entryId).isEqualTo("entry-v4")
                assertThat(migrated.urlRaw).isEqualTo("https://kotlinlang.org")
                assertThat(migrated.domain).isEqualTo("kotlinlang.org")
                assertThat(migrated.title).isEqualTo("Kotlin")
                assertThat(migrated.note).isEqualTo("Docs")
                assertThat(migrated.isCollapsed).isFalse()
                assertThat(migrated.description).isNull()
                assertThat(migrated.siteName).isNull()
                assertThat(migrated.twitterCard).isNull()
                assertThat(migrated.imageUrl).isNull()
                assertThat(migrated.cachedThumbnailPath).isNull()
                assertThat(migrated.metadataFetchedAtMs).isNull()

                // Migrated bookmark has metadata_fetched_at_ms = NULL so it is eligible for enrichment.
                val needingMetadata = migratedDb.bookmarkDao().getNeedingMetadataForEntry("entry-v4")
                assertThat(needingMetadata.map { it.id }).containsExactly("bm-v4")

                // v6 adds empty review tables, so nothing starts out marked.
                assertThat(migratedDb.reviewDao().getAllNoteReviews()).isEmpty()
                assertThat(migratedDb.reviewDao().getAllWeekReviews()).isEmpty()
            } finally {
                migratedDb.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun updateBookmarkMetadata_persistsFields_autoExpandsOnce_preservesManualCollapse_andHashRules() = runTest {
        val baseMs = 1_763_600_000_000L

        // 1. Entry with title-only metadata arrival should NOT auto-expand.
        val titleOnlyEntry = graph.entryRepository.createEntry(
            bodyRaw = "Title only link: https://example.com/title-only",
            userTagIds = emptyList(),
            nowMs = baseMs,
            zoneId = "UTC",
        )
        val titleOnlyBookmark = titleOnlyEntry.bookmarks.single()
        assertThat(titleOnlyBookmark.isCollapsed).isTrue()
        assertThat(graph.bookmarkRepository.getBookmarksNeedingMetadata(titleOnlyEntry.entry.id).map { it.id })
            .containsExactly(titleOnlyBookmark.id)

        graph.bookmarkRepository.updateBookmarkMetadata(
            bookmarkId = titleOnlyBookmark.id,
            metadata = LinkPreviewMetadata(
                title = "  Plain Title  ",
                fetchedAtMs = baseMs + 1_000L,
            ),
        )
        val afterTitleOnly = graph.entryRepository.getEntry(titleOnlyEntry.entry.id)!!
        assertThat(afterTitleOnly.entry.contentHash).isNotEqualTo(titleOnlyEntry.entry.contentHash)
        val updatedTitleOnlyBm = afterTitleOnly.bookmarks.single()
        assertThat(updatedTitleOnlyBm.title).isEqualTo("Plain Title")
        assertThat(updatedTitleOnlyBm.isCollapsed).isTrue()
        assertThat(updatedTitleOnlyBm.metadataFetchedAtMs).isEqualTo(baseMs + 1_000L)
        assertThat(graph.bookmarkRepository.getBookmarksNeedingMetadata(titleOnlyEntry.entry.id)).isEmpty()

        // 2. Entry with rich metadata arrival auto-expands on first fetch and persists all OG/Twitter fields.
        val richEntry = graph.entryRepository.createEntry(
            bodyRaw = "Rich link: https://example.com/rich-post",
            userTagIds = emptyList(),
            nowMs = baseMs + 2_000L,
            zoneId = "UTC",
        )
        val richBookmark = richEntry.bookmarks.single()
        val initialRichHash = richEntry.entry.contentHash

        // First fetch with description + thumbnail but null title -> auto-expands AND leaves contentHash untouched!
        graph.bookmarkRepository.updateBookmarkMetadata(
            bookmarkId = richBookmark.id,
            metadata = LinkPreviewMetadata(
                title = null,
                description = "A rich OpenGraph description",
                siteName = "Example Blog",
                twitterCard = "summary_large_image",
                imageUrl = "https://cdn.example.com/hero.jpg",
                cachedThumbnailPath = "/cache/link_previews/hero.webp",
                fetchedAtMs = baseMs + 3_000L,
            ),
        )
        val afterFirstRich = graph.entryRepository.getEntry(richEntry.entry.id)!!
        assertThat(afterFirstRich.entry.contentHash).isEqualTo(initialRichHash)
        val bmAfterFirstRich = afterFirstRich.bookmarks.single()
        assertThat(bmAfterFirstRich.title).isNull()
        assertThat(bmAfterFirstRich.description).isEqualTo("A rich OpenGraph description")
        assertThat(bmAfterFirstRich.siteName).isEqualTo("Example Blog")
        assertThat(bmAfterFirstRich.twitterCard).isEqualTo("summary_large_image")
        assertThat(bmAfterFirstRich.imageUrl).isEqualTo("https://cdn.example.com/hero.jpg")
        assertThat(bmAfterFirstRich.cachedThumbnailPath).isEqualTo("/cache/link_previews/hero.webp")
        assertThat(bmAfterFirstRich.metadataFetchedAtMs).isEqualTo(baseMs + 3_000L)
        assertThat(bmAfterFirstRich.isCollapsed).isFalse()

        // Set a title so we can verify title preservation and contentHash stability on subsequent metadata refresh.
        graph.bookmarkRepository.updateBookmarkTitle(richBookmark.id, "Existing Title")
        val hashWithTitle = graph.entryRepository.getEntry(richEntry.entry.id)!!.entry.contentHash
        assertThat(hashWithTitle).isNotEqualTo(initialRichHash)

        // User manually collapses the preview card.
        graph.bookmarkRepository.setCollapsed(richBookmark.id, collapsed = true)
        assertThat(graph.entryRepository.getEntry(richEntry.entry.id)!!.bookmarks.single().isCollapsed).isTrue()

        // Subsequent metadata update with blank title and updated description/thumbnail MUST:
        // - preserve existing non-blank title
        // - preserve manual collapse state (isCollapsed = true)
        // - NOT alter contentHash
        graph.bookmarkRepository.updateBookmarkMetadata(
            bookmarkId = richBookmark.id,
            metadata = LinkPreviewMetadata(
                title = "   ",
                description = "Updated description text",
                siteName = "Example News",
                twitterCard = "summary",
                imageUrl = "https://cdn.example.com/thumb2.png",
                cachedThumbnailPath = "/cache/link_previews/thumb2.webp",
                fetchedAtMs = baseMs + 5_000L,
            ),
        )
        val afterSecondRich = graph.entryRepository.getEntry(richEntry.entry.id)!!
        assertThat(afterSecondRich.entry.contentHash).isEqualTo(hashWithTitle)
        val bmAfterSecondRich = afterSecondRich.bookmarks.single()
        assertThat(bmAfterSecondRich.title).isEqualTo("Existing Title")
        assertThat(bmAfterSecondRich.description).isEqualTo("Updated description text")
        assertThat(bmAfterSecondRich.siteName).isEqualTo("Example News")
        assertThat(bmAfterSecondRich.twitterCard).isEqualTo("summary")
        assertThat(bmAfterSecondRich.imageUrl).isEqualTo("https://cdn.example.com/thumb2.png")
        assertThat(bmAfterSecondRich.cachedThumbnailPath).isEqualTo("/cache/link_previews/thumb2.webp")
        assertThat(bmAfterSecondRich.metadataFetchedAtMs).isEqualTo(baseMs + 5_000L)
        assertThat(bmAfterSecondRich.isCollapsed).isTrue()
    }

    @Test
    fun editEntry_preservesRichMetadataForUnchangedUrls_andDropsStaleUrls() = runTest {
        val t0 = Instant.parse("2026-11-20T10:00:00Z").toEpochMilli()
        val created = graph.entryRepository.createEntry(
            bodyRaw = "Links: https://example.com/keep and https://example.com/drop",
            userTagIds = emptyList(),
            nowMs = t0,
            zoneId = "UTC",
        )
        val kept = created.bookmarks.first { it.urlRaw == "https://example.com/keep" }
        graph.bookmarkRepository.updateBookmarkMetadata(
            bookmarkId = kept.id,
            metadata = LinkPreviewMetadata(
                title = "Kept Article",
                description = "Kept summary",
                siteName = "Example",
                twitterCard = "summary_large_image",
                imageUrl = "https://example.com/keep.png",
                cachedThumbnailPath = "/cache/link_previews/keep.webp",
                fetchedAtMs = t0 + 1_000L,
            ),
        )

        val edited = graph.entryRepository.editEntry(
            entryId = created.entry.id,
            newBodyRaw = "Edited links: https://example.com/keep and https://example.com/new",
            nowMs = t0 + 2_000L,
        )

        val byUrl = edited.bookmarks.associateBy { it.urlRaw }
        assertThat(byUrl.keys).containsExactly(
            "https://example.com/keep",
            "https://example.com/new",
        )
        val preserved = byUrl.getValue("https://example.com/keep")
        assertThat(preserved.id).isEqualTo(kept.id)
        assertThat(preserved.title).isEqualTo("Kept Article")
        assertThat(preserved.description).isEqualTo("Kept summary")
        assertThat(preserved.siteName).isEqualTo("Example")
        assertThat(preserved.twitterCard).isEqualTo("summary_large_image")
        assertThat(preserved.imageUrl).isEqualTo("https://example.com/keep.png")
        assertThat(preserved.cachedThumbnailPath).isEqualTo("/cache/link_previews/keep.webp")
        assertThat(preserved.metadataFetchedAtMs).isEqualTo(t0 + 1_000L)
        assertThat(preserved.isCollapsed).isFalse()

        val added = byUrl.getValue("https://example.com/new")
        assertThat(added.description).isNull()
        assertThat(added.cachedThumbnailPath).isNull()
        assertThat(added.metadataFetchedAtMs).isNull()
        assertThat(added.isCollapsed).isTrue()
        assertThat(graph.bookmarkRepository.getBookmarksNeedingMetadata(created.entry.id).map { it.urlRaw })
            .containsExactly("https://example.com/new")
    }

    @Test
    fun backupMergeRestore_preservesRichMetadataForUnchangedUrls() = runTest {
        val t0 = Instant.parse("2026-11-20T10:00:00Z").toEpochMilli()
        val created = graph.entryRepository.createEntry(
            bodyRaw = "Check https://example.com/synced",
            userTagIds = emptyList(),
            nowMs = t0,
            zoneId = "UTC",
        )
        val bm = created.bookmarks.single()
        graph.bookmarkRepository.updateBookmarkMetadata(
            bookmarkId = bm.id,
            metadata = LinkPreviewMetadata(
                title = "Synced Title",
                description = "Cached local OG summary",
                siteName = "Example",
                twitterCard = "summary_large_image",
                imageUrl = "https://example.com/synced.jpg",
                cachedThumbnailPath = "/cache/link_previews/synced.webp",
                fetchedAtMs = t0 + 500L,
            ),
        )

        val remoteRow = SheetEntryRow(
            entryId = created.entry.id,
            createdAtIso = "2026-11-20T10:00:00Z",
            zoneId = "UTC",
            bodyRaw = "Check https://example.com/synced (edited on laptop)",
            visibleTags = emptyList(),
            hiddenAutoTags = emptyList(),
            rejectedTags = emptyList(),
            bookmarksPipe = "https://example.com/synced|Synced Title",
            mediaDriveIds = emptyList(),
            replyToId = null,
            updatedAtIso = "2026-11-20T10:05:00Z",
            deleted = false,
        )
        val diff = SyncDiffPreview(
            sourceFormat = BackupFormat.GOOGLE_SHEETS,
            newItems = emptyList(),
            editedItems = listOf(
                EntryDiffItem(
                    diffKey = created.entry.id,
                    changeType = DiffChangeType.EDITED_FROM_REMOTE,
                    localEntry = created,
                    remoteRow = remoteRow,
                ),
            ),
            deletedItems = emptyList(),
            conflicts = emptyList(),
            tagChangesCount = 0,
            missingMediaIds = emptyList(),
            remoteWorkbook = BackupWorkbook(
                entries = listOf(remoteRow),
                tags = emptyList(),
                meta = SyncMetaRecord(
                    schemaVersion = 1,
                    lastExportIso = "2026-11-20T10:05:00Z",
                    deviceId = "laptop",
                    entryCount = 1,
                    checksum = "chk",
                ),
            ),
        )

        graph.backupDataGateway.applyMergeRestore(
            diff = diff,
            resolutions = emptyMap(),
            downloadedMedia = emptyMap(),
        )

        val restored = graph.entryRepository.getEntry(created.entry.id)!!
        assertThat(restored.entry.bodyRaw).contains("(edited on laptop)")
        val restoredBm = restored.bookmarks.single()
        assertThat(restoredBm.id).isEqualTo(bm.id)
        assertThat(restoredBm.title).isEqualTo("Synced Title")
        assertThat(restoredBm.description).isEqualTo("Cached local OG summary")
        assertThat(restoredBm.siteName).isEqualTo("Example")
        assertThat(restoredBm.twitterCard).isEqualTo("summary_large_image")
        assertThat(restoredBm.imageUrl).isEqualTo("https://example.com/synced.jpg")
        assertThat(restoredBm.cachedThumbnailPath).isEqualTo("/cache/link_previews/synced.webp")
        assertThat(restoredBm.metadataFetchedAtMs).isEqualTo(t0 + 500L)
        assertThat(restoredBm.isCollapsed).isFalse()
    }

    @Test
    fun observePagedEntries_invalidatesLiveOnSetCollapsedAndUpdateBookmarkMetadata() = runBlocking {
        val baseMs = 1_763_600_000_000L
        val created = graph.entryRepository.createEntry(
            bodyRaw = "Live paging preview: https://example.com/live",
            userTagIds = emptyList(),
            nowMs = baseMs,
            zoneId = "UTC",
        )
        val bookmarkId = created.bookmarks.single().id

        val latestItems = MutableStateFlow<List<EntryWithDetails>>(emptyList())
        val presenter = object : PagingDataPresenter<EntryWithDetails>(mainContext = Dispatchers.Default) {
            override suspend fun presentPagingDataEvent(event: PagingDataEvent<EntryWithDetails>) {
                latestItems.value = snapshot().items
            }
        }

        val collectorJob = launch(Dispatchers.Default) {
            graph.entryRepository.observePagedEntries().collectLatest { pagingData ->
                presenter.collectFrom(pagingData)
            }
        }

        try {
            // 1. Initial load shows collapsed bookmark with null metadata.
            val initial = withTimeout(5_000L) {
                latestItems.first { list -> list.any { it.entry.id == created.entry.id } }
            }
            val initialBm = initial.first { it.entry.id == created.entry.id }.bookmarks.single()
            assertThat(initialBm.isCollapsed).isTrue()
            assertThat(initialBm.description).isNull()

            // 2. Updating rich metadata without changing title does NOT touch `entries`,
            //    so live refresh MUST come from `bookmarks` invalidation.
            graph.bookmarkRepository.updateBookmarkMetadata(
                bookmarkId = bookmarkId,
                metadata = LinkPreviewMetadata(
                    title = null,
                    description = "Live OG summary",
                    siteName = "LiveSite",
                    twitterCard = "summary_large_image",
                    imageUrl = "https://example.com/live.jpg",
                    cachedThumbnailPath = "/cache/link_previews/live.webp",
                    fetchedAtMs = baseMs + 1_000L,
                ),
            )
            val afterMetadata = withTimeout(5_000L) {
                latestItems.first { list ->
                    val bm = list.firstOrNull { it.entry.id == created.entry.id }?.bookmarks?.singleOrNull()
                    bm?.description == "Live OG summary" && bm.isCollapsed == false
                }
            }
            val refreshedBm = afterMetadata.first { it.entry.id == created.entry.id }.bookmarks.single()
            assertThat(refreshedBm.siteName).isEqualTo("LiveSite")
            assertThat(refreshedBm.cachedThumbnailPath).isEqualTo("/cache/link_previews/live.webp")
            assertThat(refreshedBm.isCollapsed).isFalse()

            // 3. Toggling setCollapsed also touches ONLY `bookmarks` and MUST invalidate live PagingSource.
            graph.bookmarkRepository.setCollapsed(bookmarkId, collapsed = true)
            val afterCollapse = withTimeout(5_000L) {
                latestItems.first { list ->
                    val bm = list.firstOrNull { it.entry.id == created.entry.id }?.bookmarks?.singleOrNull()
                    bm?.description == "Live OG summary" && bm.isCollapsed == true
                }
            }
            assertThat(afterCollapse.first { it.entry.id == created.entry.id }.bookmarks.single().isCollapsed).isTrue()
        } finally {
            collectorJob.cancel()
        }
    }
}
