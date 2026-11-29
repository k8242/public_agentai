// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks whether ThreadLog is currently in the foreground so [ScheduledBackupWorker] can adapt
 * [io.github.k8242.threadlog.core.model.BackupCadence.SMART] between hourly active sync and
 * daily idle sync, and [io.github.k8242.threadlog.feature.backup.cloud.WebOAuthGoogleAuthProvider]
 * can immediately retry DNS-restricted token exchanges when returning from Custom Tabs.
 */
@Singleton
class AppActivityState @Inject constructor() {
    private val _isInForeground = MutableStateFlow(false)
    val isInForegroundFlow: StateFlow<Boolean> = _isInForeground.asStateFlow()

    var isInForeground: Boolean
        get() = _isInForeground.value
        set(value) {
            _isInForeground.value = value
        }
}
