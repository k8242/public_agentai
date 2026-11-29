// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data.repository

import io.github.k8242.threadlog.core.data.local.ThreadLogDatabase
import io.github.k8242.threadlog.core.data.local.dao.BookmarkDao
import io.github.k8242.threadlog.core.data.local.inWriteTransaction
import io.github.k8242.threadlog.core.data.mapper.toDomain
import io.github.k8242.threadlog.core.model.Bookmark
import io.github.k8242.threadlog.core.model.LinkPreviewMetadata
import io.github.k8242.threadlog.core.model.contract.BookmarkRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultBookmarkRepository @Inject constructor(
    private val database: ThreadLogDatabase,
    private val bookmarkDao: BookmarkDao,
    private val hydrator: EntryHydrator,
) : BookmarkRepository {

    override suspend fun getBookmarkById(bookmarkId: String): Bookmark? =
        bookmarkDao.getById(bookmarkId)?.toDomain()

    override suspend fun updateBookmarkTitle(bookmarkId: String, title: String) {
        database.inWriteTransaction {
            val existing = bookmarkDao.getById(bookmarkId) ?: return@inWriteTransaction
            bookmarkDao.updateTitle(bookmarkId, title)
            hydrator.recomputeAndPersistContentHash(existing.entryId)
        }
    }

    override suspend fun setCollapsed(bookmarkId: String, collapsed: Boolean) {
        bookmarkDao.setCollapsed(bookmarkId, collapsed)
    }

    override suspend fun getBookmarksMissingTitle(entryId: String): List<Bookmark> =
        bookmarkDao.getMissingTitleForEntry(entryId).map { it.toDomain() }

    override suspend fun getBookmarksNeedingMetadata(entryId: String): List<Bookmark> =
        bookmarkDao.getNeedingMetadataForEntry(entryId).map { it.toDomain() }

    override suspend fun updateBookmarkMetadata(bookmarkId: String, metadata: LinkPreviewMetadata) {
        database.inWriteTransaction {
            val existing = bookmarkDao.getById(bookmarkId) ?: return@inWriteTransaction
            val cleanedTitle = metadata.title?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedTitle = cleanedTitle ?: existing.title?.takeIf { it.isNotBlank() }
            val cleanedDescription = metadata.description?.trim()?.takeIf { it.isNotEmpty() }
            val cleanedSiteName = metadata.siteName?.trim()?.takeIf { it.isNotEmpty() }
            val cleanedTwitterCard = metadata.twitterCard?.trim()?.takeIf { it.isNotEmpty() }
            val cleanedImageUrl = metadata.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
            val cleanedCachedThumbnailPath = metadata.cachedThumbnailPath?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedFetchedAtMs = metadata.fetchedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()

            val hasRichPreview = !cleanedDescription.isNullOrBlank() || !cleanedCachedThumbnailPath.isNullOrBlank()
            val newIsCollapsed = if (existing.metadataFetchedAtMs == null && hasRichPreview) {
                false
            } else {
                existing.isCollapsed
            }

            bookmarkDao.updateMetadata(
                bookmarkId = bookmarkId,
                title = resolvedTitle,
                description = cleanedDescription,
                siteName = cleanedSiteName,
                twitterCard = cleanedTwitterCard,
                imageUrl = cleanedImageUrl,
                cachedThumbnailPath = cleanedCachedThumbnailPath,
                metadataFetchedAtMs = resolvedFetchedAtMs,
                isCollapsed = newIsCollapsed,
            )

            if (resolvedTitle != existing.title) {
                hydrator.recomputeAndPersistContentHash(existing.entryId)
            }
        }
    }
}
