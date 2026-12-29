// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CompanionServerState(
    val isRunning: Boolean = false,
    val port: Int = CompanionHttpServer.DEFAULT_PORT,
    val lanUrl: String = "",
    val allLanUrls: List<String> = emptyList(),
    val pin: String = "",
    val activeClients: Int = 0,
    val errorMessage: String? = null,
)

/**
 * Coordinates the lifecycle of [CompanionHttpServer], [CompanionForegroundService],
 * [CompanionAuthManager], and LAN address resolution.
 */
@Singleton
class CompanionServerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpServer: CompanionHttpServer,
    private val authManager: CompanionAuthManager,
    private val lanNetworkResolver: LanNetworkResolver,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(
        CompanionServerState(
            isRunning = httpServer.isRunning,
            port = if (httpServer.isRunning) httpServer.actualPort else CompanionHttpServer.DEFAULT_PORT,
            pin = authManager.currentPin,
            activeClients = httpServer.activeClientCount.value,
        ),
    )
    val state: StateFlow<CompanionServerState> = _state.asStateFlow()

    init {
        scope.launch {
            httpServer.activeClientCount.collect { count ->
                _state.update { it.copy(activeClients = count) }
            }
        }
    }

    fun startServer(requestedPort: Int = CompanionHttpServer.DEFAULT_PORT) {
        val safePort = requestedPort.coerceIn(0, 65535)
        try {
            val actualPort = httpServer.start(
                requestedPort = safePort,
                fallbackToEphemeral = true,
            )
            val allIps = lanNetworkResolver.resolveAllLanIpv4Addresses()
            val primaryIp = allIps.firstOrNull() ?: LanNetworkResolver.LOOPBACK_IPV4
            val primaryUrl = "http://$primaryIp:$actualPort"
            val allUrls = if (allIps.isNotEmpty()) {
                allIps.map { "http://$it:$actualPort" }
            } else {
                listOf(primaryUrl)
            }

            _state.update {
                it.copy(
                    isRunning = true,
                    port = actualPort,
                    lanUrl = primaryUrl,
                    allLanUrls = allUrls,
                    pin = authManager.currentPin,
                    activeClients = httpServer.activeClientCount.value,
                    errorMessage = null,
                )
            }

            runCatching {
                val intent = Intent(context, CompanionForegroundService::class.java).apply {
                    action = CompanionForegroundService.ACTION_START
                }
                ContextCompat.startForegroundService(context, intent)
            }
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    isRunning = false,
                    errorMessage = t.message ?: "Unable to start Wi-Fi Companion server",
                )
            }
        }
    }

    /** Stops the server. [errorMessage], when set, tells the user why it stopped without them asking. */
    fun stopServer(errorMessage: String? = null) {
        httpServer.stop()
        _state.update {
            it.copy(
                isRunning = false,
                lanUrl = "",
                allLanUrls = emptyList(),
                activeClients = 0,
                errorMessage = errorMessage,
            )
        }
        runCatching {
            context.stopService(Intent(context, CompanionForegroundService::class.java))
        }
    }

    fun rotatePin() {
        val nextPin = authManager.rotatePinAndRevokeAll()
        httpServer.disconnectRevokedSseClients()
        _state.update { it.copy(pin = nextPin) }
    }

    fun refreshLanAddresses() {
        val current = _state.value
        if (!current.isRunning) return
        val allIps = lanNetworkResolver.resolveAllLanIpv4Addresses()
        val primaryIp = allIps.firstOrNull() ?: LanNetworkResolver.LOOPBACK_IPV4
        val primaryUrl = "http://$primaryIp:${current.port}"
        val allUrls = if (allIps.isNotEmpty()) {
            allIps.map { "http://$it:${current.port}" }
        } else {
            listOf(primaryUrl)
        }
        _state.update {
            it.copy(
                lanUrl = primaryUrl,
                allLanUrls = allUrls,
            )
        }
    }
}
