package com.kurlander.dirtsimplemedia.benchmark

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Atomic file-backed persistence for active benchmark checkpoints and completed reports.
 * Writes via temp file + sync + rename so sudden battery exhaustion preserves the last 60s checkpoint.
 */
class BatteryBenchmarkStore(context: Context) {
    private val dir = context.applicationContext.filesDir
    private val activeFile = File(dir, "battery_benchmark_active.txt")
    private val lastFile = File(dir, "battery_benchmark_last.txt")

    fun saveActiveCheckpoint(record: BenchmarkRecord) {
        atomicWrite(activeFile, BenchmarkLogic.serialize(record))
    }

    fun finalizeAndSave(record: BenchmarkRecord) {
        atomicWrite(lastFile, BenchmarkLogic.serialize(record))
        activeFile.delete()
    }

    fun loadLastCompleted(): BenchmarkRecord? {
        if (!lastFile.exists()) return null
        return try {
            BenchmarkLogic.deserialize(lastFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Called on launcher startup: if a previous benchmark was still RUNNING when the tablet
     * powered off (e.g. battery exhaustion), reconstructs and persists the completed report
     * without disrupting normal launcher startup.
     */
    fun reconcileUnfinishedOnStartup(nowWallMs: Long = System.currentTimeMillis()): BenchmarkRecord? {
        if (!activeFile.exists()) return null
        val active = try {
            BenchmarkLogic.deserialize(activeFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            activeFile.delete()
            return null
        } ?: run {
            activeFile.delete()
            return null
        }
        val finalized = BenchmarkLogic.finalizeInterruptedRecord(active, nowWallMs)
        finalizeAndSave(finalized)
        return finalized
    }

    private fun atomicWrite(target: File, content: String) {
        val tmp = File(dir, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                try {
                    out.fd.sync()
                } catch (_: Exception) {
                }
            }
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
            tmp.delete()
        }
    }
}
