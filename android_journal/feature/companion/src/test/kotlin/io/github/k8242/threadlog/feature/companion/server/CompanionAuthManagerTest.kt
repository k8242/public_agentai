// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import com.google.common.truth.Truth.assertThat
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import org.junit.Test

class CompanionAuthManagerTest {

    @Test
    fun initialPinIsSixNumericDigits() {
        val manager = CompanionAuthManager()
        assertThat(manager.currentPin).matches("^\\d{6}$")
    }

    @Test
    fun pairWithValidPinIssues256BitHexTokenAndValidatesIt() {
        val manager = CompanionAuthManager()
        val result = manager.pair(manager.currentPin)

        assertThat(result).isInstanceOf(CompanionAuthManager.PairResult.Success::class.java)
        val token = (result as CompanionAuthManager.PairResult.Success).token
        assertThat(token).matches("^[0-9a-f]{64}$")
        assertThat(manager.isValidToken(token)).isTrue()
        assertThat(manager.isValidToken("invalid-token")).isFalse()
        assertThat(manager.isValidToken(null)).isFalse()
        assertThat(manager.isValidToken("   ")).isFalse()
    }

    @Test
    fun pairRateLimitsFor30SecondsAfterFiveConsecutiveFailures() {
        val clock = AtomicLong(1_000_000L)
        val manager = CompanionAuthManager(
            clockMs = { clock.get() },
            secureRandom = SecureRandom(),
        )
        val wrongPin = if (manager.currentPin == "000000") "999999" else "000000"

        repeat(CompanionAuthManager.MAX_FAILED_ATTEMPTS) {
            assertThat(manager.pair(wrongPin)).isEqualTo(CompanionAuthManager.PairResult.InvalidPin)
        }

        // 6th attempt — even with the correct PIN — must be rate-limited for 30s.
        val lockedResult = manager.pair(manager.currentPin)
        assertThat(lockedResult).isInstanceOf(CompanionAuthManager.PairResult.RateLimited::class.java)
        val retryAfter = (lockedResult as CompanionAuthManager.PairResult.RateLimited).retryAfterSeconds
        assertThat(retryAfter).isEqualTo(30L)

        // Advance 10s -> still locked with ~20s remaining.
        clock.addAndGet(10_000L)
        val midLockResult = manager.pair(manager.currentPin)
        assertThat(midLockResult).isInstanceOf(CompanionAuthManager.PairResult.RateLimited::class.java)
        assertThat((midLockResult as CompanionAuthManager.PairResult.RateLimited).retryAfterSeconds)
            .isEqualTo(20L)

        // Advance remaining 20s -> unlocked and valid PIN succeeds.
        clock.addAndGet(20_000L)
        val unlockedResult = manager.pair(manager.currentPin)
        assertThat(unlockedResult).isInstanceOf(CompanionAuthManager.PairResult.Success::class.java)
    }

    @Test
    fun revokeTokenInvalidatesOnlyTargetToken() {
        val manager = CompanionAuthManager()
        val token1 = (manager.pair(manager.currentPin) as CompanionAuthManager.PairResult.Success).token
        val token2 = (manager.pair(manager.currentPin) as CompanionAuthManager.PairResult.Success).token

        assertThat(token1).isNotEqualTo(token2)
        manager.revokeToken(token1)

        assertThat(manager.isValidToken(token1)).isFalse()
        assertThat(manager.isValidToken(token2)).isTrue()
    }

    @Test
    fun rotatePinAndRevokeAllClearsAllTokensAndResetsLockout() {
        val clock = AtomicLong(5_000_000L)
        val manager = CompanionAuthManager(
            clockMs = { clock.get() },
            secureRandom = SecureRandom(),
        )
        val token = (manager.pair(manager.currentPin) as CompanionAuthManager.PairResult.Success).token
        val wrongPin = if (manager.currentPin == "111111") "222222" else "111111"

        repeat(CompanionAuthManager.MAX_FAILED_ATTEMPTS) {
            manager.pair(wrongPin)
        }
        assertThat(manager.pair(manager.currentPin))
            .isInstanceOf(CompanionAuthManager.PairResult.RateLimited::class.java)

        val newPin = manager.rotatePinAndRevokeAll()
        assertThat(newPin).matches("^\\d{6}$")
        assertThat(manager.currentPin).isEqualTo(newPin)
        assertThat(manager.isValidToken(token)).isFalse()

        // Lockout was cleared and the new PIN pairs immediately.
        val pairAfterRotate = manager.pair(newPin)
        assertThat(pairAfterRotate).isInstanceOf(CompanionAuthManager.PairResult.Success::class.java)
    }
}
