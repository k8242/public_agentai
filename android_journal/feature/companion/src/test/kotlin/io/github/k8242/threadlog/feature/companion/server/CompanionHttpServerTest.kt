// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import androidx.paging.PagingData
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.AppColorScheme
import io.github.k8242.threadlog.core.model.Attachment
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.Bookmark
import io.github.k8242.threadlog.core.model.CalendarDayCount
import io.github.k8242.threadlog.core.model.ChatFeedFilter
import io.github.k8242.threadlog.core.model.CompactEntrySummary
import io.github.k8242.threadlog.core.model.DrawerOverviewSummary
import io.github.k8242.threadlog.core.model.DrawerTagSummary
import io.github.k8242.threadlog.core.model.Entry
import io.github.k8242.threadlog.core.model.EntryTag
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.HybridSearchResult
import io.github.k8242.threadlog.core.model.SearchHit
import io.github.k8242.threadlog.core.model.Tag
import io.github.k8242.threadlog.core.model.TagRootCategory
import io.github.k8242.threadlog.core.model.TagSortOrder
import io.github.k8242.threadlog.core.model.TagState
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.TaskStatus
import io.github.k8242.threadlog.core.model.ThemeMode
import io.github.k8242.threadlog.core.model.TodoCounts
import io.github.k8242.threadlog.core.model.TodoFilterMode
import io.github.k8242.threadlog.core.model.TodoSortOrder
import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.WeekStart
import io.github.k8242.threadlog.core.model.contract.AutoTagScheduler
import io.github.k8242.threadlog.core.model.contract.BookmarkRepository
import io.github.k8242.threadlog.core.model.contract.BookmarkTitleScheduler
import io.github.k8242.threadlog.core.model.contract.EntryRepository
import io.github.k8242.threadlog.core.model.contract.MediaCompressor
import io.github.k8242.threadlog.core.model.contract.MediaStorage
import io.github.k8242.threadlog.core.model.contract.PendingAttachment
import io.github.k8242.threadlog.core.model.contract.SearchRepository
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import io.github.k8242.threadlog.core.model.contract.TagRepository
import io.github.k8242.threadlog.core.parser.DefaultLeafDisambiguator
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CompanionHttpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var store: InMemoryJournalStore
    private lateinit var authManager: CompanionAuthManager
    private lateinit var thumbnailCacheDir: File
    private lateinit var mediaStorage: InMemoryMediaStorage
    private lateinit var mediaCompressor: FakeMediaCompressor
    private lateinit var autoTagScheduler: RecordingAutoTagScheduler
    private lateinit var bookmarkTitleScheduler: RecordingBookmarkTitleScheduler
    private lateinit var server: CompanionHttpServer
    private lateinit var client: OkHttpClient
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        thumbnailCacheDir = tempFolder.newFolder("link_previews")
        store = InMemoryJournalStore()
        authManager = CompanionAuthManager()
        mediaStorage = InMemoryMediaStorage()
        mediaCompressor = FakeMediaCompressor(mediaStorage)
        autoTagScheduler = RecordingAutoTagScheduler()
        bookmarkTitleScheduler = RecordingBookmarkTitleScheduler()

        val assets = mapOf(
            "index.html" to ("<!doctype html><html><body>ThreadLog Companion</body></html>".toByteArray() to "text/html; charset=utf-8"),
            "styles.css" to ("body { margin: 0; }".toByteArray() to "text/css; charset=utf-8"),
            "js/app.js" to ("console.log('ok');".toByteArray() to "application/javascript; charset=utf-8"),
            "test/companion_web.test.mjs" to ("should never be served".toByteArray() to "application/javascript; charset=utf-8"),
        )
        val assetProvider = CompanionAssetProvider { relPath -> assets[relPath] }

        val apiHandler = CompanionApiHandler(
            entryRepository = store,
            tagRepository = store,
            bookmarkRepository = store,
            searchRepository = store,
            settingsRepository = store,
            mediaStorage = mediaStorage,
            mediaCompressor = mediaCompressor,
            bookmarkTitleScheduler = bookmarkTitleScheduler,
            autoTagScheduler = autoTagScheduler,
            leafDisambiguator = DefaultLeafDisambiguator(),
            authManager = authManager,
            assetProvider = assetProvider,
            thumbnailCacheDir = thumbnailCacheDir,
            appVersion = "0.1.0-test",
        )

        server = CompanionHttpServer(
            apiHandler = apiHandler,
            authManager = authManager,
            entryRepository = store,
            ioDispatcher = Dispatchers.IO,
            keepaliveIntervalMs = 60_000L,
        )
        val port = server.start(requestedPort = 0, fallbackToEphemeral = true)
        baseUrl = "http://127.0.0.1:$port"

        client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.stop()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun staticServingWorksAndBlocksPathTraversalAndTestFolder() {
        client.newCall(Request.Builder().url("$baseUrl/").build()).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
            assertThat(res.header("Content-Type")).contains("text/html")
            assertThat(res.header("X-Content-Type-Options")).isEqualTo("nosniff")
            assertThat(res.body?.string()).contains("ThreadLog Companion")
        }

        client.newCall(Request.Builder().url("$baseUrl/js/app.js").build()).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
            assertThat(res.header("Content-Type")).contains("javascript")
            assertThat(res.body?.string()).contains("console.log('ok')")
        }

        // Send raw path-traversal HTTP request directly via Socket so OkHttp doesn't normalize ".."
        val traversalStatus = sendRawGetStatus("/../secret")
        assertThat(traversalStatus).isEqualTo(403)

        val encodedTraversalStatus = sendRawGetStatus("/%2e%2e/secret")
        assertThat(encodedTraversalStatus).isEqualTo(403)

        client.newCall(Request.Builder().url("$baseUrl/test/companion_web.test.mjs").build()).execute().use { res ->
            assertThat(res.code).isEqualTo(403)
        }
    }

    @Test
    fun infoIsPublicAndProtectedEndpointsRequireValidPairingToken() {
        client.newCall(Request.Builder().url("$baseUrl/api/info").build()).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
            val info = CompanionJson.decodeFromString<ServerInfoDto>(res.body!!.string())
            assertThat(info.appName).isEqualTo("ThreadLog")
            assertThat(info.version).isEqualTo("0.1.0-test")
            assertThat(info.requiresPin).isTrue()
        }

        client.newCall(Request.Builder().url("$baseUrl/api/tags").build()).execute().use { res ->
            assertThat(res.code).isEqualTo(401)
        }

        // Wrong PIN -> 401
        val wrongPin = if (authManager.currentPin == "000000") "111111" else "000000"
        val badPairReq = Request.Builder()
            .url("$baseUrl/api/pair")
            .post(CompanionJson.encodeToString(PairRequestDto(wrongPin)).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(badPairReq).execute().use { res ->
            assertThat(res.code).isEqualTo(401)
        }

        // Valid PIN -> 200 + token
        val token = pairAndGetToken()
        assertThat(token).hasLength(64)

        client.newCall(authedGet("/api/tags", token)).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
        }

        // Disconnect revokes token
        val disconnectReq = Request.Builder()
            .url("$baseUrl/api/disconnect")
            .header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        client.newCall(disconnectReq).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
        }

        // Subsequent request with revoked token -> 401
        client.newCall(authedGet("/api/tags", token)).execute().use { res ->
            assertThat(res.code).isEqualTo(401)
        }
    }

    @Test
    fun authenticatedCrudTagsSettingsEntriesAndSearchEndToEnd() {
        val token = pairAndGetToken()

        // 1. Create tag
        val createTagRes = executeJson<TagResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/tags")
                .header("Authorization", "Bearer $token")
                .post(
                    CompanionJson.encodeToString(CreateTagRequestDto("projects/companion"))
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build(),
            expectedStatus = 201,
        )
        val tagId = createTagRes.tag.id
        assertThat(createTagRes.tag.fullPath).isEqualTo("projects/companion")

        // 2. Patch tag color
        val patchedTag = executeJson<TagResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/tags/$tagId")
                .header("Authorization", "Bearer $token")
                .patch(
                    CompanionJson.encodeToString(PatchTagRequestDto("emerald"))
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build(),
            expectedStatus = 200,
        )
        assertThat(patchedTag.tag.colorToken).isEqualTo("emerald")

        // 3. Patch settings tagSortOrder
        executeJson<OkDto>(
            Request.Builder()
                .url("$baseUrl/api/settings")
                .header("Authorization", "Bearer $token")
                .patch(
                    CompanionJson.encodeToString(PatchSettingsRequestDto("MOST_USED"))
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build(),
            expectedStatus = 200,
        )
        val tagsRes = executeJson<TagsResponseDto>(authedGet("/api/tags", token), expectedStatus = 200)
        assertThat(tagsRes.tagSortOrder).isEqualTo("MOST_USED")
        assertThat(tagsRes.tags.map { it.id }).contains(tagId)

        // 4. Upload image via POST /api/media
        val rawImgBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val uploadRes = executeJson<MediaUploadResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/media")
                .header("Authorization", "Bearer $token")
                .post(rawImgBytes.toRequestBody("image/png".toMediaType()))
                .build(),
            expectedStatus = 201,
        )
        assertThat(uploadRes.attachment.localFilename).startsWith("media/")

        // Unsupported media MIME -> 415
        client.newCall(
            Request.Builder()
                .url("$baseUrl/api/media")
                .header("Authorization", "Bearer $token")
                .post("not-an-image".toRequestBody("text/plain".toMediaType()))
                .build(),
        ).execute().use { res ->
            assertThat(res.code).isEqualTo(415)
        }

        // 5. Create entry with link, tag, TODO priority, highlight, and staged attachment
        val createdRes = executeJson<EntryResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/entries")
                .header("Authorization", "Bearer $token")
                .post(
                    CompanionJson.encodeToString(
                        CreateEntryRequestDto(
                            bodyRaw = "Ship companion server https://example.com/docs",
                            tagIds = listOf(tagId),
                            isTask = true,
                            taskPriority = "HIGH",
                            isHighlighted = true,
                            zoneId = "America/Los_Angeles",
                            stagedAttachments = listOf(uploadRes.attachment),
                        ),
                    ).toRequestBody(JSON_MEDIA_TYPE),
                )
                .build(),
            expectedStatus = 201,
        )
        val entryId = createdRes.entry.id
        assertThat(createdRes.entry.taskStatus).isEqualTo("TODO")
        assertThat(createdRes.entry.taskPriority).isEqualTo("HIGH")
        assertThat(createdRes.entry.isHighlighted).isTrue()
        assertThat(createdRes.entry.attachments).hasSize(1)
        assertThat(createdRes.entry.bookmarks).hasSize(1)
        assertThat(autoTagScheduler.enqueuedIds).contains(entryId)
        assertThat(bookmarkTitleScheduler.enqueuedIds).contains(entryId)

        val attachmentId = createdRes.entry.attachments.first().id
        val bookmarkId = createdRes.entry.bookmarks.first().id

        // Create a second untagged plain note
        val plainRes = executeJson<EntryResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/entries")
                .header("Authorization", "Bearer $token")
                .post(
                    CompanionJson.encodeToString(
                        CreateEntryRequestDto(bodyRaw = "Plain untagged note"),
                    ).toRequestBody(JSON_MEDIA_TYPE),
                )
                .build(),
            expectedStatus = 201,
        )

        // 6. Query entries across filters: all, untaggedOnly, todos, tag, search
        val allEntries = executeJson<EntriesResponseDto>(authedGet("/api/entries?mode=all", token), 200)
        assertThat(allEntries.entries).hasSize(2)
        assertThat(allEntries.todoCounts.openCount).isEqualTo(1)

        val untaggedEntries = executeJson<EntriesResponseDto>(
            authedGet("/api/entries?mode=all&untaggedOnly=true&hideTodos=true", token),
            200,
        )
        assertThat(untaggedEntries.entries.map { it.id }).containsExactly(plainRes.entry.id)

        val todoEntries = executeJson<EntriesResponseDto>(
            authedGet("/api/entries?mode=todos&todoMode=OPEN&priority=HIGH&sort=PRIORITY", token),
            200,
        )
        assertThat(todoEntries.entries.map { it.id }).containsExactly(entryId)

        val tagEntries = executeJson<EntriesResponseDto>(
            authedGet("/api/entries?mode=tag&tagPath=projects/companion", token),
            200,
        )
        assertThat(tagEntries.entries.map { it.id }).containsExactly(entryId)

        val searchEntries = executeJson<EntriesResponseDto>(
            authedGet("/api/entries?mode=all&q=companion", token),
            200,
        )
        assertThat(searchEntries.entries.map { it.id }).containsExactly(entryId)

        // 7. Patch entry: edit body, mark DONE, priority MEDIUM, unhighlight, reaction, tag remove/add, bookmark collapse, archive
        val secondTag = executeJson<TagResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/tags")
                .header("Authorization", "Bearer $token")
                .post(
                    CompanionJson.encodeToString(CreateTagRequestDto("topics/networking"))
                        .toRequestBody(JSON_MEDIA_TYPE),
                )
                .build(),
            201,
        ).tag

        val patched = executeJson<EntryResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/entries/$entryId")
                .header("Authorization", "Bearer $token")
                .patch(
                    CompanionJson.encodeToString(
                        PatchEntryRequestDto(
                            bodyRaw = "Shipped companion server https://example.com/docs",
                            taskStatus = "DONE",
                            taskPriority = "MEDIUM",
                            isHighlighted = false,
                            archived = true,
                            toggleReaction = "🔥",
                            addTagId = secondTag.id,
                            removeTagId = tagId,
                            bookmarkId = bookmarkId,
                            bookmarkCollapsed = false,
                        ),
                    ).toRequestBody(JSON_MEDIA_TYPE),
                )
                .build(),
            200,
        ).entry

        assertThat(patched.bodyRaw).contains("Shipped companion server")
        assertThat(patched.taskStatus).isEqualTo("DONE")
        assertThat(patched.taskPriority).isEqualTo("MEDIUM")
        assertThat(patched.isHighlighted).isFalse()
        assertThat(patched.archivedAtMs).isNotNull()
        assertThat(patched.reactions).containsExactly("🔥")
        assertThat(patched.tags.map { it.id }).containsExactly(secondTag.id)
        assertThat(patched.bookmarks.first().isCollapsed).isFalse()

        val archivedList = executeJson<EntriesResponseDto>(authedGet("/api/entries?mode=archived", token), 200)
        assertThat(archivedList.entries.map { it.id }).containsExactly(entryId)

        // 8. Media & thumbnail streaming
        client.newCall(Request.Builder().url("$baseUrl/api/media/$attachmentId?token=$token").build())
            .execute().use { res ->
                assertThat(res.code).isEqualTo(200)
                assertThat(res.header("Content-Type")).isEqualTo("image/webp")
                assertThat(res.body!!.bytes()).isEqualTo(rawImgBytes)
            }

        val thumbFile = File(thumbnailCacheDir, "preview123.webp").apply {
            writeBytes(byteArrayOf(0x52, 0x49, 0x46, 0x46, 9, 8, 7))
        }
        store.setBookmarkThumbnailPath(bookmarkId, thumbFile.absolutePath)

        client.newCall(Request.Builder().url("$baseUrl/api/thumbnails/$bookmarkId?token=$token").build())
            .execute().use { res ->
                assertThat(res.code).isEqualTo(200)
                assertThat(res.header("Content-Type")).isEqualTo("image/webp")
                assertThat(res.body!!.bytes()).isEqualTo(thumbFile.readBytes())
            }

        // Thumbnail outside cacheDir must be blocked with 404
        val outsideFile = tempFolder.newFile("secret.webp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        store.setBookmarkThumbnailPath(bookmarkId, outsideFile.absolutePath)
        client.newCall(Request.Builder().url("$baseUrl/api/thumbnails/$bookmarkId?token=$token").build())
            .execute().use { res ->
                assertThat(res.code).isEqualTo(404)
            }

        // 9. Soft-delete and restore entry
        client.newCall(
            Request.Builder()
                .url("$baseUrl/api/entries/$entryId")
                .header("Authorization", "Bearer $token")
                .delete()
                .build(),
        ).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
        }
        assertThat(store.isDeleted(entryId)).isTrue()

        val restored = executeJson<EntryResponseDto>(
            Request.Builder()
                .url("$baseUrl/api/entries/$entryId/restore")
                .header("Authorization", "Bearer $token")
                .post(ByteArray(0).toRequestBody(null))
                .build(),
            200,
        )
        assertThat(restored.entry.deletedAtMs).isNull()

        // 10. Delete tag
        client.newCall(
            Request.Builder()
                .url("$baseUrl/api/tags/$tagId")
                .header("Authorization", "Bearer $token")
                .delete()
                .build(),
        ).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
        }
    }

    @Test
    fun weeklyAndCalendarEndpointsReturnEntriesAndCountsByDate() = runBlocking {
        val token = pairAndGetToken()
        store.setWeekStart(WeekStart.SUNDAY)
        val tag = store.createOrGetTagByPath("projects/companion", emptyList())
        suspend fun add(body: String, iso: String, tags: List<String> = emptyList(), status: TaskStatus = TaskStatus.NONE) =
            store.createEntry(
                bodyRaw = body,
                userTagIds = tags,
                replyToId = null,
                pendingAttachments = emptyList(),
                nowMs = Instant.parse(iso).toEpochMilli(),
                zoneId = "UTC",
                taskStatus = status,
                taskPriority = TaskPriority.NONE,
            )
        add("Before", "2026-11-22T12:00:00Z")
        add("Monday", "2026-11-23T12:00:00Z", tags = listOf(tag.id), status = TaskStatus.TODO)
        add("Sunday", "2026-11-29T12:00:00Z")
        add("December", "2026-12-01T12:00:00Z")

        val tags = executeJson<TagsResponseDto>(authedGet("/api/tags", token), 200)
        assertThat(tags.weekStart).isEqualTo("SUNDAY")

        val week = "/api/entries/by-date?from=2026-11-23&to=2026-11-29"
        val entries = executeJson<EntriesByDateResponseDto>(authedGet(week, token), 200).entries
        assertThat(entries.map { it.bodyRaw }).containsExactly("Monday", "Sunday").inOrder()
        val tagged = executeJson<EntriesByDateResponseDto>(
            authedGet("$week&tagPath=projects/companion", token),
            200,
        ).entries
        assertThat(tagged.map { it.bodyRaw }).containsExactly("Monday")

        val month = executeJson<CalendarMonthResponseDto>(authedGet("/api/calendar?month=2026-11", token), 200)
        assertThat(month.days).containsExactly(
            CalendarDayDto("2026-11-22", entryCount = 1, openTodoCount = 0, completedTodoCount = 0),
            CalendarDayDto("2026-11-23", entryCount = 1, openTodoCount = 1, completedTodoCount = 0),
            CalendarDayDto("2026-11-29", entryCount = 1, openTodoCount = 0, completedTodoCount = 0),
        )

        listOf(
            "/api/entries/by-date?from=2026-11-23",
            "/api/entries/by-date?from=2026-11-31&to=2026-12-01",
            "/api/entries/by-date?from=2026-11-29&to=2026-11-23",
            "/api/entries/by-date?from=2026-01-01&to=2026-12-31",
            "/api/calendar?month=2026-13",
        ).forEach { path ->
            executeJson<ErrorDto>(authedGet(path, token), expectedStatus = 400)
        }
        executeJson<ErrorDto>(Request.Builder().url("$baseUrl$week").build(), expectedStatus = 401)
        Unit
    }

    @Test
    fun sseEventsStreamEmitsConnectedAndLiveDataVersionChanges() {
        val token = pairAndGetToken()

        // Unauthenticated SSE must return 401
        client.newCall(Request.Builder().url("$baseUrl/api/events?token=bogus").build()).execute().use { res ->
            assertThat(res.code).isEqualTo(401)
        }

        val sseClient = client.newBuilder()
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url("$baseUrl/api/events?token=$token")
            .build()

        sseClient.newCall(req).execute().use { res ->
            assertThat(res.code).isEqualTo(200)
            assertThat(res.header("Content-Type")).contains("text/event-stream")
            val reader = BufferedReader(InputStreamReader(res.body!!.byteStream(), StandardCharsets.UTF_8))

            // 1. Expect initial connected event
            assertThat(reader.readLine()).isEqualTo("event: connected")
            assertThat(reader.readLine()).isEqualTo("data: {\"ok\":true}")
            assertThat(reader.readLine()).isEqualTo("")
            assertThat(server.activeClientCount.value).isEqualTo(1)

            // 2. Emit data version change and verify live SSE frame
            store.emitDataVersion(42L)
            assertThat(reader.readLine()).isEqualTo("event: change")
            assertThat(reader.readLine()).isEqualTo("data: {\"version\":42}")
            assertThat(reader.readLine()).isEqualTo("")
        }
    }

    private fun pairAndGetToken(): String {
        val req = Request.Builder()
            .url("$baseUrl/api/pair")
            .post(
                CompanionJson.encodeToString(PairRequestDto(authManager.currentPin))
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()
        return executeJson<PairResponseDto>(req, expectedStatus = 200).token
    }

    private fun authedGet(path: String, token: String): Request =
        Request.Builder()
            .url("$baseUrl$path")
            .header("Authorization", "Bearer $token")
            .get()
            .build()

    private inline fun <reified T> executeJson(request: Request, expectedStatus: Int): T {
        client.newCall(request).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            assertThat(res.code).isEqualTo(expectedStatus)
            return CompanionJson.decodeFromString(raw)
        }
    }

    private fun sendRawGetStatus(rawTarget: String): Int {
        Socket("127.0.0.1", server.actualPort).use { socket ->
            socket.soTimeout = 3_000
            val out = socket.getOutputStream()
            out.write("GET $rawTarget HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1))
            val statusLine = reader.readLine() ?: return -1
            return statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private class RecordingAutoTagScheduler : AutoTagScheduler {
    val enqueuedIds = CopyOnWriteArrayList<String>()
    override fun enqueueAutoTag(entryId: String) {
        enqueuedIds += entryId
    }
}

private class RecordingBookmarkTitleScheduler : BookmarkTitleScheduler {
    val enqueuedIds = CopyOnWriteArrayList<String>()
    override fun enqueueTitleFetch(entryId: String) {
        enqueuedIds += entryId
    }
}

private class InMemoryMediaStorage : MediaStorage {
    private val files = LinkedHashMap<String, ByteArray>()

    override fun resolveFilePath(localFilename: String): String {
        require(localFilename.startsWith("media/") && !localFilename.contains("..")) {
            "Invalid localFilename: $localFilename"
        }
        return "/virtual/$localFilename"
    }

    override suspend fun readBytes(localFilename: String): ByteArray? = files[localFilename]

    override suspend fun writeVerifiedBytes(
        uuid: String,
        mimeType: String,
        bytes: ByteArray,
    ): PendingAttachment {
        val ext = if (mimeType == "image/jpeg") "jpg" else "webp"
        val filename = "media/$uuid.$ext"
        files[filename] = bytes.copyOf()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return PendingAttachment(
            localFilename = filename,
            mimeType = mimeType,
            byteSize = bytes.size.toLong(),
            width = 120,
            height = 90,
            sha256 = sha,
        )
    }

    override suspend fun findBySha256(sha256: String): String? = null
}

private class FakeMediaCompressor(
    private val storage: MediaStorage,
) : MediaCompressor {
    override suspend fun compressAndStore(rawBytes: ByteArray): Result<PendingAttachment> =
        runCatching {
            storage.writeVerifiedBytes(
                uuid = UUID.randomUUID().toString(),
                mimeType = "image/webp",
                bytes = rawBytes,
            )
        }
}

private class InMemoryJournalStore :
    EntryRepository,
    TagRepository,
    BookmarkRepository,
    SearchRepository,
    SettingsRepository {

    private val entries = LinkedHashMap<String, Entry>()
    private val entryTags = LinkedHashMap<String, MutableList<EntryTag>>()
    private val bookmarks = LinkedHashMap<String, Bookmark>()
    private val attachments = LinkedHashMap<String, Attachment>()
    private val tags = LinkedHashMap<String, Tag>()
    private val settingsFlow = MutableStateFlow(UserSettings())
    private val dataVersionFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)

    fun emitDataVersion(version: Long) {
        dataVersionFlow.tryEmit(version)
    }

    fun setBookmarkThumbnailPath(bookmarkId: String, path: String?) {
        val bm = bookmarks[bookmarkId] ?: return
        bookmarks[bookmarkId] = bm.copy(cachedThumbnailPath = path)
    }

    fun isDeleted(entryId: String): Boolean = entries[entryId]?.isDeleted == true

    private fun hydrate(entry: Entry): EntryWithDetails = EntryWithDetails(
        entry = entry,
        tags = entryTags[entry.id].orEmpty().toList(),
        bookmarks = bookmarks.values.filter { it.entryId == entry.id },
        attachments = attachments.values.filter { it.entryId == entry.id },
        replyPreview = null,
        dailyOrdinal = 1,
    )

    override fun observePagedEntries(): Flow<PagingData<EntryWithDetails>> = flowOf(PagingData.empty())
    override fun observeEntry(entryId: String): Flow<EntryWithDetails?> = flowOf(entries[entryId]?.let(::hydrate))
    override suspend fun getEntry(entryId: String): EntryWithDetails? = entries[entryId]?.let(::hydrate)

    override suspend fun createEntry(
        bodyRaw: String,
        userTagIds: List<String>,
        replyToId: String?,
        pendingAttachments: List<PendingAttachment>,
        nowMs: Long,
        zoneId: String?,
        taskStatus: TaskStatus,
    ): EntryWithDetails = createEntry(
        bodyRaw = bodyRaw,
        userTagIds = userTagIds,
        replyToId = replyToId,
        pendingAttachments = pendingAttachments,
        nowMs = nowMs,
        zoneId = zoneId,
        taskStatus = taskStatus,
        taskPriority = TaskPriority.NONE,
    )

    override suspend fun createEntry(
        bodyRaw: String,
        userTagIds: List<String>,
        replyToId: String?,
        pendingAttachments: List<PendingAttachment>,
        nowMs: Long,
        zoneId: String?,
        taskStatus: TaskStatus,
        taskPriority: TaskPriority,
    ): EntryWithDetails {
        val id = "entry-${UUID.randomUUID()}"
        val entry = Entry(
            id = id,
            createdAtMs = nowMs,
            zoneId = zoneId ?: "UTC",
            localDate = Instant.ofEpochMilli(nowMs).atZone(ZoneId.of(zoneId ?: "UTC")).toLocalDate().toString(),
            isoWeek = "2026-W48",
            bodyRaw = bodyRaw,
            bodyPlain = bodyRaw,
            replyToId = replyToId,
            contentHash = "hash-$id",
            taskStatus = taskStatus,
            taskPriority = taskPriority,
        )
        entries[id] = entry

        val attachedTags = mutableListOf<EntryTag>()
        userTagIds.forEach { tid ->
            val tag = tags[tid]
            if (tag != null) {
                attachedTags += EntryTag(id, tid, tag, TagState.USER, 1.0f, nowMs)
            }
        }
        entryTags[id] = attachedTags

        pendingAttachments.forEach { pa ->
            val attId = "att-${UUID.randomUUID()}"
            attachments[attId] = Attachment(
                id = attId,
                entryId = id,
                localFilename = pa.localFilename,
                mimeType = pa.mimeType,
                byteSize = pa.byteSize,
                width = pa.width,
                height = pa.height,
                sha256 = pa.sha256,
            )
        }

        Regex("https?://\\S+").findAll(bodyRaw).forEach { match ->
            val url = match.value
            val bmId = "bm-${UUID.randomUUID()}"
            bookmarks[bmId] = Bookmark(
                id = bmId,
                entryId = id,
                urlRaw = url,
                domain = url.substringAfter("://").substringBefore('/'),
                isCollapsed = true,
            )
        }

        return hydrate(entry)
    }

    override suspend fun editEntry(
        entryId: String,
        newBodyRaw: String,
        nowMs: Long,
    ): EntryWithDetails {
        val existing = entries[entryId] ?: error("Entry not found: $entryId")
        val updated = existing.copy(bodyRaw = newBodyRaw, bodyPlain = newBodyRaw, updatedAtMs = nowMs)
        entries[entryId] = updated
        return hydrate(updated)
    }

    override suspend fun setTaskStatus(entryId: String, taskStatus: TaskStatus, nowMs: Long) {
        val existing = entries[entryId] ?: return
        entries[entryId] = existing.copy(taskStatus = taskStatus)
    }

    override suspend fun setTaskPriority(entryId: String, taskPriority: TaskPriority, nowMs: Long) {
        val existing = entries[entryId] ?: return
        val nextStatus = if (taskPriority != TaskPriority.NONE && existing.taskStatus == TaskStatus.NONE) {
            TaskStatus.TODO
        } else {
            existing.taskStatus
        }
        entries[entryId] = existing.copy(taskPriority = taskPriority, taskStatus = nextStatus)
    }

    override suspend fun setHighlighted(entryId: String, highlighted: Boolean) {
        val existing = entries[entryId] ?: return
        entries[entryId] = existing.copy(isHighlighted = highlighted)
    }

    override suspend fun setArchived(entryId: String, archived: Boolean, nowMs: Long) {
        val existing = entries[entryId] ?: return
        entries[entryId] = existing.copy(archivedAtMs = if (archived) nowMs else null)
    }

    override suspend fun toggleReaction(entryId: String, emoji: String, nowMs: Long) {
        val existing = entries[entryId] ?: return
        val next = if (emoji in existing.reactions) {
            existing.reactions - emoji
        } else {
            existing.reactions + emoji
        }
        entries[entryId] = existing.copy(reactions = next)
    }

    override suspend fun softDeleteEntry(entryId: String, nowMs: Long) {
        val existing = entries[entryId] ?: return
        entries[entryId] = existing.copy(deletedAtMs = nowMs)
    }

    override suspend fun undoSoftDelete(entryId: String) {
        val existing = entries[entryId] ?: return
        entries[entryId] = existing.copy(deletedAtMs = null)
    }

    override suspend fun getEntriesPage(
        filter: ChatFeedFilter,
        includeHiddenPlaceholders: Boolean,
        limit: Int,
        offset: Int,
    ): List<EntryWithDetails> {
        val active = entries.values.filter { !it.isDeleted }.map(::hydrate)
        val filtered = when (filter) {
            is ChatFeedFilter.All -> active.filter {
                !it.entry.isArchived &&
                    (!filter.untaggedOnly || it.visibleTags.isEmpty()) &&
                    (!filter.hideTodos || !it.entry.isTask)
            }

            is ChatFeedFilter.Todos -> active.filter { item ->
                !item.entry.isArchived &&
                    when (filter.mode) {
                        TodoFilterMode.OPEN -> item.entry.taskStatus == TaskStatus.TODO
                        TodoFilterMode.DONE -> item.entry.taskStatus == TaskStatus.DONE
                        TodoFilterMode.ALL -> item.entry.isTask
                    } &&
                    (filter.priorityFilter == null || item.entry.taskPriority == filter.priorityFilter) &&
                    (filter.tagFullPath == null || item.visibleTags.any {
                        it.tag.fullPath == filter.tagFullPath || it.tag.fullPath.startsWith("${filter.tagFullPath}/")
                    })
            }.let { list ->
                if (filter.sortOrder == TodoSortOrder.PRIORITY) {
                    list.sortedWith(
                        compareByDescending<EntryWithDetails> { it.entry.taskPriority.sortRank }
                            .thenByDescending { it.entry.createdAtMs },
                    )
                } else {
                    list.sortedByDescending { it.entry.createdAtMs }
                }
            }

            is ChatFeedFilter.TagSubtree -> active.filter { item ->
                !item.entry.isArchived && item.visibleTags.any {
                    it.tag.fullPath == filter.effectiveFullPath ||
                        it.tag.fullPath.startsWith("${filter.effectiveFullPath}/")
                }
            }

            ChatFeedFilter.Archived -> active.filter { it.entry.isArchived }
        }
        return filtered.drop(offset).take(limit)
    }

    override fun observeTodoCounts(tagFullPath: String?): Flow<TodoCounts> {
        val active = entries.values.filter { !it.isDeleted && !it.isArchived }.map(::hydrate)
            .filter { item ->
                tagFullPath == null || item.visibleTags.any {
                    it.tag.fullPath == tagFullPath || it.tag.fullPath.startsWith("$tagFullPath/")
                }
            }
        return flowOf(
            TodoCounts(
                openCount = active.count { it.entry.taskStatus == TaskStatus.TODO },
                completedCount = active.count { it.entry.taskStatus == TaskStatus.DONE },
            ),
        )
    }

    override fun observeDrawerOverview(): Flow<DrawerOverviewSummary> {
        val active = entries.values.filter { !it.isDeleted }
        return flowOf(
            DrawerOverviewSummary(
                totalEntryCount = active.count { !it.isArchived },
                openTodoCount = active.count { !it.isArchived && it.taskStatus == TaskStatus.TODO },
                completedTodoCount = active.count { !it.isArchived && it.taskStatus == TaskStatus.DONE },
                archivedCount = active.count { it.isArchived },
            ),
        )
    }

    override fun observeDrawerTagSummaries(): Flow<List<DrawerTagSummary>> {
        val summaries = tags.values.map { tag ->
            val matching = entries.values
                .filter { !it.isDeleted && !it.isArchived }
                .map(::hydrate)
                .filter { item -> item.visibleTags.any { it.tag.id == tag.id } }
            DrawerTagSummary(
                tag = tag,
                entryCount = matching.size,
                openTodoCount = matching.count { it.entry.taskStatus == TaskStatus.TODO },
                latestPreview = matching.maxByOrNull { it.entry.createdAtMs }?.entry?.bodyPlain,
                latestCreatedAtMs = matching.maxOfOrNull { it.entry.createdAtMs },
            )
        }
        return flowOf(summaries)
    }

    override fun observeDataVersion(): Flow<Long> = dataVersionFlow
    override suspend fun getAttachmentById(attachmentId: String): Attachment? = attachments[attachmentId]

    override fun observeCompactSummaries(): Flow<List<CompactEntrySummary>> = flowOf(emptyList())
    override fun observeCalendarDayCounts(yearMonth: String, filterTagPathPrefix: String?): Flow<List<CalendarDayCount>> =
        flowOf(
            unarchived(filterTagPathPrefix)
                .filter { it.entry.localDate.startsWith(yearMonth) }
                .groupBy { it.entry.localDate }
                .map { (date, items) ->
                    CalendarDayCount(
                        localDate = date,
                        entryCount = items.size,
                        openTodoCount = items.count { it.entry.taskStatus == TaskStatus.TODO },
                        completedTodoCount = items.count { it.entry.taskStatus == TaskStatus.DONE },
                    )
                },
        )
    override fun observeEntriesForDate(localDate: String, filterTagPathPrefix: String?): Flow<List<EntryWithDetails>> =
        flowOf(unarchived(filterTagPathPrefix).filter { it.entry.localDate == localDate })

    private fun unarchived(tagPath: String?): List<EntryWithDetails> = entries.values
        .filter { !it.isDeleted && !it.isArchived }
        .map(::hydrate)
        .filter { item -> tagPath == null || item.visibleTags.any { it.tag.fullPath == tagPath } }

    override fun observeContextWindow(startMs: Long, endMs: Long): Flow<List<EntryWithDetails>> = flowOf(emptyList())
    override fun observeEntriesWithPendingAutoTags(): Flow<List<EntryWithDetails>> = flowOf(emptyList())

    // TagRepository
    override fun observeAllTags(): Flow<List<Tag>> = flowOf(tags.values.toList())
    override fun observeRecentTags(limit: Int): Flow<List<Tag>> = flowOf(tags.values.take(limit))
    override suspend fun getAllTags(): List<Tag> = tags.values.toList()

    override suspend fun createOrGetTagByPath(fullPath: String, aliases: List<String>): Tag {
        tags.values.firstOrNull { it.fullPath.equals(fullPath, ignoreCase = true) }?.let { return it }
        val id = "tag-${UUID.randomUUID()}"
        val tag = Tag(
            id = id,
            parentId = null,
            fullPath = fullPath,
            leafName = fullPath.substringAfterLast('/'),
            rootCategory = TagRootCategory.fromPath(fullPath),
            colorToken = "default",
            aliases = aliases,
        )
        tags[id] = tag
        return tag
    }

    override suspend fun renameOrMoveTag(tagId: String, newFullPath: String) {}
    override suspend fun updateAliases(tagId: String, aliases: List<String>) {}

    override suspend fun updateTagColor(tagId: String, colorToken: String) {
        val existing = tags[tagId] ?: return
        tags[tagId] = existing.copy(colorToken = colorToken)
    }

    override suspend fun deleteTag(tagId: String) {
        tags.remove(tagId)
        entryTags.values.forEach { list -> list.removeIf { it.tagId == tagId } }
    }

    override suspend fun setUserTag(entryId: String, tagId: String, attached: Boolean, nowMs: Long) {
        val list = entryTags.getOrPut(entryId) { mutableListOf() }
        list.removeIf { it.tagId == tagId }
        if (attached) {
            val tag = tags[tagId] ?: return
            list += EntryTag(entryId, tagId, tag, TagState.USER, 1.0f, nowMs)
        }
    }

    override suspend fun applyAutoTags(entryId: String, suggestions: List<Pair<String, Float>>, nowMs: Long) {}
    override suspend fun promoteAutoTag(entryId: String, tagId: String, nowMs: Long) {}
    override suspend fun rejectAutoTag(entryId: String, tagId: String, nowMs: Long) {}

    // BookmarkRepository
    override suspend fun getBookmarkById(bookmarkId: String): Bookmark? = bookmarks[bookmarkId]
    override suspend fun updateBookmarkTitle(bookmarkId: String, title: String) {
        bookmarks[bookmarkId]?.let { bookmarks[bookmarkId] = it.copy(title = title) }
    }

    override suspend fun setCollapsed(bookmarkId: String, collapsed: Boolean) {
        bookmarks[bookmarkId]?.let { bookmarks[bookmarkId] = it.copy(isCollapsed = collapsed) }
    }

    override suspend fun getBookmarksMissingTitle(entryId: String): List<Bookmark> = emptyList()

    // SearchRepository
    override suspend fun search(
        query: String,
        includeHiddenAutoTags: Boolean,
        nowMs: Long,
    ): HybridSearchResult = search(query, includeHiddenAutoTags, includeArchived = false, nowMs = nowMs)

    override suspend fun search(
        query: String,
        includeHiddenAutoTags: Boolean,
        includeArchived: Boolean,
        nowMs: Long,
    ): HybridSearchResult {
        val needle = query.lowercase()
        val hits = entries.values
            .filter { !it.isDeleted && (includeArchived || !it.isArchived) }
            .filter { it.bodyRaw.lowercase().contains(needle) }
            .map { e ->
                SearchHit(
                    entryId = e.id,
                    createdAtMs = e.createdAtMs,
                    zoneId = e.zoneId,
                    localDate = e.localDate,
                    snippetMarked = e.bodyRaw,
                    visibleTags = entryTags[e.id].orEmpty().map { it.tag },
                    hiddenMatchedTags = emptyList(),
                    matchedViaHiddenAutoTag = false,
                )
            }
        return HybridSearchResult(
            query = query,
            includeHiddenAutoTags = includeHiddenAutoTags,
            cutoffEpochMs = nowMs - HybridSearchResult.TIER_A_WINDOW_MS,
            tierARecent = hits,
            tierBOlder = emptyList(),
        )
    }

    // SettingsRepository
    override val settings: Flow<UserSettings> = settingsFlow
    override suspend fun getSettings(): UserSettings = settingsFlow.value
    override suspend fun setWeekStart(weekStart: WeekStart) {
        settingsFlow.value = settingsFlow.value.copy(weekStart = weekStart)
    }

    override suspend fun setOfflineOnlyLinks(enabled: Boolean) {
        settingsFlow.value = settingsFlow.value.copy(offlineOnlyLinks = enabled)
    }

    override suspend fun setShowHiddenAutoTagsInChat(show: Boolean) {
        settingsFlow.value = settingsFlow.value.copy(showHiddenAutoTagsInChat = show)
    }

    override suspend fun setScheduledBackupCadence(cadence: BackupCadence) {
        settingsFlow.value = settingsFlow.value.copy(scheduledBackupCadence = cadence)
    }

    override suspend fun updateSyncLinks(spreadsheetId: String?, mediaFolderId: String?, lastExportIso: String?) {}
    override suspend fun setColorScheme(colorScheme: AppColorScheme) {
        settingsFlow.value = settingsFlow.value.copy(colorScheme = colorScheme)
    }

    override suspend fun setThemeMode(themeMode: ThemeMode) {
        settingsFlow.value = settingsFlow.value.copy(themeMode = themeMode)
    }

    override suspend fun setTagSortOrder(sortOrder: TagSortOrder) {
        settingsFlow.value = settingsFlow.value.copy(tagSortOrder = sortOrder)
    }
}
