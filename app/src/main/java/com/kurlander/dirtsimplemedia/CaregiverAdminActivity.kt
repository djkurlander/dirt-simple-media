package com.kurlander.dirtsimplemedia

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.kurlander.dirtsimplemedia.config.ConfigFolderStore
import com.kurlander.dirtsimplemedia.config.ConfigParseResult
import com.kurlander.dirtsimplemedia.config.ConfigSyncResult
import com.kurlander.dirtsimplemedia.config.PortableConfigCodec
import com.kurlander.dirtsimplemedia.media.MediaRepository
import com.kurlander.dirtsimplemedia.media.PrecacheState
import com.kurlander.dirtsimplemedia.media.SafFolderStore
import com.kurlander.dirtsimplemedia.media.StoragePermissions
import com.kurlander.dirtsimplemedia.media.ThumbnailCache
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import com.kurlander.dirtsimplemedia.policy.LockTaskController
import com.kurlander.dirtsimplemedia.policy.OperatingMode
import com.kurlander.dirtsimplemedia.policy.OrientationPreference
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import com.kurlander.dirtsimplemedia.policy.PolicyActionResult
import com.kurlander.dirtsimplemedia.policy.ResumeTimeoutOption
import com.kurlander.dirtsimplemedia.security.CaregiverAuthStore
import com.kurlander.dirtsimplemedia.security.PinVerifier
import java.util.concurrent.Executors

/**
 * Non-exported caregiver settings activity with PIN & override PIN authentication
 * and a grouped native settings layout: single Locked <-> Unlocked toggle,
 * inline switches, one-tap radio pickers, thumbnail pre-cache, SD config sync,
 * and collapsible advanced/diagnostics sections.
 */
class CaregiverAdminActivity : Activity() {
    private enum class Screen {
        SETUP_PIN,
        LOGIN_PIN,
        MANAGE_OVERRIDE_PIN,
        DASHBOARD
    }

    private lateinit var authStore: CaregiverAuthStore
    private lateinit var lockTaskController: LockTaskController
    private lateinit var comfortPrefs: DeviceComfortPrefs
    private lateinit var configFolderStore: ConfigFolderStore
    private lateinit var safFolderStore: SafFolderStore
    private lateinit var mediaRepository: MediaRepository
    private lateinit var thumbnailCache: ThumbnailCache
    private val cryptoExecutor = Executors.newSingleThreadExecutor()

    private var screen: Screen = Screen.LOGIN_PIN
    private var lastRenderedScreen: Screen? = null
    private var authenticated: Boolean = false
    private var pendingSafCollection: Collection? = null
    private var feedbackMessage: String? = null
    private var feedbackIsError: Boolean = false
    private var busy: Boolean = false
    private var safExpanded: Boolean = false
    private var diagnosticsExpanded: Boolean = false

    private var activeScrollView: ScrollView? = null
    private var precacheStatusView: TextView? = null
    private var precacheButton: Button? = null
    private var wifiSwitchView: Switch? = null
    private var wifiSubtitleView: TextView? = null
    private var pendingWifiState: Boolean? = null
    private var ignoreWifiSwitchEvents: Boolean = false
    private var pendingPrecacheAfterPermission: Boolean = false

    private val wifiStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != WifiManager.WIFI_STATE_CHANGED_ACTION) return
            val state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN)
            when (state) {
                WifiManager.WIFI_STATE_ENABLED -> {
                    pendingWifiState = null
                    updateWifiRowUi(true)
                }
                WifiManager.WIFI_STATE_DISABLED -> {
                    pendingWifiState = null
                    updateWifiRowUi(false)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authStore = CaregiverAuthStore(this)
        lockTaskController = LockTaskController(this, authStore)
        comfortPrefs = DeviceComfortPrefs(this)
        configFolderStore = ConfigFolderStore(this, comfortPrefs)
        safFolderStore = SafFolderStore(this)
        mediaRepository = MediaRepository(this, safFolderStore)
        thumbnailCache = ThumbnailCache.get(this)
        screen = if (authStore.isPinConfigured()) Screen.LOGIN_PIN else Screen.SETUP_PIN
        render()
    }

    override fun onStart() {
        super.onStart()
        thumbnailCache.setPrecacheListener { state -> applyPrecacheState(state) }
        val wifiFilter = IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(wifiStateReceiver, wifiFilter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(wifiStateReceiver, wifiFilter)
        }
    }

    override fun onResume() {
        super.onResume()
        if (screen == Screen.DASHBOARD && authenticated) {
            pendingWifiState = null
            render()
        }
    }

    override fun onStop() {
        try {
            unregisterReceiver(wifiStateReceiver)
        } catch (_: Exception) {
        }
        thumbnailCache.setPrecacheListener(null)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MEDIA_PERMS) {
            val shouldStartPrecache = pendingPrecacheAfterPermission
            pendingPrecacheAfterPermission = false
            showToast(getString(R.string.media_permissions_updated))
            if (shouldStartPrecache) {
                thumbnailCache.startBackgroundPrecache()
            }
            render()
        }
    }

    @Deprecated("Legacy activity result retained for pure Activity without AndroidX ActivityResult bloat")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode == RESULT_OK && uri != null) {
            when (requestCode) {
                REQ_SAF_TREE -> {
                    val target = pendingSafCollection
                    if (target != null) {
                        safFolderStore.saveTreeUri(target, uri)
                        setFeedback(getString(R.string.saf_folder_saved, getString(target.label)), isError = false)
                        render()
                    }
                }
                REQ_IMPORT_CONFIG -> importPortableConfig(uri)
                REQ_EXPORT_CONFIG -> exportPortableConfig(uri)
                REQ_CONFIG_FOLDER -> linkAndSyncConfigFolder(uri)
            }
        }
        pendingSafCollection = null
    }

    private fun importPortableConfig(uri: android.net.Uri) {
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { stream ->
                val buf = ByteArray(PortableConfigCodec.MAX_CONFIG_BYTES + 1)
                var total = 0
                while (total < buf.size) {
                    val n = stream.read(buf, total, buf.size - total)
                    if (n <= 0) break
                    total += n
                }
                buf.copyOf(total)
            } ?: run {
                setFeedback(getString(R.string.config_read_error), isError = true)
                render()
                return
            }
            if (bytes.size > PortableConfigCodec.MAX_CONFIG_BYTES) {
                setFeedback(getString(R.string.config_too_large_error), isError = true)
                render()
                return
            }
            when (val res = PortableConfigCodec.parse(String(bytes, Charsets.UTF_8))) {
                is ConfigParseResult.Valid -> {
                    comfortPrefs.applyPortableConfig(res.config)
                    setFeedback(
                        getString(
                            R.string.config_imported_ok,
                            orientationLabel(res.config.orientation),
                            res.config.maxVolumePercent
                        ),
                        isError = false
                    )
                }
                is ConfigParseResult.Invalid -> {
                    setFeedback(getString(R.string.config_rejected, res.reason), isError = true)
                }
            }
        } catch (_: Exception) {
            setFeedback(getString(R.string.config_read_error), isError = true)
        }
        render()
    }

    private fun exportPortableConfig(uri: android.net.Uri) {
        try {
            val json = PortableConfigCodec.toJson(comfortPrefs.toPortableConfig())
            contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            }
            setFeedback(getString(R.string.config_exported_ok), isError = false)
        } catch (_: Exception) {
            setFeedback(getString(R.string.config_write_error), isError = true)
        }
        render()
    }

    override fun onDestroy() {
        thumbnailCache.setPrecacheListener(null)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cryptoExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun setFeedback(message: String?, isError: Boolean = false) {
        feedbackMessage = message
        feedbackIsError = isError
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun render() {
        val preserveScrollY = if (lastRenderedScreen == screen) {
            activeScrollView?.scrollY ?: 0
        } else {
            0
        }
        lastRenderedScreen = screen
        precacheStatusView = null
        precacheButton = null
        wifiSwitchView = null
        wifiSubtitleView = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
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
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }

        val effectiveScreen = when (screen) {
            Screen.MANAGE_OVERRIDE_PIN, Screen.DASHBOARD -> {
                if (!authenticated) {
                    screen = if (authStore.isPinConfigured()) Screen.LOGIN_PIN else Screen.SETUP_PIN
                }
                screen
            }
            else -> screen
        }

        // Sticky top header on Dashboard & Override PIN screens
        if (effectiveScreen == Screen.DASHBOARD) {
            root.addView(buildDashboardHeader(), LinearLayout.LayoutParams(-1, -2))
        } else if (effectiveScreen == Screen.MANAGE_OVERRIDE_PIN) {
            root.addView(
                buildSubpageHeader(getString(R.string.manage_override_pin_title)) {
                    setFeedback(null)
                    screen = Screen.DASHBOARD
                    render()
                },
                LinearLayout.LayoutParams(-1, -2)
            )
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
        }
        activeScrollView = scroll

        val outerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (effectiveScreen == Screen.LOGIN_PIN || effectiveScreen == Screen.SETUP_PIN) {
                Gravity.CENTER_HORIZONTAL or Gravity.TOP
            } else {
                Gravity.CENTER_HORIZONTAL
            }
            val horizPad = dp(16)
            val topPad = if (effectiveScreen == Screen.DASHBOARD || effectiveScreen == Screen.MANAGE_OVERRIDE_PIN) {
                dp(12)
            } else {
                dp(28)
            }
            setPadding(horizPad, topPad, horizPad, dp(28))
        }

        val maxWidthDp = if (effectiveScreen == Screen.DASHBOARD) 720 else 480
        val contentWidth = minOf(resources.displayMetrics.widthPixels - dp(32), dp(maxWidthDp))
            .coerceAtLeast(dp(280))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }

        when (effectiveScreen) {
            Screen.SETUP_PIN -> buildSetupPinScreen(content)
            Screen.LOGIN_PIN -> buildPinLoginScreen(content)
            Screen.MANAGE_OVERRIDE_PIN -> buildManageOverridePinScreen(content)
            Screen.DASHBOARD -> buildDashboardScreen(content)
        }

        outerWrap.addView(content, LinearLayout.LayoutParams(contentWidth, -2))
        scroll.addView(outerWrap, LinearLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        root.requestApplyInsets()

        if (preserveScrollY > 0) {
            scroll.post { scroll.scrollTo(0, preserveScrollY) }
        }
    }

    private fun buildDashboardHeader(): View {
        val status = lockTaskController.status()
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(COLOR_HEADER)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            elevation = dp(4).toFloat()
        }

        val doneBtn = pillButton(
            label = "← ${getString(R.string.settings_done)}",
            bgColor = COLOR_BTN_SECONDARY,
            textColor = Color.WHITE
        ) {
            finish()
        }.apply {
            id = R.id.btn_home
            contentDescription = getString(R.string.return_to_home)
        }
        bar.addView(doneBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(12), 0) })

        val title = TextView(this).apply {
            text = getString(R.string.caregiver_dashboard_title)
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))

        val (badgeText, badgeColor) = when {
            !status.isDeviceOwner -> getString(R.string.settings_badge_basic) to COLOR_DANGER
            status.operatingMode == OperatingMode.MANAGED_LOCKED ->
                getString(R.string.settings_badge_locked) to COLOR_SUCCESS
            else -> getString(R.string.settings_badge_unlocked) to COLOR_WARN
        }
        bar.addView(statusBadge(badgeText, badgeColor), LinearLayout.LayoutParams(-2, -2))

        val wrapper = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrapper.addView(bar, LinearLayout.LayoutParams(-1, -2))
        wrapper.addView(hairlineDivider(), LinearLayout.LayoutParams(-1, dp(1)))
        return wrapper
    }

    private fun buildSubpageHeader(titleText: String, onBack: () -> Unit): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(COLOR_HEADER)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            elevation = dp(4).toFloat()
        }
        val backBtn = pillButton(
            label = "← ${getString(R.string.back_to_dashboard)}",
            bgColor = COLOR_BTN_SECONDARY,
            textColor = Color.WHITE,
            onClick = onBack
        )
        bar.addView(backBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(12), 0) })
        bar.addView(TextView(this).apply {
            text = titleText
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, -2, 1f))

        val wrapper = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrapper.addView(bar, LinearLayout.LayoutParams(-1, -2))
        wrapper.addView(hairlineDivider(), LinearLayout.LayoutParams(-1, dp(1)))
        return wrapper
    }

    private fun buildSetupPinScreen(container: LinearLayout) {
        val isChange = authStore.isPinConfigured() && authenticated
        val card = settingsCard(paddingDp = 20)

        card.addView(TextView(this).apply {
            text = getString(if (isChange) R.string.change_pin_title else R.string.setup_pin_title)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(8)) })

        card.addView(TextView(this).apply {
            text = getString(if (isChange) R.string.change_pin_instructions else R.string.setup_pin_instructions)
            textSize = 15f
            setTextColor(COLOR_TEXT_SUB)
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(14)) })

        addFeedbackBanner(card)

        val pinInput = pinEditText(getString(R.string.enter_new_pin_hint)).apply { id = R.id.pin_input }
        val confirmInput = pinEditText(getString(R.string.confirm_new_pin_hint)).apply { id = R.id.pin_confirm_input }
        card.addView(pinInput, fieldParams())
        card.addView(confirmInput, fieldParams())

        val overrideInput: EditText? = if (!isChange) {
            card.addView(TextView(this).apply {
                text = getString(R.string.override_pin_setup_label)
                textSize = 14f
                setTextColor(COLOR_TEXT_SUB)
                setPadding(0, dp(8), 0, dp(4))
            }, LinearLayout.LayoutParams(-1, -2))
            visibleNumberEditText(getString(R.string.override_pin_hint)).apply {
                id = R.id.override_pin_input
                setText(CaregiverAuthStore.DEFAULT_OVERRIDE_PIN)
            }.also { card.addView(it, fieldParams()) }
        } else {
            null
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, 0)
        }
        val cancelBtn = primaryActionButton(getString(R.string.cancel_to_home), COLOR_BTN_SECONDARY) {
            if (isChange) {
                screen = Screen.DASHBOARD
                setFeedback(null)
                render()
            } else {
                finish()
            }
        }
        val saveBtn = primaryActionButton(getString(R.string.save_pin), COLOR_ACCENT) {
            val pin = pinInput.text.toString()
            val confirm = confirmInput.text.toString()
            val rawOverride = overrideInput?.text?.toString()?.trim()
            when {
                !PinVerifier.isValidPinFormat(pin) -> {
                    setFeedback(getString(R.string.pin_format_error), isError = true)
                    render()
                }
                pin != confirm -> {
                    setFeedback(getString(R.string.pin_mismatch_error), isError = true)
                    render()
                }
                rawOverride != null && rawOverride.isNotEmpty() && !PinVerifier.isValidPinFormat(rawOverride) -> {
                    setFeedback(getString(R.string.override_pin_format_error), isError = true)
                    render()
                }
                else -> runAsync {
                    authStore.configurePin(pin, overridePin = rawOverride)
                    runOnUiThread {
                        busy = false
                        authenticated = true
                        setFeedback(null)
                        showToast(getString(R.string.pin_saved_notice))
                        screen = Screen.DASHBOARD
                        render()
                    }
                }
            }
        }
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) })
        btnRow.addView(saveBtn, LinearLayout.LayoutParams(0, -2, 1.3f))
        card.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

        container.addView(card, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildManageOverridePinScreen(container: LinearLayout) {
        val card = settingsCard(paddingDp = 20)

        card.addView(TextView(this).apply {
            text = getString(R.string.manage_override_pin_instructions)
            textSize = 15f
            setTextColor(COLOR_TEXT_SUB)
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(14)) })

        addFeedbackBanner(card)

        val overrideInput = visibleNumberEditText(getString(R.string.override_pin_hint)).apply {
            id = R.id.override_pin_input
            if (authStore.isDefaultOverridePinActive()) {
                setText(CaregiverAuthStore.DEFAULT_OVERRIDE_PIN)
            }
        }
        card.addView(overrideInput, fieldParams())

        card.addView(primaryActionButton(getString(R.string.save_override_pin), COLOR_ACCENT) {
            val candidate = overrideInput.text.toString().trim()
            if (!PinVerifier.isValidPinFormat(candidate)) {
                setFeedback(getString(R.string.override_pin_format_error), isError = true)
                render()
                return@primaryActionButton
            }
            runAsync {
                authStore.setOverridePin(candidate)
                runOnUiThread {
                    busy = false
                    setFeedback(null)
                    showToast(getString(R.string.override_pin_saved_notice))
                    screen = Screen.DASHBOARD
                    render()
                }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) })

        val secondaryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        secondaryRow.addView(
            primaryActionButton(getString(R.string.reset_override_pin_default), COLOR_BTN_SECONDARY) {
                runAsync {
                    authStore.resetOverridePinToDefault()
                    runOnUiThread {
                        busy = false
                        setFeedback(null)
                        showToast(getString(R.string.override_pin_reset_notice))
                        screen = Screen.DASHBOARD
                        render()
                    }
                }
            },
            LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) }
        )
        secondaryRow.addView(
            primaryActionButton(getString(R.string.disable_override_pin), COLOR_DANGER) {
                authStore.disableOverridePin()
                setFeedback(null)
                showToast(getString(R.string.override_pin_disabled_notice))
                screen = Screen.DASHBOARD
                render()
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        card.addView(secondaryRow, LinearLayout.LayoutParams(-1, -2))

        container.addView(card, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildPinLoginScreen(container: LinearLayout) {
        val card = settingsCard(paddingDp = 22)

        card.addView(TextView(this).apply {
            text = getString(R.string.caregiver_login_title)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(12)) })

        val rem = authStore.remainingLockoutSeconds()
        if (rem > 0L) {
            setFeedback(getString(R.string.auth_locked_out, rem), isError = true)
        }
        addFeedbackBanner(card)

        val pinInput = pinEditText(getString(R.string.enter_pin_hint)).apply {
            id = R.id.pin_input
            gravity = Gravity.CENTER
        }
        card.addView(pinInput, fieldParams())

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val cancelBtn = primaryActionButton(getString(R.string.cancel_to_home), COLOR_BTN_SECONDARY) {
            finish()
        }
        lateinit var unlockBtn: Button
        val submitPin = {
            val candidate = pinInput.text.toString()
            if (candidate.isEmpty()) {
                setFeedback(getString(R.string.pin_format_error), isError = true)
                render()
            } else {
                runAsync(unlockBtn) {
                    val result = authStore.verifyPin(candidate)
                    runOnUiThread {
                        busy = false
                        handleAuthResult(result)
                    }
                }
            }
        }
        unlockBtn = primaryActionButton(getString(R.string.unlock_caregiver), COLOR_ACCENT) {
            submitPin()
        }
        pinInput.imeOptions = EditorInfo.IME_ACTION_DONE
        pinInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitPin()
                true
            } else {
                false
            }
        }
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) })
        btnRow.addView(unlockBtn, LinearLayout.LayoutParams(0, -2, 1.5f))
        card.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

        container.addView(card, LinearLayout.LayoutParams(-1, -2))
    }

    private fun handleAuthResult(result: CaregiverAuthStore.AuthResult) {
        when (result) {
            is CaregiverAuthStore.AuthResult.Success -> {
                hideSoftKeyboard()
                authenticated = true
                setFeedback(null)
                screen = Screen.DASHBOARD
            }
            is CaregiverAuthStore.AuthResult.LockedOut -> {
                setFeedback(getString(R.string.auth_locked_out, result.remainingSeconds), isError = true)
            }
            is CaregiverAuthStore.AuthResult.Failed -> {
                val msg = if (result.lockoutSeconds > 0L) {
                    getString(R.string.auth_failed_locked, result.lockoutSeconds)
                } else {
                    getString(R.string.auth_failed_retry, result.attemptsUsed, PinVerifier.MAX_FAILURES_BEFORE_LOCKOUT)
                }
                setFeedback(msg, isError = true)
            }
            is CaregiverAuthStore.AuthResult.NotConfigured -> {
                screen = Screen.SETUP_PIN
            }
        }
        render()
    }

    private fun buildDashboardScreen(container: LinearLayout) {
        val status = lockTaskController.status()

        addFeedbackBanner(container)

        // ── Section 1: Kiosk & Lockdown ─────────────────────────────────────
        container.addView(sectionHeader(getString(R.string.settings_section_lockdown)))
        val lockCard = settingsCard()

        if (status.isDeviceOwner) {
            val isLocked = status.operatingMode == OperatingMode.MANAGED_LOCKED
            lockCard.addView(
                switchSettingRow(
                    title = getString(R.string.setting_kiosk_lock_title),
                    subtitle = getString(
                        if (isLocked) R.string.setting_kiosk_lock_on_summary else R.string.setting_kiosk_lock_off_summary
                    ),
                    checked = isLocked,
                    accentGreen = true,
                    switchId = R.id.switch_kiosk_lockdown
                ) { wantLocked ->
                    val res = if (wantLocked) {
                        lockTaskController.enableManagedLockTask(this)
                    } else {
                        lockTaskController.disableManagedLockTask(this)
                    }
                    applyPolicyResult(res)
                }
            )

            if (!isLocked) {
                lockCard.addView(hairlineDivider())
                val wifiOn = pendingWifiState ?: lockTaskController.isWifiEnabled()
                lockCard.addView(buildWifiSwitchRow(wifiOn))

                lockCard.addView(hairlineDivider())
                lockCard.addView(
                    navSettingRow(
                        title = getString(R.string.open_android_settings),
                        subtitle = getString(R.string.setting_android_settings_summary)
                    ) {
                        openAndroidSettings()
                    }
                )
            }
        } else {
            lockCard.addView(
                infoRow(
                    title = getString(R.string.setting_basic_mode_title),
                    subtitle = getString(R.string.setting_basic_mode_summary)
                )
            )
            lockCard.addView(hairlineDivider())
            lockCard.addView(
                navSettingRow(
                    title = getString(R.string.setting_default_home_title),
                    subtitle = getString(R.string.setting_default_home_summary)
                ) {
                    try {
                        startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                    } catch (_: Exception) {
                        setFeedback(getString(R.string.home_settings_unavailable), isError = true)
                        render()
                    }
                }
            )
            lockCard.addView(hairlineDivider())
            val immOn = comfortPrefs.basicImmersiveEnabled()
            lockCard.addView(
                switchSettingRow(
                    title = getString(R.string.setting_basic_immersive_title),
                    subtitle = getString(R.string.setting_basic_immersive_summary),
                    checked = immOn,
                    accentGreen = false
                ) { checked ->
                    comfortPrefs.setBasicImmersiveEnabled(checked)
                    showToast(getString(R.string.basic_immersive_notice))
                }
            )
            lockCard.addView(hairlineDivider())
            lockCard.addView(
                navSettingRow(
                    title = getString(R.string.open_android_settings),
                    subtitle = getString(R.string.setting_android_settings_summary)
                ) {
                    openAndroidSettings()
                }
            )
        }
        container.addView(lockCard, cardParams())

        // ── Section 2: Playback & Display ───────────────────────────────────
        container.addView(sectionHeader(getString(R.string.settings_section_playback)))
        val playbackCard = settingsCard()

        // Screen Orientation (1-tap radio picker, updates in place)
        playbackCard.addView(
            pickerSettingRow(
                title = getString(R.string.setting_orientation_title),
                subtitle = getString(R.string.setting_orientation_summary),
                initialValue = orientationLabel(comfortPrefs.orientationPreference())
            ) { valueView ->
                val entries = OrientationPreference.entries
                val labels = entries.map { orientationLabel(it) }.toTypedArray()
                val currentIdx = entries.indexOf(comfortPrefs.orientationPreference()).coerceAtLeast(0)
                showSingleChoiceDialog(getString(R.string.setting_orientation_title), labels, currentIdx) { idx ->
                    val chosen = entries[idx]
                    comfortPrefs.setOrientationPreference(chosen)
                    val label = orientationLabel(chosen)
                    valueView.text = "$label ▾"
                    showToast(getString(R.string.orientation_updated, label))
                }
            }
        )
        playbackCard.addView(hairlineDivider())

        // Max Video Volume (1-tap radio picker, updates in place)
        playbackCard.addView(
            pickerSettingRow(
                title = getString(R.string.setting_volume_cap_title),
                subtitle = getString(R.string.setting_volume_cap_summary),
                initialValue = "${comfortPrefs.maxVolumePercent()}%"
            ) { valueView ->
                val steps = listOf(100, 85, 70, 50)
                val labels = steps.map { "$it%" }.toTypedArray()
                val currentIdx = steps.indexOf(comfortPrefs.maxVolumePercent()).coerceAtLeast(0)
                showSingleChoiceDialog(getString(R.string.setting_volume_cap_title), labels, currentIdx) { idx ->
                    val chosen = steps[idx]
                    comfortPrefs.setMaxVolumePercent(chosen)
                    valueView.text = "$chosen% ▾"
                    showToast(getString(R.string.volume_cap_updated, chosen))
                }
            }
        )
        playbackCard.addView(hairlineDivider())

        // Resume Videos Timeout (1-tap radio picker, updates in place)
        playbackCard.addView(
            pickerSettingRow(
                title = getString(R.string.setting_resume_timeout_title),
                subtitle = getString(R.string.setting_resume_timeout_summary),
                initialValue = resumeOptionLabel(comfortPrefs.resumeTimeoutOption())
            ) { valueView ->
                val entries = ResumeTimeoutOption.entries
                val labels = entries.map { resumeOptionLabel(it) }.toTypedArray()
                val currentIdx = entries.indexOf(comfortPrefs.resumeTimeoutOption()).coerceAtLeast(0)
                showSingleChoiceDialog(getString(R.string.setting_resume_timeout_title), labels, currentIdx) { idx ->
                    val chosen = entries[idx]
                    comfortPrefs.setResumeTimeoutOption(chosen)
                    val label = resumeOptionLabel(chosen)
                    valueView.text = "$label ▾"
                    showToast(getString(R.string.resume_timeout_updated, label))
                }
            }
        )
        playbackCard.addView(hairlineDivider())

        // Picture Captions (1-tap radio picker, updates in place)
        playbackCard.addView(
            pickerSettingRow(
                title = getString(R.string.setting_picture_captions_title),
                subtitle = getString(R.string.setting_picture_captions_summary),
                initialValue = pictureCaptionLabel(comfortPrefs.pictureCaptionMode())
            ) { valueView ->
                val entries = PictureCaptionMode.entries
                val labels = entries.map { pictureCaptionLabel(it) }.toTypedArray()
                val currentIdx = entries.indexOf(comfortPrefs.pictureCaptionMode()).coerceAtLeast(0)
                showSingleChoiceDialog(getString(R.string.setting_picture_captions_title), labels, currentIdx) { idx ->
                    val chosen = entries[idx]
                    comfortPrefs.setPictureCaptionMode(chosen)
                    val label = pictureCaptionLabel(chosen)
                    valueView.text = "$label ▾"
                    showToast(getString(R.string.picture_caption_updated, label))
                }
            }
        )
        container.addView(playbackCard, cardParams())

        // ── Section 3: Media & SD Card ──────────────────────────────────────
        container.addView(sectionHeader(getString(R.string.settings_section_media)))
        val mediaCard = settingsCard()

        // Pre-cache Thumbnails row with live progress & inline Start/Stop pill
        val precacheState = thumbnailCache.currentPrecacheState()
        val precacheRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val precacheTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        precacheTextCol.addView(rowTitleText(getString(R.string.setting_precache_title)))
        val initialPrecacheText = formatPrecacheStatus(precacheState)
        val statusView = TextView(this).apply {
            id = R.id.precache_status_text
            text = initialPrecacheText.ifEmpty { getString(R.string.setting_precache_idle_summary) }
            textSize = 13.5f
            setTextColor(if (precacheState.running) COLOR_ACCENT_LIGHT else COLOR_TEXT_SUB)
            setPadding(0, dp(2), dp(8), 0)
        }
        precacheStatusView = statusView
        precacheTextCol.addView(statusView)
        precacheRow.addView(precacheTextCol, LinearLayout.LayoutParams(0, -2, 1f))

        val cacheBtn = pillButton(
            label = getString(if (precacheState.running) R.string.setting_precache_cancel else R.string.setting_precache_start),
            bgColor = if (precacheState.running) COLOR_WARN else COLOR_SUCCESS,
            textColor = Color.WHITE
        ) {
            if (thumbnailCache.currentPrecacheState().running) {
                thumbnailCache.cancelBackgroundPrecache()
            } else {
                startPrecacheWithPermissionCheck()
            }
        }
        precacheButton = cacheBtn
        precacheRow.addView(cacheBtn, LinearLayout.LayoutParams(-2, -2))
        mediaCard.addView(precacheRow)
        mediaCard.addView(hairlineDivider())

        // SD Config Auto-Sync row
        val configLinked = configFolderStore.isLinked()
        val configSubtitle = if (configLinked) {
            configFolderStore.lastSyncStatus().ifEmpty { "Linked — auto-syncs on startup & card swap" }
        } else {
            getString(R.string.setting_config_sync_unlinked_summary)
        }
        val configRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        configRow.addView(rowTitleText(getString(R.string.setting_config_sync_title)))
        configRow.addView(rowSubtitleText(configSubtitle))
        val configBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        configBtnRow.addView(
            pillButton(getString(R.string.setting_config_sync_link), COLOR_ACCENT, Color.WHITE) {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    )
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_CONFIG_FOLDER)
            },
            LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) }
        )
        if (configLinked) {
            configBtnRow.addView(
                pillButton(getString(R.string.setting_config_sync_now), COLOR_SUCCESS, Color.WHITE) {
                    runConfigFolderSync(force = true)
                },
                LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) }
            )
            configBtnRow.addView(
                pillButton(getString(R.string.setting_config_sync_unlink), COLOR_BTN_SECONDARY, Color.WHITE) {
                    configFolderStore.clearTreeUri()
                    showToast(getString(R.string.config_folder_unlinked))
                    render()
                },
                LinearLayout.LayoutParams(-2, -2)
            )
        }
        configRow.addView(configBtnRow)
        mediaCard.addView(configRow)
        mediaCard.addView(hairlineDivider())

        // Import / Export portable config.json row
        val portableRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val portableTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        portableTextCol.addView(rowTitleText(getString(R.string.setting_config_file_title)))
        portableTextCol.addView(rowSubtitleText(getString(R.string.setting_config_file_summary)))
        portableRow.addView(portableTextCol, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) })
        portableRow.addView(
            pillButton(getString(R.string.setting_config_import_short), COLOR_BTN_SECONDARY, Color.WHITE) {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_IMPORT_CONFIG)
            },
            LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), 0) }
        )
        portableRow.addView(
            pillButton(getString(R.string.setting_config_export_short), COLOR_BTN_SECONDARY, Color.WHITE) {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "config.json")
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_EXPORT_CONFIG)
            },
            LinearLayout.LayoutParams(-2, -2)
        )
        mediaCard.addView(portableRow)
        mediaCard.addView(hairlineDivider())

        // Media Permissions row
        val hasAllPerms = Collection.entries.all { StoragePermissions.hasFullAccessFor(this, it) }
        mediaCard.addView(
            navSettingRow(
                title = getString(R.string.setting_media_perms_title),
                subtitle = getString(
                    if (hasAllPerms) R.string.setting_media_perms_granted_summary
                    else R.string.setting_media_perms_missing_summary
                ),
                trailingBadge = if (hasAllPerms) "OK" else "Grant",
                trailingBadgeColor = if (hasAllPerms) COLOR_SUCCESS else COLOR_WARN
            ) {
                if (StoragePermissions.tryAutoGrantAsDeviceOwner(this)) {
                    showToast(getString(R.string.media_permissions_granted_dpc))
                    render()
                } else {
                    requestPermissions(StoragePermissions.allRequiredMediaPermissions(), REQ_MEDIA_PERMS)
                }
            }
        )
        mediaCard.addView(hairlineDivider())

        // Collapsible Advanced SAF Folder Overrides
        mediaCard.addView(
            expandableRow(
                title = getString(R.string.setting_saf_advanced_title),
                subtitle = getString(R.string.setting_saf_advanced_summary),
                expanded = safExpanded
            ) {
                safExpanded = !safExpanded
                render()
            }
        )
        if (safExpanded) {
            val safWrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(COLOR_CARD_INNER)
                setPadding(dp(16), dp(10), dp(16), dp(12))
            }
            Collection.entries.forEach { col ->
                val isSet = safFolderStore.getValidTreeUri(col) != null
                safWrap.addView(
                    navSettingRow(
                        title = getString(R.string.select_saf_folder, getString(col.label)),
                        subtitle = if (isSet) "Custom folder linked" else "Using automatic MediaStore scan",
                        compact = true
                    ) {
                        pendingSafCollection = col
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                            addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                            )
                        }
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQ_SAF_TREE)
                    }
                )
            }
            safWrap.addView(
                pillButton(getString(R.string.clear_saf_folders), COLOR_BTN_SECONDARY, Color.WHITE) {
                    Collection.entries.forEach { safFolderStore.clearTreeUri(it) }
                    showToast(getString(R.string.saf_folders_cleared))
                    render()
                },
                LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(8), 0, 0) }
            )
            mediaCard.addView(safWrap)
        }
        container.addView(mediaCard, cardParams())

        // ── Section 4: Caregiver Security ───────────────────────────────────
        container.addView(sectionHeader(getString(R.string.settings_section_security)))
        val securityCard = settingsCard()

        securityCard.addView(
            navSettingRow(
                title = getString(R.string.change_pin_title),
                subtitle = getString(R.string.setting_change_pin_summary)
            ) {
                setFeedback(null)
                screen = Screen.SETUP_PIN
                render()
            }
        )
        securityCard.addView(hairlineDivider())

        val overrideVal = when {
            !authStore.isOverridePinEnabled() -> getString(R.string.setting_override_disabled_value)
            authStore.isDefaultOverridePinActive() -> getString(R.string.setting_override_default_value)
            else -> getString(R.string.setting_override_custom_value)
        }
        securityCard.addView(
            navSettingRow(
                title = getString(R.string.setting_override_pin_title),
                subtitle = getString(R.string.setting_override_pin_summary),
                trailingBadge = overrideVal,
                trailingBadgeColor = COLOR_PILL_NEUTRAL
            ) {
                setFeedback(null)
                screen = Screen.MANAGE_OVERRIDE_PIN
                render()
            }
        )
        container.addView(securityCard, cardParams())

        // ── Section 5: Tools & Diagnostics ──────────────────────────────────
        container.addView(sectionHeader(getString(R.string.settings_section_tools)))
        val toolsCard = settingsCard()

        toolsCard.addView(
            navSettingRow(
                title = getString(R.string.benchmark_open_button),
                subtitle = getString(R.string.setting_benchmark_summary)
            ) {
                startActivity(Intent(this, BatteryBenchmarkActivity::class.java))
            }
        )
        toolsCard.addView(hairlineDivider())

        toolsCard.addView(
            expandableRow(
                title = getString(R.string.setting_diagnostics_title),
                subtitle = getString(R.string.setting_diagnostics_summary),
                expanded = diagnosticsExpanded
            ) {
                diagnosticsExpanded = !diagnosticsExpanded
                render()
            }
        )
        if (diagnosticsExpanded) {
            val volumes = mediaRepository.mountedRemovableVolumes()
            val videoPerm = StoragePermissions.hasFullAccessFor(this, Collection.MOVIES)
            val imagePerm = StoragePermissions.hasFullAccessFor(this, Collection.PICTURES)
            val configSyncDiag = if (configFolderStore.isLinked()) {
                configFolderStore.lastSyncStatus().ifEmpty { "linked (pending sync)" }
            } else {
                "not linked"
            }
            val diagText = buildString {
                appendLine(lockTaskController.diagnosticsSummary())
                appendLine("Removable Volumes: ${if (volumes.isEmpty()) "none" else volumes.joinToString(", ")}")
                appendLine("Config Auto-Sync: $configSyncDiag")
                append("Media Permissions: video=$videoPerm, images=$imagePerm")
            }
            toolsCard.addView(TextView(this).apply {
                id = R.id.diagnostics_text
                text = diagText
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.rgb(205, 220, 236))
                setBackgroundColor(COLOR_CARD_INNER)
                setPadding(dp(16), dp(12), dp(16), dp(14))
            }, LinearLayout.LayoutParams(-1, -2))
        }
        container.addView(toolsCard, cardParams())
    }

    private fun linkAndSyncConfigFolder(treeUri: android.net.Uri) {
        configFolderStore.saveTreeUri(treeUri)
        runConfigFolderSync(force = true)
    }

    private fun runConfigFolderSync(force: Boolean) {
        runAsync {
            val result = configFolderStore.syncIfChanged(force = force)
            runOnUiThread {
                busy = false
                val (msg, err) = when (result) {
                    is ConfigSyncResult.Applied -> getString(
                        R.string.config_folder_synced_ok,
                        orientationLabel(result.config.orientation),
                        result.config.maxVolumePercent
                    ) to false
                    ConfigSyncResult.Unchanged -> getString(R.string.config_folder_unchanged) to false
                    ConfigSyncResult.NotFound -> getString(R.string.config_folder_no_file) to true
                    ConfigSyncResult.NotLinked -> getString(R.string.config_folder_unlinked) to false
                    is ConfigSyncResult.Rejected -> getString(R.string.config_rejected, result.reason) to true
                    is ConfigSyncResult.ReadError -> getString(R.string.config_folder_read_error, result.detail) to true
                }
                setFeedback(msg, isError = err)
                render()
            }
        }
    }

    private fun startPrecacheWithPermissionCheck() {
        val hasAll = Collection.entries.all { StoragePermissions.hasFullAccessFor(this, it) }
        if (hasAll || StoragePermissions.tryAutoGrantAsDeviceOwner(this)) {
            thumbnailCache.startBackgroundPrecache()
        } else {
            pendingPrecacheAfterPermission = true
            requestPermissions(StoragePermissions.allRequiredMediaPermissions(), REQ_MEDIA_PERMS)
        }
    }

    private fun openAndroidSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: Exception) {
            setFeedback(getString(R.string.android_settings_unavailable), isError = true)
            render()
        }
    }

    private fun applyPrecacheState(state: PrecacheState) {
        if (isFinishing || isDestroyed) return
        if (state.running) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val text = formatPrecacheStatus(state)
        precacheStatusView?.let { view ->
            view.text = text.ifEmpty { getString(R.string.setting_precache_idle_summary) }
            view.setTextColor(if (state.running) COLOR_ACCENT_LIGHT else COLOR_TEXT_SUB)
        }
        precacheButton?.let { btn ->
            btn.setText(if (state.running) R.string.setting_precache_cancel else R.string.setting_precache_start)
            btn.background = roundedRipple(if (state.running) COLOR_WARN else COLOR_SUCCESS, 10)
        }
    }

    private fun formatPrecacheStatus(state: PrecacheState): String = when {
        state.running && state.scanning -> getString(R.string.precache_scanning)
        state.running -> getString(
            R.string.precache_progress,
            state.processed,
            state.total,
            state.alreadyCached,
            state.newlyCached,
            state.skipped,
            state.workerCount
        )
        state.noMedia -> getString(R.string.precache_no_media)
        state.canceled -> getString(R.string.precache_canceled, state.newlyCached, state.alreadyCached)
        state.completed -> getString(
            R.string.precache_done,
            state.total,
            state.newlyCached,
            state.alreadyCached,
            state.skipped
        )
        else -> ""
    }

    private fun orientationLabel(pref: OrientationPreference): String = when (pref) {
        OrientationPreference.AUTO -> getString(R.string.orientation_auto)
        OrientationPreference.LANDSCAPE -> getString(R.string.orientation_landscape)
        OrientationPreference.PORTRAIT -> getString(R.string.orientation_portrait)
    }

    private fun resumeOptionLabel(option: ResumeTimeoutOption): String = when (option) {
        ResumeTimeoutOption.OFF -> getString(R.string.resume_timeout_off)
        ResumeTimeoutOption.ALWAYS -> getString(R.string.resume_timeout_always)
        else -> getString(R.string.resume_timeout_hours, option.hours)
    }

    private fun pictureCaptionLabel(mode: PictureCaptionMode): String = when (mode) {
        PictureCaptionMode.NONE -> getString(R.string.picture_caption_none)
        PictureCaptionMode.TITLE -> getString(R.string.picture_caption_title)
        PictureCaptionMode.DATE -> getString(R.string.picture_caption_date)
    }

    private fun applyPolicyResult(result: PolicyActionResult) {
        when (result) {
            is PolicyActionResult.Success -> {
                setFeedback(null)
                showToast(result.detail)
            }
            is PolicyActionResult.Failure -> {
                setFeedback(result.reason, isError = true)
            }
        }
        render()
    }

    private fun showSingleChoiceDialog(
        title: String,
        items: Array<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit
    ) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setSingleChoiceItems(items, selectedIndex) { dialog, which ->
                dialog.dismiss()
                onSelected(which)
            }
            .setNegativeButton(R.string.cancel_to_home, null)
            .show()
    }

    // ── Reusable Native Settings UI Components ──────────────────────────────

    private fun sectionHeader(title: String) = TextView(this).apply {
        text = title
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.08f
        setTextColor(COLOR_SECTION_LABEL)
        setPadding(dp(6), dp(14), dp(6), dp(6))
        isAccessibilityHeading = true
    }

    private fun settingsCard(paddingDp: Int = 0) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipToOutline = true
        background = GradientDrawable().apply {
            setColor(COLOR_CARD)
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), COLOR_CARD_BORDER)
        }
        if (paddingDp > 0) {
            val p = dp(paddingDp)
            setPadding(p, p, p, p)
        }
    }

    private fun cardParams() = LinearLayout.LayoutParams(-1, -2).apply {
        setMargins(0, 0, 0, dp(4))
    }

    private fun hairlineDivider() = View(this).apply {
        setBackgroundColor(COLOR_DIVIDER)
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun rowTitleText(title: String) = TextView(this).apply {
        text = title
        textSize = 16.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
    }

    private fun rowSubtitleText(subtitle: String) = TextView(this).apply {
        text = subtitle
        textSize = 13.5f
        setTextColor(COLOR_TEXT_SUB)
        setPadding(0, dp(2), 0, 0)
    }

    private fun infoRow(title: String, subtitle: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        addView(rowTitleText(title))
        addView(rowSubtitleText(subtitle))
    }

    private fun buildWifiSwitchRow(initialChecked: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rowRipple()
            isClickable = true
            isFocusable = true
        }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(rowTitleText(getString(R.string.setting_wifi_title)))
        val sub = rowSubtitleText(
            getString(if (initialChecked) R.string.setting_wifi_on_summary else R.string.setting_wifi_off_summary)
        )
        wifiSubtitleView = sub
        textCol.addView(sub)
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(12), 0) })

        val thumbStates = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val thumbColors = intArrayOf(Color.rgb(96, 165, 250), Color.rgb(203, 213, 225))
        val trackColors = intArrayOf(Color.rgb(30, 73, 118), Color.rgb(51, 65, 85))

        ignoreWifiSwitchEvents = true
        val toggle = Switch(this).apply {
            id = R.id.switch_wifi_toggle
            isChecked = initialChecked
            isEnabled = !busy
            thumbTintList = ColorStateList(thumbStates, thumbColors)
            trackTintList = ColorStateList(thumbStates, trackColors)
            contentDescription = getString(R.string.setting_wifi_title)
            setOnCheckedChangeListener { _, wantWifi ->
                if (ignoreWifiSwitchEvents || busy) return@setOnCheckedChangeListener
                pendingWifiState = wantWifi
                updateWifiRowUi(wantWifi)
                when (val res = lockTaskController.setMaintenanceWifiEnabled(wantWifi)) {
                    is PolicyActionResult.Success -> {
                        setFeedback(null)
                        showToast(res.detail)
                    }
                    is PolicyActionResult.Failure -> {
                        pendingWifiState = null
                        updateWifiRowUi(lockTaskController.isWifiEnabled())
                        setFeedback(res.reason, isError = true)
                        render()
                    }
                }
            }
        }
        ignoreWifiSwitchEvents = false
        wifiSwitchView = toggle
        row.addView(toggle, LinearLayout.LayoutParams(-2, -2))
        row.setOnClickListener {
            if (!busy) {
                toggle.isChecked = !toggle.isChecked
            }
        }
        return row
    }

    private fun updateWifiRowUi(enabled: Boolean) {
        if (isFinishing || isDestroyed) return
        wifiSubtitleView?.text = getString(
            if (enabled) R.string.setting_wifi_on_summary else R.string.setting_wifi_off_summary
        )
        wifiSwitchView?.let { sw ->
            if (sw.isChecked != enabled) {
                ignoreWifiSwitchEvents = true
                sw.isChecked = enabled
                ignoreWifiSwitchEvents = false
            }
        }
    }

    private fun switchSettingRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        accentGreen: Boolean,
        switchId: Int = View.NO_ID,
        onToggle: (Boolean) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rowRipple()
            isClickable = true
            isFocusable = true
        }

        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(rowTitleText(title))
        textCol.addView(rowSubtitleText(subtitle))
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(12), 0) })

        val thumbStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val thumbColors = intArrayOf(
            if (accentGreen) Color.rgb(74, 222, 128) else Color.rgb(96, 165, 250),
            Color.rgb(203, 213, 225)
        )
        val trackColors = intArrayOf(
            if (accentGreen) Color.rgb(30, 86, 56) else Color.rgb(30, 73, 118),
            Color.rgb(51, 65, 85)
        )

        var ignoreChange = true
        val toggle = Switch(this).apply {
            if (switchId != View.NO_ID) id = switchId
            isChecked = checked
            isEnabled = !busy
            thumbTintList = ColorStateList(thumbStates, thumbColors)
            trackTintList = ColorStateList(thumbStates, trackColors)
            contentDescription = title
            setOnCheckedChangeListener { _, isChecked ->
                if (!ignoreChange && !busy) {
                    onToggle(isChecked)
                }
            }
        }
        ignoreChange = false
        row.addView(toggle, LinearLayout.LayoutParams(-2, -2))
        row.setOnClickListener {
            if (!busy) {
                toggle.isChecked = !toggle.isChecked
            }
        }
        return row
    }

    private fun pickerSettingRow(
        title: String,
        subtitle: String,
        initialValue: String,
        onTap: (valueView: TextView) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rowRipple()
            isClickable = true
            isFocusable = true
        }

        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(rowTitleText(title))
        textCol.addView(rowSubtitleText(subtitle))
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(10), 0) })

        val valuePill = TextView(this).apply {
            text = "$initialValue ▾"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(219, 234, 254))
            background = GradientDrawable().apply {
                setColor(COLOR_PILL_NEUTRAL)
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(12), dp(7), dp(12), dp(7))
        }
        row.addView(valuePill, LinearLayout.LayoutParams(-2, -2))
        row.setOnClickListener {
            if (!busy) onTap(valuePill)
        }
        return row
    }

    private fun navSettingRow(
        title: String,
        subtitle: String,
        trailingBadge: String? = null,
        trailingBadgeColor: Int = COLOR_PILL_NEUTRAL,
        compact: Boolean = false,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val vPad = dp(if (compact) 10 else 14)
            val hPad = dp(if (compact) 8 else 16)
            setPadding(hPad, vPad, hPad, vPad)
            background = rowRipple()
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!busy) onClick()
            }
        }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(rowTitleText(title).apply { if (compact) textSize = 15f })
        textCol.addView(rowSubtitleText(subtitle))
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) })

        if (!trailingBadge.isNullOrEmpty()) {
            row.addView(
                statusBadge(trailingBadge, trailingBadgeColor),
                LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) }
            )
        }
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 22f
            setTextColor(COLOR_CHEVRON)
        }, LinearLayout.LayoutParams(-2, -2))
        return row
    }

    private fun expandableRow(
        title: String,
        subtitle: String,
        expanded: Boolean,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rowRipple()
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!busy) onClick()
            }
        }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(rowTitleText(title))
        textCol.addView(rowSubtitleText(subtitle))
        row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) })
        row.addView(TextView(this).apply {
            text = if (expanded) "▾" else "▸"
            textSize = 18f
            setTextColor(COLOR_CHEVRON)
        }, LinearLayout.LayoutParams(-2, -2))
        return row
    }

    private fun statusBadge(label: String, bgColor: Int) = TextView(this).apply {
        text = label
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.04f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(999).toFloat()
        }
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }

    private fun pillButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        onClick: () -> Unit
    ) = Button(this).apply {
        text = label
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = false
        isEnabled = !busy
        setTextColor(textColor)
        background = roundedRipple(bgColor, 10)
        minHeight = dp(40)
        minimumHeight = dp(40)
        minWidth = dp(64)
        minimumWidth = dp(64)
        setPadding(dp(14), dp(6), dp(14), dp(6))
        setOnClickListener { onClick() }
    }

    private fun primaryActionButton(label: String, bgColor: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = false
        isEnabled = !busy
        setTextColor(Color.WHITE)
        background = roundedRipple(bgColor, 12)
        minHeight = dp(52)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        setOnClickListener { onClick() }
    }

    private fun roundedRipple(bgColor: Int, cornerDp: Int): RippleDrawable {
        val content = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(cornerDp).toFloat()
        }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), content, content)
    }

    private fun rowRipple(): RippleDrawable {
        val mask = GradientDrawable().apply { setColor(Color.WHITE) }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(38, 255, 255, 255)), null, mask)
    }

    private fun addFeedbackBanner(container: LinearLayout) {
        val msg = feedbackMessage
        if (msg.isNullOrEmpty()) return
        val banner = TextView(this).apply {
            text = msg
            textSize = 14.5f
            setTextColor(if (feedbackIsError) Color.rgb(254, 226, 226) else Color.rgb(254, 243, 199))
            background = GradientDrawable().apply {
                setColor(if (feedbackIsError) Color.rgb(127, 29, 29) else Color.rgb(55, 65, 81))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), if (feedbackIsError) Color.rgb(185, 28, 28) else Color.rgb(100, 116, 139))
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        container.addView(banner, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(10)) })
    }

    private fun hideSoftKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        val token = currentFocus?.windowToken ?: window.decorView.windowToken
        imm.hideSoftInputFromWindow(token, 0)
    }

    private fun runAsync(triggerButton: Button? = null, work: () -> Unit) {
        if (busy) return
        busy = true
        triggerButton?.isEnabled = false
        cryptoExecutor.execute(work)
    }

    private fun pinEditText(hintText: String) = EditText(this).apply {
        hint = hintText
        setHintTextColor(Color.rgb(148, 163, 184))
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(COLOR_INPUT_BG)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), COLOR_CARD_BORDER)
        }
        textSize = 22f
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun visibleNumberEditText(hintText: String) = EditText(this).apply {
        hint = hintText
        setHintTextColor(Color.rgb(148, 163, 184))
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(COLOR_INPUT_BG)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), COLOR_CARD_BORDER)
        }
        textSize = 22f
        typeface = Typeface.MONOSPACE
        inputType = InputType.TYPE_CLASS_NUMBER
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun fieldParams() = LinearLayout.LayoutParams(-1, -2).apply {
        setMargins(0, dp(6), 0, dp(8))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_MEDIA_PERMS = 5001
        private const val REQ_SAF_TREE = 5002
        private const val REQ_IMPORT_CONFIG = 5003
        private const val REQ_EXPORT_CONFIG = 5004
        private const val REQ_CONFIG_FOLDER = 5005

        private val COLOR_BG = Color.rgb(15, 27, 43)
        private val COLOR_HEADER = Color.rgb(20, 35, 56)
        private val COLOR_CARD = Color.rgb(24, 42, 66)
        private val COLOR_CARD_INNER = Color.rgb(19, 34, 54)
        private val COLOR_CARD_BORDER = Color.rgb(38, 62, 92)
        private val COLOR_DIVIDER = Color.rgb(34, 56, 84)
        private val COLOR_INPUT_BG = Color.rgb(16, 29, 46)
        private val COLOR_SECTION_LABEL = Color.rgb(132, 173, 218)
        private val COLOR_TEXT_SUB = Color.rgb(172, 192, 214)
        private val COLOR_CHEVRON = Color.rgb(138, 162, 190)
        private val COLOR_ACCENT = Color.rgb(29, 108, 196)
        private val COLOR_ACCENT_LIGHT = Color.rgb(147, 197, 253)
        private val COLOR_SUCCESS = Color.rgb(34, 106, 68)
        private val COLOR_WARN = Color.rgb(161, 102, 24)
        private val COLOR_DANGER = Color.rgb(165, 44, 56)
        private val COLOR_BTN_SECONDARY = Color.rgb(52, 72, 96)
        private val COLOR_PILL_NEUTRAL = Color.rgb(37, 61, 92)
    }
}
