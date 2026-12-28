package com.kurlander.dirtsimplemedia

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import com.kurlander.dirtsimplemedia.benchmark.BatteryBenchmarkStore
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkConditions
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkLogic
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkRecord
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkSample
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkStopMode
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkTermination
import com.kurlander.dirtsimplemedia.benchmark.BenchmarkVideoInfo
import com.kurlander.dirtsimplemedia.benchmark.DeviceConditionsProbe
import com.kurlander.dirtsimplemedia.media.MediaCatalog
import com.kurlander.dirtsimplemedia.media.MediaEntry
import com.kurlander.dirtsimplemedia.media.MediaRepository
import com.kurlander.dirtsimplemedia.media.MediaSource
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Caregiver-only continuous video playback battery benchmark.
 * Launched strictly from PIN-authenticated CaregiverAdminActivity (exported="false").
 * Measures real-world battery discharge using the exact same Media3/ExoPlayer path as everyday use,
 * without altering screen brightness or device volume.
 */
class BatteryBenchmarkActivity : Activity() {
    private enum class Screen { PREFLIGHT, ARMED, RUNNING, RESULTS }

    private lateinit var repository: MediaRepository
    private lateinit var store: BatteryBenchmarkStore
    private lateinit var comfortPrefs: DeviceComfortPrefs
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var screen: Screen = Screen.PREFLIGHT
    private var stopMode: BenchmarkStopMode = BenchmarkStopMode.EXHAUSTION
    private var availableVideos: List<MediaEntry> = emptyList()
    private var selectedVideoIndex: Int = 0
    private var loadingVideos: Boolean = true
    private var feedbackMessage: String? = null
    private var latestConditions: BenchmarkConditions? = null
    private var viewingRecord: BenchmarkRecord? = null

    // Active benchmark runtime state
    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var runningHudView: LinearLayout? = null
    private var runningHudText: TextView? = null
    private var stopTapCount: Int = 0
    private var lastStopTapUptimeMs: Long = 0L
    private var activeRecord: BenchmarkRecord? = null
    private var runStartElapsedMs: Long = 0L
    private var totalDroppedFrames: Long = 0L
    private var completedLoops: Int = 0
    private var playbackErrors: Int = 0
    private var lastRecordedBatteryPct: Int = -1
    private var playerPrepared: Boolean = false
    private var pendingPrepareRunnable: Runnable? = null
    private var receiverRegistered: Boolean = false

    private val checkpointTick = object : Runnable {
        override fun run() {
            if (screen != Screen.RUNNING) return
            recordCheckpoint(force = true)
            mainHandler.postDelayed(this, CHECKPOINT_INTERVAL_MS)
        }
    }

    private val hudRefreshTick = object : Runnable {
        override fun run() {
            if (screen != Screen.RUNNING) return
            updateRunningHud()
            mainHandler.postDelayed(this, 5_000L)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val telemetry = DeviceConditionsProbe.readBattery(this@BatteryBenchmarkActivity, intent)
            when (screen) {
                Screen.ARMED -> {
                    latestConditions = DeviceConditionsProbe.readConditions(this@BatteryBenchmarkActivity)
                    if (!telemetry.isCharging) {
                        startBenchmarkRun()
                    } else {
                        render()
                    }
                }
                Screen.RUNNING -> {
                    if (telemetry.percent != lastRecordedBatteryPct) {
                        recordCheckpoint(force = false)
                    }
                    updateRunningHud()
                }
                Screen.PREFLIGHT -> {
                    latestConditions = DeviceConditionsProbe.readConditions(this@BatteryBenchmarkActivity)
                    render()
                }
                Screen.RESULTS -> Unit
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = MediaRepository(this)
        store = BatteryBenchmarkStore(this)
        comfortPrefs = DeviceComfortPrefs(this)
        comfortPrefs.applyOrientation(this)

        store.reconcileUnfinishedOnStartup()
        viewingRecord = store.loadLastCompleted()
        latestConditions = DeviceConditionsProbe.readConditions(this)

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                handleBack()
            }
        }

        render()
        loadAvailableVideosAsync()
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(batteryReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(batteryReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    override fun onStop() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(batteryReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(checkpointTick)
        mainHandler.removeCallbacks(hudRefreshTick)
        releasePlayer()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Legacy callback retained for API 29-32 compatibility")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        when (screen) {
            Screen.RUNNING -> {
                // Deliberate guard so accidental back press does not ruin an 8-hour test.
                runningHudView?.visibility = View.VISIBLE
                feedbackMessage = getString(R.string.benchmark_stop_hint)
                updateRunningHud()
            }
            Screen.ARMED -> {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                screen = Screen.PREFLIGHT
                feedbackMessage = getString(R.string.benchmark_armed_canceled)
                render()
            }
            Screen.RESULTS -> {
                screen = Screen.PREFLIGHT
                render()
            }
            Screen.PREFLIGHT -> finish()
        }
    }

    private fun loadAvailableVideosAsync() {
        loadingVideos = true
        ioExecutor.execute {
            val movies = repository.loadCollection(Collection.MOVIES).items
            val youtube = repository.loadCollection(Collection.YOUTUBE).items
            val all = movies + youtube
            val best = BenchmarkLogic.selectBenchmarkVideo(all)
            val ordered = if (best != null) {
                listOf(best) + all.filter { it.stableId != best.stableId }
            } else {
                all
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                availableVideos = ordered
                selectedVideoIndex = 0
                loadingVideos = false
                if (screen == Screen.PREFLIGHT) render()
            }
        }
    }

    private fun selectedVideo(): MediaEntry? = availableVideos.getOrNull(selectedVideoIndex)

    private fun armWhileCharging() {
        if (selectedVideo() == null) {
            feedbackMessage = getString(R.string.benchmark_no_video)
            render()
            return
        }
        val cond = DeviceConditionsProbe.readConditions(this)
        latestConditions = cond
        if (!cond.isCharging) {
            feedbackMessage = getString(R.string.benchmark_plug_in_to_arm)
            render()
            return
        }
        feedbackMessage = null
        screen = Screen.ARMED
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render()
    }

    @OptIn(UnstableApi::class)
    private fun startBenchmarkRun() {
        val entry = selectedVideo()
        if (entry == null) {
            feedbackMessage = getString(R.string.benchmark_no_video)
            screen = Screen.PREFLIGHT
            render()
            return
        }

        val cond = DeviceConditionsProbe.readConditions(this)
        latestConditions = cond
        val storageLabel = when (entry.source) {
            MediaSource.MEDIASTORE -> "microSD (MediaStore)"
            MediaSource.SAF -> "SAF folder"
        }
        val videoInfo = BenchmarkVideoInfo(
            stableId = entry.stableId,
            displayName = entry.displayName,
            title = entry.title,
            contentUriString = entry.contentUriString,
            sizeBytes = entry.sizeBytes,
            durationMs = entry.durationMs,
            storageSource = storageLabel
        )
        runStartElapsedMs = SystemClock.elapsedRealtime()
        totalDroppedFrames = 0L
        completedLoops = 0
        playbackErrors = 0
        lastRecordedBatteryPct = -1
        stopTapCount = 0
        feedbackMessage = null

        val now = System.currentTimeMillis()
        activeRecord = BenchmarkRecord(
            id = "bench-$now",
            startedAtWallMs = now,
            stopMode = stopMode,
            termination = BenchmarkTermination.RUNNING,
            conditions = cond,
            video = videoInfo,
            samples = emptyList()
        )
        screen = Screen.RUNNING
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        renderRunningLayout()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .build()
        player = exo
        playerView?.player = exo
        exo.repeatMode = Player.REPEAT_MODE_ALL

        exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    completedLoops++
                    recordCheckpoint(force = true)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                playbackErrors++
                finishBenchmarkRun(BenchmarkTermination.PLAYBACK_ERROR)
            }
        })

        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                val cur = activeRecord ?: return
                activeRecord = cur.copy(
                    video = cur.video.copy(
                        decoderName = decoderName,
                        isHardwareDecoder = BenchmarkLogic.classifyDecoderHardware(decoderName)
                    )
                )
                updateRunningHud()
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                val cur = activeRecord ?: return
                activeRecord = cur.copy(
                    video = cur.video.copy(
                        videoCodec = format.codecs ?: format.sampleMimeType.orEmpty(),
                        width = format.width.coerceAtLeast(0),
                        height = format.height.coerceAtLeast(0),
                        frameRate = if (format.frameRate > 0f) format.frameRate else cur.video.frameRate,
                        bitrateBps = if (format.bitrate > 0) format.bitrate else cur.video.bitrateBps
                    )
                )
                updateRunningHud()
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                val cur = activeRecord ?: return
                activeRecord = cur.copy(
                    video = cur.video.copy(
                        audioCodec = format.codecs ?: format.sampleMimeType.orEmpty()
                    )
                )
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                totalDroppedFrames += droppedFrames.coerceAtLeast(0)
            }
        })

        try {
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(entry.contentUriString)))
            exo.playWhenReady = true
            playerPrepared = false
            playerView?.let { pv ->
                prepareWhenSurfaceReady(exo, pv, SystemClock.elapsedRealtime() + 500L)
            } ?: run {
                playerPrepared = true
                exo.prepare()
            }
            recordCheckpoint(force = true)
            mainHandler.removeCallbacks(checkpointTick)
            mainHandler.postDelayed(checkpointTick, CHECKPOINT_INTERVAL_MS)
            mainHandler.removeCallbacks(hudRefreshTick)
            mainHandler.postDelayed(hudRefreshTick, 5_000L)
        } catch (_: Exception) {
            playbackErrors++
            finishBenchmarkRun(BenchmarkTermination.PLAYBACK_ERROR)
        }
    }

    @OptIn(UnstableApi::class)
    private fun prepareWhenSurfaceReady(exo: ExoPlayer, pv: PlayerView, deadlineMs: Long) {
        if (player !== exo || playerPrepared || isFinishing || isDestroyed) return
        val textureView = pv.videoSurfaceView as? TextureView
        if (textureView == null || textureView.isAvailable || SystemClock.elapsedRealtime() >= deadlineMs) {
            playerPrepared = true
            pendingPrepareRunnable = null
            exo.prepare()
            return
        }
        val retry = Runnable { prepareWhenSurfaceReady(exo, pv, deadlineMs) }
        pendingPrepareRunnable = retry
        pv.postOnAnimation(retry)
    }

    private fun recordCheckpoint(force: Boolean) {
        val cur = activeRecord ?: return
        val elapsedMs = (SystemClock.elapsedRealtime() - runStartElapsedMs).coerceAtLeast(0L)
        val bat = DeviceConditionsProbe.readBattery(this)
        if (!force && bat.percent == lastRecordedBatteryPct) return
        lastRecordedBatteryPct = bat.percent

        val sample = BenchmarkSample(
            elapsedMs = elapsedMs,
            batteryPercent = bat.percent,
            temperatureC = bat.temperatureC,
            voltageMv = bat.voltageMv,
            droppedFrames = totalDroppedFrames,
            completedLoops = completedLoops,
            playbackErrors = playbackErrors
        )
        val updated = cur.copy(samples = cur.samples + sample)
        activeRecord = updated
        ioExecutor.execute { store.saveActiveCheckpoint(updated) }

        if (stopMode == BenchmarkStopMode.FIXED_3_HOURS && elapsedMs >= BenchmarkStopMode.FIXED_3_HOURS_MS) {
            finishBenchmarkRun(BenchmarkTermination.FIXED_DURATION_COMPLETE)
        }
    }

    private fun finishBenchmarkRun(termination: BenchmarkTermination) {
        mainHandler.removeCallbacks(checkpointTick)
        mainHandler.removeCallbacks(hudRefreshTick)
        recordCheckpoint(force = true)
        releasePlayer()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val cur = activeRecord
        if (cur != null) {
            val finalized = cur.copy(
                termination = termination,
                completedAtWallMs = System.currentTimeMillis()
            )
            store.finalizeAndSave(finalized)
            viewingRecord = finalized
        }
        activeRecord = null
        screen = Screen.RESULTS
        render()
    }

    private fun releasePlayer() {
        val pv = playerView
        pendingPrepareRunnable?.let { pv?.removeCallbacks(it) }
        pendingPrepareRunnable = null
        playerPrepared = false
        pv?.player = null
        player?.let {
            it.volume = 0f
            it.pause()
            it.release()
        }
        player = null
        playerView = null
        runningHudView = null
        runningHudText = null
    }

    private fun updateRunningHud() {
        val hud = runningHudText ?: return
        val cur = activeRecord ?: return
        val elapsedMs = (SystemClock.elapsedRealtime() - runStartElapsedMs).coerceAtLeast(0L)
        val bat = DeviceConditionsProbe.readBattery(this)
        val hw = when (cur.video.isHardwareDecoder) {
            true -> "HW"
            false -> "SW"
            null -> "?"
        }
        val base = String.format(
            Locale.US,
            "%s  |  Battery: %d%% (%.1f C)  |  Loops: %d  |  Dropped: %d  |  Decoder: %s",
            BenchmarkLogic.formatHoursMinutes(elapsedMs),
            bat.percent,
            bat.temperatureC,
            completedLoops,
            totalDroppedFrames,
            hw
        )
        hud.text = if (feedbackMessage != null) "$base\n$feedbackMessage" else base
    }

    private fun exportCsv() {
        val rec = viewingRecord ?: return
        val safeModel = rec.conditions.deviceModel
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { "tablet" }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "battery-benchmark-$safeModel.csv")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_EXPORT_CSV)
    }

    @Deprecated("Legacy activity result retained for API 29 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_EXPORT_CSV && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val rec = viewingRecord ?: return
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(BenchmarkLogic.formatCsv(rec).toByteArray(Charsets.UTF_8))
                }
                feedbackMessage = getString(R.string.benchmark_csv_exported)
            } catch (_: Exception) {
                feedbackMessage = getString(R.string.benchmark_csv_export_error)
            }
            render()
        }
    }

    private fun renderRunningLayout() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        val pv = (layoutInflater.inflate(R.layout.view_video_player, root, false) as PlayerView).apply {
            setOnClickListener {
                val hud = runningHudView ?: return@setOnClickListener
                hud.visibility = if (hud.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        playerView = pv
        root.addView(pv, FrameLayout.LayoutParams(-1, -1))

        val hud = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(190, 16, 28, 44))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val hudText = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
        }
        val stopBtn = actionButton(getString(R.string.benchmark_stop_3x), 0xFFAC303B.toInt()) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastStopTapUptimeMs > 2_500L) {
                stopTapCount = 0
            }
            lastStopTapUptimeMs = now
            stopTapCount++
            if (stopTapCount >= 3) {
                finishBenchmarkRun(BenchmarkTermination.USER_STOPPED)
            } else {
                feedbackMessage = getString(R.string.benchmark_stop_taps_remaining, 3 - stopTapCount)
                updateRunningHud()
            }
        }
        hud.addView(hudText, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(10), 0) })
        hud.addView(stopBtn, LinearLayout.LayoutParams(-2, -2))
        runningHudView = hud
        runningHudText = hudText
        root.addView(hud, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        setContentView(root)
        updateRunningHud()
    }

    private fun render() {
        if (screen == Screen.RUNNING) return

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(16, 28, 44))
            isFillViewport = true
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                } else {
                    @Suppress("DEPRECATION")
                    android.graphics.Insets.of(
                        insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                    )
                }
                view.setPadding(
                    dp(20) + bars.left, dp(20) + bars.top,
                    dp(20) + bars.right, dp(24) + bars.bottom
                )
                insets
            }
        }

        when (screen) {
            Screen.PREFLIGHT -> buildPreflight(container)
            Screen.ARMED -> buildArmed(container)
            Screen.RESULTS -> buildResults(container)
            Screen.RUNNING -> Unit
        }

        scroll.addView(container, FrameLayout.LayoutParams(-1, -2))
        setContentView(scroll)
        container.requestApplyInsets()
    }

    private fun buildPreflight(container: LinearLayout) {
        container.addView(heading(getString(R.string.benchmark_title)))
        container.addView(bodyText(getString(R.string.benchmark_subtitle)))

        feedbackMessage?.let { msg ->
            container.addView(banner(msg, Color.rgb(34, 72, 118)))
        }

        val cond = latestConditions ?: DeviceConditionsProbe.readConditions(this)
        val warnings = cond.nonBlockingWarnings()
        if (warnings.isNotEmpty()) {
            val text = "Notes before starting (non-blocking):\n" + warnings.joinToString("\n") { "• $it" }
            container.addView(banner(text, Color.rgb(122, 82, 16)))
        }

        val condSummary = buildString {
            appendLine("Current Conditions (used as-is; never modified):")
            appendLine("  Device: ${cond.deviceModel} (Android ${cond.androidRelease}, API ${cond.sdkInt})")
            appendLine("  Battery: ${cond.batteryPercent}% (${if (cond.isCharging) "Charging" else "Unplugged"})")
            appendLine("  Brightness: ${cond.brightnessPercent?.let { "$it%" } ?: "Unknown"}  |  Adaptive: ${boolStr(cond.adaptiveBrightness)}")
            appendLine("  Media volume: ${cond.volumePercent}%  |  Wi-Fi: ${boolStr(cond.wifiEnabled)}  |  Bluetooth: ${boolStr(cond.bluetoothEnabled)}")
            append("  Battery saver: ${boolStr(cond.batterySaverEnabled)}")
        }
        container.addView(monoCard(condSummary))

        val videoSummary = if (loadingVideos) {
            "Scanning local media library..."
        } else {
            val v = selectedVideo()
            if (v == null) {
                getString(R.string.benchmark_no_video)
            } else {
                val dur = MediaCatalog.formatDuration(v.durationMs).ifEmpty { "Unknown duration" }
                val autoTag = if (selectedVideoIndex == 0) "Automatic (longest compatible)" else "Manual selection"
                "Selected Video ($autoTag):\n  ${v.displayName}\n  Duration: $dur  |  Folder: ${v.collection.folder}"
            }
        }
        container.addView(monoCard(videoSummary))

        if (availableVideos.size > 1) {
            container.addView(actionButton(getString(R.string.benchmark_choose_video), 0xFF2F4F6F.toInt()) {
                selectedVideoIndex = (selectedVideoIndex + 1) % availableVideos.size
                render()
            }, btnParams())
        }

        container.addView(
            actionButton(getString(R.string.benchmark_stop_mode_btn, stopMode.label), 0xFF2F4F6F.toInt()) {
                stopMode = if (stopMode == BenchmarkStopMode.EXHAUSTION) {
                    BenchmarkStopMode.FIXED_3_HOURS
                } else {
                    BenchmarkStopMode.EXHAUSTION
                }
                render()
            },
            btnParams()
        )

        container.addView(actionButton(getString(R.string.benchmark_start_now), 0xFF286441.toInt()) {
            startBenchmarkRun()
        }, btnParams())

        container.addView(actionButton(getString(R.string.benchmark_arm_charging), 0xFF175EA8.toInt()) {
            armWhileCharging()
        }, btnParams())

        if (viewingRecord != null) {
            container.addView(actionButton(getString(R.string.benchmark_view_last), 0xFF4A5568.toInt()) {
                feedbackMessage = null
                screen = Screen.RESULTS
                render()
            }, btnParams())
        }

        container.addView(actionButton(getString(R.string.benchmark_refresh_conditions), 0xFF3E4C5E.toInt()) {
            latestConditions = DeviceConditionsProbe.readConditions(this)
            feedbackMessage = null
            render()
        }, btnParams())

        container.addView(actionButton(getString(R.string.back_folder), 0xFF34495E.toInt()) {
            finish()
        }, btnParams())
    }

    private fun buildArmed(container: LinearLayout) {
        val cond = latestConditions ?: DeviceConditionsProbe.readConditions(this)
        container.addView(heading(getString(R.string.benchmark_armed_title)))
        container.addView(
            banner(
                getString(R.string.benchmark_armed_body, cond.batteryPercent),
                Color.rgb(32, 92, 58)
            )
        )
        selectedVideo()?.let { v ->
            container.addView(monoCard("Ready video: ${v.displayName}\nMode: ${stopMode.label}"))
        }
        container.addView(actionButton(getString(R.string.benchmark_start_now), 0xFF286441.toInt()) {
            startBenchmarkRun()
        }, btnParams())
        container.addView(actionButton(getString(R.string.cancel_to_home), 0xFFAC303B.toInt()) {
            handleBack()
        }, btnParams())
    }

    private fun buildResults(container: LinearLayout) {
        container.addView(heading(getString(R.string.benchmark_results_title)))
        feedbackMessage?.let { msg ->
            container.addView(banner(msg, Color.rgb(32, 92, 58)))
        }
        val rec = viewingRecord
        if (rec == null) {
            container.addView(bodyText(getString(R.string.benchmark_no_results)))
        } else {
            container.addView(monoCard(BenchmarkLogic.formatSummary(rec)))
            container.addView(actionButton(getString(R.string.benchmark_export_csv), 0xFF2B6CB0.toInt()) {
                exportCsv()
            }, btnParams())
        }
        container.addView(actionButton(getString(R.string.benchmark_new_test), 0xFF2F4F6F.toInt()) {
            feedbackMessage = null
            latestConditions = DeviceConditionsProbe.readConditions(this)
            screen = Screen.PREFLIGHT
            render()
        }, btnParams())
        container.addView(actionButton(getString(R.string.back_folder), 0xFF34495E.toInt()) {
            finish()
        }, btnParams())
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 26f
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, dp(10))
    }

    private fun bodyText(text: String) = TextView(this).apply {
        this.text = text
        textSize = 17f
        setTextColor(Color.rgb(210, 224, 240))
        setPadding(0, 0, 0, dp(12))
    }

    private fun banner(text: String, bgColor: Int) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTextColor(Color.WHITE)
        setBackgroundColor(bgColor)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(12)) }
    }

    private fun monoCard(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.rgb(225, 236, 248))
        setBackgroundColor(Color.rgb(26, 44, 68))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(12)) }
    }

    private fun actionButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 18f
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        minHeight = dp(60)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setOnClickListener { onClick() }
    }

    private fun btnParams() = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(10)) }

    private fun boolStr(value: Boolean?): String = when (value) {
        true -> "On"
        false -> "Off"
        null -> "Unknown"
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CHECKPOINT_INTERVAL_MS = 60_000L
        private const val REQ_EXPORT_CSV = 7101
    }
}
