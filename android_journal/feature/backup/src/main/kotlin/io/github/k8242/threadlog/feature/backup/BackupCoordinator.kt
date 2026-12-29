// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import io.github.k8242.threadlog.core.model.BackupFormat
import io.github.k8242.threadlog.core.model.BackupWorkbook
import io.github.k8242.threadlog.core.model.CloudSyncOutcome
import io.github.k8242.threadlog.core.model.ConflictResolution
import io.github.k8242.threadlog.core.model.SyncDiffPreview
import io.github.k8242.threadlog.core.model.SyncMetaRecord
import io.github.k8242.threadlog.core.model.contract.BackupDataGateway
import io.github.k8242.threadlog.core.model.contract.GoogleAuthProvider
import io.github.k8242.threadlog.core.model.contract.MediaStorage
import io.github.k8242.threadlog.core.model.contract.PendingAttachment
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import io.github.k8242.threadlog.core.parser.UuidV7
import io.github.k8242.threadlog.feature.backup.cloud.GoogleApiUnauthorizedException
import io.github.k8242.threadlog.feature.backup.cloud.GoogleDriveClient
import io.github.k8242.threadlog.feature.backup.cloud.GoogleSheetsClient
import io.github.k8242.threadlog.feature.backup.codec.CsvBackupCodec
import io.github.k8242.threadlog.feature.backup.codec.XlsxBackupCodec
import io.github.k8242.threadlog.feature.backup.codec.ZipJsonMediaCodec
import io.github.k8242.threadlog.feature.backup.sync.SyncDiffEngine
import io.github.k8242.threadlog.feature.backup.sync.WorkbookMapper
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Staged dry-run import session holding the mandatory [SyncDiffPreview] and any locally staged
 * media attachments extracted from an offline `.zip` archive.
 */
data class BackupImportSession(
    val diffPreview: SyncDiffPreview,
    val stagedMedia: Map<String, PendingAttachment> = emptyMap(),
)

/**
 * Orchestrates offline SAF exports/imports (CSV, XLSX, JSON+Media `.zip`), optional Google Sheets
 * & Drive sync, mandatory dry-run diff previews, and transactional merge restores.
 */
@Singleton
class BackupCoordinator @Inject constructor(
    private val backupDataGateway: BackupDataGateway,
    private val settingsRepository: SettingsRepository,
    private val mediaStorage: MediaStorage,
    private val syncDiffEngine: SyncDiffEngine,
    private val csvBackupCodec: CsvBackupCodec,
    private val xlsxBackupCodec: XlsxBackupCodec,
    private val zipJsonMediaCodec: ZipJsonMediaCodec,
    private val googleAuthProvider: GoogleAuthProvider,
    private val googleSheetsClient: GoogleSheetsClient,
    private val googleDriveClient: GoogleDriveClient,
) {

    // ---- Offline Exports (Zero Cloud Setup) ----

    suspend fun exportCsv(outputStream: OutputStream): Result<SyncMetaRecord> = runCatching {
        val settings = settingsRepository.getSettings()
        val (entries, tags) = backupDataGateway.exportSnapshot()
        val workbook = WorkbookMapper.toWorkbook(
            entries = entries,
            tags = tags,
            deviceId = settings.deviceId,
        )
        withContext(Dispatchers.IO) {
            csvBackupCodec.write(workbook, outputStream)
        }
        settingsRepository.updateSyncLinks(
            spreadsheetId = settings.linkedSpreadsheetId,
            mediaFolderId = settings.linkedMediaFolderId,
            lastExportIso = workbook.meta.lastExportIso,
        )
        workbook.meta
    }

    suspend fun exportXlsx(outputStream: OutputStream): Result<SyncMetaRecord> = runCatching {
        val settings = settingsRepository.getSettings()
        val (entries, tags) = backupDataGateway.exportSnapshot()
        val workbook = WorkbookMapper.toWorkbook(
            entries = entries,
            tags = tags,
            deviceId = settings.deviceId,
        )
        withContext(Dispatchers.IO) {
            xlsxBackupCodec.write(workbook, outputStream)
        }
        settingsRepository.updateSyncLinks(
            spreadsheetId = settings.linkedSpreadsheetId,
            mediaFolderId = settings.linkedMediaFolderId,
            lastExportIso = workbook.meta.lastExportIso,
        )
        workbook.meta
    }

    suspend fun exportZip(outputStream: OutputStream): Result<SyncMetaRecord> = runCatching {
        val settings = settingsRepository.getSettings()
        val (entries, tags) = backupDataGateway.exportSnapshot()
        val workbook = WorkbookMapper.toWorkbook(
            entries = entries,
            tags = tags,
            deviceId = settings.deviceId,
        ).copy(reviews = backupDataGateway.exportReviews())
        withContext(Dispatchers.IO) {
            zipJsonMediaCodec.write(
                workbook = workbook,
                entries = entries,
                mediaStorage = mediaStorage,
                outputStream = outputStream,
            )
        }
        settingsRepository.updateSyncLinks(
            spreadsheetId = settings.linkedSpreadsheetId,
            mediaFolderId = settings.linkedMediaFolderId,
            lastExportIso = workbook.meta.lastExportIso,
        )
        workbook.meta
    }

    // ---- Offline Dry-Run Import Previews ----

    suspend fun previewCsvImport(inputStream: InputStream): Result<BackupImportSession> = runCatching {
        val remoteWorkbook = withContext(Dispatchers.IO) {
            csvBackupCodec.read(inputStream)
        }
        val diff = buildDiffPreview(
            sourceFormat = BackupFormat.CSV,
            remoteWorkbook = remoteWorkbook,
            extraPresentMediaSha256 = emptySet(),
        )
        BackupImportSession(diffPreview = diff)
    }

    suspend fun previewXlsxImport(inputStream: InputStream): Result<BackupImportSession> = runCatching {
        val remoteWorkbook = withContext(Dispatchers.IO) {
            xlsxBackupCodec.read(inputStream)
        }
        val diff = buildDiffPreview(
            sourceFormat = BackupFormat.XLSX,
            remoteWorkbook = remoteWorkbook,
            extraPresentMediaSha256 = emptySet(),
        )
        BackupImportSession(diffPreview = diff)
    }

    suspend fun previewZipImport(inputStream: InputStream): Result<BackupImportSession> = runCatching {
        val payload = withContext(Dispatchers.IO) {
            zipJsonMediaCodec.read(inputStream = inputStream, mediaStorage = mediaStorage)
        }
        val stagedSha256s = payload.extractedMedia.values
            .map { it.sha256.lowercase(Locale.ROOT) }
            .toSet()
        val diff = buildDiffPreview(
            sourceFormat = BackupFormat.ZIP_JSON_MEDIA,
            remoteWorkbook = payload.workbook,
            extraPresentMediaSha256 = stagedSha256s,
        )
        BackupImportSession(
            diffPreview = diff,
            stagedMedia = payload.extractedMedia,
        )
    }

    // ---- Optional Cloud Sync (Google Sheets + Drive) ----

    suspend fun pushToGoogleSheets(
        nowMs: Long = System.currentTimeMillis(),
    ): Result<SyncMetaRecord> = runCatching {
        val settings = settingsRepository.getSettings()
        val spreadsheetId = withFreshTokenRetry { accessToken ->
            resolveActiveSpreadsheetId(accessToken, settings.linkedSpreadsheetId)
                ?: googleSheetsClient.createWorkbookSpreadsheet(accessToken).getOrThrow()
        }
        pushLocalSnapshotToSpreadsheet(
            spreadsheetId = spreadsheetId,
            existingMediaFolderId = settings.linkedMediaFolderId,
            deviceId = settings.deviceId,
            nowMs = nowMs,
        )
    }

    suspend fun syncWithGoogleSheets(
        nowMs: Long = System.currentTimeMillis(),
    ): Result<CloudSyncOutcome> = runCatching {
        val settings = settingsRepository.getSettings()

        // 1. Resolve active spreadsheetId (linked if active -> discover existing -> create new).
        val existingSpreadsheetId = withFreshTokenRetry { accessToken ->
            resolveActiveSpreadsheetId(accessToken, settings.linkedSpreadsheetId)
        }
        if (existingSpreadsheetId == null) {
            val createdSpreadsheetId = withFreshTokenRetry { accessToken ->
                googleSheetsClient.createWorkbookSpreadsheet(accessToken).getOrThrow()
            }
            val pushedMeta = pushLocalSnapshotToSpreadsheet(
                spreadsheetId = createdSpreadsheetId,
                existingMediaFolderId = settings.linkedMediaFolderId,
                deviceId = settings.deviceId,
                nowMs = nowMs,
            )
            return@runCatching CloudSyncOutcome.Synced(
                meta = pushedMeta,
                mergedRemoteCount = 0,
                pushed = true,
            )
        }

        // 2. Read remote workbook.
        val remoteWorkbook = withFreshTokenRetry { accessToken ->
            googleSheetsClient.readWorkbook(
                accessToken = accessToken,
                spreadsheetId = existingSpreadsheetId,
            ).getOrThrow()
        }

        // 3. Compute 3-way diff.
        val diff = buildDiffPreview(
            sourceFormat = BackupFormat.GOOGLE_SHEETS,
            remoteWorkbook = remoteWorkbook,
            extraPresentMediaSha256 = emptySet(),
        )

        // 4. Detect remote changes safely before any push. Compare the sheet's actual contents, not
        // its stored SyncMeta checksum, so rows edited by hand in Google Sheets are noticed.
        val remoteChecksum = WorkbookMapper.computeContentChecksum(remoteWorkbook)
        val remoteDiffCount = diff.newItems.size +
            diff.editedItems.size +
            diff.deletedItems.size +
            diff.conflicts.size
        val remoteChanged = (remoteWorkbook.entries.isNotEmpty() || remoteWorkbook.tags.isNotEmpty()) &&
            remoteChecksum != settings.lastRemoteChecksum &&
            !diff.isEmpty

        if (remoteChanged && diff.hasConflicts) {
            if (existingSpreadsheetId != settings.linkedSpreadsheetId) {
                settingsRepository.updateSyncLinks(
                    spreadsheetId = existingSpreadsheetId,
                    mediaFolderId = settings.linkedMediaFolderId,
                    lastExportIso = settings.lastExportIso,
                )
            }
            settingsRepository.setLastBackupError(
                "Sync paused: ${diff.conflicts.size} conflict(s) need review",
            )
            return@runCatching CloudSyncOutcome.ConflictsDetected(diffPreview = diff)
        }

        if (remoteChanged && !diff.hasConflicts) {
            applyApprovedRestore(
                diff = diff,
                resolutions = emptyMap(),
            ).getOrThrow()
            val pushedMeta = pushLocalSnapshotToSpreadsheet(
                spreadsheetId = existingSpreadsheetId,
                existingMediaFolderId = settings.linkedMediaFolderId,
                deviceId = settings.deviceId,
                nowMs = nowMs,
            )
            return@runCatching CloudSyncOutcome.Synced(
                meta = pushedMeta,
                mergedRemoteCount = remoteDiffCount,
                pushed = true,
            )
        }

        // 5. Remote did not change (or sheet is empty): push only if local snapshot changed.
        val (localEntries, _) = backupDataGateway.exportSnapshot()
        val lastSyncedHashes = backupDataGateway.getLastSyncedContentHashes()
        val hasLocalEntryChanges = localEntries.any { details ->
            lastSyncedHashes[details.entry.id] != WorkbookMapper.computeLocalEntrySyncHash(details)
        } || lastSyncedHashes.keys.any { syncedId ->
            localEntries.none { it.entry.id == syncedId }
        }
        val hasUnuploadedMedia = localEntries.any { details ->
            details.attachments.any { it.driveFileId.isNullOrBlank() }
        }
        val needsPush = (remoteWorkbook.entries.isEmpty() && localEntries.isNotEmpty()) ||
            settings.lastRemoteChecksum != remoteChecksum ||
            hasLocalEntryChanges ||
            hasUnuploadedMedia

        if (!needsPush) {
            val effectiveLastExportIso = settings.lastExportIso
                ?: remoteWorkbook.meta.lastExportIso.ifBlank { null }
            settingsRepository.updateSyncState(
                spreadsheetId = existingSpreadsheetId,
                mediaFolderId = settings.linkedMediaFolderId,
                lastExportIso = effectiveLastExportIso,
                lastRemoteChecksum = remoteChecksum,
                lastBackupSuccessAtMs = nowMs,
                lastBackupError = null,
            )
            return@runCatching CloudSyncOutcome.UpToDate(lastExportIso = effectiveLastExportIso)
        }

        val pushedMeta = pushLocalSnapshotToSpreadsheet(
            spreadsheetId = existingSpreadsheetId,
            existingMediaFolderId = settings.linkedMediaFolderId,
            deviceId = settings.deviceId,
            nowMs = nowMs,
        )
        CloudSyncOutcome.Synced(
            meta = pushedMeta,
            mergedRemoteCount = 0,
            pushed = true,
        )
    }

    suspend fun previewGoogleSheetsPull(): Result<SyncDiffPreview> = runCatching {
        val settings = settingsRepository.getSettings()
        val spreadsheetId = withFreshTokenRetry { accessToken ->
            resolveActiveSpreadsheetId(accessToken, settings.linkedSpreadsheetId)
        } ?: throw IllegalStateException("No linked Google Sheet found. Push or link a backup first.")

        val remoteWorkbook = withFreshTokenRetry { accessToken ->
            googleSheetsClient.readWorkbook(
                accessToken = accessToken,
                spreadsheetId = spreadsheetId,
            ).getOrThrow()
        }

        buildDiffPreview(
            sourceFormat = BackupFormat.GOOGLE_SHEETS,
            remoteWorkbook = remoteWorkbook,
            extraPresentMediaSha256 = emptySet(),
        )
    }

    suspend fun linkSpreadsheetId(rawInput: String): Result<String> = runCatching {
        val parsedId = parseSpreadsheetId(rawInput)
            ?: throw IllegalArgumentException(
                "Enter a valid Google Sheet ID or https://docs.google.com/spreadsheets/d/... URL.",
            )
        val settings = settingsRepository.getSettings()
        settingsRepository.updateSyncState(
            spreadsheetId = parsedId,
            mediaFolderId = settings.linkedMediaFolderId,
            lastExportIso = settings.lastExportIso,
            lastRemoteChecksum = null,
            lastBackupSuccessAtMs = settings.lastBackupSuccessAtMs,
            lastBackupError = null,
        )
        parsedId
    }

    suspend fun unlinkSpreadsheet() {
        val settings = settingsRepository.getSettings()
        settingsRepository.updateSyncState(
            spreadsheetId = null,
            mediaFolderId = null,
            lastExportIso = settings.lastExportIso,
            lastRemoteChecksum = null,
            lastBackupSuccessAtMs = settings.lastBackupSuccessAtMs,
            lastBackupError = null,
        )
    }

    // ---- Transactional User-Approved Merge Restore ----

    suspend fun applyApprovedRestore(
        diff: SyncDiffPreview,
        resolutions: Map<String, ConflictResolution>,
        extractedOrDownloadedMedia: Map<String, PendingAttachment> = emptyMap(),
    ): Result<Unit> = runCatching {
        val mergedMedia = LinkedHashMap<String, PendingAttachment>(extractedOrDownloadedMedia)

        // For Google Sheets restores, fetch any missing media attachments from Drive before merging.
        if (diff.sourceFormat == BackupFormat.GOOGLE_SHEETS && diff.missingMediaIds.isNotEmpty()) {
            for (rawToken in diff.missingMediaIds) {
                val tokenRef = WorkbookMapper.parseMediaToken(rawToken) ?: continue
                if (tokenRef.isLocalPath || tokenRef.primaryId.isBlank()) continue
                if (tokenRef.sha256.isNotEmpty() && tokenRef.sha256 in mergedMedia) continue

                val bytes = runCatching {
                    withFreshTokenRetry { accessToken ->
                        googleDriveClient.downloadMediaFile(
                            accessToken = accessToken,
                            driveFileId = tokenRef.primaryId,
                        ).getOrThrow()
                    }
                }.getOrNull() ?: continue

                val mimeType = normalizeSupportedMimeType(tokenRef.mimeType)
                val pending = runCatching {
                    mediaStorage.writeVerifiedBytes(
                        uuid = UuidV7.generate(),
                        mimeType = mimeType,
                        bytes = bytes,
                    )
                }.getOrNull() ?: continue

                mergedMedia[tokenRef.rawToken] = pending
                mergedMedia[tokenRef.primaryId] = pending
                mergedMedia[pending.sha256] = pending
                if (tokenRef.sha256.isNotEmpty()) {
                    mergedMedia[tokenRef.sha256] = pending
                }
            }
        }

        backupDataGateway.applyMergeRestore(
            diff = diff,
            resolutions = resolutions,
            downloadedMedia = mergedMedia,
        )
    }

    private suspend fun <T> withFreshTokenRetry(block: suspend (accessToken: String) -> T): T {
        val token = googleAuthProvider.getAccessToken().getOrThrow()
        return try {
            block(token)
        } catch (_: GoogleApiUnauthorizedException) {
            googleAuthProvider.invalidateAccessToken()
            val refreshedToken = googleAuthProvider.getAccessToken().getOrThrow()
            block(refreshedToken)
        }
    }

    private suspend fun resolveActiveSpreadsheetId(
        accessToken: String,
        linkedSpreadsheetId: String?,
    ): String? {
        val trimmedLinked = linkedSpreadsheetId?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedLinked != null) {
            val active = googleDriveClient.isFileActive(accessToken, trimmedLinked).getOrThrow()
            if (active) {
                return trimmedLinked
            }
        }
        return googleDriveClient.findExistingSpreadsheet(accessToken).getOrThrow()
    }

    private suspend fun pushLocalSnapshotToSpreadsheet(
        spreadsheetId: String,
        existingMediaFolderId: String?,
        deviceId: String,
        nowMs: Long,
    ): SyncMetaRecord {
        val (entries, tags) = backupDataGateway.exportSnapshot()
        val unuploadedAttachments = entries
            .flatMap { it.attachments }
            .filter { it.driveFileId.isNullOrBlank() }

        var mediaFolderId = existingMediaFolderId?.takeIf { it.isNotBlank() }
        val uploadedDriveIdsByAttachmentId = LinkedHashMap<String, String>()

        if (unuploadedAttachments.isNotEmpty()) {
            mediaFolderId = withFreshTokenRetry { accessToken ->
                googleDriveClient.ensureMediaFolder(
                    accessToken = accessToken,
                    existingFolderId = mediaFolderId,
                ).getOrThrow()
            }

            val driveIdBySha256 = LinkedHashMap<String, String>()
            for (attachment in unuploadedAttachments) {
                val existingDriveIdForSha = driveIdBySha256[attachment.sha256]
                if (existingDriveIdForSha != null) {
                    uploadedDriveIdsByAttachmentId[attachment.id] = existingDriveIdForSha
                    continue
                }
                val bytes = mediaStorage.readBytes(attachment.localFilename) ?: continue
                val filename = attachment.localFilename.substringAfterLast('/')
                val folderId = mediaFolderId
                val driveFileId = withFreshTokenRetry { accessToken ->
                    googleDriveClient.uploadMediaFile(
                        accessToken = accessToken,
                        folderId = folderId,
                        filename = filename,
                        mimeType = attachment.mimeType,
                        bytes = bytes,
                    ).getOrThrow()
                }
                driveIdBySha256[attachment.sha256] = driveFileId
                uploadedDriveIdsByAttachmentId[attachment.id] = driveFileId
            }
        }

        val entriesWithDriveIds = if (uploadedDriveIdsByAttachmentId.isEmpty()) {
            entries
        } else {
            entries.map { details ->
                val updatedAttachments = details.attachments.map { att ->
                    val newDriveId = uploadedDriveIdsByAttachmentId[att.id]
                    if (newDriveId != null) att.copy(driveFileId = newDriveId) else att
                }
                details.copy(attachments = updatedAttachments)
            }
        }

        val workbook = WorkbookMapper.toWorkbook(
            entries = entriesWithDriveIds,
            tags = tags,
            deviceId = deviceId,
        )

        withFreshTokenRetry { accessToken ->
            googleSheetsClient.writeWorkbook(
                accessToken = accessToken,
                spreadsheetId = spreadsheetId,
                workbook = workbook,
            ).getOrThrow()
        }

        val entryHashes = entriesWithDriveIds.associate { details ->
            details.entry.id to WorkbookMapper.computeLocalEntrySyncHash(details)
        }
        backupDataGateway.markSynced(
            entryHashes = entryHashes,
            driveFileIdsByAttachmentId = uploadedDriveIdsByAttachmentId,
        )
        settingsRepository.updateSyncState(
            spreadsheetId = spreadsheetId,
            mediaFolderId = mediaFolderId,
            lastExportIso = workbook.meta.lastExportIso,
            lastRemoteChecksum = WorkbookMapper.computeContentChecksum(workbook),
            lastBackupSuccessAtMs = nowMs,
            lastBackupError = null,
        )

        return workbook.meta
    }

    private suspend fun buildDiffPreview(
        sourceFormat: BackupFormat,
        remoteWorkbook: BackupWorkbook,
        extraPresentMediaSha256: Set<String>,
    ): SyncDiffPreview {
        val (localEntries, localTags) = backupDataGateway.exportSnapshot()
        val lastSyncedHashes = backupDataGateway.getLastSyncedContentHashes()

        val existingMediaSha256s = HashSet<String>(extraPresentMediaSha256)
        val remoteSha256s = remoteWorkbook.entries
            .asSequence()
            .filter { !it.deleted }
            .flatMap { it.mediaDriveIds.asSequence() }
            .mapNotNull { WorkbookMapper.parseMediaToken(it)?.sha256 }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

        for (sha in remoteSha256s) {
            if (sha !in existingMediaSha256s && mediaStorage.findBySha256(sha) != null) {
                existingMediaSha256s += sha
            }
        }

        return syncDiffEngine.computeDiff(
            sourceFormat = sourceFormat,
            localEntries = localEntries,
            localTags = localTags,
            lastSyncedHashes = lastSyncedHashes,
            remoteWorkbook = remoteWorkbook,
            localMediaExistsBySha256 = existingMediaSha256s,
        ).copy(reviewChangesCount = countReviewChanges(remoteWorkbook))
    }

    /** Counts the marks a restore would take, so a backup that only adds marks can still be applied. */
    private suspend fun countReviewChanges(remoteWorkbook: BackupWorkbook): Int {
        val remote = remoteWorkbook.reviews
        if (remote.notes.isEmpty() && remote.weeks.isEmpty()) return 0
        val local = backupDataGateway.exportReviews()
        val localNoteTimes = local.notes.associate { it.entryId to it.markedAtMs }
        val localWeekTimes = local.weeks.associate { it.weekStart to it.markedAtMs }
        return remote.notes.count { it.markedAtMs > (localNoteTimes[it.entryId] ?: Long.MIN_VALUE) } +
            remote.weeks.count { it.markedAtMs > (localWeekTimes[it.weekStart] ?: Long.MIN_VALUE) }
    }

    private fun normalizeSupportedMimeType(mimeType: String?): String =
        when (mimeType?.trim()?.lowercase(Locale.ROOT)) {
            "image/jpeg", "image/jpg" -> "image/jpeg"
            else -> "image/webp"
        }

    companion object {
        private val SPREADSHEET_URL_REGEX = Regex("""/spreadsheets/d/([a-zA-Z0-9_-]+)""")
        private val RAW_SPREADSHEET_ID_REGEX = Regex("""^[a-zA-Z0-9_-]+$""")

        fun parseSpreadsheetId(rawInput: String): String? {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return null
            val urlMatch = SPREADSHEET_URL_REGEX.find(trimmed)
            if (urlMatch != null) {
                return urlMatch.groupValues[1].takeIf { it.isNotBlank() }
            }
            return trimmed.takeIf { RAW_SPREADSHEET_ID_REGEX.matches(it) }
        }
    }
}
