package com.kurlander.dirtsimplemedia.media

import android.content.Context

/**
 * Stores optional resume positions with timestamps keyed by portable [MediaEntry.stableId],
 * avoiding device-specific MediaStore IDs. Bounded to [MAX_ENTRIES].
 */
class PlaybackProgressStore(
    context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Returns the saved resume position if it is still within [maxAgeMs], or 0L if expired/disabled.
     * - [maxAgeMs] == 0L: resume disabled (always returns 0L)
     * - [maxAgeMs] < 0L: resume never expires
     * - [maxAgeMs] > 0L: resumes only if 0 <= (now - savedAt) <= maxAgeMs
     */
    fun getResumePositionMs(stableId: String, maxAgeMs: Long = DEFAULT_MAX_AGE_MS): Long {
        val pos = prefs.getLong(stableId, 0L).coerceAtLeast(0L)
        if (pos <= 0L) return 0L
        val savedAt = prefs.getLong(timestampKey(stableId), 0L)
        val resolved = resolveResumePositionMs(pos, savedAt, clockMs(), maxAgeMs)
        if (resolved == 0L && maxAgeMs > 0L) {
            prefs.edit()
                .remove(stableId)
                .remove(timestampKey(stableId))
                .apply()
        }
        return resolved
    }

    fun savePosition(stableId: String, positionMs: Long, durationMs: Long) {
        val next = computeStoredPositionMs(positionMs, durationMs)
        val editor = prefs.edit()
        val tsKey = timestampKey(stableId)
        if (next <= 0L) {
            editor.remove(stableId)
            editor.remove(tsKey)
        } else {
            val all = prefs.all
            val itemKeys = all.keys.filterNot { it.endsWith(TS_SUFFIX) }
            if (itemKeys.size >= MAX_ENTRIES && !all.containsKey(stableId)) {
                val oldest = itemKeys.minByOrNull { prefs.getLong(timestampKey(it), 0L) }
                if (oldest != null) {
                    editor.remove(oldest)
                    editor.remove(timestampKey(oldest))
                }
            }
            editor.putLong(stableId, next)
            editor.putLong(tsKey, clockMs())
        }
        editor.apply()
    }

    private fun timestampKey(stableId: String): String = "$stableId$TS_SUFFIX"

    companion object {
        private const val PREFS_NAME = "playback_progress"
        private const val TS_SUFFIX = "__ts"
        private const val MAX_ENTRIES = 500
        private const val MIN_RESUME_MS = 5_000L
        private const val COMPLETION_MARGIN_MS = 10_000L
        const val DEFAULT_MAX_AGE_MS = 12L * 3_600_000L

        /** Pure helper so resume/completion thresholds are unit-testable on JVM. */
        fun computeStoredPositionMs(positionMs: Long, durationMs: Long): Long {
            if (positionMs < MIN_RESUME_MS) return 0L
            if (durationMs > 0L && (durationMs - positionMs) <= COMPLETION_MARGIN_MS) return 0L
            if (durationMs > 0L && positionMs.toDouble() / durationMs.toDouble() >= 0.95) return 0L
            return positionMs
        }

        /**
         * Pure JVM helper for resume expiration checks.
         * Safely treats backward offline clock jumps (now < savedAt) as expired.
         */
        fun resolveResumePositionMs(
            storedPositionMs: Long,
            savedAtWallMs: Long,
            nowWallMs: Long,
            maxAgeMs: Long
        ): Long {
            if (storedPositionMs <= 0L) return 0L
            if (maxAgeMs == 0L) return 0L
            if (maxAgeMs < 0L) return storedPositionMs
            if (savedAtWallMs <= 0L) return 0L
            val ageMs = nowWallMs - savedAtWallMs
            if (ageMs < 0L || ageMs > maxAgeMs) return 0L
            return storedPositionMs
        }
    }
}
