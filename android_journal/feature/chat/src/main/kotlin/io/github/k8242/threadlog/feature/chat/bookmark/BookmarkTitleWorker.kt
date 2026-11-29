// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.chat.bookmark

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.k8242.threadlog.core.model.LinkPreviewMetadata
import io.github.k8242.threadlog.core.model.contract.BookmarkRepository
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * Background [CoroutineWorker] that fetches OpenGraph / Twitter Card preview metadata and caches
 * local thumbnails for bookmarks attached to an entry.
 *
 * Strictly respects `offlineOnlyLinks` in [SettingsRepository]: when enabled, returns immediately
 * without issuing any network requests.
 */
@HiltWorker
class BookmarkTitleWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val bookmarkRepository: BookmarkRepository,
    private val settingsRepository: SettingsRepository,
    private val titleFetcher: BookmarkTitleFetcher,
    private val thumbnailCache: LinkPreviewThumbnailCache,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val entryId = inputData.getString(KEY_ENTRY_ID)?.trim()
        if (entryId.isNullOrEmpty()) {
            return Result.failure()
        }

        if (settingsRepository.getSettings().offlineOnlyLinks) {
            return Result.success()
        }

        val bookmarks = bookmarkRepository.getBookmarksNeedingMetadata(entryId)
        if (bookmarks.isEmpty()) {
            return Result.success()
        }

        var hadIoFailure = false
        for (bookmark in bookmarks) {
            try {
                val metadata = titleFetcher.fetchMetadata(bookmark.urlRaw)
                if (metadata != null) {
                    val cachedPath = metadata.imageUrl
                        ?.takeIf { it.isNotBlank() }
                        ?.let { imageUrl ->
                            try {
                                thumbnailCache.fetchAndCacheThumbnail(imageUrl)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                null
                            }
                        }
                    bookmarkRepository.updateBookmarkMetadata(
                        bookmarkId = bookmark.id,
                        metadata = metadata.copy(cachedThumbnailPath = cachedPath),
                    )
                } else {
                    // Clean non-HTML / non-2xx / empty-head response without IOException:
                    // stamp fetchedAtMs so WorkManager avoids repeatedly refetching this URL.
                    bookmarkRepository.updateBookmarkMetadata(
                        bookmarkId = bookmark.id,
                        metadata = LinkPreviewMetadata(fetchedAtMs = System.currentTimeMillis()),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                hadIoFailure = true
            } catch (_: Exception) {
                // Non-I/O parsing or unexpected per-URL error should not block remaining bookmarks.
            }
        }

        return if (hadIoFailure && runAttemptCount < MAX_RETRY_ATTEMPTS) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        const val KEY_ENTRY_ID = "entry_id"
        const val MAX_RETRY_ATTEMPTS = 3
    }
}
