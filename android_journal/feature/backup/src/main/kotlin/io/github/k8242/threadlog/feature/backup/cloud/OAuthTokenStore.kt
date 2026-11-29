// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup.cloud

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class StoredOAuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
    val email: String? = null,
)

/**
 * Persistent encrypted store for Google OAuth 2.0 tokens and optional user-provided client secret.
 */
interface OAuthTokenStore {
    fun readTokens(): StoredOAuthTokens?
    fun writeTokens(tokens: StoredOAuthTokens)
    fun clearTokens()
    fun readClientSecret(): String?
    fun writeClientSecret(secret: String?)
}

/**
 * [OAuthTokenStore] backed by Android Keystore AES-256-GCM encryption stored in private
 * `SharedPreferences` excluded from Android Auto Backup (`threadlog_oauth_secure`).
 *
 * Gracefully falls back when `AndroidKeyStore` is unavailable (e.g., Robolectric/JVM unit tests).
 */
@Singleton
class KeystoreOAuthTokenStore @Inject constructor(
    @ApplicationContext context: Context,
) : OAuthTokenStore {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    override fun readTokens(): StoredOAuthTokens? {
        val raw = prefs.getString(KEY_TOKENS, null) ?: return null
        val decrypted = decrypt(raw) ?: return null
        return runCatching { json.decodeFromString<StoredOAuthTokens>(decrypted) }.getOrNull()
    }

    override fun writeTokens(tokens: StoredOAuthTokens) {
        val serialized = json.encodeToString(tokens)
        val encrypted = encrypt(serialized)
        prefs.edit().putString(KEY_TOKENS, encrypted).apply()
    }

    override fun clearTokens() {
        prefs.edit().remove(KEY_TOKENS).apply()
    }

    override fun readClientSecret(): String? {
        val raw = prefs.getString(KEY_CLIENT_SECRET, null) ?: return null
        return decrypt(raw)?.trim()?.takeIf { it.isNotEmpty() }
    }

    override fun writeClientSecret(secret: String?) {
        val trimmed = secret?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed == null) {
            prefs.edit().remove(KEY_CLIENT_SECRET).apply()
        } else {
            val encrypted = encrypt(trimmed)
            prefs.edit().putString(KEY_CLIENT_SECRET, encrypted).apply()
        }
    }

    private fun encrypt(plaintext: String): String {
        val key = getOrCreateKeystoreKey()
        if (key != null) {
            val encrypted = runCatching {
                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val iv = cipher.iv
                val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
                val combined = ByteArray(iv.size + ciphertext.size)
                System.arraycopy(iv, 0, combined, 0, iv.size)
                System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
                PREFIX_KEYSTORE_GCM + Base64.getEncoder().encodeToString(combined)
            }.getOrNull()
            if (encrypted != null) {
                return encrypted
            }
        }
        // Fallback only used when AndroidKeyStore is unavailable (such as Robolectric JVM tests).
        return PREFIX_FALLBACK + Base64.getEncoder().encodeToString(plaintext.toByteArray(Charsets.UTF_8))
    }

    private fun decrypt(encoded: String): String? = when {
        encoded.startsWith(PREFIX_KEYSTORE_GCM) -> {
            val key = getOrCreateKeystoreKey() ?: return null
            runCatching {
                val combined = Base64.getDecoder().decode(encoded.removePrefix(PREFIX_KEYSTORE_GCM))
                if (combined.size <= GCM_IV_LENGTH_BYTES) return null
                val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
                val ciphertext = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)
                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            }.getOrNull()
        }

        encoded.startsWith(PREFIX_FALLBACK) -> {
            runCatching {
                String(
                    Base64.getDecoder().decode(encoded.removePrefix(PREFIX_FALLBACK)),
                    Charsets.UTF_8,
                )
            }.getOrNull()
        }

        else -> null
    }

    private fun getOrCreateKeystoreKey(): SecretKey? = runCatching {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            return@runCatching existing
        }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }.getOrNull()

    companion object {
        const val PREFS_NAME: String = "threadlog_oauth_secure"
        const val KEY_ALIAS: String = "threadlog_oauth_aes_key"

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128

        private const val KEY_TOKENS = "oauth_tokens_blob"
        private const val KEY_CLIENT_SECRET = "oauth_client_secret_blob"
        private const val PREFIX_KEYSTORE_GCM = "v1:"
        private const val PREFIX_FALLBACK = "v0:"
    }
}
