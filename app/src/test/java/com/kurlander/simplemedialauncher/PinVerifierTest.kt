package com.kurlander.simplemedialauncher

import com.kurlander.simplemedialauncher.security.MultiTapGate
import com.kurlander.simplemedialauncher.security.PinVerifier
import com.kurlander.simplemedialauncher.security.RateLimitState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinVerifierTest {
    @Test fun pinFormatRequiresFourToTwelveDigits() {
        assertTrue(PinVerifier.isValidPinFormat("1234"))
        assertTrue(PinVerifier.isValidPinFormat("987654321012"))
        assertFalse(PinVerifier.isValidPinFormat("123"))
        assertFalse(PinVerifier.isValidPinFormat("1234567890123"))
        assertFalse(PinVerifier.isValidPinFormat("12ab"))
        assertFalse(PinVerifier.isValidPinFormat(""))
    }

    @Test fun saltedHashVerifiesMatchingPinAndUsesUniqueSalts() {
        val hash1 = PinVerifier.hashSecret("482910", iterations = 20_000)
        val hash2 = PinVerifier.hashSecret("482910", iterations = 20_000)
        assertNotEquals(hash1.saltBase64, hash2.saltBase64)
        assertNotEquals(hash1.hashBase64, hash2.hashBase64)
        assertTrue(PinVerifier.verifySecret("482910", hash1))
        assertTrue(PinVerifier.verifySecret("482910", hash2))
        assertFalse(PinVerifier.verifySecret("482911", hash1))
    }

    @Test fun recoveryCodeFormatNormalizationAndVerification() {
        val code = PinVerifier.generateRecoveryCode()
        assertTrue(PinVerifier.isValidRecoveryCodeFormat(code))
        assertEquals(14, code.length) // XXXX-XXXX-XXXX
        val normalized = PinVerifier.normalizeRecoveryCode("  ${code.lowercase()} ")
        val hashed = PinVerifier.hashSecret(normalized, iterations = 20_000)
        assertTrue(PinVerifier.verifySecret(PinVerifier.normalizeRecoveryCode(code.replace("-", "")), hashed))
        assertFalse(PinVerifier.isValidRecoveryCodeFormat("BAD-0000-1111")) // 0 and 1 excluded
    }

    @Test fun rateLimitTriggersAfterFiveFailuresAndEscalates() {
        var state = RateLimitState()
        val t0 = 1_000_000L
        repeat(4) {
            state = PinVerifier.recordFailure(state, t0)
            assertEquals(0L, PinVerifier.remainingLockoutMs(state, t0))
        }
        state = PinVerifier.recordFailure(state, t0) // 5th failure
        assertEquals(30_000L, PinVerifier.remainingLockoutMs(state, t0))
        state = PinVerifier.recordFailure(state, t0 + 30_000L) // 6th failure
        assertEquals(60_000L, PinVerifier.remainingLockoutMs(state, t0 + 30_000L))
        state = PinVerifier.recordFailure(state, t0 + 90_000L) // 7th failure
        assertEquals(120_000L, PinVerifier.remainingLockoutMs(state, t0 + 90_000L))
        state = PinVerifier.recordFailure(state, t0 + 210_000L) // 8th failure
        assertEquals(300_000L, PinVerifier.remainingLockoutMs(state, t0 + 210_000L))

        val reset = PinVerifier.recordSuccess()
        assertEquals(0, reset.consecutiveFailures)
        assertEquals(0L, reset.lockoutUntilMs)
    }

    @Test fun multiTapGateRequiresFiveTapsInsideWindow() {
        val gate = MultiTapGate(requiredTaps = 5, windowMs = 3_000L)
        assertFalse(gate.recordTap(1_000L))
        assertFalse(gate.recordTap(1_500L))
        assertFalse(gate.recordTap(2_000L))
        assertFalse(gate.recordTap(2_500L))
        assertTrue(gate.recordTap(3_000L))

        // Slow taps expire and do not trigger
        assertFalse(gate.recordTap(10_000L))
        assertFalse(gate.recordTap(12_000L))
        assertFalse(gate.recordTap(14_000L))
        assertFalse(gate.recordTap(16_000L))
        assertFalse(gate.recordTap(18_000L))
    }
}
