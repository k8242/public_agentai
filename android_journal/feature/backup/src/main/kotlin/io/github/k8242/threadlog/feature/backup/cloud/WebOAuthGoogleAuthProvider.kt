// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup.cloud

import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.contract.GoogleAuthProvider
import io.github.k8242.threadlog.core.model.contract.GoogleAuthState
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import io.github.k8242.threadlog.feature.backup.AppActivityState
import io.github.k8242.threadlog.feature.backup.BackupOkHttpClient
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Pure client-side Google OAuth 2.0 PKCE [GoogleAuthProvider] using an ephemeral loopback
 * HTTP server (`http://127.0.0.1:<port>/oauth2callback`) and encrypted refresh token storage.
 *
 * Requires zero Play Services or third-party auth SDKs and restricts Drive access strictly to
 * `https://www.googleapis.com/auth/drive.file`.
 */
@Singleton
class WebOAuthGoogleAuthProvider internal constructor(
    private val googleOAuthConfig: GoogleOAuthConfig,
    private val settingsRepository: SettingsRepository,
    private val tokenStore: OAuthTokenStore,
    private val okHttpClient: OkHttpClient,
    private val appActivityState: AppActivityState = AppActivityState().apply { isInForeground = true },
    private val tokenEndpointUrl: String = DEFAULT_TOKEN_ENDPOINT,
    private val userInfoEndpointUrl: String = DEFAULT_USERINFO_ENDPOINT,
    private val revokeEndpointUrl: String = DEFAULT_REVOKE_ENDPOINT,
    private val authEndpointUrl: String = DEFAULT_AUTH_ENDPOINT,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val json: Json = DEFAULT_JSON,
    private val tokenExchangeRetryDelaysMs: List<Long> = DEFAULT_TOKEN_EXCHANGE_RETRY_DELAYS_MS,
) : GoogleAuthProvider {

    @Inject
    constructor(
        googleOAuthConfig: GoogleOAuthConfig,
        settingsRepository: SettingsRepository,
        tokenStore: OAuthTokenStore,
        @BackupOkHttpClient okHttpClient: OkHttpClient,
        appActivityState: AppActivityState,
    ) : this(
        googleOAuthConfig = googleOAuthConfig,
        settingsRepository = settingsRepository,
        tokenStore = tokenStore,
        okHttpClient = okHttpClient,
        appActivityState = appActivityState,
        tokenEndpointUrl = DEFAULT_TOKEN_ENDPOINT,
        userInfoEndpointUrl = DEFAULT_USERINFO_ENDPOINT,
        revokeEndpointUrl = DEFAULT_REVOKE_ENDPOINT,
        authEndpointUrl = DEFAULT_AUTH_ENDPOINT,
        clock = { System.currentTimeMillis() },
        ioDispatcher = Dispatchers.IO,
        json = DEFAULT_JSON,
        tokenExchangeRetryDelaysMs = DEFAULT_TOKEN_EXCHANGE_RETRY_DELAYS_MS,
    )

    private val secureRandom = SecureRandom()
    private val tokenMutex = Mutex()
    private val sessionLock = Any()
    private val tokenStateRevision = MutableStateFlow(0L)

    @Volatile
    private var cachedSettingsClientId: String? = null

    private var pendingSession: PendingAuthSession? = null

    suspend fun resolveClientId(): String {
        val fromSettings = settingsRepository.getSettings()
            .googleOAuthClientId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        cachedSettingsClientId = fromSettings
        return fromSettings ?: googleOAuthConfig.webClientId.trim()
    }

    override fun isConfigured(): Boolean {
        val stateFlowSettings = (settingsRepository.settings as? StateFlow<UserSettings>)?.value
        if (stateFlowSettings != null) {
            cachedSettingsClientId = stateFlowSettings.googleOAuthClientId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
        if (!cachedSettingsClientId.isNullOrBlank()) return true
        if (googleOAuthConfig.webClientId.isNotBlank()) return true
        if (tokenStore.readTokens() != null) return true
        return false
    }

    override fun observeAuthState(): Flow<GoogleAuthState> =
        combine(settingsRepository.settings, tokenStateRevision) { settings, _ ->
            val settingsClientId = settings.googleOAuthClientId?.trim()?.takeIf { it.isNotEmpty() }
            cachedSettingsClientId = settingsClientId
            computeAuthState(settingsClientId)
        }.distinctUntilChanged()

    override suspend fun prepareWebSignInUrl(): Result<String> = withContext(ioDispatcher) {
        runCatching {
            val clientId = resolveClientId()
            if (clientId.isBlank()) {
                throw IllegalStateException("Google OAuth Client ID is not configured.")
            }

            cancelPendingSignIn()

            val codeVerifier = generateUrlSafeRandom(PKCE_VERIFIER_BYTES)
            val codeChallenge = computeS256Challenge(codeVerifier)
            val state = generateUrlSafeRandom(STATE_BYTES)

            val serverSocket = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK_HOST))
            val port = serverSocket.localPort
            val redirectUri = "http://$LOOPBACK_HOST:$port$CALLBACK_PATH"

            val authUrl = authEndpointUrl.toHttpUrl().newBuilder()
                .addQueryParameter("client_id", clientId)
                .addQueryParameter("redirect_uri", redirectUri)
                .addQueryParameter("response_type", "code")
                .addQueryParameter("scope", OAUTH_SCOPES)
                .addQueryParameter("access_type", "offline")
                .addQueryParameter("prompt", "consent")
                .addQueryParameter("code_challenge", codeChallenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("state", state)
                .build()
                .toString()

            synchronized(sessionLock) {
                pendingSession = PendingAuthSession(
                    serverSocket = serverSocket,
                    codeVerifier = codeVerifier,
                    state = state,
                    redirectUri = redirectUri,
                    clientId = clientId,
                )
            }

            authUrl
        }
    }

    override suspend fun awaitPendingSignIn(): Result<String?> = withContext(ioDispatcher) {
        val session = synchronized(sessionLock) { pendingSession }
            ?: return@withContext Result.failure(
                IllegalStateException("No pending Google sign-in session."),
            )

        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { session.serverSocket.close() }
            }
        }

        try {
            session.serverSocket.soTimeout = LOOPBACK_TIMEOUT_MS

            var authCode: String? = null
            while (authCode == null) {
                val clientSocket = session.serverSocket.accept()
                authCode = handleLoopbackRequest(clientSocket, session)
            }

            clearPendingSession(session)
            val email = exchangeAuthorizationCode(code = authCode, session = session)
            Result.success(email)
        } catch (ce: CancellationException) {
            clearPendingSession(session)
            throw ce
        } catch (t: Throwable) {
            clearPendingSession(session)
            Result.failure(t)
        } finally {
            cancelHandle?.dispose()
            runCatching { session.serverSocket.close() }
        }
    }

    override fun cancelPendingSignIn() {
        val session = synchronized(sessionLock) {
            val current = pendingSession
            pendingSession = null
            current
        }
        runCatching { session?.serverSocket?.close() }
    }

    override suspend fun handleRedirectUri(uri: String): Result<String?> = withContext(ioDispatcher) {
        runCatching {
            val params = parseQueryParameters(uri)
            if (params["completed"] == "1") {
                return@runCatching tokenStore.readTokens()?.email
            }

            val session = synchronized(sessionLock) { pendingSession }
                ?: throw IllegalStateException("No pending Google sign-in session.")

            val error = params["error"]
            if (!error.isNullOrBlank()) {
                val description = params["error_description"]
                clearPendingSession(session)
                throw IllegalStateException(
                    if (description.isNullOrBlank()) {
                        "Google sign-in failed: $error"
                    } else {
                        "Google sign-in failed: $error ($description)"
                    },
                )
            }

            val receivedState = params["state"]
            if (receivedState != session.state) {
                clearPendingSession(session)
                throw SecurityException("OAuth state mismatch.")
            }

            val code = params["code"]?.trim()
            if (code.isNullOrEmpty()) {
                clearPendingSession(session)
                throw IllegalStateException("Google sign-in redirect did not contain an authorization code.")
            }

            clearPendingSession(session)
            exchangeAuthorizationCode(code = code, session = session)
        }
    }

    override suspend fun updateOAuthCredentials(clientId: String, clientSecret: String?) {
        val trimmedId = clientId.trim().takeIf { it.isNotEmpty() }
        cachedSettingsClientId = trimmedId
        settingsRepository.setGoogleOAuthClientId(trimmedId)
        val trimmedSecret = clientSecret?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedId == null) {
            tokenStore.writeClientSecret(null)
        } else if (trimmedSecret != null) {
            tokenStore.writeClientSecret(trimmedSecret)
        }
        bumpTokenStateRevision()
    }

    override fun hasStoredClientSecret(): Boolean =
        !tokenStore.readClientSecret().isNullOrBlank()

    override suspend fun getAccessToken(): Result<String> = withContext(ioDispatcher) {
        tokenMutex.withLock {
            val tokens = tokenStore.readTokens()
                ?: return@withLock Result.failure(IllegalStateException("Not signed in to Google."))

            val now = clock()
            if (tokens.accessToken.isNotBlank() && now < tokens.expiresAtMs - ACCESS_TOKEN_SKEW_MS) {
                return@withLock Result.success(tokens.accessToken)
            }

            if (tokens.refreshToken.isBlank()) {
                tokenStore.clearTokens()
                bumpTokenStateRevision()
                return@withLock Result.failure(
                    IllegalStateException("Google session expired. Please sign in again."),
                )
            }

            val clientId = resolveClientId()
            if (clientId.isBlank()) {
                return@withLock Result.failure(
                    IllegalStateException("Google OAuth Client ID is not configured."),
                )
            }

            val formBuilder = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", tokens.refreshToken)
                .add("client_id", clientId)

            tokenStore.readClientSecret()?.trim()?.takeIf { it.isNotEmpty() }?.let { secret ->
                formBuilder.add("client_secret", secret)
            }

            val request = Request.Builder()
                .url(tokenEndpointUrl)
                .post(formBuilder.build())
                .build()

            runCatching {
                okHttpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        if (isInvalidGrantError(response.code, body)) {
                            tokenStore.clearTokens()
                            bumpTokenStateRevision()
                            throw IllegalStateException("Google session expired. Please sign in again.")
                        }
                        throw IOException("OAuth token refresh failed (${response.code}): ${body.take(300)}")
                    }

                    val dto = json.decodeFromString<TokenResponseDto>(body)
                    if (dto.accessToken.isBlank()) {
                        throw IOException("OAuth token refresh returned an empty access token.")
                    }

                    val updatedTokens = StoredOAuthTokens(
                        accessToken = dto.accessToken,
                        refreshToken = dto.refreshToken?.takeIf { it.isNotBlank() } ?: tokens.refreshToken,
                        expiresAtMs = clock() + (dto.expiresIn ?: DEFAULT_EXPIRES_IN_SECONDS) * 1000L,
                        email = extractEmailFromIdToken(dto.idToken) ?: tokens.email,
                    )
                    tokenStore.writeTokens(updatedTokens)
                    bumpTokenStateRevision()
                    updatedTokens.accessToken
                }
            }
        }
    }

    override suspend fun invalidateAccessToken() {
        tokenMutex.withLock {
            val current = tokenStore.readTokens() ?: return
            tokenStore.writeTokens(current.copy(expiresAtMs = 0L))
        }
    }

    override suspend fun signOut() {
        cancelPendingSignIn()
        withContext(ioDispatcher) {
            tokenMutex.withLock {
                val existing = tokenStore.readTokens()
                val tokenToRevoke = existing?.refreshToken?.takeIf { it.isNotBlank() }
                    ?: existing?.accessToken?.takeIf { it.isNotBlank() }
                if (tokenToRevoke != null) {
                    runCatching {
                        val revokeRequest = Request.Builder()
                            .url(revokeEndpointUrl)
                            .post(FormBody.Builder().add("token", tokenToRevoke).build())
                            .build()
                        okHttpClient.newCall(revokeRequest).execute().close()
                    }
                }
                tokenStore.clearTokens()
                bumpTokenStateRevision()
            }
        }
    }

    private fun handleLoopbackRequest(
        clientSocket: Socket,
        session: PendingAuthSession,
    ): String? {
        clientSocket.use { socket ->
            socket.soTimeout = CLIENT_READ_TIMEOUT_MS
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return null

            // Drain HTTP request headers until blank line so the browser receives our response cleanly.
            while (true) {
                val headerLine = reader.readLine() ?: break
                if (headerLine.isEmpty()) break
            }

            val parts = requestLine.split(' ')
            val requestTarget = parts.getOrNull(1).orEmpty()
            val parsedUrl = ("http://$LOOPBACK_HOST$requestTarget").toHttpUrlOrNull()
            if (parsedUrl == null || parsedUrl.encodedPath != CALLBACK_PATH) {
                writeHttpResponse(
                    socket = socket,
                    statusLine = "HTTP/1.1 404 Not Found",
                    htmlBody = "<html><body>Not Found</body></html>",
                )
                return null
            }

            val error = parsedUrl.queryParameter("error")
            if (!error.isNullOrBlank()) {
                val description = parsedUrl.queryParameter("error_description")
                writeHttpResponse(
                    socket = socket,
                    statusLine = "HTTP/1.1 400 Bad Request",
                    htmlBody = buildResultHtml(
                        title = "Sign-In Cancelled",
                        message = "Google sign-in did not complete ($error). You can close this tab and return to ThreadLog.",
                    ),
                )
                throw IllegalStateException(
                    if (description.isNullOrBlank()) {
                        "Google sign-in failed: $error"
                    } else {
                        "Google sign-in failed: $error ($description)"
                    },
                )
            }

            val receivedState = parsedUrl.queryParameter("state")
            if (receivedState != session.state) {
                writeHttpResponse(
                    socket = socket,
                    statusLine = "HTTP/1.1 400 Bad Request",
                    htmlBody = buildResultHtml(
                        title = "Verification Failed",
                        message = "Sign-in state verification failed. Please return to ThreadLog and try again.",
                    ),
                )
                throw SecurityException("OAuth state mismatch.")
            }

            val code = parsedUrl.queryParameter("code")?.trim()
            if (code.isNullOrEmpty()) {
                writeHttpResponse(
                    socket = socket,
                    statusLine = "HTTP/1.1 400 Bad Request",
                    htmlBody = buildResultHtml(
                        title = "Sign-In Failed",
                        message = "Google did not return an authorization code. Please return to ThreadLog and try again.",
                    ),
                )
                throw IllegalStateException("Google sign-in did not return an authorization code.")
            }

            writeHttpResponse(
                socket = socket,
                statusLine = "HTTP/1.1 200 OK",
                htmlBody = buildResultHtml(
                    title = "Signed In",
                    message = "Signed in to ThreadLog! Returning to the app...",
                    autoReturnToApp = true,
                ),
            )
            return code
        }
    }

    private suspend fun exchangeAuthorizationCode(
        code: String,
        session: PendingAuthSession,
    ): String? = tokenMutex.withLock {
        val formBuilder = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("code_verifier", session.codeVerifier)
            .add("redirect_uri", session.redirectUri)
            .add("client_id", session.clientId)

        tokenStore.readClientSecret()?.trim()?.takeIf { it.isNotEmpty() }?.let { secret ->
            formBuilder.add("client_secret", secret)
        }

        val request = Request.Builder()
            .url(tokenEndpointUrl)
            .post(formBuilder.build())
            .build()

        val tokenDto = executeTokenExchangeWithRetry(request)

        if (tokenDto.accessToken.isBlank()) {
            throw IOException("OAuth code exchange returned an empty access token.")
        }

        val grantedScopes = tokenDto.scope
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.split(Regex("\\s+"))
            ?.toSet()
        if (grantedScopes != null && DRIVE_FILE_SCOPE !in grantedScopes) {
            throw IllegalStateException(
                "Google Drive permission (drive.file) was not granted. Add " +
                    "$DRIVE_FILE_SCOPE under Google Auth Platform \u2192 Data Access, " +
                    "then sign in again and allow Drive file access.",
            )
        }

        val email = extractEmailFromIdToken(tokenDto.idToken)
            ?: fetchUserInfoEmail(tokenDto.accessToken)
            ?: tokenStore.readTokens()?.email

        val refreshToken = tokenDto.refreshToken?.takeIf { it.isNotBlank() }
            ?: tokenStore.readTokens()?.refreshToken.orEmpty()

        val stored = StoredOAuthTokens(
            accessToken = tokenDto.accessToken,
            refreshToken = refreshToken,
            expiresAtMs = clock() + (tokenDto.expiresIn ?: DEFAULT_EXPIRES_IN_SECONDS) * 1000L,
            email = email,
        )
        tokenStore.writeTokens(stored)
        bumpTokenStateRevision()
        email
    }

    private suspend fun executeTokenExchangeWithRetry(request: Request): TokenResponseDto {
        var lastError: IOException? = null
        val totalAttempts = tokenExchangeRetryDelaysMs.size + 1
        for (attempt in 0 until totalAttempts) {
            try {
                return okHttpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw HttpStatusException(
                            "OAuth code exchange failed (${response.code}): ${body.take(300)}",
                        )
                    }
                    json.decodeFromString<TokenResponseDto>(body)
                }
            } catch (httpErr: HttpStatusException) {
                // Non-2xx HTTP response from Google should not be retried with the same one-time code.
                throw IOException(httpErr.message, httpErr)
            } catch (ioErr: IOException) {
                lastError = ioErr
                if (attempt >= tokenExchangeRetryDelaysMs.size) break
                val delayMs = tokenExchangeRetryDelaysMs[attempt]
                if (!appActivityState.isInForeground) {
                    // Android 14/15/16 may freeze background DNS while Custom Tabs is in foreground;
                    // wake immediately once MainActivity returns to the foreground.
                    val resumed = withTimeoutOrNull(maxOf(delayMs, FOREGROUND_WAIT_TIMEOUT_MS)) {
                        appActivityState.isInForegroundFlow.first { it }
                    }
                    if (resumed == true) {
                        delay(FOREGROUND_SETTLE_DELAY_MS)
                    }
                } else {
                    delay(delayMs)
                }
            }
        }
        val finalErr = lastError ?: IOException("OAuth code exchange failed.")
        if (finalErr is UnknownHostException) {
            throw IOException(
                "Unable to resolve oauth2.googleapis.com. Check network access or allow Background Data for ThreadLog and try again.",
                finalErr,
            )
        }
        throw finalErr
    }

    private class HttpStatusException(message: String) : Exception(message)

    private fun fetchUserInfoEmail(accessToken: String): String? = runCatching {
        val request = Request.Builder()
            .url(userInfoEndpointUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body?.string().orEmpty()
            json.decodeFromString<UserInfoDto>(body).email?.trim()?.takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    private fun extractEmailFromIdToken(idToken: String?): String? {
        if (idToken.isNullOrBlank()) return null
        val segments = idToken.split('.')
        if (segments.size < 2) return null
        return runCatching {
            val payloadBytes = Base64.getUrlDecoder().decode(segments[1])
            val payloadJson = String(payloadBytes, Charsets.UTF_8)
            json.decodeFromString<IdTokenPayloadDto>(payloadJson)
                .email
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun computeAuthState(settingsClientId: String?): GoogleAuthState {
        val effectiveClientId = settingsClientId?.trim()?.takeIf { it.isNotEmpty() }
            ?: googleOAuthConfig.webClientId.trim()
        if (effectiveClientId.isEmpty()) {
            return GoogleAuthState.NotConfigured
        }
        val tokens = tokenStore.readTokens()
        return if (tokens != null && (tokens.refreshToken.isNotBlank() || tokens.accessToken.isNotBlank())) {
            GoogleAuthState.Connected(email = tokens.email)
        } else {
            GoogleAuthState.SignedOut
        }
    }

    private fun clearPendingSession(target: PendingAuthSession) {
        synchronized(sessionLock) {
            if (pendingSession === target) {
                pendingSession = null
            }
        }
        runCatching { target.serverSocket.close() }
    }

    private fun bumpTokenStateRevision() {
        tokenStateRevision.value = tokenStateRevision.value + 1L
    }

    private fun generateUrlSafeRandom(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun computeS256Challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun isInvalidGrantError(statusCode: Int, responseBody: String): Boolean {
        if (statusCode != 400 && statusCode != 401) return false
        val parsed = runCatching { json.decodeFromString<OAuthErrorDto>(responseBody) }.getOrNull()
        return parsed?.error.equals("invalid_grant", ignoreCase = true) ||
            responseBody.contains("invalid_grant", ignoreCase = true)
    }

    private fun parseQueryParameters(rawUri: String): Map<String, String> {
        val query = runCatching { URI(rawUri).rawQuery }.getOrNull()
            ?: rawUri.substringAfter('?', "")
        if (query.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            val key = URLDecoder.decode(
                if (idx == -1) pair else pair.substring(0, idx),
                Charsets.UTF_8.name(),
            )
            val value = if (idx == -1) {
                ""
            } else {
                URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
            }
            result[key] = value
        }
        return result
    }

    private fun writeHttpResponse(
        socket: Socket,
        statusLine: String,
        htmlBody: String,
    ) {
        val bodyBytes = htmlBody.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append(statusLine).append("\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        val output = socket.getOutputStream()
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    private fun buildResultHtml(
        title: String,
        message: String,
        autoReturnToApp: Boolean = false,
    ): String {
        val returnUrl = "io.github.k8242.threadlog://oauth2redirect?completed=1"
        val refreshTag = if (autoReturnToApp) {
            """  <meta http-equiv="refresh" content="0;url=$returnUrl"/>"""
        } else {
            ""
        }
        val returnLink = if (autoReturnToApp) {
            """    <p><a class="btn" href="$returnUrl">Return to ThreadLog</a></p>"""
        } else {
            ""
        }
        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8"/>
              <meta name="viewport" content="width=device-width, initial-scale=1"/>
            $refreshTag
              <title>$title - ThreadLog</title>
              <style>
                body { font-family: system-ui, -apple-system, sans-serif; padding: 32px; text-align: center; color: #1f2937; }
                .card { max-width: 420px; margin: 40px auto; padding: 24px; border-radius: 12px; background: #f3f4f6; }
                .btn { display: inline-block; margin-top: 12px; padding: 10px 18px; border-radius: 8px; background: #1d4ed8; color: #fff; text-decoration: none; font-weight: 600; }
              </style>
            </head>
            <body>
              <div class="card">
                <h2>$title</h2>
                <p>$message</p>
            $returnLink
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private data class PendingAuthSession(
        val serverSocket: ServerSocket,
        val codeVerifier: String,
        val state: String,
        val redirectUri: String,
        val clientId: String,
    )

    @Serializable
    private data class TokenResponseDto(
        @SerialName("access_token") val accessToken: String = "",
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("expires_in") val expiresIn: Long? = null,
        @SerialName("id_token") val idToken: String? = null,
        @SerialName("scope") val scope: String? = null,
    )

    @Serializable
    private data class UserInfoDto(
        val email: String? = null,
    )

    @Serializable
    private data class IdTokenPayloadDto(
        val email: String? = null,
    )

    @Serializable
    private data class OAuthErrorDto(
        val error: String? = null,
    )

    companion object {
        const val DRIVE_FILE_SCOPE: String = "https://www.googleapis.com/auth/drive.file"
        const val OAUTH_SCOPES: String = "$DRIVE_FILE_SCOPE openid email"

        const val DEFAULT_AUTH_ENDPOINT: String = "https://accounts.google.com/o/oauth2/v2/auth"
        const val DEFAULT_TOKEN_ENDPOINT: String = "https://oauth2.googleapis.com/token"
        const val DEFAULT_USERINFO_ENDPOINT: String = "https://www.googleapis.com/oauth2/v3/userinfo"
        const val DEFAULT_REVOKE_ENDPOINT: String = "https://oauth2.googleapis.com/revoke"

        private const val LOOPBACK_HOST = "127.0.0.1"
        private const val CALLBACK_PATH = "/oauth2callback"
        private const val LOOPBACK_TIMEOUT_MS = 5 * 60 * 1000
        private const val CLIENT_READ_TIMEOUT_MS = 10_000
        private const val ACCESS_TOKEN_SKEW_MS = 60_000L
        private const val DEFAULT_EXPIRES_IN_SECONDS = 3600L
        private const val PKCE_VERIFIER_BYTES = 32 // 43 URL-safe Base64 chars
        private const val STATE_BYTES = 24
        private const val FOREGROUND_WAIT_TIMEOUT_MS = 15_000L
        private const val FOREGROUND_SETTLE_DELAY_MS = 150L
        private val DEFAULT_TOKEN_EXCHANGE_RETRY_DELAYS_MS = listOf(350L, 600L, 1_000L, 1_500L, 2_000L)

        private val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
