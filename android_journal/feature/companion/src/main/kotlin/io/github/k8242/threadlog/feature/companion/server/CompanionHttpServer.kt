// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import io.github.k8242.threadlog.core.model.contract.EntryRepository
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString

/**
 * Pure-Kotlin HTTP/1.1 + Server-Sent Events (SSE) server built directly on [ServerSocket]
 * and Kotlin coroutines with zero external HTTP server dependencies.
 */
@Singleton
class CompanionHttpServer(
    private val apiHandler: CompanionApiHandler,
    private val authManager: CompanionAuthManager,
    private val entryRepository: EntryRepository,
    private val ioDispatcher: CoroutineDispatcher,
    private val keepaliveIntervalMs: Long,
) {
    @Inject
    constructor(
        apiHandler: CompanionApiHandler,
        authManager: CompanionAuthManager,
        entryRepository: EntryRepository,
    ) : this(
        apiHandler = apiHandler,
        authManager = authManager,
        entryRepository = entryRepository,
        ioDispatcher = Dispatchers.IO,
        keepaliveIntervalMs = DEFAULT_KEEPALIVE_INTERVAL_MS,
    )

    private class SseClient(
        val socket: Socket,
        val output: OutputStream,
        val token: String,
    ) {
        private val writeLock = Any()

        fun sendRaw(frame: ByteArray): Boolean = synchronized(writeLock) {
            if (socket.isClosed || !socket.isConnected) return false
            return try {
                output.write(frame)
                output.flush()
                true
            } catch (_: IOException) {
                false
            }
        }

        fun closeQuietly() {
            runCatching { socket.close() }
        }
    }

    private val lifecycleLock = Any()
    private val runningFlag = AtomicBoolean(false)
    private val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val sseClients: MutableSet<SseClient> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var serverScope: CoroutineScope? = null

    @Volatile
    private var boundPort: Int = 0

    private val _activeClientCount = MutableStateFlow(0)
    val activeClientCount: StateFlow<Int> = _activeClientCount.asStateFlow()

    val actualPort: Int
        get() = boundPort

    val isRunning: Boolean
        get() = runningFlag.get()

    fun start(
        requestedPort: Int = DEFAULT_PORT,
        fallbackToEphemeral: Boolean = true,
    ): Int = synchronized(lifecycleLock) {
        if (runningFlag.get()) {
            return@synchronized boundPort
        }

        val socket = bindSocket(requestedPort, fallbackToEphemeral)
        serverSocket = socket
        boundPort = socket.localPort
        runningFlag.set(true)

        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        serverScope = scope

        scope.launch { acceptLoop(socket, scope) }
        scope.launch { observeDataChanges() }
        scope.launch { keepaliveLoop() }

        boundPort
    }

    fun stop() = synchronized(lifecycleLock) {
        if (!runningFlag.compareAndSet(true, false)) {
            return@synchronized
        }
        val socketToClose = serverSocket
        serverSocket = null
        boundPort = 0

        runCatching { socketToClose?.close() }

        val sseSnapshot = sseClients.toList()
        sseClients.clear()
        _activeClientCount.value = 0
        sseSnapshot.forEach { it.closeQuietly() }

        val socketsSnapshot = activeSockets.toList()
        activeSockets.clear()
        socketsSnapshot.forEach { runCatching { it.close() } }

        serverScope?.cancel()
        serverScope = null
    }

    fun disconnectRevokedSseClients() {
        val revoked = sseClients.filter { !authManager.isValidToken(it.token) }
        if (revoked.isEmpty()) return
        revoked.forEach { client ->
            sseClients.remove(client)
            client.closeQuietly()
        }
        _activeClientCount.value = sseClients.size
    }

    private fun bindSocket(requestedPort: Int, fallbackToEphemeral: Boolean): ServerSocket {
        val bindAddress = InetAddress.getByName("0.0.0.0")
        return try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(bindAddress, requestedPort), SOCKET_BACKLOG)
            }
        } catch (be: BindException) {
            if (requestedPort > 0 && fallbackToEphemeral) {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(bindAddress, 0), SOCKET_BACKLOG)
                }
            } else {
                throw be
            }
        }
    }

    private suspend fun acceptLoop(server: ServerSocket, scope: CoroutineScope) {
        while (runningFlag.get() && !server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                if (!runningFlag.get() || server.isClosed) break
                continue
            }

            activeSockets.add(client)
            scope.launch {
                try {
                    handleClientConnection(client)
                } finally {
                    activeSockets.remove(client)
                    runCatching { client.close() }
                }
            }
        }
    }

    private suspend fun observeDataChanges() {
        try {
            entryRepository.observeDataVersion().collect { version ->
                val payload = CompanionJson.encodeToString(SseChangeEventDto(version = version))
                val frame = "event: change\ndata: $payload\n\n".toByteArray(StandardCharsets.UTF_8)
                broadcastSseFrame(frame)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Keep server alive if observation terminates unexpectedly.
        }
    }

    private suspend fun keepaliveLoop() {
        val frame = ": keepalive\n\n".toByteArray(StandardCharsets.UTF_8)
        while (runningFlag.get()) {
            delay(keepaliveIntervalMs)
            if (!runningFlag.get()) break
            broadcastSseFrame(frame)
        }
    }

    private fun broadcastSseFrame(frame: ByteArray) {
        if (sseClients.isEmpty()) return
        val dead = mutableListOf<SseClient>()
        for (client in sseClients) {
            if (!authManager.isValidToken(client.token) || !client.sendRaw(frame)) {
                dead += client
            }
        }
        if (dead.isNotEmpty()) {
            dead.forEach {
                sseClients.remove(it)
                it.closeQuietly()
            }
            _activeClientCount.value = sseClients.size
        }
    }

    private suspend fun handleClientConnection(socket: Socket) {
        socket.soTimeout = REQUEST_READ_TIMEOUT_MS
        socket.tcpNoDelay = true

        val input = BufferedInputStream(socket.getInputStream(), IO_BUFFER_SIZE)
        val output = socket.getOutputStream()

        val parsed = try {
            parseHttpRequest(input)
        } catch (_: SocketTimeoutException) {
            return
        } catch (_: IOException) {
            return
        }

        when (parsed) {
            ParseOutcome.Empty -> return
            is ParseOutcome.Error -> {
                writeHttpResponse(
                    output,
                    CompanionHttpResponse(
                        status = parsed.status,
                        statusText = parsed.statusText,
                        contentType = "application/json; charset=utf-8",
                        body = CompanionJson.encodeToString(ErrorDto(error = parsed.message))
                            .toByteArray(StandardCharsets.UTF_8),
                    ),
                )
                return
            }

            is ParseOutcome.Success -> {
                val request = parsed.request
                if (request.method == "GET" && request.path == "/api/events") {
                    handleSseConnection(socket, input, output, request)
                    return
                }

                val response = apiHandler.handle(request)
                runCatching { writeHttpResponse(output, response) }

                if (request.method == "POST" && request.path == "/api/disconnect") {
                    disconnectRevokedSseClients()
                }
            }
        }
    }

    private fun handleSseConnection(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        request: CompanionHttpRequest,
    ) {
        val bearer = request.header("authorization")
            ?.trim()
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)
            ?.trim()
        val token = bearer?.takeIf { it.isNotEmpty() } ?: request.queryParams["token"]?.trim()

        if (token == null || !authManager.isValidToken(token)) {
            runCatching {
                writeHttpResponse(
                    output,
                    CompanionHttpResponse(
                        status = 401,
                        statusText = "Unauthorized",
                        contentType = "application/json; charset=utf-8",
                        body = CompanionJson.encodeToString(ErrorDto(error = "Unauthorized"))
                            .toByteArray(StandardCharsets.UTF_8),
                    ),
                )
            }
            return
        }

        socket.soTimeout = 0
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/event-stream; charset=utf-8\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Connection: keep-alive\r\n")
            append("X-Accel-Buffering: no\r\n")
            append("\r\n")
        }.toByteArray(StandardCharsets.UTF_8)

        val connectedFrame = "event: connected\ndata: {\"ok\":true}\n\n".toByteArray(StandardCharsets.UTF_8)
        val client = SseClient(socket = socket, output = output, token = token)
        sseClients.add(client)
        _activeClientCount.value = sseClients.size

        try {
            if (!client.sendRaw(headers) || !client.sendRaw(connectedFrame)) {
                return
            }

            // Park until remote closes the TCP stream or server shuts down.
            val discard = ByteArray(64)
            while (runningFlag.get() && authManager.isValidToken(token) && !socket.isClosed) {
                val read = try {
                    input.read(discard)
                } catch (_: IOException) {
                    -1
                }
                if (read == -1) break
            }
        } finally {
            sseClients.remove(client)
            _activeClientCount.value = sseClients.size
            client.closeQuietly()
        }
    }

    private sealed interface ParseOutcome {
        data object Empty : ParseOutcome
        data class Error(val status: Int, val statusText: String, val message: String) : ParseOutcome
        data class Success(val request: CompanionHttpRequest) : ParseOutcome
    }

    private fun parseHttpRequest(input: BufferedInputStream): ParseOutcome {
        val requestLine = readLineCrlf(input, MAX_REQUEST_LINE_BYTES) ?: return ParseOutcome.Empty
        if (requestLine.isEmpty()) return ParseOutcome.Empty

        val parts = requestLine.split(' ')
        if (parts.size < 3) {
            return ParseOutcome.Error(400, "Bad Request", "Malformed HTTP request line")
        }
        val method = parts[0].uppercase(Locale.ROOT)
        val rawTarget = parts[1]
        if (!rawTarget.startsWith("/")) {
            return ParseOutcome.Error(400, "Bad Request", "Request target must start with '/'")
        }

        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        while (true) {
            val line = readLineCrlf(input, MAX_HEADER_LINE_BYTES)
                ?: return ParseOutcome.Error(400, "Bad Request", "Unexpected EOF in headers")
            if (line.isEmpty()) break
            headerCount += 1
            if (headerCount > MAX_HEADER_COUNT) {
                return ParseOutcome.Error(431, "Request Header Fields Too Large", "Too many headers")
            }
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) {
                return ParseOutcome.Error(400, "Bad Request", "Malformed HTTP header")
            }
            val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
            val value = line.substring(colonIdx + 1).trim()
            headers[key] = value
        }

        val rawPathPart = rawTarget.substringBefore('?')
        val rawQueryPart = rawTarget.substringAfter('?', "")
        val decodedPath = percentDecode(rawPathPart, plusAsSpace = false)
        val queryParams = parseQueryParams(rawQueryPart)

        val maxBodyBytes = if (method == "POST" && decodedPath == "/api/media") {
            CompanionApiHandler.MAX_MEDIA_UPLOAD_BYTES
        } else {
            CompanionApiHandler.MAX_JSON_BODY_BYTES
        }

        val transferEncoding = headers["transfer-encoding"]?.lowercase(Locale.ROOT)
        val body: ByteArray = if (transferEncoding != null && transferEncoding.contains("chunked")) {
            readChunkedBody(input, maxBodyBytes)
                ?: return ParseOutcome.Error(413, "Payload Too Large", "Request body exceeds limit")
        } else {
            val contentLengthHeader = headers["content-length"]
            val contentLength = if (contentLengthHeader != null) {
                contentLengthHeader.toLongOrNull()
                    ?: return ParseOutcome.Error(400, "Bad Request", "Invalid Content-Length")
            } else {
                0L
            }
            if (contentLength < 0L) {
                return ParseOutcome.Error(400, "Bad Request", "Negative Content-Length")
            }
            if (contentLength > maxBodyBytes) {
                return ParseOutcome.Error(413, "Payload Too Large", "Request body exceeds limit")
            }
            if (contentLength == 0L) {
                ByteArray(0)
            } else {
                readExactBytes(input, contentLength.toInt())
                    ?: return ParseOutcome.Error(400, "Bad Request", "Incomplete request body")
            }
        }

        return ParseOutcome.Success(
            CompanionHttpRequest(
                method = method,
                rawTarget = rawTarget,
                path = decodedPath,
                queryParams = queryParams,
                headers = headers,
                body = body,
            ),
        )
    }

    private fun readLineCrlf(input: InputStream, maxBytes: Int): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else buf.toString(StandardCharsets.ISO_8859_1.name())
            }
            if (b == '\n'.code) {
                val raw = buf.toByteArray()
                val length = if (prev == '\r'.code && raw.isNotEmpty()) raw.size - 1 else raw.size
                return String(raw, 0, length, StandardCharsets.ISO_8859_1)
            }
            if (buf.size() >= maxBytes) {
                throw IOException("HTTP line exceeds maximum length")
            }
            buf.write(b)
            prev = b
        }
    }

    private fun readExactBytes(input: InputStream, length: Int): ByteArray? {
        val result = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(result, offset, length - offset)
            if (read == -1) return null
            offset += read
        }
        return result
    }

    private fun readChunkedBody(input: InputStream, maxBodyBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val sizeLine = readLineCrlf(input, MAX_HEADER_LINE_BYTES) ?: return null
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: return null
            if (chunkSize < 0) return null
            if (chunkSize == 0) {
                // Consume trailing headers up to blank line
                while (true) {
                    val trailer = readLineCrlf(input, MAX_HEADER_LINE_BYTES) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            total += chunkSize.toLong()
            if (total > maxBodyBytes) return null
            val chunk = readExactBytes(input, chunkSize) ?: return null
            out.write(chunk)
            // Consume CRLF after chunk payload
            readLineCrlf(input, 4) ?: return null
        }
        return out.toByteArray()
    }

    private fun writeHttpResponse(output: OutputStream, response: CompanionHttpResponse) {
        val headerText = buildString {
            append("HTTP/1.1 ")
            append(response.status)
            append(' ')
            append(response.statusText)
            append("\r\n")
            append("Content-Type: ")
            append(response.contentType)
            append("\r\n")
            append("Content-Length: ")
            append(response.body.size)
            append("\r\n")
            append("Connection: close\r\n")
            for ((k, v) in response.extraHeaders) {
                append(k)
                append(": ")
                append(v)
                append("\r\n")
            }
            append("\r\n")
        }
        output.write(headerText.toByteArray(StandardCharsets.ISO_8859_1))
        if (response.body.isNotEmpty()) {
            output.write(response.body)
        }
        output.flush()
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            if (eqIdx < 0) {
                val key = percentDecode(pair, plusAsSpace = true)
                if (key.isNotEmpty()) map[key] = ""
            } else {
                val key = percentDecode(pair.substring(0, eqIdx), plusAsSpace = true)
                val value = percentDecode(pair.substring(eqIdx + 1), plusAsSpace = true)
                if (key.isNotEmpty()) map[key] = value
            }
        }
        return map
    }

    private fun percentDecode(input: String, plusAsSpace: Boolean): String {
        if (!input.contains('%') && (!plusAsSpace || !input.contains('+'))) {
            return input
        }
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '+' && plusAsSpace) {
                out.write(' '.code)
                i += 1
            } else if (ch == '%' && i + 2 < input.length) {
                val hi = input[i + 1].digitToIntOrNull(16)
                val lo = input[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                } else {
                    out.write(ch.code)
                    i += 1
                }
            } else {
                val utf8 = ch.toString().toByteArray(StandardCharsets.UTF_8)
                out.write(utf8)
                i += 1
            }
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    companion object {
        const val DEFAULT_PORT: Int = 8765
        const val DEFAULT_KEEPALIVE_INTERVAL_MS: Long = 20_000L
        private const val SOCKET_BACKLOG: Int = 50
        private const val REQUEST_READ_TIMEOUT_MS: Int = 15_000
        private const val IO_BUFFER_SIZE: Int = 8 * 1024
        private const val MAX_REQUEST_LINE_BYTES: Int = 8 * 1024
        private const val MAX_HEADER_LINE_BYTES: Int = 8 * 1024
        private const val MAX_HEADER_COUNT: Int = 64
    }
}
