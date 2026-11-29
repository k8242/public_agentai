// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil

/**
 * Manages ephemeral 6-digit pairing PINs, constant-time PIN verification with rate-limiting,
 * and active 256-bit Bearer session tokens for the local Wi-Fi Companion Server.
 */
@Singleton
class CompanionAuthManager(
    private val clockMs: () -> Long,
    private val secureRandom: SecureRandom,
) {
    @Inject
    constructor() : this(
        clockMs = { System.currentTimeMillis() },
        secureRandom = SecureRandom(),
    )

    sealed interface PairResult {
        data class Success(val token: String) : PairResult
        data object InvalidPin : PairResult
        data class RateLimited(val retryAfterSeconds: Long) : PairResult
    }

    private val lock = Any()
    private val activeTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var pinValue: String = generateSixDigitPin()
    private var consecutiveFailures: Int = 0
    private var lockedUntilMs: Long = 0L

    val currentPin: String
        get() = pinValue

    fun pair(pin: String): PairResult = synchronized(lock) {
        val now = clockMs()
        if (lockedUntilMs > now) {
            val remainingSeconds = ceil((lockedUntilMs - now) / 1000.0).toLong().coerceAtLeast(1L)
            return@synchronized PairResult.RateLimited(retryAfterSeconds = remainingSeconds)
        }

        val normalizedInput = pin.trim()
        val expectedBytes = pinValue.toByteArray(StandardCharsets.UTF_8)
        val actualBytes = normalizedInput.toByteArray(StandardCharsets.UTF_8)
        val matches = MessageDigest.isEqual(expectedBytes, actualBytes)

        if (matches) {
            consecutiveFailures = 0
            lockedUntilMs = 0L
            val token = generateSessionToken()
            activeTokens.add(token)
            PairResult.Success(token)
        } else {
            consecutiveFailures += 1
            if (consecutiveFailures >= MAX_FAILED_ATTEMPTS) {
                lockedUntilMs = now + LOCKOUT_DURATION_MS
                consecutiveFailures = 0
            }
            PairResult.InvalidPin
        }
    }

    fun isValidToken(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        return activeTokens.contains(token)
    }

    fun revokeToken(token: String) {
        if (token.isNotBlank()) {
            activeTokens.remove(token)
        }
    }

    fun rotatePinAndRevokeAll(): String = synchronized(lock) {
        activeTokens.clear()
        consecutiveFailures = 0
        lockedUntilMs = 0L
        val nextPin = generateSixDigitPin()
        pinValue = nextPin
        nextPin
    }

    private fun generateSixDigitPin(): String {
        val number = secureRandom.nextInt(1_000_000)
        return String.format(Locale.US, "%06d", number)
    }

    private fun generateSessionToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val value = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[value ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
        }
        return String(chars)
    }

    companion object {
        const val MAX_FAILED_ATTEMPTS: Int = 5
        const val LOCKOUT_DURATION_MS: Long = 30_000L
        private const val TOKEN_BYTES: Int = 32
        private const val HEX_CHARS: String = "0123456789abcdef"
    }
}
