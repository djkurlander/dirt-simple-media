package com.kurlander.simplemedialauncher.security

import android.content.Context
import android.content.SharedPreferences

/**
 * App-private persistence for caregiver PIN hash, recovery code hash, and auth rate limits.
 * Never logs or stores plaintext PINs or recovery codes.
 */
class CaregiverAuthStore(
    context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    sealed class AuthResult {
        data object Success : AuthResult()
        data class LockedOut(val remainingSeconds: Long) : AuthResult()
        data class Failed(val attemptsUsed: Int, val lockoutSeconds: Long) : AuthResult()
        data object NotConfigured : AuthResult()
    }

    fun isPinConfigured(): Boolean = readHash(KEY_PIN_PREFIX) != null

    /**
     * Stores a new salted PIN hash and freshly generated salted recovery code hash.
     * Returns the plaintext one-time recovery code to show once to the caregiver.
     */
    fun configurePinAndGenerateRecovery(pin: String): String {
        require(PinVerifier.isValidPinFormat(pin)) { "PIN must be 4 to 12 digits" }
        val pinHash = PinVerifier.hashSecret(pin)
        val recoveryCode = PinVerifier.generateRecoveryCode()
        val recoveryHash = PinVerifier.hashSecret(PinVerifier.normalizeRecoveryCode(recoveryCode))
        prefs.edit().apply {
            writeHash(this, KEY_PIN_PREFIX, pinHash)
            writeHash(this, KEY_RECOVERY_PREFIX, recoveryHash)
            putInt(KEY_FAILURES, 0)
            putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        }.apply()
        return recoveryCode
    }

    fun remainingLockoutSeconds(): Long {
        val remMs = PinVerifier.remainingLockoutMs(readRateLimit(), clockMs())
        return if (remMs <= 0L) 0L else (remMs + 999L) / 1000L
    }

    fun verifyPin(pin: String): AuthResult = verifyStored(KEY_PIN_PREFIX, pin)

    fun verifyRecoveryCode(rawCode: String): AuthResult =
        verifyStored(KEY_RECOVERY_PREFIX, PinVerifier.normalizeRecoveryCode(rawCode))

    private fun verifyStored(prefix: String, candidate: String): AuthResult {
        val stored = readHash(prefix) ?: return AuthResult.NotConfigured
        val now = clockMs()
        val currentLimit = readRateLimit()
        val remMs = PinVerifier.remainingLockoutMs(currentLimit, now)
        if (remMs > 0L) {
            return AuthResult.LockedOut((remMs + 999L) / 1000L)
        }
        return if (PinVerifier.verifySecret(candidate, stored)) {
            writeRateLimit(PinVerifier.recordSuccess())
            AuthResult.Success
        } else {
            val nextLimit = PinVerifier.recordFailure(currentLimit, now)
            writeRateLimit(nextLimit)
            val nextLockoutMs = PinVerifier.remainingLockoutMs(nextLimit, now)
            AuthResult.Failed(
                attemptsUsed = nextLimit.consecutiveFailures,
                lockoutSeconds = if (nextLockoutMs <= 0L) 0L else (nextLockoutMs + 999L) / 1000L
            )
        }
    }

    private fun readHash(prefix: String): SaltedHash? {
        val salt = prefs.getString("${prefix}_salt", null) ?: return null
        val hash = prefs.getString("${prefix}_hash", null) ?: return null
        val iterations = prefs.getInt("${prefix}_iter", 0)
        if (iterations <= 0) return null
        return SaltedHash(salt, hash, iterations)
    }

    private fun writeHash(editor: SharedPreferences.Editor, prefix: String, value: SaltedHash) {
        editor.putString("${prefix}_salt", value.saltBase64)
        editor.putString("${prefix}_hash", value.hashBase64)
        editor.putInt("${prefix}_iter", value.iterations)
    }

    private fun readRateLimit(): RateLimitState = RateLimitState(
        consecutiveFailures = prefs.getInt(KEY_FAILURES, 0),
        lockoutUntilMs = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
    )

    private fun writeRateLimit(state: RateLimitState) {
        prefs.edit()
            .putInt(KEY_FAILURES, state.consecutiveFailures)
            .putLong(KEY_LOCKOUT_UNTIL_MS, state.lockoutUntilMs)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "caregiver_auth"
        private const val KEY_PIN_PREFIX = "pin"
        private const val KEY_RECOVERY_PREFIX = "recovery"
        private const val KEY_FAILURES = "auth_failures"
        private const val KEY_LOCKOUT_UNTIL_MS = "auth_lockout_until_ms"
    }
}
