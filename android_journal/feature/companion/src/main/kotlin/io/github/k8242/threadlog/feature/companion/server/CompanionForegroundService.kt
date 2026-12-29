// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service keeping the Wi-Fi Companion LAN server responsive while the screen dims,
 * showing the live LAN URL and a one-tap Stop action.
 */
@AndroidEntryPoint
class CompanionForegroundService : Service() {

    @Inject
    lateinit var serverManager: CompanionServerManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateObserverJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            serverManager.stopServer()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val initialNotification = buildNotification(serverManager.state.value)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            initialNotification,
            serviceType,
        )

        observeServerState()
        return START_NOT_STICKY
    }

    /**
     * Android 15+ lets a `dataSync` foreground service run for 6 hours in any 24 while the app is in
     * the background, then calls this. The app is crashed if the service does not stop promptly.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        serverManager.stopServer(errorMessage = TIMEOUT_MESSAGE)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeServerState() {
        if (stateObserverJob != null) return
        stateObserverJob = serviceScope.launch {
            serverManager.state.collect { state ->
                if (!state.isRunning) {
                    ServiceCompat.stopForeground(
                        this@CompanionForegroundService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE,
                    )
                    stopSelf()
                } else {
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    manager?.notify(NOTIFICATION_ID, buildNotification(state))
                }
            }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Wi-Fi Companion Server",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the local Wi-Fi Companion web server active while connected."
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: CompanionServerState): Notification {
        val stopIntent = Intent(this, CompanionForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                CONTENT_REQUEST_CODE,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val urlText = state.lanUrl.ifBlank { "Port ${state.port}" }
        val clientsText = when (state.activeClients) {
            0 -> "Waiting for browser"
            1 -> "1 browser connected"
            else -> "${state.activeClients} browsers connected"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("ThreadLog Wi-Fi Companion")
            .setContentText("$urlText · $clientsText")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .apply {
                if (contentPendingIntent != null) {
                    setContentIntent(contentPendingIntent)
                }
            }
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop",
                stopPendingIntent,
            )
            .build()
    }

    companion object {
        const val CHANNEL_ID: String = "companion_server"
        const val NOTIFICATION_ID: Int = 4201
        const val ACTION_START: String = "io.github.k8242.threadlog.companion.ACTION_START"
        const val ACTION_STOP: String = "io.github.k8242.threadlog.companion.ACTION_STOP"
        internal const val TIMEOUT_MESSAGE: String =
            "Android stopped the server after its background time limit. Start it again to reconnect."
        private const val STOP_REQUEST_CODE: Int = 1001
        private const val CONTENT_REQUEST_CODE: Int = 1002
    }
}
