// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.k8242.threadlog.feature.companion.server.CompanionHttpServer
import io.github.k8242.threadlog.feature.companion.server.CompanionServerManager
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CompanionUiState(
    val isRunning: Boolean = false,
    val port: Int = CompanionHttpServer.DEFAULT_PORT,
    val portInput: String = CompanionHttpServer.DEFAULT_PORT.toString(),
    val portInputError: String? = null,
    val lanUrl: String = "",
    val allLanUrls: List<String> = emptyList(),
    val pin: String = "",
    val activeClients: Int = 0,
    val errorMessage: String? = null,
)

@HiltViewModel
class CompanionViewModel @Inject constructor(
    private val serverManager: CompanionServerManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        CompanionUiState(
            isRunning = serverManager.state.value.isRunning,
            port = serverManager.state.value.port,
            portInput = serverManager.state.value.port.toString(),
            lanUrl = serverManager.state.value.lanUrl,
            allLanUrls = serverManager.state.value.allLanUrls,
            pin = serverManager.state.value.pin,
            activeClients = serverManager.state.value.activeClients,
            errorMessage = serverManager.state.value.errorMessage,
        ),
    )
    val uiState: StateFlow<CompanionUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            serverManager.state.collect { serverState ->
                _uiState.update { current ->
                    current.copy(
                        isRunning = serverState.isRunning,
                        port = serverState.port,
                        portInput = if (serverState.isRunning) {
                            serverState.port.toString()
                        } else {
                            current.portInput
                        },
                        lanUrl = serverState.lanUrl,
                        allLanUrls = serverState.allLanUrls,
                        pin = serverState.pin,
                        activeClients = serverState.activeClients,
                        errorMessage = serverState.errorMessage,
                    )
                }
            }
        }
    }

    fun updatePortInput(text: String) {
        val digitsOnly = text.filter { it.isDigit() }.take(5)
        val parsed = digitsOnly.toIntOrNull()
        val error = when {
            digitsOnly.isEmpty() -> null
            parsed == null || parsed !in MIN_USER_PORT..MAX_USER_PORT ->
                "Enter a port between $MIN_USER_PORT and $MAX_USER_PORT"
            else -> null
        }
        _uiState.update {
            it.copy(
                portInput = digitsOnly,
                portInputError = error,
            )
        }
    }

    fun startServer(port: Int? = null) {
        val requestedPort = port ?: resolvePortFromInput() ?: return
        serverManager.startServer(requestedPort)
    }

    fun stopServer() {
        serverManager.stopServer()
    }

    fun rotatePin() {
        serverManager.rotatePin()
    }

    fun refreshNetwork() {
        serverManager.refreshLanAddresses()
    }

    private fun resolvePortFromInput(): Int? {
        val input = _uiState.value.portInput.trim()
        if (input.isEmpty()) {
            _uiState.update {
                it.copy(
                    portInput = CompanionHttpServer.DEFAULT_PORT.toString(),
                    portInputError = null,
                )
            }
            return CompanionHttpServer.DEFAULT_PORT
        }
        val parsed = input.toIntOrNull()
        if (parsed == null || parsed !in MIN_USER_PORT..MAX_USER_PORT) {
            _uiState.update {
                it.copy(portInputError = "Enter a port between $MIN_USER_PORT and $MAX_USER_PORT")
            }
            return null
        }
        _uiState.update { it.copy(portInputError = null) }
        return parsed
    }

    companion object {
        private const val MIN_USER_PORT: Int = 1024
        private const val MAX_USER_PORT: Int = 65535
    }
}
