package com.kurlander.dirtsimplemedia.security

import android.content.Context
import android.content.SharedPreferences

/**
 * App-private persistence for caregiver PIN hash, editable override PIN hash, and auth rate limits.
 * Never logs or stores plaintext PINs.
 *
 * By default, a caregiver override PIN is initialized to [DEFAULT_OVERRIDE_PIN] (the first 8 digits
 * of pi) so caregivers can recover access without storing a generated recovery key, and can
 * customize or disable the override PIN in Caregiver Settings at any time.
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

    fun isOverridePinEnabled(): Boolean = !prefs.getBoolean(KEY_OVERRIDE_DISABLED, false)

    fun isDefaultOverridePinActive(): Boolean =
        isOverridePinEnabled() && !prefs.getBoolean(KEY_OVERRIDE_CUSTOMIZED, false)

    /**
     * Stores a new salted primary PIN hash, and optionally updates the override PIN.
     * - If [overridePin] is null: preserves any existing override PIN, or initializes
     *   [DEFAULT_OVERRIDE_PIN] if none has been configured yet (and not explicitly disabled).
     * - If [overridePin] is blank: disables the override PIN.
     * - Otherwise: validates and stores [overridePin] as the custom (or default) override PIN.
     */
    fun configurePin(pin: String, overridePin: String? = null) {
        require(PinVerifier.isValidPinFormat(pin)) { "PIN must be 4 to 12 digits" }
        val pinHash = PinVerifier.hashSecret(pin)
        val editor = prefs.edit()
        writeHash(editor, KEY_PIN_PREFIX, pinHash)

        when {
            overridePin == null -> {
                if (isOverridePinEnabled() && readHash(KEY_OVERRIDE_PREFIX) == null) {
                    writeHash(editor, KEY_OVERRIDE_PREFIX, PinVerifier.hashSecret(DEFAULT_OVERRIDE_PIN))
                    editor.putBoolean(KEY_OVERRIDE_DISABLED, false)
                    editor.putBoolean(KEY_OVERRIDE_CUSTOMIZED, false)
                }
            }
            overridePin.isEmpty() -> {
                clearHash(editor, KEY_OVERRIDE_PREFIX)
                editor.putBoolean(KEY_OVERRIDE_DISABLED, true)
                editor.putBoolean(KEY_OVERRIDE_CUSTOMIZED, true)
            }
            else -> {
                require(PinVerifier.isValidPinFormat(overridePin)) { "Override PIN must be 4 to 12 digits" }
                writeHash(editor, KEY_OVERRIDE_PREFIX, PinVerifier.hashSecret(overridePin))
                editor.putBoolean(KEY_OVERRIDE_DISABLED, false)
                editor.putBoolean(KEY_OVERRIDE_CUSTOMIZED, overridePin != DEFAULT_OVERRIDE_PIN)
            }
        }

        editor.putInt(KEY_FAILURES, 0)
        editor.putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        editor.apply()
    }

    /** Updates the editable override PIN (4–12 digits). */
    fun setOverridePin(overridePin: String) {
        require(PinVerifier.isValidPinFormat(overridePin)) { "Override PIN must be 4 to 12 digits" }
        val hash = PinVerifier.hashSecret(overridePin)
        prefs.edit().apply {
            writeHash(this, KEY_OVERRIDE_PREFIX, hash)
            putBoolean(KEY_OVERRIDE_DISABLED, false)
            putBoolean(KEY_OVERRIDE_CUSTOMIZED, overridePin != DEFAULT_OVERRIDE_PIN)
        }.apply()
    }

    /** Resets the override PIN back to [DEFAULT_OVERRIDE_PIN]. */
    fun resetOverridePinToDefault() {
        setOverridePin(DEFAULT_OVERRIDE_PIN)
    }

    /** Disables the override PIN so only the primary caregiver PIN unlocks settings. */
    fun disableOverridePin() {
        prefs.edit().apply {
            clearHash(this, KEY_OVERRIDE_PREFIX)
            putBoolean(KEY_OVERRIDE_DISABLED, true)
            putBoolean(KEY_OVERRIDE_CUSTOMIZED, true)
        }.apply()
    }

    fun remainingLockoutSeconds(): Long {
        val remMs = PinVerifier.remainingLockoutMs(readRateLimit(), clockMs())
        return if (remMs <= 0L) 0L else (remMs + 999L) / 1000L
    }

    /**
     * Verifies [pin] against the primary caregiver PIN and (if enabled) the override PIN.
     * Both share the same brute-force cooldown counter.
     */
    fun verifyPin(pin: String): AuthResult {
        val primary = readHash(KEY_PIN_PREFIX) ?: return AuthResult.NotConfigured
        val now = clockMs()
        val currentLimit = readRateLimit()
        val remMs = PinVerifier.remainingLockoutMs(currentLimit, now)
        if (remMs > 0L) {
            return AuthResult.LockedOut((remMs + 999L) / 1000L)
        }

        val matchesPrimary = PinVerifier.verifySecret(pin, primary)
        val matchesOverride = if (!matchesPrimary && isOverridePinEnabled()) {
            val overrideHash = readHash(KEY_OVERRIDE_PREFIX)
            if (overrideHash != null) {
                PinVerifier.verifySecret(pin, overrideHash)
            } else {
                // Seamless migration for installs upgraded from older versions before override hash existed.
                pin == DEFAULT_OVERRIDE_PIN
            }
        } else {
            false
        }

        return if (matchesPrimary || matchesOverride) {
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

    private fun clearHash(editor: SharedPreferences.Editor, prefix: String) {
        editor.remove("${prefix}_salt")
        editor.remove("${prefix}_hash")
        editor.remove("${prefix}_iter")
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
        const val DEFAULT_OVERRIDE_PIN = "31415926"
        private const val PREFS_NAME = "caregiver_auth"
        private const val KEY_PIN_PREFIX = "pin"
        private const val KEY_OVERRIDE_PREFIX = "override"
        private const val KEY_OVERRIDE_DISABLED = "override_disabled"
        private const val KEY_OVERRIDE_CUSTOMIZED = "override_customized"
        private const val KEY_FAILURES = "auth_failures"
        private const val KEY_LOCKOUT_UNTIL_MS = "auth_lockout_until_ms"
    }
}
