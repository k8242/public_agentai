// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.BackupWorkbook
import io.github.k8242.threadlog.core.model.CloudSyncOutcome
import io.github.k8242.threadlog.core.model.ConflictResolution
import io.github.k8242.threadlog.core.model.Entry
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.NoteReviewRecord
import io.github.k8242.threadlog.core.model.ReviewBackup
import io.github.k8242.threadlog.core.model.SheetEntryRow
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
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

class BackupCoordinatorSyncTest {

    private lateinit var server: MockWebServer
    private lateinit var sheetsClient: GoogleSheetsClient
    private lateinit var driveClient: GoogleDriveClient
    private lateinit var fakeGateway: FakeBackupDataGateway
    private lateinit var fakeSettings: FakeSyncSettingsRepository
    private lateinit var fakeAuth: FakeGoogleAuthProvider
    private lateinit var coordinator: BackupCoordinator

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString()
        val okHttp = OkHttpClient()
        sheetsClient = GoogleSheetsClient(okHttpClient = okHttp, json = json, baseUrl = baseUrl)
        driveClient = GoogleDriveClient(okHttpClient = okHttp, json = json, baseUrl = baseUrl)
        fakeGateway = FakeBackupDataGateway()
        fakeSettings = FakeSyncSettingsRepository(
            UserSettings(
                deviceId = "dev-phone",
                linkedSpreadsheetId = "sheet-1",
            ),
        )
        fakeAuth = FakeGoogleAuthProvider()
        coordinator = BackupCoordinator(
            backupDataGateway = fakeGateway,
            settingsRepository = fakeSettings,
            mediaStorage = NoOpMediaStorage(),
            syncDiffEngine = SyncDiffEngine(),
            csvBackupCodec = CsvBackupCodec(),
            xlsxBackupCodec = XlsxBackupCodec(),
            zipJsonMediaCodec = ZipJsonMediaCodec(json),
            googleAuthProvider = fakeAuth,
            googleSheetsClient = sheetsClient,
            googleDriveClient = driveClient,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun syncWithGoogleSheets_pullBeforePush_autoMergesCleanRemoteChangesAndPushes() = runTest {
        val localEntry = sampleEntry("e-1", "Phone note")
        val localHash = WorkbookMapper.computeLocalEntrySyncHash(localEntry)
        fakeGateway.entries = mutableListOf(localEntry)
        fakeGateway.lastSyncedHashes = mutableMapOf("e-1" to localHash)

        // Remote has e-1 unchanged + a brand new remote entry e-2.
        val remoteEntry2 = sampleEntry("e-2", "Added on web sheet")
        val remoteWorkbook = WorkbookMapper.toWorkbook(
            entries = listOf(localEntry, remoteEntry2),
            tags = emptyList(),
            deviceId = "web",
            exportIso = "2026-11-28T10:00:00Z",
        )
        fakeSettings.update(
            fakeSettings.getSettings().copy(lastRemoteChecksum = "old-checksum"),
        )

        // 1. isFileActive("sheet-1") -> active
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sheet-1","trashed":false}"""))
        // 2. readWorkbook -> returns remoteWorkbook
        server.enqueue(MockResponse().setResponseCode(200).setBody(encodeBatchGetJson(remoteWorkbook)))
        // 3. writeWorkbook (batchClear + batchUpdate) after merge
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"clearedRanges":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"totalUpdatedCells":30}"""))

        val outcome = coordinator.syncWithGoogleSheets(nowMs = 1_700_000_500_000L).getOrThrow()

        assertThat(outcome).isInstanceOf(CloudSyncOutcome.Synced::class.java)
        val synced = outcome as CloudSyncOutcome.Synced
        assertThat(synced.mergedRemoteCount).isEqualTo(1)
        assertThat(synced.pushed).isTrue()
        assertThat(fakeGateway.applyMergeCalls).isEqualTo(1)
        assertThat(fakeGateway.entries.map { it.entry.id }).containsExactly("e-1", "e-2")
        assertThat(fakeSettings.getSettings().lastBackupSuccessAtMs).isEqualTo(1_700_000_500_000L)
        assertThat(fakeSettings.getSettings().lastBackupError).isNull()
        assertThat(fakeSettings.getSettings().lastRemoteChecksum).isEqualTo(synced.meta.checksum)
    }

    @Test
    fun zipBackup_withOnlyNewReviewMarks_canStillBeRestored() = runTest {
        fakeGateway.entries = mutableListOf(sampleEntry("e-1", "Phone note"))
        fakeGateway.reviews = ReviewBackup(
            notes = listOf(NoteReviewRecord("e-1", isReviewed = true, markedAtMs = 5L, fingerprint = "open:ab")),
        )
        val zip = ByteArrayOutputStream()
        coordinator.exportZip(zip).getOrThrow()

        suspend fun preview() =
            coordinator.previewZipImport(ByteArrayInputStream(zip.toByteArray())).getOrThrow().diffPreview
        assertThat(preview().isEmpty).isTrue()

        // As after reinstalling and syncing: the same notes, but no marks.
        fakeGateway.reviews = ReviewBackup()
        assertThat(preview().reviewChangesCount).isEqualTo(1)
        assertThat(preview().isEmpty).isFalse()
    }

    @Test
    fun syncWithGoogleSheets_conflictDetected_haltsWithoutOverwritingRemote() = runTest {
        val baseEntry = sampleEntry("e-1", "Original text")
        val baseHash = WorkbookMapper.computeLocalEntrySyncHash(baseEntry)
        val localEdited = sampleEntry("e-1", "Edited on phone")
        val remoteEdited = sampleEntry("e-1", "Edited in Google Sheets")

        fakeGateway.entries = mutableListOf(localEdited)
        fakeGateway.lastSyncedHashes = mutableMapOf("e-1" to baseHash)
        fakeSettings.update(fakeSettings.getSettings().copy(lastRemoteChecksum = "base-checksum"))

        val remoteWorkbook = WorkbookMapper.toWorkbook(
            entries = listOf(remoteEdited),
            tags = emptyList(),
            deviceId = "web",
            exportIso = "2026-11-28T11:00:00Z",
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sheet-1","trashed":false}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(encodeBatchGetJson(remoteWorkbook)))

        val outcome = coordinator.syncWithGoogleSheets(nowMs = 1_700_000_600_000L).getOrThrow()

        assertThat(outcome).isInstanceOf(CloudSyncOutcome.ConflictsDetected::class.java)
        val conflict = outcome as CloudSyncOutcome.ConflictsDetected
        assertThat(conflict.diffPreview.conflicts).hasSize(1)
        assertThat(conflict.diffPreview.conflicts.single().diffKey).isEqualTo("e-1")
        assertThat(fakeGateway.applyMergeCalls).isEqualTo(0)
        assertThat(fakeSettings.getSettings().lastBackupError)
            .isEqualTo("Sync paused: 1 conflict(s) need review")
        // Only 2 HTTP calls (isFileActive + batchGet); ZERO batchClear/batchUpdate writes!
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun syncWithGoogleSheets_rowEditedByHandInSheet_isMergedAndSurvivesNextPush() = runTest {
        enqueueSheetWithHandEditedRow(
            localEntries = listOf(sampleEntry("e-1", "Original"), sampleEntry("e-2", "New phone note")),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"clearedRanges":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"totalUpdatedCells":30}"""))

        val outcome = coordinator.syncWithGoogleSheets(nowMs = 1_700_000_650_000L).getOrThrow()

        assertThat((outcome as CloudSyncOutcome.Synced).mergedRemoteCount).isEqualTo(1)
        assertThat(fakeGateway.entries.map { it.entry.bodyRaw })
            .containsExactly("Edited by hand", "New phone note")
        repeat(3) { server.takeRequest() }
        val pushedBody = server.takeRequest().body.readUtf8()
        assertThat(pushedBody).contains("Edited by hand")
        assertThat(pushedBody).contains("New phone note")
    }

    @Test
    fun syncWithGoogleSheets_rowEditedByHandAndOnPhone_haltsAsConflict() = runTest {
        enqueueSheetWithHandEditedRow(localEntries = listOf(sampleEntry("e-1", "Edited on phone")))

        val outcome = coordinator.syncWithGoogleSheets(nowMs = 1_700_000_660_000L).getOrThrow()

        assertThat(outcome).isInstanceOf(CloudSyncOutcome.ConflictsDetected::class.java)
        assertThat(server.requestCount).isEqualTo(2)
    }

    /**
     * Last sync pushed e-1 as "Original"; since then someone retyped its body in Google Sheets, which
     * leaves the SyncMeta checksum cell as the app wrote it.
     */
    private fun enqueueSheetWithHandEditedRow(localEntries: List<EntryWithDetails>) {
        val original = sampleEntry("e-1", "Original")
        val pushed = WorkbookMapper.toWorkbook(
            entries = listOf(original),
            tags = emptyList(),
            deviceId = "dev-phone",
            exportIso = "2026-11-28T09:00:00Z",
        )
        fakeGateway.entries = localEntries.toMutableList()
        fakeGateway.lastSyncedHashes =
            mutableMapOf("e-1" to WorkbookMapper.computeLocalEntrySyncHash(original))
        fakeSettings.update(
            fakeSettings.getSettingsNow().copy(lastRemoteChecksum = pushed.meta.checksum),
        )
        val handEdited = pushed.copy(
            entries = pushed.entries.map { it.copy(bodyRaw = "Edited by hand") },
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sheet-1","trashed":false}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(encodeBatchGetJson(handEdited)))
    }

    @Test
    fun syncWithGoogleSheets_upToDate_skipsWriteCalls() = runTest {
        val localEntry = sampleEntry("e-1", "Unchanged note")
        val localHash = WorkbookMapper.computeLocalEntrySyncHash(localEntry)
        val workbook = WorkbookMapper.toWorkbook(
            entries = listOf(localEntry),
            tags = emptyList(),
            deviceId = "dev-phone",
            exportIso = "2026-11-28T09:00:00Z",
        )
        fakeGateway.entries = mutableListOf(localEntry)
        fakeGateway.lastSyncedHashes = mutableMapOf("e-1" to localHash)
        fakeSettings.update(
            fakeSettings.getSettings().copy(
                lastExportIso = "2026-11-28T09:00:00Z",
                lastRemoteChecksum = workbook.meta.checksum,
            ),
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sheet-1","trashed":false}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(encodeBatchGetJson(workbook)))

        val outcome = coordinator.syncWithGoogleSheets(nowMs = 1_700_000_700_000L).getOrThrow()

        assertThat(outcome).isEqualTo(CloudSyncOutcome.UpToDate("2026-11-28T09:00:00Z"))
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(fakeSettings.getSettings().lastBackupSuccessAtMs).isEqualTo(1_700_000_700_000L)
        assertThat(fakeSettings.getSettings().lastBackupError).isNull()
    }

    @Test
    fun syncWithGoogleSheets_http401TriggersSingleTokenRefreshRetry() = runTest {
        val localEntry = sampleEntry("e-1", "Retry note")
        val localHash = WorkbookMapper.computeLocalEntrySyncHash(localEntry)
        val workbook = WorkbookMapper.toWorkbook(
            entries = listOf(localEntry),
            tags = emptyList(),
            deviceId = "dev-phone",
            exportIso = "2026-11-28T09:00:00Z",
        )
        fakeGateway.entries = mutableListOf(localEntry)
        fakeGateway.lastSyncedHashes = mutableMapOf("e-1" to localHash)
        fakeSettings.update(
            fakeSettings.getSettings().copy(
                lastExportIso = "2026-11-28T09:00:00Z",
                lastRemoteChecksum = workbook.meta.checksum,
            ),
        )

        // First call returns 401 -> coordinator invalidates token and retries with refreshed token!
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"token expired"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"sheet-1","trashed":false}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(encodeBatchGetJson(workbook)))

        val outcome = coordinator.syncWithGoogleSheets(nowMs = 1_700_000_800_000L).getOrThrow()
        assertThat(outcome).isInstanceOf(CloudSyncOutcome.UpToDate::class.java)
        assertThat(fakeAuth.invalidateCount).isEqualTo(1)

        val req1 = server.takeRequest()
        assertThat(req1.getHeader("Authorization")).isEqualTo("Bearer token-v1")
        val req2 = server.takeRequest()
        assertThat(req2.getHeader("Authorization")).isEqualTo("Bearer token-v2")
    }

    @Test
    fun linkAndUnlinkSpreadsheet_parsesFullUrlAndRawId() = runTest {
        val fromUrl = coordinator.linkSpreadsheetId(
            "https://docs.google.com/spreadsheets/d/1AbC_dEf-9876543210/edit#gid=0",
        ).getOrThrow()
        assertThat(fromUrl).isEqualTo("1AbC_dEf-9876543210")
        assertThat(fakeSettings.getSettings().linkedSpreadsheetId).isEqualTo("1AbC_dEf-9876543210")
        assertThat(fakeSettings.getSettings().lastRemoteChecksum).isNull()

        val fromRaw = coordinator.linkSpreadsheetId("  sheet_raw_42  ").getOrThrow()
        assertThat(fromRaw).isEqualTo("sheet_raw_42")
        assertThat(fakeSettings.getSettings().linkedSpreadsheetId).isEqualTo("sheet_raw_42")

        val invalid = coordinator.linkSpreadsheetId("https://example.com/not-a-sheet")
        assertThat(invalid.isFailure).isTrue()

        coordinator.unlinkSpreadsheet()
        assertThat(fakeSettings.getSettings().linkedSpreadsheetId).isNull()
        assertThat(fakeSettings.getSettings().linkedMediaFolderId).isNull()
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
                ValueRangeDto(
                    range = "'Entries'!A1:Q10",
                    values = WorkbookMapper.entriesToTableRows(workbook.entries),
                ),
                ValueRangeDto(
                    range = "'TagTree'!A1:F10",
                    values = WorkbookMapper.tagsToTableRows(workbook.tags),
                ),
                ValueRangeDto(
                    range = "'SyncMeta'!A1:G5",
                    values = WorkbookMapper.metaToTableRows(workbook.meta),
                ),
            ),
        )
        return json.encodeToString(dto)
    }

    @Serializable
    private data class BatchGetDto(val valueRanges: List<ValueRangeDto>)

    @Serializable
    private data class ValueRangeDto(val range: String, val values: List<List<String>>)

    private class FakeGoogleAuthProvider : GoogleAuthProvider {
        private var version = 1
        var invalidateCount = 0
        override fun isConfigured(): Boolean = true
        override fun observeAuthState(): Flow<GoogleAuthState> =
            MutableStateFlow(GoogleAuthState.Connected("user@example.com"))

        override suspend fun getAccessToken(): Result<String> = Result.success("token-v$version")
        override suspend fun signOut() = Unit
        override suspend fun invalidateAccessToken() {
            invalidateCount++
            version++
        }
    }

    private class FakeBackupDataGateway : BackupDataGateway {
        var entries: MutableList<EntryWithDetails> = mutableListOf()
        var tags: MutableList<Tag> = mutableListOf()
        var lastSyncedHashes: MutableMap<String, String> = mutableMapOf()
        var applyMergeCalls: Int = 0
        var reviews: ReviewBackup = ReviewBackup()

        override suspend fun exportReviews(): ReviewBackup = reviews

        override suspend fun exportSnapshot(): Pair<List<EntryWithDetails>, List<Tag>> =
            entries.toList() to tags.toList()

        override suspend fun getLastSyncedContentHashes(): Map<String, String> =
            lastSyncedHashes.toMap()

        override suspend fun markSynced(
            entryHashes: Map<String, String>,
            driveFileIdsByAttachmentId: Map<String, String>,
        ) {
            lastSyncedHashes = entryHashes.toMutableMap()
        }

        override suspend fun applyMergeRestore(
            diff: SyncDiffPreview,
            resolutions: Map<String, ConflictResolution>,
            downloadedMedia: Map<String, PendingAttachment>,
        ) {
            applyMergeCalls++
            for (item in diff.editedItems) {
                val row = item.remoteRow ?: continue
                entries.replaceAll {
                    if (it.entry.id == row.entryId) it.copy(entry = it.entry.copy(bodyRaw = row.bodyRaw)) else it
                }
            }
            for (item in diff.newItems) {
                val row: SheetEntryRow = item.remoteRow ?: continue
                entries += EntryWithDetails(
                    entry = Entry(
                        id = row.entryId.ifBlank { item.diffKey },
                        createdAtMs = WorkbookMapper.parseIsoToEpochMs(row.createdAtIso, row.zoneId)
                            ?: 1_700_000_000_000L,
                        zoneId = row.zoneId.ifBlank { "UTC" },
                        localDate = "2023-11-14",
                        isoWeek = "2023-W46",
                        bodyRaw = row.bodyRaw,
                        bodyPlain = row.bodyRaw,
                        contentHash = WorkbookMapper.computeRemoteRowContentHash(row),
                    ),
                    tags = emptyList(),
                    bookmarks = emptyList(),
                    attachments = emptyList(),
                )
            }
        }
    }

    private class FakeSyncSettingsRepository(initial: UserSettings) : SettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<UserSettings> = state
        override suspend fun getSettings(): UserSettings = state.value
        fun getSettingsNow(): UserSettings = state.value
        fun update(newSettings: UserSettings) {
            state.value = newSettings
        }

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

    private class NoOpMediaStorage : MediaStorage {
        override fun resolveFilePath(localFilename: String): String = localFilename
        override suspend fun writeVerifiedBytes(
            uuid: String,
            mimeType: String,
            bytes: ByteArray,
        ): PendingAttachment = error("unused")

        override suspend fun readBytes(localFilename: String): ByteArray? = null
        override suspend fun findBySha256(sha256: String): String? = null
    }
}
