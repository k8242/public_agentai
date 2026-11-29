// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks whether ThreadLog is currently in the foreground so [ScheduledBackupWorker] can adapt
 * [io.github.k8242.threadlog.core.model.BackupCadence.SMART] between hourly active sync and
 * daily idle sync.
 */
@Singleton
class AppActivityState @Inject constructor() {
    @Volatile
    var isInForeground: Boolean = false
}
