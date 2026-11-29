// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.WeekStart
import io.github.k8242.threadlog.core.model.contract.GoogleAuthState
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import io.github.k8242.threadlog.feature.backup.cloud.GoogleOAuthConfig
import io.github.k8242.threadlog.feature.backup.cloud.OAuthTokenStore
import io.github.k8242.threadlog.feature.backup.cloud.StoredOAuthTokens
import io.github.k8242.threadlog.feature.backup.cloud.WebOAuthGoogleAuthProvider
import java.net.URLDecoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class WebOAuthGoogleAuthProviderTest {

    private lateinit var server: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var tokenStore: InMemoryTokenStore
    private lateinit var settingsRepository: FakeSettingsRepository
    private var currentTimeMs: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        okHttpClient = OkHttpClient()
        tokenStore = InMemoryTokenStore()
        settingsRepository = FakeSettingsRepository(UserSettings())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun createProvider(
        buildConfigClientId: String = "",
    ): WebOAuthGoogleAuthProvider = WebOAuthGoogleAuthProvider(
        googleOAuthConfig = object : GoogleOAuthConfig {
            override val webClientId: String = buildConfigClientId
        },
        settingsRepository = settingsRepository,
        tokenStore = tokenStore,
        okHttpClient = okHttpClient,
        tokenEndpointUrl = server.url("/token").toString(),
        userInfoEndpointUrl = server.url("/userinfo").toString(),
        revokeEndpointUrl = server.url("/revoke").toString(),
        authEndpointUrl = "https://accounts.google.com/o/oauth2/v2/auth",
        clock = { currentTimeMs },
    )

    @Test
    fun loopbackPkceFlow_verifiesS256ChallengeExchangesCodeAndResolvesEmailFromUserInfo() = runTest {
        val provider = createProvider()
        assertThat(provider.isConfigured()).isFalse()
        assertThat(provider.observeAuthState().first()).isEqualTo(GoogleAuthState.NotConfigured)

        provider.updateOAuthCredentials(
            clientId = "desktop-client-123.apps.googleusercontent.com",
            clientSecret = "secret-xyz",
        )
        assertThat(provider.isConfigured()).isTrue()
        assertThat(provider.hasStoredClientSecret()).isTrue()
        assertThat(provider.observeAuthState().first()).isEqualTo(GoogleAuthState.SignedOut)

        val authUrl = provider.prepareWebSignInUrl().getOrThrow()
        val parsedAuthUrl = authUrl.toHttpUrl()
        assertThat(parsedAuthUrl.queryParameter("client_id"))
            .isEqualTo("desktop-client-123.apps.googleusercontent.com")
        assertThat(parsedAuthUrl.queryParameter("response_type")).isEqualTo("code")
        assertThat(parsedAuthUrl.queryParameter("scope")).isEqualTo(WebOAuthGoogleAuthProvider.OAUTH_SCOPES)
        assertThat(parsedAuthUrl.queryParameter("access_type")).isEqualTo("offline")
        assertThat(parsedAuthUrl.queryParameter("prompt")).isEqualTo("consent")
        assertThat(parsedAuthUrl.queryParameter("code_challenge_method")).isEqualTo("S256")

        val redirectUri = parsedAuthUrl.queryParameter("redirect_uri")!!
        val codeChallenge = parsedAuthUrl.queryParameter("code_challenge")!!
        val state = parsedAuthUrl.queryParameter("state")!!
        assertThat(redirectUri).startsWith("http://127.0.0.1:")
        assertThat(redirectUri).endsWith("/oauth2callback")

        // Enqueue MockWebServer responses for /token and /userinfo fallback (no id_token returned).
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"access-initial","refresh_token":"refresh-1","expires_in":3600}""",
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"email":"alice@example.com"}"""),
        )

        val signInDeferred = async(Dispatchers.IO) { provider.awaitPendingSignIn() }

        // Simulate browser redirect hitting the ephemeral loopback HTTP server.
        val callbackUrl = "$redirectUri?code=auth-code-777&state=$state"
        val browserHtml = withContext(Dispatchers.IO) {
            okHttpClient.newCall(Request.Builder().url(callbackUrl).get().build()).execute().use { resp ->
                assertThat(resp.code).isEqualTo(200)
                resp.body?.string().orEmpty()
            }
        }
        assertThat(browserHtml).contains("Signed in to ThreadLog!")

        val signInResult = signInDeferred.await()
        assertThat(signInResult.isSuccess).isTrue()
        assertThat(signInResult.getOrNull()).isEqualTo("alice@example.com")
        assertThat(provider.observeAuthState().first())
            .isEqualTo(GoogleAuthState.Connected("alice@example.com"))

        // Verify PKCE S256 code_verifier sent to /token matches code_challenge from auth URL.
        val tokenReq = server.takeRequest()
        assertThat(tokenReq.path).isEqualTo("/token")
        val formParams = parseFormBody(tokenReq.body.readUtf8())
        assertThat(formParams["grant_type"]).isEqualTo("authorization_code")
        assertThat(formParams["code"]).isEqualTo("auth-code-777")
        assertThat(formParams["redirect_uri"]).isEqualTo(redirectUri)
        assertThat(formParams["client_id"]).isEqualTo("desktop-client-123.apps.googleusercontent.com")
        assertThat(formParams["client_secret"]).isEqualTo("secret-xyz")

        val verifier = formParams["code_verifier"]!!
        assertThat(verifier.length).isAtLeast(43)
        val recomputedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
        )
        assertThat(recomputedChallenge).isEqualTo(codeChallenge)

        // Verify /userinfo called with Bearer token.
        val userInfoReq = server.takeRequest()
        assertThat(userInfoReq.path).isEqualTo("/userinfo")
        assertThat(userInfoReq.getHeader("Authorization")).isEqualTo("Bearer access-initial")

        // Verify cached token returned without hitting /token again.
        assertThat(provider.getAccessToken().getOrThrow()).isEqualTo("access-initial")
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun loopbackFlow_rejectsStateMismatchForCsrfProtection() = runTest {
        val provider = createProvider(buildConfigClientId = "client-csrf")
        val authUrl = provider.prepareWebSignInUrl().getOrThrow()
        val redirectUri = authUrl.toHttpUrl().queryParameter("redirect_uri")!!

        val signInDeferred = async(Dispatchers.IO) { provider.awaitPendingSignIn() }
        withContext(Dispatchers.IO) {
            okHttpClient.newCall(
                Request.Builder().url("$redirectUri?code=abc&state=wrong-state").get().build(),
            ).execute().use { assertThat(it.code).isEqualTo(400) }
        }

        val result = signInDeferred.await()
        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(SecurityException::class.java)
        assertThat(tokenStore.readTokens()).isNull()
    }

    @Test
    fun handleRedirectUri_extractsEmailFromIdTokenJwtAndRefreshesOnExpiryAndInvalidation() = runTest {
        val provider = createProvider(buildConfigClientId = "client-jwt")
        val authUrl = provider.prepareWebSignInUrl().getOrThrow()
        val state = authUrl.toHttpUrl().queryParameter("state")!!

        val jwtPayload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"123","email":"jwt-user@example.com"}""".toByteArray(Charsets.UTF_8))
        val fakeIdToken = "eyJhbGciOiJSUzI1NiJ9.$jwtPayload.signature"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"tok-1","refresh_token":"ref-keep-me","expires_in":3600,"id_token":"$fakeIdToken"}""",
                ),
        )

        val email = provider.handleRedirectUri(
            "threadlog://oauth2callback?code=custom-code&state=$state",
        ).getOrThrow()
        assertThat(email).isEqualTo("jwt-user@example.com")
        // /userinfo should NOT be called since email was resolved from id_token JWT.
        assertThat(server.requestCount).isEqualTo(1)
        server.takeRequest()

        // Force invalidation -> next getAccessToken() must perform refresh_token exchange.
        provider.invalidateAccessToken()
        assertThat(tokenStore.readTokens()?.expiresAtMs).isEqualTo(0L)

        // Google often omits refresh_token on refresh responses; existing refreshToken must be preserved!
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"tok-refreshed","expires_in":1800}"""),
        )
        val refreshed = provider.getAccessToken().getOrThrow()
        assertThat(refreshed).isEqualTo("tok-refreshed")
        assertThat(tokenStore.readTokens()?.refreshToken).isEqualTo("ref-keep-me")
        assertThat(tokenStore.readTokens()?.email).isEqualTo("jwt-user@example.com")

        val refreshReq = server.takeRequest()
        val refreshParams = parseFormBody(refreshReq.body.readUtf8())
        assertThat(refreshParams["grant_type"]).isEqualTo("refresh_token")
        assertThat(refreshParams["refresh_token"]).isEqualTo("ref-keep-me")
        assertThat(refreshParams["client_id"]).isEqualTo("client-jwt")

        // Advance clock past expiry minus 60s skew -> triggers refresh -> server returns invalid_grant!
        currentTimeMs += 1800_000L
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":"invalid_grant","error_description":"Token has been expired or revoked."}"""),
        )
        val expiredResult = provider.getAccessToken()
        assertThat(expiredResult.isFailure).isTrue()
        assertThat(expiredResult.exceptionOrNull()?.message)
            .isEqualTo("Google session expired. Please sign in again.")
        assertThat(tokenStore.readTokens()).isNull()
        assertThat(provider.observeAuthState().first()).isEqualTo(GoogleAuthState.SignedOut)
    }

    @Test
    fun signOut_revokesRefreshTokenClearsStoreAndTransitionsToSignedOut() = runTest {
        val provider = createProvider(buildConfigClientId = "client-signout")
        tokenStore.writeTokens(
            StoredOAuthTokens(
                accessToken = "tok-active",
                refreshToken = "ref-to-revoke",
                expiresAtMs = currentTimeMs + 3_600_000L,
                email = "bob@example.com",
            ),
        )
        assertThat(provider.observeAuthState().first())
            .isEqualTo(GoogleAuthState.Connected("bob@example.com"))

        server.enqueue(MockResponse().setResponseCode(200))
        provider.signOut()

        val revokeReq = server.takeRequest()
        assertThat(revokeReq.path).isEqualTo("/revoke")
        assertThat(parseFormBody(revokeReq.body.readUtf8())["token"]).isEqualTo("ref-to-revoke")
        assertThat(tokenStore.readTokens()).isNull()
        assertThat(provider.observeAuthState().first()).isEqualTo(GoogleAuthState.SignedOut)
    }

    @Test
    fun tokenExchange_retriesWhenBackgroundDnsFailsAndSucceedsOnceForegrounded() = runTest {
        val activityState = AppActivityState().apply { isInForeground = false }
        val attempts = AtomicInteger(0)
        val flakyClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().url.encodedPath == "/token" && attempts.incrementAndGet() == 1) {
                    throw UnknownHostException("Unable to resolve host \"oauth2.googleapis.com\"")
                }
                chain.proceed(chain.request())
            }
            .build()

        val provider = WebOAuthGoogleAuthProvider(
            googleOAuthConfig = object : GoogleOAuthConfig {
                override val webClientId: String = "client-dns-retry"
            },
            settingsRepository = settingsRepository,
            tokenStore = tokenStore,
            okHttpClient = flakyClient,
            appActivityState = activityState,
            tokenEndpointUrl = server.url("/token").toString(),
            userInfoEndpointUrl = server.url("/userinfo").toString(),
            revokeEndpointUrl = server.url("/revoke").toString(),
            authEndpointUrl = "https://accounts.google.com/o/oauth2/v2/auth",
            clock = { currentTimeMs },
            tokenExchangeRetryDelaysMs = listOf(20L, 20L),
        )

        val authUrl = provider.prepareWebSignInUrl().getOrThrow().toHttpUrl()
        val state = authUrl.queryParameter("state")!!
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"tok-after-fg","refresh_token":"ref-fg","expires_in":3600}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"email":"fg@example.com"}"""),
        )

        val exchangeJob = async(Dispatchers.IO) {
            provider.handleRedirectUri("io.github.k8242.threadlog:/oauth2redirect?code=ok-code&state=$state")
        }

        // Wait briefly for the first attempt to fail with UnknownHostException while backgrounded,
        // then bring the app to the foreground so the retry wakes up immediately.
        withContext(Dispatchers.IO) {
            while (attempts.get() < 1) {
                delay(10L)
            }
            activityState.isInForeground = true
        }

        val result = exchangeJob.await()
        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo("fg@example.com")
        assertThat(attempts.get()).isEqualTo(2)

        // Return-to-app deep link with completed=1 is a clean no-op even with no pending session.
        val completedResult = provider.handleRedirectUri("io.github.k8242.threadlog://oauth2redirect?completed=1")
        assertThat(completedResult.isSuccess).isTrue()
        assertThat(completedResult.getOrNull()).isEqualTo("fg@example.com")
    }

    @Test
    fun tokenExchange_rejectsTokenMissingDriveFileScopeAndPreservesSavedSecretOnClientIdEdit() = runTest {
        val provider = createProvider()
        provider.updateOAuthCredentials(
            clientId = "desktop-client-1.apps.googleusercontent.com",
            clientSecret = "GOCSPX-initial-secret",
        )
        assertThat(provider.hasStoredClientSecret()).isTrue()

        // Updating only Client ID with blank/null secret must preserve the already-saved secret.
        provider.updateOAuthCredentials(
            clientId = "desktop-client-2.apps.googleusercontent.com",
            clientSecret = null,
        )
        assertThat(provider.hasStoredClientSecret()).isTrue()
        assertThat(tokenStore.readClientSecret()).isEqualTo("GOCSPX-initial-secret")

        // If Google returns a token whose granted scopes omit drive.file, fail clearly without storing tokens.
        val authUrl = provider.prepareWebSignInUrl().getOrThrow().toHttpUrl()
        val state = authUrl.queryParameter("state")!!
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"access_token":"tok-no-drive","refresh_token":"ref-no-drive","expires_in":3600,"scope":"openid https://www.googleapis.com/auth/userinfo.email"}""",
                ),
        )
        val result = provider.handleRedirectUri("io.github.k8242.threadlog:/oauth2redirect?code=ok&state=$state")
        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()?.message).contains("drive.file")
        assertThat(tokenStore.readTokens()).isNull()
        assertThat(provider.observeAuthState().first()).isEqualTo(GoogleAuthState.SignedOut)

        // Clearing Client ID clears the saved secret too.
        provider.updateOAuthCredentials(clientId = "", clientSecret = null)
        assertThat(provider.hasStoredClientSecret()).isFalse()
    }

    private fun parseFormBody(raw: String): Map<String, String> =
        raw.split('&')
            .filter { it.isNotBlank() }
            .associate { pair ->
                val idx = pair.indexOf('=')
                val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                key to value
            }

    private class InMemoryTokenStore : OAuthTokenStore {
        private var tokens: StoredOAuthTokens? = null
        private var secret: String? = null

        override fun readTokens(): StoredOAuthTokens? = tokens
        override fun writeTokens(tokens: StoredOAuthTokens) {
            this.tokens = tokens
        }

        override fun clearTokens() {
            this.tokens = null
        }

        override fun readClientSecret(): String? = secret
        override fun writeClientSecret(secret: String?) {
            this.secret = secret?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    private class FakeSettingsRepository(initial: UserSettings) : SettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<UserSettings> = state
        override suspend fun getSettings(): UserSettings = state.value
        override suspend fun setWeekStart(weekStart: WeekStart) {
            state.value = state.value.copy(weekStart = weekStart)
        }

        override suspend fun setOfflineOnlyLinks(enabled: Boolean) {
            state.value = state.value.copy(offlineOnlyLinks = enabled)
        }

        override suspend fun setShowHiddenAutoTagsInChat(show: Boolean) {
            state.value = state.value.copy(showHiddenAutoTagsInChat = show)
        }

        override suspend fun setScheduledBackupCadence(cadence: BackupCadence) {
            state.value = state.value.copy(scheduledBackupCadence = cadence)
        }

        override suspend fun updateSyncLinks(
            spreadsheetId: String?,
            mediaFolderId: String?,
            lastExportIso: String?,
        ) {
            state.value = state.value.copy(
                linkedSpreadsheetId = spreadsheetId,
                linkedMediaFolderId = mediaFolderId,
                lastExportIso = lastExportIso,
            )
        }

        override suspend fun setGoogleOAuthClientId(clientId: String?) {
            state.value = state.value.copy(googleOAuthClientId = clientId)
        }
    }
}
