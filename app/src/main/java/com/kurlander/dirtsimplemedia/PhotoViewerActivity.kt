package com.kurlander.dirtsimplemedia

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.kurlander.dirtsimplemedia.media.MediaBitmapDecoder
import com.kurlander.dirtsimplemedia.media.MediaCatalog
import com.kurlander.dirtsimplemedia.media.MediaKind
import com.kurlander.dirtsimplemedia.media.OfflineSpeaker
import com.kurlander.dirtsimplemedia.media.TapDebouncer
import com.kurlander.dirtsimplemedia.media.ThumbnailCache
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import com.kurlander.dirtsimplemedia.policy.ImmersiveBarsHelper
import com.kurlander.dirtsimplemedia.policy.LockTaskController
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import com.kurlander.dirtsimplemedia.policy.SpeakMode
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Unified full-screen swipeable viewer for the Pictures collection.
 * Supports swiping left/right seamlessly across still photos, videos (.mov/.mp4/.m4v),
 * and audio clips (.m4a) using a single shared Media3/ExoPlayer instance for 2 GB RAM safety.
 * Videos and audio auto-play immediately when swiped to and silence cleanly on swipe away or exit.
 */
class PhotoViewerActivity : Activity() {
    private data class GalleryItem(
        val uri: String,
        val title: String,
        val kind: MediaKind,
        val dateLabel: String = ""
    )

    private var items: List<GalleryItem> = emptyList()
    private var currentIndex: Int = 0
    private var choiceMode: Boolean = false
    private var captionModeOverride: PictureCaptionMode? = null
    private var speakMode: SpeakMode = SpeakMode.DEFAULT
    private var speaker: OfflineSpeaker? = null
    private val speakDebouncer = TapDebouncer(minIntervalMs = 600L)
    private var lastSpokenIndex: Int = -1

    private lateinit var lockTaskController: LockTaskController
    private lateinit var comfortPrefs: DeviceComfortPrefs
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val debouncer = TapDebouncer()

    private lateinit var titleView: TextView
    private lateinit var counterView: TextView
    private lateinit var pager: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var snapHelper: PagerSnapHelper
    private lateinit var adapter: GalleryPagerAdapter

    private var player: ExoPlayer? = null
    private var activeMediaPosition: Int = -1
    private var activeMediaHolder: GalleryPageHolder? = null
    private var playerPrepared: Boolean = false
    private var pendingPrepareRunnable: Runnable? = null
    private var pausedMidSwipe: Boolean = false
    private var userSeeking: Boolean = false
    private var wasPlayingBeforeSeek: Boolean = false
    private var lastScrubSeekUptimeMs: Long = 0L
    private var controlsVisible: Boolean = true
    private var lastPlayLabelRes: Int = 0
    private var lastSeekMaxSec: Int = -1
    private var lastSeekPosSec: Int = -1
    private var lastTimeText: String = ""

    private val progressUpdater = object : Runnable {
        override fun run() {
            if (!controlsVisible || player?.isPlaying != true) return
            updateActiveTransportUi()
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val autoHideControls = Runnable {
        val holder = activeMediaHolder ?: return@Runnable
        val item = items.getOrNull(activeMediaPosition) ?: return@Runnable
        if (item.kind == MediaKind.VIDEO &&
            player?.isPlaying == true &&
            !userSeeking &&
            holder.errorText.visibility != View.VISIBLE
        ) {
            setMediaControlsVisible(holder, false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        choiceMode = intent.getBooleanExtra(EXTRA_CHOICE_MODE, false)
        captionModeOverride = intent.getStringExtra(EXTRA_CAPTION_MODE)
            ?.let { raw -> PictureCaptionMode.entries.firstOrNull { it.name == raw } }
        speakMode = intent.getStringExtra(EXTRA_SPEAK_MODE)
            ?.let { raw -> SpeakMode.entries.firstOrNull { it.name == raw } }
            ?: SpeakMode.DEFAULT
        if (speakMode != SpeakMode.NONE) {
            speaker = OfflineSpeaker(this)
        }
        val uris = intent.getStringArrayListExtra(EXTRA_URIS).orEmpty()
        val titles = intent.getStringArrayListExtra(EXTRA_TITLES).orEmpty()
        val kindNames = intent.getStringArrayListExtra(EXTRA_KINDS).orEmpty()
        val dates = intent.getStringArrayListExtra(EXTRA_DATES).orEmpty()
        items = uris.mapIndexed { idx, uri ->
            val kind = kindNames.getOrNull(idx)
                ?.let { raw -> MediaKind.entries.firstOrNull { it.name == raw } }
                ?: MediaKind.IMAGE
            GalleryItem(
                uri = uri,
                title = titles.getOrNull(idx).orEmpty(),
                kind = kind,
                dateLabel = dates.getOrNull(idx).orEmpty()
            )
        }
        currentIndex = savedInstanceState?.getInt(STATE_INDEX)
            ?: intent.getIntExtra(EXTRA_INDEX, 0)
        if (items.isNotEmpty()) {
            currentIndex = currentIndex.coerceIn(0, items.lastIndex)
        }

        lockTaskController = LockTaskController(this)
        comfortPrefs = DeviceComfortPrefs(this)
        comfortPrefs.applyOrientation(this)

        buildLayout()
        updateHeader()
        if (items.isNotEmpty()) {
            pager.scrollToPosition(currentIndex)
        }

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                silenceForExit()
                finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        pager.post {
            if (!isFinishing && !isDestroyed && items.isNotEmpty()) {
                activatePage(currentIndex, forceMediaRestart = true)
                speakCurrentItemIfEnabled(force = false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        comfortPrefs.applyOrientation(this)
        comfortPrefs.clampMediaVolume(this)
        updateHeader()
        lockTaskController.reconcileOnResume(this)
        ImmersiveBarsHelper.applyIfNeeded(
            this,
            isBasicUnmanagedMode = !lockTaskController.isDeviceOwner(),
            basicImmersiveEnabled = comfortPrefs.basicImmersiveEnabled()
        )
    }

    override fun onPause() {
        speaker?.stop()
        ThumbnailCache.get(this).setPlaybackActive(false)
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.removeCallbacks(autoHideControls)
        userSeeking = false
        wasPlayingBeforeSeek = false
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

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_INDEX, currentIndex)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        speaker?.shutdown()
        speaker = null
        releasePlayer()
        decodeExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun speakCurrentItemIfEnabled(force: Boolean) {
        if (speakMode == SpeakMode.NONE) return
        val item = items.getOrNull(currentIndex) ?: return
        if (item.kind != MediaKind.IMAGE) return
        if (!force && lastSpokenIndex == currentIndex) return
        val phrase = item.title.trim()
        if (phrase.isEmpty()) return
        lastSpokenIndex = currentIndex
        comfortPrefs.clampMediaVolume(this)
        speaker?.speak(phrase)
    }

    @Deprecated("Legacy callback retained for API 29-32 compatibility")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        silenceForExit()
        finish()
    }

    private fun effectiveCaptionMode(): PictureCaptionMode =
        captionModeOverride ?: if (choiceMode) PictureCaptionMode.TITLE else comfortPrefs.pictureCaptionMode()

    private fun updateHeader() {
        val item = items.getOrNull(currentIndex)
        if (choiceMode) {
            titleView.text = ""
            counterView.visibility = View.GONE
            return
        }
        titleView.text = when (effectiveCaptionMode()) {
            PictureCaptionMode.NONE -> ""
            PictureCaptionMode.TITLE -> item?.title.orEmpty()
            PictureCaptionMode.DATE -> item?.dateLabel.orEmpty()
        }
        counterView.visibility = View.VISIBLE
        counterView.text = if (items.isNotEmpty()) {
            getString(R.string.photo_position_counter, currentIndex + 1, items.size)
        } else ""
    }

    @OptIn(UnstableApi::class)
    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .build()
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                ThumbnailCache.get(this@PhotoViewerActivity).setPlaybackActive(isPlaying)
                val holder = activeMediaHolder ?: return
                val item = items.getOrNull(activeMediaPosition)
                if (isPlaying) {
                    if (item?.kind == MediaKind.VIDEO) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    if (controlsVisible) {
                        mainHandler.removeCallbacks(progressUpdater)
                        mainHandler.postDelayed(progressUpdater, 500L)
                        scheduleAutoHideIfVideo(holder, item?.kind)
                    }
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    mainHandler.removeCallbacks(progressUpdater)
                    mainHandler.removeCallbacks(autoHideControls)
                }
                if (controlsVisible) updateActiveTransportUi()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val holder = activeMediaHolder ?: return
                if (playbackState == Player.STATE_ENDED) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    setMediaControlsVisible(holder, true)
                } else if (controlsVisible) {
                    updateActiveTransportUi()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val holder = activeMediaHolder ?: return
                val item = items.getOrNull(activeMediaPosition)
                showMediaError(holder, item?.kind ?: MediaKind.VIDEO)
            }
        })
        player = exo
        return exo
    }

    private fun activatePage(position: Int, forceMediaRestart: Boolean = false) {
        if (position !in items.indices) return
        val sameMediaPage = (position == activeMediaPosition && !forceMediaRestart)
        currentIndex = position
        updateHeader()

        if (sameMediaPage) {
            if (pausedMidSwipe) {
                pausedMidSwipe = false
                player?.let { exo ->
                    exo.volume = 1f
                    exo.play()
                }
            }
            return
        }

        stopAndDetachActiveMedia()
        val item = items[position]
        if (item.kind == MediaKind.IMAGE) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            speakCurrentItemIfEnabled(force = false)
            return
        }

        val holder = pager.findViewHolderForAdapterPosition(position) as? GalleryPageHolder
        if (holder == null) {
            // Holder not laid out yet (e.g. initial scrollToPosition); retry on next frame.
            pager.post {
                if (!isFinishing && !isDestroyed && currentIndex == position) {
                    activatePage(position, forceMediaRestart = true)
                }
            }
            return
        }

        startMediaOnHolder(position, item, holder)
    }

    private fun startMediaOnHolder(position: Int, item: GalleryItem, holder: GalleryPageHolder) {
        activeMediaPosition = position
        activeMediaHolder = holder
        pausedMidSwipe = false
        lastPlayLabelRes = 0
        lastSeekMaxSec = -1
        lastSeekPosSec = -1
        lastTimeText = ""

        holder.errorText.visibility = View.GONE
        holder.mediaContainer.visibility = View.VISIBLE
        holder.playerView.visibility = if (item.kind == MediaKind.VIDEO) View.VISIBLE else View.GONE
        holder.audioBackdrop.visibility = if (item.kind == MediaKind.AUDIO) View.VISIBLE else View.GONE
        setMediaControlsVisible(holder, true)

        comfortPrefs.clampMediaVolume(this)
        val exo = ensurePlayer()
        if (item.kind == MediaKind.VIDEO) {
            holder.playerView.player = exo
        } else {
            holder.playerView.player = null
        }

        try {
            exo.stop()
            exo.clearMediaItems()
            exo.volume = 1f
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(item.uri)))
            exo.playWhenReady = true
            playerPrepared = false
            if (item.kind == MediaKind.VIDEO) {
                prepareWhenSurfaceReady(exo, holder.playerView, SystemClock.elapsedRealtime() + 500L)
            } else {
                playerPrepared = true
                exo.prepare()
            }
        } catch (_: Exception) {
            showMediaError(holder, item.kind)
        }
    }

    /**
     * Waits until PlayerView's TextureView surface is available before calling prepare().
     * Prevents PlaceholderSurface -> setOutputSurface() blank-frame flashes on Android decoders.
     */
    @OptIn(UnstableApi::class)
    private fun prepareWhenSurfaceReady(exo: ExoPlayer, playerView: PlayerView, deadlineMs: Long) {
        if (player !== exo || playerPrepared || isFinishing || isDestroyed) return
        val textureView = playerView.videoSurfaceView as? TextureView
        if (textureView == null || textureView.isAvailable || SystemClock.elapsedRealtime() >= deadlineMs) {
            playerPrepared = true
            pendingPrepareRunnable = null
            exo.prepare()
            return
        }
        val retry = Runnable { prepareWhenSurfaceReady(exo, playerView, deadlineMs) }
        pendingPrepareRunnable = retry
        playerView.postOnAnimation(retry)
    }

    private fun stopAndDetachActiveMedia() {
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.removeCallbacks(autoHideControls)
        activeMediaHolder?.let { holder ->
            pendingPrepareRunnable?.let { holder.playerView.removeCallbacks(it) }
            holder.playerView.player = null
        }
        pendingPrepareRunnable = null
        playerPrepared = false
        pausedMidSwipe = false
        activeMediaHolder = null
        activeMediaPosition = -1
        player?.let { exo ->
            exo.volume = 0f
            exo.pause()
            exo.stop()
            exo.clearMediaItems()
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun silenceForExit() {
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.removeCallbacks(autoHideControls)
        player?.let { exo ->
            exo.volume = 0f
            exo.pause()
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun releasePlayer() {
        stopAndDetachActiveMedia()
        player?.release()
        player = null
    }

    private fun setMediaControlsVisible(holder: GalleryPageHolder, visible: Boolean) {
        controlsVisible = visible
        holder.controlsBar.visibility = if (visible) View.VISIBLE else View.GONE
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.removeCallbacks(autoHideControls)
        if (visible && holder === activeMediaHolder) {
            updateActiveTransportUi()
            if (player?.isPlaying == true) {
                mainHandler.postDelayed(progressUpdater, 500L)
                scheduleAutoHideIfVideo(holder, items.getOrNull(activeMediaPosition)?.kind)
            }
        }
    }

    private fun scheduleAutoHideIfVideo(holder: GalleryPageHolder, kind: MediaKind?) {
        mainHandler.removeCallbacks(autoHideControls)
        if (kind == MediaKind.VIDEO && controlsVisible && holder === activeMediaHolder && player?.isPlaying == true) {
            mainHandler.postDelayed(autoHideControls, 4_000L)
        }
    }

    private fun updateActiveTransportUi() {
        val holder = activeMediaHolder ?: return
        val exo = player ?: return
        val labelRes = if (exo.isPlaying) R.string.pause_video else R.string.play_video
        if (labelRes != lastPlayLabelRes) {
            lastPlayLabelRes = labelRes
            holder.playPauseBtn.setText(labelRes)
        }
        val duration = exo.duration.coerceAtLeast(0L)
        val position = exo.currentPosition.coerceAtLeast(0L)
        if (!userSeeking && duration > 0L) {
            val maxSec = (duration / 1000L).toInt().coerceAtLeast(1)
            val posSec = (position / 1000L).toInt().coerceIn(0, maxSec)
            if (maxSec != lastSeekMaxSec) {
                lastSeekMaxSec = maxSec
                holder.seekBar.max = maxSec
            }
            if (posSec != lastSeekPosSec) {
                lastSeekPosSec = posSec
                holder.seekBar.progress = posSec
            }
        }
        val posText = MediaCatalog.formatDuration(position).ifEmpty { "0:00" }
        val durText = MediaCatalog.formatDuration(duration).ifEmpty { "0:00" }
        val formatted = getString(R.string.video_time_progress, posText, durText)
        if (formatted != lastTimeText) {
            lastTimeText = formatted
            holder.timeLabel.text = formatted
        }
    }

    private fun showMediaError(holder: GalleryPageHolder, kind: MediaKind) {
        holder.mediaContainer.visibility = View.GONE
        holder.imageView.visibility = View.GONE
        holder.errorText.setText(
            when (kind) {
                MediaKind.IMAGE -> R.string.photo_load_error
                MediaKind.VIDEO -> R.string.video_playback_error
                MediaKind.AUDIO -> R.string.audio_playback_error
            }
        )
        holder.errorText.visibility = View.VISIBLE
    }

    private fun decodeSampledBitmap(uri: Uri, maxW: Int, maxH: Int): Bitmap? =
        MediaBitmapDecoder.decodeImage(
            context = this,
            uri = uri,
            maxW = maxW,
            maxH = maxH,
            requireSoftware = false
        )

    private fun returnToHome() {
        silenceForExit()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(12), dp(12), dp(12), dp(12))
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
                    dp(12) + bars.left, dp(12) + bars.top,
                    dp(12) + bars.right, dp(12) + bars.bottom
                )
                insets
            }
        }

        // Top bar: Home + Back + Title + Counter (always accessible, no bottom Prev/Next bar)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(16, 28, 44))
            setPadding(dp(10), dp(8), dp(12), dp(8))
        }
        val homeBtn = viewerButton(getString(R.string.home), 0xFF175EA8.toInt(), R.drawable.ic_home) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) returnToHome()
        }.apply { id = R.id.btn_home }
        val backBtn = viewerButton(getString(R.string.back_folder), 0xFF34495E.toInt(), R.drawable.ic_back) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) {
                silenceForExit()
                finish()
            }
        }.apply { id = R.id.btn_back }
        titleView = TextView(this).apply {
            id = R.id.photo_title
            textSize = 22f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(8), 0)
        }
        counterView = TextView(this).apply {
            id = R.id.photo_counter
            textSize = 18f
            setTextColor(Color.rgb(200, 215, 230))
        }
        topBar.addView(homeBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        topBar.addView(backBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(counterView, LinearLayout.LayoutParams(-2, -2))
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        // Full-bleed swipeable horizontal pager across photos, videos, and audio
        layoutManager = object : LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false) {
            override fun canScrollHorizontally(): Boolean = !choiceMode && super.canScrollHorizontally()
        }
        adapter = GalleryPagerAdapter()
        snapHelper = PagerSnapHelper()
        pager = object : RecyclerView(this) {
            // Fullscreen pager has no scrolling list rows; disabling child pressed delay lets
            // SeekBar inside a video/audio page begin scrubbing immediately on ACTION_DOWN.
            override fun shouldDelayChildPressedState(): Boolean = false
        }.apply {
            id = R.id.gallery_pager
            layoutManager = this@PhotoViewerActivity.layoutManager
            adapter = this@PhotoViewerActivity.adapter
            itemAnimator = null
            setItemViewCacheSize(1)
            setBackgroundColor(Color.BLACK)
        }
        snapHelper.attachToRecyclerView(pager)
        pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val holder = activeMediaHolder ?: return
                if (!pausedMidSwipe && recyclerView.width > 0 && abs(holder.itemView.left) > recyclerView.width / 5) {
                    if (player?.isPlaying == true) {
                        pausedMidSwipe = true
                        player?.let { exo ->
                            exo.volume = 0f
                            exo.pause()
                        }
                    }
                }
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    val snapped = snapHelper.findSnapView(layoutManager) ?: return
                    val pos = layoutManager.getPosition(snapped)
                    if (pos != RecyclerView.NO_POSITION) {
                        activatePage(pos)
                    }
                }
            }
        })
        root.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        root.requestApplyInsets()
    }

    private inner class GalleryPagerAdapter : RecyclerView.Adapter<GalleryPageHolder>() {
        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GalleryPageHolder {
            val pageRoot = FrameLayout(parent.context).apply {
                setBackgroundColor(if (choiceMode) Color.rgb(16, 28, 44) else Color.BLACK)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            val choiceCard = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(16), dp(20), dp(16))
            }

            val imageView = ImageView(parent.context).apply {
                id = R.id.photo_image
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = getString(R.string.pictures)
                if (choiceMode) {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(248, 250, 253))
                        cornerRadius = dp(20).toFloat()
                    }
                    setPadding(dp(24), dp(24), dp(24), dp(24))
                }
                visibility = View.GONE
            }
            val choiceLabel = TextView(parent.context).apply {
                textSize = 36f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(16), dp(16), dp(8))
                visibility = View.GONE
            }
            if (choiceMode) {
                choiceCard.addView(imageView, LinearLayout.LayoutParams(-1, 0, 1f))
                choiceCard.addView(choiceLabel, LinearLayout.LayoutParams(-1, -2))
                pageRoot.addView(choiceCard, FrameLayout.LayoutParams(-1, -1))
            } else {
                pageRoot.addView(imageView, FrameLayout.LayoutParams(-1, -1))
            }

            val mediaContainer = FrameLayout(parent.context).apply {
                setBackgroundColor(Color.BLACK)
                visibility = View.GONE
            }
            val playerView = (layoutInflater.inflate(R.layout.view_video_player, mediaContainer, false) as PlayerView)
            mediaContainer.addView(playerView, FrameLayout.LayoutParams(-1, -1))

            val audioBackdrop = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.rgb(16, 28, 44))
                setPadding(dp(24), dp(24), dp(24), dp(96))
                visibility = View.GONE
            }
            val audioIcon = ImageView(parent.context).apply {
                id = R.id.gallery_audio_icon
                setImageResource(R.drawable.ic_audio)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val audioTitle = TextView(parent.context).apply {
                textSize = 26f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(20), dp(16), 0)
            }
            audioBackdrop.addView(audioIcon, LinearLayout.LayoutParams(dp(120), dp(120)))
            audioBackdrop.addView(audioTitle, LinearLayout.LayoutParams(-1, -2))
            mediaContainer.addView(audioBackdrop, FrameLayout.LayoutParams(-1, -1))

            // Compact bottom controls overlay for video & audio pages.
            // Lock out horizontal pager interception on ACTION_DOWN anywhere in the controls bar
            // so scrubbing never triggers a left/right gallery swipe.
            val controlsBar = object : LinearLayout(parent.context) {
                override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        getParent()?.requestDisallowInterceptTouchEvent(true)
                    }
                    return super.onInterceptTouchEvent(ev)
                }

                override fun onTouchEvent(event: MotionEvent): Boolean {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        getParent()?.requestDisallowInterceptTouchEvent(true)
                    }
                    return super.onTouchEvent(event)
                }

                override fun performClick(): Boolean = super.performClick()
            }.apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.argb(200, 16, 28, 44))
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isClickable = true
            }
            val playPauseBtn = viewerButton(getString(R.string.pause_video), 0xFF286441.toInt()) {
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
                updateActiveTransportUi()
            }.apply { id = R.id.btn_play_pause }
            val seekBar = SeekBar(parent.context).apply {
                id = R.id.video_seek_bar
                minHeight = dp(60)
                setPadding(dp(16), dp(20), dp(16), dp(20))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            val holder = activeMediaHolder ?: return
                            val dur = player?.duration?.coerceAtLeast(0L) ?: 0L
                            val posText = MediaCatalog.formatDuration(progress * 1000L).ifEmpty { "0:00" }
                            val durText = MediaCatalog.formatDuration(dur).ifEmpty { "0:00" }
                            val formatted = getString(R.string.video_time_progress, posText, durText)
                            if (formatted != lastTimeText) {
                                lastTimeText = formatted
                                holder.timeLabel.text = formatted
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
                        bar?.parent?.requestDisallowInterceptTouchEvent(true)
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
                        bar?.parent?.requestDisallowInterceptTouchEvent(false)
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
                        updateActiveTransportUi()
                        activeMediaHolder?.let { h ->
                            scheduleAutoHideIfVideo(h, items.getOrNull(activeMediaPosition)?.kind)
                        }
                    }
                })
            }
            val timeLabel = TextView(parent.context).apply {
                text = getString(R.string.video_time_progress, "0:00", "0:00")
                textSize = 18f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setTextColor(Color.WHITE)
                setPadding(dp(10), 0, 0, 0)
            }
            controlsBar.addView(playPauseBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(10), 0) })
            controlsBar.addView(seekBar, LinearLayout.LayoutParams(0, dp(60), 1f))
            controlsBar.addView(timeLabel, LinearLayout.LayoutParams(dp(145), -2))
            controlsBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val hitRect = Rect()
                seekBar.getHitRect(hitRect)
                hitRect.top = 0
                hitRect.bottom = controlsBar.height
                controlsBar.touchDelegate = TouchDelegate(hitRect, seekBar)
            }
            mediaContainer.addView(controlsBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

            pageRoot.addView(mediaContainer, FrameLayout.LayoutParams(-1, -1))

            val errorText = TextView(parent.context).apply {
                id = R.id.media_error_text
                setText(R.string.photo_load_error)
                textSize = 24f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(24), dp(24), dp(24))
                visibility = View.GONE
            }
            pageRoot.addView(errorText, FrameLayout.LayoutParams(-1, -1))

            val holder = GalleryPageHolder(
                pageRoot,
                imageView,
                choiceLabel,
                mediaContainer,
                playerView,
                audioBackdrop,
                audioTitle,
                controlsBar,
                playPauseBtn,
                seekBar,
                timeLabel,
                errorText
            )
            playerView.setOnClickListener {
                if (holder === activeMediaHolder && holder.errorText.visibility != View.VISIBLE) {
                    setMediaControlsVisible(holder, holder.controlsBar.visibility != View.VISIBLE)
                }
            }
            return holder
        }

        override fun onBindViewHolder(holder: GalleryPageHolder, position: Int) {
            val item = items[position]
            holder.boundGeneration++
            val gen = holder.boundGeneration

            if (holder === activeMediaHolder && position != activeMediaPosition) {
                stopAndDetachActiveMedia()
            }

            holder.errorText.visibility = View.GONE
            holder.imageView.setImageDrawable(null)

            when (item.kind) {
                MediaKind.IMAGE -> {
                    holder.mediaContainer.visibility = View.GONE
                    holder.playerView.player = null
                    holder.imageView.visibility = View.VISIBLE
                    holder.imageView.contentDescription = item.title.ifEmpty { getString(R.string.pictures) }
                    if (choiceMode) {
                        val caption = when (effectiveCaptionMode()) {
                            PictureCaptionMode.NONE -> ""
                            PictureCaptionMode.TITLE -> item.title
                            PictureCaptionMode.DATE -> item.dateLabel
                        }
                        holder.choiceLabel.text = caption
                        holder.choiceLabel.visibility = if (caption.isNotEmpty()) View.VISIBLE else View.GONE
                        val repeatClick = View.OnClickListener {
                            if (speakMode != SpeakMode.NONE &&
                                speakDebouncer.shouldAccept(SystemClock.elapsedRealtime())
                            ) {
                                speakCurrentItemIfEnabled(force = true)
                            }
                        }
                        holder.imageView.setOnClickListener(repeatClick)
                        holder.choiceLabel.setOnClickListener(repeatClick)
                    } else {
                        holder.choiceLabel.visibility = View.GONE
                        holder.imageView.setOnClickListener(null)
                        holder.choiceLabel.setOnClickListener(null)
                    }

                    val dm = resources.displayMetrics
                    val maxW = dm.widthPixels.coerceIn(600, 1920)
                    val maxH = dm.heightPixels.coerceIn(400, 1200)
                    decodeExecutor.execute {
                        val bitmap = decodeSampledBitmap(Uri.parse(item.uri), maxW, maxH)
                        mainHandler.post {
                            if (isFinishing || isDestroyed || holder.boundGeneration != gen) return@post
                            if (bitmap != null) {
                                holder.errorText.visibility = View.GONE
                                holder.imageView.visibility = View.VISIBLE
                                holder.imageView.setImageBitmap(bitmap)
                            } else {
                                showMediaError(holder, MediaKind.IMAGE)
                            }
                        }
                    }
                }
                MediaKind.VIDEO, MediaKind.AUDIO -> {
                    holder.imageView.visibility = View.GONE
                    holder.mediaContainer.visibility = View.VISIBLE
                    holder.playerView.visibility = if (item.kind == MediaKind.VIDEO) View.VISIBLE else View.GONE
                    holder.audioBackdrop.visibility = if (item.kind == MediaKind.AUDIO) View.VISIBLE else View.GONE
                    holder.audioTitle.text = item.title
                    holder.controlsBar.visibility = View.VISIBLE
                    holder.seekBar.progress = 0
                    holder.timeLabel.text = getString(R.string.video_time_progress, "0:00", "0:00")
                    if (position == currentIndex && activeMediaPosition != position) {
                        pager.post {
                            if (!isFinishing && !isDestroyed && currentIndex == position && activeMediaPosition != position) {
                                activatePage(position, forceMediaRestart = true)
                            }
                        }
                    }
                }
            }
        }

        override fun onViewRecycled(holder: GalleryPageHolder) {
            holder.boundGeneration++
            if (holder === activeMediaHolder) {
                stopAndDetachActiveMedia()
            }
            holder.playerView.player = null
            holder.imageView.setImageDrawable(null)
            super.onViewRecycled(holder)
        }
    }

    private class GalleryPageHolder(
        root: View,
        val imageView: ImageView,
        val choiceLabel: TextView,
        val mediaContainer: FrameLayout,
        val playerView: PlayerView,
        val audioBackdrop: LinearLayout,
        val audioTitle: TextView,
        val controlsBar: LinearLayout,
        val playPauseBtn: Button,
        val seekBar: SeekBar,
        val timeLabel: TextView,
        val errorText: TextView
    ) : RecyclerView.ViewHolder(root) {
        var boundGeneration: Int = 0
    }

    private fun viewerButton(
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
        const val EXTRA_URIS = "photo_uris"
        const val EXTRA_TITLES = "photo_titles"
        const val EXTRA_KINDS = "photo_kinds"
        const val EXTRA_DATES = "photo_dates"
        const val EXTRA_INDEX = "photo_index"
        const val EXTRA_CHOICE_MODE = "photo_choice_mode"
        const val EXTRA_CAPTION_MODE = "photo_caption_mode"
        const val EXTRA_SPEAK_MODE = "photo_speak_mode"
        private const val STATE_INDEX = "photo_index"
    }
}
