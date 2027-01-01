package com.kurlander.dirtsimplemedia

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.kurlander.dirtsimplemedia.benchmark.BatteryBadgeView
import com.kurlander.dirtsimplemedia.benchmark.BatteryBenchmarkStore
import com.kurlander.dirtsimplemedia.config.ConfigFolderStore
import com.kurlander.dirtsimplemedia.config.ConfigSyncResult
import com.kurlander.dirtsimplemedia.media.LibraryTile
import com.kurlander.dirtsimplemedia.media.LibraryTileResolver
import com.kurlander.dirtsimplemedia.media.MediaRepository
import com.kurlander.dirtsimplemedia.media.StoragePermissions
import com.kurlander.dirtsimplemedia.media.TapDebouncer
import com.kurlander.dirtsimplemedia.media.TileIconKind
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import com.kurlander.dirtsimplemedia.policy.FolderMode
import com.kurlander.dirtsimplemedia.policy.ImmersiveBarsHelper
import com.kurlander.dirtsimplemedia.policy.LockTaskController
import com.kurlander.dirtsimplemedia.policy.OperatingMode
import com.kurlander.dirtsimplemedia.security.MultiTapGate
import java.util.concurrent.Executors

/**
 * Native Views Home launcher supporting both classic Movies / Pictures / YouTube tiles
 * and M4 auto-detected SD folders + config.json per-folder rules (including Choice Board mode).
 * Caregiver settings require a deliberate 5-tap corner entry plus PIN authentication.
 */
class MainActivity : Activity() {
    private lateinit var lockTaskController: LockTaskController
    private lateinit var comfortPrefs: DeviceComfortPrefs
    private lateinit var configFolderStore: ConfigFolderStore
    private lateinit var mediaRepository: MediaRepository
    private val adminTapGate = MultiTapGate(requiredTaps = 5, windowMs = 3_000L)
    private val tileDebouncer = TapDebouncer()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingRefresh = Runnable { syncAndDiscoverTilesAsync() }

    private var discoveredFolders: Map<String, FolderMode> = emptyMap()
    private var currentTiles: List<LibraryTile> = emptyList()

    private val mountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            mainHandler.removeCallbacks(pendingRefresh)
            mainHandler.postDelayed(pendingRefresh, 600L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BatteryBenchmarkStore(this).reconcileUnfinishedOnStartup()
        lockTaskController = LockTaskController(this)
        if (!Collection.entries.all { StoragePermissions.hasFullAccessFor(this, it) }) {
            StoragePermissions.tryAutoGrantAsDeviceOwner(this)
        }
        comfortPrefs = DeviceComfortPrefs(this)
        configFolderStore = ConfigFolderStore(this, comfortPrefs)
        mediaRepository = MediaRepository(this)
        comfortPrefs.applyOrientation(this)
        currentTiles = resolveCurrentTiles()
        render()
        syncAndDiscoverTilesAsync()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                // Stay on Home launcher; never exit to another launcher on accidental Back.
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mountReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(mountReceiver, filter)
        }
    }

    override fun onResume() {
        super.onResume()
        comfortPrefs.applyOrientation(this)
        lockTaskController.reconcileOnResume(this)
        val st = lockTaskController.status()
        ImmersiveBarsHelper.applyIfNeeded(
            this,
            isBasicUnmanagedMode = !st.isDeviceOwner,
            basicImmersiveEnabled = comfortPrefs.basicImmersiveEnabled()
        )
        currentTiles = resolveCurrentTiles()
        render()
        syncAndDiscoverTilesAsync()
    }

    override fun onStop() {
        mainHandler.removeCallbacks(pendingRefresh)
        try {
            unregisterReceiver(mountReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(pendingRefresh)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        currentTiles = resolveCurrentTiles()
        render()
    }

    @Deprecated("Legacy callback retained for API 29 compatibility")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        // Stay on Home launcher.
    }

    private fun resolveCurrentTiles(): List<LibraryTile> = LibraryTileResolver.resolveTiles(
        configuredFolders = comfortPrefs.folderConfigs(),
        discoveredFolders = discoveredFolders,
        globalPictureCaptionMode = comfortPrefs.pictureCaptionMode()
    )

    private fun syncAndDiscoverTilesAsync() {
        ioExecutor.execute {
            val syncResult = configFolderStore.syncIfChanged(force = false)
            val discovered = mediaRepository.discoverRemovableTopFolders()
            val nextTiles = LibraryTileResolver.resolveTiles(
                configuredFolders = comfortPrefs.folderConfigs(),
                discoveredFolders = discovered,
                globalPictureCaptionMode = comfortPrefs.pictureCaptionMode()
            )
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                val tilesChanged = nextTiles != currentTiles || discovered != discoveredFolders
                discoveredFolders = discovered
                currentTiles = nextTiles
                if (syncResult is ConfigSyncResult.Applied) {
                    comfortPrefs.applyOrientation(this)
                    val st = lockTaskController.status()
                    ImmersiveBarsHelper.applyIfNeeded(
                        this,
                        isBasicUnmanagedMode = !st.isDeviceOwner,
                        basicImmersiveEnabled = comfortPrefs.basicImmersiveEnabled()
                    )
                }
                if (tilesChanged || syncResult is ConfigSyncResult.Applied) {
                    render()
                }
            }
        }
    }

    private fun openTile(tile: LibraryTile) {
        if (!tileDebouncer.shouldAccept(SystemClock.elapsedRealtime())) return
        val hasExplicitCaption = comfortPrefs.folderConfigs()
            .firstOrNull { it.folder.equals(tile.folder, ignoreCase = true) }
            ?.captions != null
        startActivity(
            Intent(this, MediaLibraryActivity::class.java).apply {
                tile.matchingBuiltinCollection()?.let { col ->
                    putExtra(MediaLibraryActivity.EXTRA_COLLECTION, col.name)
                }
                putExtra(MediaLibraryActivity.EXTRA_FOLDER, tile.folder)
                putExtra(MediaLibraryActivity.EXTRA_LABEL, tile.label)
                putExtra(MediaLibraryActivity.EXTRA_MODE, tile.mode.name)
                putExtra(MediaLibraryActivity.EXTRA_SORT, tile.sort.name)
                putExtra(MediaLibraryActivity.EXTRA_SPEAK_MODE, tile.speakMode.name)
                if (hasExplicitCaption) {
                    putExtra(MediaLibraryActivity.EXTRA_CAPTION_MODE, tile.captionMode.name)
                }
            }
        )
    }

    private fun openCaregiverAdmin() {
        adminTapGate.reset()
        startActivity(Intent(this, CaregiverAdminActivity::class.java))
    }

    private fun render() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val policyStatus = lockTaskController.status()
        val tiles = currentTiles.ifEmpty { resolveCurrentTiles() }

        val root = FrameLayout(this).apply {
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

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        if (policyStatus.operatingMode == OperatingMode.CAREGIVER_MAINTENANCE ||
            policyStatus.operatingMode == OperatingMode.MANAGED_UNLOCKED
        ) {
            val bannerText = if (policyStatus.operatingMode == OperatingMode.CAREGIVER_MAINTENANCE) {
                getString(R.string.maintenance_home_banner, policyStatus.maintenanceRemainingMinutes)
            } else {
                getString(R.string.unlocked_home_banner)
            }
            val banner = Button(this).apply {
                id = R.id.home_unlocked_banner
                text = bannerText
                textSize = 15f
                isAllCaps = false
                setTextColor(Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF9A6618.toInt())
                    cornerRadius = dp(12).toFloat()
                }
                setPadding(dp(16), dp(10), dp(16), dp(10))
                setOnClickListener { openCaregiverAdmin() }
            }
            column.addView(banner, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(108), 0, dp(56), dp(8))
            })
        } else {
            // Reserve breathing room below the top-left battery badge and top-right caregiver corner.
            column.addView(View(this), LinearLayout.LayoutParams(-1, dp(42)))
        }

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val gridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val columns = when {
            tiles.size <= 3 -> if (landscape) tiles.size.coerceAtLeast(1) else 1
            tiles.size == 4 -> 2
            else -> if (landscape) 3 else 2
        }
        val rows = tiles.chunked(columns)
        val fillRowsEvenly = rows.size <= 3

        for (rowTiles in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (tile in rowTiles) {
                val button = largeTileButton(
                    label = tile.label,
                    color = tile.colorInt,
                    iconRes = iconResFor(tile.iconKind),
                    compactHeight = rows.size >= 2,
                    landscape = landscape
                ) {
                    openTile(tile)
                }
                rowLayout.addView(
                    button,
                    LinearLayout.LayoutParams(
                        0,
                        if (fillRowsEvenly) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
                )
            }
            // Keep incomplete final row aligned cleanly if there are > 4 tiles.
            val missing = columns - rowTiles.size
            repeat(missing) {
                rowLayout.addView(
                    View(this),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(8), dp(8), dp(8), dp(8))
                    }
                )
            }
            gridContainer.addView(
                rowLayout,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    if (fillRowsEvenly) 0 else LinearLayout.LayoutParams.WRAP_CONTENT,
                    if (fillRowsEvenly) 1f else 0f
                )
            )
        }

        scroll.addView(gridContainer, FrameLayout.LayoutParams(-1, -1))
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        // Non-interactive live battery pill in top-left (visible even when status bar is locked).
        val batteryBadge = BatteryBadgeView(this).apply {
            id = R.id.home_battery_badge
        }
        root.addView(
            batteryBadge,
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START)
        )

        // Discreet caregiver entry corner: requires 5 taps within 3 seconds, then PIN auth.
        val adminCorner = View(this).apply {
            id = R.id.caregiver_entry_corner
            contentDescription = getString(R.string.caregiver_entry_desc)
            setBackgroundColor(Color.argb(38, 255, 255, 255))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (adminTapGate.recordTap(SystemClock.elapsedRealtime())) {
                    openCaregiverAdmin()
                }
            }
        }
        root.addView(
            adminCorner,
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END)
        )

        setContentView(root)
        root.requestApplyInsets()
    }

    private fun iconResFor(kind: TileIconKind): Int = when (kind) {
        TileIconKind.MOVIES -> R.drawable.ic_movies
        TileIconKind.PICTURES -> R.drawable.ic_pictures
        TileIconKind.YOUTUBE -> R.drawable.ic_youtube
        TileIconKind.CHOICE -> R.drawable.ic_choices
    }

    private fun largeTileButton(
        label: String,
        color: Int,
        iconRes: Int,
        compactHeight: Boolean,
        landscape: Boolean,
        action: () -> Unit
    ) = Button(this).apply {
        text = label
        textSize = if (compactHeight) 28f else 30f
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(color)
        minHeight = dp(
            when {
                compactHeight && landscape -> 132
                compactHeight -> 124
                landscape -> 180
                else -> 128
            }
        )
        setPadding(dp(16), dp(18), dp(16), dp(18))
        compoundDrawablePadding = dp(10)
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, iconRes, 0, 0)
        setOnClickListener { action() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
