package org.example.simplemedialauncher

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.example.simplemedialauncher.policy.LockTaskController
import org.example.simplemedialauncher.policy.OperatingMode
import org.example.simplemedialauncher.security.MultiTapGate

/**
 * Native Views three-choice Home launcher.
 * Caregiver settings require a deliberate 5-tap corner entry plus PIN authentication.
 */
class MainActivity : Activity() {
    private var selected: Collection? = null
    private lateinit var lockTaskController: LockTaskController
    private val adminTapGate = MultiTapGate(requiredTaps = 5, windowMs = 3_000L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockTaskController = LockTaskController(this)
        selected = savedInstanceState?.getString("collection")?.let { value ->
            Collection.entries.firstOrNull { it.name == value }
        }
        render()
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                selected = null
                render()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lockTaskController.reconcileOnResume(this)
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        selected = null
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("collection", selected?.name)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Legacy callback retained for API 29 compatibility")
    @android.annotation.SuppressLint("GestureBackNavigation") // API 33+ uses the native dispatcher registered above.
    override fun onBackPressed() {
        selected = null
        render()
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
                setMargins(0, 0, dp(56), dp(8))
            })
        }

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = if (selected == null && landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val current = selected
        if (current == null) {
            Collection.entries.forEach { collection ->
                val button = largeButton(getString(collection.label), collection.color) {
                    selected = collection
                    render()
                }
                content.addView(
                    button,
                    LinearLayout.LayoutParams(
                        if (landscape) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        if (landscape) 1f else 0f
                    ).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                )
            }
        } else {
            content.addView(largeButton(getString(R.string.home), 0xFF175EA8.toInt()) {
                selected = null
                render()
            }, LinearLayout.LayoutParams(-1, -2))
            content.addView(TextView(this).apply {
                text = getString(current.label)
                textSize = 32f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(24), dp(12), dp(12))
                isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(-1, -2))
            content.addView(TextView(this).apply {
                setText(R.string.prototype_collection)
                textSize = 22f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(-1, -2))
        }
        scroll.addView(content)
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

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

    private fun largeButton(label: String, color: Int, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 30f
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(color)
        minHeight = dp(120)
        setPadding(dp(16), dp(24), dp(16), dp(24))
        setOnClickListener { action() }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
