// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import io.github.k8242.threadlog.core.model.contract.BackupScheduler
import io.github.k8242.threadlog.core.model.contract.EntryRepository
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltAndroidApp
class ThreadLogApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var backupScheduler: BackupScheduler

    @Inject
    lateinit var entryRepository: EntryRepository

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            try {
                val cadence = settingsRepository.getSettings().scheduledBackupCadence
                backupScheduler.updateSchedule(cadence)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Best-effort schedule reconciliation on startup.
            }
        }
        applicationScope.launch {
            try {
                // Runs on every start, so notes dated by an older version or an interrupted change are moved too.
                settingsRepository.settings
                    .map { it.dayStartHour }
                    .distinctUntilChanged()
                    .collect { entryRepository.refreshJournalDates() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Retried on the next start.
            }
        }
        applicationScope.launch {
            var lastRecordedActivityMs = 0L
            try {
                entryRepository.observeDataVersion().collect {
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastRecordedActivityMs >= DATA_ACTIVITY_THROTTLE_MS) {
                        lastRecordedActivityMs = nowMs
                        try {
                            settingsRepository.recordUserActivity(nowMs)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            // Best-effort activity recording.
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Best-effort data version observation.
            }
        }
    }

    companion object {
        internal const val DATA_ACTIVITY_THROTTLE_MS: Long = 60_000L
    }
}
