// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.feature.backup.cloud.KeystoreOAuthTokenStore
import io.github.k8242.threadlog.feature.backup.cloud.StoredOAuthTokens
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OAuthTokenStoreTest {

    @Test
    fun keystoreOAuthTokenStore_roundTripsTokensAndClientSecretGracefullyInRobolectric() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = KeystoreOAuthTokenStore(context)

        assertThat(store.readTokens()).isNull()
        assertThat(store.readClientSecret()).isNull()

        val tokens = StoredOAuthTokens(
            accessToken = "ya29.access-token",
            refreshToken = "1//refresh-token",
            expiresAtMs = 1_700_003_600_000L,
            email = "journal@example.com",
        )
        store.writeTokens(tokens)
        store.writeClientSecret("  GOCSPX-secret-123  ")

        // Verify persisted under the excluded SharedPreferences file name.
        val prefs = context.getSharedPreferences(KeystoreOAuthTokenStore.PREFS_NAME, Context.MODE_PRIVATE)
        assertThat(prefs.all).isNotEmpty()

        val reopened = KeystoreOAuthTokenStore(context)
        assertThat(reopened.readTokens()).isEqualTo(tokens)
        assertThat(reopened.readClientSecret()).isEqualTo("GOCSPX-secret-123")

        reopened.clearTokens()
        reopened.writeClientSecret(null)
        assertThat(reopened.readTokens()).isNull()
        assertThat(reopened.readClientSecret()).isNull()
    }
}
