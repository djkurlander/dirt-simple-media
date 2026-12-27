package com.kurlander.simplemedialauncher.security

/**
 * Requires [requiredTaps] within [windowMs] before triggering, preventing accidental single taps.
 */
class MultiTapGate(
    private val requiredTaps: Int = 5,
    private val windowMs: Long = 3_000L
) {
    private val timestamps = ArrayDeque<Long>()

    fun recordTap(nowMs: Long): Boolean {
        while (timestamps.isNotEmpty() && nowMs - timestamps.first() > windowMs) {
            timestamps.removeFirst()
        }
        timestamps.addLast(nowMs)
        if (timestamps.size >= requiredTaps) {
            timestamps.clear()
            return true
        }
        return false
    }

    fun reset() {
        timestamps.clear()
    }
}
