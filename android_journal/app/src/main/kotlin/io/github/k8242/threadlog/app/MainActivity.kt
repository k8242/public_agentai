// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.k8242.threadlog.app.ui.ThreadLogApp
import io.github.k8242.threadlog.app.ui.theme.ThreadLogTheme
import io.github.k8242.threadlog.app.ui.theme.resolveDarkTheme
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.contract.BackupScheduler
import io.github.k8242.threadlog.core.model.contract.GoogleAuthProvider
import io.github.k8242.threadlog.core.model.contract.GoogleAuthState
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var backupScheduler: BackupScheduler

    @Inject
    lateinit var googleAuthProvider: GoogleAuthProvider

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleOAuthRedirectIntent(intent)
        setContent {
            val userSettings by settingsRepository.settings.collectAsStateWithLifecycle(
                initialValue = UserSettings(),
            )
            val isDark = resolveDarkTheme(userSettings.themeMode)

            DisposableEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
                onDispose {}
            }

            ThreadLogTheme(
                appColorScheme = userSettings.colorScheme,
                darkTheme = isDark,
            ) {
                ThreadLogApp()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        backupScheduler.onAppForegrounded(true)
        lifecycleScope.launch(Dispatchers.IO) {
            val nowMs = System.currentTimeMillis()
            try {
                settingsRepository.recordUserActivity(nowMs)
                if (
                    googleAuthProvider.isConfigured() &&
                    googleAuthProvider.observeAuthState().first() is GoogleAuthState.Connected
                ) {
                    val settings = settingsRepository.getSettings()
                    if (shouldEnqueueForegroundCatchUp(settings = settings, nowMs = nowMs)) {
                        backupScheduler.enqueueImmediateSync()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Best-effort foreground activity recording and backup catch-up.
            }
        }
    }

    override fun onStop() {
        backupScheduler.onAppForegrounded(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOAuthRedirectIntent(intent)
    }

    private fun handleOAuthRedirectIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != OAUTH_REDIRECT_SCHEME) return
        val uriString = uri.toString()
        intent.data = null
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                googleAuthProvider.handleRedirectUri(uriString)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // OAuth redirect errors are surfaced via GoogleAuthProvider state.
            }
        }
    }

    companion object {
        internal const val OAUTH_REDIRECT_SCHEME: String = "io.github.k8242.threadlog"
        internal const val SMART_CATCH_UP_THRESHOLD_MS: Long = 55L * 60L * 1000L
        internal const val DAILY_CATCH_UP_THRESHOLD_MS: Long = 23L * 60L * 60L * 1000L
    }
}

internal fun shouldEnqueueForegroundCatchUp(
    settings: UserSettings,
    nowMs: Long,
): Boolean = when (settings.scheduledBackupCadence) {
    BackupCadence.SMART ->
        settings.lastBackupSuccessAtMs <= 0L ||
            nowMs - settings.lastBackupSuccessAtMs >= MainActivity.SMART_CATCH_UP_THRESHOLD_MS

    BackupCadence.DAILY ->
        settings.lastBackupSuccessAtMs <= 0L ||
            nowMs - settings.lastBackupSuccessAtMs >= MainActivity.DAILY_CATCH_UP_THRESHOLD_MS

    BackupCadence.WEEKLY,
    BackupCadence.OFF,
    -> false
}
