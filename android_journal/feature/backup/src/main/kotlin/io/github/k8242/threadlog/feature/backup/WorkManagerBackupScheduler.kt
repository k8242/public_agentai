// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.contract.BackupScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WorkManager-backed [BackupScheduler] managing the unique periodic work
 * `"threadlog_scheduled_backup"` for [BackupCadence.OFF], [BackupCadence.SMART],
 * [BackupCadence.DAILY], and [BackupCadence.WEEKLY], plus foreground activity tracking
 * and immediate one-time catch-up syncs.
 */
@Singleton
class WorkManagerBackupScheduler internal constructor(
    private val workManager: WorkManager,
    private val appActivityState: AppActivityState = AppActivityState(),
) : BackupScheduler {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        appActivityState: AppActivityState,
    ) : this(
        workManager = WorkManager.getInstance(context),
        appActivityState = appActivityState,
    )

    override fun updateSchedule(cadence: BackupCadence) {
        when (cadence) {
            BackupCadence.OFF -> {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            }

            BackupCadence.SMART -> {
                enqueuePeriodic(repeatIntervalHours = HOURLY_INTERVAL_HOURS)
            }

            BackupCadence.DAILY -> {
                enqueuePeriodic(repeatIntervalHours = DAILY_INTERVAL_HOURS)
            }

            BackupCadence.WEEKLY -> {
                enqueuePeriodic(repeatIntervalHours = WEEKLY_INTERVAL_HOURS)
            }
        }
    }

    override fun onAppForegrounded(isForeground: Boolean) {
        appActivityState.isInForeground = isForeground
    }

    override fun enqueueImmediateSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<ScheduledBackupWorker>()
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniqueWork(
            UNIQUE_CATCHUP_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun enqueuePeriodic(repeatIntervalHours: Long) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<ScheduledBackupWorker>(
            repeatInterval = repeatIntervalHours,
            repeatIntervalTimeUnit = TimeUnit.HOURS,
        )
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "threadlog_scheduled_backup"
        const val UNIQUE_CATCHUP_WORK_NAME: String = "threadlog_active_catchup_backup"
        const val HOURLY_INTERVAL_HOURS: Long = 1L
        const val DAILY_INTERVAL_HOURS: Long = 24L
        const val WEEKLY_INTERVAL_HOURS: Long = 24L * 7L
    }
}
