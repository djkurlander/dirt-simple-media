package com.kurlander.dirtsimplemedia

import com.kurlander.dirtsimplemedia.benchmark.BenchmarkConditions
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkLogic
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkRecord
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkSample
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkStopMode
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkTermination
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkVideoInfo
import com.kurlander.dirtsimplemedia.media.MediaEntry
import com.kurlander.dirtsimplemedia.media.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryBenchmarkTest {
    @Test fun selectsLongestCompatibleVideoDeterministically() {
        val candidates = listOf(
            video("Short_Clip.mp4", durationMs = 2 * 60_000L, sizeBytes = 5_000_000L),
            video("Mid_Show.mp4", durationMs = 20 * 60_000L, sizeBytes = 80_000_000L),
            video("Long_Webm.webm", durationMs = 95 * 60_000L, sizeBytes = 400_000_000L),
            video("Movie_B.m4v", durationMs = 90 * 60_000L, sizeBytes = 700_000_000L),
            video("Movie_A.mp4", durationMs = 90 * 60_000L, sizeBytes = 700_000_000L),
            video("Zero_Byte.mp4", durationMs = 120 * 60_000L, sizeBytes = 0L)
        )
        // Prefers >=30 min tier + MP4/M4V/MOV over WebM, tie-broken alphabetically by filename.
        val selected = BenchmarkLogic.selectBenchmarkVideo(candidates)
        assertEquals("Movie_A.mp4", selected?.displayName)

        // Falls back to shorter clip when only short videos exist.
        val shortOnly = BenchmarkLogic.selectBenchmarkVideo(listOf(video("Only_Short.mp4", 60_000L, 1_000_000L)))
        assertEquals("Only_Short.mp4", shortOnly?.displayName)
    }

    @Test fun classifiesHardwareVsSoftwareDecoders() {
        assertEquals(true, BenchmarkLogic.classifyDecoderHardware("c2.unisoc.avc.decoder"))
        assertEquals(true, BenchmarkLogic.classifyDecoderHardware("OMX.Exynos.avc.dec"))
        assertEquals(true, BenchmarkLogic.classifyDecoderHardware("c2.qti.avc.decoder"))
        assertEquals(false, BenchmarkLogic.classifyDecoderHardware("c2.android.avc.decoder"))
        assertEquals(false, BenchmarkLogic.classifyDecoderHardware("OMX.google.h264.decoder"))
        assertNull(BenchmarkLogic.classifyDecoderHardware(""))
    }

    @Test fun nonBlockingWarningsFlagSuboptimalConditions() {
        val clean = baseConditions(battery = 100, adaptive = false, wifi = false, bt = false, saver = false)
        assertTrue(clean.nonBlockingWarnings().isEmpty())

        val noisy = baseConditions(battery = 82, adaptive = true, wifi = true, bt = true, saver = true)
        val warnings = noisy.nonBlockingWarnings()
        assertEquals(5, warnings.size)
        assertTrue(warnings.any { it.contains("Adaptive brightness") })
        assertTrue(warnings.any { it.contains("82%") })
        assertTrue(warnings.any { it.contains("Wi-Fi") })
        assertTrue(warnings.any { it.contains("Bluetooth") })
        assertTrue(warnings.any { it.contains("Battery saver") })
    }

    @Test fun computesMilestonesEstimateAndExhaustionFinalization() {
        val samples = listOf(
            BenchmarkSample(0L, 100, 26.0, 4250, 0, 0, 0),
            BenchmarkSample(60 * 60_000L, 90, 30.2, 4100, 0, 1, 0),
            BenchmarkSample(180 * 60_000L, 70, 33.5, 3920, 2, 2, 0),
            BenchmarkSample(300 * 60_000L, 50, 34.0, 3800, 3, 3, 0),
            BenchmarkSample(480 * 60_000L, 10, 34.8, 3550, 5, 5, 0),
            BenchmarkSample(520 * 60_000L, 3, 35.1, 3420, 5, 6, 0)
        )
        val milestones = BenchmarkLogic.computeMilestones(samples).toMap()
        assertEquals(60 * 60_000L, milestones[90])
        assertEquals(180 * 60_000L, milestones[75])
        assertEquals(300 * 60_000L, milestones[50])
        assertEquals(480 * 60_000L, milestones[10])
        assertEquals(520 * 60_000L, milestones[5])

        // 3 hours from 100% -> 70% (30% drop) => 10.0 hours estimated total playback
        val est = BenchmarkLogic.estimateTotalHours(180 * 60_000L, 100, 70)
        assertNotNull(est)
        assertEquals(10.0, est!!, 0.01)

        val runningAt3Pct = sampleRecord(samples, BenchmarkTermination.RUNNING)
        val finalizedExhaustion = BenchmarkLogic.finalizeInterruptedRecord(runningAt3Pct, 999_999L)
        assertEquals(BenchmarkTermination.PRESUMED_BATTERY_EXHAUSTION, finalizedExhaustion.termination)

        val runningAt70Pct = sampleRecord(samples.take(3), BenchmarkTermination.RUNNING)
        val finalizedCrash = BenchmarkLogic.finalizeInterruptedRecord(runningAt70Pct, 999_999L)
        assertEquals(BenchmarkTermination.INTERRUPTED, finalizedCrash.termination)
    }

    @Test fun serializesRoundTripAndFormatsCsvCleanly() {
        val samples = listOf(
            BenchmarkSample(0L, 100, 27.5, 4200, 0, 0, 0),
            BenchmarkSample(60_000L, 99, 28.0, 4190, 1, 0, 0)
        )
        val record = sampleRecord(samples, BenchmarkTermination.PRESUMED_BATTERY_EXHAUSTION)
        val encoded = BenchmarkLogic.serialize(record)
        val decoded = BenchmarkLogic.deserialize(encoded)
        assertNotNull(decoded)
        assertEquals(record.id, decoded!!.id)
        assertEquals(record.termination, decoded.termination)
        assertEquals(record.video.decoderName, decoded.video.decoderName)
        assertEquals(true, decoded.video.isHardwareDecoder)
        assertEquals(2, decoded.samples.size)
        assertEquals(99, decoded.samples[1].batteryPercent)

        val summary = BenchmarkLogic.formatSummary(decoded)
        assertTrue(summary.contains("Hardware (c2.unisoc.avc.decoder)"))
        assertTrue(summary.contains("Presumed battery exhaustion"))

        val csv = BenchmarkLogic.formatCsv(decoded)
        assertTrue(csv.contains("elapsed_min,elapsed_hhmm,battery_percent,temp_c"))
        assertTrue(csv.contains("1.0,0h 01m,99,28.0,4190,1,0,0"))
        assertFalse(csv.contains("null"))
    }

    private fun video(name: String, durationMs: Long, sizeBytes: Long) = MediaEntry(
        stableId = "movies/${name.lowercase()}",
        collection = Collection.MOVIES,
        relativeSubfolder = "",
        displayName = name,
        title = name.substringBeforeLast('.'),
        contentUriString = "content://media/$name",
        mimeType = "video/mp4",
        kind = MediaKind.VIDEO,
        durationMs = durationMs,
        sizeBytes = sizeBytes
    )

    private fun baseConditions(
        battery: Int,
        adaptive: Boolean,
        wifi: Boolean,
        bt: Boolean,
        saver: Boolean
    ) = BenchmarkConditions(
        batteryPercent = battery,
        isCharging = false,
        brightnessPercent = 50,
        adaptiveBrightness = adaptive,
        volumePercent = 30,
        wifiEnabled = wifi,
        bluetoothEnabled = bt,
        batterySaverEnabled = saver,
        deviceModel = "Test Tablet",
        androidRelease = "15",
        sdkInt = 35
    )

    private fun sampleRecord(samples: List<BenchmarkSample>, term: BenchmarkTermination) = BenchmarkRecord(
        id = "bench-1",
        startedAtWallMs = 1_700_000_000_000L,
        stopMode = BenchmarkStopMode.EXHAUSTION,
        termination = term,
        conditions = baseConditions(100, false, false, false, false),
        video = BenchmarkVideoInfo(
            stableId = "movies/movie.mp4",
            displayName = "Movie.mp4",
            title = "Movie",
            contentUriString = "content://media/movie",
            sizeBytes = 500_000_000L,
            durationMs = 5_400_000L,
            storageSource = "microSD (MediaStore)",
            videoCodec = "avc1.64001f",
            audioCodec = "mp4a.40.2",
            width = 1280,
            height = 720,
            frameRate = 30f,
            bitrateBps = 2_500_000,
            decoderName = "c2.unisoc.avc.decoder",
            isHardwareDecoder = true
        ),
        samples = samples,
        completedAtWallMs = 1_700_030_000_000L
    )
}
