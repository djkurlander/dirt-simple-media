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
import com.kurlander.dirtsimplemedia.media.StoragePermissions
import com.kurlander.dirtsimplemedia.media.TapDebouncer
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import com.kurlander.dirtsimplemedia.policy.ImmersiveBarsHelper
import com.kurlander.dirtsimplemedia.policy.LockTaskController
import com.kurlander.dirtsimplemedia.policy.OperatingMode
import com.kurlander.dirtsimplemedia.security.MultiTapGate
import java.util.concurrent.Executors

/**
 * Native Views three-choice Home launcher (Movies, Pictures, YouTube).
 * Caregiver settings require a deliberate 5-tap corner entry plus PIN authentication.
 */
class MainActivity : Activity() {
    private lateinit var lockTaskController: LockTaskController
    private lateinit var comfortPrefs: DeviceComfortPrefs
    private lateinit var configFolderStore: ConfigFolderStore
    private val adminTapGate = MultiTapGate(requiredTaps = 5, windowMs = 3_000L)
    private val tileDebouncer = TapDebouncer()
    private val configSyncExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingConfigSync = Runnable { syncConfigFolderAsync() }

    private val mountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            mainHandler.removeCallbacks(pendingConfigSync)
            mainHandler.postDelayed(pendingConfigSync, 600L)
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
        comfortPrefs.applyOrientation(this)
        render()
        syncConfigFolderAsync()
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
        val filter = IntentFilter(Intent.ACTION_MEDIA_MOUNTED).apply {
            addDataScheme("file")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mountReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(mountReceiver, filter)
        }
    }

    override fun onStop() {
        mainHandler.removeCallbacks(pendingConfigSync)
        try {
            unregisterReceiver(mountReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(pendingConfigSync)
        configSyncExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun syncConfigFolderAsync() {
        configSyncExecutor.execute {
            val result = configFolderStore.syncIfChanged(force = false)
            if (result is ConfigSyncResult.Applied) {
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        comfortPrefs.applyOrientation(this)
                        val st = lockTaskController.status()
                        ImmersiveBarsHelper.applyIfNeeded(
                            this,
                            isBasicUnmanagedMode = !st.isDeviceOwner,
                            basicImmersiveEnabled = comfortPrefs.basicImmersiveEnabled()
                        )
                    }
                }
            }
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
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        render()
    }

    @Deprecated("Legacy callback retained for API 29 compatibility")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        // Stay on Home launcher.
    }

    private fun openCollection(collection: Collection) {
        if (!tileDebouncer.shouldAccept(SystemClock.elapsedRealtime())) return
        startActivity(
            Intent(this, MediaLibraryActivity::class.java).apply {
                putExtra(MediaLibraryActivity.EXTRA_COLLECTION, collection.name)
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

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(16, 28, 44))
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = if (android.os.Build.VERSION.SDK_INT >= 30) {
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

        if (policyStatus.operatingMode == OperatingMode.CAREGIVER_MAINTENANCE) {
            val banner = Button(this).apply {
                text = getString(R.string.maintenance_home_banner, policyStatus.maintenanceRemainingMinutes)
                textSize = 16f
                isAllCaps = false
                setTextColor(Color.WHITE)
                backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF9A6618.toInt())
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { openCaregiverAdmin() }
            }
            column.addView(banner, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(108), 0, dp(56), dp(8))
            })
        }

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        Collection.entries.forEach { collection ->
            val button = largeTileButton(
                label = getString(collection.label),
                color = collection.color,
                iconRes = collection.iconRes,
                landscape = landscape
            ) {
                openCollection(collection)
            }
            content.addView(
                button,
                LinearLayout.LayoutParams(
                    if (landscape) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    if (landscape) 1f else 0f
                ).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
            )
        }

        scroll.addView(content)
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

    private fun largeTileButton(
        label: String,
        color: Int,
        iconRes: Int,
        landscape: Boolean,
        action: () -> Unit
    ) = Button(this).apply {
        text = label
        textSize = 30f
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(color)
        minHeight = dp(if (landscape) 180 else 128)
        setPadding(dp(16), dp(24), dp(16), dp(24))
        compoundDrawablePadding = dp(12)
        if (landscape) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, iconRes, 0, 0)
        } else {
            setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        }
        setOnClickListener { action() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
