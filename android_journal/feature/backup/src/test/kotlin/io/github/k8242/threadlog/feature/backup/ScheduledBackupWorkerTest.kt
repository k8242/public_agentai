// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.BackupWorkbook
import io.github.k8242.threadlog.core.model.ConflictResolution
import io.github.k8242.threadlog.core.model.Entry
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.SyncDiffPreview
import io.github.k8242.threadlog.core.model.Tag
import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.WeekStart
import io.github.k8242.threadlog.core.model.contract.BackupDataGateway
import io.github.k8242.threadlog.core.model.contract.GoogleAuthProvider
import io.github.k8242.threadlog.core.model.contract.GoogleAuthState
import io.github.k8242.threadlog.core.model.contract.MediaStorage
import io.github.k8242.threadlog.core.model.contract.PendingAttachment
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import io.github.k8242.threadlog.feature.backup.cloud.GoogleDriveClient
import io.github.k8242.threadlog.feature.backup.cloud.GoogleSheetsClient
import io.github.k8242.threadlog.feature.backup.codec.CsvBackupCodec
import io.github.k8242.threadlog.feature.backup.codec.XlsxBackupCodec
import io.github.k8242.threadlog.feature.backup.codec.ZipJsonMediaCodec
import io.github.k8242.threadlog.feature.backup.sync.SyncDiffEngine
import io.github.k8242.threadlog.feature.backup.sync.WorkbookMapper
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduledBackupWorkerTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var appActivityState: AppActivityState

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()
        appActivityState = AppActivityState()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun shouldRunBackupNow_smartAdaptsBetweenHourlyActiveAndDailyIdle() {
        val now = 1_700_100_000_000L
        val oneHourAgo = now - TimeUnit.HOURS.toMillis(1)
        val thirtyMinAgo = now - TimeUnit.MINUTES.toMillis(30)
        val threeHoursAgo = now - TimeUnit.HOURS.toMillis(3)
        val twelveHoursAgo = now - TimeUnit.HOURS.toMillis(12)
        val twentyFourHoursAgo = now - TimeUnit.HOURS.toMillis(24)

        // Never backed up -> always run for SMART/DAILY/WEEKLY, never for OFF
        assertThat(shouldRunBackupNow(BackupCadence.SMART, false, 0L, 0L, now)).isTrue()
        assertThat(shouldRunBackupNow(BackupCadence.OFF, true, now, 0L, now)).isFalse()

        // Active (foreground) -> runs after >= 55 min, skips at 30 min
        assertThat(shouldRunBackupNow(BackupCadence.SMART, true, threeHoursAgo, oneHourAgo, now)).isTrue()
        assertThat(shouldRunBackupNow(BackupCadence.SMART, true, threeHoursAgo, thirtyMinAgo, now)).isFalse()

        // Active (recent user activity within 2 hours, even in background) -> runs after >= 55 min
        assertThat(shouldRunBackupNow(BackupCadence.SMART, false, thirtyMinAgo, oneHourAgo, now)).isTrue()

        // Idle (background & > 2h since activity) -> skips at 12h (< 23h), runs at 24h (>= 23h)
        assertThat(shouldRunBackupNow(BackupCadence.SMART, false, threeHoursAgo, twelveHoursAgo, now)).isFalse()
        assertThat(shouldRunBackupNow(BackupCadence.SMART, false, threeHoursAgo, twentyFourHoursAgo, now)).isTrue()

        // DAILY & WEEKLY intervals
        assertThat(shouldRunBackupNow(BackupCadence.DAILY, true, now, twelveHoursAgo, now)).isFalse()
        assertThat(shouldRunBackupNow(BackupCadence.DAILY, true, now, twentyFourHoursAgo, now)).isTrue()
        assertThat(
            shouldRunBackupNow(
                BackupCadence.WEEKLY,
                true,
                now,
                now - TimeUnit.DAYS.toMillis(3),
                now,
            ),
        ).isFalse()
        assertThat(
            shouldRunBackupNow(
                BackupCadence.WEEKLY,
                true,
                now,
                now - TimeUnit.DAYS.toMillis(7),
                now,
            ),
        ).isTrue()
    }

    @Test
    fun doWork_idleSmartBefore23h_skipsNetworkAndSucceeds() = runTest {
        val now = 1_700_100_000_000L
        val settingsRepo = WorkerSettingsRepo(
            UserSettings(
                scheduledBackupCadence = BackupCadence.SMART,
                linkedSpreadsheetId = "sheet-1",
                lastUserActivityAtMs = now - TimeUnit.HOURS.toMillis(5),
                lastBackupSuccessAtMs = now - TimeUnit.HOURS.toMillis(6),
            ),
        )
        appActivityState.isInForeground = false

        val worker = buildWorker(settingsRepo = settingsRepo, nowMs = now)
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun doWork_activeSmartAfterOneHour_runsSyncAndUpdatesTimestamp() = runTest {
        val now = 1_700_100_000_000L
        val entry = sampleEntry("e-1", "Fresh note")
        val hash = WorkbookMapper.computeLocalEntrySyncHash(entry)
        val workbook = WorkbookMapper.toWorkbook(
            entries = listOf(entry),
            tags = emptyList(),
            deviceId = "dev-1",
            exportIso = "2026-11-28T09:00:00Z",
        )
        val settingsRepo = WorkerSettingsRepo(
            UserSettings(
                deviceId = "dev-1",
                scheduledBackupCadence = BackupCadence.SMART,
                linkedSpreadsheetId = "sheet-1",
                lastRemoteChecksum = workbook.meta.checksum,
                lastUserActivityAtMs = now - TimeUnit.MINUTES.toMillis(15),
                lastBackupSuccessAtMs = now - TimeUnit.HOURS.toMillis(1),
            ),
        )
        val gateway = WorkerGateway(entries = mutableListOf(entry), hashes = mutableMapOf("e-1" to hash))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sheet-1","trashed":false}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(encodeBatchGetJson(workbook)))

        val worker = buildWorker(settingsRepo = settingsRepo, gateway = gateway, nowMs = now)
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(settingsRepo.getSettings().lastBackupSuccessAtMs).isEqualTo(now)
    }

    @Test
    fun doWork_conflictDetected_succeedsWithoutRetryingAndPreservesErrorBanner() = runTest {
        val now = 1_700_100_000_000L
        val baseEntry = sampleEntry("e-1", "Base")
        val baseHash = WorkbookMapper.computeLocalEntrySyncHash(baseEntry)
        val localEntry = sampleEntry("e-1", "Phone edit")
        val remoteEntry = sampleEntry("e-1", "Remote edit")
        val remoteWorkbook = WorkbookMapper.toWorkbook(
            entries = listOf(remoteEntry),
            tags = emptyList(),
            deviceId = "web",
            exportIso = "2026-11-28T10:00:00Z",
        )
        val settingsRepo = WorkerSettingsRepo(
            UserSettings(
                deviceId = "dev-1",
                scheduledBackupCadence = BackupCadence.SMART,
                linkedSpreadsheetId = "sheet-1",
                lastRemoteChecksum = "base-checksum",
                lastBackupSuccessAtMs = 0L,
            ),
        )
        val gateway = WorkerGateway(entries = mutableListOf(localEntry), hashes = mutableMapOf("e-1" to baseHash))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sheet-1","trashed":false}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(encodeBatchGetJson(remoteWorkbook)))

        val worker = buildWorker(settingsRepo = settingsRepo, gateway = gateway, nowMs = now)
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(settingsRepo.getSettings().lastBackupError)
            .isEqualTo("Sync paused: 1 conflict(s) need review")
        assertThat(server.requestCount).isEqualTo(2)
    }

    private fun buildWorker(
        settingsRepo: WorkerSettingsRepo,
        gateway: WorkerGateway = WorkerGateway(),
        nowMs: Long,
    ): ScheduledBackupWorker {
        val baseUrl = server.url("/").toString()
        val okHttp = OkHttpClient()
        val authProvider = object : GoogleAuthProvider {
            override fun isConfigured(): Boolean = true
            override fun observeAuthState(): Flow<GoogleAuthState> =
                MutableStateFlow(GoogleAuthState.Connected("worker@example.com"))

            override suspend fun getAccessToken(): Result<String> = Result.success("tok-worker")
            override suspend fun signOut() = Unit
        }
        val coordinator = BackupCoordinator(
            backupDataGateway = gateway,
            settingsRepository = settingsRepo,
            mediaStorage = object : MediaStorage {
                override fun resolveFilePath(localFilename: String): String = localFilename
                override suspend fun writeVerifiedBytes(
                    uuid: String,
                    mimeType: String,
                    bytes: ByteArray,
                ): PendingAttachment = error("unused")

                override suspend fun readBytes(localFilename: String): ByteArray? = null
                override suspend fun findBySha256(sha256: String): String? = null
            },
            syncDiffEngine = SyncDiffEngine(),
            csvBackupCodec = CsvBackupCodec(),
            xlsxBackupCodec = XlsxBackupCodec(),
            zipJsonMediaCodec = ZipJsonMediaCodec(json),
            googleAuthProvider = authProvider,
            googleSheetsClient = GoogleSheetsClient(okHttp, json, baseUrl),
            googleDriveClient = GoogleDriveClient(okHttp, json, baseUrl),
        )

        val worker = TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker = ScheduledBackupWorker(
                        appContext = appContext,
                        workerParams = workerParameters,
                        googleAuthProvider = authProvider,
                        settingsRepository = settingsRepo,
                        backupCoordinator = coordinator,
                        appActivityState = appActivityState,
                    )
                },
            )
            .build()
        worker.clock = { nowMs }
        return worker
    }

    private fun sampleEntry(id: String, body: String): EntryWithDetails = EntryWithDetails(
        entry = Entry(
            id = id,
            createdAtMs = 1_700_000_000_000L,
            zoneId = "UTC",
            localDate = "2023-11-14",
            isoWeek = "2023-W46",
            bodyRaw = body,
            bodyPlain = body,
            contentHash = "hash-$id",
        ),
        tags = emptyList(),
        bookmarks = emptyList(),
        attachments = emptyList(),
    )

    private fun encodeBatchGetJson(workbook: BackupWorkbook): String {
        val dto = BatchGetDto(
            valueRanges = listOf(
                ValueRangeDto("'Entries'!A1:Q10", WorkbookMapper.entriesToTableRows(workbook.entries)),
                ValueRangeDto("'TagTree'!A1:F10", WorkbookMapper.tagsToTableRows(workbook.tags)),
                ValueRangeDto("'SyncMeta'!A1:G5", WorkbookMapper.metaToTableRows(workbook.meta)),
            ),
        )
        return json.encodeToString(dto)
    }

    @Serializable
    private data class BatchGetDto(val valueRanges: List<ValueRangeDto>)

    @Serializable
    private data class ValueRangeDto(val range: String, val values: List<List<String>>)

    private class WorkerGateway(
        var entries: MutableList<EntryWithDetails> = mutableListOf(),
        var hashes: MutableMap<String, String> = mutableMapOf(),
    ) : BackupDataGateway {
        override suspend fun exportSnapshot(): Pair<List<EntryWithDetails>, List<Tag>> =
            entries.toList() to emptyList()

        override suspend fun getLastSyncedContentHashes(): Map<String, String> = hashes.toMap()
        override suspend fun markSynced(
            entryHashes: Map<String, String>,
            driveFileIdsByAttachmentId: Map<String, String>,
        ) {
            hashes = entryHashes.toMutableMap()
        }

        override suspend fun applyMergeRestore(
            diff: SyncDiffPreview,
            resolutions: Map<String, ConflictResolution>,
            downloadedMedia: Map<String, PendingAttachment>,
        ) = Unit
    }

    private class WorkerSettingsRepo(initial: UserSettings) : SettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<UserSettings> = state
        override suspend fun getSettings(): UserSettings = state.value
        override suspend fun setWeekStart(weekStart: WeekStart) = Unit
        override suspend fun setOfflineOnlyLinks(enabled: Boolean) = Unit
        override suspend fun setShowHiddenAutoTagsInChat(show: Boolean) = Unit
        override suspend fun setScheduledBackupCadence(cadence: BackupCadence) {
            state.value = state.value.copy(scheduledBackupCadence = cadence)
        }

        override suspend fun updateSyncLinks(
            spreadsheetId: String?,
            mediaFolderId: String?,
            lastExportIso: String?,
        ) {
            state.value = state.value.copy(
                linkedSpreadsheetId = spreadsheetId,
                linkedMediaFolderId = mediaFolderId,
                lastExportIso = lastExportIso,
            )
        }

        override suspend fun updateSyncState(
            spreadsheetId: String?,
            mediaFolderId: String?,
            lastExportIso: String?,
            lastRemoteChecksum: String?,
            lastBackupSuccessAtMs: Long,
            lastBackupError: String?,
        ) {
            state.value = state.value.copy(
                linkedSpreadsheetId = spreadsheetId,
                linkedMediaFolderId = mediaFolderId,
                lastExportIso = lastExportIso,
                lastRemoteChecksum = lastRemoteChecksum,
                lastBackupSuccessAtMs = lastBackupSuccessAtMs,
                lastBackupError = lastBackupError,
            )
        }

        override suspend fun setLastBackupError(error: String?) {
            state.value = state.value.copy(lastBackupError = error)
        }
    }
}
