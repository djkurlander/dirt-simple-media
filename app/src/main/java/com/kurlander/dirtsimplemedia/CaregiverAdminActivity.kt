package com.kurlander.dirtsimplemedia

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
 * Non-exported caregiver settings activity: PIN & override PIN management,
 * reversible Lock Task controls, maintenance mode, Android Settings shortcut,
 * playback/caption preferences, thumbnail pre-caching, and diagnostics.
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
    private var authenticated: Boolean = false
    private var pendingSafCollection: Collection? = null
    private var feedbackMessage: String? = null
    private var busy: Boolean = false

    private var precacheStatusView: TextView? = null
    private var precacheButton: Button? = null
    private var pendingPrecacheAfterPermission: Boolean = false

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
    }

    override fun onStop() {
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
            feedbackMessage = getString(R.string.media_permissions_updated)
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
                        feedbackMessage = getString(R.string.saf_folder_saved, getString(target.label))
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
                feedbackMessage = getString(R.string.config_read_error)
                render()
                return
            }
            if (bytes.size > PortableConfigCodec.MAX_CONFIG_BYTES) {
                feedbackMessage = getString(R.string.config_too_large_error)
                render()
                return
            }
            when (val res = PortableConfigCodec.parse(String(bytes, Charsets.UTF_8))) {
                is ConfigParseResult.Valid -> {
                    comfortPrefs.applyPortableConfig(res.config)
                    feedbackMessage = getString(
                        R.string.config_imported_ok,
                        res.config.orientation.name,
                        res.config.maxVolumePercent
                    )
                }
                is ConfigParseResult.Invalid -> {
                    feedbackMessage = getString(R.string.config_rejected, res.reason)
                }
            }
        } catch (_: Exception) {
            feedbackMessage = getString(R.string.config_read_error)
        }
        render()
    }

    private fun exportPortableConfig(uri: android.net.Uri) {
        try {
            val json = PortableConfigCodec.toJson(comfortPrefs.toPortableConfig())
            contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            }
            feedbackMessage = getString(R.string.config_exported_ok)
        } catch (_: Exception) {
            feedbackMessage = getString(R.string.config_write_error)
        }
        render()
    }

    override fun onDestroy() {
        thumbnailCache.setPrecacheListener(null)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cryptoExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun render() {
        precacheStatusView = null
        precacheButton = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 28, 44))
            setPadding(dp(20), dp(20), dp(20), dp(20))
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
                    dp(20) + bars.left, dp(20) + bars.top,
                    dp(20) + bars.right, dp(20) + bars.bottom
                )
                insets
            }
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }

        when (screen) {
            Screen.SETUP_PIN -> buildSetupPinScreen(content)
            Screen.LOGIN_PIN -> buildPinLoginScreen(content)
            Screen.MANAGE_OVERRIDE_PIN -> {
                if (!authenticated) {
                    screen = if (authStore.isPinConfigured()) Screen.LOGIN_PIN else Screen.SETUP_PIN
                    buildPinLoginScreen(content)
                } else {
                    buildManageOverridePinScreen(content)
                }
            }
            Screen.DASHBOARD -> {
                if (!authenticated) {
                    screen = if (authStore.isPinConfigured()) Screen.LOGIN_PIN else Screen.SETUP_PIN
                    buildPinLoginScreen(content)
                } else {
                    buildDashboardScreen(content)
                }
            }
        }

        scroll.addView(content, LinearLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun buildSetupPinScreen(container: LinearLayout) {
        val isChange = authStore.isPinConfigured() && authenticated
        container.addView(heading(getString(if (isChange) R.string.change_pin_title else R.string.setup_pin_title)))
        container.addView(
            bodyText(getString(if (isChange) R.string.change_pin_instructions else R.string.setup_pin_instructions))
        )
        addFeedbackBanner(container)

        val pinInput = pinEditText(getString(R.string.enter_new_pin_hint)).apply { id = R.id.pin_input }
        val confirmInput = pinEditText(getString(R.string.confirm_new_pin_hint)).apply { id = R.id.pin_confirm_input }
        container.addView(pinInput, fieldParams())
        container.addView(confirmInput, fieldParams())

        val overrideInput: EditText? = if (!isChange) {
            container.addView(bodyText(getString(R.string.override_pin_setup_label)))
            visibleNumberEditText(getString(R.string.override_pin_hint)).apply {
                id = R.id.override_pin_input
                setText(CaregiverAuthStore.DEFAULT_OVERRIDE_PIN)
            }.also { container.addView(it, fieldParams()) }
        } else {
            null
        }

        container.addView(actionButton(getString(R.string.save_pin), 0xFF175EA8.toInt()) {
            val pin = pinInput.text.toString()
            val confirm = confirmInput.text.toString()
            val rawOverride = overrideInput?.text?.toString()?.trim()
            when {
                !PinVerifier.isValidPinFormat(pin) -> {
                    feedbackMessage = getString(R.string.pin_format_error)
                    render()
                }
                pin != confirm -> {
                    feedbackMessage = getString(R.string.pin_mismatch_error)
                    render()
                }
                rawOverride != null && rawOverride.isNotEmpty() && !PinVerifier.isValidPinFormat(rawOverride) -> {
                    feedbackMessage = getString(R.string.override_pin_format_error)
                    render()
                }
                else -> runAsync {
                    authStore.configurePin(pin, overridePin = rawOverride)
                    runOnUiThread {
                        busy = false
                        authenticated = true
                        feedbackMessage = getString(R.string.pin_saved_notice)
                        screen = Screen.DASHBOARD
                        render()
                    }
                }
            }
        }, buttonParams())

        container.addView(actionButton(getString(R.string.cancel_to_home), 0xFF3E4C5E.toInt()) {
            if (isChange) {
                screen = Screen.DASHBOARD
                feedbackMessage = null
                render()
            } else {
                finish()
            }
        }, buttonParams())
    }

    private fun buildManageOverridePinScreen(container: LinearLayout) {
        container.addView(heading(getString(R.string.manage_override_pin_title)))
        container.addView(bodyText(getString(R.string.manage_override_pin_instructions)))
        addFeedbackBanner(container)

        val overrideInput = visibleNumberEditText(getString(R.string.override_pin_hint)).apply {
            id = R.id.override_pin_input
            if (authStore.isDefaultOverridePinActive()) {
                setText(CaregiverAuthStore.DEFAULT_OVERRIDE_PIN)
            }
        }
        container.addView(overrideInput, fieldParams())

        container.addView(actionButton(getString(R.string.save_override_pin), 0xFF175EA8.toInt()) {
            val candidate = overrideInput.text.toString().trim()
            if (!PinVerifier.isValidPinFormat(candidate)) {
                feedbackMessage = getString(R.string.override_pin_format_error)
                render()
                return@actionButton
            }
            runAsync {
                authStore.setOverridePin(candidate)
                runOnUiThread {
                    busy = false
                    feedbackMessage = getString(R.string.override_pin_saved_notice)
                    screen = Screen.DASHBOARD
                    render()
                }
            }
        }, buttonParams())

        container.addView(actionButton(getString(R.string.reset_override_pin_default), 0xFF2F4F6F.toInt()) {
            runAsync {
                authStore.resetOverridePinToDefault()
                runOnUiThread {
                    busy = false
                    feedbackMessage = getString(R.string.override_pin_reset_notice)
                    screen = Screen.DASHBOARD
                    render()
                }
            }
        }, buttonParams())

        container.addView(actionButton(getString(R.string.disable_override_pin), 0xFFAC303B.toInt()) {
            authStore.disableOverridePin()
            feedbackMessage = getString(R.string.override_pin_disabled_notice)
            screen = Screen.DASHBOARD
            render()
        }, buttonParams())

        container.addView(actionButton(getString(R.string.back_to_dashboard), 0xFF3E4C5E.toInt()) {
            feedbackMessage = null
            screen = Screen.DASHBOARD
            render()
        }, buttonParams())
    }

    private fun buildPinLoginScreen(container: LinearLayout) {
        container.addView(heading(getString(R.string.caregiver_login_title)))
        val rem = authStore.remainingLockoutSeconds()
        if (rem > 0L) {
            feedbackMessage = getString(R.string.auth_locked_out, rem)
        }
        addFeedbackBanner(container)

        val pinInput = pinEditText(getString(R.string.enter_pin_hint)).apply { id = R.id.pin_input }
        container.addView(pinInput, fieldParams())

        container.addView(actionButton(getString(R.string.unlock_caregiver), 0xFF175EA8.toInt()) {
            val candidate = pinInput.text.toString()
            if (candidate.isEmpty()) {
                feedbackMessage = getString(R.string.pin_format_error)
                render()
                return@actionButton
            }
            runAsync {
                val result = authStore.verifyPin(candidate)
                runOnUiThread {
                    busy = false
                    handleAuthResult(result)
                }
            }
        }, buttonParams())

        container.addView(actionButton(getString(R.string.cancel_to_home), 0xFF3E4C5E.toInt()) {
            finish()
        }, buttonParams())
    }

    private fun handleAuthResult(result: CaregiverAuthStore.AuthResult) {
        when (result) {
            is CaregiverAuthStore.AuthResult.Success -> {
                authenticated = true
                feedbackMessage = null
                screen = Screen.DASHBOARD
            }
            is CaregiverAuthStore.AuthResult.LockedOut -> {
                feedbackMessage = getString(R.string.auth_locked_out, result.remainingSeconds)
            }
            is CaregiverAuthStore.AuthResult.Failed -> {
                feedbackMessage = if (result.lockoutSeconds > 0L) {
                    getString(R.string.auth_failed_locked, result.lockoutSeconds)
                } else {
                    getString(R.string.auth_failed_retry, result.attemptsUsed, PinVerifier.MAX_FAILURES_BEFORE_LOCKOUT)
                }
            }
            is CaregiverAuthStore.AuthResult.NotConfigured -> {
                screen = Screen.SETUP_PIN
            }
        }
        render()
    }

    private fun buildDashboardScreen(container: LinearLayout) {
        val status = lockTaskController.status()
        container.addView(heading(getString(R.string.caregiver_dashboard_title)))

        val modeBannerText = when (status.operatingMode) {
            OperatingMode.MANAGED_LOCKED -> getString(R.string.mode_managed_locked)
            OperatingMode.CAREGIVER_MAINTENANCE ->
                getString(R.string.mode_maintenance, status.maintenanceRemainingMinutes)
            OperatingMode.MANAGED_UNLOCKED -> getString(R.string.mode_managed_unlocked)
            OperatingMode.BASIC_UNMANAGED -> getString(R.string.mode_basic_unmanaged)
        }
        val modeBannerColor = when (status.operatingMode) {
            OperatingMode.MANAGED_LOCKED -> Color.rgb(32, 92, 58)
            OperatingMode.CAREGIVER_MAINTENANCE -> Color.rgb(138, 92, 24)
            OperatingMode.MANAGED_UNLOCKED -> Color.rgb(34, 72, 118)
            OperatingMode.BASIC_UNMANAGED -> Color.rgb(140, 44, 52)
        }
        container.addView(TextView(this).apply {
            text = modeBannerText
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(modeBannerColor)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }, fieldParams())

        addFeedbackBanner(container)

        if (status.isDeviceOwner) {
            val lockLabel = if (status.operatingMode == OperatingMode.CAREGIVER_MAINTENANCE) {
                getString(R.string.relock_now)
            } else {
                getString(R.string.enable_lock_task)
            }
            container.addView(actionButton(lockLabel, 0xFF286441.toInt()) {
                applyPolicyResult(lockTaskController.enableManagedLockTask(this))
            }, buttonParams())

            container.addView(actionButton(getString(R.string.enter_maintenance_15m), 0xFF9A6618.toInt()) {
                applyPolicyResult(lockTaskController.enterMaintenanceMode(this))
            }, buttonParams())

            container.addView(actionButton(getString(R.string.disable_lock_task), 0xFFAC303B.toInt()) {
                applyPolicyResult(lockTaskController.disableManagedLockTask(this))
            }, buttonParams())

            if (status.operatingMode != OperatingMode.MANAGED_LOCKED) {
                container.addView(actionButton(getString(R.string.open_android_settings), 0xFF2B6CB0.toInt()) {
                    openAndroidSettings()
                }, buttonParams())
                container.addView(actionButton(getString(R.string.enable_wifi_maintenance), 0xFF2B6CB0.toInt()) {
                    applyPolicyResult(lockTaskController.setMaintenanceWifiEnabled(true))
                }, buttonParams())
                container.addView(actionButton(getString(R.string.disable_wifi_now), 0xFF3E4C5E.toInt()) {
                    applyPolicyResult(lockTaskController.setMaintenanceWifiEnabled(false))
                }, buttonParams())
            }
        } else {
            container.addView(actionButton(getString(R.string.open_android_settings), 0xFF2B6CB0.toInt()) {
                openAndroidSettings()
            }, buttonParams())

            container.addView(actionButton(getString(R.string.choose_default_home), 0xFF2B6CB0.toInt()) {
                try {
                    startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                } catch (_: Exception) {
                    feedbackMessage = getString(R.string.home_settings_unavailable)
                    render()
                }
            }, buttonParams())

            val immOn = comfortPrefs.basicImmersiveEnabled()
            container.addView(
                actionButton(
                    getString(if (immOn) R.string.basic_immersive_on else R.string.basic_immersive_off),
                    0xFF4A5568.toInt()
                ) {
                    comfortPrefs.setBasicImmersiveEnabled(!immOn)
                    feedbackMessage = getString(R.string.basic_immersive_notice)
                    render()
                },
                buttonParams()
            )
        }

        val orient = comfortPrefs.orientationPreference()
        container.addView(
            actionButton(getString(R.string.orientation_cycle_label, orient.name), 0xFF2F4F6F.toInt()) {
                val values = OrientationPreference.entries
                val next = values[(values.indexOf(orient) + 1) % values.size]
                comfortPrefs.setOrientationPreference(next)
                feedbackMessage = getString(R.string.orientation_updated, next.name)
                render()
            },
            buttonParams()
        )

        val volCap = comfortPrefs.maxVolumePercent()
        container.addView(
            actionButton(getString(R.string.volume_cap_cycle_label, volCap), 0xFF2F4F6F.toInt()) {
                val steps = listOf(100, 85, 70, 50)
                val idx = steps.indexOf(volCap)
                val next = steps[if (idx < 0) 0 else (idx + 1) % steps.size]
                comfortPrefs.setMaxVolumePercent(next)
                feedbackMessage = getString(R.string.volume_cap_updated, next)
                render()
            },
            buttonParams()
        )

        val resumeOpt = comfortPrefs.resumeTimeoutOption()
        container.addView(
            actionButton(
                getString(R.string.resume_timeout_cycle_label, resumeOptionLabel(resumeOpt)),
                0xFF2F4F6F.toInt()
            ) {
                val values = ResumeTimeoutOption.entries
                val next = values[(values.indexOf(resumeOpt) + 1) % values.size]
                comfortPrefs.setResumeTimeoutOption(next)
                feedbackMessage = getString(R.string.resume_timeout_updated, resumeOptionLabel(next))
                render()
            },
            buttonParams()
        )

        val captionMode = comfortPrefs.pictureCaptionMode()
        container.addView(
            actionButton(
                getString(R.string.picture_caption_cycle_label, pictureCaptionLabel(captionMode)),
                0xFF2F4F6F.toInt()
            ) {
                val values = PictureCaptionMode.entries
                val next = values[(values.indexOf(captionMode) + 1) % values.size]
                comfortPrefs.setPictureCaptionMode(next)
                feedbackMessage = getString(R.string.picture_caption_updated, pictureCaptionLabel(next))
                render()
            },
            buttonParams()
        )

        val precacheState = thumbnailCache.currentPrecacheState()
        val cacheBtn = actionButton(
            getString(if (precacheState.running) R.string.precache_thumbnails_cancel else R.string.precache_thumbnails_button),
            if (precacheState.running) 0xFF9A6618.toInt() else 0xFF286441.toInt()
        ) {
            if (thumbnailCache.currentPrecacheState().running) {
                thumbnailCache.cancelBackgroundPrecache()
            } else {
                startPrecacheWithPermissionCheck()
            }
        }
        precacheButton = cacheBtn
        container.addView(cacheBtn, buttonParams())

        val initialPrecacheText = formatPrecacheStatus(precacheState)
        val statusView = TextView(this).apply {
            id = R.id.precache_status_text
            text = initialPrecacheText
            textSize = 16f
            setTextColor(Color.rgb(215, 232, 248))
            setBackgroundColor(Color.rgb(24, 42, 66))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = if (initialPrecacheText.isEmpty()) View.GONE else View.VISIBLE
        }
        precacheStatusView = statusView
        container.addView(statusView, fieldParams())

        container.addView(actionButton(getString(R.string.link_config_folder), 0xFF175EA8.toInt()) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_CONFIG_FOLDER)
        }, buttonParams())

        if (configFolderStore.isLinked()) {
            container.addView(actionButton(getString(R.string.sync_config_folder_now), 0xFF286441.toInt()) {
                runConfigFolderSync(force = true)
            }, buttonParams())

            container.addView(actionButton(getString(R.string.unlink_config_folder), 0xFF4A5568.toInt()) {
                configFolderStore.clearTreeUri()
                feedbackMessage = getString(R.string.config_folder_unlinked)
                render()
            }, buttonParams())
        }

        container.addView(actionButton(getString(R.string.import_portable_config), 0xFF2B6CB0.toInt()) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_IMPORT_CONFIG)
        }, buttonParams())

        container.addView(actionButton(getString(R.string.export_portable_config), 0xFF2B6CB0.toInt()) {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "config.json")
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_EXPORT_CONFIG)
        }, buttonParams())

        container.addView(actionButton(getString(R.string.grant_media_permissions), 0xFF175EA8.toInt()) {
            if (StoragePermissions.tryAutoGrantAsDeviceOwner(this)) {
                feedbackMessage = getString(R.string.media_permissions_granted_dpc)
                render()
            } else {
                requestPermissions(StoragePermissions.allRequiredMediaPermissions(), REQ_MEDIA_PERMS)
            }
        }, buttonParams())

        Collection.entries.forEach { col ->
            container.addView(
                actionButton(getString(R.string.select_saf_folder, getString(col.label)), 0xFF2F4F6F.toInt()) {
                    pendingSafCollection = col
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                        addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        )
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, REQ_SAF_TREE)
                },
                buttonParams()
            )
        }

        container.addView(actionButton(getString(R.string.clear_saf_folders), 0xFF4A5568.toInt()) {
            Collection.entries.forEach { safFolderStore.clearTreeUri(it) }
            feedbackMessage = getString(R.string.saf_folders_cleared)
            render()
        }, buttonParams())

        container.addView(actionButton(getString(R.string.benchmark_open_button), 0xFF286441.toInt()) {
            startActivity(Intent(this, BatteryBenchmarkActivity::class.java))
        }, buttonParams())

        container.addView(actionButton(getString(R.string.change_pin_title), 0xFF175EA8.toInt()) {
            feedbackMessage = null
            screen = Screen.SETUP_PIN
            render()
        }, buttonParams())

        val overrideBtnLabel = when {
            !authStore.isOverridePinEnabled() -> getString(R.string.override_pin_btn_disabled)
            authStore.isDefaultOverridePinActive() -> getString(R.string.override_pin_btn_default)
            else -> getString(R.string.override_pin_btn_custom)
        }
        container.addView(actionButton(overrideBtnLabel, 0xFF2F4F6F.toInt()) {
            feedbackMessage = null
            screen = Screen.MANAGE_OVERRIDE_PIN
            render()
        }, buttonParams())

        container.addView(actionButton(getString(R.string.return_to_home), 0xFF3E4C5E.toInt()) {
            finish()
        }, buttonParams())

        container.addView(TextView(this).apply {
            setText(R.string.diagnostics_heading)
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding(0, dp(20), 0, dp(6))
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-1, -2))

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
        container.addView(TextView(this).apply {
            id = R.id.diagnostics_text
            text = diagText
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(215, 226, 238))
            setBackgroundColor(Color.rgb(24, 39, 60))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }, fieldParams())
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
                feedbackMessage = when (result) {
                    is ConfigSyncResult.Applied -> getString(
                        R.string.config_folder_synced_ok,
                        result.config.orientation.name,
                        result.config.maxVolumePercent
                    )
                    ConfigSyncResult.Unchanged -> getString(R.string.config_folder_unchanged)
                    ConfigSyncResult.NotFound -> getString(R.string.config_folder_no_file)
                    ConfigSyncResult.NotLinked -> getString(R.string.config_folder_unlinked)
                    is ConfigSyncResult.Rejected -> getString(R.string.config_rejected, result.reason)
                    is ConfigSyncResult.ReadError -> getString(R.string.config_folder_read_error, result.detail)
                }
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
            feedbackMessage = getString(R.string.android_settings_unavailable)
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
            view.text = text
            view.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
        precacheButton?.let { btn ->
            btn.setText(if (state.running) R.string.precache_thumbnails_cancel else R.string.precache_thumbnails_button)
            btn.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (state.running) 0xFF9A6618.toInt() else 0xFF286441.toInt()
            )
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
        feedbackMessage = when (result) {
            is PolicyActionResult.Success -> result.detail
            is PolicyActionResult.Failure -> result.reason
        }
        render()
    }

    private fun addFeedbackBanner(container: LinearLayout) {
        val msg = if (busy) getString(R.string.checking_credentials) else feedbackMessage
        if (msg.isNullOrEmpty()) return
        container.addView(TextView(this).apply {
            text = msg
            textSize = 17f
            setTextColor(Color.rgb(255, 238, 173))
            setBackgroundColor(Color.rgb(42, 56, 78))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }, fieldParams())
    }

    private fun runAsync(work: () -> Unit) {
        if (busy) return
        busy = true
        render()
        cryptoExecutor.execute(work)
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 28f
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, dp(10))
        isAccessibilityHeading = true
    }

    private fun bodyText(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTextColor(Color.rgb(215, 226, 238))
        setPadding(0, 0, 0, dp(12))
    }

    private fun pinEditText(hintText: String) = EditText(this).apply {
        hint = hintText
        setHintTextColor(Color.rgb(170, 185, 200))
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.rgb(28, 46, 70))
        textSize = 24f
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    private fun visibleNumberEditText(hintText: String) = EditText(this).apply {
        hint = hintText
        setHintTextColor(Color.rgb(170, 185, 200))
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.rgb(28, 46, 70))
        textSize = 24f
        typeface = Typeface.MONOSPACE
        inputType = InputType.TYPE_CLASS_NUMBER
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    private fun actionButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 20f
        isAllCaps = false
        isEnabled = !busy
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(color)
        minHeight = dp(60)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        setOnClickListener { onClick() }
    }

    private fun fieldParams() = LinearLayout.LayoutParams(-1, -2).apply {
        setMargins(0, dp(6), 0, dp(10))
    }

    private fun buttonParams() = LinearLayout.LayoutParams(-1, -2).apply {
        setMargins(0, dp(6), 0, dp(6))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_MEDIA_PERMS = 5001
        private const val REQ_SAF_TREE = 5002
        private const val REQ_IMPORT_CONFIG = 5003
        private const val REQ_EXPORT_CONFIG = 5004
        private const val REQ_CONFIG_FOLDER = 5005
    }
}
