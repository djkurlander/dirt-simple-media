package com.kurlander.dirtsimplemedia

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kurlander.dirtsimplemedia.benchmark.BatteryBadgeView
import com.kurlander.dirtsimplemedia.config.ConfigFolderStore
import com.kurlander.dirtsimplemedia.config.ConfigSyncResult
import com.kurlander.dirtsimplemedia.media.BrowserNode
import com.kurlander.dirtsimplemedia.media.LibrarySnapshot
import com.kurlander.dirtsimplemedia.media.LibraryStatus
import com.kurlander.dirtsimplemedia.media.LibraryTile
import com.kurlander.dirtsimplemedia.media.LibraryTileResolver
import com.kurlander.dirtsimplemedia.media.MediaCatalog
import com.kurlander.dirtsimplemedia.media.MediaEntry
import com.kurlander.dirtsimplemedia.media.MediaKind
import com.kurlander.dirtsimplemedia.media.MediaRepository
import com.kurlander.dirtsimplemedia.media.OfflineSpeaker
import com.kurlander.dirtsimplemedia.media.StoragePermissions
import com.kurlander.dirtsimplemedia.media.TapDebouncer
import com.kurlander.dirtsimplemedia.media.ThumbnailCache
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import com.kurlander.dirtsimplemedia.policy.FolderMode
import com.kurlander.dirtsimplemedia.policy.FolderSortOrder
import com.kurlander.dirtsimplemedia.policy.ImmersiveBarsHelper
import com.kurlander.dirtsimplemedia.policy.LockTaskController
import com.kurlander.dirtsimplemedia.policy.OperatingMode
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import com.kurlander.dirtsimplemedia.policy.SpeakMode
import java.util.concurrent.Executors

/**
 * Native RecyclerView media browser shared by Movies, Pictures, and YouTube.
 * Always keeps a large, consistently placed in-app Home button at the top-left.
 */
class MediaLibraryActivity : Activity() {
    private lateinit var activeTile: LibraryTile
    private var explicitCaptionOverride: PictureCaptionMode? = null
    private lateinit var repository: MediaRepository
    private lateinit var thumbnailCache: ThumbnailCache
    private lateinit var lockTaskController: LockTaskController
    private lateinit var comfortPrefs: DeviceComfortPrefs

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val debouncer = TapDebouncer()

    private var currentSubfolder: String = ""
    private var latestSnapshot: LibrarySnapshot? = null
    private var currentNodes: List<BrowserNode> = emptyList()
    private var effectiveCaptionMode: PictureCaptionMode = PictureCaptionMode.DEFAULT
    private var speaker: OfflineSpeaker? = null

    private lateinit var backButton: Button
    private lateinit var titleView: TextView
    private lateinit var recyclerView: RecyclerView
    private lateinit var statusContainer: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusActionButton: Button
    private lateinit var adapter: LibraryAdapter

    private val mediaObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            scheduleRefresh()
        }
    }

    private val mountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            thumbnailCache.clearFailureCache()
            if (intent?.action == Intent.ACTION_MEDIA_MOUNTED) {
                ioExecutor.execute {
                    val res = ConfigFolderStore(this@MediaLibraryActivity, comfortPrefs).syncIfChanged(force = false)
                    if (res is ConfigSyncResult.Applied) {
                        mainHandler.post {
                            if (!isFinishing && !isDestroyed) {
                                comfortPrefs.applyOrientation(this@MediaLibraryActivity)
                                refreshTilePreferences()
                                adapter.notifyDataSetChanged()
                            }
                        }
                    }
                }
            }
            scheduleRefresh()
        }
    }

    private val pendingRefresh = Runnable { loadLibraryAsync() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        comfortPrefs = DeviceComfortPrefs(this)
        val rawCol = intent.getStringExtra(EXTRA_COLLECTION)
        val fallbackCol = Collection.entries.firstOrNull { it.name == rawCol } ?: Collection.MOVIES
        val folderName = intent.getStringExtra(EXTRA_FOLDER)?.takeIf { it.isNotBlank() } ?: fallbackCol.folder
        val label = intent.getStringExtra(EXTRA_LABEL)?.takeIf { it.isNotBlank() } ?: getString(fallbackCol.label)
        val mode = intent.getStringExtra(EXTRA_MODE)
            ?.let { name -> FolderMode.entries.firstOrNull { it.name == name } }
            ?: LibraryTileResolver.defaultModeForFolder(folderName)
        val sort = intent.getStringExtra(EXTRA_SORT)
            ?.let { name -> FolderSortOrder.entries.firstOrNull { it.name == name } }
            ?: FolderSortOrder.DEFAULT
        val speakMode = intent.getStringExtra(EXTRA_SPEAK_MODE)
            ?.let { name -> SpeakMode.entries.firstOrNull { it.name == name } }
            ?: SpeakMode.DEFAULT
        explicitCaptionOverride = intent.getStringExtra(EXTRA_CAPTION_MODE)
            ?.let { name -> PictureCaptionMode.entries.firstOrNull { it.name == name } }
        effectiveCaptionMode = resolveCaptionMode(mode, explicitCaptionOverride)
        activeTile = LibraryTile(
            folder = folderName,
            label = label,
            mode = mode,
            sort = sort,
            captionMode = effectiveCaptionMode,
            colorInt = LibraryTileResolver.defaultColorForFolder(folderName, 0),
            iconKind = LibraryTileResolver.iconKindFor(folderName, mode),
            speakMode = speakMode
        )
        currentSubfolder = savedInstanceState?.getString(STATE_SUBFOLDER).orEmpty()

        repository = MediaRepository(this)
        thumbnailCache = ThumbnailCache.get(this)
        lockTaskController = LockTaskController(this)
        comfortPrefs.applyOrientation(this)
        ensureSpeakerState()

        buildLayout()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                handleBackNavigation()
            }
        }
    }

    private fun resolveCaptionMode(mode: FolderMode, explicit: PictureCaptionMode?): PictureCaptionMode =
        explicit ?: when (mode) {
            FolderMode.GALLERY -> comfortPrefs.pictureCaptionMode()
            FolderMode.VIDEO, FolderMode.CHOICE -> PictureCaptionMode.TITLE
        }

    private fun refreshTilePreferences() {
        val cfg = comfortPrefs.folderConfigs()
            .firstOrNull { it.folder.equals(activeTile.folder, ignoreCase = true) }
        if (cfg != null) {
            explicitCaptionOverride = cfg.captions
            val nextMode = cfg.mode ?: activeTile.mode
            effectiveCaptionMode = resolveCaptionMode(nextMode, cfg.captions)
            activeTile = activeTile.copy(
                label = cfg.label?.takeIf { it.isNotBlank() } ?: activeTile.label,
                mode = nextMode,
                sort = cfg.sort,
                captionMode = effectiveCaptionMode,
                speakMode = cfg.speak
            )
        } else {
            effectiveCaptionMode = resolveCaptionMode(activeTile.mode, explicitCaptionOverride)
            activeTile = activeTile.copy(captionMode = effectiveCaptionMode)
        }
        ensureSpeakerState()
    }

    private fun ensureSpeakerState() {
        if (activeTile.speakMode == SpeakMode.ALL) {
            if (speaker == null) speaker = OfflineSpeaker(this)
        } else {
            speaker?.shutdown()
            speaker = null
        }
    }

    override fun onStart() {
        super.onStart()
        val observedUris = when (activeTile.mode) {
            FolderMode.VIDEO -> listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            FolderMode.GALLERY -> listOf(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            )
            FolderMode.CHOICE -> listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        }
        for (uri in observedUris) {
            contentResolver.registerContentObserver(uri, true, mediaObserver)
        }

        val mountFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mountReceiver, mountFilter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(mountReceiver, mountFilter)
        }
    }

    override fun onResume() {
        super.onResume()
        comfortPrefs.applyOrientation(this)
        refreshTilePreferences()
        lockTaskController.reconcileOnResume(this)
        ImmersiveBarsHelper.applyIfNeeded(
            this,
            isBasicUnmanagedMode = !lockTaskController.isDeviceOwner(),
            basicImmersiveEnabled = comfortPrefs.basicImmersiveEnabled()
        )
        loadLibraryAsync()
    }

    override fun onPause() {
        speaker?.stop()
        super.onPause()
    }

    override fun onStop() {
        mainHandler.removeCallbacks(pendingRefresh)
        try {
            contentResolver.unregisterContentObserver(mediaObserver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(mountReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    override fun onDestroy() {
        speaker?.shutdown()
        speaker = null
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_SUBFOLDER, currentSubfolder)
        super.onSaveInstanceState(outState)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MEDIA_PERMISSION) {
            loadLibraryAsync()
        }
    }

    @Deprecated("Legacy callback retained for API 29 compatibility")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        handleBackNavigation()
    }

    private fun handleBackNavigation() {
        val parent = MediaCatalog.parentSubfolder(currentSubfolder)
        if (parent != null) {
            currentSubfolder = parent
            latestSnapshot?.let { applySnapshot(it) }
        } else {
            returnToHome()
        }
    }

    private fun returnToHome() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun scheduleRefresh() {
        mainHandler.removeCallbacks(pendingRefresh)
        mainHandler.postDelayed(pendingRefresh, 400L)
    }

    private fun loadLibraryAsync() {
        val tileSnapshot = activeTile
        ioExecutor.execute {
            val snapshot = repository.loadTile(tileSnapshot)
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    applySnapshot(snapshot)
                }
            }
        }
    }

    private fun applySnapshot(snapshot: LibrarySnapshot) {
        latestSnapshot = snapshot
        updateHeader()

        if (snapshot.status != LibraryStatus.READY) {
            currentNodes = emptyList()
            adapter.submit(emptyList())
            recyclerView.visibility = View.GONE
            statusContainer.visibility = View.VISIBLE
            bindEmptyOrErrorState(snapshot.status)
            return
        }

        var nodes = MediaCatalog.listAtFolder(snapshot.items, currentSubfolder, activeTile.sort)
        if (nodes.isEmpty() && currentSubfolder.isNotEmpty()) {
            // Subfolder disappeared (e.g. card replaced); return cleanly to collection root.
            currentSubfolder = ""
            updateHeader()
            nodes = MediaCatalog.listAtFolder(snapshot.items, "", activeTile.sort)
        }

        currentNodes = nodes
        adapter.submit(nodes)
        statusContainer.visibility = View.GONE
        recyclerView.visibility = View.VISIBLE
    }

    private fun bindEmptyOrErrorState(status: LibraryStatus) {
        when (status) {
            LibraryStatus.NO_REMOVABLE_CARD -> {
                statusText.setText(R.string.no_sd_card_found)
                statusActionButton.setText(R.string.refresh_library)
                statusActionButton.visibility = View.VISIBLE
                statusActionButton.setOnClickListener { loadLibraryAsync() }
            }
            LibraryStatus.PERMISSION_REQUIRED -> {
                statusText.setText(R.string.media_permission_needed)
                statusActionButton.setText(R.string.allow_media_access)
                statusActionButton.visibility = View.VISIBLE
                statusActionButton.setOnClickListener {
                    if (StoragePermissions.tryAutoGrantAsDeviceOwner(this)) {
                        loadLibraryAsync()
                    } else {
                        requestPermissions(
                            StoragePermissions.requiredPermissionsFor(activeTile.mode),
                            REQ_MEDIA_PERMISSION
                        )
                    }
                }
            }
            LibraryStatus.EMPTY -> {
                val baseMsg = when (activeTile.matchingBuiltinCollection()) {
                    Collection.MOVIES -> getString(R.string.empty_movies)
                    Collection.PICTURES -> getString(R.string.empty_pictures)
                    Collection.YOUTUBE -> getString(R.string.empty_youtube)
                    null -> getString(R.string.empty_folder_generic, activeTile.folder)
                }
                val suffix = if (StoragePermissions.isPartialAccessOnly(this, activeTile.mode)) {
                    "\n\n" + getString(R.string.partial_media_access_hint)
                } else ""
                statusText.text = baseMsg + suffix
                statusActionButton.setText(R.string.refresh_library)
                statusActionButton.visibility = View.VISIBLE
                statusActionButton.setOnClickListener { loadLibraryAsync() }
            }
            LibraryStatus.READY -> Unit
        }
    }

    private fun updateHeader() {
        val baseTitle = activeTile.label
        titleView.text = if (currentSubfolder.isEmpty()) {
            baseTitle
        } else {
            "$baseTitle / ${currentSubfolder.replace("/", " / ")}"
        }
        backButton.visibility = if (currentSubfolder.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun onNodeClicked(node: BrowserNode) {
        if (!debouncer.shouldAccept(SystemClock.elapsedRealtime())) return
        when (node) {
            is BrowserNode.FolderNode -> {
                if (activeTile.speakMode == SpeakMode.ALL) {
                    comfortPrefs.clampMediaVolume(this)
                    speaker?.speak(node.name)
                }
                currentSubfolder = node.subfolderPath
                latestSnapshot?.let { applySnapshot(it) }
            }
            is BrowserNode.FileNode -> openMediaEntry(node.entry)
        }
    }

    private fun openMediaEntry(entry: MediaEntry) {
        if (activeTile.mode == FolderMode.CHOICE) {
            startActivity(
                Intent(this, PhotoViewerActivity::class.java).apply {
                    putStringArrayListExtra(PhotoViewerActivity.EXTRA_URIS, arrayListOf(entry.contentUriString))
                    putStringArrayListExtra(PhotoViewerActivity.EXTRA_TITLES, arrayListOf(entry.title))
                    putStringArrayListExtra(PhotoViewerActivity.EXTRA_KINDS, arrayListOf(entry.kind.name))
                    putStringArrayListExtra(
                        PhotoViewerActivity.EXTRA_DATES,
                        arrayListOf(MediaCatalog.formatMediaDate(entry.dateTakenMs, entry.dateModifiedSec))
                    )
                    putExtra(PhotoViewerActivity.EXTRA_INDEX, 0)
                    putExtra(PhotoViewerActivity.EXTRA_CHOICE_MODE, true)
                    putExtra(PhotoViewerActivity.EXTRA_CAPTION_MODE, effectiveCaptionMode.name)
                    putExtra(PhotoViewerActivity.EXTRA_SPEAK_MODE, activeTile.speakMode.name)
                }
            )
            return
        }

        if (activeTile.mode == FolderMode.GALLERY) {
            val folderItems = currentNodes
                .filterIsInstance<BrowserNode.FileNode>()
                .map { it.entry }
            val index = folderItems.indexOfFirst { it.stableId == entry.stableId }.coerceAtLeast(0)
            startActivity(
                Intent(this, PhotoViewerActivity::class.java).apply {
                    putStringArrayListExtra(
                        PhotoViewerActivity.EXTRA_URIS,
                        ArrayList(folderItems.map { it.contentUriString })
                    )
                    putStringArrayListExtra(
                        PhotoViewerActivity.EXTRA_TITLES,
                        ArrayList(folderItems.map { it.title })
                    )
                    putStringArrayListExtra(
                        PhotoViewerActivity.EXTRA_KINDS,
                        ArrayList(folderItems.map { it.kind.name })
                    )
                    putStringArrayListExtra(
                        PhotoViewerActivity.EXTRA_DATES,
                        ArrayList(folderItems.map {
                            MediaCatalog.formatMediaDate(it.dateTakenMs, it.dateModifiedSec)
                        })
                    )
                    putExtra(PhotoViewerActivity.EXTRA_INDEX, index)
                    putExtra(PhotoViewerActivity.EXTRA_CAPTION_MODE, effectiveCaptionMode.name)
                    putExtra(PhotoViewerActivity.EXTRA_SPEAK_MODE, activeTile.speakMode.name)
                }
            )
            return
        }

        startActivity(
            Intent(this, VideoPlayerActivity::class.java).apply {
                putExtra(VideoPlayerActivity.EXTRA_URI, entry.contentUriString)
                putExtra(VideoPlayerActivity.EXTRA_TITLE, entry.title)
                putExtra(VideoPlayerActivity.EXTRA_STABLE_ID, entry.stableId)
            }
        )
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 28, 44))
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

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }

        val homeButton = navButton(getString(R.string.home), R.drawable.ic_home, 0xFF175EA8.toInt()) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) {
                returnToHome()
            }
        }.apply { id = R.id.btn_home }

        backButton = navButton(getString(R.string.back_folder), R.drawable.ic_back, 0xFF34495E.toInt()) {
            if (debouncer.shouldAccept(SystemClock.elapsedRealtime())) {
                handleBackNavigation()
            }
        }.apply {
            id = R.id.btn_back
            visibility = View.GONE
        }

        titleView = TextView(this).apply {
            id = R.id.library_title
            text = activeTile.label
            textSize = 26f
            setTextColor(Color.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), 0, dp(8), 0)
            isAccessibilityHeading = true
        }

        val batteryBadge = BatteryBadgeView(this).apply {
            id = R.id.home_battery_badge
        }

        topBar.addView(homeButton, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(10), 0) })
        topBar.addView(backButton, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(10), 0) })
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(batteryBadge, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) })
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        val widthDp = resources.configuration.screenWidthDp
        val spanCount = (widthDp / 260).coerceIn(2, 4)

        adapter = LibraryAdapter()
        recyclerView = RecyclerView(this).apply {
            id = R.id.media_grid
            layoutManager = GridLayoutManager(this@MediaLibraryActivity, spanCount)
            this.adapter = this@MediaLibraryActivity.adapter
            setHasFixedSize(false)
        }
        root.addView(recyclerView, LinearLayout.LayoutParams(-1, 0, 1f))

        statusContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        statusText = TextView(this).apply {
            id = R.id.library_status_text
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(20))
        }
        statusActionButton = Button(this).apply {
            id = R.id.library_status_action
            textSize = 22f
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(activeTile.colorInt)
            minHeight = dp(72)
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        statusContainer.addView(statusText, LinearLayout.LayoutParams(-1, -2))
        statusContainer.addView(statusActionButton, LinearLayout.LayoutParams(-2, -2))
        root.addView(statusContainer, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        root.requestApplyInsets()
    }

    private fun navButton(label: String, iconRes: Int, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 20f
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        minHeight = dp(64)
        setPadding(dp(16), dp(10), dp(18), dp(10))
        compoundDrawablePadding = dp(8)
        setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private inner class LibraryAdapter : RecyclerView.Adapter<LibraryAdapter.CardHolder>() {
        private var nodes: List<BrowserNode> = emptyList()

        fun submit(newNodes: List<BrowserNode>) {
            nodes = newNodes
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = nodes.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardHolder {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.rgb(26, 44, 68))
                    cornerRadius = dp(12).toFloat()
                }
                setPadding(dp(10), dp(10), dp(10), dp(12))
                isClickable = true
                isFocusable = true
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
            }

            val thumbFrame = FrameLayout(parent.context)
            val thumbView = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.rgb(18, 31, 48))
            }
            val badgeView = TextView(parent.context).apply {
                textSize = 14f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.argb(180, 12, 20, 32))
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            thumbFrame.addView(thumbView, FrameLayout.LayoutParams(-1, dp(150)))
            thumbFrame.addView(
                badgeView,
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                    setMargins(dp(6), dp(6), dp(6), dp(6))
                }
            )

            val labelView = TextView(parent.context).apply {
                textSize = 20f
                setTextColor(Color.WHITE)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), dp(10), dp(4), 0)
            }

            card.addView(thumbFrame, LinearLayout.LayoutParams(-1, dp(150)))
            card.addView(labelView, LinearLayout.LayoutParams(-1, -2))
            return CardHolder(card, thumbView, badgeView, labelView)
        }

        override fun onBindViewHolder(holder: CardHolder, position: Int) {
            val node = nodes[position]
            when (node) {
                is BrowserNode.FolderNode -> {
                    holder.labelView.text = node.name
                    holder.labelView.visibility = View.VISIBLE
                    holder.itemView.contentDescription = node.name
                    holder.badgeView.text = getString(R.string.folder_count_badge, node.itemCount)
                    holder.badgeView.visibility = View.VISIBLE
                    if (activeTile.mode == FolderMode.CHOICE && node.coverEntries.size > 1) {
                        holder.thumbView.setBackgroundColor(Color.rgb(214, 224, 236))
                        holder.thumbView.setPadding(0, 0, 0, 0)
                        holder.thumbView.scaleType = ImageView.ScaleType.FIT_CENTER
                        thumbnailCache.bindCompositeThumbnail(
                            imageView = holder.thumbView,
                            entries = node.coverEntries,
                            placeholderRes = R.drawable.ic_choices,
                            lightBackdrop = true
                        )
                    } else if (activeTile.mode == FolderMode.CHOICE) {
                        holder.thumbView.setBackgroundColor(Color.rgb(248, 250, 253))
                        holder.thumbView.setPadding(dp(6), dp(6), dp(6), dp(6))
                        holder.thumbView.scaleType = ImageView.ScaleType.FIT_CENTER
                        thumbnailCache.bindThumbnail(holder.thumbView, node.coverEntry, R.drawable.ic_choices)
                    } else {
                        holder.thumbView.setBackgroundColor(Color.rgb(18, 31, 48))
                        holder.thumbView.setPadding(0, 0, 0, 0)
                        holder.thumbView.scaleType = if (node.coverEntry != null) {
                            ImageView.ScaleType.CENTER_CROP
                        } else {
                            ImageView.ScaleType.CENTER_INSIDE
                        }
                        thumbnailCache.bindThumbnail(holder.thumbView, node.coverEntry, R.drawable.ic_folder)
                    }
                }
                is BrowserNode.FileNode -> {
                    holder.itemView.contentDescription = node.entry.title
                    when (effectiveCaptionMode) {
                        PictureCaptionMode.NONE -> {
                            holder.labelView.text = ""
                            holder.labelView.visibility = View.GONE
                        }
                        PictureCaptionMode.TITLE -> {
                            holder.labelView.text = node.entry.title
                            holder.labelView.visibility = View.VISIBLE
                        }
                        PictureCaptionMode.DATE -> {
                            val formattedDate = MediaCatalog.formatMediaDate(
                                node.entry.dateTakenMs,
                                node.entry.dateModifiedSec
                            )
                            holder.labelView.text = formattedDate
                            holder.labelView.visibility = if (formattedDate.isNotEmpty()) View.VISIBLE else View.GONE
                        }
                    }
                    val dur = MediaCatalog.formatDuration(node.entry.durationMs)
                    val entryPlaceholder = when (node.entry.kind) {
                        MediaKind.IMAGE -> if (activeTile.mode == FolderMode.CHOICE) R.drawable.ic_choices else R.drawable.ic_pictures
                        MediaKind.VIDEO -> if (activeTile.folder.equals("YouTube", ignoreCase = true)) R.drawable.ic_youtube else R.drawable.ic_movies
                        MediaKind.AUDIO -> R.drawable.ic_audio
                    }
                    when {
                        activeTile.mode == FolderMode.GALLERY && node.entry.kind == MediaKind.VIDEO -> {
                            holder.badgeView.text = if (dur.isNotEmpty()) {
                                getString(R.string.video_badge_with_duration, dur)
                            } else {
                                getString(R.string.video_badge_plain)
                            }
                            holder.badgeView.visibility = View.VISIBLE
                        }
                        activeTile.mode == FolderMode.GALLERY && node.entry.kind == MediaKind.AUDIO -> {
                            holder.badgeView.text = if (dur.isNotEmpty()) {
                                getString(R.string.audio_badge_with_duration, dur)
                            } else {
                                getString(R.string.audio_badge_plain)
                            }
                            holder.badgeView.visibility = View.VISIBLE
                        }
                        dur.isNotEmpty() -> {
                            holder.badgeView.text = dur
                            holder.badgeView.visibility = View.VISIBLE
                        }
                        else -> {
                            holder.badgeView.visibility = View.GONE
                        }
                    }
                    if (activeTile.mode == FolderMode.CHOICE) {
                        holder.thumbView.setBackgroundColor(Color.rgb(248, 250, 253))
                        holder.thumbView.setPadding(dp(6), dp(6), dp(6), dp(6))
                        holder.thumbView.scaleType = ImageView.ScaleType.FIT_CENTER
                    } else {
                        holder.thumbView.setBackgroundColor(Color.rgb(18, 31, 48))
                        holder.thumbView.setPadding(0, 0, 0, 0)
                        holder.thumbView.scaleType = if (node.entry.kind == MediaKind.AUDIO) {
                            ImageView.ScaleType.CENTER_INSIDE
                        } else {
                            ImageView.ScaleType.CENTER_CROP
                        }
                    }
                    thumbnailCache.bindThumbnail(holder.thumbView, node.entry, entryPlaceholder)
                }
            }
            holder.itemView.setOnClickListener { onNodeClicked(node) }
        }

        inner class CardHolder(
            root: View,
            val thumbView: ImageView,
            val badgeView: TextView,
            val labelView: TextView
        ) : RecyclerView.ViewHolder(root)
    }

    companion object {
        const val EXTRA_COLLECTION = "collection"
        const val EXTRA_FOLDER = "folder_name"
        const val EXTRA_LABEL = "folder_label"
        const val EXTRA_MODE = "folder_mode"
        const val EXTRA_SORT = "folder_sort"
        const val EXTRA_CAPTION_MODE = "folder_caption_mode"
        const val EXTRA_SPEAK_MODE = "folder_speak_mode"
        private const val STATE_SUBFOLDER = "subfolder"
        private const val REQ_MEDIA_PERMISSION = 4001
    }
}
