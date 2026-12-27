package com.kurlander.simplemedialauncher.media

import android.content.Context

/**
 * Stores optional resume positions keyed by portable [MediaEntry.stableId],
 * avoiding device-specific MediaStore IDs. Bounded to [MAX_ENTRIES].
 */
class PlaybackProgressStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getResumePositionMs(stableId: String): Long =
        prefs.getLong(stableId, 0L).coerceAtLeast(0L)

    fun savePosition(stableId: String, positionMs: Long, durationMs: Long) {
        val next = computeStoredPositionMs(positionMs, durationMs)
        val editor = prefs.edit()
        if (next <= 0L) {
            editor.remove(stableId)
        } else {
            val all = prefs.all
            if (all.size >= MAX_ENTRIES && !all.containsKey(stableId)) {
                all.keys.firstOrNull()?.let { editor.remove(it) }
            }
            editor.putLong(stableId, next)
        }
        editor.apply()
    }

    companion object {
        private const val PREFS_NAME = "playback_progress"
        private const val MAX_ENTRIES = 500
        private const val MIN_RESUME_MS = 5_000L
        private const val COMPLETION_MARGIN_MS = 10_000L

        /** Pure helper so resume/completion thresholds are unit-testable on JVM. */
        fun computeStoredPositionMs(positionMs: Long, durationMs: Long): Long {
            if (positionMs < MIN_RESUME_MS) return 0L
            if (durationMs > 0L && (durationMs - positionMs) <= COMPLETION_MARGIN_MS) return 0L
            if (durationMs > 0L && positionMs.toDouble() / durationMs.toDouble() >= 0.95) return 0L
            return positionMs
        }
    }
}
