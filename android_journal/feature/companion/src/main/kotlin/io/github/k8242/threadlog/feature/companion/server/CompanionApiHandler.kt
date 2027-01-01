// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import io.github.k8242.threadlog.core.model.Bookmark
import io.github.k8242.threadlog.core.model.ChatFeedFilter
import io.github.k8242.threadlog.core.model.DrawerOverviewSummary
import io.github.k8242.threadlog.core.model.DrawerTagSummary
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.ReplyPreview
import io.github.k8242.threadlog.core.model.Tag
import io.github.k8242.threadlog.core.model.TagColorPreset
import io.github.k8242.threadlog.core.model.TagSortOrder
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.core.model.TodoFilterMode
import io.github.k8242.threadlog.core.model.TodoSortOrder
import io.github.k8242.threadlog.core.model.contract.AutoTagScheduler
import io.github.k8242.threadlog.core.model.contract.BookmarkRepository
import io.github.k8242.threadlog.core.model.contract.BookmarkTitleScheduler
import io.github.k8242.threadlog.core.model.contract.EntryRepository
import io.github.k8242.threadlog.core.model.contract.LeafDisambiguator
import io.github.k8242.threadlog.core.model.contract.MediaCompressor
import io.github.k8242.threadlog.core.model.contract.MediaStorage
import io.github.k8242.threadlog.core.model.contract.PendingAttachment
import io.github.k8242.threadlog.core.model.contract.SearchRepository
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import io.github.k8242.threadlog.core.model.contract.TagRepository
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.DateTimeException
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

/**
 * Pure-Kotlin router & handler for the Stage 1 Wi-Fi Companion static web assets and REST API.
 */
@Singleton
class CompanionApiHandler @Inject constructor(
    private val entryRepository: EntryRepository,
    private val tagRepository: TagRepository,
    private val bookmarkRepository: BookmarkRepository,
    private val searchRepository: SearchRepository,
    private val settingsRepository: SettingsRepository,
    private val mediaStorage: MediaStorage,
    private val mediaCompressor: MediaCompressor,
    private val bookmarkTitleScheduler: BookmarkTitleScheduler,
    private val autoTagScheduler: AutoTagScheduler,
    private val leafDisambiguator: LeafDisambiguator,
    private val authManager: CompanionAuthManager,
    private val assetProvider: CompanionAssetProvider,
    @Named(QUALIFIER_THUMBNAIL_CACHE_DIR)
    private val thumbnailCacheDir: File,
    @Named(QUALIFIER_APP_VERSION)
    private val appVersion: String = DEFAULT_APP_VERSION,
) {

    suspend fun handle(request: CompanionHttpRequest): CompanionHttpResponse {
        return try {
            val path = request.path
            if (!path.startsWith("/api/")) {
                return handleStaticAsset(request)
            }
            handleApiRequest(request)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SerializationException) {
            errorJson(400, "Bad Request", se.message ?: "Malformed JSON request body")
        } catch (iae: IllegalArgumentException) {
            errorJson(400, "Bad Request", iae.message ?: "Invalid request parameter")
        } catch (t: Throwable) {
            errorJson(500, "Internal Server Error", t.message ?: "Unexpected server error")
        }
    }

    private fun handleStaticAsset(request: CompanionHttpRequest): CompanionHttpResponse {
        if (request.method != "GET" && request.method != "HEAD") {
            return errorJson(405, "Method Not Allowed", "Method not allowed")
        }

        val rawPathOnly = request.rawTarget.substringBefore('?')
        if (hasUnsafeRawPath(rawPathOnly)) {
            return errorJson(403, "Forbidden", "Forbidden path")
        }

        val relativePath = sanitizeStaticPath(request.path)
            ?: return errorJson(403, "Forbidden", "Forbidden path")

        val asset = assetProvider.openAsset(relativePath)
            ?: return errorJson(404, "Not Found", "Asset not found")

        val (bytes, mimeType) = asset
        return CompanionHttpResponse(
            status = 200,
            statusText = "OK",
            contentType = mimeType,
            body = if (request.method == "HEAD") ByteArray(0) else bytes,
            extraHeaders = mapOf(
                "X-Content-Type-Options" to "nosniff",
                "Cache-Control" to "no-cache",
            ),
        )
    }

    private suspend fun handleApiRequest(request: CompanionHttpRequest): CompanionHttpResponse {
        val method = request.method
        val path = request.path

        // Public endpoints
        if (method == "GET" && path == "/api/info") {
            return jsonResponse(
                status = 200,
                statusText = "OK",
                payload = ServerInfoDto(
                    appName = "ThreadLog",
                    version = appVersion,
                    requiresPin = true,
                ),
            )
        }

        if (method == "POST" && path == "/api/pair") {
            val req = decodeJson<PairRequestDto>(request.body)
            return when (val result = authManager.pair(req.pin)) {
                is CompanionAuthManager.PairResult.Success -> jsonResponse(
                    status = 200,
                    statusText = "OK",
                    payload = PairResponseDto(token = result.token),
                )

                CompanionAuthManager.PairResult.InvalidPin -> errorJson(
                    status = 401,
                    statusText = "Unauthorized",
                    message = "Invalid pairing PIN",
                )

                is CompanionAuthManager.PairResult.RateLimited -> CompanionHttpResponse(
                    status = 429,
                    statusText = "Too Many Requests",
                    contentType = MIME_JSON,
                    body = CompanionJson.encodeToString(
                        ErrorDto(
                            error = "Too many failed pairing attempts",
                            retryAfterSeconds = result.retryAfterSeconds,
                        ),
                    ).toByteArray(StandardCharsets.UTF_8),
                    extraHeaders = mapOf(
                        "Retry-After" to result.retryAfterSeconds.toString(),
                        "X-Content-Type-Options" to "nosniff",
                        "Cache-Control" to "no-store",
                    ),
                )
            }
        }

        // Media & thumbnail routes allow either Authorization Bearer OR ?token= query param
        val allowQueryToken = method == "GET" &&
            (path.startsWith("/api/media/") || path.startsWith("/api/thumbnails/"))
        val token = extractToken(request, allowQueryToken = allowQueryToken)
        if (!authManager.isValidToken(token)) {
            return errorJson(401, "Unauthorized", "Unauthorized")
        }

        return when {
            method == "POST" && path == "/api/disconnect" -> {
                if (token != null) {
                    authManager.revokeToken(token)
                }
                jsonResponse(200, "OK", OkDto(ok = true))
            }

            method == "GET" && path == "/api/tags" -> handleGetTags()
            method == "POST" && path == "/api/tags" -> handleCreateTag(request)
            method == "PATCH" && path.startsWith("/api/tags/") -> {
                val tagId = extractSingleSegment(path, "/api/tags/")
                    ?: return errorJson(400, "Bad Request", "Invalid tag id")
                handlePatchTag(tagId, request)
            }

            method == "DELETE" && path.startsWith("/api/tags/") -> {
                val tagId = extractSingleSegment(path, "/api/tags/")
                    ?: return errorJson(400, "Bad Request", "Invalid tag id")
                handleDeleteTag(tagId)
            }

            method == "PATCH" && path == "/api/settings" -> handlePatchSettings(request)

            method == "GET" && path == "/api/entries" -> handleGetEntries(request)
            method == "GET" && path == "/api/entries/by-date" -> handleGetEntriesByDate(request)
            method == "GET" && path == "/api/calendar" -> handleGetCalendarMonth(request)
            method == "POST" && path == "/api/entries" -> handleCreateEntry(request)

            method == "POST" && path.startsWith("/api/entries/") && path.endsWith("/restore") -> {
                val entryId = extractSingleSegment(
                    path = path.removeSuffix("/restore"),
                    prefix = "/api/entries/",
                ) ?: return errorJson(400, "Bad Request", "Invalid entry id")
                handleRestoreEntry(entryId)
            }

            method == "PATCH" && path.startsWith("/api/entries/") -> {
                val entryId = extractSingleSegment(path, "/api/entries/")
                    ?: return errorJson(400, "Bad Request", "Invalid entry id")
                handlePatchEntry(entryId, request)
            }

            method == "DELETE" && path.startsWith("/api/entries/") -> {
                val entryId = extractSingleSegment(path, "/api/entries/")
                    ?: return errorJson(400, "Bad Request", "Invalid entry id")
                handleDeleteEntry(entryId)
            }

            method == "POST" && path == "/api/media" -> handleUploadMedia(request)

            method == "GET" && path.startsWith("/api/media/") -> {
                val attachmentId = extractSingleSegment(path, "/api/media/")
                    ?: return errorJson(400, "Bad Request", "Invalid attachment id")
                handleGetMedia(attachmentId)
            }

            method == "GET" && path.startsWith("/api/thumbnails/") -> {
                val bookmarkId = extractSingleSegment(path, "/api/thumbnails/")
                    ?: return errorJson(400, "Bad Request", "Invalid bookmark id")
                handleGetThumbnail(bookmarkId)
            }

            else -> errorJson(404, "Not Found", "Endpoint not found")
        }
    }

    private suspend fun handleGetTags(): CompanionHttpResponse {
        val overview = entryRepository.observeDrawerOverview().first()
        val rawSummaries = entryRepository.observeDrawerTagSummaries().first()
        val recentTags = tagRepository.observeRecentTags(RECENT_TAGS_LIMIT).first()
        val settings = settingsRepository.getSettings()
        val sortOrder = settings.tagSortOrder

        val allTags = (rawSummaries.map { it.tag } + recentTags).distinctBy { it.id }
        val displayLabels = leafDisambiguator.computeDisplayLabels(allTags)

        val sortedSummaries = sortTagSummaries(rawSummaries, sortOrder)

        val response = TagsResponseDto(
            tagSortOrder = sortOrder.name,
            weekStart = settings.weekStart.name,
            overview = overview.toDto(),
            tags = sortedSummaries.map { it.toDto(displayLabels[it.tag.id]) },
            recentTags = recentTags.map { it.toDto(displayLabels[it.id]) },
        )
        return jsonResponse(200, "OK", response)
    }

    private suspend fun handleCreateTag(request: CompanionHttpRequest): CompanionHttpResponse {
        val req = decodeJson<CreateTagRequestDto>(request.body)
        val trimmedPath = req.fullPath.trim()
        if (trimmedPath.isEmpty()) {
            return errorJson(400, "Bad Request", "Tag fullPath must not be blank")
        }
        val tag = tagRepository.createOrGetTagByPath(trimmedPath)
        return jsonResponse(201, "Created", TagResponseDto(tag = tag.toDto()))
    }

    private suspend fun handlePatchTag(
        tagId: String,
        request: CompanionHttpRequest,
    ): CompanionHttpResponse {
        val req = decodeJson<PatchTagRequestDto>(request.body)
        val token = req.colorToken.trim()
        if (token.isEmpty()) {
            return errorJson(400, "Bad Request", "colorToken must not be blank")
        }
        val existing = tagRepository.getAllTags().firstOrNull { it.id == tagId }
            ?: return errorJson(404, "Not Found", "Tag not found")
        tagRepository.updateTagColor(existing.id, token)
        val updated = tagRepository.getAllTags().firstOrNull { it.id == tagId }
            ?: existing.copy(colorToken = token)
        return jsonResponse(200, "OK", TagResponseDto(tag = updated.toDto()))
    }

    private suspend fun handleDeleteTag(tagId: String): CompanionHttpResponse {
        tagRepository.deleteTag(tagId)
        return jsonResponse(200, "OK", OkDto(ok = true))
    }

    private suspend fun handlePatchSettings(request: CompanionHttpRequest): CompanionHttpResponse {
        val req = decodeJson<PatchSettingsRequestDto>(request.body)
        val sortOrder = parseTagSortOrder(req.tagSortOrder)
            ?: return errorJson(400, "Bad Request", "Unsupported tagSortOrder: ${req.tagSortOrder}")
        settingsRepository.setTagSortOrder(sortOrder)
        return jsonResponse(200, "OK", OkDto(ok = true))
    }

    private suspend fun handleGetEntries(request: CompanionHttpRequest): CompanionHttpResponse {
        val qp = request.queryParams
        val mode = qp["mode"]?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { "all" } ?: "all"
        val tagId = qp["tagId"]?.trim()?.takeIf { it.isNotEmpty() }
        val rawTagPath = qp["tagPath"]?.trim()?.takeIf { it.isNotEmpty() }
        val untaggedOnly = parseBooleanFlag(qp["untaggedOnly"])
        val hideTodos = parseBooleanFlag(qp["hideTodos"])
        val todoMode = qp["todoMode"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            parseTodoFilterMode(raw)
                ?: return errorJson(400, "Bad Request", "Unsupported todoMode: $raw")
        }
        val priority = qp["priority"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            parseTaskPriority(raw)
                ?: return errorJson(400, "Bad Request", "Unsupported priority: $raw")
        }
        val sortOrder = qp["sort"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            parseTodoSortOrder(raw)
                ?: return errorJson(400, "Bad Request", "Unsupported sort: $raw")
        } ?: TodoSortOrder.NEWEST
        val searchQuery = qp["q"]?.trim()?.takeIf { it.isNotEmpty() }
        val limit = qp["limit"]?.toIntOrNull()?.coerceIn(1, MAX_PAGE_LIMIT) ?: DEFAULT_PAGE_LIMIT
        val offset = qp["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0

        val resolvedTagPath = rawTagPath ?: tagId?.let { id ->
            tagRepository.getAllTags().firstOrNull { it.id == id }?.fullPath
        }

        val scopedTodoPath = if (mode == "tag" || mode == "todos") resolvedTagPath else null
        val todoCounts = entryRepository.observeTodoCounts(scopedTodoPath).first()

        if (searchQuery != null) {
            val includeArchived = mode == "archived"
            val result = searchRepository.search(
                query = searchQuery,
                includeHiddenAutoTags = true,
                includeArchived = includeArchived,
            )
            val orderedIds = (result.tierARecent + result.tierBOlder)
                .map { it.entryId }
                .distinct()

            val hydrated = orderedIds.mapNotNull { id ->
                entryRepository.getEntry(id)
            }.filter { item ->
                !item.entry.isDeleted && matchesModeFilter(
                    item = item,
                    mode = mode,
                    resolvedTagPath = resolvedTagPath,
                    untaggedOnly = untaggedOnly,
                    hideTodos = hideTodos,
                    todoMode = todoMode,
                    priority = priority,
                )
            }

            val window = hydrated.drop(offset).take(limit + 1)
            val hasMore = window.size > limit
            val pageItems = if (hasMore) window.take(limit) else window
            return jsonResponse(
                200,
                "OK",
                EntriesResponseDto(
                    entries = pageItems.map { it.toCompanionDto() },
                    hasMore = hasMore,
                    todoCounts = TodoCountsDto(
                        openCount = todoCounts.openCount,
                        completedCount = todoCounts.completedCount,
                    ),
                ),
            )
        }

        val filter: ChatFeedFilter = when (mode) {
            "todos" -> ChatFeedFilter.Todos(
                mode = todoMode ?: TodoFilterMode.OPEN,
                priorityFilter = priority,
                sortOrder = sortOrder,
                tagId = tagId,
                tagFullPath = resolvedTagPath,
                tagDisplayLabel = resolvedTagPath?.substringAfterLast('/'),
            )

            "tag" -> {
                if (resolvedTagPath != null) {
                    ChatFeedFilter.TagSubtree(
                        tagId = tagId ?: resolvedTagPath,
                        fullPath = resolvedTagPath,
                        displayLabel = resolvedTagPath.substringAfterLast('/'),
                        todoFilterMode = todoMode,
                        priorityFilter = priority,
                        todoSortOrder = sortOrder,
                    )
                } else {
                    ChatFeedFilter.All()
                }
            }

            "archived" -> ChatFeedFilter.Archived

            else -> ChatFeedFilter.All(
                untaggedOnly = untaggedOnly,
                hideTodos = hideTodos,
            )
        }

        val page = entryRepository.getEntriesPage(
            filter = filter,
            includeHiddenPlaceholders = false,
            limit = limit + 1,
            offset = offset,
        )
        val hasMore = page.size > limit
        val pageEntries = if (hasMore) page.take(limit) else page

        return jsonResponse(
            200,
            "OK",
            EntriesResponseDto(
                entries = pageEntries.map { it.toCompanionDto() },
                hasMore = hasMore,
                todoCounts = TodoCountsDto(
                    openCount = todoCounts.openCount,
                    completedCount = todoCounts.completedCount,
                ),
            ),
        )
    }

    /** Every unarchived entry from `from` to `to`, oldest first, for the Weekly and Calendar views. */
    private suspend fun handleGetEntriesByDate(request: CompanionHttpRequest): CompanionHttpResponse {
        val from = parseOrNull(request.queryParams["from"], LocalDate::parse)
        val to = parseOrNull(request.queryParams["to"], LocalDate::parse)
        if (from == null || to == null) {
            return errorJson(400, "Bad Request", "from and to must be YYYY-MM-DD dates")
        }
        val dayCount = ChronoUnit.DAYS.between(from, to) + 1
        if (dayCount !in 1..MAX_DATE_RANGE_DAYS) {
            return errorJson(400, "Bad Request", "Date range must be 1 to $MAX_DATE_RANGE_DAYS days")
        }
        val tagPath = request.queryParams["tagPath"]?.trim()?.takeIf { it.isNotEmpty() }
        val entries = (0 until dayCount).flatMap { offset ->
            entryRepository.observeEntriesForDate(from.plusDays(offset).toString(), tagPath).first()
        }
        return jsonResponse(
            200,
            "OK",
            EntriesByDateResponseDto(entries = entries.map { it.toCompanionDto() }),
        )
    }

    private suspend fun handleGetCalendarMonth(request: CompanionHttpRequest): CompanionHttpResponse {
        val month = parseOrNull(request.queryParams["month"], YearMonth::parse)
            ?: return errorJson(400, "Bad Request", "month must be YYYY-MM")
        val tagPath = request.queryParams["tagPath"]?.trim()?.takeIf { it.isNotEmpty() }
        val days = entryRepository.observeCalendarDayCounts(month.toString(), tagPath).first()
        return jsonResponse(
            200,
            "OK",
            CalendarMonthResponseDto(
                days = days.map {
                    CalendarDayDto(
                        localDate = it.localDate,
                        entryCount = it.entryCount,
                        openTodoCount = it.openTodoCount,
                        completedTodoCount = it.completedTodoCount,
                    )
                },
            ),
        )
    }

    private suspend fun handleCreateEntry(request: CompanionHttpRequest): CompanionHttpResponse {
        val req = decodeJson<CreateEntryRequestDto>(request.body)
        if (req.bodyRaw.isBlank() && req.stagedAttachments.isEmpty()) {
            return errorJson(400, "Bad Request", "Entry body or attachment is required")
        }

        val taskPriority = parseTaskPriority(req.taskPriority)
            ?: return errorJson(400, "Bad Request", "Unsupported taskPriority: ${req.taskPriority}")
        val taskStatus = if (req.isTask || taskPriority != TaskPriority.NONE) {
            TaskStatus.TODO
        } else {
            TaskStatus.NONE
        }

        val pendingAttachments = req.stagedAttachments.map { staged ->
            // Validate path stays within mediaStorage
            mediaStorage.resolveFilePath(staged.localFilename)
            PendingAttachment(
                localFilename = staged.localFilename,
                mimeType = staged.mimeType,
                byteSize = staged.byteSize,
                width = staged.width,
                height = staged.height,
                sha256 = staged.sha256,
            )
        }

        val created = entryRepository.createEntry(
            bodyRaw = req.bodyRaw,
            userTagIds = req.tagIds,
            replyToId = req.replyToId?.takeIf { it.isNotBlank() },
            pendingAttachments = pendingAttachments,
            nowMs = req.createdAtMs ?: System.currentTimeMillis(),
            zoneId = req.zoneId?.takeIf { it.isNotBlank() },
            taskStatus = taskStatus,
            taskPriority = taskPriority,
        )

        val finalEntry = if (req.isHighlighted) {
            entryRepository.setHighlighted(created.entry.id, true)
            entryRepository.getEntry(created.entry.id) ?: created
        } else {
            created
        }

        enqueuePostWriteJobs(finalEntry)

        return jsonResponse(201, "Created", EntryResponseDto(entry = finalEntry.toCompanionDto()))
    }

    private suspend fun handlePatchEntry(
        entryId: String,
        request: CompanionHttpRequest,
    ): CompanionHttpResponse {
        val req = decodeJson<PatchEntryRequestDto>(request.body)
        entryRepository.getEntry(entryId)
            ?: return errorJson(404, "Not Found", "Entry not found")

        if (req.bodyRaw != null) {
            val edited = entryRepository.editEntry(entryId = entryId, newBodyRaw = req.bodyRaw)
            enqueuePostWriteJobs(edited)
        }
        if (req.taskStatus != null) {
            val parsedStatus = parseTaskStatus(req.taskStatus)
                ?: return errorJson(400, "Bad Request", "Unsupported taskStatus: ${req.taskStatus}")
            entryRepository.setTaskStatus(entryId, parsedStatus)
        }
        if (req.taskPriority != null) {
            val parsedPriority = parseTaskPriority(req.taskPriority)
                ?: return errorJson(400, "Bad Request", "Unsupported taskPriority: ${req.taskPriority}")
            entryRepository.setTaskPriority(entryId, parsedPriority)
        }
        if (req.isHighlighted != null) {
            entryRepository.setHighlighted(entryId, req.isHighlighted)
        }
        if (req.archived != null) {
            entryRepository.setArchived(entryId, req.archived)
        }
        if (!req.toggleReaction.isNullOrBlank()) {
            entryRepository.toggleReaction(entryId, req.toggleReaction)
        }
        if (!req.addTagId.isNullOrBlank()) {
            tagRepository.setUserTag(entryId, req.addTagId, attached = true)
        }
        if (!req.removeTagId.isNullOrBlank()) {
            tagRepository.setUserTag(entryId, req.removeTagId, attached = false)
        }
        if (!req.bookmarkId.isNullOrBlank() && req.bookmarkCollapsed != null) {
            bookmarkRepository.setCollapsed(req.bookmarkId, req.bookmarkCollapsed)
        }

        val updated = entryRepository.getEntry(entryId)
            ?: return errorJson(404, "Not Found", "Entry not found")
        return jsonResponse(200, "OK", EntryResponseDto(entry = updated.toCompanionDto()))
    }

    private suspend fun handleDeleteEntry(entryId: String): CompanionHttpResponse {
        entryRepository.getEntry(entryId)
            ?: return errorJson(404, "Not Found", "Entry not found")
        entryRepository.softDeleteEntry(entryId)
        return jsonResponse(200, "OK", OkDto(ok = true))
    }

    private suspend fun handleRestoreEntry(entryId: String): CompanionHttpResponse {
        entryRepository.undoSoftDelete(entryId)
        val restored = entryRepository.getEntry(entryId)
            ?: return errorJson(404, "Not Found", "Entry not found")
        return jsonResponse(200, "OK", EntryResponseDto(entry = restored.toCompanionDto()))
    }

    private suspend fun handleUploadMedia(request: CompanionHttpRequest): CompanionHttpResponse {
        val rawContentType = request.header("content-type")
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?: ""

        if (rawContentType !in ALLOWED_UPLOAD_MIME_TYPES) {
            return errorJson(
                status = 415,
                statusText = "Unsupported Media Type",
                message = "Only image/jpeg, image/png, and image/webp uploads are supported",
            )
        }

        if (request.body.isEmpty()) {
            return errorJson(400, "Bad Request", "Empty image payload")
        }
        if (request.body.size.toLong() > MAX_MEDIA_UPLOAD_BYTES) {
            return errorJson(413, "Payload Too Large", "Image exceeds 10 MiB upload limit")
        }

        val compressed = mediaCompressor.compressAndStore(request.body).getOrElse { err ->
            return errorJson(422, "Unprocessable Entity", err.message ?: "Unable to process image")
        }

        return jsonResponse(
            status = 201,
            statusText = "Created",
            payload = MediaUploadResponseDto(
                attachment = StagedAttachmentDto(
                    localFilename = compressed.localFilename,
                    mimeType = compressed.mimeType,
                    byteSize = compressed.byteSize,
                    width = compressed.width,
                    height = compressed.height,
                    sha256 = compressed.sha256,
                ),
            ),
        )
    }

    private suspend fun handleGetMedia(attachmentId: String): CompanionHttpResponse {
        val attachment = entryRepository.getAttachmentById(attachmentId)
            ?: return errorJson(404, "Not Found", "Attachment not found")
        val bytes = runCatching { mediaStorage.readBytes(attachment.localFilename) }.getOrNull()
            ?: return errorJson(404, "Not Found", "Attachment file not found")

        return CompanionHttpResponse(
            status = 200,
            statusText = "OK",
            contentType = attachment.mimeType,
            body = bytes,
            extraHeaders = mapOf(
                "Cache-Control" to "private, max-age=86400",
                "X-Content-Type-Options" to "nosniff",
            ),
        )
    }

    private suspend fun handleGetThumbnail(bookmarkId: String): CompanionHttpResponse {
        val bookmark = bookmarkRepository.getBookmarkById(bookmarkId)
            ?: return errorJson(404, "Not Found", "Bookmark not found")
        val file = resolveSafeThumbnailFile(bookmark.cachedThumbnailPath)
            ?: return errorJson(404, "Not Found", "Thumbnail not found")
        val bytes = runCatching { file.readBytes() }.getOrNull()
            ?: return errorJson(404, "Not Found", "Thumbnail not readable")

        return CompanionHttpResponse(
            status = 200,
            statusText = "OK",
            contentType = inferImageMimeType(file.name),
            body = bytes,
            extraHeaders = mapOf(
                "Cache-Control" to "private, max-age=86400",
                "X-Content-Type-Options" to "nosniff",
            ),
        )
    }

    private suspend fun enqueuePostWriteJobs(entry: EntryWithDetails) {
        autoTagScheduler.enqueueAutoTag(entry.entry.id)
        if (entry.bookmarks.isNotEmpty()) {
            val settings = settingsRepository.getSettings()
            if (!settings.offlineOnlyLinks) {
                bookmarkTitleScheduler.enqueueTitleFetch(entry.entry.id)
            }
        }
    }

    private fun resolveSafeThumbnailFile(cachedPath: String?): File? {
        val trimmed = cachedPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val canonicalRoot = thumbnailCacheDir.canonicalFile
            val candidate = File(trimmed).canonicalFile
            val requiredPrefix = canonicalRoot.path + File.separator
            if (candidate.path.startsWith(requiredPrefix) && candidate.exists() && candidate.isFile) {
                candidate
            } else {
                null
            }
        }.getOrNull()
    }

    private fun matchesModeFilter(
        item: EntryWithDetails,
        mode: String,
        resolvedTagPath: String?,
        untaggedOnly: Boolean,
        hideTodos: Boolean,
        todoMode: TodoFilterMode?,
        priority: TaskPriority?,
    ): Boolean {
        val entry = item.entry
        if (mode == "archived") {
            return entry.isArchived
        }
        if (entry.isArchived) {
            return false
        }

        return when (mode) {
            "todos" -> {
                val effectiveMode = todoMode ?: TodoFilterMode.OPEN
                matchesTodoFilter(entry.taskStatus, entry.taskPriority, effectiveMode, priority) &&
                    (resolvedTagPath == null || entryMatchesTagSubtree(item, resolvedTagPath))
            }

            "tag" -> {
                val matchesTag = resolvedTagPath == null || entryMatchesTagSubtree(item, resolvedTagPath)
                if (!matchesTag) {
                    false
                } else if (todoMode != null) {
                    matchesTodoFilter(entry.taskStatus, entry.taskPriority, todoMode, priority)
                } else {
                    true
                }
            }

            else -> {
                val matchesUntagged = !untaggedOnly || item.visibleTags.isEmpty()
                val matchesHideTodos = !hideTodos || !entry.isTask
                matchesUntagged && matchesHideTodos
            }
        }
    }

    private fun matchesTodoFilter(
        status: TaskStatus,
        entryPriority: TaskPriority,
        mode: TodoFilterMode,
        priorityFilter: TaskPriority?,
    ): Boolean {
        val statusMatch = when (mode) {
            TodoFilterMode.OPEN -> status == TaskStatus.TODO
            TodoFilterMode.DONE -> status == TaskStatus.DONE
            TodoFilterMode.ALL -> status == TaskStatus.TODO || status == TaskStatus.DONE
        }
        if (!statusMatch) return false
        return priorityFilter == null || entryPriority == priorityFilter
    }

    private fun entryMatchesTagSubtree(item: EntryWithDetails, tagPath: String): Boolean {
        val prefix = "$tagPath/"
        return item.visibleTags.any { et ->
            et.tag.fullPath.equals(tagPath, ignoreCase = true) ||
                et.tag.fullPath.startsWith(prefix, ignoreCase = true)
        }
    }

    private fun sortTagSummaries(
        summaries: List<DrawerTagSummary>,
        sortOrder: TagSortOrder,
    ): List<DrawerTagSummary> {
        val comparator = when (sortOrder) {
            TagSortOrder.RECENT -> compareByDescending<DrawerTagSummary> {
                it.latestCreatedAtMs ?: Long.MIN_VALUE
            }.thenBy { it.tag.leafName.lowercase(Locale.ROOT) }
                .thenBy { it.tag.fullPath.lowercase(Locale.ROOT) }

            TagSortOrder.NAME_ASC -> compareBy<DrawerTagSummary> {
                it.tag.leafName.lowercase(Locale.ROOT)
            }.thenBy { it.tag.fullPath.lowercase(Locale.ROOT) }

            TagSortOrder.MOST_USED -> compareByDescending<DrawerTagSummary> {
                it.entryCount
            }.thenBy { it.tag.leafName.lowercase(Locale.ROOT) }

            TagSortOrder.COLOR -> compareBy<DrawerTagSummary> {
                TagColorPreset.fromToken(it.tag.colorToken)?.ordinal ?: Int.MAX_VALUE
            }.thenBy { it.tag.rootCategory.ordinal }
                .thenBy { it.tag.leafName.lowercase(Locale.ROOT) }
        }
        return summaries.sortedWith(comparator)
    }

    private fun EntryWithDetails.toCompanionDto(): CompanionEntryDto = CompanionEntryDto(
        id = entry.id,
        createdAtMs = entry.createdAtMs,
        updatedAtMs = entry.updatedAtMs,
        zoneId = entry.zoneId,
        localDate = entry.localDate,
        bodyRaw = entry.bodyRaw,
        bodyPlain = entry.bodyPlain,
        taskStatus = entry.taskStatus.name,
        taskPriority = entry.taskPriority.name,
        isHighlighted = entry.isHighlighted,
        archivedAtMs = entry.archivedAtMs,
        deletedAtMs = entry.deletedAtMs,
        reactions = entry.reactions,
        dailyOrdinal = dailyOrdinal,
        replyToId = entry.replyToId,
        replyPreview = replyPreview?.toDto(),
        tags = tags.map { et ->
            CompanionEntryTagDto(
                id = et.tag.id,
                fullPath = et.tag.fullPath,
                leafName = et.tag.leafName,
                rootCategory = et.tag.rootCategory.name,
                colorToken = et.tag.colorToken,
                state = et.state.name,
            )
        },
        bookmarks = bookmarks.map { it.toDto() },
        attachments = attachments.map { att ->
            CompanionAttachmentDto(
                id = att.id,
                mimeType = att.mimeType,
                width = att.width,
                height = att.height,
                byteSize = att.byteSize,
            )
        },
    )

    private fun Bookmark.toDto(): CompanionBookmarkDto = CompanionBookmarkDto(
        id = id,
        urlRaw = urlRaw,
        domain = domain,
        title = title,
        description = description,
        siteName = siteName,
        twitterCard = twitterCard,
        hasThumbnail = resolveSafeThumbnailFile(cachedThumbnailPath) != null,
        isCollapsed = isCollapsed,
    )

    private fun ReplyPreview.toDto(): CompanionReplyPreviewDto = CompanionReplyPreviewDto(
        entryId = entryId,
        snippet = snippet,
        createdAtMs = createdAtMs,
        zoneId = zoneId,
        isDeleted = isDeleted,
    )

    private fun DrawerOverviewSummary.toDto(): DrawerOverviewDto = DrawerOverviewDto(
        totalEntryCount = totalEntryCount,
        allCount = totalEntryCount,
        openTodoCount = openTodoCount,
        completedTodoCount = completedTodoCount,
        archivedCount = archivedCount,
        latestEntryPreview = latestEntryPreview,
        latestOpenTodoPreview = latestOpenTodoPreview,
    )

    private fun Tag.toDto(displayLabel: String? = null): CompanionTagDto = CompanionTagDto(
        id = id,
        parentId = parentId,
        fullPath = fullPath,
        leafName = leafName,
        rootCategory = rootCategory.name,
        colorToken = colorToken,
        aliases = aliases,
        displayLabel = displayLabel,
    )

    private fun DrawerTagSummary.toDto(displayLabel: String? = null): CompanionTagSummaryDto =
        CompanionTagSummaryDto(
            id = tag.id,
            fullPath = tag.fullPath,
            leafName = tag.leafName,
            parentId = tag.parentId,
            rootCategory = tag.rootCategory.name,
            colorToken = tag.colorToken,
            entryCount = entryCount,
            openTodoCount = openTodoCount,
            lastUsedMs = latestCreatedAtMs,
            latestCreatedAtMs = latestCreatedAtMs,
            latestPreview = latestPreview,
            aliases = tag.aliases,
            displayLabel = displayLabel,
        )

    private inline fun <reified T> decodeJson(body: ByteArray): T {
        val text = body.toString(StandardCharsets.UTF_8)
        return CompanionJson.decodeFromString(text)
    }

    private inline fun <reified T> jsonResponse(
        status: Int,
        statusText: String,
        payload: T,
    ): CompanionHttpResponse {
        val encoded = CompanionJson.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
        return CompanionHttpResponse(
            status = status,
            statusText = statusText,
            contentType = MIME_JSON,
            body = encoded,
            extraHeaders = mapOf(
                "X-Content-Type-Options" to "nosniff",
                "Cache-Control" to "no-store",
            ),
        )
    }

    private fun errorJson(
        status: Int,
        statusText: String,
        message: String,
    ): CompanionHttpResponse = jsonResponse(
        status = status,
        statusText = statusText,
        payload = ErrorDto(error = message),
    )

    private fun extractToken(
        request: CompanionHttpRequest,
        allowQueryToken: Boolean,
    ): String? {
        val authHeader = request.header("authorization")?.trim()
        if (authHeader != null && authHeader.startsWith("Bearer ", ignoreCase = true)) {
            return authHeader.substring(7).trim().takeIf { it.isNotEmpty() }
        }
        if (allowQueryToken) {
            return request.queryParams["token"]?.trim()?.takeIf { it.isNotEmpty() }
        }
        return null
    }

    private fun extractSingleSegment(path: String, prefix: String): String? {
        if (!path.startsWith(prefix)) return null
        val remainder = path.removePrefix(prefix)
        if (remainder.isEmpty() || remainder.contains('/')) return null
        return remainder.trim().takeIf { it.isNotEmpty() }
    }

    private fun hasUnsafeRawPath(rawPathOnly: String): Boolean {
        val lower = rawPathOnly.lowercase(Locale.ROOT)
        if (lower.contains('\u0000') || lower.contains('\\')) return true
        if (lower.contains("..")) return true
        if (lower.contains("%2e") || lower.contains("%5c") || lower.contains("%00")) return true
        return false
    }

    private fun sanitizeStaticPath(decodedPath: String): String? {
        if (decodedPath.contains('\u0000') || decodedPath.contains('\\')) return null
        if (decodedPath == "/" || decodedPath.isEmpty()) return "index.html"
        if (!decodedPath.startsWith("/")) return null
        val relative = decodedPath.removePrefix("/")
        if (relative.isEmpty() || relative.startsWith("/")) return null

        val segments = relative.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        if (segments.first().equals("test", ignoreCase = true)) return null
        if (segments.any { it.equals("test", ignoreCase = true) }) return null
        return relative
    }

    private fun <T> parseOrNull(raw: String?, parse: (CharSequence) -> T): T? = try {
        raw?.trim()?.let(parse)
    } catch (_: DateTimeException) {
        null
    }

    private fun parseBooleanFlag(raw: String?): Boolean {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        return normalized == "true" || normalized == "1" || normalized == "yes"
    }

    private fun parseTodoFilterMode(raw: String): TodoFilterMode? = when (raw.uppercase(Locale.ROOT)) {
        "OPEN" -> TodoFilterMode.OPEN
        "DONE", "COMPLETED" -> TodoFilterMode.DONE
        "ALL" -> TodoFilterMode.ALL
        else -> null
    }

    private fun parseTaskStatus(raw: String): TaskStatus? = when (raw.uppercase(Locale.ROOT)) {
        "NONE" -> TaskStatus.NONE
        "TODO" -> TaskStatus.TODO
        "DONE" -> TaskStatus.DONE
        else -> null
    }

    private fun parseTaskPriority(raw: String): TaskPriority? = when (raw.uppercase(Locale.ROOT)) {
        "NONE" -> TaskPriority.NONE
        "LOW" -> TaskPriority.LOW
        "MEDIUM" -> TaskPriority.MEDIUM
        "HIGH" -> TaskPriority.HIGH
        else -> null
    }

    private fun parseTodoSortOrder(raw: String): TodoSortOrder? = when (raw.uppercase(Locale.ROOT)) {
        "NEWEST" -> TodoSortOrder.NEWEST
        "PRIORITY" -> TodoSortOrder.PRIORITY
        else -> null
    }

    private fun parseTagSortOrder(raw: String): TagSortOrder? = when (raw.uppercase(Locale.ROOT)) {
        "RECENT" -> TagSortOrder.RECENT
        "NAME_ASC" -> TagSortOrder.NAME_ASC
        "MOST_USED" -> TagSortOrder.MOST_USED
        "COLOR" -> TagSortOrder.COLOR
        else -> null
    }

    private fun inferImageMimeType(filename: String): String {
        val lower = filename.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".gif") -> "image/gif"
            else -> "application/octet-stream"
        }
    }

    companion object {
        const val QUALIFIER_THUMBNAIL_CACHE_DIR: String = "companion_thumbnail_cache_dir"
        const val QUALIFIER_APP_VERSION: String = "companion_app_version"
        const val DEFAULT_APP_VERSION: String = "0.1.0"
        const val MAX_MEDIA_UPLOAD_BYTES: Long = 10L * 1024L * 1024L
        const val MAX_JSON_BODY_BYTES: Long = 1L * 1024L * 1024L
        private const val DEFAULT_PAGE_LIMIT: Int = 50
        private const val MAX_PAGE_LIMIT: Int = 200
        private const val MAX_DATE_RANGE_DAYS: Int = 31
        private const val RECENT_TAGS_LIMIT: Int = 6
        private const val MIME_JSON: String = "application/json; charset=utf-8"

        private val ALLOWED_UPLOAD_MIME_TYPES: Set<String> = setOf(
            "image/jpeg",
            "image/png",
            "image/webp",
        )
    }
}
