package com.kurlander.simplemedialauncher.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class SaltedHash(
    val saltBase64: String,
    val hashBase64: String,
    val iterations: Int
)

data class RateLimitState(
    val consecutiveFailures: Int = 0,
    val lockoutUntilMs: Long = 0L
)

/**
 * Salted PBKDF2-HMAC-SHA256 verifier, recovery code generator, and rate limiter.
 * Pure JVM logic so it can be unit-tested without Android framework dependencies.
 */
object PinVerifier {
    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 12
    const val DEFAULT_ITERATIONS = 120_000
    const val MAX_FAILURES_BEFORE_LOCKOUT = 5
    private const val SALT_BYTES = 16
    private const val KEY_BITS = 256
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val RECOVERY_GROUPS = 3
    private const val RECOVERY_GROUP_LENGTH = 4

    private val secureRandom = SecureRandom()

    fun isValidPinFormat(pin: String): Boolean =
        pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }

    fun hashSecret(
        secret: String,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = secureRandom
    ): SaltedHash {
        require(secret.isNotEmpty()) { "Secret must not be empty" }
        require(iterations >= 10_000) { "Iteration count too low" }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val derived = derive(secret.toCharArray(), salt, iterations)
        val encoder = Base64.getEncoder()
        return SaltedHash(
            saltBase64 = encoder.encodeToString(salt),
            hashBase64 = encoder.encodeToString(derived),
            iterations = iterations
        )
    }

    fun verifySecret(secret: String, stored: SaltedHash): Boolean {
        if (secret.isEmpty() || stored.iterations < 10_000) return false
        return try {
            val decoder = Base64.getDecoder()
            val salt = decoder.decode(stored.saltBase64)
            val expected = decoder.decode(stored.hashBase64)
            val actual = derive(secret.toCharArray(), salt, stored.iterations)
            MessageDigest.isEqual(actual, expected)
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun generateRecoveryCode(random: SecureRandom = secureRandom): String {
        val groups = (0 until RECOVERY_GROUPS).map {
            buildString(RECOVERY_GROUP_LENGTH) {
                repeat(RECOVERY_GROUP_LENGTH) {
                    append(RECOVERY_ALPHABET[random.nextInt(RECOVERY_ALPHABET.length)])
                }
            }
        }
        return groups.joinToString("-")
    }

    /** Normalizes case and strips dashes/whitespace before hashing or verifying. */
    fun normalizeRecoveryCode(raw: String): String =
        raw.uppercase().filter { it.isLetterOrDigit() }

    fun isValidRecoveryCodeFormat(raw: String): Boolean {
        val normalized = normalizeRecoveryCode(raw)
        return normalized.length == RECOVERY_GROUPS * RECOVERY_GROUP_LENGTH &&
            normalized.all { it in RECOVERY_ALPHABET }
    }

    fun remainingLockoutMs(state: RateLimitState, nowMs: Long): Long =
        (state.lockoutUntilMs - nowMs).coerceAtLeast(0L)

    fun recordFailure(state: RateLimitState, nowMs: Long): RateLimitState {
        val failures = state.consecutiveFailures + 1
        val cooldownMs = when {
            failures < MAX_FAILURES_BEFORE_LOCKOUT -> 0L
            failures == MAX_FAILURES_BEFORE_LOCKOUT -> 30_000L
            failures == MAX_FAILURES_BEFORE_LOCKOUT + 1 -> 60_000L
            failures == MAX_FAILURES_BEFORE_LOCKOUT + 2 -> 120_000L
            else -> 300_000L
        }
        return RateLimitState(
            consecutiveFailures = failures,
            lockoutUntilMs = if (cooldownMs > 0L) nowMs + cooldownMs else 0L
        )
    }

    fun recordSuccess(): RateLimitState = RateLimitState(0, 0L)

    private fun derive(chars: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}
