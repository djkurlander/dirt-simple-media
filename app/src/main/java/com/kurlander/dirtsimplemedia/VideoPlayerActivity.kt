package com.kurlander.dirtsimplemedia

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.TextureView
import android.view.TouchDelegate
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import com.kurlander.dirtsimplemedia.media.MediaCatalog
import com.kurlander.dirtsimplemedia.media.PlaybackProgressStore
import com.kurlander.dirtsimplemedia.media.TapDebouncer
import com.kurlander.dirtsimplemedia.media.ThumbnailCache
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import com.kurlander.dirtsimplemedia.policy.ImmersiveBarsHelper
import com.kurlander.dirtsimplemedia.policy.LockTaskController
import com.kurlander.dirtsimplemedia.policy.OperatingMode

/**
 * Offline Media3/ExoPlayer fullscreen video player shared by Movies and YouTube.
 * Uses aspect-preserving fit mode, large accessible controls, in-app Home return,
 * portable resume position, and graceful error handling without stack traces.
 */
class VideoPlayerActivity : Activity() {
    private var mediaUriString: String = ""
    private var videoTitle: String = ""
    private var stableId: String = ""

    private var player: ExoPlayer? = null
    private lateinit var progressStore: PlaybackProgressStore
    private lateinit var lockTaskController: LockTaskController
    private lateinit var comfortPrefs: DeviceComfortPrefs
    private val debouncer = TapDebouncer()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var playerView: PlayerView
    private lateinit var controlsOverlay: LinearLayout
    private lateinit var playPauseButton: Button
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var errorOverlay: LinearLayout

    private var userSeeking: Boolean = false
    private var wasPlayingBeforeSeek: Boolean = false
    private var lastScrubSeekUptimeMs: Long = 0L
    private var controlsVisible: Boolean = true
    private var playerPrepared: Boolean = false
    private var lastPlayLabelRes: Int = 0
    private var lastSeekMaxSec: Int = -1
    private var lastSeekPosSec: Int = -1
    private var lastTimeText: String = ""
    private var pendingPrepareRunnable: Runnable? = null
    private var pendingSeekTargetMs: Long = -1L

    private val commitPendingSeek = Runnable {
        val target = pendingSeekTargetMs
        pendingSeekTargetMs = -1L
        if (target >= 0L) {
            player?.seekTo(target)
            updateTransportUi()
        }
    }

    private val progressUpdater = object : Runnable {
        override fun run() {
            if (!controlsVisible || player?.isPlaying != true) return
            updateTransportUi()
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val autoHideControls = Runnable {
        if (player?.isPlaying == true && !userSeeking && errorOverlay.visibility != View.VISIBLE) {
            setControlsVisible(false)
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        controlsOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.removeCallbacks(autoHideControls)
        if (visible) {
            updateTransportUi()
            if (player?.isPlaying == true) {
                mainHandler.postDelayed(progressUpdater, 500L)
                mainHandler.postDelayed(autoHideControls, 4_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mediaUriString = intent.getStringExtra(EXTRA_URI).orEmpty()
        videoTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        stableId = intent.getStringExtra(EXTRA_STABLE_ID).orEmpty()

        progressStore = PlaybackProgressStore(this)
        lockTaskController = LockTaskController(this)
        comfortPrefs = DeviceComfortPrefs(this)
        comfortPrefs.applyOrientation(this)

        buildLayout()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        initializePlayer()
    }

    override fun onResume() {
        super.onResume()
        ThumbnailCache.get(this).setPlaybackActive(true)
        comfortPrefs.applyOrientation(this)
        comfortPrefs.clampMediaVolume(this)
        lockTaskController.reconcileOnResume(this)
        ImmersiveBarsHelper.applyIfNeeded(
            this,
            isBasicUnmanagedMode = !lockTaskController.isDeviceOwner(),
            basicImmersiveEnabled = comfortPrefs.basicImmersiveEnabled()
        )
        if (controlsVisible) {
            updateTransportUi()
            if (player?.isPlaying == true) {
                mainHandler.removeCallbacks(progressUpdater)
                mainHandler.postDelayed(progressUpdater, 500L)
                scheduleControlsAutoHide()
            }
        }
    }

    override fun onPause() {
        ThumbnailCache.get(this).setPlaybackActive(false)
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.removeCallbacks(autoHideControls)
        mainHandler.removeCallbacks(commitPendingSeek)
        pendingSeekTargetMs = -1L
        userSeeking = false
        wasPlayingBeforeSeek = false
        saveCurrentProgress()
        player?.let {
            it.pause()
            it.volume = 1f
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun onStop() {
        releasePlayer()
        super.onStop()
    }

    @OptIn(UnstableApi::class)
    private fun initializePlayer() {
        if (mediaUriString.isEmpty()) {
            showPlaybackError()
            return
        }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .build()
        player = exo
        playerView.player = exo

        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (controlsVisible) {
                        mainHandler.removeCallbacks(progressUpdater)
                        mainHandler.postDelayed(progressUpdater, 500L)
                        scheduleControlsAutoHide()
                    }
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    mainHandler.removeCallbacks(progressUpdater)
                    mainHandler.removeCallbacks(autoHideControls)
                }
                if (controlsVisible) updateTransportUi()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    if (stableId.isNotEmpty()) {
                        progressStore.savePosition(stableId, 0L, exo.duration.coerceAtLeast(0L))
                    }
                    setControlsVisible(true)
                } else if (controlsVisible) {
                    updateTransportUi()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                showPlaybackError()
            }
        })

        try {
            val uri = Uri.parse(mediaUriString)
            exo.setMediaItem(MediaItem.fromUri(uri))
            val resumeMs = if (stableId.isNotEmpty() && comfortPrefs.resumeVideosEnabled()) {
                progressStore.getResumePositionMs(stableId, comfortPrefs.resumeMaxAgeMs())
            } else 0L
            if (resumeMs > 0L) {
                exo.seekTo(resumeMs)
            }
            exo.playWhenReady = true
            playerPrepared = false
            prepareWhenSurfaceReady(exo, deadlineMs = SystemClock.elapsedRealtime() + 500L)
        } catch (_: Exception) {
            showPlaybackError()
        }
    }

    /**
     * Wait until PlayerView's TextureView surface is available before calling prepare().
     * Avoids configuring MediaCodec on a PlaceholderSurface and hot-swapping via setOutputSurface(),
     * which can leave blank frames in Codec2 output buffer rings on some Android decoders.
     */
    @OptIn(UnstableApi::class)
    private fun prepareWhenSurfaceReady(exo: ExoPlayer, deadlineMs: Long) {
        if (player !== exo || playerPrepared || isFinishing || isDestroyed) return
        val textureView = playerView.videoSurfaceView as? TextureView
        if (textureView == null || textureView.isAvailable || SystemClock.elapsedRealtime() >= deadlineMs) {
            playerPrepared = true
            pendingPrepareRunnable = null
            exo.prepare()
            return
        }
        val retry = Runnable { prepareWhenSurfaceReady(exo, deadlineMs) }
        pendingPrepareRunnable = retry
        playerView.postOnAnimation(retry)
    }

    private fun saveCurrentProgress() {
        val exo = player ?: return
        if (stableId.isEmpty() || !comfortPrefs.resumeVideosEnabled()) return
        val dur = exo.duration.coerceAtLeast(0L)
        val pos = exo.currentPosition.coerceAtLeast(0L)
        progressStore.savePosition(stableId, pos, dur)
    }

    private fun silenceForExit() {
        mainHandler.removeCallbacks(commitPendingSeek)
        pendingSeekTargetMs = -1L
        saveCurrentProgress()
        player?.let { exo ->
            exo.volume = 0f
            exo.pause()
        }
    }

    private fun releasePlayer() {
        mainHandler.removeCallbacks(commitPendingSeek)
        pendingSeekTargetMs = -1L
        pendingPrepareRunnable?.let { playerView.removeCallbacks(it) }
        pendingPrepareRunnable = null
        playerPrepared = false
        saveCurrentProgress()
        playerView.player = null
        player?.release()
        player = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun enqueueStepSeek(deltaMs: Long) {
        val exo = player ?: return
        val duration = exo.duration.coerceAtLeast(0L)
        val base = if (pendingSeekTargetMs >= 0L) pendingSeekTargetMs else exo.currentPosition.coerceAtLeast(0L)
        val rawTarget = (base + deltaMs).coerceAtLeast(0L)
        val target = if (duration > 0L) rawTarget.coerceAtMost(duration) else rawTarget
        pendingSeekTargetMs = target
        updateSeekPreview(target, duration)
        scheduleControlsAutoHide()
        mainHandler.removeCallbacks(commitPendingSeek)
        mainHandler.postDelayed(commitPendingSeek, 180L)
    }

    private fun updateSeekPreview(positionMs: Long, durationMs: Long) {
        if (durationMs > 0L) {
            val maxSec = (durationMs / 1000L).toInt().coerceAtLeast(1)
            val posSec = (positionMs / 1000L).toInt().coerceIn(0, maxSec)
            if (maxSec != lastSeekMaxSec) {
                lastSeekMaxSec = maxSec
                seekBar.max = maxSec
            }
            if (posSec != lastSeekPosSec) {
                lastSeekPosSec = posSec
                seekBar.progress = posSec
            }
        }
        val posText = MediaCatalog.formatDuration(positionMs).ifEmpty { "0:00" }
        val durText = MediaCatalog.formatDuration(durationMs).ifEmpty { "0:00" }
        val formatted = getString(R.string.video_time_progress, posText, durText)
        if (formatted != lastTimeText) {
            lastTimeText = formatted
            timeLabel.text = formatted
        }
    }

    private fun showPlaybackError() {
        errorOverlay.visibility = View.VISIBLE
        controlsOverlay.visibility = View.GONE
    }

    private fun scheduleControlsAutoHide() {
        mainHandler.removeCallbacks(autoHideControls)
        if (controlsVisible && player?.isPlaying == true) {
            mainHandler.postDelayed(autoHideControls, 4_000L)
        }
    }

    private fun updateTransportUi() {
        val exo = player ?: return
        val labelRes = if (exo.isPlaying) R.string.pause_video else R.string.play_video
        if (labelRes != lastPlayLabelRes) {
            lastPlayLabelRes = labelRes
            playPauseButton.setText(labelRes)
        }
        val duration = exo.duration.coerceAtLeast(0L)
        val position = if (pendingSeekTargetMs >= 0L) pendingSeekTargetMs else exo.currentPosition.coerceAtLeast(0L)
        if (!userSeeking && duration > 0L) {
            updateSeekPreview(position, duration)
        } else if (!userSeeking) {
            val posText = MediaCatalog.formatDuration(position).ifEmpty { "0:00" }
            val durText = MediaCatalog.formatDuration(duration).ifEmpty { "0:00" }
            val formatted = getString(R.string.video_time_progress, posText, durText)
            if (formatted != lastTimeText) {
                lastTimeText = formatted
                timeLabel.text = formatted
            }
        }
    }

    private fun returnToHome() {
        silenceForExit()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun buildLayout() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        playerView = (layoutInflater.inflate(R.layout.view_video_player, root, false) as PlayerView).apply {
            setOnClickListener {
                if (errorOverlay.visibility != View.VISIBLE) {
                    setControlsVisible(!controlsVisible)
                }
            }
        }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))

        controlsOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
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
                    dp(16) + bars.left, dp(16) + bars.top,
                    dp(16) + bars.right, dp(16) + bars.bottom
                )
                insets
            }
        }

        // Top navigation bar (Home + Back + Title)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(190, 16, 28, 44))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val homeBtn = controlButton(getString(R.string.home), 0xFF175EA8.toInt(), R.drawable.ic_home) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) returnToHome()
        }.apply { id = R.id.btn_home }
        val backBtn = controlButton(getString(R.string.back_folder), 0xFF34495E.toInt(), R.drawable.ic_back) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) {
                silenceForExit()
                finish()
            }
        }.apply { id = R.id.btn_back }
        val titleText = TextView(this).apply {
            id = R.id.video_title
            text = videoTitle
            textSize = 22f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(8), 0)
        }
        topBar.addView(homeBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        topBar.addView(backBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        topBar.addView(titleText, LinearLayout.LayoutParams(0, -2, 1f))
        controlsOverlay.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        // Middle transparent tap spacer to toggle controls
        val spacer = View(this).apply {
            setOnClickListener {
                setControlsVisible(!controlsVisible)
            }
        }
        controlsOverlay.addView(spacer, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom playback controls bar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(200, 16, 28, 44))
            setPadding(dp(14), dp(8), dp(14), dp(12))
            isClickable = true
        }

        val seekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        seekBar = SeekBar(this).apply {
            id = R.id.video_seek_bar
            minHeight = dp(60)
            setPadding(dp(16), dp(20), dp(16), dp(20))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = player?.duration?.coerceAtLeast(0L) ?: 0L
                        val posText = MediaCatalog.formatDuration(progress * 1000L).ifEmpty { "0:00" }
                        val durText = MediaCatalog.formatDuration(dur).ifEmpty { "0:00" }
                        val formatted = getString(R.string.video_time_progress, posText, durText)
                        if (formatted != lastTimeText) {
                            lastTimeText = formatted
                            timeLabel.text = formatted
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastScrubSeekUptimeMs >= 200L) {
                            lastScrubSeekUptimeMs = now
                            player?.seekTo(progress * 1000L)
                        }
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {
                    userSeeking = true
                    lastScrubSeekUptimeMs = 0L
                    mainHandler.removeCallbacks(commitPendingSeek)
                    pendingSeekTargetMs = -1L
                    mainHandler.removeCallbacks(autoHideControls)
                    val exo = player
                    wasPlayingBeforeSeek = exo?.playWhenReady == true && exo.playbackState != Player.STATE_ENDED
                    exo?.let {
                        it.volume = 0f
                        it.pause()
                    }
                }
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    userSeeking = false
                    val exo = player
                    bar?.let {
                        lastSeekPosSec = it.progress
                        exo?.seekTo(it.progress * 1000L)
                    }
                    exo?.volume = 1f
                    if (wasPlayingBeforeSeek) {
                        exo?.play()
                    }
                    wasPlayingBeforeSeek = false
                    updateTransportUi()
                    scheduleControlsAutoHide()
                }
            })
        }
        timeLabel = TextView(this).apply {
            text = getString(R.string.video_time_progress, "0:00", "0:00")
            textSize = 18f
            typeface = android.graphics.Typeface.MONOSPACE
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setTextColor(Color.WHITE)
            setPadding(dp(12), 0, 0, 0)
        }
        seekRow.addView(seekBar, LinearLayout.LayoutParams(0, dp(60), 1f))
        seekRow.addView(timeLabel, LinearLayout.LayoutParams(dp(150), -2))
        bottomBar.addView(seekRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(6)) })
        bottomBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val hitRect = Rect()
            seekBar.getDrawingRect(hitRect)
            bottomBar.offsetDescendantRectToMyCoords(seekBar, hitRect)
            hitRect.top = 0
            hitRect.bottom += dp(8)
            hitRect.left = (hitRect.left - dp(12)).coerceAtLeast(0)
            hitRect.right += dp(12)
            bottomBar.touchDelegate = TouchDelegate(hitRect, seekBar)
        }

        val transportRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val rewindBtn = controlButton(getString(R.string.rewind_10s), 0xFF34495E.toInt()) {
            enqueueStepSeek(-10_000L)
        }
        playPauseButton = controlButton(getString(R.string.pause_video), 0xFF286441.toInt()) {
            player?.let { exo ->
                if (exo.playbackState == Player.STATE_ENDED) {
                    exo.seekTo(0L)
                    exo.play()
                } else if (exo.isPlaying) {
                    exo.pause()
                } else {
                    exo.play()
                }
            }
            updateTransportUi()
        }.apply { id = R.id.btn_play_pause }
        val forwardBtn = controlButton(getString(R.string.forward_10s), 0xFF34495E.toInt()) {
            enqueueStepSeek(10_000L)
        }
        transportRow.addView(rewindBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(6), 0, dp(6), 0) })
        transportRow.addView(playPauseButton, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(6), 0, dp(6), 0) })
        transportRow.addView(forwardBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(6), 0, dp(6), 0) })
        bottomBar.addView(transportRow, LinearLayout.LayoutParams(-1, -2))
        controlsOverlay.addView(bottomBar, LinearLayout.LayoutParams(-1, -2))

        root.addView(controlsOverlay, FrameLayout.LayoutParams(-1, -1))

        // Friendly error overlay (never crashes or displays stack traces)
        errorOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(16, 28, 44))
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        errorOverlay.addView(TextView(this).apply {
            id = R.id.media_error_text
            setText(R.string.video_playback_error)
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(24))
        }, LinearLayout.LayoutParams(-1, -2))
        val errorButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        errorButtons.addView(controlButton(getString(R.string.home), 0xFF175EA8.toInt(), R.drawable.ic_home) {
            returnToHome()
        }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, dp(8), 0) })
        errorButtons.addView(controlButton(getString(R.string.back_folder), 0xFF34495E.toInt(), R.drawable.ic_back) {
            finish()
        }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, dp(8), 0) })
        errorOverlay.addView(errorButtons, LinearLayout.LayoutParams(-1, -2))
        root.addView(errorOverlay, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
        controlsOverlay.requestApplyInsets()
    }

    private fun controlButton(
        label: String,
        color: Int,
        iconRes: Int = 0,
        onClick: () -> Unit
    ) = Button(this).apply {
        text = label
        textSize = 20f
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        minHeight = dp(64)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        if (iconRes != 0) {
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        }
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_URI = "media_uri"
        const val EXTRA_TITLE = "media_title"
        const val EXTRA_STABLE_ID = "stable_id"
    }
}
