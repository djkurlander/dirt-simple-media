package com.kurlander.simplemedialauncher.media

/** Prevents accidental double-taps on launcher tiles and media controls. */
class TapDebouncer(private val minIntervalMs: Long = 350L) {
    private var lastAcceptedMs: Long = Long.MIN_VALUE

    fun shouldAccept(nowMs: Long): Boolean {
        if (lastAcceptedMs != Long.MIN_VALUE && (nowMs - lastAcceptedMs) < minIntervalMs) {
            return false
        }
        lastAcceptedMs = nowMs
        return true
    }
}
