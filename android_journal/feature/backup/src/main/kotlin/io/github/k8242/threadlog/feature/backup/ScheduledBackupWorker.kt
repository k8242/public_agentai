// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.CloudSyncOutcome
import io.github.k8242.threadlog.core.model.contract.GoogleAuthProvider
import io.github.k8242.threadlog.core.model.contract.GoogleAuthState
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/**
 * Pure adaptive cadence gating function determining whether [ScheduledBackupWorker] should
 * run a cloud sync at [nowMs].
 */
internal fun shouldRunBackupNow(
    cadence: BackupCadence,
    isInForeground: Boolean,
    lastUserActivityAtMs: Long,
    lastBackupSuccessAtMs: Long,
    nowMs: Long,
): Boolean = when (cadence) {
    BackupCadence.OFF -> false
    BackupCadence.SMART -> {
        if (lastBackupSuccessAtMs <= 0L) {
            true
        } else {
            val isActive = isInForeground ||
                (lastUserActivityAtMs > 0L && (nowMs - lastUserActivityAtMs) <= ScheduledBackupWorker.ACTIVE_WINDOW_MS)
            val minIntervalMs = if (isActive) {
                ScheduledBackupWorker.ACTIVE_MIN_INTERVAL_MS
            } else {
                ScheduledBackupWorker.IDLE_MIN_INTERVAL_MS
            }
            (nowMs - lastBackupSuccessAtMs) >= minIntervalMs
        }
    }

    BackupCadence.DAILY -> {
        lastBackupSuccessAtMs <= 0L ||
            (nowMs - lastBackupSuccessAtMs) >= ScheduledBackupWorker.IDLE_MIN_INTERVAL_MS
    }

    BackupCadence.WEEKLY -> {
        lastBackupSuccessAtMs <= 0L ||
            (nowMs - lastBackupSuccessAtMs) >= ScheduledBackupWorker.WEEKLY_MIN_INTERVAL_MS
    }
}

/**
 * Periodic & catch-up WorkManager worker performing safe 2-way Google Sheets & Drive sync.
 *
 * Exits cleanly with [Result.success] when cloud sync is unconfigured, signed out,
 * scheduled cadence is [BackupCadence.OFF], cadence interval has not elapsed, or when
 * sync conflicts are detected (so user review is preserved without overwriting remote edits).
 */
@HiltWorker
class ScheduledBackupWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val googleAuthProvider: GoogleAuthProvider,
    private val settingsRepository: SettingsRepository,
    private val backupCoordinator: BackupCoordinator,
    private val appActivityState: AppActivityState = AppActivityState(),
) : CoroutineWorker(appContext, workerParams) {

    internal var clock: () -> Long = { System.currentTimeMillis() }

    override suspend fun doWork(): Result {
        val settings = settingsRepository.getSettings()
        if (settings.scheduledBackupCadence == BackupCadence.OFF) {
            return Result.success()
        }

        val currentAuth = googleAuthProvider.observeAuthState().first()
        if (!googleAuthProvider.isConfigured() || currentAuth !is GoogleAuthState.Connected) {
            return Result.success()
        }

        val nowMs = clock()
        if (
            !shouldRunBackupNow(
                cadence = settings.scheduledBackupCadence,
                isInForeground = appActivityState.isInForeground,
                lastUserActivityAtMs = settings.lastUserActivityAtMs,
                lastBackupSuccessAtMs = settings.lastBackupSuccessAtMs,
                nowMs = nowMs,
            )
        ) {
            return Result.success()
        }

        val syncResult = backupCoordinator.syncWithGoogleSheets(nowMs = nowMs)
        return syncResult.fold(
            onSuccess = { outcome ->
                when (outcome) {
                    is CloudSyncOutcome.Synced,
                    is CloudSyncOutcome.UpToDate,
                    is CloudSyncOutcome.ConflictsDetected,
                    -> Result.success()
                }
            },
            onFailure = { err ->
                settingsRepository.setLastBackupError(err.message ?: "Cloud sync failed")
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            },
        )
    }

    companion object {
        const val ACTIVE_WINDOW_MS: Long = 2L * 60L * 60L * 1000L
        const val ACTIVE_MIN_INTERVAL_MS: Long = 55L * 60L * 1000L
        const val IDLE_MIN_INTERVAL_MS: Long = 23L * 60L * 60L * 1000L
        const val WEEKLY_MIN_INTERVAL_MS: Long = (7L * 24L - 1L) * 60L * 60L * 1000L
        const val MAX_RETRY_ATTEMPTS: Int = 3
    }
}
