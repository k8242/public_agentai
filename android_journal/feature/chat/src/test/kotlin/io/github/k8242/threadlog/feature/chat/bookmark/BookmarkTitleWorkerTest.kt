// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.chat.bookmark

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.Bookmark
import io.github.k8242.threadlog.core.model.LinkPreviewMetadata
import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.WeekStart
import io.github.k8242.threadlog.core.model.contract.BookmarkRepository
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BookmarkTitleWorkerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var fetcher: BookmarkTitleFetcher
    private lateinit var thumbnailCache: LinkPreviewThumbnailCache
    private lateinit var bookmarkRepo: FakeBookmarkRepository
    private lateinit var settingsRepo: FakeSettingsRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        fetcher = BookmarkTitleFetcher(client)
        thumbnailCache = LinkPreviewThumbnailCache(
            cacheRootDir = tempFolder.newFolder("worker_thumb_cache"),
            okHttpClient = client,
        )
        bookmarkRepo = FakeBookmarkRepository()
        settingsRepo = FakeSettingsRepository()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `fails when entryId is missing or blank`() = runTest {
        val missingWorker = buildWorker(entryId = null)
        assertThat(missingWorker.doWork()).isEqualTo(ListenableWorker.Result.failure())

        val blankWorker = buildWorker(entryId = "   ")
        assertThat(blankWorker.doWork()).isEqualTo(ListenableWorker.Result.failure())
    }

    @Test
    fun `skips network completely when offlineOnlyLinks is enabled`() = runTest {
        settingsRepo.setOfflineOnlyLinks(true)
        bookmarkRepo.bookmarksByEntry["entry-1"] = listOf(
            Bookmark(
                id = "bm-1",
                entryId = "entry-1",
                urlRaw = server.url("/offline").toString(),
                domain = "localhost",
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody(
                    """
                    <html><head>
                      <meta property="og:title" content="Should Not Fetch">
                      <meta property="og:image" content="${server.url("/thumb.jpg")}">
                    </head></html>
                    """.trimIndent(),
                ),
        )

        val worker = buildWorker(entryId = "entry-1")
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(server.requestCount).isEqualTo(0)
        assertThat(bookmarkRepo.updatedMetadata).isEmpty()
    }

    @Test
    fun `fetches rich OpenGraph metadata and caches thumbnail locally`() = runTest {
        settingsRepo.setOfflineOnlyLinks(false)
        val thumbUrl = server.url("/images/preview.jpg").toString()
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

        bookmarkRepo.bookmarksByEntry["entry-og"] = listOf(
            Bookmark(
                id = "bm-og",
                entryId = "entry-og",
                urlRaw = server.url("/article").toString(),
                domain = "localhost",
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody(
                    """
                    <html><head>
                      <meta property="og:title" content="Rich Preview Title" />
                      <meta property="og:description" content="Helpful OpenGraph summary." />
                      <meta property="og:site_name" content="Example Blog" />
                      <meta name="twitter:card" content="summary_large_image" />
                      <meta property="og:image" content="/images/preview.jpg" />
                    </head></html>
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/jpeg")
                .setBody(Buffer().write(fakeJpeg)),
        )

        val worker = buildWorker(entryId = "entry-og")
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(server.requestCount).isEqualTo(2)
        val saved = bookmarkRepo.updatedMetadata["bm-og"]
        assertThat(saved).isNotNull()
        assertThat(saved!!.title).isEqualTo("Rich Preview Title")
        assertThat(saved.description).isEqualTo("Helpful OpenGraph summary.")
        assertThat(saved.siteName).isEqualTo("Example Blog")
        assertThat(saved.twitterCard).isEqualTo("summary_large_image")
        assertThat(saved.imageUrl).isEqualTo(thumbUrl)
        assertThat(saved.cachedThumbnailPath).isNotNull()
        val cachedFile = File(saved.cachedThumbnailPath!!)
        assertThat(cachedFile.exists()).isTrue()
        assertThat(cachedFile.readBytes()).isEqualTo(fakeJpeg)
        assertThat(saved.fetchedAtMs).isGreaterThan(0L)
    }

    @Test
    fun `preserves text OpenGraph metadata when thumbnail download fails`() = runTest {
        settingsRepo.setOfflineOnlyLinks(false)
        bookmarkRepo.bookmarksByEntry["entry-thumb-fail"] = listOf(
            Bookmark(
                id = "bm-tf",
                entryId = "entry-thumb-fail",
                urlRaw = server.url("/post").toString(),
                domain = "localhost",
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody(
                    """
                    <html><head>
                      <meta property="og:title" content="Text Survives Bad Image" />
                      <meta property="og:description" content="Description still persists." />
                      <meta property="og:image" content="/broken.svg" />
                    </head></html>
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/svg+xml")
                .setBody("<svg></svg>"),
        )

        val worker = buildWorker(entryId = "entry-thumb-fail")
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val saved = bookmarkRepo.updatedMetadata["bm-tf"]!!
        assertThat(saved.title).isEqualTo("Text Survives Bad Image")
        assertThat(saved.description).isEqualTo("Description still persists.")
        assertThat(saved.imageUrl).isEqualTo(server.url("/broken.svg").toString())
        assertThat(saved.cachedThumbnailPath).isNull()
    }

    @Test
    fun `stamps fetchedAtMs for clean non-html responses so work is not repeatedly retried`() = runTest {
        settingsRepo.setOfflineOnlyLinks(false)
        bookmarkRepo.bookmarksByEntry["entry-pdf"] = listOf(
            Bookmark(
                id = "bm-pdf",
                entryId = "entry-pdf",
                urlRaw = server.url("/doc.pdf").toString(),
                domain = "localhost",
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/pdf")
                .setBody("%PDF-1.4"),
        )

        val worker = buildWorker(entryId = "entry-pdf")
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val saved = bookmarkRepo.updatedMetadata["bm-pdf"]
        assertThat(saved).isNotNull()
        assertThat(saved!!.title).isNull()
        assertThat(saved.description).isNull()
        assertThat(saved.fetchedAtMs).isGreaterThan(0L)
    }

    @Test
    fun `fetches and updates multiple bookmarks when online mode enabled`() = runTest {
        settingsRepo.setOfflineOnlyLinks(false)
        bookmarkRepo.bookmarksByEntry["entry-2"] = listOf(
            Bookmark(
                id = "bm-1",
                entryId = "entry-2",
                urlRaw = server.url("/one").toString(),
                domain = "localhost",
            ),
            Bookmark(
                id = "bm-2",
                entryId = "entry-2",
                urlRaw = server.url("/two").toString(),
                domain = "localhost",
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><head><title>First Title</title></head></html>"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><head><title>Second &amp; Final</title></head></html>"),
        )

        val worker = buildWorker(entryId = "entry-2")
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(bookmarkRepo.updatedMetadata.mapValues { it.value.title }).containsExactly(
            "bm-1", "First Title",
            "bm-2", "Second & Final",
        )
    }

    @Test
    fun `retries on IOException below max attempts and succeeds once attempts exhausted`() = runTest {
        settingsRepo.setOfflineOnlyLinks(false)
        bookmarkRepo.bookmarksByEntry["entry-3"] = listOf(
            Bookmark(
                id = "bm-err",
                entryId = "entry-3",
                urlRaw = server.url("/drop").toString(),
                domain = "localhost",
            ),
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))

        val firstAttempt = buildWorker(entryId = "entry-3", runAttemptCount = 0)
        assertThat(firstAttempt.doWork()).isEqualTo(ListenableWorker.Result.retry())
        assertThat(bookmarkRepo.updatedMetadata).isEmpty()

        val exhaustedAttempt = buildWorker(
            entryId = "entry-3",
            runAttemptCount = BookmarkTitleWorker.MAX_RETRY_ATTEMPTS,
        )
        assertThat(exhaustedAttempt.doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(bookmarkRepo.updatedMetadata).isEmpty()
    }

    @Test
    fun `scheduler enqueues unique work with connected network constraint`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val workManager = WorkManager.getInstance(context)
        val scheduler = WorkManagerBookmarkTitleScheduler(workManager)

        scheduler.enqueueTitleFetch("entry-42")

        val infos = workManager
            .getWorkInfosForUniqueWork(WorkManagerBookmarkTitleScheduler.uniqueWorkName("entry-42"))
            .get()

        assertThat(infos).hasSize(1)
        assertThat(infos.first().state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(infos.first().constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(infos.first().tags).contains(WorkManagerBookmarkTitleScheduler.WORK_TAG)
    }

    private fun buildWorker(
        entryId: String?,
        runAttemptCount: Int = 0,
    ): BookmarkTitleWorker {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = BookmarkTitleWorker(
                appContext = appContext,
                workerParams = workerParameters,
                bookmarkRepository = bookmarkRepo,
                settingsRepository = settingsRepo,
                titleFetcher = fetcher,
                thumbnailCache = thumbnailCache,
            )
        }

        val builder = TestListenableWorkerBuilder<BookmarkTitleWorker>(context)
            .setWorkerFactory(factory)
            .setRunAttemptCount(runAttemptCount)
        if (entryId != null) {
            builder.setInputData(workDataOf(BookmarkTitleWorker.KEY_ENTRY_ID to entryId))
        }
        return builder.build()
    }

    private class FakeBookmarkRepository : BookmarkRepository {
        val bookmarksByEntry = mutableMapOf<String, List<Bookmark>>()
        val updatedTitles = linkedMapOf<String, String>()
        val updatedMetadata = linkedMapOf<String, LinkPreviewMetadata>()

        override suspend fun updateBookmarkTitle(bookmarkId: String, title: String) {
            updatedTitles[bookmarkId] = title
        }

        override suspend fun setCollapsed(bookmarkId: String, collapsed: Boolean) = Unit

        override suspend fun getBookmarksMissingTitle(entryId: String): List<Bookmark> =
            bookmarksByEntry[entryId].orEmpty()

        override suspend fun getBookmarksNeedingMetadata(entryId: String): List<Bookmark> =
            bookmarksByEntry[entryId].orEmpty()

        override suspend fun updateBookmarkMetadata(bookmarkId: String, metadata: LinkPreviewMetadata) {
            updatedMetadata[bookmarkId] = metadata
            metadata.title?.trim()?.takeIf { it.isNotEmpty() }?.let { updatedTitles[bookmarkId] = it }
        }
    }

    private class FakeSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow(UserSettings())
        override val settings: Flow<UserSettings> = state

        override suspend fun getSettings(): UserSettings = state.value

        override suspend fun setWeekStart(weekStart: WeekStart) {
            state.value = state.value.copy(weekStart = weekStart)
        }

        override suspend fun setOfflineOnlyLinks(enabled: Boolean) {
            state.value = state.value.copy(offlineOnlyLinks = enabled)
        }

        override suspend fun setShowHiddenAutoTagsInChat(show: Boolean) {
            state.value = state.value.copy(showHiddenAutoTagsInChat = show)
        }

        override suspend fun setScheduledBackupCadence(cadence: BackupCadence) {
            state.value = state.value.copy(scheduledBackupCadence = cadence)
        }

        override suspend fun updateSyncLinks(
            spreadsheetId: String?,
            mediaFolderId: String?,
            lastExportIso: String?,
        ) = Unit
    }
}
