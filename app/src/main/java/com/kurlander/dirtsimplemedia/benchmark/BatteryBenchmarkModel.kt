package com.kurlander.dirtsimplemedia.benchmark

import com.kurlander.dirtsimplemedia.media.MediaEntry
import com.kurlander.dirtsimplemedia.media.MediaKind
import java.util.Locale
import kotlin.math.roundToInt

enum class BenchmarkStopMode(val label: String) {
    EXHAUSTION("Until battery exhaustion"),
    FIXED_3_HOURS("3-hour quick estimate");

    companion object {
        const val FIXED_3_HOURS_MS = 3L * 60L * 60L * 1000L
    }
}

enum class BenchmarkTermination(val label: String) {
    RUNNING("Running"),
    PRESUMED_BATTERY_EXHAUSTION("Presumed battery exhaustion"),
    FIXED_DURATION_COMPLETE("Completed 3-hour test"),
    USER_STOPPED("Stopped by caregiver"),
    PLAYBACK_ERROR("Stopped due to playback error"),
    INTERRUPTED("Interrupted (unexpected shutdown or crash)")
}

data class BenchmarkConditions(
    val batteryPercent: Int,
    val isCharging: Boolean,
    val brightnessPercent: Int?,
    val adaptiveBrightness: Boolean?,
    val volumePercent: Int,
    val wifiEnabled: Boolean?,
    val bluetoothEnabled: Boolean?,
    val batterySaverEnabled: Boolean?,
    val deviceModel: String,
    val androidRelease: String,
    val sdkInt: Int
) {
    fun nonBlockingWarnings(): List<String> {
        val out = mutableListOf<String>()
        if (adaptiveBrightness == true) {
            out.add("Adaptive brightness is ON — disable it in Android Settings for consistent comparisons.")
        }
        if (batteryPercent in 0..99) {
            out.add("Battery is at $batteryPercent% (below 100%).")
        }
        if (wifiEnabled == true) {
            out.add("Wi-Fi is ON — turn Wi-Fi off for offline playback testing.")
        }
        if (bluetoothEnabled == true) {
            out.add("Bluetooth is ON.")
        }
        if (batterySaverEnabled == true) {
            out.add("Battery saver is ON — this may throttle playback or dim the screen.")
        }
        return out
    }
}

data class BenchmarkVideoInfo(
    val stableId: String,
    val displayName: String,
    val title: String,
    val contentUriString: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val storageSource: String,
    val videoCodec: String = "",
    val audioCodec: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    val bitrateBps: Int = 0,
    val decoderName: String = "",
    val isHardwareDecoder: Boolean? = null
)

data class BenchmarkSample(
    val elapsedMs: Long,
    val batteryPercent: Int,
    val temperatureC: Double,
    val voltageMv: Int,
    val droppedFrames: Long,
    val completedLoops: Int,
    val playbackErrors: Int
)

data class BenchmarkRecord(
    val id: String,
    val startedAtWallMs: Long,
    val stopMode: BenchmarkStopMode,
    val termination: BenchmarkTermination,
    val conditions: BenchmarkConditions,
    val video: BenchmarkVideoInfo,
    val samples: List<BenchmarkSample>,
    val completedAtWallMs: Long? = null
)

/**
 * Pure JVM logic for deterministic video selection, hardware/software decoder detection,
 * milestone extraction, 3-hour projection, interrupted-run recovery, serialization, and CSV export.
 */
object BenchmarkLogic {
    private val preferredH264Containers = setOf("mp4", "m4v", "mov")
    private val milestoneThresholds = listOf(90, 80, 75, 70, 60, 50, 40, 30, 25, 20, 10, 5)
    private const val PREFERRED_LONG_MS = 30L * 60L * 1000L
    private const val MINIMUM_PREFERRED_MS = 5L * 60L * 1000L

    /**
     * Deterministically selects the longest compatible playable video in the library.
     * Priority: >=30 min > >=5 min > any duration > unknown duration, preferring MP4/M4V/MOV,
     * then longest duration, with lowercase filename + stableId as deterministic tie-breakers.
     */
    fun selectBenchmarkVideo(candidates: List<MediaEntry>): MediaEntry? {
        val playable = candidates.filter { it.kind == MediaKind.VIDEO && it.sizeBytes > 0L }
        if (playable.isEmpty()) return null
        return playable.sortedWith { a, b ->
            val tierA = durationTier(a.durationMs)
            val tierB = durationTier(b.durationMs)
            if (tierA != tierB) return@sortedWith tierB.compareTo(tierA)

            val extA = if (a.displayName.substringAfterLast('.', "").lowercase() in preferredH264Containers) 1 else 0
            val extB = if (b.displayName.substringAfterLast('.', "").lowercase() in preferredH264Containers) 1 else 0
            if (extA != extB) return@sortedWith extB.compareTo(extA)

            val durCmp = b.durationMs.compareTo(a.durationMs)
            if (durCmp != 0) return@sortedWith durCmp

            val nameCmp = a.displayName.lowercase().compareTo(b.displayName.lowercase())
            if (nameCmp != 0) return@sortedWith nameCmp

            a.stableId.compareTo(b.stableId)
        }.first()
    }

    private fun durationTier(durationMs: Long): Int = when {
        durationMs >= PREFERRED_LONG_MS -> 3
        durationMs >= MINIMUM_PREFERRED_MS -> 2
        durationMs > 0L -> 1
        else -> 0
    }

    fun classifyDecoderHardware(decoderName: String?): Boolean? {
        val name = decoderName?.trim()?.lowercase().orEmpty()
        if (name.isEmpty()) return null
        if (name.startsWith("c2.android.") ||
            name.startsWith("omx.google.") ||
            name.startsWith("omx.ffmpeg.") ||
            name.contains(".sw.")
        ) {
            return false
        }
        return true
    }

    fun computeMilestones(samples: List<BenchmarkSample>): List<Pair<Int, Long>> {
        if (samples.isEmpty()) return emptyList()
        val startBattery = samples.first().batteryPercent
        val out = mutableListOf<Pair<Int, Long>>()
        for (threshold in milestoneThresholds) {
            if (threshold >= startBattery) continue
            val hit = samples.firstOrNull { it.batteryPercent <= threshold } ?: continue
            out.add(threshold to hit.elapsedMs)
        }
        return out
    }

    fun estimateTotalHours(elapsedMs: Long, startBattery: Int, endBattery: Int): Double? {
        val drop = startBattery - endBattery
        if (elapsedMs < 60_000L || drop <= 0) return null
        val elapsedHours = elapsedMs / 3_600_000.0
        return elapsedHours * (100.0 / drop.toDouble())
    }

    fun finalizeInterruptedRecord(record: BenchmarkRecord, nowWallMs: Long): BenchmarkRecord {
        if (record.termination != BenchmarkTermination.RUNNING) return record
        val lastBattery = record.samples.lastOrNull()?.batteryPercent ?: record.conditions.batteryPercent
        val termination = if (lastBattery <= 15 || (record.samples.size >= 2 && lastBattery <= 20)) {
            BenchmarkTermination.PRESUMED_BATTERY_EXHAUSTION
        } else {
            BenchmarkTermination.INTERRUPTED
        }
        return record.copy(
            termination = termination,
            completedAtWallMs = nowWallMs
        )
    }

    fun formatHoursMinutes(ms: Long): String {
        val totalMin = (ms.coerceAtLeast(0L) / 60_000L)
        val hours = totalMin / 60L
        val mins = totalMin % 60L
        return String.format(Locale.US, "%dh %02dm", hours, mins)
    }

    fun formatSummary(record: BenchmarkRecord): String = buildString {
        val startBat = record.samples.firstOrNull()?.batteryPercent ?: record.conditions.batteryPercent
        val lastSample = record.samples.lastOrNull()
        val endBat = lastSample?.batteryPercent ?: startBat
        val totalMs = lastSample?.elapsedMs ?: 0L
        val minTemp = record.samples.minOfOrNull { it.temperatureC }
        val maxTemp = record.samples.maxOfOrNull { it.temperatureC }

        appendLine("=== Battery Playback Benchmark ===")
        appendLine("Device: ${record.conditions.deviceModel} (Android ${record.conditions.androidRelease}, API ${record.conditions.sdkInt})")
        appendLine("Mode: ${record.stopMode.label}")
        appendLine("Status: ${record.termination.label}")
        appendLine()
        appendLine("Total playback time: ${formatHoursMinutes(totalMs)}")
        appendLine("Battery: $startBat% -> $endBat%")
        if (record.stopMode == BenchmarkStopMode.FIXED_3_HOURS || record.termination != BenchmarkTermination.PRESUMED_BATTERY_EXHAUSTION) {
            estimateTotalHours(totalMs, startBat, endBat)?.let { est ->
                appendLine(String.format(Locale.US, "Estimated 100%%->0%% runtime: %.1f hours", est))
            }
        }
        if (lastSample != null) {
            appendLine("Completed video loops: ${lastSample.completedLoops}")
            appendLine("Dropped video frames: ${lastSample.droppedFrames}")
            appendLine("Playback errors: ${lastSample.playbackErrors}")
        }
        if (minTemp != null && maxTemp != null) {
            appendLine(String.format(Locale.US, "Battery temperature: %.1f C - %.1f C", minTemp, maxTemp))
        }

        val milestones = computeMilestones(record.samples)
        if (milestones.isNotEmpty()) {
            appendLine()
            appendLine("Discharge milestones:")
            for ((pct, ms) in milestones) {
                appendLine("  $pct%: ${formatHoursMinutes(ms)}")
            }
        }

        appendLine()
        appendLine("Video & decoder:")
        appendLine("  File: ${record.video.displayName} (${formatSizeMb(record.video.sizeBytes)})")
        appendLine("  Storage: ${record.video.storageSource}")
        if (record.video.durationMs > 0L) {
            appendLine("  Duration: ${formatHoursMinutes(record.video.durationMs)}")
        }
        val fmtParts = buildList {
            if (record.video.videoCodec.isNotEmpty()) add(record.video.videoCodec)
            if (record.video.width > 0 && record.video.height > 0) add("${record.video.width}x${record.video.height}")
            if (record.video.frameRate > 0f) add(String.format(Locale.US, "%.1f fps", record.video.frameRate))
            if (record.video.bitrateBps > 0) add("${record.video.bitrateBps / 1000} kbps")
            if (record.video.audioCodec.isNotEmpty()) add("audio: ${record.video.audioCodec}")
        }
        if (fmtParts.isNotEmpty()) {
            appendLine("  Format: ${fmtParts.joinToString(" · ")}")
        }
        val hwLabel = when (record.video.isHardwareDecoder) {
            true -> "Hardware"
            false -> "Software"
            null -> "Unknown"
        }
        if (record.video.decoderName.isNotEmpty()) {
            appendLine("  Decoder: $hwLabel (${record.video.decoderName})")
        }

        appendLine()
        appendLine("Starting conditions:")
        appendLine("  Brightness: ${record.conditions.brightnessPercent?.let { "$it%" } ?: "Unknown"} (Adaptive: ${boolLabel(record.conditions.adaptiveBrightness)})")
        appendLine("  Media volume: ${record.conditions.volumePercent}%")
        appendLine("  Wi-Fi: ${boolLabel(record.conditions.wifiEnabled)} | Bluetooth: ${boolLabel(record.conditions.bluetoothEnabled)} | Battery saver: ${boolLabel(record.conditions.batterySaverEnabled)}")
        appendLine("  Checkpoints logged: ${record.samples.size}")
    }.trimEnd()

    fun formatCsv(record: BenchmarkRecord): String = buildString {
        appendLine("# Dirt Simple Media Battery Playback Benchmark")
        appendLine("# device=${csvClean(record.conditions.deviceModel)},android=${record.conditions.androidRelease},api=${record.conditions.sdkInt}")
        appendLine("# file=${csvClean(record.video.displayName)},size_bytes=${record.video.sizeBytes},duration_ms=${record.video.durationMs},storage=${csvClean(record.video.storageSource)}")
        appendLine("# codec=${csvClean(record.video.videoCodec)},res=${record.video.width}x${record.video.height},fps=${record.video.frameRate},decoder=${csvClean(record.video.decoderName)},hw=${record.video.isHardwareDecoder}")
        appendLine("# brightness_pct=${record.conditions.brightnessPercent},adaptive_brightness=${record.conditions.adaptiveBrightness},volume_pct=${record.conditions.volumePercent},wifi=${record.conditions.wifiEnabled},bt=${record.conditions.bluetoothEnabled},saver=${record.conditions.batterySaverEnabled}")
        appendLine("# mode=${record.stopMode.name},termination=${record.termination.name}")
        appendLine("elapsed_min,elapsed_hhmm,battery_percent,temp_c,voltage_mv,dropped_frames,completed_loops,playback_errors")
        for (s in record.samples) {
            val mins = (s.elapsedMs / 60_000.0 * 10.0).roundToInt() / 10.0
            appendLine(
                String.format(
                    Locale.US,
                    "%.1f,%s,%d,%.1f,%d,%d,%d,%d",
                    mins,
                    formatHoursMinutes(s.elapsedMs),
                    s.batteryPercent,
                    s.temperatureC,
                    s.voltageMv,
                    s.droppedFrames,
                    s.completedLoops,
                    s.playbackErrors
                )
            )
        }
    }

    /** Compact line-based persistence format (pure JVM, zero org.json dependency). */
    fun serialize(record: BenchmarkRecord): String = buildString {
        fun kv(k: String, v: Any?) {
            val clean = (v?.toString() ?: "").replace("\n", " ").replace("\r", " ")
            appendLine("$k=$clean")
        }
        kv("version", 1)
        kv("id", record.id)
        kv("startedAtWallMs", record.startedAtWallMs)
        kv("completedAtWallMs", record.completedAtWallMs ?: "")
        kv("stopMode", record.stopMode.name)
        kv("termination", record.termination.name)

        val c = record.conditions
        kv("c.batteryPercent", c.batteryPercent)
        kv("c.isCharging", c.isCharging)
        kv("c.brightnessPercent", c.brightnessPercent ?: "")
        kv("c.adaptiveBrightness", c.adaptiveBrightness ?: "")
        kv("c.volumePercent", c.volumePercent)
        kv("c.wifiEnabled", c.wifiEnabled ?: "")
        kv("c.bluetoothEnabled", c.bluetoothEnabled ?: "")
        kv("c.batterySaverEnabled", c.batterySaverEnabled ?: "")
        kv("c.deviceModel", c.deviceModel)
        kv("c.androidRelease", c.androidRelease)
        kv("c.sdkInt", c.sdkInt)

        val v = record.video
        kv("v.stableId", v.stableId)
        kv("v.displayName", v.displayName)
        kv("v.title", v.title)
        kv("v.contentUriString", v.contentUriString)
        kv("v.sizeBytes", v.sizeBytes)
        kv("v.durationMs", v.durationMs)
        kv("v.storageSource", v.storageSource)
        kv("v.videoCodec", v.videoCodec)
        kv("v.audioCodec", v.audioCodec)
        kv("v.width", v.width)
        kv("v.height", v.height)
        kv("v.frameRate", v.frameRate)
        kv("v.bitrateBps", v.bitrateBps)
        kv("v.decoderName", v.decoderName)
        kv("v.isHardwareDecoder", v.isHardwareDecoder ?: "")

        for (s in record.samples) {
            appendLine(
                String.format(
                    Locale.US,
                    "sample=%d,%d,%.1f,%d,%d,%d,%d",
                    s.elapsedMs,
                    s.batteryPercent,
                    s.temperatureC,
                    s.voltageMv,
                    s.droppedFrames,
                    s.completedLoops,
                    s.playbackErrors
                )
            )
        }
    }

    fun deserialize(raw: String): BenchmarkRecord? {
        val map = HashMap<String, String>()
        val samples = mutableListOf<BenchmarkSample>()
        for (line in raw.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq)
            val value = line.substring(eq + 1)
            if (key == "sample") {
                val p = value.split(',')
                if (p.size >= 7) {
                    samples.add(
                        BenchmarkSample(
                            elapsedMs = p[0].toLongOrNull() ?: 0L,
                            batteryPercent = p[1].toIntOrNull() ?: 0,
                            temperatureC = p[2].toDoubleOrNull() ?: 0.0,
                            voltageMv = p[3].toIntOrNull() ?: 0,
                            droppedFrames = p[4].toLongOrNull() ?: 0L,
                            completedLoops = p[5].toIntOrNull() ?: 0,
                            playbackErrors = p[6].toIntOrNull() ?: 0
                        )
                    )
                }
            } else {
                map[key] = value
            }
        }
        val id = map["id"] ?: return null
        fun optBool(k: String): Boolean? = when (map[k]?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
        val conditions = BenchmarkConditions(
            batteryPercent = map["c.batteryPercent"]?.toIntOrNull() ?: 0,
            isCharging = map["c.isCharging"] == "true",
            brightnessPercent = map["c.brightnessPercent"]?.toIntOrNull(),
            adaptiveBrightness = optBool("c.adaptiveBrightness"),
            volumePercent = map["c.volumePercent"]?.toIntOrNull() ?: 0,
            wifiEnabled = optBool("c.wifiEnabled"),
            bluetoothEnabled = optBool("c.bluetoothEnabled"),
            batterySaverEnabled = optBool("c.batterySaverEnabled"),
            deviceModel = map["c.deviceModel"].orEmpty(),
            androidRelease = map["c.androidRelease"].orEmpty(),
            sdkInt = map["c.sdkInt"]?.toIntOrNull() ?: 0
        )
        val video = BenchmarkVideoInfo(
            stableId = map["v.stableId"].orEmpty(),
            displayName = map["v.displayName"].orEmpty(),
            title = map["v.title"].orEmpty(),
            contentUriString = map["v.contentUriString"].orEmpty(),
            sizeBytes = map["v.sizeBytes"]?.toLongOrNull() ?: 0L,
            durationMs = map["v.durationMs"]?.toLongOrNull() ?: 0L,
            storageSource = map["v.storageSource"].orEmpty(),
            videoCodec = map["v.videoCodec"].orEmpty(),
            audioCodec = map["v.audioCodec"].orEmpty(),
            width = map["v.width"]?.toIntOrNull() ?: 0,
            height = map["v.height"]?.toIntOrNull() ?: 0,
            frameRate = map["v.frameRate"]?.toFloatOrNull() ?: 0f,
            bitrateBps = map["v.bitrateBps"]?.toIntOrNull() ?: 0,
            decoderName = map["v.decoderName"].orEmpty(),
            isHardwareDecoder = optBool("v.isHardwareDecoder")
        )
        val stopMode = BenchmarkStopMode.entries.firstOrNull { it.name == map["stopMode"] }
            ?: BenchmarkStopMode.EXHAUSTION
        val termination = BenchmarkTermination.entries.firstOrNull { it.name == map["termination"] }
            ?: BenchmarkTermination.INTERRUPTED

        return BenchmarkRecord(
            id = id,
            startedAtWallMs = map["startedAtWallMs"]?.toLongOrNull() ?: 0L,
            stopMode = stopMode,
            termination = termination,
            conditions = conditions,
            video = video,
            samples = samples,
            completedAtWallMs = map["completedAtWallMs"]?.toLongOrNull()
        )
    }

    private fun formatSizeMb(bytes: Long): String =
        if (bytes >= 1024L * 1024L) {
            String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        } else {
            "${bytes / 1024L} KB"
        }

    private fun boolLabel(value: Boolean?): String = when (value) {
        true -> "On"
        false -> "Off"
        null -> "Unknown"
    }

    private fun csvClean(text: String): String =
        text.replace(',', ';').replace('\n', ' ').replace('\r', ' ').trim()
}
